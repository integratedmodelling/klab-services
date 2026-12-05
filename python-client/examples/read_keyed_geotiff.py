"""Read k.LAB's embedded class labels from a local GeoTIFF with the analysis extra."""
import argparse
import json
from pathlib import Path

import rasterio

from klab_client import RasterCategories, categorize_raster, open_raster


def read_labels(path):
    """Return an xarray dataset with the file's raw keys, validity mask and display labels."""
    raster = open_raster(path)
    with rasterio.Env(GDAL_PAM_ENABLED="NO", GDAL_DISABLE_READDIR_ON_OPEN="EMPTY_DIR"):
        with rasterio.open(path, driver="GTiff") as src:
            description = src.tags().get("TIFFTAG_IMAGEDESCRIPTION")
    if not description:
        raise ValueError("This GeoTIFF has no embedded category dictionary")
    labels = json.loads(description)["categories"]
    dictionary = RasterCategories(tuple((int(code), label) for code, label in labels.items()),
                                  f"TIFF ImageDescription, sha256={raster.descriptor.sha256}")
    return categorize_raster(raster, dictionary, allow_integral_float=True).dataset


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("file", type=Path)
    cells = read_labels(parser.parse_args().file)
    print(json.dumps(cells.category.where(cells.valid, other=None).values.tolist()))
