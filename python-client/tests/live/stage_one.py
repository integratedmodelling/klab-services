"""Run with the installed wheel and KLAB_JAVA_CLASSPATH pointing at distribution jars."""
import json
import os
from pathlib import Path
import subprocess
import time

import httpx
from klab_client import (DeploymentProfile, HubCertificateProvider, ObservationOptions,
                         ObservationRequest, RectangularGeometry, Client, connect)
from klab_client.errors import AuthenticationError, AuthorizationError
from klab_client.credentials import LOCAL_SERVICE_URLS

PROJECT = "klab.staging.vxii"
NAMESPACE = "staging.vxii.test.selection_deterministic"
DEFINITION = "count of (each earth:Region)"


class Measurements(httpx.BaseTransport):
    """Count application body bytes for the small qualification workload; retain no bodies."""
    def __init__(self, http):
        self.http = http
        self.events = []

    def handle_request(self, request):
        response = self.http.handle_request(request)
        try:
            content = b"".join(response.iter_raw())
            self.events.append((request.method, request.url.path, len(request.content), len(content),
                                response.headers.get("klab-scope-advertisement")))
            return httpx.Response(response.status_code, headers=response.headers, stream=httpx.ByteStream(content))
        finally:
            response.close()


def geometry(wire):
    return [(d["type"], d["shape"], d["parameters"]["delegate"])
            for d in wire["dimensions"]]


def native(root, area, count):
    source = Path(__file__).with_name("StageOneObservation.java")
    result = subprocess.run(["java", f"-Duser.home={Path.home()}", "-Djdk.httpclient.HttpClient.log=requests", "-cp",
        os.environ["KLAB_JAVA_CLASSPATH"], str(source), root.id, str(area.id),
        NAMESPACE, PROJECT, DEFINITION, str(count)], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        encoding="utf-8", errors="replace",
        timeout=180)
    if result.returncode:
        # Only the companion's allowlisted marker or compiler diagnostic should be surfaced.
        markers = [line for line in result.stdout.splitlines() if line.startswith("STAGE_FAILURE")
                   or "error:" in line and source.name in line]
        raise RuntimeError(f"Native check failed (exit {result.returncode}): {markers}")
    window = result.stdout.split("STAGE_BEGIN", 1)[1].split("STAGE_END", 1)[0]
    requests = [line for line in window.splitlines() if "REQUEST: " in line]
    print("Java HTTP requests during observation", len(requests))
    return json.loads(next(line.removeprefix("STAGE_RESULT ") for line in result.stdout.splitlines()
                           if line.startswith("STAGE_RESULT ")))


def python_observation(focus, options, meter):
    start = len(meter.events)
    started = time.monotonic()
    target = focus.observe(ObservationRequest(DEFINITION, options=options)).result(timeout=90)
    values = target.fetch_data(range(4), curve="D2_XY").values
    events = meter.events[start:]
    print("Python", target.id, values, "requests", len(events), "body bytes",
          sum(e[2] for e in events), sum(e[3] for e in events),
          "seconds", round(time.monotonic() - started, 3), flush=True)
    return target, values


def check_reconnect(connection, root, meter):
    client = connection.client
    runtime = connection.selected["runtime"]
    short = {"services": [{"id": runtime.service_id, "type": "RUNTIME", "url": runtime.reference.url,
                           "status": runtime.status}], "emailAddress": connection.identity.email, "localFederation": False}
    # Replay the pre-change attach wire request against the already-advertised twin.
    start = len(meter.events)
    baseline = client.transport.request("runtime", "POST", "/api/v1/connect",
        json=client._scope_request({"id": root.id}), ambiguous=True)
    assert baseline["id"] == root.id and len(meter.events[start:]) == 1
    print("Pre-change warm reconnect", meter.events[start:], flush=True)
    try:
        # Simulate the runtime seeing a partial engine topology before a reconnect.
        assert client.transport.request("runtime", "POST", "/notifyUserScope", json=short, ambiguous=True) is True
        start = len(meter.events)
        attached = client.attach_context(root.id)
        cold = meter.events[start:]
        print("Cold reconnect", cold, flush=True)
        assert attached.id == root.id and [e[1].split("/")[-1] for e in cold] == ["connect", "notifyUserScope", "connect"]
        assert cold[0][4] == "required"
        start = len(meter.events)
        assert client.attach_context(root.id).id == root.id
        print("Warm reconnect", meter.events[start:], flush=True)
        assert len(meter.events[start:]) == 1
    finally:
        client.initialize_user_scope(email_address=connection.identity.email)


