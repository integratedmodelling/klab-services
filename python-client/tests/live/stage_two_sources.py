"""Prepare immutable qualification inputs under the staging project's resources directory."""
import argparse
from base64 import b64decode
from hashlib import sha256
import json
from pathlib import Path
import subprocess
import tempfile

import numpy as np
import rasterio
from rasterio.transform import from_origin
from rasterio.windows import Window

if not __debug__:
    raise RuntimeError("Stage 2 source and live checks require Python assertions to be enabled")

PROJECT = "klab.staging.vxii"
TILE_SHA256 = "026ec5429ddb1197b46247dd97832e2abe246be112e7133f4fce5029fea50de5"
HISTORICAL = "a36784562a81baf7775250fb409045f33df3383c"
WINDOW = Window(3240, 700, 20, 20)
NODATA = -999999.0
CONTROL = np.array([
    [0, -3.25, 1000000.5, NODATA, 0.125],
    [6, 7, 8, 9, 10], [11, NODATA, 13, 14, 15], [16, 17, 18, 19, 20],
], dtype="float32")


def digest(path):
    with path.open("rb") as stream:
        return sha256(stream.read()).hexdigest()


def historical_blob(name):
    repo = Path(__file__).resolve().parents[3]
    return subprocess.check_output(["git", "-C", str(repo), "show", f"{HISTORICAL}:{name}"])


def write_fixture(directory, name, values, crs, transform):
    path = directory / (name + ".tif")
    if not path.exists():
        with tempfile.TemporaryDirectory(dir=directory) as tmp:
            candidate = Path(tmp) / path.name
            with rasterio.open(candidate, "w", driver="GTiff", width=values.shape[-1],
                               height=values.shape[-2], count=len(values), dtype=values.dtype,
                               crs=crs, transform=transform, nodata=NODATA) as out:
                out.write(values)
                for band in out.indexes:
                    out.set_band_unit(band, "m")
            # Refuse to overwrite an existing scientific input.
            with path.open("xb") as dest:
                dest.write(candidate.read_bytes())
    with rasterio.open(path) as ds:
        assert ds.crs == crs and ds.transform == transform and ds.nodata == NODATA
        assert ds.units == ("m",) * len(values) and np.array_equal(ds.read(), values)
    print(path.name, digest(path))


def prepare(tile, directory):
    if digest(tile) != TILE_SHA256:
        raise ValueError("USGS historical tile digest mismatch")
    directory.mkdir(parents=True, exist_ok=True)
    with rasterio.open(tile) as src:
        assert src.crs.to_epsg() == 4269 and src.nodata == NODATA
        a = src.read(1, window=WINDOW)
        assert np.all(src.read_masks(1, window=WINDOW)) and a.shape == (20, 20)
        archived = historical_blob("developer-tools/klab-service-simulator/src/klab_simulator/fixtures/usgs-native-20x20.tif")
        assert sha256(archived).hexdigest() == "2c9fcd0748b9ef3d8c036a59af5c1419a826ba14262a3a80d089b1d59023fb26"
        with rasterio.MemoryFile(archived) as memory, memory.open() as old:
            assert old.transform.almost_equals(src.window_transform(WINDOW)) and np.array_equal(old.read(1), a)
        write_fixture(directory, "usgs", a[None], src.crs, src.window_transform(WINDOW))
    transform = from_origin(200000, 6000400, 100, 100)
    crs = rasterio.crs.CRS.from_epsg(3857)
    fixture = json.loads(historical_blob("developer-tools/java-gap-governance/fixtures/native-geotiff-missing-unit.json"))
    content = b64decode(fixture["base64"], validate=True)
    assert sha256(content).hexdigest() == "940b21aee3d6eaa7e70c7baef52d29d48d577398b0352ccb0e43347ca37ba2ce"
    with rasterio.MemoryFile(content) as memory, memory.open() as old:
        values = old.read()
        assert old.crs == crs and old.transform == transform and values.shape == (1, 4, 5)
        assert np.all(values == 123.25) and old.units == (None,)
        write_fixture(directory, "constant", values, crs, transform)
    band2 = np.where(CONTROL == NODATA, NODATA, CONTROL + 100).astype("float32")
    write_fixture(directory, "control", np.stack([CONTROL, band2]), crs, transform)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tile", type=Path)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    prepare(args.tile, args.directory)
