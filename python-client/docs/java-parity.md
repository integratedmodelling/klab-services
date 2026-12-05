# Java client parity and completion plan

## Where Python is usable today

Use the SDK for a Python application or notebook that connects to explicitly
configured k.LAB services. It can select providers, create or attach scopes, resolve
semantics, request a plan, submit and monitor an observation, inspect recorded
graph evidence, and read or export supported results. These paths send service
requests. The former scaffold's locally fabricated resolution and submission
results have been removed.

The integrated wheel passed offline, loopback HTTP, Java serialization and independent
simulator checks, including a 400-cell observation and recovery after a simulator restart.
On 5 December 2026 the installed Python wheel and the native Java client also
submitted the same modeled count to one authorized twin on distribution
`202612051034`. Both read all four cells and matched the input collection's
child count. Python performed the Engine certificate exchange and recovered from
a cold Runtime scope advertisement. Subsequent staging runs qualified native
table reads and source-backed elevation reads. On normal distribution
`202612051251` with geospatial component `98dc46e`, standalone GeoTIFFs also
preserved the source grid, valid values, metre band unit and missing-cell mask.
[Stage 1 comparison](stage-one.md) · [Stage 2 results](stage-two.md)

## Coverage by Java abstraction

The Java reference is `develop` at `1c9e1e73f`. **Client** denotes implemented
Python behavior with local/HTTP contract coverage. **Partial** identifies the
usable subset of a broader Java abstraction. **Reference** identifies an optional
protocol verified against fixtures or a simulator. A matching provider and operating
environment determine which operations will work in a deployment.

| Java surface | Python equivalents and usable behavior | Remaining work |
|---|---|---|
| Engine and authentication | **Partial.** `Engine` / `Connection`, credential providers, service references, selection, identity checks, peer advertisement, readiness, renewal and local shutdown | Java also boots, stops and installs local services, manages certificates for multiple users, and selects a software distribution. Python needs an agreed boundary for process/distribution management and support for managing multiple authenticated users |
| Modeler | **Partial.** `Modeler` / `ModelerImpl` track the selected user, session and context. `observe()` submits via that context. `Authoring` exposes a subset of project/document work | Default-context policy, navigator, workspace synchronization, service lifecycle, distribution UI, document editing events and full administration |
| Scope hierarchy | **Partial.** `UserScope`, `SessionScope`, `ContextScope` describe scope levels. Remote `Session` and `Context` implement their respective interfaces. `Scope(id)` carries an explicit wire ID. Focus, observer, relationship endpoints, create, attach and release are available | The Java reactive channel, service-side scopes, scope manager, scheduler, full constraint set, distributed scope reconstruction and automatic event dispatch have no general Python equivalent. Server-owned scopes remain server responsibilities |
| Reasoner, Concept, Observable | **Client, partial API.** Semantic resolution, parent/child, pairwise checks, authority search and typed DTOs with original metadata | Full Java semantic operators, builders, worldview explorer, concretization, admission and revision-aware reasoning. Local edits to DTOs cannot establish semantic authority |
| Resources service and knowledge assets | **Client, partial API.** Class-specific list/retrieve/resolve, model/resource inspection, codelist retrieval, project manifest projection, previews, limited authoring, import and binary contextualization | Complete workspace/admin/schema/language APIs, edit-lock interoperability, publication lifecycle and tests of model-candidate discovery against the maintained Resources provider |
| Resolver and Dataflow | **Client, partial API.** Plan a request, submit resource observations, inspect a returned dataflow mapping or chart | Rich Java actuator/dataflow traversal and serialization, strategy and ranking diagnostics. `encode_dataflow` explicitly reports unsupported |
| Runtime service, Observation, Geometry | **Client, partial API.** Typed requests, constrained observation, Runtime jobs, geometry and observation DTOs, native point reads, selected export and typed native table reads | Full scale/time/geometry algebra, scheduler, named table submission from Python, service-side mutations and executable observation strategies |
| DigitalTwin and KnowledgeGraph | **Partial.** `context.digital_twin`, `KnowledgeGraph`, observation pages, structured queries, bounded neighbor pages, local projections, cached commit inspection, provenance and execution evidence | Java's `ClientDigitalTwin` and `ClientKnowledgeGraph` ingest transitions, recover history, maintain semantic revisions and provide a broader typed asset/query interface. Python needs a verified transition model, graph recovery and matching lifecycle semantics |
| Jobs, notifications, agents | **Client, partial API.** Sync/async poll, wait, cancel, handles, bounded live activity subscription, deferred agent registration, AMQP commands and status decoding | Reattachment and queue discovery across restart, native agent lookup by context or observation, broker revocation, incarnation checks and confirmed disposal on current Java |
| Storage and scientific adapters | **Client, partial API.** Source-checked USGS and daily STAC reads and exports, source-declared raster labels and masks, native keyed GeoTIFF display labels, filtered count member receipts, polygon export, streamed files, raster/vector/table adapters and offline snapshots | Time discovery across model types, file-only semantic identifiers for keyed classes, server-side multiband export and bounded large remote scans |
| Sharing, replay, drafts, dependencies and federation | **Reference** for durable cursors, conditional publication, explicit collaborator grants, execution explanations, leased blocks, managed behaviors and copied composition. Selected-provider routing is implemented | Adopt and version the provider contracts, agree authority and revision semantics, and run independent native acceptance per feature. Cross-runtime migration and transparent failover remain open |
| Python computation worker and service simulator | Separate Dobbes packages supporting the reference environment. Neither is required to install or import the SDK | Decide deployment and maintenance ownership before integrating a worker into a Java service distribution |

