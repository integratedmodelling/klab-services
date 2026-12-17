# Statistics and credits for k.LAB 1.0

**Implementation proposal · December 2026**

The [Stage 0 reference contract](STATISTICS_STAGE_0.md) defines v1 meters, attribution,
incident handling, retention defaults and executable reference workloads.
The [Stage 1 operations guide](STATISTICS_STAGE_1.md) describes the opt-in header pilot,
producer enrollment, durable delivery, incident recovery and project and twin aggregation.
The [Stage 2 guide](STATISTICS_STAGE_2.md) covers current measurement coverage and limitations,
caller snapshots, scheduled work, observation supports, submission attempts and exports.
The [Stage 3 guide](STATISTICS_STAGE_3.md) describes policy publication, the shadow ledger,
receipt explanations, simulation and corrections.
The [Stage 4 guide](STATISTICS_STAGE_4.md) documents the reporting API, explorer, spatial
and temporal aggregation, incident triage and CLI. It distinguishes pilot limits from
the longer-term service design below.
The [Stage 5 guide](STATISTICS_STAGE_5.md) covers the Hub bridge, portal pages,
registration reconciliation, compatibility reports and independent rollout switches.

Record one immutable usage receipt for every successful root commit. Make the receipt durable
with the scientific state and deliver it asynchronously. A new **Statistics and Credits service**
beside each Hub turns those facts into explainable credits and queryable statistics. The Runtime
never needs a price list, a synchronous Hub lookup or a live connection to Statistics to finish
an observation.

For 1.0, calculate credits for everyone in **shadow mode**. A user can see what work earned a
charge and an administrator can simulate alternative rates. No purchase, invoice, access denial
or assumption of commercial entitlement follows from a credit figure. Keep three independent records.

| Record | Authority | Question it answers |
| --- | --- | --- |
| Usage receipt | Executing Runtime, later the Reporting service | What succeeded, for whom, where, over which period, using which assets and in what quantities? |
| Credit entry | Statistics, under an immutable version of the credit policy | How many credits did that work consume and why? |
| Monetary statement, future | Commercial account and pricing service | Which eligible credits does a particular agreement price, in which currency and at what rate? |

## Implementation sequence

Each stage has a release condition. Start with one Runtime, one Hub and a private Statistics
installation. Add producers only after they can reconcile their own totals.

| Stage | Deliverable | Evidence required to advance |
| --- | --- | --- |
| 0 · Define the measures | Specify units, attribution, incident classification, spatial precision and retention. Record reference runs. Freeze version 1 examples and their expected results. | Trace one simple observation, a multi-output model, a scheduled update, a reuse and a failed attempt from request to durable writes. Explain every expected line and test incident replay. |
| 1 · Prove delivery | Standalone service, producer registration, durable inbox, transactional Runtime outbox, batch sender, reconciliation and operator status. Initially send only commit headers in a test deployment. | Kill processes before and after commit and before acknowledgement. Recover after restart, disconnection and context disposal. One durable receipt per successful root, none for rollbacks. Mark pilot headers as incomplete. |
| 2 · Measure actual work | Add executed asset, subject, observation, geometry and time evidence, attempt and download events, spatial storage and validation. | Match a provenance audit and an independent count of logical work across local, remote, partitioned, cached and scheduled cases. Verify geometry round trips. Meet the performance checks below. |
| 3 · Calculate credits | Publish versioned policies, record immutable entries, expose explanations, adjustment procedures and policy simulation in the API and administration UI. | Replay the same receipts after group and rate changes. Match the original entries exactly. Reconcile all complete receipts, including zeroes, and surface every exception. |
| 4 · Open reporting | Ship the query API, explorer, maps, exports, personal statements and administrator CLI. Run across all enrolled Runtimes. | Reconcile UI, CLI, export and ledger for the same filters and cutoff. Test access boundaries, overlapping areas, multiple groups and late arrivals. |
| 5 · Migrate the Hub | Shadow existing pages, compare with legacy data, switch each page independently, then retire the legacy adapter. | Preserve supported requests and permissions, explain differences in definitions, exercise rollback and verify that the map makes no direct legacy requests. |
| 6 · Add Reporting when available | Register the specialized service as a producer. Use the report and template asset kinds reserved in stage 0. | A render, its retry, a download and an intentional rerender have distinct, predictable effects. Reused observations incur no duplicate computation. |
| 7 · Evaluate commercial use separately | Calibrate credits, validate producer trust and build an optional contractual price layer. | A closed trial statement can be independently reproduced, reconciled, disputed and corrected before any real charging is considered. |

