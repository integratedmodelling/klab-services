# Stage 2 · Measured usage in k.LAB

[Roadmap](STATISTICS_AND_CREDITS.md) · [Units and attribution](STATISTICS_STAGE_0.md) · [Setup and recovery](STATISTICS_STAGE_1.md)

## Rollout

Upgrade the standalone Statistics service before the Runtimes. It creates the projection
tables in its PostgreSQL schema at startup. Existing Stage 1 headers, incident files,
digests and reconciliation keys remain valid. Historical headers cannot supply measured
quantities. Avoid rolling a producer back with measured files or outbox rows pending.

The existing `KLAB_STATS_URL` switch now enables collection of **precise geometry and effective
memberships**. Review authorization, database access, filesystem protections, retention and
backups before enabling it. This pilot requires an operator-managed registry and retention
policy. Clear the URL to disable new collection and pause delivery. A disconnected Statistics
service does not prevent local commits. Provision disk for the backlog and alert on quarantine.
As in Stage 1 a single event beyond the 1 MiB batch limit needs operator intervention. Batches
of smaller events split automatically. No geometry is simplified to fit the limit.

## Where the measurements come from

The enabled Runtime creates one [collector](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/UsageCollector.java)
at root transaction admission. Children share it. The compiled dataflow stages a work line
only after successful execution. Keep output references until graph storage has assigned
durable IDs. Freeze the evidence in the same graph transaction as the root receipt.
Rollback discards all staged lines. A failed post-commit callback leaves the measurement
intact. Read-only reuse has no work receipt. A write with no recorded execution carries
an empty reason. Never assume a Stage 1 header or a measurement gap means zero usage.

| Execution | Evidence and units |
| --- | --- |
| Initialization, numeric assignments and temporal outputs | One `cellStep` per evaluated location per invocation. Use the first output's accepted writer counts, excluding masked jumps. A second output adds an output link. A completed distributed grid plan uses its accepted partition lengths. |
| Classification and characterization | One `memberStep` per actual invocation. Existing classifications and invocation-cache hits add none. A collective count uses the distinct consumed member count. |
| Instantiation and connection | Generated output counts supply `memberStep` or `relationshipStep`. Relationship identity canonicalization belongs to the producer. |
| Whole operations and inline procedures | One `scalarCall` each. |
| Local and remote adapters | One `resourceUse` per successful logical object delivery. Fixed-width numeric deliveries use `deliveredByte` from accepted sample counts and the bound consumer type width. The Runtime owns the line. Repeated resource evidence from several shards collapses within that invocation. |

Elapsed milliseconds use the monotonic clock. Never sum them to derive request latency.
Work records link the admitted model URN and source hash, final resource URN, version and
provider when supplied, or a single identifiable function. Request parameters and fragments
are excluded from resource identifiers. Attribution uses execution evidence already available
locally. There are no additional Reasoner, Resources, Hub or catalog requests. No observation
values are scanned to measure work. The native mask cursor accumulates skipped distances on
the existing seek path. A partial or unprovable writer count leaves a missing quantity.

A single invocation can have more than one asset. Keep the quantity once and mark ambiguous
ownership among several models or resources with `allocation`. Other gaps include missing
identity, groups, support, quantity, revision and output identity. Use the source payload to
audit the exact evidence. The [Stage 3 ledger](STATISTICS_STAGE_3.md) calculates shadow
credits and records corrections. Commercial pricing and delegated billing remain future work.
The wire roles reserve applications, reports and templates for
verified application and publication evidence. The Runtime does not infer them from URLs.
There is no general adapter cache-disposition or per-source mosaic allocation contract yet.

## Attribution and time

* A named subject uses a SHA-256 pseudonym scoped by Statistics issuer, authenticated
  issuer and username. This extends the Stage 1 username key. It is provisional until the
  Hub supplies an immutable account ID. Identity tokens and email addresses have no role.
  Anonymous callers and the conventional guest login have distinct twin-scoped keys.
* Capture the effective request's group IDs, falling back to names when credentials supply
  names only. Sort and deduplicate them. An unknown set and an authorized empty set are
  distinct. A group is a reporting dimension. It does not create another owner.
* Store the initiating snapshot on newly persisted native activities, outside the activity
  metadata returned to clients. Scheduled process activation and consequence triggers
  recover it by a context-scoped activity ID in the local transaction. The actor is then
  the Runtime. Missing activation evidence leaves automatic work unattributed. It must
  never default to whoever opened the twin. This lookup grants no execution privileges.
* Each receipt retains the executing DT URL, parent URL, project URN, project revision and
  template when present. Hierarchy means one base plus its direct instances. Shared data
  from an ancestor incur no additional work until an instance recomputes something.
* Observation versions are keyed by receipt and observation ID. Each references a native
  geometry string in the event dictionary. Work links to its own execution support and
  actual modeled interval or instant. Modeled month boundaries come from the scheduler.
  Keep them separate from the UTC success and receipt times.

## Statistics database and API

[UsageProtocol](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/UsageProtocol.java)
extends the v1 envelope with optional versioned measurement evidence. Quantity is decimal
text on the wire. The framed replay digest covers the new fields. Validate identifiers,
output and support references, uniqueness, time ordering and integer bounds before storage.
One SQL transaction inserts the inbox and all projections for an event. An acknowledgement
is issued only after commit. A conflicting replay cannot change the first accepted event.

