from pathlib import Path
from types import SimpleNamespace

import pytest

from klab_client import RasterExportBand, export_raster_stack
from klab_client.errors import InvalidRequestError
from test_temporal_exports import asset, configured


@pytest.mark.parametrize("shift", [False, True])
def test_order_independent_masks_and_atomic_grid_rejection(tmp_path, monkeypatch, shift):
    np = pytest.importorskip("numpy")
    rio = pytest.importorskip("rasterio")
    with configured("sync", []) as client:
        first, second = asset(client), asset(client)
        def export(obs, path, **kwargs):
            index = int(obs is first)
            transform = rio.transform.from_origin(20 + (shift and index), 50, 1, 1)
            values = [[0, -999]] if index else [[-999, 13]]
            with rio.open(path, "w", driver="GTiff", width=2, height=1, count=1,
                          crs="EPSG:3857", transform=transform, dtype="float32", nodata=-999) as dst:
                dst.write(np.array(values, dtype="float32"), 1)
                dst.set_band_unit(1, "m")
            return SimpleNamespace(bytes_written=Path(path).stat().st_size)

        monkeypatch.setattr(type(first), "export_to_file", export)
        path = tmp_path / "out.tif"
        path.write_bytes(b"previous")
        bands = [RasterExportBand("second", second), RasterExportBand("first", first)]
        if shift:
            with pytest.raises(InvalidRequestError, match="exact grid"):
                export_raster_stack(path, bands, overwrite=True)
            assert path.read_bytes() == b"previous"
        else:
            assert export_raster_stack(path, bands, overwrite=True) == path
            with rio.open(path) as result:
                assert result.descriptions == ("second", "first")
                assert result.units == ("m", "m")
                assert result.read(masked=True).tolist() == [[[None, 13]], [[0, None]]]
