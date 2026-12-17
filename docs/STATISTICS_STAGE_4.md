# Stage 4 · Usage reports and incident investigation

Statistics serves the explorer at `/reports`. It uses the [same inbox](STATISTICS_STAGE_2.md)
and [credit postings](STATISTICS_STAGE_3.md) as the ledger. Installation needs no Runtime
change, new producer fields, public tile host or external basemap. The Reporting service
for creating billable report assets is still a separate future producer. Querying Statistics
and exporting results create no usage or credit entries.

## Upgrade and access

Back up PostgreSQL and follow the [service setup](STATISTICS_STAGE_1.md). Serve `/reports`,
`/reports.js`, `/reports.css`, `/credits.css` and `/v1/` through the same private HTTPS
origin. Retain the ledger routes for receipt links. Startup adds indexes, incident links,
investigation access logs and triage history. It indexes old incident envelopes in batches
of 256. New incident links are inserted in the inbox transaction. No raw exception text is required.

Add separate bearer token hashes to `KLAB_STATS_REGISTRY` and restart Statistics. Only
assign credentials after verifying operator identity or the account binding. Each line is
`<sha256-hex>=<registry value>`. These values apply to a single configured issuer.

| Registry value | Stage 4 access |
| --- | --- |
| `admin` | All accounts, coarse spatial groups, reports, exports and the existing credit ledger |
| `spatial/ann` | All-account reporting, native coordinates, custom map extents, polygon filters and geometry lookup |
| `account/user:<64 lowercase hex digits>` | Own reports, exports and personal statement. Guest and anonymous keys use their recorded prefix. |
| `investigator/bob` | Incident search, sanitized detail, committed asset references and triage history |

These permissions are separate. A producer, policy editor or publisher has no implicit
reporting role. An administrator cannot read incident details or request precise support
through the reporting routes. The existing Stage 2 administrative totals route retains its
native envelope filters. Restrict access to that route at the proxy when required. Audit
records in `investigation_access` identify the actor, time and accessed incident or geometry,
including searches and spatial queries. Treat the exports, token registry, audit log and
saved queries as sensitive data. This pilot uses manual enrollment before Hub integration.

## Run a report

1. Connect at `/reports`. Pick a primary and optional second dimension, an execution
   period and the sort order. Open **Filters, modeled time and area** for include/exclude
   rows, a modeled period and spatial support. Operators with spatial access can set the
   CRS and grid extent and paste polygons, one WKT per line.
2. Select a month or a shaded cell to filter the current result. Open a group for the
   matching receipt digests. A ledger administrator can follow a commit digest to the
   current ledger and authenticate there. Compare any later corrections with the cutoff.
   A spatial reader can group by support digest and inspect the original native encoding.
3. **Save query** downloads the normalized request including its cutoff. Paste this into
   **Advanced query** to repeat it. Omit `cutoff` for a fresh run. **JSON** downloads the
   result page and its totals. **Export CSV** retrieves every matching group and a separate
   total row. The total is the union. Never sum rows for overlapping dimensions.

All requests require `Authorization: Bearer <token>`. Use JSON POST bodies.
`GET /v1/reporting` returns the active role. `POST /v1/queries` accepts the
[example query](examples/statistics-query.json). `POST /v1/exports` accepts the same
body. Submit the returned `query` for subsequent pages and exports. The server quotes
CSV fields and prefixes spreadsheet formula starters with an apostrophe. The first
data row contains the query. Every row includes the UTC cutoff and freshness timestamps.
`GET /v1/accounts/me/statement` takes optional `from`, `to` and `cutoff` parameters.
An account token always enforces the stored account key on the server.

| Query fields | Meaning |
| --- | --- |
| `by` | Up to six ordered dimensions. Default execution month. Use an empty list for the total. |
| `include`, `exclude` | Maps from dimension to lists of exact values. Values within one include list are alternatives. Dimensions are intersected. Use `(none)` for absent evidence. |
| `from`, `to` | Execution range in UTC epoch milliseconds, inclusive start and exclusive end |
| `analyzedFrom`, `analyzedTo` | Independent modeled interval overlap. A point at the upper boundary is excluded. |
| `support` | `work` uses actual execution support. `observation` uses individually linked outputs. |
| `areas` | Union of up to 16 polygon or multipolygon WKT strings in the specified native CRS |
| `crs`, `extent` | Default EPSG:4326 world. Extent is a map viewport in west, south, east, north order. It does not filter totals. |
| `sort` | `keys` ascending or `credits`, `commits`, `lines`, `attempts` or `downloads` descending, with keys breaking ties |
| `offset`, `limit` | Zero-based row offset and 1–1,000 rows per page. Default page size 100. |
| `cutoff` | Include events received and complete postings recorded at or before this server epoch millisecond. Omit for current time. |

Available dimensions are `hour`, `day`, `month`, `year`, `modeledMonth`, `producer`,
`epoch`, `project`, `revision` (origin project), `twin`, `hierarchy`, `account`, `group`,
`operation`, `meter`, `asset`, `model`, `function`, `resource`, `application`, `report`,
`reportTemplate`, `provider`, `observable`, `policy`, `status`, `receipt`, `kind`, `outcome`,
`cell` and privileged `geometry`. Hierarchy uses the direct recorded parent when present.
Asset selectors use URNs. Version-specific inputs remain in the credit explanation.

