# Python API and monitoring guide

Import application types from `klab_client`. The service interfaces describe the
contract. Obtain their connected implementations from a `Client`, `AsyncClient`
or `Engine.client`. A standalone `ReasonerImpl()` or `RuntimeServiceImpl()` from
the former scaffold needs a configured client to perform remote operations.

## Services and knowledge

| Operation | Python entry point | Result |
|---|---|---|
| Inspect a service | `client.reasoner.capabilities()` and the corresponding methods on the other three services | `ServiceCapabilities.service_id` and the provider's raw descriptor |
| Resolve semantics | `client.reasoner.resolve_concept(text)`, `resolve_observable(text)` | Bound-to-wire `ConceptImpl` or `ObservableImpl`; read the URN, semantic types, contextualization and notifications |
| Explore a worldview | `SemanticExplorer(client).parents(definition)`, `.children()`, `.is_a(a, b)`, `.satisfiable(definition)` | Reasoner responses with knowledge-state metadata. `search_authority()` returns candidates for explicit selection |
| Find and inspect knowledge | `client.resources.list("MODEL")`, `.retrieve(urn, "MODEL")`, `.resolve(urn, knowledge_class="RESOURCE")` | Assets with raw metadata, or a `ResourceSet` containing the dependency closure. `ResourceInspector` gives bounded typed views |
| Read project metadata | `client.resources.retrieve(urn, "PROJECT", manifest_only=True)` | The Java Resources service can return just the project identity and manifest. Set a response byte limit when required |
| Plan an observation | `context.resolve(observable).result(timeout=60)` | Resolver job yielding a dataflow mapping. Direct peer calls require the originating Runtime ID and a permitted context |
| Compute and find results | `context.observe(request)`, `context.job(id)`, `context.observations(limit=32)` | Runtime job, resumed Runtime observation job, or a page of direct child observations |
| Inspect an existing twin | `client.runtime.get_context_info()`, `client.attach_context(root_id)` | Visible context descriptors and a scoped handle to one twin |

`Concept`, `Observable` and `Observation` are public interfaces. Their concrete
representations retain server fields in `.raw`. A local concept with a hand-written
URN is useful for describing data. Use service-resolved observables for submission.
A Java contextualization without a legacy `DescriptionType` equivalent remains
available as `.contextualization`. Geometry can retain dimensions and the raw wire
representation even when no local encoding exists.

## Digital twin, knowledge graph and evidence

A `DigitalTwin` is a view of one Runtime context. Reading `context.digital_twin`
or constructing its graph reader performs no I/O. Use the same context to obtain
the observation and its graph. This example follows the selected direction one page
at a time.

```python
from klab_client import KnowledgeGraph, fetch_execution_evidence, fetch_provenance

twin = context.digital_twin
children = context.observations(limit=16)
if children.items:
    observation = children.items[0]
    graph = KnowledgeGraph(context, max_links=16)
    page = graph.neighbors(observation, direction="incoming")
    for link in page.links:
        print(link.source.kind, link.relationship, link.target.urn)
    if page.next_offset is not None:
        more = graph.neighbors(observation, direction="incoming", offset=page.next_offset)
    lineage = fetch_provenance(observation, limit=16)
    evidence = fetch_execution_evidence(observation)
```

`twin.knowledge_graph` provides the default reader. `neighbors()` rechecks the
anchor's membership before requesting links. Direction, relationship filter,
offset, focus and observer belong to the query. A page is a partial view and has
no revision lease. `GraphProjection` retains explicitly loaded pages locally.
`twin.commits.inspect(commit_id)` reads a known cached change report in a root
context. A missing commit can indicate expiry or access restrictions. Use
`client.runtime.query_knowledge_graph(query_mapping, context)` for a native
structured query. Raw query text is unsupported.

Use `fetch_execution_evidence` to distinguish recorded activities and reported
outcomes from planned dataflows. A missing activity diagram or empty provenance
page leaves the corresponding question open. Async contexts use an awaited graph
reader and the `async_fetch_provenance` and `async_fetch_execution_evidence` functions.

## Read and export scientific data

An observation carries identity, geometry, observable, units and notifications.
`get_value()` reads its local DTO field. `fetch_data()` reads committed storage.
Supply the traversal curve and explicit offsets for the source. A temporal read
can require a `ScanSlice`. The following assumes a computed observation with a
known two-dimensional grid and at least three cells.