Source anchors include the [Java Engine](https://github.com/integratedmodelling/klab-services/blob/1c9e1e73ff09f80971df00f3480922217f625b8d/klab.core.api/src/main/java/org/integratedmodelling/klab/api/engine/Engine.java),
[Modeler](https://github.com/integratedmodelling/klab-services/blob/1c9e1e73ff09f80971df00f3480922217f625b8d/klab.core.api/src/main/java/org/integratedmodelling/klab/api/view/modeler/Modeler.java),
[scope hierarchy](https://github.com/integratedmodelling/klab-services/tree/1c9e1e73ff09f80971df00f3480922217f625b8d/klab.core.api/src/main/java/org/integratedmodelling/klab/api/scope),
[service routes](https://github.com/integratedmodelling/klab-services/blob/1c9e1e73ff09f80971df00f3480922217f625b8d/klab.core.api/src/main/java/org/integratedmodelling/klab/api/ServicesAPI.java),
[client digital twin and graph](https://github.com/integratedmodelling/klab-services/tree/1c9e1e73ff09f80971df00f3480922217f625b8d/klab.core.common/src/main/java/org/integratedmodelling/common/services/client/digitaltwin),
and [native table result](https://github.com/integratedmodelling/klab-services/blob/1c9e1e73ff09f80971df00f3480922217f625b8d/klab.core.api/src/main/java/org/integratedmodelling/klab/api/data/table/ObservationTableResult.java).

## Staged completion plan

Stage 1 passed for the pinned distribution, including mixed-provider reconnect
and the agreed anonymous denial. A separate signed-in account remains available
as a future access-control check. [Qualification record](stage-one.md)

Stage 2 verified source-aligned elevation values, two native raster bands, point
missingness, a polygon and a committed Java table. The normal distribution
qualified the Resources catalog fix. The updated exporter passed the unit and
NoData checks on the same build. Ordered multiband export and independently date-bounded observations matched
their sources. On `develop/202612051343`, the same observation also returned the
correct daily values, units and different masks in a day-one/day-two/day-one sequence
for a direct numeric STAC model. Source-authored raster labels, valid zeroes, missing
cells and the exact members behind a filtered region count also passed. On
`develop/202612051422`, Python read both worldview-backed class labels from the
GeoTIFF alone and recovered every source code and masked cell using the source
legend. Point reads supplied the full concept URNs. File-only semantic identity,
larger partitioned grids and broader model coverage remain open.
[Scientific qualification and completion criteria](stage-two.md)

| Stage | Work | Evidence required to close |
|---|---|---|
| 1. Qualify an application on current Java | Pin the build and service IDs, worldview, model project, geospatial component and an operator-issued identity. Run the deployment smoke in the integration guide. Exercise the same observation with Java and the installed Python wheel. Cover the cold reconnect advertisement handshake (`klab-scope-advertisement`) and mixed local/remote providers | Both clients attach the same authorized twin, select the same observable/model and produce the same geometry, units and expected values. Check denial to a second identity, explicit cleanup, request counts and payload bytes |
| 2. Establish reliable scientific access | Re-run the historical USGS DEM null-scanner and native GeoTIFF unit cases on that tuple. Add Python's native table-job decoder, handling nested rows, columns, revision evidence and missing values. Run actual temporal, categorical, multiband and vector examples | Compare exports and bounded reads with independent source values, units, masks, slice and coordinate order. Include a large value, a valid zero and a missing cell. Record request/byte budgets and three warm trials |
| 3. Complete monitoring and recovery | Map current Java transitions and agent lookup to scoped Python readers. Verify broker authorization, lost delivery, restart, job retention and principal changes. Define which context and event state can be resumed | Two clients observe the same authorized changes. Disconnect one, restart the Runtime, then recover original objects or report expiry. No unauthorized reads, replayed submissions or stale currentness claims |
| 4. Close service and authoring gaps | Inventory remaining Java client methods with their owning service. Prioritize project locks, source validation/publication, worldview/concretization and model/strategy inspection. Test stale edits, conflict and rollback. Specify supported Engine/Modeler local lifecycle operations | An application creates and updates owned source, validates and publishes, then resolves the new version after restart. Unchanged input reuses eligible validation. Each supported method has a wire fixture and native acceptance case |
| 5. Promote optional protocols and release | Agree server contracts for revision leases, replay, grants, worker jobs and federation individually. Publish a supported Python/service/version matrix and wheels only for qualified combinations | Each promoted feature has an advertised protocol, success and refusal tests, authority/expiry coverage and an independent installed-client run. Keep unqualified protocols opt-in |

The older handoff tracks some problems against specific October/November builds.
For example, current Java has a model-candidate route and a native table-read route.
Route availability alone does not establish a matching DTO, provider advertisement
or scientific result. Re-test those cases on the chosen distribution before
classifying them as fixed or filing a new server issue. [Consolidated gap records](https://github.com/integratedmodelling/klab-services/blob/a36784562a81baf7775250fb409045f33df3383c/docs/java-service-contract-gaps/gaps.yaml)
