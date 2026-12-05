import asyncio
import json

import httpx
import pytest

from klab_client import (
    AsyncClient, AsyncCommitInspector, AsyncContext, Client, CommitInspector,
    ConnectionIdentity, Context, DigitalTwin, Endpoint, Engine, IssuedTokenProvider,
    KnowledgeGraph, ModelerImpl, ObservationRequest, UserScopeImpl, connect,
)
from klab_client.dto import observable_from_wire, observation_from_wire
from klab_client.errors import InvalidRequestError
from test_connection import TOKEN, URL, Wire, profile
from test_graph import setup
from test_provenance import payload


def test_engine_provides_the_selected_service_client():
    wire = Wire()
    provider = IssuedTokenProvider(ConnectionIdentity("scientist"), {URL: TOKEN})
    with connect(profile(), credentials=provider, http_transport=httpx.MockTransport(wire)) as engine:
        assert isinstance(engine, Engine)
        assert engine.wait_ready().entries[0].service_id == "runtime-uuid-1"
        assert engine.client.runtime.capabilities().service_id == "runtime-uuid-1"


def test_modeler_uses_selected_context_and_clears_it_on_user_switch():
    calls = []

    def submit(request):
        assert request.url.path.endswith("/api/v1/submit")
        calls.append(request.headers["klab-scope"])
        return httpx.Response(200, json=7)

    with Client(URL, TOKEN, agent_name="scientist", http_transport=httpx.MockTransport(submit)) as api:
        context = Context(api, {"id": "s.c"}).within(3)
        wire = dict(payload()["observable"], contextualization="MEASURE")
        request = ObservationRequest(observable_from_wire(wire))
        modeler = ModelerImpl()
        modeler.open_context(context)
        assert modeler.observe(request).id == 7
        modeler.open_user(UserScopeImpl("another-user"))
        with pytest.raises(InvalidRequestError):
            modeler.observe(request)
    assert calls == ["s.c.3"]


def test_twin_accessors_cost_no_http_and_graph_reads_one_page():
    api, context, observation, calls = setup(rows=[])
    with api:
        twin = context.digital_twin
        assert isinstance(twin, DigitalTwin) and twin.id == context.id
        assert isinstance(twin.commits, CommitInspector)
        graph = twin.knowledge_graph
        assert isinstance(graph, KnowledgeGraph) and not calls
        assert graph.neighbors(observation).links == ()
        assert [q["resultType"] for q in calls] == ["OBSERVATION", "LINK"]


def test_async_twin_keeps_both_relationship_headers_on_each_read():
    calls = []

    def handle(request):
        calls.append((request.headers["klab-source-observation"], request.headers["klab-target-observation"]))
        kind = json.loads(request.content)["resultType"]
        return httpx.Response(200, json=[payload()] if kind == "OBSERVATION" else [])

    async def run():
        async with AsyncClient(URL, TOKEN, runtime_service_id="home", http_transport=httpx.MockTransport(handle)) as api:
            root = AsyncContext(api, {"id": "s.c"})
            assert isinstance(root.digital_twin.commits, AsyncCommitInspector)
            ctx = root.between(11, 12)
            graph = ctx.digital_twin.knowledge_graph
            item = observation_from_wire(payload(), ctx)
            assert (await graph.neighbors(item)).links == ()

    asyncio.run(run())
    assert calls == [("11", "12")] * 2


@pytest.mark.parametrize("asynchronous", [False, True])
def test_resources_projects_with_slashes_use_native_manifest_projection(asynchronous):
    urn = "https://example.org/projects/test"
    calls = []

    def handle(request):
        assert request.url.path == "/resources/api/v1/retrieve/PROJECT"
        calls.append(dict(request.url.params))
        return httpx.Response(200, json={"urn": urn, "manifest": {"version": "1.0"}})

    options = dict(resources=Endpoint("https://peer.example/resources"), http_transport=httpx.MockTransport(handle))

    async def run():
        async with AsyncClient(URL, **options) as api:
            return await api.resources.retrieve(urn, "PROJECT", manifest_only=True)

    if asynchronous:
        project = asyncio.run(run())
    else:
        with Client(URL, **options) as api:
            project = api.resources.retrieve(urn, "PROJECT", manifest_only=True)
    assert project.raw["manifest"] == {"version": "1.0"}
    assert calls == [{"urn": urn, "manifestOnly": "true"}]
