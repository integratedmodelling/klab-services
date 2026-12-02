# Observation tables for k.LAB 1.0

**Accepted design, 2 December 2026.** A named observation table resolves a set of observables in a digital twin and specifies a reduction of their values. The k.IM spelling is `define table` and its map carries a schema version. Resolve the inputs once, classify each aligned grid location, and accumulate values under the row and column keys to which it contributes. A table inside a cell uses the same inputs and inherits that cell's selection. The Modeler and Engine translate the named definition into a model-constrained observation. Its dependency graph supplies the inputs to a numeric snapshot. The context actor returns a table agent that can print Markdown and export CSV. [Supported syntax, staged delivery and verification](OBSERVATION_TABLE_IMPLEMENTATION.md)

## What the 0.11 implementation teaches

The sibling `klab` checkout identifies itself as `0.11.0-SNAPSHOT`. Two implementations matter to a redesign.

| Path in 0.11 | Behavior with consequences for 1.0 |
| --- | --- |
| `Extensions` → `TableViewModel` → `Model(IViewModel)` | A map becomes a view definition. Its compiler collects observables, and the derived model installs them as dependencies and adds a view resolver. `KnowledgeViewResolver` honors the schedule, finds the target observation, computes the view and registers it in the scope. This is worth preserving for reproducibility and for ordinary dependency resolution. [Definition][old-view] · [Derived model][old-model] · [Runtime resolver][old-resolver] |
| `TableCompiler.compute` → `TableArtifact` | The observation-backed path supports category and range filters, hierarchical dimensions, phases, expressions and summaries. For each phase and target location it tests the columns, then tests the rows for each active column. The inner loop can fetch the same state and convert the same cell area repeatedly. The first accumulation allocates a rectangular array of cell references. A sparse transition matrix can therefore pay for both unused combinations and empty storage. [Computation][old-compute] · [Cell allocation][old-cells] |
| Phase and total handling | On entering a second phase, the artifact moves the first accumulator into a map. New phase accumulators use the observable default even when the first phase used a forced aggregation. One summary path also substitutes zero for a missing computed value. Both can change the scientific answer. HTML, Excel and Markdown views are then built from this artifact. [Phase handling][old-cells] · [Summaries][old-summary] · [Renderer dispatch][old-render] |
| Header and data styles | `TableArtifact.getStyle` adds a row's styles directly to the column's own set. Styling one intersection can therefore affect subsequent rows. Its numeric formatter uses the locale default even though dimensions carry a number format. Give each header its own captions and compose immutable styles by property. [Legacy cell styles][old-style] · [Number formatting][old-format] |
| `data.table.TableValue` → `TableProcessor.compileStyled` | This is a separate path for tabular values. It groups a list of row maps, retains a list of contributing objects per row/column pair, then reduces and stringifies the values for output. Its header grouping is relevant to rendering. Retaining those lists would make a raster reduction grow with the number of input values. [Table value][old-value] · [Styled processor][old-styled] |

The legacy technical note tabulates area by land-cover class and elevation band, with totals. For *N* valid locations, *C* leaf columns and *R* leaf rows, the general loop tests *N × C* columns. With one matching column per location it also tests *N × R* rows. If every column matches, the row tests can reach *N × C × R*. The specialized pairwise compiler already bins the **observed** pairs of classes at two times, using a temporary raster to remember the first slice. Two pinned, aligned readers could produce those pairs directly with one contribution per valid location. These counts follow from the loop bounds. [Legacy table example][old-example] · [Computation][old-compute] · [Pairwise compiler][old-pair]

## Authoring a table

The examples share a k.IM namespace. They use the existing map and list literals, with `{{ ... }}` around a k.IM observable and quoted strings for references to local names. The proposed behavior starts when the definition class is `table` and the map declares `version: 1`. Today's Resources adapter carries a generic symbol definition. Named `===` lookup tables already map incoming values in scalar models and have their own adaptation path. [k.IM definition grammar][kim-grammar] · [Map, list and observable literals][literal-grammar] · [Namespace adaptation][adapter] · [Scalar lookup tables](LOOKUP_TABLES.md)

### A cross-tabulation with row percentages

