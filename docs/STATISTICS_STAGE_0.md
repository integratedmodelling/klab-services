# Usage, credits and incidents · Stage 0

**Reference contract v1 · 17 December 2026** · [Implementation plan](STATISTICS_AND_CREDITS.md)

This specification freezes the meaning of the test data for the first collector. It introduces
no production instrumentation. The examples below specify expected receipts for stage 1 and
measurements for stage 2. They do not imply that a running Runtime already emits them.

## 1. What to count

Keep five independently identifiable facts. Their counts answer different questions.

| Fact | Identity within issuer and producer incarnation | Counting boundary |
| --- | --- | --- |
| Request | External request ID | One terminal result across internal retries. A later intentional submission gets a new ID. |
| Attempt | Request or job ID and attempt number | A single try, including a failed try before recovery. A scheduled job has its own ID and a causal reference. |
| Receipt | Producer, persistent database epoch, event kind and durable source ID | Each successful domain root or independent report publication, including zero-work commits. |
| Work line | Receipt and stable ordinal | One measured contribution, with links to all affected observation versions. |
| Incident | Producer, epoch and occurrence ID assigned at first capture | One unexpected fault. It may have no request, no receipt or both. Its fingerprint groups similar faults. |

Use opaque keys scoped by Hub issuer. Producer IDs must survive process restart. A receipt can
refer to its request, attempt, triggering receipt and activity. An observation version is keyed by
origin, context, observation ID and producing commit. Link reuse to that version. Track affected
observations, distinct observations and distinct versions separately. Never join work lines to
multiple outputs, groups or incident rows before summing them.

**Decide at the durable boundary.** A nested `commit() == 0` stages work. Discard its evidence
if the enclosing root fails. A reserved ID, positive provisional status, staged activity, event
notification or written scratch file alone proves nothing. Count the graph transaction that
actually committed, even when subsequent publication or response delivery fails. Reconcile
ambiguous outcomes by source identity before retrying. Direct writes outside `commitOpen()`
need a durable operation key only for effective externally visible domain changes. Infrastructure
writes, imports, read guards, unchanged perceptions and outbox maintenance are excluded.

**Classify the request separately.** Use terminal `success`, `noModel`, `rejected`, `cancelled`,
`failed` or `unknown`. Keep a reason code and a flag for prior committed work. A recovered
attempt does not create another terminal result. A failed request can own earlier successful
roots. Reuse with no write is a successful request with no receipt. A durable no-model decision
without work gets an empty receipt. A model that really ran to produce an empty answer retains
its measured work. An evaluated unchanged result also counts. A skipped evaluation does not.

## 2. Meter dictionary

A versioned operation declares one primary meter per contribution **before execution**.
A model evaluation and its independently delivered inputs can each have a line. Do not assign
a second meter for the same operation merely because its outputs have several representations.
Use nonnegative checked integers. Carry quantities exactly across JSON and JavaScript boundaries,
using decimal strings above 2^53 − 1. Split a line before signed 64-bit overflow. Unknown
quantities remain pending with reason and asset evidence. An empty line list requires a reason
such as `reuse`, `noModel` or `bookkeeping`. Do not insert dummy unit charges.

