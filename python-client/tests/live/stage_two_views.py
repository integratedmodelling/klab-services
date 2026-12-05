"""Exercise native table, vector, category and temporal views in the staging project."""
import argparse
from contextlib import ExitStack
from copy import deepcopy
import json
import os
from pathlib import Path
from statistics import median
import subprocess
import tempfile
import time

import httpx
import rasterio
from rasterio.warp import transform_bounds

from klab_client import (DeploymentProfile, GeometryImpl, HubCertificateProvider, ObservationOptions,
                         ObservationRequest, ScanSlice, SemanticExplorer, connect)
from klab_client.credentials import LOCAL_SERVICE_URLS
from stage_one import Measurements
from stage_two import OBSERVABLE, PREFIX, PROJECT, ensure_namespace, geometry, release

DAY = 86400000
START = 1577836800000
CLASSIFICATION = "staging.vxii.test.selection"


def measure(record, meter, operation):
    operation()  # Prime the connection and the committed observation.
    times, budgets = [], []
    for _ in range(3):
        begin = time.monotonic()
        start = len(meter.events)
        value = operation()
        times.append(time.monotonic() - begin)
        events = meter.events[start:]
        budgets.append([len(events), sum(e[2] for e in events), sum(e[3] for e in events)])
    record.update(trials=budgets, median_seconds=round(median(times), 4))
    return value


def temporal_geometry(grid):
    wire = grid.to_wire()
    dim = deepcopy(wire["dimensions"][0])
    dim.update(type="TIME", dimensionality=1, shape=[3])
    dim["parameters"]["delegate"] = {"ttype": "GRID", "tstart": START, "tend": START + 2 * DAY,
                                     "tscope": 1.0, "tunit": "DAY"}
    wire["dimensions"].insert(0, dim)
    return GeometryImpl.from_wire(wire)


def table(case, focus, area, ns, meter):
    name = ns + ".dependency_counts"
    source = Path(__file__).with_name("StageOneObservation.java")
    args = ["java", f"-Duser.home={Path.home()}", "-cp", os.environ["KLAB_JAVA_CLASSPATH"],
            str(source), focus.id, str(area.id), ns, PROJECT, "--table", name]
    proc = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                          encoding="utf-8", errors="replace", timeout=175)
    marker = next((v for v in proc.stdout.splitlines() if v.startswith("STAGE_TABLE ")), "")
    if proc.returncode or not marker:
        messages = [v for v in proc.stdout.splitlines() if v.startswith("STAGE_FAILURE")
                    or source.name in v and "error:" in v]
        raise RuntimeError(f"Native table creation failed: {messages}")
    oid = int(marker.split()[1])
    times = []
    focus.read_table(oid).result(timeout=90)
    for _ in range(3):
        start = len(meter.events)
        began = time.monotonic()
        result = focus.read_table(oid).result(timeout=90)
        times.append(time.monotonic() - began)
        events = meter.events[start:]
        case.setdefault("reads", []).append([len(events), sum(e[2] for e in events), sum(e[3] for e in events)])
        count = result.root.cells[-1].table.cells[0].scalar
        assert result.definition == name and result.locations == 20 and count.value == 20
        assert count.status == "VALUE" and result.valid_locations == 20
        assert {frozenset(i.aliases) for i in result.inputs} == {frozenset(("impedance", "resistance")),
                                                               frozenset(("conductance",))}
        assert result.plan_id > 0 and result.definition_revision and all(i.revision for i in result.inputs)
    case.update(table=oid, locations=result.locations, nested_count=count.value,
                plan=result.plan_id, source=result.source_id, median_seconds=round(median(times), 4))


def vector(case, area, src):
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "area.geojson"
        area.export_to_file(path, media_type="application/geo+json", max_bytes=4194304)
        obj = json.loads(path.read_bytes())
        features = obj["features"] if obj["type"] == "FeatureCollection" else [obj]
        geom = features[0]["geometry"] if features[0]["type"] == "Feature" else features[0]
        case.update(geometry=geom["type"], features=len(features))
        assert len(features) == 1 and geom["type"] == "Polygon"
        ring = geom["coordinates"][0]
        w, s, e, n = transform_bounds(src.crs, "EPSG:4326", *src.bounds)
        corners = [(round(x, 6), round(y, 6)) for x, y in ((w, s), (e, s), (e, n), (w, n))]
        actual = [(round(p[0], 6), round(p[1], 6)) for p in ring[:-1]]
        assert len(geom["coordinates"]) == 1 and len(actual) == 4 and ring[0] == ring[-1]
        assert any(actual == r[i:] + r[:i] for r in (corners, corners[::-1]) for i in range(4))