```kim
namespace reports.land;

define table cover_by_elevation as {
  version: 1
  title: "Land area by cover and elevation"
  inputs: {
    cover: {{ type of land:LandCover of earth:Location }}
    height: {{ geography:Elevation in m }}
  }
  dimensions: {
    kind: { categories: "cover" }
    band: { bins: "height", cuts: (500, 1500),
            labels: ("Below 500 m", "500 to <1500 m", "1500 m and above") }
  }
  measures: {
    extent: { op: "area", unit: "ha" }
    portion: { op: "share", of: "extent", over: "row" }
  }
  rows: ("kind")
  columns: ("band")
  cells: (
    { id: "area", value: "extent", title: "Area (ha)" }
    { id: "pct", value: "portion", title: "% of classified row area" }
  )
  totals: ("columns")
};
```

A location at exactly 500 m enters the middle band. A location with missing elevation has no band under the default policy. The denominator for each percentage is the area with a band in that cover row. A renderer may round the percentage after division.

To migrate the 0.11 elevation table, its top-level target becomes the `height` input, its row and column filters become `kind` and `band`, its row-level area target becomes the `extent` measure, and its summary column becomes `totals: ("columns")`. This makes each input's role explicit even when the table measures geometry.

### A table inside each region's detail cell

```kim
define table regional_terrain as {
  version: 1
  title: "Terrain by reporting region"
  subtitle: "Area and elevation on the selected grid"
  inputs: {
    regions: {{ each earth:Region }}
    cover: {{ type of land:LandCover of earth:Location }}
    height: {{ geography:Elevation in m }}
  }
  dimensions: {
    region: { objects: "regions", membership: "fraction", overlap: "error", outside: "drop" }
    kind: { categories: "cover" }
    band: { bins: "height", cuts: (500, 1500),
            labels: ("Low", "Middle", "High") }
  }
  measures: {
    extent: { op: "area", unit: "ha" }
    elevation: { op: "mean", source: "height", weight: "area", unit: "m" }
    portion: { op: "share", of: "extent", over: "row" }
  }
  rows: ("region")
  cells: (
    { id: "area", value: "extent", title: "Region area on the grid (ha)" }
    { id: "mean", value: "elevation", title: "Mean elevation (m)" }
    { id: "detail", title: "Cover by elevation", table: {
        title: "Land-cover breakdown"
        subtitle: "Percentages use the classified area within each cover type"
        rows: ("kind")
        columns: ("band")
        cells: ({ id: "area", value: "extent" }, { id: "pct", value: "portion" })
        totals: ("columns")
    } }
  )
};
```

The detail cell for East contains its own captions, row headers, column headers, measures and totals. Its row percentages use only East's share of each location. The parent area includes cells with missing elevation. Expanding East can therefore explain both the distribution and a coverage difference.

### A transition matrix

```kim
define table cover_transitions as {
  version: 1
  inputs: { cover: {{ type of land:LandCover of earth:Location }} }
  time: { mode: "pair", from: "init", to: "focus" }
  refresh: "on_commit"
  dimensions: {
    opening: { categories: "cover", at: "from" }
    closing: { categories: "cover", at: "to" }
  }
  measures: { extent: { op: "area", unit: "ha" } }
  rows: ("opening")
  columns: ("closing")
  cells: ({ id: "area", value: "extent" })
  totals: ("rows", "columns")
};
```

Here one quality supplies two roles. Each covered location with valid classes at both endpoints contributes its area to one ordered pair. Diagonal entries report persistence. Off-diagonal entries retain the direction of change even if the total area in each class is identical at the two endpoints.

## Specification contract