| Code | One unit and evidence | Example or exclusion |
| --- | --- | --- |
| `cellStep` | One active grid location evaluated by one logical operation in one actual step and pass. Sum accepted partition core counts for each pass and step. | Three cells initialized once give 3 even for a 365-day geometry. Twelve monthly evaluations give 36. |
| `memberStep` | One distinct member actually processed by an object operation within one step and pass. For generation, count accepted new members. For classification, count evaluated members, including an evaluation yielding no predicate. | Exclude only-read existing classifications, query candidates and duplicate memberships. Several predicates on one evaluated member still give 1. |
| `relationshipStep` | One evaluated or generated relationship identity per step and pass. Preserve direction for directed links. Collapse reversed representations of one undirected link. | Two different relationships between the same endpoints can count twice. Traversing adjacency to plan work counts zero. |
| `scalarCall` | One independent scalar or whole-operation invocation without a meaningful cell, member or relationship domain. | A whole procedure executed once on a three-cell grid gives 1. A scalar expression mapped over those cells gives 3 `cellStep`. |
| `deliveredByte` | One byte of canonical logical resource data accepted by the consumer after selection, before transport compression. Use a fixed-width, versioned representation, counting delivered samples × bytes per sample, including delivered no-data slots. | A 3 × 2 tile, two float32 bands, gives 48. Exclude headers, protocol framing, source ranges fetched speculatively, storage layout, retries and repeated consumption of the same accepted delivery. |
| `resourceUse` | One completed logical delivery for an adapter class with a declared per-use meter. Use a stable delivery ID across chunks, shards, retries and redirects. | A feature query paginated ten times gives 1. Do not switch a byte-metered adapter to this meter when size evidence is missing. |
| `page` | One rendered page in the successfully published report artifact, independent of copies and download count. | Four pages using a template give 4, with one report factor and one template factor. |
| `render` | One successful publication of a non-paginated report. | Retrying publication with the same operation ID counts once. An intentional new render has a new ID. |

For a gridded line, compute `Σ(step, pass) count(distinct owned locations actually evaluated)`.
Ownership excludes halo, overlaps and speculative copies. A masked-out cell contributes zero.
A visited cell yielding zero, NaN or no-data counts once. Count an explicit algorithm pass that
visits the domain again, never worker count, compiler fusion, loop tiling, model ports, scheduler
ticks, output variables or internal solver iterations. Treat initialization as a distinct step
only when numerical work runs. Multiple bands are separate evaluations only when they are
independently executed model contributions. Use accepted core lengths or existing active-count
metadata. The production implementation must not scan values to build statistics.

Merge winning partials by logical execution ID, pass, actual interval, asset revision, operation,
meter, support, provider, cache disposition and output set. Retain invocation multiplicity.
Require disjoint ownership or a proven union. Where evidence is insufficient, flag incomplete
measurement instead of inferring work from result size. Order work lines by stable plan and
invocation coordinates, never thread completion order.

Record resource identity at the final selected revision and provider. An adapter cache hit
serving a new delivery is measured using the same logical meter and marked `cacheHit`.
Referencing an already delivered observation incurs no new delivery. For a mosaic, distinguish
contributing sources where ownership is known. A composite and its components cannot both
claim the same bytes. Retain the composite as lineage. Use only one owner for remote work,
normally the committing Runtime, with the adapter providing evidence. A replica imports origin
references without creating consumption.

**Diagnostic measures** include monotonic elapsed milliseconds per request, attempt and
operation, optional CPU milliseconds, queue time, actual transfer bytes, cache hits, retries,
coverage fraction, active count, produced objects and delivered download bytes. Report
availability with each measure. Never add nested or concurrent times to claim request latency.
Count distributions from observations or mergeable histograms, excluding missing samples.
None of these diagnostics or incident counts enters the v1 credit calculation.

## 3. Whose work and which rule

1. **Freeze authorization.** Record issuer, immutable initiating principal, responsible account,
   actual executing actor, subject class, authorized application revision and the effective
   group set or immutable snapshot reference at admission. Use a sorted, duplicate-free set of
   stable group IDs. An explicitly empty snapshot is valid. An unavailable snapshot is pending.
   A retry retains the original snapshot. A new authorization obtains a new snapshot.
2. **Choose exactly one account.** Use the authenticated requester by default, including in
   shared twins. An explicitly authorized delegation may select a sponsor and must retain the
   grant reference. The initiating subject determines user/group factors in v1. The sponsor
   receives the posting. The observer, author, publisher, provider and twin owner are separate
   dimensions. An application factor never transfers ownership.
