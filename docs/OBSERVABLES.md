# Observable expression language guide

An **observable expression** is k.LAB's query language for meaning. It states
what should be observed independently of any dataset, model, service, or
digital twin. The same expression is the semantic key used to annotate and
catalogue assets, declare model outputs and dependencies, select observations,
and route semantic values through behaviors.

This guide follows the active
`org.integratedmodelling.languages.Observable` Xtext grammar. Its parsed
service contracts are `KimObservable` and `KimConcept` in `klab-api`. The
grammar is shared by all three user-facing languages:

| Host language | Use of observable syntax |
|---|---|
| [Worldview ontology language](ONTOLOGY_LANGUAGE.md) (`.kwv`) | Directly in concept definitions and relationships; as `{{ ... }}` literals where a value is expected |
| [k.IM](KIM.md) (`.kim`) | Directly for model outputs and dependencies; as `{{ ... }}` literals in parameters and other value positions |
| [k.Actors](AGENTS.md) (`.kactor`) | Only as `{{ ... }}` semantic literals in values and semantic match patterns |

Observable syntax is not a fourth workflow language. It is the common semantic
sublanguage through which the other three refer to the same meaning.

For semantic resolution, assisted composition and source-bound validation diagnostics, see
the [reasoner documentation](REASONING.md).

For inspection of syntactic and semantic forms, use `reason info <URN>` or
`reason info --syntax <URN>`. See [semantic documentation](SEMANTIC_DOCUMENTATION.md) for
the Markdown endpoint, report contents and asserted/inherited restriction provenance.

## 1. Observable, observation, and model

- An **observable** is a logical specification of something that could be
  observed.
- An **observation** is its contextualized realization in a digital twin.
- A **model** provides a method for a contextualization, including operations on existing observations.

```observable
probability of hydrology:FloodEvent during calendar:Year;
```

This expression does not identify a raster or endpoint. It asks for a meaning.
In a context scope, the Reasoner interprets it, the Resolver finds compatible
strategies, Resources supplies applicable assets, and Runtime produces, retrieves or updates observations. Different contexts may lead to different dataflows
without changing the query.

Observable expressions are consequently the primary semantic catalogue key. A
resource still has a physical URN, but its k.IM models state which observables
it can contribute to. Discovery by meaning can then find resources the
requester did not know by name.

### 1.1 Observing means contextualizing

**Contextualization** is k.LAB's observation process: realizing an observable's
meaning for an observer in a particular spatial, temporal, and semantic context.
It can identify entities, establish connections, assign values, explain a
predicate, or simulate change. It need not be a direct instrumental measurement.
Data retrieval and computation are possible means of observation; the observable
specifies what their result must mean.

The context supplies the frame in which the request makes sense: which entities
are present, which bearer a quality describes, which endpoints a relationship
connects, and which scale and time apply. A model supplies a method; the
observable determines the **kind of observation activity** that method must
fulfil. In ODO-IM this activity is a Description. Different methods can fulfil
the same activity, and one request can require several dependent activities.

### 1.2 From observable meaning to contextualization type

The following table follows the definitions in
[`Contextualization.java`](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/knowledge/Contextualization.java).
Examples are illustrative expressions or descriptions, assuming compatible
worldview declarations; they are not a tested model catalogue.

| Observable or request | Contextualization | What the activity does | Example |
|---|---|---|---|
| Collective countable substantials, including subjects, agents, and events | `INSTANTIATION` | Creates zero or more instances and triggers acknowledgement of each. | `each earth:Terrestrial earth:Region`; identifying individual flood episodes in a time interval. |
| An individual substantial, including an individual relationship | `ACKNOWLEDGEMENT` | Explains the individual so that its observation fulfils its stated semantics. | Contextualizing one identified region or flood episode. |
| Collective relationships or bonds | `CONNECTION` | Observes the connected substantials and creates connections; each connection requires acknowledgement. | Establishing road connections between cities. |
| A configuration whose emergence has been detected | `DETECTION` | Contextualizes the configuration submitted to the digital twin by the semantic engine. | `infrastructure:RoadNetwork`. |
| A process | `SIMULATION` | Resolves the process, merges its schedule with the digital twin's, and contextualizes it as relevant time transitions occur. | Simulating evapotranspiration through time. |
| A measurable physical quality | `MEASURE` | Assigns a physical quantity with a unit providing its scale. | `climate:AirTemperature in degC`. |
| A numeric quality that is not a measurement or value | `QUANTIFICATION` | Assigns a number without a Unit; a range or proxy scale may apply. | `count of biology:Tree`; `probability of hydrology:FloodEvent`. |
| A monetary or non-monetary value quality | `VALUATION` | Assigns value, absolute or relative to another concept, with a Currency: a monetary unit or bounded rank. | `economy:PropertyValue in EUR@2025/m/m`; a non-monetary preference valuation. |
| A categorical quality, including a `type of` reification | `CATEGORIZATION` | Assigns a concept consistent with the declared value space. | `type of biology:Tree`. |
| A boolean presence quality | `VERIFICATION` | Establishes presence or absence of a substantial. | `presence of biology:Tree`. |
| A predicate with distributed substantial inherence: `P of each S` | `CLASSIFICATION` | Obtains S members and attributes P itself if concrete, or a concrete specialization; then characterizes each new attribution. | `Species of each Tree` identifies species; concrete `Deciduous of each Tree` can attribute Deciduous. |
| A predicate with individual substantial inherence: `P of S` | `CHARACTERIZATION` | Explains the predicate within S, using an exact or subsuming predicate model. P may be abstract or concrete. | `Deciduous of Tree`: explain that trait for the tree; a broader vegetation-trait model may supply the explanation. |
| A concrete predicate attributed to a quality | `TRANSFORMATION` | Transforms the quality so that it expresses the trait or role. | A normalization trait applied to a numeric quality, where the worldview defines that trait and its transformation. |
| A non-functional, abstract, or inconsistent request that cannot produce an observation | `VOID` | Produces nothing. | A bare predicate without an inherent observable. |

The predicate examples use schematic names to make the semantic distinctions
visible. `Predicate of Bearer` requests an activity about that predicate;
`Predicate Bearer` qualifies the bearer being requested. They are not
interchangeable. Likewise, a `type of` quality has a concept as its **value**;
classification instead adds a concrete predicate to the substantial's
**semantics**.

### 1.3 Creation, explanation, and time

`INSTANTIATION`, `CONNECTION`, and `CLASSIFICATION` are collective activities in
the enum's sense: they create zero or more target observations or predicate
attributions. Completion includes resolving their results. The contract requires
`INSTANTIATION` and `CONNECTION` to trigger `ACKNOWLEDGEMENT`, and
`CLASSIFICATION` to trigger `CHARACTERIZATION`; these follow-ups belong to the
implementation, not to user-authored observation strategies. The other types
are resolution activities: they explain an observation or characteristic.
Neither acknowledgement nor classification is defined by producing a numeric
data array.

For classification, `PREDICATE of each SUBSTANTIAL` first resolves the
collective substantials. Without `each`, the request is CHARACTERIZATION within
the inherent substantial, independently of predicate abstraction. Attributed predicates do not move them to
different cohorts, although an individual identity can support new cohorts
collecting its bearers. Connection follows the same distinction for its
endpoints: resolve a requested collective or use existing contextual instances.

A bounded event and a process are different requests. Identifying flood episodes
instantiates countable events; simulating water movement contextualizes a
process. The process contract says it is resolved but not initialized before
computation starts; its execution follows the merged digital-twin schedule.
Requesting the probability or presence of a flood changes the semantic head to
a quality, hence `QUANTIFICATION` or `VERIFICATION`. Presence of a process is
accepted as shorthand for presence of any event subsuming that process.

