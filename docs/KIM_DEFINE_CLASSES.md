# k.IM `define` object classes

`define threshold as 0.5;` binds a number to a name in the current namespace. Add a class
between `define` and the name when a k.LAB component should interpret the value. For example,
`define observation region as { ... };` names an observation request that the Modeler can
submit to a digital twin.

| Class | Where to use it |
| --- | --- |
| [`observation`](#observation) | Submit a particular subject or a request for an observable to a twin. |
| [`observer`](#observer) | Submit an individual agent for use as the observer. |
| [`resource`](#resource) | Supply adapter parameters to a model in the namespace, or initialize an adapter-backed observation during project deployment. |
| [`table`](#table) | Request a report computed from observations in a focused twin. |
| `query` | Read existing observations with the observation map below. A query returns a detached view with ID `0`. The staging elevation queries change the units or restrict the area read. [Query behavior](MODELER.md#query-views-visualization-and-export) · [Staging queries][queries] |
| `grid` | Install a coordinate lattice for new areal observations in the twin. Supply a WKT point `anchor` and a positive `span`. The optional `projection` defaults to `EPSG:4326`. [Grid definition and installation](GRID_ALIGNMENT.md) |

## Declaration and naming

```text
define name as value;
define [default] class name as value;
```

Annotations precede the statement. A class can be a lower-case identifier or a dotted path.
The name is a single lower-case or uppercase identifier. Both forms accept a k.IM value or a
one-way or two-way table delimited by `===`. In a map, write `key: value`, use parentheses for
lists, and use `{{ ... }}` for a full observable expression. The language adapter produces a
`KimSymbolDefinition`, preserving the name, annotations and optional `default` flag.
`getDefineClass()` returns the class, if present, and `getValue()` returns the adapted value.
A new class acquires workflow behavior when a component recognizes its spelling and consumes
its value. [Definition grammar][grammar] · [Symbol API][symbol] · [Language adapter][adapter]

Look up a definition as `namespace.name`. For example, the Modeler can retrieve
`staging.vxii.basic.testregion`. When the builder constructs an individual subject, it derives
the identity `staging.vxii.basic:testregion` from that symbol. The adjacent `cotechino`
definition describes the same place and time under a different identity. For a map submitted
directly to the observation builder without a named definition, supply `urn` or both
`namespace` and `name`. [Staging regions][basic] · [Observation builder][builder]

In a deployable project's root namespace, `@init` schedules a declaration for initialization.
The planner runs at most one grid first and at most one observer next. It then processes
annotated observations, models, resources and tables in the specified order.
[Project initialization](DIGITAL_TWIN_DEPLOYMENT.md#initialize-the-twin) · [Initialization planner][init]

## observation

Submit an `observation` definition to request normal reuse or resolution. This staging
declaration describes one terrestrial region on a kilometre grid with daily steps in 2014.

```kim
@test
define observation testregion as {
  semantics: earth:Terrestrial earth:Region
  space: {
    shape: "EPSG:4326 POLYGON((33.796 -7.086, 35.946 -7.086, 35.946 -9.41, 33.796 -9.41, 33.796 -7.086))"
    grid: 1.km
  }
  time: { year: 2014, step: 1.day }
};
```

| Map entry | Meaning |
| --- | --- |
| `semantics` | Required. Supply a resolvable concept, a full observable such as `{{ geography:Elevation in m }}`, or its text. A quality needs a focal observation to bear it. |
| `space`, `time` | Optional extents. `space` accepts a WKT `shape`, `grid` spacing, and `projection` or `crs`. Use a numeric `year` for a single year, or `start` and `end` for numeric bounds (years or epoch milliseconds). `step` is an optional time quantity. |
| `geometry` | An alternative map containing `space` and/or `time`. If both forms are present, this map supplies the occupied geometry. |
| `contextualization` | An alternative to authored geometry. Supply `adapter` and its parameters, and let the submission context supply geometry. The builder reports an error if both are supplied. |

Additional properties such as a study label become observation metadata. An annotation on the
definition overrides an annotation of the same name inherited from a model or concept.
For example, `@bind` can select the k.Actors behavior for the observation. [Observation builder][builder] · [Annotation precedence](ANNOTATIONS.md#propagation-to-observations) · [Behavior binding](KIM.md#11-binding-behavior-with-kactors)

In staging, `testelevation` supplies WCS parameters inside `contextualization`. The STAC
examples show `persist: true` and a nested `resource` map. Either `persist: true` or a resource
map requests persistence. To request catalog publication, the Resolver also requires a twin
whose persistence survives shutdown and a nested map naming `service`, `catalog`, `namespace`
and `id`. [WCS observation][dependencies] · [STAC observations][stac] · [Resolver publication][resolver]

## observer

Use a concrete, singular agent. In an `observer`, `space` and `time` describe **what the agent
observes**. The optional `occupied` map describes **where and when the agent itself is present**.
For example, a stakeholder at one site can observe a whole region.

```kim
@init
define observer testobserver as {
  semantics: valuation:Stakeholder society:HumanIndividual
  space: { shape: "EPSG:4326 POLYGON((43.29 -13.30, 26.25 -13.30, 26.25 -0.72, 43.29 -0.72, 43.29 -13.30))" }
  time: { start: 2024, step: 1.day, realtime: true }
  occupied: {
    space: { shape: "EPSG:4326 POINT (32.6 -5.2)" }
  }
};
```

| Entry | Meaning |
| --- | --- |
| `space`, `time` | Initial perceived geometry. The same formats as [observation](#observation) apply. A nested `geometry` map takes precedence over both top-level entries. |
| `occupied` | A separate map containing `space`, `time`, or both. Omit it for universal occupancy. Missing dimensions stay unspecified. |
| `time.realtime` | Optional boolean, default `false`. Set it only on observed time. With `true`, supply a positive temporal `step` and either `year` or `start`. If you supply `start` and omit `end`, Runtime uses the current time. |

In the root namespace of a deployable project, `@init` makes the agent the twin's default
observer. If observed space is missing, choose it on the map. The choice preserves observed
time and leaves `occupied` untouched. To migrate a definition that used to place the agent
through its top-level coordinates, put those coordinates in `occupied.space` as well if the
agent occupies the same area. Ordinary `observation` definitions keep their original meaning.

The example initializes from midnight UTC on January 1, 2024 through the instant the twin
launches. The start must precede that instant. With no `end`, **the grid stays anchored to
`start`**. For a launch at 14:30 UTC, initialization covers the day up to 14:30. The first
live step covers the remaining 9½ hours and completes at midnight UTC. Subsequent daily
steps run from midnight to midnight, including after a restart. An epoch-millisecond
`start` can anchor the grid at a different hour.

To fix the initial interval in advance, use
`time: { start: 2024, end: 2025, step: 1.day, realtime: true }` or use `year: 2024` in
place of both bounds.

Once the twin is ready, Runtime catches up from the committed intervals to the actual
clock and continues as new intervals fall due.
Models keep their own accepted cadence. A monthly process can run alongside the daily grid.
An explicit model end still stops that model. For a bounded simulation, omit `realtime`
and specify a `year` or both `start` and `end`.
[Clock and restart behavior](OCCURRENCE.md#real-time-observers)

The builder tags the request with `im:observer-tag`. The Modeler submits it with
`UseAsObserver`, selecting the agent for subsequent work in that scope. Interactive selection
alone does not start a project clock. [Staging observer][basic] · [Modeler submission](MODELER.md#classified-define-statements) · [Observer geometry](OBSERVERS.md#perceived-geometry-and-notifications)

## resource

**Use a resource in a model.** In `klab.staging.vxii`, `templulc` supplies a WCS coverage
to an elevation model. Put the adapter ID and its parameters at the top level of the map.
The model supplies the observable and references the definition through a four-part URN.

```kim
define resource templulc as {
  adapter: wcs
  serviceUrl: "https://integratedmodelling.org/geoserver/ows"
  wcsIdentifier: "im-data-global-geography__elevation-global-90m"
  wcsVersion: "2.0.1"
  band: 0
};

model inline:resources:staging.vxii.test.split.predicates:templulc
  as geography:Elevation in m;
```

Use `inline:resources:<namespace>:<name>` in the defining namespace. Runtime looks up
`<namespace>.<name>`, requires an embeddable adapter, passes every other entry as an adapter
parameter and keeps the resulting resource in the execution scope. Same-namespace use is an
authoring convention. The current lookup matches the symbol's URN and map shape alone.
Direct catalog retrieval under `temporary:resources` is a separate, unfinished Resources
path. [Staging WCS model][inline-wcs] · [RuntimeService.preResolveResource][runtime] · [Inline map conversion][resource-builder] · [Resources retrieval][resources]

**Initialize a project twin.** In the project's root namespace, `@init define resource`
takes an observation map with `semantics` and a nested `contextualization`. The deployment
preview requires a nonblank string for `contextualization.adapter`. Put adapter parameters
inside that map and let deployment supply the extent. For example, a WFS layer can supply
individual regions in a collective.

```kim
@init
define resource continents as {
  semantics: {{ each earth:Region }}
  contextualization: {
    adapter: "wfs"
    serviceUrl: "https://demo.mapserver.org/cgi-bin/wfs"
    typeName: "ms:continents"
  }
};
```

Deployment supplies the identity `<namespace>:<name>` and submits the request to Runtime.
The result of this step is an observation in the twin. [Deployment implementation][deployment] · [Project initialization](DIGITAL_TWIN_DEPLOYMENT.md#initialize-the-twin)

## table

A `table` definition describes an observation report. This reduced version of the staging
`dependency_counts` table counts grid locations with a valid impedance measurement.

```kim
define table dependency_counts as {
  version: 1
  inputs: { impedance: {{ physical:Impedance }} }
  measures: { readings: { op: "count", source: "impedance" } }
  cells: ({ id: "n", value: "readings" })
};
```

Version 1 requires `inputs` mapping aliases to observable literals, named `measures`, and
an ordered, nonempty `cells` list. Each cell has an `id` and either a measure `value` or a
nested `table`. The full staging example adds numeric bands, row totals and a child table.
Resources exposes the definition as a named model. Submitting it in a twin focused on a
subject with geometry resolves its inputs. Reading the resulting observation computes the
snapshot. A Runtime-hosted k.Actors behavior can request it directly with
`ctx.table("staging.vxii.test.pythonparity.tables.dependency_counts" :within region)`.
[Staging report][report] · [Table schema](TABLES.md#definition-reference) · [Submission and read APIs](TABLES_IMPLEMENTATION.md)

The startup planner accepts `@init` on a table. On a fresh twin, the deployment loop carries
the observer forward and leaves the focal subject unset, so the table builder rejects the
request. Select the subject and request the report in that scope. [Deployment loop][deployment] · [Table submission][table-submission]

For a model action that maps input values to outputs, use an unclassified uppercase definition
such as `define RECREATION_OPPORTUNITY_TABLE as === ... ===;` and refer to it in `lookup` or
`match`. The adapter resolves these names within the same namespace, including forward
references. [Staging lookup table][lut] · [Lookup and match syntax](KIM.md#65-lookup-and-match-tables)

## Adding a class

Record the class spelling, accepted value and required fields, and the action that triggers
conversion. Describe the resulting object's identity, scope and lifetime, including `@init`
behavior if applicable. Link to the component that interprets the value and to a working example
or test.

[grammar]: https://github.com/integratedmodelling/klab-languages/blob/3fde12b258830af901b1bd5e787b3164e21dab03/org.integratedmodelling.languages.kim/src/org/integratedmodelling/languages/Kim.xtext#L181-L188
[symbol]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/lang/kim/KimSymbolDefinition.java
[adapter]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/language/LanguageAdapter.java
[builder]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/knowledge/observation/impl/ObservationBuilderImpl.java
[resolver]: ../klab.services.resolver/src/main/java/org/integratedmodelling/klab/services/resolver/ResolverService.java
[runtime]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/RuntimeService.java
[resource-builder]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/resources/impl/ResourceBuilderImpl.java
[resources]: ../klab.services.resources/src/main/java/org/integratedmodelling/klab/services/resources/ResourcesProvider.java
[deployment]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/ProjectTwinDeployments.java
[table-submission]: ../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/engine/TableObservation.java
[init]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/settings/DigitalTwinInitialization.java
[basic]: https://github.com/integratedmodelling/klab.staging.vxii/blob/85b5a0c061cc01a3ce6011d2a311b4c30c63e586/src/staging/vxii/basic.kim#L29-L92
[queries]: https://github.com/integratedmodelling/klab.staging.vxii/blob/85b5a0c061cc01a3ce6011d2a311b4c30c63e586/src/staging/vxii/test/queries.kim
[dependencies]: https://github.com/integratedmodelling/klab.staging.vxii/blob/85b5a0c061cc01a3ce6011d2a311b4c30c63e586/src/staging/vxii/dependencies.kim#L21-L30
[stac]: https://github.com/integratedmodelling/klab.staging.vxii/blob/85b5a0c061cc01a3ce6011d2a311b4c30c63e586/src/staging/vxii/test/stac/basic.kim#L18-L53
[inline-wcs]: https://github.com/integratedmodelling/klab.staging.vxii/blob/85b5a0c061cc01a3ce6011d2a311b4c30c63e586/src/staging/vxii/test/split/predicates.kim#L4-L32
[report]: https://github.com/integratedmodelling/klab.staging.vxii/blob/85b5a0c061cc01a3ce6011d2a311b4c30c63e586/src/staging/vxii/test/pythonparity/tables.kim
[lut]: https://github.com/integratedmodelling/klab.staging.vxii/blob/85b5a0c061cc01a3ce6011d2a311b4c30c63e586/src/staging/vxii/test/lut/basic.kim