3. **Carry continuations.** Authorized scheduled or consequence work inherits the initiating
   account, application and grant snapshot, with a service actor and an automatic-work flag.
   Preserve that attribution across restart. New independent system jobs use a registered
   system account. Never silently assign a job with lost attribution to that account.
   This rule does not extend an expired authorization.
4. **Cover guests.** Assign scoped guest and anonymous pseudonyms, distinct from registered
   people and from each other. Keep shadow usage for all. A missing required identity, asset
   version, support needed for a meter, or rule history leaves affected credits pending. Expose
   completeness and prevent a partially priced receipt from being presented as final.
5. **Resolve roles at success time.** Use policy validity `[from,to)` in UTC at durable success,
   independent of receipt time and modeled time. Pick one general subject factor. For each
   applicable asset role first prefer the exact kind, URN and revision, then kind and URN.
   Within the selected tier prefer user, then highest numeric group priority, then default.
   Reject matching ties and overlapping policies. A more specific tier with no applicable
   subject rule falls through. Each unmatched role contributes 1. Zero is a waiver.
6. **Rate once.** For each line multiply the exact quantity divided by its unit size by the
   base rate, subject, direct asset, application and report template factors. Do not multiply
   several model factors across a request. Apply the report factor to its own rendering line,
   never to its input observations. A server-verified initiating app applies once even when
   it invokes nested components. No implied application or template can be inferred from a URL.
7. **Reconcile.** Round the exact event sum once, half-even, in millionths of a credit. Floor
   each line to microcredits, distribute the remaining units by descending fractional remainder,
   then ascending ordinal. Preserve the input quantities, policy, selected rules and rounded
   allocation. A missing base rate is pending. Replays restore the original entry and later
   changes require explicit adjustments. Test rates are arbitrary and have no monetary meaning.

The [worked policy](examples/statistics-credits.json) gives model 54, resource 0.9, reuse 0
and publication 9. The more specific resource override replaces the asset default. The two
eligible groups select one subject factor. Total **63.900000**. Also test higher-priority
rules, waivers, ties, default 1, exact versus generic version, and half-microcredit rounding.

## 4. Space, time and retention

Keep the exact native support of each observation version, and separately the support of the
actual execution when it differs. Round-trip the original CRS, axis order, coordinate precision,
topology, holes, multipart shapes, grid transform, masks and temporal step definitions. Hash
canonical versioned content before deriving simplified display layers. Use a tenant-scoped
dictionary and cache acknowledged definitions. Never round the only copy. Distinguish no
spatial dimension from missing spatial evidence. Time instants are points and periods are
half-open. Preserve modeled calendar and zone. Never approximate a month by 30 days.

For the worked fixture, a December 2026 execution filter finds both Runtime commits. A modeled
February 2025 filter matches the two occurrences of `o9`, one produced version. March 1 is
excluded. A region wholly inside the polygon matches it, a disjoint region does not. Two
overlapping selections still yield 54.9 Runtime credits in their union. Inputs to a report
give lineage for filtering, without making its page charge a geographic measurement.

**Proposed pilot defaults**, configurable per Hub before collection. Keep precise geometry,
subject links and raw usage for 12 months. Keep restricted diagnostics for 30 days and local
incident samples for 7 days. Keep de-identified monthly aggregates, shadow ledger entries,
their minimum replay evidence and versioned policies for 36 months. Archive acknowledged
producer batches for 30 days or the restore horizon, whichever is longer within the approved
raw-data window. Do not purge unacknowledged facts silently. Resolve retention conflicts
before enabling a producer. Expire dictionary entries, indexes, caches, exports and backup
copies consistently. Retain a visible coverage cutoff. Beyond the raw window, only the retained
credit inputs and aggregates can be reconstructed. Commercial retention requires a separate
decision.

## 5. Incident collection and investigation

**Treat incidents as a separate stream from receipts and outcomes.** A recovered retry and
a degraded success can each warrant investigation. A crash or failed root has no successful
commit to carry its diagnostics. An incident neither creates nor reverses credits.