```python
from klab_client import ScientificData

data = observation.fetch_data([0, 2, 1], curve="D2_YX")
print(data.values, data.units, data.origin)
restored = ScientificData.loads(data.dumps())
assert restored.values == data.values
frame = data.to_dataframe()  # Requires the tabular extra.
```

The indexed API sends one request per offset, up to 256 offsets per call. Read a
few known cells this way. For large deliverables, select an advertised exporter
and stream the result. Inspect the returned media type, byte count and schema.

```python
formats = client.export_formats(observation)
for fmt in formats:
    print(fmt.schema_id, fmt.media_type)
if any(fmt.media_type == "application/geo+json" for fmt in formats):
    receipt = observation.export_to_file(
        "observation.geojson", media_type="application/geo+json", max_bytes=16 * 1024**2
    )
    print(receipt.path, receipt.bytes_written)
```

`open_raster` reads an exported raster and its masks, band axis and georeferencing.
`open_vector` reads supported GeoJSON feature collections. Use explicit category
dictionaries when interpreting raster classes. Preserve source identity, units,
slice, traversal order and missingness through analysis. `to_dataframe()` adapts
a finite indexed read. [Saved-handle table example](../examples/read_scientific_table.py)
and [raster exploration example](../examples/explore_exported_raster.py)

### Read source-authored category labels

The staging slope raster declares three discrete classes in its Resources metadata.
Its numeric GeoTIFF export uses floating-point storage. To apply the source dictionary
to that export, install the `analysis` extra and retrieve the codebook once. Use the
URN of the resource used by the observation's model.

```python
import json
from klab_client import RasterCategories, categorize_raster, open_raster

metadata = client.resources.retrieve(resource_urn, "RESOURCE").raw["metadata"]["delegate"]
codes = json.loads(metadata["categoryLabels"])
dictionary = RasterCategories(tuple((int(k), v) for k, v in codes.items()),
                              f"{resource_urn} sha256={metadata['sourceSha256']}")
observation.export_to_file("classes.tif", media_type="image/tiff;application=geotiff")
cells = categorize_raster(open_raster("classes.tif"), dictionary,
                          allow_integral_float=True).dataset
print(cells.category.where(cells.valid))
```

