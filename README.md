# k.LAB services

`klab-services` is the Java 21 reference implementation of k.LAB's distributed semantic-modelling and digital-twin service stack, version 1.0. The version of k.LAB in daily use is still 0.11, in the separate [klab](https://github.com/integratedmodelling/klab) repository, currently in maintenance-only mode. Version 1.0 is used in pilot projects and will become the official k.LAB release as soon as practical.

To make your first observation in Modeler, work with digital twins, or build a Java client, start with the [k.LAB Handbook](https://integratedmodelling.github.io/klab-handbook/).

To turn a k.IM project into one working twin for a specific decision, start with [Deploy one twin for a decision](docs/DIGITAL_TWIN_DEPLOYMENT.md#deploy-one-twin-for-a-decision).

k.LAB accepts an observation request expressed as meaning in context -
conceptually, `observe <observable> in <context>` - and turns it into a
semantically validated, executable dataflow that creates live scientific artifacts resolving the request. The [observable expression language](docs/OBSERVABLES.md) supplies the query and semantic annotation grammar used to express meaning and catalog candidate assets. The result of an `observe` query is an _observation_, hosted in a _digital twin_ of configurable persistence, indissolubly linked to its semantics, provenance and lifecycle state. The k.LAB paradigm enables independent providers to contribute data, models, components and compute to a shared semantic knowledge commons, and make it immediately actionable without moving every asset into one platform or specifically planning for interoperability.

The current architecture separates four kinds of artifacts, whose ownership is assigned to different services:

```text
Resources -> projects, data, models, components and adapters
Reasoner  -> worldview semantics and context-appropriate strategies
Resolver  -> resolution graphs and executable dataflows
Runtime   -> sessions, digital twins, execution, storage and provenance
```

The services are used through an Engine process, which authenticates a human user, institution or agent, discovers services (possibly also starting local instances) and creates an initial _user scope_ that gives access to coordinated pathways across services to implement the k.LAB observation workflow. User, session and context scope abstractions are used to drive the workflow, preserving identity, permissions, service selection and digital-twin position across process boundaries.

For the conceptual and architectural overview, read [docs/KLAB.md](docs/KLAB.md). For a code-oriented trace of the service stack, read [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

The [reasoner documentation](docs/REASONING.md) covers semantic APIs, assisted observable
composition, source-aware document validation, knowledge loading and caching.

The [ontology review pilot](ONTOLOGY_REVIEW_PILOT.md) supports editor-led proposal preparation,
reviewer/community iterations and protected persistent feedback.

To follow the central observation process, start with the
[observable-to-contextualization mapping](docs/OBSERVABLES.md#12-from-observable-meaning-to-contextualization-type),
then read [observation strategies](docs/OBSERVATION.md) for worldview strategy selection,
recursive resolution, graph composition and execution limits. [Resolver internals](docs/RESOLUTION.md) covers coverage, dataflow compilation,
transport, and runtime integration. Proposed strategy syntax is distinguished from implemented behavior.

## User-facing languages

The semantic commons is instrumented through three languages, all sharing one common
_observable_ syntax to express meaning. Assets written in these languages are assembled into versioned, peer-reviewed projects, which are hosted, managed and indexed by Resources services. The latter make them available as semantic assets to their intended communities, forming the k.LAB semantic web.

| Language | Layer and purpose |
| --- | --- |
| [Observable expressions](docs/OBSERVABLES.md) | Shared semantic query and asset-description syntax. inherited by all three languages |
| [Value operators](docs/VALUE_OPERATORS.md) | Language and transport audit, resolution stages and composer acceptance tests |
| [Worldview ontology language](docs/ONTOLOGY_LANGUAGE.md) (`.kwv`) | Defines the concepts and relationships maintained by a worldview community |
| [k.IM](docs/KIM.md) (`.kim`) | Publishes context-explicit models, including resource annotations, algorithms with dependencies, and semantic bridges to external services and models |
| [k.Actors](docs/AGENTS.md) (`.kactor`) | Gives observations, digital twins, users, and sessions reactive behavior, enabling agent-based models, interactive applications and monitoring systems. Also provides a k.LAB-aligned host language for scripts and unit tests. |

Observable expressions are used directly to specialized concepts in `.kwv` definitions and in `.kim`
models to annotate resources and outputs, and to specify dependencies. In value positions, such as in function parameters or metadata, they are written as `{{ ... }}` semantic literals;
k.Actors uses only this literal form. Together the languages separate shared
meaning, ways of producing observations, and behavior after observations enter
a digital twin.

Worldview projects also supply [observation strategy documents](docs/OBSERVATION.md), parsed by
the observation grammar in the sibling `klab-languages` repository. These guide how the Reasoner
and Resolver select and combine methods for a request; k.IM models provide the concrete methods.
The observation grammar also defines a separate dataflow form for execution plans.
The [strategy language guide](docs/OBSERVATION.md#language-guide) documents structural
matching, guarded setup, named producers and implicit final output. The
[composition and execution limits](docs/OBSERVATION.md#composition-and-execution-limits)
distinguish accepted syntax from executable lowering routes.

The [pattern matching contract](docs/OBSERVATION.md#names-setup-and-matching) separates
strategy patterns from shared observable expressions. The
[provenance-to-dataflow builder](docs/OBSERVATION.md#provenance-to-dataflow-builder)
describes reconstruction requirements: dependency closure, submitted inputs, actual methods,
versions, identities and support. Graph extraction, source generation and general import/replay
are separate capabilities; a serialized resolution response is not a complete reproduction.

## Repository layout

| Module | Purpose |
| --- | --- |
| `klab.core.api` | Portable, no-dependencies service contracts, scopes, language objects, observations, dataflows and digital-twin APIs. |
| `klab.core.common` | Shared domain implementations and utilities; import to implement any client infrastructure. |
| `klab.core.services` | Service bases, clients, scope management and common service infrastructure. Import to develop k.LAB extensions and components. |
| `klab.services.resources` | Resource, workspace, project, component and adapter management. |
| `klab.services.reasoner` | Worldview loading, semantic inference and observation strategies. |
| `klab.services.resolver` | Context-sensitive resolution graphs and dataflow compilation. |
| `klab.services.runtime` | Digital twins, knowledge graphs, transactions, scheduling, execution, storage and provenance. |
| `*.server` modules | Stand-alone server applications for the corresponding core services |
| `klab.modeler` | Modeler-side orchestration and support for modeling workflows. Base for user-facing IDEs and command-line drivers. |
| `klab.cli` | Command-line tooling (will probably be provided separately). |
| `klab.distribution` | Distribution and local service-stack management |
| `support` | Graph database, language-server and AMQP messaging support modules for local deployments. |

The k.LAB Modeler IDE, a specialized Maven plug-in to aid deployment and testing, and several plug-in components are available in this same Github repository as separate projects. New component repositories can be bootstrapped with the sibling `klab.component.archetype`; see the [Maven and component archetype guide](docs/MAVEN.md).

## Build

Contributors working on observation, resolution or validation should start with the [performance checklist](AGENTS.md).

The project uses Maven and requires JDK 21. From the repository root:

```powershell
.\mvnw.cmd clean install
```

The build is a multi-module reactor and may require access to configured snapshot repositories and sibling k.LAB language artifacts. Use targeted module builds while developing when the complete dependency set is not available, for example:

```powershell
.\mvnw.cmd -pl klab.services.resolver -am test
```

For a deployable server distribution, use `.\mvnw.cmd -Pwebui clean install` to include the dashboard assets required at server startup. The [deployment guide](docs/DEPLOYMENT.md) covers product installation, service certificates and network setup.

No release is available yet, but the artifacts are deployed as SNAPSHOTs in the Maven Central snapshot repository.

### Recovering a faulty language snapshot

The Resources build checks the resolved language JARs for Eclipse compiler error
stubs, including when tests are skipped. A stub in `SemanticSyntax$ConceptData`
can abort workspace loading as soon as an unnamed model needs a generated name.
The build diagnostic identifies the JAR and class.

Rebuild the matching `klab-languages` revision in a clean checkout with JDK 17.
Keep the build output separate from any active IDE compilation. For an affected
Observable JAR, run this from the language repository root.

```powershell
.\mvnw.cmd -pl org.integratedmodelling.languages.observable.target,org.integratedmodelling.languages.observable -am clean install
```

Check the rebuilt JAR before publication. With the two repositories side by
side, run the same check from the language repository root.

```powershell
java ..\klab-services\tools\validation\CheckLanguageBinaries.java .\org.integratedmodelling.languages.observable\target\org.integratedmodelling.languages.observable-1.0.0-SNAPSHOT.jar
```

For local recovery, rebuild the services with JDK 21 and `-nsu` to keep Maven
from refreshing the faulty snapshot. For a shared deployment, publish the
corrected **Maven** snapshot to the repository used by CI. Updating the Eclipse
p2 site alone leaves the service dependency unchanged. Once the new snapshot
is available, use `-U` to refresh it when rebuilding the service images.

## Documentation

- [Semantic context pack](llm/README.md): human and MCP reading paths, semantic contracts, and domain-ontology proposal reference and schema
- [k.LAB technical note](docs/KLAB.md): the semantic commons, service architecture, federated network and composable digital twins
- [Architecture](docs/ARCHITECTURE.md): service ownership and end-to-end observation lifecycle
- [Deploying and operating k.LAB](docs/DEPLOYMENT.md) covers individual providers, full installations and the network Hub, including monitoring and recovery.
- [Operating federated twins](docs/FEDERATED_TWINS_OPERATIONS.md) covers installation, ZooKeeper and CDS, monitoring, and recovery.
- [Observable expressions](docs/OBSERVABLES.md), [worldview ontologies](docs/ONTOLOGY_LANGUAGE.md), [k.IM](docs/KIM.md) and [k.Actors](docs/AGENTS.md): the user-facing language guides
- [Semantic modeling](docs/SEMANTIC_MODELING.md) and [ODO-IM](docs/ODO_IM.md): the conceptual knowledge model
- [Resources](docs/RESOURCES.md): resource service contract
- [Reasoning](docs/REASONING.md): reasoner service and client APIs, semantic composition, document validation and knowledge lifecycle
- [Resolution](docs/RESOLUTION.md): resolver internals, dataflow compilation, limitations and tests
- [Observation strategies](docs/OBSERVATION.md): observation lifecycle, executable strategy language, collective selection, composition and execution limits
- [Classification and characterization](docs/CLASSIFICATION.md): completed semantic-update lifecycle, classifier contracts, atomic persistence, and provenance
- [Consequences](docs/CONSEQUENCE_ENGINE.md): post-commit configuration detection, conferral, implication, change and uncertainty, with [capabilities and limits](docs/CONSEQUENCE_ENGINE_STATUS.md)
- [Connections](docs/CONNECTION.md): completed relationship and bond instantiation, endpoint resolution, acknowledgement, and persistence
- [Running strategy example](docs/OBSERVATION_STRATEGIES_EXAMPLE.md): supplied strategy corpus, comparative translation, and required compatibility cases
- [Draft observation grammar](docs/grammar/README.md): evolving Observation.xtext sketch, strategy/context/dataflow fixtures, and integration requirements
- [Scopes](docs/SCOPES.md): identity, propagation and digital-twin lifetime
- [Storage](docs/STORAGE.md) and [provenance](docs/PROVENANCE.md): runtime state and traceability
- [Statistics and credits proposal](docs/STATISTICS_AND_CREDITS.md) and [Stage 0 reference workloads](docs/STATISTICS_STAGE_0.md) cover usage, attribution, incident investigation and Hub migration.
- [Operating Statistics](docs/STATISTICS_STAGE_1.md) covers Runtime enrollment, the outbox, incident journal and PostgreSQL service.
- [Stage 2 measurements](docs/STATISTICS_STAGE_2.md) describes actual work, attribution, observation geometry and the administrator totals API.
- [Stage 3 credits](docs/STATISTICS_STAGE_3.md) covers the credit ledger, cost policies, receipt explanations, simulation and corrections.
- [Stage 4 reporting](docs/STATISTICS_STAGE_4.md) covers the explorer, spatial and temporal queries, CSV exports, CLI, account statements and restricted Runtime investigations.
- [Stage 5 Hub integration](docs/STATISTICS_STAGE_5.md) covers the portal, registration sync, reporting scopes, cutover and rollback.
- [Agent compiler](docs/AGENT_COMPILER.md): k.Actors runtime and behavior execution internals
- [Components](docs/COMPONENTS.md): plug-ins, adapters and service extensions
- [Maven and component archetype](docs/MAVEN.md): generate, package, test and publish component projects

## Status

This repository is under active development toward the k.LAB 1.0 architecture. The four core service APIs and implementations are present, but not every network capability is complete. In particular, global semantic and capability discovery is planned work, and some external dataflow transport and execution paths remain transitional. The older node/engine terminology describes pre-1.0 deployments and should not be used as the organizing model for new code.

k.LAB is licensed under the [GNU Affero General Public License v3](LICENSE.txt). Project and partnership information is available from [Integrated Modelling](https://integratedmodelling.org/).
