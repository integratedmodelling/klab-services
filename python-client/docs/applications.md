# Using k.LAB from a Python application

## Install and configure

Install the checkout with `python -m pip install ./python-client`. The core requires
Python 3.11+ and HTTPX. Install extras for the operations your application uses, for
example `python -m pip install "./python-client[analysis,tabular]"`. Use `analysis`
for NumPy, rasterio and xarray, `tabular` for pandas, `vector` for GeoPandas and
Shapely, and `events` for AMQP. The notebook plotting example uses
`[analysis,notebook]`. Scripts and packaged applications import `klab_client`.

Ask the deployment operator for the service base URLs (including any path prefix),
credentials valid at each URL, the existing provenance agent name, and a context
and observable you may use. A service ID is the UUID reported by capabilities.
Keep tokens and private certificates outside source control.

| Environment variable for `Client.from_env()` and `AsyncClient.from_env()` | Purpose |
|---|---|
| `KLAB_RUNTIME_URL`, `KLAB_RUNTIME_TOKEN` | Runtime base URL and its issued Authorization header value |
| `KLAB_REASONER_URL`, `KLAB_REASONER_TOKEN` | Resolve textual semantic definitions |
| `KLAB_RESOURCES_URL`, `KLAB_RESOURCES_TOKEN` | Inspect and author knowledge assets |
| `KLAB_RESOLVER_URL`, `KLAB_RESOLVER_TOKEN` | Request a resolution plan |
| `KLAB_AGENT_NAME` | Existing provenance agent for Runtime submissions |
| `KLAB_RUNTIME_SERVICE_ID` | Pin the home Runtime for peer calls, joins, graphs and saved handles |
| `KLAB_SERVICE_IDS` | Comma-separated peer IDs when the federation has already been initialized |
| `KLAB_TIMEOUT`, `KLAB_POLL_INTERVAL`, `KLAB_CA_BUNDLE` | Request timeout and polling interval in seconds, and optional CA file |

Direct construction makes no requests. Use it with a preconfigured federation or call
`client.initialize_user_scope()` explicitly to advertise configured peer services.
For a fresh connection, service selection, or a mix of local and remote peers, use
the Engine workflow below. Service-side permissions control what each identity can do.

## Connect with the Engine

`Engine` is the public Java-facing name for `Connection`. Construction acquires
credentials, probes configured providers and initializes selected peers by default.
This example reads the four URL/token pairs from the environment. The operator's
principal identifies the issued tokens.

```python
import os
from klab_client import ConnectionIdentity, DeploymentProfile, Engine, IssuedTokenProvider

services = ("runtime", "reasoner", "resources", "resolver")
urls = {kind: os.environ[f"KLAB_{kind.upper()}_URL"] for kind in services}
refs = {kind: f"env:KLAB_{kind.upper()}_TOKEN" for kind in services}
profile = DeploymentProfile.from_urls("application", urls, credential_refs=refs)
identity = ConnectionIdentity(os.environ["KLAB_AGENT_NAME"])
provider = IssuedTokenProvider.from_env(profile, identity)

with Engine(profile, credentials=provider) as engine:
    engine.wait_ready(timeout=30)
    for entry in engine.catalog.summary():
        print(entry["type"], entry["service_id"], entry["operational"])
    client = engine.client
    contexts = client.runtime.get_context_info()
```

Use `engine.refresh()` for a new status sample and `engine.renew()` for explicit
credential renewal. Configure `choices` on a profile when multiple providers of
one type are eligible. For an ENGINE certificate, configure the trusted Hub URL and
pass `HubCertificateProvider(certificate_path)` instead. The CLI example supports
both providers. [Connection example](../examples/connect.py)

### Sign in to the local four-service distribution

Use the same ENGINE certificate and issuing hub as the Java Engine. The hub
issues the user token. Set `local_services_dir` to also send the matching
`server-key` to each explicitly selected Java loopback URL.

```python
from pathlib import Path
from klab_client import DeploymentProfile, Engine, HubCertificateProvider
from klab_client.credentials import LOCAL_SERVICE_URLS

home = Path.home() / ".klab"
profile = DeploymentProfile.from_urls(
    "local distribution", LOCAL_SERVICE_URLS,
    hub_url="https://integratedmodelling.org/hub",
)
credentials = HubCertificateProvider(home / "klab.cert", local_services_dir=home / "services")
with Engine(profile, credentials=credentials) as engine:
    engine.wait_ready(timeout=30)
    print(engine.identity.principal, engine.selected["runtime"].service_id)
```

Set `hub_url` to the certificate's `klab.partner.hub` if yours has another
issuer. For a remote provider, put its advertised HTTPS URL in the profile.
The connection binds the issued token to selected, trusted service URLs. Only
the four standard numeric loopback URL, port and path combinations can receive a
local key. The connection handles renewal and keeps credentials out of saved
context handles. A rejected or expired certificate raises an authentication error.