Event instantiation runs on its temporal schedule, never at INIT. Each produced individual is
resolved before the producing transaction commits, with one atomic period of positive duration.
Its start cannot be in the past relative to instantiation; its end may extend beyond that schedule.
The individual contextualizer runs once at START and once at END. Clients expose the event at
START and retain its full duration and semantic type for timeline history. Single-cell spatial
support is valid. See [OCCURRENCE.md](OCCURRENCE.md#individual-event-production-and-boundaries).

A quality can inhere to a process as well as to an event: for example, an erosion intensity may
describe the erosion process itself, while elevation describes its region. For quality dependencies
of an occurrence model, compatible inherency to the occurrence selects that occurrence as bearer.
Otherwise the quality must inhere to the context and be affected or created by the occurrence.
An assignment alone does not authorize a context effect. Missing inherency is not silently filled
with the surrounding context. Processes remain non-countable; `each` is not enabled for them.

A process model affecting or creating a declared quality X can also be discovered for `change in X`.
This is a simulation request, not a numeric difference or a request to initialize X. Selecting a
joint process for several changing qualities requires the separate collinearity policy tracked in
[OCCURRENCE.md](OCCURRENCE.md).

A configuration is also distinct from its constituents. A configuration built
from detected qualities is local to the observation holding those qualities.
One built from relationships is global to the digital twin and can change as
new observations are made under the same observer.

**Dispatch rule:** a predicate without a bearer gives `VOID`; a quality bearer gives
`TRANSFORMATION`. For a substantial bearer, `of each` selects `CLASSIFICATION` and `of` selects
`CHARACTERIZATION`. Abstractness does not select the activity. It constrains attribution: only a
concrete, satisfiable predicate can be added to a substantial's semantics. Classification preserves
identity and cohort membership, then Runtime schedules characterization inside each newly
classified member. A member already bearing a valid matching predicate needs no new classification.

The member-resolving classifier strategy is Tier 0. Classification and individual characterization
execute through semantic-update Dataflow nodes. An enum value alone does not establish support for
other workflows such as arbitrary root directive submission.

### 1.4 Existence, attribution and explanation

A substantial can exist without an explanatory model. Instantiation resolves each new member,
but an error-free absence of an explanation is successful acknowledgement, represented by a
non-empty, computation-free Dataflow with outcome `NO_MODEL`. It is not failed observation.
Likewise, classification remains valid when discovery finds no model explaining the newly
attributed concrete predicate. Errors in resolution or in an explanation that actually runs
remain failures.

For example, abstract `earth:PhysicalEnvironment of each earth:Region` first obtains Region
members and determines a concrete environment predicate for each. A result such as
`earth:Freshwater` enriches the same Region's semantics; it preserves identity, geometry and cohort
membership. Runtime then requests `earth:Freshwater of earth:Region` within that member. A
`type of` quality instead stores a concept as a value: it does not make this semantic attribution.

A classifier result must be a consistent concrete predicate equal to or specializing the requested
predicate. A concrete predicate with no children is a valid result for itself. An abstract predicate
may be requested, but neither it nor any abstract descendant can be attributed; unsatisfiable
concepts are always invalid.
The classifier receives the full observable and chooses the predicate projection needed to query
its closure. A null result may leave a member unchanged only for an optional original model
dependency with a resolved classifier; inconsistency never means optional absence.

Attributions and their explanations share the enclosing transaction. Semantics and typed
provenance become durable together; a later failure cannot leave only part of the classification
batch applied. See [resolution workflows](RESOLUTION.md#semantic-update-contextualizations) and
[semantic attribution transactions](KNOWLEDGE_GRAPH.md#semantic-attribution-transactions).

### 1.5 Choosing a characterization model

A model of `P of S` can characterize that predicate or a more specific predicate on a compatible
bearer. This applies whether P is abstract or concrete. Model discovery includes subsuming
predicate heads; semantic distance favors the exact match, then progressively broader applicable explanations.
This is a general model-ranking criterion: inherency and other clauses also contribute for
non-predicate observables. The configured criterion order applies; by default lexical scope precedes
semantic distance. The examples below assume equal higher-priority ranking criteria. Inherency, scope and other
semantic restrictions must still match. Non-predicate observables retain the exact-head rule:
a model of a different quality subclass does not become an interchangeable measurement.

Suppose `P2 is P1` and `P3 is P1`, with models for `P1 of S` and `P2 of S`:

| Member attribution | Characterization request | Preferred model |
|---|---|---|
| `P1 S` (if P1 is concrete) | `P1 of S` | `P1 of S` |
| `P2 S` | `P2 of S` | `P2 of S` (exact match) |
| `P3 S` | `P3 of S` | `P1 of S` (subsuming match) |

If P1 is abstract, `P1 S` cannot be created by classification, but the `P1 of S` model remains a
valid general explanation for concrete P2 and P3. Models of narrower or unrelated predicates do
not explain a broader requested predicate. `P of each S` classifier models and `P of S`
characterizer models are different operations and are not interchangeable.

### 1.6 Connecting substantials

CONNECTION is complete and accepted. See the [implementation reference](CONNECTION.md)
for endpoint binding, lifecycle, persistence, and testing contracts.

The Tier-0 `relationships.direct` strategy handles `CONNECTION`: it resolves the
collective source and target types, then uses `observe` with named `source` and
`target` inputs to discover a connector model. Endpoint coverage alone is not a
connection result. The model chooses which pairs to connect and may emit zero
instances; Runtime does not construct a Cartesian product.

When source and target semantics are identical, they share one collective resolution
and instantiation while retaining both named input bindings.

Implementations emit individual observations through
`Data.Builder.relationship(name, observable, geometry, identity, source, target)`.
Direct observation construction also supports `Observation.Builder.between(...)`.
Both participants must be distinct individual substantials in the current context.
The relationship has its own identity, geometry, provenance and cohort membership.
A free request uses the current observer's perceived geometry.

Runtime acknowledges every new result individually in a scope focused on the
producing collective for registration and contextualized through
`ContextScope.between(source, target)` for resolution and execution. It preserves
the producing model's lexical constraints. A missing explanatory model is valid
acknowledgement; an execution failure fails the enclosing transaction.

Directed relationships persist separate source and target edges. Bonds, represented
semantically as `RELATIONSHIP + BIDIRECTIONAL`, persist two unordered participant
edges. See [relationship observations in the knowledge graph](KNOWLEDGE_GRAPH.md#relationship-observations).
The `klab.component.generators` function `klab.generators.random.relationships`
provides percentage-based endpoint sampling and seeded random geometry for tests.

## 2. Concepts and predicates

A worldview concept is written as `namespace.path:ConceptName`:

References in Worldview declarations must also use this qualified form, even
when the referenced concept belongs to the same ontology namespace.

```observable
earth:Region;
hydrology.physical:WaterFlow;
```

The namespace is a lower-case dotted path and the concept name begins with an
upper-case letter. A concept may be a complete query or be composed with other
concepts and semantic operators. Every expression has one main observable;
other concepts constrain or qualify it.

k.LAB describes observable concepts by dependence and perspective:

| Dependence | Structural perspective | Functional perspective |
|---|---|---|
| Independent | subject or other substantial entity | event |
| Dependent | quality | process |
| Relational | structural relationship or bond | functional relationship |

Configurations describe recognized, observer-dependent patterns emerging from
other observations. Worldviews also define agents, extents, identities, realms,
roles, attributes, domains, quantities, and classes. See the
[worldview guide](ONTOLOGY_LANGUAGE.md) and [ODO-IM](ODO_IM.md).

Predicates refine an observable but do not normally stand alone as an
observation request:

```observable
biology:Eucalyptus biology:Tree;
(ecology:AboveGround ecology:Biomass) of biology:Tree;
```

The active worldview determines whether such sequences are logically
admissible. Parsing alone cannot establish that.

### 2.1 Realms constrain the bearer by containment

A `realm` requires the bearer to be **within that realm**, spatially or conceptually.
It is not a mere attribute-like qualification. For a dependent observable, the
commitment concerns its effective bearer; a substantial bears its own qualification.
An `attribute` describes a characteristic, while a realm locates the bearer within
a spatial or conceptual scope.

For example, a Crust realm on a Region commits that Region to being within the
Crust. Computing Elevation from crustal measurements, referring to the Crust, or
using a dataset whose provenance concerns the Crust does not establish that the
Elevation bearer is within it. Such a source or computational relationship must
be represented independently of the bearer's realm.

This is the normative authoring contract. Current realm representation supports
semantic predicate qualification, applicability and hierarchy/compatibility checks;
it does not by itself prove spatial or conceptual containment for every runtime
bearer. Do not claim complete containment enforcement from an accepted expression.
See [realm declarations](ONTOLOGY_LANGUAGE.md#531-realm-containment-contract).

## 3. Observable statements

The base grammar can parse a stand-alone sequence of semicolon-terminated
statements. Observable expressions are not normally published as a separate
k.LAB asset type; deployed declarations are embedded in `.kwv`, `.kim`, or
`.kactor` host documents.

```ebnf
concept-expression
  [observed as concept-expression]
  [in unit | in currency | range-min to range-max]
  [named local-name]
  [optional | required]
  [inline-metadata ...]
;
```

These clauses are unordered in the grammar. The order above is recommended.
`example:FieldObserver` below denotes a schematic Agent class, not a supplied worldview term:

```observable
climate:AirTemperature
  observed as example:FieldObserver
  in degC
  named air_temperature
  required
  :source-kind "station"
;
```

### 3.1 Units, currencies, and ranges

```observable
geography:Elevation in m;
climate:PrecipitationVolume in mm;
economy:Revenue in EUR@2025;
economy:PropertyValue in EUR@2025/m/m;
ecology:HabitatSuitability 0 to 1;
```

A currency requires a reference year. Units may contain multiplication,
division, `^` connectors, and parenthesized parts, such as `kg/(m*m*m)` and
`(J/s)/(m*m)`. In the current grammar, the operand after `^` is a unit element,
not a numeric exponent, so use explicit products rather than forms such as
`m^2`. A numeric range is an alternative to a unit or currency.

Mediators constrain representation; they do not replace meaning. Compatible
unit conversion must remain visible in dataflow provenance.

### 3.2 Observation semantics

`observed as` names the semantic Agent class of the observer, rather than a measurement
method or environmental condition. The example observer classes below are schematic Agent
classes, not declarations supplied by the production worldview:

```observable
ecology:LandCoverClass
  observed as example:ConservationObserver;
```

This is distinct from inherency expressed with `of`. The semantic class is also distinct
from the selected runtime observer observation/URN. Its validity depends on the worldview;
the end-to-end implementation gaps described above still apply.

### 3.3 Names and optionality

`named` gives a host construct a lower-case local identifier. `optional` and
`required` are most useful on k.IM dependencies:

```kim
model hydrology:WaterBalance
  observing
    climate:PrecipitationVolume in mm named precipitation required,
    hydrology:EvapotranspirationVolume in mm named evapotranspiration optional
  set to [precipitation - evapotranspiration]
;
```

Without an alias, a simple observable contributes its local semantic code
name. For example, `climate:PrecipitationVolume in mm` binds
`precipitation_volume`. The namespace and the unit are absent from this name.
Use `named` to distinguish two ports with the same code name or to give a
compound observable a convenient identifier. In the example, `set to`
writes the first output, `water_balance`, at every state of its geometry.
Both inputs must have values for the subtraction to yield a measured balance.
[Model action targets](KIM.md#61-set-and-expression-actions)

### 3.4 Inline metadata

```observable
climate:AirTemperature :preferred true :source-kind "station";
hydrology:DischargeRate !deprecated;
```

Keys beginning with `:` may carry a value. Keys beginning with `!` are negative
flags. Metadata is extensible; do not use it to hide distinctions that belong
in the semantics.

## 4. Concept-expression base forms

### 4.1 Plain sequences and grouping

```observable
geography:Elevation;
biology:Eucalyptus biology:Tree;
(ecology:AboveGround ecology:Biomass) of biology:Tree;
```

Parentheses group an expression so a later modifier applies to the whole. Use
them whenever scope would otherwise be unclear.

### 4.2 Distribution

```observable
each biology:Tree;
count of biology:Tree;
```

`each` requests individual or distributed observations. The second expression
requests one derived count. Validity depends on concept type and context.

### 4.3 Unary operators

A unary operator applies to the complete terminal concept sequence immediately
after it. Predicates in that sequence qualify its operand before the operator
is applied. Predicates before the operator qualify the resulting observable:

| Expression | Grouping and meaning |
|---|---|
| `presence of ecology:Managed biology:Tree` | `presence of (ecology:Managed biology:Tree)`: presence of managed trees |
| `ecology:Managed presence of biology:Tree` | `ecology:Managed (presence of biology:Tree)`: the attribute qualifies the presence quality |

The second form requires an attribute compatible with the resulting quality;
syntactic grouping does not make an incompatible attribute valid. Parentheses
explicitly delimit an operand. Binary modifiers retain their existing grammar
scope: a modifier following an unparenthesized unary expression qualifies that
expression; put it inside the operand's parentheses to qualify the operand.
These rules do not change the associativity of other observable constructs.

| Syntax | Typical intent |
|---|---|
| `presence of X` | whether or where X is present |
| `magnitude of X` | magnitude associated with X |
| `distance to X` or `distance from X` | distance relative to X |
| `probability of X` | probability of X |
| `change in X` | change in X |
| `change rate of X` | rate of change |
| `uncertainty of X` | uncertainty associated with X |
| `level of X` | level representation |
| `type of X` | classification of X |
| `occurrence of X` | occurrence of an event or process |
| `count of X` | count of instances |

```observable
presence of biology:Tree;
distance to infrastructure:Road;
probability of hydrology:FloodEvent;
change rate of climate:AirTemperature;
uncertainty of ecology:HabitatSuitability;
```

Operators are semantic, not merely syntactic functions. Their valid operands
and inference behavior come from the worldview and Reasoner.

### 4.4 Explicit change

```observable
changed climate:AirTemperature;
changed ecology:LandCover
  from ecology:Forest
  to ecology:UrbanArea;
```

`changed X` produces an **event**: an occurrence in which a quality changes.
For a numerical quality, X names that quality directly. For a categorical quality,
X can name its **classified predicate**, with `type of X` implicit. In this
hypothetical example, `ecology:LandCover` is a predicate and `ecology:Forest` and
`ecology:UrbanArea` are its specializations. Authors do not need to write
`changed (type of ecology:LandCover)`; that explicit form denotes the same event.
In contrast, `change in X` produces a process; `change rate of X` produces a
numerical quality.

The optional `from A to B` specialization applies only to categorical qualities.
Both endpoints must be supplied, and both must specialize the classified predicate.
Endpoints are categorical concepts, not numeric thresholds or literal values.
The implicit `type of` quality is the target to be observed during indirect
resolution. The strategies that perform that resolution remain to be defined;
constructing these semantic concepts does not execute observation strategies.

`changed X from A to B` is a subclass of `changed X`. Requesting a specialized
transition also creates its generic parent if needed, in the same synchronized
construction. Repeated requests reuse the same concepts; reversing the endpoints
defines a different transition. The generic event describes the target quality
and inherits its bearer context. Specialized events inherit these restrictions
and add distinct OWL `odo:changedFrom` and `odo:changedTo` restrictions. These
expressions define event types; they do not assert that an event has occurred.

### 4.5 Proportion, percentage, and ratio

```observable
proportion ecology:Forest in earth:Region;
percentage ecology:Wetland in earth:Watershed;
ratio of hydrology:WaterVolume to hydrology:CatchmentArea;
```

The hydrology identifiers above are hypothetical quantity names; they are not
asserted to be declarations in the active worldview.

The `in` operand of proportion or percentage states the whole. Do not insert
`of` after those keywords; it is not in the current grammar. The **ratio
expression operator** accepts `ratio of numerator to denominator`; omitting
`to denominator` denotes a self-ratio of the numerator's property.
The quantities must have an appropriate comparison meaning.

A **named ratio declaration** is a different operation. A worldview can name a
ratio without spelling out its components in the declaration:

```kwv
quality LeafAreaIndex
  "One-sided leaf area per unit ground area."
  is imod:Ratio;
```

This specializes the named worldview concept `imod:Ratio`; it does not invoke
an incomplete `ratio of` expression. A core alias targeting canonical `odo:Ratio`
and its named `quality` specializations consistently retain the specific
`RATIO` kind in descriptors, adapted declarations, and runtime concepts, even
when the alias uses the broad declaration keyword `quantity`. Canonical core
identity determines that kind, not the alias's local name. The component meaning is supplied by the
concept's definition and observation convention. Here area is compared with
area, which justifies a dimensionless value. The declaration's omission of
components does **not** itself establish dimensionlessness, infer dimensions,
or supply a computation. Ratios need not be unitless: mass divided by volume,
for example, has different dimensions from area divided by area.

When the components are part of the formal meaning, express them explicitly.
The generic declaration keyword `quality` preserves the specific quality type
of its parent expression:

```kwv
ontology ratios in domain root version 1.0.0;

volume VoidVolume;
volume BulkVolume;
quality PoreFraction is ratio of ratios:VoidVolume to ratios:BulkVolume;
quality Porosity is ratios:PoreFraction;
```

Both named qualities retain `RATIO`; `quality` does not widen them to a generic
quality. Explicit component types and compatible unit metadata permit
inference of quotient dimensions. Volume divided by volume justifies the
unitless pore fraction in this example. Parser acceptance alone does not prove
unit inference, numerical division, or a particular value range at runtime.

The same inheritance rule applies to other specific quality kinds, such as
`quality LocalHeight is geography:Elevation` when the parent is a length.
It is distinct from the generic-quality root fallback:

```kwv
ontology generic in domain root version 1.0.0;

abstract quality Quality is core odo:Quality;
quality UnspecifiedQuality;
```

The `quality` keyword already gives UnspecifiedQuality the type bound by
`generic:Quality`. LeafAreaIndex needs its named Ratio parent because that
parent supplies a more specific measurable kind. The `abstract` flag belongs
to the declaration that carries it.
Effective resolution eligibility can also depend on unresolved identity
requirements, including inherited requirements; see
[Identity requirements](IDENTITY_REQUIREMENTS.md). See section 15 for the
unsupported bare `ratio` declaration keyword.

### 4.6 Value

```observable
value of ecology:Pollination;
monetary value of ecology:Pollination;
monetary value of ecology:Pollination over agriculture:Crop;
```

`over` here states the comparison or beneficiary operand. It differs from the
numeric `over number` value operator.

## 5. Semantic modifiers

Expressions may chain binary modifiers:

| Operator | Relationship expressed |
|---|---|
| `of [each] X` | quality/process inherency; predicate applicability; configuration emergence |
| `and X` / `or X` | intersection or union |
| `causing [each] X` / `caused by [each] X` | causal direction |
| `for [each] X` | goal or beneficiary |
| `adjacent to [each] X` | adjacency |
| `contained in [each] X` / `containing [each] X` | existing observable-expression modifiers; distinct from worldview declaration clauses below |
| `with [each] X` | compresence |
| `during [each] X` | temporal co-occurrence |

```observable
ecology:Biomass of each biology:Tree;
hydrology:WaterFlow caused by climate:Precipitation;
ecology:HabitatSuitability for biology:Species;
infrastructure:Road adjacent to hydrology:River;
biology:Tree contained in earth:Forest;
hydrology:FloodEvent during time:AnnualPeriod;
```

The grammar also admits another concept expression as a modifier, enabling
predicate sequences and higher-order composition. Prefer explicit parentheses
in complex expressions.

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

### 5.1 Relationship endpoints

```observable
infrastructure:TransportLink
  linking geography:Origin
  to geography:Destination;
```

The head must have relationship semantics in the active worldview.

## 6. Value operators

Value operators constrain or transform values. They are part of the concept
expression and precede statement clauses such as `in unit` and `named`.

**Scalar operations, aligned conditions and filtered presence can run.** Arithmetic by numbers,
numeric comparisons, semantic category tests and quality existence checks produce
a separate quality. A comparison keeps passing values with their units and marks
other cells missing. `where` and `when` use a Boolean field or a tested observable
on the same support. Known exclusions are recorded separately from unknown values.
The composer preserves nested conditions, quantities and owner paths. Numeric
reductions may use a class or member grouping key. A group without a reduction
and standalone member selection remain available for preview and return
`VALUE_OPERATOR_UNSUPPORTED` on submission.
See the [implementation status and staged plan](VALUE_OPERATORS.md#implementation-status).

### 6.1 Comparisons

```observable
geography:Elevation > 500.m;
climate:AirTemperature >= 0.degC;
ecology:HabitatSuitability <= 0.8;
hydrology:DischargeRate == 12.m*m*m/s;
```

Ordering comparisons take a number or quantity. Both `==` and `!=` take a
number, quantity or observable expression. Both `.` and `/` join a number
to a unit or currency. Canonical source emits `.`.

### 6.2 Semantic and contextual filters

```observable
ecology:LandCoverClass is any ecology:Forest;
presence of biology:Tree when climate:PrecipitationVolume > 0.mm;
biology:Tree whose ecology:Biomass > 100.kg;
biology:Tree without ecology:Disease;
```

Use `is` with a terminal concept sequence. Use `where`, `when`, `whose` and
`without` with an observable expression. A numeric quality used as a condition
for `where`, `when` or `whose` needs a test. Group by a class or countable
using `by` or `down to`. A condition can consume a following operator.
Parenthesize the owner before applying a sibling operation.

```observable
(hydrology:WaterVolume by geography:Region) averaged;
presence of (infrastructure:Building whose economics:MarketValue > 2000000.EUR@2015)
    where probability of earth:Flood > 0.7;
```

Here `whose` selects buildings and `where` restricts the resulting presence.
The monetary threshold belongs to market value. The probability threshold
belongs to the probability of flooding. The runtime can select actual buildings
by one scalar comparison, then compute presence wherever their footprints
overlap a grid cell with positive area. A price of exactly two million 2015
euros fails the strict test. A missing price remains unknown. The negative
operator `without` selects only known nonmatches. See the
[member selection contract](VALUE_OPERATORS.md#member-selection-and-spatial-presence).

With a spatial presence field already available, the outer condition alone can execute.

```observable
presence of infrastructure:Building where probability of earth:Flood > 0.7;
```

At 0.70 the cell is excluded. At 0.71 it retains the input presence, including
a known false value. A missing probability leaves the result unknown.

### 6.3 Aggregation and existence

```observable
hydrology:WaterVolume total;
presence of biology:Tree exists;
climate:AirTemperature averaged;
hydrology:RunoffVolume summed;
(probability of earth:Flood by infrastructure:Building) averaged;
```

Use `total` or `summed` for additive amounts and `averaged` for a weighted
mean. A class groups cells by their semantic values. A countable groups
cells by member footprint. Use `down to` for the first level below the
declared hierarchy root. Close the group before adding the reduction. Each
group's result is projected onto its contributing cells. A condition before
the reduction changes its inputs. A condition after it filters the result.
See [grouping and aggregation](VALUE_OPERATORS.md#grouping-and-aggregation).

### 6.4 Arithmetic transforms

```observable
statistics:Index plus 1;
statistics:Score minus 10;
statistics:Score times 100;
economy:Amount over 1000;
```

Use these only when rescaling is part of the requested observable. Model
implementation math normally belongs in k.IM contextualization.

Transformations and repeated comparisons retain their source order. Division
by zero is invalid. Use one reduction and at most one `exists` per owner.

## 7. References, authorities, and selectors

A reference is a worldview concept, an authority identity, or a pattern
variable:

```observable
hydrology:River;
IUPAC:water;
GBIF:2435099;
presence of $target;
```

Authority prefixes are upper case and require an available authority component.
Parsing does not prove that the authority can resolve the identifier.

`not` may prefix a deniable attribute:

```observable
not ecology:Managed ecology:Forest;
```

The worldview must declare that attribute deniable.

The selectors `any`, `all`, and `no` alter matching:

- `any X` selects X or its children;
- `all X` enables generalized, primarily model-side matching; and
- `no X` selects compatible siblings without X or its descendants.

They are query selectors, not new concepts. Pattern variables require
substitution before an expression becomes concrete; `KimObservable` exposes
the pattern and variable collection.

The syntax and runtime semantic types retain `any`, `all`, and `no` as
`SemanticType.ANY`, `SemanticType.ALL`, and `SemanticType.NONE`, respectively.
Preserving these flags does not by itself implement every matching operation.

### 7.1 Declared status

Declared `abstract`, `subjective`, and `sealed` status is retained in the
corresponding semantic type flags and in concept references. Abstract status
is local to a declaration: a child of an abstract concept is concrete unless
that child explicitly declares `abstract`. Creating a restricted subclass does
not inherit the parent's `ABSTRACT` flag. Copies and observable promotion
preserve the status already established for the concept.

Every concept in the core ontology is automatically abstract. This is an
intentional convention; it does not make all descendants abstract. Core aliases
resolve the canonical core concept.

#### Identity requirements on dependents

For a quality or process, `requires identity R` constrains its effective bearer.
It does not add R to the quality or process itself. The bearer must supply
declared or inherited identity evidence that entails R; absence of a contradiction
is insufficient. An explicit `of` bearer must also respect every inherited bearer
bound. The dependent's native identity traits remain attached to that dependent.

An abstract required identity root denotes a category. Its abstractness alone
does not make the dependent abstract. For example:

```kwv
abstract length Height
    requires identity (imod:Areal or imod:Volumetric);
```

For a non-abstract specialization of Height whose bearer has Areal identity, the
inherited requirement is satisfied. Height itself remains explicitly abstract.
Adding Areal to the quality instead of its bearer does not satisfy this rule.
The categorical proof does not manufacture a concrete identifying value, and
authority identities still require captured admission.

Boolean requirements retain their scope. Alternatives within one clause are OR;
independently inherited clauses are AND. An identity known only as `(Areal or
Lineal)` does not entail `(Areal or Volumetric)`, despite their overlap. One
intersection filler requires a single identity witness satisfying the complete
intersection, rather than separate witnesses for its operands.

At strawman `35a0df73`, Region declares Areal and specializes Location. Location
alone supplies no spatial identity evidence. Elevation also describes Terrain,
whose qualified Region bearer contributes a stronger effective inherited bound.
That complete bearer closure, rather than the directly authored Location alone,
must be checked against Height's requirement. See
[Identity requirements](IDENTITY_REQUIREMENTS.md) for the evidence contract,
unresolved cases, and regression coverage.

A Location applicability bound admits its proved specializations, including
Region and the members of `each Region`. A proved disjoint bearer is incompatible;
a bearer with no subtype proof is unresolved, not proved incompatible. For a
predicate characterization, the subject being characterized is distinct from
the bearer of a quality that the predicate describes or classifies. In particular,
PhysicalEnvironment's description of EarthCover must not require Region to be a
Configuration when PhysicalEnvironment applies to Location.

### 7.2 Status of composed expressions

The following first-pass rules apply independently to both `ABSTRACT` and
`SUBJECTIVE`. An expression retains its head's status unless a unary operator
transforms that head. A direct attribute carrying either flag gives that flag
to the expression. Clause fillers, including the filler of `of`, do not
contribute either flag to their bearer. Neither the primary operand nor a
comparison operand of a unary operator contributes status to its result.

For a concrete, non-subjective `X` and an abstract, subjective attribute `A`:

| Expression | Abstract | Subjective |
|---|---|---|
| `A X` | yes | yes |
| `X of A` | no | no |
| `presence of (A X)` | no | no |
| `A presence of X` | yes | yes |

The examples describe scope; the worldview must still allow the attribute and
clause types. These are expression rules, not subclass declaration inheritance.
They do not add propagation from identities, realms, roles, or logical operands;
policies for those combinations remain separate. Runtime evaluation uses resolved
atomic declaration status and projects the result onto returned concepts and
observables without changing canonical declarations.

The shared observable grammar supplies selectors, logical observables and semantic literals.
The [observation pattern language](OBSERVATION.md#names-setup-and-matching) adds structural
patterns, captures and strategy-local construction in delimited `pattern { … }` forms.
Ordinary observables remain valid strategy matches. Pattern-level
boolean tests must be distinguished from `and`/`or` in the observable itself.

### 7.3 Directed refinement of positive attribute expressions

An otherwise unchanged positive attribute-qualified expression specializes the original when
its direct attributes are replaced by authoritatively proved subtypes. For example, if `Concrete`
specializes `Category`, `Concrete Region` specializes `Category Region`. This relationship holds
when the expressions are built independently and in either construction order. It is a directed
construction rule, not a sufficient OWL definition or a general equivalence rule.

The initial implementation compares named, untransformed expression heads, with the same number
of direct named attribute occurrences and a one-to-one subtype proof for every replacement. All
remaining semantic structure must be identical. An unchanged native clause may remain; changing
or removing that clause does not acquire a subtype link. Each nested bearer is constructed and
checked independently: this rule does not lift a change inside a clause into a new rule about the
whole outer expression. Adding/removing attributes, identities, realms or roles is outside this
replacement rule. Negation, semantic transformations, value operators, logical operands, query
selectors, patterns and relationship positions are excluded from this initial capability.

Authority-governed subtype checks use the authoritative directional contract; generic OWL ancestry
cannot override denial or UNKNOWN. The completed expressions must be satisfiable. The Reasoner
records a provenance-annotated subclass axiom in its private derived ontology, preserving source
ontology declarations and native inherency. It retracts helper-owned links when authority/source
knowledge changes; retained authority profiles are re-proved on a subsequent declaration or explicit
refresh. It does not schedule retries or promise immediate recovery for a direct query on old objects.
Exported derived links describe their captured semantic generation, not a portable authority approval
for a different environment. There is no persistent reuse/invalidation policy added here.

This rule does not change declared or expression abstractness, identity requirements, subjectivity,
units, contextual legality, coverage or computational compatibility. Existing native and executable
eligibility checks still run. It performs no discovery or classification. In particular it does not
make a physical quantity a monetary value or supply an aggregation operation.

## 8. Observer perspective contract

### 8.1 Perspective semantics

**Agreed semantics; implementation incomplete.** The observable syntax `observed as
<observer Agent class>` expresses an observer perspective. Explicit `observed as X` and
`observed as Y` remain semantically distinct during resolution; normal semantic-clause
specialization applies when testing compatibility. Distinct expressions are not thereby
incompatible: use the established compatibility rules, not string equality or a new subtype rule.

An absent observer clause denotes the **absolute/null perspective**. In a session its interpretation
is equated with the context's default observer, normally associated with the worldview and the user's
groups/federations. The default may be null. This contextual interpretation must not globally rewrite
a stored absolute observable into a user-specific class. Preserve whether the query explicitly named
an observer independently of the effective observer supplied by its context.

An explicit query observer is mandatory: an absolute/null candidate cannot satisfy that query.
An observer supplied only by the session/context affects prioritization, not this mandatory clause
constraint. Absolute observations/models remain observer-eligible for such implicit queries and
provide fallback when compatible observer-specific resolution fails, including dependency failure.
Other semantic constraints remain mandatory; observer specificity cannot cure incompatibility.
See [observer-aware resolution](RESOLUTION.md#observer-aware-resolution-contract).

### 8.2 Selecting an observer

The observer may be selected from a modeled Agent observation. One knowledge graph can consequently
contain observations from multiple perspectives without conflating their semantic identities.
An observer URN supplied as a submission resolution constraint takes precedence over the
session/context observer for that submission only; without that constraint, use the session
observer, which may be null. This selection does not mutate the session default.
The selected observer can be any eligible Agent observation in that knowledge graph. Keep three
things distinct: its actual observation/URN, its semantic Agent class and an explicit query
`observed as` clause. Selecting an observation by constraint changes the effective perspective;
it does not synthesize that query clause or convert ranking preference into mandatory compatibility.
Observer-aware identity, reuse, caches and revision keys must preserve explicitness/provenance and
the relevant context. No new valuation-specific perspective hierarchy should duplicate this mechanism;
basic valuation and stakeholder roles are separate articulation concerns.

### 8.3 Representation and source publication

The implementation retains the structured Agent clause in source beans, interface transport and
canonical observable construction, including boolean Agent expressions. Full observable wrappers
reach compatibility and distance checks; an abstract Agent class is a valid perspective constraint
and does not instantiate an Agent or make the quality itself abstract.

Explicit source perspectives can be exported as versioned, source-owned OWL ontology annotation
records (`urn:klab:semantics:observer:observable:v1`). These records preserve observable identity,
base concept, observer class and declaration provenance. They are not restrictions imposed on every
instance of the native base class. Trusted captured-source ingestion publishes records only after
complete source validation; ordinary declaration and editor/model validation do not publish them
into accepted namespaces. Standalone parsed queries have no invented source owner. Declaration
scope in a record is provenance, not an access grant. Ordinary model publication/export integration
beyond the structured model wrapper is not yet provided by this record mechanism.

### 8.4 Resolution implementation status

Submission selection, model preference and dependent-observation reuse are implemented in the
resolution path described in [RESOLUTION](RESOLUTION.md#observer-aware-resolution-contract).
Null-context ordering of specific candidates and retries after stateful execution has begun remain
outside the settled implementation. Local regression checks do not establish live acceptance, and
these changes require a compatible Languages/API/Services rollout before deployment use.

### 8.5 Identity, persistence, and provenance

Model catalogs retain the full observable URN separately from their coarse Concept index and
reconstruct the full wrapper after source/revision admission, before distance filtering. The index
is not authority to discard the observer clause. Server submission constraints and contextualization
headers select persisted Agents through context-scoped queries; a global ID lookup alone is not
proof of membership in the current knowledge graph. Ordinary actuator persistence retains the
original operation separately from its observer-refined result.

Submission and contextualization activities record the actual selected Agent, or an explicit
known-null selection. Autonomous replay recovers that selection through committed creation and
activity provenance; a semantic Agent class does not identify an Agent observation. Every relevant
provenance branch must establish the same selection. Unknown, ambiguous, corrupt or inaccessible
history rejects autonomous recovery with an actionable resubmission diagnostic. Known-null is valid
and clears the execution scope's observer; today's default never replaces history. Explicit new
submission constraints remain independent of historical recovery.

### 8.6 Enumerating existing perspectives

`getPerspectives(observable)` enumerates existing observations visible at the querying scope's
knowledge-graph insertion point. It returns every record whose canonical observable meaning is
the same after removing only `observed as`; all other semantic clauses remain significant.
Mediator constraints use their existing portable descriptors, including distribution flags;
enumeration performs no unit/currency conversion. This is equality after that one removal,
not subclass compatibility. An absolute/no-clause
observation participates under the same rule. The scope's selected observer does not filter or
rank these results. Several records from the same actual Agent remain separate, including distinct
supports and occurrences; the operation neither groups them into one record nor composes values.
Semantic observer restrictions are distinct from the actual Agent recorded in provenance.
This operation performs no model resolution and must not expose records from another insertion
point or knowledge graph. Qualities are its primary intended use. Perspectives on substantials
remain permitted for now, but are not the intended use case.

For example, two visible observations of the same Temperature meaning, one `observed as X`
and one absolute, are both perspectives; a third with a different native bearer is excluded.
Two matching Temperature records attributed to the same Agent are both retained. Here Temperature,
X and the observations are schematic examples, not additional worldview declarations.

## 9. Semantic literals in host languages

Where a host grammar expects a value, wrap observable semantics in double
braces:

```text
{{ <observable-semantics> }}
```

No semicolon appears inside the braces.

### 9.1 k.IM

k.IM uses observables directly for model outputs and dependencies, but braces
in literal and parameter positions:

```kim
@documentation(subject = {{probability of hydrology:FloodEvent}})
model probability of hydrology:FloodEvent;

define elevation_query as {{geography:Elevation in m}};
```

### 9.2 Worldview ontologies

Worldview clauses use expressions directly:

```kwv
ontology flooding in domain root version 1.0.0;

length WaterLevel;
process Flooding affects flooding:WaterLevel;
```

Annotations, maps, and other value positions can carry `{{ ... }}`.

### 9.3 k.Actors

k.Actors accepts observables only as semantic literals:

```kactors
action main:
    def query {{probability of hydrology:FloodEvent}}
    runtime.observe(query)
```

They can also be semantic match patterns:

```kactors
runtime.observe({{each biology:Tree}}):
    {{biology:Tree}} as tree -> console.info(tree)
```

The runtime decides whether the literal acts as a query, classifier, message
value, or observation request.

## 10. Annotations and shared literals

Derived host grammars can accept one or more annotations before an observable.
For example, k.IM model outputs are `AnnotatedObservable` values:

```kim
model @predictor(weight = 0.7)
  distance to infrastructure:Road;
```

A stand-alone `ObservableSequence` does not accept annotations before its
statements.

The shared grammar also defines numbers, ranges, quantities, strings, Booleans,
lists, maps, concepts, functions, parameters, and URNs for derived languages.
The host grammar still decides which value rule is accepted in each position:

- `Value` admits naked concept references;
- `Literal` admits `{{ observable }}` but not naked concept expressions; and
- `Variable` adds identifiers and constants.

## 11. Contextualized expressions

The shared grammar defines this host-only construct:

```ebnf
concept-expression [within concept-expression]
```

```kwv
ontology catchments in domain root version 1.0.0;

thing Watershed;
area DrainageArea;
quality UpstreamArea
  is catchments:DrainageArea of catchments:Watershed;
```

This example uses `of` for the native bearer; it does not mean a container of
Watersheds. Hosts admit observational context through `ContextualizedExpression`;
worldview declaration shorthand is described under observational containment below.
Neither supplies a quality's native bearer.

An observable can also describe a partial extensive physical quantity:

```observable
chemistry:Oxygen within chemistry:Air physics:Volume in m3;
```

The form is `<identity> within <identity> <extensive-physical-property>`.
It measures the first identity's portion of the substantial identified by the second,
observed in its own right. Both identities retain their order. The example remains a
Volume in cubic metres; it is not a ratio, proportion or concentration. Energy is
extensive. Eligibility is determined by membership in ODO's
`ExtensivePhysicalProperty` hierarchy, including inherited specializations.
Intensive and nonphysical properties are invalid; no separate substance whitelist
is applied. The parser checks the expression's shape and identity operands;
semantic validation checks authoritative ODO ancestry. Energy requires a core
ontology with the corrected extensive classification.

This quantitative form is independent of observational containment of substantials.
It introduces neither physical parthood nor a way to extract a number from a whole's
measurement. Parsing and semantic declaration do not compute the portion. Current
matching requires the same ordered identity pair; a model must supply the requested
partial quantity directly. See [implementation boundaries](QUANTITATIVE_CONTAINMENT_PENDING.md).

### Assisted observable composition

The Reasoner's semantic search session supplies the suggestions consumed by the IDE's
`SemanticComposer`. Its `within` choice is available after a single portion identity;
the next choice supplies the whole identity, followed by the quality expression.
The two identities occupy separate positions and may belong to the same identity
family. The existing semantic declaration path determines eligibility through ODO
ancestry; the composer does not substitute an `EXTENSIVE` flag check. A subsequent
`of` still supplies native inherency, independently of the ordered identity pair.

Binary `of` choices follow the effective head: dependent inherency, predicate
applicability/transformation, or configuration emergence. Independent subject,
agent and event heads do not offer binary `of`. Configuration application bounds
are not used as native-bearer bounds on an emergence ingredient. Predicate
characterization uses authored application bounds, without importing a described
quality's derived bearer into the subject being characterized.

The session also supports the optional `to` operand of `ratio of`, and optional
`in` operands of `proportion`/`percentage` and `over` operands of value expressions.
A ratio without a second operand is a complete self-ratio; choosing `to` makes the
expression incomplete until its denominator is supplied. Nested derivations
in comparison operands require parentheses. Consequence declaration clauses such
as `implies`, `confers`, `emerges from` and `requires`, and host observational
`within`, are not ordinary observable suffix suggestions.

Selections reuse their prepared proposal state. Repeated successful declarations
within one request share a resolution result, and clause completion reuses its
resolved operand. These results are discarded before the next request; no extra
ontology validation pass or cross-revision semantic cache is introduced.

## 12. Common query patterns

```observable
// Direct concept
geography:Elevation;

// Qualified and distributed quality
(ecology:AboveGround ecology:Biomass) of each biology:Tree in kg;

// Derived observables
presence of biology:Tree;
count of biology:Tree;
probability of hydrology:FloodEvent;

// Relational query
infrastructure:TransportLink
  linking geography:Origin
  to geography:Destination;

// Filtered individual query
each biology:Tree whose ecology:Biomass > 100.kg;
```

In a model, the same language annotates a resource:

```kim
model urn:klab:agency:elevation:global:dem
  as geography:Elevation in m
;
```

The URN identifies the asset; the observable says what it can contribute.
Semantic discovery and ranking need both.

## 13. Authoring guidance

- **Express meaning before implementation.** Write what a user would ask for,
  not the filename, algorithm, provider, or storage layout.
- **Use the active worldview.** Reuse stable concepts and import the namespaces
  required by the host document.
- **Parenthesize complex expressions.** Human review should not depend on
  guessed operator scope.
- **Separate semantics from mediation.** Put meaning in the expression and
  units or currency in `in`.
- **Keep metadata secondary.** If a distinction affects compatibility or
  resolution, represent it semantically rather than only as a tag.

## 14. Review checklist

Check that:

- the expression has one clear main observable;
- every namespace and authority resolves under the intended worldview;
- predicates and operators are valid for their operands;
- parentheses make complex scope unambiguous;
- `each` reflects the intended distributed observation;
- units, currencies, ranges, and filters are compatible with the semantics;
- optionality and local names serve only their host-level purpose;
- quantitative `within` has two ordered identities and an extensive physical property;
- observational `within` uses a supported host or worldview containment construct;
- `within` does not replace a quality's native bearer;
- `{{ ... }}` is used whenever the host expects a semantic literal;
- metadata does not substitute for semantic distinctions; and
- both the parser and Reasoner validate the expression.

## 15. Current implementation status

The grammar defines source structure; full validity requires semantic services:

- scalar operations, `where` on a spatial field, `when` on an explicit
  interval and numeric comparisons with other observables can execute on
  [aligned qualities](VALUE_OPERATORS.md#conditional-execution-contract).
  Presence supports a member comparison through `whose` or `without` on a
  single spatial slice. Numeric aggregates accept one optional grouping key.
  Standalone member selection remains pending.
- numeric exponents such as `m^2` are not accepted by the current `Unit` rule
  because `^` is followed by a unit element;
- `ratio` is an expression operator, not a declaration keyword. Neither
  `ratio Index;` nor `ratio of X;` is accepted. Use a named specialization such
  as `quality LeafAreaIndex is imod:Ratio;`, or an explicit two-operand
  expression such as `quality X is ratio of Y to Z;`;
- authorities, units, and semantic relationships need runtime registries or
  worldview reasoning;
- `KimObservableImpl.namespaces()` currently returns an empty set, and its
  formatter omits units, currency, range, formal name, and optionality; and
- parser acceptance does not prove that a compatible model, resource, adapter,
  or runtime exists.

Language evolution must keep `Observable.xtext`, `KimConcept`,
`KimObservable`, adapters and validators, Reasoner tests, and this guide in
sync. Because `.kwv`, `.kim`, and `.kactor` inherit this grammar, regression
fixtures should cover stand-alone expressions and every host embedding form.



### Binary `of`: native inherency and applicability

Interpret binary `of` by the effective head kind, including resolved aliases,
boolean expressions and unary derivations. For a quality or process it identifies
the native bearer: `Height of Tree` is Height borne by Tree, not by the container
of trees. The Tree operand need not itself be dependent. `of each Tree` preserves
that meaning and selects collective inherency. Independent subject/agent/event
heads cannot take binary `of`: `Tree of Region` is invalid. Unary `count of Tree`
or `presence of Tree` instead derives a quality and is not this binary operator.

For predicates, `of` expresses applicability, synonymous at the
language-contract level with `applies to`, rather than constitutive native
dependence. Examples are `Physical of PhysicalSystem`
and `Species of each Tree`. Existing OWL `odo:isInherentTo` restrictions are retained
for this spelling to keep contextualization mechanics straightforward; this does
not promise byte-identical axioms for an explicit declaration `applies to` clause.
Interpretation must use the effective head kind, not the shared property alone.
An applicable target's abstractness or identity obligations do not automatically
become the predicate head's native-bearer obligations. Legitimate
target restrictions, the head's own requirements and explicit abstractness still
apply. Predicate `of Quality` selects TRANSFORMATION, `of each Subject` selects
CLASSIFICATION and `of Subject` selects CHARACTERIZATION. Observational containment
does not change these activities or supply their targets.

For configurations, binary `of` means **emergence from the operand**, normalized
to `odo:emergesFrom`. It never creates `odo:isInherentTo` or a native bearer. To
define a Network that emerges from relationships, declare its trigger directly.

```kwv
configuration Network emerges from imod:Relationship;
```

The `configuration` keyword supplies the fundamental type. The parent-expression form
`configuration Network is imod:Configuration of imod:Relationship;` supplies the same
trigger through its `of` operand.
Resolved aliases use their effective head kind.
Nested expressions compile to the same emergence restriction; alternatives inside
a boolean parent keep their branch scope and are not lifted as unconditional triggers.
Unary derivations are interpreted by their resulting kind, not the original operand.

Use `applies to` for a configuration's application target. For example:

```kwv
configuration StreamNetwork
    is imod:Network
    emerges from earth:StreamConnection
    applies to earth:Region;
```

StreamConnection supplies emergence ingredients; Region supplies application scope.
They are not interchangeable. A quality describing a named application specialization
may use that explicit/inherited application domain as description-target scope;
the configuration does not acquire a native bearer and its emergence ingredients
do not contribute a bearer or acquire restrictions in reverse. Unknown application
scope remains unresolved; no absent contract is invented.

The private worldview migration names `TerrestrialSurfaceArrangement` as a
SpatialArrangement applying to Terrestrial Region and `LocatedBathymetry` as
Bathymetry applying to Location. Elevation describes the first, without acquiring
Crust or Terrain as its target; BathymetricSlope describes the second. BathymetricDepth
still describes Height of Location. Terrain keeps its Crust-qualified application
target and its separate Elevation/Slope/Aspect emergence OR. These names make the
formerly nested application expressions explicit; they introduce no emergence ingredients.

The legacy ODO requirement that every Configuration have an `isInherentTo Countable`
witness is removed. The `emergesFrom` range permits
Countable, Quality and Process ingredients; process dependence does not become
configuration inherency. Placement under a dependent ingredient's bearer, or in root
cohorts for substantial ingredients, belongs to the intended detection lifecycle.
Declaration normalization does not implement that runtime lifecycle. Configurations
are detected, then resolved by models; `model each Configuration` stays illegal.

Source clause order remains relevant where `is` can be consumed inside a concept
expression. Place the parent declaration first, as in the explicit example above,
to avoid an unintended `Region of StreamConnection is Network` expression.

## Observational containment declarations

For a quality, `of each` binds the collective in the inherent position.
`hydrology:CatchmentArea of each earth:Freshwater hydrology:SurfaceCatchment`
requests native areas keyed by the selected individuals. Plain
`hydrology:CatchmentArea` requested in a Region asks for one outer result.
Neither expression declares CatchmentArea inherent to that Region.
See [distributed qualities](DISTRIBUTED_QUALITY_RESOLUTION.md) for admission,
the geometry-only case and the explicit mapping contract.

The bounded [Tier-0 acceptance fixture](CONTAINMENT_ACCEPTANCE.md) exercises
precomputed StreambedGradient selection in a Region while retaining Stream as its
native bearer. The fixture verifies that direct success skips the mapping strategy.

**Containment here is an observational contract, not spatial enclosure or physical
parthood.** It declares which collective observation can realize an authored
container/type relationship. For example, `Region contains Stream` permits the
declared Stream collective, whose successful result may have zero members; it does
not assert that any Stream exists, lies inside a polygon, or covers the Region.
An unresolved or failed Stream discovery is not a successful empty result.

Worldview `A contains B` and `B contained into A` declare the same additive
observational contract, normalized from container A to contained type B. This is
independent of inherency (`of`), subclassing, physical parthood, spatial or temporal
enclosure, realm containment, coverage, and generic query/computation context.
It does not create B observations or change a quantity's native bearer, identity
requirements or explicit abstractness. Multiple declarations add contracts; they do
not intersect member types or close the list of everything A can contain.

When realized by collective observation, successful zero-member output is legal.
Unresolved or failed discovery is not a successfully empty collective. No separate
`may contain` modality is needed. An empty Stream collective supplies no Stream
instance or StreambedGradient value and proves no environmental-field coverage.

Both surface clauses use one ODO property, `odo:observationallyContains`, with no
inverse property. Export preserves each authored pair as the marked restriction
`A subClassOf (observationallyContains min 0 B)`. The annotation
`urn:klab:validation:observational-containment = "ADDITIVE_DECLARATION"` identifies
the asserted contract. Minimum zero is deliberately tautological in OWL: its
entailment is not evidence of a declared contract. k.LAB reads the marked asserted
axiom structurally. Consumers must preserve its annotation when round-tripping.
Existential restrictions would require members; universal restrictions would impose
an unintended exhaustive bound. Neither is substituted for this declaration carrier.

Worldview `Child is Parent within Container` and the nested child form
`Child within Container` specialize the observational container: both normalize
to `Container observationallyContains Child`, exactly like the corresponding
`Child ... contained into Container` declaration. Structural inheritance from Parent
is preserved; `within` does not set inherency. Parent declarations remain independent
additive contracts, rather than becoming an exhaustive inherited type bound.
The `within` on a runtime query or inside other expression languages is not changed
by this worldview declaration shorthand. Legacy quality-within-subject and
process-within-subject uses are not accepted as supported containment pairs; migrate
native bearer declarations to explicit `of`, or define the intended contextual
contract separately. They must not silently lose a bearer and become eligible.

This first slice supports declaration parsing, canonical bean transport, endpoint
validation and OWL preservation. Endpoint pairs are subject/agent to subject/agent,
or event/process to event/process; other families require an explicit extension.
Authored-contract lookup may traverse asserted named parent classes while retaining
each original declaration and provenance. It does not turn arbitrary OWL entailments,
undeclared types or a transitive chain into permissions or executable strategies.
Contextual request admission now checks quality/process native bearer bounds at the
Reasoner's strategy entry point. A directly compatible context remains legal. Otherwise,
one named native bearer must prove every required bearer bound and equal or specialize
an authored contained endpoint; the container may inherit the declaration through
asserted named parents. Thus Region-to-Stream admits a Reach-native quantity when Reach
specializes Stream, while Region-to-Reach does not admit every Stream quantity.
Separate declared member types cannot jointly invent a common bearer identity.
Boolean bearer expressions may supply named witness candidates, but one candidate
must prove the complete conjunction. Expressions without such a witness remain unsupported for
this contextual route. Other activity families retain their existing checks.

This permission performs no discovery and demands no recursive binding or completed
collective. Independent precomputed Tier-0 models keep their native semantics and
remain subject to existing model/identity/semantic-distance checks. Computational
dependencies still need their own compatible bearer proof: containment alone cannot
bridge a Region field into a Stream computation. No new executable mapping registry,
sampling, recursive domain resolution or typed composition is implemented here.
The Resolver orders observation alternatives by ascending rank and stops when coverage
is complete. Recursive contextual strategies belong to Tier-1 or higher and must not
run discovery/computation after Tier-0 has completely fulfilled the request.

Deployment compatibility remains separate: adding this property changes the bundled
ODO document bytes. A worldview pinned to an older immutable ODO release must not
silently receive the modified bytes under the same locator/hash. Coordinate a
compatible foundation release and worldview pin before activation. Offline fixture
tests use an explicitly identified modified core; they are not proof that the old
production pin accepts the new bundle.


### Configuration detection and later resolution

A configuration observation emerges through **DETECTION**; models never instantiate
configurations. `model each Configuration` is illegal, including aliases and effective
configuration heads. `model Configuration` remains a legitimate request to resolve
an observation after emergence. It must not be described as creating that observation.
`model Quality of each Bearer` qualifies the bearer collectively and is a distinct,
legal form; unary-derived qualities are classified by their effective quality kind.

The intended lifecycle places a configuration detected through (com)presence of
dependents under those dependents' bearer. Detection from substantials places it
in root-level cohorts, like substantials. Relationship emergence produces Network
configurations; resolving an emerged Network then creates the scientific network
model. Placement for dependent ingredients with different bearers is unsupported; do not invent automatic bearer coalescing or silently discard ingredients.

Source/loaded-world model validation rejects configuration instantiation. Runtime
performs supported positive configuration detection, guarded ingredient capture,
placement and single-root explanatory recomputation through `Reasoner.consequenceRules`.
The legacy `emergentResolvables` stub is not the runtime discovery path. Arbitrary
negative patterns, mixed-bearer placement and multi-root explanation are unsupported.
See [consequence capabilities](CONSEQUENCE_ENGINE_STATUS.md).

### Consequence engine: after observation commits

[CONSEQUENCE_ENGINE.md](CONSEQUENCE_ENGINE.md) defines post-commit configuration
DETECTION, change processes, role conferral, implication and optional uncertainty
assessment. Successful root observation/knowledge commits enter an asynchronous
per-twin queue; causal commits can trigger further passes. Normal admitted resolution,
Tier-0 precedence, observer/cycle binding, native support and guarded publication apply.
Integrity constraints (`requires`) do not schedule consequences.

Configuration and role handlers are installed by Runtime; CHANGE is installed by the
engine. Uncertainty is a quality-specific, lowest-priority assessment category and
reports DEFERRED without an installed handler. The queue is in memory and provides no
crash replay or exactly-once guarantee. Declaration validity alone proves no execution.
See [capabilities and limits](CONSEQUENCE_ENGINE_STATUS.md) and
[admission evidence](CONSEQUENCE_ENGINE_ADMISSION_AUDIT.md).

### Authority-owned entry hierarchies

An authority-derived identity retains its configured authority, catalogue revision, source edition
and exact source-code string. Explicit source-entry class parents can support transitive reasoning
without supplying a pattern classifier. Parents are provider assertions, never deductions from a code
prefix, similar label, generic broader link or shared provider. Independent schemes remain distinct.

Strict `Authority.subsumption(configuration, target, candidate)` asks whether the candidate is proved
to be included in/equal to the target. It is separate from policy-admitted semantic distance: an
approximate match can rank as compatible without becoming a subtype. `UNKNOWN` and `INCOMPATIBLE`
prevent OWL fallback; only `UNSUPPORTED` preserves ordinary hierarchy behavior for providers that do
not implement the strict channel. Collective modes must agree and use the admitted singular identity
for provider dispatch. Eligibility/admission checks precede resolution ranking.

LAND uses zero for the same admitted entry and its established value 1 for any proved strict
refinement, including transitive ancestors; this is not a new path-length metric. Its entry-only
schema accepts explicit multiple `classParents` within one pinned catalogue/edition, rejects unknown
parents/self-links/cycles, and preserves those edges through frozen snapshot replay. Cached wrappers
and frozen configured snapshots retain the same strict-proof versus distance distinction. Missing
legacy response evidence does not authorize live network work during candidate compilation.

The isolated `land:LandCover` binding and `type of land:LandCover of earth:Location` example use a
locally illustrative CORINE-shaped catalogue; source codes/labels do not confer scientific authority
on the demonstration parent edges. It supplies no ecosystem mapping, observation classifier,
coverage guarantee or regulatory compliance claim.

### Contextual fulfillment without changing native meaning

See [conditional model contexts](CONDITIONAL_MODEL_CONTEXT.md) and
[bounded collective reductions](TIER1_COLLECTIVE_REDUCTIONS.md) for the isolated contextual
admission/execution increment. A Region may support a Stream-native request through an authored
containment contract while the observable remains Stream-native. Every dependency's complete
bearer constraint must still be proved by the actual context; generic Region does not acquire
terrestrial evidence merely because a terrestrial specialization exists.

`count of S` and `presence of S` may have a Tier-1 route through successful collective discovery
under explicit whole-support scalar conditions. This does not require an ontology assertion
that S is contained in the queried Region. It does require geometry-bound completion and visible
members. S is schematic here, not a new worldview declaration. Empty success differs from
unknown/no-data. General `Height of Tree` redistribution is not implemented by this reducer.

Region retains Areal semantics for 2D/GIS support. Elevation on that support can contribute to
an analysis with 3D scope; the conventional term 2.5D describes representation, not a new
worldview identity, realm or subject. A whole-support scalar result is distinct from a surface
distribution. StreambedGradient remains a unitless ratio; angular output is not justified by
dimensional-library compatibility, and its original formula still requires separate review.

### Native collection dependency candidate

An isolated increment under validation distinguishes the invocation container, native bearer
and native result support. A named explicit `Gradient of Stream` dependency can request a
typed collection while a regional model's output has its own semantics. Its selected installed
contextualizer must accept that exact named port as `MemberQualityCollection`. The view retains
actual member/result identities and native parents; it is neither a new Observation/group nor
a Region-wide field. Native inherency inferred from the ontology is not a substitute for the
explicit authored dependency.

The bounded source subset requires a concrete Ratio with explicit canonical unitless metadata,
QUANTIFICATION and no declared unit, currency, range or explicit observer clause. Missing unit
metadata is unknown, not unitless. Source acceptance records only a pending obligation; it does
not prove members exist or make the model executable without a supported typed consumer.
Generic Height/MEASURE mediation, regional input sampling and direct-view model outputs remain
separate work. The complete candidate execution gate has not yet passed.
