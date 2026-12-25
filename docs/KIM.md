# k.IM modeling language guide

k.IM is k.LAB's declarative language for connecting semantic observables to the
resources and computations that can produce them. A `.kim` namespace does not
prescribe an imperative workflow. It publishes observation strategies that the
resolver can discover, rank, combine, and contextualize when an observation is
requested.

This guide follows the active
`org.integratedmodelling.languages.kim.Kim` grammar and the public language
contracts in `klab-api`, principally `KimNamespace`, `KimModel`,
`KimObservable`, and `Contextualizable`. Where the grammar and the current Java
adapter differ, the final section calls that out explicitly.

k.IM is one of three complementary user-facing languages:

| Layer | Language | Primary role |
|---|---|---|
| Semantic commons | [Worldview ontology language](ONTOLOGY_LANGUAGE.md) (`.kwv`) | Define and relate the concepts through which a community describes its domain |
| Semantic modeling | **k.IM** (`.kim`) | Associate observables with reusable strategies, data, and computations |
| Digital twin and interaction | [k.Actors](AGENTS.md) (`.kactor`) | Give observations, digital twins, users, and sessions reactive behavior |

The [observable expression guide](OBSERVABLES.md) documents the semantic query
and asset-description syntax used directly by `.kwv` and `.kim` and embedded as
`{{ ... }}` literals in all three languages.

## 1. What k.IM contributes

A worldview states what can be observed. A k.IM namespace states how some of
those observables may be produced in particular contexts. At resolution time,
k.LAB can:

1. interpret a requested observable against the active worldview;
2. discover compatible models and resources;
3. evaluate their coverage, dependencies, provenance, and permissions;
4. assemble a contextualization dataflow; and
5. submit the resulting observations to a digital twin, where k.Actors
   behaviors may react to them.

This separation is central to the semantic commons. A model author publishes
the meaning, applicability, and dependencies of a strategy without deciding in
advance which application, institution, or runtime will use it.

## 2. A minimal namespace

```kim
namespace examples.hydrology
  "Small illustrative hydrology namespace."
  using imod, earth, hydrology
  version 1.0
;

model public.data:hydrology:climate:rainfall
  as hydrology:RainfallVolume in mm
;

model hydrology:RunoffVolume in m*m*m
  observing
    hydrology:RainfallVolume in mm named rainfall,
    geography:Slope in degree_angle named slope
  set to [runoff(rainfall, slope)]
;
```

The first model exposes a network resource as an observation strategy. The
second declares two semantic dependencies and an expression that produces the
requested output. The expression is evaluated by a runtime component; its
function names are not built into the k.IM grammar.

## 3. Namespace preamble

Every file begins with one namespace declaration:

```ebnf
[visibility] [void] (namespace | scenario | worldview) name [documentation]
  [using imports]
  [over functions]
  [disjoint with namespace-paths]
  [version version]
  [observed as concept]
  [metadata]
;
```

### 3.1 Namespace identity and kind

```kim
namespace ecology.vegetation version 1.2;
scenario policy.rewilding using ecology.vegetation;
worldview local.extensions using earth;
```

- `namespace` publishes ordinary models and definitions.
- `scenario` groups alternative or overriding strategies that only participate
  when the scenario is active.
- `worldview` marks a k.IM namespace as bound to a worldview. It does **not**
  define ontology concepts; those belong in a `.kwv` ontology.

Namespace names are lower-case dotted paths. A documentation string may follow
the name. `version` is currently optional in the k.IM grammar, although a
stable version is strongly recommended for published namespaces.

### 3.2 Visibility and inactivity

The namespace can be `private` or `project private`. A leading `void` marks it
inactive without deleting its contents:

```kim
project private namespace project.calibration version 0.4;
void namespace experiments.retired version 0.1;
```

Use project visibility for implementation details that should be shared inside
one project but not exposed as part of its public modeling interface.

### 3.3 Imports

Imports may expose an entire namespace, all of its exported symbols, or a
selected list:

```kim
namespace examples.imports
  using earth,
        * from ecology.vegetation,
        (forest_cover, habitat_class) from project.shared
  version 1.0
;
```

Concept prefixes in observables must be resolvable through the active worldview
and imports. Imported model and definition names are subject to namespace
visibility.

### 3.4 Coverage and compatibility

The preamble can declare additional functions with `over`, namespace
incompatibilities with `disjoint with`, and a semantic subject with
`observed as`:

```kim
namespace regional.forestry
  using earth, forestry
  over space(shape = "administrative"), time(year = 2025)
  disjoint with experimental.forestry
  observed as earth:Region
  version 2.0
;
```

The exact functions available to `over` are supplied by installed components,
not enumerated by the grammar.

### 3.5 Metadata and annotations

Namespace annotations precede the preamble; metadata belongs to the preamble:

```kim
@documentation(category = "examples")
namespace examples.metadata
  version 1.0
  metadata {creator: "Modeling team", license: "CC-BY-4.0"}
;
```

Annotation names and parameters are extensible. Consumers should preserve
unknown annotations and metadata rather than silently discarding them.

## 4. Model declarations

The general semantic model form is:

```ebnf
[void] model [visibility]
  [source as]
  output-observable [, output-observable ...]
  [observing dependency-observable [, dependency-observable ...]]
  [action ...]
;
```

### 4.1 Outputs

A model has one or more output observables:

```kim
model earth:Elevation in m;

model hydrology:RainfallVolume in mm,
      hydrology:SnowfallVolume in mm;
```

An output may be annotated and can use the full observable syntax: semantic
operators, units, currencies, ranges, values, predicates, and other clauses
defined by the observable grammar. Prefer the smallest declaration that
captures the intended semantics.

### 4.2 Model visibility and `void`

Models can be `private`, `project private`, or `public`. A `void model` remains
parseable and documentable but does not provide an active resolution strategy:

```kim
private model calibration:Coefficient;
void model earth:DeprecatedIndicator;
```

Visibility controls discovery. It leaves the semantics of the observable unchanged.

