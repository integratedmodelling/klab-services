# Observation tables

Use an observation table to summarize observations in a digital twin. A table can count grid
locations in elevation bands, compare measured area across regions, or show a finer breakdown inside
each summary row. Publish the layout as a named k.IM statement and request it in the twin and
subject you want to study. The same definition can be used for different study areas.

The `table` class takes a report layout. Model actions can also use named classifier tables
to map values to outputs. [k.IM `define` object classes](KIM_DEFINE_CLASSES.md#table) · [Lookup and match tables](KIM.md#65-lookup-and-match-tables)

## Define a table

Save this example in a k.IM namespace in a project the requester can read. The worldview must define
`geography:Elevation`, and the selected region must support resolving it in metres.

```kim
namespace reports.terrain;

define table elevation_counts as {
  version: 1
  title: "Elevation counts"
  subtitle: "Covered grid locations"
  inputs: { height: {{ geography:Elevation in m }} }
  dimensions: {
    level: { bins: "height", cuts: (500), labels: ("Low", "Upper"), missing: "bucket" }
    band: { bins: "height", cuts: (500, 1500), labels: ("Low", "Middle", "High") }
  }
  measures: {
    covered: { op: "count" }
    measured: { op: "count", source: "height" }
    portion: { op: "share", of: "measured", over: "row" }
  }
  rows: ("level")
  totals: ("rows")
  cells: (
    { id: "n", value: "covered", title: "Covered" }
    { id: "valid", value: "measured", title: "Valid" }
    { id: "detail", title: "Bands", table: {
      title: "Distribution"
      columns: ("band")
      totals: ("columns")
      cells: (
        { id: "n", value: "measured", title: "Count" }
        { id: "pct", value: "portion", title: "Share", subtitle: "{unit} of row" }
      )
    } }
  )
};
```

The qualified name is `reports.terrain.elevation_counts`. Each root row shows covered and valid
locations. The detail in that row uses the same input but counts only within the parent row's
selection. A value of exactly 500 m belongs to Upper and to Middle. With elevations of 400, 500,
and 1500 m plus one missing value, All shows four covered locations and three valid elevations.
The Upper detail shows one Middle and one High location, each 50% of the measured Upper locations.
The Missing row shows one covered location and zero measured elevations. Its detail drops missing
values under the finer band's default policy.

## Summarize values by polygon

Use an object dimension to produce one row or column per member of a polygon collection. For
example, request the regions that cover your study area and use their boundaries to calculate
area and mean elevation. The grid comes from the elevation observation.

```kim
namespace reports.terrain;

define table regional_elevation as {
  version: 1
  inputs: {
    height: {{ geography:Elevation in m }}
    regions: {{ each earth:Region }}
  }
  dimensions: {
    region: { objects: "regions", membership: "fraction", overlap: "error", outside: "bucket" }
  }
  measures: {
    extent: { op: "area", unit: "ha" }
    average: { op: "mean", source: "height", weight: "area", unit: "m" }
  }
  rows: ("region")
  totals: ("rows")
  cells: (
    { id: "area", value: "extent", title: "Area ({unit})" }
    { id: "mean", value: "average", title: "Mean elevation ({unit})" }
  )
};
```

In the focused twin, submit `reports.terrain.regional_elevation` as you would an elevation-band
table. The region model must complete native discovery over the sampling grid. A successful
discovery with no members is a valid result. If you only need polygon areas and no measure or bin
uses the grid values, add `support: "height"` to select the sampling grid explicitly.

| Property | Behavior |
| --- | --- |
| `membership: "centre"` | Allocate a whole covered cell to a polygon that covers its physical centre. A centre on a shared edge goes to the member with the lowest observation ID. |
| `membership: "fraction"` | Allocate the portion of a covered grid-cell footprint that intersects each polygon. Holes, multipart boundaries, and clipped or wrapped cell footprints affect the allocation. |
| `overlap: "error"` | Reject polygon interiors that overlap within the covered grid. Shared boundaries are permitted. |
| `overlap: "all"` | Report each member's contribution. A location can appear under multiple members. Totals and share denominators use the union once. |
| `outside: "drop"` | Skip grid support that falls outside the polygons. |
| `outside: "bucket"` | Group the unallocated cell footprint under Outside and include it in All. |

Set all three policies explicitly. The display uses the member's name and the coordinate key uses
its durable observation ID, so two members with the same name remain distinct. A child layout
with another object selection uses the actual intersection of the selected footprints. For two
adjacent polygons dividing a cell in half, each receives its own half and their intersection has
no area. [Regional table with a nested breakdown by elevation band](../klab.core.services/src/test/resources/tables/regional_terrain.kim)

## Request and export a table

In Modeler, select the twin and its focal subject, then submit the named statement or its qualified
URN. The table observation records the resolved inputs. In a k.Actors behavior running on the
Runtime that owns the twin, import `core.context as context` and `core.file as file` to print the
same table and write a CSV file.

```kactors
ctx <- context.current()
terrain <- ctx.table("reports.terrain.elevation_counts")
terrain.print()
contents <- terrain.csv()
file.write("terrain.csv", contents)
```

Use an already focused context proxy or pass `:within observation` to select the bearer. Add
`+print` to the table call to print its Markdown before returning the handle. The file write goes
to the filesystem available to the executing agent.

| Handle verb | Result |
| --- | --- |
| `result()` | Typed snapshot with input observations and revisions, headers, scalar values, and children. |
| `print()` | Write Markdown to the actor console. |
| `markdown()` | Return Markdown, with numbered child tables below their parent. |
| `csv()` | Return long-form CSV with one record per scalar. |

Markdown presents percentages with one or two fractional digits. CSV keeps raw numbers and
includes the parent coordinate, row and column paths, field ID, unit, status, and eligible and valid
counts. Rendering an existing handle uses its captured values. Request the table again to capture
new inputs or revisions. A failure to resolve or read a required input fails the request.

## Definition reference

| Entry | Meaning |
| --- | --- |
| `version` | Required schema version, `1`. |
| `inputs` | Map aliases to k.IM observable literals. Aliases for the same observable declaration share a source. |
| `support` | Optional alias of a numeric quality to use as the sampling grid. Specify it for an object table that has no numeric bin or measure input. When the table uses bins, use their input as the support. |
| `dimensions` | Optional map of named bins or object groups. Use `bins` for a numeric input alias, `cuts` for strictly increasing finite boundaries in the input's units, and optional `labels` with one title per bin. A cut starts the higher bin. Use `objects` for a collective subject input alias and specify the three spatial policies above. |
| `missing` | Dimension policy. `"drop"` is the default. `"bucket"` adds a Missing member and includes it in that axis's total. |
| `measures` | Named `count`, `area`, `mean` and `share` definitions. A count without `source` counts eligible locations. A count with `source` counts locations where that input is valid. Area measures the allocated footprint. A mean uses a numeric `source` and a `weight` of `"area"` or `"sample"`. A share divides a count or area by its row or column margin. |
| `rows`, `columns` | Lists naming zero or one dimension per axis in each layout. An omitted or empty axis adds no grouping restriction. All numeric bins use the same binning input. |
| `totals` | Optional list containing `"rows"`, `"columns"`, or both. Each listed axis must name a dimension. Its All member uses that axis's full eligible domain. |
| `cells` | Nonempty ordered list of fields with unique `id` values in that layout. Each field has either `value` naming a measure or `table` containing a child layout. Fields appear as columns under each column member. |
| `title`, `subtitle` | Optional literal captions for tables and fields. Scalar field captions can include `{unit}` for counts, shares, area and means with an explicit output unit. |
| `time`, `refresh` | `time: { mode: "snapshot", at: "focus" }` and `refresh: "on_request"` are the defaults. Use `at: "init"` to select initialization explicitly. |

A child uses the definition's inputs, dimensions, and measures. It can declare its own captions,
axes, totals, and cells and inherits the intersection selected by its parent cell. This applies to
children in All rows and columns too. Layouts are limited to 16 levels below the root and 16,384
logical cells across the entire expanded result, including cells hosting children.

### Counts, shares and missing values

Declare a percentage with `{ op: "share", of: "measured", over: "row" }` or use
`over: "column"` for a column share. The denominator repeats the same count or area over the
corresponding margin, preserving the parent selection and the opposite axis's missing and Outside policies.
Shares use the 0–100 percentage scale. Totals and shares are evaluated over their selections.

A cell with no eligible locations is **Empty**. A source-bound count of zero in a nonempty cell
means that none of its locations had a valid value for that input. A share in a nonempty cell with
a zero denominator is **Undefined**. Use the eligible and valid counts when interpreting coverage.
Location counts count each positive allocation once. A split cell can therefore count under both
of two adjoining regions, while their total counts it once. Use an area share when fractional
allocations or varying cell sizes matter to the result. Area defaults to square metres (`m2`) and can use
a compatible output unit such as `ha`. It includes allocated footprint even where a quality has
missing data, unless an axis restricts that footprint.

A mean with `weight: "area"` weights each finite measurement by its allocated physical area.
`weight: "sample"` uses the allocated fraction of the full cell, so a whole allocated cell has
weight one. A mean defaults to the input's unit and can use a compatible output unit. A nonempty
selection with no finite input values produces **No data** for a mean.

### Input support and modeled time

Use quantitative qualities with native double, float, or 32-bit integer storage. For several
inputs, each source must have the same grid support and modeled slice and match its declared
observable and units. Different physical partitions and traversal orders can be aligned. Use
upstream models to prepare comparable support and units when necessary.

Focus works for untimed observations and for a source with an unambiguous single modeled state.
For a source with several modeled states, use explicit initialization for numeric tables. Object
tables require an untimed or single-state support and use the committed polygons visible to the
same bearer and observer used for submission. Unknown layout or reduction clauses are rejected.

[Java and HTTP APIs, Runtime execution, and result records](TABLES_IMPLEMENTATION.md)
