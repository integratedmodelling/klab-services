
# Implementing the k.LAB 1.0 observation table processor

The accepted contract is a versioned `define table` map. The delivery unit is a computed result that an agent can inspect, print or export. Reporting can later consume the same typed result. The first implementation runs on request in the Runtime that owns the twin's storage. [Table language, examples and legacy review](OBSERVATION_TABLES.md) · [Executable k.IM example](../klab.core.services/src/test/resources/tables/elevation_counts.kim)

## Requesting a table

Publish the example namespace in a readable project. Within a Runtime-hosted agent with an active observation context where elevation is resolvable, use the following k.Actors statements.

```kactors
ctx <- context.current()
terrain <- ctx.table("reports.terrain.elevation_counts")
terrain.print()
text <- terrain.markdown()
rows <- terrain.csv()
```

Import `core.context as context` with `using`. A focused proxy or `:within observation` selects the spatial context. The supplier returns a `core.table` handle when the dependency has contextualized and its result is complete. It logs the qualified definition, source revision and valid/visited counts. For immediate console output, `terrain <- ctx.table("reports.terrain.elevation_counts" +print)` prints through the handle and returns it. Markdown prints percentages with one or two fractional digits. CSV keeps the raw value and returns text, which an agent can pass to `core.file.write` to save a UTF-8 file. A failed or cancelled supplier has no table handle. [Actor reference](AGENTS_REFERENCE.md#coretable)

The example places a coarse elevation band on the rows and a finer band inside each detail cell. The native processor accepts aligned numeric qualities with double, float or 32-bit integer storage, one shared input for binning, one optional bin dimension on each axis, numeric cuts in the declared input units, labels, missing buckets, counts, shares of counts, axis totals, table and field captions, and inline child layouts. A cut belongs to the higher bin. A source-free count includes every covered location selected by the cell. A count with a source includes valid values. An empty selection and a valid count of zero have distinct statuses. The first increment supports initialization and unambiguous single-state focus. A multi-state focus requires an explicit `at: "init"` until the modeled frontier selector is available.

The model compiler validates dependency references before submission. The numeric processor checks its executable subset before opening storage. The limit of 16,384 logical cells includes every instance of every embedded layout, including children of totals. The nesting limit is 16. These bounds apply to result expansion, independently of the size of the source grid. Per-level row and column styles, object membership and historical/continuous refresh are accepted parts of the language with delivery gates below. [Captions and styles](OBSERVATION_TABLES.md#titles-subtitles-and-data-styles)

A reused port must identify a committed source visible in the selected twin. Numeric inputs must match the requested observable, units and spatial support. The processor aligns different physical partitions and fill curves over that support. Unit mediation, resampling, object aggregation and modeled-time history have separate implementation gates.

For *N* locations and *K* distinct cuts across all layouts, the processor visits each location once and binary-searches the cuts for each valid value. It uses *K + 2* long counters; a count without cuts needs no comparisons. Every cut starts the higher interval. Once the counters are prefix sums, the count for a parent/row/column intersection is a subtraction between its two boundaries, plus the missing count if the selection includes missing. Production resolves the boundary indices with binary search when building the result. A child in a total cell uses exactly the same mechanism. Retained memory grows with cuts and output cells. [Compiler](../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/table/NumericTablePlan.java) · [Storage reduction](../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/table/ObservationTableProcessor.java) · [Renderer input](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/data/table/ObservationTableResult.java)

## Stage 2 submission and dependency identity

The Modeler accepts a named statement or its qualified URN. The Java Engine provides `observeTable`. Both build a k.IM model whose output is the named table view. The existing observation submission transports this model under `ResolutionConstraint.Type.Model` in the focused context. A table request makes one root submission. Its inputs are ordinary resolution-graph children and can reuse committed observations. [Client model projection](../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/engine/TableModel.java) · [Engine implementation](../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/engine/EngineImpl.java)

```java
var focus = context.within(region);
var observation = engine.observeTable("reports.terrain.dependency_counts", focus).get();
var result = focus.getService(RuntimeService.class).readTable(observation.getId(), focus).get();
```

Dependency discovery starts at the displayed axes and fields. It follows nested layouts, filters, object membership, allocation fractions, measure operands and weights. Aliases with identical observable declarations share a port. Units and qualifiers are part of its identity. An unused declaration has no execution cost. The Resolver checks the submitted model against the caller's readable definition, batches typed ports within the retained semantic cycle and resolves each port in the original bearer. The persisted terminal binds the definition fingerprint and actuator ID to the actual input observation IDs. A changed definition requires a fresh submission. [Resolver](../klab.services.resolver/src/main/java/org/integratedmodelling/klab/services/resolver/ResolutionCompiler.java) · [Executable two-input definition](../klab.core.services/src/test/resources/tables/dependency_counts.kim)

The owning Runtime reads those graph edges in a serialized twin cycle, opens all selected storage revisions before the first value, and closes all leases on failure. A stale plan restarts acquisition of the whole vector, with a limit of three attempts. Each aligned location contributes once to the histogram for the binning input and to validity counts for the other operands. Each result input records its aliases, observable, durable observation ID, modeled slice and storage revision. The handle renders and exports the resulting immutable tree. A subsequent read can see a later committed source revision.

In the two-input fixture, `height` and `elevation` refer to the same elevation, while `gradient` occurs only in a nested count. The storage test uses different physical layouts, changes the second source between planning and opening, and checks that both plans reopen and the result includes only the complete new vector. The single-input 256 × 256 benchmark still opens one scan, visits 65,536 values, and reproduces all 32 scalar reference counts. The Stage 2 five-trial warm medians were 8.045 ms for the processor and 5.854 ms for the scalar reference on the shared Windows host. Classifications stayed at 65,536 and the extra cuts, totals and repeated exports added zero reads. The four-location renderer fixture grew from 11,605 to 12,006 serialized bytes with source identity and revision information. The four-port model constraint round-tripped in 9,208 bytes. The Resolver removes the model constraint before resolving child ports.

To exercise live clients, run `ObservationTableLiveCheck` on the Runtime distribution classpath from the repository root with Java 21. It takes the Runtime, Resolver, Resources and Reasoner base URLs in that order. The defaults are the standard local service ports. The check publishes a private k.IM namespace and a context behavior, creates a twin and region, verifies the two graph-bound inputs and the nested total, then asks the live context behavior to submit the same URN with `+print`. The behavior calls `result()`, `markdown()` and `csv()` on its returned `core.table`. The check compares the reused source IDs, Markdown row and CSV field with the first result and reports both actuator IDs and export sizes. [Live acceptance check](../tools/validation/ObservationTableLiveCheck.java) · [Published k.IM fixture](../tools/validation/observation-table.kim)

From the repository root, set `KLAB_RUNTIME_LIB` to the `klab.server.runtime` directory of the rebuilt distribution and run the following PowerShell command. Set the four optional URL arguments when the services use other ports.

```powershell
java -cp "$env:KLAB_RUNTIME_LIB/*" tools/validation/ObservationTableLiveCheck.java
```

The fixture gives `physical:Impedance` and `physical:Conductance` constant models on a nine-location region. A second alias refers to impedance, and conductance appears only in the child table. `LIVE_TABLE_BEARER` prints the context and bearer needed to reconnect. Set `-Dklab.tableCheckNamespace=<namespace>` to reuse the private verification project with a new twin. Supplying `-Dklab.tableCheckTwin=<context>` and `-Dklab.tableCheckBearer=<id>` as well reconnects to a persisted verification twin with an active context behavior.

### Live verification on 2 December 2026

The authenticated Engine submitted `tablecheck.iofiokacnppo.dependency_counts` within `earth:Region` 18504 in twin `tablecheck-c215e529.9ihx1cqqs`. The table observation was 18508 and its terminal actuator was 18511. The Resolver made two model queries for the three source names. The nested conductance count was 9. The 14.339 s elapsed time includes client submission, resolution, commit, queued work in the twin and reading the result. The Resolver reported 1.382 s for its attempt.

| Live model dependency | Source observation | Where it contributes |
| --- | ---: | --- |
| `physical:Impedance` | 18510 | The aliases `impedance` and `resistance` supply the root count and bins. |
| `physical:Conductance` | 18509 | The child table counts valid readings within each parent row, including the total. |

The compiled context behavior submitted the URN again and received a `core.table`. Its observation 18522 and terminal actuator 18523 reused both source IDs. A direct graph read found exactly two incoming `AFFECTS` edges on each table and one `CONTEXTUALIZED_BY` edge to its own terminal. Calling the handle produced 387 UTF-8 bytes of Markdown and 378 bytes of CSV. The two tables remain distinguishable in provenance even when every input is reused.

Three reconnects to the same twin took 4.643 s, 3.672 s and 3.148 s from the Engine submission through the result read (warm median **3.672 s**). Each used the same two source IDs and returned the same counts. For each reconnect the client also attached an actor console, captured the output from `+print`, and compared it with `report.markdown()`. These are end-to-end timings on the local multi-service stack. The storage-only benchmark above has a different workload and timer.

```kactors
context_scope <- self.scope()
report <- self.table("tablecheck.iofiokacnppo.dependency_counts" :within [context_scope.getObservation(18504)] +print)
csv <- report.csv()
```

To repeat this specific local run with the patched test services, run the following from the repository root. The Java classpath argument file belongs to this workstation's verification build. The distribution command above can be used after rebuilding the normal services.

```powershell
java '@target/table-check/stage2-harness.args' `
  '-Dklab.tableCheckNamespace=tablecheck.iofiokacnppo' `
  '-Dklab.tableCheckTwin=tablecheck-c215e529.9ihx1cqqs' '-Dklab.tableCheckBearer=18504' `
  ObservationTableLiveCheck http://127.0.0.1:8194/runtime http://127.0.0.1:8193/resolver `
  http://127.0.0.1:8092/resources http://127.0.0.1:8191/reasoner
```

The 37 focused Stage 2 checks passed on Java 21. They include the qualified-URN Modeler path, project READ revocation, model constraint serialization, ordinary Resolver and dataflow behavior, aligned scans, and the renderer contract. Run them from the repository root. [Modeler submission regression](../klab.modeler/src/test/java/org/integratedmodelling/klab/modeler/ObserverSettingSubmissionTest.java)

```powershell
.\mvnw.cmd -pl klab.modeler,klab.services.resolver,klab.services.resources,klab.services.runtime -am `
  '-Dtest=ObserverSettingSubmissionTest,ObservationTableExecutionTest,ObservationTableTextTest,ObservationTableAgentTest,ProjectMaterialAuthorizationTest,DataflowCompilerTest,ResolutionCompilerQueryTest,ObserverCompiledDataflowTest' `
  '-Dsurefire.failIfNoSpecifiedTests=false' test
```

This live check covers numeric observations at initialization. The dependency-projection tests also cover object collections and allocation fractions. A cold Resources restart and an unchanged namespace save with admission counters remain separate qualification checks. Object membership reduction, historical refresh and inherited cell data styles are scheduled in the stages below.

## Delivery stages and gates

| Stage | Implementation | Evidence required to close the stage |
| --- | --- | --- |
| 0 · Specification and independent reference | Retain real namespace examples and a scalar reference. Fix half-open ranges, missing policies, share denominators, physical units, child scope and authored order before optimising. | Parse the examples, validate the expected four-cell answers by hand, and retain the reference counts and timing for the same large-grid fixture. |
| 1 · Numeric snapshot and table agent | Compile the supported map, submit one typed input with the agent's usual provenance and resolution options, and open one revision-pinned native scan. Classify each valid value against the union of cuts. Prefix counts answer any interval intersection, margin or nested selection. Build the bounded typed result and expose the four handle verbs. | Run a k.IM-to-storage-to-agent fixture and inspect the typed layout, Markdown and CSV independently. Cover exact-cut values, missing data, cancellation, project access and escaped text. Additional fields, totals, children and repeated exports must add zero source scans. |
| 2 · Publication, dependencies and coordinated snapshots | Adapt the full schema in Resources, synthesize a discoverable table model with one typed port per distinct dependency, and route table requests from client twins to their owning Runtime. Batch semantic declarations outside candidate loops. Capture model/definition identity, ACL context, grid support, graph commit, modeled selection and all source/dictionary revisions together. Refuse mixed cuts and retry the whole capture if acquisition races a commit. | Save, restart and resubmit a real namespace. Check the same dependency set in the resolution graph for aliases used only in children and object dimensions. Exercise revoked access, missing and unresolved inputs, rollback, concurrent commits and cancelled acquisitions. Unrelated or unchanged source publication must add zero admission passes and zero model-port lookups. |
| 3 · General reductions, layout and styles | Read aligned primitive blocks across inputs. Intern actual categorical tuples and share sufficient statistics for counts, additive quantities, area, weighted means and allocations. Generate hierarchical fixed and dynamic header nodes, subtotals, both field orientations and member overrides. Carry separate title, subtitle and data styles through every level. | Run the cover/elevation oracle across shard counts and fill curves. Compare independent row and column marginals and union totals. Assert styles by property and member, captions, spans, nested parent scope and raw scalar values. A presentation-only edit reuses compatible scientific states and reads zero source bytes. |
| 4 · Covering objects | Pin cohort membership, durable object IDs, boundary revisions and CRS at the same cut. Index envelopes once per cohort. Use prepared geometry for whole tiles and clip only boundary cells. Compute weights with the declared physical-area policy. Track union coverage separately for overlaps and Outside. | Use disjoint, touching, overlapping and holed polygons plus an object moving between revisions. Compare centre and fractional modes against independent intersections. The regional fixture has four locations, five positive memberships and four memberships with valid elevation. Count candidate geometries, boundary clips and actual contributions. |
| 5 · Modeled time and changes | Implement historical focus, endpoint pairs, period operations and committed subscriptions. Pin each endpoint's values, validity, dictionary and boundary version. Retain per-tile sufficient statistics. Replay committed events idempotently and publish replacement trees atomically. | Compare every incremental result to a full rebuild for the same cut. Replay duplicate, late and out-of-order notifications, dropped connections, rollback, concurrent corrections and moving regions. For a constant 10-tonne stock the endpoint difference is zero. At 2 tonnes/day for 36 hours the integral is 3 tonnes. Unrelated commits and effective no-ops read zero quality bytes. |
| 6 · Large results, paging and Reporting | Bound memory by active partitions and a spill budget. Benchmark sorted Java partial runs and, if justified, a compatible embedded spill engine. Estimate dense and sparse page sizes from observed occupancy, publish stable result and child IDs and serve requested rectangles. Add Reporting adapters once available. | Run a sparse transition matrix with thousands of possible classes and a dense counterpart. Compare all pages to the scalar reference, including page seams and child expansion. Restart during spill/publication, exhaust quotas, cancel and retry. Record peak heap, spill bytes and first-page latency. Paging and expanding a completed result read zero quality bytes. |

Stages 2 and 3 build on the numeric snapshot. Stage 4 requires the multi-input cut and physical-area reducers. Stage 5 requires stable source, time and object dependencies. Paging can be developed against the typed fixtures before Reporting is available. The current implementation keeps a bounded dense result, without introducing a persistent table cache or a new storage backend. [Accepted spatial and temporal policies](OBSERVATION_TABLES.md) · [Storage work and backend qualification](BIG_DATA_STORAGE.md)

The numeric path uses the JDK and k.LAB's native scanners. Stage 4 can reuse the project's JTS `STRtree` and prepared predicates, with k.LAB supplying CRS-aware area. Stage 6 can compare DuckDB JDBC against sorted Java runs on the same spill fixture before adding a native driver dependency. [Java libraries considered in the design](OBSERVATION_TABLES.md#reuse-and-acceptance-decisions)

## Checking computation separately from layout

The headless fixture uses elevations 400, 500, 1500 and missing. Coarse rows Low, Upper and Missing have covered/valid counts of 1/1, 2/2 and 1/0. All has 4/3. Inside Upper, Middle and High each contribute one of two valid locations and 50%. Inside All, the band total counts three. Inside Missing, dropping missing on the child axis leaves empty cells. Expected numbers are specified directly in the test. The benchmark independently walks bin boundaries linearly. [Integration test](../klab.core.services/src/test/java/org/integratedmodelling/klab/runtime/storage/ObservationTableExecutionTest.java) · [Scalar reference](../klab.core.services/src/test/java/org/integratedmodelling/klab/runtime/storage/ObservationTableBenchmarkIT.java)

For each new reducer compare with an independent, deliberately small scalar evaluator. Include missing operands, exact cuts, negative and zero values, an empty extent, and repeated fields. Test weighting and unit conversion before rounding. Repartition and permute the same grid, then compare counts exactly and every floating reducer with a stated error tolerance. For overlapping membership, calculate the union total directly. Use randomized small grids with retained seeds alongside the hand-worked cases.

The split-shard fixture exercises native float and signed-integer cursors. A native floating NaN is missing. Integer validity comes from the planned scanner, which preserves the full signed range on the local backend. In the Missing row of the double fixture the source-free count has one eligible, valid contribution. The source-bound count has one eligible location and zero valid contributions.

## Testing the renderer boundary

* The immutable result carries the definition, twin ID, durable source ID, revision, modeled slice and visited/valid counts. Each view has ordered header trees and typed coordinates. A scalar carries its unit, status, eligible and valid counts, and a 64-bit integer or floating value. Each embedded view belongs to exactly one parent cell.
* Test JSON round trips through the service mapper. Check coordinate bounds, row-major ordering, uniqueness and scalar/child exclusivity against independently written expectations. Check header spans against descendant leaf counts. Test a real zero, empty support and undefined share independently. Check the child in a total cell as well as an ordinary member.
* Markdown uses one pipe table per view, with the nested table printed below its host and identified by the same detail number. Flattening a header path preserves titles and subtitles. CSV emits one record per scalar in depth-first order with explicit parent, row and column paths, field ID, raw numeric value, unit, status and coverage counts. Row and column paths use JSON Pointer escaping. An ancestor coordinate encodes both paths as tokens. CRLF records and quoted CSV fields preserve embedded delimiters and quotes. Compare output to hand-authored text, and render again after closing the source.
* When style support lands, snapshot the typed header tree, title/subtitle style maps and resolved data properties for subrows and subcolumns. Assert that an override on High leaves Middle and sibling rows untouched. At a fixed English locale verify `1.00`, `1.000` and `50.0%` against the accepted example. Run the same fixtures through future HTML and spreadsheet adapters and inspect the DOM header associations, merged ranges, numeric cell types, missing markers and nested links.

For the paged implementation, estimate a dense rectangle as the number of row leaves × column leaves × scalar width, plus status bits and child references. Estimate a sparse rectangle from the occupied coordinates, payload and row offsets, including the cost of recording each distinct absence status. Compare encoded bytes and reads for the same requested window, including a narrow first screen and an expanded total. Choose the smaller representation within the latency and memory budgets. Decode either representation into the same logical coordinates. A randomized rectangle test must reproduce headers, spans, values and child IDs across page boundaries.

## Measuring performance

Use one cold trial followed by at least three fresh-context trials after warm-up. Alternate execution order on identical source data, JVM, storage type and geometry. Record the median and range, the hardware/JDK/backend used, and whether preparation, scan planning, reading, finalization and rendering are included. Timing is descriptive. Automate deterministic workload and I/O assertions so CI remains usable on shared machines. [Repository benchmark rules](RESOLUTION_PROFILING.md#checking-changes-for-regressions)

| Workload | Counters and comparison |
| --- | --- |
| Single-input histogram | Compare all 32 bins for 65,536 native doubles on a 256 × 256 grid. Count storage plans/opens, visited and valid values, classifications, and upper-bound tests in the retained reference. Logical input payload is 524,288 bytes. Measure the actual value bytes fetched from shared storage separately when that backend is exercised. |
| Extra fields and nesting | Hold source, cuts and scope fixed. Add two fields, a marginal and a child in every row. Separate scan time from result expansion and export time. The number of valid classifications and source opens stays fixed. |
| Multi-input or spatial aggregation | Measure distinct semantic declarations and submissions, source tiles/bytes, dictionary translations, occupied groups, peak heap, geometry candidates and positive memberships. Vary sparsity, zone overlap and shard shape independently. |
| Dynamic and paged output | Measure affected tiles, reused partials, data rereads, replays skipped, publish latency, temporary disk, result bytes and time/bytes for the first rectangle. Compare a cold build, an unchanged request, one correction, a boundary edit, a style edit, restart and fetching a second page. |

## Evidence from the initial implementation

The focused suite passed 25 checks on Windows x64 with OpenJDK 21. A compiled k.Actors script requested the named definition, printed through `+print`, and wrote Markdown and CSV from the returned agent. The tests use the k.IM parser, service JSON mapper, k.Actors registry/compiler and local Runtime storage. Resources lookup, semantic declaration and dependency submission are supplied by test doubles. A separate Resources provider test grants and revokes READ on the same definition. The multi-service check above exercises the Stage 2 deployment path. [Compiled actor test](../klab.core.services/src/test/java/org/integratedmodelling/klab/runtime/storage/ObservationTableAgentTest.java) · [Text and layout contract tests](../klab.core.services/src/test/java/org/integratedmodelling/klab/runtime/table/ObservationTableTextTest.java)

The four-location fixture retrieved one definition, declared one typed observable, submitted one dependency and opened one scan. It produced 12 root cells and 32 embedded cells. The definition occupied 3,326 bytes with the service JSON mapper and the result occupied 11,605 bytes. The handle produced the same Markdown and CSV after storage closed. Correcting a stored value yielded a new revision and four valid input locations while the original snapshot retained three.

The benchmark ran on the local in-memory storage fixture, with 8 logical processors. Each trial created fresh storage for each implementation, alternating which ran first. Timings start before native scan planning and end after closing the scan and producing either the reference counts or the processor's typed result. Fixture construction, definition preparation, dependency resolution, Markdown and CSV are outside the timed interval. All 32 counts matched individually in every trial (array hash 2,012,403,753).

| Implementation, 65,536 values | First trial in a dedicated benchmark JVM | Warm median, five trials | Warm range | Input classification work |
| --- | ---: | ---: | ---: | --- |
| Retained scalar reference | 217.412 ms | 5.747 ms | 4.039–11.339 ms | 1,085,656 sequential bound tests |
| Snapshot processor | 53.216 ms | 5.089 ms | 4.343–24.404 ms | 65,536 classifications and 327,680 bound tests |

With 31 distinct cuts, the processor's binary search takes five comparisons per valid value. Both implementations traverse all 65,536 values once. The wider warm range includes JVM warm-up effects. The main test-suite run gave warm medians of 6.833 ms for the reference and 5.257 ms for the processor. A separate pre-implementation run of the retained reference recorded 24.746 ms (6.753–24.750 ms over three warm trials). Use the alternating comparison for this increment. Shared-storage I/O, spill and first-page latency have their own later workloads.

Run the focused checks from the repository root with Java 21. On POSIX use `./mvnw` as the launcher. Select only `ObservationTableBenchmarkIT` to repeat the timing in its own test JVM.

```text
.\mvnw.cmd -pl klab.core.services,klab.services.resources -am -Dtest=ObservationTableAgentTest,ObservationTableExecutionTest,ObservationTableTextTest,ProjectMaterialAuthorizationTest,ObservationTableBenchmarkIT,CoreActorLibraryContextTest,StorageScanTest -Dsurefire.failIfNoSpecifiedTests=false test
```