### Capture boundaries

| Boundary | Record | Avoid |
| --- | --- | --- |
| Request and execution | Unexpected exceptions in submission, resolution, compilation, contextualizers, adapter calls, child tasks and result handling. Include asynchronous completion failures. | One row per wrapper, log line, cell, port or subscriber. |
| Transaction | Native write/close error, consistency violation, failed cleanup or rollback. Use the failed attempt key. | Associating a reserved ID with a successful commit. |
| After commit | Activation callback, consequence scheduling, membership propagation, delivery or response failure. Link the surviving receipt. | Changing a committed result to a rollback. |
| Background | Scheduler or worker failure, recovery inconsistency, stuck job detected by a watchdog, unhandled thread failure or restart with unfinished work. | Inventing an exception or user for an unexplained termination. |
| Non-throwing faults | Coded invariant violations, invalid adapter output, missing expected data and unexpected error notifications even when no exception was thrown. | Treating ordinary no-data, missing optional models or rejected input as internal defects. |

Expected validation failures, normal `NO_MODEL`, caller cancellation and permission denial are
outcomes. An unexpected defect during cancellation or authorization is separately reportable.
An ordinary timeout can be an operational failure without an implementation bug. Record class
(`defect`, `dependency`, `integrity` or `availability`), severity, phase and impact separately.
Use `warning` for unexpected recoverable anomalies, `error` for failed operations or lost
effects and `critical` for possible corruption, loss of accounting or service failure. Retain
initial severity after recovery. Track the eventual outcome through the request link.

In `DigitalTwinImpl` capture the exception at `commitOpen` failure and the distinct error
paths after native close. `ActivityImpl.setStackTrace` alone cannot survive all rollbacks.
Use the completion handler that sees the failing asynchronous task, with
[KlabErrorHandler](../klab.core.services/src/main/java/org/integratedmodelling/klab/services/application/controllers/KlabErrorHandler.java)
as a last boundary for otherwise unreported server failures. Preserve the existing
[logging redaction](../klab.core.common/src/main/java/org/integratedmodelling/common/logging/Logging.java).
Do not parse text logs or forward arbitrary `scope.error` arguments. Pass the original
occurrence ID through wrapper exceptions, notifications and service error responses.
A new failed attempt earns a new occurrence even when the exception text is identical.

### Compact evidence and recovery

- **Occurrence.** Record issuer, producer, epoch, opaque occurrence ID, build, observed UTC
  time, severity, impact, definition key and optional request, job, attempt, activity, asset
  revision, trace and confirmed commit references. A producer without a graph uses a persistent
  installation epoch. Use role-protected joins for subject and support. No duplicated geometry.
- **Definition.** Intern versioned phase, stable error code, component, exception and bounded
  cause types, plus up to eight allowlisted module/class/method frames per cause for up to
  three causes. A catalog of safe descriptions explains non-throwing codes. A fingerprint
  hashes canonical phase, component, code, cause types and normalized application frames.
  Exclude user input, timestamps, line numbers and build IDs from the grouping hash. Preserve
  build and optional source line separately for investigation. Keep fingerprints distinct from
  occurrence IDs, which alone deduplicate delivery.
- **Local detail.** Generate a random diagnostic reference for a restricted local sample with
  full sanitized frames, cause chain and related operation IDs. Do not copy raw messages,
  parameters, query text, files, tokens, credentials, headers, arbitrary metadata, environment,
  coordinates, model source or user data into either stream. Use a strict allowlist before
  serialization. Unknown fields fail closed. Return only an opaque support reference to callers.
