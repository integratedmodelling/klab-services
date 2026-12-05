import os
from pathlib import Path
import subprocess

import httpx
import pytest

from klab_client import Client, Context, Endpoint, ObservationOptions


@pytest.mark.java_wire
def test_java_observable_to_python_submission_to_java_request():
    classpath = os.environ["KLAB_JAVA_CLASSPATH"]
    probe = Path(__file__).parents[1] / "fixtures" / "ClientWireProbe.java"
    command = ["java", "-cp", classpath, str(probe)]
    source = subprocess.run([*command, "observable"], stdout=subprocess.PIPE, check=True, timeout=60)
    calls = []

    def handle(request):
        calls.append(request.url.path)
        if request.url.path == "/api/v1/resolve/observable":
            return httpx.Response(200, content=source.stdout)
        assert request.url.path == "/api/v1/submit"
        assert request.headers["klab-scope"] == "s.c"
        subprocess.run([*command, "decode"], input=request.content, check=True, timeout=60)
        return httpx.Response(200, json=7)

    with Client("https://runtime.invalid", agent_name="wire-probe",
                reasoner=Endpoint("https://reasoner.invalid"), http_transport=httpx.MockTransport(handle)) as api:
        context = Context(api, {"id": "s.c"})
        job = context.observe("probe:Length", options=ObservationOptions(namespace="probe"))
        assert job.id == 7
    assert calls == ["/api/v1/resolve/observable", "/api/v1/submit"]
