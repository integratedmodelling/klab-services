"""Exercise a native type-of observation over the registered staging slope raster."""
import argparse
from contextlib import ExitStack
import json
import os
from pathlib import Path
import tempfile

import httpx
import numpy as np
import rasterio

from klab_client import (DeploymentProfile, HubCertificateProvider, ObservationOptions,
                         ObservationRequest, connect)
from klab_client.credentials import LOCAL_SERVICE_URLS
from stage_one import Measurements
from stage_two import PREFIX, PROJECT, ensure_namespace, geometry, release, resource
from stage_two_categories import NODATA, PIXELS, SEMANTICS, TAG, fixture
from stage_two_sources import digest
from stage_two_views import measure

NS = PREFIX + ".keyedslope"
TARGET = "type of agency:Appropriateness of earth:Terrestrial earth:Region"
# This staging criterion accepts only level ground. Missing measurements stay missing.
CONCEPTS = {0: "agency:Appropriate", 5: "agency:Inappropriate", 25: "agency:Inappropriate"}


def model(urn, ns, lookup):
    action = """lookup (slope, ?) into
    ===
        0 | agency:Appropriate,
        25 | agency:Inappropriate
    ===""" if lookup else "set to [slope == 0 ? agency:Appropriate : slope == 5 || slope == 25 ? agency:Inappropriate : null]"
    return f"""private namespace {ns};

private model {urn} as {SEMANTICS};

private model {TARGET}
    observing {SEMANTICS} named slope
    {action};
"""


def keyed_source(directory, provision):
    """Two representative slopes, with an independently authored source legend for the lookup."""
    path = directory / "levelground.tif"
    pixels = np.where(PIXELS == 5, 25, PIXELS).astype("int16")
    legend = {"0": "Appropriate", "25": "Inappropriate"}
    with rasterio.open(fixture(directory, False)) as reference:
        profile = reference.profile
    if provision and not path.exists():
        with tempfile.TemporaryDirectory(dir=directory) as tmp:
            candidate = Path(tmp) / path.name
            with rasterio.open(candidate, "w", **profile) as out:
                out.write(pixels, 1)
                out.set_band_unit(1, "degree_angle")
                out.update_tags(**{TAG: json.dumps({"categories": legend})})
            os.link(candidate, path)
    with rasterio.open(path) as src:
        assert src.nodata == NODATA and src.units == ("degree_angle",) and src.count == 1
        assert src.transform == profile["transform"] and src.crs == profile["crs"]
        np.testing.assert_array_equal(src.read(1), pixels)
        assert json.loads(src.tags()[TAG]) == {"categories": legend}
    return path


def read_file(path):
    with rasterio.Env(GDAL_PAM_ENABLED="NO", GDAL_DISABLE_READDIR_ON_OPEN="EMPTY_DIR"):
        # The in-memory filesystem receives exactly the TIFF bytes, with no possible sidecar.
        with rasterio.MemoryFile(path.read_bytes()) as mem, mem.open() as ds:
            raw = ds.read(1, masked=True)
            dictionary = json.loads(ds.tags()["TIFFTAG_IMAGEDESCRIPTION"])["categories"]
            valid = ~np.ma.getmaskarray(raw)
            samples = raw.compressed()
            assert ds.count == 1 and np.isnan(ds.nodata) and ds.units == (None,)
            assert np.all(np.isfinite(samples) & (samples == np.floor(samples)) & (samples > 0))
            labels = [[dictionary[str(int(v))] if ok else None for v, ok in zip(row, mask)]
                      for row, mask in zip(raw.data, valid)]
            return raw, labels, dictionary, ds.transform, ds.crs


