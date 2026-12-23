# Controlled startup comparison, 23 December 2026

The [earlier startup trace](STARTUP_VALIDATION_2026-12-23.md) measured Resources HTTP
readiness at 89.019 s and Reasoner operational readiness at 253.529 s. Those services
stayed running. The comparisons below isolate the Resources constructor, its annotation
discovery step and Reasoner publication. The intervals overlap in a live startup.
Do not add the savings or subtract them from either readiness time.

## Controls

Both sides used the local `202612231248` distribution, Java 21.0.6 and the same inputs
within each comparison. The Windows benchmark JVMs used logical processors 8 and 10
(mask 1280) at AboveNormal priority, verified at launch. JVM options were
`-Xms1g -Xmx2g -XX:ActiveProcessorCount=2 -XX:+UseG1GC -XX:ParallelGCThreads=2 -XX:ConcGCThreads=1 -XX:CICompilerCount=2`.
Only one trial ran at once, in order A0, B0, A1, B1, B2, A2, A3, B3. Zero is the
first pass, excluded from the three-run warm medians. The filesystem cache was
not cleared. Affinity bounds the CPU budget but other applications can still use
these processors. During publication, whole-machine CPU samples taken about every
four seconds averaged 35.1–60.2% per warm trial. The median of those averages was
47.5% for A and 43.9% for B.

## Why the earlier publication looked slower