## Observe in a context

The example uses a previously initialized federation. Set `KLAB_TEST_CONTEXT` to an
authorized root ID of the form `session.context` and `KLAB_TEST_OBSERVABLE` to a
definition supported by its worldview. Choose a context with the geometry, observer
and models needed by the observable. Submitting creates work at the Runtime.

```python
import os
from klab_client import Client, ModelerImpl, save_handle
from klab_client.errors import WaitTimeout

with Client.from_env() as client:
    client.runtime.capabilities()  # Learn the Runtime ID before making handles.
    context = client.attach_context(os.environ["KLAB_TEST_CONTEXT"])
    observable = client.reasoner.resolve_observable(os.environ["KLAB_TEST_OBSERVABLE"])
    modeler = ModelerImpl()
    modeler.open_context(context)
    job = modeler.observe(observable)
    save_handle(job, "observation-job.json")  # Choose a fresh path for each job.
    try:
        observation = job.result(timeout=120)
    except WaitTimeout:
        print("Still pending", job.id)
    else:
        print(observation.id, observation.get_urn(), observation.units)
        save_handle(observation, "observation.json")
```

A resolved observable can be submitted directly. Passing definition text to
`context.observe()` first asks the Reasoner to resolve it. Use
`context.resolve(...).result(timeout=...)` to inspect the Resolver's dataflow
without executing the plan. A resolution plan and a committed observation answer
different questions.

To create owned work, call `session = client.create_session(name="survey")` and
`context = session.create_context(name="field")`. Supply `ContextOptions` for
persistence or grid alignment. Use `ObservationRequest` with `RectangularGeometry`
for a square-cell EPSG:3857 rectangle, and `ObservationOptions` for scenarios,
project, namespace or observer. For example, on a deployment with the corresponding
geography models:

```python
from klab_client import ObservationRequest, RectangularGeometry

region = context.observe(ObservationRequest(
    "earth:Region",
    geometry=RectangularGeometry(200000, 200500, 6000000, 6000400, 5, 4),
)).result(timeout=120)
field = context.within(region)
elevation = field.observe("geography:Elevation in m").result(timeout=120)
```

`within()` selects a persisted observation in the same context.
`between(source, target)` selects persisted relationship endpoints. The root ID and
selected scope token serve different purposes. `context.id` identifies the twin,
and `context.get_context_id()` carries focus and observer information.

Closing the client releases local transports. To dispose of remote work that your
application owns, call `context.release()` and `session.release()` explicitly and
check their Boolean acknowledgements. Releasing a focused view targets its root.
Keep owned scopes alive when a later process must resume them.

## Monitor and resume

`job.status()` polls once. `job.result(timeout=...)` polls and decodes the finished
result. A successful `job.cancel()` acknowledges a cancellation request. The terminal
status establishes the final outcome. A local timeout leaves the job resumable.

```python
from klab_client import Client, load_handle

with Client.from_env() as client:
    job = client.restore_handle(load_handle("observation-job.json"))
    print(job.status().status)
    observation = job.result(timeout=60)
```

A handle carries the home Runtime, scope selection and service/object IDs. Restoration
checks the current binding and access. An expired job, removed context, or changed
identity can prevent restoration. Use `SubmissionOutcomeUnknown` to distinguish a
lost mutation acknowledgement from a refused request. Reconcile at the original
service before submitting again. For a known job, retain its handle across retries.

| Failure | Application response |
|---|---|
| `ConfigurationError`, `ServiceSelectionError`, `ReadinessError` | Check the profile, chosen service and readiness before sending work |
| `AuthenticationError`, `AuthorizationError` | Verify credential validity and resource or context access with the operator |
| `MissingAssetError`, `UnsupportedOperationError` | Check the worldview, requested identity, server version and advertised feature |
| `JobFailedError`, `JobCancelledError`, `JobUnavailableError` | Record the job ID and reported outcome. Inspect available evidence or context state |
| `ProtocolError`, `TransportError` | Retain service identity and sanitized diagnostics. Check version and reachability |

Errors are available from `klab_client.errors`, service selection and readiness errors
also from `klab_client`. Catch specific errors before their base class.

## Use asyncio and notebooks

```python
import os
from klab_client import AsyncClient

async def observe(context_id, definition):
    async with AsyncClient.from_env() as client:
        await client.runtime.capabilities()
        context = await client.attach_context(context_id)
        job = await context.observe(definition)
        return await job.result(timeout=120)
```

Use `await observe(...)` in a notebook or `asyncio.run(observe(...))` in a script.
The matching async service, export and graph methods use native async HTTP.
`context.within()`, reading an ID, and constructing a graph view remain local.
Closing an async client or cancelling a waiting Python task leaves remote disposition
to the application. Engine discovery and AMQP consumption use synchronous interfaces.
[Runnable asyncio example](../examples/async_observe.py)
