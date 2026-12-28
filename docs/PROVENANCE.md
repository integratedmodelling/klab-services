# Provenance and the lifecycle of knowledge

For [distributed measurements](DISTRIBUTED_QUALITY_RESOLUTION.md), follow each
entry to the actual member and its native quality for execution provenance.
The virtual query owns no new quality storage. A mapped container output has
its own producing model, and typed `AFFECTS` links identify the cohort,
candidate observations and native measurements used by the projection.

The science that addresses the life cycle of scientific artifacts from their source through their transformation, analysis, and interpretation is named **provenance**, and provides a useful starting point to clarify the rationale of semantic modeling. The provenance conceptual model (our reference is the [Open Provenance Model - OPM](http://openprovenance.org)) provides terminology to refer to this process, such as _entity_ for any scientific artifact that can be stored and communicated, and _activity_ for any process that produces an entity from zero or more others. Semantic modeling builds on provenance to enable a scientific process that hinges on the _meaning_ associated with every scientific entity and activity. We argue that the re-elaboration of the scientific process made in semantic modeling meets, _by design_, all the [FAIR](http://go-fair.org) (Findable, Accessible, Interoperable and Reusable) principles, and can greatly enhance the return of investment of science by easing communication across disciplines and societal sectors, and ensuring the longest useful life for its products, beyond the original rationale for their production.

As described more formally in the [k.LAB core ontology (ODO-IM)](https://github.com/integratedmodelling/odo-im) and its [documentation](ODO_IM.md), semantic modeling extends the terms of the Open Provenance Model as follows:

* *Resource* is the equivalent of the OPM _entity_, representing any communicable, storeable artifact that embodies scientific knowledge - such as a dataset, report or
equation. Resources are always semantically characterized by the concept
they describe (the _observable_) and are intended as directly
_actionable_, i.e. machine-readable in all of their parts and
implications with no need for human intervention. Resources are _published_ online with their metadata and are identified by an unmodifiable Uniform Resource Name (URN).
* *Contextualization* is the semantic equivalent of the OPM _activity_,
representing the production of a Resource (using zero or more other
Resources) and recognizing that a Resource that serves as _context_ must
be provided (_acknowledged_) by the observing agent to bootstrap the
process.
* *Description* is the semantic equivalent of the OPM _plan_, linking a
semantic statement (the _observable_) to a computational strategy to
build a Resource that represents it. Descriptions can be stored online and perused by a machine-driven process to produce resources based on a semantic query for their observable in a chosen context.

Based on these definitions, semantic modeling proceeds by enabling two main tasks:

. the definition of _observable expressions_, which carry the meaning of observable concepts and allow modelers to capture complex meanings and linguistic distinctions
commonly adopted in day-to-day scientific practice;
. the definition of _models_, statements that embody methodological "recipes" (corresponding to Descriptions, or semantically-enabled OPM Plans) that have observable expressions as inputs and outputs, representing synthetic statements of scientific methods that are normally only expressed as non directly actionable artifacts, such as equations in scientific articles or complex computer code.

## How provenance is collected and propagated

Runtime records both production of observations and changes to existing observations. Execution
activities have contextualization-specific types and typed Activity-to-Observation effects;
classification records CLASSIFIED with before/after semantics on the same member identity.
Characterization records CHARACTERIZED only when work actually executes successfully. An explicit
no-model resolution outcome records absence of explanation without inventing an execution effect.

Parent-to-child TRIGGERED links record causal hierarchy. HAS_PLAN connects an activity to its
actuator plan; CONTEXTUALIZED_BY connects an observation to its implementation. These links are
not interchangeable with membership or deletion ownership. The [knowledge graph guide](KNOWLEDGE_GRAPH.md#contextualization-activities-and-effects)
defines their exact directions and transactional semantics.

A child activity may finish after staging its work. Only the enclosing root commit makes semantic
updates and their effect links durable. Clients must consume commit changes rather than infer
persistence from an intermediate completion message. Detached FlowCharts on resolution and
execution activities document the accepted resolution graph and contextual plan, respectively;
optional descriptions remain human-readable text. See [FlowCharts](FLOWCHARTS.md).

The proposed [provenance-to-dataflow builder](OBSERVATION.md#provenance-to-dataflow-builder)
selects a committed knowledge-graph snapshot, follows executable dependencies, assembles the
recorded computation fragments, closes references, and creates a validated portable Dataflow.
Submitted objects without producing computations become typed `define` inputs. The resulting
observation-language source and payload manifest can then be registered and annotated as a
Resource for persistence and replication. These are planned capabilities, not completed export
behavior.

Reconstruction requires actual input/output bindings, context identities, computation parameters
and versions, support/mediation, and completed continuation results. Generic activity labels and
timestamps cannot replace that evidence. Missing provenance must yield an explicit incomplete
export rather than an invented method. Strict replay fixes recorded choices; an adaptive plan
explicitly permits later resolution and records the new choices as additional provenance.

## Process initialization and simulation

A process initialization records existence and occurrence activation without inventing a
numerical process INIT state. Occurrence registration retains that initialization's durable
identity in the same root commit. Scheduled SIMULATION activities execute in independent
transactions and link causally to it, including after supported scheduler recovery. A separate
numerical contextualizer node on the process is not required for that causal link.

The selected Agent identity or known-null is retained in creation/execution provenance. Recovery
uses that evidence rather than the current default observer. Conflicting, inaccessible or
explicitly mismatched activation evidence fails rather than inventing a parent or perspective.

## Event instantiation and individual boundaries

Event instantiators have scheduled interval executions and batch-production provenance.
Produced individuals have their own resolution/preparation and START/END execution records.
Their positive-duration period is not the same as either instantaneous boundary notification.
Start/end completion flags and observed-event journals are distinct from the instantiator's
interval progress. See [Occurrence scheduling](OCCURRENCE.md).

## Consequence provenance

Consequence work starts after its triggering commit. CONSEQUENCE_SUBMISSION distinguishes its
root attempt while scientific activities retain their actual types. Cause metadata and TRIGGERED
links connect the new commit to its trigger. Authorization remains with the requesting user;
automatic work is attributed to k.LAB. A failed later consequence leaves committed history intact.
See [Consequence engine](CONSEQUENCE_ENGINE.md).

## Resource provenance

Resource lineage belongs to the resource/adapter contract and must be carried into actual
execution provenance. A resource URN or declared method alone cannot certify that its data were
used successfully in a particular observation, support or semantic context.