| Element | Rules for version 1 |
| --- | --- |
| Definition | `inputs`, `measures` and a nonempty `cells` list are required. `dimensions` may be empty or omitted. Qualities bind to typed observations and an `each` substantial binds to a collectively observed set of objects. Aliases have definition-wide scope. Require unique names within each catalogue and unique field IDs within a view. |
| Axes and fields | An axis written as dimension names, e.g. `rows: ("region", "kind")`, groups outermost first. The explicit node form below names and styles individual branches. An absent or empty axis has one implicit member. `cells` supplies ordered fields at the innermost column level. `fields_on: "rows"` puts those fields on the row axis. Each field has exactly one of `value` (a measure name) or `table` (another layout). |
| Dimensions | `categories` groups by canonical category identity, with the label and order supplied separately. By default emit categories reached by at least one eligible tuple in this view, ordered by canonical key unless the dictionary declares a meaningful order. `bins` takes strictly increasing finite `cuts` in the input's bound unit. They define lower-inclusive, upper-exclusive interior bins and two open-ended outer bins. Bin keys are zero-based in cut order. Optional `labels` must have one entry per bin. Retain declared bins even when empty. `objects` uses the membership rules below. |
| Selection | `where: ({ dim: "band", keys: (1, 2) })` selects keys, with OR within a list and AND across entries. Filters may appear on a layout or a measure. A nested layout intersects its filters with both parent axis selections and all ancestor filters. Dimension `missing: "drop"` is the default. `"bucket"` makes a distinct missing key. Missing operands affect only the measures that read them and their derived measures. |
| Totals and shares | `totals: ("columns")` adds an All column across that axis for each row, and `"rows"` adds an All row. Together they also request the grand total. Each total uses the eligible support of the contributing keys and the original reducer state. For a mean, merge weighted sums and weights. For a ratio, recompute its numerator and denominator. `share` is 100 × the additive base measure divided by its same-view marginal. `over: "row"` holds the entire row tuple fixed and collapses the column dimensions, and `"column"` does the converse. An omitted or paged-out header still participates. Zero denominator gives an undefined result. Shares require a nonnegative additive base and exclusive allocations across the collapsed axis. |
| Nesting | A child may declare local axes, fields, filters, totals, captions and style overrides. It inherits the root inputs, time, dimensions, measures and named style catalogue. It may narrow parent support. A child in a total cell inherits the union selected for that total. The compiler knows the complete dependency set before any child is opened. An inline finite tree suffices for version 1. |

An `allocate` dimension can also distribute a quantity across named columns according to observed weights. For example, `destination: { allocate: ({ id: "local", fraction: "local_use" }, { id: "export", remainder: true }) }` references a dimensionless input named `local_use`. Putting `"destination"` on the columns allocates 10 tonnes at a location with a local-use fraction of 0.25 as 2.5 tonnes local and 7.5 tonnes exported. Multiply each contribution by its share after spatial allocation. Require finite fractions in [0, 1] and a unit sum within a recorded tolerance, allowing one final remainder to complete it. Diagnose excess or unallocated weight. A missing weight makes the allocation unknown. This operation divides a source quantity before reduction. The `share` measure calculates a percentage after reduction.

Base reducers declare their scientific operation explicitly. At one covered cell let **A** be the physical cell area, **a** the allocated area within the current selection, and **f = a/A**. A centre assignment has *f* equal to zero or one. Count only positive allocations.

| Measure | Contribution and resulting unit |
| --- | --- |
| `area` | Sum *a* for eligible locations and convert to the requested area unit. Geometry supplies the operand. |
| `count` | Count eligible locations with a valid `source` once per group. With no source, count all eligible locations. A cell shared by two polygons can count in each. Compute a union total directly for this case. |
| `sum`, `integral` | Sum an additive per-cell total *x* as *f × x*. At fractional boundaries require an explicit `allocation: "uniform"` to apportion an extensive cell total. For a density use `integral` and accumulate *x × a* in compatible units, e.g. tonnes/ha times ha yields tonnes. Reject a request to sum an intensive measurement as a regional total. |
| `mean`, `min`, `max` | For a mean require `weight: "area"` (*w = a*) or `"sample"` (*w = f*), and retain Σ*w x* and Σ*w* over valid values. Min and max consider each valid value with positive allocation. |
| `share`, `difference`, `ratio` | Evaluate after reduction from named measures. `difference` and `ratio` take `left` and `right`. Check units, validity and denominators before formatting. Opening and closing stock measures can be subtracted in this way. Named references form an acyclic graph. |

Distinguish an empty coordinate, eligible support with no valid operands, an undefined derived result, and a measured zero. Carry contributing and valid counts or weights for each measure. A count of valid operands can report zero over known, nonempty support. A failed dependency produces an unresolved table with its diagnostic. A successfully completed object discovery with zero members produces a valid empty object axis.

## Titles, subtitles and data styles

A table, an embedded table, a row, a column, any subrow or subcolumn, and a measure field can each declare `title`, `subtitle`, `title_style`, `subtitle_style` and `data_style`. The two captions are independent text fields. A caption may use `{label}` or `{key}` on a generated member, and `{unit}` on a bound measure. Substitute the current display label by default for a generated title and the field or node ID for a fixed title. An omitted subtitle takes no space. Validate placeholders in their local scope.