def temporal(case, focus, opts, src, meter):
    target = focus.observe(ObservationRequest(OBSERVABLE, options=opts)).result(timeout=120)
    case["time_dimensions"] = [d["shape"] for d in target.geometry.to_wire()["dimensions"] if d["type"] == "TIME"]
    assert target.units == "m"
    with tempfile.TemporaryDirectory() as tmp:
        for index in range(2):
            start = START + index * DAY
            selected = ScanSlice("TEMPORAL_TRANSITION", f"{start}-{start+DAY}", start, start + DAY)
            row = {"slice": selected.to_wire()}
            case.setdefault("transitions", []).append(row)
            try:
                def check_points():
                    values = target.fetch_data(range(20), curve="D2_XY", slice=selected).values
                    if len(values) != 20 or any(v != 123.25 for v in values):
                        raise ValueError("Selected point values differ from the constant grid")
                    return True
                row["points_match"] = measure(row, meter, check_points)
            except Exception as exc:
                row["read_error"] = focus.client.transport.redact(str(exc))[:300]
            try:
                out = Path(tmp) / f"day{index}.tif"
                target.export_to_file(out, media_type="image/tiff;application=geotiff", slice=selected,
                                      max_bytes=4194304)
                with rasterio.open(out) as ds:
                    row["export_matches"] = (ds.crs == src.crs and ds.shape == src.shape and
                        ds.transform.almost_equals(src.transform) and (ds.read(1) == 123.25).all().item())
                    row["export_unit"] = ds.units[0]
            except Exception as exc:
                row["export_error"] = focus.client.transport.redact(str(exc))[:300]
    if not all(r.get("points_match") and r.get("export_matches") and r.get("export_unit") == "m"
               for r in case["transitions"]):
        raise ValueError("Selected temporal reads/exports lack complete source evidence")


def category(case, focus, area, opts, meter):
    graph = focus.digital_twin.knowledge_graph
    case["study_region"] = area.id
    for label, definition in (("all", "count of (each earth:Region)"),
                              ("terrestrial", "count of (each earth:Terrestrial earth:Region)")):
        target = focus.observe(ObservationRequest(definition, options=opts)).result(timeout=120)
        case[label] = {"id": target.id}
        def read_count():
            values = target.fetch_data(range(20), curve="D2_XY").values
            if len(values) != 20 or type(values[0]) is not int or len(set(values)) != 1:
                raise ValueError("Nonuniform or missing region count")
            return values
        values = measure(case[label], meter, read_count)
        case[label]["count"] = values[0]
        if label == "all":
            deps = graph.neighbors(target, direction="incoming", relationships=("AFFECTS",))
            groups = [link.source for link in deps.links if link.source.kind == "observation"
                      and link.source.raw.get("observable", {}).get("urn") == "each earth:Region"]
            assert deps.next_offset is None and len(groups) == 1
            members = member_labels(graph, groups[0])
            assert len(members) == values[0]
            case[label].update(source=groups[0].id, member_ids=sorted(members))
            continue

        def trace():
            canonical = graph_observation(focus, target.id)
            inputs = json.loads(canonical.metadata["klab.collective.selection-inputs"])
            proof = json.loads(inputs["selected"])
            assert proof["scopeId"] == focus.id and proof["requested"] == "each earth:Terrestrial earth:Region"
            assert proof["sourceIds"] and len(set(proof["sourceIds"])) == len(proof["sourceIds"])
            cohort = None
            for source_id in proof["sourceIds"]:
                source = graph_observation(focus, source_id)
                links = graph.neighbors(source, direction="outgoing", relationships=("CONTRIBUTED_TO",))
                cohorts = [link.target for link in links.links if link.target.kind == "cohort"]
                assert links.next_offset is None and [c.id for c in cohorts] == [proof["cohortId"]]
                cohort = cohorts[0]
            members = member_labels(graph, cohort, relationships=("HAS_MEMBER",))
            captured = {m["id"]: m["observable"] for m in proof["members"]}
            assert len(captured) == len(proof["members"]) and captured == members, (captured, members)
            explorer = SemanticExplorer(focus.client)
            matches = {meaning: explorer.is_a(meaning, "earth:Terrestrial earth:Region")
                       for meaning in set(members.values())}
            selected = sorted(mid for mid, meaning in members.items() if matches[meaning])
            assert selected == sorted(proof["selectedIds"]), (selected, proof["selectedIds"], members)
            assert len(selected) == values[0]
            return dict(cohort=proof["cohortId"], sources=proof["sourceIds"], selected_ids=selected,
                        members=members, matched_members=len(selected), predicate=proof["requested"])

        case[label]["trace"] = {}
        case[label].update(measure(case[label]["trace"], meter, trace))


