"""Run staged raster qualification against the same four Java services as stage one."""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import time
import tempfile
from statistics import median

import httpx
import numpy as np
import rasterio
from klab_client import (DeploymentProfile, GeometryImpl, HubCertificateProvider, ObservationOptions,
                         ObservationRequest, RectangularGeometry, connect)
from klab_client.credentials import LOCAL_SERVICE_URLS
from klab_client.errors import MissingAssetError

from stage_one import Measurements
from stage_two_sources import PROJECT, digest

PREFIX = "staging.vxii.test.pythonparity"
OBSERVABLE = "geography:Elevation in m"


def geometry(ds):
    w, s, e, n = ds.bounds
    # Retain exact native row/column counts and CRS (including geographic degrees).
    wire = RectangularGeometry(0, ds.width, 0, ds.height, ds.width, ds.height).to_geometry().to_wire()
    wire["dimensions"][0]["parameters"]["delegate"] = {
        "bbox": [w, e, s, n], "proj": ds.crs.to_string(),
        "shape": f"{ds.crs} POLYGON (({w} {s},{w} {n},{e} {n},{e} {s},{w} {s}))"}
    return GeometryImpl.from_wire(wire)


def lookup(client, urn, kind):
    try:
        return client.resources.retrieve(urn, kind).raw
    except MissingAssetError:
        return None


def add(client, kind, urn, body):
    result = client.transport.request("resources", "PUT", f"/api/v1/submit/{kind}/ADD",
        params={"urn": urn}, text=json.dumps(body), ambiguous=True)
    for entry in result:
        print("ACK", kind, [(r.get("resourceUrn"),r.get("operation")) for r in entry.get("resources",[])], flush=True)
        for note in entry.get("notifications", []):
            print("REGISTER", kind, note.get("level"), client.transport.redact(note.get("message", ""))[:900], flush=True)
            if note.get("level", "").lower() in {"error", "systemerror"}:
                if not (kind == "RESOURCE" and "already exists" in note["message"]):
                    raise RuntimeError(f"{kind} registration: " + client.transport.redact(note["message"]))
    if not result:
        raise RuntimeError(f"No {kind} registration receipt")


def resource(client, path, host, service_id, provision, band=0, *, metadata=None):
    name = path.stem + (f"band{band}" if band else "")
    urn = f"{host}:staging:pythonparity:{name}"
    with rasterio.open(path) as ds:
        geom = geometry(ds).to_wire()
        nodata = ds.nodata
    checksum = digest(path)
    declared = {**(metadata or {}), "sourceSha256": checksum}
    existing = lookup(client, urn, "RESOURCE")
    if existing is None and provision:
        params = dict(geom["dimensions"][0]["parameters"])
        params["delegate"] = {"noData": nodata, "band": band, "interpolation": "nearest"}
        meta = {"@CLASS": "org.integratedmodelling.klab.api.collections.impl.MetadataImpl",
                "delegate": declared, "unnamedKeys": []}
        add(client, "RESOURCE", urn, {"urn": urn, "localName": name, "serviceId": service_id,
            "version": {"major": 1, "minor": 0, "build": 0}, "adapterType": "raster",
            "type": "NUMBER", "geometry": geom, "localProjectName": PROJECT,
            "metadata": meta, "parameters": params, "localFiles": [str(path.resolve())]})
        existing = lookup(client, urn, "RESOURCE")
    if existing is None:
        print("Catalog retrieval returned no resource:", urn)
    elif existing.get("localProjectName") != PROJECT or any(
            existing["metadata"]["delegate"].get(k) != v for k, v in declared.items()):
        raise RuntimeError(f"Existing resource identity/source mismatch: {urn}")
    return urn


def define(client, ns, model, provision):
    code = f"private namespace {ns};\n\nprivate model {model} as {OBSERVABLE};\n"
    ensure_namespace(client, ns, code, provision)


def ensure_namespace(client, ns, code, provision):
    doc = lookup(client, ns, "NAMESPACE")
    if doc is None and provision:
        add(client, "NAMESPACE", ns, {"urn": ns, "projectName": PROJECT, "sourceCode": code})
        doc = lookup(client, ns, "NAMESPACE")
    if not doc or doc.get("projectName") != PROJECT or doc.get("sourceCode", "").strip() != code.strip():
        raise RuntimeError(f"Existing staging namespace identity/source mismatch: {ns}")


def release(scope):
    if scope.release() is not True:
        raise RuntimeError(f"Release failed for {scope.id}")


def run(args):
    home = Path.home() / ".klab"
    profile = DeploymentProfile.from_urls("stage two", LOCAL_SERVICE_URLS, hub_url=args.hub, timeout=60)
    with httpx.HTTPTransport() as pool:
        meter = Measurements(pool)
        with connect(profile, credentials=HubCertificateProvider(home / "klab.cert", local_services_dir=home / "services"),
                     http_transport=meter) as connection:
            client = connection.client
            assert client.resources.retrieve(PROJECT, "PROJECT", manifest_only=True).urn == PROJECT
            host = connection.selected["resources"].capabilities["serviceName"]
            rows = []
            for case in args.cases:
                path = args.directory / (("control" if case == "band1" else case) + ".tif")
                ns = PREFIX + "." + ("secondband" if case == "band1" else case)
                model = "123.25" if case == "constant" else resource(client, path, host, connection.selected["resources"].service_id, args.provision_only, int(case == "band1"))
                define(client, ns, model, args.provision_only)
                print("READY", case, model, flush=True)
                if not args.provision_only:
                    try:
                        rows.append(exercise(client, case, path, ns, meter))
                    except Exception as error:
                        rows.append({"case": case, "error": client.transport.redact(str(error))[:800]})
                    print(json.dumps(rows[-1], allow_nan=False), flush=True)
            if args.report:
                args.report.write_text(json.dumps(rows, indent=2, allow_nan=False), encoding="utf-8")
            return rows