def check_mixed(connection, root, meter, remote_url):
    urls = {**LOCAL_SERVICE_URLS, "resources": remote_url}
    mixed = DeploymentProfile.from_urls("remote Resources", urls, hub_url=connection.profile.hub_url)
    try:
        # Defer advertisement to exercise a genuine topology change on reconnect.
        with connect(mixed, credentials=connection.provider, initialize=False, http_transport=meter) as other:
            remote = other.selected["resources"]
            assert other.identity.binding == connection.identity.binding
            assert remote.reference.url == remote_url and remote.operational
            manifest = other.client.resources.retrieve("imod", "PROJECT", manifest_only=True,
                                                      max_response_bytes=262144)
            assert manifest.urn == "imod"
            start = len(meter.events)
            assert other.client.attach_context(root.id).id == root.id
            cold = meter.events[start:]
            print("Mixed Resources", remote.service_id, "project", manifest.urn, "reconnect", cold, flush=True)
            # A Java Engine can already have advertised this same hub peer for the owner.
            routes = [e[1].split("/")[-1] for e in cold]
            if cold[0][4] == "required":
                assert routes == ["connect", "notifyUserScope", "connect"]
            else:
                assert routes == ["connect"]
            start = len(meter.events)
            assert other.client.attach_context(root.id).id == root.id
            assert len(meter.events[start:]) == 1
    finally:
        connection.client.initialize_user_scope(email_address=connection.identity.email)


def check_anonymous_denial(root):
    # ServicesAPI.ANONYMOUS_TOKEN; no owner token or server key.
    with Client(LOCAL_SERVICE_URLS["runtime"], "018fc355-c123-7608-be4a-89ea1059c33e") as anonymous:
        try:
            anonymous.attach_context(root.id)
        except (AuthenticationError, AuthorizationError) as error:
            print("Anonymous attach HTTP", error.status_code)
        else:
            raise AssertionError("Anonymous attachment unexpectedly succeeded")


def run():
    home = Path.home() / ".klab"
    profile = DeploymentProfile.from_urls("four local services", LOCAL_SERVICE_URLS,
        hub_url=os.environ["KLAB_HUB_URL"], timeout=60)
    provider = HubCertificateProvider(home / "klab.cert", local_services_dir=home / "services")
    with httpx.HTTPTransport() as pool:
        meter = Measurements(pool)
        with connect(profile, credentials=provider, http_transport=meter) as connection:
            exercise(connection, meter)


def exercise(connection, meter):
    if connection.initialize_peers():
        raise RuntimeError("Services did not acknowledge the owner scope")
    session = connection.client.create_session(name="Python/Java parity")
    try:
        root = session.create_context(name="Stage 1 one-off twin")
        try:
            options = ObservationOptions(namespace=NAMESPACE, project=PROJECT)
            area = root.observe(ObservationRequest("earth:Region", options=options,
                geometry=RectangularGeometry(3600000, 3602000, -800000, -798000, 2, 2))).result(timeout=90)
            focus = root.within(area)
            from test_deployment import check_deployment
            check_deployment(connection.client, root.id, DEFINITION)
            check_reconnect(connection, root, meter)
            for first in ("java", "python", "java", "python"):
                if first == "java":
                    observed = native(root, area, 4)
                target, values = python_observation(focus, options, meter)
                if first == "python":
                    observed = native(root, area, 4)
                print("Java", {k: v for k, v in observed.items() if k != "geometry"}, flush=True)
                assert observed["id"] == target.id and observed["size"] == len(values)
                assert observed["inputChildren"] == [values[0]] and all(v == values[0] for v in values)
                assert NAMESPACE + ".count-of-__each--region__-quantifier" in observed["planUrns"]
                assert observed["twin"] == root.id and observed["observable"] == target.observable.raw["urn"]
                assert observed["unit"] == target.units and geometry(observed["geometry"]) == geometry(target.geometry.raw)
                assert tuple(float(v) for v in observed["values"]) == values and target.raw["resolvedCoverage"] > 0
            remote_url = os.environ.get("KLAB_PARITY_REMOTE_RESOURCES")
            if remote_url:
                check_mixed(connection, root, meter, remote_url)
            check_anonymous_denial(root)
        finally:
            if not root.release():
                raise RuntimeError("Runtime did not acknowledge context release")
    finally:
        if not session.release():
            raise RuntimeError("Runtime did not acknowledge session release")


if __name__ == "__main__":
    run()
