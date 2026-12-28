# Profiling resolution and contextualization

Use the sequential `klab.staging.vxii.testsuite` as an end-to-end workload and one non-trivial model as a shorter feedback loop. Keep the suite JSON, synchronized service logs and JVM recordings together for each run.

The [November 26 investigation](#november-26-2026-full-stack-investigation) includes the deployed-suite runner, a fixed thirteen-member workload and the validation restart experiment.

## Distributed quality checks

The [distributed quality tests](DISTRIBUTED_QUALITY_RESOLUTION.md#verification)
separate work required for discovery from work required for a native measurement
or a projection. Compare the same service boundaries and count the input and
output bytes alongside elapsed time.

| Local workload | Before on `150c2f145` | With distribution |
| --- | --- | --- |
| Two selections of the same 13 members, two families, seven matches per selection | 84 direct trait reads, 84 role reads, 118 satisfiability checks | 32 trait reads, 32 role reads, 52 satisfiability checks, identical IDs |
| 32 requests with a compatible native bearer | 32 bound graphs, 96 OWL class reads, 320 property reads, 0 satisfiability calls | Identical |
| Denied two-bound request with inherited containment and two authored endpoints | 4 satisfiability checks | 2 checks, same denial |
| Detached namespace with one collective member input | 2,455 bytes, source revision could change after a round trip | 2,455 bytes, identical source revision |

The first row saves 170 Reasoner calls. Read each member's traits and roles
once during the read-only result pass. Test each attribution's validity
once by identity within that pass. Recheck after classification, on the next
member and on every replay. The remaining calls include 12 lexical roots,
6 observable resolutions, 196 pairwise checks, 46 capabilities reads,
18 observable builds, 8 concept resolutions and 8 dependency queries on
both builds. Each receipt still occupies 2,682 bytes.

The standalone JDK 21 runner selected twice in each fresh fixture. Varying
only the selection implementation, three trials after one warm-up gave
189.711 ms (131.702–225.885) before, 141.318 ms (120.345–164.027) after
and 158.249 ms (153.347–187.292) on returning to the original. Other local
services were active. The ranges overlap. Use call counts, IDs and bytes
as the regression guard.

The transport stress case round-tripped 100 namespace copies with every
semantic flag. The local warm median was 210.0 ms before and 108.3 ms after.
Preserving the received set order keeps the source fingerprint stable.
Generic element types are inspected once per nonempty collection, with no
inspection for an empty one.

The public geometry-only test checks exactly one lookup for an absent
direct quality provider before selection and one classifier invocation on a
previously unclassified Region. A separate probe with an exact direct provider
made one model query and zero classifier calls. The retained-cycle 13-member
test of native measurement counts one discovery,
13 native submissions, two observable bindings, one native inherent lookup,
two type checks and no capabilities reads. The selected-view test counts zero
requeries under the qualified URN. Decoding the 13-member result requires no
graph reads. A page of two entries requires four scoped ID reads.

Two candidates and one contributing quality create four projection edges.
Ten unchanged replays add zero edges. Staging 128 sources as a batch takes
at most four ID reads of an existing graph vertex. The modeled membership
callback performs zero spatial hull reads for a nonspatial count.

These are local fixture checks, including controlled service boundaries.
They do not measure a deployed catalog or replace the sequential suite.

### Reusing native measurements in a process

The affected quality of a directly requested process can already exist in
a member view. The Resolver still makes one query and one registration on
a protected miss. Registration now includes a visibility digest so the
owning Runtime can verify the receipt. An ordinary complete match still
needs one query and zero registrations. A created output needs neither.
Thirteen separate native targets in one process cycle required one
catalog lookup. Checking the restored plan required one further lookup.
Missing or stale catalog evidence prevented replay.

On a 5 by 10 EPSG:3857 grid covering 2014, add two contained member
footprints (rows zero and two), then repeat the grid. The graph still
reads the locked observer baseline three times. Avoiding a union for a
fully covered footprint reduced geometry re-encodings from three to zero
and unnecessary revision changes from one to zero. The median for local
decode, merge and encode fell from 1.731 to 1.120 ms per sequence in seven
alternating batches of 50 after three warm-ups. These timings exclude
database I/O. Embedded Neo4j kept the original grid and revision on the
covered sequence. Expanding the footprint still advanced the revision.

On a callback requesting native discovery for a member selection, a
reacquired semantic cycle does not by itself prove the original request's
model visibility. One matching selection probe carries the visibility
digest. It uses the original collective query and the owning transaction
to check the receipt. Ordinary selections added zero visibility reads.
The deployed control changed only the consequence policy. Before the
fix Runtime rejected a stale discovery reference (six assertions passed
out of seven reached). After the fix all ten control assertions passed,
with one replacement projection and stable identity on the next request.

## Checking changes for regressions

Choose the smallest check that exercises the changed behavior through its normal entry point.

| Change | Check | What to compare |
| --- | --- | --- |
| Reasoning, model mapping, member selection, submission or shared transport | Run the fixed 13-member selection against the reference and candidate distributions. Add a focused counter assertion when it can catch the same regression in the module tests. | Match the geometry digest and all four assertions. The historical reference did 55 characterizations, 69 `NO_MODEL` jobs, one resolved job and 440 mapping calls per trial. The [December 28 catalog](#member-characterization-and-attribution-28-december-2026) has nine candidates per child and needs 55 batched mapping requests for 495 candidates. Explain increases in calls per unit of work even if the trial gets faster. |
| Publication, validation, fingerprints, authority providers or startup | Seed valid records, restart the same build with the same authorized inputs, validate again, then change one private source and repeat it. Exercise a genuine ontology edit when candidate construction changes. | Count full static visits, durable hits and provider bootstraps separately from executable admissions. An unchanged publication produced zero synthetic one-model visits. A changed dependency must invalidate the affected proof. Record cold and warm costs separately. |
| Metadata or serialization | Exercise the actual client and provider with the representative project. | Check the returned information, permission checks, response bytes and number of requests. Project-manifest and worldview-header responses should omit ontology statements on providers supporting the projection. |
| Cross-service or broad changes, release candidates, and periodic checks of the integrated branch | Run the canonical VXII suite with its original sources. | Compare all action outcomes and assertions, then per-action time, generated members or characterization children, and Resolver job outcomes. The November 26 reference passed 28 actions and 143 assertions. Random instantiators make a single full-suite time a poor merge threshold. |

For fixed timings, verify the deployed artifact and fixture hashes, use the same runner,
providers and profiling flags, and keep competing jobs off the machine. Exclude one warm-up,
then report the median and range of three fresh-context trials per build. Compare both to the
immediate predecessor and to a retained, versioned known-good build under comparable conditions.
The latter comparison catches a series of small regressions. The November 26 timings refer to
the measured distribution, which included working-tree changes.

Investigate a candidate warm median **more than 15% slower than either reference** as a
starting rule. Repeat reference, candidate and reference on the same host. Check call counts, bytes
and validation outcomes first, then profile the stage that grew. A reproduced slowdown or
unexplained increase in a deterministic counter needs a fix or a documented feature cost.
Keep the long-term reference until a deliberate update records the reason and comparable
before-and-after results. Calibrate the timing threshold as runner history accumulates.
[Run commands and fixture setup](#reproducing-the-measurements)

For CI, run deterministic work-count and reuse tests on code pull requests, including
shared-library and dependency changes. `ModelAdmissionReceiptTest`, `SourceValidationProofReuseTest`
and `AuthorityBootstrapTest` already exercise publication, restart and provider reuse.
A nightly canonical suite on a dedicated authenticated stack can catch interactions outside
those tests. Retain each suite report and its counts with the deployed revision and fixture hashes
so a regression can be traced back to the change that introduced it.

### Job polling and observer reconstruction, 28 December 2026

The [publication wait](RESOLUTION.md#cycle-observer-and-discovery-latency)
overlaps the client's polling interval with a bounded wait on the server.
The Resolver advertises support in monitored status. Check that selecting
the mode adds no capability requests. A result remains a separate GET.
The job ID is available immediately for cancellation.

#### Separating observer reads from job status

In the [temporary client probe](#measured-request-counts), count status
and retrieval GETs separately by destination, wait mode and returned state.
Record response body bytes. Within the k.Actors report window, match each
Resolver status admission to its `validateToken` interval by request thread.
Count focus path entries and explicit observer selections in
`ScopeManager.contextualizeScope`. Count graph query POSTs with
`ServiceContextScope.selectedObserver` on that stack and sum their request
and response body bytes. Omit headers, credentials, IDs and graph contents.
The recorder runs separately from wall time measurements.

| Nine distributed actions on generation 2 | Previous | Publication wait |
| --- | ---: | ---: |
| Resolver status GETs / authenticated admissions | 174 / 174 | 120 / 120 |
| Status response bytes | 6,730 | 4,678 |
| Responses still waiting | 56 | 2 |
| Focus path entries during status admission | 111 | 71 |
| Explicit observer selections / corresponding graph queries | 51 / 51 | 38 / 38 |
| Observer graph body bytes during status admission | 265,838 | 201,498 |
| Authorized result GETs / observer queries during retrieval | 118 / 37 | 118 / 37 |
| Runtime graph controller calls to restore observables | 326 | 313 |
| All graph restoration calls to the Reasoner | 1,127 | 1,115 |

Both traces passed 86 assertions with 72 resolved and 46 `NO_MODEL`
jobs. Status traffic fell 31% by request count. `changed_constraints`
needed 25 status calls instead of 43. The two remaining `WAITING` responses
occurred once each in `monthly_members` and `monthly_direct`. Observer queries
during status admission fell from 16 to 10 for `distributed_elevation`
and from 35 to 28 for `monthly_members`. The six jobs in the reverse
direction each kept one ordinary Runtime status and one retrieval.

The 13 fewer observer reads account for the difference in graph controller
calls. The updated trace also had one more `ChangeProcessHandler.evaluate`
restoration in `monthly_direct`. These reads ranged from 159 to 161 across
the three successful controls and from 160 to 161 in the two updated traces.
Each settled trace made 199 restoration batches, 85 local observer selections
and 5,505 measured Reasoner POSTs outside graph restoration. Model port
requests varied by action but matched in total.

Both traces retained 37 observer lookups in submission authorization and
37 when applying the request constraints. Between these operations the
scope can acquire a remote transaction ID or a different focus. An equal
numeric observer ID cannot prove equivalent visibility. Recheck that the
observer is one visible Agent. Never drop the observer or focus headers
on status, failure detail, retrieval or cancellation requests.

#### Selection timing with the publication wait

On the fixed 13-member trace, the earlier short wait already delivered
all 55 characterization jobs on their first status request. Across all
70 Resolver jobs, status GETs fell from 80 to 73, response bytes from
3,110 to 2,844 and focus entries from 14 to seven. Neither trace selected
an explicit observer. Both retrieved 70 results and made 2,776 measured
Reasoner POSTs. Graph restoration took 144 requests and 563,203 body
bytes in each. The 13-member case mainly checks for regressions in the
existing short-job path.

Use the previous clients from `68955f34f` and the updated clients as
local classpath overlays on distribution `202612271221`. Keep the same
Resources and accepted Reasoner. Restart Resolver and Runtime per series,
disable the HTTP recorder, enable characterization profiling and exclude
the first context. Each cell below is in seconds.

| Fixed 13 members | Warm-up | Three fresh contexts | Median | Median sum of child Resolver waits |
| --- | ---: | --- | ---: | ---: |
| Earlier graph restoration reference | 43.991 | 35.287, 33.842, 32.910 | 33.842 | 5.596 |
| Previous | 48.553 | 46.249, 38.773, 50.072 | 46.249 | 7.863 |
| Publication wait | 64.054 | 45.951, 47.316, 42.802 | 45.951 | 7.994 |
| Previous repeated | 53.188 | 42.908, 38.842, 39.476 | 39.476 | 6.637 |
| Publication wait repeated | 54.919 | 50.242, 37.930, 36.354 | 37.930 | 6.446 |

The initial pair exceeded the historical 15% threshold on both builds.
Across the repeat pair the median decreased by 1.546 s (3.9%), with
overlapping ranges. The updated median was still 12.1% above the earlier
graph reference and 13.6% above 33.391 s. The historical difference
spans multiple stages. Relative to the graph reference, median summed
mapping time increased from 1.527 to 1.780 and 1.813 s on the repeat
pair. Median time after the last characterization child increased from
14.421 to 17.824 and 16.838 s. Neither phase is isolated to polling.
These runs establish a reduction in requests. They give little evidence
for a reproducible fixed-case speedup.

All 16 contexts passed four assertions with the same geometry digest,
55 characterizations, 55 mapping requests, 69 `NO_MODEL` jobs and one
resolution. No timed series classified or dropped a hierarchy. Include
the rotated Resolver log when counting jobs across the first series.

#### Distributed and canonical verification

The initial recorded control deferred both monthly observers during
a Resources discovery failure. The previous client was still deployed.
Exclude that run and the next two controls, which overlapped full
hierarchy builds after the Reasoner accepted generation 2. Compare
the settled traces above. Remove the fixed fixture, confirm its absence
from the catalog and disable characterization profiling for the timed
distributed and canonical runs.

| Nine distributed actions | Warm-up (s) | Three fresh contexts (s) | Median (s) |
| --- | ---: | --- | ---: |
| Previous | 185.761 | 151.078, 141.371, 136.662 | 141.371 |
| Publication wait | 125.380 | 110.092, 105.801, 104.111 | 105.801 |

The median fell 35.570 s (25.2%). The earlier graph and generation
references were 131.252 and 125.983 s. The previous build ran slower
in this pair, so the exact size of the gain depends on host conditions.
The updated warm range was below both references. The individual
medians for `distributed_elevation` fell from 11.683 to 9.034 s,
`changed_constraints` from 35.368 to 26.112 s, `monthly_members`
from 31.462 to 24.071 s and `monthly_direct` from 31.705 to 24.313 s.
Each run passed all 86 assertions with 72 resolved and 46 `NO_MODEL`
jobs. Neither series added hierarchy work or logged a Runtime error.
All 70 scope lookup warnings per series followed release.

The original VXII suite passed all 40 actions and 228 assertions in
567.003 s. The previous run took 615.259 s. Both had 88 resolutions and
four deferred jobs. The randomized workload changed from 332 to 355
`NO_MODEL` jobs, including 35 more in `select_multiple_families` alone.
Use these runs for coverage. The deterministic four-family action kept
nine `NO_MODEL` jobs, 137 semantic calls and seven model queries. The
updated suite added 27 incremental classifications and zero full builds.
The three rollback tests accounted for all Runtime errors. All 78 scope
lookup warnings followed release.

The 592 focused tests include overlapping job IDs for different users,
anonymous denial, async dispatch without an HTTP session, separate
authorization of diagnostics and results, publication races, timeouts,
cancellation, expired jobs, mixed-version clients, Runtime result
synchronization and observer selection. The new mode applies only to
Resolver submissions. Runtime keeps its original polling schedule. In
all modes a thrown status request exception now completes the future
exceptionally instead of leaving the caller waiting.

### Observable restoration in graph queries, 28 December 2026

The [distributed generation trace](#distributed-generation-checks) recorded
2,277 `resolveObservable` calls. Of these, 1,852 originated in Neo4j
restoration. Ordinary observations accounted for 1,352, cohorts for 111,
captured consequence observations for 381 and classification members for
eight. The 425 remaining calls included model admission and execution
evidence. Counting every observable call as a graph read overstates the
opportunity.

The [restoration contract](RESOLUTION.md#cycle-observer-and-discovery-latency)
groups definitions from a single typed query or detached capture, with
at most 64 per call. It preserves scalar semantics for each position.
Do not pass the export map to a normal graph read. Export omits runtime
coordinates, adapter parameters, storage information and histograms.
Ordinary reads still restore these fields and both kinds of geometry.

#### Measuring restoration requests

Use the [temporary client probe](#measured-request-counts) over the
k.Actors report window. Select Runtime POSTs to the Reasoner for
`resolveObservable` and `resolveObservables` with `KnowledgeGraphNeo4j`
or `ObservableRestoration` on the stack. For the latter operation record
the number of strings in the first argument and the number of distinct
strings within that request. Count the scalar operation as one row. The
recorder and timing comparisons use separate processes. Byte counts
cover request and response bodies, excluding HTTP headers.

| Workload | Definitions | Scalar calls | Batches | Graph requests | Request bytes | Response bytes |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Fixed 13 members, previous trace | 289 | 289 | 0 | 289 | 194,015 | 461,968 |
| Fixed 13 members, updated | 289 | 89 | 55 | 144 | 105,910 | 457,293 |
| Nine distributed actions, earlier trace | 1,852 | 1,852 | 0 | 1,852 | 1,193,313 | 2,910,585 |
| Nine actions, previous client on restarted actor | 1,839 | 1,839 | 0 | 1,839 | 1,184,953 | 2,916,033 |
| Nine actions, updated on that actor | 1,847 | 925 | 199 | 1,124 | 750,630 | 2,903,966 |

The fixed workload saved 145 requests (50.2%) and 14.1% of the graph
traffic. The same 160 consequence source definitions took 56 requests.
The 16 configuration capture and 16 change processing definitions each
took two requests. All other operations outside graph restoration
retained their counts, with 2,921 total measured Reasoner POSTs falling
to 2,776. The 55 batches covered 200 positions, including 91 repeats.

The distributed workload saved 38.9% of graph requests and 10.9% of
graph traffic against the repeated control. Its 199 batches covered
922 positions, including 210 repeats. In `changed_constraints` the same
249 definitions took 118 requests. The two monthly actions together
took 721 requests for 1,211 definitions. No snapshots were shared
between intervals.

In the repeated control, `monthly_direct` made 67 consequence rule
queries and 13 applicability checks. The three earlier traces and both
updated traces made 69 and 14 respectively. The extra configuration
evaluation accounts for the non-graph semantic calls above that
control, apart from the existing variation in model-port grouping.
The control also restored ten fewer detached rows. The number of
observer lookups can vary with job polling. Compare the fixed workload
and individual batch results for equal work.

The 925 individual reads include 328 graph controller requests,
156 role implication source reads and 85 local observer selections.
Dropping observer headers during polling could skip current visibility
checks. A transported cycle ID alone cannot establish that the caller
still owns a live lease.

#### Paired timing and verification

We compared the previous Runtime and Resolver with the updated clients
on the same accepted Reasoner and Resources. The fixed fixture, runner,
flags and geometry matched. Restart the two clients for each series,
enable characterization profiling and exclude the first fresh context.
The HTTP recorder was disabled.

| Fixed 13 members | Warm-up (s) | Three fresh contexts (s) | Median (s) |
| --- | ---: | --- | ---: |
| Previous | 47.326 | 35.853, 34.659, 34.183 | 34.659 |
| Batched restoration | 43.991 | 35.287, 33.842, 32.910 | 33.842 |

Both series passed all four assertions per context. Every run had the
same geometry digest, 55 characterizations, 55 mapping requests, one
resolution and 69 `NO_MODEL` jobs. The median fell 0.817 s (2.4%).
The ranges overlap and the earlier 33.391 s reference remains faster.
Neither series added a classification or dropped a hierarchy.

For a separate paired measurement, a temporary client ran both methods
at every eligible batch, alternating their order. Time each path through
decoding with `System.nanoTime()`. Outside the timed interval, re-encode
each position with the semantic cycle codec and compare the JSON trees,
failing the read on a difference. All 800 positions in 220 batches
matched across four fixed contexts. The batched path was faster in
164 of 165 warm pairs. The median sum of request times for these groups
fell from 1.245 to 0.378 s. The median within-run saving was 0.859 s.
These sums omit the 89 singleton requests per run that did not change.

After removing the temporary fixed fixture, a separate distributed
comparison matched all 923 positions across 199 batches. This run
had one more position than the traffic trace. The scalar calls took
5.258 s and the batches took 1.447 s summed over the run. These
intervals can overlap and include time waiting for the actor.

We removed the comparison client, disabled profiling and repeated the
nine actions with one warm-up and three fresh contexts on each build.

| Distributed suite | Warm-up (s) | Three fresh contexts (s) | Median (s) |
| --- | ---: | --- | ---: |
| Previous | 159.735 | 137.705, 131.078, 131.089 | 131.089 |
| Batched restoration | 149.600 | 132.440, 131.252, 129.632 | 131.252 |

All eight runs passed nine actions and 86 assertions with 72 resolved
and 46 `NO_MODEL` jobs. The twelve-month member and direct cases kept
their identity, value and provenance checks. Their individual medians
fell from 31.566 to 30.504 s and 31.355 to 30.017 s respectively. The
median suite time changed by +0.12%, within the observed variation.
It remained 4.2% above the earlier 125.983 s reference. Neither
series recorded hierarchy changes, service errors or scope warnings
before release.

All 567 focused tests passed. Two embedded tests originally expected
a context to create links between another context's observations.
Both the previous and updated binaries rejected the writes. The tests
now verify that both writers wait on the guarded endpoints, the foreign
write fails without publishing a link, and the owner succeeds. The
corrected tests also passed on the previous binaries. The production
write guards are unchanged.

With the original staging sources, all 40 canonical actions and 228
assertions passed in 615.259 s (previously 625.894 s). Both runs had
88 resolutions and four deferred jobs. The variable workloads had 332
`NO_MODEL` jobs versus 386 previously, including 54 fewer in the stream
case and 13 more in namespace resolution. The fixed four-family action
retained nine `NO_MODEL` jobs, 137 semantic calls and seven model queries.
The updated run had 26 incremental classifications and zero full
rebuilds. Only the three rollback tests logged errors. All 78 scope
lookup warnings followed release. Use this run for coverage since
the different workloads preclude attributing the suite time to batching.

### Reasoner generation checks, 28 December 2026

The [fixed selection](#member-characterization-and-attribution-28-december-2026)
still needed 410 live generation checks after batching member work. The
same checks appeared in the previous warm trace, in a mixed deployment
with new clients and the previous Reasoner, and in both traces with the
new Reasoner. Group synchronous POSTs to the Reasoner by their calling
method, ignoring the generation helper itself.

| Caller | Checks per selection |
| --- | ---: |
| Execution evidence collection, including finalization | 147 |
| Execution evidence verification | 68 |
| Member classifier | 83 |
| Selection binding capture and validation | 25 |
| Recording the collective's revision | 1 |
| Resolver owner capture and final check | 71 |
| Model validation snapshots | 15 |
| **Total** | **410** |

Runtime accounts for 322 reads and Resolver for 88, including two of the
selection binding validations. Each compact request reenters the retained
actor with its authenticated scope and lease. The actor applies the same
readiness check and portable service, revision and session as full discovery.
An unreadable actor cannot supply a fingerprint even if the client still
holds a binding. The response omits permissions, components, authority
bindings, transport schemata and worldview commitment. The feature bit
for matching resolution heads does not participate in owner equality.

Scope and lease errors propagate. There is no retry against a different
actor. A missing support flag or an unbound scope uses ordinary capabilities,
preserving client cache invalidation. The model validation session keeps
its existing memoization and publication still rechecks the live generation.
Discovery and consumers of worldview and authority details retain full
capabilities. No generation answer is cached across checks.

#### Transport measurement

Use the [same temporary probe](#measured-request-counts) and count
`capabilities` and `semanticGeneration` separately. The values below
include serialized request and response bodies, excluding HTTP headers.

| Per selection | Previous Reasoner | Updated Reasoner |
| --- | ---: | ---: |
| Full capabilities / projected checks | 410 / 0 | 0 / 410 |
| Request bytes | 260,760 | 263,220 |
| Response bytes | 3,536,660 | 138,990 |
| Combined bytes | 3,797,420 | 402,210 |

The longer operation name adds six request bytes per check. The response
falls from 8,626 to 339 bytes, a 96.1% reduction. Combined traffic for
the checks falls 89.4%. Across all 2,921 measured POSTs the earlier warm
trace carried 13,661,592 bytes and the second updated trace carried
10,266,382 bytes, down 24.9%. Background validation overlapped the
traced runs after restart, so use separate untraced runs for timing.

#### Generation timing and equality checks

We repeated the fixed selection with the same accepted Reasoner and
Resources after document validation settled. Each series restarted
Resolver and Runtime with the indicated client, enabled characterization
profiling, and excluded the first fresh context. No HTTP recorder ran.

| Client | Warm-up (s) | Three fresh contexts (s) | Warm median (s) |
| --- | ---: | --- | ---: |
| Previous | 61.148 | 40.731, 42.270, 37.966 | 40.731 |
| Generation projection | 49.638 | 41.951, 39.252, 38.085 | **39.252** |
| Previous, repeated | 49.959 | 41.164, 42.821, 37.060 | 41.164 |

The observed reduction against the two controls was 3.6–4.6%. The
ranges overlap. The earlier 33.391 s reference was faster than all three
series. The 17.6% increase relative to it triggered the repeated control.
Even the previous client was slower across preparation, mapping and
the rest of selection. The test did not isolate the cause of the absolute
timing shift. No slow semantic operations were logged during the three
series. The hierarchy counters were unchanged. Each series recorded 2,448
local mappings, 40 proof requests, 40 authority proofs and 280 shared
sessions. All 12 contexts retained the same geometry digest, four passing
assertions, 55 child characterizations, 55 mapping requests, 69 `NO_MODEL`
jobs and one resolved job.

To isolate the request cost, a separate temporary client called both
methods at every checkpoint, alternating the order within each process.
Measure each call through decoding with `System.nanoTime()`, project the
full result to the same five fields and fail on any difference. Each
context made 205 pairs in each order. All 1,640 pairs across four contexts
agreed, including the warm-up. In 1,230 warm pairs, the compact call
finished faster 976 times. The median paired saving was 0.624 ms
(0.728 ms with full first and 0.539 ms with compact first). The warm
median sum over 410 calls decreased from 3.110 to 2.851 s, or 8.3%.
This directly measured saving is about 0.26 s per selection. Other
variation in end-to-end time cannot be attributed to the projection.
Neither the comparison client nor the recorder ships with the change.

#### Scalar identity and final verification

The first canonical run passed 39 of 40 actions. In `scalar_values`,
both expressions and the repeated expression had the expected values
and identities. A subsequent plain Elevation submission returned a
different ID. Resolver performed the same four jobs as in the passing
reference. Runtime could choose a protected native arithmetic input
before an equally eligible plain observation. The graph's element order
does not encode that preference. Four isolated runs on the predecessor
passed, but reversing the two candidates in `ValueInputLookupTest`
reproduced the wrong ID on the predecessor binaries.

Runtime now considers protected inputs after ordinary candidates for a
plain request. The ordered lookup uses the existing local candidate list
and can defer each protected candidate once. It adds no graph queries.
The protected-first test went from one receipt check and the wrong ID
to zero checks and the original ID. The other order still costs zero.
An explicit input, a more specific observer and protected-only matches
still undergo their receipt checks. See [value reuse](VALUE_OPERATORS.md).

We repeated the fixed selection on the same actor after the suite. All
three series retained the geometry, assertions, job and projection counts
above and added no hierarchy work.

| Client after the suite | Warm-up (s) | Three fresh contexts (s) | Median (s) |
| --- | ---: | --- | ---: |
| Generation projection and ordered lookup | 59.873 | 45.946, 44.279, 41.491 | 44.279 |
| Previous client | 56.056 | 50.684, 39.395, 39.075 | 39.395 |
| Projection with early exit on an empty lookup | 49.195 | 49.792, 39.851, 36.633 | 39.851 |

The last comparison reverses the earlier timing order by 1.2%. These
samples do not demonstrate a repeatable wall-clock gain. The paired
request cost and measured byte reductions are the reproducible benefits.

The first 35 focused classes passed 435 tests, including mixed
protocol support, identity and readiness changes, publication races,
semantic evidence, receipt reuse, observer preference, storage and
rollback. The component publication fixture now supplies versions for
its replacement descriptors and checks that another version survives.
Both builds failed on its previous unversioned mock and passed with
the corrected fixture.

After restarting all four services on the same build with profiling off,
the catalog contained 38 staging namespaces and the canonical testcase
hash still began `0d4b5a06535d`. All six fresh contexts running the
original `scalar_values` action passed all 11 assertions. The full
suite then passed 40 actions and 228 assertions, including the three
rollback controls. Those controls accounted for the only three logged
errors. All 78 scope lookup warnings followed release.

The suite took 757.658 s versus 630.753 s before the generation change.
Resolved and deferred jobs stayed at 88 and four. The 347 `NO_MODEL`
jobs included 20 more than the earlier run. The stream test added nine,
namespace resolution had four fewer, and the remaining difference came
from actions with different numbers of generated Regions. The suite
added 30 incremental classifications and zero full classifications.

The deterministic four-family action also slowed from 20.036 to 31.579 s
in these individual runs. The main Resolver attempt took 6.799 versus
8.301 s, with 137 semantic calls and seven model queries in both.
Elapsed time after the last child Resolver result rose from 7.448 to
12.342 s. Those intervals include Runtime, test assertions and cleanup.

We isolated that action and repeated the staged suite on the same
accepted actor. Each client change restarted only Runtime and Resolver
and excluded one warm-up per workload. The earlier full-suite action
times above and these isolated warm medians measure different conditions.

| Workload and client | Warm-up (s) | Three fresh contexts (s) | Median (s) |
| --- | ---: | --- | ---: |
| Deterministic action, previous | 40.372 | 23.499, 22.979, 22.145 | 22.979 |
| Deterministic action, projection | 31.584 | 21.877, 19.566, 20.424 | 20.424 |
| Distributed suite, projection after canonical | 197.325 | 158.164, 147.958, 148.782 | 148.782 |
| Distributed suite, previous | 193.855 | 149.945, 154.015, 161.250 | 154.015 |
| Distributed suite, projection repeated | 182.520 | 169.271, 187.280, 159.560 | 169.271 |

All isolated selections passed eight assertions with nine `NO_MODEL`
jobs and one resolution. The warm runs again made 137 semantic calls
and seven model queries in their main Resolver attempt. Each distributed
run passed nine actions and 86 assertions with 72 resolved jobs and
46 `NO_MODEL` jobs. Both twelve-month Erosion cases retained member
identity, changing values and process provenance. No distributed run
logged a service error or a scope warning before release.

The earlier 125.983 s distributed median triggered the comparison.
The two projection medians bracketed the contemporary 154.015 s control.
On the last repeat, `changed_constraints` rose from 35.298 to 45.135 s
with seven `NO_MODEL` jobs and 18 resolutions. Under normal settings
Resolver logs attempt timings only above one second, so summing the
logged semantic calls alone overcounts the difference between builds.

#### Distributed generation checks

We recorded synchronous Reasoner requests from Runtime and Resolver
inside each k.Actors action, including calls below the logging threshold.
The previous client and the first projection made exactly 1,639 requests
each in `changed_constraints`, including 475 generation checks. Counts
matched for every operation when grouping both generation methods together.
Combined request and response bytes fell from 8,955,192 to 5,071,403.

Across all nine actions, the first projection left 35 full capabilities
reads. Runtime requested the live revision 26 times for semantic distance
checks on reused references. The other nine reads compared the full owner
tuple for a singular member context. Both now use the same projection
when the cycle supports it. Neither the existing context witness nor the
cycle header substitutes for a live response.

| Nine-action trace | Previous | First projection | With reference and context reads |
| --- | ---: | ---: | ---: |
| Full capabilities / projected checks | 1,429 / 0 | 35 / 1,394 | 0 / 1,429 |
| Generation request bytes | 908,844 | 917,208 | 917,418 |
| Generation response bytes | 12,326,554 | 774,476 | 484,431 |
| All measured Reasoner POSTs | 7,353 | 7,355 | 7,369 |
| All measured request and response bytes | 31,673,309 | 20,128,596 | 19,855,790 |

Generation checks carried 89.4% fewer bytes overall. Total measured
Reasoner traffic fell 37.3%. The final `changed_constraints` trace
carried 5,021,717 bytes across the same 1,639 calls. All three traces
passed 86 assertions with 72 resolved jobs and 46 `NO_MODEL` jobs.

Two other operations varied. `resolveModelPorts` ran 173, 177 and 185
times. Resolver consumes an unordered resource set. A candidate needing
an individual proof can split a batch of otherwise adjacent ports.
The same three model sizes appeared together, in pairs and singly
even within the previous run. Subtracting the repeated framing (626
request and 75 response bytes per batch) leaves 1,019,256 bytes in all
three traces. The extra twelve requests account for 8,412 bytes.

`resolveObservable` ran 2,273, 2,271 and 2,277 times. The net differences
were restores from Runtime graph queries, each with a 654-byte request
and 1,249-byte response. The final four extra restores occurred in
`distributed_elevation`. Their size, timing and restriction to contexts
with an explicit observer implicate observer reconstruction during job
polling. For example, the collective Region job grew from 1.946 to
3.081 s in the recorded runs. The graph reads started about 330 ms
after the first generation check, then recurred every 550–590 ms,
adding two reads. This is an inference because the probe excludes
the status GETs. Neither operation changed the number of generation
checks per action.

The expanded focused run passed 456 tests in 36 classes. A matching pin
still failed validation when the live service ID, revision, fingerprint
or session changed or when the response was missing. Both singular
context checks together made twelve compact reads and no full reads.

We removed the recorder, restarted Runtime and Resolver and repeated
both workloads against the same accepted Reasoner. No classification
or hierarchy invalidation occurred during either series.

| Final client | Warm-up (s) | Three fresh contexts (s) | Median (s) | Previous median (s) |
| --- | ---: | --- | ---: | ---: |
| Deterministic action | 40.173 | 27.991, 22.782, 22.261 | 22.782 | 22.979 |
| Distributed suite | 164.602 | 176.887, 157.116, 157.445 | 157.445 | 154.015 |

All four selections passed eight assertions each. Each warm run recorded
137 semantic calls and seven model queries per main attempt. All four
distributed runs passed 86 assertions each with unchanged job outcomes,
including both twelve-month cases. The distributed warm median was 2.2%
above the contemporary control and 25.0% above the earlier 125.983 s
result. The smaller responses save transport and decoding work, but the
selection and suite timings do not establish an end-to-end speedup.

The final canonical run passed all 40 actions and 228 assertions in
625.894 s against 630.753 s on the previous client. The rollback controls
again accounted for all three logged errors, and all 78 scope warnings
followed release. There were eight incremental classifications and no
full rebuilds. Resolver still completed 88 resolutions and four deferred
jobs. The variable workloads produced 386 instead of 327 `NO_MODEL`
jobs, including 52 more in `stream_relationships`, five fewer in
`ns_resolution` and a net twelve more in the Region actions. Treat
these suite times as a correctness check under varying load. The
deterministic four-family action kept its 137 semantic calls, seven
model queries and nine `NO_MODEL` jobs.

### Member characterization and attribution, 28 December 2026

The fixed selection has 13 members, four families and 55 characterization
jobs. The cost of the same proof checks was multiplied by individual
service calls. This measurement starts from the [hierarchy changes](#reasoner-hierarchy-invalidation-28-december-2026)
on distribution `202612271221` and IMOD `1cfedfe`. The control's hierarchy
counters stayed unchanged throughout all four observations.

#### Work within a retained cycle

* **Mapping.** Resolver groups adjacent candidate outputs and dependencies
  into up to 64 ordered ports per request within one discovery query.
  Split the response at the original model boundaries. Session hits
  retain their detached copies. A first-use authority proof still gets
  one model's exact reads. Oversized models use the ordinary path.
  A thrown or truncated group falls back to individual mapping so that
  invalid sources keep their diagnostics and valid siblings remain usable.
* **Classification and selection.** The actor checks one member's direct
  traits, roles and specialization together. It reevaluates that member
  after each relevant change. The local contextualizer still runs against
  its member scope. The returned concept must be concrete locally and
  after rebinding its URN on the actor. A final selection checks every
  required family before testing the requested conjunction. An invalid
  attribution still fails even if another value in the family matches.
* **Attribution.** Runtime captures the input under the transaction lock.
  The actor processes up to 32 independent members in order outside that
  lock. Every observable build and satisfiability test still runs. Failed
  or incomplete groups abort the attempt. Runtime rechecks the captured
  inputs before staging any result. Repeated members within the same
  update and custom builders keep the sequential path. The status flags
  are read from the client monitor. Missing support or a missing semantic
  binding keeps the scalar path.
* **Transport.** `buildObservable` and `baseSubstantialType` use the
  actor's Resources service and their explicit semantic arguments.
  Sending the implicit graph focus and observer caused additional
  callbacks from Reasoner to Runtime. These two calls now carry the
  authenticated owner, context and lease without reconstructing the
  graph perspective. Explicit observer operands remain in the request.
  Observer-dependent calls still prepare their perspective. The v1 response
  retains its arity with JSON `null` in input-only slots. Only the third
  argument of `match` returns the updated map.

No member results, admission decisions or negative answers are shared
between members. Each observation keeps all 55 child commits, including
the legitimate `NO_MODEL` results.

#### Measured request counts

For the trace, a temporary local probe at the synchronous JSON POST in
`Utils.Http.Client` recorded the operation, application stack, elapsed
send time, request body length and response byte count. Restrict to
Runtime and Resolver calls to the local Reasoner within each k.Actors
report's start and end times. These counts exclude headers, GETs,
other POST implementations and callbacks in the reverse direction.
They include the test harness. No call recorder ships with the change.

The warm runs after one warm-up had identical counts within each build.
The table splits those calls by caller. Test rows use the inspector or
fixture frame in the first nine application frames. The last row includes
generation checks, graph restoration and other calls outside the groups.

| Synchronous POSTs per selection | Before | After |
| --- | ---: | ---: |
| Model-port requests across the entire observation | 622 | 78 |
| Classifier checks around local invocation | 311 | 111 |
| Selection checks | 918 | 33 |
| Staging attributions | 547 | 4 |
| Building child characterization observables | 55 | 55 |
| Test inspector and native fixtures | 997 | 997 |
| All other measured requests | 1,643 | 1,643 |
| **Total** | **5,093** | **2,921** |
| Request bytes | 10,643,240 | 7,379,776 |
| Response bytes | 10,606,490 | 6,281,816 |

This removes 42.6% of measured POSTs and 35.7% of body bytes. Within
the characterization phase alone, 55 queries still considered nine
models each. They needed 55 port requests instead of 495. Across four
trials the counters remained 2,448 local mappings, 40 proof requests,
40 authority proofs and 280 shared sessions. Every trial passed four
assertions and retained the grid digest, 69 `NO_MODEL` jobs and one
resolved job. Median summed child mapping time fell from 7.686 to
2.137 s. Median summed child preparation fell from 2.980 to 1.457 s.

With tracing, warm wall times were 184.420, 117.306 and 94.902 s before
and 79.412, 62.680 and 84.281 s after. The starting stack was already
published. The revised stack ran after restarting all four services and
overlapped background document validation. Host load also varied. Use
the counts for attribution and separate measurements for untraced time.

#### Waiting for child jobs

The original client waited 300 ms before the first status GET. With 55
sequential jobs, that placed a 16.5 s floor on the sum of child waits.
Reducing mapping time did little to lower this floor. Across the first
two untraced series, median summed mapping fell from 4.163 to 1.445 s
while the median summed time in the Resolver client changed from 18.913
to 18.897 s. The mapping times are inside those waits.

The original short wait remains available when the Resolver lacks
[`resolver.job.status.publication`](#job-polling-and-observer-reconstruction-28-december-2026).
For `CHARACTERIZATION` only, a Resolver advertising
`resolver.job.status.await` accepts the first status GET immediately
with `await=true`. The user scope's job manager signals publication after
the result or failure enters the result cache. A completed task alone
cannot authorize retrieval. The HTTP response waits asynchronously for
up to 300 ms. The caller's authentication survives the async dispatch
in a request attribute and expires with the request. Each timeout is
private to the waiting request. It leaves the task and other waiters
alone. Further polls use the usual backoff. Clients without the flag
keep their initial delay. The job ID, cancellation and result GET are
unchanged.

#### Selection timings without the HTTP recorder

The three series used the same accepted Reasoner and Resources, with
publication settled. Restart Resolver and Runtime for each series, with
characterization profiling enabled on both. The control used their
predecessor binaries against the updated Reasoner. This keeps the server
and its hierarchy warm across the comparison. It also gives the control
the smaller semantic responses, so the timings isolate the additional
changes in the clients and Resolver. The measurements used local classpath
overlays on distribution `202612271221`.

| Fixed 13-member selection | Warm-up | Three fresh contexts (s) | Warm median | Sum of child Resolver waits, median |
| --- | ---: | --- | ---: | ---: |
| Previous Resolver and Runtime | 122.943 s | 69.464, 59.414, 57.815 | 59.414 s | 18.913 s |
| Batched semantic calls and lean construction | 56.135 s | 49.381, 46.870, 46.589 | 46.870 s | 18.897 s |
| Also await first status | 45.115 s | 36.892, 33.391, 32.978 | **33.391 s** | **5.372 s** |

The warm median decreased by 26.023 s (43.8%). All 220 child calls
in the last series returned in 79–268 ms including submission and
retrieval, below the first retry interval. There were no HTTP failures.
An earlier experimental build lost authentication on async redispatch
and returned 403 before retrying. It was corrected and excluded.

All three series passed four assertions per context with geometry
digest `9ec3891ab3177a17e28180e7a9970774a97e00b489a9a81e62bd27076ba39438`,
55 child characterizations, 69 `NO_MODEL` jobs and one resolved job.
The final projection and authority counts matched the traced series.
There were no additional hierarchy drops or classifications. The
[historical 37.783 s reference](#deployed-measurements) used a smaller
catalog and different profiling flags.

#### Focused verification

`CandidatePortBatchTest` verifies 990 ordered synthetic ports over 55
queries including distinct first-use proofs, partial failures and cache
isolation. `AttributionBatchTest` exercises 13 members in four families.
It retains 52 builds, 52 satisfiability checks and 312 pairwise tests
while reducing transport calls from 520 to four. It also checks a
failed second group, repeated member composition and concurrent edits.
`ObservableConstructionTransportTest` retains all 55 explicit observer
operands with no implicit graph perspective. `SemanticCycleFacadeTest`
and `AcceptedSemanticCycleTest` check typed results, scope ownership and
actor rebinding. Run `MemberClassifierExecutorTest` with
`-Dclassifier.generator.source=<path to RandomContextualizers.java>`
to include the sibling generator's authored vocabulary closure.
`JobManagerTest` holds publication open after the task finishes.
`PollingFutureTest` checks the single status and retrieval requests,
timeouts and cancellation during a wait. `JobStatusSecurityTest` runs
the production filter chain for both dispatches and an anonymous request.

#### Integrated verification of the member changes

The combined run passed all 226 focused tests in 18 classes. For the live
checks we withdrew the temporary selection namespace, confirmed 38 staging
namespaces and the original testcase hash (`0d4b5a06535d…`), then ran with
normal service settings. The comparison uses the [preceding hierarchy
build](#integrated-verification-with-profiling-disabled).

| Canonical VXII suite | Previous | With member changes |
| --- | ---: | ---: |
| Actions / assertions passed | 40 / 228 | 40 / 228 |
| Elapsed | 868.617 s | 630.753 s |
| Resolved / deferred / `NO_MODEL` jobs | 88 / 4 / 322 | 88 / 4 / 327 |
| Deterministic four-family action | 30.155 s | 20.036 s |
| Top-level semantic calls / model queries in that action | 137 / 7 | 137 / 7 |
| `NO_MODEL` jobs in that action | 9 | 9 |

These are single runs. Every action took less time, although generated
work varied. The stream test added 14 junctions and three connections,
namespace resolution added six freshwater regions, and the other changed
actions had a net decrease of 18 jobs. Each of those actions had a
different number of generated bare Regions. Each suite recorded only
the three expected rollback errors and 78 scope lookup warnings, all
after release. The revised run incurred 170 flushes and 28 incremental
classifications for 89 new names in 1.295 s, with no full reconstruction.

All four runs of the staged distributed suite passed nine actions and
86 assertions each. Every run had 72 resolved jobs, 46 `NO_MODEL` jobs
and no service errors. All 70 scope lookup warnings followed release.
The first run took 152.927 s. Warm times were 129.465, 125.127 and
125.983 s, median **125.983 s**, down from 164.510 s. Both twelve-month
Erosion cases retained the selected member's quality identity, changing
values and process provenance, without repeating initial measurement.
The four runs together added three incremental classifications and no
full classifications.

This traced selection still contained 410 `capabilities` calls
to Reasoner (322 from Runtime and 88 from Resolver), with 3,536,660
response bytes. These include generation checks around classifier
invocation and verification of inherited execution evidence. The
[generation projection](#reasoner-generation-checks-28-december-2026)
keeps those checkpoints.

### Reasoner hierarchy invalidation, 28 December 2026

A semantic generation can stay valid while its private OWL graph grows.
The actor classifies the final graph to reject unsatisfiable names during
acceptance. Resolving a new qualified expression later can add a class
declaration and subclass restrictions. HermiT 1.4.5.519 reloads its
tableau for these changes and discards the classified hierarchy. The
first subsequent lookup of descendants, ancestors or equivalences pays
for classification again. Reading the same graph repeatedly is cheap.

Two frequent callers are authority dependency discovery, which must
include inferred descendants, and consequence rule selection, which
uses inferred parents and equivalents. The operation that pays for the
rebuild can be different from the one that caused it. Sampling the
paired experiment below found 24,044 of 24,930 quasi-order classification
samples inside HermiT's `classifyDoesSubsume`. The cost comes largely
from testing potential relationships, even when adding a single name.

#### Which answers survive

[IncrementalHierarchyReasoner](../klab.services.reasoner/src/main/java/org/integratedmodelling/klab/services/reasoner/owl/IncrementalHierarchyReasoner.java)
belongs to one buffered OWL actor. It retains the previous named hierarchy
only across logical additions with an unchanged imports closure by object identity.
Every added logical axiom must have the form `FreshName ⊑ expression`,
where the subject is absent from the last classified hierarchy. This
condition must hold across **all** intervening flushes. Assigning every
fresh name the empty set extends any old model. Consequently all
relationships between old classes stay exact, and an old satisfiable
class cannot be subsumed by a fresh name.

HermiT still runs its ordinary flush and consistency checks. Each new
name is tested in the updated tableau. Model labels bound its possible
parents. HermiT verifies uncertain subsumptions, groups equivalent and
impossible classes, and recomputes direct edges. The seed contains no
provider decisions. The OWL answer caches and authority proofs still
expire. In particular a new descendant can introduce an authority
dependency for an existing queried class.

Logical removals, declaration removals, changes to the imported documents,
old-class constraints, equivalences, other
logical edits and loss of a classified name discard the seed. A new
actor begins with no seed. The data-property classifier follows its
ordinary path. The differential tests should run on any HermiT upgrade
because the implementation uses its protected classification hooks.

`OWL.makeSubclass` can install a provisional display label that
`SemanticsBuilder` replaces through `OWL.setDisplayLabel`. Replacing
it removes an annotation assertion and adds another. Treating every
removal as a logical retraction discards a valid seed in this case.
Only annotation assertion removals receive this exception. They have
no DL interpretation. The manager change listeners still observe them
and retire affected evidence.

The generated class can also add a path from the derived ontology to
the bearer's namespace. When the target is already included, the logical
union stays the same. Compare the full imports closure before and after
the flush by object identity. Require a resolved added import. Comparing
the manager's lookup result directly to a closure entry can give a false
miss because OWLAPI may return different wrappers. The qualified Region
test exercises this through the actual builder, including the first
reference to a namespace. Replacing an imported ontology with another
one that has the same named classes still requires fresh classification.

Read `semantic.caches.classification` in the Reasoner status metadata.
Compare deltas on the same accepted actor. `flushes` counts nonempty
backend flushes through all OWL entry points. `hierarchyDrops` counts
transitions from classified to unclassified. Multiple flushes can
precede one classification. `fullBuilds`, `incrementalBuilds` and
`classifiedAdditions` distinguish whole builds from new names processed.
`fullNanos` and `incrementalNanos` measure classification work only.
`annotationRemovals` counts annotation removals encountered while
checking a potential seed. Status reads use counters without taking
the OWL monitor.

#### Cold classification

The quasi-order classifier normally asks whether a child can exist outside
all of a group of three to six possible parents. In a separate diagnostic
on the IMOD subset, 641 groups had exactly 44 candidates. The new backend
uses the same HermiT test for groups of 7 to 64 as well. A single witness
refutes the entire group. If none exists, the ordinary traversal continues.
Two alternatives can both entail a common parent without either alternative
being mandatory. The differential tests cover this case and a successful
joint counterexample. Deterministic classification remains unchanged.

On the flattened graph below, a fresh stock classification took 96.563 s
of thread CPU. After one warm-up, three independently constructed classifiers
with wider tests needed 22.313, 21.328 and 26.828 s of thread CPU. Their
median elapsed time was 27.890 s. These trials overlapped service startup.
Across the four builds, `widerWitnesses` counted 639–642 successful groups
out of 834–835 `widerTests` per build. Every result matched stock HermiT
on all 1,415 names including top and bottom.

#### Paired single-name experiment

Use JDK 21 with the compiled Reasoner and its dependencies on the
classpath. Supply a local, imports-expanded OWL ontology. For the
IMOD subset used [below](#deployed-selection-and-hierarchy-costs-27-december-2026),
the ontology is the union of distinct axioms in the accepted root's
imports closure, saved in OWL functional syntax. It has 1,413 named
classes and 3,514 logical axioms. The benchmark modifies its in-memory
copy only.

```powershell
javac -proc:none -cp "$classpath" -d target/hierarchy tools/validation/HierarchyBenchmark.java
java -cp "target/hierarchy;$classpath" org.integratedmodelling.klab.services.reasoner.owl.HierarchyBenchmark `
  "$snapshot" "http://integratedmodelling.org/ks/earth#Region" 3
```

[HierarchyBenchmark.java](../tools/validation/HierarchyBenchmark.java)
uses independent buffering reasoners on the same ontology. It alternates
the order, verifies both directions of the full and direct hierarchies,
equivalence groups and satisfiability after every step, and excludes
verification from timing. Trial −1 builds the initial hierarchy. Trial 0
adds the first name and warms the update path. Each subsequent trial
adds another declared Region subtype and measures flush, consistency
and a descendant query. All four updates increased the count by one,
from 35 to 39 including bottom. The last comparison covered 1,419
names including Thing and Nothing. All comparisons matched.

| Work on the same graph | Stock HermiT | With incremental classification |
| --- | ---: | ---: |
| Whole hierarchy builds, initial plus four updates | 5 | 1 |
| New names classified incrementally | 0 | 4 |
| Initial classification, thread CPU | 70.891 s | 69.578 s |
| Three measured updates, elapsed seconds | 100.615, 77.428, 96.614 | 0.350, 0.302, 0.154 |
| Median elapsed per update | 96.614 s | 0.302 s |
| Median classification thread CPU per update | 77.078 s | 0.016 s |

The paired process recorded JFR samples and overlapped local service
startup. The measurements isolate incremental reuse before widening the
cold classifier's group test. This experiment
measures the cost of a new subclass on a classified graph. An unchanged
warm observation need not pay for any classification.

For a reproducible differential check without a local ontology, run
[HierarchyDifferential.java](../tools/validation/HierarchyDifferential.java).
It compares each state with a freshly constructed stock reasoner. The
default 240 seeds exercised 720 incremental batches with 3,253 new
names. All 108,126 checks agreed. Adding a constraint to an existing
class and then removing it forced 96 full rebuilds as expected.

```powershell
javac -proc:none -cp "$classpath" -d target/hierarchy tools/validation/HierarchyDifferential.java
java -Xmx600m -XX:ActiveProcessorCount=2 -cp "target/hierarchy;$classpath" `
  org.integratedmodelling.klab.services.reasoner.owl.HierarchyDifferential 240
```

Run the structural checks with the following command after compiling
the sibling modules together. These cover successful wider countermodels,
real qualified expression construction, authority dependency invalidation
and changes to imported ontologies.

```powershell
mvn -o -pl klab.services.reasoner -am test "-Dsurefire.failIfNoSpecifiedTests=false" `
  "-Dtest=IncrementalHierarchyReasonerTest,HierarchyQueryCacheTest,OWLInferenceCacheTest,IdentityHierarchyCacheTest,AuthorityDependencyCacheTest,AuthorityDependencySupportTest,ConsequenceRuleIndexTest,ConsequenceRuleQueryTest,MonotoneRefinementTest,ClassifierNativeAdmissionTest,AssertedHierarchyIndexTest,ContextualRequestAdmissionTest"
```

#### HTTP serialization during validation

A 30-second JFR recording of Resources and Reasoner during the first
selection showed 617,474 nonempty socket writes from Resources carrying
22,601,352 bytes to client ports. Of these, 595,679 writes were below
128 bytes. These are JVM socket operations, not HTTP request counts.
The sampled serializer stacks showed nested `ObjectMapper.writeValue`
calls while emitting fields. With Jackson's default flush policy, each
such call flushes the generator. Reasoner samples included capabilities
reads and worldview revalidation. Those operations still check access
and revalidate changing inputs.

The shared polymorphic serializer now emits both the class name and field
values through the active provider. An alternating benchmark with 900
models and three observable declarations repeated in outputs and
dependencies emitted byte-identical 5,592,975-byte documents. The number
of stream writes fell from 248,421 to 701 and flushes from 248,421 to one.
After three warm-ups, seven pairs gave median local serialization times
of 155.053 ms and 110.395 ms. The transport test also covers disabled
root flushing, live observation bindings and nested error paths.

In another 30-second recording during first selection, Resources wrote
63,373,440 bytes to client ports in 8,004 socket writes. The windows
include concurrent publication and carry different amounts of data.
The byte-identical local comparison above isolates the serializer change.

#### Deployed measurements

The same four services, IMOD `1cfedfe` and 13-member fixed selection
described [below](#fixed-selection-on-the-same-host-and-catalog) ran on
the local `202612271221` distribution with changed classes first on the
classpath. Both series began with a four-service restart, verified the
eight-statement fixture against the catalog and ran four fresh contexts
with characterization profiling. The instrumented control used the
original group size and serializer. Its initial conservative guard
rejected every extension on this workload, exercising the stock full
classification path. The final stack includes both Reasoner changes
and the serializer change. No worldview files changed.

Compare the **whole lifetime of the accepted actor** through the last
trial. Publication can prepare additional names while the test client
connects. Both runs ended at generation 1 with the same number of
nonempty flushes, drops and classification requests.

| Counter | Instrumented control | Final |
| --- | ---: | ---: |
| Nonempty flushes | 241 | 241 |
| Hierarchy drops | 21 | 21 |
| Full classifications | 22 | 2 |
| Incremental classifications | 0 | 20 |
| Newly classified names on the incremental path | 0 | 37 |
| Full classification time | 2,114.851 s | 44.790 s |
| Incremental classification time | 0 s | 1.178 s |

This removes 97.8% of the measured classification time. The counts
cover startup, validation and observation. They do not measure time
spent exclusively by the selection. Before launching the client,
the control was at 182 flushes and three full builds. It then spent
1,817.785 s on 19 more full builds. The final run was at 184 flushes,
two full and three incremental builds. It added 33 names in 17
incremental classifications taking 0.921 s in all. Status exposed
the counters in 232 additional bytes in the last sample.

| Fixed selection | First use | Three repeats, seconds | Repeat median |
| --- | ---: | --- | ---: |
| Dec 27 after full restart | 436.758 s | 89.246, 89.108, 74.253 | 89.108 s |
| Dec 28 control overlapping publication | 1,595.950 s | 395.743, 283.302, 101.661 | 283.302 s |
| Dec 28 final overlapping publication | 166.110 s | 107.831, 77.327, 78.528 | 78.528 s |

Every trial passed all four assertions on the same grid, with 55
characterizations, 495 mapping calls, 69 `NO_MODEL` jobs and one resolved
job. The final four trials retained 2,448 local mappings, 40 proof
requests, 40 authority proofs and 280 shared sessions. The first
selection on each Dec 28 stack included a 30-second socket recording.

An application reporting operational can still be publishing documents.
The control's first three trials included document validations taking up
to 227.386, 93.421 and 62.923 s respectively. Runtime was sampled in
selection evidence collection waiting for the same actor that validates
documents. In the final series validation was still active on the second
trial. Its count reached 46 before the third. The last two trials had
no further classification or semantic operations above the logging
threshold. The median of the three repeats therefore mixes different
amounts of validation work. Compare first-use times separately from
measurements on a quiet actor.

A second four-context series after publication finished had **zero**
further flushes, drops or classifications. It passed the same checks
and repeated the same projection counts. After an 83.979 s warm-up,
the times were 111.316, 52.192 and 56.382 s, median 56.382 s. A local
differential test overlapped the slowest repeat. Retain the whole range
and use the first series for the restart comparison. The older 37.783 s
reference had different flags and only 440 mappings.

Summing the 55 profiled child Resolver times per trial gave a 17.873 s
median in this second series, including a median of 3.217 s in mapping.
A 60-second Runtime recording during warm-up also showed waits in
observable construction, attribution and classification of individual
members. These durations can overlap. Further steady-state investigation
should count per-member calls and measure their waits separately from
hierarchy work.

#### Integrated verification with profiling disabled

The staging project reported 38 namespaces after withdrawing the fixed
fixture. The canonical testcase was unchanged (SHA-256 prefix
`0d4b5a06535d`). Resolver and Runtime restarted with normal settings.
Reasoner and Resources stayed up. The private distributed fixtures were
present. The following comparison uses the Dec 27 candidate and the
Dec 28 build, each with its own warm-up history.

| Canonical VXII suite | Dec 27 | Dec 28 |
| --- | ---: | ---: |
| Passed actions / assertions | 40 / 228 | 40 / 228 |
| Elapsed | 2,442.992 s | 868.617 s |
| Resolved / deferred / `NO_MODEL` jobs | 88 / 4 / 372 | 88 / 4 / 322 |
| Four-family deterministic selection | 37.947 s | 30.155 s |
| Logged slow `cycle.semanticDependencies` time | 1,023.790 s | 1.161 s |
| Logged slow `cycle.consequenceRules` time | 449.145 s | 1.237 s |

These are single runs. Slow request sums can overlap and omit calls
below the logging threshold. The Dec 28 run made 173 nonempty flushes,
28 hierarchy drops and 28 incremental classifications for 91 new names
in 1.531 s. It made no full classifications. Each run logged three
errors from the three rollback tests and 78 scope lookup warnings, all
after release. Random stream generation accounted for 47 of the net
50 fewer `NO_MODEL` jobs. The realm and missing-classifier actions took
longer and generated six versus four and three versus one bare Regions
respectively.

The deterministic selection retained nine `NO_MODEL` jobs, one resolved
job, 137 semantic calls and seven model queries. Its context took 30.134 s
from registration to release, compared with 30.02 s on Dec 25 and
287.062 s on the original Dec 27 distribution. No slow dependency
lookup was logged for this action. Identity and quality at the start
of the suite were slower than on Dec 27 (7.148 versus 4.733 s and
11.534 versus 9.620 s). Repeating them individually on the warm stack
gave the following measurements. These repetitions test steady state,
leaving startup variability in the single-run comparison.

| Isolated action | Warm-up | Three repeats, seconds | Median |
| --- | ---: | --- | ---: |
| `check_substantial_identity` | 2.250 s | 0.868, 0.930, 0.809 | 0.868 s |
| `resolve_quality` | 3.319 s | 2.818, 3.712, 2.996 | 2.996 s |
| `select_deterministic_four_families` | 28.514 s | 27.244, 23.880, 25.400 | 25.400 s |

All twelve fresh contexts passed. None caused any further flushes or
classifications. Each deterministic selection retained the same Resolver
counts as in the full suite.

The [distributed k.Actors suite](../tools/validation/vxii-distributed/README.md)
passed all nine actions and 86 assertions on each of four runs. Every
run logged 72 resolved jobs and 46 `NO_MODEL` jobs, matching Dec 27.
The first took 196.529 s, including 14 flushes and three incremental
classifications for ten new names in 0.143 s. The three warm runs took
164.510, 159.015 and 165.079 s, median 164.510 s, compared with one
warm run of 166.243 s on Dec 27. No hierarchy counter changed during
these repeats. All scope lookup warnings followed release. No service
logged an error in the distributed runs.

Both temporal cases ran twelve monthly Erosion updates, with an explicit
observer and with geometry alone. They verified the selected member's
quality ID, the value change at each step, process provenance and the
unchanged number of initial measurements. The fixtures use the worldview's
existing valid bearers. They do not establish that Freshwater implies
Terrestrial or introduce a BaseflowWaterVolume concept.

### Deployed selection and hierarchy costs, 27 December 2026

The original local distribution `202612271221` (Services `150c2f145`) ran
the unchanged staging suite at `6c30fafa6` with IMOD `1cfedfe`. All 40 tests
and 228 assertions passed in 4,571.571 s. The Resolver logged 342
`NO_MODEL`, 88 resolved and four deferred jobs. These are elapsed times on
the workstation. Keep first use of new semantic expressions separate from
subsequent requests on the same accepted generation.

For the final comparison the service JVMs used the changed classes over
the same distribution. The staging checkout was clean, the original
testcase SHA-256 started with `0d4b5a06535d`, and Resolver and Runtime ran
without profiling flags. Both runs passed every action and assertion.
Each run logged 78 Runtime scope lookup warnings. Matching the context IDs
and timestamps showed that all 78 followed release in each run.

| Canonical workload | Original | Final candidate |
| --- | ---: | ---: |
| Actions and assertions | 40 / 228 | 40 / 228 |
| Elapsed | 4,571.571 s | 2,442.992 s |
| Resolved / deferred / `NO_MODEL` jobs | 88 / 4 / 342 | 88 / 4 / 372 |
| Deterministic four-family action, 9 `NO_MODEL` and 1 resolved | 287.085 s | 37.947 s |
| Partial-support selection | 27.594 s | 104.482 s |

These are single sequential runs. The stream relationship action accounted
for the net 30 additional `NO_MODEL` jobs. Its junction jobs went from
56 to 81 and connection jobs from 11 to 16. Counts in the other randomized
actions varied in both directions. The partial-support case had 6 versus
20 bare Region jobs, 14 versus 42 total `NO_MODEL` jobs and one additional
56.149 s dependency check above the logging threshold. The deterministic
four-family case had no such slow checks on the final run. Across all
actions, summed above-threshold `cycle.semanticDependencies` request time
fell from 2,146 to 1,024 s and `cycle.consequenceRules` from 968 to 449 s.
Calls can overlap. A single suite run cannot attribute those differences
to the implementation. Use the fixed workload below for warm comparisons.

The retained service logs show an earlier slowdown. The table uses the
registration and release of the fifteenth test context in the last
40-context run on Dec 25, the first on Dec 26 and the original deployment on
Dec 27. In each run the deterministic four-family action had nine
`NO_MODEL` jobs and one resolved job. The timed Resolver attempts reported
137 semantic calls and seven model queries. The last column sums execution
times for `cycle.semanticDependencies` above the logging threshold.

| Date | Context elapsed | Slow dependency calls | Logged dependency execution | Remaining elapsed |
| --- | ---: | ---: | ---: | ---: |
| Dec 25 | 30.02 s | 4 | 10.795 s | 19.22 s |
| Dec 26 | 67.06 s | 3 | 17.796 s | 49.27 s |
| Dec 27 | 287.06 s | 3 | 240.988 s | 46.07 s |

The three nonoverlapping calls went from 6.375, 5.912 and 5.509 s to
78.950, 77.078 and 84.960 s. This accounts for essentially the entire
Dec 26 to Dec 27 increase on this action. The Dec 25 to Dec 26 increase
in the remaining time needs separate investigation.

These are individual runs with different warm-up histories. Thread samples
on Dec 27 showed `AuthorityDependencySupport.compute` enumerating subclasses
and `ConsequenceRuleIndex.semanticKeys` reading parents. Both reached
HermiT class hierarchy construction. Another sample captured locality
module extraction. A validation of one document took 142.5 s.

To isolate the hierarchy cost, compile the two IMOD source trees with the
same Services classes and the same three core OWL inputs. The ODO SHA-256
started with `008d603a91eb`. The diagnostic uses the 26 ontology namespaces,
omitting authority roots, external identity declarations and their dependent
roots. It omits observation strategies. Both resulting inputs compiled as
`VALID`. Each trial creates a fresh HermiT instance on the already compiled
graph, checks consistency, verifies that the class hierarchy is cold, times
`getSubClasses(earth:Region, false)` and immediately repeats the lookup.
Reverse the order for each pair and exclude the first pair. Measurements
below cover three subsequent pairs on JDK 21. The service restart ran
concurrently, so the build thread's CPU time is also reported.

| IMOD | Declarations kept / total | OWL classes / axioms | Hierarchy median (range) | Thread CPU median | Cached read range |
| --- | ---: | ---: | ---: | ---: | ---: |
| `a2306af` | 770 / 831 | 951 / 6,912 | 3.288 s (2.949–3.606) | 3.188 s | 0.107–0.174 ms |
| `1cfedfe` | 1,205 / 1,267 | 1,413 / 12,019 | 53.413 s (51.642–55.983) | 52.125 s | 0.144–0.240 ms |

The source change alone reproduced a 16-fold increase in hierarchy
construction on this subset. The probe does not isolate a particular
axiom or quantify the entire deployed slowdown. For follow-up, count
actual OWL flushes and first hierarchy reads per semantic revision.
Preserve the enumeration proof when an authority can introduce descendants.

#### Fixed selection on the same host and catalog

The fixed namespace and testcase had SHA-256 prefixes `c993aeba039d` and
`cfbe71f9a670`. The control and mapper-evidence trials each started fresh Resolver and
Runtime processes with characterization profiling enabled and an already
running Reasoner. Each series used one warm-up followed by three fresh
contexts. Series after a four-service restart include a separate first-use
measurement. All the trials passed four assertions,
returned the retained grid digest `9ec3891ab3177a17…`, and recorded 55
characterizations, 69 `NO_MODEL` jobs, one resolved job and 495 mapping calls.

| Stack | Warm-up | Three measured trials, seconds | Warm median |
| --- | ---: | --- | ---: |
| Deployed reference | 156.656 s | 113.393, 99.289, 100.806 | 100.806 s |
| Distribution support after full restart | 480.768 s | 103.973, 94.910, 94.820 | 94.910 s |
| Distribution support with mapper input evidence | 115.584 s | 98.692, 96.021, 107.851 | 98.692 s |
| Final candidate after full restart, including per-member lookup reuse | 436.758 s | 89.246, 89.108, 74.253 | 89.108 s |

The final median is 11.6% lower than the immediate reference. Each set of
four trials reported 2,448 local mappings, 40 proof requests, 40 authority
proofs and 280 shared sessions. The first request in the earlier full
restart included four dependency checks taking 64–71 s each and a 75 s
consequence lookup. The final candidate's three slowest first-use calls
were dependency checks at 66.160, 65.098 and 61.362 s. Its warm runs had
no semantic calls over the logging threshold. The reference Reasoner was
already running, so the first-use times are not a paired restart comparison.

The December 12 median of 37.783 s remains substantially faster. Its
profiling settings and available catalog differed. Each of the 55 profiled
queries now maps nine candidates and filters them in one call. The older
440-call workload averaged eight mappings per query. The private fixture
still declares eight models. The newly visible public CORINE model is a
likely additional candidate. Timing logs omit individual model names. Keep
the public catalog and the IMOD revision fixed for a closer comparison.

#### Live Resources restart

The [separate probe](../tools/validation/vxii-distributed/README.md#resources-restart)
passed 11 of 11 assertions on the authenticated local stack. Resources
restarted at 20:25 local time. Runtime, Reasoner and Resolver retained
their process identities. The accepted generation advanced from 6 to 7.
Both original snapshots remained readable, the new projection acquired
a different ID and an unchanged repeat retained that ID. The 1,046.088 s
test time includes service restart, validation and cold resolution.

A fixed 600-second pause in earlier attempts could expire while Resources
was waiting for in-flight document validation, or while the previous
generation was still serving requests. Wait for the new process and
settled generation using the service monitors. Treat time the catalog
spends reconciling as part of service recovery when measuring restart,
and exclude it from warm fixed comparisons.

#### Deployed distributed measurements and temporal checks

The [separate VXII testcase](../tools/validation/vxii-distributed/README.md)
at SHA-256 prefix `127461c41829` passed **9 actions and 86 assertions**
in 166.243 s on the already running stack. This was a functional run with
Reasoner exception recording. It is not a warm benchmark. All four private
namespaces and the testcase matched their staging copies. The original
suite was unchanged. These checks used the candidate service classes from
a local classpath overlay. Only Runtime needed the subsequent fixture
barrier. Rebuild the distribution to retain the changes across normal
launcher restarts.

| Workload | Observed result |
| --- | --- |
| Direct and native providers | Direct values 77 and 88 without discovery. One native measurement at 10 without a projection. |
| Freshwater catchments on explicit geometry | Three discoveries, three classifications, two measurements at 10 and 30. Repeating the request added none. |
| Containment | Three measurements, one maximum of 30. Repeating kept the field ID. Changing constraint visibility replaced the projection once. |
| Monthly Erosion, with and without an observer | Two measurements in each case. Twelve commits from January to December 2014 lowered the same selected Elevation from 10 to −2 with no remeasurement. |

The scheduler test for temporal projection itself ran against embedded
Neo4j. It made four mapper calls across initialization, two changes,
a database reopen and a third change. The deployed monthly actions updated
a selected native measurement. CatchmentArea has no corresponding Erosion
process in this catalog.

The first monthly run passed its value assertions but closed an observer
context during an optional change request. The Reasoner rejected the revoked
cycle. Waiting for the existing cycle queue before closing both monthly
contexts removed that failure. A full recording still showed two rejections
during teardown of the two direct-provider actions. With the bounded wait
on all nine fixture contexts, the next recording showed zero rejections
and the service logs showed zero errors. All 16 scope lookup warnings
followed release of their respective contexts. Both full recordings had
seven unavailable captured meanings during optional consequence selection.
The Reasoner returns unavailable evidence in those cases. The tests do
not establish completeness of optional consequence discovery. The barrier
does no work outside an explicit testcase call and leaves revocation on
shutdown unchanged.

### Local worldview startup, 23 December 2026

The [follow-up publication benchmark and Resources profile](STARTUP_VALIDATION_2026-12-23.md)
use the later 12:48 distribution, after the first set of changes below.
The [controlled comparison](CONTROLLED_STARTUP_2026-12-23.md) repeats publication
with fixed CPU affinity and compares indexed discovery against a full classpath scan.
The [workspace profile](WORKSPACE_LOADING_2026-12-23.md) separates language setup,
parsing, dependency ordering and validation, with a second series using the standard timer.

The reference was the Java 21 develop distribution built at 08:40 on 23 December,
commit `609b56b0f`. The comparison used the same distribution with the modified
classes first on the classpath. Neither run restarted the user's services. Other
service activity and local tests varied during the measurements. Treat elapsed
times as observations on this machine and use the work counts for regression checks.

**Publication replay.** One Resources snapshot contained 26 ontologies and two
strategies from `imod`. Both versions used the same five OWL files, seven validated
authority configurations, captured responses and pinned codelist repository commit.
Each JVM ran a warm-up and three fresh private compiler builds. The candidate ran
first. Earlier sandbox runs that stopped while materializing provider responses
were discarded. Each build checked all 28 documents, performed a final classification and
returned `VALID` with zero diagnostics. Supplier discovery, first-time provider
capture and service launch were outside the timed interval.

| Publication measurement | Reference | Candidate |
| --- | ---: | ---: |
| Warm wall time, median (range), s | 238.55 (146.94–304.38) | 139.82 (126.03–154.42) |
| Warm build-thread CPU, median (range), s | 198.16 (139.16–232.89) | 108.77 (108.36–115.91) |
| Warm description reconciliation, median (range), s | 70.01 (34.10–81.47) | 14.15 (9.76–18.94) |
| First build, wall / build-thread CPU, s | 306.40 / 230.34 | 153.68 / 131.25 |
| Entailment requests / misses per build | 166,193 / 127,610 | 99,404 / 61,335 |
| Satisfiability checks / actual flushes / reasoner creations | 2,272 / 130 / 1 | 2,272 / 130 / 1 |
| Staged nodes / edges / definitions / universal bounds | 911 / 995 / 79 / 156 | 911 / 995 / 79 / 156 |

The warm median decreased by 41.4%. The ranges overlap. The original build's
last trial, when fewer other tasks were running, took 146.94 s. The repeatable
result was 66,789 fewer entailment requests and 66,275 fewer misses per build.
The publication timings used the OWL changes alone over the packaged Reasoner.
The separate discovery trial exercised the HTTP and provider selection changes.

The disjointness scan shares one guarded hierarchy query. The unclassified
HermiT path can leave inherited restrictions to their named parents only when
the flushed reasoner covers those edges. A new restriction at the owner, a
compound edge, a skipped parent or an assertion outside the import closure keeps
the original check. `TargetedBoundDiscoveryTest` compares complete bound records
with full classification and checks which owner queries are avoided.

**Watcher and discovery.** The Windows watcher saw a JGit fast-forward from
`b6df082` to `ba4ade9` in throwaway checkouts of the nine changed source and
strategy files. With callbacks held until after checkout, the warm median fell
from 18 events (16–18) to nine (9–9). Deletes delivered for existing replacements
fell from nine (8–9) to zero. All four candidate checkouts reported one update for
`chemistry.kwv`. Manager tests also cover delayed events, real deletion, invalid
replacement and restoration with the original import still present.

Two loopback providers served identical projects through the HTTP clients and
Resources controllers. The selected owner retained all documents and the other
provider contributed only project routing information. A field comparison of the
composed snapshots matched after ignoring iteration order only within semantic
type sets. Both providers checked the caller-visible view on every poll.

| Discovery per poll | Reference | Candidate |
| --- | ---: | ---: |
| First response bodies combined, bytes | 5,493,996 | 2,760,383 |
| Warm response bodies combined, bytes | 5,493,996 | 13,385 |
| Warm requests / full downloads | 2 / 2 | 2 / 0 |
| Warm median (range), ms | 1,370 (1,305–1,656) | 480 (440–1,027) |

A routing header cannot certify unchanged source. For service discovery, an
upgraded Resources server first authorizes and validates the complete response,
then compares its exact JSON representation with the client's ETag. Only a
matching 304 can reuse the previous response body. Each decode gets fresh objects.
User-scoped requests keep their own authorization path. Older servers can keep
returning full responses.

**Reproduction.** [CapturedWorldviewProfile](../tools/validation/CapturedWorldviewProfile.java)
takes a trusted fixture directory and the local authority Git repository. The
fixture holds the original single-view Resources list response in `world.json`,
a verified `catalog.json`, the exact repository commit in `ref.txt` and the OWL
files under `knowledge/`. Keep provider data private. Use the same input bytes
and JVM flags for both runs, separate disposable homes and the corresponding
Reasoner distribution in `$reasoner`. The local reference snapshot had SHA-256
`ae63ce76d95d8fdfeabb9d0377fa2a1d58d0a92db97523c135a5be404fa917ad` for the
worldview and `3523a01e5691b622b7db6681bde7c685211c7854cc737478bdc9a39fedfd44c6`
for the authority catalog.

```powershell
javac -proc:none -cp "$reasoner/*" -d "$scratch" tools/validation/CapturedWorldviewProfile.java
java -Xmx2g "-Duser.home=$scratch" "-Djava.io.tmpdir=$scratch" "-Dklab.reasoner.traceCandidate=true" -cp "$scratch;$reasoner/*" org.integratedmodelling.klab.services.reasoner.internal.CapturedWorldviewProfile "$fixture" "$repository"
```

On a live restart, `-Dklab.reasoner.traceCandidate=true` also records
`PERSISTENT_CAPTURE`. Its reason distinguishes an exact match, a verified legacy
match, a refresh or a new capture. Compare the configuration and provider input
digests across restarts. The isolated timings do not predict the duration of a
cold authority bootstrap.

### Parameterized resource types, 21 December 2026

The table component needs a saved numeric resource to return an object descriptor for
`#profile=stations`. Compare `ResourcesProvider.retrieve` at `292697844` and the candidate
with the same updated registry and `table.probe` archive. The original provider is a
cost reference only. It returned the wrong type. A mocked catalog returned a fresh
NUMBER descriptor on each call. The registry used the packaged adapter, and each trial
used a fresh caller. Java 21 ran at tier 1 with one excluded warm-up and three timed
batches of 1,000 retrievals in each process. JSON size was checked outside the timer.

| Provider in run order | Correct OBJECT results per batch | Warm median | Range |
|---|---:|---:|---:|
| Original | 0 | 61.993 ms | 56.714–66.536 ms |
| Invocation-aware | 1,000 | 85.978 ms | 81.143–88.079 ms |
| Original repeated | 0 | 58.488 ms | 56.652–70.338 ms |

Each batch made 1,000 catalog reads and returned 593 bytes per descriptor. Selecting the
type adds a local registry lookup and one opt-in type dispatch per parameterized retrieval,
about 24–27 microseconds combined in this fixture. There are no additional source or
service reads. An unparameterized catalog read bypasses both operations. The Runtime
cache check makes two retrievals for 200 compiled lookups across two invocations.
These measurements exclude deployed service latency and observation execution.

### Selected CSV profiles, 21 December 2026

The Stage 2 change adds a descriptor binding and a catalog permission check for
adapters that return `Adapter.Binding`. Repeat the preceding tier-1 retrieval fixture
with a new caller per batch. The control is the Stage 0 provider from the workspace
with the Stage 1 archive. Each row represents one warm-up and three timed batches
of 1,000 successful `#profile=stations` selections. The catalog is mocked.

| Adapter and provider | First batch | Warm median | Warm range | Full descriptor bytes |
|---|---:|---:|---:|---:|
| Type-only probe before | 134.208 ms | 83.681 ms | 78.053–85.319 ms | 593 |
| Type-only probe after | 143.713 ms | 82.503 ms | 81.380–89.884 ms | 593 |
| CSV network with profiles | 569.427 ms | 483.774 ms | 480.767–503.261 ms | 5,649 |

All batches made 1,000 descriptor reads and returned 1,000 OBJECT results. The
new CSV workload uses the two-row `examples/network.csv` and `network.profiles.json`
from `klab.component.table`. Import precedes timing. The full binding includes
eight attributes, a different interface and finite time and space. It also makes
1,000 local rights reads per batch to check the actual caller, with no row reads.
The approximately 0.48 ms per selection includes mock dispatch and is a first
reference for this workload. It is not a measurement of database or network time.

`ContextualizerComponentResolutionTest` checks that an exact authorized summary
avoids the previous follow-up descriptor retrieval during admission. Two hundred
compiled lookups still retrieve twice, once per invocation. A cached OBJECT call
with a NUMBER target is rejected without another retrieval. `ConnectionTransportTest`
checks two instances with one shared meaning. The remote builder now asks the
Reasoner once per distinct child meaning per response, down from once per child.

### Table time coverage and workbooks, 21 December 2026

The Stage 3 table component uses dynamic temporal coverage to keep holes in a
selected series out of a saved plan. This adds a retrieval and contextualization
for a previously static timed invocation on a resolution cache miss.
`ResourceTimePlannerTest` checks two plans of the same invocation in one
attempt. The fixture makes one retrieval and one contextualization. Four
timestamps (1,500, 1,900, 3,000 and 6,000 ms) occupy two one-second steps of
the requested [1,000, 6,000) grid. Only adapters opting into sample aggregation
receive this alignment. Ordinary dynamic point evidence remains unchanged.

The component's `CsvAdapterTest` uses ten bindings on 1,000 rows and writes
10,240 doubles per batch. With two warm-ups and seven timed pairs, fresh
adapters loaded the source ten times both before and after the change
(52.875 and 62.153 ms medians). A reused adapter had zero additional loads
in both runs (7.867 and 6.153 ms). The fresh path now validates layout and
dictionary references and builds row supports. `DimensionalTest` opens a
1,000-row XLSX once after restart. Ten warm coverage checks took 10.540 ms
and ten grid encodes took 6.465 ms at the median. These are local timings.
Real provider latency and service deployment were outside the fixture.

### Linked geometry reads, 21 December 2026

`FeatureProjectionTransportTest` checks a loopback feature request and verifies that the
client sends the original region only on linked, subdivided numeric requests. The existing
Avro destination remains the shard. `FeatureReadsTest` compares four simultaneous reads
in one transaction (one producer call) with changes of caller, context, transaction or
revision (one new call each). The owner checks access for each invocation.

The sibling table component's `JoinScaleTest` compares two direct polygons with the
same shapes from a one-page loopback WFS, one year, one warm-up and three fresh
transactions. Native and linked layouts each decoded two rows once and wrote 100 or
1,000,000 values per observation. Linked execution added one discovery, one feature
page (599 response bytes combined) and one index build per trial, for both one and
four shards. There were no feature reads for the native controls.

On the initial passing run the million-cell warm medians in milliseconds were
348.45 and 312.04 before the change, 378.89 and 342.04 with native polygons after
the change, and 373.05 and 359.75 with WFS (one and four shards respectively).
A subsequent full run during a Services rebuild took 374.86 ms on the four-shard
native control. Repeating the original isolated workload after the build gave
320.99 and 310.82 ms native, and 371.37 and 342.78 ms with WFS. The extra native
time did not reproduce. Request counts and bytes were unchanged across repeats.
See `klab.component.table/docs/STAGE4.md` for the full ranges and artifact hashes.
These are local adapter, catalog and transport checks. The fixed 13-member run still
requires deployed reference and candidate distributions and the authenticated stack.

### Table release and compatibility, 21 December 2026

The changed paths are component installation and export, resource lookup
binding, plan restoration and scalar rule selection. Ordinary mapping actions
retain the v1 transport. In `MappingActionsTest.resourceScale`, one code and
one lookup plan still used two reads, two proof checks, four concept resolutions
and two pairwise tests. The plans occupied 7,081 bytes together before and
after. At a million pairs the warm median was 176.572 ms before and 124.260 ms
in the final run. Two focused repeats measured 132.517 and 133.147 ms.
At 100 pairs the median was 1.872 ms before and 1.861 ms in the final run.
The two focused repeats were slower at 2.237 and 2.573 ms. The retained
Stage 6 median was 2.256 ms. Counts and bytes were unchanged.

For the new lookup, 101 binds, a portable plan round trip and 1,001 scalar
lookups required one projection, one revision check, one resolution of the
repeated term and zero hierarchy checks. A separate generated scanner loop
used keyed concepts and numeric ages and checked boundary and no-data results.
The component suite also checked a rejected archive before replacement, an
authorized export, failed catalog update, publication, restart and revision
stability. Installation adds a manifest check per incoming archive. Export
checks the caller against the existing descriptor before opening the stream.
Neither change runs in the model port loop.

See `klab.component.table/docs/STAGE7.md` for cold costs, ranges, fixture
hashes, exact commands and isolation limits. The fixed selection and canonical
VXII suite remain outstanding. Local Resources and Runtime were unavailable.

### Live table sources, 21 December 2026

The opt-in adapter discovery change runs during registration. The settings
supplier is read by the owning adapter at operation time. The existing CSV
control used 1,000 rows, ten bindings and 10,240 outputs per batch. With two
warm-ups and seven timed pairs the fresh/reused medians were 36.835/4.705 ms
before and 36.481/4.965 ms after. Counts stayed at ten fresh parses and zero
additional parses on reuse. Binding 100 live profiles required no source read.

`LiveConnectorTest.snapshotReadsAreIndependentOfShardsAndCells` in the table
component compared CSV with two pages of loopback SPARQL results. Each new
transaction incurred one materialization, two HTTP requests and 657 body bytes
to verify current content. Neither increasing 100 outputs to a million nor
splitting the output into four sequential buffers multiplied those counts.
For a million outputs the isolated one/four-buffer warm medians over three
trials after the first were 23.775/25.307 ms for CSV and 33.538/37.742 ms for
SPARQL. See `klab.component.table/docs/STAGE6.md` for ranges, the repeat,
commands and fixture digests.

`CsvCatalogIT` exercised the packaged providers, SPARQL submission and local
catalog reopen, including withdrawal of the host grant. These checks cover
the adapter and Resources paths. They exclude remote provider latency and
the deployed thirteen-member staging suite.

### Compiled table mappings, 21 December 2026

Run `CompiledValueMappingTest` and `MappingActionsTest` in `klab.core.services`
with `-Dmapping.scale=true`. Each trial compiles a classification and a three-row
lookup, then evaluates both for each cell. The control has two codes. The resource
case adds a third code for one of the same two concepts and includes scoped binding
and plan checks against local test doubles. Each run has one cold trial and three
warm trials. The table shows warm medians in milliseconds.

| Paired evaluations | Named and inline before | Named and inline after | URN actions |
|---:|---:|---:|---:|
| 100 | 1.774 | 1.325 | 2.480 |
| 1,000,000 | 149.791 | 116.845 | 127.394 |

At both sizes the control made zero mapping reads and resolved two concepts before
and after. The resource pair made two projection reads, two revision checks with zero
rows, two pairwise type checks and four concept resolutions (two each at admission
and compilation). The two serialized calls totaled 7,081 bytes at both sizes.
There were no owner or Reasoner calls in either scalar loop. With 101 requests
for the same binding in one session the owner supplied one projection.
`ModelAdmissionReceiptTest` also checks that changing a referenced table invalidates
the corresponding receipt while an ordinary model needs zero mapping reads.

Timings depend on competing builds. The larger reactor run during language generation
gave million-cell medians of 147.150 ms for the control and 213.817 ms for the URNs.
The isolated repeat above used the final shadowed-rule check. These figures cover
local compilation and computation and exclude network latency. The deployed 13-member
comparison still requires the authenticated stack and reference and candidate builds.

### VXII stream cleanup and graph reads, 19 December 2026

The CLI can report a failed test even when every assertion passes. Run the test with
`--output <file>` or use `tools/validation/VxiiSuiteProfile.java` with `stream_relationships`.
Compare the test's `stacktrace` with its child assertion outcomes. On the December 19 deployment,
a replay generated 72 junctions and 14 connections. All three assertions passed. The one-off
context failed during `ConsequenceEngine.close` after the two five-second waits. A simultaneous
worker sample showed `DefaultConfigurationBackend.nativeObservationCandidates` waiting on
Neo4j. The original CLI run had 104 junctions and 21 connections. Rechecking its retained
graph also passed the relationship inspector.

The following windows run from first test context registration through test session release.
The admission figures sum the queue times that crossed the Runtime logging threshold.

| Sequential run | Contexts | Resolver jobs | Elapsed | Logged admission waits |
| --- | ---: | ---: | ---: | ---: |
| December 17 | 30 | 387 | 390.8 s | 32.2 s |
| December 19, before fix | 30 | 439 | 1,476.5 s | 932.2 s |

Generated populations vary. Both storm tests disabled consequences and each ran 14 Resolver
jobs on both dates. A sample during modeled storm dispatch found observer provenance recovery
waiting for a `TRIGGERED` activity query. The original query checked reachability separately
for potential results across the database. Anchored node queries now traverse from the owning
context first and retain the visibility checks on all nodes along the requested path.

For an isolated comparison, run the Cypher from `Neo4jQueryCompiler` at `dcd15eb0d` and the
patched compiler against the same embedded Neo4j store. Recreate both contexts per round.
Give the first a region, a cohort of 125 observations with geometry, an activity resolving
the region and members, and a child activity linked by `TRIGGERED`. Give the second 125
observations and 1,000 activities. Check the same 125 distinct IDs and the same single
parent activity in both versions. These are query timings in milliseconds, excluding one
warm-up and reporting the median and range of three rounds.

| Workload | Queries before / after | Before | After |
| --- | ---: | ---: | ---: |
| Discover 125 candidate kinds | 125 / 1 | 54.41 (45.83–66.96) | 1.97 (1.03–2.14) |
| Ten parent activity lookups | 10 / 10 | 4,880.47 (4,880.02–5,064.13) | 226.52 (224.86–253.64) |

`ConfigurationInputDiscoveryTest` checks the single batch and cancellation before capture.
`Neo4jQueryExecutionTest` checks current, foreign, inherited and duplicate identities.
`ClassificationPersistenceTest` checks cancellation between locks. Keep the full suite
comparison separate from these local query measurements.

### Observer geometry and clock continuation

`ProjectTwinDeploymentTest` compares a local project with a single initial observer and two
observations against the bounded fixture at `f8f036c06`. Adding the occupied year, daily step
and real-time flag increased the fixture source from 3,094 to 3,159 bytes. Both runs requested
one full source and one 109-byte revision check. Both made three submissions and repeated
zero steps on reopen. The separate hierarchical fixture kept two launches, two master and
two dependency revision reads, and zero repeated initializers.

Replacing `year` with `start` and omitting `end` in the real-time fixture brought the source
to 3,160 bytes. Runtime refreshes the preview cutoff once per independent launch. The observer
and both observations used the same millisecond, which survived reopen. Submission and
revision request counts stayed unchanged. Nine warm configuration reads had a 2.76 ms
median, compared with 3.63 ms in the preceding fixed-year run.

Keeping the original grid after a partial launch interval adds `,tendatlaunch=true` to the
saved time dimension. The same fixture still made three submissions, replayed zero steps,
and transferred 3,160 source bytes and 109 revision bytes. The nine-read warm median was
2.29 ms. The noon-launch test committed exactly three intervals through the second midnight
despite three clock restarts. Fixed steps use arithmetic. Calendar schedules reuse the first
live boundary across queue scans with the same accepted bounds and cadence.

For a matched timing check, alternate the original and updated classes against one saved
bounded twin, reopening in fresh Java 21 processes with the same deployment fixture. After
one warm-up per build, the median of three nine-read warm medians was 2.53 ms
(2.24–2.97 ms) before and 2.43 ms (2.35–5.33 ms) after. A trailing reference read series
measured 2.44 ms. These timings cover local configuration retrieval before attaching the
clock. They exclude model execution and network latency.

`TemporalProcessIntegrationTest` records 12 monthly transitions over the initial year. With
clock continuation enabled, two further completed months cost two additional transactions
and change all three stored values twice. `OccurrenceRegistrationTest` checks that retry and
restart preserve one initialization and 14 distinct commits. Runtime uses the next due time
from the existing dispatch scan. Only opted-in deployments schedule clock wakeups.

### Resource mosaics, 17 December 2026

The previous Runtime rejected multi-URN calls. Checking compatibility now requires one
resolution and one retrieval per catalog member during candidate preparation. Compilation
reads each member once to bind its geometry and revision. Scheduled transactions reopen
only the selected date, and raster extraction skips tiles outside the shard.
`ResourceMosaicTest` checks the retrieval counts across compilation and restored execution.

A local probe used twelve 2×2 maps with irregular sample starts and 120 fresh plan
restorations per trial. Rebuilding the whole plan required 1,440 member reads. Restoring
from the 1,095-byte date index required 120. After one warm-up, the three-trial median
for the full list was 30.3 ms (25.8–71.6 ms) and for indexed selection was 10.3 ms
(9.9–17.7 ms). Both paths selected the expected map every time. The probe used in-memory
resources and excluded network, raster decoding and transaction costs.

### TAXA release selection and rejection diagnostics

The December 14 authority fixture exercised a numeric pin, a startup with `datasetKey: "latest"`,
an unchanged refresh, and an explicit reload after the alias advanced. Numeric pins made zero
release-discovery requests before and after the change. The latest selector made one discovery
request on startup and one on explicit reload, with zero on the unchanged refresh. The unchanged
refresh reused its provider capture, and the changed release triggered one new provider bootstrap.
Two attempts with the same rejected binding ran the provider once and returned the same source span
both times. The IDE startup diagnostic test made zero document-validation requests and zero extra
status polls.

The public ChecklistBank `3LXR/simple` endpoint returned release `317037` in 283 bytes. The median of
three warm metadata requests was 198.7 ms, with a range of 197.4–202.2 ms after one warm-up. This is
the additional network cost of resolving `latest` before candidate validation. Numeric pins have
no alias request. These are endpoint timings, independent of full-worldview compilation.

### Per-object predicates on instantiation

The December 12 check compared local distribution `202612121355` at `19617421c` with
`202612121446` built from that revision and this change. A component supplies an unordered
collection of predicate URNs per emitted member. The unannotated path performs zero
qualification calls. Each annotated member uses one retained Reasoner call for predicate
resolution, satisfiability, construction and membership checks. A base model that refines the
member's meaning requires one more qualification against that refined base. The work runs
outside model discovery and port mapping.

The deployed fixtures compared committed native members and counted the executed models.
Each emitted three rows carrying zero, one and two predicates. A Region with one predicate
used the base Region model and one characterization. A Region with both predicates used
the direct model and ran zero characterizations. An earlier run of the same three rows
without a base model exercised base acknowledgement. Both annotated HumanIndividuals
ran one characterization. The two-predicate Agent retained its role after the role
characterization returned `NO_MODEL`. All 14 assertions passed. The local Subject and
Avro Agent tests each made two qualification
calls for three rows and checked the exact resolution sequence, including an optional
predicate with no model. The HTTP adapter test transferred all three rows with one Resources
submission and one Avro download.

A separate Avro check encoded and decoded 13 members, materializing the children on each
iteration. The empty-predicate payload was byte-identical at 694 bytes on both builds. Adding a trait to
four members and two predicates to four others produced 1,306 bytes in one response. After
four warm-up batches, the nine-batch medians over 200 iterations per batch were 44.4 µs for
the reference, 37.3 µs for the unannotated candidate and 97.5 µs for the annotated candidate.
The annotated measurement includes reflective invocation of the new overload from the
cross-version probe.

The fixed selection passed all four assertions in all eight fresh contexts. Each trial
produced 13 members, 55 characterization jobs, 69 `NO_MODEL` jobs and one resolved job.
The stored cell geometries reproduced the member identities in the Resolver log for every
trial and matched the retained grid digest
`9ec3891ab3177a17e28180e7a9970774a97e00b489a9a81e62bd27076ba39438`.
Semantic profiling was disabled for both distributions, so this run measures job counts
and geometry. The historical 440 model-mapping calls are a separate profiled measurement.

| Fixed 13-member selection | Warm-up | Median of three warm trials | Warm range |
| --- | ---: | ---: | ---: |
| Reference | 44.769 s | 36.775 s | 36.667–36.868 s |
| Candidate | 53.409 s | 37.783 s | 37.416–39.706 s |

The candidate warm median was 2.7% above the immediate reference. The earlier comparators
for this fixture were 37.06 s and 82.65 s. The Runtime regression build passed 97 focused
tests across the affected modules. A separate 53-test classifier run passed 39 cases on
each build, with the same 14 failures when run against the retained reference service JARs.

With the original VXII project sources, the canonical candidate run passed all 30 actions
and 150 assertions in 551.074 s. The reference passed 24 actions and 108 of 111 executed
assertions in 426.868 s. Resolver reported 704 `NO_MODEL`, 32 resolved and nine deferred
jobs on the reference, and 790 `NO_MODEL`, 52 resolved and four deferred on the candidate.
The six actions that failed on the reference accounted for 84 of the 86 additional
`NO_MODEL` jobs. The fixed workload above provides the timing comparison at equal work.

[Source-qualified individual contract](INSTANTIATION_RESOLUTION.md#source-qualified-subjects-and-agents)

### Anonymous Reasoner startup during a Hub outage

On December 10, 2026, local Resources supplied the `imod` worldview with 27 documents and six
bindings across five authority archives. Hub authentication timed out on every start. The
original Reasoner reached authority planning seven times in the sampled log and rejected the
anonymous service scope before any provider configuration. It accepted zero generations.

The anonymous startup path resolves exact public provider archives from loopback Resources.
With no saved capture for that local service scope, the Reasoner loaded one authority bootstrap
actor. It restored two verified public Caliper snapshots for UN.M49 and UN.ICC from an earlier
local capture after matching the configuration and the implementation archive. About 0.94 s
elapsed between archive verification and selecting both snapshots. Provider preparation took
64.79 s and `imod` was accepted 127 s after the server startup log entry. The Reasoner issues a
warning when anonymous startup uses a local
authority capture or restores Caliper snapshots. Identities requiring an unreachable provider
remain unavailable.

Three subsequent restarts accepted all 27 documents with zero provider bootstrap actor loads
and zero separate Caliper snapshot imports. Provider preparation took a median of 2.78 s
(2.17–3.12 s), including current provider selection and capture verification. Time to a
successful operational status poll had a median of 78.23 s (48.56–81.76 s). The focused Maven
build overlapped the live checks, and the original build had no successful startup under the
same outage for a timing comparison.

### Semantic-cycle admission for local anonymous tests

On December 10, 2026, the deployed `klab.staging.vxii.testsuite` grew to 30 actions. The baseline
completed in 15.84 s during the Hub outage. All 30 actions stopped at semantic-cycle admission
with HTTP 403. The two assertions that executed before admission passed.

The change checks the server-authenticated local request scope for anonymous users, then verifies
the context and local Runtime against the cycle request. Invocation uses the same checks. Release
from an authenticated local user scope checks the recorded owner and binding, which allows cleanup
after the Runtime has removed the context. The decision runs once per cycle admission, once per
invocation and once per release. It adds no service requests or hierarchy traversal.

With the same deployed suite and the Hub still unreachable, the patched run finished all 30
actions in 18m 20s. Admission HTTP 403s dropped from 30 to zero. Fourteen actions and 89 of 99
assertions passed. The other actions reached observation execution and failed with assertion
errors or missing committed producers or consumers. Resolver also logged local Resources model
discovery timeouts. The Reasoner remained operational with zero active cycles after the suite.
The baseline stopped before observation execution, so its duration measures rejection only.

### Model candidate discovery under the same outage

All 16 failures in the 30-action anonymous run overlapped model discovery failures at the
loopback Resources service. Resolver logged 63 supplier deadline failures during those cases.
The account-backed default observer warning appeared during `monthly_process`, which passed.

The model candidate client now requests the compact response on its candidate POST. The
request body remains compatible with protocol 1 and older suppliers can ignore the response
preference. A supplier without the candidate endpoint still uses the authorized namespace
listing. The client preserves caller authorization and derives no observation, transaction,
or Runtime routing headers for a source catalog request.

On the same local Resources instance, both HTTP sequences returned the same eight VXII
candidates. Response bodies fell from 619,310 to 76,395 bytes and requests fell from two to one
per uncached snapshot. After one warm-up per sequence, three interleaved trials measured a
median of 610.3 ms (569.4–865.8 ms) for the capabilities GET plus candidate POST and 11.3 ms
(11.3–24.7 ms) for the negotiated POST.

After deploying the client to Resolver and the endpoint to Resources, the anonymous rerun
passed all 30 cases and 150 assertions in 26m 31s. Resolver logged zero candidate discovery
deadlines. The Hub connection still timed out after the run. The suite duration includes the
model execution and assertions that the earlier failed run never reached.

### Observation table aggregation

The numeric snapshot benchmark compares the same 32 counts over a 256 × 256 native double grid
before and after adding object dimensions. On the local Java 21 runner, both builds planned and
opened one scan, visited and classified 65,536 values, and matched every reference count. The
five-trial warm processor median moved from 7.574 ms to 5.138 ms. The warm ranges were
3.604–8.674 ms and 3.418–9.243 ms. Timings cover scan acquisition, reduction, and layout. The
four-location numeric fixture serialized to 12,038 result bytes in both builds.

Object tables add committed cohort discovery and footprint allocation when the definition uses a
polygon dimension. An eight-zone fractional area table over 4,096 cells captured the cohort once,
visited 4,096 grid locations, and recorded 4,096 positive memberships plus a union total. Every area
matched the independent spherical rectangle calculation. The five-trial warm median was
34.592 ms (21.008–40.979 ms) with an in-process cohort fixture. On the four-cell boundary workload,
one native open produced five positive memberships and four valid elevation contributions. Reading
the captured CSV added zero opens. Neo4j current-member checks are batched per cohort, outside
the scan. No object-table timing includes live graph or network latency.

### Local context reconstruction, 9 December 2026

In the first VXII run after startup, Resolver rejected 33 resolution requests because the caller's
scope had no Reasoner route. The previous day's retry reconstructed 30 contexts with zero such
errors on the same Resolver process. The fallback uses the service's existing local monitors after
Runtime verifies context access. The focused scope check performs one local peer enumeration per
request while routes are missing and zero once both routes are present. Four requests before
advertisement and one afterward require a single Runtime configuration fetch and a single context
registration. The history recovery check issues one query across four attempts after a one-off
context returns HTTP 404. The previous implementation issued a query on all four attempts.

### Resource catalog editing, 6 December 2026

The catalog uses one request per settled search and one descriptor request when a user opens a
result. The previous stub made zero catalog requests. The two-result browser fixture returned
222 bytes of uncompressed JSON search headers. Search can inspect catalog status and inherited
rights for each candidate. It reads no full descriptors and returns at most 25 authorized headers.

The local storage comparison updated one existing resource 13 times per run and looked up each
updated label. It used the real RocksDB catalog and an in-memory Lucene index. The former
`putStatus` and `putResource` sequence committed the index twice per update. The combined write
commits once. After four warmups, nine measured saves had a 3.484 ms candidate median
(2.966–6.799 ms). The two reference runs had medians of 8.126 ms (6.237–16.122 ms) and
5.459 ms (4.397–8.154 ms). These timings cover storage and indexing.

The focused tests exercised administrator saves with one adapter admission check, metadata-only
writes, stale revisions, attachment staging and cleanup, and store reopen after versioning and
deletion. The browser cases exercised keyboard selection, descriptor and attachment saves,
confirmed removal, and read-only access on mobile.

The geometry pane adds one preview request on opening the tab and one on applying time changes.
The grid fixture used a 17-byte initial request, a 191-byte JSON response, and a 104-byte apply
request. The catalog detail request no longer includes a dimension summary. The browser requests
map tiles for the visible footprint, and the renderer draws at most eight divisions per axis.
The browser fixture intercepted tile requests, so it did not measure public tile latency.
For the same 30 × 20 grid, the JDK 21 preview probe parsed the geometry and projected its
time and bounds in a warm median of 16.533 µs per preview (10.474–22.661 µs). The run used
four warmup batches and nine measured batches of 1,000 previews. This is local computation time.
The IDE resolves literal longitude/latitude bounds in the shared client library. An encoded
projected footprint makes one asynchronous request to the same preview route per refresh.

Publication writes the remote descriptor and its initial review tier in the existing catalog
commit. Previously the service reindexed the descriptor again to set the initial tier. Validator
checks for pre-publication and post-publication run on explicit publication only, with at most one
invocation of each configured callback. A review transition still updates its catalog summary
after the flow mutation. The focused checks cover local-only creation, remote admission and editor
access, certificate-based review eligibility, and an assigned reviewer advancing a resource to
tier 2. They use a fixture service identity and do not measure transport or authentication latency.

### Predicate parents and implications, 5 December 2026

The local JDK 21 comparison ran the unchanged indexing request and two
resolution-cycle validations from `SourceValidationProofReuseTest`. Every trial
performed one full validation and two proof hits. After four warmups and nine
measured trials per build, warm medians were 8.572 ms for the cached baseline
(Reasoner JAR SHA-256 prefix `624f7db1de4b76d6`), 9.013 ms for the candidate,
and 7.371 ms for the baseline rerun. Ranges were 7.019–14.328 ms, 7.634–10.785 ms
and 5.811–11.259 ms respectively. The measurement includes fixture setup and
actor startup.

The focused Runtime test supplies one new attribute implication and replays
it on the same bearer. The old rule path made zero durable predicate writes.
The new contract requires one guarded semantic write on acquisition and zero
on replay. The characterization request targets the actual bearer, and its
`NO_MODEL` result preserves the attribution. To discover attribute triggers
on a newly committed substantial, Runtime reads direct traits once and batches
the rule lookup when it finds several attributes. Existing observations use
newly committed attribution evidence for attribute triggers.

The fixed 13-member and canonical VXII service runs require a deployed candidate
and an authenticated staging stack. This comparison used focused local fixtures.

### k.IM model action validation, 2 December 2026

The local JDK 21 check parsed and adapted a water-balance quality with one
unnamed precipitation dependency and one `set to [precipitation_volume]`
clause. Each batch visited that unchanged namespace 1,000 times with a fresh
`KimNamespaceVisitor` per visit. After eight warm-up batches, the median of
eleven batches was 7.316 ms on Services `6b39d6914`, 7.989 ms with model
action validation, and 7.604 ms on the reference rerun. Each batch validated
1,000 clauses with zero diagnostics and zero remote calls. In a separate
negative control, the reference retained zero actions from an authored `do`
clause. The revised parser retained one and validation reported the missing
quality value at its source location.

The unchanged-publication and restart tests retained one static validation
and two proof hits across two resolution cycles. A restarted record store
reused the matching proof and rejected changed source or dependencies.
`ProcessContextualizationSemanticValidationTest` checks the extra reasoning
needed for a created dependency. An affected target requires zero `createdBy`
calls. A target with only a creation edge needs one such check.

### Scheduled model actions, 2 December 2026

The local JDK 21 control advanced one three-cell process through January and
February 2014 using `TemporalProcessIntegrationTest` storage and scheduler
fixtures. Starting at 100, 200 and 350, the unchanged `set` model subtracted
10 per step and finished at 80, 180 and 330 in both builds. Each run made
two scalar-builder requests, two storage acquisitions, two journal entries
and two new data shards.

Concurrent builds on the host made the first separate-JVM wall-time medians
variable (1,585 ms reference, 4,614 ms candidate, 2,284 ms reference).
The repeat used private copies of the dependencies and two resident JVMs.
The reference used the temporal implementation from `6b39d6914`. Two warm-up
trials preceded five measured trials per build, alternating which ran first.
The paired warm wall medians were 1,611 ms reference and 1,808 ms candidate.
Process CPU medians were 1,140 ms and 1,250 ms. The work counts matched in
every trial.

Over the same two intervals, `do` ran twice, requested zero scalar builders
and produced zero data shards (239 ms warm median). A rate of one target
unit per day, expressed per second, added 59 units at each of the three
positions and produced two data shards (1,941 ms warm median). The scheduler
tests also exercise unequal rates by cell, transaction rollback, restart,
and one procedure alongside a value producer spanning multiple shards.

## Establish a baseline

1. Record the build revisions of Runtime, Resolver, Reasoner and Resources, the JDK and heap settings, the Resources providers, the fixture and staging project revisions, and the Reasoner's accepted semantic session, revision and fingerprint.
2. Run the last known good build and the candidate on the same machine, with the same geometry, providers, fixtures and test order. Wait for the services and catalog to become ready. Measure the first run after restart and repeat on the same JVMs in fresh contexts. Compare medians and ranges from three warm runs when feasible. Record catalog reconciliation or worldview publication during the run.
3. Compare all 28 outcomes and the elapsed time of each action. Use `storage_views` as a simple control, `select_multiple_families` and `select_deterministic_four_families` for multi-predicate resolution, and `select_family_rollback` and `select_consumer_rollback` for retries and model dependencies. Include the terminal outcome of slow resolution attempts. A run that ends with a different plan or a `DEFERRED` result answers a different question about performance.

```powershell
$report = Get-Content ./klab.staging.vxii.testsuite.json -Raw | ConvertFrom-Json
$report.children | ForEach-Object {
    if ($_.delegate) { $_.delegate } else { $_ }
} | Where-Object type -eq test | ForEach-Object {
    [pscustomobject]@{
        Test = $_.urn
        Passed = $_.outcome
        Seconds = [Math]::Round(($_.end - $_.start) / 1000, 2)
        Started = [DateTimeOffset]::FromUnixTimeMilliseconds($_.start).ToLocalTime()
    }
} | Sort-Object Seconds -Descending | Format-Table -AutoSize
```

## Attribute elapsed time

Align service logs with the action timestamps. Where available, join records using the context, cycle, transaction, observation or activity ID. Run a representative action on its own when timestamps cannot distinguish overlapping requests.

| Phase | Evidence | Measure |
| --- | --- | --- |
| Runtime submission and admission | `Submission preparation timing` and `Resolution cycle admission timing` | Queue time, semantic lease preparation, binding and early terminal outcomes. |
| Reasoning and strategy construction | Reasoner `Semantic operation timing` for `cycle.resolving`, `cycle.buildObservable`, `cycle.computeObservationStrategies` and `cycle.resolveObservable` | Actor wait, argument binding, execution and encoding. Sample observable building, strategy selection, setup, lowering and OWL closure separately. |
| Model discovery and ranking | Resolver `Model query timing` | Resources discovery, mapping source to model, filtering, admission/ranking and candidate counts before and after filters. Inspect incomplete supplier diagnostics when there are zero results. |
| Recursive planning | Resolver `Resolution attempt timing` | Semantic calls and model queries per attempt. Check expensive dependency expansions, coverage searches and rejected candidates as well as the final plan. |
| Validation and dependency proofs | Reasoner `documentValidation`, `cycle.validateDocument` and `cycle.semanticDependencies` | Actual validator runs, proof rechecks and cache hits. Compare repeated requests for the same parsed document, executable context meaning and preparation flags. |
| Contextualization and commit | Runtime samples of `CompiledDataflow`, `CharacterizationLifecycle`, the scheduler and the graph/storage backend | Initialization, actuator execution, native discovery, graph and storage I/O, commit, rollback and follow-on work. Close the interval at client completion to include transport and polling. |

The slow-operation logs omit short calls. Resolver `semanticTime` includes the retained Reasoner transport and covers calls on the resolution thread. Reasoner `actorWait` measures time waiting for the actor monitor. Reasoner `execution` can include external calls, so inspect CPU and socket samples before attributing it to inference. The inner `documentValidation` timer records the full validator path, including dependency-proof work. A successful proof-cache hit returns before this timer is logged. The outer `cycle.validateDocument` can include a hit and can also enclose the inner timer. Count a nested pair once. Totals from concurrent requests measure work. Use the critical path to explain wall time.

Take before-and-after Reasoner status snapshots from the same accepted session. Use deltas in `semantic.caches` for concept, observable, syntax, resolving-head, strategy-literal and OWL cache activity. In `semantic.validation.sourceProofs`, compare `hits` and `misses` for static source proofs and `executableProofHits` and `executableValidations` for executable validation. When investigating builder reuse, compare the base, ordered operations and semantic revision. For strategy work, compare the request observable and context and look for repeatedly declared closed literals. Capture a representative baseline and candidate comparison for reasoning changes. Check equivalent plans and receipts as well as timing, and exercise cache invalidation after a source, worldview, strategy or authority change.

## Record JVM profiles

Run from the account that owns the service JVMs. Identify PIDs with `jcmd -l`. Create a recording directory. Start matching captures during a slow action in Reasoner and Resolver. Include Runtime when admission, graph access or contextualization dominates. Use the actual PIDs in place of the PowerShell variables below.

```powershell
jcmd $reasonerPid JFR.start name=vxii-reasoner settings=profile duration=3m filename=C:/temp/vxii-reasoner.jfr
jcmd $resolverPid JFR.start name=vxii-resolver settings=profile duration=3m filename=C:/temp/vxii-resolver.jfr
jcmd $runtimePid JFR.start name=vxii-runtime settings=profile duration=3m filename=C:/temp/vxii-runtime.jfr
jfr summary C:/temp/vxii-reasoner.jfr
jfr print --events jdk.ExecutionSample,jdk.JavaMonitorEnter,jdk.ThreadPark,jdk.SocketRead,jdk.GarbageCollection C:/temp/vxii-reasoner.jfr
```

Use execution samples to find expensive parsing, building, matching and inference. Match monitor wait stacks to the operation holding the actor where possible. Use socket reads and thread parks to identify Resources transfers and Runtime callbacks. Check allocation and garbage collection during the same windows. Use a separate unprofiled run for timing comparisons.

## November 23, 2026 regression

The supplied report ran for 85 minutes 25 seconds with 24 of 28 tests passing. The earlier run of approximately 20 minutes is a reference from the same machine. A matched earlier report and corresponding service logs are needed to assign the increase to particular phases.

| Test | Evidence |
| --- | --- |
| `selected_model_input` | The Reasoner rejected cycle admission with HTTP 403 when the scope carried a focus without an owned observation ID. Admission requires the authenticated context and owning Runtime. |
| `select_known_different` | Member characterization failed after Resolver returned `DEFERRED` for `earth:Terrestrial of earth:Region`. Model discovery took 10.233 seconds, near the default 10-second candidate supplier deadline. |
| `select_partial_support` | The first member snapshot received a result without a committed collective producer. Resources logged a response serialization error in the same interval. The corresponding request still needs to be identified. |
| `select_family_rollback` | The expected failure and unchanged-state checks passed. The retry returned without a committed selected result. Resolver logged deferred Region child resolutions during the retry. |

Among the slow entries completed from 08:17 through 09:41 local time, Reasoner logged roughly 536 seconds executing `cycle.resolving`, 128 seconds executing `cycle.buildObservable` and 90 seconds executing `cycle.computeObservationStrategies`. The same entries show 165 seconds of actor wait and roughly one second of execution for `cycle.resolveObservable`. The `documentValidation` entries record about 384 seconds of execution. Use these thresholded, overlapping measurements to choose capture windows for the baseline comparison.

## Collective selection

Use the first completed selection assertion to bound initial execution and the first-to-repeated assertion interval to measure replay. Inside initial execution, record the root plan, native discovery, attribution staging, the first and last characterization resolutions, and final evidence collection. Count characterization requests by resolution outcome. A complete `NO_MODEL` result still costs a child resolution, and `CharacterizationLifecycle` waits for each one before moving to the next.

### November 29 generators inventory regression

The canonical report passed 14 of 28 actions. Runtime returned empty selections because the
installed generators archive contained the new event class and updated shape helper.
The random-object adapter's bytecode was unchanged, but the whole archive differed from the
reviewed inventory. The incomplete producer evidence propagated to the classification and
selection receipts. The audit now recognizes the two reviewed event builds and still checks
every archive entry and the loaded adapter and helper bytes. The existing opt-in submission
diagnostic flag controls footprint tracing, so normal execution skips the trace's duplicate
archive reads and metadata serialization.

The 13-member control passed all four assertions in every run of both Runtime builds.
Each produced grid digest
`9ec3891ab3177a17e28180e7a9970774a97e00b489a9a81e62bd27076ba39438`, 55
characterization children, 69 `NO_MODEL` jobs, one resolved job, and 440 mapping calls.
With Resources, Reasoner, and Resolver held fixed, the previous Runtime's warm median
was 36.29 seconds (35.21–36.80) and the candidate's was 37.06 seconds (36.76–38.47).
The first runs after Runtime restart took 44.30 and 45.36 seconds, respectively. The
retained known-good implementation period below had an 82.65-second warm median.
The canonical suite with the original staging sources passed all 28 actions and 143 assertions
after the candidate Runtime was restored.

### Live rerun on November 23, 2026

The rebuilt stack shared catalog replies across member resolutions within an authenticated cycle, transferred each namespace source once per supplier reply, and limited generalized head checks to outputs offered by the catalog. The three actions ran sequentially in fresh contexts after the restarted stack had accepted the worldview. The comparison uses the supplied complete-suite report. Cache warmth and generated members differ between runs.

| Action | Supplied suite | Rebuilt stack |
| --- | --- | --- |
| `select_two_role_families` | Failed at 40.781 s, 0 of 1 assertions passed | Passed in 634.017 s, 3 of 3 assertions passed |
| `select_multiple_families` | Passed in 708.494 s, 3 of 3 assertions passed | Passed in 925.516 s, 3 of 3 assertions passed |
| `select_known_different` | Failed at 31.099 s, 0 of 1 assertions passed | Passed in 86.965 s, 5 of 5 assertions passed |

Resolver reported five deferred native Region resolutions for `select_two_role_families` and two for `select_known_different` in the supplied run. The live reruns had none. The latter passed its initial viability assertion in 25.393 seconds and went on to check the empty selection and unchanged native state. The two earlier runs ended at their first failed assertion.

The `select_multiple_families` wall time increased by 217 seconds. The root plan took 99 seconds inside Resolver, up from 24 seconds. Runtime and Resolver spent more time reaching that plan and starting member characterization. The 55 original characterization requests and 63 rebuilt requests all returned `NO_MODEL`. Their first-to-last completion interval fell from 514 to 489 seconds. Their logged time inside Resolver fell from 365 to 213 seconds. The interval from the last member resolution to the first assertion grew from 73 to 113 seconds. The interval from the first assertion to the end, including replay, fell from 58 to 53 seconds.

Reasoner logged 36 slow `cycle.resolving` calls in the supplied `select_multiple_families` run, with 222 seconds of execution. The rebuilt run logged zero slow full expansions and one slow `cycle.matchingResolutionHeads` call, with 2.7 seconds of execution. In the same windows, slow observable build execution rose from 46 to 127 seconds and slow document validation execution rose from 4 to 89 seconds. These are thresholded service totals. Logs in this run give neither a per-catalog cache hit count nor the source identities of all slow validations. Use fixed fixtures, repeated warm runs and cache hit, miss and source fingerprints to assign end-to-end changes to individual optimizations.

Use these boundaries to assess reuse across services.

- **Runtime evidence.** An inspection rebuilds the native view, reads member classifications and inherits evidence from source activities. A replay thread sample in `select_two_role_families` was waiting on Reasoner capabilities during evidence inheritance. The collector now memoizes successful checks of identical authority-free proofs for the same scope. Proofs with external authority dependencies are rechecked on every inheritance. The final checks still compare semantic identity, graph revision and transaction state. If distinct proofs dominate, batch the dependency requests and verify each returned witness against its request.
- **Runtime graph reads.** Runtime reads the cohort's committed `CLASSIFIED` and `CHARACTERIZED` activities in one Neo4j query. The query uses the same context visibility and current-member rules as the individual reads and retrieves shared activities once. Runtime also reads owned staged activities from the transaction ancestry.
- **Runtime attribution staging.** A `select_multiple_families` sample between characterization groups was blocked in retained Reasoner `satisfiable` while preparing a member attribution. Measure repeated semantic inputs across members. Deduplicate pure checks on the same concept and pinned semantic generation inside the batch, with per-member support, events and publication checks still applied.
- **Resolver and Resources.** Measure payload bytes and supplier calls separately from decoding, projection and filtering. Resolver shares detached authority-free source projections within the authenticated cycle using the exact supplier descriptor and source bytes. Visibility, candidate matching, spatial checks and executable admission still run for each request. Resources can reuse serialized namespace bytes while reevaluating project access for each catalog request.

### Warm comparison after the Runtime changes

On November 23, 2026, the three actions ran on the baseline and patched Runtime with the same Ruaha support, one fixed-geometry Region, and fixed classifier outputs. The benchmark used the original assertions and a private fixture namespace. Each version ran one complete warm-up round followed by two measured rounds in fresh contexts. Only Runtime restarted between versions. Reasoner, Resolver, Resources and the graph database stayed up. Local build and test work overlapped some runs.

| Action | Baseline warm runs (s) | Patched warm runs (s) | Median wall time |
| --- | --- | --- | --- |
| `select_two_role_families` | 57.742, 35.903 | 39.315, 38.419 | 46.82 s to 38.87 s (17% lower) |
| `select_multiple_families` | 76.861, 98.718 | 54.731, 49.297 | 87.79 s to 52.01 s (41% lower) |
| `select_known_different` | 29.264, 39.978 | 21.357, 19.788 | 34.62 s to 20.57 s (41% lower) |

Every run passed. The member characterization outcomes matched across runs. The first-to-repeated assertion interval for `select_multiple_families` fell from a median of 16.31 to 10.77 seconds. The paired changes and the single-member fixture limit what these samples say about each optimization and the full randomized suite.

### Full-suite rerun on the updated stack

The original sequential suite ran on the existing live services from 14:36 to 15:08 local time on November 23, 2026. This run used the suite's normal fixtures. It passed all 28 actions in 31m 39s. The supplied full-suite report passed 26 of 28 in 55m 29s. Total elapsed time fell by 23m 50s (43%). The two previous failures passed. `select_two_role_families` completed in 73.799 seconds and `select_known_different` in 66.527 seconds.

| `select_multiple_families` measurement | Supplied full suite | Updated full suite |
| --- | --- | --- |
| Action elapsed time | 708.494 s | 220.341 s |
| Root planning inside Resolver | 23.660 s | 8.855 s |
| Non-overlapping elapsed time covered by logged Resolver attempts | 396.808 s across 69 attempts | 54.727 s across 39 attempts |
| First-to-last member characterization completion | 514.348 s | 140.590 s |
| Slow Reasoner document validation execution | 3.708 s across 2 entries | 0 entries |
| Last characterization completion to first assertion | 72.816 s | 34.025 s |
| First-to-repeated selection assertion | 56.940 s | 16.855 s |

Both actions completed 55 member characterization requests with `NO_MODEL`. The updated run also had zero slow `cycle.validateDocument`, `cycle.resolving` and `cycle.matchingResolutionHeads` entries. The supplied run logged 222 seconds executing slow `cycle.resolving` calls. Observable building went from 46 to 4 seconds of logged execution, and strategy computation from 37 to 5 seconds. These service timings use a one-second elapsed threshold, and Resolver, Reasoner and characterization intervals overlap. Replay is measured from assertion boundaries and includes the native snapshot, repeat submission and repeated check. A thread snapshot during the repeated check showed Runtime waiting for Reasoner capabilities while revalidating the selection binding.

### Profiling member characterization

Set the JVM property `-Dklab.profile.characterization=true` on Resolver and Runtime to capture every characterization request, including calls below the usual one-second threshold. Join Resolver's model phase, attempt and job completion entries by worker within the test window. The model phase separates discovery, source mapping, filtering and admission, and identifies the retained Reasoner calls within mapping and filtering. Runtime logs preparation, resolver wait, plan application and commit for each completed child. Resolver wait includes the Resolver attempt, transport, and work outside the compiler. Add the per-child timings only within the same service to avoid double counting.

The instrumented baseline for `select_multiple_families` completed 47 characterization requests. Source-to-model mapping took 13.668 seconds, including 11.349 seconds on 1,269 Reasoner calls. Filtering took 5.567 seconds, including 5.544 seconds on 470 Reasoner calls. Resolver made 1,786 retained Reasoner calls in total, taking 36.263 seconds of 49.196 seconds inside the compiler. The earlier 55-request full-suite run predates the opt-in timers.

Resolver now shares the unadmitted projection across sibling attempts after a complete authority-free proof over the source and resolved semantic reads. The cache is bounded, and each consumer receives a detached model. Incomplete, unavailable and authority-backed proofs leave projection local to the attempt.

| Warm characterization average per request | Timing-only baseline | With projection reuse |
| --- | --- | --- |
| Source-to-model mapping | 291 ms | 5 ms |
| Retained Reasoner calls in mapping | 27 | 0 |
| Total retained Reasoner calls | 38 | 11 |
| Total retained Reasoner time | 772 ms | 592 ms |
| Resolver compiler time | 1,047 ms | 866 ms |

Both timed actions passed, with 47 and 123 characterization requests respectively. The original Region generator varies its subdivision counts and classifier results. First-to-last member completion was 135.090 and 349.994 seconds, and total action time was 212.254 and 518.375 seconds. Use the per-request phase comparison for this optimization. A fixed multi-member workload is needed to isolate the effect on action wall time.

### Batched candidate filtering on a fixed cohort

Resolver groups the eligible output concepts by model and sends them with the requested concept in one retained Reasoner call. The retained actor computes requested and output cores and checks exact and generalized matches. Resolver still applies lexical visibility, spatial constraints and executable admission. Reasoner advertises the batch in its extensible status metadata so older capabilities readers keep their existing wire contract. Missing batch support selects the individual-call path.

The benchmark adapted `select_multiple_families` to use 13 deterministic, non-overlapping Regions within the same Ruaha support and fixed classifier outputs. The testcase kept its original assertions and checked the fixture's discovery count. Both versions ran one excluded warm-up and two timed trials in fresh contexts. Every trial passed all four assertions and recorded exactly 55 `NO_MODEL` characterizations.

| Measurement | Individual filtering calls | Batched filtering |
| --- | --- | --- |
| Timed action wall times | 209.507 s, 162.920 s | 178.577 s, 125.446 s |
| Median action wall time | 186.214 s | 152.012 s |
| Filtering calls per timed trial | 550 | 55 |
| Median time in candidate filtering per timed trial | 8.271 s | 1.100 s |
| Median time inside Resolver across all 55 characterizations | 34.224 s | 21.153 s |
| Median first-to-last member completion interval | 87.282 s | 64.503 s |

The median wall time fell by 34.2 seconds (18%). The two versions' wall-time ranges overlap, and Reasoner and Resolver restarted for deployment. Use the per-phase measurements and the 90% reduction in filtering calls to distinguish the reproducible transport reduction from variation in overall run time.

### November 25, 2026 full-suite comparison

The November 25 suite passed all 28 tests in 54m 06.128s. The November 23 full-suite baseline
passed all 28 in 31m 39.302s. The increase was 22m 26.826s (70.9%), with every action slower.
The baseline predates the fixed-cohort batching trial above. The November 25 services restarted
shortly before the run, and the worldview and generated member work differ across the two runs.

| Action | November 23 (s) | November 25 (s) | Increase (s) |
| --- | ---: | ---: | ---: |
| `select_multiple_families` | 220.341 | 442.662 | 222.321 |
| `select_consumer_rollback` | 81.135 | 239.064 | 157.929 |
| `select_partial_support` | 76.699 | 204.572 | 127.873 |
| `select_two_role_families` | 73.799 | 157.873 | 84.074 |
| `select_native_operation_rollback` | 101.980 | 183.394 | 81.414 |
| `select_family_rollback` | 173.756 | 250.126 | 76.370 |

| `select_multiple_families` wall-clock interval | November 23 (s) | November 25 (s) |
| --- | ---: | ---: |
| Test start to root plan completion | 13.480 | 56.601 |
| Root plan to first characterization completion | 14.938 | 20.929 |
| First to last characterization completion | 140.590 (55 requests) | 310.098 (59 requests) |
| Last characterization completion to first assertion | 34.025 | 35.600 |
| First selection assertion to repeated selection assertion | 16.855 | 19.179 |

In the same action, logged slow model queries spent 13.256s and 3.212s in candidate filtering
and 28.075s and 40.925s mapping source to models. Fourteen baseline queries reported 37 retained
calls, and 32 current queries reported 28. That fits 27 mapping calls plus 10 individual filters
in the baseline or one batched filter in the current run. Reasoner recorded the batch endpoint in
other actions. The fixed-cohort trial showed zero mapping calls per characterization with a warm
projection. Projection reuse still exists in Resolver, but the live aggregate logs lack the
hit, miss and rejection reasons needed to identify which eligibility condition prevented reuse.

| Reasoner execution in slow records | Full suite November 23 (s) | Full suite November 25 (s) | Four-family action November 23 (s) | Four-family action November 25 (s) |
| --- | ---: | ---: | ---: | ---: |
| Full document-validation path including dependency proofs | 77.713 | 220.192 | No slow record | 6.277 |
| Observable building | 5.877 | 128.945 | 4.128 | 64.667 |
| Observation strategy computation | 15.959 | 66.092 | 4.590 | 46.436 |
| Semantic dependencies | 37.447 | 86.762 | 6.995 | 23.904 |
| Consequence rule lookup | 6.612 | 36.559 | No slow record | 3.996 |

These are thresholded execution totals. They can overlap Resolver work and omit short calls.
The November 23 run had 33 slow full validations, all paired with retained-cycle calls.
The November 25 run had 68, with 43 paired with retained-cycle calls (133.503s) and 25 other
calls (86.689s). Another 13 slow validations ran in the two minutes before the suite (49.926s).
The November 25 log has no per-document identity or validation mode for these records, so it
cannot show how many repeated the same source in the same validation context.
Consequence rule lookups measure one part of the engine. The logs lack the engine's elapsed
time and causal linkage for dependent submissions, so the larger sum does not establish how
much of the suite increase consequences caused.

Use the same warmed services and accepted worldview for alternating fixed-cohort runs, with
fresh contexts and identical discovery and classifier outputs. Compare ordinary submits with
`ctx.submit(observable !consequences)` on the root submissions under test. Keep consequences
enabled in Runtime settings for this comparison. Capture per-characterization timings, source
validation proof counters, and Runtime consequence worker samples. Track projection lookup
disposition by source hash and semantic binding to find out whether a missing shared session,
descriptor change, incomplete proof or authority dependency explains remapping. Check whether
repeated builder and strategy inputs can be reused within the pinned semantic generation before
adding caching. Separate Runtime's child preparation and transport waits from time inside
Resolver, since the characterization loop waits for each child in succession.

### Ontology saves and startup

The accepted Reasoner has a proof cache for `.kim` namespaces. Executable proofs also depend
on the execution-context semantics, preparation options, and the actor's derived-refinement
generation. Those inputs can change during a suite with identical files. On the November 25
service, the cumulative counters showed 53 executable proof hits and 65 executable validations.
Take counter deltas around a fixed-fixture run to quantify reuse independently of startup and
other clients.

A changed ontology save can submit a whole worldview candidate. The candidate compiles and
validates the captured ontologies and strategies, then checks the final OWL consistency and
classification. The accepted actor now retains its validation results for `.kwv` documents.
It reuses those results for matching source and parsed syntax at the same actor refinement
generation, and rebuilds the dependency witness for the requesting scope.
The November 25 Resources workspace records an `ecology.kwv` save at 10:43:06 that added an
entry-only LAND ecosystem binding. The Reasoner logged document validations of 37.803s and
47.606s in that period. Their records omit document identity, so they cannot be attributed to
that file. The save also came after the repeated startup failures described below.

Use `-Dklab.reasoner.traceCandidate=true` to time provider preparation, actor loading, document
validation and final classification. Compare the candidate generation and source hashes across
a no-op save and a changed save. `-Dklab.traceDocumentValidation=true` logs editor validation
requests on the Reasoner document endpoint with source identity.

Set `-Dklab.profile.documentValidation=true` on Reasoner to record every validation request
that reaches an accepted actor, including the retained Resolver path and proof hits. Match
`DOCUMENT_VALIDATION_PROFILE` records to the suite window. Group by document, source hash,
execution-context hash, semantic session and revision, and refinement generation. Compare the
exact proof key and requesting principal hash inside each group. Generated one-model
namespaces can omit the original source text. For those requests the proof key identifies
the parsed projection and its validation options. A request without either hash has no
exact-repeat classification. Report how many repetitions hit a proof and how many ran
the full validator again. For the strongest redundancy signal, count repeated full
validations that produce a complete, authority-free witness after an earlier equivalent
result with the same stable refinement generation.

### November 25 profiled suite

The suite passed all 28 tests in 51m 26.390s. The Reasoner recorded 190 namespace validation
requests reaching the accepted actor. All records used the same accepted revision and
started and finished at refinement generation 2.

| Retained-cycle requests | Saved source text | Generated model projection | Total |
| --- | ---: | ---: | ---: |
| Requests | 41 | 118 | 159 |
| Distinct exact groups | 11 | 65 | 76 |
| Repeated requests served by the proof cache | 30 | 53 | 83 |
| Repeated full validations | 0 | 0 | 0 |

Retained-cycle requests ran the full validator 69 times and reused a proof 90 times. Their
summed request times were 119.401s and 9.973s respectively. The Reasoner counters for the whole
suite window increased by 38 static proof hits and 53 executable proof hits, matching the
91 hits in the trace. Of the 31 requests outside retained cycles, 24 source-only calls used
generated namespaces without source text or an exact proof key. Those calls account for
42.542s of request time and remain unclassified for redundancy.

In a separate smoke test on the rebuilt Reasoner, both saved `land.kwv` requests reused the
accepted result. The actor work excluding monitor wait took 0.116s and 0.270s. Both
`ecology.kwv` requests took the full-validation path. A private reproduction of that miss
stopped at an external PubChem lookup timeout before the candidate was built.

Earlier November 25 startup logs show a different problem. From 10:10:39 to 10:29:21, one
Reasoner process logged 17 failures preparing the same authority bootstrap input. The failing
frame is `LandAuthority.configure` at the semantic-access binding check. The HTTP server
started at 10:07:21, and those retries delayed worldview readiness. The process used for the
staging suite recorded a single provider bootstrap sequence and zero such failures. Measure
HTTP startup and accepted-worldview readiness independently.

### Observable building and strategy computation

The retained Reasoner timing logger records calls with at least one second of elapsed time.
Its counts measure slow calls. Compare the full call counts and latency distributions whenever
both are available.

| Full-suite run | Resolver jobs | Member characterizations | Slow observable builds | Slow strategy computations |
| --- | ---: | ---: | ---: | ---: |
| November 23 | 818 | 430 | 3 | 10 |
| November 25 first run | 935 | 480 | 81 | 41 |
| November 25 validation-profile run | 887 | 480 | 33 | 26 |

In `select_multiple_families`, the characterization counts were 55, 59 and 67, and all
recorded characterization outcomes were `NO_MODEL`. Slow builds numbered 2, 44 and 12,
and slow strategy computations numbered 4, 26 and 18. In the first November 25 run, 43 of
44 slow builds and 25 of 26 slow strategy computations completed between the first and last
member characterization completions. This window contained no slow consequence-rule lookup.
Most of the increase in the recorded time for the two operations was in actor execution,
with little time attributed to waiting for the actor monitor.

Runtime builds an observable for each characterization before asking Resolver for a plan.
Resolver can compute strategies even when it ultimately reports `NO_MODEL`. That work
occurs for ordinary Region attribution in this test. The generated attribution mix varied
between runs. The slow records omit fast calls, caller identities and operation inputs,
which are needed to distinguish additional calls from calls crossing the timing threshold.

Set `-Dklab.profile.characterization=true` on Runtime and Resolver to count characterizations
and measure preparation, Resolver wait, candidate mapping and filtering. Capture Reasoner
JFR during the same action for CPU, allocation, monitor and I/O evidence. JFR can be started
with `jcmd` against the running JVM. The Reasoner's document-validation and candidate
publication flags cover different paths.

Set `-Dklab.profile.semanticOperations=true` on Reasoner, Runtime and Resolver for all calls to
`buildObservable` and `computeObservationStrategies` at the Reasoner API boundary, including
short calls. Join `SEMANTIC_OPERATION_CLIENT` and `SEMANTIC_OPERATION_REASONER` by `id`. The
caller record gives the call site and round-trip time. The Reasoner record gives the cycle,
semantic session and revision, refinement generation, input shape, payload and geometry hashes,
result, and phase timings. Local expression work within these calls contributes to execution time.

Group calls by operation, semantic session, revision, refinement generation and shape hash.
Use the argument and support hashes for a stricter comparison within each group. Repeated
signatures identify work to investigate for reuse. Observer, support and resolution scope can
still require independent results. Use a fixed cohort, compare warmed runs, and vary the
worldview and service build independently to attribute a regression.

The native testcase function `klab.tests.fixtures.fixed(members=13)` selects a deterministic
row of cells in normalized envelope coordinates. The four-family benchmark combines those
members with fixed classifier outputs and checks for 55 characterization completions. With
semantic profiling enabled, Runtime logs the ordered cell geometry digest as `FIXED_FIXTURE_GRID`.
Verify the digest, assertion outcomes and characterization count in every trial.

#### November 25 warmed fixed-cohort trace

The instrumented stack ran one excluded warm-up in 201.393 seconds, then two timed
trials in fresh contexts. All three trials passed four assertions, emitted the same 13-cell
geometry digest and completed exactly 55 `NO_MODEL` characterizations. Every Reasoner
record paired with its caller record. Both timed trials used the same accepted semantic
revision and refinement generation.

| Measurement | First timed trial | Second timed trial |
| --- | ---: | ---: |
| Action wall time | 159.867 s | 164.922 s |
| First-to-last characterization completion | 74.327 s | 69.813 s |
| Summed characterization wait on Resolver | 51.555 s | 51.329 s |
| Source-to-model mapping | 19.191 s | 17.491 s |
| Reasoner calls during source-to-model mapping | 1,485 in 15.713 s | 1,485 in 14.290 s |
| Candidate filtering | 55 calls in 0.819 s | 55 calls in 0.751 s |
| First-to-repeated selection assertion | 19.741 s | 25.471 s |

| Reasoner operation | Calls per trial | Distinct shapes | Distinct payload and support groups | Median actor execution | Median caller round trip | Summed caller round trips |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `buildObservable` | 250 | 31 | 79 | 27.430 / 25.576 ms | 65.557 / 58.257 ms | 17.828 / 16.673 s |
| `computeObservationStrategies` | 75 | 15 | 75 | 3.364 / 3.065 ms | 37.769 / 31.940 ms | 3.142 / 3.182 s |

The shape counts matched exactly across trials. Each characterization issued one build
and one strategy call. For each operation those 55 calls had seven shapes and 55 distinct
payload and support groups. Across the whole action, selection admission and checks issued
135 builds, and attribution staging and characterization preparation issued 55 each. This
puts Runtime selection checks ahead of strategy computation for investigating reuse. Resolver
source-to-model mapping also remains a larger target than candidate filtering.

Every traced call in the warmed trials finished below the one-second Reasoner logging
threshold. No document validation reached that threshold in either timed trial. In two
earlier diagnostic attempts with the same grid, which stopped at a Runtime fixture proof
failure after characterization, the counts were fixed at 181 builds and 75 strategy calls.
Build actor execution fell from 52.554 seconds on the first attempt after Reasoner startup
to 7.104 seconds after warm-up. Strategy actor execution fell from 7.606 to 0.468 seconds.
The November 23 and 25 thresholded logs cannot establish how total call volume changed.

#### Runtime selection reuse and batched model mapping

Runtime reuses its first locally checked selection binding within an execution attempt or
selection query. Each check still matches the request, geometry, focus, observer and
semantic publication. A change in the retained actor's refinement or in the observable
payload triggers a new semantic capture. Resolver resolves each uncached model's output
and dependency ports, including their annotation lookups, in one retained Reasoner call.
It uses the reported semantic reads for the same authority-free projection proof.

The updated stack ran the same 13-cell fixture. The excluded warm-up took 442.048 seconds.
A burst of validations overlapped replay in the first timed trial, so a third timed trial
was added while the services were still warm. All four trials passed all four assertions,
matched the previous geometry digest, and completed 55 `NO_MODEL` characterizations each.

| Measurement | Previous timed trials | Updated timed trials |
| --- | --- | --- |
| Action wall time | 159.867 / 164.922 s | 261.750 / 177.325 / 196.481 s |
| Runtime selection builds per trial | 135 | 75 |
| Total observable builds per trial | 250 | 190 |
| Strategy computations per trial | 75 | 75 |
| Reasoner calls during source-to-model mapping | 1,485 | 440 |
| Source-to-model mapping time | 19.191 / 17.491 s | 11.694 / 10.638 / 13.289 s |
| Candidate discovery time | 12.582 / 11.464 s | 18.133 / 16.221 / 21.396 s |
| First-to-repeated selection assertion | 19.741 / 25.471 s | 107.856 / 25.897 / 29.133 s |

Selection build calls fell 44% and mapping calls fell 70%. All three full actions took
longer than the previous timed trials. In the first updated trial, the replay and inspection
interval overlapped 18 full Reasoner validations totaling 77.223 seconds. Two selection
builds spent a combined 13.779 seconds waiting for the actor in that interval. The validation
records identify the timing and execution path, with no source-level attribution for this
run. The second and third updated trials had zero logged validations over one second during
replay. In the third trial there were none during the entire action, and the longer
characterization interval accounted for most of the remaining wall-time difference.

#### Additional characterization time in the final timed trial

The 55 Runtime child timers pair in order with the 55 Resolver job completions. The
Resolver records give one model query per compiler attempt. Comparing the previous
164.922-second action to the updated 196.481-second action isolates the characterization
interval from its first child's preparation to the last child's commit. This interval
increased by 23.421 seconds.

| Characterization measurement | Previous | Updated | Change |
| --- | ---: | ---: | ---: |
| First preparation to final commit | 71.204 s | 94.625 s | +23.421 s |
| Runtime child preparation | 3.136 s | 5.851 s | +2.715 s |
| Time awaiting Resolver | 51.329 s | 63.365 s | +12.036 s |
| Time between timed children | 16.739 s | 25.409 s | +8.670 s |
| Inside Resolver compiler | 34.351 s | 44.628 s | +10.277 s |
| Candidate discovery within compiler | 11.464 s | 21.396 s | +9.932 s |
| Source-to-model mapping within compiler | 17.491 s | 13.289 s | −4.202 s |
| Candidate filtering within compiler | 0.751 s | 1.330 s | +0.579 s |
| Compiler time outside model query | 4.645 s | 8.613 s | +3.968 s |
| Resolver wait outside compiler | 16.978 s | 18.737 s | +1.759 s |

Apply, commit and admission round to zero at the timer resolution. Discovery covers the
supplier query and result merge, including any catalog reuse and local response processing.
These timings group those costs together. Retained Reasoner calls within the compiler fell
from 1,595 to 550 and their cumulative client time fell from 16.816 to 12.270 seconds.

Three classifier-family transitions before children 15, 29 and 42 accounted for 8.654
seconds of the 8.670-second increase between children. Runtime staged 41 observable builds
across the three transitions in each run. Their cumulative caller time increased from
2.724 to 4.704 seconds. The remaining 6.674 seconds of the increase within those transitions
fell outside the observable-build timers.

#### Replay validation provenance

The original 18 slow calls completed between 18:49:23.574 and 18:51:11.430 on November
25. They spent 77.168 seconds in the full validator and 0.055 seconds waiting for the
actor. The logs contain the direct HTTP timing records and omit source identity, caller
and refinement. The retained `cycle.validateDocument` timing was absent throughout the
burst. Those historical records establish the path and timing of the 18 calls.

A subsequent Reasoner-only restart enabled the existing document-validation profile.
Tomcat completion times and loopback socket ownership identified the requesting process.
The same fixed fixture passed four assertions with 55 characterizations. Its replay
recorded 12 full, direct, source-only validations in 31.411 summed seconds. All used
knowledge revision 1, began and ended at refinement 2, and had empty execution context.
Ten requests matched Resources, including all five requests of at least one second. The
two remaining short requests lacked a unique socket match.

| Namespace | Saved source hash prefix | Saved requests | Generated requests without source text |
| --- | --- | ---: | ---: |
| `staging.vxii.test.selection_native_dependency` | `bee1dce506a2` | 1 | 5 |
| `staging.vxii.test.selection` | `5b18fa483786` | 1 | 2 |
| `staging.vxii.test.stac.basic` | `9416c64f2318` | 1 | 2 |

The three saved hashes matched the corresponding workspace files, whose modification times
precede the original replay. Resources' catalog reconciliation fingerprints each namespace
with the Reasoner session. Restarting Reasoner changes that session and creates a new
actor-local proof cache, so an unchanged saved source can need a new publication admission.
Catalog descriptor inference also validates individual models as synthetic one-model
namespaces. The static proof cache rejects these source-less requests, which explains why
nine of the twelve reproduced validations carried neither a source hash nor a proof key.
The catalog reconciler yields between namespaces while retained cycles are active. The
unbound replay and inspection calls can therefore overlap resumed reconciliation.

## November 26, 2026 full-stack investigation

The November 26 measurement used the local four-service distribution built at 08:01, staging project
`7e26bd305d`, and IMOD `b6df082868`. The actual testcase file had SHA-256
`a52d097e2dbcf2407b85a3ae2e9c71ff58e98a8d559922c61c781ab120cc9319`.
The testcase already had a local modification in the staging checkout at the beginning of
the investigation. All canonical runs used those exact bytes.
The distribution advertised batched model ports and retained-refinement checks. Those changes were
present in the working tree. The difference between commits `cd3ab45dc` and `72c6e874e` added
project-review handling. Benchmark comparisons use the actual deployed observation paths.
The four local services used Java 21.0.6 and G1 with a 512 MiB initial heap. The Reasoner
and Resolver each had a 2 GiB maximum. Resources and Runtime each had a 4 GiB maximum.
The separate benchmark client and private ontology runner used Temurin 21.0.13.

### Full-suite result

| Canonical run | Suite wall time | Resolver `NO_MODEL` | Runtime characterization children | Passed |
| --- | ---: | ---: | ---: | ---: |
| November 23 reference | 31m 39.302s | 776 | — | 28 / 143 |
| November 25 reference | 51m 26.390s | 845 | — | 28 / 143 |
| November 26 starting distribution | 40m 43.264s | 757 | 386 | 28 / 143 |
| First optimized build | 30m 58.104s | 828 | 442 | 28 / 143 |
| Restarted with saved validation records | 25m 55.624s | 873 | 474 | 28 / 143 |
| Delivered build with worldview routing headers, fresh restart | **23m 45.336s** | **876** | **461** | **28 / 143** |

Each row passed all 28 actions and 143 assertions, with 38 resolved and four deferred
Resolver jobs. The 25m 55.624s run saved 14m 47.640s (36.3%) over its starting distribution and
used 49.6% less time than the November 25 reference. The November 26 runs used the same
unchanged project sources. Their stochastic instantiators produced different amounts of work.
The first optimized run had an early and a warm Flight Recorder window, as did the starting
run. The restarted builds used the lightweight timing flags. These are observed suite times.

The delivered build saved **16m 57.928s (41.7%)** against the starting distribution and
used 53.8% less time than the November 25 reference. Its 119 additional unsuccessful
Resolver jobs illustrate the workload variability. The 130.288 s difference between the
two optimized restarts also includes different member work and service/JVM conditions.
The separate saved-ontology measurements isolate the effect of the routing change.

The interval from first service process start to first action was 310.8, 223.3 and 261.9 s
on the first three November 26 runs. Those intervals include service startup, client setup, catalog
access and the driver's readiness checks. Measured from process start, the 25m 55.624s run completed
in 30m 17.5s, compared with 45m 54.0s on the starting distribution.
The delivered run reached its first action in 142.7 s and finished in 26m 08.0s from
process start.

<details>
<summary>All 28 actions on the starting distribution and both optimized restarts</summary>

| Action | Starting build (s) | First restart (s) | Released build (s) | NO_MODEL starting / first restart / released | Passed assertions per run |
| --- | ---: | ---: | ---: | ---: | ---: |
| `check_substantial_identity` | 79.503 | 12.819 | 9.681 | 1 / 1 / 1 | 3 |
| `resolve_quality` | 110.577 | 24.981 | 19.269 | 1 / 1 / 1 | 1 |
| `ns_resolution` | 230.747 | 111.779 | 73.745 | 25 / 9 / 12 | 7 |
| `storage_views` | 9.034 | 8.298 | 6.415 | 1 / 1 / 1 | 8 |
| `monthly_process` | 45.944 | 44.847 | 37.398 | 0 / 0 / 0 | 6 |
| `stream_relationships` | 18.227 | 19.099 | 13.076 | 13 / 23 / 13 | 3 |
| `classify_existing_regions` | 50.108 | 64.181 | 43.110 | 29 / 29 / 33 | 5 |
| `classify_concrete_self` | 82.065 | 50.860 | 27.537 | 39 / 41 / 33 | 3 |
| `select_realm` | 291.474 | 78.550 | 80.385 | 41 / 27 / 49 | 5 |
| `select_attribute` | 178.510 | 79.722 | 70.015 | 26 / 40 / 32 | 2 |
| `select_identity` | 143.605 | 49.409 | 58.581 | 24 / 16 / 22 | 2 |
| `select_role` | 56.281 | 47.719 | 56.486 | 24 / 28 / 30 | 2 |
| `select_two_role_families` | 38.445 | 67.488 | 66.862 | 12 / 45 / 39 | 3 |
| `select_multiple_families` | 189.112 | 163.125 | 183.976 | 49 / 79 / 89 | 3 |
| `select_deterministic_four_families` | 142.956 | 109.092 | 96.592 | 74 / 89 / 64 | 8 |
| `select_known_different` | 52.753 | 49.711 | 76.581 | 21 / 23 / 75 | 5 |
| `selected_model_input` | 61.680 | 44.960 | 45.938 | 45 / 29 / 29 | 4 |
| `select_partial_support` | 90.785 | 63.179 | 47.264 | 58 / 62 / 50 | 6 |
| `select_subtype` | 40.845 | 33.178 | 33.799 | 19 / 17 / 15 | 5 |
| `select_empty_native` | 14.117 | 10.222 | 10.340 | 1 / 1 / 1 | 8 |
| `select_missing_classifier` | 9.518 | 7.441 | 9.916 | 17 / 11 / 25 | 2 |
| `select_family_rollback` | 94.654 | 100.360 | 66.479 | 64 / 94 / 63 | 7 |
| `select_consumer_rollback` | 86.189 | 63.255 | 72.087 | 39 / 67 / 75 | 6 |
| `select_explicit_observer` | 64.462 | 63.714 | 44.028 | 26 / 42 / 28 | 3 |
| `classify_without_focus` | 63.326 | 49.228 | 38.446 | 29 / 23 / 17 | 6 |
| `select_native_operation_dependency` | 80.820 | 51.529 | 51.402 | 15 / 21 / 29 | 14 |
| `select_native_operation_rollback` | 113.111 | 83.246 | 81.799 | 62 / 52 / 48 | 10 |
| `observer_instantiation` | 4.347 | 3.571 | 4.084 | 2 / 2 / 2 | 6 |
| All | 2443.264 | 1555.624 | 1425.336 | 757 / 873 / 876 | 143 |

</details>

On the first optimized restart, `select_attribute` fell from 178.5 to 79.7 s while its
unsuccessful jobs increased from 26 to 40. `classify_existing_regions` rose from 50.1 to
64.2 s with 29 unsuccessful jobs on both runs. Equal job counts still leave differences in
the semantic payload, service contention and JVM warmth.

### Reproducing the measurements

Start the four local services and run the client as the owner of the staging project. Point
`$runtime` at the directory containing the Runtime distribution JARs. The client uses the deployed
project's testcase and its normal authenticated agent, waits for completion, and writes the full
test report with per-action times, outcomes and assertion counts. Each invocation needs a fresh
output directory.

```powershell
java -cp "$runtime/*" tools/validation/VxiiSuiteProfile.java results/full
java -cp "$runtime/*" tools/validation/VxiiSuiteProfile.java results/quality resolve_quality 3
```

For the controlled selection trial, temporarily place the supplied private
`tools/validation/vxii-fixed/selection_batch_benchmark.kim` in the staging project's
`src/staging/vxii/test` directory. Wait for Resources to publish the namespace. The matching
testcase discovers thirteen members, checks the four-family selection twice, and checks the native
snapshot across replay. Remove the temporary fixture after the trials. Run the complete suite with
the canonical project sources.

```powershell
java -cp "$runtime/*" tools/validation/VxiiSuiteProfile.java results/fixed select_multiple_families 4 tools/validation/vxii-fixed/testsuite.kactors
```

Compare two reports with the Resolver logs for their respective intervals. Run the comparison in the
service's timezone. The log switches can be repeated for rotations. The report also works with
the two JSON files alone.

```powershell
python tools/validation/compare_vxii_profiles.py results/before/run-1.json results/after/run-1.json --before-log before/resolver.log --after-log after/resolver.log
```

For timing, exclude the first fixed trial and retain every subsequent measurement. Record the
number of `Characterization child timing` events and their outcomes. Use
`-Dklab.profile.characterization=true` on Runtime and Resolver. The final build emits the
fixed grid digest with this flag and exposes mapping decisions in the Resolver status field
`model.projection.profile`. Enable `-Dklab.profile.documentValidation=true` on the Reasoner
to match source checks to the timed interval. The complete suite also
exercises random instantiators. November 23, November 25 and the original November 26 run passed
143 assertions each and logged 776, 845 and 757 Resolver `NO_MODEL` job outcomes respectively.
The number of resolved and deferred jobs was 38 and four on all three runs. A change in elapsed
time can therefore reflect both a change in work per job and a change in the number of jobs.

### Where unchanged-source validation came from

Resources makes its first catalog publication after the Reasoner accepts a worldview. A service
can be operational while this reconciliation is still working through the project. The original
November 26 run made 20 full direct validations of saved namespaces and 56 full direct
validations of generated single-model namespaces from startup through suite completion. They
occupied 187.1 and 129.0 summed seconds respectively. Of those calls, 15 and 49 completed during
the timed suite. The retained Resolver path made ten further full saved-namespace validations
during the suite, taking 46.3 summed seconds. Every one of the 85 repeated exact proof keys hit
the existing Reasoner cache. Nine saved namespace names had two keys for the same file hash,
actor and principal. A generated request without source text or a proof key cannot be grouped as
an exact repeat by namespace name alone.

The namespace visitor already checks the models in that namespace. Descriptor stores now consume
the result for the exact parsed model object inside the same caller's publication. A changed
parsed document produces a new validation request. A detached model outside publication receives
its own check. Runtime still admits the installed executable model against its actual observation
context and model dependencies.

Four valid staging namespaces had incomplete static footprints. Their parsed parameter maps
contained bare identifiers such as `adapter: stac` or `adapter: wcs`. The static visitor treats
these as literal names. The obligation collector now accounts for them in static validation and
keeps their executor footprint incomplete. All 21 project namespaces then had complete static
results. The disk partition uses the authenticated account, server, federation and membership
because an identity's credential ID changes at login.

A restart exposed a second difference between the catalog and the client. For the same
`staging.vxii.test.stac.basic` file, the served namespace had proof key `d9afbe32d1fc`.
Removing only its Resources service ID from the saved parsed bean reproduced the early catalog
key `6189c2b3ff81`. The static namespace visitor does not consult that routing field. The
static key now omits it. Executable and ontology keys retain it. The namespaces
`staging.vxii.test.events.basic` and `staging.vxii.test.authorities` each contained only a
name and a version. A complete static visitor with zero semantic reads now records that empty
dependency set. Replaying it still requires the same scoped accepted worldview and source.

The Reasoner stores successful, complete static results in its own
`semantic-candidates/validation-records` directory. The record contains the source hash, the
checksummed validation response, and a dependency witness. Its key covers the parsed document,
validator implementation, service, caller and accepted worldview. Set iteration order and document
timestamps are incidental. Statement order, source text and authored semantic fields affect the
key. Reads recompute the scoped dependency witness and bind the response to the current actor.
Missing, corrupt, changed or unproved inputs use the ordinary validation path. The store writes
atomically and retains up to 256 records and 16 MiB. The Reasoner reports
`durableSourceHits` and `durableSourceWrites` in `semantic.validation.sourceProofs`.
`DURABLE_SOURCE_PROOF` in the document validation trace identifies a successful disk reuse.
The implementation fingerprint includes class bytes from the validator, shared k.LAB modules,
HermiT and OWLAPI. Repacking identical classes preserves the key. A changed class in those
artifacts can trigger one cold pass, including on development builds sharing a SNAPSHOT version.
This happened when the shared Resources client gained the worldview header request. Its first
Reasoner instance wrote 24 records with zero disk hits although the project files matched.
Those 24 full validations took 48.6 summed seconds.
Reuse resumes on subsequent instances of that build. Narrower invalidation across releases
would require a separately maintained version for the validator and its semantic dependencies.

A changed ontology enters the worldview candidate builder. That builder materializes OWL axioms,
exports observer declarations from its validators, and checks the final closure before publishing
the actor. A file verdict alone cannot recreate that runtime state. Read-only validation of an
already accepted ontology can consume its actor's captured result or a checked static record.
An ontology edit still goes through candidate admission.

The restart control seeded 21 staging namespaces, two saved IMOD ontologies and one private
namespace edit. A fresh process with the same scoped worldview reproduced 22 of the 23 project
and ontology results directly from disk. All 23 were valid and statically complete. The one
full visit took 9.62 s for `staging.vxii.basic`. Its file and parsed key matched. Its dependency
set includes a captured TAXA authority witness that the fresh actor could not reproduce.
Later reads were actor-cache hits. The previously validated private `xdivs=6` edit returned
from disk in 36 ms. Changing it to 7 triggered a 1.634 s validation and an immediate repeat
returned in 21 ms.

The delivered build repeated the experiment with two more service processes. It again
reused 20 of 21 staging namespaces and both IMOD ontologies from disk. Only
`staging.vxii.basic` needed a full static visit. The private `xdivs=6` edit returned
from disk in 25 ms, the new `xdivs=7` edit validated in 2.427 s and its immediate
repeat returned in 30 ms. The original 21 staging source hashes, 26 IMOD ontology
hashes and locally modified testcase hash all matched after the experiments. The private
fixed-selection fixture was removed.

During the canonical suite the starting distribution made 25 full saved-namespace visits
(210.2 summed seconds) and 49 full single-model visits (119.2 s). The restarted build
made one saved-namespace visit and zero single-model visits. It still completed 65 full
executable admissions (30.1 s, down from 68.9 s), plus 53 executable proof hits. Before
and during the suite, 20 saved staging namespaces actually reused their disk records.

On the 25m 56s run, the single remaining full static visit represented 0.62% of suite
time. All static namespace calls together, including proof verification, occupied 22.9
summed seconds. Even taking all of those seconds off the critical path would save under
1.5%, with other work held fixed. On the starting distribution the full static visits
accounted for 329.4 summed seconds, or 13.5% of wall time if all had been on the critical
path. CPU contention and garbage collection can also affect concurrent requests.
The delivered run again made one full saved-namespace visit (7.27 s) and zero generated
namespace visits. All static calls occupied 21.9 summed seconds, 1.54% of suite time.
The 65 full executable admissions took 27.0 s and the 53 executable proof hits took 1.68 s.

### Where observation time went

On the original November 26 run, the Resolver logged 579 resolution attempts. The profiler
records every characterization and other attempts that take at least one second.
These attempts accounted for 1,031 s of summed time, including 519 s in semantic client calls. In 520
logged model queries, discovery took 175 s, source-to-model mapping 130 s, filtering 148 s and
admission/ranking 162 s. Slow cycle admissions accumulated 229 s and slow Runtime submission
preparations 109 s. These intervals overlap and omit fast calls. Adding them would double count
part of the critical path. Runtime also completed 386 `NO_MODEL` characterization children during
the suite. A single child can trigger multiple Resolver jobs.

Flight Recorder captured all four JVMs for 150 s early in the suite and for 100 s during
`select_multiple_families`. In the original early Reasoner capture, 633 execution samples followed
the OWL hierarchy into clause compatibility during document validation. Another 457 visited
entailed clause owners while building speculative concepts. The actor monitor accumulated
109.5 thread-seconds of contention. The optimized Reasoner uses a strict pairwise subsumption
test on unclassified, buffered HermiT where the ontology has no pending changes. It retains
complete hierarchy queries for callers that require the set, reuses completed clause bounds
within an OWL revision, and avoids building generalized qualities that cannot match an offered
model head. Resources caches its Jackson field descriptions per class. The Resolver constructs
the prioritizer once a query has candidates to rank.

In the original 150-second Resources recording, 411 of 704 execution samples landed in
polymorphic serialization and 136 in its reflective field enumeration. In the optimized
recording, 127 of 235 landed in serialization. The warmed Resolver spent 24 of 59 original
samples in polymorphic deserialization. Runtime's child timers recorded the delay across
the service boundary, and its original early recording contained only 176 execution samples.
This combination explains how a slow submission can consume little Runtime CPU while it
waits for semantic work, catalog transfer or resolution.

| Reasoner recording | Original | First optimized run |
| --- | ---: | ---: |
| Early, collection count / total pauses | 184 / 5.83 s | 151 / 3.54 s |
| Early, observed heap growth between collections | 41.73 GB | 31.96 GB |
| Four-family action, collection count / total pauses | 192 / 4.15 s | 229 / 5.62 s |
| Four-family action, observed heap growth between collections | 42.42 GB | 50.21 GB |

Heap growth is the sum of positive differences between the used heap after one collection and
before the next. Allocation-sample weights can include allocations before the recording began.
The four-family action produced 49 `NO_MODEL` jobs on the original run and 94 on the first
optimized run. Its higher allocation and collection rates need to be read alongside the extra
work. OWL entailments used to discover applicable clause bounds remained hot in both recordings.

At suite completion the original actor had recorded 24,551 hierarchy-cache misses and 22,172
satisfiability misses. The first optimized actor recorded 7,001 and 10,315 respectively. Its
complete clause-bound cache served 17,454 hits and accumulated 2,986 misses. These counters
cover startup and the suite on each JVM.

Characterization timing covers every child in these runs. The original 386 children averaged
201 ms in Runtime preparation and 902 ms awaiting the Resolver. The first optimized run's 442
children averaged 126 ms and 616 ms respectively. Both recorded zero milliseconds in apply and
commit for every `NO_MODEL` child. Discovery in these empty characterization queries, which
previously included creating a prioritizer, fell from 200 ms per child to 10 ms. Average
source-to-model mapping was 132 ms and 127 ms per child. These figures locate the savings
more precisely than a comparison of the two wall times alone.

On the 25m 55.624s run, Runtime preparation averaged 91 ms per child and Resolver waiting averaged
522 ms. Discovery averaged 7.6 ms, mapping 101.5 ms and filtering 14.1 ms. Apply and commit
again rounded to zero for every `NO_MODEL` child. The 518 profiled Resolver attempts totalled
453.7 s, including 262.1 s in semantic calls. The 535 logged model queries spent 28.1 s in
discovery, 75.1 s mapping, 73.7 s filtering and 73.5 s in admission/ranking. Slow cycle
admission queues accumulated 137.7 s and slow Runtime submissions 21.4 s. Event thresholds,
nesting and concurrent work apply to these totals.
On the delivered build the 461 characterization children averaged 85 ms preparing in
Runtime and 492 ms awaiting the Resolver. Discovery averaged 7.2 ms, source mapping 93.0 ms
and filtering 13.5 ms per child.

| Canonical action | Original time | First optimized time | Original / optimized `NO_MODEL` jobs |
| --- | ---: | ---: | ---: |
| `ns_resolution` | 230.747 s | 86.226 s | 25 / 11 |
| `select_attribute` | 178.510 s | 53.826 s | 26 / 28 |
| `select_two_role_families` | 38.445 s | 155.841 s | 12 / 48 |
| `select_multiple_families` | 189.112 s | 262.975 s | 49 / 94 |

The two-role action took four times as long while issuing four times as many unsuccessful
Resolver jobs. The attribute action got faster while issuing slightly more jobs. The fixture
and the implementation both affect the observed wall-time distribution.

### Fixed selection and the fastest measured strategy

The controlled run alternated the deployed Resolver and Runtime implementations, their two
predecessor classes from `72c6e874e`, and the deployed implementations again. Only Resolver
and Runtime restarted between periods. Resources and the accepted Reasoner kept the same
processes. Each period began with one excluded warm-up and used a fresh observation context
per trial. All twelve runs passed four assertions, discovered exactly 13 members, emitted grid
digest `9ec3891ab3177a17e28180e7a9970774a97e00b489a9a81e62bd27076ba39438`, and completed
55 characterization children, 69 `NO_MODEL` Resolver jobs and one resolved job.

| Implementation period | Warm-up | Three timed actions | Median action | Median child wait on Resolver | Median source mapping | Mapping calls per trial |
| --- | ---: | --- | ---: | ---: | ---: | ---: |
| Batched ports and selection binding reuse | 101.753 s | 101.688 / 81.159 / 71.462 s | 81.159 s | 20.203 s | 7.322 s | 440 |
| Previous per-port mapping and repeated binding | 105.156 s | 88.850 / 91.791 / 80.269 s | 88.850 s | 25.616 s | 12.089 s | 1,485 |
| Batched ports and binding reuse restored | 90.844 s | 80.946 / 82.652 / 83.041 s | 82.652 s | 20.384 s | 6.563 s | 440 |

A focused test JVM shared the machine during part of the 101.688 s timed action.
Excluding that action leaves 76.311 s as the median of the other two in its period. The
restored period had three isolated measurements. Both batched periods had lower medians
than the predecessor period, with overlapping individual times. The best measured action
took 71.462 s. Batching removed 70.4% of mapping calls in every trial. The controlled
comparison changed mapping and selection binding together, so the wall-time difference
cannot be assigned entirely to either one.

In each batched period, all 280 eligible jobs used the shared catalog session. All 32
attempts to establish an authority-free cross-member model projection encountered an
authority dependency. The mapper therefore continued to resolve the affected ports in the
actual member scope. On the restored period's middle trial, the saved-namespace proof took
4 ms and six executable proof hits together took 7 ms. Removing those checks would have
little effect on the 82.652 s action.

The fastest measured configuration retains a warm accepted actor and Resources catalog,
reuses static source records across restarts, batches a model's ports in the retained
Reasoner call, and reuses the checked selection binding within its attempt. The next
substantial opportunity is to batch the independent read-only work across member
characterizations while retaining per-member geometry, caller visibility, outcomes,
provenance and rollback. Runtime currently creates, resolves and commits one child at a
time. A shared negative answer would require a proof of equivalence across those contexts.
The 82.652 s action on the restored implementation included 20.364 s of child wait.
Removing that wait entirely would still leave 62.288 s with other work fixed.

### Genuine source edits and the authority cache

The edit runner uses the authenticated local Resources parser, the live namespace validator
and a private copy of IMOD for ontology candidate construction. With JDK 21, point
`$reasoner` and `$runtime` at the two product JAR directories. Use the same output directory
in two JVMs. The second invocation changes the ontology again and can reuse the first
invocation's provider data. The `first` and `second` source subdirectories must be new.

```powershell
java "-Dklab.reasoner.traceCandidate=true" -cp "$reasoner/*;$runtime/*" tools/validation/VxiiEditProfile.java results/edits "$env:USERPROFILE/.klab/knowledge" "$env:USERPROFILE/.klab/services/reasoner" first
java "-Dklab.reasoner.traceCandidate=true" -cp "$reasoner/*;$runtime/*" tools/validation/VxiiEditProfile.java results/edits "$env:USERPROFILE/.klab/knowledge" "$env:USERPROFILE/.klab/services/reasoner" second
```

The namespace control changed `xdivs` in the eight-model `staging.vxii.test.selection` source.
It parsed a private file through Resources and validated it through the authenticated Reasoner.
The original build took 7.179 and 7.193 s for two different edits, then 33 and 32 ms for their
immediate repeats. The first optimized build took 4.200 and 3.624 s, then 80 and 33 ms.
Resources parsing took 88–280 ms across these four edits. The staging project's files stayed
untouched throughout this control.

The ontology control added a subtype of `atmosphere:SpecificHumidity` to the real IMOD
`atmosphere.kwv` and submitted the resulting 12-statement ontology in a private, complete
worldview candidate. The original build took 241.853 s after capture. Provider preparation took
148.97 s, including 97.63 s for its bootstrap actor. Building the accepted actor took another
57.10 s. Twenty-eight document visits took 29.25 s. Removing even every document visit would
save at most 12.1% of that run with the other stages held constant. A second edit on the
original build took 107.800 s when an existing provider capture matched. Provider preparation
then took 3.72 s.

Separate JVMs using copies of the same provider data, authorized plan and input could select
different authority configuration directories. The observed directory prefixes included
`83991da93b7fb`, `e4bdf9ffa6c00` and `8563ed44be1ed`. The provider input and plan stayed
at `9ff0fc6318c2` and `bdab3a55d594`. The persistent configuration digest had serialized
maps, including immutable codelist and boundary maps, in iteration order. A miss rebuilt a
bootstrap actor and could fetch `CHEM:CID_962` from PubChem. Three private cache-cold attempts
timed out obtaining that identity. The final implementation orders map keys recursively for this
digest. It can also import an unexpired exact capture whose previous key it can independently
recompute. Provider plan, authorization, declaration content and freshness still participate in
reuse.

| Private IMOD edit | Build after capture | Provider preparation | Accepted actor load | Document visits |
| --- | ---: | ---: | ---: | ---: |
| Original, cold provider capture | 241.85 s | 148.97 s | 57.10 s | 29.25 s |
| Original, exact provider capture | 107.80 s | 3.72 s | 67.4 s | 32.4 s |
| Corrected key, first capture | 179.07 s | 98.07 s | 53.71 s | 23.17 s |
| Corrected key, different edit in a fresh JVM | 99.38 s | 4.92 s | 70.77 s | 17.09 s |
| Warm provider, checked-in edit runner, first JVM | 55.14 s | 3.02 s | 36.46 s | 12.60 s |
| Warm provider, checked-in edit runner, second JVM | 79.15 s | 2.65 s | 56.77 s | 16.58 s |

Both corrected-key JVMs computed configuration `a76a1cd87f3a`. Their legacy hashes were
`f2a4f8c8205f` and `964a59b8cde7`. The second JVM accepted a different subtype declaration.
Its provider phase skipped building an authority bootstrap actor. The 99.38 s includes a new
accepted actor and all 28 document validations. Even eliminating every document visit in that
run would leave about 82.3 s. Further gains on this edit depend mainly on safely reusing compiled
ontology state across candidates.

The two runs of the checked-in runner began with the verified provider capture. Both accepted
the complete private IMOD candidate. The fastest observed edit took 55.14 s after capture,
including 36.46 s of actor construction. On that run, even a zero-cost document visitor would
leave 42.5 s. The same runner's two genuine namespace edits validated in 1.901 and 1.118 s
on the warmed service. Immediate repeats took 15 ms each.

The editor's direct validation path also checked the project type by retrieving the complete
project before entering the Reasoner timer. Two authenticated reads of IMOD took 6.155 and
6.784 s. The encoded project occupied 2,190,842 bytes, including its documents. Its manifest
occupied 590 bytes. Resources now supports a manifest projection on the existing project
retrieval endpoint. It checks project READ permission before projecting the response. A client
can use the same request against an older provider that returns the complete project.

On the build with the manifest projection, a full read took 3.370 s, followed by manifest reads of 39 and 14 ms.
The projected HTTP response was 1,335 bytes and contained zero ontologies. End-to-end initial
reads of the saved `ecology` and `atmosphere` ontologies still took roughly nine seconds each
on that instance, down from 14.9 and 12.7 s in the preceding instance. Those timings include
the saved-source diagnostics lookup and the Reasoner's dependency checks.

With the accepted actor already warm, four reads of the two saved ontologies still spent
6.07–7.52 s inside the validation request. Fetching an individual saved ontology separately
took 184–211 ms. This user scope had two worldview providers. Project ownership discovery
retrieved the entire worldview list from both. One timed lookup spent 0.62 and 0.46 s
reading capabilities and 4.43 and 0.94 s retrieving the local and remote worldviews.

The Resources list endpoint now supports a caller-scoped worldview header for this owner
lookup. It includes project ownership, document URNs, projects, ontology imports and the
provider's completeness flag. The Reasoner runs the existing precedence, collision and
import-order checks over these headers. A provider running the previous endpoint can
return its full worldview in the same list. Candidate construction still takes the full
worldviews, including their statements and authority declarations.

The live local provider returned the same routing data in 13,370 response bytes with zero
ontology statements, down from 2,194,443 bytes. Client time fell from 2.987 to 0.616 s.
The remote provider ran the previous protocol and returned its full 2,192,275 bytes and 406
statements for both requests (0.809 and 0.825 s). Both supplied the same projects, URNs and
imports as their ordinary authorized reads.

On the delivered build, the four warmed validation requests for `ecology` and
`atmosphere` took 4.979, 4.245, 3.816 and 5.733 s, compared with 6.074, 6.415, 7.521
and 6.803 s before the header projection. The accepted actor's proof checks took 10–60 ms
on the four new requests. The remaining wall time includes authenticated provider discovery,
the older remote provider's full response, saved diagnostics retrieval and transport.

The implementation checks compiled the affected modules against the tested distribution and
ran 300 focused JUnit tests successfully. These cover source and executable admissions,
changed and corrupt records, authority access and freshness, edits and candidate construction,
OWL cache invalidation, model selection, and worldview project precedence and imports.
One additional test requires a separately exported accepted OWL fixture and was skipped.

### Typed table transport

The observation path adds a tag and a dense validation pass per typed response.
Concept admission runs per distinct contributing URN at the owner and per
new definition in target storage. Profile binding reads the schema. It adds
no source fetch or Reasoner call per model port. No changes were made to
candidate discovery, admission caching or publication proofs.

`RemoteNumericResourceTest` keeps one submit and one result download per
six-cell shard before and after the change. The numeric result measured
158 bytes. Boolean and concept responses measured 134 and 148 bytes.
The concept case checks one resolution and one descendant test for one
term. `KeyedStorageTest` checks rejected batches, code reuse and reversed
dictionary order. `TypedQualityTest` broadcasts one term over one million
cells with one source read, one resolution and one descendant test.

For local comparison run `mvn -o test -Dtest=CsvAdapterTest,LiveConnectorTest
-Dtable.scale=true -DargLine=-Xmx2g` in the table checkout. Ten requests
over 1,000 rows and a 32 × 32 grid took 37.025 / 4.299 ms before and
32.583 / 4.794 ms after with fresh / reused adapters. These are medians
of seven paired rounds after two warm-ups. A separate candidate run gave
32.579 / 4.061 ms. Reads held at ten / one in both builds.

| One million numeric cells | Warm median before (ms) | Warm median after (ms) | Source work per transaction, both builds |
| --- | ---: | ---: | --- |
| CSV, one shard | 23.028 | 25.109 | No new read |
| CSV, four shards | 25.252 | 27.076 | No new read |
| SPARQL, one shard | 39.134 | 37.410 | One snapshot, two pages, 657 bytes |
| SPARQL, four shards | 41.238 | 37.413 | One snapshot, two pages, 657 bytes |

Snapshot timings use one warm-up and three more transactions. File timings
increased by about 2 ms per million cells in this comparison. The source and
output counters stayed fixed. These are local fixture checks. The authenticated
13-member and VXII deployments were unavailable for a deployment comparison.
