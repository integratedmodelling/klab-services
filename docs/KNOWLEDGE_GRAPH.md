# The digital-twin knowledge graph

See [PERSISTENT_TWINS](PERSISTENT_TWINS.md) for the subsequent actuator representation,
committed scheduler registry, bounded executor restoration, and remaining restart requirements.

This document describes the runtime graph and its observation lifecycle contract. It accompanies
[DIGITALTWINS](DIGITALTWINS.md), [STORAGE](STORAGE.md), and [PROVENANCE](PROVENANCE.md).
The [federated twins implementation contract](FEDERATED_TWINS_IMPLEMENTATION.md) describes the
client handshake, managed Neo4j source export and composed graph. See
[How digital twins communicate](DIGITAL_TWIN_COMMUNICATION.md) for what happens
to downstream calculations and observed events after an update or restart.

### Following an input from another twin

A hierarchical child references a live parent's observation through a child-owned
`SandboxFocus`. A compiled `AFFECTS` prerequisite on this anchor records the
portable plan hash and last consumed version. The parent owns the input value.
Only the child can traverse the private dependency to the local result.
[Hierarchy transaction details](DIGITAL_TWIN_DEPLOYMENT_IMPLEMENTATION.md#executable-dependencies-on-inherited-values)

A federated view maps a native twin UUID, generation and record key to one local
ID. The retained definition's `FEDERATION_PORT` links pin the inputs to a
specific result. A current, authorized link query exposes their computational
direction from input to output as `AFFECTS`. Two equal names or numbers supply
no evidence of a shared bearer or an executable dependency.
[Result publication and replay](FEDERATED_TWINS_IMPLEMENTATION.md#execution-publication-and-recovery)

## What the graph represents

The runtime graph is the persistent record of contextualized knowledge: what was observed,
where and when, by whom, through which plan, with what dependencies and data. The Reasoner's
ontology establishes meanings and semantic relationships; this graph records runtime assets
using those meanings. It is neither an OWL reasoner nor a store of all numeric cell values.

[`KnowledgeGraph`][api] is the public boundary. The runtime holds a main graph for service-wide
context discovery and contextualizes it with a twin configuration and user scope. A contextualized
graph carries a root context ID and user scope. [`KnowledgeGraphNeo4JClient`][backend] shares
the parent's Neo4j driver with these contextualized instances. Its name refers to a database
client; it is different from the user-facing [`ClientKnowledgeGraph`][client].

## Assets and relations

[`GraphModel`][model] defines the relationship vocabulary and transport graph representations.
The implementation serializes `RuntimeAsset` implementations into labeled nodes and properties;
`AbstractKnowledgeGraph.asParameters` and Neo4j adaptation reconstruct the corresponding Java
objects. GraphModel's compact transport enums/records are not a complete database schema or
proof that every advertised field and query is implemented.

| Asset or relationship | Role |
|---|---|
| Context root | Twin configuration, activity timestamps, and structural entry point. |
| Provenance/dataflow roots | Context-specific entry points for history and executable structure. |
| Observation | Contextualized observable, identity, geometry, contextualization state, metadata, and event timestamps. |
| Cohort | Catalog of observations for an observable; members remain independently identified. |
| Activity and Agent | Operations and responsible actors; plans/actuators describe intended and compiled computation. |
| Geometry | Encoded extent linked to assets; observer and cohort geometry have additional query logic. |
| Data / `Storage.Shard` | Native type, geometry, time, partition and histogram/persistence metadata; values live in storage files. |
| `HAS_CHILD`, `HAS_MEMBER` | Structural containment and cohort membership. |
| `HAS_PROVENANCE`, `HAS_DATAFLOW`, `HAS_PLAN` | Entry points and links to computational history/plans. |
| `CREATED`, `RESOLVED`, `BY_AGENT`, `TRIGGERED`, `CONTRIBUTED_TO` | Causal/provenance relationships. |
| `AFFECTS`, `CONTEXTUALIZED_BY` | Computational influence and observation-to-actuator implementation links. |
| `INSTANTIATED`, `MEASURED`, `CLASSIFIED`, and other typed effects | Execution Activity to affected Observation; activity semantics determine the effect. |
| `HAS_DATA`, `HAS_GEOMETRY` | Observation payload descriptors and extents. |
| `HAS_OBSERVER`, `HAS_RELATIONSHIP_SOURCE`, `HAS_RELATIONSHIP_TARGET`, `HAS_RELATIONSHIP_PARTICIPANT` | Observer and semantic relationship structure; bonds use unordered participant edges. |

A relation can carry properties such as sequence and geometry; it is not adequately described
for replication by endpoint IDs and type alone. Several links between the same nodes can carry
different computational meanings or geometry. Define a durable edge identity before supporting
property updates and precise deletion in a remote view.

## Relationship nature and orientation

A relationship has two independent semantic axes. Its nature is `structural` or
`functional`; its orientation is `directed relationship` (ordered source and target)
or `bond` (unordered participants). Plain `relationship` does not select either axis.
Functional does not mean an OWL functional property, and a bond does not assert
transitivity or create a general symmetric property axiom.

An abstract declaration may leave either axis unspecified. A descendant inherits
settled choices and may fill an unspecified choice; repeating the same choice is
legal, contradicting an inherited choice is an error even on an abstract descendant.
A concrete effective relationship must have both axes determined. Omission never
defaults to directed or bond. Independent intersection parents combine constraints;
union parents supply only choices shared by every alternative. An alias cannot
refine its canonical target by adding a previously unspecified choice.

```kim
abstract relationship Connection;
abstract functional relationship Interaction is Connection;
functional directed relationship FeedingConnection is Interaction;
structural bond Association is Connection;
```

These are schematic declarations illustrating the axes, not production ecology
terms. `structural relationship Incomplete;` is invalid because its concrete
orientation is unspecified. A bond descendant of a directed relationship is invalid.
Raw authored choices remain distinct from inherited effective choices through API
and workspace transport. Exported OWL class annotations preserve both; known nature
also uses the existing ODO structural/functional relationship class. No ODO release
or core pin change is required by these annotations. Runtime connection operations
reject unknown or conflicting effective axes; swapping bond participants preserves
identity, whereas swapping directed endpoints changes their ordered meaning.

## Relationship observations

The [CONNECTION implementation](CONNECTION.md) is complete and accepted, including
the persistence and query contracts below.

A semantic relationship is an `Observation` node, hosted by a `Cohort` through
`HAS_MEMBER`. It is not the graph edge between its participants. Each directed
relationship has `HAS_RELATIONSHIP_SOURCE` and `HAS_RELATIONSHIP_TARGET` edges
**from the relationship observation to the respective substantial**. A bond instead
has two `HAS_RELATIONSHIP_PARTICIPANT` edges from its observation to its participants;
neither edge has a source/target role.

`ContextScope.getRelationshipParticipants` retrieves participants from the transaction
and durable graph. Directed results are ordered source then target; bond results have
no semantic order. `getOutgoingRelationshipsOf` and `getIncomingRelationshipsOf`
return relationship observations, including bonds in both queries. They traverse
participant edges in reverse, deduplicate results, and retain context visibility checks.
Participant edges do not establish ownership or authorize cascading deletion.

`Observation.getParticipants` carries creation-time references, including provisional
transaction-local endpoints. Durable participant lookup uses the graph method above.
Runtime validates arity, participant existence and substantial semantics before
acknowledgement, and persists participant edges in the same enclosing transaction as
the relationship. An existing relationship identity cannot be rebound to another pair.

## Contextualization activities and effects

Activities distinguish orchestration from execution. SUBMISSION and RESOLUTION describe lifecycle
coordination; execution uses the actual contextualization type. Its effect is directed from the
Activity to the affected Observation, even when that observation's own semantics describe a
substantial and the operation is classification. There is no generic CONTEXTUALIZATION execution
type or CONTEXTUALIZED effect.

| Activity type | Activity → Observation effect |
|---|---|
| INSTANTIATION | INSTANTIATED |
| ACKNOWLEDGEMENT | ACKNOWLEDGED |
| DETECTION | DETECTED |
| SIMULATION | SIMULATED |
| MEASURE | MEASURED |
| QUANTIFICATION | QUANTIFIED |
| VALUATION | VALUED |
| CATEGORIZATION | CATEGORIZED |
| VERIFICATION | VERIFIED |
| CLASSIFICATION | CLASSIFIED |
| CHARACTERIZATION | CHARACTERIZED |
| TRANSFORMATION | TRANSFORMED |
| CONNECTION | CONNECTED |

VOID is not executable work. The vocabulary records semantic distinctions; it does not establish
executor support for every possible request. In particular, classification updates substantial
members, whereas categorization supplies a quality value and transformation computes a quality.

| Link | Direction and meaning |
|---|---|
| TRIGGERED | Parent Activity → child Activity; causal lifecycle nesting |
| CREATED | Registration Activity → new Observation; creation, independently of explanation |
| HAS_PLAN | Plan-owning Activity → root Actuator; chosen executable plan |
| RESOLVED | Plan-owning Activity → root Observation, where the plan has one |
| CONTEXTUALIZED_BY | Observation → Actuator implementing it, with support information |
| Typed effect | Execution Activity → affected Observation |
| HAS_CHILD / HAS_MEMBER | Parent/cohort → child/member; structure and membership |

Instantiation's effect targets the collective being contextualized. Produced members have their
own creation and acknowledgement activities. Classification and characterization instead target
individual members; their operation directives have no Observation node. Their UPDATE actuators
have independent node identities and no result observation or observation scheduler/storage slot.

Typed effects participate in context visibility but do not confer deletion ownership. Classifying
an independently owned member does not make it a disposable child of the classifier. Computational
influence, causal nesting and structural ownership must remain separate traversal contracts.

Resolution Activities carry a detached resolution FlowChart in `Metadata.IM_RESOLUTION_GRAPH`.
Execution Activities carry their plan in `Metadata.IM_DATAFLOW_GRAPH` from creation through final
status. Clients catalogue activities using type, identity and parent/triggering information;
description is optional text, not a serialized Dataflow. See [FlowChart diagnostics](FLOWCHARTS.md).

## Semantic attribution transactions

Classification records knowledge about an existing identity. A pending attribution contains the
member, its baseline observable, requested predicate family, concrete result, support and event.
Runtime validates the batch and builds detached replacements through the Reasoner, adding traits
or roles while preserving IDs, URNs, geometry, parents, cohorts and unrelated predicates.
Transaction views expose the replacements to characterization; committed objects retain their
old semantics until durable success. This overlay is specific to semantic attribution, not general
isolation of arbitrary object fields or database queries.

Runtime characterizes each concrete attribution in the staged member's scope and awaits all child
work before root commit. No explanatory model is a successful `NO_MODEL` outcome; it creates no
CHARACTERIZED edge. Failed resolution or execution fails the root. An ActivityFinished for child
work reports staged completion, not durable publication.

At root commit, new observations are stored with final semantics. Existing members are locked in
ID order and their stored semantics compared with the recorded baseline. Missing or stale targets
fail the transaction. Semantic updates replace `observable`, `semantics` and `semantictype`
together, preserving unrelated properties. Failures mark the database transaction before closure;
no successful prefix of the attribution batch is committed.

Each CLASSIFIED edge records `before` and `after` observable URNs, `abstractPredicate` (the requested predicate family, which may also be concrete), `predicate`,
encoded `support`, event and member identity. The Activity also carries the portable attribution
list under `Metadata.IM_ATTRIBUTIONS`. These records and the semantic replacements commit together.
Actual successful characterization adds CHARACTERIZED to the same member. Valid existing same-family
attributions satisfy classification without another invocation, update or effect edge. Invalid
attributions and repeated staging remain errors; replacing an attribution requires a separate policy.

After commit, live member semantics are published, existing members appear in `Commit.modifiedAssets`,
and new members appear in `addedObservations` with final semantics. A semantic cache generation
invalidates graph/scope views; client commit ingestion invalidates stale assets and adjacency.
Failed batches publish no replacement semantics or durable effect links. This contract does not
promise rollback of unrelated filesystem writes or arbitrary pre-commit Java object mutations.

The recorded plan is contextual work within an existing graph. Reproducing that graph from scratch
requires collecting committed provenance, inputs and dependencies across resolutions; neither an
Activity FlowChart nor the latest Dataflow alone supplies that [reproduction contract](DATAFLOW.md).

## Identity

Persisted runtime assets generally receive positive numeric IDs. Observations also carry
context-qualified URNs. Context, dataflow and provenance roots use context-derived string keys in
Neo4j and synthetic numeric IDs in the transfer API. Shared provenance agents use names in some
write patterns. Uncommitted assets use transaction-local identities.

The Runtime initializes one database-wide sequence under a Neo4j uniqueness constraint. On first
startup after upgrade it seeds the sequence from the highest legacy `Statistics.nextId` and
positive integer node ID in the database. Each reservation commits independently of the asset
transaction. Concurrent twins share the sequence, and rollback can leave gaps. An offline graph or
an unavailable sequence fails ID allocation explicitly.

Stop old Runtime writers before opening their database with the new allocator. Old writers still
use the legacy statistics records. The migration preserves existing IDs. Historical duplicates
require separate reconciliation. Inspect duplicate application identities before publishing a restored graph
or importing it into a coordinator. Retain the sequence node with whole-database backups, including
its head above the highest currently reachable asset. The service-wide graph reset preserves it.

A source reference for coordination needs the stable origin Runtime, context, dataset generation
and source asset identity. A restart can preserve that identity. Restoring to an earlier cut or
running an independent clone needs a new generation before consumers reconnect.

For 100 sequential reservations, the allocator uses 100 database statements, down from 200.
Two embedded Neo4j runs on Windows measured warm reference and candidate medians of 5.24 and
8.61 seconds, then 9.62 and 3.14 seconds, for the same workload. Each median is from three
batches after warm-up. Concurrent local work and the spread of the samples limit the timing
comparison. These runs exclude Bolt, and the statement count is the repeatable result.

## Reads and queries

The revised `query(Class, scope)` supports whole-context searches without an anchor,
typed predicates, directed multi-hop traversal, Boolean composition, and ordered pagination.
`run(scope)` returns distinct assets; `peek(scope)` returns the first result as an Optional.
The builder is mutable. Supported results include observations, cohorts, activities, agents,
plans, actuators, storage shards, Links and RuntimeAsset root marker classes.
`RuntimeAsset.class` searches runtime nodes; geometry descriptors are not RuntimeAssets.

### GraphModel contract

Use `GraphModel.Fields` for property names, `GraphModel.Labels` for database labels and
`GraphModel.Relationship` for edges. Record field constants alias the shared vocabulary.
Legacy spellings remain distinct: centralization does not migrate existing property names.
Property names are validated against `Fields.ALL`; caller values are bound parameters.
Arbitrary Cypher and undeclared metadata properties are not accepted.

### Query operations

| Operation | Behavior |
|---|---|
| `where(field, EQUALS, value)` | Typed equality; null means an absent property. Repeated predicates are AND. |
| `LT`, `LE`, `GT`, `GE` | Strict/inclusive comparisons; combine for numeric ranges. |
| `LIKE` | Case-sensitive pattern: `%` any sequence, `_` one character; other characters literal. |
| `BEFORE`, `AFTER` | Strict timestamp comparison using epoch milliseconds or an ISO-8601 instant string. |
| `source(asset)` / `target(asset)` | Outgoing traversal from / incoming traversal toward the anchor. A class can be a typed wildcard anchor. |
| `along(type, field, value, ...)` | Edge type and optional equality properties, applied to every traversed edge. Omit for any edge type. |
| `depth(n)` / `hops(min,max)` | Inclusive lengths 1..n / min..max. Default 1; maximum 64; zero includes the anchor. |
| `and`, `or`, `not` | Intersection, union, complement within the context and result type. |
| `order(Order.ascending(field), ...)` | Multiple sort keys; String keys mean ascending. |
| `offset(n)` / `limit(n)` | Nonnegative offset; limit -1 unlimited, zero no rows. Apply after Boolean composition. |
| `between(source,target,type)` | Return Links with direction and properties; exactly one hop. Parallel links remain separate. |
| `id(n)` | Identity lookup within context/result type; ignores other selection predicates. |

Boolean children must have the same result type and cannot carry pagination or ordering.
Sorting adds a Neo4j element-identity tie-breaker. Pagination is deterministic in an unchanged
graph, not a snapshot across concurrent writes. Trees are limited to 128 query nodes; database
execution has a 30-second transaction timeout. Unbounded results are materialized in memory.

### Java examples

Given an existing `ContextScope scope` and `Observation collective`:

```java
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import static org.integratedmodelling.klab.api.data.KnowledgeGraph.Query.Operator.*;
import static org.integratedmodelling.klab.api.digitaltwin.GraphModel.Fields.*;

KnowledgeGraph graph = scope.getDigitalTwin().getKnowledgeGraph();

var page = graph.query(Observation.class, scope)
    .where(SIZE, GE, 10L).where(SIZE, LT, 100L)
    .order(KnowledgeGraph.Query.Order.descending(SIZE))
    .offset(20).limit(20).run(scope);

// The direct-child query used by ServiceContextScope.getChildrenOf.
var children = graph.query(RuntimeAsset.class, scope)
    .source(collective).along(GraphModel.Relationship.HAS_CHILD).run(scope);

var descendants = graph.query(Observation.class, scope)
    .source(collective).along(GraphModel.Relationship.HAS_CHILD)
    .hops(2, 4).run(scope);
var ancestors = graph.query(Observation.class, scope)
    .target(collective).along(GraphModel.Relationship.HAS_CHILD)
    .depth(4).run(scope);

var named = graph.query(Observation.class, scope).where(NAME, LIKE, "river%");
var recent = graph.query(Observation.class, scope)
    .where(UPDATED, AFTER, "2026-01-01T00:00:00Z");
var unresolved = graph.query(Observation.class, scope).where(RESOLVED, EQUALS, false);
var selected = named.or(recent).and(unresolved.not()).limit(100).run(scope);

var links = graph.query(KnowledgeGraph.Link.class, scope)
    .source(collective).along(GraphModel.Relationship.HAS_CHILD).run(scope);
// With both endpoints known:
// graph.query(KnowledgeGraph.Link.class, scope)
//     .between(collective, child, GraphModel.Relationship.HAS_CHILD).run(scope);
```

### Transport and failure modes

The endpoint accepts serialized `KnowledgeGraphQuery`: `resultType` selects the result;
`type` is QUERY, AND, OR or NOT; Boolean nodes have `children`. Leaves contain typed
`criteria` records (field, operator, argument), optional source/target descriptors (type,
numeric id or urn), relationship, minimumDepth and depth. Outer queries carry ordering
records (field, direction), offset and limit. Legacy string-valued `assetQueryCriteria`
remain readable; new callers should retain JSON numbers and booleans.

Only a successful query with no matches returns an empty list. `QueryException` provides
machine-readable codes; HTTP responses use ProblemDetail with a `code` property:

| Code | HTTP | Meaning |
|---|---|---|
| INVALID_QUERY | 400 | Invalid field, bounds, shape, value or scope. |
| UNSUPPORTED_QUERY | 422 | Recognized feature with no implementation. |
| ACCESS_DENIED | 403 | Access rejected; the client also maps 401 here. |
| BACKEND_UNAVAILABLE | 503 | Database/transport unavailable; includes gateway failures on the client. |
| EXECUTION_FAILED | 500 | Execution or materialization failed. |

Spatial `INTERSECT`, `COVERS`, `NEAREST` are explicitly unsupported: geometry/CRS, distance
and ranking semantics still need design. They are never silently ignored. Arbitrary
projections, aggregates, path results and semantic reasoning are outside this API.

Compiled queries check results and intermediate nodes through directed structural and provenance
reachability, bounded at 64 edges. The Runtime service authorizes the scope before graph access.
Primitive lookups, committed link reads and ordinary transaction updates filter explicit owner stamps. Records
without a stamp still use legacy behavior on these paths, which includes shared agents.
`getLinks` also includes transaction-local links. General queries read committed database state.
Numeric retrieval has a mutable per-graph asset cache.

## Writes, provenance, and commit visibility

Normal modifications originate in the service context's `DigitalTwin.Transaction`. Its root
collects assets, updates, relationships, and activities; children contribute to the same root.
`KnowledgeGraph.Transaction` is the lower database transaction. Its implementation opens a
Neo4j session/transaction, stores and links assets, and commits on `close` unless marked failed.

On successful close it writes parent IDs for recorded containment and membership links and
updates the context's last-update timestamp. After the database commits, it publishes parent IDs
on the stored objects and populates the asset cache. Transactional asset creation, ordinary
updates and relationship creation require exactly one result. A missing or ambiguous target
fails the transaction. The scalar `parentId` records one parent. Use actual relations for
authoritative traversal, especially in a composed view.

Observation IDs/URNs are assigned during storage, before database commit, and quality storage
is rekeyed at that point. Rollback clears transaction bookkeeping but does not restore all
mutated Java objects or filesystem state. Consumers must only publish committed observations.
Retries need explicit reset/staging rather than assuming that a positive in-memory ID proves
a durable node exists.

`DigitalTwinImpl` constructs a `KnowledgeGraph.Commit` after graph close. It carries sets of
added observations/cohorts/assets, modified/deleted assets, and added/deleted relationship
triples. Some durable cohort catalog links are deliberately included even if created by an
earlier independent transaction, allowing clients to discover that structure.

The commit cache supports client refresh. Its entries can disappear on restart or eviction, and
its relationship triples omit properties and edge identities. The graph also persists selected
context facts and alarms through the [context event journal](AGENT_COMMUNICATION.md), with
membership and perception changes captured when the owning context declares the corresponding
interests. These records support their specific recovery paths. A complete graph change stream
still needs durable coverage of every exported node, relationship, revision and deletion.

## Client projection and messaging

`ClientKnowledgeGraph` fetches a commit associated with a submitted observation, retrieves
necessary assets, applies it to a local graph, and deduplicates by commit ID. It tracks focus
and loaded content; the cache is not a complete snapshot by default. Its numeric maps and
commit deduplication are appropriate only within the current single-origin assumption.

[`AMQPChannel`][amqp] uses fanout exchanges and server-named transient receiver queues, with
automatic acknowledgement in `basicConsume`. A persistent message/exchange option does not
make those receiver queues durable. Message handling exceptions are logged after broker
acknowledgement. This transport supports live notification, but does not by itself establish
reliable graph replication. Durable outbox/replay and an idempotent receiver are required for
the distributed twin design.

## Review findings

| Original finding | Current behavior and remaining work |
| --- | --- |
| KG-1, incoming links | Inbound traversal preserves the stored source and target in both materialized links and transfer records. Root handling differs between the two APIs. |
| KG-2, ID allocation | One locked counter increment reserves an ID per call. Initial migration takes the maximum of the legacy counters and stored numeric node IDs. Historical duplicate IDs and independent dataset identity remain import concerns. |
| KG-3, context isolation | Compiled queries use bounded reachability. Several specialized operations also check owner or execution bindings. Primitive lookups, committed link reads and ordinary transaction updates filter explicit owner stamps. Full isolation requires unstamped legacy ownership, shared-agent access rules, and explicit authority for structural link writers that can currently operate across contexts. |
| KG-4 and KG-7, graph queries | The compiler implements typed predicates, bounded traversal and ordering, reports unsupported operators, and binds endpoint identities. |
| KG-5 and KG-6, write failures | The native query helper propagates failures. Transactional asset create, update and link consume and check the result, and the twin marks an assembly failure before the graph transaction closes. Standalone and specialized writers still have individual contracts. |
| KG-8, rollback and caches | Parent-ID publication waits for graph commit. Graph IDs, URNs, and some storage rekeys can still change in Java before commit. Durable revision receipts and semantic invalidation cover their respective paths. Generic mutation through a different object, cache coherence across graph instances, and retry after rollback still require care. |
| KG-9, lifecycle and root links | Runtime owns and closes the shared Neo4j driver. Child graphs see the service driver's startup and shutdown state. Continuous health and reconnection remain separate work. The link DTO recognizes synthetic root IDs, while the materialized link helper still skips string-ID endpoints. |

## Backup and restore boundary

A restart reopens the existing dataset. A restorable backup needs a consistent cut across the
graph and the data it references. Preserve the following state together.

| State | Recovery requirement |
| --- | --- |
| Neo4j database and schema | Preserve context access and configuration, ownership, activity and actuator links, the allocator, spatial layers, durable behavior state, and scheduler and event records. Record the Neo4j, spatial extension and Runtime versions with the backup. |
| Runtime storage | Retain legacy shard files, dictionaries, and storage operation state. For immutable shared storage, derive the set of retained roots from the **backed-up graph** and verify their reachable objects before publishing the backup. [Shared storage backup and reclamation](BIG_DATA_STORAGE.md#stage-2-recoverable-shared-storage) |
| Project and execution inputs | Preserve each required source archive and its supplier, revision and digest, plus the worldview and component references needed for executable recovery. Project archives are held by Resources. [Project deployment](DIGITAL_TWIN_DEPLOYMENT_ARCHITECTURE.md#deploy-an-installed-project-or-a-git-revision) |
| In-memory and transport state | Rebuild caches and connections on reopen. Reconstruct supported execution state from its durable receipts and bindings. Preserve event IDs and positions where a recovery protocol uses them. [Persistent twins](PERSISTENT_TWINS.md) |

Use a quiesced copy until a backup operation can enforce a shared checkpoint and pin its storage
roots. Before bringing a restored dataset online, verify that contexts and policies reopen, graph
IDs and spatial queries agree with the snapshot, retained storage revisions read successfully,
and supported actor and scheduler state can recover. Restore into an isolated environment before
letting that dataset publish timers or notifications. A whole-database copy and a portable
single-twin export have different ownership requirements. Single-twin export needs explicit
handling for shared agents, geometries, archives, and external dependencies.

## Coordination between twins

Authorized users can attach to the same hosted twin and use its persistent state. The client
can also submit two scoped selections to their coordinating Runtime. Activating a composed
graph requires a coordinator-owned overlay, source-qualified identities and revision vectors.
[Federated twins implementation plan](FEDERATED_TWINS_IMPLEMENTATION_PLAN.md)

A managed Neo4j source can export authorized observation headers, published storage revision
references and directed edges between visible observations. Each selection has a fixed baseline
and a durable replay position. Permission changes invalidate existing leases. A coordinator
will need to pin the input revisions it uses and record them in the new twin's provenance.
[Source export operations and recovery](FEDERATED_TWINS_IMPLEMENTATION_PLAN.md#1-export-one-authorized-source-on-a-fixed-host)

[api]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/data/KnowledgeGraph.java
[model]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/digitaltwin/GraphModel.java
[neo4j]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/KnowledgeGraphNeo4j.java
[backend]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/KnowledgeGraphNeo4JClient.java
[client]: ../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/digitaltwin/ClientKnowledgeGraph.java
[amqp]: ../klab.core.common/src/main/java/org/integratedmodelling/common/authentication/scope/AMQPChannel.java