- **Delivery.** Enqueue in a bounded producer-local durable journal independent of the graph
  transaction. Include it in the existing asynchronous batch transport, with separate quotas,
  acknowledgement, replay keys and access controls. Accept out-of-order associations. Retain
  late resolution as a linked update instead of rewriting the original. Batch repeated
  signatures through dictionary references. Never sample away counts. On overload shed extra
  diagnostic samples first, preserve compact counts by signature and time bucket with disjoint
  sequence ranges, and mark lost individual detail. Surface explicit gaps, journal saturation
  and collector failure via independent health metrics. Do not recursively report sender faults
  through the failed path or block a valid scientific commit on diagnostics.
- **Crash limits.** A hard kill before local persistence may lose the last exception. On
  recovery reconcile durable starts, domain commits and completions. Flag interrupted attempts
  with unknown outcome as such, with build and last checkpoint. A supervisor may report an
  observed process exit once. Do not claim exact exception capture from exit evidence alone.

### Investigator workflow and release checks

The restricted incidents view groups by fingerprint and release, with first/last occurrence,
counts, affected attempts and users, failure rate per 1,000 comparable terminal requests,
successful requests with faults and a timeline around deployments. Show background counts
separately. Exclude unknown outcomes from the rate denominator and show coverage. Drill into
a sanitized example, causality, exact build, operation, adapter and asset revisions, retries,
surviving receipts and diagnostic reference. Track owner, status, first fixed build and
recurrence. Limit detailed access to authorized investigators within the issuer and audit it.
Neither ordinary usage administrators nor public maps automatically receive this permission.

Proposed `GET /v1/incidents` and `GET /v1/incidents/{id}` back the UI and commands such as
`stats incidents --since 7d --by fingerprint,build` and `stats incident <id>`. Alert on critical
events, new signatures, regression after a fix and sustained rate increases at comparable
traffic. Use a minimum sample size and suppress duplicate alerts while preserving counts.

The [incident example](../tools/validation/usage-v1/incidents.json) contains six requests,
two commits and a worker failure outside a request. One failed root and one recovered retry
share a signature. A callback fails after a successful root. An adapter emits an invariant
error without throwing. Cancellation and no-model add no incidents. A duplicate upload and
a second replay must still leave **five occurrences, four signatures, two failed requests
and two successful requests with incidents**. Conflicting reuse of an ID must be detected.

Stage 1 should test spool survival after rollback, outage and process restart, and capture
at the transaction and callback boundaries. Stage 2 adds execution, adapter, scheduler and
uncaught-task coverage. Inject a sentinel secret into each nested cause and notification.
Assert absence from the journal, wire, logs, database and UI. Test an error storm, a full
disk, lost acknowledgement and a broken sender. Stage 4 adds the investigation UI, API,
CLI and access tests. On the success path require zero stack captures, fingerprint calculations,
incident writes and diagnostic network requests.

## 6. Reference workloads

The [expected projection](../tools/validation/usage-v1/expected.json) is a test interchange
format. Each scenario supplies **all** expected successful roots. Each line is
`[asset alias, meter, integer quantity, output aliases]`. The aliases replace generated IDs
in this test only. Associate roots by request and logical boundary, order by declared scenario
sequence, order outputs by alias and lines by stable ordinal. Do not merge extra roots, discard
duplicate lines or round quantities in the adapter. Keep request outcomes and incidents on
separate assertions. The projection deliberately omits version, coordinates and authorization
evidence that must still be checked in producer integration tests.

