# Open-ended resource time and model selection

Choose **Until last applicable time** when a maintained resource has a known
start and its last usable date can change. Saving leaves the end absent.
A finite observation determines the dates to consider. Availability can vary
with the selected asset, caller, area and observation time.

## Editing a resource

1. Open **Geometry** in the Resource editor. **What this geometry means**
   summarizes the saved spatial extent, grid dimensions when available, UTC
   dates, cadence and treatment of gaps. The same text is visible with read access.
2. Select **Grid** for regular samples. Enter a start, time unit and positive
   step. An omitted step defaults to one. Calendar increments must be whole
   units. Fixed increments must represent a whole number of milliseconds.
3. Choose **How to use time**. Use **Logical** for a state that remains usable
   until superseded, such as a land-cover classification. Use **Physical** for
   values that must be supported throughout each interval, such as daily rainfall.
   A non-grid Logical or Physical extent takes its policy from **Time type**.
4. To keep a fixed cutoff, enter the first excluded instant. For example, an
   end of 6 January at midnight includes all of 5 January. To remove the cutoff,
   check **Until last applicable time** or clear the end. Unchecking the box
   restores the previous fixed end when available.
5. The explanation changes while typing. **Pending changes** means the fields
   differ from the decoded geometry. **Apply time changes** updates the encoding
   and marks it **Applied, unsaved**. Switching tabs preserves pending edits.
   Validate and Save apply pending fields first. Save creates the new baseline.
   Invalid values block application and display a correction.

Editing the raw encoding temporarily clears the preview. After a short pause
the server decodes the latest text. An earlier response cannot overwrite it.
Use the encoding for a single instant or irregular transition points. A REAL
clock retains its own scheduling semantics. A missing time dimension imposes
no temporal constraint. The editor never searches STAC for each change.

A draft can have an open Physical extent without an availability hook. The
editor warns about publication and the provider requires either a fixed end
or an adapter able to verify availability before publication. A legacy grid
without a policy defaults to Physical. A legacy irregular grid without a
cadence can be read, but the form requires a unit to author a regular grid.

An open daily grid starting at the Unix epoch is encoded as
`T1{tpolicy=physical,tscope=1,tstart=0,ttype=grid,tunit=day}`. Its cardinality
is unknown. There is no `tend` and no fabricated final step. Keep it as a
resource Geometry until a finite observation can bind it. A concrete grid
Scale needs both endpoints. A locator such as `t1{time=0}` is a point.

## A five-day example

Request daily results for 1–5 January UTC, ending at the start of 6 January. A has
products for days 1, 2 and 4. B has products for days 3, 4 and 5. Both are admissible
and cover the same cells. A ranks first. Each product here explicitly covers one day.

| Interpretation | 1 | 2 | 3 | 4 | 5 | Outcome |
| --- | --- | --- | --- | --- | --- | --- |
| Logical state from A | A1 | A2 | A2 | A4 | A4 | Record the source dates of the carried values |
| Physical, A then B | A1 | A2 | B3 | A4 | B5 | Complete, with one writer per day |
| Physical, A alone | A1 | A2 | gap | A4 | gap | 3/5 available, incomplete |

A request beginning on day 3 may use A2 as a Logical seed. A request before A1
cannot borrow A1. If B covers only the west on day 3, the east still needs another
model. An envelope spanning days 1–4 would lose the hole on day 3.

## How the resolver chooses a source

| Evidence | Decision |
| --- | --- |
| No dated declaration | Use ordinary resolution. No availability call is added. |
| Static Logical state | The declared start establishes the state. Carry it forward up to any explicit cutoff. A later state cannot fill an earlier gap. |
| Static Physical interval | Intersect its bounds with the request. An open declaration alone proves no interval. |
| Dynamic item collection | Ask the owning provider for actual support using the invocation and finite target. A collection start alone does not establish a Logical seed. |
| Disjoint dates, empty reply, invalid intervals, access failure or timeout | Assign no unverified steps. Report failures through the scoped diagnostics and try eligible alternatives. |
| Forced model, pipeline or required input | Require complete support. A forced choice cannot silently acquire a different model. |

