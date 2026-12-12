# Federated twins implementation contract

For build commands, service configuration, monitoring and recovery, use the
[deployment and operations guide](FEDERATED_TWINS_OPERATIONS.md).

## HTTP and Java entry points

All paths below are relative to `/api/v1/twin-compositions`. Authenticate with the requesting
user scope. Send route IDs and selected persisted IDs in the request body. Each provider obtains
the principal from its own authenticated request.

| HTTP | Runtime method | Result |
| --- | --- | --- |
| `GET /sources/{id}` | `getConfiguration` | Small, authorized source header |
| `GET /sources/{id}/links` | `twinLinks` | Native owner or composition creator reads the current export rules and revision |
| `POST /sources/{id}/links` | `setTwinLinks` | Owner replaces all rules at the expected revision. A stale write returns 409 |
| `GET /sources/{id}?exportVersion=1` | `exportSource(DESCRIBE)` | Projection fields, generation and negotiated limits |
| `POST /source-exports` | `exportSource` | Read origin pins with `LINEAGE`, open, validate, renew or release a grant, or read a snapshot or replay page |
| `POST` on the base path | `composeContexts` | Activated receipt containing request UUID, host and C |
| `GET /requests/{id}` | `compositionOutcome` | State, published revision and ordered source cuts for the creator |
| `POST /requests/{id}/refresh` | `refreshComposition` | Apply journal changes as the requesting user |
| `DELETE /requests/{id}` | `deleteComposition` | Cancel or delete the creator's intent |
| `POST /source-values` | `readSourceValues` | One bounded numeric window at an authorized published head |
| `PUT` or `DELETE /sources/{id}/policies/{grant}` | `RuntimeService.setSourcePolicy` on the source | The verified native owner grants or withdraws operations on the selected source |
| `POST /requests/{id}/delegation` | `bindCompositionDelegation` or `bindCompositionDependencies` | Reopens all native selections and persists the named dependency manifest with the grant |
| `POST /requests/{id}/values` | `readCompositionValues` | Maps a C-local ID, projection revision and storage digest to a source window |
| `POST /requests/{id}/provenance` | `readCompositionEvidence` | Returns the producer receipt sealed with that source revision |
| `POST /requests/{id}/values/history` or `/provenance/history` | `readCompositionHistoricalValues` or `readCompositionHistoricalEvidence` | Reopens a named revision at a retained C cut after checking current rights |
| `POST /requests/{id}/inputs/verify` | `verifyCompositionInputs` | Checks named ports and their producing activities. An optional model and common bearer compile to one native actuator in the retained cycle |
| `POST /requests/{id}/calculate` | `calculateCompositionWindow` | Runs the selected scalar actuator over a bounded aligned window and returns big-endian doubles with the verified input evidence |
| `POST /observations` with C's context scope | `ContextScope.observation(...).submit()` | Publishes the builder's selected model and returns the authorized observation directly |
| `POST /requests/{id}/results` | `publishCompositionResult` | Commits one C-owned observation revision or recovers the committed result for the same submission |
| `POST /requests/{id}/results/read` | `readCompositionResult` | Reads the latest complete output or a particular digest under current source and dependency permissions |
| `POST /requests/{id}/placement` | `enrollCompositionPlacement` | The creator enrolls a flat, on-demand C at epoch 1 |
| `POST /handoffs` | `acceptCompositionHandoff` | The destination administrator supplies a transfer UUID, twin UUID and expected ownership epoch |