```kim
define table styled_terrain as {
  version: 1
  title: "Land cover by elevation"
  subtitle: "Classified land at the selected time"
  inputs: {
    cover: {{ type of land:LandCover of earth:Location }}
    height: {{ geography:Elevation in m }}
  }
  dimensions: {
    kind: { categories: "cover" }
    band: { bins: "height", cuts: (500, 1500), labels: ("Low", "Middle", "High") }
  }
  measures: {
    extent: { op: "area", unit: "ha" }
    portion: { op: "share", of: "extent", over: "row" }
  }
  styles: {
    heading: { font_weight: "bold" }
    caption: { italic: true }
    quantity: { format: "decimal", digits: 1, align: "right" }
    percent: { format: "percent", digits: 1 }
  }
  title_style: "heading"
  subtitle_style: "caption"
  data_style: "quantity"
  rows: (
    { id: "covers", title: "Land cover", subtitle: "Observed classes",
      data_style: { background: "#eef4ed" },
      children: (
        { id: "cover_row", by: "kind", title: "{label}", subtitle: "Cover class",
          title_style: { italic: true }, data_style: { digits: 2 } }
      ) }
  )
  columns: (
    { id: "terrain", title: "Terrain", subtitle: "Elevation above sea level",
      title_style: "heading", data_style: { align: "right" },
      children: (
        { id: "band_col", by: "band", title: "{label}", subtitle: "Elevation band",
          subtitle_style: "caption", data_style: { grouping: true },
          members: ({ key: 2, subtitle: "1500 m and above", data_style: { digits: 3 } }) }
      ) }
  )
  cells: (
    { id: "ha", value: "extent", title: "Area", subtitle: "{unit}" }
    { id: "pct", value: "portion", title: "Share", subtitle: "% of row", data_style: "percent" }
  )
};
```

In the explicit form an axis lists sibling node maps. Each node has a stable `id` unique among its siblings. A node with `by` emits one header for each admitted dimension key. A fixed node emits one header and can use `where` to select its support. `children` repeats this rule to any permitted depth. A list of names is shorthand for a single nested path. Use either names or node maps in a given list. An optional `members` entry overrides captions and styles for one generated member by its stable key. The example gives the High subcolumn a different subtitle and precision. Preserve configured sibling order and compute spans from the retained descendants. A node may request `subtotal: true` to display an aggregate at that level. Overlapping branch filters require a union total.

| Presentation rule | Renderer contract |
| --- | --- |
| Style vocabulary | A style is a named entry in the root `styles` catalogue or an inline property map. Use portable properties such as `font_weight`, `italic`, `color`, `background`, and `align`. Numeric data adds `format` (decimal, integer, scientific or percent), `digits` (fractional digits) and `grouping`. `empty_text`, `missing_text` and `undefined_text` can label the three absence states. A percent format consumes percentage points, so 50 displays as 50.0% at one digit. The requested rendering locale supplies separators. Preserve the typed scalar, unit and status in every result page. |
| Header text and style | Title and subtitle text belong to their node. Each has its own style cascade from table defaults through ancestor headers on the same axis to the node and then its member override. A total can carry its own captions and styles, e.g. `totals: ({ axis: "columns", title: "All bands", subtitle: "Classified area", data_style: "quantity" })`. |
| Data at a row/column intersection | Start with the scalar type defaults. Apply the table's `data_style`, the measure's `data_style`, the row ancestry, the column ancestry, and finally the field. Within either ancestry apply outer to inner and a member override immediately after its node. The last explicit value for a property wins and other properties survive. This order also applies when fields are on rows. On the four-cell fixture with an English locale, the Crop row displays `1.00` and `1.000` under the Middle and High area fields, both headed in ha. Its High share displays `50.0%`. |
| Embedded tables | The host row, column and field style the containing cell. The child inherits the enclosing table's style catalogue and table-level defaults, then applies its own table, row, column and field overrides. Give the child its own title and subtitle, as in `regional_terrain`. |

Intern resolved style maps in the result manifest. Header nodes carry both captions and their style IDs. Data pages can reference a shared style or a compact override. HTML can render the two caption lines and grouped spans, and a workbook exporter can use header cells and numeric number formats. A long-form export preserves the raw values and header paths. A presentation-only edit can regenerate these projections from the same verified aggregate states.

## A four-cell reference result

Each grid cell covers 1 ha. Two adjacent polygons, West and East, divide cell 2 equally. The last column lists their area fractions.

| Cell | Cover at initialization | Cover at focus | Elevation (m) | West / East |
| --- | --- | --- | ---: | --- |
| 1 | Forest | Forest | 400 | 1 / 0 |
| 2 | Forest | Crop | 500 | ½ / ½ |
| 3 | Crop | Crop | 1500 | 0 / 1 |
| 4 | Crop | Forest | missing | 0 / 1 |

