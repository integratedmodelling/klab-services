# Local startup follow-up, 23 December 2026

The [controlled follow-up](CONTROLLED_STARTUP_2026-12-23.md) repeats publication under
fixed CPU affinity and measures the implemented Resources artifact index. The earlier
measurements below remain the historical reference.

The live reference is the Java 21.0.6 distribution `202612231248` built with `-Pwebui`.
On the previously measured launch, local Resources served HTTP at 89.019 s and the
Reasoner became operational at 253.529 s. The publication interval on that launch was
135.366 s. It reused a verified provider catalog. The older 454 s private capture occurred
on a different startup. Neither live service was restarted for the tests below.

## Publication with the same captured providers

The offline publication driver used the packaged server libraries, a disposable home per
series, a 2 GiB maximum heap, five core OWLs, 26 ontologies, two strategies, seven authority
configurations, 76 captured responses and the same pinned codelist repository.
The driver was [CapturedWorldviewProfile](../tools/validation/CapturedWorldviewProfile.java).
Both sides timed LAND validation around the same provider call. The candidate loaded the
changed OWL classes before the packaged JARs. Each trial built a fresh actor. No provider
HTTP requests, Maven builds, service discovery or private authority capture were included
in the timed operation. Trial zero warmed the JVM and was excluded from each median.

| Series | First build (s) | Three warm publication builds (s) | Median (s) | Building thread CPU median (s) | LAND median (s) |
| --- | ---: | --- | ---: | ---: | ---: |
| A. Unmodified distribution | 118.457 | 63.184, 63.820, 87.062 | 63.820 | 61.156 | 27.904 |
| B. Retained OWL changes | 149.916 | 149.147, 81.274, 123.791 | 123.791 | 82.625 | 41.188 |
| A again. Unmodified distribution | 359.313 | 167.501, 99.944, 102.451 | 102.451 | 90.656 | 43.458 |

CPU load reached 100% during the second control. The local service stack was active.
The very different control times preclude attributing the wall-clock delta to the changes.
For example, the same 134 hierarchy cache misses took warm medians of 9.901 s,
30.264 s and 15.392 s in those three series. The discarded identity shortcut
reduced hierarchy misses to 15 but raised entailment cache misses above 64,400 with a
73.036 s warm median. Full inferred identity validation was retained.
All reported publication trials were VALID with zero diagnostics. The first sandboxed
series could not read a saved CHEM response and was excluded in full.

| Per publication | Packaged | Candidate |
| --- | ---: | ---: |
| Entailment requests | 99,404 | 51,065 |
| Entailment cache misses | 61,335 | 22,497 |
| LAND entailment requests | 45,572 | 6,681 |
| Asserted index builds during LAND | 531 | 144 |
| Satisfiability requests | 2,272 | 2,272 |
| Actual flushes / reasoners created | 130 / 1 | 130 / 1 |
| Staged nodes / edges / universal bounds | 911 / 995 / 156 | 911 / 995 / 156 |

The index row uses the earlier private replay as its reference. It counted 531
unclassified LAND searches and rebuilt the index for each.
The new publication counter records 247 builds before LAND and 391 after it, with
394 across publication. This is a separate comparison from the matched request counts.
The actor keeps asserted edges and complete inherited restrictions within its ontology
revision. It checks each root and applicability separately. For eight or more candidate
owners on a synchronized HermiT backend, a non-entailed subclass axiom against their union
rules out every individual subclass entailment. A positive union answer still needs
individual proofs. This does not infer disjointness. Unknown backends use individual tests.
LAND resolution still introduces new definitions between checks. Moving those checks
across a flush could change the visible closure.

### Isolated owner discovery

[BoundDiscoveryProfile](../tools/validation/BoundDiscoveryProfile.java) uses the fixture in
`TargetedBoundDiscoveryTest`. Compile it alongside that test with the Reasoner test
classpath. Run `org.integratedmodelling.klab.services.reasoner.owl.BoundDiscoveryProfile`
in a fresh Java 21 JVM per variant with `-XX:ActiveProcessorCount=4 -Xmx2g`, a private
home and the same test and core ontology files. Put either the packaged production
classes or the changed classes first. The timer excludes fixture setup and the exhaustive
oracle. Run the packaged variant again after the change.

With 60 additional restriction owners and 32 roots, the oracle found four positive
roots and 28 empty answers. Every complete record matched across all trials, including
its origin, inherited flag, property, filler and marked semantics. All roots share one
asserted index on the unchanged candidate closure.

| Series | Requests per trial | Three warm batches (ms) | Median (ms) | Thread CPU median (ms) |
| --- | ---: | --- | ---: | ---: |
| Packaged first | 1,984 | 478.69, 356.50, 451.43 | 451.43 | 250.00 |
| Candidate | 280 | 310.94, 269.18, 202.42 | 269.18 | 203.13 |
| Packaged again | 1,984 | 572.92, 333.72, 310.11 | 333.72 | 265.63 |

