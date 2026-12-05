"""Run ordered band and changing-date checks against the qualified staging distribution."""
import argparse
from contextlib import contextmanager, ExitStack
from copy import deepcopy
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
from statistics import median
from threading import Thread
import time

import httpx
import numpy as np
import rasterio
from rasterio.warp import transform_bounds

from klab_client import (DeploymentProfile, GeometryImpl, HubCertificateProvider, ObservationOptions,
                         ObservationRequest, RasterExportBand, ScanSlice, connect, export_raster_stack)
from klab_client.credentials import LOCAL_SERVICE_URLS
from stage_one import Measurements
from stage_two import OBSERVABLE, PREFIX, PROJECT, add, define, geometry, lookup, release
from stage_two_sources import CONTROL, NODATA, digest, write_fixture
from stage_two_views import START, DAY, temporal_geometry

PORT = 18273
COLLECTION = f"http://127.0.0.1:{PORT}/series.json"
NAMES = ("2020-01-01", "2020-01-02")


def observe(client, stack, grid, ns):
    session = client.create_session(name="Python raster series")
    stack.callback(release, session)
    root = session.create_context(name=ns)
    stack.callback(release, root)
    opts = ObservationOptions(namespace=ns, project=PROJECT)
    area = root.observe(ObservationRequest("earth:Terrestrial earth:Region", geometry=grid,
                                           options=opts)).result(timeout=120)
    return root.within(area).observe(ObservationRequest(OBSERVABLE, options=opts)).result(timeout=150)


def compare(file, sources, names):
    rows = []
    with rasterio.open(file) as out:
        assert out.count == len(sources) and out.units == ("m",) * out.count and np.isnan(out.nodata)
        if names:
            assert out.descriptions == tuple(names)
        for i, (path, band) in enumerate(sources, 1):
            with rasterio.open(path) as src:
                assert src.units[band-1] == out.units[i-1]
                assert (src.shape, src.crs) == (out.shape, out.crs) and src.transform.almost_equals(out.transform)
                expected, actual = src.read(band, masked=True), out.read(i, masked=True)
                mask = np.ma.getmaskarray(expected)
                rows.append(dict(band=i, source_band=band, source=path.name, source_sha256=digest(path),
                                 unit=out.units[i-1], valid=int(actual.count()),
                                 mask_differences=int(np.count_nonzero(mask != np.ma.getmaskarray(actual))),
                                 value_differences=int(np.count_nonzero(expected.data[~mask] != actual.data[~mask])),
                                 missing=np.argwhere(mask).tolist()))
    return rows


def series_inputs(directory):
    with rasterio.open(directory / "control.tif") as src:
        box = list(transform_bounds(src.crs, "EPSG:4326", *src.bounds))
        transform, crs = src.transform, src.crs
    files, features = [], []
    for day, values in enumerate((CONTROL, np.where(CONTROL == NODATA, NODATA, CONTROL+1000)[::-1, ::-1])):
        name = "elevation-" + NAMES[day]
        write_fixture(directory, name, values[None], crs, transform)
        path = directory / (name + ".tif")
        files.append(path)
        w,s,e,n = box
        features.append(dict(type="Feature", stac_version="1.0.0", id=name, bbox=box, links=[],
            geometry=dict(type="Polygon", coordinates=[[[w,s],[e,s],[e,n],[w,n],[w,s]]]),
            properties=dict(datetime=NAMES[day]+"T12:00:00Z"),
            assets=dict(data=dict(href=path.name, type="image/tiff", roles=["data"]))))
    content = json.dumps(dict(type="FeatureCollection", features=features, links=[]), indent=2)
    manifest = directory / "series.json"
    if not manifest.exists():
        with manifest.open("x", encoding="utf-8") as dst:
            dst.write(content)
    assert manifest.read_text(encoding="utf-8") == content
    return manifest, files