| Scenario | Trigger and observation | Required result |
| --- | --- | --- |
| `init` | `NativeConstantInitializationTest.nativeZeroAndNonzeroExecuteScalarInitializationAndIssueOriginalAccounting` runs two submissions through the constant executor, scheduler and root commit. | Three stored values per submission, respectively 0 and 7. Two roots, 3 cell-steps each. Zero is a valid result. |
| `multiOutput` | `secondaryInitializationRollsBackBothFilesAndRestoresBothOutputsAfterCommit` invokes one function with two output scanners. Force close failure, then run a successful retry and reopen storage. | No initial receipt or surviving files. One root, one 3-cell line linked to both outputs. Read back three 31s and three 47s. |
| `monthly` | [UsageReferenceWorkloadTest](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/runtime/storage/UsageReferenceWorkloadTest.java) uses the [temporal storage fixture](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/runtime/storage/TemporalProcessIntegrationTest.java). Inject a graph-close error in January, retry through year end, restart and repeat the advance. | Twelve distinct transition commits and event IDs, monthly UTC boundaries, one affected quality 101 each, 36 cell-steps. Initial values 100, 200, 350 finish at −20, 80, 230. Thirteen stored states including the seed. Retry failure and replay add zero. |
| `readReuse`, `writeReuse` | Complete coverage returns the existing observation through `RuntimeService`. Repeat with an effective observer perception change. `ContextEventJournalTest.nativePerceptionCoalescesWritesAndSkipsUnchangedReusedAndForeignExtents` checks the native write boundary. | Read-only reuse gives no root. A committed perception edit gives one empty receipt under the guest account. An unchanged repeat adds none. |
| `failed`, `cancelled` | `SelectedModelClassifierSubmissionTest.failedProducerDoesNotBecomeSuccessfulEmpty` and `cancellationDuringProducerRollsBackParent` start a producer then fail or cancel. | Zero root commits and classifier calls in both. The unexpected producer failure is an incident. Expected cancellation alone is not. |
| `noModel` | Persist a decision after no candidate can execute. | One zero-work decision receipt. Without persistence only the request outcome remains. |
| `partitioned` | Grid indexes 0–11. Workers visit 0–6 and 5–11, first worker retries. Mask 0 and 11. Across two steps, pass one visits 10 and pass two also skips 1 and 2. | 2 × (10 + 8) = 36 cell-steps under any partition order. Separately, `ShardExecutionIntegrationTest` verifies 20 cells over four shards, shared capacity, cancellation and serial execution. |
| `members` | `ClassificationMemberResultTest.realInvocationReportsFreshAndReusedMembersButStagesOnlyFresh` returns one reused and one fresh result. | One classifier call and one staged attribution to 43. The scenario assumes the parent commits. `ClassificationExecutionTest` also checks all-reused results without effects. |
| `relationships`, `scalar` | System job publishes undirected AB, BA and BC where BA is another view of AB. Anonymous user runs one whole-domain procedure. | Two distinct relationship evaluations and one scalar call, separate accounts. |
| `resource` | A 3 × 2 two-band float32 delivery retries, then a paged lookup completes. | 48 logical bytes and one independent resource use. Never count either delivery twice. |
| `render` | Non-paginated artifact publication followed by a delivery retry. | One render. The separate paginated worked example exercises report and template factors. |
| `missing` | Valid computation arrives without a verifiable account. | Three cell-steps visible, account null, pending identity. No credit posted. |

The tests use real executors and controlled dependencies. The monthly fixture has real
scheduler and numeric storage behavior with a simulated graph close. The embedded graph
case additionally checks native persistence. The synthetic rows define acceptance targets
for paths without an end-to-end meter. The checker validates arithmetic and stable projections,
not the implementation of a collector.

### Reproduce

From the repository root, use Python 3.9+ and Java 21. The Maven commands below assume a
populated offline repository. Remove `-o` on a new installation.

