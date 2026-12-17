# Operating Stage 1 of Statistics and Credits

[Design](STATISTICS_AND_CREDITS.md) · [Meter and incident contract](STATISTICS_STAGE_0.md)

**Upgrade notice.** The current Runtime sends [Stage 2 measurements](STATISTICS_STAGE_2.md)
when Statistics is enabled. Upgrade Statistics first. Review precise geometry, subject and
group access before starting an upgraded producer. The following describes the earlier pilot.

Stage 1 was an opt-in **header-only** pilot. Each successful root records a durable fact. Each
unexpected failure covered below produces an independent incident. No quantities, geometries,
tariffs, balances or invoices are inferred from the number of receipts. Counts are suitable
for reconciling delivery and checking which installations and projects contributed work.

## Run the service

Build with Java 21 from this checkout.

```powershell
.\mvnw.cmd -pl klab.services.statistics -am "-Dtest=StatisticsServerTest" "-Dsurefire.failIfNoSpecifiedTests=false" package
```

Set these variables in the Statistics process before launching the JAR.

| Name | Value |
| --- | --- |
| `KLAB_STATS_JDBC` | PostgreSQL JDBC URL for a dedicated Statistics database, for example `jdbc:postgresql://127.0.0.1:5432/klab_statistics` |
| `KLAB_STATS_DB_USER`, `KLAB_STATS_DB_PASSWORD` | Database principal with table and index creation privileges on its private schema, and its password |
| `KLAB_STATS_PORT` | Loopback port, default 8290 |
| `KLAB_STATS_ISSUER` | Stable identifier for this Hub, for example `hub-local`. Use the same identifier at each producer. |
| `KLAB_STATS_REGISTRY` | Absolute path to a private Java properties file mapping lowercase SHA-256 token hashes to Runtime service IDs or `admin` |

Assign each certified Runtime a different high-entropy, opaque bearer secret. Verify its
service ID against the Hub inventory before enrollment. Use a separate admin secret.
The registry contains one `<sha256-hex>=<serviceId>` or `<sha256-hex>=admin` entry per line.
Hash the UTF-8 bytes of the exact token without the Bearer prefix or newline. Supply raw
secrets through the appropriate service manager. Rotate with overlapping registry entries
and restart Statistics to reload. This pilot uses explicit enrollment. It does not introspect
Hub tokens or accept ordinary Hub user credentials.

With the registry and environment in place, start the standalone service.

```powershell
java -jar klab.services.statistics/target/klab.services.statistics-1.0.0-SNAPSHOT.jar
```

The listener binds to `127.0.0.1`. For a remote Runtime terminate HTTPS at the adjacent
reverse proxy, route only the desired paths, forward the authorization header, set request
timeouts and disable request-body and secret logging. No public incident or identity endpoint
is exposed. Run `GET /health` to verify the listener and an authenticated status query to
verify database access. Back up PostgreSQL and the registry independently of the Hub.

## Enable a Runtime

Set `KLAB_STATS_URL` to the HTTPS origin of Statistics, or `http://127.0.0.1:8290` for
co-located testing. Use an origin without a path. Supply `KLAB_STATS_TOKEN` and
`KLAB_STATS_ISSUER` as above. Set `KLAB_STATS_BUILD` to a release identifier or commit
hash for incident triage. The Runtime uses its own service ID and advertised URL. Restart
it to enable collection. Missing required settings on an enabled installation fail startup.
With the URL unset the Runtime starts no worker, creates no statistics indexes, collects
no new events and leaves any backlog intact. The four core services have no discovery or
startup dependency on the network availability of Statistics.

### What gets attributed

The [wire records](../klab.core.api/src/main/java/org/integratedmodelling/klab/api/services/runtime/objects/UsageProtocol.java)
identify the issuer, Runtime and persistent graph incarnation once per batch.
Each event includes its own executing twin URL, server timestamp in epoch milliseconds and
operation. A commit carries the root ID and a provisional issuer-scoped hash of the username,
or a per-twin anonymous pseudonym. The Runtime never transmits `Identity.getId()`, which
can contain an authentication token. Missing subjects stay null. These provisional values
are restricted data. Do not treat them as commercial account keys or as unique anonymous
people. Stage 2 must add authorization snapshots and explicit responsible-account evidence.

| Deployment | Twin dimensions retained on each fact |
| --- | --- |
| Ordinary context | The Runtime's `/dt/{contextId}` URL. Project, template and parent are absent. |
| Direct project | The individual URL plus the admitted project's URN and revision. |
| Template base | Its own `/dt/{baseId}` identity and origin project, including initialization commits. A private base identifier need not be a browsable public link. |
| Launched instance | Its own URL, origin project and revision, template ID and parent URL when inherited. |