def graph_observation(focus, oid):
    from klab_client.dto import observation_from_wire
    rows = focus.client.runtime.query_knowledge_graph(
        {"type": "QUERY", "resultType": "OBSERVATION", "id": oid, "limit": 2}, focus)
    assert len(rows) == 1 and rows[0]["id"] == oid
    return observation_from_wire(rows[0], focus)


def member_labels(graph, source, relationships=("HAS_CHILD", "HAS_MEMBER")):
    labels = {}
    offset = 0
    while offset is not None:
        page = graph.neighbors(source, direction="outgoing", relationships=relationships, offset=offset)
        for link in page.links:
            if link.target.kind == "observation":
                meaning = link.target.raw["observable"]["urn"]
                assert labels.setdefault(link.target.id, meaning) == meaning
        offset = page.next_offset
    return labels


def run(args):
    home = Path.home() / ".klab"
    profile = DeploymentProfile.from_urls("staging views", LOCAL_SERVICE_URLS, hub_url=args.hub, timeout=60)
    with httpx.HTTPTransport() as pool, rasterio.open(args.directory / "constant.tif") as src:
        meter = Measurements(pool)
        with connect(profile, credentials=HubCertificateProvider(home / "klab.cert", local_services_dir=home/"services"),
                     http_transport=meter) as conn:
            client = conn.client
            assert client.resources.retrieve(PROJECT, "PROJECT", manifest_only=True).urn == PROJECT
            results = []
            for name in args.cases:
                case = {"case": name}
                ns = {"table": PREFIX+".tables", "category": CLASSIFICATION}.get(name, PREFIX+".constant")
                opts = ObservationOptions(namespace=ns, project=PROJECT)
                try:
                    if name == "table":
                        source = Path(__file__).resolve().parents[3] / "tools/validation/observation-table.kim"
                        code = source.read_text().replace("private namespace reports.electrical;", f"private namespace {ns};")
                        ensure_namespace(client, ns, code, args.provision)
                    with ExitStack() as stack:
                        session = client.create_session(name="Python staging views")
                        stack.callback(release, session)
                        root = session.create_context(name="stage two " + name)
                        stack.callback(release, root)
                        grid = geometry(src)
                        if name == "temporal":
                            grid = temporal_geometry(grid)
                        area = root.observe(ObservationRequest("earth:Terrestrial earth:Region", geometry=grid,
                                                               options=opts)).result(timeout=90)
                        focus = root.within(area)
                        if name == "table":
                            table(case, focus, area, ns, meter)
                        elif name == "vector":
                            measure(case, meter, lambda: vector(case, area, src))
                        elif name == "temporal":
                            temporal(case, focus, opts, src, meter)
                        else:
                            category(case, focus, area, opts, meter)
                except Exception as exc:
                    case["error"] = client.transport.redact(str(exc) or type(exc).__name__)[:800]
                results.append(case)
                print(json.dumps(case), flush=True)
            if args.report:
                args.report.write_text(json.dumps(results, indent=2), encoding="utf-8")
            return any("error" in case for case in results)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--hub", default="https://integratedmodelling.org/hub")
    parser.add_argument("--report", type=Path)
    parser.add_argument("--provision", action="store_true")
    parser.add_argument("--cases", nargs="+", choices=("table", "vector", "temporal", "category"),
                        default=("table", "vector", "temporal", "category"))
    raise SystemExit(run(parser.parse_args()))