Stages 0–5 are the 1.0 path. Stage 6 can proceed as soon as the producer contract is stable.
The service's own usage reports are available without the future scientific Reporting service.

### Unexpected errors and exceptions

Give operators a separate [incident stream](STATISTICS_STAGE_0.md#5-incident-collection-and-investigation)
alongside the accounting records. A successful response may hide a recovered failure or a
failed activation after commit. A rolled-back transaction may leave no receipt. Link faults
through request, attempt and confirmed commit IDs, and keep background failures searchable
without a user. Preserve sanitized causes, component versions, stable fingerprints and
diagnostic references. No incident carries a charge.

In stage 1 add independent durable spooling and retry for incidents, including rollback and
post-commit failures. Extend coverage to adapters, executors, scheduled tasks and coded
non-throwing faults in stage 2. In stage 4 add a restricted investigation view, API, alerts
and CLI with release comparisons, recurrence and links to affected work. Keep ordinary
outcomes such as cancellation and no-model separate from unexpected faults.

## Where collection belongs

The source review used `klab-services` at `e6b64fdcd`, sibling `klab` at `d43f18053` and
`klab-hub` at `e2c3157`. These are implementation pointers, with the new behavior proposed below.

- In the legacy `components/klab.component.stats`, `StatsDatabase` separates contexts, queries
  and assets, including scales, outcomes, timings, passes, steps, bytes, provider and polygons.
  `StatsReport` and `PrintReport` allow ordered grouping and filtering from hourly to yearly.
  Keep that flexibility and the map. Replace the single-threaded asynchronous insert queue
  with durable delivery. Retain the historical time-per-scale estimates for calibration only.
  The legacy `asset_value` table and cost hooks do not establish an auditable user tariff.
- [DigitalTwinImpl](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/digitaltwin/DigitalTwinImpl.java)
  reserves the commit ID inside the root branch of `commitOpen()`. Children can finish with
  `INTERMEDIATE_COMMIT_ID` (zero) before the enclosing transaction commits. The public commit
  snapshot, cache and callbacks follow graph persistence. Only the graph transaction can close
  the crash window between durable success and an in-memory notification.
- [KnowledgeGraphNeo4j](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/KnowledgeGraphNeo4j.java)
  already appends context events within a transaction. Add a dedicated `appendUsage` operation
  on the graph transaction, called once after final IDs and effects are known, before close.
  Context events depend on subscriptions and represent different facts. Keep usage independent
  of their retention, interests, delivery and replay. Inventory direct perception and reuse writes
  that bypass `commitOpen()`. Give each externally committed domain operation one equivalent
  boundary when it has no enclosing root. Exclude technical graph writes, including the sender's
  own acknowledgement, journal maintenance, migration and replica import.
- [CompiledDataflow](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/CompiledDataflow.java)
  has execution geometry, activities and outputs. Carry the identity of the executed model
  contribution from the accepted plan. `Actuator.PRODUCING_MODELS_KEY` can include empty or
  unknown contributions. A candidate list alone cannot prove use.
  [AbstractResourceContextualizer](../klab.core.services/src/main/java/org/integratedmodelling/klab/data/AbstractResourceContextualizer.java)
  is a starting point for successful local and remote adapter evidence. Extend adapter responses
  where the actual selected source, revision or quantity is unavailable.
- The [provenance contract](PROVENANCE.md) distinguishes scientific authorship from the caller.
  Keep `Activity.getCredits()` and its persisted integer field compatible. Do not copy the final
  ledger total onto every activity, change existing DTOs to carry price rules or reopen a twin
  to write back a charge. Expose a separate credit lookup by commit and optional activity.

### Counting rules

Use a transaction-owned accumulator. Collect completed logical executions in worker-local
partials and merge once per accepted result. A failed branch or discarded retry contributes
nothing. Freeze only the winning work at durable commit. Capture separate request, root,
cause and activity identifiers where applicable. Users can then distinguish one request
producing several commits from many unrelated requests.

| Case | Receipt and credit behavior |
| --- | --- |
| Successful root with no computation, including bookkeeping | Record one receipt with zero applicable lines and a reason. A pure read with no commit can appear separately as access. |
| Nested work, parallel partitions, multi-output model | Merge children once. Count a logical operation once across all outputs, sum disjoint work across successful partitions and exclude retries and overlap. Link multiple outputs to one line. |
| Rollback, cancellation, failure or no model | No charge for uncommitted work. Send a separate terminal attempt outcome for reliability reports. A durable no-model decision with no work still has a zero receipt. A later failure does not erase an earlier independent success. |
| Reuse, cache, federation | Record reuse and distinguish a cached delivery from a fresh read. Reusing an observation costs zero compute. Only the executing producer owns each unit. A remote adapter supplies evidence to the Runtime, and a replica never rebills imported history. |
| Simulation, automatic consequence, shared twin | Each independent success has a receipt and causal link. Preserve the initiating subject, actual actor and responsible account separately. Default to the initiating account for authorized continuations, flag automatic work and use an explicit system account for autonomous jobs. Never debit every participant or infer a payer from twin ownership. |

Bind the subject from the authenticated scope to an issuer-scoped stable ID. Keep the
authorization-time group snapshot or a resolvable immutable revision across retries and
delayed delivery. Record the server-identified application and version, when present.
Issue scoped pseudonymous identities for guests and anonymous sessions. Show their usage
separately from unique registered users. Missing attribution goes to an unresolved queue
with visible usage, never to an arbitrary user. No credentials or raw session tokens travel.

## Minimum producer contract

The [worked fixture](examples/statistics-credits.json) contains two example batches, a central
policy and expected totals. **Only one producer's batch crosses the wire.** Short keys in its
dictionaries are local to the batch. The fixture illustrates the semantics before choosing a
production codec.

| Scope | Required information and optional detail |
| --- | --- |
| Batch | Schema and meter versions, Hub issuer, enrolled producer ID and persistent database incarnation. Use dictionaries for repeated subjects, assets, observable IDs and supports. Schema 1 in the example implies meter 1. |
| Successful event | Kind, durable source ID, UTC commit timestamp, subject reference, request, context if applicable, and optional application, actor, parent event, elapsed time and zero-work reason. Keep identifiers opaque. |
| Observation occurrence | Local observation ID within its context, effect such as created, updated or reused, observable, and support reference. Preserve actual invocation support if different from the observation's declared extent. Include scenario, worldview revision and coverage when available. |
| Work line | Stable line ordinal, asset kind, canonical URN and revision or fingerprint, meter and integer quantity. Link to the affected observations or an output set. Add provider, operation, passes, duration and cache status where measured. Keep missing distinct from zero. |
| Auxiliary event | Attempt ID, outcome, duration and bounded reason code, or delivery ID, kind and bytes. Use separate namespaces and totals. No charge in 1.0. |
| Incident | Independent occurrence ID, signature reference, build, phase, severity, impact, UTC time and available causal links. Deduplicate transport retries and count every separate occurrence. |

For complete outcome statistics, record one terminal result per external request, including
requests that never commit. Piggyback it on a receipt only if the final outcome is known.
Otherwise spool it independently after the transaction ends, including after rollback.
Track open requests durably where possible and label orphaned attempts after restart as
unknown. Publish coverage by producer and period. Disable success-rate comparisons for
producers that supply only successful commits. A download is a delivery, even when it uses
an existing observation or report.

Aggregate only entries with identical accounting and reporting dimensions. Keep meaningful
order such as dependencies, canonicalize sets such as groups, and retain counts when collapsing
equivalent calls. Repeated observation tuples can use columns, runs and local indexes.
Never transmit the dataflow, raw cell values, complete graph, generated documents, template
contents, full user profile or stack traces.

### Geometry and the two time axes

Preserve the actual spatial and temporal support of **each observation**, including individual
objects and changes to existing observations. Keep the original encoded k.LAB geometry,
coordinate reference and axis order, grid origin, shape, resolution, mask or irregular support
where applicable, plus exact point, line or polygon data when the encoding alone loses detail.
Start with `Geometry.forTransport` and verify fidelity. Reuse an existing immutable serialization
during persistence. Hold a durable copy or pin immutable content until acknowledged, even for
short-lived twins. Never defer extraction to a lookup of a mutable observation.

Encode each distinct support once, identified by a digest over versioned canonical content.
The sender can omit previously acknowledged definitions within the same destination and
namespace. The receiver requests missing definitions in its batch response. Large unique
features need compressed, resumable chunks with verified digests. An exact boundary costs
space proportional to its complexity. An envelope or centroid alone cannot answer exact
intersection questions.

Statistics derives a spatially indexed map representation, simplified display levels and
time ranges. Preserve holes, multipart features, date-line crossings, instants, disjoint
periods, calendar steps and explicit nonspatial or atemporal cases. Flag invalid geometry for
repair and show the gap in coverage. Never silently substitute the whole context or the world.

- **When did users run the work?** Filter by UTC commit time. Keep receipt time separately
  to measure delivery delay. Use explicit report time zones and half-open intervals.
- **Which area and period did they analyze?** Filter by actual support and modeled time.
  Test precise intersection after index filtering. The example runs in December 2026 and
  studies January and February 2025.

Count matching observations once per requested grouping. For credits, select distinct matching
line IDs before summing. Shared lines and intersecting regions can appear in several buckets.
Label those views as overlapping and compute the overall total independently. Offer additive
allocation only where measured disjoint work or an explicit allocation rule supports it.
A map selection never changes the ledger.

## Delivery, reconciliation and recovery

`Runtime transaction → local outbox → compressed batch → Statistics inbox → credit ledger and query tables`

1. **Commit locally.** Store an immutable outbox record in the same native transaction as the
   domain change. Keep it outside context deletion, user graph queries, export, replication and
   ordinary context cleanup. Protect against administrative reset by draining or backing up
   pending records first. A failed native commit publishes nothing. If local capture cannot be
   made durable, fail that metered transaction explicitly. Alert and apply backpressure before
   disk exhaustion. An outage at Statistics alone never causes a remote wait during commit.
2. **Send after commit.** A background worker polls pending records and can wake on a callback.
   Lease records for bounded intervals. Batch by age and compressed size, retry with jitter and
   limit concurrent uploads. Start with a one-second flush or 256 KiB and tune against data.
   Use compressed JSON first. Compare a compact binary encoding on the same fixtures before
   adding codec complexity.
3. **Accept once.** Authenticate the producer against its Hub registration and allowed event
   kinds. Uniquely key the inbox on `(issuer, producer, databaseEpoch, kind, sourceId)`.
   Use the original identity through restart and replay. A clone creating new work gets a new
   incarnation with the original pending keys retained. Fence divergent restores before new
   writes. Physical commit IDs come from a shared asset sequence and may contain gaps.
4. **Acknowledge durable facts.** Validate limits, versions and dependencies per event. Compare
   a digest of canonical expanded facts, independent of dictionary order, compression and
   batching. Return accepted, identical duplicate, missing definition, retryable or quarantined
   per key. A conflicting payload under one key raises an incident. Retire local records only
   on durable acceptance or an identical duplicate. Isolate bad records without blocking later
   valid ones. Retain the key and digest through the full replay and accounting horizon.
   Reject replays older than that horizon unless explicitly reconciled.
5. **Process asynchronously.** In one database transaction write the rated lines, one original
   ledger result per source key and processing status. Enforce uniqueness in storage. Update
   rebuildable summaries idempotently and refresh affected periods on late arrival. Report
   accepted, rated and projected cutoffs separately. Missing evidence stays visible as pending,
   with a reason and a repair path. Do not equate an incomplete account with a zero balance.
6. **Prove completeness.** Keep producer manifests of event keys and digests by closed delivery
   batch, with counts and control totals per meter. Close windows only after in-flight work is
   accounted for. Exchange summaries, compare mismatches by key and replay from retained
   receipts. Audit independently against durable roots to detect omissions before enqueue.
   Reconcile accepted keys to rated, pending and quarantined outcomes and reconcile the
   ledger to exports. Monitor oldest unsent age, retries, disk headroom, lag, gaps and conflicts.
   Retain acknowledged archives through the backup recovery horizon and test restoring each
   side independently. An unrecoverable gap must be visible on affected statements.

Use one independently deployed service and a PostgreSQL/PostGIS database initially. Keep the
inbox key registry independent of time partitions. Partition large fact tables by event time.
Model observations, asset uses and line-to-output links separately, with indexed subject,
group revision, context, asset version, geometry and time dimensions. Maintain hourly and daily
summaries for common queries. Answer unusual combinations from facts. Add a separate analytical
store only if sustained query load justifies another copy.

## From measured work to credits

Use deterministic logical work as the initial measure. Elapsed time, hardware, parallelism and
cache behavior are useful for capacity planning and rate calibration. They should not change
the price of the same logical computation merely because a host was slower.

| Work | Initial meter | Avoid counting |
| --- | --- | --- |
| Gridded model | Actual active cell-steps evaluated per logical pass | Bounding-box area, masked-out cells, partition halos, a second time multiplier when time is already counted |
| Object, relationship or scalar operation | Members or relationships processed, or one completed scalar invocation | All candidates examined during resolution, or a full grid charge as well |
| Resource | Confirmed logical bytes delivered for a versioned resource, or a declared per-use meter for that resource class | Network retries, compression differences, both bytes and calls for the same delivery |
| Application | A factor on lines in its authenticated execution scope | An additional copy of the complete request cost |
| Report and report template | Pages rendered or one published render for a non-paginated format, with independent report and template factors | Rendering retries, reused model work, an extra template execution charge |

Define one base rate per unit and policy version. Every eligible line gets a subject factor,
one deployment factor, a direct asset factor and any applicable application or template factors. Each
distinct role applies once. An application-free request or an unmatched factor uses **1**.

`line credits = quantity / unit size × base credits × subject × deployment × asset × application × template`

- Select the published policy valid at the recorded success time. Keep the verified group
  snapshot from authorization. Flag clock discrepancies and missing history for review.
  Unknown meter versions are pending. A missing multiplier is a normal default.
- Resolve the general subject factor once from user override, highest-priority applicable
  group, then a general default or 1. Prefer the executing twin URL over an explicitly
  inheritable parent URL over the originating project URN. Apply the same user and group
  precedence within each target. For each asset prefer exact revision over generic URN, then user
  override over highest-priority group over asset default over 1. Group factors never stack.
  Require unique group priorities within a scope and reject overlapping ambiguous rules at
  publication. Show all matched and winning rules in the preview.
- Reject negative factors. Treat an explicit zero as a recorded waiver. Store quantities as
  integers and rates as exact decimals or ratios. Sum exact products and round once per event
  to six decimal places, half-even. Allocate residual microcredits deterministically by largest
  remainder then line ordinal so itemized totals agree.
- Store the source digest, subject, meter, policy version, rule IDs, inputs, rounding and
  resulting credits. A correction appends a linked reversal and replacement with actor and
  reason. Simulations use separate results. New policies are prospective. An optional allowance
  or grant is a separate account entry and never removes measured consumption.

### Worked statement

The [fixture](examples/statistics-credits.json) uses arbitrary rates for testing. User `u17`
belongs to two groups. Research wins at 0.75. The application factor is 1.2. The user's
resource override of 0.5 replaces the usual 2 for that resource.

| Durable success | Calculation | Credits |
| --- | --- | ---: |
| Runtime 701, model | 200 × 100 cells × 2 months ÷ 1,000 × 1.5 × 1.2 × 0.75 | 54.0 |
| Runtime 701, resource | 2 MiB ÷ 1 MiB × 0.5 × 1.2 × 0.75 | 0.9 |
| Runtime 718, reuse | No new computation or delivery | 0.0 |
| Reporting render-1 | 4 pages × report 2 × template 1.5 × 0.75 | 9.0 |
| **Total** | **Two Runtime commits and one report publication** | **63.9** |

The Reporting service will issue its own `reportPublished` receipt atomically with successful
publication. Identify the logical report and its revision independently of the generated
artifact or render ID. Bind the exact template version used. Reference input observation
versions by origin and commit for lineage and authorized area filters. Handle out-of-order
links without replaying another producer's charge. An intentional new render has a new
operation ID. Retrieving the existing artifact records a download only. An unsuccessful render
does not undo a successful Runtime commit made to supply it. Internal Statistics queries,
exports and policy simulations must never recursively generate usage charges.

### Possible commercial use

Treat the 1.0 figures as evidence for evaluating a future pricing model. Compare credit totals
with measured resource consumption by workload family and provider. Test for unstable costs
under changes of resolution, implementation, caching and scheduling. Include an explicit review
of automatically triggered work and third-party resource terms.

Before monetary use, require an eligible commercial account, trustworthy metering, agreed units,
effective-dated agreements, a price per credit, currency, allowances, settlement rules and a
dispute process. A registered self-hosted Runtime can report usage but its identity alone cannot
verify the quantities. Separate trusted and self-reported usage. Close periods only after
reconciliation, retain the exact credit and pricing versions, and post later adjustments
separately. Never retroactively monetize shadow entries. Real-time spending limits would need
a separate reservation and release protocol because collection follows success.

## Service, UI and administrator CLI

Expose one versioned API from a Hub-advertised endpoint with a private deployment override.
Keep it outside the four core observation services' startup and resolution dependencies.
Keep the producer contract small and versioned separately from dashboard and CLI DTOs.

| Proposed route under `/v1` | Use |
| --- | --- |
| `POST /usage/batches`, `POST /usage/reconcile` | Producer-only ingestion and reconciliation |
| `POST /queries`, `POST /exports` | Typed dimensions, measures, filters, sorting, top N, pagination, asynchronous CSV or JSON |
| `GET /tiles/{z}/{x}/{y}` | Authorized map tiles for a saved query and snapshot |
| `GET /accounts/{id}/statement`, `GET /events/{key}/credits` | Totals, adjustments and per-line explanations |
| `POST /policies`, `POST /policies/{id}/simulate`, `POST /policies/{id}/publish` | Draft, compare, validate and publish effective-dated rates and factors with audit history |
| `GET /producers/status` | Coverage, outstanding records and last reconciled cutoffs |

**Explorer.** Let administrators combine ordered dimensions such as month → group → user →
application → model, with include/exclude filters for Runtime, provider, context, observable,
scenario, outcome, operation, resource, report and template. Measure distinct users, requests,
contexts, observations, commits, executions, downloads, bytes, computed units, coverage,
duration distributions and credits. Display the counting unit, time zone, freshness, missing
data and applied filters in every export. Count attempts separately for success rates.
Treat membership in several groups as overlapping unless grouped by the single winning rule.

**Map and time.** Link a map, time histogram and accessible table. Allow area selection,
modeled-period brushing, execution-date comparison, saved views and drill-down from a region
to authorized observations and credit lines. Default to aggregated tiles. Provide an explicit
permission for precise geometry and user-level attribution. Apply the same restrictions to
exports, caches, tiles and direct API calls. Keep public views coarse with small-group
suppression and limited filter combinations. Agree retention separately for identities, raw
footprints, audit evidence and summaries before enabling production collection. Display when
detail has expired.

**Credit administration.** Give policy editors searchable versioned asset selectors, a
user/group override matrix, priority and validity controls, and a before/after comparison
over historical usage. Require a recorded publication decision. Separate producer, analyst,
precise-location reader, policy editor, publisher and account owner permissions. Record
administrative changes and sensitive data access. Ordinary users see their own statements.

**CLI.** Add a `stats` command group to `klab.cli`. Use the same authorization and query
contract as the explorer. Suggested administrator examples follow.

```text
stats status --runtime runtime-a
stats usage --from 2026-12-01 --to 2027-01-01 --by month,group,model --top 20
stats usage --area basin.geojson --analyzed-from 2025-01-01 --analyzed-to 2025-03-01 --json
stats credits --user u17 --month 2026-12 --explain
stats report --by reportTemplate,report --measure credits --format csv
```

### Hub migration

The Hub owns identity, enrollment and group history. Statistics owns usage and credit policy.
Registration counts cannot be inferred from active users. Feed registration facts separately
from the Hub, starting with a reconciled historical snapshot and continuing with idempotent
changes. Use a configured Hub-to-Statistics connection and preserve the caller's access scope.

| Existing surface | Migration and improvement |
| --- | --- |
| `HubStatsController`, `/api/v2/userStats` | Preserve monthly, yearly and cumulative registrations. Show active users alongside registrations with independent definitions. |
| `StatsNodeController`, `/api/v2/stats/output` | Replace first-online `stats` adapter selection with a compatibility translator. Cover the legacy asset, top assets, outcome counts and aggregates, context counts, requests per user, time range and queries-per-period modes. Preserve the old context-based `requests_per_user` definition under its legacy name and label actual requests separately. |
| Observation map in the bundled portal | The packaged JavaScript calls a fixed `/public/stats/geojson/events` URL with polygons. Change the source in `k.hub.frontend` and repackage the Hub. Route the map through the configured service with scoped tiles, both time filters and a table alternative. |

Import legacy contexts, queries and assets into a tagged historical dataset only where available.
Retain known precision and gaps. Never invent commit IDs, group histories, exact observation
shapes or billable credits. Set a cutover by producer and period to avoid overlapping counts.
Compare representative legacy responses and new results side by side, including empty periods,
role restrictions and unavailable providers. Keep a per-page fallback during the transition.

## Verification and release criteria

Use the [retained baseline](STATISTICS_STAGE_0.md#retained-baseline) and
[Stage 1 checks](STATISTICS_STAGE_1.md#check-the-pilot) when extending the Runtime.
Repeat the following measurements against the same versions and workload.

- **Work frequency.** One local append per durable root, zero synchronous Statistics requests,
  zero extra Reasoner, Resolver, catalog or identity requests. Count meter merges per logical
  output batch and encoded supports per distinct geometry. No per-cell, candidate-port or
  per-member network calls. When disabled, skip all usage-only collection and serialization.
- **Reference comparison.** Follow [resolution profiling](RESOLUTION_PROFILING.md#checking-changes-for-regressions).
  Use the fixed 13-member run, verify the geometry digest and four assertions, and compare
  the documented 55 characterizations, 69 `NO_MODEL` jobs, one resolved job and 440 mapping
  calls. Retain a fresh baseline, then measure disabled, enabled and offline delivery. Exclude
  one warm-up and report the median and range of three fresh-context trials against both
  the predecessor and known-good build. Investigate a reproduced increase over 15% and every
  unexplained increase in deterministic work. Run the broader VXII suite before rollout.
- **Transport.** Count requests, uncompressed and compressed bytes, graph writes, append
  latency, commit latency, sender throughput and backlog recovery. For scale only, compact
  sorted JSON and gzip level 6 on the example give 1,011 → 510 bytes for the two Runtime
  events together and 485 → 318 for Reporting, excluding HTTP, policy and expected results.
  Repeat with thousands of shared and unique member supports, complex polygons and long
  simulations. Verify that payload grows with new facts and geometry complexity.
- **Correctness.** Extend `DigitalTwinCommitTest` and graph integration tests alongside
  `ContextEventJournalTest`. Cover concurrent roots, cancellation, rollback, nested success
  followed by parent failure, post-commit callback failure, out-of-order delivery, duplicate
  batches, changed payload under one key, policy boundaries, delayed groups, missing support,
  disaster recovery and independent replay of reports. Check reconstruction from receipts
  without consulting a live twin.
- **First milestone.** Demonstrate a single successful observation while Statistics is offline,
  dispose of its context, restart the Runtime, reconnect and replay twice. The administrator
  must find exactly one receipt, the correct geometry and modeled interval, and ultimately one
  explained credit result. Repeat with a rollback and verify zero charge. This vertical test
  should precede investment in dashboard breadth or choosing production rates.