def exercise(client, case, path, ns, meter):
    with rasterio.open(path) as src, ExitStack() as stack:
        session = client.create_session(name="Python raster qualification")
        stack.callback(release, session)
        root = session.create_context(name=case + " raster qualification")
        stack.callback(release, root)
        opts = ObservationOptions(namespace=ns, project=PROJECT)
        area = root.observe(ObservationRequest("earth:Terrestrial earth:Region", geometry=geometry(src), options=opts)).result(timeout=90)
        focus = root.within(area)
        target = focus.observe(ObservationRequest(OBSERVABLE, options=opts)).result(timeout=120)
        expected = src.read(2 if case == "band1" else 1, masked=True)
        source_mask = np.ma.getmaskarray(expected)
        record = {"case": case, "id": target.id, "unit": target.units, "source_unit": src.units[0],
                  "source_sha256": digest(path), "source_missing": int(source_mask.sum()),
                  "coverage": target.raw.get("resolvedCoverage")}
        with tempfile.TemporaryDirectory() as tmp:
            try:
                export_times = []
                for trial in range(4):
                    out = Path(tmp) / f"export-{trial}.tif"
                    start = len(meter.events)
                    began = time.monotonic()
                    target.export_to_file(out, media_type="image/tiff;application=geotiff", max_bytes=4194304)
                    elapsed = time.monotonic() - began
                    events = meter.events[start:]
                    with rasterio.open(out) as exported:
                        observed = exported.read(1, masked=True)
                        comparison = {
                            "grid_matches": exported.shape == src.shape and exported.crs == src.crs
                            and np.allclose(exported.transform[:6], src.transform[:6], rtol=0, atol=1e-10),
                            "file_bytes": out.stat().st_size, "units": exported.units[0], "mask_matches": np.array_equal(
                                np.ma.getmaskarray(observed), source_mask),
                            "values_match": observed.shape == expected.shape and np.array_equal(
                                observed.compressed(), expected.compressed()),
                            "valid_values_match": observed.shape == expected.shape and np.array_equal(
                                observed.data[~source_mask], expected.data[~source_mask]),
                            "at_source_missing": [str(v) for v in observed.data[source_mask]]
                                if observed.shape == expected.shape else None,
                            "values": int(observed.count()), "nodata": str(exported.nodata),
                            "requests": len(events), "sent": sum(e[2] for e in events),
                            "received": sum(e[3] for e in events)}
                    # Check the scientific result of every export, including the warm-up.
                    science = {k: v for k, v in comparison.items()
                               if k not in {"file_bytes", "requests", "sent", "received"}}
                    if trial and science != previous:
                        raise ValueError(f"{case} scientific content changed between exports")
                    previous = science
                    record["export"] = comparison
                    if trial:
                        export_times.append(elapsed)
                        record.setdefault("export_trials", []).append(
                            {k: comparison[k] for k in ("requests", "sent", "received", "file_bytes")})
                record["export_median_seconds"] = round(median(export_times), 4)
            except Exception as error:
                record["export_error"] = client.transport.redact(str(error))[:500]
        # D2_XY advances Y fastest; k.LAB Y starts at the southern edge.
        oracle = expected[::-1, :].T.flatten()
        trials = []
        for trial in range(4):
            start = len(meter.events)
            began = time.monotonic()
            values = []
            for first in range(0, oracle.size, 256):
                values.extend(target.fetch_data(range(first, min(oracle.size, first+256)), curve="D2_XY").values)
            elapsed = time.monotonic() - began
            diffs = [(i, str(v), str(oracle[i])) for i, v in enumerate(values)
                     if (v is None) != bool(np.ma.is_masked(oracle[i]))
                     or (v is not None and not np.ma.is_masked(oracle[i]) and float(v) != float(oracle[i]))]
            events = meter.events[start:]
            if trial == 0:
                if diffs or len(values) != oracle.size:
                    raise ValueError(f"{case} warm-up point values differ from the source")
                continue
            trials.append(round(elapsed, 4))
            record.setdefault("read_trials", []).append({"requests": len(events),
                "sent": sum(e[2] for e in events), "received": sum(e[3] for e in events),
                "differences": len(diffs) + abs(len(values) - oracle.size), "examples": diffs[:4]})
        record["read_median_seconds"] = median(trials)
        return record


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--report", type=Path)
    parser.add_argument("--hub", default="https://integratedmodelling.org/hub")
    parser.add_argument("--provision-only", action="store_true")
    parser.add_argument("--cases", nargs="+", choices=["usgs", "constant", "control", "band1"],
                        default=["usgs", "constant", "control", "band1"])
    rows = run(parser.parse_args())
    failed = [r["case"] for r in rows if "error" in r or "export_error" in r or r["coverage"] != 1
              or r["unit"] != r["source_unit"] or any(t["differences"] for t in r["read_trials"])
              or not all(r.get("export", {}).get(k) for k in ("grid_matches", "mask_matches", "values_match"))
              or r["export"]["nodata"] == "None"
              or r["export"].get("units") != r["source_unit"]]
    if failed:
        raise SystemExit("Scientific parity gaps in " + ", ".join(failed))