In the [uncontrolled comparison](STARTUP_VALIDATION_2026-12-23.md#publication-with-the-same-captured-providers),
the unchanged control itself drifted from 63.820 to 102.451 s. Compare the individual
runs at the median elapsed time of the repeat control and the optimized build.

| Run | Wall (s) | Building thread CPU (s) | Wall less building thread CPU (s) |
| --- | ---: | ---: | ---: |
| Repeat control | 102.451 | 90.656 | 11.795 |
| Optimized | 123.791 | 82.625 | 41.166 |
| Difference | +21.340 | −8.031 | +29.371 |

The extra 29.371 s outside building thread CPU time more than accounts for
the 21.340 s regression. This interval includes scheduling delays, waiting on workers, I/O and GC.
The measurements cannot distinguish them. System CPU reached 100% in the earlier series, and
the warm median for the same 134 hierarchy misses rose from 15.392 to 30.264 s despite a reduction
in time loading entailments. The new comparison supports contention as a contributor.
It cannot establish the exact cause of each old stall.

### Controlled publication

A used packaged OWL code. B placed the changed `BoundAxiomIndex`, `OWL` and
`OWLSemanticClauseSupport` ahead of the same packaged classes. Both ran
[CapturedWorldviewProfile](../tools/validation/CapturedWorldviewProfile.java) with
`-Dklab.reasoner.traceCandidate=true` in separate resident JVMs and disposable homes.
A temporary gate before each build enforced the order above. Both sides timed
the same phases and sampled thread CPU and allocated bytes, process CPU and GC
collection time. Each trial built a fresh actor. No discovery, network fetch,
new authority capture or compilation was timed.

Both builds used the same locally reconstructed Resources response with 26 ontologies,
two strategies, five core OWLs, seven bindings checked by the authority validator
and 76 saved responses. The trusted local catalog was read with verification enabled.
The reconstruction has its own service metadata. It is not a byte replay of the
historical HTTP response.

| Input | Matched identifier |
| --- | --- |
| Worldview SHA-256 | `3593630a2cf920c75983a97acc00745ac53c82530a8bf24cf34c054fc5cf8675` |
| Catalog SHA-256 | `3523a01e5691b622b7db6681bde7c685211c7854cc737478bdc9a39fedfd44c6` |
| Codelist revision | `2929e0bac2159dde7fdab48b8cabd322d6f8b721` |

| Publication (s) | First | Warm 1 | Warm 2 | Warm 3 | Warm median |
| --- | ---: | ---: | ---: | ---: | ---: |
| A | 157.439 | 68.772 | 67.615 | 52.502 | 67.615 |
| B | 85.939 | 66.676 | 42.124 | 41.449 | 42.124 |

The optimized build was faster in each pair. The median fell 37.7%. Medians in
the following table are calculated separately. Nested timings overlap.

| Per publication | A | B |
| --- | ---: | ---: |
| Building thread CPU (s) | 59.609 | 37.578 |
| Process CPU (s) | 79.546 | 53.781 |
| Building thread allocation (MiB) | 36,620 | 25,506 |
| GC collection time (s) | 1.485 | 1.467 |
| LAND validation elapsed / thread CPU (s) | 29.279 / 25.296 | 16.695 / 12.328 |
| Document validation elapsed / thread CPU (s) | 14.258 / 12.146 | 12.884 / 12.035 |
| Hierarchy loads for 134 misses (s) | 7.880 | 7.588 |
| Entailment loads (s) | 18.561 | 6.421 |
| Entailment requests / misses | 99,404 / 61,335 | 51,065 / 22,497 |
| Satisfiability requests / misses | 2,272 / 1,499 | 2,272 / 1,499 |
| Actual flushes / reasoner creations | 130 / 1 | 130 / 1 |

All eight publications were VALID with zero diagnostics. Each staged 911 nodes,
995 edges, 79 origin definitions and 156 universal bounds. LAND validation accounts for much of the CPU saving. Full document validation still accounts for
about 12 s of building thread CPU. This comparison makes no change to the publication
algorithm or its validation gates.

## Resources instance discovery

Only the `@Instance` search in the Resources constructor changes. It runs once per
construction, after workspace loading and before the model catalog. The cache contains
package hints, including empty results. It holds no classes, model admissions,
ontology proofs or authority answers. Project validation, component loading and
extension loading still run on every startup.

* ClassGraph enumerates the current classpath before duplicate names are masked.
  A regular JAR is identified by SHA-256 over its exact content digest and sorted
  class paths in that view. The format also records the Java feature version,
  ClassGraph version and annotation descriptor. An unchanged JAR is still hashed.
  A changed JAR is checked again after inspection, before saving. Loose classes
  and other non-file origins are inspected on every run.
* Inspection reads class bytes using up to four workers. A direct, runtime
  `@Instance` must contain the ASCII descriptor. Spring ASM verifies candidates
  without loading application classes. The normal ClassGraph scan of the resulting
  packages, reflection, registration order and duplicate errors remain in force.
  If indexing fails, discovery returns to the unrestricted scan before registration.
* The versioned, checksummed file at `cache/instance-packages.json` under the
  Resources configuration is replaced atomically when its contents change. A missing
  or damaged file is rebuilt. Unwritable storage permits in-memory discovery.
  The checksum detects accidental damage. The cache assumes the same trusted local
  configuration directory as the service.
* With `-Dklab.resources.traceStartup=true`, `RESOURCES_INSTANCES` reports indexed
  JARs, hits, class files inspected by the index, bytes hashed and package count.
  `RESOURCES_STARTUP` reports all constructor phases after base service setup.

### Distribution scan

Compile [InstanceDiscoveryProfile](../tools/validation/InstanceDiscoveryProfile.java)
together with [InstanceDiscovery](../klab.services.resources/src/main/java/org/integratedmodelling/klab/services/resources/InstanceDiscovery.java)
using Java 21 and the Resources distribution JARs. Run
`org.integratedmodelling.klab.services.resources.InstanceDiscoveryProfile` on that
classpath with the distribution directory as its sole argument. It compares all
matching names in the same JAR order and fails if warm discovery rereads classes
from unchanged JARs. Timings include enumeration, hashing and cache I/O.

| Discovery only (s) | First | Warm 1 | Warm 2 | Warm 3 | Warm median | Median process CPU |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| A. Full scan | 17.120 | 11.404 | 14.796 | 14.388 | 14.388 | 22.375 |
| B. Indexed | 13.403 | 4.306 | 4.422 | 5.232 | 4.422 | 8.234 |

Both found zero matches across the 449 packaged JARs. The full scan reported 67,009
visible classes every time. The index initially inspected 104,296 class files in
436 JARs with classes. It reused 436/436 entries on each warm run, inspecting zero
class files and hashing 327,270,859 archive bytes. Warm elapsed time fell 69.3%.
The first indexed scan followed the first full scan within the same JVM, so it
benefited from some initialization and filesystem warming. The positive-match
case is covered separately by tests.

### Resources constructor

Each trial created a fresh JVM and constructed `ResourcesProvider` with a mock
service scope, real startup options, real persistence and copied sources for
`imod` and `klab.staging.vxii`. Each side had its own data directory reused
across restarts. A used the provider immediately before indexing with the same
phase timers. B enabled the new index. The timed interval includes base service
construction and excludes mock setup, Git synchronization, HTTP startup and
service discovery. Component auto-update was disabled. The fixture had no installed
plugins. The constructor classpath added the mock libraries and loose classes for
the provider and driver to the packaged JARs.

| Constructor (s) | First | Warm 1 | Warm 2 | Warm 3 | Warm median |
| --- | ---: | ---: | ---: | ---: | ---: |
| A. Full scan | 48.509 | 33.364 | 38.192 | 35.452 | 35.452 |
| B. Indexed | 26.684 | 30.855 | 26.079 | 28.219 | 28.219 |
| A. Discovery within constructor | 25.041 | 16.866 | 18.137 | 16.892 | 16.892 |
| B. Discovery within constructor | 11.134 | 7.880 | 7.170 | 7.541 | 7.541 |

Median construction fell 20.4% and discovery fell 55.4%. Median persistence
rose from 2.051 to 3.867 s and workspace loading rose from 8.448 to 9.868 s.
Both happen before the new code runs. Constructor thread CPU rose from 9.453 to
11.171 s. That counter covers all phases on the caller and excludes scanner
workers. Only the distribution scan above measured whole-process CPU. Fresh JVMs
and background load varied, so the first-pass difference cannot all be credited
to indexing.

The first B startup inspected 107,971 class files. Each subsequent JVM reused
440/440 JAR entries, hashed 337,412,182 bytes and inspected the 12 loose class
files. Neither case found any `@Instance` definitions. All eight constructors
returned 26 ontologies, 32 namespaces, 102 namespace statements and zero documents
with errors. The next largest measured phase in the indexed constructor was
workspace loading. Separating project reads, parsing and validation there would
be more informative than treating the entire phase as reasoning.

## Validation and limitations

The focused Java 21 JUnit run passed all 41 Resources tests. In
[InstanceDiscoveryTest](../klab.services.resources/src/test/java/org/integratedmodelling/klab/services/resources/InstanceDiscoveryTest.java),
each generated classpath is compared with the full scan. Fixtures exercise two
implementations declaring the same key, classpath shadowing in both orders,
multi-release selection, loose-class edits, removal, a same-size and same-timestamp
replacement, unchanged index timestamps, corruption and unavailable storage.
Other tests exercise real file change events and parser diagnostics, including
deletion, malformed replacement and recovery of `chemistry`, snapshot loading,
worldview validation, authority metadata and predicate applicability.

The separate Reasoner run passed all 105 focused tests covering static proof
reuse across instances, exact dependencies, authority capture and invalidation,
preflight, publication and OWL owner discovery against an exhaustive oracle.
The first test harness ran the new preflight test against the older packaged
runtime and coordinator. The resulting PENDING versus CANCELLED failure disappeared when
both current classes were compiled together. No assertion changed.

On Windows, the deployed ClassGraph 4.8.162 can retain a handle on one of two
different equal-length archives until GC. This also reproduced during a plain
unindexed scan. The shadowing fixtures use different archive lengths for reliable
temporary-directory cleanup. The replacement test preserves size and timestamp.
The packaged 449 JARs had no equal-length pair. No dependency was changed.
