# Restoring persistent digital twins

For stable user-agent identities, default selection on connection, and transactional perceived
geometry maintenance, see [Default observers](OBSERVERS.md). Connection configurations carry a
user-specific observer; the registered shared twin scope remains neutral.

This guide assesses reopening a twin after a runtime shutdown and records the incremental
restoration work begun on 2026-09-05. See [DIGITALTWINS](DIGITALTWINS.md),
[KNOWLEDGE_GRAPH](KNOWLEDGE_GRAPH.md), [STORAGE](STORAGE.md), and
the [federation implementation contract](FEDERATED_TWINS_IMPLEMENTATION.md).
Automatic resumption of an arbitrary simulation remains incomplete.

For a [live hierarchy or federation](DIGITAL_TWIN_COMMUNICATION.md), restore the
private dependency links and event receipts along with the observations and
their revision files. A live child checks outstanding inputs on owner reconnect.
A delegated composition can resume pending calculations under its grant without
an Engine connection. Both can process previously journaled behavior deliveries
under their original authority. A missing interval of observed events requires
reconciliation with the provider. Restoring a current observation snapshot alone
cannot reproduce that interval.

For the state that must be recovered together after data loss, see the
[graph backup and restore boundary](KNOWLEDGE_GRAPH.md#backup-and-restore-boundary).

## Current restoration path

`RuntimeService.declareContextScope` accepts an existing context ID and constructs a new
`DigitalTwinImpl`. Neo4j contextualization finds an existing Context rather than recreating it.
The new twin constructs a storage manager and scheduler. The process-local caches, executable
closures, transactions, and messaging subscriptions from the previous process no longer exist.

The persistence flags have different meanings. `EXPLICIT_ACTION` is persistent until explicitly
deleted. `IDLE_TIMEOUT` and `REINITIALIZED_ON_TIMEOUT` also have `survivesShutdown=true`, despite
`persistent=false`; their inactivity policies still apply. `SERVICE_SHUTDOWN` and `ONE_OFF` do
not promise survival. Code implementing restart must test the appropriate flag, not equate all
non-EXPLICIT_ACTION contexts with disposable data.

When a script, application or testcase finishes, its agent-owned session closes its `ONE_OFF`
twins and releases the session. Other twins keep running under their configured lifetime.
Explicitly closing a session still disposes its registered child twins.

The new `DigitalTwinImpl.shutdown()` releases scheduler subscriptions/timers and closes storage
without deleting graph nodes or durable files. Runtime shutdown uses this for locally hosted
twins outside the existing SERVICE_SHUTDOWN deletion branch. `dispose()` remains destructive.
This is not a general redesign of `ContextScope.close`, which still disposes the twin, nor a
barrier that drains all concurrently executing transactions. Quiescing work before shutdown
remains necessary for a fully crash-safe lifecycle.

## Implemented: transparent lazy storage reconstruction

`StorageManagerImpl.getStorage` now reconstructs positive-ID observations from their attributed
native strategy and graph shard descriptors. It no longer uses the existence of an arbitrary
`.dat` file in the context directory as evidence that the requested observation has data.
No descriptors means no existing storage; a descriptor with a missing/corrupt payload produces
an error when read, rather than being hidden by the directory check.

`StorageImpl` loads descriptors initially and restores each primitive buffer on its first scan.
Restored groups are sorted by shard index and validated for completeness, duplicate indexes,
declared count, and native type. Missing shard geometry fails explicitly: substituting the
observation's whole geometry can change a shard's size or partition boundaries. Read-only scans
require an existing slice and cannot allocate a fresh zero-filled replacement for missing data.
Writable execution can still allocate a new event slice.

Restoration uses the persisted native type and file-header validation. Current settings do not
reinterpret saved bytes. Histograms are rebuilt when buffers are restored; asking for aggregate
histograms may therefore load all shards. Reconstruction remains limited by KEYED dictionary
persistence, unsupported scanner remapping, generalized moving dimensions, and source data
versioning. Geometry coverage/overlap validation across all shards needs stronger tests.

## Implemented: additive actuator representation and bounded recompilation

Previously Neo4j stored textual calls, semantics, parent ID, and strategy, then adapted an
Actuator node to an empty `ActuatorImpl`. The additive version-1 representation now retains:

- identity, name, artifact type, actuator role, strategy, and child count;
- declared and resolved geometry, resolved coverage, and sharding strategy;
- structured service calls, including parameters omitted by source encoding;
- actuator data and annotations.

The original textual computation remains available for inspection. Structured JSON uses the
existing k.LAB serializer; it is a current-runtime representation, not a stable executable
format across arbitrary future code versions. The observation binding is obtained from the
`CONTEXTUALIZED_BY` relationship, not guessed by equating actuator and observation IDs.
Legacy/unknown schema versions do not fabricate executable service calls from their text.

On a cache miss for a persisted observation, the scheduler now follows its actuator link.
For exactly one actuator with complete structured calls, no child bindings, and universal or
full observation coverage, `CompiledDataflow.restoreLeafExecutor` recompiles a bound executor.
It does not run resolution, create observations, or reattribute native storage strategy. Current
component/resource availability and compilation checks still apply. The ordinary execution path
then uses the current execution scope and storage.

Multiple actuators, partial coverage, child/input bindings, and incomplete historical definitions
fail explicitly. New executable observations carry an execution-required marker, so missing
actuator links cannot silently become successful no-ops. Unmarked historical observations with
no implementation links cannot always be distinguished from acknowledged inputs.

This is intentionally not full `DataflowGraph` reconstruction. Its computation/adaptation methods
remain stubs. Replaying a whole twin, restoring a dependent actuator tree, and restoring arbitrary
component behavior require the revised model below.

## Implemented: a durable scheduler registry

Successful scheduler submission records `klab.scheduler.registered` in observation metadata and
marks the observation for update in the existing root transaction. Executor registration records
`klab.scheduler.executionRequired`. Geometry and event timestamps already persist with the
observation. These changes commit together with normal observation/provenance writes rather
than through a shutdown-only metadata write.

`KnowledgeGraph.getScheduledObservations` retrieves the committed registry through the owning
context's containment/membership paths. Neo4j failures are reported, not treated as an empty
registry. The scheduler restores subscriptions and finite time bounds from these observations
without calling their initialization executors or modifying saved timestamps. A separate unset
flag avoids confusing epoch zero with an uninitialized bound; open endpoints are not dereferenced.

This is the known observation-registration state, not a complete scheduler checkpoint.
`TimeEmitter` registrations/cursor are not currently wired into this graph state. Temporal
dispatch, aggregate resolution, event applicability, and durable event completion are still
incomplete. Reopened twins therefore do not automatically resume a clock. Existing databases
without registration markers are not automatically backfilled: “has an observation” does not
prove “was subscribed for temporal execution.”

## Actuator model decisions required for general reconstruction

| Area | Required representation and decision |
|---|---|
| Identity | Separate durable actuator-definition identity from output observation identity. Current API wording equates them while Neo4j allocates independent IDs. |
| Output binding | Explicit output observation reference, context/observer, plan version, and coverage. An observation may have several implementations. |
| Input binding | Ordered ports with aliases, referenced observation/actuator IDs, mediation, and dependency role. `HAS_CHILD` alone loses reference-site aliases and declaration roles. |
| Ordering | Distinguish declaration order from execution dependency rank. Compilation currently writes `rank`; the scheduler reads `sequence`. Migrate to one graph contract. |
| Execution kind | Initialization-only, transition, event, instantiation, and reusable computation; define which implementations may run again. |
| Coverage | Partition selection and conflict/precedence rules for multiple actuators, with explicit space/time coverage. |
| Requirements | Pin component/adapter/model/resource/worldview versions or checksums and define compatibility policy. Recompiling against the latest available plugin is not reproducible replay. |
| Parameters | Versioned typed values for expressions, lookup tables, classifications, local resources, geometry, annotations, and interactive inputs. Arbitrary Java JSON is not a permanent schema. |
| Side effects | Classify idempotent computations versus effectful actors/adapters; persist command/execution IDs and retry policy. |
| Evolution | Migrations, schema capabilities, legacy inspection, and explicit “not reconstructable” diagnostics. Never silently re-resolve an old plan. |

Introduce a versioned execution-definition DTO separate from the live actuator object. Persist
definitions and bindings through `GraphModel` and reconstruct an acyclic executable graph from
those records. Validate missing references, cycles, incompatible versions, and partial coverage
before registering any recovered executor. Memoize by definition/version and execution context;
do not key a dependency graph solely by an ID whose meaning changes during persistence.

## Complete scheduler checkpoint design still required

A checkpoint must include subscriptions and applicability, the schedule/calendar definition,
clock mode and logical time, last committed event per target, pending/failed work, dependency
versions, and an execution lease/generation. A single wall-clock timestamp cannot distinguish
an event that was emitted from one whose output committed.

Persist event completion and the observation/storage/provenance changes in the same transaction.
Write immutable/staged shard versions first, atomically publish their descriptors with event
completion, then acknowledge delivery or advance the emitter cursor. An emitted-but-uncommitted
event must be recoverable. External effects need idempotency keys or compensation; Neo4j rollback
cannot undo an HTTP request or already overwritten file.

Decide explicitly whether restart resumes automatically, remains paused, or catches up to now;
whether missed intervals are replayed individually or may be coalesced; how calendar periods
are represented; and how failures pause/retry/skip work. These are scientific execution semantics,
not implementation details. The current `TimeEmitter.Schedule` is useful for interval-generator
state but cannot establish transaction completion or these policies on its own.

## Remaining lifecycle gaps and implementation sequence

1. Quiesce submissions and drain/cancel work before releasing storage; implement explicit reopen,
   detach, suspend, and delete operations with persistence-aware authorization.
2. Restore the remaining saved configuration and service requirements before advertising a
   reopened scope. Validate requested options against the stored configuration. The Runtime
   already restores the configured context behavior and revalidates its binding on reconnect.
3. Implement idle reinitialization of stored execution state. Maintenance preserves unopened
   twins whose persistence survives shutdown and applies the idle deletion deadline to
   `IDLE_TIMEOUT` twins using their stored last-update time.
4. Implement/migrate the execution-definition and binding model; reconstruct complete dataflows
   without invoking the Resolver. Fail before execution if closure cannot be reconstructed.
5. Add transactional event checkpoints and source-versioned storage; restore schedulers paused,
   validate state, then resume under the chosen policy and a single execution lease.
6. Complete retained-version and orphan cleanup, durable messaging recovery, and upgrades
   across serialization and schema versions. Runtime shutdown closes its shared graph driver.

## Context behavior

A digital twin can host one k.Actors actor for its root scope. Set `behaviorUrn` on the
creation configuration to the URN of a `behavior` or `task` visible to the creating user.
The Runtime resolves the canonical URN and records its kind, source revision and original
principal in the same graph transaction that creates the Context. A failed admission aborts
creation. The stored configuration governs later connections, including requests specifying a
different URN. Omitting the option creates a twin without a root actor.

```java
var configuration = DigitalTwin.Configuration.builder()
    .name("Watershed").persistence(Persistence.EXPLICIT_ACTION)
    .behaviorUrn("watershed.supervisor").build();
var context = session.createContext(configuration);
var handle = context.getAgent();  // Available after activation.
```

The configuration JSON property is `behaviorUrn`. The twin URL builder accepts
`?behavior=watershed.supervisor`. In k.Actors, `context.new :behavior "watershed.supervisor"`
sets the same creation option. The actor's `self` is the borrowed `core.context` peer.
For example, `self.scope()` returns the authorized root scope of its own twin. A context
task gets the same read-only access as an observation task.

The root actor follows the binding states below. Its durable identity is the twin ID. Each
successful restart creates a fresh messaging handle. Fetch it with `context.getAgent()` after
reconnecting as the original principal. A focused scope resolves its own observation binding.
A preserving shutdown saves actor globals. An authorized reopen restores them before invoking
`resume`. The Runtime restores canonical subscriptions and scheduled semantic event phases.
Use `resume` to reinstall listeners and timers managed by the behavior itself. A missing principal or
revoked access leaves the actor waiting. An interrupted startup or a changed source pauses it.
Direct `@handle` messages address the live incarnation. [Context peer verbs](DIGITALTWINS.md#the-corecontext-kactors-actor)

A Runtime restart also clears its per-user service advertisements. On CONNECT, the Java client
sends the `klab-scope-advertisement: check` header. If the Runtime still needs the caller's
service routes, it replies with `klab-scope-advertisement: required` before reconstructing the
twin. The client sends its normal authenticated user-scope advertisement and retries CONNECT
once. A Java process that kept its old local peer can call `ClientContextScope.closePeer()`
before reconnecting by twin ID. Use the returned root and derive new observation scopes from it.
An already advertised caller needs just the original CONNECT. In the two-service HTTP
fixture, a cold reconnect adds one 225-byte advertisement and one CONNECT retry. A warm
reconnect sends zero advertisement bytes.

## Observation behavior bindings

A root observation transaction admits each effective `@bind` in the submitting user's scope.
Resources supplies the canonical behavior URN. The Runtime validates the declaration against the
individual output and records the URN, kind, source revision and authenticated principal alongside
the new observation. Source resolution is shared across members of the same authorized batch.
The durable binding key is the twin ID and the observation's permanent ID. [Authoring a binding](AGENTS.md#101-observation-behaviors)

| Durable state | Runtime action |
| --- | --- |
| `PENDING` | The observation and binding committed together. After commit, the Runtime claims the binding before constructing the actor and running its first `init` and `main`. An unclaimed record can still start on reopen. |
| `RUNNING` | The claim covers construction, startup and subsequent execution. A fresh Runtime that finds this state pauses the binding because an external effect may already have occurred. |
| `SUSPENDED` | A preserving stop quiesced handlers and saved portable globals and inherited state. An authorized reopen creates a new handle for the same observation, restores its checkpoint and durable subscriptions, and invokes `resume` before releasing pending events. |
| `WAITING_AUTHORITY` | The original authenticated principal or its current twin and behavior access could not be established. A later connection by that principal can retry. |
| `COMPLETED` | The actor finished. Its binding stays completed across restarts. |
| `PAUSED` | Execution failed, startup was interrupted, or the source or checkpoint could no longer be restored. The record retains the reason. |
| `RETIRED` | The observation ceased. Retirement commits with cessation. Explicit twin deletion removes its binding records. |

An individual with agent semantics may run a full `behavior`. Any observation may host a
`task`, including a passive quality. The task receives a read-only context and a detached
observation, including in its Java verbs. The stable principal identifies the account and its
issuing authority. The Runtime checks current access to the twin, the
behavior and its imported k.Actors sources on recovery. Another authorized viewer can reopen
the twin while the original principal is away. Annotations in twins saved before the binding
protocol carry no trusted execution history and remain dormant. [Runtime lifecycle](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/digitaltwin/ObservationBehaviors.java)

Bare dotted URNs require the updated annotation rule in `klab-languages`. Regenerate and deploy the
observable, observation, worldview, k.IM and k.Actors parser bundles together.

The restart test uses three Runtime service processes with the same on-disk Neo4j store,
a registered Java probe, and fixture Resources and Reasoner catalogs. The probe records lifecycle
calls by observation ID in a separate file. The test reopens first as another user, then checks
a different issuer for the same username, revoked twin and source access, and a source edit.
It also halts a process inside `init` immediately after a visible effect and a second observation's
commit. The next Runtime pauses the interrupted actor and starts the unclaimed observation.
Run this check from the services checkout after building the matching language bundles.

```powershell
.\mvnw.cmd -pl klab.services.runtime -am "-Dtest=ObservationBindingRestartIT" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

The local publication control commits 13 unannotated members and performs zero behavior
lookups, fetches, compilations or initializations on either revision. With two warm-ups and
seven measured JDK 21 runs, the median was 67.6 ms on `6b39d6914` and 72.1 ms with bindings enabled. For a
bound producer the reference launched zero actors. The revised 13-member run resolves and
fetches the behavior once, transfers one 10,747-byte JSON behavior document in the test
catalog, compiles once and initializes 13 distinct instances. A rolled-back batch launches
zero. [Publication fixture](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/InstantiationPublicationTest.java) · [Restart fixture](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/ObservationBindingRestartIT.java)

### Live federation check

The live check uses an authenticated local engine, the four operational services, the service
distribution's rebuilt parser bundles, and the federation's AMQP broker. It publishes a private
test project with a context behavior, an individual agent behavior, and a passive observation
task. It sends a different nonce to each handler and records the three incarnation URNs. Use a
fresh state file for a new run. Set `$runtimeProduct` to the Runtime product directory containing
the rebuilt service and language JARs.

```powershell
$state = Join-Path $env:TEMP ("klab-bind-" + [guid]::NewGuid() + ".properties")
java -cp "$runtimeProduct/*" tools/validation/ContextBehaviorLiveCheck.java seed $state
# Gracefully restart the hosting Runtime with the same graph and federation.
java -cp "$runtimeProduct/*" tools/validation/ContextBehaviorLiveCheck.java reopen $state
```

The second client reopens by twin ID, checks the two permanent observation IDs, discovers
three new handles, reads each pre-stop nonce and the `resume` phase, and requires a reply to
a new AMQP request from each actor. Both clients check the root actor's `self.scope()`
against the actual twin ID. The properties file contains public identifiers and test values.
[Live check source](../tools/validation/ContextBehaviorLiveCheck.java)

For 100,000 calls to `getAgent()` on an unconfigured root, the previous and revised clients
both made zero Runtime requests and returned zero handles. The JDK 21 warm medians over seven
runs after two warm-ups were 4.115 ms and 0.841 ms, respectively. A lookup on a configured
root reached the Runtime once, up from zero, to obtain its current incarnation.

## Verification

Focused tests include `StorageReconstructionTest` (partition order/completeness/type),
`ActuatorPersistenceTest` (structured call/data preservation and legacy behavior),
`StorageManagerImplTest`, `KnowledgeGraphLinkDirectionTest`, `DigitalTwinCommitTest`, and
`TimeEmitterTest`. The normal filesystem sandbox produced unresolved-class build failures;
the same offline production compile and the focused tests succeeded outside that sandbox.

Required integration coverage still includes a real service restart with an unread quality,
multiple time slices, legacy/corrupt shards, persisted leaf re-execution, unavailable plugins,
failed initialization, transaction rollback, shutdown during execution, and a Neo4j registry
round trip. Unit tests of descriptors do not establish crash-safe execution or automatic resume.
