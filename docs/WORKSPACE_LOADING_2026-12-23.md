# Resources workspace loading, 23 December 2026

The [earlier constructor comparison](CONTROLLED_STARTUP_2026-12-23.md#resources-constructor)
measured 9.868 s inside `new WorkspaceManager(...)` after instance indexing was added.
That interval starts before the language parsers are created. It ends before
workflow setup, classpath discovery, components or HTTP readiness.

In the second comparison the built-in timer measured a warm median of 9.987 s
before and 8.844 s after. Both series favored the optimized code in two of three
warm pairs. The effect on elapsed time is less certain than the reductions in
declaration visits and allocation. In particular, the first optimized launch
was slower in both series. These figures measure the workspace portion of startup
in isolated JVMs.

## Where the time goes

The nearest reproduction, baseline trial A1, took 9.935 s. The first column below
is one additive breakdown. The other two columns show independent medians of
three fresh-JVM restarts after a first launch per variant.

| Phase (s) | A1 | A before | B optimized |
| --- | ---: | ---: | ---: |
| Xtext, Guice and EMF setup | 4.790 | 4.288 | 4.221 |
| Parsing 65 source documents | 1.908 | 1.515 | 1.644 |
| Rebuilding project and document dependencies | 0.130 | 0.084 | 0.107 |
| Language syntax construction and checks | 0.870 | 0.900 | 0.811 |
| Translation into k.LAB beans | 0.710 | 0.800 | 0.689 |
| Semantic validation visitors | 0.624 | 0.720 | 0.416 |
| Configuration, storage, registration, metadata and residual work | 0.903 | 0.656 | 0.727 |
| **Whole workspace** | **9.935** | **8.964** | **8.852** |

The syntax constructors perform language checks before the semantic visitors.
Together those two phases took 1.620 s before and 1.261 s after, using medians
of the combined intervals. Translation can also report diagnostics. The project
graph includes version checks and project resolution. In A1 it took 124 ms.
The two document graphs, cycle checks and topological traversal took another
6 ms. Both builds parsed 65 documents, checked 73 graph edges and performed 65
semantic document visits. There is little startup time to recover from graph sorting.

### Work removed

* The four dependent Xtext language setups each initialized the Observable grammar,
  which the workspace had already registered. The generated setup classes in the
  packaged JARs call `ObservableStandaloneSetup.doSetup()`, then `createInjector()`
  and `register(injector)`. The workspace now runs the common prerequisite once.
  Each child still creates its own injector, registers its own EMF factory and service
  provider, and receives its parser and grammar services. Standalone parser construction
  retains the complete setup. Recheck this sequence when upgrading the language JARs.
* During bulk validation, [WorkspaceManager](../klab.services.resources/src/main/java/org/integratedmodelling/klab/services/resources/storage/WorkspaceManager.java)
  builds a lazy name index per ontology object for each pass over the ontology,
  namespace or strategy collection. It preserves current-document priority, live
  ontology iteration order, bare and qualified names and the first depth-first match.
  A new pass starts empty. Individual edits use the existing search. The index never
  stores validation results, authority decisions, unresolved answers or executable
  admissions.
* [KimObservableVisitor](../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/language/KimObservableVisitor.java)
  checks for an empty diagnostic collection before building a suppression path.
  Every validation callback still runs. For nonempty diagnostics the warning
  suppression rule, lexical context and error delivery remain unchanged.

A separate Java Flight Recorder run on the original code sampled allocation and
execution during workspace construction and eight reloads. It identified repeated
qualified-name construction in declaration searches and path building for empty
diagnostics. Counter probes were then run separately on both builds, once at
construction and on two reloads. Each of the three passes gave the following counts.

| Per load | A | B |
| --- | ---: | ---: |
| References resolved / concept lookups | 1,635 / 1,508 | 1,635 / 1,508 |
| Ontology probes in the existing lookup order | 10,148 | 10,148 |
| Declaration visits for those lookups | 297,306 | 1,659 |
| Per-ontology indexes built | 0 | 51 |
| Suppression paths built for empty diagnostics | 7,476 | 0 |
| Error-bearing documents | 0 | 0 |

The 51 indexes reflect independent validation passes over the same stable input.
They are released at pass completion. No daemon-wide state, dependency upgrade,
serialized field, cache key or provider call was introduced.

## Controlled comparison

The two builds used Java 21.0.6 with the same `202612231248` Resources distribution
and the current indexed `ResourcesProvider`. A used the workspace manager and
visitor immediately before this change. B used the edited classes. Both loaded
isolated copies of `imod` and `klab.staging.vxii` with the same 82 files, relative
paths and modification times. The fixture used actual database and parser code
with a mocked service scope, local files, no Git checkout and no component updates.
Only benchmark JVMs were pinned to logical processors 8 and 10 (mask 1280) with
AboveNormal priority. Only one trial ran at once. The live services stayed running.

Both series used
`-Xms1g -Xmx2g -XX:ActiveProcessorCount=2 -XX:+UseG1GC -XX:ParallelGCThreads=2 -XX:ConcGCThreads=1 -XX:CICompilerCount=2`.
Trial zero is shown separately. Each subsequent restart kept that variant's
private storage. The filesystem cache was left in place.

### Detailed timing

Temporary probes around the actual constructor and load sites accumulated wall
time, CPU time and thread allocation. The whole-workspace interval excluded
printing metrics and sampling host load. Parsing includes error extraction for the four source kinds. Dependency timings cover project ordering,
graph construction and traversal, excluding the validation loop bodies. Document
setup, listing, reads outside parser calls and other unassigned time fall in the
residual row. The load order was A0, B0, A1, B1, B2, A2, A3, B3.

| Series | First (s) | Restart 1 (s) | Restart 2 (s) | Restart 3 (s) | Warm median (s) |
| --- | ---: | ---: | ---: | ---: | ---: |
| A | 7.641 | 9.935 | 8.088 | 8.964 | 8.964 |
| B | 10.164 | 8.852 | 9.714 | 6.220 | 8.852 |

| Warm median | A | B |
| --- | ---: | ---: |
| Whole-machine CPU during workspace construction | 67.2% | 73.9% |
| Process CPU (s) | 15.500 | 15.109 |
| Loading thread CPU (s) | 5.203 | 5.593 |
| Thread CPU for the four dependent parsers (s) | 0.857 | 0.654 |
| Thread CPU for semantic visitors (s) | 0.453 | 0.264 |
| Loading thread allocations (KiB) | 254,979 | 225,670 |
| Parser setup allocations (KiB) | 111,270 | 100,364 |
| Visitor allocations (KiB) | 36,759 | 18,820 |

The visitor median fell 42.2%. Total elapsed time fell 1.3% in this series, within
the observed run-to-run variation. Timings for the unmodified parsing and ordering
work also varied. The extra 0.390 s of loading thread CPU in the medians did not
come with additional document or reference visits. The two changed phases used less
thread CPU in each of the three warm pairs. The first parser, which still initializes
the common Xtext runtime, and input parsing varied independently. Short CPU intervals
have coarse timer resolution on Windows. Process CPU includes compilation
and other JVM threads. It can exceed elapsed time on two processors. A consistent
difference was the reduction in allocations, about 28.6 MiB per load.

### Normal production timer

The second series used the unmodified startup timer, with no phase, allocation
or lookup probes in the service code. The order was B0, A0, B1, A1, A2, B2, B3,
A3. Both private homes already contained the database and verified discovery
index from the first series. All runs reused 440 JAR entries. The table shows
each JVM's workspace construction and, separately, the median of the last three
in-process reloads. The final column excludes JVM zero and takes the median of
the remaining three JVMs.

| Measurement (s) | JVM 0 | JVM 1 | JVM 2 | JVM 3 | Warm median |
| --- | ---: | ---: | ---: | ---: | ---: |
| A. Construction | 8.170 | 8.109 | 10.567 | 9.987 | 9.987 |
| B. Construction | 9.575 | 9.742 | 8.844 | 7.819 | 8.844 |
| A. Reload | 1.071 | 0.809 | 1.048 | 0.733 | 0.809 |
| B. Reload | 0.495 | 0.611 | 0.739 | 1.083 | 0.739 |

The launcher checked host load before launch and sampled it during execution.
Each construction interval included three or four one-second CPU samples.
Across warm trials the mean whole-machine CPU during construction ranged from
68.8% to 79.5%. The medians were 72.3% for A and
70.3% for B. CPU affinity and sequential trials
limit competition between benchmarks. They cannot exclude other processes on
the same logical processors.

The production timer showed an 11.5% decrease in median construction time.
The two builds traded places across trials. Treat the size of any restart gain
as uncertain. Reloads exclude language setup. The median reload time fell 8.6%,
with median thread CPU 0.484 to 0.469 s and allocation
87.7 to 71.6 MiB. All 32 reloads repeated the full workspace load.
The timings cover local sources and a mocked service scope. No live services
were restarted. These intervals cannot be subtracted from HTTP readiness or
Reasoner publication.

### Reproduction

[WorkspaceLoadProfile](../tools/validation/WorkspaceLoadProfile.java) uses the normal
Resources startup timer and then measures four in-process calls to `loadWorkspace()`.
It checks document counts and errors after each load, plus the four language descriptors
and their keywords. It does not instrument the production loader.

1. Prepare separate disposable directories for A and B. In each, create the
   marker file `workspace-profile.fixture` and `services/resources/resources.yaml`.
   Use two FILE entries for copies of `imod` and `klab.staging.vxii`, one in each
   workspace. Set the sync interval to zero. Use local source and manifest directories
   with no Git metadata. Keep each side's paths and database stable across trials.
2. Compile the driver with the Java 21 Resources distribution, Mockito 5.19.0,
   Byte Buddy and Objenesis. Put the matching build of the service classes before
   the distribution JARs. Run `org.integratedmodelling.klab.services.resources.WorkspaceLoadProfile`
   in a fresh JVM with the options above and `user.home`, `java.io.tmpdir` and
   `klab.data.directory` set to that side's disposable directory. This profile
   writes service metadata. Keep it away from a live service home.
3. Read one `RESOURCES_STARTUP phase=workspace` event per JVM. Each event is logged
   twice by the local logging configuration. Treat `RELOAD trial=0` as a separate
   warm-up. CPU affinity and scheduling priority are set by the launcher.
4. For a detailed breakdown, time the five parser constructors, the configuration
   read and snapshot synchronization, the project dependency loop in `loadWorkspace`,
   the graph and iterator operations in `getOntologies` and `getNamespaces`, and the
   parser, syntax constructor, adapter and validation calls in those methods,
   `getStrategyDocuments` and `getBehaviors`. Collect totals per phase in memory and
   print them after construction. The temporary profiling probes are excluded from
   both production code and the driver.

## Correctness checks

The 112 focused JUnit tests passed without skips. They exercised source ingestion,
dependency order, unresolved references, namespace and ontology diagnostics, deferred
validation, project policy, file watcher changes, authority checks, semantic proof
reuse and language integration. New tests cover first-match and alias precedence,
nested declarations, same-URN replacements, a fresh index after an edit, one
traversal for repeated probes, and warning suppression with error delivery.

All eight detailed trials produced the same parsed and validated contents for
26 ontologies, 32 namespaces with 102 statements, two observation strategy documents
and five behaviors. The comparison used the service Jackson mapper and compared
entire JSON trees. Only the two declared `Set<SemanticType>` fields on
`KimConceptImpl` and `KimConceptStatementImpl` were sorted. All ordered arrays,
including statements and operands, retained their order. The strategies and
behaviors also matched byte for byte in the first pair.

A separate edit trial changed the domain of the copied `chemistry.kwv` from
`imod:Chemistry` to `imod:MissingWorkspaceDomain`. In each JVM the original load
was clean. A reload with the edit retained all 26 ontologies and flagged exactly
one document. Both versions reported the same two errors, one for an unknown or
inconsistent concept and one for the undefined domain. Restoring the original
bytes and timestamp and reloading cleared both errors. The test verified the
restored file hash. The user's working projects and live caches were untouched.

## Remaining cost

The common language bootstrap still dominates the profile. Any further effort
should isolate its Guice bindings and grammar initialization in a fresh JVM.
In particular, changing the order of EMF registration or sharing mutable parser
state across workspaces would need separate correctness tests. The measurements
give little reason to defer validation or persist unverified syntax trees.
