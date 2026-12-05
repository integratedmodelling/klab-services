"""Compose ordered native numeric observation exports on one unchanged spatial grid."""
from contextlib import ExitStack
from dataclasses import dataclass
from itertools import islice
import os
from pathlib import Path
from tempfile import TemporaryDirectory

from .api.runtime import ObservationImpl
from .errors import InvalidRequestError, UnsupportedOperationError
from .exports import ExportIOError, _context
from .scan_slices import ScanSlice


@dataclass(frozen=True)
class RasterExportBand:
    name: str
    observation: ObservationImpl
    slice: ScanSlice | None = None


def export_raster_stack(path, bands, *, max_bytes=256 * 1024**2, overwrite=False):
    """Write one floating-point GeoTIFF in requested band order using the analysis extra.

    max_bytes bounds total downloaded TIFF bytes, uncompressed samples and final file
    size separately. Each observation is exported independently by its bound Runtime.
    """
    import numpy as np
    import rasterio

    bands = tuple(islice(bands, 257))
    if not 1 <= len(bands) <= 256 or type(max_bytes) is not int or max_bytes <= 0 or type(overwrite) is not bool:
        raise InvalidRequestError("Supply 1–256 ordered bands, a positive byte budget and boolean overwrite")
    if any(not isinstance(b, RasterExportBand) or not isinstance(b.name, str) or not b.name.strip()
           or "\x00" in b.name or not isinstance(b.observation, ObservationImpl) for b in bands):
        raise InvalidRequestError("Each raster band needs a name and a bound observation")
    if len({b.name for b in bands}) != len(bands):
        raise InvalidRequestError("Raster band names must be distinct")
    for band in bands:
        _context(getattr(band.observation._context, "client", None), band.observation)
    destination = Path(path)
    if not destination.parent.is_dir() or (not overwrite and os.path.lexists(destination)):
        raise ExportIOError("Provide an existing directory and an available destination")
    with TemporaryDirectory(dir=destination.parent) as tmp:
        result = Path(tmp) / "stack.tif"
        remaining = max_bytes
        with ExitStack() as stack:
            for index, band in enumerate(bands, 1):
                native = Path(tmp) / f"native-{index}.tif"
                if remaining <= 0:
                    raise ExportIOError("Native raster exports exhausted the download budget")
                receipt = band.observation.export_to_file(native, media_type="image/tiff;application=geotiff",
                                                          slice=band.slice, max_bytes=remaining)
                remaining -= receipt.bytes_written
                with rasterio.open(native) as src:
                    if (src.driver != "GTiff" or src.count != 1 or src.crs is None
                            or src.dtypes[0] not in ("float32", "float64")
                            or src.scales != (1.0,) or src.offsets != (0.0,)):
                        raise UnsupportedOperationError("Stacking requires single-band georeferenced floating-point samples in native units")
                    grid = (src.crs, src.transform, src.width, src.height, src.dtypes[0])
                    if index == 1:
                        first_grid = grid
                        if src.width * src.height * len(bands) * np.dtype(src.dtypes[0]).itemsize > max_bytes:
                            raise ExportIOError("Uncompressed raster stack exceeds the byte budget")
                        dst = stack.enter_context(rasterio.open(result, "w", driver="GTiff", count=len(bands),
                            width=src.width, height=src.height, dtype=src.dtypes[0], transform=src.transform,
                            crs=src.crs, nodata=float("nan"), tiled=True, blockxsize=256, blockysize=256,
                            compress="deflate"))
                    elif grid != first_grid:
                        raise InvalidRequestError("All bands must share their exact grid, CRS and numeric type")
                    if src.units[0] != band.observation.units:
                        raise InvalidRequestError("Native band unit differs from the observation")
                    dst.set_band_description(index, band.name)
                    if src.units[0]:
                        dst.set_band_unit(index, src.units[0])
                    for _, window in dst.block_windows(index):
                        values = src.read(1, window=window, masked=True)
                        if np.any(np.isnan(values.data) & ~np.ma.getmaskarray(values)):
                            raise UnsupportedOperationError("Valid NaN cannot share a NaN NoData encoding")
                        dst.write(values.filled(np.nan), index, window=window)
                native.unlink()
        if result.stat().st_size > max_bytes:
            raise ExportIOError("Completed GeoTIFF exceeds the byte budget")
        if overwrite:
            os.replace(result, destination)
        else:
            os.link(result, destination)
    return destination
