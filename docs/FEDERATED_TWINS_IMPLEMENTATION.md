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
| `GET /sources/{id}?exportVersion=1` | `exportSource(DESCRIBE)` | Projection fields, generation and negotiated limits |
| `POST /source-exports` | `exportSource` | Open, validate, renew or release a grant, or read a snapshot or replay page |
| `POST` on the base path | `composeContexts` | Activated receipt containing request UUID, host and C |
| `GET /requests/{id}` | `compositionOutcome` | State, published revision and ordered source cuts for the creator |
| `POST /requests/{id}/refresh` | `refreshComposition` | Apply journal changes as the requesting user |
| `DELETE /requests/{id}` | `deleteComposition` | Cancel or delete the creator's intent |
| `POST /source-values` | `readSourceValues` | One bounded numeric window at an authorized published head |
| `PUT` or `DELETE /sources/{id}/policies/{grant}` | `RuntimeService.setSourcePolicy` on the source | The verified native owner grants or withdraws operations on the selected source |
| `POST /requests/{id}/delegation` | `bindCompositionDelegation` or `bindCompositionDependencies` | Reopens both branches and persists the named dependency manifest with the grant |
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

Version 2 of `TwinComposition` requests a read-only header projection. The body contains
`version`, `requestId`, `left` and `right`. Each source has `runtimeId`, `contextId`,
`focusPath` and optional `observerId`. Version 1 requests an executable twin. The source export
protocol has its own version and profile, `observation-headers-v1`. Its opaque snapshot and
change cursors are bound to an enrolled selection, generation and principal. Use the grant's
initial change cursor after finishing the snapshot. [Wire types](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/TwinComposition.java) · [Source protocol](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/SourceExport.java)

## Persistence, visibility and replay

Run the matching `klab.support.graphdb` service on each native source. Its
`EmbeddedNeo4jManager` registers the export procedures and indexes, loads the transaction
listener and starts expired-lease cleanup. An authorized source-header request with
`exportVersion=1` checks the profile before enrollment. An unavailable journal returns 501.
[Managed graph service](../support/klab.support.graphdb/src/main/java/org/integratedmodelling/klab/support/graphdb/neo4j/EmbeddedNeo4jManager.java)

The coordinator reserves one intent per verified issuer/subject and request UUID. The stored
ordered payload must match on retry. It opens both source grants before paging either snapshot.
Each page checkpoint, the imported rows and any new C-local IDs commit in the same Neo4j
transaction. A retry rereads the phase and cursor under the intent lock. The mapping key is the
source twin UUID, dataset generation and source record key within C. Tombstones preserve ID
reservations through resnapshot. Source requests run outside the local transaction.

Readers can attach only after both source transactions close and the host publishes its revision
and source vector. A bounded request that still has work returns HTTP 503 with `Retry-After`.
A different payload under the same key, or a stale query revision, returns 409. Source denial
returns 403, missing resources 404, expired grants 410, unsupported selections 422 and a source
lease limit 429. A host without the requested activation profile returns 501.

The graph facade presents observation headers and the profile's directed relationships under
synthetic context, provenance and dataflow anchors. Use `Query.atProjectionRevision(long)` for
ordered continuation. Each header query checks both source grants once, independent of the number
of result rows. Observation and membership navigation use this same view. A current C-owned
result retrieved by its exact ID additionally requires access to the named dependency providers
and its historical source publications.
[Coordinator](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/FixedHostCompositions.java) · [Graph facade](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/ProjectionGraph.java)

A whole on-demand local composition may occupy a source slot. The coordinator expands its
transitive ancestors before acquiring a lease, pins each distinct leaf generation and rejects a
cycle or conflicting selection. A lookup checks up to 32 ancestor roots locally and each of up
to 16 distinct source authorities once. Losing an ancestor to deletion, delegation or a managed
placement makes the nested view inaccessible. Original two-branch intents retain their IDs and
order. [Lineage](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/CompositionLineage.java)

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
2. The signed-in creator calls `HubDelegations.issue` with the two source selections, their
   enrolled twin UUIDs and generations, C's exact context ID, the coordinator's Runtime ID and
   an expiry within 24 hours. The Hub persists the grant in Mongo. It returns an opaque reference.
   The issuer and subject come from current authentication. Each source owner installs an
   independently expiring policy naming the same grant, issuer, subject, C, host and selection.
3. Use `HEADERS` to follow the selected journal, `VALUES` for numeric windows and `PROVENANCE`
   for producing activities. `DERIVE` and `RETAIN` express consent for computation and retention
   of its outputs. The source enforces the intersection of its policy, the Hub grant and the
   current native ACL. A policy change rotates the delegated lease namespace.
4. Bind the reference at C. The host persists the intent and grant reference in Neo4j. Every
   five seconds it scans a maximum of eight subscriptions for this host and resumes the stored
   cursors. The follow status is `ON_DEMAND`, `CURRENT`, `RESYNCING` or `DEGRADED`. Incomplete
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

Issue version 2 of `TwinDelegation.Issue` when C needs assets beyond the two source twins.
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
same identity as the third argument of `SourceValues.Inputs`. Both source policies must match
the bearer actually recorded on that publication. The provider resolves the term and C's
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
revision writes on C, and enable the managed journal on both source Runtimes. For filesystem
storage set `klab.storage.provider=shared` and `klab.storage.shared.uri` to the shared object
namespace. A deployment using managed storage settings supplies the equivalent writable
namespace. Select two whole native source roots, a named saved model and an authority revision.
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
view covers the two source projections. Result history is available through `ResultLookup`.
[Publication](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/RetainedCalculations.java) ·
[Scalar executor](../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/computation/FederatedScalarComputation.java)

For scientific replay the source `TRANSACTION` operation pages at most one committed source
transaction. The coordinator persists the changed input heads and their affected output
definitions with each completed C cut. Outstanding work holds that cut while the sources
continue writing. After recovery the worker uses the original source sequences to fetch the
inputs. It checks the current Hub subject and groups on each source, constructs a read-only
local actor, and opens a new semantic cycle with the approved in-process Reasoner. A missing
actor or required provider leaves the subscription degraded and eligible for retry. An expired
journal with retained calculations records the origin and last consumed sequence and stops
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
./mvnw -pl klab.services.runtime.server -am test -Dtest=FixedHostCompositionRecoveryTest,SourceExportRecoveryTest,AuthorizedSourceExportTest,RuntimeTwinCompositionControllerTest,ClientTwinCompositionTest,Neo4jQueryCompilerTest,SharedRevisionStoreTest -Dsurefire.failIfNoSpecifiedTests=false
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
