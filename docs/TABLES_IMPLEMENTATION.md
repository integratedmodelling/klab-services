# Observation table implementation

A k.IM `define table` statement projects to a model whose output is a named observation view.
Resolution commits the model binding and provenance in the twin. Reading that observation computes
a typed snapshot from the bound qualities and any native polygon collections. See the [authoring and usage guide](TABLES.md) for the
version 1 definition language.

## Java API

```java
import org.integratedmodelling.klab.api.services.RuntimeService;

// engine is an authenticated Engine, context is a ContextScope, and region is its subject.
var focus = context.within(region);
var observation = engine.observeTable("reports.terrain.elevation_counts", focus).get();
var result = focus.getService(RuntimeService.class).readTable(observation.getId(), focus).get();
```

Use the method body with an Engine connected to Resources and the Runtime that owns the twin.
The first future yields the table observation. Check that it resolved successfully before using
its durable ID for the second call. The second future yields the typed result. Handle failure and
cancellation on both futures. Use the same context and focus on both calls. [Engine][Engine] ·
[RuntimeService][RuntimeService API] · [RuntimeClient][RuntimeClient]

## HTTP API

`POST /api/v1/observation/table`, relative to the owning Runtime base URL, accepts the committed
table observation ID as a JSON integer. Send the authenticated context scope as for other Runtime
observation requests. The controller returns a job ID. Under the same authorization, poll
`GET /jobs/status/{id}` and read the completed JSON from `GET /jobs/retrieve/{id}`.
The result payload is `ObservationTableResult`. `RuntimeClient.readTable` handles this exchange.
[Controller][RuntimeServerController] ·
[Runtime client][RuntimeClient]

## Definition, resolution and read

1. **Adapt and retrieve.** The language adapter produces a `KimSymbolDefinition`. Resources can
   return the readable definition or synthesize its `KimModel`. Both paths enforce project READ.
   [LanguageAdapter][LanguageAdapter] · [ResourcesProvider][ResourcesProvider]
2. **Project and submit.** `TableModel` walks the reachable axes, fields and nested layouts to
   collect dependencies, grouping aliases with identical observable declarations into one port.
   Its definition fingerprint canonicalizes map order and preserves list order. `TableObservation`
   supplies the synthetic output identity, observation builder and model constraint. Modeler,
   Java Engine and `core.context.table` use the ordinary root submission path.
   [TableModel][TableModel] · [TableObservation][TableObservation] · [ModelerImpl][ModelerImpl] ·
   [CoreActorLibrary][CoreActorLibrary]
3. **Resolve and commit.** `ResolutionCompiler` verifies the submitted model against the caller's
   readable definition and resolves its typed ports in the original bearer. Ports can reuse
   eligible committed observations. `DataflowCompiler` encodes a plan on the terminal actuator.
   `CompiledDataflow` commits the definition fingerprint, terminal actuator ID and ordered source
   IDs. The table observation links to its terminal via `CONTEXTUALIZED_BY` and to its sources via
   incoming `AFFECTS`. A detached native collective reference contributes its committed producer
   witnesses to those edges. An object table binding records its observer selection.
   [ResolutionCompiler][ResolutionCompiler] · [DataflowCompiler][DataflowCompiler] ·
   [CompiledDataflow][CompiledDataflow]
4. **Read committed bindings.** Runtime runs the read in a serialized twin cycle, verifies the
   terminal and its plan, reloads the readable definition, checks its fingerprint and orders the
   observations from the graph edges by the bound port IDs. A changed definition requires a new
   submission. Repeated reads of a valid binding can capture newer committed storage revisions.
   [Runtime service implementation][RuntimeService implementation]

## Numeric evaluation

`NumericTablePlan` validates the executable clauses before storage access and compiles layouts,
measure operands, marginal selections, and the sorted union of bin cuts. The cell limit covers
every instance of a child, including children attached to totals. [NumericTablePlan][NumericTablePlan]

`ObservationTableProcessor` verifies committed source identity, quantitative native type, matching
observable and units, support and slice. It plans secondary inputs against the primary input's
grid, partitions and traversal. It opens all revision-pinned sessions before consuming values.
A stale acquisition retries the complete vector up to three attempts in total. The processor
closes opened sessions on exit and observes cancellation during acquisition and evaluation.
[ObservationTableProcessor][ObservationTableProcessor] · [StorageReads][StorageReads]

Each visited location contributes to a histogram bin or its missing bucket. For valid binning
values a binary search locates the interval. With several operands the aligned scan also tracks
each input's validity within those bins. Prefix counts let the renderer-independent evaluator
answer parent, axis and margin intersections from their boundaries. With *N* locations, *P*
distinct input ports and *K* distinct cuts, the scan consumes *N* aligned positions per port and
classifies the binning input at most *N* times. Histogram memory grows with the cuts and ports.
Output expansion and text rendering use the accumulated counts without rereading storage.
[ObservationTableProcessor][ObservationTableProcessor]

## Spatial evaluation