The Runtime reads `TwinDeployment.Source` at creation or from persisted `deploymentSource` on
reopen. It builds URL and project dimensions once per bound graph. It does not fetch manifests,
walk ancestors or query Resources at commit. A dependency URN, namespace constraint, user
supplied display title or Git URL cannot replace the originating project. A child excludes
the parent's prior computations. Effective recomputation in that child belongs to the child.
The currently supported hierarchy has a template base and its direct instances. The
`hierarchy` grouping uses the parent URL if present and otherwise the executing URL.
Future multi-generation deployments would need a persisted ancestor path. A change to the
Runtime's public base URL changes the URL dimension for future receipts. Preserve routing
aliases during migrations.

For subsequent credit assessment retain the direct URL and the origin URN as separate rule
selectors. Apply **one** deployment factor per work line, preferring the exact executing
URL, then a matching explicitly inheritable parent rule, then the origin project and finally
1. Within each scope apply the stage 0 user/group precedence. The [Stage 3 ledger](STATISTICS_STAGE_3.md)
implements this selection and adds editor and publisher credentials to the registry.
Parent rollups never generate charges.

## Ingestion and operator checks

Both POST endpoints require the producer token. They accept JSON or gzip JSON, at most
64 events and 1 MiB before and after decompression. Version 1 accepts only `COMMIT` and
`INCIDENT`. A typical batch has the following form.

```json
{
  "version": 1,
  "source": {"issuer":"hub-local","runtime":"rt1","epoch":"db1"},
  "events": [{
    "kind":"COMMIT","id":"702","at":1797500000000,"operation":"SUBMISSION",
    "subject":null,"fault":null,
    "twin":{"url":"https://runtime.example/dt/visitor","project":"im.water",
            "revision":"r7","template":"water-template","parentUrl":"https://runtime.example/dt/base"}
  }]
}
```

- `POST /v1/usage/batches` returns the source, version and ordered per-item acknowledgements.
  `ACCEPTED` means PostgreSQL committed the fact. `DUPLICATE` means the same immutable
  fact is present. The primary key is issuer, Runtime, epoch, kind and source ID. A changed
  digest under the same key yields `CONFLICT` without overwriting history. Validation failures
  yield `INVALID`. An unsupported envelope or malformed JSON rejects the request. Retry
  transport failures, missing responses and `RETRY`. Verify every returned item and digest.
- `POST /v1/usage/reconcile` uses the same source and version with `items` copied from
  acknowledgement items, each containing `kind`, `id` and `digest`. A `MISSING` result
  requests a replay. Reconciliation never inserts a fact.
- `GET /v1/producers/status` requires the admin token. It returns counts of successful
  commits and incidents separately, last reception times, and a truncation flag at 1,000
  groups. Use `by=producer` (default), `by=twin`, `by=project` or `by=hierarchy`.
  Filter by exact `project` and/or URL-encoded `twin`. Add `descendants=true` to include
  direct children of the selected URL. Rows with a null project are ordinary contexts.

For example, the following lists individual twins under a particular parent in one project.

```powershell
$headers = @{ Authorization = "Bearer $env:KLAB_STATS_ADMIN_TOKEN" }
$parent = [uri]::EscapeDataString("https://runtime.example/dt/base")
Invoke-RestMethod "$env:KLAB_STATS_URL/v1/producers/status?by=twin&project=im.water&twin=$parent&descendants=true" -Headers $headers
```

## Durability and recovery

The native graph transaction appends an unattached `UsageReceipt` node after preparing
the scientific writes, before native commit. A local append failure prevents the commit.
Intermediate successes, rollback, read-only reuse and unchanged perception do not create
rows. Effective direct perception and agent-promotion edits outside a domain root have
their own operation IDs. Graph cleanup excludes producer and receipt labels. Neither
service-controlled context disposal nor a cold restart needs the old twin to send a receipt.

Each driver owner runs a background sender. It leases pending rows for 60 seconds,
compresses batches, verifies source and acknowledgements, and backs off with jitter on
failure. Retained rows become eligible for manifest checks after an hour. Retain acknowledged
receipts for 30 days and remove only after a matching check. Delivery is at least once.
A missing acknowledgement is safe to retry. Check the producer while investigating an outage.