In a [project defining a digital twin](DIGITAL_TWIN_DEPLOYMENT.md#model-visibility-for-every-deployment-mode),
every model in every k.IM namespace has at most `project private` visibility.
This includes an explicit `public` declaration. A `private` model remains confined
to its own namespace. Eligible project models have priority in the twin and its
children. A parent or a federated source gains no access to a downstream project's
models through the connection. For general publication, put reusable models in a
separate project.

### 4.3 Dependencies

Dependencies follow `observing`:

```kim
model vegetation:NetPrimaryProductivity in kg/(m*m)/year
  observing
    climate:AirTemperature in degC named temperature,
    climate:Precipitation in mm named precipitation,
    geography:Slope optional in degree_angle named slope
  set to [npp(temperature, precipitation, slope)]
;
```

`named` gives an output or dependency a local name. With no `named`, a simple
observable takes its code name from the local concept name. Drop the namespace
and convert CamelCase to lower-case words joined by underscores. For example,
`hydrology:WaterBalance` is `water_balance` and
`hydrology:PrecipitationVolume` is `precipitation_volume`. This name works
both as an action target and as an identifier inside an expression. Writing
`named precipitation` lets the expression refer to that input as `precipitation`.
The declaration still requests the same observable.

An explicit target or alias starts with a lower-case letter and continues with
lower-case letters, digits or underscores. Use distinct aliases when two namespaces
expose the same local name, when the same quality occurs in two units or roles, or
when a compound observable's generated name is unsuitable as an identifier.
For example, give `hydrology:StoredVolume of hydrology:Reservoir` the local name
`storage` with `named storage`. The colon-qualified concept belongs in the
declaration. Use the local binding in formulas. Inside a scalar expression
`self` also refers to the first output. [Expression bindings](EXPRESSIONS.md#contextual-transformations)

`required` and `optional` express availability requirements. Dependencies are
semantic requests, so the resolver may satisfy them with any compatible
strategy available in the current context.

For the exact observable clauses, see [OBSERVABLES.md](OBSERVABLES.md).

## 5. Sources and contextualizables

A source before `as` supplies the primary contextualizable for the model.

### Combining resource snapshots and tiles

List the resource URNs in one `model` statement to supply successive numeric samples.
Each map below carries its own dated geometry in the resource catalog.

```kim
model public.data:climate:maps:rain2015,
      public.data:climate:maps:rain2018,
      public.data:climate:maps:rain2021
  as climate:RainfallVolume in mm;
```

The dates come from catalog geometry. They can be irregular and declaration order has
no effect on selection. For a dated request the Resolver uses the
[declared time support](RESOURCE_TIME.md#how-the-resolver-chooses-a-source). A Logical
state can carry forward until superseded or its declared cutoff. A Physical interval
must cover the requested step. A point can supply the matching instant only. A map
from the future cannot fill a gap. An undated request starts with the earliest sample.
Only a mosaic without a Resolver time plan uses the nearest start, with earlier ties.

On a time grid with multiple intervals, a planned quality initializes from the first step.
For a quality X, Runtime pre-resolves `change in X` on the same bearer and records
that it `affects X`. The quality's saved computation selects the assigned sample at each
interval start. The context grid determines when to run. The list determines which
resources can supply the values. A later change request can reuse that writer.

Maps from different dates can have different native resolutions, bounds and
projections. Runtime checks that the request fits each source footprint in its
own coordinates. The adapter samples each selected map on the requested grid.
Missing cells in a sample stay missing.

Several maps at the same date can tile a rectangular area. For a purely spatial
mosaic, omit time from every resource. Tiles at one date need the requested projection,
matching cell sizes and aligned boundaries. They must fill a rectangle without gaps or overlaps.
Tile seams inside the request must fall on output cell boundaries.

Use numeric catalog resources with a common adapter, units, codelists and interpretation.
Runtime checks declared fields and geometry during resolution. At each scheduled interval
it reopens the selected sample under the current caller and checks its recorded revision.
It cannot infer whether two undocumented bands have the same meaning.

The merged numeric value is available as `self` to scalar actions in the same model.
For example, use a codes table to classify CORINE samples directly. Replace the
illustrative URNs with the accessible raster and mapping URNs.

```kim
model im.resources-main:eu.land:im.data.global:land-cover.clc2000,
      im.resources-main:eu.land:im.data.global:land-cover.clc2006
  as type of land:LandCover
  classified according to resources.example:staging:eu.land.legends:imod.corine.latest;
```

For each step Runtime selects the sample, reads the intersecting tiles and applies the
scalar actions in order. Only the final values reach observation storage. The mapping
can supply a colour per identity. Unknown codes produce no data. Scheduled restores
check the mapping revision and worldview again. The mosaic must cover all requested
steps. A second independent resource writer or a procedure cannot be part of this
scalar sequence.

Object snapshots are currently rejected. Extending this rule to objects requires stable
identities and a comparison with the last committed sample. A new identity would trigger
instantiation and a changed object would retain its identity. An absent identity could
indicate cessation only if the new sample completely covers the same population.

### Other model sources

Current grammar forms include:

- network resource URNs, optionally with a parameter map;
- local resource paths;
- expressions in brackets;
- numeric and Boolean literals;
- concept references or concept expressions in braces; and
- string literals.

Examples:

```kim
model public.data:climate:stations:temperature
  as climate:AirTemperature in degC
;

model public.data:landcover:global:esa {year: 2020}
  as ecology:LandCoverClass
;

model "data/local/reference.csv"
  as geography:ReferenceValue
;

model [normalize(raw)]
  as statistics:NormalizedValue
  observing statistics:RawValue named raw
;

model 0
  as hydrology:RunoffVolume in m*m*m
;

model {presence of earth:Water}
  as ecology:AquaticCondition
;
```

Whether a source can actually be used depends on a resource or runtime service
capable of resolving its adapter, service call, or expression language.
Parsing establishes structure; it does not prove runtime availability.

## 6. Contextualization actions

Actions refine how a model produces its outputs. They are adjacent clauses in
the model declaration; the current grammar does not use an `==` action
delimiter.

### 6.1 Set and expression actions

A quality model computes a value for each state in the geometry of its target.
The first observable is the default output of `set to`.

```kim
model hydrology:RunoffCoefficient
  observing ecology:LandCoverClass named cover
  set to [coefficient(cover)]
;

model hydrology:WaterBalance
  observing
    hydrology:PrecipitationVolume named precipitation,
    hydrology:EvapotranspirationVolume named evapotranspiration
  set to [precipitation - evapotranspiration]
;
```

For two cells with precipitation values 10 and 4 and corresponding
evapotranspiration values 3 and 2, the water balance is 7 and 2, in the same
volume unit and time interval. The inputs are read at each covered position.
Here `set water_balance to [precipitation - evapotranspiration]` names the
same output explicitly, even without `named water_balance`. If it were
declared `named balance`, write `set balance to [...]` or keep `set to [...]`.

In a process, `do [action]` runs once when a scheduled transition invokes
the action, however many cells or storage shards the geometry contains. For
example, `do [scope.info("Routing " + self.urn)]` logs the process once per
invocation. Here `self` is the process observation, the named ports are whole
observations, and `time` is the interval carried by `event`. The Runtime
discards the expression's return value. A bare `[action]` in clause position has the same meaning.
By contrast, the brackets before `as` in `model [expression] as Quality`
supply the model's value. A formula intended to fill a quality belongs in
`set` or in that source position.

A process that affects or creates a quality can also assign its individual
states. Declare the quality among the outputs or dependencies and name the
target. In this example the worldview declares that water routing affects
stored volume. `next_storage` supplies the volume at the end of the interval.

```kim
model hydrology:WaterRouting, hydrology:StoredVolume named storage
  observing hydrology:NextStoredVolume named next_storage
  set storage to [next_storage]
;
```

The target geometry controls the scalar evaluations. A process itself has no
scalar default. With several assignments the grammar also accepts
`set first to [a], second to [b]`. After an initial `do [action]`, a comma
clause of the form `target to [value]` is a targeted assignment.
[Process bearers, effects and prior state](OCCURRENCE.md#execution-and-semantic-contracts)

The optional `on` prefix belongs to the `set` alternative in the current grammar.

```kim
model ecology:DisturbanceState
  on event ecology:FireEvent
  set to [afterFire()]
;
```

The other trigger forms are `on initialization`, `on termination`, and
`on transition`. Triggered model actions are contextualization hooks, not a
substitute for sustained reactive behavior; use
[k.Actors](AGENTS.md) for observation and digital-twin lifecycles.

### 6.2 Integrate

```kim
@time(step=1.month)
model hydrology:WaterRouting, hydrology:StoredVolume in L named storage
  observing hydrology:NetInflowRate in L/s named inflow_rate
  integrate storage as [inflow_rate]
;
```

At each covered state the Runtime takes one forward Euler step, computing
`next = previous + rate × elapsed_seconds`. The rate expression reads the
prior state and inputs at that position. Its numeric result is in the declared
target unit per second. Request that unit on the dependency, as above, or
convert the rate in the expression. For example, 2 L/s for 10 s adds 20 L.
The scheduler supplies the actual interval, so January and February contribute
different volumes at the same constant inflow.

Name a numeric quality that the process affects or creates, among its outputs
or `observing` dependencies. An affected stock needs a committed starting
value. A newly created stock starts at zero on its first transition. Later
invocations accumulate from its last committed value, including after a
restart. Within the rate expression `self` denotes the target's prior scalar
value. A failed transition discards its staged changes.

### 6.3 Service calls with `using` and `over`

```kim
model geography:TravelTime
  observing
    geography:Origin named origin,
    geography:Destination named destination
  using routing(mode = "walking")
;

model climate:RegionalMeanTemperature
  observing climate:AirTemperature named temperature
  over aggregate(method = "mean")
;
```

Function calls are resolved through registered language and component
services. Their parameters, return types, and side effects are service
contracts rather than grammar-defined behavior.

### 6.4 Classification and discretization

Inline classifications map classifiers to semantic concepts:

```kim
model ecology:VegetationCondition
  observing ecology:VegetationIndex named index
  classified into
    ecology:LowVegetation if < 0.2,
    ecology:MediumVegetation if >= 0.2,
    ecology:HighVegetation if >= 0.6
;
```

The grammar supports Boolean, numeric, range, string, concept, set-membership,
relational, wildcard, and unknown classifiers. `discretized into` uses the same
classification structure for continuous-to-class conversion, with the additional
requirement that its numeric intervals form the validated discretization domain.

#### Classification according to an external code scheme

`according to` maps integer codes produced by a resource to concepts annotated with
the same code scheme. Codes are declared on the worldview concepts using `@code`:

```kwv
@code("corine", 211)
identity NonIrrigatedArableLand;

@code("corine", 231)
identity Pastures;

@code("corine", 311)
identity BroadLeavedForest;
```

A model can use the mapping without repeating a classification table when its output is
`type of X`, where X is the root predicate whose descendants carry the annotations:

```kim
model type of ecology:LandCoverType
  observing geography:CorineLandCoverCode named code
  classified according to corine
;
```

The name after `according to` identifies the first argument of `@code`. Scheme names
are lower-case path identifiers and are matched exactly. The second argument is a
signed 64-bit integer. A concept may declare codes for several schemes, but it may
have only one code in any one scheme.

The predicate X determines the hierarchy used to interpret the scheme. Codes are collected
from its descendants. A code must identify at most one descendant within the selected scheme.
Reusing the same scheme and numeric code below an unrelated root is therefore allowed;
duplicates within the requested hierarchy are errors.

At execution, all finite integral numeric representations compare by integer value,
so `232` and `232.0` denote the same code. Fractional values, values outside the
signed 64-bit range, non-finite numbers, and codes absent from the scheme produce
no-data. The mapping is derived from the committed worldview and compiled into the
same scalar classification machinery used by inline lookup tables; models do not
define or maintain a separate ontology-side lookup table.

### 6.5 Lookup and match tables

One-way lookup actions use an inline table or a named table:

```kim
model ecology:HabitatSuitability
  observing ecology:LandCoverClass named cover
  lookup(cover) into
  ===
  ecology:Forest | 1,
  ecology:Grassland | 0.6,
  * | 0
  ===
;
```

Two-way matching uses `match` and a two-way table. Give a reusable lookup or match table
an uppercase name with `define NAME as === ... ===;` and refer to it in model actions in
the same namespace.

Use the `table` object class to summarize observations in a digital twin, including numeric
bands, area and mean by polygon, totals, and nested detail. A Runtime-hosted behavior can
request the named report as a `core.table` handle. [`define table` reference](KIM_DEFINE_CLASSES.md#table) · [Observation tables](TABLES.md) · [Implementation and APIs](TABLES_IMPLEMENTATION.md)

## 7. Resource URNs

Network resources use a structured URN, conventionally:

```text
urn:klab:<node>:<catalog>:<namespace>:<resource>[@<version>][#<fragment>]
```

Each published component can be a dot-separated path. Each part starts with a
lowercase letter and can also contain digits, underscores and hyphens. Adapter
resource IDs can also contain uppercase letters. Preserve the published spelling.

The grammar also accepts the compact four-section form without the
`urn:klab:` prefix. Published documentation should normally use the full form
to make network identity explicit.

```kim
model urn:klab:institution:climate:observations:temperature@2.1
  as climate:AirTemperature in degC
;
```

URN identity is not a promise that every service can access the resource.
Catalog discovery, authorization, adapter compatibility, and runtime capacity
remain part of resolution.

A model can also reference an adapter configuration declared in its own namespace using
`inline:resources:<namespace>:<name>`. [`define resource` and the staging WCS example](KIM_DEFINE_CLASSES.md#resource)

## 8. Learned and nonsemantic models

### 8.1 Learned resources

A `learn` declaration describes a learned strategy and names the resource that
will hold or identify its learned state:

```kim
learn ecology:HabitatSuitability
  observing
    ecology:SpeciesPresence named presence,
    ecology:LandCoverClass named cover
  as project.models.habitat_learned
;
```

In the current grammar the `as` learned-resource target is mandatory. Training
and update mechanics depend on the runtime service supporting that resource.

### 8.2 Nonsemantic outputs

k.IM can also type products that are intentionally nonsemantic:

```kim
model number sampleCount;
model text reportTitle;
model boolean as convergenceFlag;
model subjects generatedSites;
model events detectedChanges;
model relationships inferredLinks;
```

Use these forms for implementation products that should not masquerade as
worldview concepts. Semantic outputs remain preferable whenever the product is
intended for discovery and reuse.

## 9. Definitions and reusable tables

`define` binds a value to a name in the namespace. The value can be a literal, a map,
or a classifier table.

```kim
define default_threshold as 0.5;

define HABITAT_SCORES as
===
ecology:Forest | 1,
ecology:Grassland | 0.6,
* | 0
===
;
```

To give a value a role in a workflow, put its class before its name. For example, the
Modeler can submit this named region to a digital twin.

```kim
define observation study_region as {
  semantics: earth:Region
  space: { shape: "EPSG:4326 POLYGON((0 0, 0 1, 1 1, 1 0, 0 0))" }
};
```

Use `observer` to nominate an agent, `resource` to configure an adapter, and `table` to
describe a report. The class reference gives the fields and staging examples for these
definitions and covers the related `query` and `grid` classes. [k.IM `define` object classes](KIM_DEFINE_CLASSES.md)

## 10. Scenarios and worldview-bound namespaces

A scenario is a selectable layer of strategies:

```kim
scenario policy.low_emissions
  using climate.baseline
  version 1.0
;

model climate:EmissionRate
  observing economy:ActivityLevel named activity
  set to [lowEmissionRate(activity)]
;
```

The model participates when the scenario is active. Scenarios should express a
coherent assumption set, not duplicate an entire base namespace.

A `worldview` k.IM namespace packages modeling content that is coupled to a
particular worldview. Concept declarations still belong in the corresponding
[`.kwv` ontology](ONTOLOGY_LANGUAGE.md). Keeping this boundary explicit lets a
community evolve shared meanings separately from implementations that observe
them.

## 11. Binding behavior with k.Actors

Use `@bind` on a model, a `define observation`, or a `define observer` to attach a
k.Actors instance to each observation it creates. This model binds its passive output to a
monitoring `task`.

```kim
@bind(behavior = "project.behaviors.monitor")
model hydrology:RiverCondition
  observing hydrology:DischargeRate named discharge
  set to [condition(discharge)]
;
```

The annotation accepts a bare dotted URN, a quoted URN, or the named `behavior` argument
shown above. A full `behavior` represents an individual agent. A `task` can read any
observation and report results. On an instantiator, each member receives its producing
model's binding unless an observation definition supplies an override. [k.Actors observation behaviors](AGENTS.md#101-observation-behaviors)

## 12. Resolution, services, and provenance

A k.IM model is a published candidate, not a command sent directly to one
machine. In a service network:

1. resource services expose namespaces, models, metadata, and resource
   descriptors;
2. reasoners compare requested and provided semantics under the active
   worldview;
3. resolvers select and compose applicable strategies for the context;
4. runtime services execute the resulting contextualizables and preserve
   provenance; and
5. digital-twin services receive observations and route lifecycle events to
   k.Actors behaviors.

Different institutions may host the ontology, models, referenced datasets,
adapters, and execution capacity. Stable semantic identity and explicit
dependencies allow discovery to improve without changing the model's meaning.

## 13. Authoring guidance

### 13.1 Start from the observable

Define or reuse the worldview concept first, then state the most precise output
observable the strategy actually provides. Avoid choosing a vague output merely
to make a resource appear broadly applicable.

### 13.2 Declare semantic dependencies

Use `observing` for information the resolver may satisfy independently. Use a
resource parameter only when it configures that specific resource. This
distinction is what allows alternate data and model providers to interoperate.

### 13.3 Keep expressions portable

Expressions and function calls depend on installed runtime components. Publish
the language, service, or adapter requirement in project metadata and avoid
assuming that a local function is universally available.

### 13.4 Preserve provenance

Prefer stable, versioned resource URNs for shared data. Provide creator,
license, temporal validity, and methodological metadata where appropriate.
Resolution can only communicate fitness and provenance that authors expose.

### 13.5 Put reactivity in k.Actors

Use k.IM actions to contextualize an observation. Use k.Actors for conversations,
stateful interaction, event handling, user sessions, and long-lived digital
twin behavior.

## 14. Review checklist

Before publishing a `.kim` namespace, check that:

- the namespace kind, identity, visibility, and version are intentional;
- imports are minimal and all concept prefixes resolve;
- output observables match the actual semantics, units, and scale of the
  produced data;
- every referenced port has a unique, usable local name and the intended optionality;
- a quality computation supplies a per-state value, and each process assignment or rate names its quality;
- resource URNs are stable and parameter maps are reproducible;
- expressions and service calls name runtime capabilities available to the
  intended deployment;
- scenario and worldview-bound content is not confused with ontology
  definition;
- model visibility matches the intended discovery scope;
- provenance, license, and authorship metadata are present for shared models;
- any k.Actors binding names an available behavior; and
- the namespace parses and is exercised through the services that will
  resolve and run it.

## 15. Current implementation status

The grammar is the authoritative statement of accepted source syntax, while the
Java syntax objects are the contract consumed by services. The current adapter:

- captures inline classifications, discretizations, one-way and two-way lookup
  tables, `according to`, and named lookup-table references in EMF-independent
  syntax objects;
- lowers those objects to portable `KimClassification` and `KimLookupTable`
  beans, validates their structure and result types, and preserves them through
  namespace and dataflow JSON transport;
- resolves local named lookup-table definitions, including forward references;
  imported definitions are not resolved yet; and
- compiles transported inline and named mappings into immutable, cached Runtime
  scalar executors using typed storage scanners; and
- derives transportable codelists from descendant `@code` annotations through the Resources
  `retrieve` endpoint, validates `according to` against a `type of X` model output in Resolver,
  and compiles the selected code authority into the same cached scalar executor at Runtime.

Semantic validation does not prove that referenced resources, adapters,
functions, or runtime services are available. The staging lookup-table fixture
is covered from parsing through JSON transport and scalar scanner execution;
broader real-file regression coverage remains desirable.

For language evolution, keep four artifacts synchronized: the Xtext grammar,
the `KimNamespace`/`KimModel`/`Contextualizable` API contracts, the syntax
adapters and validators, and this guide. Add parser-to-API fixtures for each
new clause before presenting it as generally supported.
