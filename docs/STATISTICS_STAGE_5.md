# Stage 5 · Hub statistics

The Hub supplies account information and authenticates portal requests. Statistics owns the
usage inbox, credit ledger and report engine. No new call runs during observation, commit,
account creation or login. The migration is opt-in. The existing Statistics administration
site retains cost policy editing, precise geometry and incident investigation under their
respective roles.

## Connect a private Hub

1. Configure the [Statistics service](STATISTICS_STAGE_1.md) for a single issuer and its
   producers. Keep the service on loopback or behind a private TLS proxy. Generate a new
   high-entropy secret and add its lowercase SHA-256 digest to `KLAB_STATS_REGISTRY` as
   `<sha256-hex>=hub/portal`. Restart Statistics. Keep the raw value only on the Hub.
   The bridge credential can assert administrator scope and replace registration counts.
   Never reuse a Runtime, operator or browser credential.
2. Set the following Spring properties in the standalone `klab-hub` installation. The URL
   names the service root, without `/v1`. Set the two issuer values exactly as used for
   named subjects by RuntimeStatistics. Use an external secret store for the token.

```yaml
hub:
  statistics:
    url: https://statistics.internal.example
    token: ${HUB_STATISTICS_TOKEN}
    issuer: ${KLAB_STATS_ISSUER}
    credential-issuer: ${KLAB_AUTHENTICATED_ISSUER}
    registrations: true
    usage: true
    map: true
    sync-seconds: 900
```

3. Restart the Hub. With a configured URL the three switches default to true. For a phased
   migration start with registrations alone, then enable usage and the map separately.
   A blank URL disables all three. Plain HTTP is accepted only for loopback.
   Check the returned flags from the authenticated Hub at `GET /api/v2/stats/pages`.
   Confirm the snapshot time and number of undated accounts on **Statistics → People**.
4. Use the portal source in [k.hub.frontend](https://github.com/integratedmodelling/k.hub.frontend).
   The Stage 5 build extends the matching Hub portal revision `86c278e`. Rebuild its Quasar
   SPA and package the entire `dist/ui` tree into the Hub's `src/main/resources/static/ui`,
   removing stale fingerprinted assets. Verify the JAR entries under
   `BOOT-INF/classes/static/ui/`. The frontend receives only its existing Hub base URL.

## Read and compare the pages

All paths below are relative to the Hub context, normally `/hub`. The current portal routes
are preserved. The pages and new report endpoints require Hub administrator or system
authority. The legacy output endpoint also accepts authenticated users with account scope.

| Page | API | What to compare |
| --- | --- | --- |
| `/ui/stats/userStats` | `GET /api/v2/userStats?groupBy=month` | Monthly or yearly registrations and distinct named accounts with a successful commit. `monthAccumulation` and `yearAccumulation` count active accounts once since collection began. Export respects the displayed interval. |
| `/ui/stats/queries` | `POST /api/v2/stats/reports` | [Stage 4 query JSON](STATISTICS_STAGE_4.md#interpret-totals), including ordered dimensions, exact include and exclude lists, execution time and modeled intervals. Select a group for its receipts, save the normalized query or send it again with `?export=true` to export the full CSV. Reuse its cutoff for comparison. |
| `/ui/stats/observationMap` | `POST /api/v2/stats/reports?map=true` | Committed observation support in 10° cells, with time filters, a table and receipt drill-down. Missing locations remain visible in the table. Cells can overlap in work and credits. Use the union total. The map uses no public events feed. Optional OpenStreetMap tiles reveal the requested viewport to that provider. |

The switches select page providers. Both report routes use the same administrator scope.
They never grant native geometry, polygon filters, incident data or credit management.
Credits remain provisional. Reports show pending or queued work separately.

### Registration reconciliation

The Hub schedules one MongoDB aggregation on application readiness and after each configured
delay (minimum 30 seconds, zero disables automatic sync). Administrators can use
`POST /api/v2/stats/registrations` or **Sync registrations** to refresh manually. Each sync
sends only the UTC capture time in milliseconds, a complete histogram of current accounts
by registration month, and the number lacking dates. The Hub checks the accepted totals.
The latest snapshot replaces prior counts including corrections and deletions. This is
history of the accounts still present, not a reconstruction of every past signup.

The series uses calendar months or years, including quiet periods. Undated accounts are
excluded from the series. The headers `X-Registration-Snapshot` and
`X-Undated-Registrations` show freshness and omissions. Active accounts come independently
from committed usage. No sign-in, membership history or account details are inferred.
A failed sync leaves the last accepted snapshot intact. Before the first success the
People page offers a retry. Registration changes never create ledger entries.

### Compatibility and scope

`GET /api/v2/stats/output` accepts existing query parameters. `from` is inclusive and
`to` exclusive in epoch milliseconds, zero means unbounded. Resolution times are seconds.
Use `top` from 1 to 1,000 for ranked groups. Restrict large requests with date bounds.

| Mode | Population in the new service |
| --- | --- |
| `asset`, `asset_name_group_count` | Asset references in measured committed work and elapsed work time. Multiple assets can share one duration. |
| `outcome_group_count`, `outcome_aggregate` | Recorded successful asset work. Uncommitted failures have no invented asset details. |
| `context_name_count`, `requests_per_user` | Distinct executing twin URLs in the interval, overall or per subject. Legacy context names and query identifiers use the recorded twin URL and event ID where applicable. |
| `attempts_per_user`, `time_range`, `queries_per` | Submission attempts, including failed attempts. Periods support day, month or year in UTC. |

The private bridge uses `GET /v1/hub/users` and `POST /v1/hub/registrations`, `/v1/hub/output`,
`/v1/hub/queries` and `/v1/hub/exports`. The Hub supplies a dedicated bearer and sets
`X-Klab-Account` itself. Missing or invalid scope fails closed. Registration operations
require `admin`. For personal output the Hub derives the [Runtime subject](STATISTICS_STAGE_2.md)
from both configured issuers and the authenticated Keycloak preferred username. Without
a verified binding the Hub rejects personal access. Use a single trusted identity realm.
Renaming or reassigning usernames requires reconciliation before enabling personal history.
No client-supplied principal, SQL, arbitrary destination or browser credential is forwarded
to Statistics. Keep clocks synchronized. Retries with identical timestamps and counts
are idempotent. Stale or conflicting snapshots return 409.

## Cutover and rollback

Compare a fixed producer and time interval on the old and new providers. Record the
earliest covered date per producer, check empty intervals and a restricted account,
and reconcile receipts, CSV and credits with the ledger. Differences in attempt coverage,
twin identity, geometry precision and registration corrections must be recorded before
retiring a legacy node. No historical usage import or synthetic billing is performed.
Historical registration counts are available after the first snapshot.

Switch off `registrations` to use the local Hub calendar or `usage` to use the legacy node
and its original `Authentication` header requirement. Disabling `map` shows an unavailable
message and stops location requests. No public map fallback is contacted. Restart the
Hub after changes. A selected service failure is visible and never silently switches
provider. The former adapter remains available for explicit rollback.

Run the Statistics tests from the services root with
`./mvnw -pl klab.services.statistics -am -Dtest=HubReportsTest,ReportTest,StatisticsServerTest -Dsurefire.failIfNoSpecifiedTests=false test`.
In the Hub checkout run `./mvnw -Dtest=StatisticsGatewayTest,HttpInventoryTest test`.
Use the portal with both normal and empty responses, a simulated outage, CSV export,
cumulative periods, and a map cell shared by several receipts. Check that the generated
bundle contains no `/public/stats/geojson/events` URL.