def qualify(args):
    home = Path.home() / ".klab"
    path = keyed_source(args.directory, args.provision) if args.lookup else fixture(args.directory, False)
    ns = PREFIX + ".levelground" if args.lookup else NS
    args.output.mkdir(parents=True, exist_ok=True)
    profile = DeploymentProfile.from_urls("staging keyed", LOCAL_SERVICE_URLS, hub_url=args.hub, timeout=60)
    with ExitStack() as stack:
        src = stack.enter_context(rasterio.open(path))
        legend = json.loads(src.tags()[TAG])["categories"]
        if args.valid_window:
            window = rasterio.windows.Window(0, 0, 3, 2)
            memory = stack.enter_context(rasterio.MemoryFile())
            view = stack.enter_context(memory.open(**{
                **src.profile, "width": 3, "height": 2, "transform": src.window_transform(window)}))
            view.write(src.read(1, window=window), 1)
            src = view
        oracle = src.read(1, masked=True)
        meter = Measurements(stack.enter_context(httpx.HTTPTransport()))
        conn = stack.enter_context(connect(profile, credentials=HubCertificateProvider(
            home / "klab.cert", local_services_dir=home / "services"), http_transport=meter))
        client = conn.client
        provider = conn.selected["resources"]
        urn = resource(client, path, provider.capabilities["serviceName"], provider.service_id, args.provision)
        ensure_namespace(client, ns, model(urn, ns, args.lookup), args.provision)
        opts = ObservationOptions(namespace=ns, project=PROJECT)
        session = client.create_session(name="Python native keyed raster")
        stack.callback(release, session)
        root = session.create_context(name="Staging slope level")
        stack.callback(release, root)
        area = root.observe(ObservationRequest("earth:Terrestrial earth:Region", geometry=geometry(src),
                                               options=opts)).result(timeout=90)
        focus = root.within(area)
        target = focus.observe(ObservationRequest(TARGET, options=opts)).result(timeout=120)
        assert target.id > 0 and target.observable.raw["artifactType"] == "CONCEPT"
        assert target.raw["resolvedCoverage"] == 1
        out = args.output / "keyed-slope.tif"
        record = {"observation": target.id, "observable": target.observable.raw["urn"], "source": urn,
                  "source_sha256": digest(path), "source_legend": legend, "source_codes": oracle.tolist(),
                  "namespace": ns, "exports": {}, "points": {}}
        config = client.transport.request("runtime", "GET", "/api/v1/configuration/" + root.id)
        commitment = config["worldviewCommitment"]
        assert commitment["worldviewId"] and commitment["version"] == 1
        assert len(commitment["ontologies"]["agency"]) == 64
        record["worldview"] = commitment["worldviewId"]
        record["agency_sha256"] = commitment["ontologies"]["agency"]
        expected = [[None if v is None else CONCEPTS[v] for v in row] for row in oracle.tolist()]
        by_offset = [row[x] for x in range(src.width) for row in reversed(expected)]

        def points():
            values = list(target.fetch_data(range(oracle.size), curve="D2_XY").values)
            assert values == by_offset, (values, by_offset)
            return values

        record["point_concepts"] = measure(record["points"], meter, points)

        def check():
            target.export_to_file(out, media_type="image/tiff;application=geotiff",
                                  max_bytes=4194304, overwrite=True)
            raw, labels, dictionary, tx, crs = read_file(out)
            assert src.crs == crs and src.transform.almost_equals(tx) and raw.shape == oracle.shape
            np.testing.assert_array_equal(np.ma.getmaskarray(raw), np.ma.getmaskarray(oracle))
            assert labels == [[v.split(":")[1] if v else None for v in row] for row in expected], labels
            if args.lookup:
                inverse = {label: int(code) for code, label in legend.items()}
                restored = [[None if label is None else inverse[label] for label in row] for row in labels]
                assert restored == oracle.tolist()
            return dict(dictionary=dictionary, labels=labels, codes=raw.tolist(), sha256=digest(out),
                        bytes=out.stat().st_size)

        record.update(measure(record["exports"], meter, check))
    (args.output / "keyed-raster.json").write_text(json.dumps(record, indent=2), encoding="utf-8")
    print(json.dumps(record), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--hub", default="https://integratedmodelling.org/hub")
    parser.add_argument("--provision", action="store_true")
    parser.add_argument("--lookup", action="store_true", help="Use the source-labeled two-class raster and native lookup table")
    parser.add_argument("--valid-window", action="store_true", help="Run the same model on the six-cell valid control")
    qualify(parser.parse_args())