`categoryLabels` is part of this staging resource's schema. The original codes stay
in `cells.value`, including valid zeroes. The opt-in accepts only exact matches to
integer dictionary keys within the storage dtype's safe integer range. A fractional
or unknown valid value raises an error. Read `cells.valid` to distinguish a missing
cell from any class. [Staging verification and member trace](stage-two.md#categorical-rasters-and-filtered-members)

### Read labels from a native keyed GeoTIFF

A native `type of` observation can carry its class dictionary inside its GeoTIFF.
With the Python client's `analysis` extra installed, run this from the repository root.
The example reads the saved file offline.

```sh
python python-client/examples/read_keyed_geotiff.py python-client/tests/fixtures/keyed-levelground.tif
```

In a notebook, use the example's `read_labels(path)` function to get an xarray
dataset. Read `cells.category` for display labels, `cells.valid` for the mask and
`cells.value` for the file's numeric keys. Each export carries its own key-to-label
mapping in `TIFFTAG_IMAGEDESCRIPTION`. For qualified concept URNs such as
`agency:Appropriate`, use the live observation's `fetch_data` point reads.
[Offline reader](../examples/read_keyed_geotiff.py) · [Sample GeoTIFF](../tests/fixtures/keyed-levelground.tif) · [Source comparison](stage-two.md#native-worldview-backed-keyed-raster)

### Write several observations into one GeoTIFF

Install the `analysis` extra. Pass synchronous observations on the same grid in the desired output order. Each must export one georeferenced floating-point band in its reported units. The writer copies the grid and per-band units and stores each missing sample as NaN. It completes the file before publishing the destination.

```python
from klab_client import RasterExportBand, export_raster_stack

export_raster_stack("elevations.tif", [
    RasterExportBand("first survey", first_observation),
    RasterExportBand("second survey", second_observation),
], max_bytes=64 * 1024**2)
```

For a numeric STAC resource observed on a bounded daily grid, pass a `ScanSlice` as the third argument to each band. On distribution `develop/202612051343`, both bands can use the **same observation**. Supply UTC epoch milliseconds for the beginning and end of each interval. The same selector works with `fetch_data` and `export_to_file`.

```python
from klab_client import ScanSlice

day_ms = 86_400_000
jan_1 = 1_577_836_800_000  # 2020-01-01 00:00 UTC

def daily_slice(start):
    end = start + day_ms
    return ScanSlice("TEMPORAL_TRANSITION", f"{start}-{end}", start, end)

export_raster_stack("daily-elevation.tif", [
    RasterExportBand("2020-01-01", elevation, daily_slice(jan_1)),
    RasterExportBand("2020-01-02", elevation, daily_slice(jan_1 + day_ms)),
])
```

Create a fresh observation on the fixed distribution. An existing observation computed on `202612051251` can contain only the whole-period mosaic. For that older build, keep the separately bounded daily observation workflow. [Qualification and deployment scope](stage-two.md#selecting-two-dates-on-one-stac-observation)


### Read a native observation table

Pass the ID of a committed table observation and the context in which it was
created. The Runtime schedules a read job. The result carries the definition,
source and plan revisions, input aliases, slices, ordered header trees and
row-major cells. Each cell contains either a scalar or another table.

```python
job = focus.read_table(table_observation_id)
result = job.result(timeout=90)
print(result.definition, result.definition_revision, result.valid_locations)
for cell in result.root.cells:
    if cell.scalar is not None:
        print(cell.field, cell.scalar.status, cell.scalar.value, cell.scalar.unit)
    else:
        print(cell.field, cell.table.title, len(cell.table.cells))
```

In an async application, await both `focus.read_table(id)` and `job.result()`.
The v1 reader bounds the result body to 8 MiB and retains 64-bit counts.
`EMPTY`, `NO_DATA` and `UNDEFINED` each have a distinct status and a Python
value of `None`. `source_id` identifies the primary input. A native Java
Engine can create the named table and hand its observation ID to Python.
[Live table and geospatial qualification](stage-two.md)

## Events, resources and agents

For progress, start with `Job.status()`. A deployment with Qpid Broker-J can
also provide transient activity notifications. Configure separate broker credentials
and the virtual host for the exact root context. Closing the receiver releases
its local subscription.

```python
import os
from klab_client import ActivityNotifications, NotificationBroker

broker = NotificationBroker(
    os.environ["KLAB_BROKER_URL"], os.environ["KLAB_BROKER_USER"],
    os.environ["KLAB_BROKER_PASSWORD"],
)
with ActivityNotifications(context, broker, timeout=5, max_events=20) as receiver:
    event = receiver.read()
    if event is not None:
        print(event.kind, event.message_id)
```

A timeout can occur on a healthy subscription. After a disconnect, inspect the
Runtime again before advancing application state. Events may be duplicated or
out of order. The receiver's acknowledgement describes message delivery.

| Application task | Interface and boundary |
|---|---|
| Inspect or create source | `SourcePreviews`, `Authoring(client).parse(source, kind=...)`, then explicit workspace/project/document creation with `allow_write=True`. Keep the returned receipt and inspect provider notifications |
| Coordinate edits | `ProjectLock` and its async equivalent operate on a specific project. A lock alone carries no permission or revision guarantee |
| Import or contextualize a resource | `ResourceImporter.formats()` discovers schemas. `.upload(..., allow_write=True)` returns a Resources job. `resources.contextualize(...)` handles bounded Avro data for an authorized provider |
| Inspect behavior and manage an agent | `AgentPreviews`, `AgentExecutions`, `DeferredAgent`, `AgentChannel` and `AgentControlJournal` separate parsing, registration, commands and observed status. Registration requires explicit execution consent. AMQP control requires a separately provisioned broker |
| Run a bounded batch | `ExperimentRunner` takes a connection factory and explicit experiments. Outcomes preserve individual jobs, results and failures for inspection |
| Use proposed provider protocols | Revisioned drafts and conditional documents, shared grants, durable cursors, managed behaviors, dependency graphs, annotated inputs, read plans and copied compositions require a provider implementing the matching contract. Use the entry point's explicit opt-in where required |

For the less common operations, Dobbes' pinned reference contains parameter-level
contracts and examples. The parity matrix records which provider features still need
verification on current Java. [Detailed SDK reference](https://github.com/integratedmodelling/klab-services/tree/9db975b21146093a7962d29e28345a762519befd/python-client/docs)
and [current Java parity](java-parity.md)
