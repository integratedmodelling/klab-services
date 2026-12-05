"""Opt-in application smoke test on an existing authorized context."""
import os

import pytest

from klab_client import Client


@pytest.mark.live
def test_four_services_and_existing_twin():
    context_id = os.environ["KLAB_TEST_CONTEXT"]
    definition = os.environ["KLAB_TEST_OBSERVABLE"]
    with Client.from_env() as client:
        check_deployment(client, context_id, definition)


def check_deployment(client, context_id, definition):
    for service in (client.runtime, client.reasoner, client.resources, client.resolver):
        assert service.capabilities().service_id
    context = client.attach_context(context_id)
    assert context.digital_twin.id == context_id
    assert client.reasoner.resolve_observable(definition, context).get_semantics().urn
    page = context.observations(limit=1)
    assert len(page.items) <= 1
    if page.items:
        assert context.digital_twin.knowledge_graph.neighbors(page.items[0]).context.context_id == context_id
