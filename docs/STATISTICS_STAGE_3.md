# Stage 3 · Credit policies and ledger

Statistics assesses successful root commits asynchronously. The Runtime continues to send
the [Stage 2 measurements](STATISTICS_STAGE_2.md) unchanged. These are **shadow credits**.
They have no currency conversion, invoice, balance limit or effect on admission. The service
starts without a cost policy. An uncovered receipt remains visible as pending.

## Start and review

1. Follow the [service setup](STATISTICS_STAGE_1.md) and back up the Statistics database
   before upgrading. Startup creates the credit tables and queues existing commits without
   entries. Keep the inbox, measurement tables and ledger together. Statements, simulation
   and corrections still use the original evidence. Do not purge it independently.
2. Keep the Runtime and administrator tokens separate. Add one line per credential to the
   private `KLAB_STATS_REGISTRY` file and restart Statistics. Give each operator a distinct,
   stable name. Keep the same name if an operator has two roles. Names are case-sensitive.
   The registry uses lowercase SHA-256 hashes of high-entropy bearer tokens.
3. Serve `/credits`, `/credits.css`, `/credits.js` and `/v1/` on the same origin through
   the private TLS proxy. The page connects with the bearer token held in memory. It opens
   on **Credit ledger** with the first receipt selected. Filter by commit, account, group,
   project, twin or time and expand a line to inspect matches, winning rules and rounding.
4. As an editor, open **Cost policies** and choose **New draft** or **Copy to draft**.
   Edit rate and multiplier rows or paste the [example JSON](examples/statistics-policy-v1.json).
   Replace its illustrative identifiers, rates and dates. Use a future UTC start. Applying
   JSON validates it without saving. Save a unique version and simulate against filtered
   receipts. Saving fixes that version permanently, including while awaiting review.
5. A different operator reviews the comparison and publishes the version with a reason.
   Name the current open-ended policy when replacing it. The form supplies that identifier.
   New submissions use the applicable policy at commit time. Review older pending work
   individually before making any correction.

| Registry value | Permission |
| --- | --- |
| Runtime service ID | Ingest and reconcile that producer's usage |
| `admin` | Existing administrator APIs plus read-only ledger, policies and simulation |
| `editor/ann` | Read and simulate, validate JSON and save immutable drafts |
| `publisher/bob` | Read and simulate, publish, correct receipts and drain the queue |

The left side of each registry line is the hash, for example `<64-hex-digits>=editor/ann`.
Editors and publishers can see account, group, actor and asset details across this issuer.
Keep reasons free of personal information. The pilot relies on operator-managed identities.
[Stage 4](STATISTICS_STAGE_4.md) adds account-bound statements, reporting and incident
investigation. Hub delegation and commercial billing remain future work.

## How to reproduce a receipt

The server selects the latest published start at or before the recorded commit time.
A finite end is exclusive. A successor cuts off an open predecessor at the new start.
An expired version leaves a gap until the next start. Older versions never resume.
Publication must be prospective, in start order and without overlapping bounded intervals.
A simulation deliberately applies the nominated draft or published version to historical
evidence, ignoring the validity window and leaving all ledger entries unchanged.

`line credits = quantity / per × credits × subject × deployment × direct asset × application × template`

Each factor defaults to **1**. Within a target choose the user key from the receipt, then
the matching group with highest numeric priority, then the all-users rule. Use the captured
group set even if memberships change. Each target permits one rule per selector and unique
group priorities. Rules can have an explicit ID or receive one by ordinal. At most 2,048
rules are allowed. Use nonnegative decimal strings with up to 12 integer and 12 fractional
digits. An explicit zero waives that component's charge. `per` must be a positive integer
no larger than 9,007,199,254,740,991.

| Factor | Selection |
| --- | --- |
| Subject | A rule without an asset, twin or project target |
| Deployment | First applicable tier among executing `twin` URL, recorded parent URL with `inherit: true` and originating `project` URN. Each work line gets exactly one deployment factor. |
| Direct asset | `resource` for delivered bytes and resource uses, `report` for renders and pages, otherwise `model` or a standalone `function` |
| Enclosing assets | A recorded `application` and a `reportTemplate` on report work each apply at most once |

Use exact URLs and URNs from the evidence. Asset selectors are `[kind, urn, revision]`
or `[kind, urn]`. Prefer an applicable revision-specific rule before trying a generic rule.
The latter still requires a known revision in the receipt. Parent and project aggregation
never generate extra charges. The current snapshot supports one parent hop. Report and
template rates are ready for attributed work lines. A Reporting producer is still future work.