At focus the regional table should render as follows.

| Region | Region area (ha) | Mean elevation (m) | Cover by elevation |
| --- | ---: | ---: | --- |
| West | 1.5 | 433⅓ | Child with two cover rows. Forest has 1 ha in Low and Crop has 0.5 ha in Middle. |
| East | 2.5 | 1166⅔ | Child with one cover row, shown below. |

Expanding East's detail cell gives the following local table. Each band is a grouped header with Area and Share fields.

| Cover | Low (ha / %) | Middle (ha / %) | High (ha / %) | All bands (ha / %) |
| --- | ---: | ---: | ---: | ---: |
| Crop | — | 0.5 / 33⅓% | 1 / 66⅔% | 1.5 / 100% |

East's remaining 1 ha lacks an elevation band. It contributes to region area and is excluded from the mean and breakdown. In the transition matrix Forest→Forest, Forest→Crop, Crop→Crop and Crop→Forest each cover 1 ha, including cell 4. The matrix reads only land cover. If cell 2 is later corrected from 500 to 1500 m, both regional detail cells move 0.5 ha from Middle to High. The two regional areas and all four transition entries retain their values.

## Execution in a digital twin

**Publication and resolution.** Resources would lower a versioned definition into a typed, portable table specification with source positions. Check duplicate map keys while the syntax tree still has the entries, before creating a Java map. Diagnose unknown versions, keys, references, style properties and invalid placeholders at their source. Validate types, units, reducer dependencies, selectors and depth budgets. For example, an unbound fraction input, a ratio that references itself and two `cuts` with the same bound each identify a specific authoring error. Hash unordered catalogues canonically and preserve the order of axes, fields, cuts and labels. Reuse the namespace admission result for its exact definition on publication and restart when source, validator, caller, worldview and dependency proofs match. Saving a namespace should require zero twin storage reads. [Definition adaptation][adapter] · [Admission contracts](ADMISSION.md)