This isolates the owner search improvement. The full publication median exceeded
both controls. The 134 hierarchy misses and 1,314 clause-bound misses stayed fixed.
The measured time inside the hierarchy calls rose by 14.872 s compared with the
second control. The time inside entailment loads decreased from 30.259 s to 19.946 s.
These are inclusive timings and can overlap other phases. Recheck full startup on a
quiet host before projecting a change to the live 253.529 s result.

## Resources initialization

| Live interval | Elapsed (s) |
| --- | ---: |
| JVM start to Spring startup log | 10.013 |
| Spring to web context initialization | 12.452 |
| Web context to authenticated service scope | 2.691 |
| Service scope to Lucene marker | 13.433 |
| Lucene marker to workspace runtime lock | 7.346 |
| Workspace runtime lock to H2 model catalog check | 33.985 |
| Model catalog check to HTTP listening | 9.099 |

The lock is written inside workspace configuration. The 33.985 s interval also includes
project synchronization and loading, workflow setup, registry creation and annotation
discovery. The live markers cannot divide it further. A separate sampled constructor
run on copies of the projects spent about 28.9 s at the unrestricted ClassGraph scan for
`@Instance` and 20.4 s constructing the workspace. It overlapped compilation, excluded
Git synchronization and used a mock scope. These timings do not add up to the live run.
An isolated workspace-only run opened the database in 2.917 s and first loaded the two
projects in 9.052 s. Three reloads took 2.157, 1.163 and 0.976 s. All had 26 ontologies,
32 namespaces, 102 statements and zero errors.

A second isolated constructor run used the new timers, a fresh data root and the same
two project copies. It loaded all 26 ontologies and 32 namespaces with zero errors.

| Resources constructor step after the base service | Seconds |
| --- | ---: |
| Persistence | 1.956 |
| Workspace | 7.945 |
| Workflow and registry | 0.537 |
| Instance discovery | 15.264 |
| Model catalog | 1.610 |
| Component initialization | 0.092 |
| Extension loading | 2.009 |

A standalone run of the same ClassGraph annotation query over the 449 distribution
JARs and the test driver directory saw 67,010 visible classes and zero `@Instance`
matches in every pass. It took 12.049 s on the first scan, then 11.115, 10.908 and
11.230 s for a warm median of 11.115 s. The constructor also had mock libraries on
its classpath. Neither measurement is an exact breakdown of the original live interval.
The scanner remains enabled, including duplicate detection.

Enable `-Dklab.resources.traceStartup=true` for constructor phase times in
`RESOURCES_STARTUP` messages. Enable `-Dklab.reasoner.traceCandidate=true` to see
`AUTHORITY_VALIDATION` spans with hashed binding names. Keep these options the same
between trials. The Resources classpath includes 449 JARs (330,486,572 bytes).
An index of annotation names tied to exact artifact contents could avoid repeated scans
on unchanged inputs. Discovery must still cover third-party implementations and report
duplicate registrations. Unindexed or changed artifacts require a complete scan.

## Component acquisition and packaging

Five local provider archives (542,455 bytes total) were copied from memory to a
temporary directory. The old copy, wait, close and pin checks took 10.105, 10.082 and
10.090 s after one warm-up. The new staged transfer took 68.6, 67.1 and 37.5 ms.
The warm median decreased from 10.090 s to 67.1 ms. Each path checked both pins.
This measures the file-transfer step alone, excluding network and plugin activation.
The fixed wait occurred on five downloads before the old private capture. A restart
that reuses the catalog cannot save those ten seconds again.

The sibling `klab.product` plugin now uses `project.build.outputTimestamp` or
`SOURCE_DATE_EPOCH`. Without either, the archive has a fixed ZIP date and omits the
volatile manifest date. Builder identity is excluded from the artifact. The project is
shaded first, with dependency IDs sorted for deterministic duplicate selection.
Maven Shade 3.6.0 produced identical archives twice from one input and again from
the other archived PubChem build under another time zone. The original two JARs had
different digests. Both outputs had 30 entries and all 20 non-manifest file payloads
matched the inputs. A changed license or resource changed the output bytes. Changes to class files,
policies and permissions remain subject to the
same exact-byte and authority checks. The first package made with the new plugin may
still require a fresh authorized capture.

## Verification and limits

The focused OWL, preflight and transfer group passed 120 tests. The authority bootstrap,
candidate lifecycle and trace group passed 64 tests, with some overlap. The wider run
passed 380, skipped 10 and failed 64. Rerunning the affected classes with the unmodified
binaries reproduced the same 64 failing tests. Failures include Mockito fixtures calling
real methods on objects with uninitialized attribution and lexical-root maps. No test
expectations or source validation checks were relaxed to make the suite pass.

An offline Maven build compiled the packaging plugin but lacked the Surefire JUnit 3
adapter. Its regression test ran directly with JUnit 3.8.1. A separate local runner
exercised the plugin's Maven Shade step against the two saved provider archives.

During the repeat control the live Reasoner was decoding a worldview from its scheduled
discovery path. Resources workers were simultaneously serializing HTTP responses.
The conditional client reconstructs fresh beans from saved JSON even after a confirmed
304. The samples do not establish the response codes, transferred bytes or whether
the other requests were for the same payload. Any future reuse must preserve principal
isolation, mutable bean ownership, provider precedence and exact dependency checks.