With the example policy, 1,000 cell-steps by the example user in `staff` and `research`,
executing on `https://rt.example/dt/visitor` with `demo.runoff` revision 7 in `demo.water`,
cost `1 × 0.5 × 1.1 × 2 × 1.5 = 1.650000`. The user overrides research and the visitor
overrides both the inherited base and project. The calculator retains exact rational values,
rounds the receipt once to six places using half-even and distributes remaining microcredits
by descending fractional remainder with line order breaking ties.

## Delivery, exceptions and audit

Statistics inserts queue rows in the inbox transaction. A worker polls every two seconds
and drains batches of 64, continuing while batches are full. Per-issuer database locks
serialize assessments, publication and corrections. A failed transaction leaves work queued.
A duplicate batch, restarted worker or re-opened database cannot create a second original.
Incidents, failed attempts, downloads and policy previews never enter this queue.

- `queued` means the receipt awaits processing. Check service logs if the count persists.
- `PENDING` has no amount. Inspect `assessment.pending` for an uncovered policy, old header,
  missing rate, measurement gaps, unresolved identity, ambiguous allocation or a producer
  clock more than five minutes ahead of receipt. Incomplete evidence blocks the whole
  receipt. A new policy never silently rewrites this history.
- `ORIGINAL` includes evidenced zeroes for reuse, bookkeeping, no-model work and waivers.
  The ledger retains the digest, commit key, attribution, policy, line inputs, matched and
  winning rules, allocated amounts and exact microcredit fractions.
- To correct a receipt, a publisher previews a different published version and records
  a reason. **This explicitly overrides normal policy dates**, including for a policy gap
  or a reviewed clock discrepancy. It cannot supply missing measurement evidence. A
  `REVERSAL` cancels the last amount and a `REPLACEMENT` records the recalculation in
  the same transaction. A pending receipt needs only a replacement. Both link to the
  reviewed sequence. A stale sequence conflicts. Retrying the identical latest correction
  returns the posted result. No endpoint accepts a manually entered credit amount.

## API quick reference

Send `Authorization: Bearer <token>` and JSON request bodies. The configured issuer scopes
all reads and writes. Exact filters combine by intersection. Use `account`, `group`,
`producer`, `epoch`, `commit`, `receipt` (digest), `twin`, `hierarchy` or `project`.
`hierarchy` matches the recorded parent URL or the executing URL for a root. URL-encode
values. `from` inclusive and `to` exclusive are commit-time Unix milliseconds.

| Request | Result or body |
| --- | --- |
| `GET /v1/credits` | Net across all matching postings, receipt, pending and queue counts, latest entry for up to 100 assessed receipts |
| `GET /v1/events/{digest}/credits` | Complete sequence in ascending order |
| `GET /v1/policies` | Versions, publication audit records and caller access |
| `POST /v1/policies/validate` | Validate a draft and return normalized rules without saving |
| `POST /v1/policies` | Save a draft using the example policy shape |
| `POST /v1/policies/{version}/simulate` | Apply ledger filters and return up to 100 before/after assessments |
| `POST /v1/policies/{version}/publish` | `{"reason":"Reviewed pilot","supersedes":"v1"}`. Omit `supersedes` for the first policy or after a bounded version. |
| `POST /v1/events/{digest}/credits/adjust` | `{"version":"v2","expectedSequence":0,"reason":"Approved pilot correction"}` |
| `POST /v1/credits/reconcile` | Process one batch of queued roots and return the count |

If `truncated` is true, narrow the filters for individual receipts. Simulation rows are a
sample of the latest matches. Statement totals include the entire filter.

## Verification

Run the focused Maven checks from the repository root.

```powershell
.\mvnw.cmd -pl klab.services.statistics -am "-Dtest=StatisticsServerTest,Credit*Test" "-Dsurefire.failIfNoSpecifiedTests=false" package
```

Tests cover the [Stage 0 example](examples/statistics-credits.json) totaling 63.900000,
the sample draft above, rule conflicts, precision, pending work, policy boundaries, replay,
restart, competing writers, permissions, simulation and corrections. For a database smoke
test use 12 complete three-cell-step receipts at one credit per step, research factor 0.5
and project factor 2. Resend the batch and expect 36.000000. Replacing one receipt under
a four-credit rate and a single 1.5 project multiplier for research yields 51.000000.
Use synthetic revision evidence only in the disposable fixture.
