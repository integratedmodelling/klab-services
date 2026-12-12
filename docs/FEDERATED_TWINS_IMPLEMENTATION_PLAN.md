# Federated semantic digital twins implementation plan

This document keeps the original two-source rollout and its acceptance gates.
For current limits, additional sources, delegated nested views and cross-twin
computation see the [communication contract](DIGITAL_TWIN_COMMUNICATION.md),
[implementation](FEDERATED_TWINS_IMPLEMENTATION.md) and [operating guide](FEDERATED_TWINS_OPERATIONS.md).

## Composition contract

Given two authorized, independently owned twins A and B, `A.connectReadOnly(B, key)` creates a
third context C on A's Runtime in the caller's session. The client can browse both selections
and reconnect to C by its own ID. On a host configured for scientific execution, `A.connect(B, key)`
also admits a calculation requiring evidence from both sources.
C owns the new observation, its execution, its provenance and its cross-source relationships.
A and B continue to own their original observations, data, schedulers and lifetimes.

Use `A.connectReadOnlyOn(host, B, key)` or `A.connectOn(host, B, key)`
to place C on a separate Runtime. Both A and B can themselves be whole
compositions on distinct hosts with different creators. Each source
[controls its outgoing links and approval of derived results](TWIN_LINK_PERMISSIONS.md).
Each policy can select an account or an issuer-qualified Hub group. The
delegation and replay cursor remain tied to an individual identity.
[Cross-host recovery tests](FEDERATED_TWINS_IMPLEMENTATION.md#independent-federation-hosts)
cover independent publisher checks, overlapping event routes and models that
consume another federation's results. The [event contract](DIGITAL_TWIN_COMMUNICATION.md#where-and-when-a-storm-is-visible)
covers modeled phases, spatial perception and replay through nested watches.

**Status, 12 December 2026.** Source export, independent coordinator placement,
multi-source projection and aligned numeric calculation run on disk-backed Neo4j. Deployment qualification and extensions are listed per stage.

| Stage | Available in this tree | Qualification |
| --- | --- | --- |
| 1. Source export | Authorized, pinned snapshot and transaction-ordered replay | Passed concurrent-writer and consumer restart checks |
| 2. Fixed-host composition | Recoverable C, stable observation IDs, private import, globally ordered graph pages, revocation and deletion | Passed two-store restart, lost reply and concurrent retry checks |
| 3. Scientific execution | The public builder publishes a C-owned scalar observation, activity and numeric revision from two explicit source ports on a shared bearer | Qualify model discovery beyond named inputs, additional layouts and live deployment authorities |
| 4. Following changes | A persisted dependency index and work queue preserve intermediate source transactions and recompute affected results without an Engine | Deploy with the actual Hub and service PKI. Disconnected semantic execution currently requires a co-resident Reasoner |
| 5. Discovery | Certificate-scoped service leases, snapshot, watch and fixed placement on a ZooKeeper quorum | Deployment with the installed Hub and live service certificates |
| 6. Nesting and relocation | Independent fixed hosts can join whole compositions and share original feeds. A separate shared-store profile uses a quorum ticket and a Neo4j writer fence for handoff | Qualify additional executors and their effect sinks before extending relocation to scientific work |

[Provider guide](FEDERATED_TWINS.md) · [Implementation contract](FEDERATED_TWINS_IMPLEMENTATION.md) · [Deployment and operations guide](FEDERATED_TWINS_OPERATIONS.md)

Use the following two-cell fixture throughout delivery. A hydrology twin supplies daily rainfall
depths of `[10, 20]` mm. A land-use twin supplies impervious fractions of `[0.2, 0.5]` on the same
cells. An admitted test model in C multiplies the two inputs and produces `[2, 10]` mm. Both sources
may use the same numeric observation ID. Changing B's second fraction to `0.25` should produce
`[2, 5]` in C. An authorized reader can identify which versions produced either result. Releasing
C leaves both source observations and their histories readable by their owners.

## Where the current implementation fits

| Area | Usable today | Extension or deployment check |
| --- | --- | --- |
| Hosting and scope recovery | `connectReadOnly` creates a third root in the verified caller's session. The opt-in scientific `connect` binds submissions to C's own Runtime and publishes shared numeric revisions. | Qualify additional executors against the persisted grant and restart contract. [Scopes](SCOPES.md) · [Host implementation][runtime] |
| Graph | C assigns stable positive observation IDs per origin and generation. Filtered traversal and ordered source pages share a projection revision. An exact ID lookup can also reopen a C-owned scientific observation after checking its dependencies. | Extend paged traversal to include C-owned activities, outputs and their input links. [Graph contract](KNOWLEDGE_GRAPH.md) · [Query compiler][query-compiler] |
| Commits and notifications | Managed Neo4j commits record exportable header, edge and data-head changes in the writing transaction. C polls that journal and commits its cursor with the complete cut and any pending dependent work. Native temporal transitions and `ContextEventJournal` support behavior recovery. | Add a notification wake-up if polling latency warrants it. Preserve cursor-based recovery when a notification is lost or duplicated. [Source journal][source-journal] · [Twin transaction][twin] · [Event journal][event-journal] |
| Resolution and execution | C admits a named model in the actual observation context, batches port mapping in a retained Reasoner cycle, and uses the Resolver compiler and scalar executor. Publication rechecks pinned inputs and provider consent. | Extend candidate discovery and collective queries to the same authorized view. Additional executors need evidence and recovery tests for their inputs, outputs and effects. [Resolution](RESOLUTION.md) · [Resolver][resolver] · [Runtime compiler][compiled] |
| Storage and recovery | Source Runtimes serve bounded windows from pinned immutable revisions. C stores its numeric output, data head, activity and operation receipt, and reconstructs its queue and port bindings after restart. | Qualify additional storage layouts and providers. A replacement host needs the authoritative graph and the immutable object namespace referenced by its receipts. [Shared storage](BIG_DATA_STORAGE.md#stage-2-recoverable-shared-storage) · [Persistent twins](PERSISTENT_TWINS.md) |
| Service discovery | The Engine propagates caller-specific topology. Opted-in services obtain a CDS route from the trusted Hub or from operator configuration. The directory supports leases, resumable watch, fixed native routes and managed placement. | Qualify Hub bootstrap and service certificates in the deployed federation. [Scope advertisements][advertisements] · [Scope manager][scope-manager] |

## The first client and provider contract

| Operation | Behavior in this tree |
| --- | --- |
| `ClientContextScope.prepareComposition(other, key)` | Produces a version-1 `TwinComposition` from two attached scopes. Each source carries its hosting Runtime ID, context ID, ordered `within` path and optional persisted observer ID. Both selections can be inspected before sending anything. Differing recorded ontology sources fail locally. Missing commitments leave compatibility open for the source checks. |
| `ContextScope.connect(other)` on a client | Generates a UUID for one intent. The overload `connect(other, key)` lets a caller retain the key across an ambiguous outcome. The left client submits the ordered pair under its user scope. The [explicit coordinator API](FEDERATED_TWINS_IMPLEMENTATION.md#http-and-java-entry-points) also allows an independent host. The body contains IDs only. Its provenance identity comes from authentication. |
| `GET /api/v1/twin-compositions/sources/{id}` on the source Runtime | Returns `SourceHeader(version, runtimeId, contextId, worldviewCommitmentFingerprint)` through the host's ordinary configuration access check, including the persisted lookup on a cold host. The fingerprint is nullable. The response is private to the request (`no-store`). A reader can inspect a known source without waking its scheduler or downloading its graph or ontology. |
| `POST /api/v1/twin-compositions` on the selected host | Version 2 serves `connectReadOnly(other, key)`. For three to sixteen inputs use version 4 for read-only access and version 3 for scientific execution. Version 1 serves `connect(other, key)` on a fixed host configured for scientific execution and source delegation. A host without the requested profile returns 501. |
| `TwinComposition.Activated(requestId, runtimeId, contextId)` | A coordinator issuing this receipt promises that C is ready. The client checks the request ID, host and distinct twin identity, then calls the regular `connectContext` on the selected coordinator (A by default) to attach to C. Registration and messaging use the authoritative C descriptor. Neither a source nor an unrelated attachment descriptor can satisfy the request. |

The prototype accepts two distinct source twins, including contexts with equal IDs on different
hosts. It rejects transaction-, deployment- and cycle-bound handles, unresolved focus IDs, paired
relationship selections and unsupported resolution constraints. The normal provenance constraint
is request-local. A service context cannot initiate this client handshake. The HTTP decoder
rejects unknown selection fields. Extending the schema requires a version and tests for each
new selector. C's host can activate the composition once both sources authorize the selections.
[Wire records][wire] · [Scope API][scope-api] ·
[Runtime client][runtime-client] · [Runtime provider contract][runtime-api]

## Identity, visibility and consistency

- **Ownership.** Start with one writer for C and read-only imports. A cross-source model writes
  into a local Runtime transaction in C. An UPDATE, classifier, semantic attribution or agent
  command aimed at an imported asset needs an explicit C-local result or an unsupported-operation
  outcome. Source mutation would require a separately authorized command with its own recovery
  semantics.
- **Lifetime.** Detaching a client releases its local peer. A persistent C retains its own
  subscription intent while detached. Deleting C cancels that intent and releases C's source read
  leases. Never call a source's `releaseContext` as cleanup for a failed or deleted composition.
  Expiry of a temporary template source is a source deletion from C's point of view.
- **Identity.** At enrollment assign a durable twin identity within a federation and a dataset
  generation. Use the existing host/context pair as the fixed-host route. Persist a bijection from
  `(origin twin, generation, asset identity)` to an allocated C-local positive ID. Map source
  roots, parentage, members, observer and relationship endpoints, actuator bindings, data and
  provenance consistently. Keep transaction-local IDs inside their owning attempt. Ordinary
  restart preserves generation. An independent clone or rewind gets a new generation. A move
  between hosts changes placement.
- **Visibility.** Each source owner checks the authenticated principal, its export policy and the
  selected focus/observer. Each viewer of C needs rights to every contributing source required for
  the operation. Listing metadata, reading values, disclosing provenance and computing derivatives
  need explicit permissions. Preserve a restricted dependency as an opaque reference only when
  the source permits that disclosure. Recheck access on reuse, including C's cached or materialized
  outputs. A private C for its creator is the first deployment profile.
- **Consistency.** Pin the committed revisions of A, B and C for a query or execution. Each
  source issues a token for the selected snapshot, its data references and replay boundary.
  Readers get an explainable per-source cut. Independent source clocks cannot establish a global
  transaction. Record freshness per source. An unavailable or expired required input defers or
  fails the operation. Any future stale-read policy must be explicit in the result and provenance.
- **Semantic identity.** Equal observable URNs can describe different bearers, geometries, times
  or observers. Retain all distinct source observations. Require explicit selection or an admitted
  mediation model for ambiguous overlap. Preserve occupied and perceived geometry and the actual
  provenance Agent. Connecting the twins supplies neither a new default observer nor a common grid.

### Worldview composition and authority provenance

`ReasonerService.checkWorldview` now calls `WorldviewSources.discover`. It can combine compatible
Resources views by worldview URN, selecting one provider per project in deterministic precedence
order. Project routing can request worldview headers. The Reasoner can retain an accepted semantic
actor for a resolution cycle. `WorldviewCommitment.fingerprint()` includes the loaded worldview
instance ID and ordered ontology-source hashes. Two independent loads of the same sources can
therefore have different commitment fingerprints. The client can detect differing ontology
sources locally. Compatibility for execution requires the content proof described below. [Worldview assembly][worldviews] ·
[Commitment][commitment] · [Accepted worldview generations](STAGED_WORLDVIEW_VALIDATION.md)

For the first computation require the same committed semantic content for the requested work.
Include the producing cycle's versioned `semantic-content-v2` fingerprint in each source's
completion evidence and compare it with C's retained cycle. The existing recipe covers the stable
worldview namespace, ordered ontology and strategy sources, compiler inputs and authority content.
Where authority was used, validate the scoped dependency witness under the current caller. Missing
accounting leaves authority use unknown. An existing receipt must describe the observation's
producing revision, even if the source has since loaded another worldview. Add independently
verifiable contributor and component provenance to the export manifest. Keep the opaque Reasoner
lease within its owning workflow. [Fingerprint recipe][semantic-content] · [Execution evidence][evidence]

Missing or incompatible evidence blocks semantic execution with a diagnostic. In production the
Hub trust domain must authorize the root provider and higher-tier contributions. Local editing
and bounded networks can use an explicitly trusted complete local worldview. Service advertisements
alone cannot grant authority to supply an ontology or a code bridge. [Authority source rules](AUTHORITIES.md#worldview-provider-integrity-rule)

## Delivery order and release gates

### 1. Export one authorized source on a fixed host

The managed Neo4j host implements `observation-headers-v1` and the
[authorized event profile](FEDERATED_TWINS_IMPLEMENTATION.md#observed-registrations-and-cut-notifications).
The manifest enumerates
the node types, node fields, edge types, edge fields and limits. It includes the source's recorded
worldview commitment fingerprint when available. That fingerprint describes the context's ontology
commitment. The scientific profile obtains producing semantic evidence and numeric windows on
demand under separate source permissions. [Wire types][source-api] · [Runtime reader][source-reader] · [Managed database procedures][source-procedures]

| Consumer operation | Version 1 behavior |
| --- | --- |
| Discover | `GET /api/v1/twin-compositions/sources/{id}?exportVersion=1` returns the authorized profile and limits. The durable twin and generation UUIDs are assigned on first enrollment. The existing header without a version keeps its compact response. |
| Open | `RuntimeService.exportSource(request, caller)` uses `POST /api/v1/twin-compositions/source-exports`. `OPEN` accepts a host-qualified `TwinComposition.Source` and profile. Its reply contains the twin, generation, lease, expiry, snapshot cut, snapshot cursor and initial replay cursor. The authenticated account is the export audience. |
| Page | `SNAPSHOT` and `CHANGES` take the source route, generation, lease, opaque cursor and page size. Each reply repeats the origin identity and supplies records, the next cursor, a continuation flag and a watermark. A missing record body removes the key. An empty replay page retains its cursor. |
| Renew or release | `RENEW` rechecks access and extends a live grant up to its original deadline. `RELEASE` reclaims both baseline and replay records. Repeated release is idempotent. A sweeper reclaims expired leases on idle sources. |

The profile admits current observations with positive IDs and an explicit owning context, including
the legacy ownership stamp. A focus path selects the named observation and its owned descendants
through child and membership edges. A named observer must be an owned, current Agent observation.
Its selection admits its own header, observations directly linked to it as observer, and observations
created by an owned activity carrying its observer link. Both endpoints must be visible to export
an edge. The profile includes the observation's published `storageRevision` when present. Shared
agents, synthetic roots, unowned legacy assets, raw metadata, shard paths and data bytes fall outside
the advertised types and fields. [Selection rules][source-selection] · [Storage publication][publication]

The Runtime checks live scope access when a peer exists and the persisted source policy on every
operation. The internal Bolt procedures run inside the Runtime's trusted database connection.
The persisted check and the export use the same locked Neo4j transaction. Leases bind
to the authenticated issuer and username. A committed source policy change invalidates prior
leases, including after rights are restored. Transfer of an observation to another owning source
also invalidates the old source's leases. An inaccessible or provisional source cannot be
enrolled. HTTP 400 identifies a malformed request or cursor, 403 denies access, 404 hides a missing
or unpublished source, 409 reports a generation mismatch, and 410 requires a fresh snapshot after
retention or selection expiry. HTTP 422 reports an unsupported profile, selection or size, and
429 reports a full source lease quota. A graph host without the journal procedures returns 501.

The database installs its transaction listener before accepting writes and reloads durable interests
on restart. Opening a lease drains commits that already passed the interest check and locks the
source root while materializing a baseline and its cut. Native writers take that same lock before
appending any visible change. The records and the source sequence commit or roll back with the
scientific write, including a storage-head update made outside a twin submission. Stable edge UUIDs
live in separate records. Deleting a relationship retires its UUID before Neo4j can reuse its
physical ID. Snapshot pages read retained rows independently of subsequent writes.
[Commit capture][source-journal] · [Database startup][source-extension]

Checkpoint the manifest and snapshot cursor together with applied rows. After the last snapshot
page, start replay at the manifest's **initial replay cursor**, even if many commits arrived during
the snapshot. Keep each source transaction private until an entry has `last=true`. If a page ends
mid-transaction, persist its buffered entries with its cursor or retry from the last fully applied
transaction. Use the returned `next` cursor to resume. A watermark can be ahead of a partial page
or advance over changes hidden from this selection.

```java
var manifest = runtime.exportSource(SourceExport.Request.open(selection), caller);
var grant = manifest.grant();
var first = runtime.exportSource(
    manifest.resume(SourceExport.Operation.SNAPSHOT, grant.snapshot(), 64), caller);
// Persist first.page().records() and first.page().next() together in the consumer store.
// After all snapshot pages, the first replay starts at grant.changesStart().
```

Version 1 allows 128 records per page with a 512 KiB UTF-8 budget, 8,192 characters per encoded header, 65,536 observation
headers or projected records in a baseline, and 65,536 retained changes per lease. A source
admits 16 simultaneous leases. Ordinary leases last ten minutes and renew for up to one hour
from opening. An explicit delegated history lease can renew until the earlier of the Hub and
source consent deadlines, bounded at 24 hours from enrollment. The worker renews near expiry
even when the source has made no changes. If the opening reply is lost, its lease expires at the source. Normal database restarts
preserve the generation. An independent clone or administrative rewind requires a new generation
and new leases before serving consumers. These operations are outside the fixed-host restart profile.

**Verification.** On disk-backed Neo4j, a writer began before enrollment and committed between
snapshot pages. It added, updated and removed observations, changed a storage revision and updated
one of two parallel edges. The consumer stopped twice, once within the snapshot and once within
a replayed transaction. Its recovered projection equalled a fresh export at the same cut, including
edge identities and properties. Six baseline records and five replay records used ten two-record
page requests and 3,052 JSON bytes at the database protocol boundary, including the comparison
snapshot and the final empty poll. A separate process terminated abruptly with one committed update
and another still in flight. Reopening its store recovered exactly the committed update. Additional
cases exercise property-only change and reversal, rollback, focused removals, permission loss,
lease expiry, generation mismatch and transport over Bolt.
[Neo4j recovery fixture][source-test] · [Runtime authorization fixture][source-auth-test]

### 2. Materialize a read-only composition and recover it

**Delivered.** A reserves C in the caller's authorized default session. It pins two leases, commits
each page with its cursor and publishes one revision and an ordered pair of source cuts. Client and
service graph reads recheck both authorities. A repeated UUID recovers an interrupted import.
Closing a peer detaches it. Explicit deletion releases each source lease and tombstones the request.
The [Neo4j recovery test][coordinator-test] compares an interrupted store with a fork of the same
durable intent. It also exercises an activation race, a lost reply, ordered continuation,
revocation, expiry, resnapshot and deletion with both native sources still present.

Implement `composeContexts` behind a fixed-host coordinator. Resolve each named host through the
caller's authorized catalog and recheck the full selection on that host. Verify that the caller
can create C in the destination session on the chosen coordinator. A grant to read a shared source conveys only its
declared source permissions. If the host cannot determine the destination session unambiguously,
require a destination selector in a new request version. Give the operation a unique constraint
on verified caller and request UUID. Bind it to the canonical ordered payload.
A retry with the same payload resumes or returns the same C. A changed payload for the same key
is a conflict. Persist `PREPARING`, both source leases, the mapping and independent cursors
before importing. Build C privately, apply each page idempotently, replay through the agreed
boundary, and publish `ACTIVE` only after a normal authorized reconnect can recover C. Expose a
bounded wait and outcome lookup for ambiguous timeouts. Abort releases only C's staged resources.
Project deployment's provisional visibility and recovery journal provide an implementation precedent.
[Deployment lifecycle](DIGITAL_TWIN_DEPLOYMENT_IMPLEMENTATION.md)

Keep C's native graph instance as the write target. `DigitalTwinImpl` currently constructs a
concrete `KnowledgeGraphNeo4j`, `StorageManagerImpl` and `SchedulerImpl`. Separate its committed
read view from its local transaction writer so projected records are never passed to a native
source update or delete. `RuntimeService.queryKnowledgeGraph` already asks the scoped twin for
its graph. Route specialized observation and membership lookups through the same view. Persist
the origin key and access boundary with every imported record.

Use C's graph facade for both client and service scopes. Preserve directed and symmetric
participant relations, memberships, provenance and synthetic roots. Apply joins, deduplication,
ordering and pagination over the projected union and overlay. Bind continuations to a revision
vector, visibility and a stable tie-breaker. Unsupported query operators fail explicitly. Expose
the read-only profile through `connectReadOnly`. Ordinary `connect` uses the enabled scientific
profile. The UUID overload permits a safe retry after the client loses the activation response.

**Verified.** A and B used the same context ID and overlapping observation IDs. An interrupted
import and an uninterrupted control started at the same durable intent. Two concurrent retries
reopened the same C with all five observation IDs, names, origin keys and data heads intact.
B changed one observation and created another after enrollment. A second page returned the two
expected B observations, revocation took effect through an existing attachment, and deleting C
preserved the native observations on both hosts. [Neo4j fixture][coordinator-test]

One fresh import made two source opens and fetched six pages with a two-record page limit in
both the initial and final tests. The initial warm median was 63.51 ms (61.12–71.66 ms).
The isolated 10 December rerun took 70.27 ms (62.79–75.43 ms) across three fresh contexts
after warm-up. Concurrent retry can fetch a page again before its peer commits. The interrupted
run and its control used 17 page requests and 9,283 response bytes in that rerun. An unchanged
refresh made one changes request per source, wrote zero projection or cursor rows and preserved C's revision.
The earlier unsupported client protocol could only dispatch the 255-byte request. The same
dispatch in the candidate took 1.739 ms at the median (1.590–1.933 ms). A graph lookup on the
two-source profile makes two source authority checks independent of its row count.

**Gate.** Two independently backed Runtimes can use identical context, observation and commit IDs.
Browse both branches and a globally ordered second page through C, restart C midway through import,
and compare the projection and IDs to an uninterrupted run. Race two creates with one key, inject
a lost activation response, revoke B and delete C. Assert one C, correct visibility, independent
source lifetimes and zero source mutations.

### 3. Read pinned values and resolve through C

**Delivered storage and provenance.** The source owner or a coordinator holding a matching Hub
grant and source policy can request up to 8,192 cells from a published numeric partition.
An opted-in source can seal the producing activity, observable, units, support and its recorded
semantic evidence with the storage head. Requesting this receipt requires the source's
`PROVENANCE` permission. Reads by C-local ID verify the composition cut and both source authorities.
The two-cell input check reads the rainfall and imperviousness arrays and the origin-qualified
receipts through C. A separate range crosses a chunk boundary and rejects a superseded head.
Source admission of the values and provenance leaves model admission to C's Resolver.

**Delegation decision.** The Hub issues revocable authority scoped to C. Each source applies its
own export policy for the selected data and retention of derivatives. A version-2 grant names
each private model or authority by provider, name and immutable revision. The provider enforces
its own export consent and the caller's current native rights. This preserves independent
revocation when the Engine disconnects. The creator can replace the grant to adopt a revision.

**Input verification.** The two sources record their own bearer and observer on the production
receipt. A recorded participant outside the selected source remains private. To declare a common
physical entity, both owners identify their own bearer under the same authority revision and
code. C verifies each declaration against the producing edge, resolves the term at the provider
and rechecks the dataset in its retained Reasoner. This makes the scientific relationship
explicit even when both source twins assigned the same number or label to unrelated assets.
The host resolves a bound model's formal input ports in one batch. The preparation result
carries the individual source proofs and the optional verified bearer. For a selected model
C runs native executable admission with its actual local bearer in scope. The host uses the
Resolver library and the retained Reasoner's direct observation strategy to compile the
selected model. The resulting actuator records both positive C-local reference IDs and the
published model's original admission. Hosting the compiler on C limits disclosure of the model.

**Numeric publication.** The two-cell fixture submits a named rainfall–runoff model through
C's observation builder. The retained Resolver cycle wires rainfall to A and imperviousness
to B even when B has a second candidate with the same observable. The native scalar engine
produces `[2, 10]` mm. C commits its own positive observation ID, the successful activity,
source activity references and a shared numeric revision. A repeated submission returns the
same receipt with zero numeric source reads. A provider denial at final release leaves the
previous published head intact. Wider model classes and a general query overlay for local
scientific assets remain extension work. [Provider example](FEDERATED_TWINS.md#compute-and-retain-an-observation)

#### Storage

Start with two aligned, numeric, immutable source revisions. Reuse shared storage manifests,
partition layout, integrity checks, read planning and operation receipts where available.
Expose an authorized, bounded window or range read at the source. Bind it to origin, generation,
data revision, shard, geometry, time, type, units, representation and expiry. Pin the objects
against reclamation for the computation. Keep the bytes out of graph messages. A local-file
source must stage and retain an immutable version or decline the read. Extend support for keyed
dictionaries, fill curves and resampling separately with scientific fixtures. [Storage](STORAGE.md) ·
[Shared revision store][shared-store] · [Read validation][reads]

#### Resolution and input binding

Give `ResolutionCompiler.query`, `ServiceContextScope.getObservation` and collective queries a
common read view over C. Extend reference actuators and `CompiledDataflow` with origin and pinned
input evidence. Require matching meaning, bearer, observer, support, completion, permissions and
data version. Keep discovery and executable admission under C's ordinary Resolver and retained
Reasoner. Batch port mapping in that cycle and rank after candidate discovery. A source failure
cannot certify an empty collection or `NO_MODEL`. Selected-input capabilities and provisional
member IDs are local to the root attempt. Rebind imported evidence and guard native inputs at C's
root publication. [Resolution and acceptance](RESOLUTION.md#coverage-and-references) ·
[Execution bindings][compiled] · [Selected inputs][selected]

Make the cross-source binding explicit. In the fixture C owns a study-area observation. Bind the
test model's named `rainfall` port to A's quality and `imperviousFraction` to B's quality. For
each port persist the origin bearer, observer, support and revision, the required observable,
and the admitted relationship to C's study area. A shared, verified authority identity can
establish that two source bearers denote the same entity. An explicit spatial or semantic
mediation can establish which part of a different bearer contributes. Matching labels or
coincident grids alone establish neither relationship. The first fixture should use an explicitly
declared common bearer and identical supports. Add a second B candidate with the same semantics
to exercise ambiguity. Retain the selected binding in provenance so replay uses the same inputs.

**Gate.** Submit the two-cell model through C's public observation builder. Verify its cell values,
units, coverage, both source revisions and source producing activities where visible. The new
activity, local output and data head commit in C together. Race a source update, expiration and
C rollback against the read. Produce the pinned result or a specific failed/deferred outcome.
Ambiguous observers and unsupported grids must fail before publication. Count source admissions
per distinct selection and range reads per tile. The number of candidate ports and members must
add zero source-discovery calls.

### 4. Follow changes, invalidate and resume

**Delivered for headers.** The refresh endpoint polls the durable cursors, checkpoints partial
source transactions privately and publishes complete cuts. Repeated polls on unchanged input
preserve the projection revision. A delegated Runtime resumes this work after restart with
the Engine absent. It persists the Hub grant ID and rechecks Hub and source consent. The
disconnected fixture preserves IDs, picks up a concurrent addition, and loses access as soon
as B revokes consent. Its binding transaction also persists an ordered private dependency
manifest. After restart the worker checks each provider once. A successful sweep at an unchanged
cut makes zero additional dependency requests. Provider withdrawal at restart leaves the
subscription degraded. Every use of private model or authority content requires a fresh check
at the provider.

**Numeric recovery.** Scientific C consumes one complete origin transaction at a time. Indexed
port dependencies select the outputs to recompute. Persisting the work with the input cut
allows the sources to keep writing while C is offline. The output transaction also acknowledges
the job. Replaying a committed operation preserves its positive observation ID and producing
activity. An edit to the unselected B candidate schedules zero outputs. The recovery fixture
reopens C from the same directory with fresh Runtime, graph and scope instances before and
after a result commit. B's two consecutive changes yield `[2, 5]` and `[2, 2.5]` mm with the
same C observation ID and distinct source and C activities. An unchanged sweep performs zero
numeric reads. An irrecoverable gap with existing scientific outputs records the origin and
last cursor and leaves C degraded. A new baseline is an explicit choice. [Recovery fixture][coordinator-test]

For disconnected execution C uses a co-resident Reasoner approved by the model provider.
The Hub grant authorizes named asset revisions. The local actor can carry that limited authority
into a retained semantic cycle without holding the creator's Engine token. A remote Reasoner
would need an equivalent delegated cycle and a provider-approved recipient before it could
process a private model.

Use durable source replay as the authority. AMQP can wake a consumer. A transport adapter may
use durable AMQP or Kafka with per-stream ordering and declared acknowledgement/retention. Persist
subscription intent and delegation for operation with the Engine offline. Advance C's cursor
atomically with its projection, tombstones and pending dependent work. Acknowledge after commit.
On a gap, replay from the last cursor. On expiry or generation change, enter `RESYNCING` and
reconcile a new snapshot, including deletions. Mark source outages `DEGRADED`. Revocation
stops reads, invalidates grants and removes inaccessible projections and derived results from
viewer access. Reconcile authorization on reconnect and at bounded intervals.

Index dependencies by origin and input revision. Schedule only C-owned outputs in a fresh local
transaction and semantic cycle. Record cause, logical interval, accepted vector, model/plan
revision, mediation and actual input activities. Deduplicate work on C, output, plan, interval
and vector, including a diamond of dependencies. Preserve scientific intermediate timepoints.
Fence or require idempotency for external effects. [Consequence cycles](CONSEQUENCE_ENGINE.md) ·
[Execution provenance](PROVENANCE.md)

**Gate for the first functional release.** Change B's second cell twice while C is offline.
Reopen with the Engine and broker absent, first before and then after a result commit. Recover
each intermediate result once, verify provenance at each cut, then revoke B and verify that
the prior result and page token respect revocation. Count reads and scheduled outputs for an
unchanged poll and an unrelated edit. A future notification adapter must pass the same checks
with duplicate and out-of-order delivery.

### 5. Discover dynamic services and twins

The opt-in CDS has a mutual-TLS HTTP API, a bounded per-domain catalog and a ZooKeeper CAS
for every successful read or write. The integration fixture starts three voters, two CDS front
ends and independently certified clients. It covers late arrival, filtered views, withdrawal,
incarnation replacement, lease expiry, compaction, caller denial and loss of quorum. The
ordinary fixed-host path works with CDS disabled. [Directory implementation][cds] · [Quorum fixture][cds-test]

The Hub exposes a certificate-scoped route header for its configured discovery domain.
The Runtime, Resolver, Resources and Reasoner can register on startup. A client verifies
the Hub issuer and domain, then checks the target quorum's domain before its first catalog
operation. Ordinary catalog reads require zero further Hub bootstrap calls. The packaged
CDS also ran as a separate JVM against three voting JVMs with TLS on both the client and
inter-voter connections. Restarting the CDS process recovered the same catalog revision,
service incarnation and lease. A CA-trusted certificate outside the roster received 403.

The existing Engine catalog supplies fixed-host routes. A deployment can opt into CDS for
lookup, filtered snapshot, watch and placement. Source Runtimes authorize each operation and
serve data directly.

1. Register service identity, process incarnation, supported protocols, endpoint, readiness and a
   renewable lease. Support late join, drain, expiry and withdrawal. Bound snapshot page size and
   watch fanout by caller, domain and capability. Watch from the snapshot revision, retain removal
   tombstones, resume on reconnect and resnapshot on compaction.
2. Register durable twin identity, generation, configuration revision and current placement
   separately from service leases. A dormant persistent twin keeps its directory record. An
   assignment has a host, incarnation, epoch and expiry. Resolve the legacy host header as a hint,
   refresh an obsolete route, and reconstruct the peer with the requester's authority. Mutation
   retry requires an outcome check with the same key.
3. Initially keep placement fixed. Compare static and coordinated lookup in shadow mode, then
   select one authority per deployment domain. Registry revisions order changes in topology.
   Scientific replay retains its own sequence and retention.

**Gate.** Start B after the Engine's initial advertisement, discover it without restarting A, withdraw
it, restart its process and resume a compacted watch. Check caller-filtered results, credential
revocation, stale assignments and CDS outage. Measure lease traffic, snapshot bytes, watch lag and
source lookups per connection. The fixed-host fixture must still pass with CDS absent.

### 6. Qualify nested twins and host replacement

**Placement decision.** A quorum-backed CDS deployment owns the placement epoch. Each supported
durable writer and effect sink must enforce that epoch before the deployment can enable handoff.
The first qualification uses a shared authoritative Neo4j database and shared revision storage.
An owner enrolls an on-demand projection, then a certified replacement obtains a ticket, verifies
the storage witness, installs the fence under the graph's writer lock and acknowledges it to the
quorum. Retrying uses the same ticket. The directory withholds a route while the ticket awaits
acknowledgement. Two independent Bolt connections verified that a page fetched by the old
writer before the transfer failed at its eventual commit, and its deletion released zero source
leases. The new host published the change once with the same local IDs. With two of three CDS
voters down, confirmation failed. After reopening the quorum, the same request recovered the
same successor epoch. The new owner retired the route on deletion. [Quorum fixture][cds-test]

Scientific grants name the coordinator host and the approved recipient of private model
content. Moving scientific C therefore requires new provider approvals for the successor
and a fence on output publication, pending work and executor effects. The qualified handoff
covers flat, on-demand read-only C. Independent stores also require a replicated recovery
log and fencing during a partition.

An independently hosted root can contribute its pinned selections and its
own calculation stream to another composition. Each consumer checks the
original providers, enrolls distinct generations and replays its own cursors.
The [implemented contract](FEDERATED_TWINS_IMPLEMENTATION.md#discover-a-composed-input)
covers overlapping input graphs, delegated following, observed event phases
and chained calculations across restart. A focused composed root, a cycle
or incompatible selections of one origin are rejected. Each publisher must
remain available to validate its contribution. [Lineage rules][lineage]

For automated reassignment, a quorum authority must conditionally grant one new ownership epoch.
Enforce that fence at **each durable write and effect boundary**. An expired service lease alone
cannot stop a paused writer. Restore and verify graph, storage, journals, plan compatibility and
subscriptions on the new host before routing writes. Treat a broker offset, a logical source
cursor and an ownership epoch as separate values. Quiesce and hand off ownership explicitly for
rollback. [Backup boundary](KNOWLEDGE_GRAPH.md#backup-and-restore-boundary)

**Gate.** Compose C with a third twin and with an overlapping leaf. Assert stable origin mappings,
no duplicate work and no cyclic subscriptions. Pause the old writer, advance the epoch, resume
it and prove that both its stale writes and effects fail. Lose CDS quorum during handoff. Only
enable migration for storage and executors that pass these tests. Choose a registry backend,
lease durations, replay retention and deployment recovery targets from measured workloads.

## Verification and documentation handoff

Run the entry-point checks on JDK 21 from the repository root.

```shell
./mvnw -pl klab.services.runtime.server -am test -Dtest=ClientTwinCompositionTest,RuntimeTwinCompositionControllerTest,ClientScopeCreationTest,FederatedScopeControllerTest,ObserverScopeTransportTest,ResolutionCycleTransportTest,FederatedContextPermissionsTest,ScopeManagerTest,WorldviewSourcesTest,SemanticContentFingerprintTest -Dsurefire.failIfNoSpecifiedTests=false
```

The client fixture uses the real HTTP client and a loopback responder. It attaches to C and
submits an observation with its scope header. The provider fixture exercises the Runtime
controller, request principal, live and persisted access checks, and the published observation
returned to the builder.
The scientific fixture uses two independent on-disk graph stores, shared immutable storage,
the native Resolver compiler and scalar executor. Its Reasoner and provider transport use
controlled responses. Journal polling runs with the Engine and broker absent.
[Client fixture][client-test] · [Provider fixture][provider-test] · [Scientific fixture][coordinator-test]

On the 9 December reference (`266a4b6d1`), one explicit client connection between two attached
roots returned null and made zero Runtime calls. With the new contract, local preparation still
makes zero calls. A valid request against the unsupported host makes one composition POST
(255 UTF-8 body bytes for the fixture) and zero attach, graph and storage requests. The loopback
501 response took a warm median of 1.839 ms, range 1.658–2.204 ms, across three fresh pairs of
handles after one warm-up. These timings measure request dispatch and rejection. The successful
transport fixture makes one additional ordinary attachment request with its session already open.
Two ordinary attachments to the same twin made one HTTP request in total both before and after
the change. The separate source-header check returned 166 JSON bytes with a recorded commitment.
On a cold source the header required one authorized persisted lookup and zero attachments.

Run the source conformance and writer-cost fixtures on JDK 21. The graph tests use isolated
Neo4j 2025.10.1 stores. Run the cost fixture separately from other builds for comparable timings.

```shell
./mvnw -pl klab.services.runtime.server -am test -Dtest=SourceExportRecoveryTest,AuthorizedSourceExportTest,RuntimeTwinCompositionControllerTest,ClientTwinCompositionTest,FederatedContextPermissionsTest,ClientScopeCreationTest,ContextDeletionTest,ContextEventJournalTest,KnowledgeGraphLinkDirectionTest,RelationshipPersistenceTest,ObserverScopeTransportTest,ScopeManagerTest,SourceValidationProofReuseTest,ModelAdmissionReceiptTest,AuthorityBootstrapTest -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -pl support/klab.support.graphdb test -Dtest=SourceWriteCostTest
```

In the fixed writer workload eight commits each update 32 owned observation headers. Each fresh
source receives one subsequent unchanged write. With zero grants the reference and candidate
both write zero replay records. With one grant the candidate writes exactly 256, one per changed
header, and zero for the unchanged write. The listener checks interest once per native commit.
Neo4j supplies transaction before-images for the installed listener even when capture is idle.
An enrolled header edit looks up the affected keys. A structural or ownership edit can rebuild
the view once per active lease to discover visibility gains and losses. This work runs on graph
commit, including rollback-safe outbox writes, outside the resolution candidate and port loops.
[Writer workload][source-cost]

The uninstrumented graph host at `266a4b6d1` wrote zero replay rows and took 14.298 ms
(13.967–23.851 ms) for the eight commits. The matched 9 December comparison below used one JVM,
one warm-up and three fresh sources per variant. Timings cover all eight commits.

| Writer configuration | Replay rows | Warm median | Range |
| --- | ---: | ---: | ---: |
| Reference, listener detached | 0 | 12.039 ms | 11.063–21.366 ms |
| Managed listener, no grants | 0 | 11.848 ms | 11.512–21.007 ms |
| Reference repeated with the export indexes installed | 0 | 11.636 ms | 10.116–16.173 ms |
| One active grant | 256 | 38.556 ms | 35.985–72.295 ms |

### 10 December qualification

The complete services reactor compiled offline. The initial qualification run passed 335 tests
in 49 selected suites with zero skips.
The separate matched writer benchmark, isolated two-source import rerun and two tests of the
legacy Hub issuer and directory endpoint also passed.

On the repeated 8 × 32 writer workload the detached control took 12.280 ms (11.238–17.633 ms),
the idle listener 10.350 ms (8.793–11.745 ms), the detached control with indexes 8.703 ms
(8.547–10.522 ms), and one active grant 39.413 ms (36.711–71.838 ms). The corresponding
replay counts were 0, 0, 0 and 256 in both runs. The first run's detached and enrolled medians
were 32.589 and 69.354 ms. The matched controls capture the run-to-run variation in commit time.

| Workload | Observed result |
| --- | --- |
| One source, concurrent commit and two consumer restarts | Six frozen baseline records and five replay records reconstructed the same state as a fresh snapshot at the final cut. |
| Two sources with overlapping IDs, interrupted import and two simultaneous retries | One C and the same five positive observation IDs as the uninterrupted control. The isolated fresh-import median was 70.27 ms. |
| Three named ports, two source revisions, one common bearer | Two source receipts, two dependency reads, two release checks, three semantic proofs, one model-port batch and zero value reads during preparation. Warm median 18.82 ms (18.19–20.79 ms). |
| Two-cell calculation across two physical host restarts | Cold recovery of the pending result took 2.626 s. Recovery of the following source transaction took 2.716 s. Each publication read two pinned windows, an idle sweep read zero, and an unrelated observation edit scheduled zero outputs. |
| Hub and quorum discovery | After one transient failure, two successful catalog reads required one successful bootstrap. An unexpected issuer, wrong quorum domain and unregistered certificate each failed. |
| Flat read-only host handoff | With three voting servers, two CDS front ends and two Bolt clients on shared storage, the old writer failed at commit. A retried transfer recovered the same epoch after quorum loss. |

The external `klab-hub` checkout on `develop` contains the issuer and discovery endpoint.
Its security configuration and both endpoints compiled against the installed 0.11 libraries.
The issuer and bootstrap tests used the legacy security types and an in-process Mongo server.
A full Hub build still needs the matching legacy API containing `CustomPropertyRest` and the
Hub notification routes. The deployed service PKI and the candidate/reference four-service
distribution with the authenticated VXII staging project remain deployment checks.

Retain reference runs for ordinary observe, context reopen and unchanged catalog publication
when extending coverage. Keep the fixed 13-member geometry and four assertions when
touching discovery, port binding or shared transport. Compare mapping calls and job outcomes
against the known-good distribution. Count source/header RPCs, payload bytes, snapshot pages,
replays, pinned reads and writes per committed result. Report cold trials separately and the
median and range of three fresh-context trials after warm-up. Never share a member result or a
negative answer across incompatible authority, support, revisions or transaction/rollback state.
[Benchmark selection and comparison](RESOLUTION_PROFILING.md#checking-changes-for-regressions)

The [provider guide](FEDERATED_TWINS.md) and [implementation contract](FEDERATED_TWINS_IMPLEMENTATION.md)
document the released profiles. Extend each at the corresponding stage gate.

[wire]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/TwinComposition.java
[scope-api]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/scope/ContextScope.java
[runtime-api]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/RuntimeService.java
[client-scope]: ../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/scope/ClientContextScope.java
[runtime-client]: ../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/RuntimeClient.java
[controller]: ../klab.services.runtime.server/src/main/java/org/integratedmodelling/klab/services/runtime/server/controllers/RuntimeTwinCompositionController.java
[runtime]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/RuntimeService.java
[neo4j]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/KnowledgeGraphNeo4j.java
[query-compiler]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/Neo4jQueryCompiler.java
[twin]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/digitaltwin/DigitalTwinImpl.java
[event-journal]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/ContextEventJournal.java
[resolver]: ../klab.services.resolver/src/main/java/org/integratedmodelling/klab/services/resolver/ResolutionCompiler.java
[compiled]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/CompiledDataflow.java
[selected]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/SelectedQueryInput.java
[advertisements]: ../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/engine/ScopeAdvertisements.java
[service-user]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/services/scopes/ServiceUserScope.java
[scope-manager]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/services/scopes/ScopeManager.java
[worldviews]: ../klab.services.reasoner/src/main/java/org/integratedmodelling/klab/services/reasoner/internal/WorldviewSources.java
[commitment]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/knowledge/WorldviewCommitment.java
[semantic-content]: ../klab.services.reasoner/src/main/java/org/integratedmodelling/klab/services/reasoner/internal/SemanticContentFingerprint.java
[evidence]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/knowledge/SemanticEvidenceBinding.java
[publication]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/RevisionPublication.java
[shared-store]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/SharedRevisionStore.java
[reads]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/StorageReads.java
[client-test]: ../klab.core.common/src/test/java/org/integratedmodelling/common/services/client/scope/ClientTwinCompositionTest.java
[provider-test]: ../klab.services.runtime.server/src/test/java/org/integratedmodelling/klab/services/runtime/server/controllers/RuntimeTwinCompositionControllerTest.java
[source-api]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/SourceExport.java
[source-reader]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/Neo4jSourceExport.java
[source-procedures]: ../support/klab.support.graphdb/src/main/java/org/integratedmodelling/klab/support/graphdb/neo4j/SourceExportProcedures.java
[source-journal]: ../support/klab.support.graphdb/src/main/java/org/integratedmodelling/klab/support/graphdb/neo4j/SourceJournal.java
[source-extension]: ../support/klab.support.graphdb/src/main/java/org/integratedmodelling/klab/support/graphdb/neo4j/SourceJournalExtension.java
[source-selection]: ../support/klab.support.graphdb/src/main/java/org/integratedmodelling/klab/support/graphdb/neo4j/SourceSelection.java
[source-test]: ../support/klab.support.graphdb/src/test/java/org/integratedmodelling/klab/support/graphdb/neo4j/SourceExportRecoveryTest.java
[source-auth-test]: ../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/neo4j/AuthorizedSourceExportTest.java
[source-cost]: ../support/klab.support.graphdb/src/test/java/org/integratedmodelling/klab/support/graphdb/neo4j/SourceWriteCostTest.java
[coordinator-test]: ../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/neo4j/FixedHostCompositionRecoveryTest.java
[cds]: ../support/klab.support.cds/src/main/java/org/integratedmodelling/klab/cds/CoordinationDirectory.java
[cds-test]: ../support/klab.tests.federation/src/test/java/org/integratedmodelling/klab/cds/CoordinationDirectoryTest.java
[lineage]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/CompositionLineage.java