An explicitly Physical request disallows Logical carry. An ordinary observation
grid supplies the cadence. The resource policy controls whether values can carry.
Times use half-open UTC intervals. A point cannot prove coverage for a period.

The provider adds the time declaration, revision and capability to the resource
result. Runtime preserves it during prerequisite preparation. The Resolver asks
for dynamic evidence in candidate order. A selection or failure is reused only
within that resolution attempt, keyed by provider, invocation, declaration,
target, caller, context and transaction. A new attempt can discover new data.
This evidence stays separate from source admission and persisted model validation.

For direct single-output qualities, `ResourceTime.Remaining` tracks unassigned
ranges. It clips each candidate to whole output steps and subtracts each assigned
piece once. Only after every step has a producer are these graphs merged. A tiny
remaining gap still matters. When unresolved, the diagnostic identifies the first
missing instant. Other model coverage thresholds remain unchanged.

`DataflowCompiler` stores each selection on its actuator together with the
source date and resource revision. Initialization uses the first requested step.
Scheduled reads use the selected writer for the current interval. Restoring a
scheduled plan reopens only the selected producer and, for a mosaic, only the
selected sample. A stale revision or mismatched selection fails execution.
Resolve afresh after such a failure.

For a [mosaic with scalar actions](KIM.md#combining-resource-snapshots-and-tiles),
the leading URN list owns the time selection. The remaining actions run on the
selected sample at initialization and at each scheduled step. A classification
reads the current numeric cells even when the previous stored state was a
category. The complete sequence must cover the request. For example, a Logical
map with an explicit end of 1 January 2024 can supply the 2023 calendar year.
The 2024 calendar year starts at the cutoff and requires separate coverage.

## Providing temporal evidence

An adapter with an encoder can implement a method annotated
`@ResourceAdapter.Contextualizer`. The registry supplies a detached Resource,
the target Geometry and the authorized scope. Return the same invocation with
bounded support. For discontinuous support, use `ResourceTime.publish` with
sorted, disjoint spans containing start, exclusive end, source date and an
optional opaque binding. An empty list means no coverage. An unchanged open
descriptor provides no evidence. Use `availability = false` for preparation
needed only at encoding time. Adapters without a hook receive no such call.

The existing contextualization POST carries the invocation URN and geometry.
The provider retrieves the descriptor under its caller. The local encoder
receives a bound copy. Remote extraction sends the chosen token in the
`X-Klab-Resource-Binding` header for that Avro request only. Deploy the API,
common library, services and component together. Older providers without the
capability supply only static declarations.

### Maintained STAC assets

The sibling `klab.component.geospatial` component imports the advertised start
and preserves an open collection end for numeric item assets. Select the asset
and band. Choose Logical for a carryable snapshot. For a Physical product use
its actual start and end. If an instantaneous timestamp labels a product with
documented duration, set `sampleDuration` to an ISO duration such as `P1D`.
A nominal daily grid alone gives a scene no additional validity.

The contextualizer searches item metadata for the request, including earlier
items when a Logical predecessor or a product duration requires it. Matching
tiles at a date must cover the requested footprint together. The encoder reads
the bound items. The token records the source date, asset identity digest and
selection bounds. It contains no signed URLs. On a cache miss the adapter
reopens the original selection, even for a smaller shard, and checks its digest.
A fresh resolution always searches for new evidence.

### Two collections for one observable

Give each product its own model. For example, two Physical resources can
provide different days of the same elevation series.

```kim
private model local:staging:example:primary as geography:Elevation in m named survey;
private model local:staging:example:secondary as geography:Elevation in m named supplement;
```

Replace the example URNs with catalog URNs. Explicit names keep model references
stable when you reorder declarations. When several unnamed resource models
in a namespace infer the same identifier, the first keeps it and subsequent
ones receive suffixes such as `-2` and `-3` in source order. Distinct identifiers
let the Resolver retrieve each model's own source and evidence.

## Scope and limits

* Automatic gap filling combines aligned time steps for direct resource
  qualities. A single unsplit Physical period needs a single covering selection.
  Combining fractions of a step needs an explicit aggregation rule.
* Static mosaics can tile a date spatially. STAC checks footprint coverage per
  date. Separate models cannot fill arbitrary spatial masks within one step.
  Footprint coverage cannot guarantee every raster cell has a valid value.
* Use separate candidate models for independently changing collections.
  Dynamic multi-URN mosaics, mixed dated and undated mosaics, and partial
  process pipelines are unsupported. A dated strategy APPLY must be a single
  direct resource quality. Inline declarations use static support. Universal
  resources with no declared time retain their ordinary behavior.
* Direct COGs, collection assets, footprint queries and irregular transition
  schedules keep their existing extraction paths. Explicit nearest-sample
  behavior on an unplanned mosaic remains separate from strict resolution.

## Verification

The service tests cover editor decoding, catalog history after reopening,
publication, HTTP contextualization, Avro bindings, exact assignment, failed
probes, scheduled execution and restoration. The browser tests in
`resource-catalog.spec.ts` exercise the editor. `StacParityTest` uses a local
HTTP catalog and real TIFFs through a registered adapter.

### CORINE mosaic check

The 24 December 2026 check used four published CORINE accounting grids and a
1,114 × 547 cell request in Greece. The WCS adapter read all four dates
independently. The 2006 coverage used EPSG:3035 internally, although the
catalog geometry was geographic. All 2,430,748 valid values had a matching
legend entry. The remaining 6,684 cells were no-data. The Resolver selected
CLC2018 for 2023 and rejected 2024 at its declared cutoff.

A local Java 21 comparison built 2,000 mosaics per trial, checked the request,
serialized the index and selected each date. The control gave the 2006 map
the other maps' grid so the previous implementation could admit it. After
one warm-up, the three-trial medians and ranges were as follows.

| Input | Median | Range |
| --- | ---: | ---: |
| Control at `0f0191618` | 449 ms | 279–456 ms |
| Control with footprint checks | 326 ms | 307–430 ms |
| Four published grids with footprint checks | 366 ms | 238–385 ms |

Every trial visited 8,000 members, selected 8,000 samples and encoded 744,000
index bytes. Restoring one date retrieved one member. These timings exclude
network reads. A separate check replaced one catalog footprint with an
EPSG:3035 grid to exercise the coordinate conversion during coverage checks.
The median for 1,000 checks rose from 3.7 ms to 138 ms. Runtime transforms
the request once per distinct additional projection, outside the cell loop.

### Deployed STAC check

Start GraphDB and the four local services with matching builds, install the
geospatial component in Resources and Runtime, and use an authenticated owner
with write access to the default local `klab.staging.vxii` test workspace.
With Java 21, Python, NumPy and rasterio available, run this from the repository
root, substituting the built distribution directory for `$dist`.

```powershell
python tools/validation/stac_time_fixture.py "$dist/klab.server.runtime"
```

The script serves an in-memory STAC catalog on loopback. It publishes three
temporary open daily resources, reads their saved geometry, writes three
private namespaces through the local file watcher and submits one-off twins.
It reads all four cells in each committed daily revision for 1–5 January
2025 UTC. The primary has observations on days 1, 2 and 4. The fallback
has days 3 and 5. Each Physical timestamp represents a documented `P1D`.

| Request | Expected result |
| --- | --- |
| Logical primary | 11, 12, 12, 14, 14 |
| Physical primary and fallback | 11, 12, 23, 14, 25 |
| Physical primary alone | First gap on January 3, no executable dataflow or raster reads |

The runner closes its contexts and removes its namespaces and catalog entries
even when a check fails. It uses unique names beginning with `timecheck`.
Run it separately from timed VXII trials. The standard VXII suite does
not include this catalog.

The editor makes zero geometry requests before opening the tab, one on open
and two total after a step edit and Apply, unchanged from the baseline.
The five-step fixture uses two dynamic selections for two contributing sources,
zero for the unvisited third model and zero for a static Logical seed. Before
this change the Resolver made no availability calls and could not establish
the two-source assignment. Repeated passes share one failed probe. A restored
second step retrieves one selected producer. STAC metadata selection reads
zero rasters.

A local Java 21 probe compared the 18 December 2026 10:38 distribution and
updated classes with a 30 × 20 spatial grid and a bounded two-day edit. After
one warm-up, three batches of 50,000 edits and timeline checks took a median
462 ms (455–477) before and 507 ms (494–596) after. The added validation and
policy handling cost about 0.9 microseconds per edit in this probe. Open daily
edits succeeded in 0 of 100 trials before and 100 of 100 after. This is a local
geometry measurement.

### Deployed results on 18 December 2026

The [fixed VXII comparison](RESOLUTION_PROFILING.md#checking-changes-for-regressions)
used separate service processes on the same host, GraphDB, profiling enabled
and four fresh contexts per distribution. The first context was a warm-up.

| Distribution | Warm-up | Median of three warm trials | Warm range |
| --- | ---: | ---: | ---: |
| 10:38 reference | 56.888 s | 36.689 s | 36.185–38.296 s |
| 14:04 candidate | 58.880 s | 40.918 s | 39.711–41.042 s |
| 14:22 with relationship fix | 55.340 s | 39.033 s | 39.000–39.110 s |

All twelve trials passed four assertions each and reproduced the same grid
digest, 13 members, 55 characterizations, 440 mapping calls, 55 filtering
calls, 69 `NO_MODEL` jobs and one resolved job. The last measured median was 6.4%
above the same-day reference. This workload checks resolution overhead.
It does not measure the cost of downloading remote STAC products.

The live STAC fixture passed all 40 daily cell checks. Publication took six
metadata requests. The Logical run made 28 metadata requests and the
Physical run made 29. Each read six rasters, including initialization
and five transitions. These counts include the Runtime reopening selections
from the separate Resources process. The primary-only failure took four
metadata requests. Neither publication nor failed resolution read a raster.
The Resolver reported the first missing instant as 2025-01-03 00:00 UTC.

Two private edits of the selection namespace took 431 and 564 ms to validate
on the 14:22 build. Identical repeat submissions used namespace proofs in
9 and 8 ms respectively. After removing the private benchmark namespace
and restarting the same distribution, 31 of 32 original namespaces reused
durable static proofs. The dependency witness for `staging.vxii.basic`
was incomplete, so the Reasoner validated that namespace again.

The original VXII suite passed all 30 actions and 150 assertions on both
the 14:04 and 14:22 builds. The relationship case previously tried to
look up provisional IDs before restoring the paired snapshots, producing
80 errors in Reasoner and 60 in Resolver. Both counts fell to zero. Runtime
still resolves those IDs in the owning transaction.

The 14:40 build also preserves the failed response to a revoked semantic
request without sending an error to an already interrupted context. It passed
259 focused Java tests and all 30 deployed actions with 150 assertions in
419.224 s. The canonical workload produced 116 characterization children,
315 `NO_MODEL` jobs, 52 resolved jobs and four deferred jobs. Its member
counts vary with random instantiation. The live STAC run reproduced the
values and request counts above. The fixed timings precede the change to
cancelled requests. The separately tested GraphDB shutdown fix uses Neo4j's
native shutdown checkpoint. The assembled 14:55 distribution retains the
same four service jars and includes that GraphDB fix.