Publish a named view model addressable by the definition URN (for example `reports.land.regional_terrain`). On a request in a context, compile one dataflow with one dependency per distinct reachable observable and a final table contextualizer. Traverse filters, weights, derived measures, nested cells, object selectors and temporal roles when collecting that closure. Aliases with different units or roles can share a source observation when the Resolver proves equivalence, while retaining distinct read bindings. The ordinary Resolver binds dependencies in the actual observer, geometry, scenario and authorization context. All required bindings must contextualize successfully before publication of a result. Index the terminal product by its report URN and attach provenance pointing to its inputs. [Dataflows](DATAFLOW.md) · [Collective completion](TIER1_COLLECTIVE_REDUCTIONS.md#completion-and-provenance)

**Take one consistent read.** Runtime would capture the state visible at one committed graph transaction for the authorized twin, then bind each source observation and modeled-time role to an immutable data revision. Include object membership and geometry versions, dictionaries, worldview commitment, unit mediation, query coverage and fill curve. Today's storage sessions pin individual sources. A coordinator must obtain the common snapshot and open or verify every binding against it. Retry a moving head as a unit. Historical requests require readable historical bindings. A provider unable to honor them must report which binding is unavailable. Use this same revision vector for every child page and export. [Planned read API][scan] · [Storage publication](BIG_DATA_STORAGE.md#stage-2-recoverable-shared-storage)

**Join by location.** Ask each source for a read-only `Storage.plan(StorageScan.Request)`, then `Storage.open(plan)`. Negotiate one consumer lattice, partition geometry, fill curve, mask and dense offset convention. Verify CRS and axis order, origin, resolution, extents and time support. Equal array lengths alone permit silent misalignment. Different native shard counts or traversals can use conformant index remapping. A genuine grid mismatch needs upstream mediation or a diagnostic identifying the input. Preserve the consumer's covered indices and each source's validity at them. Reconcile category dictionaries by canonical semantic identity before comparing codes across observations or revisions. The current public scanners expose typed values, validity and positions. A bulk table cursor returning primitive blocks, validity and dictionary-bound codes would be an additive optimization. [Storage interfaces][storage] · [Conformant reads](STORAGE.md#conformant-scanner-mediation-s2) · [Mask and cursor semantics](GRID_COVERAGE.md)

**Reduce by tile.** Compile category maps, bin searches, unit conversions, filters and the requested grouping keys before scanning. For a group of compatible measures and children, advance each distinct input role once over a tile. Classify each location once per required dimension, then update only matching keyed accumulators. A child grouping key includes its ancestor keys and field ID. Compute compatible children in the same pass, retaining partitioned detail states if expansion is deferred. The number of grid passes then depends on compatible reads, independently of how many parent cells display children. Roll up sufficient statistics from disjoint groups. For overlaps, distinct counts, or a parent whose child drops missing values, accumulate a separate parent group from its own eligible support. Keep the work beside storage. The Resolver, Reasoner and browser should make zero calls per location.

For *N* visited locations and a fixed set of dimensions, ordinary disjoint grouping costs one classification pass over *N*, plus updates for the memberships, measures and grouping sets requested. A numeric bin search costs logarithmic time in its cut count. Genuine overlap or many distinct child layouts can multiply updates. Budget workers, block size, live groups, object-index memory, spill bytes and output cardinality separately. Use bounded task-local primitive accumulators, flush sorted runs of **partial states**, and merge them by stable key and tile order. Preserve integer width, check overflow and use compensated floating sums with a specified merge order and tolerance. Select a dense array only where estimated occupancy and the byte budget justify it. Stream the sparse case. Report an exceeded limit with the affected axis or field. Cancellation or an incomplete merge releases sessions and discards unpublished pages. [Runtime shard limits](SHARD_EXECUTION.md) · [Bounded and shared providers](BIG_DATA_STORAGE.md)

## Objects as spatial aggregators

Bind `objects` to the completed collective in the selected context and at the selected time. Use stable member observation IDs for keys and the member labels for display. Clip to the requested grid support. Two same-named features remain distinct. Fetch membership and geometry descriptors once per bound revision, with spatially paged geometry for large collections. The existing whole-support count/presence reduction provides a precedent for proving discovery complete. Polygon allocation requires a new operator. [Collective reductions](TIER1_COLLECTIVE_REDUCTIONS.md#completion-and-provenance)

- **`membership: "centre"`** assigns the whole admitted cell to zones covering its physical centre. **`"fraction"`** uses the area of the cell footprint intersected with the zone, preserving holes, multipart features, clipped polar cells and split antimeridian footprints. Measure area in an appropriate equal-area CRS or through a geodesic area kernel with a recorded precision policy. The grid domain is the footprint of cells admitted by the Runtime's consumer mask. Fractional membership subdivides those footprints. Source coverage and missing data still apply. [Grid coverage](GRID_COVERAGE.md) · [World boundaries](GRID_ALIGNMENT.md#world-boundaries)
- Require **`overlap`** and **`outside`** explicitly. `overlap: "error"` requires disjoint polygon interiors over the selected support. Adjacent polygons may share a boundary or occupy different fractions of one cell. For a centre lying exactly on a shared edge, assign it to the lowest stable member ID. `"all"` reports each zone's full contribution and marks that axis non-additive. Grand totals use the union once. `outside: "drop"` omits uncovered support from that grouping. `"bucket"` assigns the unclaimed fraction to an Outside key, computed from the union of covered footprints.
- Index object envelopes by tile. Accept full interior spans cheaply and intersect only boundary candidates under the chosen precision policy. For a child inside two object selections, intersect the actual footprints of both zones with the cell. Multiplying two marginal fractions can allocate area to an empty intersection. Cache reusable tile memberships by grid, coverage, member identities, geometry revisions and policy. A moved or retired object invalidates tiles touched by its old **or** new footprint.

## Modeled time, revisions and live refresh

Time selection and refresh answer different questions. A request can reproduce a table at a historical modeled instant using the revisions known at a particular graph commit. The user can also follow corrections to that same instant. Record both coordinates with the result.

| Selection | Semantics |
| --- | --- |
| Snapshot (default) | `time: { mode: "snapshot", at: "focus" }` uses the request's modeled instant. An untimed context uses its committed state. A temporal request without an explicit instant binds the twin's latest **completed** modeled frontier in the captured cut. `"init"` selects initialization and a UTC instant selects a historical state. A persistent state is valid until superseded or its support ends. A source with a gap contributes missing there. |
| Endpoint comparison | `mode: "pair"` pins both endpoints. Dimensions and measures reading a changing source identify `at: "from"` or `"to"`. Object axes also specify which boundary version to use. Taking a fixed zone vintage at both endpoints answers change within that boundary. Comparing successive boundaries includes the effect of boundary change. Report this choice. Equal-time events follow committed causal order, with an explicit event identity where selections would otherwise be ambiguous. |
| Periods | For a series, use e.g. `time: { mode: "series", from: "2020-01-01T00:00:00Z", until: "2023-01-01T00:00:00Z", step: "P1Y", zone: "UTC" }` and place the reserved `"period"` dimension on one axis. Buckets are half-open calendar intervals. A base measure declares `time_op` as `"closing"` (stock just before the end), `"duration_mean"`, `"rate_integral"`, or `"interval_sum"` for nonoverlapping interval totals. Split at value, validity and membership changes. Use actual elapsed overlaps for rates and duration-weighted sufficient statistics for means. Prorating an interval total requires `time_allocation: "uniform"`. Expose covered duration and flag incomplete periods. Temporal rollups require a compatible time operation. |

For example, a carbon stock observed as a density in tonnes/ha can be spatially integrated at opening and closing and the two totals subtracted. Two snapshots of a constant 10-tonne stock give zero change. A flow of 2 tonnes/day observed for 36 hours contributes 3 tonnes to a rate integral.

The default `refresh: "on_request"` produces an immutable result. With `"on_commit"`, an active subscription or explicitly materialized table follows relevant committed changes. Consume `TransitionCommit` and `TemporalStateDelta` for journaled quality events, and reconcile ordinary state revisions and object membership/geometry commits too. An untimed revision may change a snapshot without advancing modeled time. Ignore rolled-back or provisional writes. Use the durable commit identity to deduplicate delivery, replay after disconnect, and coalesce compatible invalidations. Keep a last successful result visible with its revision while a replacement builds. Publish the new headers, cells and children atomically. [Transition envelope][commit] · [Quality delta][delta] · [Untimed state history][state-history] · [Scheduler publication](OCCURRENCE.md#storage-no-ops-and-delivery)

Retain per-tile partial states and a dependency index from source revision, spatial support and time interval to affected tiles and periods. A delta names support and shards and need not contain old and new values at every offset. Replace the affected tile's previous contribution and re-merge affected ancestors. This works for a lost minimum, a category change, a changed row denominator and a moving object. A correction invalidates subsequent intervals for which the corrected state was carried forward. Use a full rebuild against the new cut when support, history or retained partials are insufficient. Unrelated commits and effective no-ops should cause zero data reads. On restart or access changes revalidate the input vector, permissions and histories before serving cached pages.

## What a renderer receives

Return an immutable result manifest with the definition and result IDs, input revision vector, modeled-time selection, units and coverage policies. Each view has ordered row and column header trees with stable member keys, labels, levels, leaf spans and total flags. A cell is a typed scalar with status and coverage, or a child-table reference with the parent coordinate and the same result ID. Field titles, units and formatting travel as metadata. Sparse coordinate pages carry only present entries and retain enough axis metadata to distinguish missing, empty and zero.

Estimate dense page bytes from the row and column leaf counts, scalar widths and validity bits. Compare this with occupied entries times key, value and status width plus the sparse index. Choose per page family within the memory budget and share identical header subtrees. Optimize for bytes read to show the requested rectangle, first-page latency and bounded memory. Axis order and scientific totals are author decisions. A web renderer can expand one child in place. A spreadsheet exporter can put a child on a linked sheet. A flat export can emit the ancestor keys, row keys, column keys, field ID, value, unit and status in long form. Paging a completed result reads result pages only. Key the presentation separately by captions, styles and locale so that a formatting edit reuses compatible scientific states. Authorize every fetch against the owning twin and bound inputs, including a child fetched by reference.

## Reuse and acceptance decisions

Use the repository's Java 21 and managed JTS 1.20.0 for envelope lookup and prepared spatial predicates. JTS computes planar geometry, so the area policy belongs in k.LAB's spatial mediation. The upstream project offers EPL 2.0 or EDL 1.0 licensing. [Project versions](../pom.xml) · [JTS project and licensing](https://locationtech.github.io/jts/) · [STRtree](https://locationtech.github.io/jts/javadoc/org/locationtech/jts/index/strtree/STRtree.html) · [PreparedGeometry](https://locationtech.github.io/jts/javadoc/org/locationtech/jts/geom/prep/PreparedGeometry.html)

For spill-heavy workloads, DuckDB's Java JDBC driver is an optional candidate. Bulk-load typed partial states and compare its external grouping/sorting with a straightforward Java sorted-run merge. Include native-driver packaging, disk budget, cancellation and reproducible numeric merges in that comparison. Several aggregate functions have out-of-core limitations. The local scanner path can operate independently of that choice. Shared numeric storage and the opt-in Spark pilot are available foundations for partition work. Distributed table reductions would require their own execution and commit contract. [DuckDB Java API](https://duckdb.org/docs/stable/clients/java) · [Out-of-core operators and limits](https://duckdb.org/docs/current/guides/performance/how_to_tune_workloads) · [Driver license](https://github.com/duckdb/duckdb-java/blob/main/LICENSE) · [Scope of the Spark pilot](BIG_DATA_STORAGE.md#stage-3-opt-in-spark-grid-pilot)

The acceptance workload should include the four-cell oracle, a sparse two-date matrix with thousands of possible classes, the same grid with different physical shards and fill curves, and fractional regions with holes, overlaps and a moved boundary. Compare an independent scalar reference and a retained known-good build on identical inputs. Count source values and bytes read, distinct classifications, actual membership contributions, groups spilled, peak heap, and bytes to first page. Count dependency calls outside and inside the scan. For the regional fixture expect four visited locations, five positive zone memberships and four memberships with a valid band. A second field displaying the same reduction should add zero source bytes to a cold run. Paging a completed result, restyling a subcolumn or replaying a commit should each read zero quality bytes. Compare header spans and captions, the High-member override and the raw numeric values across HTML and spreadsheet exports. Record a cold run separately and the warm median and range of three fresh-context trials after one warm-up. These are acceptance criteria for a future implementation. [Benchmark comparison rules](RESOLUTION_PROFILING.md#checking-changes-for-regressions)

**Design checks.** The k.IM parser accepted the four complete definitions and four map fragments covering selection, allocation, styled totals and a time series. The parsed hierarchy supplied the captions and style properties used to check the Middle, High and percentage displays above. An independent calculation using exact fractions reproduced the regional areas, weighted means, row shares, transition counts and the correction to cell 2. The implementation plan records the executable subset, its numerical and export checks, and the benchmark workload. [Implementation evidence](OBSERVATION_TABLE_IMPLEMENTATION.md)

The versioned map, inherited child scope, per-level captions and styles, explicit reduction and spatial allocation policies, and committed revision vector form the accepted contract. The spill backend remains a measurement-driven choice. [Implementation stages and test gates](OBSERVATION_TABLE_IMPLEMENTATION.md#delivery-stages-and-gates)

[old-view]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/model/extensions/TableViewModel.java#L33-L64
[old-model]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/model/Model.java#L1120-L1140
[old-resolver]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/components/runtime/contextualizers/KnowledgeViewResolver.java#L58-L94
[old-compute]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/documentation/extensions/table/TableCompiler.java#L2164-L2405
[old-cells]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/documentation/extensions/table/TableArtifact.java#L179-L245
[old-summary]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/documentation/extensions/table/TableArtifact.java#L925-L953
[old-render]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/documentation/extensions/table/AbstractTableArtifact.java#L33-L56
[old-style]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/documentation/extensions/table/TableArtifact.java#L833-L840
[old-format]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/documentation/extensions/table/TableArtifact.java#L970-L985
[old-value]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/data/table/TableValue.java#L50
[old-styled]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/data/table/TableProcessor.java#L537-L685
[old-example]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/docs/src/main/asciidoc/org/integratedmodelling/documentation/technote/semantic_layer.adoc#L510-L535
[old-pair]: https://github.com/integratedmodelling/klab/blob/b0e530e40246c23ee928e67444d36ffe3a8d6010/klab.engine/src/main/java/org/integratedmodelling/klab/documentation/extensions/table/compilers/PairwiseTableCompiler.java#L100-L147
[kim-grammar]: https://github.com/integratedmodelling/klab-languages/blob/e77e5c87135abad34087c3132c2a8017f2083560/org.integratedmodelling.languages.kim/src/org/integratedmodelling/languages/Kim.xtext#L181-L188
[literal-grammar]: https://github.com/integratedmodelling/klab-languages/blob/e77e5c87135abad34087c3132c2a8017f2083560/org.integratedmodelling.languages.observable/src/org/integratedmodelling/languages/Observable.xtext#L207-L260
[adapter]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/language/LanguageAdapter.java
[scan]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/data/StorageScan.java
[storage]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/data/Storage.java
[commit]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/digitaltwin/TransitionCommit.java
[delta]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/digitaltwin/TemporalStateDelta.java
[state-history]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/StateRevisionHistory.java