Use `usage_inbox.digest` to join `usage_measurement`, `usage_membership`, `usage_observation`,
`usage_work` and `usage_sample` on `receipt`. Work has an ordinal shared with `usage_asset`
and `usage_output`. The issuer-scoped `usage_geometry` dictionary retains native text.
`usage_bounds` indexes unambiguous explicit native bounding boxes with a declared projection.
Opaque, wrapped or shape-only supports remain available by geometry key. The envelope
filter is approximate. No reprojection, polygon intersection or area weighting is implied.

With a separate administrator bearer credential, request measured totals as follows.

```powershell
$headers = @{ Authorization = "Bearer $env:KLAB_STATS_ADMIN_TOKEN" }
$parent = [uri]::EscapeDataString("https://runtime.example/dt/base")
$filter = "by=twin&project=im.water&twin=$parent&descendants=true&group=research"
Invoke-RestMethod "$env:KLAB_STATS_URL/v1/usage/totals?$filter" -Headers $headers
```

Group `by` project (default), twin, hierarchy, user, group, asset or geometry. Filters include
`user`, `group`, `asset`, `project`, `twin`, `descendants`, `geometry`, modeled `from` and `to`
(epoch milliseconds, half-open), and `bbox=west,south,east,north&crs=EPSG:4326` in the
specified native CRS. Rows separate meters and report known quantity, contributions, unknown
quantities and lines on incomplete receipts. At most 1,000 groups are returned with a truncation
flag. A membership or asset filter selects matching lines once. Grouping by group or asset
places each line in every applicable category, so those rows are non-additive. The operator
status endpoint still counts successful roots and incidents, including those without work.

Top-level local submissions record `ATTEMPT` outcomes, including empty results, cancellation
and failures. Observation HTTP exports record `DOWNLOAD` with elapsed time and bytes copied
on successful completion. These use the independent diagnostic journal. Neither contributes
to usage totals. They are terminal samples of these entry points, without global correlation
of retries, interrupted attempts or a guarantee of remote receipt. Existing incident capture
continues independently. Generic uncaught-task and typed adapter-notification capture remain
open. Precise geometry and raw diagnostics are never included in the totals response.

## Verification

Run the following from the repository root with Java 21.

```powershell
$cases = 'UsageCollectorTest,SpatialCoverageTest,UsageReferenceWorkloadTest,NativeConstantInitializationTest,TemporalProcessIntegrationTest,ClassificationMemberResultTest,ShardExecutionIntegrationTest,UsageCommitBoundaryTest,DigitalTwinCommitTest,DirectTransactionCycleTest,RuntimeStatisticsTest,ContextEventJournalTest,StatisticsServerTest'
.\mvnw.cmd -o -pl klab.services.runtime.server,klab.services.statistics -am "-Dtest=$cases" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dklab.profile.usage=true" test
python tools/validation/usage-v1/check.py
```

The profiling switch writes a synthetic measured batch to
`klab.services.runtime/target/usage-bench/monthly.json`. Its group, issuer, deployment and
user are fixture values. The scheduler, execution, storage and measurements are real. Use
`-Dklab.profile.usage.disabled=true` to repeat without the collector in that fixture.
The Python contract checker is independent of these production-path tests.

### Local results, 17 December 2026

Windows and Java 21, using the [reference method](STATISTICS_STAGE_0.md#retained-baseline).
The Runtime reactor passed 84 focused tests and compiled the HTTP server. The final masked
writer changes were compiled separately against the reactor outputs. The 19 targeted
Runtime checks, nine resource and mask checks and three Statistics HTTP tests passed.
A million advancing reads in the masked interior allocation test reported zero bytes
allocated. Across three masks, three traversals and five primitive types the counted
locations matched the independently tested cell centres.

| Scheduler series | Warm median | Range | Roots / cell-steps / stored states |
| --- | ---: | ---: | ---: |
| Retained Stage 0 baseline | 5.189 s | 1.338–7.281 s | 12 / 36 / 13 |
| Stage 1 candidate | 7.141 s | 2.940–7.615 s | 12 / 36 / 13 |
| Stage 2 collector disabled | 4.814 s | 3.771–7.972 s | 12 / 36 / 13 |
| Stage 2 collector enabled | 3.445 s | 2.471–7.964 s | 12 / 36 / 13 |

In a separate concurrent run the enabled median reached 10.398 s during overlapping database
tests. The paired isolated runs above show no reproducible increase. Do not infer a speedup
or production latency from the simulated graph close. The embedded graph test retained
0 → 12 outbox appends and zero synchronous Statistics requests. The monthly batch had
12 lines, one geometry per receipt shared by both observations and the work line, 13,854
JSON bytes and 970–978 gzip bytes. Transport sizes exclude HTTP framing.

The packaged JAR on a disposable PostgreSQL 12 instance accepted all 12 measured fixture
receipts and identified 12 duplicates on replay. Filtering by project `water` and group
`research` returned 36 cell-steps in one hierarchy. February 2014 returned 3 on the child.
The fixture uses an unversioned function so all 12 quantities were known and all 12 lines
flagged incomplete. The full deployed VXII and remote-provider comparisons remain rollout
checks.
