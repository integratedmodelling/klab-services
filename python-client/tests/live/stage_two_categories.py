"""Qualify a source-authored categorical slope raster against a live staging observation."""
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
                         ObservationRequest, RasterCategories, categorize_raster, connect, open_raster)
from klab_client.credentials import LOCAL_SERVICE_URLS
from stage_one import Measurements
from stage_two import PREFIX, PROJECT, ensure_namespace, geometry, release, resource
from stage_two_sources import digest
from stage_two_views import measure


NODATA = -32768
LABELS = {"0": "Level", "5": "Gentle", "25": "Steep"}
PIXELS = np.array([[0, 5, 25, NODATA, 0], [25, 5, 0, 5, 25],
                   [5, NODATA, 25, 0, 5], [25, 0, 5, 25, 0]], dtype="int16")
UNIT = "degree_angle"
SEMANTICS = "geography:Slope in " + UNIT
NS = PREFIX + ".slopeclasses"
TAG = "TIFFTAG_IMAGEDESCRIPTION"


def fixture(directory, provision):
    path = directory / "slopeclasses.tif"
    with rasterio.open(directory / "control.tif") as control:
        crs, transform = control.crs, control.transform
    if provision and not path.exists():
        with tempfile.TemporaryDirectory(dir=directory) as tmp:
            candidate = Path(tmp) / path.name
            with rasterio.open(candidate, "w", driver="GTiff", width=5, height=4, count=1,
                               dtype="int16", crs=crs, transform=transform, nodata=NODATA) as out:
                out.write(PIXELS, 1)
                out.set_band_unit(1, UNIT)
                out.update_tags(**{TAG: json.dumps({"categories": LABELS})})
            # Install the completed file without replacing an earlier source.
            os.link(candidate, path)
    with rasterio.open(path) as src:
        assert src.crs == crs and src.transform == transform and src.units == (UNIT,)
        assert src.count == 1 and src.nodata == NODATA and np.array_equal(src.read(1), PIXELS)
        assert json.loads(src.tags()[TAG]) == {"categories": LABELS}
    return path


def qualify(args):
    path = fixture(args.directory, args.provision)
    home = Path.home() / ".klab"
    profile = DeploymentProfile.from_urls("staging categories", LOCAL_SERVICE_URLS, hub_url=args.hub, timeout=60)
    args.output.mkdir(parents=True, exist_ok=True)
    with ExitStack() as stack:
        src = stack.enter_context(rasterio.open(path))
        codes = src.read(1, masked=True)
        valid = ~np.ma.getmaskarray(codes)
        codebook = json.loads(src.tags()[TAG])["categories"]
        expected_labels = [[codebook[str(int(v))] if ok else "" for v, ok in zip(row, mask)]
                           for row, mask in zip(codes.data, valid)]
        meter = Measurements(stack.enter_context(httpx.HTTPTransport()))
        conn = stack.enter_context(connect(profile, credentials=HubCertificateProvider(
            home / "klab.cert", local_services_dir=home / "services"), http_transport=meter))
        client = conn.client
        provider = conn.selected["resources"]
        urn = resource(client, path, provider.capabilities["serviceName"], provider.service_id,
                       args.provision, metadata={"categoryLabels": json.dumps(codebook, sort_keys=True)})
        ensure_namespace(client, NS, f"private namespace {NS};\n\nprivate model {urn} as {SEMANTICS};\n",
                         args.provision)
        # A Python user can fetch this dictionary once from Resources, without opening the source file.
        metadata = client.resources.retrieve(urn, "RESOURCE").raw["metadata"]["delegate"]
        assert metadata["sourceSha256"] == digest(path)
        entries = json.loads(metadata["categoryLabels"])
        dictionary = RasterCategories(tuple((int(k), v) for k, v in entries.items()),
                                      f"{urn} sha256={metadata['sourceSha256']}")
        session = client.create_session(name="Python staging categories")
        stack.callback(release, session)
        root = session.create_context(name="Discrete slope classes")
        stack.callback(release, root)
        opts = ObservationOptions(namespace=NS, project=PROJECT)
        area = root.observe(ObservationRequest("earth:Terrestrial earth:Region", geometry=geometry(src),
                                               options=opts)).result(timeout=90)
        focus = root.within(area)
        target = focus.observe(ObservationRequest(SEMANTICS, options=opts)).result(timeout=120)
        assert target.units == src.units[0] and target.raw["resolvedCoverage"] == 1
        record = {"source": urn, "source_sha256": digest(path), "observation": target.id,
                  "units": target.units, "source_labels": codebook, "labels_north_first": expected_labels,
                  "missing_row_col": np.argwhere(~valid).tolist(), "valid_zeros": int(((codes.data == 0) & valid).sum()),
                  "points": {}, "export_and_labels": {}}
        oracle = codes[::-1, :].T.flatten().tolist()

        def points():
            values = list(target.fetch_data(range(codes.size), curve="D2_XY").values)
            assert all(v is None or type(v) in (float, int) for v in values) and values == oracle, (values, oracle)
            return values

        out = args.output / "slopeclasses-export.tif"

        def export_and_label():
            target.export_to_file(out, media_type="image/tiff;application=geotiff", max_bytes=4194304,
                                  overwrite=True)
            with rasterio.open(out) as exported:
                assert exported.crs == src.crs and exported.shape == src.shape and exported.count == 1
                assert exported.transform.almost_equals(src.transform) and exported.units == src.units
                tag = exported.tags().get(TAG)
            raster = open_raster(out)
            ds = categorize_raster(raster, dictionary, allow_integral_float=True).dataset
            np.testing.assert_array_equal(ds.valid.values, valid)
            np.testing.assert_array_equal(ds.value.values[valid], codes.data[valid])
            assert ds.category.values.tolist() == expected_labels
            return {"dtype": raster.descriptor.dtype, "nodata": str(raster.descriptor.nodata),
                    "image_description": tag, "sha256": digest(out), "file_bytes": out.stat().st_size}

        record["point_values_D2_XY"] = measure(record["points"], meter, points)
        record["export"] = measure(record["export_and_labels"], meter, export_and_label)
    (args.output / "categorical-raster.json").write_text(json.dumps(record, indent=2), encoding="utf-8")
    print(json.dumps(record), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--hub", default="https://integratedmodelling.org/hub")
    parser.add_argument("--provision", action="store_true")
    qualify(parser.parse_args())
