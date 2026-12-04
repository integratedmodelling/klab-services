# Worldview ontology language guide

## Project placement

In this release, `.kwv` ontologies belong only to worldview-defining projects:
the owning project's manifest must have a nonblank `definedWorldview`. Adopting
an existing worldview does not make an ordinary project a worldview definition.
Use `.kim` namespaces for models in ordinary projects. Unsupported `.kwv` files
remain on disk and receive an `ONTOLOGY_PROJECT_REQUIRES_WORLDVIEW` error bound
to the document; retrying synchronization cannot admit them. Duplicate ontology
URNs also require correction rather than selecting one physical file.

This rule does not add user publication permissions or a local/remote reasoner
policy. Project-isolated semantic environments remain a deferred design, described
in [the staged-validation engineering note](STAGED_WORLDVIEW_VALIDATION.md#deferred-project-semantic-environments).

The [reasoner documentation](REASONING.md) covers semantic APIs, knowledge loading and
[document validation after synchronization](REASONING.md#ontology-synchronization-boundary).

This file is a user-level introduction and reference for the k.LAB worldview ontology language,
whose source files use the `.kwv` extension. It is intended for worldview authors, reviewers,
maintainers, and contributors who need to understand how ontology source becomes executable
semantics in the current k.LAB service stack.

The current Xtext grammar is the authority for accepted source syntax. It lives in the sibling
`klab-languages` repository at
`org.integratedmodelling.languages.worldview/src/org/integratedmodelling/languages/Worldview.xtext`.
The `KimOntology`, `KimConceptStatement`, and `KimConcept` interfaces in `klab.core.api` define
the portable semantic contract after parsing. The `KimOntologyVisitor` and the Reasoner service
show how parsed ontologies are traversed and loaded. Historical worldview files and the older
technical note may use obsolete syntax; use them for domain knowledge, not as the source-syntax
authority.

The three main user-facing languages instrument different parts of the k.LAB stack:

| Language | Extension | Principal role |
| --- | --- | --- |
| Worldview ontology language | `.kwv` | Defines the shared concepts, distinctions, and inference structure of a worldview |
| [k.IM](KIM.md) | `.kim` | Publishes contextual observation strategies by connecting observables to data and computation |
| [k.Actors](AGENTS.md) | `.kactor` | Gives observations, digital twins, users, and sessions reactive behavior |

All three inherit the same [observable expression language](OBSERVABLES.md),
which is k.LAB's semantic query and asset-description syntax. Worldview and
k.IM sources use it directly and may also pass full expressions as
`{{ ... }}` semantic literals; k.Actors uses only the literal form.

## 1. What the worldview language is for

A k.LAB worldview is the common semantic basis used to state observable meaning. It is a modular,
versioned collection of ontologies that defines:

- the kinds of entities, qualities, processes, events, relationships, and predicates that can be
  observed;
- how those concepts specialize or equal other concepts;
- where predicates may apply and what relationships may connect;
- what concepts create, affect, imply, classify, or otherwise describe;
- which distinctions form complete or disjoint child sets;
- which external authority or foundational ontology anchors a concept.

The language does not publish datasets or algorithms. That is the role of k.IM models and the
resource layer. It also does not prescribe event-handling behavior. That is the role of k.Actors
and the runtime layer. A `.kwv` file supplies the semantic rails that make both layers
interoperable.

In service terms:

```text
.kwv source
  -> Resources service parses and distributes a KimOntology
  -> Reasoner loads the ontology into the active worldview
  -> concepts and axioms constrain observable interpretation
  -> Resolver can compare and mediate k.IM strategies by meaning
  -> Runtime observations retain that meaning in the digital twin
```

The language is deliberately more operational than a glossary. Concept types and clauses affect
validation and inference, so changes to a worldview can change which models resolve, which
mediations are valid, and how observations are structured.

## 2. A minimal ontology

```kwv
ontology hydrology
    "Core hydrological concepts for the shared worldview."
    using imod, earth
    in domain imod:Knowledge of imod:Hydrosphere
    version 1.0
;

process WaterFlow
    "Movement of water through a hydrological system."
;

volume WaterVolume
    "A volume of water associated with a hydrological subject."
    is imod:Volume of earth:Region
;

process Runoff
    "Water flow over land toward a receiving water body."
    is hydrology:WaterFlow
    creates hydrology:WaterVolume
;
```

The preamble names and versions the ontology, imports the ontologies it references, and places it
in a worldview domain. Each following statement declares one concept and ends with a semicolon.

`process` gives WaterFlow its fundamental type. In this worldview the root domain binds
`imod:Process` to `odo:Process`, so WaterFlow already inherits that meaning. Runoff names
`hydrology:WaterFlow` as its parent because overland runoff is a particular kind of water flow.
WaterVolume also needs its `is` clause because the expression specifies the Region that bears the volume.

Whitespace and indentation are not semantically significant, but clauses should be placed on
separate lines for reviewability. Xtext's standard single-line `//` and multi-line `/* ... */`
comments are accepted.

## 3. Ontology preamble

The general shape is:

```kwv
ontology <name>
    ["Human-readable description"]
    [using <ontology> [, <ontology> ...]]
    in domain (<concept-expression> | root [with core <core-ontology> [, ...]])
    version <version>
    [metadata <map>]
;
```

`in domain` and `version` are mandatory. `using` and the description are optional. The grammar
uses an unordered group for `using`, `in domain`, and `version`, so those clauses may appear in
any order. Consistent projects should still adopt one order; this guide uses imports, domain, then
version.

Ontology names are lowercase identifiers or dot-separated lowercase namespace paths:

```kwv
ontology ecology
ontology ecology.freshwater
```

Metadata, when present, follows the preamble clauses and precedes the semicolon:

```kwv
ontology ecology.freshwater
    "Freshwater ecological concepts."
    using ecology, hydrology
    in domain imod:Knowledge of imod:Hydrosphere
    version 1.2.0
    metadata {
        dc.creator: "Freshwater domain group"
        status: "review"
    }
;
```

### 3.1. Imports

`using` imports complete ontology namespaces:

```kwv
using imod, earth, ecology
```

Selective symbol imports are not part of the worldview grammar. Every imported ontology must be
available before this ontology can be fully resolved and loaded. Avoid circular imports and avoid
imports made only for convenience: dependencies are part of worldview load order and should
express real semantic reliance.

### 3.2. Domain ontologies

Most ontologies are located in a domain expressed with the shared observable grammar:

```kwv
in domain imod:Knowledge of imod:Biosphere
```

The domain says which perspective and system the ontology articulates. It is not a folder label.
Reasoner and worldview governance may use it to check coherence, ownership, and allowable
specialization.

### 3.3. The root ontology and core imports

One ontology may declare the worldview root:

```kwv
ontology imod
    "Foundational concepts for the worldview."
    in domain root
    version 1.0
;
```

The root may name external foundational OWL ontologies:

```kwv
ontology imod
    "Foundational concepts for the worldview."
    in domain root with core
        "https://example.org/odo.owl" as odo
    version 1.0
;
```

Each core import is a quoted URL followed by a lowercase alias. The grammar permits several,
separated by commas. Root-domain exclusivity, dependency restrictions, and completeness of core
bindings are semantic validation responsibilities; the parser alone does not establish them.

## 4. Concept declarations

Every top-level concept statement has this shape:

```kwv
<annotation>*
[abstract] [subjective] <concept-type> <ConceptName>
    ["Human-readable definition"]
    [definition clauses]
    [metadata <map>]
;
```

Concept names begin with an uppercase letter. Their full identifiers combine the ontology name and
local name, such as `hydrology:Runoff`. Top-level `abstract` and `subjective` are modifiers on the
concept type.

`abstract` declares a concept that organizes or constrains descendants but is not intended as a
directly instantiated concrete observable. `subjective` marks a distinction whose interpretation
depends on an observer or perspective. The parser records both; the active Reasoner and validators
determine their full operational effect.

Annotations precede the type:

```kwv
@deprecated
process LegacyFlow
    is hydrology:WaterFlow
;
```

Annotations and metadata are extensible conventions. Their recognized names and effects depend on
the active language and service implementation.

## 5. Concept types

Types are observational commitments, not cosmetic labels. They influence what an observation is,
how it can be contextualized, and which semantic operators apply.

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

### 5.1. Substantials and occurrents

| Declaration | Meaning |
| --- | --- |
| `thing` | A non-agentive substantial that can bear qualities |
| `configuration` | A recognizable arrangement or system of related observations |
| `agent` | An agentive substantial; may be `deliberative`, `interactive`, or `reactive` |
| `process` | An open-ended dynamic occurrence |
| `event` | A bounded occurrence with temporal identity |
| `relationship` | Neutral orientation; abstract roots may leave axes unspecified. Concrete effective axes must resolve. |
| `bond` | A bond-like connection; normally `functional` or `structural` |

```kwv
thing Watershed;

reactive agent ReservoirOperator;

process Infiltration;

event Flood;

functional directed relationship DrainsTo
    links earth:Region to earth:WaterBody
;
```

The grammar permits an unqualified `agent`, `relationship`, or `bond`. Semantic validators may
require a qualifier for concrete declarations where the distinction matters.

### 5.2. Qualities and properties

The generic declarations are `quality`, `class`, `quantity`, `ordering`, and `extent`.

The `quality` keyword inherits its specific quality type from a declared superclass or parent
expression. For example, `quality X is ratio of Y to Z;` has the RATIO type of that expression,
rather than losing its specialization to generic QUALITY. A further `quality W is X;` retains
that specialization too. The parent expression and its operator ancestry are preserved.
When no parent or specialized quality type is supplied, the declaration inherits `odo:Quality`.
This abstract core class is also available through a worldview alias such as `imod:Quality`.
Its abstractness does not automatically make a new child abstract: use the child's own `abstract`
keyword for that independent constraint. Thus `abstract quality Heterogeneity;` remains abstract,
while a generic-keyword child without that keyword does not acquire it merely from its parent.

Core aliases to `odo:Ratio`, `odo:Numerosity`, and `odo:Proportion` refine the coarse `quantity`
keyword to their existing specific semantic kinds. For example, `abstract quantity Ratio is core
odo:Ratio;` and `quality NamedRatio is imod:Ratio;` retain RATIO rather than competing QUANTITY
and RATIO kinds. Refinement follows the canonical target, not the alias's name, and preserves local
abstractness and worldview interpretation. It adds neither a `ratio Name;` declaration keyword
nor a denominator-free `ratio of X` operator. Named specialization alone does not infer units,
dimensionlessness, or a numerical quotient.

The grammar also provides property keywords whose physical behavior is known:

| Extensive properties | Intensive properties |
| --- | --- |
| `amount`, `area`, `duration`, `length`, `mass`, `money`, `volume`, `weight` | `acceleration`, `angle`, `charge`, `electric-potential`, `energy`, `entropy`, `pressure`, `priority`, `resistance`, `resistivity`, `temperature`, `velocity`, `viscosity` |

This distinction matters in mediation. Extensive properties can generally be aggregated over
their support; intensive properties generally cannot be summed meaningfully.

```kwv
volume RainfallVolume
    is imod:Volume of earth:Region
;

temperature AtmosphericTemperature
    is imod:Temperature of earth:Location
;
```

### 5.3. Predicates and organizing concepts

| Declaration | Meaning |
| --- | --- |
| `attribute` | An accidental descriptive predicate; may be `deniable` or `rescaling` |
| `identity` | A classificatory identity; may be `individual` |
| `role` | A context-dependent role |
| `realm` | Requires the bearer to be within a spatial or conceptual realm |
| `domain` | A worldview domain |

```kwv
deniable attribute Managed
    applies to earth:Region
;

individual identity NamedReservoir;

role WaterSupplier
    applies to infrastructure:Reservoir
;
```

`deniable attribute` records that negation can be represented meaningfully. The separate
`deniable as` clause assigns an explicit negated alias.

#### 5.3.1. Realm containment contract

A realm requires the bearer to be within that realm, including when the realm is
conceptual rather than spatial. It is not a mere qualification interchangeable
with an `attribute`. On a dependent observable this concerns the effective bearer;
on a substantial it concerns that substantial.

Reference to a realm, provenance from it, or computation from observations in it
does not establish within-realm membership. For example, deriving Elevation from
crustal data does not justify a Crust realm on its Region bearer. Keep the scientific
source relation separate from the bearer containment commitment.

The language currently represents realms as semantic predicates with applicability
and hierarchy constraints. This does not certify complete instance-level spatial
or conceptual containment enforcement. Authors must state and justify the intended
containment; validation reports must identify the evidence and the remaining gap.
See [observable realm semantics](OBSERVABLES.md#21-realms-constrain-the-bearer-by-containment).

## 6. Concept references and observable expressions

Most clauses accept a `ConceptRef`, which is either:

- a local uppercase concept name such as `WaterFlow`; or
- a full compositional expression such as `imod:Volume of earth:WaterBody`.

Qualified names are preferable in documentation and examples because they remain clear outside
the source file. Local references must name concepts known at that point in the ontology.

The worldview grammar inherits `ConceptExpression` and `ContextualizedExpression` from the
observable language. This permits expressions such as:

```kwv
is imod:Configuration of hydrology:StreamConnection
in domain imod:Knowledge of imod:Hydrosphere
emerges from presence of earth:Water within earth:Region
```

See [Observables](OBSERVABLES.md) for unary operators, relationships such as `of`, `caused by` and
`during`, query selectors, value operators, and the distinction between
concepts and complete observable specifications. When an annotation, map, or
other value position needs a full observable rather than a direct concept
expression, enclose it in `{{ ... }}`.

## 7. Definition clauses

A definition may contain each clause family at most once. Because the grammar uses an unordered
group, clause order is flexible. Use a stable editorial order—parentage first, restrictions and
effects next, children last—to keep reviews intelligible.

### 7.1. `is`, `is core`, and `equals`

```kwv
is <concept-ref> [within <concept-ref>]
is core <concept-ref>
equals <concept-ref>
```

`is` declares specialization. In a typed declaration, omit a plain parent that merely repeats
the keyword's root-domain core alias. Naming that parent explicitly is valid. Write an `is`
clause when the parent contributes meaning, as WaterFlow does for Runoff. A qualified parent
expression can also contribute meaning. Here removing `is imod:Temperature of earth:Atmosphere`
would discard AirTemperature's native bearer.

```kwv
process Runoff
    is hydrology:WaterFlow
;

temperature AirTemperature
    is imod:Temperature of earth:Atmosphere
;
```

The root ontology uses `is core` to establish the binding that WaterFlow relies on.

```kwv
abstract process Process
    is core odo:Process
;
```

Use `equals` only for genuine equivalence. A related or narrower concept should use `is`.

### 7.2. `deniable as`

```kwv
attribute Intentional
    deniable as Unintentional
;
```

This gives a predicate an explicit negated form. The grammar identifies this as a trait-oriented
construct; validation must ensure that the type and alias are appropriate.

### 7.3. `inherits`

```kwv
identity Snow
    inherits physical:Solid, earth:Frozen
;
```

Plain `inherits` attaches a restriction to the declaration itself. It does not copy
that restriction onto an observable to which the declared predicate is later
attributed. Use `is` for named parentage.

#### Same-bearer inheritance with `on attribution`

```kwv
identity SelfEstablishedVegetation
    applies to land:CoverPatch
    inherits land:SelfEstablished on attribution
;
```

With this opt-in form, positively attributing `SelfEstablishedVegetation` to a
cover patch also entails `SelfEstablished` on that same patch, provided the target's
applicability admits every bearer the source can qualify. Identities, realms and
attributes can imply one another across kinds. Roles and other concept kinds are
not admitted. This is a directional, transitive implication, not a named parent,
and cannot create an observation.

An implied predicate is counted once even when explicitly repeated. Missing or
negated sources and assertions confined to one alternative are not evidence for
the implication. An explicit denial of an implied predicate on the same bearer is
inconsistent. Implication cycles and unproven applicability containment are
rejected. The implication does not transfer to another operand, bearer, time or
spatial support.

### 7.4. `applies to`

```kwv
role WaterSupplier
    applies to infrastructure:Reservoir, infrastructure:Utility
;
```

This restricts the concepts that may bear a predicate or participate in the declared meaning. It
is especially important for attributes, roles, realms, and configurations.

### 7.5. `links ... to ...`

```kwv
functional directed relationship DrainsTo
    links earth:Region to earth:WaterBody
;
```

This establishes relationship source and target. The current grammar accepts one source reference
and one target reference in a single `links` clause.

### 7.6. `creates`, `affects`, `created by`, and `affected by`

```kwv
process Precipitation
    creates hydrology:WaterVolume
;

process Heating
    affects earth:AtmosphericTemperature
;

volume WaterVolume
    created by hydrology:Precipitation
;

temperature AtmosphericTemperature
    affected by hydrology:Heating
;
```

`creates` declares produced observables. `affects` declares observables whose state may be
modified. Several targets may be comma-separated. These clauses express semantic potential, not
executable equations; k.IM models provide the computation.

The passive forms `created by` and `affected by` are dependency-ordering syntax for the same
relationships. Use them on a target concept when the source concept belongs to an upstream
ontology that cannot import the ontology defining the target. For example,
`AtmosphericTemperature affected by hydrology:Heating` produces the same OWL restriction as
`hydrology:Heating affects AtmosphericTemperature`: the restriction uses `odo:affects` with
`Heating` as its source. Likewise, `created by` uses `odo:creates`. Neither form declares or uses an
inverse OWL object property.

Several sources may be comma-separated. `affected by` requires process or event sources and a
quality target; `created by` requires observable sources and an observable target.

Inherency and effects serve different purposes. A quality may inhere to a process or event itself
(`Quality of Process` is valid), or to the occurrence's surrounding context. In an occurrence model,
the first belongs to the occurrence; the second can be resolved on the context only when the
occurrence `affects` or `creates` it. An `affects`/`creates` link does not override inherency.
Process bearers remain non-countable, and existing inherited restrictions and `applies to` bounds
still apply. For example, process intensity can describe Erosion itself while Elevation describes
the Region that Erosion affects. See [OCCURRENCE.md](OCCURRENCE.md).

### 7.7. `emerges from` and `implies`

Configuration `of` is an English-like shorthand for `emerges from`, using the same
canonical trigger list in singleton declarations and the same OWL emergence property
in nested expressions. It does not denote native inherency or application scope.
Use `applies to` to name the application target; predicates and quality/process
`of` retain their distinct effective-head contracts in [OBSERVABLES](OBSERVABLES.md#binary-of-native-inherency-and-applicability).
Boolean parent alternatives retain scope; no branch becomes an unconditional trigger.


An emergence trigger does not require a reverse description relation. For example,
Terrain may `emerge from` Elevation without Elevation `describing` Terrain. The
trigger must not by itself transfer Terrain's realm/bearer restrictions into the
triggering quality. This preserves the distinction between a configuration that
may be recognized after observations become available and what each observation
describes. The declaration alone does not establish implemented or successfully
executed post-commit runtime emergence; that needs separate runtime evidence.

Both clauses accept contextualized expressions:

```kwv
configuration StreamNetwork
    emerges from hydrology:StreamConnection within earth:Region
;

process Harvesting
    implies agriculture:HarvestedBiomass
;
```

`emerges from` identifies conditions from which an emergent concept may be recognized.
The grammar accepts one `implies` clause per declaration, including parenthesized children.
Write multiple consequences as comma-separated entries in that clause. Each entry has the
form `<target> [for <substantial>] [within <bearer>]`. A top-level `for` selects a recipient.
Use `of` for native target inherency, or parenthesize a target with its own `for` expression.

Semantic validation admits roles, realms, identities, processes, configurations and
relationships as sources. After a process resolves, its implication can request optional
resolution of a quality on the process's actual bearer. A configuration can imply a role.
Processes and relationships use `confers` for role attribution. See the
[consequence contract](CONSEQUENCE_ENGINE.md#implication) for target types and recipient rules.

### 7.8. Description clauses

Only one description clause may occur in a definition. The grammar supports:

```kwv
describes <concept-ref>
describes <concept-ref> as <number> [to <number>]
describes <concept-ref> as <concept-ref>
describes <concept-ref> as true
describes <concept-ref> as false
increases with <concept-ref>
decreases with <concept-ref>
marks <concept-ref>
classifies <concept-ref>
discretizes <concept-ref>
```

| Clause | Intended relationship |
| --- | --- |
| `describes` | Generic description of another observable, optionally with a value constraint |
| `increases with` | Direct qualitative proportionality |
| `decreases with` | Inverse qualitative proportionality |
| `marks` | Deniable marker associated with a nonzero or satisfied quality |
| `classifies` | Classification of a quality |
| `discretizes` | Ordering or discretization of a quantitative quality |

```kwv
ordering FloodSeverity
    discretizes hydrology:FloodDepth
;
```

Type compatibility and the exact inferences derived from these clauses belong to semantic
validation and Reasoner behavior.

### 7.9. `requires`

`requires` records integrity constraints. It does not schedule actionable consequences;
`implies`, `confers` and `emerges from` describe that separate semantic category.
The retained predicate requirement forms are:

```kwv
requires identity <concept-ref> [, ...]
requires realm <concept-ref> [, ...]
```

For a dependent quality or process, `requires identity` targets the effective bearer.
Preserve OR within a boolean clause and AND across independent inherited clauses.
An abstract identity root is a category constraint: its abstractness alone does not
make the dependent abstract, but the bearer's declared/inherited identities must
prove the complete requirement. Possible overlap or a single qualifying subtype
does not prove the general bearer qualifies. Explicit authored abstractness and
concrete/authority identity fulfillment remain separate obligations. Native process
identities are not reassigned to the bearer.

For example, Height requiring `(Areal or Volumetric)` may have a nonabstract child
whose Region bearer proves Areal. A Location bearer without either proof remains
unresolved. A Region specializing Location satisfies a Location applicability bound;
unknown membership and provably incompatible bearers must receive distinct diagnostics.
`requires attribute` and `requires extent` have been removed. Attributes are optional;
extent-related integrity constraints must be authored through identities rather than
translated automatically from an old clause. Realm and authority clauses retain their
existing contracts.
See [identity requirements](IDENTITY_REQUIREMENTS.md) for boolean and witness rules.

An authority requirement belongs to an identity concept, uses an uppercase local name, and
requires a nonblank quoted provider `urn` in its configuration map:

```kwv
identity ChemicalSpecies
    requires authority IUPAC {urn: "authority.iupac", language: "en"}
;
```

Authorities let a worldview validate and use large external identity spaces without copying every
identifier into the Reasoner.
The Reasoner configures a provider-held bridge during ingestion. It resolves identities lazily
and expands base/parent concepts until a known parent is reached; the provider's top-level identity
connects to the worldview root. See [authorities](AUTHORITIES.md) for the API and current limits.

### 7.10. Child taxonomies

The compact form is:

```kwv
abstract identity PrecipitationType
    has disjoint children Rain, Snow, Hail
;
```

A supported subject/agent or event/process child may include a `within` observational-containment specialization and description. This does not assign a native bearer. Use a parenthesized full
definition when a child needs its own annotations or clauses:

```kwv
abstract realm AquaticEnvironment
    has disjoint children
        (Marine
            "Saltwater marine environments."
        ),
        (abstract Freshwater
            "Freshwater environments."
            has children Riverine, Lacustrine
        )
;
```

Nested definitions inherit the parent's concept type. They may use `abstract` or
`sealed abstract`. `sealed abstract` is intended for partitions in which only children are usable
and the children cover the parent's semantic space. Coverage and direct-instantiation rules
require semantic validation.

## 8. Metadata, annotations, and documentation

Annotations precede a concept statement or nested concept. Metadata follows the definition
clauses:

```kwv
@deprecated
thing LegacyWatershed
    metadata {
        dc.creator: "Hydrology community"
        review_status: "deprecated"
    }
;
```

The parser preserves extension-defined annotations and metadata. Do not assume that an annotation
has an effect unless the active Resources and Reasoner services recognize it.

An annotation value may carry a complete observable as a semantic literal:

```kwv
@example(query = {{presence of hydrology:River}})
thing RiverMonitor
;
```

Descriptions should define the concept, state important boundaries, and avoid circular wording.
For community-governed worldviews, accompany difficult concepts with examples, counterexamples,
decision records, and semantic tests in the surrounding project documentation.

## 9. Authorities and external ontologies

Core OWL imports and authorities solve different problems:

- a **core ontology import** anchors foundational worldview concepts to an external OWL ontology;
- an **authority** validates identifiers from a potentially large external vocabulary when used.

Authority concepts appear in ordinary observable syntax with an uppercase namespace:

```text
IUPAC:H2O
GBIF:2877951
```

An authority adapter validates the identifier and aligns it with observational semantics. This
avoids loading millions of species, chemicals, administrative units, or other identities into
every Reasoner.

## 10. How `.kwv`, `.kim`, and `.kactor` work together

Consider a simplified flood application:

1. A `.kwv` ontology defines `hydrology:Flood`, `hydrology:FloodDepth`, applicable subjects, and
   relationships.
2. An [observable expression](OBSERVABLES.md) such as
   `hydrology:FloodDepth of earth:Region` states a query independently of any
   implementation.
3. A [k.IM model](KIM.md) states how that observable can be produced from data and model
   dependencies in a context.
4. Reasoner interprets the observable; Resolver selects and composes k.IM strategies; Runtime
   creates the observation in a digital twin.
5. A [k.Actors behavior](AGENTS.md) bound to a flood-management agent reacts when an observation
   crosses a threshold, sends a message, or requests another observation.

```text
worldview meaning (.kwv)
        |
        v
observable query
        |
        v
observation strategies (.kim)
        |
        v
digital-twin observations
        |
        v
reactive behavior (.kactor)
```

No language replaces the others. The ontology language defines shared vocabulary and logic; k.IM
connects that logic to ways of observing; k.Actors gives selected runtime agents behavior.

## 11. Authoring and review guidance

A worldview contribution should:

- declare one clear domain and a meaningful version;
- import only ontologies it semantically depends on;
- choose the observational type, then name a parent only if it adds a specialization or restriction;
- use `is` for specialization and `equals` only for equivalence; distinguish a declaration-local `inherits` restriction from `inherits … on attribution` on the same bearer;
- state applicability, relationship endpoints, and required dimensions explicitly;
- use disjoint or sealed partitions only when completeness and exclusivity are defensible;
- provide definitions with boundaries, examples, and counterexamples;
- preserve external identifiers through authorities instead of recreating large vocabularies;
- include migration guidance when deprecating or replacing stable concepts;
- test operational consequences in representative k.IM resolution workflows.

Review must cover both logical coherence and downstream effects. A syntactically small ontology
change can alter model matching, mediation, classification, or the identity of observations
already stored in digital twins.

## 12. Validation checklist

Before publishing a `.kwv` source, check at least:

- exactly one ontology preamble is present;
- `in domain` and `version` are present;
- ontology and import names use valid lowercase namespace syntax;
- concept names begin with an uppercase letter;
- every statement ends with a semicolon;
- imported and referenced ontologies are available;
- each concept has the correct observational type;
- local and qualified concept references resolve;
- each clause family occurs no more than once per concept;
- `links` appears only where relationship semantics make sense;
- `creates`, `affects`, `applies to`, and `requires` use compatible targets;
- disjoint children can actually be mutually exclusive;
- sealed partitions are complete;
- aliases are genuinely equivalent;
- core bindings and authority requirements can be resolved by active services.

Parser acceptance is only the first gate. Semantic consistency is established when the ontology is
adapted, loaded into the Reasoner, and checked with the rest of its worldview.

## 13. Running and evolution

The Resources service recognizes `.kwv` as the `WORLDVIEW` language and adapts a parsed ontology
to `KimOntology`. A worldview-providing Resources service distributes those assets to a Reasoner,
which loads them into its OWL-backed semantic model. The active worldview then governs observable
interpretation and strategy matching for scoped workflows.

The parser grammar is ahead of parts of the Java adaptation and validation layer. Notable examples
in the current implementation include incomplete adaptation of local `ConceptRef` values,
description clauses, and requirement clauses. Several semantic constraints described in grammar
comments—such as root exclusivity and sealed-partition completeness—also need stronger validators.
Therefore:

1. use `Worldview.xtext` for accepted source syntax;
2. use `KimOntology`, `KimConceptStatement`, and the syntax adapters for the portable parsed
   contract;
3. use `KimOntologyVisitor` and Reasoner loading for implemented semantic traversal;
4. prove important constructs with real `.kwv` parser/adaptation tests before relying on them;
5. treat older `namespace ...` worldview headers as pre-current syntax—the current grammar uses
   `ontology ...`.

When adding or completing a construct, update the grammar, syntax adapter, public API model,
visitor/validator, Reasoner translation, and real-file tests together. A clause is not operational
merely because the parser accepts it.


### Additive observational containment

**Containment here is an observational contract, not spatial enclosure or physical
parthood.** It declares which collective observation can realize an authored
container/type relationship. For example, `Region contains Stream` permits the
declared Stream collective, whose successful result may have zero members; it does
not assert that any Stream exists, lies inside a polygon, or covers the Region.
An unresolved or failed Stream discovery is not a successful empty result.

Declarations may use `contains <type>[, <type> ...]` or
`contained into <type>[, <type> ...]`, including nested concept definitions.
`thing Region contains earth:Stream;` and
`thing Stream contained into earth:Region;` illustrate the two directions; they
normalize to the same container-to-contained pair. These examples are alternatives,
not instructions to redeclare existing concepts. Existing reference-order and
namespace rules still apply.

`Child is Parent within Container` and nested `Child within Container` are shorthand
for the same container-to-child contract, while retaining structural inheritance.
They no longer supply `declaredInherent`; explicit native bearers use `of`.
The supported endpoint-family checks apply equally to the shorthand. In particular,
legacy quality-within-subject or process-within-subject declarations require explicit
migration rather than silent reinterpretation as an accepted containment relation.

The single canonical property is `odo:observationallyContains`. The declaration is
additive and has no individual-member existential obligation, exhaustive type bound,
inherency, physical-part, geometry, coverage or generic transitivity consequence.
See [the observable contract](OBSERVABLES.md#observational-containment-declarations)
for supported endpoint families, successful empty collectives, OWL serialization,
and the distinction between implemented declaration support and planned execution.
