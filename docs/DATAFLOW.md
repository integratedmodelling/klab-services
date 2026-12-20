# Reconstructing executable dataflows from provenance

Runtime can export a committed, finite context as an observation-language program. See
[the provenance contract](OBSERVATION.md#provenance-to-dataflow-builder) and
[RESOLUTION.md](RESOLUTION.md) for the corresponding resolution and compilation contracts.

## Using portable reconstruction

1. Call `runtime.exportDataflow(scope)` on Runtime or its client. The context-scoped
   `GET /api/v1/context/dataflow.obs` returns the complete source. Save it as UTF-8.
   Export rejects projected contexts and reports incomplete provenance before returning source.
2. To reconstruct directly, call the local Runtime's
   `replayDataflow(source, geometry, destination)` in a fresh writable context. Pass null for
   geometry to use the recorded geometries. An override applies to the whole program. The result
   maps local names to destination observations. All submissions share one commit. A one-word
   input identity is qualified with the document name to form a valid `namespace:id`.
3. To expose the program as a resource, import the file with `resources.dataflow` or construct
   a descriptor with `DataflowAdapter.fromSource(urn, source)`. The descriptor carries the
   source in its `source` parameter. Treat it as executable code and use trusted sources.
   The embeddable `dataflow` adapter runs once during initialization in the invoking transaction.

For example, this small resource takes its geometry from the invoking context. The constant
is defined once and both `basin` and `height` are available as local outputs.

```obs
dataflow topography version 1.0.0 mode replay;

define value amount type "integer" as literal 42;

observe basin as {{ geography:Region }} {
  metadata { "identity": "demo:basin" };

  @model("demo.original_height")
  observe height as {{ geography:Elevation in m }} within basin {
    metadata {
      "artifactType": "NUMBER",
      "unit": "m"
    };
    apply "klab.core.constant.resolver" version "1.0.0-alpha1" (
      value = ref amount
    ) output result;
  };
};
```

An invoking k.IM model can supply new meanings by matching these local output names.

```kim
model local:test:demo:topography as different:Altitude in m named height,
    different:Site named basin;
```

The adapter binds the selected output to the model target and can reuse its current context
for the enclosing definition. Use `#output=height` for explicit selection. An unnamed invocation
defaults to the last observation when no name matches. Unbound outputs use their recorded meanings.
To switch worldviews, bind every unavailable meaning. Artifact types must be compatible and
units must match. Replay performs no automatic unit conversion.

The resource exposes definitions and computed observations as output attributes. Inspect
`dataflow.output.<name>.observable`, `.within`, `.geometry`, `.strategy`, `.apply.<port>.*`
and `.metadata.*` for original semantics, types, unit, worldview, identity, names, model URNs,
properties and call bindings where present. The observation grammar accepts one or more
`@model("…")` annotations on `define observation` and `observe`. These annotations remain in
the observation syntax model for provenance analysis. Replay uses the recorded computation
without looking up the original models. Earlier files with commented annotations retain
their provenance through the metadata. When both forms are present their URNs must agree.

### Optional numeric inputs

The example exposes `amount` as an optional numeric resource input with default `42`.
Each referenced numeric literal definition contributes one input shared by all its uses.
Inline numeric arguments use the step and argument names, with a suffix for collisions.
Ranges, unused definitions and observation values stay fixed. The resource lists the
recorded type and default under `dataflow.input.<name>.type` and `.default`.

For example, invoke `local:test:demo:topography#output=height&amount=45` to change the value
for one replay. A named scalar observation supplied by the calling model takes precedence
over a URN parameter, followed by a resource parameter and finally the recorded literal.
Integral inputs must be exact and fit the recorded type. Overrides leave the stored program
and subsequent invocations unchanged.

The supported subset covers submitted objects, binary relationship definitions, scalar values,
ordered initialization calls for constants, expressions, current resources, directly supplied
adapters with simple parameters, and versioned Java implementations with portable arguments.
Direct adapters receive the destination service identity. Resource URNs are read afresh, so
different inputs or geometry can yield different values. Only implementation versions are pinned. The original
worldview is recorded for interpretation. The destination resolves its own observable names.

Each top-level observation starts a submission during direct replay. Nested `observe`
blocks encode the ordered child actuators of that submission. A grouping actuator can
have children without an `apply` of its own. The enclosing observation is available as
a bearer before its children execute, and its own calls can consume their results by
local name. All outputs remain available for model bindings and calibration.

The scanner follows actuator `HAS_CHILD` links and recorded port positions. The `within`
clause names the native observation context independently. A later submission in the
same region stays at the top level, and an input supplied by an earlier submission uses
`ref`. Resource metadata records each nested output's `actuatorParent` and zero-based
`position`. When the caller already owns an output, the adapter executes that output
inline and keeps its caller's executor. Embedded plans are marked on the activity to
avoid extracting the adapter's internal work a second time.

An optional change observation with a recorded `NO_MODEL` result and no coverage is retained
as a definition with that result. Numeric range parameters retain both endpoints and their
inclusivity, for example `define value slope_range type "range" as literal "[0.0,80.0)";`.

An `each` instantiation replays the original call on the destination geometry. A member is
regenerated when the instantiation activity triggered its submission and the member belongs to
that activity's collective. Its identity, shape and values are absent from the source. The
destination acknowledges the newly emitted objects. Independently submitted members remain
explicit. The resource records the original observation count and `reconstruction.generatedMembers`
for provenance. Neither count constrains the number of members at replay.

The scanner requires sufficient structured capture, including actual implementation versions.
Legacy text-only plans, missing bindings, multiple producers for one observation, semantic
updates, partial coverage, scheduled processes, fixed references to generated members,
member-specific computations, computed relationships
and supplied storage requiring payloads are outside this subset. An unsupported graph needs additional capture or
execution support before it can be reconstructed. This is a whole-context operation by default.

### Preview and publish in k.LAB IDE

Open the **Dataflow** tab beside the knowledge graph in the Digital Twin editor. The first
selection loads the committed source in read-only Monaco. A temporary UTF-8 `.obs` file
gives the observation language server a stable document URI for highlighting and diagnostics.
Closing the editor closes the language session and removes the file. A commit refreshes a visible preview
and invalidates a hidden one for the next selection. Only one request runs at a time. If the
twin changes during extraction, the editor discards the obsolete reply. A failed extraction
offers **Retry** and disables publication.

With an operational local Resources service, choose **Publish**. For a first user submission
named `demo:basin`, the dialog suggests namespace `demo` and resource ID `basin_dataflow`.
When the identity is missing, it uses `dataflows` and a name derived from the twin. Confirming
creates a new local `dataflow` resource. Resources stores the submitted `source` parameter
as an attached `reconstruction.obs` file in the same catalog operation. The service reuses
the file on unchanged edits and keeps earlier versions intact when the source changes.

The initial resource geometry comes from the selected observer's perceived extent at
extraction time. With no observer selected, Runtime takes the union of the current
cohort geometries in the twin. The snapshot carries this extent as `reconstruction.geometry`.
The IDE uses `*` when no concrete extent is available, including exports from older runtimes.
Curators can edit the resource geometry. **Update** preserves that choice even when the
next extraction reports a different extent.

**Publish** only creates a new resource. After it succeeds, the editor becomes editable
and shows **Open** and **Update**. **Open** takes you to the local Resources editor for
curation and remote publication. The Dataflow tab remembers the returned URN and local
service for the lifetime of the twin editor.

**Update** or Ctrl/Cmd+S submits the current Monaco text to that same resource. Resources
validates the new program and replaces the current version in place, including the attached
`.obs` file and derived input and output metadata. The URN, version number, other parameters,
curated fields and older history are preserved. A failed submission leaves the previous
resource available and the edits in Monaco. If a twin commit arrives during editing, the
editor keeps the draft paired with its original provenance. Choose **Load latest** to
discard it and switch to the new extraction.

Runtime's context-scoped `GET /api/v1/context/dataflow` returns the source, submission identity
and metadata in one JSON response from a single committed snapshot. The resource records the
original graph owner as creator and originator, the twin ID as source and the local submitter
as contributor. The local catalog assigns access rights to the submitter. Alongside the adapter's
`dataflow.output.*` metadata, `reconstruction.*` records available context settings, worldview,
snapshot token, original submission, services, activity counts by kind, observations and calls.
Per-root activity URNs and timestamps identify the contributing executions. The recorded duration
sums completed root intervals in milliseconds and excludes nested activities to avoid double counting.

### Regression measurements for extraction and publication

The five-observation Neo4j fixture still uses five graph operations per snapshot and
one scoped HTTP request. With the observer selected, the serialized snapshot grew from
2,807 to 2,882 bytes. With no observer, two adjacent cohort bounds produced a merged
polygon and a 3,151-byte snapshot. Cohort definitions travel in the existing header
query only for the latter case. Runtime merges distinct extents after releasing the lock.
On Java 21 at tier 1, three warm batches of eight exports after one warm-up gave
10.76 ms per export with the observer (9.84–18.64 ms, previously 11.49 ms)
and 11.23 ms without one (8.19–15.82 ms, previously 14.00 ms). The measurements
include extraction and JSON serialization and exclude HTTP transport.

The region fixture captures 19 observations including 12 generated members. Export still
resolves seven meanings and produces seven outputs. Two optional inputs, `slope_detail`
and `slope_roughness`, are available without expanding the range or the generated members.
Nesting the three child actuators reduced direct replay from seven to four calls to
`submitRecorded`. The scanner still uses five graph operations. The serialized export
grew from 4,977 to 4,986 UTF-8 bytes including metadata. With the same Java 21 tier 1
workload of three batches of eight exports after one warm-up batch, the warm median
was 19.38 ms per export (18.53–22.11 ms), previously 19.39 ms (17.74–23.54 ms).

The IDE still makes one extraction request per visible revision and none for hidden commits.
Local submission still makes one catalog write. It now writes one UTF-8 companion file on
the server using the source already present in the submission.

In the IDE publication fixture, initial publication still submits once with no descriptor
read. Updating reads the current resource once to preserve curation and submits one
replacement. Neither keystrokes nor twin commits read the catalog. For a one-observation
fixture the serialized submission stayed at 1,324 bytes. Updating read a 1,378-byte
descriptor and submitted 1,324 bytes. With a mock local service, 100 initial submissions
took a warm median of 8.19 ms (7.31–10.29 ms), previously 9.48 ms (6.43–9.85 ms).
The new update path took 8.44 ms (6.73–8.67 ms). Each measurement used three batches
after one warm-up on Java 21 at tier 1 and excludes network and server costs.

On the development host, a 411-byte program with two numeric definitions and one range
produced a 2,607-byte JSON descriptor, up from 2,102 bytes with no input attributes.
The extra 505 bytes carry the input schema and defaults. A batch of 200
`DataflowAdapter.fromSource` calls took a warm median of 19.36 ms (17.99–19.72 ms)
against 20.79 ms (18.34–29.65 ms) with the preceding adapter and serializer. Both used
the same grammar and Java 21 at tier 1. The comparison used the final batch after five
warm-up batches in each of three fresh JVMs per version, excluding one initial trial.
It measures descriptor construction only and excludes file I/O and network time.

## Two distinct dataflow contracts

This distinction is an architectural requirement, not two names for the same serialized object.

| Contract | Contextual resolution Dataflow | Graph-reproduction dataflow |
|---|---|---|
| Origin | Resolver response to a resolution request | Extraction from the knowledge graph's recorded provenance |
| Purpose | Perform the work needed for that resolution in the current graph | Reproduce the exported graph contents from scratch |
| Starting state | Existing observations, identities, coverage and context may be prerequisites | A fresh graph; required submitted inputs, definitions and dependencies must be supplied or explicitly obtainable |
| Contents | Chosen computations and contextualizations, including effects on existing observations | Ordered recorded work plus definitions, bindings and dependency closure across the exported graph |
| Completeness | Complete for the requested resolution given the existing context | Complete for reconstruction; unexplained references to old runtime IDs make it incomplete |
| Representation | Existing portable `Dataflow`/`Actuator` service contract, extended as necessary | Provenance-built document/source (currently `DataflowDocument` design), compiled for execution |

Every runtime mutation must result from execution of a resolved Dataflow. Classification and
characterization therefore extend the contextual Dataflow's explicit operation and target contract;
they do not require a separate resolution or mutation endpoint. Runtime validates contextualizer
signatures against that plan rather than discovering the operation's meaning only at execution.

The contextual response also carries `resolutionOutcome` (`RESOLVED`, `DEFERRED`, `NO_MODEL`, or `FAILED`).
`NO_MODEL` is an explicit successful lifecycle decision for acknowledgment/characterization,
with no computation; it is not evidence of a failed contextualizer or a graph-reproduction plan.
Classification's Runtime-owned characterization resolves and executes member-bound UPDATE nodes
before the root commit. A no-model Resolution Activity records the decision without a
CHARACTERIZED effect; actual successful work records that effect on the existing member.

Semantic-update actuators explicitly carry the operation observable, contextualization, support,
and typed member bindings. Their node identity is independent of observation identity: there is
no observation for the directive. Member producers are executable prerequisites, and existing-member
bindings are references to targets. The portable interface contract preserves these distinctions
across services. See [semantic-update planning](RESOLUTION.md#semantic-update-contextualizations).

A reproduction document must account for semantic history as well as creation. CLASSIFIED effects
record the member's before/after observables, predicate family/result and support/event. Replaying
such an effect requires reconstructing the same prerequisite member and its earlier semantics;
creating a new observation for the directive would change the recorded meaning. Only committed
effects qualify for reproduction. This is an extraction requirement, not a claim that the current
builder already reconstructs and executes these updates.

A contextual Dataflow may legitimately reuse an existing observation. A reproduction export must
include how to recreate it, package it as a submitted input, or declare how the prerequisite is
obtained without relying on an observation already present in the destination graph. Extracting a
complete reproduction plan requires collecting relevant work across resolutions, not merely
serializing the latest Resolver response. Shared execution concepts or syntax do not erase this
scope difference. Partial exports must state their selected contents and close their prerequisites.

Strict reproduction retains recorded computational choices without rerunning strategy selection.
Any later adaptive mode is a separate, explicit contract. The runtime Dataflow retains its
interface-based transport contract. Reconstruction travels as observation-language source.

## 1. Intended result

Start at a contextualized knowledge graph's **PROVENANCE** node, visit root activities in order of
submission, follow their activity trees and collect the actuators that actually ran. Reconstruct
a portable executable document in the `dataflow` persuasion of the observation language (`.obs`).
Persist enough definitions, dependencies, identities and computation bindings to load it into
another digital twin and run the recorded plan without selecting models again.

The first target is strict replay of finite, successfully completed work. A persisted plan is
not a value snapshot: supplied inputs may need packaged values, while computed outputs are normally
recomputed. An adaptive plan with explicit future resolution is a later capability and must be
declared as such. Reproducibility depends on implementation availability, supplied inputs,
current resource content and the spatial/temporal validity of each computation.

```text
authorized contextual graph + consistent committed snapshot
  -> provenance scanner (submission roots, nested activities, actuator fragments)
  -> reconstruction builder (identity mapping, definitions, dependency closure)
  -> completeness and execution validation
  -> portable DataflowDocument
  -> canonical observation-language serializer + payload manifest
  -> parse/validate + import bindings + runtime compiler
  -> executable plan in a fresh digital twin
```

Scanning, semantic construction, source generation and Resource registration are separate stages.
An incomplete scan can produce a diagnostic draft, but cannot be labeled an executable export.

## 2. What the current implementation establishes

| Area | Evidence and consequence |
|---|---|
| Runtime plan | `api.services.runtime.Dataflow` has ordered root actuators, requirements and coverage. `Actuator` has ordered child/call lists, observation, data, strategy, annotations and sharding. Reuse these execution contracts when compiling an imported document; do not serialize their live graph identity directly. |
| Root selection | `KnowledgeGraph.provenance()` supplies the contextual provenance root. `DigitalTwinImpl.TransactionImpl` attaches untriggered activities with `PROVENANCE -HAS_CHILD-> Activity`; nested/triggered activities use `Activity -TRIGGERED-> Activity`. |
| Plans | `CompiledDataflow` records `Activity -HAS_PLAN-> root Actuator`, `DATAFLOW -HAS_CHILD-> root Actuator`, and `Activity -RESOLVED-> Observation`. Thus root activities may need descent through `TRIGGERED` before finding plans. |
| Dependencies | `CompiledDataflow` records consumer actuator `-HAS_CHILD->` dependency actuator with its position. Observation `AFFECTS` edges carry scheduling rank, position and port. Ordered scheduler bindings can recover missing reference edges. |
| Observation binding | `CONTEXTUALIZED_BY` is a passive relationship: logical observation-to-actuator linkage is stored in the graph's reversed direction. Use the graph direction contract, not an assumed arrow based on the relationship's name. |
| Structured computation | `KnowledgeGraphNeo4j` restores version-1 actuator `computationJson`, `dataJson`, annotations and sharding. `ActuatorPersistenceTest` verifies structured call parameters, including internal parameters that text encoding omits. These records are a starting point, not proof that every runtime binding is captured. |
| Legacy computation | Old textual computation is deliberately not reconstructed into service calls. Its empty hydrated call list must not be mistaken for a valid no-op actuator. Extraction needs access to schema/completeness evidence as well as hydrated assets. |
| Existing graph facade | `DataflowGraph.getComputation()` returns an empty list and `adapt()` returns null. Neither reconstructs a committed plan today. |
| Existing encoder | `DataflowEncoder` emits a partial preamble, no definitions and `obs<runtime ID>` for RESOLVE. Activity descriptions can contain this text. Treat it as inspection output, not authoritative replay source. |
| Language | The sibling `klab-languages` `Observation.xtext` contains separate strategy and executable document forms, including define/observe/reference/apply, versions and ports. Verify the active generated parser, adapter and deployed artifacts together; the reference grammar alone does not establish executable replay. |

Concrete source locations:

- [KnowledgeGraph.java](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/data/KnowledgeGraph.java)
- [DigitalTwinImpl.java](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/digitaltwin/DigitalTwinImpl.java)
- [CompiledDataflow.java](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/CompiledDataflow.java)
- [KnowledgeGraphNeo4j.java](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/KnowledgeGraphNeo4j.java)
- [DataflowEncoder.java](../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/resolver/DataflowEncoder.java)

## 3. Extraction algorithm and required capture work

### 3.1 Snapshot and submission order

1. Authorize the context and obtain one consistent committed snapshot. A sequence of independently
   paged live reads is not sufficient when submissions may commit between pages. The first provider
   should be server-side, with a snapshot token bound to a database transaction or a materialized
   committed export view. Do not rely on a partially loaded client graph.
2. Read direct activity children of PROVENANCE. Distinguish context initialization, submissions,
   failures and in-flight work. The initial context-creation activity is not a submitted plan.
3. Select successful committed submission roots and order by **Activity.getStart()**, the persisted
   start timestamp. This is the primary sequence-reconstruction key for ordinary sequential submissions;
   a new sequence property is not a prerequisite. Keep activity start order distinct from completion
   order and respect causal dependencies when assembling the executable graph.
4. A snapshot with an earlier started submission still unfinished needs an explicit policy: initially
   reject strict export with a diagnostic rather than quietly exporting a purported complete history.
   Millisecond timestamp ties or overlapping submissions need additional evidence when their relative
   order matters. Use recorded causal links first. For proven independent work, a stable identity
   tie-break gives deterministic presentation without claiming an observed execution order.

If dependent submissions have indistinguishable start times and no causal ordering evidence, report
the ambiguity. A persisted context-local submission ordinal can supplement timestamps if needed;
adding such graph properties is within scope. The same applies to invocation identity and port/order
fields identified below. `GraphModel.Fields.SEQUENCE` elsewhere does not by itself establish an
activity sequence. Do not block otherwise complete historical contexts merely because they lack a
new optional ordinal. Check timestamp/causality conflicts, including clock skew, explicitly.

### 3.2 Activity and actuator collection

For each selected root, traverse its `TRIGGERED` descendants, with visited sets and context bounds.
Collect `HAS_PLAN` fragments only where successful committed execution evidence exists. Follow
actuator `HAS_CHILD` links to close the dependency graph. Use `RESOLVED` and direction-aware
`CONTEXTUALIZED_BY` links to recover observations. Do not assume the hydration of an Actuator has
already loaded its observation, children or context.

Record which activity introduced each fragment. Repeated links to the same plan must not replay it
twice; repeated executions or scheduled updates to the same observation must not collapse into one
execution. Observation identity, actuator occurrence and invocation identity are distinct. The
current actuator ID convention and graph persistence need an audit for repeated resolutions before
choosing an occurrence key. A naive map keyed only by observable or observation ID is insufficient.

Within a fragment use dependency order, persisted sibling order and ordered call lists. Add explicit
edge/input/output bindings and invocation ordinals where they are missing. Do not turn a scheduler
rank into an invented port binding. Preserve reference occurrences instead of recursively cloning
their producer. Unsupported cycles, unresolved continuation fragments and legacy opaque computation
are blocking diagnostics. Support for feedback/time transitions is a separate stage.

### 3.3 Portable reconstruction

- Assign stable local symbols from the ordered selected occurrences, with collision handling. Runtime
  numeric IDs may appear in a diagnostic lineage map, never as portable observation identities.
- Emit `define observation` for submitted objects with no producer: full observable (including units),
  portable identity, context, geometry/time, metadata, links/endpoints and supplied value or payload.
  Acknowledgement with no calls is meaningful and must not be confused with missing legacy calls.
- Emit executable `observe` for chosen computations, preserving call order, actual arguments,
  implementation versions and explicit ports. Strategy URNs remain provenance annotations.
- Local dependencies use symbols. External dependencies either bring their producers into the closure
  or become declared observation prerequisites, depending on the request policy. Never satisfy an
  unresolved reference by semantic search during replay. Verify context closure in both policies.
- Record original worldview and live resource requests. Capture implementation versions at
  compilation. Do not derive a pin solely from a service-call URN or a later installation.
- Preserve effective execution geometry, partial coverage, mediation, missing-data behavior,
  annotations and sharding when they influence execution. Distinguish coverage of resolution from
  actual execution support. Missing partial-coverage policy prevents certifying those exports.
- Export large supplied inputs as immutable payloads with checksums, media/representation and
  dependency entries. Never use arbitrary Java serialization as the portable value format.

## 4. Semantic API and entry points

The initial model is [DataflowDocument](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/lang/dataflow/DataflowDocument.java).
It uses immutable serializable value records rather than live runtime assets or parser nodes:

| Element | Initial representation |
|---|---|
| Header | name, version, replay/adaptive mode, ordered requirements and declarations |
| Requirements | kind, identity, optional version and checksum |
| Definition | named observation, full observable source, portable identity, optional context, geometry, value, metadata and endpoints, or a separately named typed value |
| Executable observation | named observable, context, strategy provenance, geometry, ordered child observations and apply calls |
| Apply | implementation, required version, named arguments, explicit output port |
| Reference | external identity and observable; local references are symbol/port values |
| Values | text, decimal number, boolean, closed observable source, local port, external payload |

[DataflowDocumentBuilder](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/lang/dataflow/DataflowDocumentBuilder.java)
preserves insertion order and checks duplicate symbols, forward/missing references, context symbols,
output ports, argument names, mandatory implementation versions and payload descriptors. A later call
within an observation may reference an earlier output of that observation. Documents and nested lists
are detached from subsequent builder/list mutation. Direct record construction remains possible;
the source boundary validates directly constructed documents too.

This is **structural validation only**. It does not parse observable strings, validate source identifiers,
resolve versions, check geometry, verify payloads or decide whether a computation can execute. Mode
ADAPTIVE is reserved in the header, but no continuation node is supported in this subset.

[DataflowExtractor](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/DataflowExtractor.java)
is implemented by [PortableDataflowExtractor](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/PortableDataflowExtractor.java).
The lower-level API returns a diagnostic **Draft** with the snapshot token when available.
Selecting particular root activities can include their producers. The scanner still checks
the whole context. It takes the root commit lock, reads four context-bounded result sets
in one Neo4j transaction and releases the lock before resolving distinct observable sources.
Ordinary submissions pay for additional properties on existing writes, with zero export reads.

## 5. Serialization shared with other document types

[DocumentSerializer<T>](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/lang/DocumentSerializer.java)
is implemented by [DataflowSource](../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/language/DataflowSource.java).
It emits named `define value` constants and `define observation` inputs before their uses.
Serialization reparses the entire result with the generated Xtext observation parser and
checks semantic equality. The same parser handles resource import. Structured constants use
plain JSON without Java type tags. Runtime verifies call versions and bindings during replay.

Canonical source may normalize whitespace/comments; preserving original editing trivia is a separate
source-aware concern. Require semantic parse/serialize round trips and stable re-encoding. Unknown
required fields must fail before any persistent file is replaced. Payload staging and final publication
should be atomic as a package. Resource registration follows source validation and package checks.

## 6. Implementation and acceptance gates

| Capability | Work | Completion evidence |
|---|---|---|
| Structural model | Immutable semantic model, structural builder, extractor and serializer contracts | Focused builder tests for ordering, bindings and immutability |
| Capture | Verify start-timestamp ordering; supplement ambiguous cases if needed; capture execution occurrence identity, ordered dependencies, actual ports/versions, schema/completeness markers and snapshot contract | Neo4j contract tests including equal timestamps, concurrency, restart, repeated resolution and legacy records |
| Scanner | Context-bound PROVENANCE traversal, root filtering, nested activities, plans and dependency closure | Real graph fixtures: ordered roots, nested submissions, failed/in-flight roots, repeated references, cycles and missing records |
| Reconstruction | Definitions, portable identity/context bindings, requirements/payload closure and complete supported semantic nodes | No unresolved symbols or runtime IDs; precise gaps for unsupported captures; deterministic document per snapshot |
| Source | Parser adaptation, explicit polymorphic transport mappings, validators, canonical dataflow serializer | Bean/source/parser round trip, deterministic source, preservation of every supported executable field |
| Replay | Import into fresh context, input binding, requirement verification and lowering to runtime Dataflow/Actuator | Execute without fresh model selection; compare observations, identity relations, geometry and values |
| Packaging and extensions | Resource packaging and k.IM serializer; later adaptive/temporal/composition capabilities | Resource reload/replay and k.IM semantic round trips; separate tests for every added capability |

Each capability needs a bounded supported subset and explicit diagnostics for the rest. Avoid a
single success flag that means only that a text file was written. Suggested stable extraction codes
include `submission_order_unavailable`, `snapshot_incomplete`, `legacy_computation`,
`missing_binding`, `missing_implementation_version`, `unresolved_reference`, `unsupported_cycle`
and `unsupported_document_field`.

### Local verification on 20 December 2026

`PortableRegionTest` reproduces the 19-observation `staging.vxii.basic:cotechino` twin in
embedded Neo4j with synthetic member identities. It tests the enclosing region, automatic
observer, freshwater instantiation, elevation, slope and two optional change requests.
The exported program has four top-level observations and three constants. Freshwater,
elevation and slope are children of the region. All seven outputs remain addressable.
With controlled
adapter output, the compiled instantiator ran once in each destination. It submitted two and
four new members respectively, with zero Resolver selections. The test also checks an
independently submitted member and rejects a fixed input bound to a generated individual.

A separate read-only harness used the same live graph before and after the change, with
controlled observable resolution and four read statements, omitting the production lock.
After one warm-up, the three baseline exports all failed at the region cycle after five
meaning lookups (median 27.05 ms, range 26.32–28.20 ms). All three corrected exports parsed
and produced 7,896 UTF-8 bytes of source (median 28.60 ms, range 25.99–37.44 ms for export).
The completed traversal resolved seven distinct meanings, once each, including the two
change requests. No member required a lookup. In a separate replay step with controlled
registration and scheduling, the actual polygon generator produced 13 members on a new
grid. The original twin contained 12. Random counts are not regression assertions.

The five-observation Neo4j fixture in `ReconstructionSnapshotTest` executes five statements
per explicit export, including the lock. Reopening the graph preserves the snapshot token.
For the same graph, the source-only and IDE endpoints each need one request and five statements.
The UTF-8 source was 1,613 bytes. The JSON snapshot was 2,771 bytes including provenance and
statistics. In-process export and encoding took a warm median of 24.34 ms for source
(15.65–40.96 ms) and 16.62 ms for JSON (14.86–33.30 ms) over three paired trials after one
warm-up, with source first. The timings exclude HTTP and rendering. The tab adds zero requests
on graph opening, hidden commits and unchanged reselection. The JavaFX test counted one request
on first selection, one after two hidden commits and one on the next visible commit.

The portable submission tests exercise the normal scheduler path with zero Resolver selections
and check rollback when a destination meaning is missing.

The local raster comparison used the same fixture and dependencies, swapping only
`CompiledDataflow` from `17e9cbc49` for the working copy. Each timing excludes one warm-up
and covers three fresh-context trials. These are module measurements with controlled service
boundaries.

| One raster call | Previous compiler | With version capture |
|---|---:|---:|
| Resource lookups per compilation | 1 | 1 |
| Actuator `dataJson`, UTF-8 bytes | 108 | 140 |
| Warm median compile time, ms | 1.49 | 1.35 |
| Range, ms | 1.17–2.96 | 1.22–1.40 |

The extra 32 bytes record the selected implementation version for replay. In
`TemporalProcessIntegrationTest.portableReplayReadsCurrentRasterOncePerDestination`,
export adds zero resource lookups. Each destination performs one lookup and one raster read.
Overwriting the TIFF changes all three output cells from 17 to 25. The warm median for the
whole fixture, including file creation, compilation, export of a supplied snapshot, import
and both replays, was 52.18 ms (46.03–70.43 ms).

## 7. Full-stack tests and open decisions

The user's `klab.staging.vxii` workspace contains the project suite at
`testcases/klab/staging/vxii/testsuite.kactors`, with submitted-region identity and direct/implicit
quality paths. Its `samples/dataflow.obs` is entirely commented historical design material, not a
parser fixture. A commented source sketch is not a parser or replay acceptance fixture.

Extend that suite once export/import actions exist: submit the Ruaha region, resolve Elevation and
the Normalized transformation, export the successful snapshot, parse/import into a fresh context,
execute and compare identity relationships, units, geometry, viable data and values within declared
tolerance. Check that replay does not select models again. Add sequential independent submissions,
shared dependencies, external inputs and negative cases for missing versions, failed work and legacy
provenance. Run against the fully deployed local Resources/Reasoner/Resolver/Runtime configuration.
Java tests remain useful for graph contracts, ordering and serializer edge cases; they do not
substitute for this deployed-service test.

Decisions to settle before the corresponding implementation stage:

1. Which timestamp-tie/concurrency cases need an additional persisted ordinal, and what snapshot
   semantics should be exposed for concurrent work? Should export require a quiescent context initially?
2. Can current persistence distinguish successive invocations for one observation, and where should
   occurrence IDs and actual call bindings be recorded without changing observation identity?
3. How are submitted observation identities rebound: preserve catalog identities, remap namespace,
   or require caller-supplied bindings? Conflicts must never silently overwrite target observations.
4. Which literal/structured definition types, metadata and links are required for the first full-stack
   fixture, and which payload store supplies immutable checksummed inputs?
5. Which execution capability/version contract pins calls and mediations? Which geometry and
   partial-coverage cases can replay safely now?
6. Which generated/deployed observation grammar version will be the first supported serialization
   target? Freeze that together with the AST adapter and round-trip fixtures.

These questions concern extensions beyond the supported finite subset.