`NumericTablePlan` also compiles object dimensions and the area and mean reductions. The Runtime
revalidates completed native discovery over the sampling grid for the bound producer and original
observer. It captures the current eligible members during the read cycle. The graph batches
current-status checks and the Runtime reuses membership eligibility for identical observable
declarations within the capture. Empty completed discovery yields an empty member list. A changed
producer witness requires resubmission. [Runtime service implementation][RuntimeService implementation]

`SpatialTableReducer` indexes polygon-component envelopes once per distinct object port. For each
covered grid location it reuses candidate results and allocations across layouts. It uses prepared
geometry for covered footprints and robust polygon overlays at boundaries. Wrapped cells use the
pieces supplied by the storage scanner. Margins use union support, and child layouts intersect the
actual polygons inherited from their parent. One aligned storage pass supplies the numeric values.
The Runtime and Reasoner are outside the location loop. [SpatialTableReducer][SpatialTableReducer] ·
[TableCellGeometry][TableCellGeometry]

Overlays use the sampling-grid CRS. Physical area integrates polygons on the WGS 84 authalic
sphere (radius 6,371,007.1809 m). Projected edges are densified at intervals of at most 1 km before
inverse projection. Areas and weighted sums use compensated arithmetic. Square metres convert to
the requested compatible area unit at output. For a mean, area weights use allocated square metres
and sample weights use allocated area divided by the full cell area. [TableCellGeometry][TableCellGeometry]

Object-port revisions are content fingerprints of the completed contributor IDs and the ordered
member IDs, labels, and geometries. Numeric ports record their pinned storage revisions. The
object membership capture and geometry index belong to the result read and are reacquired with the
whole vector after a stale scan plan. [ObservationTableProcessor][ObservationTableProcessor]

## Result records

The JSON and Java representations follow the same immutable record structure.
[ObservationTableResult][ObservationTableResult]

| Record | Contract |
| --- | --- |
| `ObservationTableResult` | Schema version, definition URN, twin ID, primary source ID and revision, modeled slice, visited and valid primary counts, root view, ordered input vector, terminal actuator ID (`planId`) and definition fingerprint. |
| `Input` | Authored aliases, resolved observable URN, durable observation ID, pinned storage or cohort revision, modeled slice and encoded support for one distinct port. |
| `View` | Title, subtitle, ordered row and column header trees, and a complete row-major rectangle of cells. |
| `Header` | Stable key within the parent, title, subtitle, total flag, leaf span and ordered children. `nonAdditive` is set on an object axis that permits overlapping allocations. |
| `Cell` | Zero-based row and column leaf indices, field ID, and exactly one scalar or embedded view. |
| `Scalar` | Status, unit, eligible and valid counts, and exactly one signed 64-bit integer or double when the status is `VALUE`. Other statuses are `EMPTY`, `NO_DATA` for a mean with no valid inputs, and `UNDEFINED` for a share with a zero denominator. |

`CoreActorLibrary.Context.table` submits with the calling agent's provenance, reads the result and
returns a `CoreActorLibrary.Table` holding the captured snapshot. `ObservationTableText` exposes
`markdown(result)` and `csv(result)` without a live twin. Markdown flattens header captions and
numbers child details. CSV walks child views depth first and writes
`parent,row,column,field,value,unit,status,eligible,valid` with CRLF line endings. Row and column
paths use JSON Pointer escaping. The parent path appends each ancestor's row and column paths
as escaped tokens. [CoreActorLibrary][CoreActorLibrary] · [ObservationTableText][ObservationTableText]

[Engine]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/engine/Engine.java
[RuntimeService API]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/RuntimeService.java
[RuntimeClient]: ../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/RuntimeClient.java
[RuntimeServerController]: ../klab.services.runtime.server/src/main/java/org/integratedmodelling/klab/services/runtime/server/controllers/RuntimeServerController.java
[LanguageAdapter]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/language/LanguageAdapter.java
[ResourcesProvider]: ../klab.services.resources/src/main/java/org/integratedmodelling/klab/services/resources/ResourcesProvider.java
[ModelerImpl]: ../klab.modeler/src/main/java/org/integratedmodelling/klab/modeler/ModelerImpl.java
[TableModel]: ../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/engine/TableModel.java
[TableObservation]: ../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/engine/TableObservation.java
[ResolutionCompiler]: ../klab.services.resolver/src/main/java/org/integratedmodelling/klab/services/resolver/ResolutionCompiler.java
[DataflowCompiler]: ../klab.services.resolver/src/main/java/org/integratedmodelling/klab/services/resolver/DataflowCompiler.java
[CompiledDataflow]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/CompiledDataflow.java
[RuntimeService implementation]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/RuntimeService.java
[NumericTablePlan]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/table/NumericTablePlan.java
[ObservationTableProcessor]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/table/ObservationTableProcessor.java
[StorageReads]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/StorageReads.java
[ObservationTableResult]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/data/table/ObservationTableResult.java
[ObservationTableText]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/table/ObservationTableText.java
[CoreActorLibrary]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/libraries/CoreActorLibrary.java
[SpatialTableReducer]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/table/SpatialTableReducer.java
[TableCellGeometry]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/table/TableCellGeometry.java