The deployment API also accepts bodyless `PUT` and `DELETE` requests at
`/api/v1/twin-deployments/{id}/federated-events/{composition}`.
Use `RuntimeService.watchComposition(destinationId, compositionId, subscribe, user)`
with the two context IDs. Both operations are idempotent. The host checks both
ownership records and the writer fence. Subscribing also checks all source
selections against the current published revision. A concurrent cut change
requires a retry. The watch links a deployed native context to C on the same host.
It adds no export lease, dependency grant or implicit visibility into a source
project. [Notification and replay semantics](FEDERATED_TWINS.md#notify-a-deployed-twin)

Version 2 of `TwinComposition` requests a read-only header projection. The body contains
`version`, `requestId`, `left` and `right`. Each source has `runtimeId`, `contextId`,
`focusPath` and optional `observerId`. Version 1 requests an executable pair.
Version 3 adds an ordered `additional` array of 1–14 distinct roots after
`left` and `right`. Use `ContextScope.connectAll(others, requestId)` for that
scientific composition. Version 4 takes the same number of ordered inputs in
read-only mode. The legacy four- and five-argument
constructors and pair payloads remain valid.

In every version the optional `coordinatorId` names the authenticated Runtime
receiving the POST. Absence or a value identical to `left.runtimeId` preserves
the original intent. `TwinComposition.hostId()` resolves that default.
`onHost(id)` selects an explicit host. The client calls `composeContexts` and
`connectContext` on that same service and validates both responses. Use
`ContextScope.connectOn(host, peers, mode, requestId)` to select the wire
version by mode and input count. Stable retries need the same host, user,
UUID and ordered selections. Idempotency lives in the host's store.

Any slot can select an independently hosted composition by its whole root.
The caller must own the source or qualify for a link through its
authenticated account or Hub groups. Use `TwinComposition.connect(host, user)`
with published routes if the caller lacks an attached source context.
This creates and attaches only the caller's own destination.
Each participant keeps its own store, clocks, request UUID, policies and
transaction boundaries. Each additional connection creates a new context.
[Replacing a host](#replacing-the-projection-host) keeps the existing context
and requires a separate handoff.

### Source and result permissions

The [policy convention and examples](TWIN_LINK_PERMISSIONS.md) apply to the
Runtime API, including loopback and remote calls. The credentials for the
initiating user come from the authenticated scope. The body of a link rule
identifies a future reader. It cannot select the authority of the current
request.

* [`TwinLinkPolicy`](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/TwinLinkPolicy.java)
  orders rules by issuer, selector type and name and canonicalizes IDs
  and operations.
  [`TwinLinks`](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/TwinLinks.java)
  serializes replacements on the source root. The root holds
  `klabLinkRevision`. Individual `HAS_LINK_RULE` relationships lead to
  `KlabLinkRule` nodes bound to the owner and an account or group key. Once a list
  exists, even an empty list is authoritative. Stale replacements fail.
  A changed rule gets a fresh serial. Interactive lease ownership includes
  that serial. A delegated source policy binds its own serial to the reader's
  current rule. Re-adding a reader therefore leaves earlier grants unusable.
* `Neo4jSourceExport.exchange` checks permission before enrollment and
  again under the authoritative source lock. Pages, renewals, numeric reads
  and evidence requests check the current authority. The graph plugin
  intersects the authorized observation IDs with focus and observer
  selections before creating a snapshot. It retains the filter on the
  lease for structural changes. Only links with both endpoints selected
  can enter the journal. A plugin lacking filter support cannot open a
  restricted selection. A `PUBLISHED` reader receives no upstream port list.
* For a retained calculation the source owners approve onward release
  through `TwinDelegation.Policy.publishTo`. When the recipient changes,
  `FixedHostCompositions.publicationAuthority` groups the selected
  calculations' input ports by origin. `RuntimeService.confirmPublisher`
  verifies the producer's grant and named dependencies and passes the
  recipient's account and membership keys to contributing providers on
  their existing authorization calls. `checkPublicationPolicy` checks the provider's
  approval and repeats that check for a contributing composed input.
  A grant for a header-only branch must remain valid, but that provider
  need not approve publishing an unrelated calculation.
* For a window or evidence request, `RetainedCalculations.exported`
  identifies the actual producer and exact publication. The Runtime
  rechecks the producer's retained inputs, onward consent and dependency
  proofs. The reader never runs as the producer. Withdrawing only
  `publishTo` updates the provider's policy in place so the producer
  retains its own history. All consent checks remain live.
* Upgrade every provider before enabling these links. For a check without
  an external recipient, `DelegatedSources` retains the old wire shape.
  A check requiring onward consent adds `resultReader` and, for members,
  `resultGroups` to the authenticated service call. A strict older reader
  rejects unsupported fields. Provider extensions must do the same.
  Keep model access and user authentication separate from this additional
  release decision.

### Hub groups and the authorization boundary

See [operational examples](TWIN_LINK_PERMISSIONS.md#manage-access-through-hub-groups).
`TwinLinkPolicy.Account(issuer, subject)` retains the account form.
`Account.group(issuer, name)` creates a group selector. JSON requires
`issuer` and exactly one of `subject` or `group`. The same convention applies
to a link's `reader`, each `publishTo` entry and the top-level grantee in
`TwinDelegation.Policy`. The k.LAB serializer omits the unused field.
Stored account rules retain their original principal keys and serials.
No rewrite of existing policies or change to the graph plugin is needed
for the group extension.

1. For an interactive request, `ServiceUserScope.forAuthorization` snapshots
   `EngineAuthorization.authenticatedGroupNames()` on the request copy.
   Native federation ACLs and link checks use that credential, even when
   the managed scope still lists old groups. Isolated browser sessions and
   embedded identities use the membership held by their authenticated
   scope. A token refresh or a new session may be needed after a change.
2. On delegation, the source looks up the Hub decision for this grant,
   operation, context, source and authenticated coordinator. A grantee
   policy with `group` checks `Decision.issuer()` and `Decision.groups()`.
   A configured link also needs the same rule serial that the source
   owner approved. The Hub still binds the grant to the actual subject.
   Membership can never turn another member's grant into a shared token.
3. `TwinLinks.access` reads matching rules in one query on the source
   root. The issuer and selector type distinguish account and group keys.
   An exact account rule wins, even if expired. Otherwise one active group
   rule must match. Overlap fails closed. There is no union of scopes.
   Leases retain the individual caller identity. No group list is saved
   as a permanent entitlement on a composition or a cursor.
4. At release, each producer rechecks its own inputs with its own grant.
   The final recipient stays the same through all these checks.
   `TwinDelegation.Authorization.release` carries a `klab.user:` account
   key and, where needed, a sorted, deduplicated list of `klab.group:`
   keys on the existing `HEADERS` or `RETAIN` authorization request.
   The rule on each contributor must match that account or at least one
   of those groups. The group names themselves are absent from this
   request. Treat the stable keys as sensitive identifiers.

The immediate Runtime authenticates the reader or obtains the membership
from the Hub's grant inspection. Earlier providers trust the certified
publisher to relay the final recipient accurately. Mutual TLS authenticates
that hop. The keys alone cannot prove membership. Only accept this
information on the authenticated delegation endpoint, after checking the
producer grant and certificate. A deployment that cannot trust a
publisher to relay the verified identity should withhold onward approval.
User requests cannot set the final recipient's membership.

### Discover a composed input

A coordinator preparing a new intent uses the existing authenticated
`POST /source-exports` endpoint on each remote parent. This operation is
available to the creator and authorized readers of the view.

```java
var source = new TwinComposition.Source(parentHost.serviceId(), parent.getId(), List.of(), null);
var reply = parentHost.exportSource(SourceExport.Request.lineage(source), user);
List<SourceExport.Origin> inputs = reply.lineage();
```

`LINEAGE` returns the publishing root's own UUID pair. The creator and
`WITH_INPUTS` readers also receive the ordered selections and their twin
and generation UUIDs. For `PUBLISHED` the input list is empty. A missing
list is an unsupported reply. The server assigns that pair under
the root lock on first use. A reply contains no leases, URLs, credentials or
replay positions. Older peers without this operation cannot supply a remote
composed input. Upgrade both Runtimes and the graph service plugin before
enrollment. To prepare a grant after activation, call `LINEAGE` on the **new**
root as the creator. Pair each returned `Origin.source()` with the corresponding
entry in `compositionOutcome(...).sources()`. Check both UUIDs before issuing
the grant. The root's own publication UUID pair belongs to its future consumers.

1. Expand selections in request order. For each independent parent, add its
   pinned inputs followed by its own publication stream. An empty stream is
   still required for eligibility and future publications. A local delegated,
   scientific or differently owned parent also uses a stream. A local
   on-demand read-only parent owned by the caller retains its cheaper
   transaction-local eligibility check.
2. Coalesce identical routes and selections. Reject cycles, disagreements over
   focus, observer or pinned generation, and multiple routes claiming the same
   twin. Scientific enrollment requires whole roots throughout. The bounds
   are 16 distinct streams after expansion and 32 local ancestor checks.
3. Persist the plan with the intent. Resolve each service ID from the caller's
   service roster or CDS, outside a retryable database transaction. Enroll each
   stream separately and compare the provider's actual identity with its pin.
   Retrying a saved request resumes that plan and its own cursors. No
   `LINEAGE` request is needed for ordinary polls or restarts.
4. Only the publishing host's study areas and retained results enter its
   stream. The original source remains authoritative for projected inputs and
   observed events. A common origin therefore contributes once even through
   overlapping routes. A source transaction can be observed at different
   times on different hosts. There is no network-wide atomic cut.

The source export protocol has its own version and base profile,
`observation-headers-v1`. Its opaque snapshot and
change cursors are bound to an enrolled selection, generation and principal. Use the grant's
initial change cursor after finishing the snapshot. [Wire types](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/TwinComposition.java) · [Source protocol](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/SourceExport.java)

## Persistence, visibility and replay

Run the matching `klab.support.graphdb` service on each native source. Its
`EmbeddedNeo4jManager` registers the export procedures and indexes, loads the transaction
listener and starts expired-lease cleanup. An authorized source-header request with
`exportVersion=1` checks the profile before enrollment. An unavailable journal returns 501.
[Managed graph service](../support/klab.support.graphdb/src/main/java/org/integratedmodelling/klab/support/graphdb/neo4j/EmbeddedNeo4jManager.java)

The coordinator reserves one intent per verified issuer/subject and request UUID. The stored
ordered payload must match on retry. It opens all required source grants before paging the snapshots.
Each page checkpoint, the imported rows and any new C-local IDs commit in the same Neo4j
transaction. A retry rereads the phase and cursor under the intent lock. The mapping key is the
source twin UUID, dataset generation and source record key within C. Tombstones preserve ID
reservations through resnapshot. Source requests run outside the local transaction.

Readers can attach only after all source transactions close and the host publishes its revision
and source vector. A bounded request that still has work returns HTTP 503 with `Retry-After`.
A different payload under the same key, or a stale query revision, returns 409. Source denial
returns 403, missing resources 404, expired grants 410, unsupported selections 422 and a source
lease limit 429. A host without the requested activation profile returns 501.

The graph facade presents observation headers and the profile's directed relationships under
synthetic context, provenance and dataflow anchors. Use `Query.atProjectionRevision(long)` for
ordered continuation. Each header query checks each source grant once, independent of the number
of result rows. Observation and membership navigation use this same view. A current C-owned
result retrieved by its exact ID additionally requires access to the named dependency providers
and its historical source publications.
[Coordinator](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/FixedHostCompositions.java) · [Graph facade](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/ProjectionGraph.java)

Local ancestor checks and independently authorized streams must all succeed.
A deleted or fenced parent blocks access. Pending computation, lost history,
an incomplete import or a degraded publisher can suspend a dependent view.
Rebinding a parent or replacing its baseline invalidates its export generation.
Create a new downstream intent after reviewing the new pins and access rules.
[Lineage](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/CompositionLineage.java)

### Observed registrations and cut notifications

`ObservedEvent.individual` supplies the common native and federated test for a
nonempty individual event. The source graph writes `individualEvent` on event
observations. The graph plugin and projection accept that scalar in the header.
A legacy header lacks positive evidence and cannot signal an individual event.
Upgrade receiving hosts before exporting the new field. A consumer running the
older strict allowlist may reject a new event header.

For new leases the coordinator requests `observation-events-v1`. An unsupported
profile can fall back to the base profile. The interactive caller must pass the
source ACL. Delegated export requires `HEADERS` plus `EVENTS` in both the
Hub selection and owner consent for spatial and phase evidence. The source
negotiates base headers if either omits `EVENTS` at open and rejects further
event pages if authorization is lost. No base-profile lease is silently widened.

`KnowledgeGraph.Transaction.publishEventBoundaries` receives the scheduler
journal at commit, including when there are no native subscribers. The Neo4j
implementation writes `eventStartedAt` and `eventEndedAt` in one batch per
transaction containing observed transitions. These fields are reserved.
`SourceSelection` exports the occupied `HAS_GEOMETRY` definition as
`eventGeometry` only for individual events on an authorized lease. The
existing 8,192-character header limit applies. No envelope approximation is
used. The coordinator excludes these three fields from public projection
metadata.

`FederatedEvents.stage` reads each authorized entry before page consolidation.
It marks observed identities on `KlabProjectionRecord`, including the initial
baseline. A new registration, start or end on a watched cut has a `QUEUED_REGISTRATION`
relationship until publication. The last pending calculation to publish or
reuse an output releases the cut. For a cut without pending calculations the
coordinator performs delivery directly. Publication checks ancestor eligibility
and consumes the staging rows in the recipient journal transaction.

A direct watcher can receive `CONTEXT_FEDERATION_ADVANCED`. The watcher and
same-owner live children can also receive `RESOLVED_EVENT` with `REGISTERED`,
`START` or `END`, plus `CONTEXT_OCCURRENCE_BOUNDARY` when selected. A unique
`KlabEventReceipt(ownerContextId,identity)` collapses overlapping routes by
native origin, generation, observation key and phase. Registration preserves
the legacy identity. The two boundary IDs append `/START` or `/END`.
`ContextEventJournal` decodes the footprint once per forwarded fact with
bounded listeners. `ObservationBehaviors` rechecks the current domain before
dispatch. Checkpoints may lag a committed journal across a restart. Keep
these receipts for the life of the recipient, even after handler acknowledgement.
Route changes, local IDs and source clocks cannot be used for deduplication.
Delivery uses the normal behavior checkpoint and post-commit wakeup.
[Payload and limits](DIGITAL_TWIN_COMMUNICATION.md#federated-registrations-across-hops)

## Immutable numeric windows

Supply a verified source route, twin UUID, generation, live lease, observation ID, 64-character
revision digest, partition ordinal, cell offset and count. The current owner profile admits
1–8,192 numeric cells. An issuer-bound owner stamp is recorded when the native context is created
by an identified owner. Older contexts require a verified owner migration before using this
operation. The source validates the current selected header, publication receipt and owner before
and after reading the intersecting immutable pages. The reply carries big-endian cells, storage
type, observable, geometry, slice, partition geometry, fill curve and timestamp. A changed head
requires a new request and revision. [Window contract](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/SourceValues.java)

With source delegation enabled, the transaction that advances the native storage head can also
record its unambiguous successful producing activity and semantic execution evidence. The
receipt includes the source-local activity ID and URN, effect, observable, native unit, support,
coverage and the actual bearer and observer captured at publication. Their source IDs, URNs
and observables are returned only when the participant belongs to the current source selection.
Older receipts can omit either participant. An observation
without a qualifying receipt returns 422 for a provenance read. Use the source twin UUID,
generation and revision with these IDs. A C-local window or receipt requires the current C cut
before and after the remote operation. These calls qualify the inputs to a model. Executable
admission and publication of a C-owned result have their own gate.
[Publication transaction](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/RevisionPublication.java)

## Hub delegation and disconnected replay

1. Enable `klab.federation.delegations.enabled=true` on the Hub. Its
   `klab.federation.delegations.certificates` property binds lowercase SHA-256 leaf-certificate
   fingerprints to Runtime IDs as comma-separated `fingerprint=runtimeId` entries. On each
   participating Runtime configure `klab.federation.delegations.hub` with the HTTPS Hub base URL
   and `klab.federation.delegations.issuer` with the authenticated Hub identity name. The TLS
   endpoints must request and verify client certificates. The outbound Java clients use the
   deployment's key and trust stores.
2. The signed-in creator calls `HubDelegations.issue` with the ordered native selections, their
   enrolled twin UUIDs and generations, C's exact context ID, the coordinator's Runtime ID and
   an expiry within 24 hours. The Hub persists the grant in Mongo. It returns an opaque reference.
   The issuer and subject come from current authentication. Each source owner installs an
   independently expiring policy naming the same grant, issuer, subject, C, host and selection.
3. Use `HEADERS` to follow the selected journal, `VALUES` for numeric windows and `PROVENANCE`
   for producing activities. `DERIVE` and `RETAIN` express consent for computation and retention
   of its outputs. The source enforces the intersection of its policy, the Hub grant and the
   current native ACL where applicable. A configured link rule further limits
   the selection. A policy change rotates the delegated lease namespace
   unless only the list of approved result recipients changes.
4. Bind the reference at C. For a nested view, `FixedHostCompositions.origins`
   returns the ordered, deduplicated streams. The older `nativeSources` method
   returns the same list. Name the final context and every stream, including
   each upstream publication, in its own grant. The host persists
   the intent and reference in Neo4j. By default it scans up to eight subscriptions
   after a five-second delay between sweeps and resumes the stored cursors. The follow status is `ON_DEMAND`, `CURRENT`, `RESYNCING` or `DEGRADED`. Incomplete
   source transactions stay private. A poll at an unchanged vector preserves the revision.
5. The source verifies the coordinator's TLS certificate, then introspects the operation at the
   Hub using the source's own certificate. Introspection rechecks the Hub account and current
   groups. The service-only routes are `POST /delegated/authorization`, `/delegated/exports`,
   `/delegated/values` and `/delegated/provenance`. Each takes the grant and C. Value reads
   recheck consent after object I/O. The creator can revoke at
   `DELETE /api/v2/twin-delegations/{id}`. A source can revoke its own policy.

[Grant protocol](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/TwinDelegation.java) ·
[Hub client](../klab.core.common/src/main/java/org/integratedmodelling/common/services/federation/HubDelegations.java) ·
[Source enforcement](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/SourceExportPolicies.java)

### Delegate a private model or authority dataset

Issue version 2 of `TwinDelegation.Issue` when C needs assets beyond the source twins.
Each `Dependency(kind, provider, name, revision)` identifies a provider service ID and a
lowercase SHA-256 digest. For `MODEL`, Resources computes `ModelValidationGate.sourceRevision`
on the saved namespace containing the named model. For `AUTHORITY`, the native Reasoner uses the
`SNAPSHOT` proof of the configured worldview-local authority. A grant names at most 32 distinct
assets and one revision per name. Issue a new grant to select a successor. Source-only grants
continue to use the original version-1 wire format.

On the Hub, set `klab.federation.delegations.providers` to comma-separated
`certificateFingerprint=MODEL/resourcesServiceId` or
`certificateFingerprint=AUTHORITY/reasonerServiceId` bindings. Each provider authenticates
to `POST /api/v2/twin-delegations/inspect-dependency` with its own certificate and identifies
the coordinator by the verified leaf certificate on the incoming TLS connection.

On Resources and the Reasoner, set the Hub URL and issuer as above. Set
`klab.federation.delegations.dependency-policy` to a provider-owned JSON file. Its top-level
array contains `DependencyAccess.Policy(grant, issuer, subject, host, context, dependency, expires, semanticRecipient)`.
For a model that the coordinator will submit for semantic validation, set `semanticRecipient`
to an object with the approved Reasoner's `service` ID and its exact HTTPS `endpoint`.
The provider checks both fields on preparation and before final release. Omitting the
recipient limits the approval to direct use by C.
The expiry is Unix epoch milliseconds. Install or replace the file atomically. An empty array
withdraws consent. Each read checks the live Hub grant, subject, groups and file policy before
lookup and again before releasing the result. Resources also enforces its workspace, project
and model ACLs and returns the single named statement. The Reasoner checks component access,
the exact captured dataset and, when requested, the canonical identity code. Providers serve
`POST /api/v1/federation/dependency-reads` over mTLS. A `CHECK` response contains the revision
identifier. A `READ` may include the model or the requested term. The response limit is 512 KiB.

With CDS enabled, providers advertise `dependency-revisions-v1` under their certified service
type. An installation using fixed routes sets `klab.federation.dependency.<providerId>.url` on
the coordinating Runtime. Bind the exact manifest with
`host.bindCompositionDependencies(requestId, new TwinDelegation.Binding(grant, dependencies), user)`.
The Runtime rechecks the manifest on its first sweep after restart, when the source vector
changes, and after a degraded sweep. Unchanged successful sweeps transfer zero model statements
or authority terms. Each use for a scientific operation requires fresh provider consent.

### Verify selected evidence and a common bearer

`SourceValues.Inputs` takes the published projection revision and up to 32 named ports. Each
port selects one C-local observation ID and immutable storage digest. C reads one producing
receipt per distinct selected input and checks each distinct set of semantic obligations in
one retained Reasoner cycle. A bound model's formal input ports are resolved in a batch and
matched by name, observable and declared unit. This endpoint reads zero numeric cells.

For an explicit common bearer, each source owner includes a `TwinDelegation.BearerDeclaration`
in its export policy. It pairs the native participant ID, URN and observable with a
`SourceValues.AuthorityIdentity` containing the named authority revision and code. Pass the
same identity as the third argument of `SourceValues.Inputs`. Each contributing source must match
the actual recorded bearer. All selected ports from one origin must use a single
native participant. Header-only origins need no port. The provider resolves the term and C's
retained Reasoner must independently witness the same authority revision. A preparation
reply includes the verified common term. With an explicit model, Resources' `PREPARE` read takes
the executable digest of that one statement from the current namespace catalog admission.
C invokes `ModelValidationGate.admitProviderModel` on the observed bearer, under the retained
Reasoner. `ResolutionCompiler.compileSelectedModel` checks the direct observation strategy and
coverage. `DataflowCompiler` records the producer admission and the named reference actuators.
Each reference carries its source publication and producing activity under `SourceValues.REFERENCE_EVIDENCE`.
The preparation reply exposes the strategy and actual port IDs.
[Preparation](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/FederatedInputEvidence.java) ·
[Provider contract](../klab.core.services/src/main/java/org/integratedmodelling/klab/services/federation/DependencyProvider.java)

### Execution, publication and recovery

The fixed-host executable profile uses request version 1. Enable
`klab.federation.science.enabled=true` on A, configure delegated source transport and shared
revision writes on C, and enable the managed journal on every source Runtime. For filesystem
storage set `klab.storage.provider=shared` and `klab.storage.shared.uri` to the shared object
namespace. A deployment using managed storage settings supplies the equivalent writable
namespace. Select whole native or composed roots, a named saved model and an authority revision.
The public observation builder accepts the serialized `SourceValues.Output` under
`SourceValues.CALCULATION` at C's root. The host checks the submitted observable and geometry.
Its result carries a positive C-local ID, local study-area parent, coverage, geometry and data digest.

`FederatedScalarComputation` runs the compiled actuator with the existing Groovy scalar engine.
Each distinct input supplies one pinned numeric window. The executor checks the observable,
unit, geometry, slice and fill order before evaluating a closed arithmetic expression. A
calculation window can start at an offset. Publication requires one complete partition with at
most 8,192 cells. C bounds a definition to 32 named ports and a twin to 64 output keys.
The provider releases a transient calculation under `DERIVE`, `VALUES` and `PROVENANCE`.
Retention adds `RETAIN` and `HISTORY` under the same grant.

C stages the immutable numeric objects first. One Neo4j transaction checks the grant, cut,
previous head and selected inputs, then commits the native observation, successful activity,
immutable revision, port references and any pending-work acknowledgement. A failed operation
can leave unreferenced storage objects. Readers resolve every digest through the authorized
graph receipt. The output key identifies the definition. Its operation digest also covers
the accepted input publications, model and semantic evidence. Retrying an accepted submission
checks current permissions and returns its original receipt with zero numeric source reads.
An exact observation ID lookup rechecks permissions on the output. The general paged observation
view covers the projected sources, including upstream results. Result history is available through `ResultLookup`.
`ProjectionGraph` exposes the recorded `FEDERATION_PORT` links as computational
`AFFECTS` prerequisites in single-observation, unpaged `getLinks` calls. Request
incoming links on a result or outgoing links on an input. Each distinct result
must pass its current read check. Arbitrary path searches remain outside this
interface.

For a composed input, the producer and consumer each retain a distinct
`FEDERATION_PORT` index for their own calculations. With `PROVENANCE` in
both the downstream grant and the publisher's policy, the publication
manifest also advertises `inputPorts`. These references contain the input
twin, generation, native key, digest and port name. The importer validates
the bounded list of up to 32 entries. The encoded header, including these
references, must fit the source profile's 8,192-character limit. A dependency walk joins the reference to an observation
in the authorized cut only if its digest still matches. This lookup runs
locally, with no request per edge. A newer elevation can therefore appear
before the corresponding depth without asserting that the previous depth
was calculated from the new elevation.

A downstream model selects a projected upstream result by its downstream
ID and storage digest. The upstream result's study area must be declared
under the same bearer authority. Use the publishing host's study-area ID,
URN and observable for its `BearerDeclaration`. The output is a new
publication with its own immutable history. On each release of a delegated
publisher's headers, the producer checks its own pinned origins and named
dependencies. A policy check on an origin does not recursively fetch its
graph. Releasing a result window or evidence also verifies its recorded
inputs and producer approvals through the original grants, including on
historical reads. The downstream grant alone cannot restore access after
an upstream provider withdraws consent.
[Publication](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/RetainedCalculations.java) ·
[Scalar executor](../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/computation/FederatedScalarComputation.java)

For scientific replay the source `TRANSACTION` operation pages at most one committed source
transaction. The coordinator persists the changed input heads and their affected output
definitions with each completed C cut. Outstanding work holds that cut while the sources
continue writing. After recovery the worker uses the original source sequences to fetch the
inputs. It checks the current Hub subject and groups on each source, constructs a read-only
local actor, and opens a new semantic cycle with the approved in-process Reasoner. A missing
actor or required provider leaves the subscription degraded and eligible for retry. An expired
journal with retained calculations or semantic event watchers records the origin and last consumed sequence and stops
the worker. That gap requires a new baseline. Current result and historical result reads
recheck the grant, source receipts and provider policies, including when reopening shared bytes.

### Historical source reads

The optional `sequence` on delegated values and provenance requests selects a committed source
cut. The original lease must cover that sequence. The source checks the last header or
tombstone for that key at the requested sequence, its current visibility, the graph publication
and live `HISTORY` plus `VALUES` or `PROVENANCE` consent. It releases a historical participant
only when the selection includes it at both cuts. C writes the route, generation, lease and
sequence for eligible branches in the transaction publishing the projection revision. It prunes
these references after 256 cuts and clears them on rebind and deletion. Value bytes remain
in source storage. The replay worker renews near lease expiry, including on idle sources.
Source consent and the Hub grant can explicitly extend a delegated history lease up to their
common expiry, with a 24-hour maximum. Each renewal still requires current authority. The
ordinary on-demand lease retains its one-hour lifetime limit.

## Coordination and discovery

The `support/klab.support.cds` module provides `CdsServer`. Give its main class one JSON settings
file with `domain`, `ensemble` (three or more ZooKeeper voter endpoints), `bind`, `port`,
`history` (1–256 service transitions) and `certificates`. Each certificate fingerprint maps to
an `id`, certified HTTPS `endpoint`, service `type`, `readableServices` and `mayReplace`.
All CDS replicas for the domain use the same roster, clock discipline and ZooKeeper ACL identity.
Configure mutual TLS for the ZooKeeper client with `zookeeper.ssl.keyStore.location` and
`zookeeper.ssl.trustStore.location` and the corresponding credentials. Configure the front-end
HTTPS keys and trust with the JVM TLS settings. The domain state uses a creator-only znode.

Build the standalone JAR and its runtime dependencies from the repository root. Start the
front end with its configured TLS identity and the path to the deployment settings.

```powershell
.\mvnw.cmd -pl support/klab.support.cds -am package dependency:copy-dependencies -DskipTests -DincludeScope=runtime
$cds = "support/klab.support.cds/target"
java -cp "$cds/*;$cds/dependency/*" org.integratedmodelling.klab.cds.CdsServer cds-settings.json
```

On Unix use `./mvnw` and the classpath separator `:`. Configure the voters' secure client
ports in `ensemble`. All front ends that write the same domain need the ZooKeeper identity
authorized by its creator ACL.

For Hub bootstrap, configure `klab.federation.directory.domain` and
`klab.federation.directory.endpoint` on the Hub. The endpoint is the deployment's logical
HTTPS address for its CDS front ends. The Hub shares this routing header with enrolled Runtime
and dependency-provider certificates. List additional service certificate SHA-256 fingerprints
under `klab.federation.directory.certificates` for discovery-only readers. Each CDS replica
still checks its own certificate roster and quorum on catalog access.

On the participating services set `klab.federation.cds.hub` to the trusted Hub HTTPS URL,
`klab.federation.delegations.issuer` to its expected identity, and `klab.federation.cds.domain`
to the expected domain. The first call reads `GET /api/v2/federation/directory` over mutual
TLS and confirms the domain through `GET /api/v1/cds/domain` on the quorum. Successful bootstrap
is reused for the lifetime of the client. A failure retries on the next registration or lookup.
Restart the client to pick up a change to the logical CDS address.

A fixed installation can set `klab.federation.cds.url` directly. Configure one routing source
per service. Each service renews its 60-second lease every 20 seconds with current readiness.
An authorized Resources or Reasoner provider also advertises its dependency protocol. Fixed
native twin placements survive service lease expiry. Without CDS, an online caller can supply
authorized service advertisements. For detached access on fixed routes configure
`klab.federation.source.<runtimeId>.url` for each source.

The CDS base is `/api/v1/cds`. `POST /registration` announces or renews a certified incarnation.
`DELETE /registration/{incarnation}` withdraws it. `GET /services/{id}` returns a visible
live service. `POST /snapshot` pages a caller-filtered catalog at one revision. `POST /watch`
continues after that revision. A stale snapshot returns 409 and a compacted watch returns 410.
`POST /placements` registers a fixed native placement. `GET /placements/{twin}` locates it.
The service bounds a page at 64 services, a request body at 16 KiB and a domain at 768 KiB.
Successful reads and conditional writes pass through a ZooKeeper quorum transaction.
[CDS protocol](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/Coordination.java) ·
[Directory](../support/klab.support.cds/src/main/java/org/integratedmodelling/klab/cds/CoordinationDirectory.java)

## Replacing the projection host

Enable `klab.federation.placement.shared=true` on both Runtimes. They must use the same
authoritative Neo4j database and shared revision provider, configured with `klab.storage.shared.uri`.
The creator enrolls an active, flat, on-demand C. Enrollment freezes the fixed writer under
the graph lock, creates or verifies an immutable witness in C's revision namespace and publishes
the first managed epoch. The source hosts still authorize their own exports.

The destination administrator chooses one transfer UUID and retries with the same expected
epoch. A certified replacement with a live lease and deployment permission first calls
`/handoffs/prepare` on CDS. It verifies the immutable witness, installs the successor's
generation, epoch, process incarnation and host under the graph lock, then calls
`/handoffs/confirm`. CDS withholds the route while confirmation is outstanding. Each import
page and deletion compares its captured grant under the same graph lock. A paused reader
cannot turn a previously fetched page into a late write. A restarted process can finish its
host's existing transfer, then claim the next epoch for its own incarnation. A completed
deletion releases the source leases and retires the directory entry. Repeating the retirement
is idempotent. CDS returns 410 for that placement to an authorized viewer.

The supported sinks are the read-only projection's graph and lease cleanup. A disconnected
delegation identifies a specific coordinator. Scientific executors and external effects require
their own fence and recovery qualification. [Storage-side fence](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/SharedProjectionPlacement.java)

## Conformance tests

Run on JDK 21 from the repository root.

```shell
./mvnw -pl klab.services.runtime.server -am test -Dtest=ProjectTwinDeploymentTest,ComputationalClosureTest,ContextEventJournalTest,FixedHostCompositionRecoveryTest,SourceExportRecoveryTest,AuthorizedSourceExportTest,RuntimeTwinCompositionControllerTest,ClientTwinCompositionTest,Neo4jQueryCompilerTest,SharedRevisionStoreTest -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -pl support/klab.tests.federation -am test -Dtest=CoordinationDirectoryTest -Dsurefire.failIfNoSpecifiedTests=false
```

The recovery fixture uses two independent disk-backed Neo4j stores and an HTTP source peer. It
copies a closed checkpoint for the uninterrupted control, restarts the other host mid-import,
and compares projected IDs, URNs, names, origin keys and data heads. A second interruption occurs
inside a replayed source transaction after activation. The storage fixture publishes two real
numeric revisions and crosses a chunk boundary with a three-cell request.
[Recovery and window fixture](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/neo4j/FixedHostCompositionRecoveryTest.java) · [Delivery gates](FEDERATED_TWINS_IMPLEMENTATION_PLAN.md)

The placement fixture uses two HTTPS CDS front ends, per-peer certificates, three real voting
servers, two independent Bolt clients and a shared revision provider. It delays an old writer
across the graph fence and repeats the handoff after interruption. Its ZooKeeper peers use
a private digest ACL on loopback. A separate packaged-service check used three voting JVMs,
mutual TLS, a creator-only X.509 ACL and a temporary CA. The certified caller recovered the
same catalog after a CDS process restart. A deployment test with the installed Hub and service
PKI remains necessary. The separate `klab-hub` checkout contains the issuer, its Mongo protocol test and
the certificate-scoped bootstrap endpoint and test. Both endpoints compile against the
installed 0.11 libraries. Building the entire Hub locally still requires the legacy API
containing `CustomPropertyRest` and the Hub notification routes.
[Quorum and transport fixture](../support/klab.tests.federation/src/test/java/org/integratedmodelling/klab/cds/CoordinationDirectoryTest.java) ·
[Handoff fixture](../support/klab.tests.federation/src/test/java/org/integratedmodelling/klab/services/runtime/neo4j/SharedStoreHandoff.java)

### Cross-twin regression checks

The reference is the local live-parent and two-source build immediately before
cross-twin execution, on the same JDK 21 workstation. The new tests use
disk-backed Neo4j, the ordinary dataflow compiler, immutable numeric storage and
the production scalar executor. The reference and candidate each transferred
8,571 reply bytes in the separate interrupted two-source control (2 opens,
16 pages). The hierarchy fixture supplies a controlled
vocabulary and project. The federation fixture uses local service peers and
controlled Hub and provider decisions. The following are local fixture costs.
End-to-end production latency also depends on the network, policies, replay
interval, number of active consumers and model cost.

| Workload | Reference | With propagation |
| --- | --- | --- |
| Authorized single-source recovery | 6 snapshot records, 5 replay records, 10 pages, 3,052 JSON bytes including comparison | Same |
| Fresh two-source import | 2 opens, 6 pages, 69.88 ms (61.03–73.42) | 2 opens, 6 pages, 57.40 ms (48.13–116.04) |
| Prepare three ports over two native revisions, rainfall model | 2 receipts, 2 provider reads, 2 release checks, 3 semantic proofs, 1 batched model-port check, 0 window reads, 20.20 ms (16.88–21.15) | Same counts, 13.60 ms (12.51–16.46) |
| Two launches of a hierarchical template | 3 initialization submissions, 2 project revision reads, 0 repeated steps, 526-byte client hint | Same |
| New elevation on one site, two cells | No automatic child computation | Direct depth and downstream risk each advance once, 660.28 ms (610.35–1,346.92) including commit and verification |
| New storm on two routes to one registered sandbox | Revision notice only | One registration and one durable recipient receipt. No delivery to the other account or for a collective |

Times show warm medians and ranges. The child measurement follows recovery and
uses three more surveys in the reopened JVM. The test waits for both durable
publication and the activation callbacks, then reads both result histories and
values. One changed survey publishes a single batch of parent input stamps.
The compiler resolves a committed reference once per distinct ID in a live
sandbox, outside candidate discovery. Each active child with bindings checks
its pending inputs on a value wakeup. The first implementation ran one automatic
check on a rename for the bound sandbox. The value-write guard reduced this to zero while
the new name remained visible. A rollback, duplicate survey and change on a
different site produced zero extra output revisions.

The new three-source terrain case uses the same three-port preparation counts
as the two-source control and measured 24.70 ms (21.73–25.18). This is a new
workload with another source authorization and a different model. One new result consumed two
pinned windows. An unchanged sweep consumed none. Recovery restarted the
coordinator once with a pending result and once after publication. The two
recoveries took 2.61 s and 3.04 s, including cold startup. The watcher saw one
notice for each finished update. The two value revisions kept the original
output ID, a predecessor chain and independently readable historical evidence.

The storm test uses the source serializer for an individual and a collection.
It interrupts the second page of an import and reopens the host.
The test checks a pending behavior delivery in Neo4j, a duplicate route, a metadata
edit, a grant issued to the final view, three native cursor polls for three
origins, an expired cursor and ancestor withdrawal. The source's individual
event flag costs 23 bytes for a true value in compact JSON, including the
separator. No field is added to ordinary measurements. The test stops at
the durable behavior journal and local wakeup boundary. For a live deployment
also test the installed broker, account authority and handler side effects.

### Spatial events and independent coordinator verification

The [recovery fixture](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/neo4j/FixedHostCompositionRecoveryTest.java)
uses separate Neo4j stores for two HTTP source peers and a third Runtime that
owns neither input. It creates a pair and an overlapping read-only view,
watches both from a deployed template and subscribes its same-owner child.
The source writes a version-2 observed scheduler entry through the graph
transaction. The coordinator closes its graph, driver and scope registry
between start and end. Source scheduling and behavior execution are controlled
at the journal boundaries. The test verifies persisted delivery, independent
of a broker or an external action.

* Forecast and rolled-back start produced no phase deliveries. A triangular
  footprint excluded a monitor inside the bounding box but outside the path.
* At start two agents and one passive task matched. Each subscribed to both
  the semantic phase and general boundary, giving six pending deliveries.
  One agent then moved out of the path. On restart pending starts remained
  available for the normal delivery-time check. Only the other agent and the
  task acquired end deliveries. Two native phase receipts covered both routes.
* A changed start used two replay pages totaling 1,005 JSON bytes. A repeated
  refresh used two pages totaling 586 bytes and added zero deliveries. Each
  distinct native leaf was polled once, even through overlapping selections.
* The [source fixture](../support/klab.support.graphdb/src/test/java/org/integratedmodelling/klab/support/graphdb/neo4j/SourceExportRecoveryTest.java)
  restarted the exporting store between start and end. For the same storm the
  base profile returned one registration in 271 bytes. The event profile
  returned registration and both transitions with geometry in 1,017 bytes.
  Both took one procedure page. Reading the event cursor without current event
  authority failed. These counts exclude HTTP transport and enrollment.

The comparison uses the preceding registration-only build and the same JDK 21
fixtures above. Each timing is the median and range of three warm trials.

| Existing workload | Registration only | Spatial phases and host selection |
| --- | --- | --- |
| Single-source recovery | 6 baseline records, 5 replay records, 10 pages, 3,052 JSON bytes | Same |
| Two-source interrupted control | 2 opens, 16 pages, 8,571 reply bytes | Same |
| Fresh pair import | 2 opens, 6 pages, 57.40 ms (48.13–116.04) | 2 opens, 6 pages, 62.30 ms (62.04–75.00) |
| Three-port preparation, terrain | 24.70 ms (21.73–25.18) | 23.69 ms (20.84–24.57) |
| Three-port preparation, rainfall | 13.60 ms (12.51–16.46) | 12.71 ms (12.49–15.00) |
| Two template launches | 3 initialization submissions, 2 revision reads, 0 repeated steps, 526-byte hint | Same |
| Changed parent survey, two child outputs | 660.28 ms (610.35–1,346.92) | 685.44 ms (612.19–1,405.84) |

Both preparation cases kept two receipts, two provider reads, two release
checks, three semantic proofs, one batched port check and zero window reads.
A changed result still needed two pinned windows. An unchanged sweep needed
none. The phase evidence adds one graph write batch to a scheduler commit
containing observed boundaries and an occupied-geometry read when serializing
an individual event on an event lease. Neither runs per model port.

The legacy pair sent one 255-byte POST per unsupported request. Its warm
median changed from 2.376 ms (1.689–2.976) to 4.186 ms (3.607–4.663) on
the first broad run. The client now reuses the known source host and builds
one pair request. The client tests assert zero extra coordinator-ID lookups.
The revised run measured 2.505 ms (2.424–12.356). Alternating isolated builds
gave a median of warm medians of 2.676 ms for the previous client and 2.792 ms
for the revised client. The higher initial delay did not persist.

The separate native configuration lookup took 2.73 ms across nine warm reads
(previously 1.97 ms, isolated repeat 2.46 ms). It uses the existing configuration
path. The repeat confirmed the same initialization and revision-read counts.
No automatic input probe ran on rename. These local timings are not capacity
estimates for a deployed network.

Reproduce with JDK 21 from the repository root.

```sh
./mvnw -pl klab.services.runtime.server -am test \
  -Dtest=ClientTwinCompositionTest,RuntimeTwinCompositionControllerTest,SourceExportRecoveryTest,ContextEventJournalTest,FixedHostCompositionRecoveryTest,OccurrenceRegistrationTest,SimulatedDispatchTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

### Independent federation hosts

The cross-host tests use three independent embedded Neo4j databases, real
transaction journals, loopback HTTP source clients and controlled Hub,
Reasoner and dependency-provider decisions. The delegated transport uses
test doubles calling the Runtime and its persisted source policies. This
exercises authorization and recovery without a live multi-site PKI or broker.
The tests record the durable delivery boundary. They make no assumption
about an external handler running exactly once.

* Two independent views select the same weather and gauge twins in opposite
  order. The joint view makes two `LINEAGE` requests on enrollment and
  opens four streams. It keeps two native cursors and one publishing stream
  per parent. It receives one modeled storm start, closes its database and
  driver, then recovers the matching end with the same event identity and
  footprint. No new lineage discovery runs on retry, restart or idle refresh.
  Each idle refresh reads four pages totaling 1,254 JSON bytes. The two
  additional pages verify the independent publishers, even when empty.
  In the focused run the median idle refresh took 12.47 ms (11.53–13.46 ms)
  over three warm trials. This is a local HTTP measurement.
* A further view on D joins that joint root with a direct route to weather.
  It retains five streams. A new storm generates one registration despite
  the shortcut and two refreshes, with all three intermediate views idle.
  Deleting a required parent blocks the joint view. A flat publisher with
  a live downstream lease cannot enter handoff. Releasing the last lease
  restores eligibility.
* The first scientific host computes depth. It reopens once with pending
  work and again after publication. A second host catches up from its own
  saved cursor. Three depth values of 10, 5 and 2.5 m yield three bed heights
  of 90, 95 and 97.5 m in the second cell. The observation ID stays fixed,
  and the intermediate and last revisions reference their actual predecessors
  and input digests. Both calculations need two pinned windows per version
  and none on an idle sweep. The graph exposes the two incoming depth ports
  and the outgoing link to bed height. Withdrawing the first model's elevation
  consent blocks both the second host's graph and its retained result before
  another producer sweep.
* Each independently delegated publisher in this same-owner case incurs
  one local authorization read per export, one check per distinct producer
  origin and one check per named
  dependency. A result read additionally rechecks the contributing evidence
  at its producing hosts. Budget for those calls along a chain. A model's
  number of ports does not multiply origin discovery or window reads for
  repeated references to the same observation.

The reference is the preceding spatial-event build on the same JDK 21
workstation. The comparison uses the same service fixtures and three warm
trials after warm-up unless specified. The extra chained case is measured
separately. No changes were made to catalog admission or semantic ranking.

| Existing workload | Before | With independent parents |
| --- | --- | --- |
| Legacy unsupported pair, one POST | 255 bytes, 2.505 ms (2.424–12.356) | 255 bytes, 2.192 ms (2.169–2.332) |
| One source across restart | 6 baseline records, 5 changes, 10 pages, 3,052 JSON bytes | Same |
| Remote storm, start then idle | 2 pages and 1,005 bytes, then 2 pages and 586 bytes | Same, 6 deliveries then 0 |
| Fresh pair import | 2 opens, 6 pages, 62.30 ms (62.04–75.00) | 2 opens, 6 pages, 44.05 ms (37.18–44.51) |
| Three-port preparation, terrain | 23.69 ms (20.84–24.57) | 20.31 ms (16.68–23.98) |
| Three-port preparation, rainfall | 12.71 ms (12.49–15.00) | 11.14 ms (10.47–12.64) |
| Hierarchical survey change | 685.44 ms (612.19–1,405.84) | 681.76 ms (592.52–1,345.62) |
| Configuration lookup, 9 warm reads | 2.73 ms | 2.10 ms |

Three-port preparation retained two production receipts, two provider reads,
two release checks, three semantic proofs, one batched model-port check
and zero window reads. The template control retained three initialization
submissions, two launches, two revision reads, zero repeated steps, a
526-byte AMQP hint and zero automatic probes on rename.

The separate interrupted-import workload races two callers on the same
saved cursor. It used two opens and 17 pages (9,283 bytes), compared with
two opens and 16 pages (8,571 bytes) in the preceding run. Earlier runs of
the same race also ranged from 15 to 17 pages. Both callers can fetch the
same page before either commits its cursor. Only one checkpoint wins.
There were no duplicate observation IDs or extra pages on the subsequent
retry. A focused repeat with a shorter test order used 15 pages (7,909 bytes)
and the same two opens. Its fresh pair still used six pages, with a warm
median of 72.35 ms (65.70–92.13). Use the matching full-suite order in
the table for timing comparisons.

The [writer control](../support/klab.support.graphdb/src/test/java/org/integratedmodelling/klab/support/graphdb/neo4j/SourceWriteCostTest.java)
also ran twice on eight transactions of 32 native header updates. The three
controls produced zero replay rows. A single enrolled reader produced exactly
256 rows in each run, as in the [original qualification](FEDERATED_TWINS_IMPLEMENTATION_PLAN.md).
Warm medians in milliseconds were as follows.

| Writer | Original | New run | Repeat |
| --- | ---: | ---: | ---: |
| Detached | 12.280 | 32.030 | 28.285 |
| Idle journal | 10.350 | 28.208 | 32.561 |
| Detached with indexes | 8.703 | 30.998 | 38.639 |
| One active grant | 39.413 | 56.762 | 55.988 |

Absolute write times rose even with the listener detached. The difference
between enrolled and indexed detached runs was 30.71 ms originally and
25.76 and 17.35 ms in these trials. This fixture shows no increase in
journal rows or in that measured difference. The local timings vary too
much to predict a deployment's throughput.

Reproduce the two cross-host cases from the repository root.

```sh
./mvnw -pl klab.services.runtime -am test \
  '-Dtest=FixedHostCompositionRecoveryTest#independentlyHostedFederationsShareOriginsAndReplayOneStormAcrossRestart+computedDepthFeedsAnotherFederationThroughTwoUpstreamRestarts' \
  -Dsurefire.failIfNoSpecifiedTests=false
```

### Cross-organization verification

The link-policy run used the same embedded Neo4j, loopback and controlled
service fixtures described above. The new cases in
[`FixedHostCompositionRecoveryTest`](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/neo4j/FixedHostCompositionRecoveryTest.java)
exercise the following boundaries.

* A native owner restricts an existing reader to one observation. Its
  old cursor fails, a different issuer with the same username fails and the
  new snapshot and replay exclude other observations across restart.
  Changing another account's rule preserves the first reader's lease.
* A partner can discover the routes of an independently owned weather
  federation. Enrollment fails until the original provider also consents.
  The regional host receives the selected storm's start and, after restart,
  its end. The other storm stays out of the projection. Withdrawal by the
  publisher blocks both local and remote nested views.
* A partner consuming only the published depth and study area cannot attach
  to the publisher or open the private elevation feed. Across two publisher
  restarts the consumer follows depths 10, 5 and 2.5. Its own calculation
  yields 90, 95 and 97.5 using six pinned windows in total and zero on an
  idle sweep. Withdrawing onward consent blocks a retained read while the
  producer can still read its own version. Removing and restoring the
  reader's link cannot resurrect an older grant.
* A third account asks the second publisher to expose its result. Both
  immediate inputs consent. The request still fails until the original
  elevation provider names the third account too. Removing that last
  approval blocks discovery again and leaves the regional reader active.

In the same three-origin producer, five warm `LINEAGE` calls per account
followed one warm-up. Both paths made **three provider authorization calls
per request**. The two contributing providers received the recipient check
on those calls. The third supplied only headers. No value windows were
needed. The external reader adds a local lookup of its rule and a query
grouping selected calculation ports by origin. More hops may require
additional checks at earlier hosts.

| Reader | Input routes returned | Reply bytes | Median and range |
| --- | ---: | ---: | --- |
| Producer | 3 | 821 | 2.80 ms (2.61–3.46) |
| Approved partner, `PUBLISHED` | 0 | 264 | 3.18 ms (3.11–7.26) |

The following checks compare the previous independent-host implementation
with the link-policy build on the same JDK 21 workstation. These local
medians include fixture and storage noise. Use the work counts to size a
remote trial, then measure actual service latency and fan-out there.

| Control workload | Work before and after | Previous warm median | With link policies |
| --- | --- | ---: | ---: |
| Existing client request | 1 POST, 255 bytes | 2.192 ms | 2.285 ms |
| Fresh two-source projection | 2 opens, 6 pages | 44.05 ms | 43.17 ms |
| Idle four-stream composition | 4 pages, 1,254 bytes, no new lineage reads | 12.47 ms | 8.64 ms |
| Three-port elevation proof | 2 receipts, 2 provider reads, 2 release checks, 3 semantic proofs in 1 model-port batch, 0 windows | 20.31 ms | 14.71 ms |
| Same-owner chained model, same proof workload | Same counts as above | 25.16 ms | 26.16 ms |
| Two private terrain outputs | 2 revision reads, 0 repeated steps | 681.76 ms | 668.54 ms |

The single-source recovery control still transferred six baseline records
and five changes in ten pages totaling 3,052 JSON bytes. Eight transactions
of 32 header updates produced zero replay rows without an enrolled reader
and 256 with one reader in both builds. Writer medians for detached, idle,
indexed detached and enrolled respectively were 11.90, 11.66, 11.80 and
40.21 ms in this run. Compare the earlier two runs above before drawing
conclusions about elapsed time. The hierarchy fixture still emitted a
526-byte AMQP hint and made zero automatic prerequisite probes on rename.

Run the partner cases, client and HTTP checks from the repository root.

```sh
./mvnw -pl klab.services.runtime.server -am test \
  '-Dtest=ClientTwinCompositionTest,RuntimeTwinCompositionControllerTest,AuthorizedSourceExportTest,FixedHostCompositionRecoveryTest#linkRulesFilterSnapshotAndReplayAndRotateOnlyTheAffectedReadersLease+partnerFollowsOnlyApprovedOriginalEventsThroughALocalOrRemoteParent+partnerRecomputesAcrossRestartsWithoutPrivateElevationAccess' \
  -Dsurefire.failIfNoSpecifiedTests=false
```

### Hub group verification

The group tests extend the [cross-organization fixtures](#cross-organization-verification).
Each case uses a real Neo4j store and journals with controlled Hub identities
and inspection responses. They do not provision real Hub accounts.

* Two members of one group open independent exports. One member cannot
  use the other's cursor. A cached group, a similarly named group from
  another issuer and a case mismatch all fail. Two active group rules block
  access. A personal rule restores only its own observation selection.
  After reopening the database, removing membership blocks the old
  snapshot cursor even with membership on the managed user scope.
* An authorized group can connect to a local or remote `WITH_INPUTS`
  composition. The native storm producer must consent too. Exactly one
  start and one end for the selected storm reach the receiving journal
  across a restart. Another storm stays private.
* The calculation test assigns the link and direct grant policy to
  `REGIONAL` and the onward approval to `DEPTH`. After two publisher
  restarts the consumer has all three versions and still uses two pinned
  windows per version and none on an idle sweep. Removing either group
  in the next Hub decision denies the existing retained read. Two members
  of `MAPS` can receive the second publisher's result only after the
  original contributors consent to that group.
* HTTP tests cover an account-only document written before the extension,
  a group-only reader, missing and conflicting selectors and malformed
  permissions. `TwinGroupTransportTest` verifies backward-compatible
  serialization and the keys sent for onward approval.

The reference is the preceding account-only build. The same three-origin
producer makes three provider checks for each discovery, including the
header-only source. Five warm trials after one warm-up use the same local
fixtures. The synthetic `RETAIN` authorization body in the transport test
grew from 184 bytes for an account to 301 bytes for an account with two
distinct group keys. These 117 bytes allow each contributor to check the
final recipient on the existing call. The number of group memberships
does not multiply provider calls or model-port proofs.

| Reader | Reply size | Earlier median | Current median and range |
| --- | ---: | ---: | ---: |
| Owner in the account fixture | 821 bytes | 2.80 ms | 2.45 ms (2.40–2.84) |
| Account partner | 264 bytes | 3.18 ms | 3.25 ms (2.97–6.40) |
| Owner in the group fixture | 821 bytes | Same owner workload | 2.65 ms (2.19–3.13) |
| Group partner | 264 bytes | New case | 2.87 ms (2.77–6.10) |

The timings are local samples with overlapping ranges. A separate focused
run measured 3.61 ms for the group partner. Use the calls and payloads
when estimating capacity. A fresh two-source import still uses two opens
and six pages (43.17 to 38.11 ms). Four idle streams still require four
pages and 1,254 bytes (8.64 to 8.92 ms). Single-source recovery still
uses ten pages and 3,052 bytes. The three-port proof uses two receipts,
two provider reads, two release checks, three semantic proofs in one
model-port batch and no numeric windows. Its warm median in the original
elevation fixture moved from 14.71 to 14.03 ms. The two-output hierarchy
control still performed two revision reads, zero repeated steps and zero
prerequisite probes on rename. Its median moved from 668.54 to 684.52 ms.

Run the group cases with JDK 21 from the repository root.

```sh
./mvnw -pl klab.services.runtime.server -am test \
  '-Dtest=TwinGroupTransportTest,RuntimeTwinCompositionControllerTest,FederationSessionIdentityTest,FixedHostCompositionRecoveryTest#groupLinksUseFreshIssuerClaimsAndKeepEachMembersCursorPrivate+groupMemberFollowsAStormThroughLocalAndRemotePublishersAcrossRestart+groupConsentFollowsTheFinalRecipientAcrossTwoPublishersAndRestarts' \
  -Dsurefire.failIfNoSpecifiedTests=false
```