```cypher
MATCH (r:UsageReceipt)
RETURN r.owner, r.state, r.result, count(*) AS records, min(r.due) AS earliestDueMs
```

Inspect `pending`, `retained` and `quarantine` counts and monitor graph and journal disk
headroom. Never clear a discrepancy by editing a fact in place. Resolve identity or schema
problems first. Requeue a verified unchanged quarantined receipt by its exact owner and
source key, setting state to `pending` and due to 0. A conflict with an accepted different
payload requires independent investigation. Back up the entire graph, including producer
epochs and outbox records. A clone or divergent restore must not write under an existing
producer incarnation. Fence the original writer, drain or reconcile retained keys, and
provision a distinct Runtime identity for new independent work. Recovery beyond the retention
window requires an independent archive. This pilot reconciles recorded keys and cannot
reconstruct a source event never captured or recover two lost copies.

### Independent incident journal

The Runtime stores forced, atomically renamed JSON files below its configuration directory
at `statistics/<epoch>/{pending,retained,quarantine}`. Protect this path as service data.
On restart the journal recovers complete temporary files left before the rename and
quarantines unreadable files. Check quarantine after any unclean shutdown.
Committed facts and incident files have independent acknowledgement and retry state.
A graph rollback cannot erase a diagnostic. Restore the directory together with the
corresponding graph incarnation. The sender checks retained incident keys hourly and
expires confirmed files after 30 days. When the journal has less than 64 MiB free, the
pilot reports dropped diagnostics in the local service log. An incident write failure
does not invalidate the scientific result.

Capture covers transaction close errors, selected unexpected execution exceptions,
activation, publication, consequence scheduling and membership propagation errors. It
keeps the operation, phase, code, build, exception class, up to eight application frames,
fingerprint and a confirmed commit link where available. No raw messages or stack dumps
are sent. An injected cancellation alone is excluded. Generic uncaught-task coverage,
typed adapter notifications and billing remain future work. The
[Stage 4 incident explorer](STATISTICS_STAGE_4.md) uses the recorded evidence.

## Check the pilot

```powershell
$tests = 'RuntimeStatisticsTest,UsageCommitBoundaryTest,StatisticsServerTest,UsageReferenceWorkloadTest,ProjectTwinDeploymentTest,DigitalTwinCommitTest,DirectTransactionCycleTest,ContextEventJournalTest'
.\mvnw.cmd -o -pl klab.services.runtime,klab.services.statistics -am "-Dtest=$tests" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dklab.profile.usage=true" test
```

The deployment integration tests need the existing Spatial plugin in
`support/klab.support.graphdb/plugins`. Run one reactor build at a time. The deployment
test forks JVMs that load the reactor output during execution. Rebuilding the API directory
while they run can remove classes in use.

December 17 local checks on Windows and Java 21 used the following workloads.

| Check | Result |
| --- | --- |
| Native transaction, 12 simulation roots | Disabled 0 appends, enabled 12. Both 0 synchronous Statistics requests. Batches measured 3,600 bytes in JSON, 411–417 bytes compressed, excluding HTTP headers. |
| Native rollback, loss of acknowledgement, restart, context removal, expired lease, deleted receiver copy | Rollback left zero receipts. One committed key and two independent incident keys survived disposal. Retry deduplicated and a missing retained receipt was sent again. Conflicts entered quarantine. |
| Service HTTP tests with a file-backed SQL database | Authentication, role separation, producer mismatch, sizes, mixed acknowledgements, reopening, filtering and parent rollup exercised. |
| Packaged JAR against disposable PostgreSQL 12 | Parent and child both accepted, both duplicate on replay. Filtering by project and grouping by hierarchy returned one row with two commits. |
| Stage 0 monthly scheduler fixture | Every trial kept 12 roots, 36 cell-steps and 13 numeric states. This fixture uses a simulated graph and measures the disabled path. |

With the [Stage 0 timing method](STATISTICS_STAGE_0.md#retained-baseline) the initial
candidate median was 6.135 s (4.812–7.373) against the retained 5.189 s. An isolated
reference/candidate/reference repeat used the same fixture and runner, with the original
four Runtime source files compiled from `e6b64fdcd` and the candidate on the same classpath.
Warm medians were 7.166 s (2.059–7.302), 7.141 s (2.940–7.615) and 5.668 s (2.067–6.954).
Storage variance remains large. There is no deterministic increase in scheduler work.
Use native deployment trials to size enabled latency before rollout. The measured extra
write per root is the atomic record required for recovery. No new Reasoner, Resolver, Hub
or catalog lookups occur in the commit path.