@contextmanager
def serve_sources(paths):
    by_name = {"/"+p.name: p for p in paths}
    requests = []
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            path = by_name.get(self.path)
            if path is None:
                self.send_error(404)
                return
            data = path.read_bytes()
            requests.append(path.name)
            self.send_response(200)
            self.send_header("Content-Type","application/json" if path.suffix==".json" else "image/tiff")
            self.send_header("Content-Length",str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def log_message(self, *args):
            pass
    with ThreadingHTTPServer(("127.0.0.1", PORT), Handler) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield requests
        finally:
            server.shutdown()
            thread.join()


def run(args):
    home = Path.home()/".klab"
    profile = DeploymentProfile.from_urls("staging series", LOCAL_SERVICE_URLS,
        hub_url="https://integratedmodelling.org/hub", timeout=60)
    args.output.mkdir(parents=True, exist_ok=True)
    records = {}
    with httpx.HTTPTransport() as pool, rasterio.open(args.directory / "control.tif") as src:
        grid = geometry(src)
        meter = Measurements(pool)
        with connect(profile, credentials=HubCertificateProvider(home/"klab.cert", local_services_dir=home/"services"),
                     http_transport=meter) as conn, ExitStack() as stack:
            client = conn.client
            assert client.resources.retrieve(PROJECT, "PROJECT", manifest_only=True).urn == PROJECT
            if "bands" in args.cases:
                targets = [observe(client, stack, grid, PREFIX+"."+ns) for ns in ("control","secondband")]
                names = ["control-band-1", "control-band-2"]
                band_specs = [RasterExportBand(n,t) for n,t in zip(names, targets)]
                path = args.output/"staging-bands.tif"
                times, trials = [], []
                for i in range(4):
                    start = len(meter.events)
                    began = time.monotonic()
                    export_raster_stack(path, band_specs, max_bytes=4194304, overwrite=True)
                    elapsed = time.monotonic()-began
                    checks = compare(path, [(args.directory/"control.tif", b) for b in (1,2)], names)
                    assert not any(c["mask_differences"] or c["value_differences"] for c in checks)
                    if i:
                        times.append(elapsed)
                        events = meter.events[start:]
                        trials.append([len(events),sum(e[2] for e in events),sum(e[3] for e in events)])
                records["bands"] = dict(observations=[t.id for t in targets],file=path.name,
                    sha256=digest(path), bands=checks, trials=trials, median_seconds=round(median(times),3))
                print(json.dumps(records["bands"]),flush=True)
            if "dates" in args.cases:
                manifest, files = series_inputs(args.directory)
                with serve_sources([manifest,*files]) as requests:
                    peer = conn.selected["resources"]
                    urn = peer.capabilities["serviceName"] + ":staging:pythonparity:datedelevation"
                    ns = PREFIX + ".datedelevation"
                    tg = temporal_geometry(grid)
                    existing = lookup(client, urn, "RESOURCE")
                    if existing is None:
                        params = deepcopy(grid.to_wire()["dimensions"][0]["parameters"])
                        params["delegate"] = {"collection": COLLECTION, "asset": "data", "interpolation": "nearest"}
                        add(client,"RESOURCE",urn,{"urn":urn,"localName":"datedelevation","serviceId":peer.service_id,
                            "version":{"major":1,"minor":0,"build":0},"adapterType":"stac","type":"NUMBER",
                            "geometry":tg.to_wire(),"localProjectName":PROJECT,"parameters":params,"localFiles":[]})
                        existing = lookup(client, urn, "RESOURCE")
                    assert existing and existing["localProjectName"]==PROJECT
                    assert existing["parameters"]["delegate"]["collection"]==COLLECTION
                    define(client, ns, urn, True)
                    result = records["dates"] = dict(source_requests=requests, selections=[])
                    try:
                        began = time.monotonic()
                        target = observe(client, stack, tg, ns)
                        result["observe_seconds"] = round(time.monotonic() - began, 3)
                        result["observe_source_requests"] = list(requests)
                        result["observation"] = target.id
                        for i in (0,1,0):
                            began = time.monotonic()
                            first_request, first_source = len(meter.events), len(requests)
                            start = START+i*DAY
                            selector = ScanSlice("TEMPORAL_TRANSITION",f"{start}-{start+DAY}",start,start+DAY)
                            path = args.output / ("selected-"+NAMES[i]+".tif")
                            target.export_to_file(path,media_type="image/tiff;application=geotiff",
                                                  slice=selector,overwrite=True,max_bytes=4194304)
                            check = compare(path, [(files[i],1)], None)[0]
                            with rasterio.open(files[0]) as first, rasterio.open(files[1]) as last, rasterio.open(path) as output:
                                a, b = first.read(1,masked=True), last.read(1,masked=True)
                                mosaic = np.ma.where(np.ma.getmaskarray(b), a, b)
                                actual = output.read(1,masked=True)
                                check["matches_full_period_mosaic"] = bool(
                                    np.array_equal(np.ma.getmaskarray(actual),np.ma.getmaskarray(mosaic))
                                    and np.array_equal(actual.compressed(),mosaic.compressed()))
                            sample = target.fetch_data(range(20),curve="D2_XY",slice=selector)
                            assert sample.units == check["unit"]
                            values = sample.values
                            with rasterio.open(files[i]) as ds:
                                expected = ds.read(1,masked=True)[::-1,:].T.flatten()
                                check["point_differences"] = sum((v is not None if np.ma.is_masked(e)
                                    else v is None or float(v)!=float(e)) for v,e in zip(values,expected,strict=True))
                            events = meter.events[first_request:]
                            result["selections"].append(dict(date=NAMES[i], seconds=round(time.monotonic()-began, 3),
                                requests=len(events), response_bytes=sum(e[3] for e in events),
                                source_requests=requests[first_source:], **check))
                        if args.check_boundaries:
                            boundaries = result["midnight"] = []
                            midnight = START + DAY
                            for instant, source in ((midnight - 1, files[0]), (midnight, files[1])):
                                interval = ScanSlice("TEMPORAL_TRANSITION", f"{instant}-{instant+1}", instant, instant+1)
                                sample = target.fetch_data([0], curve="D2_XY", slice=interval)
                                with rasterio.open(source) as src:
                                    expected = float(src.read(1)[-1, 0])
                                assert float(sample.values[0]) == expected and sample.units == "m"
                                boundaries.append(dict(start_ms=instant, source=source.name, metres=expected))
                        if args.selected_stack and all(
                            not any(row[key] for key in ("point_differences", "mask_differences", "value_differences"))
                            for row in result["selections"]
                        ):
                            selected_bands = []
                            for index, name in enumerate(NAMES):
                                start = START + index * DAY
                                selector = ScanSlice("TEMPORAL_TRANSITION", f"{start}-{start+DAY}", start, start+DAY)
                                selected_bands.append(RasterExportBand(name, target, selector))
                            output = args.output / "selected-dates.tif"
                            export_raster_stack(output, selected_bands, overwrite=True, max_bytes=4194304)
                            stacked = compare(output, [(path, 1) for path in files], NAMES)
                            assert all(not (r["value_differences"] or r["mask_differences"]) for r in stacked)
                            result["selected_stack"] = dict(sha256=digest(output), bands=stacked)
                    except Exception as exc:
                        result["error"] = client.transport.redact(str(exc)).splitlines()[0][:500]
                    bounded = result["bounded"] = []
                    date_bands = []
                    for i in (0,1):
                        wire = deepcopy(tg.to_wire())
                        start = START+i*DAY
                        dim = wire["dimensions"][0]
                        dim["shape"] = [2]
                        dim["parameters"]["delegate"].update(tstart=start,tend=start+DAY)
                        observation = observe(client, stack, GeometryImpl.from_wire(wire), ns)
                        selector = ScanSlice("TEMPORAL_TRANSITION",f"{start}-{start+DAY}",start,start+DAY)
                        path = args.output / ("bounded-"+NAMES[i]+".tif")
                        observation.export_to_file(path,media_type="image/tiff;application=geotiff",
                                                   slice=selector,overwrite=True,max_bytes=4194304)
                        check = compare(path, [(files[i],1)], None)[0]
                        values = observation.fetch_data(range(20),curve="D2_XY",slice=selector).values
                        with rasterio.open(files[i]) as ds:
                            expected = ds.read(1,masked=True)[::-1,:].T.flatten()
                        check["point_differences"] = sum((v is not None if np.ma.is_masked(e)
                            else v is None or float(v)!=float(e)) for v,e in zip(values,expected,strict=True))
                        bounded.append(dict(date=NAMES[i],observation=observation.id,**check))
                        date_bands.append(RasterExportBand(NAMES[i], observation, selector))
                    date_file = args.output / "staging-dates.tif"
                    export_raster_stack(date_file, date_bands, overwrite=True, max_bytes=4194304)
                    result["date_stack"] = compare(date_file, [(p,1) for p in files], NAMES)
                    assert not any(c["mask_differences"] or c["value_differences"] for c in result["date_stack"])
                    print(json.dumps(result),flush=True)
    (args.output/"series-results.json").write_text(json.dumps(records,indent=2), encoding="utf-8")
    dated = records.get("dates", {})
    if any(row["source_requests"] for row in dated.get("selections", [])):
        raise AssertionError("Reading a committed slice contacted the STAC source")
    return "error" in dated or any(r["point_differences"] or r["mask_differences"] or r["value_differences"]
                                 for r in dated.get("selections",[])+dated.get("bounded",[]))


if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory",type=Path)
    parser.add_argument("output",type=Path)
    parser.add_argument("--check-boundaries", action="store_true", help="Check both sides of UTC midnight")
    parser.add_argument("--selected-stack", action="store_true", help="Also combine verified slices of one observation")
    parser.add_argument("--cases",nargs="+",choices=("bands","dates"),default=("bands","dates"))
    raise SystemExit(run(parser.parse_args()))