### Interpret totals

- The engine streams one matching receipt at a time, reads the latest complete ledger
  decision at the cutoff and pairs credit lines by ordinal. A reversal and its replacement
  count as one correction. It never recalculates past credits from the current policy.
  `pending` and `queued` report incomplete roots separately. Meter quantities are exact
  decimal strings. `missingQuantity` counts gaps. Work milliseconds sum measured line
  durations and can exceed wall time. Downloads report attempts and successful bytes.
- `commits` counts distinct roots within a cohort. `observations` counts receipt-local
  observation IDs. An output referenced by several lines counts once per receipt.
  An observation without a linked work ordinal has a separate `(none)` meter and modeled
  month with no additional work or credits. Attempts and downloads have their own counters.
  Failed attempts per 1,000 known attempts exclude unknown outcomes. Incident counts have
  no effect on that rate.
- Each matched line contributes its full quantity and allocated credits once to the total.
  It may appear in several group, output, cell or modeled month rows. Months follow UTC
  calendar boundaries. The monthly execution series and 36 × 18 grid use the same selection.
  Cell keys `x,y` are zero-based from the southwest. Intersecting cohorts show where work
  occurred. There is no area or time prorating.
- The service parses explicit projected XY WKT shapes with JTS, including polygon holes
  and multipart shapes. A plain native bounding box can supply a rectangular footprint.
  Missing, opaque, invalid and other-CRS work supports remain in unrestricted totals and
  increment `unlocated`. They cannot satisfy a polygon filter. There is no reprojection,
  geodesic intersection, mask reconstruction or antimeridian splitting. Exact input is
  available through `GET /v1/geometries/{digest}` with spatial credentials.
- `latestReceived` and `latestPosted` cover selected evidence. The cutoff filters timestamps. Transactions still in flight at the cutoff can
  become visible on replay. Reconcile producers before operational comparisons.

## Investigate a Runtime fault

Connect with an investigator credential. Select an issue to see occurrences and daily
counts. Compare a fingerprint across builds, inspect sanitized frames and identify any
surviving receipt and recorded asset revisions. An owner can record an investigation or
a fixed build. Decisions apply to the fingerprint across builds. The UI flags untriaged
signatures and occurrences after a recorded fix. These are review alerts inside Statistics.
There is no outbound notification or automatic claim that a build introduced a regression.

| Endpoint | Behavior |
| --- | --- |
| `GET /v1/incidents` | Group by fingerprint and build. Filter by `from`, `to`, `build`, `fingerprint`, `producer`, `project`, `twin` or `receipt`. Each row has up to 20 recent occurrence digests. Narrow the period for older occurrences. |
| `GET /v1/incidents/{digest}` | Inspect sanitized evidence, linked commit and previous decisions |
| `POST /v1/incidents/{digest}/triage` | Supply `{"expectedRevision":0,"state":"INVESTIGATING","owner":"ops"}`. Allowed states are `OPEN`, `INVESTIGATING` and `FIXED`. Only `FIXED` requires `fixedBuild`. A stale revision gives HTTP 409. |

A commit link requires the same issuer, Runtime, epoch, commit ID and twin URL. A late
receipt can establish the link on the next search. An unlinked occurrence may be a
background fault, rollback or delayed delivery. The journal has no universal request
correlation key, build-specific attempt denominator or complete cause chain. The explorer
shows only captured evidence. It cannot infer affected users from coincident timestamps.

## CLI and operating limits

Set `KLAB_STATS_URL` to the HTTPS service origin (default `http://127.0.0.1:8290`)
and supply `KLAB_STATS_TOKEN` through the environment. The command does not boot an
Engine. Use the same query file and credentials as the browser.

```text
stats status
stats report --by month,project --from 2026-01-01 --to 2027-01-01
stats report --query query.json --csv
stats statement
stats incidents --build release1
stats incidents --fingerprint FINGERPRINT
stats incident OCCURRENCE_DIGEST
```

This is bounded, synchronous reporting. Narrow the period if a request exceeds 20,000
groups, 2 million group and cell contributions, 5,000 execution months, 1,200 modeled
months per line, 1,000 incident signatures and builds or 100,000 incident occurrences.
The pilot uses on-demand aggregation and an inline grid. Large asynchronous exports,
persisted summary tables and public maps remain follow-up work.
[Stage 5](STATISTICS_STAGE_5.md) connects the private Hub administrator portal.

### Verification

On a disposable PostgreSQL instance the packaged service accepted 12 synthetic measured
roots from the monthly workload. The fixture supplied a test revision, cleared its revision
gap, placed execution inside a published policy window and kept the original modeled
periods. Duplicate delivery left 12 commits, 24 observations and 36.000000 credits. The
ledger, browser, CSV and CLI agreed. A polygon and February 2014 modeled filter selected
3.000000 credits. The 12 non-output observations formed an additional undated group
without increasing the credit total. Two sanitized faults shared a signature. Only one
had a confirmed commit link. An investigator recorded the fixed build in the browser.

Run focused checks from the repository root.

```powershell
.\mvnw.cmd -pl klab.services.statistics,klab.cli -am "-Dtest=StatisticsServerTest,Credit*Test,ReportTest,KlabCLITest,TerminalStatisticsTest" "-Dsurefire.failIfNoSpecifiedTests=false" package
```
