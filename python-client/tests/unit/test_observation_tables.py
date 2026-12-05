import asyncio
from copy import deepcopy
import json

import httpx
import pytest

from klab_client import AsyncClient, AsyncContext, Client, Context, ObservationTableResult
from klab_client.errors import ProtocolError, InvalidRequestError

CTX = "session.context"
SLICE = {"type": "INPUT_CHANGE", "key": "commit-7", "start": 0, "end": 0, "untimed": True}


def header(key, children=()):
    return dict(key=key, title=key, subtitle="", total=False,
                span=sum(h["span"] for h in children) or 1, children=list(children))


def snapshot():
    cells = []
    statuses = ("VALUE", "EMPTY", "NO_DATA", "UNDEFINED")
    for i, status in enumerate(statuses):
        scalar = dict(status=status, unit="m", valid=int(i == 0), eligible=1,
                      integerValue=2**63 - 1 if i == 0 else None)
        cells.append(dict(row=i//2, column=i%2, field="elevation", scalar=scalar))
    nested = dict(title="nested", subtitle="", rows=[header("all", [header("a"), header("b")])],
                  columns=[header("measure", [header("low"), header("high")])], cells=cells)
    root = dict(title="coverage", subtitle="", rows=[header("r")], columns=[header("c")],
                cells=[dict(row=0, column=0, field="data", table=nested)])
    return dict(version=1, contextId=CTX, definition="ns.table", locations=4, validLocations=1,
                sourceId=10, sourceRevision="revision A", slice=SLICE, root=root, planId=13,
                definitionRevision="definition B", inputs=[dict(aliases=["source"], observable="height",
                observationId=10, revision="revision A", slice=SLICE, geometry="S2(2,2)")])


def verify(result):
    nested = result.root.cells[0].table
    assert [r.key for r in nested.rows[0].children] == ["a", "b"]
    assert [c.scalar.value for c in nested.cells] == [2**63-1, None, None, None]
    assert [c.scalar.status for c in nested.cells] == ["VALUE", "EMPTY", "NO_DATA", "UNDEFINED"]
    assert result.inputs[0].slice.to_wire() == SLICE and result.inputs[0].observation_id == result.source_id
    assert result.definition_revision == "definition B" and result.inputs[0].revision == "revision A"


@pytest.mark.parametrize("async_mode", [False, True])
def test_native_table_job(async_mode):
    calls = []

    def serve(request):
        calls.append(request.url.path)
        assert request.headers["klab-scope"] == CTX + ".8"
        assert request.headers["klab-service"] == "runtime-id"
        if len(calls) == 1:
            assert request.method == "POST" and json.loads(request.content) == 42
            return httpx.Response(200, json=27)
        if len(calls) == 2:
            return httpx.Response(200, json={"status": "FINISHED"})
        assert request.headers["Accept-Encoding"] == "identity"
        return httpx.Response(200, json=snapshot())

    kwargs = dict(runtime_service_id="runtime-id", http_transport=httpx.MockTransport(serve))
    cfg = {"id": CTX, "serviceId": "runtime-id"}

    async def scenario():
        async with AsyncClient("https://runtime.invalid", **kwargs) as client:
            focus = AsyncContext(client, cfg).within(8)
            with pytest.raises(InvalidRequestError):
                await focus.read_table(-1)
            job = await focus.read_table(42)
            verify(await job.result())

    if async_mode:
        asyncio.run(scenario())
    else:
        with Client("https://runtime.invalid", **kwargs) as client:
            focus = Context(client, cfg).within(8)
            with pytest.raises(InvalidRequestError):
                focus.read_table(True)
            verify(focus.read_table(42).result())
    assert calls == ["/api/v1/observation/table", "/jobs/status/27", "/jobs/retrieve/27"]


@pytest.mark.parametrize("field,value", [
    ("contextId", "another.context"), ("planId", True), ("definitionRevision", None),
    ("inputs", []), ("validLocations", 5), ("version", 2),
])
def test_rejects_wrong_scope_or_revision_evidence(field, value):
    with pytest.raises(ProtocolError):
        ObservationTableResult.from_wire({**snapshot(), field: value}, CTX)


def test_rejects_incomplete_cells_or_inconsistent_missing_value():
    payload = snapshot()
    cells = payload["root"]["cells"][0]["table"]["cells"]
    valid = deepcopy(cells[0])
    cells[0]["scalar"]["status"] = "NO_DATA"
    with pytest.raises(ProtocolError):
        ObservationTableResult.from_wire(payload, CTX)
    cells[0] = valid
    cells.pop(1)
    with pytest.raises(ProtocolError):
        ObservationTableResult.from_wire(payload, CTX)
