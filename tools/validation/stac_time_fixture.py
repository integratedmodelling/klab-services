"""Run StacTimeLiveCheck with a private, in-memory STAC catalog. Requires numpy and rasterio."""
import json
import subprocess
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import numpy as np
from rasterio.io import MemoryFile
from rasterio.transform import from_bounds


def catalog():
    files = {}
    bounds = [10, 20, 12, 22]
    for name, days in {"primary": {1: 11, 2: 12, 4: 14}, "fallback": {3: 23, 5: 25}}.items():
        links = []
        for day, value in days.items():
            links.append({"rel": "item", "href": f"{day}.json"})
            item = {"type": "Feature", "stac_version": "1.0.0", "collection": name,
                    "id": str(day), "bbox": bounds, "links": [],
                    "geometry": {"type": "Polygon", "coordinates": [
                        [[10, 20], [12, 20], [12, 22], [10, 22], [10, 20]]]},
                    "properties": {"datetime": f"2025-01-{day:02d}T00:00:00Z"},
                    "assets": {"data": {"type": "image/tiff", "href": f"{day}.tif"}}}
            files[f"/{name}/{day}.json"] = json.dumps(item).encode()
            with MemoryFile() as raster:
                with raster.open(driver="GTiff", width=16, height=16, count=1, dtype="float32",
                                 crs="EPSG:4326", transform=from_bounds(*bounds, 16, 16)) as dst:
                    dst.write(np.full((16, 16), value, dtype=np.float32), 1)
                files[f"/{name}/{day}.tif"] = raster.read()
        collection = {"type": "Collection", "id": name, "links": links, "stac_version": "1.0.0",
                      "description": "Daily regression fixture", "license": "CC0-1.0",
                      "item_assets": {"data": {"type": "image/tiff"}},
                      "extent": {"spatial": {"bbox": [bounds]},
                                 "temporal": {"interval": [["2025-01-01T00:00:00Z", None]]}}}
        files[f"/{name}/collection.json"] = json.dumps(collection).encode()
    return files


if __name__ == "__main__":
    files = catalog()
    reads = {"publication": [], "logical": [], "physical": [], "gap": []}
    phase = "publication"

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            global phase
            if self.path.startswith("/check/") and self.path[7:] in reads:
                phase = self.path[7:]
                body = b"1"
            elif self.path in files:
                reads[phase].append(self.path)
                body = files[self.path]
            else:
                self.send_error(404)
                return
            self.send_response(200)
            self.send_header("Content-Type", "image/tiff" if self.path.endswith(".tif") else "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

    with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        runner = Path(__file__).with_name("StacTimeLiveCheck.java")
        result = subprocess.run(["java", "-Xmx1g", "-cp", str(Path(sys.argv[1]) / "*"),
                                 str(runner), f"http://127.0.0.1:{server.server_port}"])
        server.shutdown()
        if result.returncode:
            sys.exit(result.returncode)
        for case, paths in reads.items():
            images = [path for path in paths if path.endswith(".tif")]
            print(f"{case}: {len(paths) - len(images)} metadata and {len(images)} raster requests")
            if case in ("publication", "gap") and images:
                sys.exit(f"Unexpected raster reads during {case}")
            if case == "gap" and "/primary/4.json" not in paths:
                sys.exit("Incomplete coverage was not checked against the primary collection")
        print("STAC live check passed")
