# Digital twins in k.LAB

A digital twin keeps what k.LAB knows about a subject, where and when those observations
apply, and how they were produced. To prepare a twin for a specific scientific
or operational decision, [deploy a k.IM project directly](DIGITAL_TWIN_DEPLOYMENT.md#deploy-one-twin-for-a-decision).
The project establishes the study's model scope and initial observations. The
deployed twin gives the team one place to inspect results and return to the same evidence.

Choose a topology when deciding **who should see the next change**. A field
team may want one shared record of a river basin. Students studying that
basin may each need a private experiment starting from the same measurements. Two agencies
may need a joint view while retaining control of their own records. Each can
[choose what a partner may link to](TWIN_LINK_PERMISSIONS.md) by account
or Hub group. One might
publish a flood forecast alone. Another might also offer the underlying
weather feed, subject to the weather provider's independent approval.

See [How digital twins communicate](DIGITAL_TWIN_COMMUNICATION.md) for a comparison
of value updates, observed events, authorization, delivery across hops and restart
behavior. It follows an elevation calculation and a storm through the different
deployments.

## Choose a topology

| What you want to do | What to open or deploy | What changes together |
| --- | --- | --- |
| Prepare a working twin for a specific case | [Deploy a project directly](DIGITAL_TWIN_DEPLOYMENT.md#deploy-one-twin-for-a-decision) | The project initializes one working record. Reopen its twin URL to continue. |
| Explore a question from scratch | Create a context in Modeler | Add the subject and initial observations interactively. |
| Work on the same record as a team | Grant access to that twin and give colleagues its **twin URL** | Authorized changes go to the same twin. Each connection can have its own observer and focus. |
| Let each user choose an area or recompute with their own data rights | [Independent template](DIGITAL_TWIN_DEPLOYMENT.md#offer-a-template) | Each deliberate visit runs the project for that user. Every result belongs to that instance. |
| Give each user a private scenario that follows a changing world | [Hierarchical template](DIGITAL_TWIN_DEPLOYMENT.md#follow-a-live-parent) | One publisher maintains the parent. Every child reads its latest committed observations and events and adds its own results. |
| Combine independently managed sources that can keep changing | [Federate twins](FEDERATED_TWINS.md) | One view follows authorized sources. A scientific composition can recompute its own results from up to 16 distinct source streams. |
| Connect independently operated federations | [Use whole composed roots](FEDERATED_TWINS.md#nest-a-composition-or-move-its-host) | Each host follows original events once and can use another host's published result in a local model. Each provider controls access. |
| React to occurrences reported by another provider | [Watch a composition](FEDERATED_TWINS.md#notify-a-deployed-twin) | A deployed twin can receive one registration per storm or earthquake. Its observations can react to modeled start and end inside the affected area. Make external actions idempotent on retry. |
| Show selected content to guests | [Publish a read-only view](DIGITAL_TWIN_DEPLOYMENT.md#publish-a-read-only-guest-view) | Guests see the owner's publication. No new working twin is created. |

A **twin URL** (`/dt/{id}`) reopens a particular instance. A **template URL**
(`/dt-templates/{id}`) starts a new one. Save the first URL if you want to continue
yesterday's experiment. Use the second to start over. Lifetime is a separate choice.
A temporary sandbox can become permanent if its owner qualifies under the template policy.

## How a hierarchy works

A basin authority publishes a **hierarchical template**. The project establishes a grid,
an observer and initial measurements once. The publisher keeps the parent twin open for
updates. Each launch creates a private child on the same Runtime.

```text
              Publisher's basin twin
        new rain reading, then a flood event
                  /                  \
           read-only                read-only
               /                        \
      Ana's sandbox                  Ben's sandbox
      drought scenario               restoration scenario
```

When a gauge reports rain, both users can resolve against the new reading under the
same observation ID. Ana can attach a result to the inherited basin without changing
the parent. Ben sees the rain and his own work. Neither the authority nor Ben can see
Ana's results through this link. Each child has its own behaviors, scheduler and
storage. Only the publisher can change inherited data through the parent.

An ordinary update to the parent is visible to existing children. **Publishing a new
template version** creates a different parent for future launches. Ana and Ben keep
following the original one, even across a restart, promotion or withdrawal of the
launch URL. Only a published template spawns children. To [spread launches across
hosts](DEPLOYMENT.md#runtime-hosting-private-sandboxes), publish on each host and
route new visits to its template. Each host then has its own independently evolving parent.

Choose this mode only when **every sandbox may read the entire parent, including
future observations, values and events**. Keep restricted work in another twin.
Choose independent templates for user-specific data rights, different extents or
editable starting observations. A local hierarchy needs no CDS or ZooKeeper.

## Reacting to change

A child can use the same observation and event handlers as a standalone twin. A
flood handler can recompute Ana's local risk map after the authority reports a flood.
Parent events carry their origin and use the child's context for delivery. Connected
clients receive an AMQP change notice on their own context exchange. The IDE
refreshes its graph while keeping the user's focus. In the Runtime web explorer,
reload the view to see new measurements. The client timeline includes parent and
child transitions with their original IDs. An offline behavior resumes from its
journal within the retention window.

When a private calculation uses an inherited quality on the same bearer, the
child records the executable dependency. A new elevation for that site can
update depth and then risk in one private transaction. An offline child catches
up to the latest state on owner reconnect. Merely declaring that one quality
`affects` another supplies no executable model.

A [federated view](FEDERATED_TWINS.md#notify-a-deployed-twin) can follow remote
sources while the Engine is offline. Bind selected inputs to a retained result for
automatic computation. Install a watch to receive new observed events or a notice
when the combined revision is ready. A watch gives no access to the underlying
values. Those reads require the receiver's own authority.

## Which models resolve here

A project with a `digitalTwin` definition specializes resolution in **every k.IM
namespace**. The project's models default to `project private` even when declared
`public`. Explicit `private` models remain local to their namespace. Within the twin,
eligible project models take precedence over general network alternatives. A child
retains that same project context. For example, a basin-specific runoff equation can
win inside the basin project without becoming a default for other watersheds.

Visibility follows the project that defines the deployment. A child cannot publish
its models upstream by using a parent observation. Watching a composition or exposing
a twin as a source grants no model visibility to a peer. Project access, data export
and delegated use of a named model revision each have separate checks.

See the [project setup and examples](DIGITAL_TWIN_DEPLOYMENT.md),
[Runtime and API contract](DIGITAL_TWIN_DEPLOYMENT_IMPLEMENTATION.md),
[federation design](FEDERATED_TWINS_IMPLEMENTATION_PLAN.md) and
[service deployment guide](DEPLOYMENT.md).

## Reading the implementation notes

The original component review below dates from 2026-09-05. For current restoration,
storage, scheduler and shutdown behavior, follow [persistent twins](PERSISTENT_TWINS.md).
For the surrounding architecture see [k.LAB](KLAB.md), [scopes](SCOPES.md),
[resolution](RESOLUTION.md) and [provenance](PROVENANCE.md).

## Concept and architectural position

A digital twin is a contextualized, semantically typed graph of observations and the history
of activities that produced them. It represents a real or hypothesized system, including
entities, qualities, relationships, processes, events, and observers. Numeric arrays alone
are insufficient: their observable, geometry, observer, dependencies, and provenance make
them observations that k.LAB can interpret and reuse.

The Resources service supplies knowledge and implementations; the Reasoner supplies semantic
interpretation; the Resolver builds a plan; the Runtime executes that plan and owns the twin.
The runtime knowledge graph is distinct from the Reasoner's worldview ontology. A concept
describes what can be observed; an observation records a particular realization in a context.

A `ContextScope` is the authorized handle and current position in a twin. Its identity,
observer, focus, service catalog, transaction, and messaging accompany operations. A focused
scope produced by `within(...)` does not create an independent twin. Likewise, the peer scope
reconstructed in another service points back to the owning runtime. Connecting independent
twins creates a separately authorized composition with its own ID and source cursors.

## Public API and object ownership

[`DigitalTwin`][dt] exposes three main components, configuration, transactions, provenance,
dataflow views, and disposal. [`DigitalTwinImpl`][impl] constructs a contextualized Neo4j graph,
a `StorageManagerImpl`, and a `SchedulerImpl`. The runtime's main graph provides the database
connection and context catalog; contextualized graphs share that database connection.

| API | Responsibility and current boundary |
|---|---|
| `getKnowledgeGraph()` | Assets, relations, history, descriptors, and queries; not primitive array payloads. |
| `getStorageManager()` | Per-observation data and native shards; see [STORAGE](STORAGE.md). |
| `getScheduler()` | Executor registration, initialization, dependencies, and intended temporal reactivity. |
| `transaction(...)` | Provenance-bearing transaction tree, normally managed by the service context. |
| `getProvenanceGraph(context)` / `getDataflowGraph(context)` | Graph projections; the implementation currently constructs both with the root scope, ignoring the supplied context. |
| `getOptions()` | Creation configuration; this review corrected the server constructor to retain the finalized configuration. |
| `isClient()` / `dispose()` | Ownership/lifecycle boundary; current server behavior needs correction, discussed below. |

`Configuration` carries identity, name/description, owner, access rights, runtime/service URLs
and service ID, persistence and timeout, an optional observer, behavior URN, and sharding
strategy. Configuration validation and runtime scope creation must establish a usable context
before publication. A requested federation ID is not general authority to create arbitrary
identities. Configuration messages are descriptors, not serialized live scopes or capabilities.

[`ClientDigitalTwin`][client] and `ClientKnowledgeGraph` are partial client representations.
They retrieve and cache runtime state and integrate commits. They are not autonomous copies
of server storage and execution. A loaded client subgraph must not be mistaken for the whole
twin, nor for a restart-safe replica.

## Knowledge graph

The graph records runtime assets and their relationships, including observation containment,
cohort membership, dependencies, provenance activities, agents, plans, actuators, geometry,
and shard descriptors. Context, provenance, and dataflow roots provide entry points. Different
projections answer different questions without introducing separate authoritative histories.

An observation may have `HAS_DATA` links to physical shard descriptors and `AFFECTS` links
relating its computation to others. `HAS_CHILD` and `HAS_MEMBER` represent different structural
roles; a cohort catalogs observations sharing an observable without making those observations
identical. Semantically equal observations can have different identities, geometries, or
provenance and must remain distinct.

The graph API supports direct lookup, link traversal, a query builder, and database transactions.
The actual Neo4j query implementation supports only part of that contract. Asset numbers are
local to a database. A composed view allocates a stable ID for each source twin,
generation and record key. Use those IDs inside the view and keep origin
information for provenance. A child instead shares the parent's database and
uses the original observation IDs. Its private links start at child-owned anchors.

[KNOWLEDGE_GRAPH](KNOWLEDGE_GRAPH.md) describes persistence, querying, transaction boundaries,
the client projection, and the defects found in this review, with reproduction cases.

## Storage

Storage holds the primitive values associated with quality observations. A storage manager
indexes `Storage` objects by observation ID; each storage has time-indexed groups of shards,
and each shard owns a primitive buffer. Components access these through typed scanners.

The dataflow compiler attributes the native sharding strategy before allocation. Type,
geometry, fill curve, and split policy define the buffer contract. Compatible float/double
scanner adapters mediate precision without allocating a converted data cube. A different
geometry, key dictionary, or unit cannot be reconciled merely by concatenating buffers.

Initialization selects timestamp zero; later slices use the event start. Successful execution
finalizes histograms and, under durable persistence policies, writes data files. The scheduler's
execution path flushes storage before linking new shard descriptors or updating existing ones
in the transaction. The graph retains descriptors; the files retain primitive payloads.

Graph commit and filesystem persistence are not one atomic resource transaction. Data may
have been written or in-memory identities changed before a graph rollback. Recovery therefore
needs staging, orphan cleanup, and a rule for authoritative committed versions. The existing
flush ordering protects against publishing a descriptor before its file is complete, but does
not provide a general rollback of overwritten data. See [STORAGE](STORAGE.md) for details.

A hierarchical child reads the parent’s committed shard descriptors through the
local storage manager and writes its own files. [Federated value access](FEDERATED_TWINS.md#compute-and-retain-an-observation)
instead uses a source-authorized revision and a bounded window. A retained result
belongs to the composed twin. Neither path passes a writable source buffer to a
consumer.

## Scheduler

### Contract and initialization path

[`Scheduler`][scheduler-api] associates executable contextualizers with observations, submits
observations, reports temporal bounds/resolution, and supports a switch to real time.
Events distinguish initialization from subsequent changes. Executors take a geometry, event,
and context scope and return success/failure. Persisted service calls are intended to support
executor reconstruction.

In [`SchedulerImpl`][scheduler], construction creates an initialization event and posts it to
a Reactor replay sink. `submit` rejects empty observations, registers geometry time bounds,
installs a subscription, and explicitly initializes the observation. Initialization recursively
walks incoming `AFFECTS` links, groups prerequisites by sequence, and runs each group on virtual
threads before running the target executor. Quality execution flushes storage, updates
histograms and shard descriptors, then records event timestamps in the current transaction.

The timestamp checks try to avoid recomputing already handled dependencies. Substantial quality
initialization receives special treatment through a zero timestamp. These checks are not a
concurrent execution lock, a causal history, or an exactly-once guarantee.

### TimeEmitter versus scheduler integration

[`TimeEmitter`][emitter] implements fixed-duration registrations, simulated time, real-time
timers, stopping, and schedule serialization/reconstruction. Subclasses receive emitted
intervals through `emitEvent`. Its tests exercise those mechanics independently.

The enclosing scheduler is explicitly described as a stub in its source. It creates an ordinary
`TimeEmitter` with an empty callback, does not register the observed temporal extents with it,
and leaves schedule reconstruction commented out. Its subscription filters out initialization;
`handleEvent` handles only initialization. Consequently this subscription performs no temporal
contextualization. `checkApplies` also returns true unconditionally. Successful initialization
must not be advertised as a working time-driven twin.

### Problems found and required regression cases

These are source-review findings unless an executed reproduction is explicitly identified.

| Priority | Finding and consequence | Repair and regression case |
|---|---|---|
| High; fixed in this change | Neo4j incoming `getLinks` reversed endpoints; recursive `AFFECTS` traversal could visit its own target indefinitely. | Corrected graph direction; added incoming/outgoing result-adaptation regression tests. Full persisted execution still needs integration coverage. |
| High | No temporal integration, as described above. | Wire emitter registrations and callbacks to event-local execution scopes/transactions; assert a later interval changes values and commits provenance. |
| High | The executor cache is capped at 200; execution calls `getIfPresent`, so eviction silently skips work and returns success. Its unused loader also returns a success-only placeholder. | Reconstruct executors or fail explicitly; submit more than 200 executable observations and revisit the first. |
| High | No visiting set or per-event shared future protects dependency recursion. Cycles can recurse indefinitely; a diamond may execute a shared dependency concurrently. | Validate dependency cycles and deduplicate each observation/version/event run; test cycle and diamond graphs. |
| High; fixed in this change | Sequence was read from the first outgoing `AFFECTS` edge of the prerequisite rather than the specific incoming edge being traversed. | Now uses the current link's sequence; a multi-edge scheduler integration regression remains desirable. |
| High | `TimeEmitter.register` reuses an overlapping in-phase registration without extending its range. | Merge ranges or retain separate logical registrations. An executed Java 21 probe registering `[0,4000]` then `[2000,6000]` at 1 second returned one ID and emitted only through 4000. |
| Medium | Coalesced registrations have one ID with no reference count; `unregister` removes the shared cadence. | Separate subscriber lifetime from physical event coalescing; remove one of two subscribers. |
| Medium | `switchToRealTime(until)` passes `until` to an emitter method whose argument is a logical starting epoch, not a termination boundary. | Define the boundary contract and translate explicitly; test a finite real-time run. |
| Medium | Scheduler resolution is never assigned; epoch zero doubles as an unset marker. `notifyTime` assumes non-null endpoints. | Model unset/open time explicitly and update resolution; test absent, open, zero, and pre-epoch times. |
| Medium | Replay retains all events; successful subscriptions are not retained for disposal. | Bound replay and persist a cursor; cancel subscriptions and close the emitter with the twin. |
| Medium | Replaying non-initial events occurs when subscribing, before explicit initialization. Currently inert, this becomes an ordering hazard when handling is implemented. | Initialize or restore state before admitting replayed events; test a late subscriber. |
| Medium | Failed dependency futures return false without preserving their causes in the first failure check. | Propagate concrete failures into the activity and scope; test a throwing prerequisite. |

After wiring events, create a fresh execution transaction for each accepted event. The scope
captured at submission may belong to a completed transaction and must not be reused as the
mutable execution context for future callbacks. Use event-local geometry, retain source
revisions, and define when successful execution becomes visible before advancing the cursor.

## Transactions and observation lifecycle

1. A service context assembles an observation and creates a provenance activity/transaction.
2. Resolution contributes a dataflow; compilation attributes storage and registers executors.
3. Initialization executes dependencies and target computations. Secondary observations may
   contribute child transactions to the same root.
4. Children share the root graph, modifications, failures, cohort geometry updates, and
   contextualizers. A child commit returns `INTERMEDIATE_COMMIT_ID` (zero), not a database commit.
5. Root commit reserves a commit ID, prepares observation metadata, stores assets, applies
   modifications, and creates relationships in a graph transaction. Observations receive IDs
   and URNs before provenance activities snapshot those URNs.
6. Closing the graph transaction commits it. The twin builds and caches a `KnowledgeGraph.Commit`,
   finalizes the submitted target, and unregisters the transaction. Failure returns `-1`.

The commit descriptor contains added/modified/deleted asset sets and relationship triples.
The implementation caches these descriptors for at most 200 entries and ten minutes of
inactivity. They support prompt client synchronization, not durable replay. There is no
distributed atomic commit implied by a local transaction tree.

An additional failure boundary deserves a regression test: `DigitalTwinImpl.commit` calls
`kgTransaction.fail` from the catch outside try-with-resources. For an exception thrown by
the transaction body that did not already mark the graph transaction failed, resource close
can commit before that catch runs. Explicitly mark failure before closing, or change the graph
API to explicit success/commit with rollback by default. Database-helper exceptions and
application exceptions must both be tested.

## Persistence, cleanup, and implementation discrepancies

The API offers `ONE_OFF`, `IDLE_TIMEOUT`, `SERVICE_SHUTDOWN`, `REINITIALIZED_ON_TIMEOUT`, and
`EXPLICIT_ACTION` persistence policies. Their intended lifetime is explained in [SCOPES](SCOPES.md).
The following source details prevent treating that lifecycle description as a blanket guarantee:

- This review fixed the server constructor's unassigned configuration field; `getOptions()` now
  returns the configuration used to contextualize the graph.
- This review fixed server `DigitalTwinImpl.isClient()` to return false, as required by the
  interface's ownership rule.
- `ServiceContextScope.close()` unconditionally calls `digitalTwin.dispose()`; `dispose()` deletes
  the context graph and clears storage. It does not itself branch on persistence. Closing a peer,
  releasing a handle, stopping a runtime, and deleting durable state need separate operations.
- Disposal does not close the scheduler's emitter or subscriptions. Neo4j client `shutdown()`
  is empty; shared driver ownership needs an explicit service-level close.
- Provenance/dataflow methods ignore their passed context. Focused views need tests that ensure
  they honor observer and context filtering.

Only the configuration and ownership-flag defects in this list were fixed here. The remaining
lifecycle issues are particularly relevant to distributed twins: closing a composed view must
never dispose either source twin.

## Verification and source map

The review traced the API, scopes, twin transactions, Neo4j backend, client graph, scheduler,
emitter and AMQP transport. The original sandboxed build attempts failed during upstream
compilation. Subsequent offline builds outside that sandbox compile through the runtime server
and run the focused scheduler, commit, storage, actuator and query regression suites.

`KnowledgeGraphLinkDirectionTest` verifies adaptation using fake results. The added
`Neo4jQueryExecutionTest` executes child queries against isolated embedded Neo4j, including
nested provenance and foreign-context exclusion. `KnowledgeGraphNeo4jContractTest` remains
commented out. Restart, production authorization, allocation concurrency and complete scheduler
execution still need integration coverage. See [KNOWLEDGE_GRAPH](KNOWLEDGE_GRAPH.md) for the
implemented query contract and [PERSISTENT_TWINS](PERSISTENT_TWINS.md) for restart work.

[dt]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/digitaltwin/DigitalTwin.java
[impl]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/digitaltwin/DigitalTwinImpl.java
[client]: ../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/digitaltwin/ClientDigitalTwin.java
[scheduler-api]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/digitaltwin/Scheduler.java
[scheduler]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/digitaltwin/scheduler/SchedulerImpl.java
[emitter]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/digitaltwin/scheduler/TimeEmitter.java

## The `core.context` k.Actors actor

The Context actor is an authorized proxy to a `ContextScope` and its digital twin. Import
`core.context as context`. Its verbs expose graph queries, existing storage, scheduler information,
and cohort membership without silently starting resolution or scheduling work. Pair it with
[`core.inspector`](TESTING.md) to assert the resulting assets.

### Creating, borrowing, and focusing contexts

| Verb | Contract |
| --- | --- |
| `context.new` | Create a twin in the calling agent's session. Default name `Unnamed context`, persistence `ONE_OFF`, and access rights derived from the session. Accepts a positional name/Persistence or `:name`, `:description`, `:persistence`, and `:behavior` (the k.Actors URN to bind to the twin). Persistence constants match enum names ignoring case. |
| `context.current` | Borrow the calling agent's existing context; fail explicitly if it has none. |
| `context.wrap(scope)` | Borrow an existing `ContextScope`. No new twin, registration, or ownership transfer. |
| `ctx.focus(:within observation)` | Return a separate proxy focused within an observation. The original proxy is unchanged. |
| `ctx.focus(:source observation :target observation)` | Return a proxy using `ContextScope.between` for subsequent relationship submission. Both endpoints are required. |
| `ctx.close` | Explicitly close the underlying scope according to its persistence policy. This affects other proxies to that context too; it does not merely discard the wrapper. |

A behavior configured on the twin receives this Context peer as `self`. Other actors can
borrow their context with `context.current`. [Binding and reconnecting a context behavior](PERSISTENT_TWINS.md#context-behavior)

Creation through `context.new` in a testcase registers the new context with testcase cleanup.
Borrowed and focused proxies do not independently register or close their underlying twins.
Creating a proxy does not confer authorization to access another user's context. No verb here
opens an arbitrary context ID or remote URL.

`ctx.submit(...)` remains the observation submission supplier. It accepts observation definitions,
URN literals, semantic literals or resolved `Observable` values, and geometry. `:within` selects a
focused scope; `:source` and `:target` together select a relationship scope. These alternatives are
mutually exclusive and malformed or incomplete focus options fail instead of being ignored.
Selection now occurs before observation construction, so the builder and runtime submission use
the same focus. `:namespace` and `:project` retain their resolution-constraint meanings. Each call
attributes provenance to its calling agent; the proxy does not retain the first caller's identity.

```kactors
ctx <- context.new("Regional checks" :persistence ONE_OFF)
region <- ctx.submit('staging.vxii.basic.regions.france')
regional <- ctx.focus(:within region)
elevation <- regional.submit({{ geography:Elevation in m }}
    :namespace "staging.vxii.basic" :project "klab.staging.vxii")
assert inspector.viable(elevation !nodata)
```

An assignment waits for the submission result; a reactive call may use match branches. No explicit
scheduler submission is needed: the runtime owns the observation lifecycle and its transactions.

### Extracting assets with `query`

`ctx.query(...)` returns the first matching asset, or null. `+all` returns an iterable list snapshot,
including an empty list when nothing matches. Results are ordered by graph ID. Queries use the
existing [typed knowledge-graph API](KNOWLEDGE_GRAPH.md), not interpolated Cypher or another text
query language. Backend and authorization failures propagate as errors, never as empty matches.

| Selector/option | Meaning |
| --- | --- |
| `OBSERVATION`, `COHORT`, `ACTIVITY`, `ACTUATOR`, `LINK`, `DATA`, `AGENT`, `PLAN` | Runtime asset type; `OBSERVATION` is the default. Other `RuntimeAsset.Type` values are forwarded subject to backend support. `ANY` selects generic RuntimeAssets. A Java RuntimeAsset class may also be supplied by an integration. |
| `42` or `:id 42` | Positive committed graph ID. An ID predicate preserves all other filters; it does not use the API's condition-overriding `id()` shortcut. Unassigned `-1` and query-only `0` are rejected. |
| `"canonical:urn"`, a URN literal, or `:urn value` | Exact canonical URN. Named observation URNs are passed directly, never parsed as numeric IDs. ID and URN selectors cannot be combined. |
| `{{ ... }}`, a resolved `Observable`, or `:semantics value` | Exact canonical observable identity on observation results. Semantic literals are resolved by the selected scope's Reasoner. This is not subsumption, unit mediation, or a new observation request. |
| `:type TYPE` | Named alternative to the positional type. |
| `:within observation` | Derive `within(observation)` and traverse its outgoing `HAS_CHILD` edges. The query is authorized and executed using that derived scope. |
| `:source asset` | Traverse outgoing edges from an explicit RuntimeAsset. |
| `:target asset` | Traverse incoming edges toward an explicit RuntimeAsset, returning the source-side assets. |
| `:source asset :target asset` | Select directed **graph Link assets** between endpoints. Defaults result type to `LINK`; explicit non-LINK types are rejected. For observation endpoints, execution uses a derived `between` scope. |
| `:along HAS_MEMBER` | Edge relationship for traversal, default `HAS_CHILD`. A positional relationship constant is also accepted. |
| `:depth 3` | Traverse paths of length 1 through 3 (default 1; maximum 64). Requires an anchor; endpoint Link queries require exactly one hop. |
| `+all`, `:limit n`, `:offset n` | List mode, maximum rows and rows to skip. `+all` is unlimited by default; use `:limit` for large graphs. Limit -1 means unlimited and 0 means none; offset must be nonnegative. Without `+all`, at most one result is returned. |

Without an explicit anchor, a within-focused proxy queries children of its focus. An unfocused
proxy queries the requested type across its authorized twin. A between-focused proxy queries
links between its endpoints. Explicit `:within`, `:source`, or `:target` options override inherited
focus for query traversal. `:within` cannot be combined with explicit endpoints. Strings are URNs,
not type names or semantic definitions; use constants and semantic literals for those purposes.
Unknown options, duplicate selector kinds, nonintegral paging values, and incompatible combinations
fail explicitly. `:namespace` and `:project` are submission options, not graph query filters.

```kactors
first <- ctx.query(OBSERVATION :within region)
selected <- ctx.query(42)
by_name <- ctx.query("test.tanzania.ruaha")
elevation <- ctx.query({{ geography:Elevation in m }} :within region)
links <- ctx.query(LINK :source region :target elevation :along HAS_CHILD +all)
cohorts <- ctx.query(COHORT +all :limit 100)
```

The examples presume those assets and relationships exist in the selected twin. Paging is not a
stable cursor across concurrent writes. For repeatable tests, query after the corresponding
submission/commit completes and avoid overlapping mutations. These verbs do not promise visibility
of uncommitted assets beyond what the backend query API provides. Use `ctx.graph` when an integration
needs advanced typed `where`, `and`, `or`, hop ranges, or custom ordering directly.

### Iterating cohorts

`ctx.members(cohort)` returns the direct observations connected through `HAS_MEMBER`, as an
ID-ordered list suitable for `for`. It accepts `:limit` and `:offset`; the default returns all
members. It queries membership, not `getChildrenCount()`, so stale cached counters do not determine
the result. Membership is a snapshot, not a subscription, and members are observations rather than
messageable agent handles.

```kactors
for cohort in ctx.query(COHORT +all) (
    for member in ctx.members(cohort) (
        assert inspector.viable(member)
    )
)
```

For very large cohorts, request explicit pages. Lazy cursors tied to a stable commit are proposed
below; ordinary offset paging can skip or repeat entries if membership changes between requests.

### Access to twin components

| Verb | Result and boundary |
| --- | --- |
| `ctx.scope` | The exact proxied ContextScope, retaining focus and authorization. |
| `ctx.twin` | Its DigitalTwin; fails if unavailable. |
| `ctx.graph` | Its KnowledgeGraph. |
| `ctx.storagemanager` | Its StorageManager. Local/remote support depends on the scope implementation. |
| `ctx.storage(observation)` | Existing storage; missing or inaccessible storage propagates the manager's error. No scanners are created by this accessor. |
| `ctx.scheduler` | Its Scheduler, when supported by this scope. |
| `ctx.timeline` | Read-only map of `epochStart`, `epochEnd`, and `resolution`; values may be null before scheduling establishes them. Does not advance time. |

These are capability accessors, not a guarantee that a remote proxy implements every local method.
Raw scheduler mutators require the scheduler's transaction and lifecycle preconditions; normal
k.Actors callers should use `submit`. For stored values, combine `storage` with Inspector's
`hasdata`, `nodata`, `complete`, and `inrange` checks instead of allocating write scanners.

A bound behavior can subscribe to observation, membership, clock and individual
occurrence events, including inherited events. It can discover visible agents with
`ctx.agents(...)` and resolve a current message handle with `ctx.agent(ref)`. Use a
[composition watch](FEDERATED_TWINS.md#notify-a-deployed-twin) for completed
revisions, observed registrations and modeled start and end phases from remote
sources. Choose an independent Runtime to host a regional view with `connectOn`.
A watched template can deliver storm phases to same-owner sandboxes, with
[spatial perception checked for each observation](DIGITAL_TWIN_COMMUNICATION.md#where-and-when-a-storm-is-visible). [Agent communication contract](AGENT_COMMUNICATION.md)

### Proposed additions requiring decisions

These are documented contract proposals, **not callable stubs that return placeholder success**.

| Proposal | Decisions and intended behavior |
| --- | --- |
| Semantic relationship observations between endpoints | Define one canonical direction for `HAS_RELATIONSHIP_SOURCE` and `HAS_RELATIONSHIP_TARGET`, and align storage and scope relationship helpers. Current `ServiceContextScope` incoming/outgoing helpers do not provide a consistent source/target contract. Then select relationship observations by endpoints plus observable. Existing `query(... :source ... :target ...)` deliberately returns graph Links. |
| Broader semantic query modes | Specify exact observable identity versus semantic subsumption, compatible units, collective/distributed forms, and coverage requirements. Add explicit modes rather than silently resolving or mediating data during a graph read. |
| Messaging a cohort | Decide snapshot membership versus live membership, target behavior selection, delivery/acknowledgement guarantees, timeouts, partial failures, and aggregation of replies. Prefer explicit per-member agent lookup and messaging before introducing broadcast. Querying members must never send messages or start behaviors. |
| Stream query results | A general query stream would need cancellation, bounded buffering and cleanup. For individual membership and commit changes use the existing journaled handlers. |
| Stable cohort/query iteration | Define a cursor pinned to a commit or immutable capture, including expiration and authorization checks. Then expose bounded pages or a lazy iterable without pretending offset pagination is a snapshot. |
| Scheduler step/run/pause | Define transaction ownership, simulated versus wall-clock time, cancellation, end conditions and idempotency. Do not expose a convenience step that bypasses provenance or runs a second scheduler. |
| Borrow another Context peer from a behavior | Define authorized lookup by ID or URN and lifetime of borrowed handles. `wrap` accepts an already authorized scope. Java clients can use [federation](FEDERATED_TWINS.md#connect-and-browse). |
| Geometry/event-specific storage reads | Define read-only scanner lifetime, locator/event selection, native versus mediated units, limits and categorical missing values before exposing a values iterator. |

The Context query regressions cover scope, selectors, links, membership, pagination, null results
and invalid combinations. A separate live check exercises direct actor messaging across a Runtime
restart. [Live federation check](PERSISTENT_TWINS.md#live-federation-check)

### Context event handlers

The context behavior and bound observation actors can subscribe to observation commits and cessations,
clock advances, cohort membership changes, perception changes, and individual occurrence boundaries.
The Runtime journals each fact in its committing transaction and checks visibility for each subscriber.
On an authorized reopen, delivery continues through the replacement handle with the same event IDs
and durable cursor. [Canonical events, payloads and delivery](AGENT_COMMUNICATION.md#canonical-event-catalogue)
