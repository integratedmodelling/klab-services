# k.LAB domain ontology articulation context pack

This reference defines how to interpret k.LAB semantics and prepare reviewable domain
ontologies. Start with the [context-pack guide](README.md) for the semantic overview,
reading paths and MCP resource packaging. Sections 1–8 explain the concepts; Sections
9–14 specify proposal production and review. The proposal format remains version 1.3.

## Contents

- [Mission](#1-mission) and [governing stance](#2-governing-ontological-stance)
- [Semantic coordinates](#3-the-semantic-coordinate-system) and [observable taxonomy](#4-observable-taxonomy-and-decision-rules)
- [Predicates](#5-the-four-observable-refining-predicate-types), [operators](#6-unary-semantic-operators) and [composition](#7-combining-an-observable-predicates-and-specialization-clauses)
- [Inherency](#81-inherency-of), [containment](#82-observational-containment), [consequences](#83-consequences-after-observation-commits), [within](#84-within-conventions) and [observers](#85-observer-perspectives)
- [Articulation procedure](#9-extraction-and-articulation-procedure) and [proposal format](#10-required-proposal-format)
- [Syntax](#11-minimal-syntax-guidance), [validation](#12-validation-gates), [narrative](#13-required-final-narrative) and [agent instructions](#14-compact-instruction-to-the-analyzing-agent)

## 1. Mission

Use this pack to analyze authoritative literature for a domain of knowledge and propose a
community-reviewable articulation of that domain in k.LAB terms. The result is a **semantic
proposal**, not an automatic assertion of truth and not necessarily executable `.kwv` source.
It must be precise enough that a worldview author can review it, reconcile it with existing
ontologies, and eventually encode it.

The agent receives:

1. authoritative domain literature;
2. existing ontologies that provide relevant upper and neighboring concepts;
3. this context pack; and
4. a required target `tier` specifying the intended level of domain generality; and
5. optionally, prior proposals and community feedback.

For post-commit behavior, consult [consequence contracts](../docs/CONSEQUENCE_ENGINE.md)
and [capabilities and limits](../docs/CONSEQUENCE_ENGINE_STATUS.md).

The agent can consult the attached documentation and prior proposals to inform its analysis. It can browse the Web for additional information and inspiration. It can refer to the ODO-IM ontology in its OWL2 source format at https://raw.githubusercontent.com/integratedmodelling/odo-im/refs/heads/master/releases/0.1.0/odo.owl

The agent must return a self-consistent, provenance-rich corpus that:

- identifies all domain-relevant observables and predicates supported by the literature;
- assigns each proposal an ODO-IM category, dependence arity, and structural or functional
  perspective;
- keeps every target concept at the requested tier and exposes its valid ancestry to the required
  upper or Tier-1 ontology context;
- records the declaration keyword's implicit ODO-IM inheritance and adds an explicit upper/domain
  parent only when genuine additional specialization is intended;
- explains both the concept and why it was extracted;
- distinguishes explicit source claims from interpretation and modeling choice;
- maximizes orthogonality, so each atomic concept expresses one clear conceptual dimension that
  can vary as independently as the domain permits;
- admits no internally ambiguous concept as review-ready: ambiguous candidates must be split,
  explicitly qualified, or retained as unresolved alternatives;
- orders concepts by semantic dependency; and
- preserves stable identifiers and feedback records across successive review rounds.

Do not confuse the three layers:

- a **worldview concept** defines shared meaning;
- a **Description/model** supplies a strategy for observing that meaning in context; and
- an **observation/Resource** is contextualized information produced by such a strategy.

This pack concerns the first layer. Dataset fields, methods, equations, algorithms, measurement
protocols, and software are evidence about concepts or candidate Descriptions; they are not
automatically worldview concepts.

## 2. Governing ontological stance

ODO-IM is an ontology of scientific observations and their descriptions. It is
phenomenological, descriptive, and linguistic: scientific products result from observations
made from perspectives, at scales, and in contexts. It does not claim that its categories are
the final metaphysical inventory of the world.

Apply these commitments throughout the analysis:

1. **Worldview remains coherent.** The worldview is a distributed but coherent corpus of ontologies that import each other and include a tier system, documented later. You are contributing to one ontology in the context of others; domain conceptual boundaries matter deeply when structuring the worldview. Your domain will import those most generic ones that are relevant to it, and these should be supplied as additional context to the request, but may themselves be in flux or incomplete. According to availability, the .kwv source, the YAML community process output, or both will be supplied for the imported domains. Only the root domain of the worldview can access ODO-IM concepts directly.
2. **Observable is not observation.** An Observable is an abstract, reusable meaning that may
   be observed. An observation is contextualized semantic content produced for an observer in a
   spatial, temporal, and semantic frame.
3. **Observability is mediated.** Direct perception is not privileged over instruments, data,
   models, or other scientific artifacts. What matters is an explicit, defensible description
   of what is being observed.
4. **Perspective has priority.** The same subject matter may be viewed structurally, with a
   continuant-like substantial as focus, or functionally, with an occurrent-like event as focus.
   Category attribution is therefore about the entity *qua observable in the proposed context*,
   not an unconditional metaphysical verdict.
5. **Context is indispensable.** Observables live in relation to other observables. Dependence,
   bearer, participants, endpoints, realm, scale, and observation context must be made explicit
   whenever the source supports them.
6. **Meaning is community-governed.** Domain distinctions are negotiated scientific concepts.
   Record ambiguity and alternatives instead of silently resolving genuine disagreement.
7. **Concepts are operational commitments.** Type, parentage, predicate applicability, inherency,
   endpoints, and clauses affect reasoning and model matching; they are not decorative labels.
8. **Parser acceptance is not semantic validity.** Candidate syntax remains provisional until
   references resolve and the active worldview, validators, Reasoner, adapters, and representative
   workflows accept it.
9. **Internal unambiguity is a hard gate.** A proposed concept must have one stable interpretation
   in the corpus. Polysemous source terms may motivate several separately named concepts, but no
   accepted concept may silently combine their senses. If ambiguity cannot be resolved from
   evidence and scope, keep alternatives open instead of selecting a vague compromise.
10. **Maximize conceptual orthogonality.** Subject to source faithfulness, concepts should encode
   independent semantic axes with the least possible overlap. Prefer composition of an observable,
   predicates, clauses, and operators over atomic concepts that bundle several dimensions. The
   ontology's value increases when each dimension is clear, discriminable, and independently
   reusable.
11. **Separate abstractness from category constraints.** An explicitly abstract concept cannot
    be instantiated directly; a concrete specialization does not inherit that declaration flag.
    Abstract identity roots used in `requires identity` are categories, not automatic causes of
    dependent abstractness. They still require positive bearer evidence. Do not generalize this
    exception to ordinary explicit abstract concepts or treat every abstract predicate identically:
    classifiers and concrete identity fulfillment have separate contracts. Follow
    [observable status](../docs/OBSERVABLES.md#71-declared-status) and
    [identity requirements](../docs/IDENTITY_REQUIREMENTS.md).

## 3. The semantic coordinate system

Classify every candidate along separate coordinates. Never substitute one coordinate for another.

### 3.1 Structural versus functional perspective

The structural/functional distinction identifies the observation's guiding focus:

| Perspective | Guiding independent observable | Dependent observable | Relational observable |
| --- | --- | --- | --- |
| Structural / continuant-like | substantial (`thing` or `agent`) | quality | structural relationship or bond |
| Functional / occurrent-like | event | process | functional relationship or bond |

Structural means the observation is organized around something enduring that bears qualities.
Functional means it is organized around a bounded occurrence and the ongoing processes composing
or producing change within it. This distinction is perspectival. An event can be dependent on
participants in a structurally framed analysis, while participants can be analyzed through their
involvement in an event under a functional framing.

### 3.2 Dependence and arity

Arity counts how many other observables are constitutively required for the candidate to be
observable in the chosen perspective. It is not grammatical argument count, database cardinality,
or the number of entities mentioned in a sentence.

| Dependence class | Arity | Structural expression | Functional expression | Required question |
| --- |------:| --- | --- | --- |
| Independent / bounded |   `0` | substantial: subject or agent | event | Can it establish the guiding identity and boundary of an observation? |
| Dependent |   `1` | quality inhering in a bearer | process composing an event or involving participants | What must bear, undergo, or frame it? |
| Relational |   `2` | structural relationship | functional relationship | What are the typed source and target? |

Use the labels `independent`, `dependent`, and `relational` for these arity classes in the
intermediate representation. The structural member of the independent class is a substantial;
its functional counterpart is an event, which is not a substantial. A quality can require more
than one reference—for example, a ratio
requires compatible quantities—but remains a dependent observable rather than a relationship.
A process may also have several participants while remaining a process.

### 3.3 Boundedness and countability

A countable is a whole with an identity principle and spatial, temporal, or conceptual boundaries;
it supports the question “how many?”. Substantials, events, and relationships are countables.
Processes are open-ended courses of change, not bounded event tokens. Qualities characterize or
measure something else. Configurations are recognized emergent patterns.

Do not infer `thing` merely because a noun is grammatically countable, or `process` merely because
a word is a gerund. Determine the observational commitment described by the source.

### 3.4 Maximum orthogonality and internal unambiguity

Treat **internal unambiguity** as non-negotiable and **maximum orthogonality** as the principal
optimization criterion among otherwise source-faithful articulations.

Orthogonality does not mean that concepts have no logical relationships. A child necessarily
overlaps its parent, a quality depends on its bearer, and a derived observable depends on its
operand. The criterion applies to the *dimensions encoded as distinct concepts*: siblings and
cross-cutting predicates should not duplicate, partially conceal, or obligatorily bundle each
other's meaning.

Apply these tests to every candidate and to every potentially overlapping pair:

1. **Single-meaning test:** Can the concept be defined with one interpretation, stable scope, and
   one primary observational category? If not, split or defer it.
2. **Discrimination test:** Can a reviewer decide whether an instance falls inside or outside the
   concept using its definition, examples, and counterexamples? If not, sharpen its boundaries.
3. **Independent-variation test:** For two proposed dimensions A and B, can A vary while B remains
   fixed, and can B vary while A remains fixed? If both are possible, they are plausibly
   orthogonal. If neither is possible, investigate identity, derivation, or redundancy. If only
   one is possible, investigate specialization or dependence.
4. **Compositionality test:** Is the candidate merely an existing observable plus an identity,
   realm, attribute, role, clause, context, or unary derivation? If so, represent the composition
   rather than minting an opaque atomic concept—unless the articulated meaning is sufficiently
   central and recurrent in the domain to deserve a stable jargon term. In that case, keep the
   full expression visible and require `equals`-versus-`is` review as described in section 7.5.
5. **Non-redundancy test:** Does another concept already have the same intension or extension at
   the intended scale? Reuse or align it; naming differences alone do not create independence.
6. **Category-stability test:** Does one reading require different observable categories, arities,
   bearers, or relationship direction than another? If so, the candidate is internally ambiguous
   and must not pass review as one concept.

The acceptable relations between a pair are `orthogonal`, `taxonomic`, `dependent`, `derived`, or
`compositional`. `partially_overlapping`, `redundant`, and `conflicting` require a recorded action
before the corpus can be accepted. That action may split, merge, specialize, qualify, replace with
composition, or defer the affected candidates.

Do not optimize apparent orthogonality by inventing distinctions absent from the domain evidence.
The priority order is: reject internal ambiguity; preserve evidence and domain meaning; maximize
orthogonality; then maximize coverage. A smaller set of clear independent dimensions is more
valuable than a comprehensive but entangled vocabulary.

### 3.5 Generality tiers and mandatory ontology context

Every request specifies one positive integer `tier`. The tier constrains how far toward general
domain meaning the proposed conceptualization should reach. It is not a confidence score, review
status, implementation stage, source rank, or measure of concept importance.

| Requested tier | Intended scope | Required ancestry | Intended community |
| ---: | --- | --- | --- |
| `1` | The first ontology layer that describes the domain itself | Foundational ODO-IM ancestry established by each declaration keyword; optional explicit specialization of other upper concepts that do **not** describe the same domain | The broad domain community and users of more specialized tiers |
| `2` | A specialist articulation within the Tier-1 domain | Every new domain concept must specialize, directly or transitively, a Tier-1 domain concept | A specialist community within the domain |
| `N > 2` | A progressively narrower specialist articulation | Every new domain concept must specialize a Tier-1 concept through the available intervening tier structure | A correspondingly narrower specialist community |

Apply these rules:

1. **Tier 1 is the domain gateway.** Its concepts receive their foundational ODO-IM ancestry from
   their declaration keywords. An explicit `is` parent is added only when a genuine narrower
   specialization of another upper concept is intended; that parent's ontology must be more
   general or describe another domain. Tier 1 should articulate the clearest, most reusable
   conceptual dimensions shared across the domain, leaving specialist distinctions to lower tiers.
2. **Tier 2 and below are domain specializations.** Every proposed specialist concept must have a
   traceable `is` path to at least one Tier-1 domain concept. It may specialize Tier 1 directly or
   through Tier 2, Tier 3, and so on when those intermediate ontologies exist.
3. **Tier-1 context is mandatory for every request with `tier >= 2`.** The request must include the
   authoritative Tier-1 ontology or ontologies for the domain, with the dependencies needed to
   interpret them. Relevant intervening tiers must also be supplied whenever the proposal is
   expected to specialize them.
4. **Verify the context before extraction.** If a Tier-2+ request lacks Tier-1 context, do not
   invent the missing foundation or present the corpus as valid. Report `missing_tier_1_context`
   and stop ontology articulation until the required context is supplied. Literature extraction
   may be retained as provisional evidence, but category alignment and final concepts remain
   blocked.
5. **Stay at the requested generality.** A Tier-1 proposal must not absorb terminology useful only
   to a specialist community. A Tier-2+ proposal must not redescribe or duplicate Tier-1 concepts;
   it should reuse them and articulate only the requested specialization layer.
6. **Do not confuse reuse with output.** Upper and Tier-1 concepts included as context belong in
   dependencies and alignments, not in the target concept list, unless the request explicitly asks
   for a revision of those concepts.
7. **Record upstream gaps without silently repairing them.** If specialist evidence requires a
   missing or ambiguous Tier-1 concept, emit an `upstream_gap` with the evidence and required
   community decision. Do not create a Tier-1 concept inside a Tier-2+ proposal.
8. **Validate every ancestry claim.** Merely referencing a Tier-1 ontology is insufficient; every
   proposed lower-tier concept must expose its direct parent and complete path to a Tier-1 root.

Tier constrains generality, while orthogonality constrains conceptual quality. A lower-tier concept
may be highly specialized and still must encode one unambiguous, maximally independent dimension.

## 4. Observable taxonomy and decision rules

### 4.1 `thing`: non-agentive substantial

A `thing` is a non-agentive, continuant-like substantial that endures through time, has unity and
boundaries, and can bear qualities. It can establish the structural context for observations.
Examples include an organism, mountain, lake, machine, organization, or region when treated as a
bounded subject.

Propose `thing` when the literature treats instances as identifiable wholes and does not require
agency for their identity. State the proposed identity and unity criterion: what makes one
instance the same instance, and what separates one instance from another? If these are unclear,
flag the proposal rather than substituting a vague container noun.

In older ODO-IM prose this category may be called a **subject**. In current worldview syntax,
`thing` is the declaration keyword for a non-agentive substantial.

### 4.2 `agent`: agentive substantial

An `agent` is a substantial characterized by agency. Yet does not necessarily need the ontologicaly identity of a living being: for example, it could represent groups such as institutions. Agency is stronger than being grammatically
the actor in a sentence and should be supported by capacities such as intention, response,
interaction, decision, or autonomous action.

The language can qualify agents as:

- `deliberative agent`: capable of goal-oriented deliberation;
- `interactive agent`: capable of interaction with other agents or observations; or
- `reactive agent`: responds to conditions or events.

The grammar also accepts unqualified `agent`, but a concrete proposal should select a qualifier
when the evidence supports it. Do not classify a force, mechanism, algorithm, institution, or
instrument as an agent solely because prose says it “acts”; distinguish metaphor, causal agency,
legal/institutional agency, and modeled autonomous behavior in the rationale.

### 4.3 `event`: bounded functional independent

An `event` is a bounded occurrence with temporal identity. It has a cognitively relevant beginning
and end, involves participating substantials, and is made of or realized through processes. Event
concepts are reusable scripts or patterns; contextualization produces event instances. Processes can be inherent to events the same way that qualities are inherent to subjects.

Propose `event` when the source treats an occurrence as a recognizable whole that can happen,
recur, be counted, and be delimited. Record boundary criteria, participants, and composing
processes where available. Wildfire, birth, conference, and storm episodes illustrate this form.

### 4.4 `process`: open-ended dependent occurrent

A `process` is an ongoing, temporally extended course of interaction or change. It is homogeneous
or open-ended at the chosen description level and is understood dynamically while it occurs.
Processes compose or make events and may create countables or qualities, affect qualities, or
confer attributes and roles.

Propose `process` when the scientific interest is the ongoing mechanism, flow, transformation, or
state of change rather than a bounded episode. Record the event, context, or participants on which
it depends. Use an event instead if start/end boundaries and identity as a whole are essential.

For a process, `requires identity` constrains its effective bearer. Native process identities
remain on the process; do not transfer them to the bearer or borrow its identity for an affected
quality. A proved effect relation can preserve an affected quality's independent bearer, whose
own obligations must still be met.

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

### 4.5 `relationship` and `bond`: binary dependent countables

A relationship directionally connects a source substantial to a target substantial and has
dependence arity `2`. Its endpoints are part of its meaning and must be proposed explicitly.

- A **structural relationship** presents a stable/static connection. It may support the emergence
  of a relator substantial or configuration, such as a road connecting cities or parenthood
  contributing to a family.
- A **functional relationship** presents interaction or dynamic involvement. It may engender an
  event composed of processes, such as use or service interactions.

Current syntax supports `functional relationship`, `structural relationship`, and corresponding
`bond` declarations. Use `bond` only when the relation has no direction and a specific source and target are not discernible; do not invent a distinction
from wording alone. Although the grammar accepts an unqualified relationship or bond, concrete
proposals should choose structural or functional whenever defensible.

In `relationship`, direction matters. “A supplies B” is not interchangeable with “B is supplied by A” in a source/
target declaration. If the literature is unambiguously non-directional, use a `bond`; if contradictory or confused, say so in the rationale and verify how the
active worldview represents symmetry; do not fabricate two directed concepts without need.

### 4.6 Quality: dependent state or characteristic

A quality inheres in or characterizes another observable. It cannot be observed without a bearer,
reference, or other dependency. Always identify the candidate bearer types and what kind of value
an observation would produce. The bearer does not need to be in the proposed structure; if not, though, it should be part of an upper-level, less specific ontology.

Use the complete declared/inherited bearer, including description-derived bounds. For a quality,
an inherited identity requirement targets that bearer, not the quality itself. A permitted
application type supplies no identity evidence by itself; record how the bearer proves it.

#### Contextual quality and extent

Spatial, temporal, and other contextual dimensions provide an observation's scale, granularity,
and extent. Worldview syntax includes `extent` for these concepts. Do not mistake a spatial realm
predicate such as Atmospheric for spatial extent, or a bounded geographical subject such as a
watershed for the abstract spatial dimension used to locate it.

#### Presence

Presence is a boolean-like quality expressing whether or where a countable is present. Prefer a
derived `presence of X` observable over inventing a new domain quality when the intended meaning
is exactly existence/presence of an existing countable.

#### Enumerable quality and `class`

An enumerable quality takes conceptual values from a declared classification space. Worldview
syntax uses `class` for this kind of quality. Examples include land-cover class or soil type. Its
values are concepts, not arbitrary strings.

An **identity predicate** such as a species or material identity is not itself an observable
quality. Apply `type of` to reify an identity/trait taxonomy as an observable enumerable quality:

```observable
type of biology:Tree;
```

The derived observable asks for the classifying identity of the subject in context. In a proposal,
keep the identity taxonomy and the derived `type of` quality distinct and link them explicitly.
Do not declare every “type of X” phrase in literature as an identity; sometimes the text names an
enumerable quality, and sometimes it merely introduces a subclass taxonomy.

#### Quantifiable quality

A quantifiable quality receives a numeric value under a quantification Description. The generic
keywords are `quantity` and physical-property keywords such as `volume`, `mass`, `temperature`,
and `velocity`.

Physical properties will be attributed a unit of measurement. In doubt, a quality that does not admit a unit cannot be a physical property. Classify physical properties as:

- **extensive** when aggregation over support is meaningful and value depends on the extent or
  amount of the bearer; or
- **intensive** when simple summation across support is not meaningful.

The active ontology-language contract is operationally authoritative for keyword classification.
It classifies `amount`, `area`, `duration`, `length`, `mass`, `money`, `volume`, and `weight` as
extensive; and `acceleration`, `angle`, `charge`, `electric-potential`, `energy`, `entropy`,
`pressure`, `priority`, `resistance`, `resistivity`, `temperature`, `velocity`, and `viscosity` as
intensive. Domain science may require more specialized quality and mediation rules; explain any
apparent mismatch rather than changing the base category silently.

Other important quantifiable qualities are:

- probability, including presence probability;
- relative quantities, including ratios and proportions that depend on compatible qualities;
- uncertainty, which qualifies partial information about a state or result;
- numerosity, derived by counting countables;
- priority, a numeric monotonic ranking; and
- value, assigned by a subject or agent according to criteria, including monetary value and
  non-monetary preference.

Use `ordering` for a conceptual ordering or discretization of a quality, and `priority` for the
specific quantifiable ranking property. Use `subjective` only when interpretation genuinely
depends on an observer or perspective, and state whose perspective and by which criteria.

### 4.7 `configuration`: recognized emergent pattern

A configuration is an observer-dependent arrangement or system recognized from other
observations, commonly qualities and relationships. It is not merely a collection, a context
subject, or a relationship. In ODO-IM it is contextualized through detection.

Propose a configuration only when the literature identifies a pattern whose organization is the
object of interest—for example, a social network emerging from social connections. List the
observables from which it emerges and the detection or recognition criteria if the literature
provides them. Current worldview syntax permits `configuration` declarations and `emerges from`
clauses, but operational support must still be validated.

### 4.8 Contextualization: the operational consequence of meaning

**Contextualization** is the observation process through which a reusable
observable becomes an observation for an observer in a spatial, temporal, and
semantic frame. It includes creating and explaining entities, attributing
predicates, assigning quality values, and evolving processes. Observation need
not mean direct perception or measurement: resources and models can mediate it.
Keep three questions separate: *what does the observable mean?*, *what kind of
activity realizes that meaning?*, and *which method can perform that activity
here?* The ontology constrains the first two; a Description/model supplies the
method, whose applicability depends on context.

The primary activity is classified by
[`Contextualization.java`](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/knowledge/Contextualization.java),
following ODO-IM's Description categories. Use its case definitions as the
semantic contract below. The full composed observable, its inherency, and its
collective status matter; do not assign one immutable activity to every lexical
domain term. Examples are conceptual or illustrative, subject to supplied
worldview declarations and validation.

| Semantic coordinates of the request | Contextualization | Required interpretation and contextual commitments | Illustrative domain question |
|---|---|---|---|
| Collective countable substantial: subject, agent, or event | `INSTANTIATION` | Create zero or more instances; resolve each through `ACKNOWLEDGEMENT`. Identify instance boundaries and context. | Which trees occur here? Which flood episodes occurred during this interval? |
| Individual substantial, including a relationship | `ACKNOWLEDGEMENT` | Explain the individual observation according to its semantics. | What contextual information realizes this identified flood episode? |
| Collective relationship or bond | `CONNECTION` | Observe endpoints and instantiate connections; acknowledge each connection. Preserve direction for relationships and non-directionality for bonds. | Which cities are connected by roads? |
| Detected emergent configuration | `DETECTION` | Contextualize a configuration submitted by the semantic engine after detecting its existence. Quality-based configurations are local to the quality-bearing observation; relationship-based ones are global to the digital twin and may evolve under the same observer. | What road network emerges from these connections? |
| Process: dependent occurrent | `SIMULATION` | Resolve without initialization before computation; merge its schedule with the digital twin and contextualize at relevant time transitions. | How does evapotranspiration evolve? |
| Measurable physical quality | `MEASURE` | Produce a physical quantity with a Unit providing the scale; identify bearer and intensive/extensive semantics. | What is the air temperature, in degrees Celsius? |
| Numeric quality other than measurement or value | `QUANTIFICATION` | Produce a number without a Unit, possibly with a range or proxy scale. | How many trees are present (`count of`)? What is the probability of flooding? |
| Value or monetary value quality | `VALUATION` | Produce absolute or relative value with a Currency, which may be a monetary unit or bounded rank. Identify valuation perspective and reference where applicable. | What is the monetary property value or non-monetary preference value? |
| Categorical quality / `type of` reification | `CATEGORIZATION` | Produce a concept consistent with the declared value space; keep that quality distinct from the predicate it reifies. | What is the type of this tree? |
| Presence quality | `VERIFICATION` | Produce presence/absence of a substantial; process presence is shorthand for presence of any event subsuming it. | Is a tree present here? |
| Predicate with distributed substantial inherence (`P of each S`), abstract or concrete | `CLASSIFICATION` | Attribute the concrete predicate itself or a concrete specialization and trigger `CHARACTERIZATION` after each successful resolution. | Resolve an abstract species predicate for each tree. |
| Abstract or concrete predicate with individual substantial inherence (`P of S`) | `CHARACTERIZATION` | Explain that predicate within the observation: `PREDICATE of SUBSTANTIAL`. | Explain the deciduous trait attributed to this tree. |
| Concrete trait or role attributed to a quality | `TRANSFORMATION` | Transform the quality to express the predicate: `PREDICATE of QUALITY`. | Express a numeric quality under a normalization trait defined by the worldview. |
| Non-functional, abstract, or inconsistent observable unable to produce an observation | `VOID` | No productive observation activity. Preserve useful abstract ontology concepts, but do not present them as directly executable requests. | A bare predicate with no inherent observable. |

#### Collective activities and contextual availability

The enum marks only `INSTANTIATION`, `CONNECTION`, and `CLASSIFICATION` as
collective. Here collective means creating zero or more target observations or
predicate attributions, not merely handling a raster, a list, or many time
steps. An activity is not complete until its results are resolved. The required
follow-ups (`ACKNOWLEDGEMENT` for instances/connections; `CHARACTERIZATION` for
classifications) are implementation responsibilities, not observation strategies
to be invented in an ontology proposal.

For `PREDICATE of each SUBSTANTIAL`, resolve the collective substantials
before classification. Without `each`, characterize the predicate within the inherent substantial. Attribution enriches their semantics without switching
cohorts; an individual identity may support new cohorts collecting its bearers.
Connection uses the analogous collective/existing-instance distinction for
connected substantials. State whether a domain example requires discovering
instances or can operate on those already contextualized.

#### Classifier-dependent model inputs

Automatic INIT continuation supports one deferred quality dependency with direct ATTRIBUTE
occurrences on one explicit native domain. Independent factors produce independent branch
bindings; their Cartesian product is not an implicit correlated or zipped relation. Required
classifier prerequisites must succeed, and characterization `NO_MODEL` is an explicit outcome.
Ordinary precomputed Tier-0 alternatives precede automatic discovery.

Graph-reading contextualizers consume dependency families and their inputs while preserving
each generated quality's native bearer. Any aggregation is authored computation, not a semantic
side effect. Successful empty closure differs from failed discovery or an optional generated
`NO_MODEL`. Shared binding, general multi-domain expansion and persistent invalidation are
unsupported. See [dependency families](../docs/CLASSIFIER_DEPENDENCY_FAMILIES.md),
[multiple factors](../docs/CLASSIFIER_CARTESIAN_RECOVERY.md) and
[native persistence contracts](../docs/CLASSIFIER_NATIVE_ROOT_RECOVERY.md).

#### Use activity distinctions to test conceptual boundaries

For one domain, compare *flood episodes* (`INSTANTIATION`), *one identified flood*
(`ACKNOWLEDGEMENT`), *water movement* (`SIMULATION`), *water depth* (`MEASURE`),
*flood probability* (`QUANTIFICATION`), *flood presence* (`VERIFICATION`), and
*flood damage value* (`VALUATION`, if articulated as a value quality). Related
subject matter does not make these equivalent meanings. Conversely, two
different meanings can require the same activity; contextualization type alone
does not prove semantic equivalence or orthogonality.

Distinguish a concept-valued quality (`CATEGORIZATION`) from adding a predicate
to a substantial's semantics (`CLASSIFICATION`) and explaining that predicate
(`CHARACTERIZATION`). Distinguish `PREDICATE of QUALITY` (`TRANSFORMATION`) from
measuring an already predicate-qualified quality. Do not infer these activities
from everyday words such as “classification,” “transformation,” or “simulation”
in a paper: a machine-learning classifier may implement a categorical quality,
and a numerical simulation may supply a measured physical quality.

For each representative composed request, explain the expected activity, its
bearer/endpoints/context, result kind, and any collective-to-singular follow-up
in the existing rationale or accompanying narrative. Include an alternative
formulation when changing the semantic head or collective status changes the
activity. This is an analysis requirement, not a new proposal-schema field or
a demand to supply executable models for every concept.

#### Semantic contract versus current dispatch

`forSemantics(KimConcept)` maps predicates without inherency to `VOID`, predicates
inherent to qualities to `TRANSFORMATION`, and predicates inherent to substantials according
to inherence: `of each` selects classification; `of` selects characterization.
Abstractness constrains permissible attributions, not the activity. Classification changes
existing/new members' semantics without creating a classification-result observation or changing
their identity/cohort. Runtime then attempts concrete characterization per member; no explanatory
model is a valid outcome. Member resolution is part of the Tier-0 classification strategy.
Collective classification dependencies execute as semantic-update Dataflow nodes, followed by
Runtime-owned individual characterization. Classifier and characterizer models are not interchangeable. See [the resolution contract](../docs/RESOLUTION.md#semantic-update-contextualizations).

When analysing a domain, distinguish existence, attribution and explanation. An acknowledged
substantial need not have an explanatory model. A classified substantial retains its identity,
geometry and cohort membership while gaining a concrete trait or role; it is not a new observation
of the predicate directive. Characterization explains that attribution inside the member. Missing
explanation is a successful no-model outcome, whereas failed computation or inconsistent semantics
is an error. The classifier's concrete result must equal or specialize the requested predicate;
semantic closure excludes all unsatisfiable classes, including named classes equivalent to OWL
Nothing. Optional model dependencies can permit no attribution, but never an inconsistent one.
These distinctions belong in the domain's conceptual design independently of model availability. Characterization
models may explain exact or subsumed predicates independently of abstractness. Semantic distance
is a general ranking criterion for all observable heads and clauses; configured higher-priority
criteria, such as lexical scope, still apply. Predicate heads admit broader model heads; other
observable heads retain the equality requirement.
Model source admission and executable dependency eligibility precede distance ranking.
Authoring templates may defer obligations, but executable admission must discharge them for
the bound modeled observation and carry the accepted knowledge revision through ranking.
Nonnegative distance, reflexivity, or a matching activity enum is not proof of eligibility.
See [model dependency validation](../docs/MODEL_DEPENDENCY_VALIDATION.md).
The general type dispatch checks class, presence, physical intensive/extensive
quality, value, generic quality, relationship, configuration, process, countable,
and nothing, in that order; it is not a complete abstractness or consistency
validator. Do not treat a returned enum as proof of executable support or
silently redefine the semantic categories to match these implementation limits.
Keep semantic justification, parser/Reasoner validation, and runtime validation
separate in proposal reports.

## 5. The four observable-refining predicate types

Predicates specialize an observable's meaning but normally cannot be directly supported as
stand-alone observations. Keep four predicate dimensions distinct: **attribute, identity, role,
and realm**. ODO-IM additionally calls `domain` an epistemic predicate; in the worldview language
it is primarily an organizing concept for locating ontologies and assigning disciplinary scope,
not one of the four ordinary dimensions attached to an individual observable in this pack.

### 5.1 `attribute`

An attribute is an accidental descriptive predicate: the bearer can gain or lose it without
becoming a different kind of thing. Attributes cover:

- capabilities or dispositions, such as reproductive or pervious;
- states or phases, such as pollinated, irrigated, or adult; and
- non-quantitative subjective orderings, such as mild, severe, or damaged.

Use an attribute only when the term refines a bearer rather than naming an independently
observable quality. “Hot” may be an attributed ordering, while temperature is a quantifiable
quality. State applicability. Mark an attribute `deniable` only when meaningful explicit
negation exists; use `deniable as` when the worldview defines a named opposite. `rescaling`
attributes are language-supported but should not be proposed without an established semantic
need and validation.

### 5.2 `identity`

An identity is a classificatory predicate whose instances share a principle of identity or an
epistemically important kind. Identity taxonomies may summarize many morphological, functional,
or behavioral characteristics: species, substances, rock kinds, and artifact types are common
examples.

Identity is not the same as:

- the individuality of a contextualized token;
- a parent observable declared with `is`;
- a temporary role;
- a measured class quality; or
- a loose topical label.

Use `individual identity` only for a predicate intended to identify a unique individual entity.
Use an authority such as `IUPAC:...` or `GBIF:...` when an external terminology owns a large
identifier space. Preserve the external identifier and proposed alignment instead of copying the
whole authority taxonomy into the worldview.

When an identity must become an observation result, derive the enumerable quality with `type of`.
The base identity remains a predicate; the derived class is the observable.

For dependent qualities and processes, identity requirements constrain the effective bearer.
Preserve OR within a boolean clause and AND across independent inherited clauses. Require full
entailment: bearer evidence `(A or C)` does not prove `(A or B)` merely because A overlaps.
An AND filler needs one suitable identity witness; do not merge unrelated existential witnesses.
Abstract category roots may be satisfied by proved category evidence without instantiating an
abstract identity object. Concrete identifying values and authority admission remain separate.
Missing evidence is unresolved, not proof of incompatibility or permission to drop the requirement.
See [the normative contract](../docs/IDENTITY_REQUIREMENTS.md).

### 5.3 `role`

A role is an externally grounded, contingent characterization played in a specific context. A
bearer can play several roles simultaneously and can cease playing one without changing its
identity. Pollinator, supplier, beneficiary, patient, or regulator may be roles depending on the
domain analysis.

In general, roles are contextual and therefore should not be attributed to the observables as part of a semantic analysis of the domain. Rather, the possible roles that pertain to the domain should be articulated along with their applicable observables and implications.

State:

- which observable types can play the role (`applies to`);
- the context that makes the role hold;
- any related process, event, relationship, or counterpart role;
- which processes or relationships `confer` the role, and which configurations `imply` it;
- whether the literature treats the term as a role or as an identity across all contexts.

Do not turn every participant label into a role. If it is only a local argument name in one method,
retain it in evidence or Description analysis rather than promoting it to the worldview.

### 5.4 `realm`

A realm requires the bearer to be within that realm, spatially or conceptually. It is not a mere
attribute-like qualification. On a dependent observable it constrains the effective bearer; on a
substantial it constrains that substantial. It is not a coordinate, extent, bounded region subject,
or disciplinary domain.

Computation from, reference to, provenance in, or causal dependence upon a realm does not prove
within-realm membership. Elevation computed from crustal measurements does not establish that
its Region bearer is within the Crust. State the source relationship independently.

State applicability and distinguish:

- `AtmosphericTemperature`: temperature refined by an atmospheric realm;
- `temperature of earth:Atmosphere`: a quality inhering in an atmosphere subject; and
- an atmospheric spatial extent.

These may be related but they are not automatically equivalent. Current predicate qualification,
applicability and hierarchy checks do not establish complete runtime containment enforcement.
Record that gap rather than claiming the normative contract is fully implemented. See
[realm containment](../docs/ONTOLOGY_LANGUAGE.md#531-realm-containment-contract).

### 5.5 `domain`: organizing epistemic concept

A domain assigns concepts or an ontology to a disciplinary perspective, such as geography or
ecology. Domains and identities are recursively taxonomic and carry explanatory/inferential value,
but `domain` should normally organize the corpus and ontology preamble rather than modify each
candidate observable. Record cross-domain concepts and competing domain placements explicitly.

## 6. Unary semantic operators

Unary operators derive a new observable meaning from an existing operand. They are not string
macros, synonyms, or arbitrary mathematical functions. Before proposing one, verify the operand's
semantic category and explain the new observable's dependence and bearer/context.

| Form | Required operand | Resulting intent | Engagement rule |
| --- | --- | --- | --- |
| `presence of X` | countable | presence quality | Use for whether/where X exists; do not duplicate it as a named boolean quality without domain reason. |
| `count of X` | countable | numerosity quality | Counts instances in context; do not use for amount, mass, or other continuous quantity. |
| `occurrence of X` | event or process expression accepted by the active worldview | occurrence quality | Distinguish occurrence evidence from the occurrence itself. Current API typing is narrower than the user-facing description, so validate this derivation before relying on it. |
| `distance to X` / `distance from X` | geolocatable countable | distance quality | Direction and reference must be meaningful in context. |
| `probability of X` | event | probability quality | Probability concerns occurrence of a possible event; avoid treating confidence or uncertainty as probability. |
| `uncertainty of X` | quality | uncertainty quality | Identifies uncertainty attached to another observed quality or result. |
| `magnitude of X` | quantifiable | magnitude quality | Use when magnitude is the intended representation, not as a generic numeric conversion. |
| `level of X` | quantifiable | ordered class quality | Produces an ordering/discretization; define level categories or thresholds separately. |
| `type of X` | identity/trait predicate | enumerable class quality | Reifies a classification space as an observable result; retain the source identity taxonomy. |
| `change in X` | quality | process | Open-ended change in a quality. Identify bearer and temporal context. |
| `changed X [from A to B]` | quality or classified predicate (implicit `type of`); endpoints require categorical values | event | An occurrence of change in X. Supply both categorical endpoints together; each must specialize the classified predicate. The specialized event is a subclass of `changed X`. |
| `change rate of X` | quality | rate quality | Requires a temporal reference and a quality for which rate is meaningful. |
| `proportion X in Y` | trait or quantifiable | relative quantity | `Y` is the whole/reference; current syntax has no `of` after `proportion`. |
| `percentage X in Y` | trait or quantifiable | percentage quality | Same semantics as proportion with percentage representation. |
| `ratio of X to Y` | compatible quantifiables | ratio quality | Both operands are required and dimensional compatibility must be justified. |
| `value of X [over Y]` | observable/configuration | value quality | State valuing subject/agent, criteria, and optional comparison/beneficiary. |
| `monetary value of X [over Y]` | observable/configuration | monetary value quality | State currency/trading system, reference year where represented, agent, and criteria. |
| `not X` | deniable attribute | negated predicate | Valid only when the worldview declares the attribute deniable; absence of evidence is not negation. |

For `changed`, the generic form accepts any quality, including a numerical one:
`changed climate:AirTemperature`. Categorical specialization uses, for example,
`changed ecology:LandCover from ecology:Forest to ecology:UrbanArea`,
where Forest and UrbanArea specialize the LandCover predicate. `type of LandCover`
is implicit: authors name the predicate directly, and the explicit `changed (type of
LandCover)` form denotes the same event. Endpoints are concepts in that classification
space, not literal values or numeric thresholds. The implicit categorical quality is
the target to be observed during indirect resolution; its observation strategies remain
to be defined. Constructing the event concept does not execute those strategies. Requesting
the specialized event also creates `changed ecology:LandCover` if needed,
in the same synchronized construction. Repeated requests reuse the event types;
reversing endpoints denotes a different transition. OWL preserves the target quality
and bearer context on the generic event and directed `odo:changedFrom` and
`odo:changedTo` restrictions on its specialization. An event concept does not assert
that a transition has occurred. See [the observable contract](../docs/OBSERVABLES.md#44-explicit-change).

Additional rules:

1. Reuse a canonical derived expression instead of declaring an equivalent ad hoc concept.
2. Apply operators after resolving predicate scope and grouping. Use parentheses when an operator
   should transform a composite expression.
3. Do not assume that an operator preserves type: `change in` returns a process, `changed` returns
   an event, `type of` returns a class quality, and most others return qualities.
4. Do not stack operators until each intermediate expression is meaningful and supported.
5. Record units, currency, ranges, classification spaces, and mediation separately from meaning.
6. Treat operator applicability in this pack as guidance; final validity belongs to the active
   worldview and Reasoner.

## 7. Combining an observable, predicates, and specialization clauses

### 7.1 Build one semantic head

Every composite expression has one main observable. Predicates narrow that head; dependent clauses
connect it to other observables. First write the intended reading in plain language:

> atmospheric, managed water reservoir playing the role of water supplier

Then assign each modifier separately:

- head: `infrastructure:Reservoir` (`thing`);
- realm: `earth:Atmospheric` only if that physical placement actually applies;
- attribute: `management:Managed`;
- role: `water:WaterSupplier` in a specified supply context; and
- identity: only if a classificatory kind is intended.

Do not create one opaque concept name that bundles all dimensions unless the conjunction has a
stable, community-recognized meaning and needs its own parentage or axioms.

### 7.2 Predicate composition

In observable syntax, predicates and the head may appear as a concept sequence:

```observable
biology:Eucalyptus biology:Tree;
(ecology:AboveGround ecology:Biomass) of biology:Tree;
```

The active worldview determines admissible predicate order and compatibility. In the intermediate
representation, always preserve explicit predicate categories and scope even if a compact surface
expression is supplied. Use parentheses to show which composite a later modifier constrains.

Use `inherits` in a concept declaration to attach predicate-like concepts to a declared concept:

```kwv
identity Snow
    inherits physical:Solid, earth:Frozen
;
```

Bare `inherits` remains a declaration-level restriction, not taxonomic specialization or
an instruction to add predicates to every observable using the declaring concept. Use `is`
for a narrower kind.

#### Inheritance on attribution

The opt-in k.WV form `inherits <predicate refs> on attribution;` expresses a separate
directional commitment. Use it at the end of the predicate declaration, before the declaration
terminator. For example, with `example:Irrigated` declared and applicable to the same patch:

```kwv
attribute FloodIrrigated
    inherits example:Irrigated on attribution;
```

A positive attribution of `FloodIrrigated` entails an **effective** attribution of
`Irrigated` to that same bearer, in that same operand position and on that same support, if
the target predicate is applicable there. A candidate that carries only `Irrigated` does
not thereby carry `FloodIrrigated`. The source predicate remains the authored attribution.
Keep the proof of the derived attribution linked to its source; do not rewrite the authored
expression or change its identity. Do not copy the target to a containing region, another
participant, a neighboring operand, or a different observation interval.

Limit initial proposals to identities, attributes and realms. Apply the receiving predicate's
normal applicability constraints, particularly realm membership. Nothing is inferred from
negation or missing evidence. The clause does not confer a role, create an observation, or
schedule a runtime consequence. Keep this clause distinct from `is`, bare `inherits`,
`applies to`, and `implies`/`confers`.

Use this form in an executable proposal only for a matching language and Reasoner revision
with verified support. Until then, state the intended attribution as a proposal and record the
unverified gate. Include a positive same-bearer example and negative examples for the reverse
direction, changed bearer or support, and unchanged behavior of an existing bare `inherits`
declaration.

### 7.3 Inherency and other semantic modifiers

Use semantic modifiers to expose dependency rather than embedding it in names:

| Syntax | Meaning |
| --- | --- |
| `X of Y` | quality/process inherency; predicate applicability; configuration emergence |
| `X caused by Y` / `X causing Y` | causal direction |
| `X for Y` | goal, beneficiary, or intended context |
| `X adjacent to Y` | adjacency |
| `X contained in Y` / `X containing Y` | existing observable-expression modifiers; distinct from worldview declaration clauses |
| `X with Y` | compresence |
| `X during Y` | temporal co-occurrence |
| `R linking S to T` | relationship R with source S and target T |

Examples:

```observable
climate:AirTemperature of earth:Atmosphere;
hydrology:WaterFlow caused by climate:Precipitation;
ecology:HabitatSuitability for biology:Species;
infrastructure:Road linking geography:City to geography:City;
```

Do not infer causation from correlation, adjacency from co-occurrence, containment from topical
association, or inherency from a convenient dataset grouping. Cite the textual evidence and mark
the relation as a modeling hypothesis when it is inferred.

An effective bearer includes independent inherited bounds. A Region specializing Location can
satisfy a Location applicability constraint; unknown membership must remain distinct from proved
incompatibility. A broader local `of Location` cannot override a narrower inherited bearer.
Keep a predicate's application target separate from the bearer of the quality it describes.

### 7.4 Taxonomic specialization and equivalence

In worldview declarations:

- the **declaration keyword** establishes the concept's foundational ODO-IM type and its inherited
  chain. For example, `thing`, `process`, `quality`, and `role` already place the declaration under
  the corresponding ODO-IM category;
- `is Parent` adds domain/worldview specialization beyond the inheritance already established by
  the declaration keyword;
- `is Parent within Container` preserves Parent specialization and declares observational
  containment of the child by Container (Section 8.4);
- `is core ExternalConcept`, which is legal **only in the root domain**, creates a
  worldview-visible alias for a foundational concept so that other ontologies can use the alias to
  generalize the scope of observable clauses; and
- `equals Other` asserts genuine semantic equivalence.

The following hydrology declarations introduce a process and then specialize it.

```kwv
process WaterFlow
    "Movement of water through a hydrological system."
;

process Runoff
    "Water flow over land toward a receiving water body."
    is hydrology:WaterFlow
;
```

`process` establishes the type of WaterFlow through the root domain's process binding.
In this worldview `imod:Process` is an alias for `odo:Process`. An explicit parent naming
only that alias adds no meaning. The same rule applies to other declaration keywords and the
corresponding bindings in the active worldview. For a proposal with only foundational ancestry,
record `type_inheritance.odo_im_chain: implicit` and `alignment.action: implicit_type_only`.

When revising an existing example, check the whole expression against the binding. Keep a
qualified parent such as `is imod:Temperature of earth:WaterBody` when it specifies the bearer.
Keep a parent such as `imod:Ratio` on a generic `quality` declaration when it supplies the
specific quality kind.

For a named specialization, choose the narrowest defensible parent compatible with the keyword. Multiple topical
similarities do not justify multiple parents. Never use `equals` for synonyms that differ in
scope, measurement convention, perspective, or community usage.

#### Core aliases for generalized scope

`is core` is exceptional, sparse, and restricted to the worldview's root domain. It aliases a
foundational concept into the worldview's own namespace so other ontology authors can state broad
constraints without accessing ODO-IM directly or knowing and enumerating every concrete concept
outside their domain. For example, a root-domain alias such as `imod:Subject` can support:

```kwv
role ManagedEntity
    applies to imod:Subject
;
```

The clause means that the role may apply to any subject recognized through the foundational
category, including subjects unknown to the current domain ontology. The alias is therefore a
stable scope-generalization handle, not a parent that every subject declaration must mention.

When reading the supplied root-domain context, record each available core alias with:

- the foundational concept being aliased;
- the worldview-visible alias and its declaration keyword;
- the broad observable clauses expected to use it, such as `applies to`, `requires`, or endpoint
  restrictions;
- why a local generalized-scope handle is needed; and
- validation that the alias does not narrow, reinterpret, or duplicate the foundational meaning.

Never emit `is core` in a domain-ontology proposal. Domain ontologies may only reuse aliases already
declared by the root domain. If a needed generalized-scope alias is missing, report a
`root_domain_gap` with its intended scope and supporting evidence; do not declare or simulate the
alias locally.

### 7.5 Naming a compositional meaning as domain jargon

A meaning that can be expressed compositionally may legitimately remain a longer articulated
expression **or** receive a domain-specific concept name. Orthogonality alone does not decide
between them: a named alias need not introduce a new conceptual dimension.

Base the choice on the expression's importance to the domain:

- prefer the articulated expression when the meaning is peripheral, rarely used, specific to one
  source, or unlikely to be queried and discussed as a unit;
- consider a stable domain term when the meaning is central to domain explanations, repeatedly
  cited or defined, used across independent authoritative sources, or needed frequently as a unit
  in discourse, annotation, queries, or downstream definitions; and
- do not treat raw word frequency as sufficient evidence. Record citation locations, source
  diversity, canonical definitions, and the concept's functional centrality in the domain.

When the proposed term means **exactly** the same thing as the articulated expression, flag it for
review as a possible `equals` declaration. This captures accepted jargon as an alias without
asserting a false specialization:

```kwv
<type> DomainJargon
    "The established domain term for the articulated meaning."
    equals <articulated-concept-expression>
;
```

Use `is` only when the named concept is genuinely narrower than the expression. If equivalence is
uncertain, retain both options for review; domain salience licenses consideration of a name, not an
unsupported equivalence claim. A reviewer must compare intension, extension, perspective,
dependence, context, units/value space, and applicable predicates. Any mismatch rules out
`equals` unless the expression or definition is corrected.

Every such proposal must preserve the full expression, evidence of domain salience, the benefit of
naming it, and an explicit `equals`-versus-`is` review flag. The outcome must be one of:

- `keep_expression`: no new name;
- `alias_with_equals`: name and expression are genuinely equivalent;
- `specialize_with_is`: the name denotes a narrower domain concept; or
- `unresolved`: reviewers must decide or request further evidence.

### 7.6 Definition clauses

Propose clauses only when evidence or a transparent modeling rationale supports them:

| Clause | Use |
| --- | --- |
| `applies to X, Y` | restrict the valid bearers of a predicate or relevant concept |
| `links S to T` | type the source and target of a relationship |
| `creates X, Y` | declare what a process may produce |
| `affects X, Y` | declare qualities or observables whose state a process may change |
| `emerges from E` | state observations from which a configuration/pattern is recognized |
| `implies E` | declare an actionable consequence under the recipient and inherency rules in Section 8.3 |
| `confers R [to S\|source\|target] [within B]` | attribute role R to eligible substantial recipients (Section 8.3) |
| `contains B` / `contained into A` | declare additive observational containment (Section 8.2) |
| `describes X ...` | define a quality through another observable or constraint |
| `increases with X` / `decreases with X` | qualitative direct/inverse proportionality |
| `marks X` | connect a deniable marker to a quality condition |
| `classifies X` | connect an enumerable quality to what it classifies |
| `discretizes X` | connect an ordering to the quantitative quality it partitions |
| `requires identity X` / `requires realm X` | state integrity constraints; `requires attribute` and `requires extent` are unsupported and removed |
| `requires authority A {...}` | delegate identity validation to an external authority |
| `has [disjoint] children ...` | define a compact child taxonomy |

`creates` and `affects` express semantic potential, not equations or executable computation.
`emerges from` and `implies` accept contextualized expressions, not merely labels. Use disjoint
children only if children cannot overlap; use a sealed partition only when the children completely
cover the parent. Treat completeness, exclusivity, and clause compatibility as claims requiring
review.

An `emerges from` declaration does not require a reverse `describes` relation.
Terrain may emerge from Elevation without transferring Terrain's Crust bearer
restriction to Elevation. Keep trigger, description target and bearer independent;
record post-commit runtime emergence as unverified unless actual runtime evidence
establishes it.

For `requires identity`, apply the bearer and boolean proof rules in Section 5.2. `applies to`
states permitted targets; it does not itself prove identity fulfillment. A `describes` target can
contribute inherited bearer bounds, which must be retained rather than replaced by application
targets. These implemented identity rules do not assert equal enforcement for every other
`requires` dimension.

#### Model validation boundaries

Valid model namespaces remain discoverable while invalid/unavailable/stale namespaces are
withheld. Retain source diagnostics, then revalidate corrected source before re-admission.
Do not treat an invalid namespace as evidence that all unrelated model discovery must fail.
This model-service behavior does not make proposal-review `IMPORT_CONTEXT` or `REASONER`
checks automatically available; report the checks actually run.

Resource-produced datatype compatibility, composed multi-URN/contextualizer paths and
concept-valued value-operator binding require separate validation contracts. Do not claim bearer
admission validates resource results or the complete computation. Record composition/order,
intermediate I/O and conversion decisions explicitly; see
[model validation contracts](../docs/SEMANTIC_MODELING.md#pending-model-validation-contracts-2026-10-20).

## 8. Context, containment and consequences

### 8.1 Inherency (`of`)

Inherency identifies the **native bearer** that gives a dependent observable its
semantic context. For a quality or process, `X of Y` means that X inheres in Y:
`Height of Tree` describes the tree's height, even when requested in a Region.
The invocation context does not replace the bearer. All inherited bearer bounds
and identity requirements remain in force; a broader local `of` cannot erase them.
`of each Tree` distributes over Tree bearers while preserving that native meaning.

Interpret `of` by the effective head after resolving aliases and unary derivations:

| Effective head | Meaning of binary `of` |
| --- | --- |
| Quality or process | Native inherency, represented by `odo:isInherentTo`. |
| Predicate | Applicability to the operand, retaining shared inherency mechanics without turning the predicate into a natively dependent quality. |
| Configuration | Emergence from the operand, represented by `odo:emergesFrom`; use `applies to` for the configuration's application target. |

Independent subject, agent and event heads cannot take binary `of`: `Tree of Region`
is invalid. Unary `count of Tree` instead derives a quality and follows its own
operator contract. For predicates, `P of each Subject` selects CLASSIFICATION,
`P of Subject` selects CHARACTERIZATION, and `P of Quality` selects TRANSFORMATION.

Inherency therefore remains distinct from observational containment, realm membership
and runtime scope. A Region's permission to contain Streams neither makes Region the
bearer of a Stream quality nor supplies the Stream observations or their values.
See [the binary `of` contract](../docs/OBSERVABLES.md#binary-of-native-inherency-and-applicability)
and the containment rules below.

### 8.2 Observational containment

**Containment here is an observational contract, not spatial enclosure or physical
parthood.** It declares which collective observation can realize an authored
container/type relationship. For example, `Region contains Stream` permits the
declared Stream collective, whose successful result may have zero members; it does
not assert that any Stream exists, lies inside a polygon, or covers the Region.
An unresolved or failed Stream discovery is not a successful empty result.

- `A contains B` and `B contained into A` normalize to one container-to-contained
  `odo:observationallyContains` contract; no inverse property or separate may-mode.
- Worldview `Child is Parent within Container` and nested `Child within Container`
  normalize to `Container observationallyContains Child`, preserving the structural
  parent. This declaration shorthand does not set inherency or change runtime query
  contexts. Unsupported dependent-family uses fail validation; native bearers use `of`.
- Contracts are additive and non-exhaustive. They imply no B individual, exhaustive member-type list,
  inherency, subclassing, physical part, geometric enclosure, coverage or transitivity.
- A successful collective may be empty; failed/unresolved discovery is not success.
  An empty member set creates no bearer or computed quality value.
  Collective catalog queries require correctly typed successful execution Activities
  and their recorded invocation support; registration links, IDs and commit metadata
  are insufficient. Failed attempt trees cannot reuse earlier child success. Queries
  conservatively return one proven fragment: exact multi-support composition and
  discovery-policy/revision/observer reuse keys are unsupported. Legacy evidence
  without invocation support is unproven; direct getMembers calls are not certified
  by this query guard. See [collective completion](../docs/COLLECTIVE_COMPLETION.md).
- The asserted OWL carrier is an annotated `A subClassOf (R min 0 B)`, with marker
  `urn:klab:validation:observational-containment = "ADDITIVE_DECLARATION"`.
  It is tautological in OWL. Read marked asserted declarations, never inferred
  minimum-zero restrictions, to establish authored admissibility.
- Source/transport/OWL declarations support subject/agent pairs and event/process pairs.
  Quality/process contextual request admission reads authored contracts at strategy selection:
  one named native bearer must satisfy all bearer bounds and specialize the declared member;
  containers inherit through asserted named parents. A narrow member contract cannot authorize
  a broader native bearer. No transitive containment or generic min-zero entailment is used.
  Conditional model contexts record source obligations and check the actual context before
  model matching/execution; source validity is not unconditional executable admission. See
  [conditional model contexts](../docs/CONDITIONAL_MODEL_CONTEXT.md).
  Preserve native identities/bearers. Anonymous bearer expressions without a named witness
  are unsupported by this contextual route.
- Legal Tier-0 precomputed fulfillment requires no recursive discovery or collective receipt.
  Resolver observation alternatives are sorted by ascending rank and stop at complete coverage.
  Recursive contextual resolution is Tier-1+ and runs only for outstanding support.
- The [count/presence reducer](../docs/TIER1_COLLECTIVE_REDUCTIONS.md) supports
  initialization on explicitly nondistributed whole-support scalars after certified successful
  collective discovery. No Tree/Region containment axiom is needed for this unary route.
  Enumerate visible members; never use producer childrenCount as the requested count. Empty
  success permits zero/false; failed, unknown, stale or partial discovery does not. Preserve
  context, actual selected observer, semantic revision and source/model admission provenance.
  Explicit observed-as derivation and observer-specific substantial discovery are not supported
  by this reducer; direct paths retain their existing observer rules. Do not claim general
  native-quality member execution or redistribution from this bounded route.
- Region intentionally retains Areal identity. Elevation over 2D support can serve an analysis
  with 3D scope; 2.5D is representation terminology, not a new worldview concept. Whole-support
  reductions are not per-cell distributions. A conditional unitless-ratio route needs semantic
  Ratio ancestry AND explicit canonical unity, not the unit library's ratio/angle compatibility.
- Adding the ODO property changes foundation bytes. Preserve immutable source pins;
  coordinate a compatible core release/pin before production activation rather than
  substituting modified bytes under the old locator. Source validation does not establish deployment compatibility.

**Examples and negative cases.** `thing Region contains hydrology:Stream;` and
`thing Stream contained into earth:Region;` describe the same directed pair when
the names resolve to the same declarations. `thing Reach is hydrology:Stream
within earth:Region;` declares Region-to-Reach while keeping Stream as its parent.
Neither a Stream's geometry intersecting a Region nor a computational query running
inside it supplies a missing authored contract. `length Height is physical:Length
of biology:Tree;` uses a dependent quality head and native Tree bearer; it does not
mean the container of trees. `thing Tree of earth:Region` is invalid: Tree is an
independent head, even though Region is a valid subject operand. Unary `count of
Tree` is a separate derivation producing a quality, not binary inherency on Tree.
Predicate `of` is applicability, synonymous at the language level
with `applies to`, while retaining shared OWL `odo:isInherentTo` restrictions for
contextualization mechanics. It must not acquire quality/process native-bearer
identity or abstractness obligations merely through that property. Preserve its
legitimate target constraints and the head's own requirements. Predicate `of Quality`
selects TRANSFORMATION, `of each Subject` CLASSIFICATION, and `of Subject`
CHARACTERIZATION. Use the effective head kind to interpret the shared OWL relation.
See [binary of](../docs/OBSERVABLES.md#binary-of-native-inherency-and-applicability).
Configuration `of` is emergence shorthand: normalize its operand to
`emergesFrom`, never native `isInherentTo`. Explicit `applies to` identifies the
application target. Use effective resolved head kind, including aliases/derivations;
do not lift one branch of a boolean expression as an unconditional trigger. Example:
Network of StreamConnection emerges from connections, while it applies to Region.
For nested application meaning, use a named configuration specialization with explicit
`applies to`, not configuration `of`. A describing quality retains its own bearer and
any justified description-target scope. Neither that description nor an emergence
trigger makes the configuration natively dependent or propagates its restrictions
backwards into ingredients. ODO does not require every Configuration to have a native
Countable bearer; `emergesFrom` admits Countable, Quality and Process ingredients.
Runtime performs supported positive detection and guarded placement as described below.

#### Configuration detection and later resolution

A configuration observation emerges through **DETECTION**; models never instantiate
configurations. `model each Configuration` is illegal, including aliases and effective
configuration heads. `model Configuration` remains a legitimate request to resolve
an observation after emergence. It must not be described as creating that observation.
`model Quality of each Bearer` qualifies the bearer collectively and is a distinct,
legal form; unary-derived qualities are classified by their effective quality kind.

A configuration detected through (com)presence of dependents is placed under their
bearer. Detection from substantials places it in root-level cohorts. Relationship
emergence yields Network configurations; resolving an emerged Network produces its
scientific network model. Mixed-bearer ingredients do not authorize bearer merging,
arbitrary placement or discarding ingredients.

Source validation rejects configuration instantiation. Runtime supports positive
configuration matching, guarded native ingredient capture, placement and single-root
explanatory recomputation. Arbitrary negative patterns, mixed-bearer detection and
multi-root explanation are unsupported. The active rule API is
`Reasoner.consequenceRules`; the legacy `emergentResolvables` stub does not describe
runtime capability. See [configuration contracts](../docs/CONSEQUENCE_ENGINE.md#configuration-lifecycle).

### 8.3 Consequences after observation commits

The consequence engine assesses successful root observation/knowledge commits in a
digital twin. These are scientific transactions, not Git commits. Rollback, failed
commit and intermediate child transactions do not trigger independent passes.

| Mechanism | Contract |
| --- | --- |
| `emerges from` | Detect a configuration from supported ingredient observations, then resolve its explanation separately. Configuration `of` is the same emergence relation. |
| `confers` | A process or relationship attributes a role to eligible substantial recipients, retaining source, observer and support evidence. |
| `implies` | Roles, realms, identities, processes and relationships can request optional target resolution. Configurations can attribute roles to substantial participants. |
| Change processes | Assess qualities in occurrent contexts and recognize compatible current process writers before requesting additional work. |
| Uncertainty | Assess qualities as a lowest-priority optional category; no default execution handler is installed, so execution is deferred without one. |
| `requires` | Express integrity constraints; it does not schedule consequence execution. |

`confers <role> [to <substantial>|source|target] [within <bearer>]` uses a process's
actual durable substantial bearer when its recipient is omitted. A relationship's
omitted recipient means both endpoints; `to source` or `to target` selects one.
There is no `both` keyword. Explicit `to <substantial>` resolves members normally.
`within` specializes the role-bearing substantial's application context; it neither
selects a replacement recipient nor changes the declaring observation's bearer.

Conferral commits intrinsic attribution before the resulting commit triggers role
implications and optional characterization. A missing characterization model does
not undo the role. Failed resolution is not equivalent to a proven `NO_MODEL` outcome.

`implies <target> [for <substantial>] [within <bearer>]` preserves target meaning,
secondary inherency (`for`) and application specialization (`within`) separately.
A process can imply resolution of a quality on its actual bearer after the process
observation commits. Role, realm and identity implications default to their matching
bearer. Realms and identities match the semantics of committed substantial observations.
A top-level `for` selects a recipient. Parenthesize a target with its own `for`.
A dependent configuration can default to its actual substantial bearer; a configuration
of substantials requires an explicit role recipient. Relationship implications require
unambiguous inherency; use `for` when necessary. Process and relationship role attribution
uses `confers`.

Each twin serializes asynchronous assessments and retains the requesting cycle's
observer, semantic actor, enablement and causal chain through recursive drain.
Consequences use normal admitted resolution, Tier-0 precedence, support checks and
guarded scientific execution. Their top-level requests are optional; mandatory model
dependencies remain mandatory. A later explicit request waits for the cycle to drain.
A handler reports `APPLIED`, `NO_ACTION`, `DEFERRED` or `FAILED`; a positive observation
ID alone proves neither execution nor scientific completion.

The queue is in memory, with local duplicate suppression. It provides no durable
outbox, crash replay, exactly-once delivery or general retry/backpressure guarantee.
Reuse of identical work does not prove termination when distinct requests keep being
generated. Local modeled cessation preserves history and excludes inactive assets
from current views; remote cessation has no accepted authority envelope.
See [consequence contracts](../docs/CONSEQUENCE_ENGINE.md),
[capabilities](../docs/CONSEQUENCE_ENGINE_STATUS.md) and
[admission evidence](../docs/CONSEQUENCE_ENGINE_ADMISSION_AUDIT.md).

**Agent output boundary.** Record illustrative containment and conferral syntax in
`candidate_kwv` and rationale in the existing definition/evidence fields. The closed 1.3
`clauses` object has no typed containment or conferral field: do not invent one or
silently store these relations in `applies_to`. `alignment.contextualized_within`
records declaration containment specialization, not native inherency; retain the
explicit authored relation in `candidate_kwv`. No new proposal-schema field or schema version is
introduced by this prose clarification. Preserve the 1.3 proposal envelope and
validate it against the bundled schema. This Markdown is the maintained agent-pack
source, not generated model code. Reference documentation explains syntax and the
annotated OWL boundary; neither the pack nor an exported min-zero entailment can
authorize runtime admission. Do not infer an executable mapping from a containment declaration.


### 8.4 `within` conventions

Interpret `within` according to its host construct; it is not a synonym for `of`.

| Form | Meaning | Does not establish |
| --- | --- | --- |
| Worldview `Child is Parent within Container`, or nested `Child within Container` | Add `Container observationallyContains Child`, retaining structural inheritance. Supported endpoints are subject/agent pairs or event/process pairs. | Native inherency, members, physical enclosure or generic context switching. |
| Host `ContextualizedExpression`: `expression within context` | Supply observational context where the host grammar accepts it, including contextualized consequence expressions. | A dependent's native bearer or permission to append `within` to any expression. |
| Conferral/implication `within` | Specialize the role-bearing substantial's application context or implication's contextual specialization, respectively. | Replacement recipients or rewritten native inherency. |
| `<identity> within <identity> <extensive-physical-property>` | Observe the first identity's portion of the second, preserving their order and the extensive quantity's value kind. | A ratio, concentration, spatial containment, or automatic extraction from a whole measurement. |
| Java `scope.within(observation)` | Focus a runtime scope on an observation. | An authored ontology relation. |

For example, `chemistry:Oxygen within chemistry:Air physics:Volume in m3` is a Volume,
not an oxygen proportion. Both operands are identities; the property must belong to
ODO's `ExtensivePhysicalProperty` hierarchy. Intensive and nonphysical properties are
invalid. Matching retains the ordered identity pair and a model supplies the partial
quantity directly. See [contextualized and quantitative expressions](../docs/OBSERVABLES.md#10-contextualized-expressions).

The parent expression `is imod:Temperature of earth:WaterBody` gives the quality an explicit native bearer.
Legacy quality-within-subject and process-within-subject declarations are invalid
containment pairs; migrate the intended native bearer to `of`. A realm's requirement
that its bearer be within the realm is a separate semantic commitment (Section 5.4).

### 8.5 Observer perspectives

`observed as <Agent class>` is part of observable meaning. Explicit query perspectives
require compatible explicit perspectives; absolute/no-clause candidates cannot satisfy
them. A session-selected observer instead prioritizes compatible specific candidates
and allows compatible absolute fallback when resolution or dependencies fail. It does
not synthesize an explicit clause or waive other semantic constraints.

Preserve the actual observer Agent, its semantic class, explicit-clause provenance,
native support, scope and revisions separately. A per-submission observer constraint
overrides the session selection without mutating it. Null selection is legal; missing
history is not known-null. Replay recovers the actual Agent from creation/activity
provenance and rejects ambiguous or unavailable history rather than guessing a default.

`getPerspectives(observable)` enumerates visible records at the scope's insertion point
whose canonical meaning is identical after removing only `observed as`, including
absolute records and multiple records by one Agent. It neither ranks nor combines their
values. Mixed observer-specific model/reference value composition and fallback after
stateful execution are unsupported. See [observer semantics](../docs/OBSERVABLES.md#observer-perspective-contract)
and [observer-aware resolution](../docs/RESOLUTION.md#observer-aware-resolution-contract).

## 9. Extraction and articulation procedure

Use the [project review format](../docs/PROJECT_REVIEW.md) to publish project contributions. Pair each ontology proposal with its exact base and candidate snapshots as applicable. Keep the proposal YAML schema and review manifest version independently pinned.

Follow these phases in order. Do not draft the final taxonomy directly from keyword matches.

### Phase A — establish scope and evidence

1. Record and validate the requested tier. For `tier >= 2`, inventory the mandatory Tier-1
   ontology context and any relevant intervening tiers before extracting concepts. If Tier 1 is
   absent, report `missing_tier_1_context` and block articulation.
2. Record the domain question, intended users, jurisdiction, time period, spatial extent, scales,
   and authoritative-source policy.
3. Inventory every input source and ontology with stable identifiers, versions, tiers, domain
   scopes, and access dates.
4. Extract source passages into an evidence ledger. Each evidence item should capture the passage
   location, a concise paraphrase, the source's own term, and whether it states a definition,
   distinction, mechanism, classification, measurement, example, or contested claim.
5. Separate domain claims from document structure, dataset schema, and method-specific artifacts.
6. Record terminological conflicts, source-specific senses, and translation decisions.

### Phase B — discover candidate dimensions

For every domain passage ask:

1. What identifiable subjects or agents establish context?
2. What bounded events occur?
3. What ongoing processes compose those events or change state?
4. What qualities inhere in which bearers, and what are their value kinds?
5. What directed relationships or bonds connect which endpoints?
6. What configurations emerge from qualities and connections?
7. Which identities classify kinds, which attributes characterize them, which roles are played in
   context, and which realms locate them?
8. Which distinctions are already expressible by upper concepts, predicates, operators, or
   composition and therefore do **not** need new atomic concepts?
9. Which source terms conflate senses or conceptual dimensions that must be separated?
10. Which candidate dimensions can vary independently, and which overlap, imply, derive from, or
    duplicate each other?
11. Which compositional meanings are so central, repeatedly cited, or widely established in the
    domain that a stable jargon alias may be justified?
12. Does each candidate belong at the requested tier, or is it an upper/Tier-1 dependency, an
    intervening-tier concept, a more specialized future concept, or an upstream gap?

Extract a concept when it has a stable meaning needed to express domain observations, inference,
or integration—not simply because it is frequent, capitalized, or present in a glossary.

### Phase C — classify and align

For each candidate:

1. resolve the candidate to one stable sense, or split it into explicitly distinguished candidates;
2. assign the candidate to the requested tier or exclude it from the target corpus with a recorded
   tier rationale;
3. write a non-circular definition with boundaries, examples, and counterexamples;
4. select exactly one primary category and record any semantic flags;
5. assign perspective, dependence class, and arity;
6. identify bearer, participants, or endpoints as required by category;
7. search the supplied ontologies for exact concepts, parents, predicates, and reusable expressions;
8. record the declaration keyword's implicit ODO-IM type inheritance; if an additional explicit
   specialization is semantically warranted, rank alignment candidates and explain the selected
   parent;
9. for Tier 1, confirm the implicit foundational chain and ensure that any explicit parent belongs
   to an upper ontology outside the same domain; for Tier 2+, construct and verify the complete
   explicit ancestry path to a Tier-1 domain concept;
10. record rejected alternatives and why they fail;
11. decide whether the result should be an atomic declaration, a specialization, a predicate
   composition, a unary derivation, a contextualized expression, an authority identity, or a
   Description/model concern;
12. apply the single-meaning, discrimination, compositionality, and category-stability tests;
13. compare it with related candidates using the independent-variation and non-redundancy tests;
14. when a domain term names an otherwise compositional meaning, assess its citation support and
    domain centrality, preserve the full expression, and require `equals`-versus-`is` review; and
15. relate representative composed observables to the contextualization activities in Section 4.8,
    recording contextual requirements and contrasting requests where the activity changes;
16. assign confidence separately to extraction, category attribution, upper alignment,
    unambiguity, and orthogonality.

Do not force uncertain candidates into the ontology. Use `needs_review`, `defer`, or
`not_a_worldview_concept` dispositions with reasons.

### Phase D — construct and order the corpus

Build an explicit dependency graph. A concept depends on every parent, predicate, bearer type,
endpoint type, clause target, operator operand, and referenced classification value that it uses.
Reject missing references and cycles unless a reviewer confirms a legitimate mutual definition.
The declaration keyword's built-in ODO-IM ancestry is recorded as type metadata, not expanded into
ordinary dependency nodes or redundant `is` clauses.
For Tier-2+ corpora, include context-only ancestry nodes in the graph so each target concept's path
to Tier 1 can be validated without re-emitting those nodes as proposals.

Also build a pairwise orthogonality matrix for siblings, near-synonyms, candidates sharing a
bearer or value space, and any pair flagged by reviewers or lexical similarity. A full quadratic
comparison of obviously unrelated concepts is unnecessary, but every plausible overlap must be
classified. Resolve all `partially_overlapping`, `redundant`, and `conflicting` pairs or keep the
corpus in `draft`/`needs_review` status.

Emit a stable topological order with these tie-breakers:

1. domains and external authority declarations needed by the corpus;
2. independent structural substantials: `thing`, then `agent`;
3. identity, realm, attribute, and role taxonomies needed to refine them;
4. structural qualities and derived qualities of those bearers;
5. bounded events;
6. processes and their affected/created observables;
7. functional qualities and derived qualities;
8. structural relationships and bonds;
9. functional relationships and bonds; and
10. configurations, orderings, partitions, and other concepts that depend on the preceding graph.

The requested human reading order begins with subjects and agents, then their qualities and
processes, then relationships and bonds. When strict dependency requires a predicate or parent to
appear first, preserve the topological order and use `section` plus `depends_on` to make the reason
visible rather than duplicating the concept.

### Phase E — validate and report

Perform the checks in section 12. Summarize coverage, unresolved questions, source conflicts,
structural risks, and concepts requiring domain-expert decisions. If candidate `.kwv` syntax was
not parsed and Reasoner-validated, label it `illustrative` or `unverified`; never call it
implementable merely because it looks plausible.

## 10. Required proposal format

YAML is the recommended intermediate representation because it is reviewable, diffable, and
re-ingestable. JSON with the same information model is acceptable. Preserve field names and
stable IDs between iterations. A field may be `null`; do not omit required fields to hide missing
analysis.

The canonical Draft 2020-12 JSON Schema is packaged by the Resources Service at:

```text
classpath:/schemas/llm/domain-context-proposal.schema.json
```

Validate both JSON proposals and YAML proposals parsed into the equivalent JSON data model against
that classpath resource. Schema validation is the first gate: it checks structure, required fields,
enumerations, and action/revision envelopes. It does not replace reference resolution, tier,
orthogonality, semantic, parser, or Reasoner validation.

Informative review annotations use the existing syntax, independently of logical meaning:

```kwv
@review(schema="klab.review/1", proposal="demo-sample-001", revision="r1",
  maturity="experimental", controversy="unassessed",
  technical_validation="not_recorded", community_acceptance="not_recorded",
  review_priority="foundational", review_record="reviews/demo-r1.yaml")
thing Sample;
```

The example declares no accepted vocabulary. `klab.review/1` is an informative convention,
not an enforced schema. Maturity, controversy, technical validation, community acceptance
and priority are independent. Proposals cannot self-assign community acceptance. Bind review
records to exact source revisions/import hashes; inherited annotations cannot grant acceptance
to descendants. Use `review_priority`, not reserved `priority`. Annotation transport does not
establish arbitrary OWL export persistence or runtime admission.

### 10.1 Workflow-stage attachment contract

Each serialized proposal is linked to the `Flow.Stage` whose review or apply activity it supports
as an attachment. The attachment media type is the exact, normative value:

```text
application/vnd.klab.proposal+yaml
```

Workflow consumers must use this media type, rather than a filename extension or a free-form
attachment type, to discover proposal documents. The attachment content is the complete UTF-8 YAML
proposal and must validate against the classpath schema identified above before any Workflow
Manager action interprets or applies it. The attachment metadata should retain the filename, size,
checksum, creator, creation time, and owning flow/stage identifiers supplied by the workflow API.
The proposal's `proposal.id`, `revision_id`, and iteration remain authoritative inside the payload;
workflow attachment IDs identify storage/linkage and must not replace those proposal identities.

Treat each proposal revision as immutable. A successive iteration is attached as a new attachment
with a new checksum and `revision_id`; it must not overwrite the attachment for the revision it
supersedes. Retaining prior attachments makes the review history auditable and allows future
Workflow Manager actions to verify revision ancestry, reviewer decisions, preconditions, and apply
results. Stage transitions or actions may refer to the selected attachment, but attachment linkage
alone never implies approval or authorization to apply its proposed actions.

The proposal uses one discriminated `assets` array so the envelope can support more than concepts:

| `asset_type` | Schema status | Intended record |
| --- | --- | --- |
| `concept` | Fully specified by this pack | Ontology concept articulation described in this document |
| `ontology` | Common envelope plus initial extension fields | An ontology proposal and its domain/tier/import membership |
| `namespace` | Common envelope plus initial extension fields | A namespace and its imports/member assets |
| `model` | Common envelope plus initial extension fields | A model within a namespace, its observables and dependencies |

All asset types share immutable `asset_id`, mutable qualified name, evidence, feedback, lifecycle,
revision, and typed-action semantics. Ontology, namespace, and model-specific `proposal_data` is an
explicit extension area until their domain packs define stricter fields. Tightening one of those
asset schemas requires a new `context_pack_version`; consumers must never reinterpret an old
revision silently.

Use identifiers consistently:

- `proposal.id` identifies the continuing proposal;
- `revision_id` identifies one immutable proposal revision;
- `asset_id` is an opaque immutable identifier that survives renaming, deprecation, and
  replacement review;
- `qualified_name` is the mutable proposed worldview name; and
- references to assets inside the proposal use `asset_id`, while references to supplied external
  assets use their qualified names and namespace/ontology/version context.

Never use a qualified asset name as the sole identity of a proposal record. That makes renames
ambiguous and prevents safe automated reference updates.

```yaml
proposal_schema: "classpath:/schemas/llm/domain-context-proposal.schema.json"
context_pack_version: "1.3"
proposal:
  id: "domain-slug-v1"
  revision_id: "domain-slug-r1"
  title: "Domain ontology articulation proposal"
  iteration: 1
  supersedes_revision: null
  status: "draft" # blocked | draft | community_review | revised | accepted | rejected
  generated_at: "YYYY-MM-DD"
  scope:
    domain: "plain-language domain"
    purpose: "questions and integrations this corpus must support"
    requested_tier: 2
    target_community: "the specialist community served by this tier"
    tier_1_context_required: true
    tier_1_context_status: "present" # not_required | present | missing | incomplete
    included: []
    excluded: []
    spatial_context: null
    temporal_context: null
    intended_scales: []
  source_policy:
    authority_criteria: []
    inference_policy: "state interpretations and modeling choices explicitly"
  sources:
    - source_id: "src-001"
      citation: "full bibliographic or ontology citation"
      version: null
      locator: "DOI, URL, ontology IRI, or supplied-file identifier"
      authority_note: "why this source is authoritative for this claim"
  existing_ontologies:
    - ontology_id: "upper"
      version: null
      role: "upper" # root_domain | upper | tier_1_mandatory | intervening_tier | neighboring | authority | prior_domain
      tier: null
      domain_scope: "a more general or different domain"
      mandatory_context: true
    - ontology_id: "imod"
      version: null
      role: "root_domain"
      tier: null
      domain_scope: "worldview root domain exposing foundational aliases"
      mandatory_context: true
    - ontology_id: "tier1-domain"
      version: "1.0"
      role: "tier_1_mandatory"
      tier: 1
      domain_scope: "the broad domain ontology specialized by this proposal"
      mandatory_context: true
  root_scope_aliases:
    - alias: "imod:Subject"
      foundational_concept: "odo:Subject"
      source_ontology_id: "imod"
      available_for: ["applies_to", "requires", "relationship_endpoint"]
  evidence:
    - evidence_id: "ev-001"
      source_id: "src-001"
      locator: "page, section, paragraph, figure, or axiom"
      source_term: "term used by the source"
      paraphrase: "short source-faithful claim"
      evidence_kind: "definition" # definition | distinction | classification | mechanism | measurement | example | contested_claim
      interpretation: "none, or the agent's explicit interpretation"

  assets:
    - asset_id: "concept-0001" # immutable across renames and iterations
      asset_type: "concept"
      qualified_name: "domain:StableConceptName" # mutable through an approved rename action
      record_version: 1
      record_hash: null # optional hash of canonicalized record for optimistic concurrency checks
      name_history: []
      label: "preferred human label"
      abstract: false
      aliases: []
      section: "subjects"
      tier: 2
      tier_rationale: "why this concept belongs at the requested generality"
      disposition: "propose" # propose | reuse | align | needs_review | defer | not_a_worldview_concept
      definition: "necessary and distinguishing meaning, without circularity"
      conceptual_dimension: "the single semantic axis encoded by this concept"
      boundaries:
        includes: []
        excludes: []
        examples: []
        counterexamples: []
      extraction_rationale: "why the domain needs this concept"
      evidence_refs: ["ev-001"]
      epistemic_status: "explicit" # explicit | inferred | modeling_choice | contested

      semantic_coordinates:
        kind: "thing" # allowed kinds are listed below
        flags: [] # abstract, subjective, individual, deliberative, interactive, reactive, functional, structural, deniable, rescaling
        perspective: "structural" # structural | functional | cross_perspective | not_applicable
        dependence: "independent" # independent | dependent | relational | not_applicable
        arity: 0 # integer, ">=1", or null for predicates/domains
        countable: true
        bearer_types: []
        participant_types: []
        relationship_source: null
        relationship_target: null
        value_kind: null # boolean | concept | number | rank | geometry | duration | other
        aggregation_behavior: null # extensive | intensive | not_applicable | unresolved
      category_rationale: "why these coordinates fit better than alternatives"

      type_inheritance:
        declaration_keyword: "thing"
        odo_im_chain: "implicit"
        explicit_odo_derivation_required: false
        rationale: "the declaration keyword already establishes the foundational type chain"

      generalized_scope_aliases_used: [] # read-only aliases supplied by the root domain

      ambiguity:
        status: "unambiguous" # unambiguous | qualified | unresolved
        source_senses: []
        selected_sense: "the one sense represented by this concept"
        excluded_senses: []
        resolution_rationale: "how wording and scope prevent internal ambiguity"

      orthogonality:
        atomic_dimension: true
        composite_of: []
        independently_variable_from: []
        relations:
          - other_asset_id: "concept-0002"
            relation: "orthogonal" # orthogonal | taxonomic | dependent | derived | compositional | partially_overlapping | redundant | conflicting
            a_varies_with_b_fixed: true
            b_varies_with_a_fixed: true
            rationale: "evidence for independence or the specified non-orthogonal relation"
            required_action: null
        assessment: "why this is an independent reusable dimension rather than a bundle"

      named_composition:
        applicable: true
        domain_term: "established domain jargon"
        articulated_expression: "upper:Predicate upper:Observable of upper:Bearer"
        naming_rationale: "why this meaning is crucial enough to address as a unit"
        salience:
          level: "core" # peripheral | established | core
          citation_evidence_refs: ["ev-001"]
          occurrence_count: null
          independent_source_count: null
          canonical_definition_refs: []
          discourse_uses: [] # explanation | annotation | query | model_definition | community_governance
        equals_vs_is_review_required: true
        proposed_outcome: "unresolved" # keep_expression | alias_with_equals | specialize_with_is | unresolved
        equivalence_assessment:
          same_intension: null
          same_extension: null
          same_perspective_and_category: null
          same_context_and_dependence: null
          same_value_space_and_predicates: null
          rationale: null
        reviewer_decision: null

      alignment:
        action: "specialize" # implicit_type_only | reuse_exact | specialize | authority_reference | new_root_candidate | unresolved
        selected_parent: "tier1:DomainConcept"
        direct_parent_tier: 1
        tier_1_ancestor: "tier1:DomainConcept"
        ancestry_to_tier_1:
          - ref_kind: "internal"
            asset_id: "concept-0001"
            qualified_name: "domain:StableConceptName"
          - ref_kind: "external"
            asset_id: null
            qualified_name: "tier1:DomainConcept"
        ancestry_status: "verified" # verified | missing_parent | missing_tier_1_ancestor | unresolved
        contextualized_within: null
        candidates:
          - concept: "tier1:DomainConcept"
            relation: "is"
            score: 0.90
            rationale: "shared intension and compatible observational type"
        rejected_candidates: []
      predicates:
        identities: []
        realms: []
        attributes: []
        roles: []
      derivation:
        operator: null
        operand: null
        secondary_operand: null
        rationale: null
      clauses:
        inherits: []
        applies_to: []
        links: null
        creates: []
        affects: []
        emerges_from: []
        implies: []
        describes: null
        requires: []
        children: []
      dependencies: ["tier1:DomainConcept"]
      candidate_expression: "domain:StableConceptName"
      candidate_kwv: null
      syntax_status: "not_attempted" # not_attempted | illustrative | parsed | adapted | reasoner_validated
      confidence:
        extraction: 0.90
        category: 0.85
        alignment: 0.75
        unambiguity: 0.95
        orthogonality: 0.85
      open_questions: []
      alternatives: []
      feedback:
        state: "open" # open | changes_requested | accepted | rejected | deferred
        comments: []
        decisions: []
        proposed_action_ids: []
        applied_action_ids: []
        last_reviewed_iteration: null

      lifecycle:
        state: "active" # proposed | active | deprecated | deleted | rejected
        introduced_in_iteration: 1
        last_modified_in_iteration: 1
        deleted_in_iteration: null
        replacement_asset_ids: []

  dependency_order: ["concept-0001"]
  upstream_gaps: []
  root_domain_gaps: []
  iteration_control:
    current_iteration: 1
    previous_revision_id: null
    next_iteration: 2
    state: "open_for_feedback" # open_for_feedback | actions_proposed | approved_for_apply | applied | closed
    unresolved_feedback_ids: []
    proposed_action_ids: []
    applied_action_ids: []
  actions: []
  orthogonality_review:
    hard_unambiguity_gate_passed: false
    pairwise_review_complete: false
    matrix:
      - concept_a: "concept-0001"
        concept_b: "concept-0002"
        relation: "orthogonal"
        a_varies_with_b_fixed: true
        b_varies_with_a_fixed: true
        overlap_description: null
        resolution: null
    unresolved_ambiguities: []
    unresolved_overlaps: []
  validation:
    schema_valid: false
    references_resolve: false
    acyclic: false
    requested_tier_valid: false
    mandatory_tier_1_context_present: false
    tier_ancestry_valid: false
    orthogonality_reviewed: false
    internally_unambiguous: false
    named_composition_reviews_complete: false
    semantic_review: "pending"
    syntax_validation: "not_run"
    warnings: []
  corpus_feedback:
    state: "open"
    coverage_comments: []
    structural_comments: []
    cross_cutting_issues: []
    decisions: []
    requested_changes: []
  change_log:
    - iteration: 1
      revision_id: "domain-slug-r1"
      previous_revision_id: null
      changes: ["initial proposal"]
      feedback_resolved: []
      actions_applied: []
```

Allowed primary `kind` values are:

```text
thing, agent, event, process, relationship, bond, configuration,
quality, class, quantity, ordering, extent,
amount, area, duration, length, mass, money, volume, weight,
acceleration, angle, charge, electric-potential, energy, entropy,
pressure, priority, resistance, resistivity, temperature, velocity, viscosity,
attribute, identity, role, realm, domain
```

Prefer the most specific justified quality keyword. If the ODO-IM conceptual kind is known but no
current declaration keyword is confidently mapped, use the nearest generic current kind and record
the intended specialization in `category_rationale` and `open_questions`.

When the declaration keyword supplies all required foundational ancestry, set
`alignment.action: implicit_type_only`, leave `selected_parent` and explicit ancestry fields `null`
or empty as appropriate, and do not add a parent dependency. For generalized scope, select an
existing entry from `root_scope_aliases` and record it in `generalized_scope_aliases_used`. If the
needed alias is absent, emit a `root_domain_gap`; a domain proposal has no action that can create
an `is core` declaration.

### 10.2 Tier request and blocked-response contract

The request must state `requested_tier` and provide an ontology manifest that identifies each
ontology's tier, domain scope, version, and role. For `requested_tier >= 2`, at least one supplied
ontology must be explicitly identified as `tier_1_mandatory` for the same domain.

If that requirement is not met, return a compact structured response instead of a concept corpus:

```yaml
proposal_schema: "classpath:/schemas/llm/domain-context-proposal.schema.json"
context_pack_version: "1.3"
proposal:
  id: "domain-slug-tier2-blocked"
  revision_id: "domain-slug-tier2-blocked-r1"
  title: "Blocked Tier-2 domain proposal"
  iteration: 1
  supersedes_revision: null
  status: "blocked"
  generated_at: "YYYY-MM-DD"
  scope:
    domain: "plain-language domain"
    purpose: "specialist articulation requested at Tier 2"
    requested_tier: 2
    target_community: "the requested specialist community"
    tier_1_context_required: true
    tier_1_context_status: "missing"
    included: []
    excluded: []
    spatial_context: null
    temporal_context: null
    intended_scales: []
  source_policy:
    authority_criteria: []
    inference_policy: "no articulation without mandatory Tier-1 context"
  sources: []
  existing_ontologies: []
  root_scope_aliases: []
  evidence: []
  assets: []
  dependency_order: []
  upstream_gaps:
    - gap_id: "gap-tier1-context"
      required_tier: 1
      required_concept: "authoritative Tier-1 ontology context for this domain"
      evidence_refs: []
      reason: "Tier-2 articulation cannot establish valid domain ancestry without Tier 1."
      status: "open"
  root_domain_gaps: []
  iteration_control:
    current_iteration: 1
    previous_revision_id: null
    next_iteration: 2
    state: "closed"
    unresolved_feedback_ids: []
    proposed_action_ids: []
    applied_action_ids: []
  actions: []
  orthogonality_review:
    hard_unambiguity_gate_passed: false
    pairwise_review_complete: false
    matrix: []
    unresolved_ambiguities: []
    unresolved_overlaps: []
  validation:
    schema_valid: true
    references_resolve: false
    acyclic: true
    requested_tier_valid: true
    mandatory_tier_1_context_present: false
    tier_ancestry_valid: false
    orthogonality_reviewed: false
    internally_unambiguous: false
    named_composition_reviews_complete: false
    semantic_review: "blocked"
    syntax_validation: "not_run"
    warnings: ["missing_tier_1_context"]
  corpus_feedback:
    state: "deferred"
    coverage_comments: []
    structural_comments: []
    cross_cutting_issues: []
    decisions: []
    requested_changes: []
  change_log:
    - iteration: 1
      revision_id: "domain-slug-tier2-blocked-r1"
      previous_revision_id: null
      changes: ["blocked because mandatory Tier-1 context is missing"]
      feedback_resolved: []
      actions_applied: []
```

An `upstream_gap` discovered after valid context has been supplied uses the same record structure,
but it identifies the specific missing or ambiguous Tier-1 concept and cites the specialist
evidence that requires it. Such a gap belongs to Tier-1 governance and is not silently added to the
lower-tier output.

A missing generalized-scope alias is reported separately for root-domain governance:

```yaml
- gap_id: "gap-root-scope-001"
  gap_type: "missing_generalized_scope_alias"
  requested_alias: "imod:GeneralizedObservable"
  intended_foundational_meaning: "the foundational category that must be exposed"
  intended_scope_uses: ["applies_to"]
  evidence_refs: ["ev-001"]
  rationale: "why existing root aliases cannot express the required generalized scope"
  status: "open" # open | resolved_in_root | rejected | superseded
  root_revision_resolving_gap: null
```

Store these records in `proposal.root_domain_gaps`. They request root-domain governance; they are
not permission to emit `is core` in the current proposal.

### 10.3 Per-concept feedback records

Store standalone project feedback as a comment bundle with an exact revision or document snapshot. Use the [project review format](../docs/PROJECT_REVIEW.md) and preserve the original review record IDs.

Each comment must remain addressable and auditable:

```yaml
- comment_id: "fb-concept-004"
  author: "reviewer or community identifier"
  iteration: 1
  proposal_revision_id: "domain-slug-r1"
  target: "concept-0001"
  field: "semantic_coordinates.kind"
  stance: "question | support | object | request_change"
  comment: "Why is this a process rather than an event?"
  evidence_refs: ["ev-014"]
  proposed_change: "Reclassify as event and add temporal boundary criteria."
  proposed_action_ids: ["action-0007"]
  status: "open" # open | accepted | rejected | superseded | resolved
  resolution: null
  resolved_in_iteration: null
```

A resolution must explain the decision, cite supporting evidence, and name the iteration that
implemented it. Never erase rejected comments; retain them in the history.

### 10.4 Corpus-level feedback records

Use corpus feedback for missing dimensions, wrong boundaries, systemic categorization problems,
ordering, naming policy, duplicated concepts, domain placement, and source-policy concerns:

```yaml
- comment_id: "fb-corpus-002"
  author: "community working group"
  iteration: 1
  proposal_revision_id: "domain-slug-r1"
  target: "corpus"
  area: "coverage | structure | dependency_order | naming | source_policy | alignment"
  stance: "request_change"
  comment: "The proposal models outcomes but omits the agents and processes that produce them."
  affected_asset_ids: ["concept-0042"]
  proposed_change: "Repeat extraction phases B and C for agency and process dimensions."
  proposed_action_ids: []
  status: "open"
  resolution: null
  resolved_in_iteration: null
```

### 10.5 Successive-iteration protocol

When community feedback is returned with a previous corpus:

1. ingest the previous YAML as an immutable baseline; never edit or replace an earlier revision;
2. copy it to a new working revision with a new `revision_id`, incremented `iteration`, and
   `supersedes_revision` pointing to the baseline;
3. preserve `asset_id`, `evidence_id`, and `comment_id` values; change an asset's
   `qualified_name`, not its ID, when renaming it;
4. ingest new feedback by appending comment records and linking them to the exact revision, target,
   and field reviewed;
5. normalize every accepted requested change into one or more typed action records; comments state
   intent, while actions specify a deterministic mutation;
6. detect conflicting comments/actions, overlapping field patches, stale preconditions, missing
   targets, and changes that would violate tier or dependency constraints;
7. obtain explicit reviewer decisions for semantic actions, including changes to category,
   definition, parentage, `equals`, tier, endpoints, or lifecycle; reject any domain action that
   attempts to add `is core` and convert the need into a `root_domain_gap`;
8. apply approved actions to the working revision, update all internal references by `asset_id`,
   and record action outcomes without deleting the action requests;
9. rerun tier ancestry, reference, category, ambiguity, pairwise orthogonality, dependency, naming,
   and ordering validation for every changed concept, its close conceptual neighbors, and all of
   its downstream dependents;
10. require a recorded reviewer decision for every applicable `equals_vs_is_review_required` flag,
    preserving the articulated expression even when a jargon name is accepted;
11. populate `change_log.feedback_resolved` and `change_log.actions_applied`, retain unresolved
    items in `iteration_control`, and set `next_iteration` so further review has an explicit place;
12. serialize and schema-validate the new revision, then link it to the applicable `Flow.Stage` as
    a new `application/vnd.klab.proposal+yaml` attachment without replacing the prior revision's
    attachment; and
13. close the revision only after validation, while reopening corpus-level review whenever a local
    change alters category boundaries, naming policy, partitions, imports, tier ancestry, or
    dependency order elsewhere in the proposal.

If two review comments conflict, preserve both, state the conflict, identify the decision authority
or evidence needed, and leave the affected field `needs_review` until a recorded resolution exists.

Handle common concept changes as follows:

- **Rename:** preserve `asset_id`; update `qualified_name`; append the previous name and iteration
  to `name_history`; rewrite display-name and externalized syntax references; and separately decide
  whether the old name should remain as a worldview `equals` alias.
- **Delete:** never erase the record. Set `lifecycle.state: deleted`, record the iteration and
  rationale, remove it from active output/dependency order, and either redirect or block every
  dependent reference. Use `replacement_asset_ids` when successors exist.
- **Expand:** retain the same `asset_id` only when new evidence, boundaries, examples, clauses, or
  documentation clarify the same intension. Increment `record_version`. If the expansion changes
  identity, category, tier, or extension substantially, use `split`, `merge`, or replacement
  concepts instead of mutating the original silently.
- **Split:** create new immutable asset IDs, preserve the old record as deprecated or deleted,
  map it to all successors, and require reviewers to redirect each dependent reference explicitly.
- **Merge:** create or select a surviving asset ID, preserve all source records and provenance,
  record replacement mappings, and re-run ambiguity and orthogonality review.
- **Add:** allocate a never-before-used `asset_id`; do not recycle IDs from deleted or rejected
  records.

### 10.6 Typed actions and partial automation

Use a normalized action envelope so approved feedback can eventually drive tooling. At minimum,
support `add`, `rename`, `modify`, `expand`, `delete`, `deprecate`, `restore`, `split`, `merge`, and
`replace` operations.

```yaml
- action_id: "action-0007"
  proposal_id: "domain-slug-v1"
  base_revision_id: "domain-slug-r1"
  requested_in_iteration: 1
  requested_by_feedback_ids: ["fb-concept-004"]
  operation: "rename"
  target_asset_ids: ["concept-0001"]
  status: "proposed" # proposed | needs_review | approved | rejected | applied | failed | superseded
  semantic_review_required: true
  preconditions:
    expected_record_version: 1
    expected_record_hash: null
    expected_qualified_name: "domain:OldName"
    expected_lifecycle_state: "active"
  payload:
    new_qualified_name: "domain:NewName"
    retain_old_name_as_equals_alias: null # reviewer decision; never infer automatically
    field_patch: {}
    new_concepts: []
    replacement_asset_ids: []
  impact:
    internal_reference_updates: []
    external_reference_warnings: []
    downstream_asset_ids: []
  required_validations:
    - "name_unique"
    - "references_resolve"
    - "tier_ancestry_valid"
    - "semantic_review"
  approval:
    reviewer: null
    decision: null
    rationale: null
    decided_in_iteration: null
  apply_result:
    applied_revision_id: null
    applied_in_iteration: null
    changed_fields: []
    reference_updates: []
    validation_results: []
    error: null
```

Automation may safely normalize records, check preconditions, apply approved mechanical patches,
rewrite internal references keyed by `asset_id`, maintain name/lifecycle history, compute impact,
and run structural validation. It must not autonomously approve semantic changes. In particular,
choosing `is` versus `equals`, changing concept kind or tier, resolving ambiguous feedback, or
deciding whether an expansion preserves identity remains a reviewer action. Creating an `is core`
alias is not an available domain action at all; tooling must reject it and report a root-domain gap.

An apply tool should be transactional: validate the base revision and action preconditions, build a
candidate revision, apply actions in dependency order, run required validations, and publish the
new revision only if the whole approved batch succeeds. On failure, preserve the baseline, mark the
failed action with diagnostics, and leave unapplied actions available for the next iteration.

## 11. Minimal syntax guidance

The active grammar is the source of truth. These patterns are sufficient to make proposals
translatable while keeping YAML as the primary artifact.

### 11.1 Names and ontology preamble

- Ontology namespaces are lower-case identifiers or lower-case dotted paths.
- Concept names begin with an uppercase letter.
- Qualified references use `namespace:ConceptName`.
- Every `.kwv` concept declaration ends with `;`.
- `in domain` and `version` are mandatory in an ontology preamble; `using` imports complete
  namespaces.

```kwv
ontology freshwater.ecology
    "Concepts proposed for community review."
    using imod, earth
    in domain imod:Knowledge of imod:Biosphere
    version 0.1
;
```

### 11.2 Declaration skeleton

```kwv
<annotation>*
[abstract] [subjective] <type> <ConceptName>
    "Non-circular definition."
    [is <concept-ref> [within <concept-ref>]]
    [inherits <predicate-ref>, ...]
    [other compatible clauses]
    [metadata {...}]
;
```

Clause order is flexible in the grammar, but proposals should use parentage first, then
restrictions, effects and emergence, metadata, and child taxonomies. Each clause family occurs at
most once per concept definition.

The keyword supplies the declaration's foundational type through the root-domain binding.
Emit the optional `is` clause only when its full expression contributes a narrower meaning,
such as a named domain parent or a native bearer. Keep implicit ancestry in the proposal's
`type_inheritance` metadata. The [WaterFlow and Runoff example](#74-taxonomic-specialization-and-equivalence)
shows both choices.

For recognition only, a generalized-scope alias in the **root domain** uses the exceptional form:

```kwv
abstract thing Subject
    "The worldview-visible alias for any foundational subject."
    is core odo:Subject
;
```

This syntax must never be emitted into the domain ontology being proposed. Domain ontologies reuse
`imod:Subject` (or the actual root alias) in broad clauses; they do not repeat this declaration or
attach it as an explicit parent to every `thing`.

### 11.3 Representative declarations

The two hydrology processes below show where to stop at the keyword and where to name a parent.

```kwv
thing Reservoir
    "A bounded constructed substantial that stores a material in context."
    is infrastructure:StorageFacility
;

reactive agent ReservoirOperator
    "An agent that responds to reservoir conditions through operational actions."
    is management:Operator
;

temperature WaterTemperature
    "Temperature of a water body."
    is imod:Temperature of earth:WaterBody
;

process WaterMovement
    "Movement of water between locations."
;

process Infiltration
    "Ongoing movement of water into a permeable material."
    is hydrology:WaterMovement
    affects hydrology:WaterContent
;

event Flood
    "A bounded episode in which water inundates normally non-inundated subjects."
    is hydrology:HydrologicalEvent
;

structural relationship DrainsTo
    "A directed structural drainage connection."
    links earth:Region to earth:WaterBody
;

role WaterSupplier
    "A contingent role played by an entity that supplies water in a supply context."
    applies to infrastructure:Reservoir, infrastructure:Utility
;
```

Examples are illustrative. References, type compatibility, local concepts, and clauses must be
checked against the supplied ontologies and active services before claiming validity.

### 11.4 Observable expression patterns

```observable
domain:Predicate domain:HeadObservable;
domain:Quality of domain:Bearer;
type of domain:Identity;
change in domain:Quality;
domain:Relationship linking domain:Source to domain:Target;
```

Units, currencies, and ranges constrain representation rather than replace meaning:

```observable
climate:AirTemperature in degC;
economy:Revenue in EUR@2025;
ecology:HabitatSuitability 0 to 1;
```

Use explicit unit products such as `m*m` or `kg/(m*m*m)`. In the current grammar, `^` is followed
by another unit element, not a numeric exponent, so do not write `m^2` as if it were conventional
exponent syntax.

## 12. Validation gates

### 12.1 Evidence and scope

- Every proposed or reused concept has at least one evidence reference or is explicitly labeled a
  modeling choice.
- Definitions paraphrase sources without importing undocumented claims.
- Contested meanings, jurisdictional variation, and source disagreement remain visible.
- Dataset columns and method steps are not promoted without a domain-semantic rationale.

### 12.2 Tier integrity

- `requested_tier` is a positive integer and is not interpreted as confidence, maturity, or source
  quality.
- Every supplied ontology records its role, tier where applicable, version, and domain scope.
- A Tier-1 target receives its foundational ODO-IM ancestry from its declaration keyword; any
  additional explicit parent comes from an upper ontology that does not describe the same domain.
- A Tier-2+ request includes the mandatory authoritative Tier-1 ontology context for the same
  domain and all dependencies needed to interpret it.
- Every target concept is assigned to the requested tier and has a tier rationale.
- Every Tier-2+ target concept has a verified direct parent and a complete specialization path to a
  Tier-1 domain ancestor; relevant intervening tiers are present when that path uses them.
- Upper, Tier-1, and intervening-tier context concepts are reused as dependencies rather than
  duplicated in the target corpus.
- Missing Tier-1 context yields a blocked response with `missing_tier_1_context`, not speculative
  concepts.
- Gaps discovered in Tier-1 ancestry are reported as `upstream_gap` records for upstream governance.

### 12.3 Category integrity

- Every observable has one primary kind, perspective, dependence class, and arity.
- Every quality names plausible bearer types and value kind.
- Every process names its dependent context, participants, affected states, or event when known.
- Every event states temporal boundary and participation criteria when known.
- Every relationship has exactly one typed source and target in the proposal.
- Every bond identifies the participant types it binds while preserving its non-directional
  semantics; it is not assigned an artificial source or target.
- Every configuration states what it emerges from.
- Agents are supported by actual agentive characteristics.
- Roles are contingent; identities are classificatory; attributes are accidental; realms require
  spatial or conceptual within-realm membership of the bearer, not mere qualification.
- `type of` reifications remain separate from their identity taxonomies.
- Representative observation requests have justified contextualization types, contextual
  requirements, and collective follow-ups; categorization, classification, characterization,
  and transformation are distinguished as in Section 4.8.

### 12.4 Orthogonality and ambiguity

- Every concept has exactly one selected sense, primary category, and conceptual dimension.
- Every concept passes the single-meaning, discrimination, compositionality, non-redundancy, and
  category-stability tests, or remains explicitly unresolved and cannot be accepted.
- Polysemous source terms are represented by qualified, separately identified concepts rather than
  one definition that alternates between senses.
- Plausibly overlapping pairs are recorded in the orthogonality matrix and tested for independent
  variation in both directions.
- Taxonomic, dependent, derived, and compositional relations are explicit and are not mislabeled as
  failures of orthogonality.
- No unresolved pair remains `partially_overlapping`, `redundant`, or `conflicting` in an accepted
  corpus.
- Composite meanings use predicates, clauses, context, and unary operators unless the conjunction
  has stable, evidenced, and sufficiently central domain meaning to justify an addressable jargon
  term. Naming such a meaning is not misreported as a new orthogonal dimension.
- No concept is retained only to improve apparent coverage when it reduces clarity or independence.

### 12.5 Composition and alignment

- Each declaration keyword matches `semantic_coordinates.kind` and records
  `type_inheritance.odo_im_chain: implicit`.
- No proposal adds an explicit ODO-IM derivation solely to restate inheritance already established
  by the declaration keyword.
- Parent and clause-target types are compatible.
- Effective inherited bearers and complete boolean identity requirements have positive proof;
  compatible subtype, unknown membership and provable incompatibility have separate examples.
- Native process identity and affected-quality bearer obligations remain independently scoped.
- `is`, `equals`, `inherits`, predicate composition, and `of` are not conflated.
- Every `within` identifies its host construct and follows Section 8.4. Quantitative
  `within` retains two ordered identities and an extensive physical property; declaration
  `within` adds supported containment without replacing native inherency.
- Consequence declarations retain emergence ingredients, recipients, target inherency and
  application specialization separately. `requires` is not an execution trigger.
- A successful empty collective is distinguished from failed, partial or unknown discovery;
  no empty membership is used as evidence of a native quality value.
- Containment and conferral use the existing proposal fields described in Section 8.3;
  no undeclared fields are added to the closed version-1.3 schema.
- No target concept or action in a domain proposal contains `is core`.
- Every generalized-scope alias used by the proposal resolves to an `is core` declaration supplied
  by the root domain, with its foundational concept and allowed scope uses known.
- A missing generalized-scope alias is reported as a `root_domain_gap`, never declared locally.
- Equivalent meanings are reused; composite meanings are not duplicated as opaque atomic concepts.
- Every named compositional meaning preserves its full articulated expression and evidence of
  domain centrality, citation support, and expected use as a unit.
- Every applicable `equals_vs_is_review_required` flag has an explicit reviewer disposition:
  `keep_expression`, `alias_with_equals`, `specialize_with_is`, or `unresolved`.
- `equals` is selected only after equivalence of intension, extension, perspective, dependence,
  context, value space, and predicates has been considered; salience alone never proves equality.
- Causation, emergence, implication, disjointness, and partition completeness have explicit support.
- Authorities preserve externally governed identifiers.
- Every dependency exists, and the concept graph is acyclic and topologically ordered.

### 12.6 Syntax and operational honesty

- Namespace and concept names follow the current lexical rules.
- Candidate expressions have explicit grouping and modifier scope.
- Unary operator operands satisfy the intended semantic constraints.
- Each `.kwv` clause family appears at most once in a declaration.
- Imports and references are available.
- `syntax_status` accurately distinguishes not attempted, illustrative, parsed, adapted, and
  Reasoner-validated states.
- Parser success is never reported as proof of semantic or runtime support.
- Reports distinguish authoring templates from executable eligibility, record the accepted
  knowledge revision and source-bound diagnostics, and name the exact consistency scope tested.
- No report claims complete realm containment, resource-result typing, composed computation or
  value-operator binding enforcement from the model-bearer checks alone.

### 12.7 Review readiness

When delivering a project proposal, validate the [review manifest](../docs/PROJECT_REVIEW.md) and verify the hashes of the submitted proposal, base, candidate and any input manifests. A synthesis gets a new bundle and records all its inputs.

- Definitions include boundaries, examples, and counterexamples where useful.
- Extraction, category, alignment, unambiguity, and orthogonality confidence are separate.
- Alternatives and open questions are preserved.
- Named-composition decisions and their `equals`-versus-`is` rationale are preserved.
- Each concept and the corpus have feedback containers.
- Stable concept and feedback IDs survive iteration.
- Qualified-name changes preserve immutable asset IDs and name history.
- Deleted concepts remain as tombstones with impact and replacement information.
- Accepted feedback is normalized into typed actions with preconditions, approval, impact, and
  apply results.
- The change log connects accepted feedback to actual applied actions and revisions.
- Unresolved feedback and unapplied actions remain allocated to `next_iteration`.

### 12.8 Iteration and apply readiness

- Every complete or blocked proposal validates against
  `classpath:/schemas/llm/domain-context-proposal.schema.json` before `validation.schema_valid` is
  set to `true`.
- Every workflow-linked proposal is a `Flow.Stage` attachment whose media type is exactly
  `application/vnd.klab.proposal+yaml`; consumers do not infer proposal content from filenames.
- Each attached revision has a unique attachment identity and checksum and retains its internal
  `proposal.id`, `revision_id`, iteration, and `supersedes_revision`; attaching a new revision does
  not overwrite or mutate an earlier attachment.
- A Workflow Manager apply action selects an explicit proposal attachment and independently checks
  schema validity, revision/action preconditions, reviewer approval, and authorization. Attachment
  presence by itself is not approval.
- `proposal_schema` and `context_pack_version` match the schema resource and its declared version.
- Every record in `assets` matches exactly one `asset_type` subschema; concept-only fields are not
  used as an untyped substitute for namespace or model proposal data.
- Proposal IDs remain stable, revision IDs are unique, and `supersedes_revision` forms an acyclic
  revision chain.
- Asset IDs are unique and immutable; qualified names are unique among active assets.
- Every feedback and action ID is unique, and every referenced revision, concept, field, evidence
  item, and predecessor exists.
- Every applied action was approved when semantic review was required and satisfied its base
  revision, record-version/hash, name, and lifecycle preconditions.
- Rename actions preserve asset IDs, append name history, and update all internal references.
- Delete actions retain tombstones and leave no unresolved active dependent reference.
- Expand actions preserve the concept's intension; identity-changing expansions are represented as
  split, merge, or replacement operations.
- Applied action batches record impact and validation results, and actions are ordered so additions
  and replacements precede dependent rewrites and deletions.
- A failed action batch does not publish a partially modified revision.
- `iteration_control`, concept feedback, action status, lifecycle history, and `change_log` agree on
  which changes were proposed, approved, applied, rejected, failed, or deferred.

## 13. Required final narrative

Accompany the structured corpus with a concise report containing:

1. scope, requested tier, target community, source policy, and ontology-context manifest;
2. tier validation, including mandatory Tier-1 context and representative ancestry paths;
3. declaration-keyword inheritance assumptions, root-domain generalized-scope aliases reused, and
   any `root_domain_gap` reports;
4. the dominant structural and functional perspectives in the domain;
5. coverage by observable and predicate category, with representative contextualization mappings,
   examples, and their bearer, endpoint, scale, or temporal requirements;
6. a dependency-ordered walkthrough of proposed concepts;
7. concepts reused from supplied upper/Tier-1/intervening ontologies and newly proposed concepts;
8. upstream gaps that require a broader-tier governance decision;
9. key derivations using unary operators or composition;
10. compositional meanings proposed as named domain jargon, their salience evidence, and pending or
   completed `equals`-versus-`is` decisions;
11. the orthogonality audit, including splits, merges, compositions, and unresolved overlaps;
12. iteration changes, unresolved feedback, proposed/applied actions, renames, deletions,
    expansions, and replacement mappings;
13. ambiguities, competing articulations, and evidence gaps;
14. validation performed and validation not performed; and
15. specific questions for community review at both concept and corpus level.

The report must not hide uncertainty behind polished prose. A smaller, coherent proposal with
traceable gaps is preferable to a large taxonomy built from weak lexical associations.

## 14. Compact instruction to the analyzing agent

> Analyze the supplied literature as evidence about observable meaning, not as a bag of terms.
> First validate the requested tier. A Tier-1 declaration's keyword supplies its foundational
> ODO-IM inheritance through the root-domain binding. Write `process WaterFlow;` when the keyword
> supplies all the ancestry. Add a named parent for a genuine specialization of an upper concept
> outside the domain. Preserve a parent expression that defines a bearer or another restriction.
> Every Tier-2+ request must include the authoritative Tier-1
> domain ontology context, and every proposed lower-tier concept must expose a complete
> specialization path to Tier 1. If that context is missing, return `missing_tier_1_context` and no
> concept corpus; never invent the foundation. Keep context concepts out of the target list unless
> their revision is requested. `is core` is legal only in the root domain and must never be emitted
> by a domain proposal. Reuse supplied root aliases for broad clauses such as `applies to
> imod:Subject`; if a required alias is missing, report a `root_domain_gap`.
> Extract independent structural subjects and agents, bounded functional events, dependent
> qualities and processes, binary structural and functional relationships/bonds, emergent
> configurations, and the four refining predicate dimensions: identity, realm, attribute, and
> role.
> Apply Section 8.2: containment is observational, not spatial enclosure or parthood.
> Configurations emerge through DETECTION; models resolve them afterward, never instantiate
> them. Apply the consequence contracts in Section 8.3: successful root commits trigger
> guarded, observer-preserving assessment, and declarations alone do not prove execution.
> Preserve canonical direction, additive asserted contracts and legal successful empty
> collectives; do not invent runtime containment routes or confuse native `of` with `within`.
> Preserve inherited boolean bearer-identity obligations; distinguish abstract categories from
> explicit abstractness and concrete identity fulfillment. A realm commits the bearer to being
> within it spatially or conceptually, not merely computed from or associated with it. Prove
> model dependency eligibility before distance; preserve valid namespaces alongside rejected ones.
> State required resource/computation/binding checks and the exact validation scope honestly.
> For every candidate, assign perspective, dependence arity, bearer/participants/endpoints,
> value kind, upper alignment, predicates, clauses, evidence, rationale, alternatives, and separate
> confidence scores. Relate representative composed requests to the contextualization categories
> in Section 4.8; distinguish instance creation, explanation, quality values, predicate attribution,
> transformation, and temporal simulation, with their contextual requirements and follow-ups.
> Internal unambiguity is a hard gate: split, qualify, or defer every candidate
> with more than one interpretation. Subject to source faithfulness, maximize orthogonality by
> testing plausible concept pairs for independent variation and recording every taxonomic,
> dependent, derived, compositional, overlapping, redundant, or conflicting relation. Prefer reuse,
> composition, and valid unary derivation—especially `type of` for observable reification of
> identities—over redundant or bundled atomic concepts. A crucial, repeatedly cited compositional
> meaning may nevertheless receive a stable domain term: preserve its full expression, document
> source diversity and domain centrality, and flag it for mandatory `equals`-versus-`is` review so
> reviewers can choose a genuine alias, a specialization, or the expression alone. Produce the
> versioned YAML corpus in dependency order, retain unresolved issues, and support auditable
> feedback on each concept and on the overall structure. Across iterations, preserve immutable
> asset IDs and prior revisions; normalize accepted feedback into typed actions for add, rename,
> modify, expand, delete, deprecate, restore, split, merge, or replacement. Keep name and lifecycle
> history, update internal references, validate impacts, and automate only approved mechanical
> changes—semantic decisions remain reviewer-controlled. Emit `proposal_schema`, use the
> discriminated `assets` array, and validate every complete or blocked revision against
> `classpath:/schemas/llm/domain-context-proposal.schema.json` before semantic review. Treat any
> proposed k.LAB syntax as unverified until it has passed the corresponding parser, adaptation, and
> Reasoner checks.