```powershell
python tools/validation/usage-v1/check.py
$cases = @(
  'NativeConstantInitializationTest', 'TemporalProcessIntegrationTest'
  'DirectTransactionCycleTest', 'DigitalTwinCommitTest', 'ShardExecutionIntegrationTest'
  'ContextEventJournalTest', 'UsageReferenceWorkloadTest', 'ClassificationMemberResultTest'
  'ClassificationExecutionTest#actualRuntimePreservesReusedMemberResultsWithoutNewEffects'
  'SelectedModelClassifierSubmissionTest#ordinaryCartesianSubmissionCommitsNativeRootAndColdReopensNumericStorage'
  'SelectedModelClassifierSubmissionTest#ordinarySelectedModelClassifiesThenExecutesSingletonInputAndParent'
  'SelectedModelClassifierSubmissionTest#failedProducerDoesNotBecomeSuccessfulEmpty'
  'SelectedModelClassifierSubmissionTest#cancellationDuringProducerRollsBackParent'
  'SelectedModelClassifierSubmissionTest#cropCashValueUsesFreshClassifiersAndIndependentGraphChildren'
) -join ','
.\mvnw.cmd -o -pl klab.services.runtime -am "-Dtest=$cases" "-Dsurefire.failIfNoSpecifiedTests=false" test
.\mvnw.cmd -o -pl klab.services.runtime -am "-Dtest=UsageReferenceWorkloadTest" "-Dklab.profile.usage=true" "-Dsurefire.failIfNoSpecifiedTests=false" surefire:test
```

After a producer adapter is available, pass `--actual path/to/normalized.json` to the Python
checker. It rejects missing and extra scenarios, roots, outputs, quantities and changed
attribution. Use the same independent data with dictionary reordering, late delivery and
deliberate duplicate uploads. Compare the resulting stored facts after idempotent ingestion.

### Retained baseline

**84 distinct JUnit cases passed across focused runs**, including the final six-case
verification after fixture repairs. The embedded Neo4j driver now advances its result
cursor and verifies that the temporal cohort has no stored shapes before returning an
empty hull without the Spatial plugin. The aggregation fixture binds the observation and
scanner to one output. No production checks were relaxed.

The native Cartesian submission evaluated six classifications, used four inputs and ran
one aggregation. The four input values 1, 2, 3 and 4 and the total 10 were verified after
cold reopen. The six native children, four inputs and one aggregate describe different
dimensions. Historical reads after reopening contribute no new computation.

Windows, Java 21, production sources at `e6b64fdcd`, no collector. The timing run used one
fresh test JVM for all four trials, with a separate directory and fixture per trial. Measure from before the
injected failure through retry and the repeated advance after restart. Exclude fixture
setup and the final scan. Counters are stronger evidence than elapsed time for this small
storage workload.

| Trial | Unique roots | Cell-steps | Elapsed |
| --- | ---: | ---: | ---: |
| Warm-up | 12 | 36 | 15.277 s |
| 2 | 12 | 36 | 1.338 s |
| 3 | 12 | 36 | 7.281 s |
| 4 | 12 | 36 | 5.189 s |

Warm median **5.189 s**, range **1.338–7.281 s**. High variance makes this a poor standalone
latency threshold. Both the initial and isolated series retained 12 roots and 36 cell-steps
per trial. The latter is the reference. The Java probe and parent fixture SHA-256 values on
this checkout were `1129e24cce877ed75e7790f54f66c4245cbe28e62c70e44b0649b2b100e0df6d`
and `e5dea6d09a07b3b7ced67d634f2b8ed2772c14aef7fd87724e015e3c01ce2064`.

The worked Runtime batch measures 1,011 bytes in compact sorted JSON and 510 with gzip level
6. The Reporting batch measures 485 and 318. These exclude transport headers, terminal
outcomes and diagnostics. Repeat with many identical and many unique supports. Count dictionary
misses and incident bytes separately.

**Future comparison.** On this fixture expect 0 → 12 usage appends when enabled, 0 → 0
synchronous remote requests and exactly one injected graph fault before deduplication of
its propagated copies. Disabled collection must add zero serialization, hashing and stack
capture. Measure growing workloads separately with the [fixed 13-member selection and
VXII protocol](RESOLUTION_PROFILING.md#reproducing-the-measurements). Preserve four assertions,
the grid digest and the documented 55 characterizations, 69 no-model jobs, one resolved job
and 440 profiled mapping calls. These are historical integration comparators, not a fresh
live-stack measurement. Rebaseline on the exact deployment before stage 1. No observation,
resolution, validation or catalog behavior changes in stage 0.
