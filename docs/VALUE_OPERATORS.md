# Value operators from k.IM to contextualization

[Observable expressions](OBSERVABLES.md) · [Reasoning](REASONING.md) ·
[Implementation stages](#staged-implementation-and-release-gates) ·
[Acceptance fixture](#end-to-end-acceptance-fixture)

## Implementation status

Stages 0 through 7 cover source syntax, declaration, transport, assisted composition,
ordered scalar operations, conditions on aligned qualities and spatial presence of
members selected by a numeric test, grouping, numeric reductions and revision-aware reuse.
The [baseline audit](#baseline-audit) describes the original losses. Keep the
four-operator query as a regression fixture across both repositories.

- **Source and identity.** `SemanticSyntax.ValueOperator` in `klab-languages` lists the
  21 canonical spellings, compatibility aliases, operands, owners, effects, results,
  repetition and support. Both grammar branches consume an operand after `!=`.
  The API emits `is` and accepts `=` and `only` only for legacy API lookup. Quantity
  separators `.` and `/` both encode as `.`. Ordered occurrences and their full encoded
  operands participate in generated names. Changing `m` to `km` or `@2015` to `@2020`
  changes identity. Rebuild derived indexes when updating these artifacts together.
- **Validation.** Comparisons filter values and act as tests in conditions. The source
  type remains the owner's semantic type. A bare numeric quality in `where`, `when`
  or `whose` needs a test. Group keys must be classes or countables. Repeated comparisons
  and transforms retain order. Select one reduction per owner and use `exists` at most
  once. Invalid occurrences report `VALUE_OPERATOR_INVALID` on the offending syntax.
  Syntax checks leave context, unit conversion and execution decisions to later stages.
- **Declaration.** The Reasoner declares the base OWL concept separately and attaches an
  immutable version 2 `ValueExpression` to the observable. Use the full URN for persistence
  and request identity. The expression contains the canonical declaration before observer,
  mediation and optionality suffixes. Each operation records its semantic owner path,
  zero-based ordinal at that owner, operator and typed operand. Traversal visits the owner
  first, then its operands and semantic children. Source coordinates locate the owner
  for diagnostics and have no effect on equality. Old flat operator lists are accepted
  at an unambiguous root. Conflicting lists and unsupported versions fail explicitly.
- **Matching and validation.** `SyntacticMatcher` compares ordered operations before
  checking base specialization. An observation strategy may inspect the current
  observable's ordered `value_operators`. Use `comparison` for tests, `condition` for
  selections and masks, and `operand` for transformations and grouping. A suffix has no
  slot. A capture retains the typed operand. Nested semantic tests resolve the operand
  only when required. An `is` category is a concept reference. A condition contains an
  observable whose references must also pass visibility and semantic validation.
- **Composer.** Request `valueExpressionVersion = 1` when starting a session. The response
  separates `complete` from `executable`. A pending `expectation` names the operator,
  owner, operand kinds, expected dimension, member bearer, depth and closing action.
  A `VALUE` edit identifies the last proposed state with `matchesRequestId`. Invalid
  edits retain the confirmed prefix. The web and IDE composers show examples and
  preserve fragment export. Legacy sessions receive no value-operator proposals.
- **Execution.** The version 1 composer recognizes scalar operations, spatial and
  temporal conditions, numeric comparisons between observables and a single
  member filter under presence. It also recognizes numeric reductions over
  a domain, class or member footprints. Executability describes the expression shape.
  The observation still needs compatible suppliers, support and mediation.
  Concept-only conversion stays strict.

### Scalar execution contract

For a quality such as `test:Height times 2 minus 3 >= 5.m`, look up the complete
derived result first. A model declaring that exact output supplies the finished value.
Its admitted snapshot must have the same ordered expression. If no complete supplier
is available, resolve the plain input with the original observer and mediators.
The graph carries a `ValueOperatorPlan` on a separate strategy edge. The actuator
stores that plan under `klab.value.operations` and reads one child named `value_input`.
A model's local dependency name stays on the outer actuator. No base storage is updated.

| Family | Result for each cell |
| --- | --- |
| `plus`, `minus`, `times`, `over` | Apply each numeric literal in source order. Reject a zero divisor or non-finite operand before writing. |
| `>`, `>=`, `<`, `<=`, `==`, `!=` with a literal | Keep the current value and its unit when the test succeeds. Otherwise write missing data. Missing inputs stay missing, including for `!=`. |
| `is` on a class quality | Retain a category equal to or specializing the selector. Bind each distinct dictionary term before opening writers. |
| `exists` on a quality | Retain defined numbers including zero, defined categories and Boolean true. False and missing values become missing. Failed discovery supplies no evidence of absence. |

Thresholds use the input's measurement system. A quantity may use the concept's
ordinary default unit when the observable carries no explicit unit. Conversion uses
`ValueMediation` at executor construction. For a change of currency or price year,
supply a serialized `CurrencyService.Rate` on the request at `ValueOperatorPlan.RATE_KEY`.
The direction is from the literal to the input. Exchange and inflation require distinct
quotes and cannot be combined in one step. The quote is carried in the plan and does
not apply to subsequent reads of the result. A missing, unused or mismatched quote,
incompatible unit, or unsupported contextual conversion rejects the computation.

The regression suites are `ValueOperatorSyntaxTest` and `ConsequenceSyntaxTest` in
`klab-languages`, and `ValueOperatorTranslationTest`, `ValueOperatorDeclarationTest`,
`SemanticSearchTransportTest`, `ResolutionCompilerQueryTest`, `ValueOperatorPortTest`,
`ValueOperatorKernelTest`, `ValueOperatorExecutionTest`, `ValueExpressionReadViewTest` and `ComputationalClosureTest`
in `klab-services`. Build Observable, Worldview,
Observation, Kim and KActors together before running the service tests. Their
generated grammar accessors must match the installed Observable grammar.

### Conditional execution contract

```kim
presence of infrastructure:Building where probability of earth:Flood > 0.7;
```

With a spatial presence field available, the Resolver looks for an exact supplier
first. Otherwise it requests two fields on the same support. The plan reads presence
from `value_input` and the probability from `value_operand_0`. It stores the ordered
test on the operand's path. Keeping the original probability lets the Runtime
distinguish a failed comparison from missing evidence. The two fields remain
read-only dependencies of one derived observation and share its transaction.

| Input presence | Flood probability | Stored presence | Excluded |
| --- | ---: | --- | --- |
| True | 0.71 | True | No |
| True | 0.70 | Missing | Yes |
| False | 0.90 | False | No |
| Missing | 0.90 | Missing | No |
| True | Missing | Missing | No |

`ValueMask.METADATA_KEY` (`im:value-exclusions`) holds a JSON `ValueMask` for
the latest evaluation. Each nonempty partition records its geometry, traversal
curve, event slice and a Base64-encoded bit set of excluded offsets in that
partition. Missing data outside those bits remains unknown. No metadata is needed
when no locations were excluded. The mask is installed after successful shard
execution and restored on rollback. A consumer using a different traversal must
map the recorded partition and curve before using the offsets.

- `where` requires spatial support. `when` requires an explicit interval. Both
  evaluate on the parent's existing support and read the event's input slices.
  Storage can align sharding and fill curves. A different native grid or interval,
  incomplete coverage or a missing provider fails the request.
- A condition takes a Boolean field or a field with an explicit test. Numeric
  `==` and `!=` can also take a numeric observable. Its own steps run before
  comparison. Compatible ordinary mediators are compiled before scanning.
  Missing evidence cannot satisfy inequality.
- The Resolver checks the active path through operator and model dependencies.
  A projection allows 64 operations and eight nested operands. A resolution
  attempt permits 256 dependency requests while resolving derived expressions.
  Cancellation stops new requests and interrupts long scans.
- Within one model attempt the Resolver shares successful field resolutions for
  compatible contexts, bearers, observers, transactions, semantic cycles,
  schedules, constraints and support. Failed resolutions are never shared.
  Repeated operands keep their own tests and consume each raw field once per
  cell in each derived actuator. The scan does no declaration or reasoning.
- Plans with no observable operand still take the scalar path. The expression
  format at Stage 4 was version 1. Conditional plans require a Resolver and Runtime
  that both understand `ValueOperatorPlan.operands`.

`ValueOperatorTranslationTest` exercises the declaration, composer and JSON
round trip. `ResolutionCompilerQueryTest` checks the child references, scope
separation, failure paths and cycles. `ValueOperatorExecutionTest` executes the
transported plan with Boolean and double storage, checks the table above and
exercises nested conditions with repeated references and different shard layouts.
The member query below builds the presence field from actual footprints.
For individual measurements use [Q of each S](DISTRIBUTED_QUALITY_RESOLUTION.md).
That request returns native observations. A presence test produces a decision
on the outer support, and grouping aggregates a field already available there.

### Member selection and spatial presence

The expression at the [acceptance fixture](#end-to-end-acceptance-fixture)
has two distinct evaluation contexts. On the outer grid the Resolver binds
the flood probability once. The other input is a `MemberQualityRequest` for
`each infrastructure:Building` and `economics:MarketValue in EUR@2015`.
It carries the container's identity, geometry and semantic revision. A selected
presence plan has no `value_input` field. Both services must understand
`ValueOperatorPlan.selection` before using this path.

1. The Reasoner identifies the subject described by presence. A concrete
   subject or agent and a single numeric comparison with a literal are
   required. The scope must have an observed spatial container and one time
   slice. A direct submission and a named input follow the same path.
2. Runtime verifies applicability and discovers the full native collection.
   It checks completion over the actual container. An incomplete discovery,
   a changed member or a failed price resolution fails the request. Complete
   discovery with no members yields false wherever the outer mask permits it.
3. Each child request runs within its own member. A distributed value needs
   an explicit reduction and is rejected here. A missing scalar is unknown.
   Currency and year are part of the measured observable. The comparison
   uses the scalar mediation rules. No default exchange rate is assumed.
   `whose` selects matches. `without` selects known nonmatches only.
4. The footprint index uses polygons in the grid projection. Positive area
   inside a cell counts, including a partial overlap. A shared edge or vertex
   contributes nothing. Any selected building gives true. With no selected
   building, any overlapping unknown yields unknown. Otherwise the cell is
   false. Finally `where` masks the map, including its false values.
5. The map records the member ID, native quality ID and nullable selection
   decision in `im:value-member-evidence`. Metadata follows parent rollback.
   Cancellation stops pending submissions and does not erase previously
   committed children. Reusing an old filtered map would require a fresh
   membership and valuation proof, so these requests repeat selection.

Each native submission needs a committed member ID before a price can be
attached. Runtime therefore opens child work outside the pending map write.
It retains the observer, semantic cycle, cancellation state and selection
path. Re-entering the same selection or exceeding eight levels stops the
request. The container and member must still be visible on completion. A
retained local cycle supplies the revision checks during enumeration. A
transported cycle header alone cannot do so.

The native price occupies a single polygon. It has no grid centres to mask.
Discovery may return a polygon for the requested grid if the projection,
area and nonspatial dimensions match. An identical bounding box alone is
insufficient. Runtime compiles the threshold once and reads each price once
to build a spatial index before opening the map for writing.

`MemberPresenceTest` checks overlap, equality, unknowns, negative selection and
empty discovery with real storage. `MemberQualityResolutionTest` checks
applicability, cancellation and partial evidence. The Composer and Resolver
tests check the operator owners, the dated literal, transport and the absence
of a price or precomputed presence dependency on the parent grid.

#### Running the live selection

Use the concrete [MarketValue declaration](#5-select-members-and-compute-spatial-presence)
on an authenticated local stack. The private
[building_prices.kim](../tools/validation/value-members/building_prices.kim)
namespace belongs in `klab.staging.vxii/src/staging/vxii/test` in the
Resources workspace. If using a project without that file, copy it there and
wait for Resources to index it.
Run the [testcase](../tools/validation/value-members/testsuite.kactors) from the
repository root with `$runtime` pointing to the matching packaged
`klab.server.runtime` directory and a fresh output directory.

```powershell
java -cp "$runtime/*" tools/validation/VxiiSuiteProfile.java target/member-check full 1 tools/validation/value-members/testsuite.kactors
```

The synthetic supplier
creates two buildings with native polygon support on a 5 by 10 grid of 100 m
cells. Both buildings are valued at 2,000,001 EUR at 2015 prices. The flood
probability is 0.71 throughout. The middle cell overlaps both buildings.
Cell zero is outside both. The named dependency maps true to 100
and false to zero. These test values have no empirical interpretation.

### Grouping and aggregation

```kim
(probability of earth:Flood by infrastructure:Building) averaged;
(probability of earth:Flood where probability of earth:Flood > 0.7) averaged;
probability of earth:Flood averaged where probability of earth:Flood > 0.7;
```

The first query computes the mean probability over each building's footprint.
The second only includes exposed cells in the mean. The third computes the
mean over all cells with data and then masks it to exposed cells. In each
case the original quality and its mediator are preserved. A suffix following
an observable operand can bind to that operand. Close the parenthesis before
adding a reduction to the outer expression.

| Operation | Domain and result |
| --- | --- |
| `total`, `summed` | Add amounts over the current support or each group. Both require an additive quantity, such as a volume, count or monetary amount. No implicit integration or currency conversion occurs. |
| `averaged` | Divide the sum of weighted values by the sum of contributing weights. A probability may be averaged. Its sum is rejected. |
| `by` | Use the semantic identity of a class value or the committed identity of each member. Different local dictionary codes can represent the same class. |
| `down to` | Roll up to the unique direct child of the grouping domain. For a class field, the domain is its described type. Missing, unrelated or ambiguous branches fail before writing. Overlapping members of one branch are united first. |

One numeric reduction and at most one grouping key are allowed on a root.
A grouping with no reduction remains available for composition. The execution
guard rejects it because no collection output has been requested. The
Resolver plans the raw quality once, shares repeated fields within an
eligible scope and binds a class key on the same support. If the classifier
depends on the measurement it partitions, the dataflow references that
measurement's producer. The match checks field semantics and mediation,
context, bearer, observer, transaction, cycle, schedule, geometry and
resolution constraints. An interrupted or failed transaction cannot supply
a new reference. The binding ends when the classifier finishes planning.
A member key
carries the container and semantic revision. Its discovery uses the same
visibility and completion checks as selection. Grouping a grid by buildings
does not request a second copy of the quality inside each building.

**Support and weights.** A reduction spans all spatial partitions for one
scheduler invocation. A weighted mean uses contributing area times interval
duration. A timeless sample has unit duration. The event duration is common
to the current spatial slice. Successive scheduler revisions are separate
results. This implementation does not read a historical time series.
Geographic EPSG:4326 grids use spherical area, projected grids use their
native plane. Polygon boundaries clip a cell's contributing area. Extensive
amounts contribute the covered fraction of the cell's amount. Edge contact
has zero weight. Grouping by native members requires one spatial time slice.
The same building price must never be treated as an amount per raster cell.

**Output and missing data.** Project the group value onto contributing cells
of the original quality. Missing values and missing keys contribute nothing
and stay missing. A group with no evidence has a null value. Previously
excluded cells retain their mask. Each member receives its own contribution
from a shared cell. If two group values disagree, the shared cell is missing
in the projected field. The output metadata `im:value-groups` contains an
ordered JSON list of `ValueOperatorPlan.Group` records with the group key,
contributor count and value before later scalar operations. Rollback restores
the previous metadata. A change of domain, membership or valuation can alter
every output cell, so reuse requires a current receipt for the complete reduction.

**Execution cost.** Runtime binds dictionary labels once before the scan
and looks up each finer category's ancestors once for `down to`. It builds a
spatial index for member grouping. The first pass reduces the pinned
partitions in order using compensated sums. After all partitions finish, the
second pass projects the group results and applies the remaining operations.
Rewinding the same scanners avoids retaining a value array for every cell.
Ordinary scalar and conditional expressions still use a single pass.

`ValueAggregationTest` executes transported plans on differently partitioned
storage. `ValueReductionTest` checks unequal area and duration weights, partial
and overlapping buildings, empty groups, distinct dictionary orders and
ambiguous class ancestry. `ValueOperatorTranslationTest` and
`ResolutionCompilerQueryTest` cover source, model ports, composer and plan
transport.

#### Running the VXII regressions

The canonical testcase is `testcases/klab/staging/vxii/testsuite.kactors`
in the Resources project `klab.staging.vxii`. Run it on an authenticated
stack using the matching packaged `klab.server.runtime` directory in
`$runtime` and a fresh report directory. Omitting the optional testcase
file uses the behavior published by Resources.

```powershell
java -cp "$runtime/*" tools/validation/VxiiSuiteProfile.java target/vxii-values full 1
java -cp "$runtime/*" tools/validation/VxiiSuiteProfile.java target/vxii-classes flood_classes 1
```

Ten actions use the same bodies as the [scalar and conditional](../tools/validation/value-operators.kactors),
[building and flood](../tools/validation/value-conditions/testsuite.kactors)
and [valuation and aggregation](../tools/validation/value-members/testsuite.kactors)
fixtures in this repository. An older copy of the project needs the private
[building_flood.kim](../tools/validation/value-conditions/building_flood.kim)
and [building_prices.kim](../tools/validation/value-members/building_prices.kim)
namespaces under `src/staging/vxii/test` and the concrete
[MarketValue declaration](#5-select-members-and-compute-spatial-presence).
The fixed 13-member benchmark remains a separate profiling workload.

The last three actions use two buildings in a 5 by 10 grid. The price
supplier returns 2,000,001 EUR at 2015 prices for each building. Flood
probability is 0.71. The numeric consumer assigns synthetic scores of 100
to the 30 exposed cells and zero to the other 20. It uses
`geography:Elevation in m` solely as a test field.

| Action | Checks |
| --- | --- |
| `building_aggregates` | Mean 60, mean 100 after filtering out zeros, missing result for a strict threshold above the mean, sum 3,000 and unchanged earlier output |
| `building_groups` | Probability 0.71 in each building and their overlap, missing outside the footprints |
| `flood_classes` | The class model reads the same score field. Exact totals are 3,000 and zero. The two branch averages are 100 and zero. |

### Stage 7 regression checks

Distribution `202612252142` passed 526 selected tests in the 21-module
offline build with the dashboard enabled. Checks covered the eight product
descriptors, 20 packaged component jars and the Resolver embedded in Runtime.
The comparison uses Stage 6 distribution `202612251948` on the same host.

| Workload | Version | Warm-up | Three measured trials | Median |
| --- | --- | ---: | --- | ---: |
| 13 ordinary request pairs | Stage 6 | 1,712 ms | 146.4, 144.3, 128.3 ms | 144.3 ms |
| 13 ordinary request pairs | Stage 7 | 1,803 ms | 165.3, 179.0, 183.9 ms | 179.0 ms |
| Fixed 13 members | Stage 6 | 108.587 s | 72.940, 68.149, 68.748 s | 68.748 s |
| Fixed 13 members | Stage 7 | 120.645 s | 80.502, 74.943, 68.934 s | 74.943 s |
| Four building requests | Stage 6 | 15.835 s | 14.337, 17.770, 14.462 s | 14.462 s |
| Four building requests | Stage 7 | 11.013 s | 9.419, 9.886, 10.558 s | 9.886 s |

Each ordinary batch retained 26 strategy calls, 39 observation queries, 13
model queries, 13 admission receipts, 13 contextualizable checks and 52
capability accesses. The plain actuator was 1,170 bytes on both builds.
The first warm comparison was 24% slower, so the same harness then ran
in ten fresh processes with the two sets of packaged jars interleaved.
The first three processes ran Stage 6, Stage 7 and Stage 6. Their medians were 151.2, 228.8 and
156.1 ms. The next three candidate medians were 146.7, 166.1 and 149.1 ms.
Across all interleaved processes the pooled Stage 6 warm median was 158.4 ms
(18 batches, range 126.4 to 310.1). The Stage 7 median was 156.3 ms
(12 batches, range 131.9 to 266.0). Each process excluded one warm-up.
All 40 batches retained the same counts and bytes.

The fixed workload matched the geometry digest and four assertions on
every trial. Both builds had 13 distinct members, 55 characterizations,
495 mapping calls, one resolved and 69 `NO_MODEL` jobs. The warm median
was 9.0% above Stage 6 and 6.6% above the 70.278 s Stage 4 reference.
Cumulative Resolver attempt time rose from 11.796 to 12.686 s. Cumulative
Reasoner mapping time rose from 3.407 to 3.437 s. The time figures are
medians from separate runs.

The live restart fixture kept the authenticated context open and restarted
Resources alone on the Stage 7 development stack. All seven assertions
passed. The revision was unchanged and the second request returned the same
map ID with no new Resolver job. On the packaged stack a Resources restart
also caused Reasoner to publish a new accepted generation. The original
same-ID assertion exposed this difference. A second probe confirmed that
the catalog digest, Reasoner session and semantic content fingerprint were
unchanged while the accepted generation advanced from 2 to 3. The revised
driver checked the actual generation before and after the next restart.
It verified invalidation from generation 3 to 4, nine passing assertions,
a new map with the same values and subsequent reuse of that map. The two
computations issued eight resolved jobs, two discoveries and four price
resolutions in total. The Runtime regression also covers a new
Reasoner session, a new Runtime cache, failed transactions, mismatched
visibility, different observers and missing suppliers. A portable building plan
survives transport and fails revalidation after the flood model changes.

Each building trial used a fresh context. It submitted the original expression,
an exact repeat, a stricter price threshold and a stricter flood threshold.
Stage 7 passed 14 assertions on each trial, including the repeated ID.
Stage 6 checked the same values with 13 assertions. The number of resolved jobs
fell from seven to six. Both builds had three `NO_MODEL` jobs for the region and
the two member acknowledgments, one discovery and two price resolutions.
A development trace showed one flood computation across all four requests.
The Runtime regression checks one Resources revision read across 13 members
of a retained cycle. The packaged client received 89 JSON bytes per revision
from the local supplier. The previous build sent no revision request.
The Stage 7 value fixtures used local service discovery. The Stage 6
reference used the standard client, so timing also reflects supplier availability.

After a full stack restart the isolated save test on the packaged distribution
passed 17 assertions in 94.686 s, including three 25-second waits for publication.
The price alone moved from 2,000,001 to 2,000,000 EUR@2015. The flood probability
then moved from 0.71 to 0.70. Restoring both literals returned the inside cell
to `true` after `false` and missing, with the original map still readable.
The test recorded 13 resolved jobs, three discoveries and six price resolutions.
The driver removed its own temporary namespace. The canonical action checks
the values on a repeat even when a supplier cannot attest reuse. The separate
local fixture also requires identity reuse.

The first canonical run exposed an overly broad invalidation on a sibling
elevation calculation. After correcting that case, the authenticated local
client read the updated canonical VXII testcase from Resources. All 40 actions
and 228 assertions passed on the final distribution in 584.627 s.
The order stayed the same. The three additional assertions in `building_prices`
check an identical repeat, including both the inside and outside cells.
That action retained six resolved jobs and three `NO_MODEL` jobs.
The full suite retained 88 resolved and four deferred jobs. Its `NO_MODEL`
count fell from 374 to 330, including a change from 189 to 156 random-ID
jobs. Use the fixed workload above for equal-work timing comparisons.
The Stage 7 canonical testcase SHA-256 is
`0d4b5a06535d5e637cb029e970e28b48ba92248dea7e29e566b6478981c18144`.

### Stage 6 regression checks

The offline 21-module build (`202612251948`) passed all 448 selected
tests. Verification covered eight product descriptors, 20 packaged component
jars, the embedded Resolver and dashboard. Source admission uses validator
revision `source-semantic-obligations-v7-aggregation`. Unchanged source
reuse, dependency invalidation and restart checks passed.

| Workload | Version | Warm-up | Three measured trials | Median |
| --- | --- | ---: | --- | ---: |
| 13 ordinary request pairs | Stage 5 | 2,014 ms | 142.9, 146.7, 135.4 ms | 142.9 ms |
| 13 ordinary request pairs | Stage 6 | 1,712 ms | 146.4, 144.3, 128.3 ms | 144.3 ms |
| Fixed 13 members | Stage 5 | 114.014 s | 83.678, 78.068, 70.810 s | 78.068 s |
| Fixed 13 members | Stage 6 | 108.587 s | 72.940, 68.149, 68.748 s | 68.748 s |

The ordinary fixture retained 26 strategy computations, 39 observation
queries, 13 model queries, 13 admission receipts, 13 contextualizable checks
and 52 capability accesses per batch. A plain actuator remained 1,170 bytes.
The measured warm median increased by 1.0%.

All four profiled fixed trials matched the reference geometry digest, four
assertions, 55 characterizations, 69 `NO_MODEL` jobs, one resolved job and
495 mapping calls. The Stage 6 median was 11.9% below the preceding build
and 2.2% below the Stage 4 reference of 70.278 s. Machine load varies, and
the versions ran separately on this host. The median cumulative Resolver
attempt time was 11.796 s, compared with 12.353 s on Stage 5. The median
cumulative Reasoner mapping time was 3.407 s, compared with 3.517 s.

The grouping planner test observes one declaration per key, one request
for the flood probability and one additional field request for a class key.
A building group uses a collective discovery instead of that field request.
For two dictionaries with different code orders and 100 repeated reads,
the hierarchy test observes one direct-child lookup and one ancestor query
for the one finer class. Exact grouping needs neither.

The first live class fixture found two discoveries for one request.
Its classification model was computing the score field a second time,
launching up to four price resolutions for two buildings. The combined
test intermittently failed the exposed total. Reusing the required
measurement produces one discovery and two price resolutions. The
Resolver regression checks a single registration and strategy computation,
two consumers and a reference with the producer's observation ID. It
also changes the observer, time interval, transaction state and namespace
to check the limits on sharing.

The original VXII suite ran before the new fixtures were installed,
using Stage 6 build `202612251906`. All 30 actions and 150 assertions
passed in 663.938 s, compared with 651.084 s on Stage 5. Both resolved
52 jobs and deferred four. The `NO_MODEL` counts were 291 and 337,
respectively. Random observations accounted for 139 versus 168 jobs,
nested characterizations for 108 versus 123 and the other jobs for 44
versus 46. The last two varied with the generated stream relationships.

#### Live VXII results

With profiling off, all four fresh-context runs of the ten actions
passed all 75 assertions. Each issued the same 36 resolved and 22
`NO_MODEL` jobs. This included six building discoveries and ten price
resolutions. Each of the five valuation cases read both buildings once.
The remaining discovery supplied only the footprints.

| Workload | Assertions | Warm-up (s) | Three measured trials (s) | Median (s) | Resolved | `NO_MODEL` |
| --- | ---: | ---: | --- | ---: | ---: | ---: |
| All ten actions | 75 | 110.693 | 84.822, 79.952, 78.673 | 79.952 | 36 | 22 |
| `building_aggregates` | 12 | 18.861 | 18.319, 15.823, 16.255 | 16.255 | 7 | 3 |
| `building_groups` | 6 | 6.023 | 5.640, 4.307, 4.699 | 4.699 | 2 | 3 |
| `flood_classes` | 7 | 17.873 | 13.134, 12.546, 11.733 | 12.546 | 5 | 3 |

The last three rows are included in the first. Each starts a separate
context. The three `NO_MODEL` jobs per action acknowledge the region and
the two individual buildings. All requested derived observations resolved.

The canonical VXII project at `f4d6d00b` received the two private
namespaces and the ten actions appended after the original testcase.
The authenticated client read the updated behavior from Resources and
ran it on build `202612251948`. All 40 actions passed all 225 assertions
in 741.438 s. The first 30 retained their order, 150 assertions, 52 resolved
jobs and four deferred jobs. Their `NO_MODEL` count changed from 291 to
352. Jobs with random IDs increased from 139 to 189 and `earth:StreamConnection`
jobs from eight to 19. The other counts were unchanged. The ten new actions
took 80.510 s and matched the isolated job counts for every action.

| Verified input | SHA-256 |
| --- | --- |
| Original VXII testcase | `9fb3b37e47fe9e7c8cc219c6b4fb6f557b7f4018ae2dc4480e6d358bb9d5b4d5` |
| Expanded VXII testcase | `4978f52a23404ecb3afc52d32af52bc56bcb2b743c71eecb72bf50c26eb3270e` |
| `building_flood.kim` | `f49052d21bdd48f545ab65b0bcf0e600f517ee8d055e45bb179706e613fb62c9` |
| `building_prices.kim` | `d5935f8c5f355dbba747e27635fbff46fbe83675e4a6ff3e5437f9ed46124d47` |

### Stage 5 regression checks

The offline build of 25 December 2026 (`202612251817`) passed all 436 selected
tests across the 21-module reactor. Verification covered the eight product
descriptors, 20 deployed component jars, the embedded Resolver and dashboard.
Resources and the Reasoner restarted with the local concrete valuation. Both
declaration and logical validation passed. The bearer tests admit a building
or an agent, reject a flood event and continue to enforce an independent bound.

The two-member coordinator test measured eight Reasoner capability lookups
with repeated revision queries. With the retained cycle, the same test needs
two lookups up front. The checks before and after each price use the active
cycle and still reject a missing or changed binding. This count covers the
coordinator with mocked discovery and submission, excluding the work that
individual models perform.

#### Building and flood results

With profiling off, all four runs of the three-action fixture passed all
19 assertions. Each action starts a fresh context. The first action submits
the full example and then changes one threshold at a time in the same context.
All three requests produced separate maps. Cell 22 was true for the original,
false at the exact price threshold and missing at the exact flood threshold.
The original cell remained true. Cell zero was false before masking.

| Action | Warm-up (s) | Three measured actions (s) | Median (s) |
| --- | ---: | --- | ---: |
| Full example and two threshold changes | 24.347 | 11.004, 16.436, 13.391 | 13.391 |
| Named Boolean input to a numeric model | 9.332 | 8.724, 9.141, 8.330 | 8.724 |
| Negative selection with no outer condition | 8.554 | 7.024, 6.824, 6.735 | 6.824 |
| Whole fixture including setup | 42.247 | 26.755, 32.404, 28.459 | 28.459 |

Each run logged 14 resolved and nine `NO_MODEL` jobs. The latter were for
the three acknowledged regions and the six individual buildings created
by the fixture. The three threshold variants together used one collective
discovery and two priced member resolutions. Runtime rechecked the evidence
and recomputed selection for each map. An instrumented run confirmed that
the two native price IDs stayed the same across all three maps. Each of the
other two contexts needed its own discovery and two prices.

#### Ordinary resolution

One warm-up and three fresh batches of 13 model and precomputed pairs used
the same calls in both versions. Per batch there were 26 strategy computations,
39 observation queries, 13 model queries, 13 admission receipts, 13
contextualizable checks and 52 capability accesses. A plain actuator remained
1,170 bytes.

| Local fixture | Warm trials (ms) | Warm median (ms) |
| --- | --- | ---: |
| Stage 4 before the change | 141.1, 146.7, 117.7 | 141.1 |
| Stage 5 after the change | 185.2, 175.9, 148.5 | 175.9 |

The initial difference warranted repeating the same fixture against packaged
jars in Stage 4, Stage 5, Stage 4 order. The three medians were 157.1, 224.5
and 153.6 ms. A second sequence gave 309.0, 203.7 and 159.8 ms. With thread
CPU and allocation counters and four warm-up batches, the next 12 batches
had medians of 127.0, 130.7 and 146.2 ms. Median thread allocations were
25,065,132, 25,066,888 and 25,065,192 bytes. The short timings varied and the
longer run did not show a consistent slowdown. No service count changed.

#### Fixed 13-member selection

The [fixed selection benchmark](RESOLUTION_PROFILING.md#checking-changes-for-regressions)
used the same fixture, geometry digest and profiling settings on Runtime and
Resolver. Each trial passed all four assertions and recorded 13 members, 55
characterizations, one resolved job, 69 `NO_MODEL` jobs and 495 mapping calls
(nine per characterization) on both versions. The historical 440-call case
is discussed in the Stage 4 comparison.

| Packaged services | Warm-up (s) | Three measured actions (s) | Median (s) |
| --- | ---: | --- | ---: |
| Stage 4 `202612251033` | 109.292 | 70.278, 71.964, 67.603 | 70.278 |
| Stage 5 `202612251817` | 114.014 | 83.678, 78.068, 70.810 | 78.068 |

Stage 5 was 11.1% slower by warm median on this host. The median summed
Resolver attempt time increased from 11.861 to 12.353 s and the median summed
Reasoner mapping time from 3.239 to 3.517 s. The Stage 3 retained reference
was 74.534 s. Profiling was turned off after the fixed runs.

#### Existing live suites

With the temporary namespaces removed, the scalar and conditional testcase
passed all 20 assertions in 14.203 s. The original VXII suite passed the same
30 actions in the same order with 150 assertions, including the rollback
actions. It took 651.084 s compared with 670.219 s for Stage 4. Both runs
had 52 resolved and four deferred jobs. The `NO_MODEL` count rose from 319
to 337. Jobs for random observations increased from 161 to 168 and nested
characterizations from 112 to 123. The other 46 remained constant. The
fixed selection above provides the comparison with equal work.

### Stage 4 regression checks

The local fixture compares Stage 3 distribution `202612250954` with Stage 4 distribution
`202612251033`. After one warm-up, each of three batches resolved 13 pairs of
ordinary precomputed and model-backed requests. Both versions recorded 26
strategy computations, 39 observation queries, 13 model queries, 13 admission
receipts, 13 contextualizable checks and 52 capability accesses per batch.
A plain actuator serialized to 1,170 bytes in both versions.

| Local fixture | Warm trials (ms) | Warm median (ms) |
| --- | --- | ---: |
| Stage 3 | 263.6, 256.5, 174.4 | 256.5 |
| Stage 4 | 207.5, 214.0, 194.8 | 207.5 |

The counts are deterministic. Local timing varies with machine load. The
`SourceValidationProofReuseTest` suite passed all 12 tests against both sets of
classes. After a successful validation, two unchanged cycles reused the static
proof with one total validator construction. A changed dependency invalidated
the durable record. The validator revision changes once for the new admissible
operator families.

The live building and flood action passed all seven assertions in four fresh
contexts. Each run submitted one region and two distinct conditioned observations.
The first conditioned request planned both providers. The second used two
read-only references. The region setup returned `NO_MODEL` as in the original
staging suite. Both conditioned requests resolved. Excluding the 6.114 s warm-up,
the three action times were 5.161, 4.665 and 3.707 s (median 4.665 s).

The shared-input regression requests two different masked qualities from a
single model. Each resolves `probability of earth:Flood > 0.7` through the
same dependency. One declaration, one observation registration and one
strategy computation supply the two consumers. The dataflow contains one
producer and a reference with the same ID. Changing the observer and then
the interval requires two additional lookups.

The [fixed selection benchmark](RESOLUTION_PROFILING.md#checking-changes-for-regressions)
ran with characterization profiling enabled on the packaged Runtime and Resolver.
All four action runs passed all four assertions. Each matched the previous geometry
digest, 13 members, 55 characterizations, 69 `NO_MODEL` jobs, one resolved job and
495 mapping calls (nine per characterization). The additional mapping call relative
to the historical 440-call workload was already present on both prior distributions
in the Stage 3 comparison below. No new call was added on this workload.
After a 109.292 s warm-up, action times were 70.278, 71.964 and 67.603 s.
The 70.278 s median compares with 74.534 s for the profiled Stage 3 build
`202612250836` and 71.258 s for the earlier Resolver `202612241431` on this
host. These are separate runs.

After removing both temporary namespaces and turning off profiling, the original
VXII suite passed the same 30 actions and all 150 assertions in 670.219 s.
Both runs recorded 52 resolved and four deferred jobs. The `NO_MODEL` total
changed from 305 to 319. The log comparison found 152 versus 161 jobs for
randomly generated IDs and 107 versus 112 nested characterization requests.
The other 46 were unchanged. Use the fixed selection for equal-work timing.

The 21-module offline build with the dashboard ran 343 selected tests. Subsequent
offline Maven runs of `ResolutionCompilerQueryTest` (19) and
`ValueOperatorTranslationTest` (16) passed with two additional regressions for
sharing a producer and preserving the test suppliers' initialization steps.

#### Running the live building condition

Use an authenticated local stack and the `klab.staging.vxii` test project with
[building_flood.kim](../tools/validation/value-conditions/building_flood.kim)
under `src/staging/vxii/test`. After Resources indexes the private namespace,
run the following from the
repository root with `$runtime` set to the packaged `klab.server.runtime` folder.
Choose fresh report folders on each run.

```powershell
java -cp "$runtime/*" tools/validation/VxiiSuiteProfile.java target/flood-check building_flood 4 tools/validation/value-conditions/testsuite.kactors
java -cp "$runtime/*" tools/validation/VxiiSuiteProfile.java target/flood-dependency full 1 tools/validation/value-conditions/testsuite.kactors
java -cp "$runtime/*" tools/validation/VxiiSuiteProfile.java target/values-check full 1 tools/validation/value-operators.kactors
```

The first testcase uses
`set to [true]` for building presence. The current language adapter path for
`model true as ...` accepts the declaration but produces no initialization
step. The explicit expression and the numeric flood initializer survive model
transport. Changing the comparison from `> 0.7` to `> 0.71` on a constant
0.71 probability excludes the cell. The first observation retains its value.
The second action, `building_flood_dependency`, starts in a fresh context. It
uses a synthetic elevation model with the masked Boolean input `named exposed`.
Its fixed outputs exercise the numeric consumer only. The graph contained the
consumer, the transform and the two providers in one resolution. The packaged
stack passed all 11 assertions of the two-action file in 13.445 s. An exploratory
`infrastructure:FloorArea` request on a region returned an empty dataflow. The
test makes no claim about floor area or a valuation within a particular building.

The separate `value-operators.kactors` testcase uses the original terrain models
and checks both the scalar and conditional operations. It passed 20 assertions
on the 5 by 4 grid, including exclusion at exactly 0.70.

### Stage 3 regression checks

The local plain-resolution workload runs 13 independent pairs of
`ResolutionCompilerQueryTest.completeTierZeroModelSkipsEarlierRecursiveCandidate` and
`completeTierZeroPrecomputedDataSkipsEarlierRecursiveCandidate`. It includes mock and
fixture creation. Over 26 resolutions the counters were identical before and after the
change. The following counts are per batch.

| Counter | Reference | Stage 3 |
| --- | ---: | ---: |
| Strategy computations | 26 | 26 |
| Observation queries | 39 | 39 |
| Model queries | 13 | 13 |
| Admission receipt reads | 13 | 13 |
| Capability reads | 52 | 52 |
| Contextualizer resolutions | 13 | 13 |
| Plain actuator JSON, bytes | 1170 | 1170 |

One warm-up and three warm batches on JDK 21 gave medians of 128.21 ms before
(114.78 to 133.99) and 226.16 ms after (222.09 to 229.61). To investigate that difference
after the workstation rebuild, the same harness ran against the pre-stage-3 Resolver,
graph and admission code recompiled on the current classpath, then the installed candidate.
The medians were 371.77 ms (359.65 to 447.12) and 280.63 ms (250.16 to 303.87).
The timing difference did not reproduce. These are local fixture costs and the
machine load varied. They do not establish an end-to-end speedup.

For the new path, the exact-model test makes one observation lookup. A stored base
requires a second lookup, one read-only reference and one value plan. The storage test
runs both arithmetic orders on a 5 by 4 grid with two input shards and four output
shards. It checks all 20 cells and rereads the source after each result. The category
test binds two nonidentical terms once each across two shards and verifies zero
Reasoner calls while scanning. Transaction read views detach the observable and
retain the immutable expression. When an inherited input changes, the scheduler
includes the scalar operation before its downstream consumer. The three-observation
test reads outgoing edges once per observation.

On a local authenticated stack with the original `klab.staging.vxii` project, run
the standalone test from the repository root. Set `$runtime` to the packaged
`klab.server.runtime` directory and choose a new output directory for each run.

```powershell
java -cp "$runtime/*" tools/validation/VxiiSuiteProfile.java target/scalar-check full 1 tools/validation/value-operators.kactors
```

The 5 by 4 terrestrial region passed all 11 assertions. Multiplying elevation by
zero then adding four gives a common starting value. Multiplication by two followed
by subtraction of three returned five. Reversing those steps returned two.
Five elevation submissions produced three resolved jobs, one for the source and
one per distinct expression. Both repeats reused their original observation IDs.
Each derived job used two model queries and a read-only reference to the source.
The original cell text was unchanged. The repeat on distribution `202612250954`
passed all 11 assertions in 11.437 s, including setup and teardown.

With the temporary fixed-selection namespace removed and profiling disabled,
the same distribution passed the original VXII suite's 30 actions and 150
assertions in 741.941 s. Resolver recorded 305 `NO_MODEL`, 52 resolved and
four deferred jobs. This suite includes random instantiators. Use the fixed
selection below for equal-work comparisons. The deployed testcase's SHA-256 was
`9fb3b37e47fe9e7c8cc219c6b4fb6f557b7f4018ae2dc4480e6d358bb9d5b4d5`.

#### Fixed selection on 25 December 2026

The [fixed selection benchmark](RESOLUTION_PROFILING.md#checking-changes-for-regressions)
used the repository's 13-member namespace and testcase. Runtime and Resolver ran with
`-Dklab.profile.characterization=true`. The candidate ran first. Only the Resolver
was replaced for the reference run. Runtime, Resources, Reasoner, GraphDB and the
staging project stayed fixed. Each series used one warm-up and three timed actions.

| Resolver build | Warm-up (s) | Warm trials (s) | Warm median (s) |
| --- | ---: | --- | ---: |
| `202612241431` | 77.994 | 70.925, 73.614, 71.258 | 71.258 |
| `202612250836` | 99.862 | 74.534, 74.296, 74.993 | 74.534 |

All eight trials passed all four assertions. Each recorded 13 members, 55
characterizations, 69 `NO_MODEL` jobs, one resolved job and the grid digest
`9ec3891ab3177a17e28180e7a9970774a97e00b489a9a81e62bd27076ba39438`.
Each characterization made nine model-mapping calls on both versions, totaling
495 per trial. The historical 440-call workload used eight per characterization.
The difference from that older measurement was present on the previous Resolver
with today's inputs. The measured median rose 4.6% in this same-host comparison.

An earlier candidate-only run with profiling off also passed all 16 assertions.
Host load varied substantially. The warm-up took 418.276 s, followed by 299.806,
173.372 and 90.086 s (median 173.372 s). All four runs did the same 70 jobs.
Use the paired series above to compare versions.

## Baseline audit

**24 December 2026.** The original declaration path could silently turn a filtered
request into an unfiltered one. In an isolated test, the full expression below and the plain
presence request produced the **same declared observable and resolution request observable**.
Stage 2 preserved all four occurrences in the declaration. Stage 5 now executes
this expression with [native member prices](#member-selection-and-spatial-presence).

```kim
presence of (infrastructure:Building whose economics:MarketValue > 2000000.EUR@2015)
    where probability of earth:Flood > 0.7;
```

## Where the example changes

| Boundary | Observed result |
| --- | --- |
| Observable parser and syntax objects | The building owns `whose`. Presence owns `where`. Market value and flood probability each own a separate `>`. |
| Resources adaptation and `KimObservable` JSON round trip | All four occurrences, the currency year, the decimal threshold and their owners survived. Reparsing the adapted URN also worked for this expression. |
| k.IM namespace → `KimModel` → JSON | The same tree survived both as the model output and as an `observing` dependency `named risk` in separate fixtures. |
| `ReasonerService.declare(KimObservable, …)` | Returned `presence of infrastructure:Building` with reference name `presence_of_infrastructure_building`. The two conditions were gone. |
| `Observation.forTransport` → `ResolutionRequest` → JSON → read back | Still `presence of infrastructure:Building`. A downstream executor could no longer recover the price or flood constraints. |

The test used a synthetic `SUBJECT`, `MONEY` and `EVENT` for Building, MarketValue and Flood.
It exercised real declaration code and OWL construction with controlled lookups. It establishes
loss before planning. It does not establish that a deployed worldview contains those concepts,
that suitable models exist, or that a live twin returned an incorrect map.

### Cause and impact

1. **The syntax has two possible homes.** In `klab.core.services`, `LanguageAdapter.adaptSemantics`
   (510–519) appends ordered pairs to the owning **`KimConcept`**. `adaptObservable` (79–128)
   attaches that tree and replaces the semantic prefix of the URN. The separate
   `KimObservable.getValueOperators()` list stays empty. At the example's root the counts
   were 1 and 0, with the other three operators further down the tree.
2. **The Reasoner reads the other list.** In `klab.services.reasoner`,
   `ReasonerService.compileInternal` (6191–6363) rebuilds the concept from its head, unary
   operator, restrictions and predicates without replaying the node's value operators.
   `declare(KimObservable, …)` (6433–6514) then iterates only the separate observable list.
   `SemanticsBuilder.buildObservableUnleased` promotes the rebuilt concept. The common
   `ObservableImpl` has no structured value-operator field. `getValue()` is an inline value.
3. **The builder is a separate, incomplete route.** `ObservableBuildStrategy` carries
   `WITH_VALUE_OPERATOR` and `WITHOUT_VALUE_OPERATORS`. Their JSON preserved a nested
   observable and the operation order. `ReasonerService` (6962–6974) replays them.
   `internal/SemanticsBuilder.withValueOperator` appends to syntax and resets its definition.
   Operators can trigger OWL subclass creation (531–551), but `addValueOperator` (815)
   has only commented code. Moving pairs into the other list would lose nested ownership
   and would still provide no computation.
4. **The error propagates.** `test:Height`, `test:Height > 5.m`, `test:Height > 6.m`,
   `test:Height times 2`, `test:Height averaged` and `test:Height where test:Height > 1`
   all declared as `test:Height` with reference name `test_Height` in the fixture.
   This can make a cached base observation look like a complete answer to a derived request.

## Language inventory

In `klab-languages`, `Observable.xtext` (22–81, 133–159) attaches repeated operators to
concept expressions, including grouped and unary expressions, before semantic modifiers.
The observable suffix carries mediation, naming and other options. A quantity on a threshold
is distinct from a request for output mediation. `ObservableSemanticsForCondition` accepts
a concept expression without a required final test, despite the comment above it.
`ImplicationTargetValueOperator` (310 onward) duplicates the alternatives to protect the
meaning of `for`. Kim, Worldview, KActors and Observation inherit this grammar.

The table covers all 21 forms. An accepted operand here describes syntax only.
`LanguageAdapter.adaptValueOperator` (1395–1406) maps the language enum to the API enum by
name except for the comparison aliases shown below.

| Source | Grammar operand | Current path to k.IM objects |
| --- | --- | --- |
| `>`, `>=`, `<`, `<=` | Number or quantity | `GT/GE/LT/LE` → `GREATER/GREATEREQUAL/LESS/LESSEQUAL`. Decimal, unit and dated currency examples survived. |
| `==` | Number, quantity or condition | `EQUALS` → `SAMEAS`. The condition becomes a nested `KimObservable`. |
| `!=` | None | `NOT_EQUAL` → `NOTEQUAL` has API arity zero. Bare `!=` throws while reading an argument. `!= 1` fails parsing. |
| `is` | Terminal concept sequence | A `KimConcept` operand. API `IS.declaration` and styled tokens use `=`, which the grammar rejects. The URN writer special-cases `is`. |
| `plus`, `minus`, `times`, `over` | Number only | `plus 1` parses, checks `AVERAGED` and falls through to an exception. The other three survive. Even `over 0` reaches syntax objects. |
| `where`, `when`, `whose`, `without` | Condition | Nested `KimObservable` operands. A bare numeric quality can occupy a condition slot today. |
| `by`, `down to` | Condition | Also nested observables. A following operator can bind inside that operand. |
| `total`, `averaged`, `summed`, `exists` | None | Null operands survive. The API marks `averaged` and `summed` as aggregation modifiers. |

### Other failures to reproduce before changing the grammar

| Probe | Result and implementation evidence |
| --- | --- |
| `probability of earth:Flood > 0.7` | Raw `SemanticSyntaxImpl.encode()` (880–933) prints `probability of ((earth:Flood) > 0.7)`. On reparse, the test belongs to Flood. Raw encoding of the full example also moves `where` from the presence result to its Building operand. The adapted URN repairs both cases. |
| `(test:Height by test:Region) averaged` versus `test:Height by test:Region averaged` | The first tree averages the grouped result. The second attaches `averaged` to Region. Both adapted URNs print the second form. Similarly, removing the grouping around `(Building whose …)` can move a following `where` into the price condition. |
| `(test:Height of test:Region) > 5.m` | The adapted URN drops the parentheses and fails to parse. `KimConceptImpl.finalizeDefinition` (829–980) prints modifiers before value operators. Its separate `formatParenthesized` path still skips them at line 1276. |
| `test:Height > 1 > 1` | Two occurrences survived. `SemanticSyntaxImpl` collects wrapper and left-node operators in insertion order. `ParsedObjectImpl.parseValueOperator` (198–267) creates a fresh duplicate set per call. The API builder contract promises replacement of like operators while its implementation appends. |
| `test:Height > 5/m` | This re-encodes as `test:Height > 5.m`. The grammar sets a separator flag, but `ParsedLiteralImpl` (106–113, 159–169) retains only the number and unit. Confirm whether these spellings are aliases before treating them as equivalent. |
| Model heads `test:Height > 5.m` and `test:Height > 5.km` | Both generated `test.kim.height_gt_vNQ==-quantifier` in separate parses. Changing only `EUR@2015` to `EUR@2020` also left the generated model and reference names equal. `ParsedLiteralImpl.codeName` (186–192) encodes only the number. |
| MarketValue descriptor changed from `MONEY` to `MONETARY_VALUE` | The same source failed during adaptation. `LanguageAdapter.adaptSemanticType` maps the latter to null (1577), then tries to add `EXTENSIVE` (1660). This is separate from parsing `2000000.EUR@2015`. |

`ObservableValidator` delegates nested validation to the owning expression. The parser and
ordinary satisfiability checks provide no complete contract for operand type, valid support,
repeated transforms, currency compatibility or executable dependencies. The current source
supersedes the older claim in `klab-services/docs/SEMANTIC_TRANSLATION_AUDIT.md` that
the adapter and canonical concept URN omit all value operators.

## Transport, matching and assisted composition

These are source findings in `klab-services` and `klab-ide` unless a probe is identified above.

| Path | What works and where to intervene |
| --- | --- |
| Resources and API | `ResourcesClient.resolveObservableInternal` posts text to `PARSE_ASSET` and reads `KimObservable`. `ResourcesProvider` adapts the parsed tree. Both k.IM interfaces expose `List<Pair<ValueOperator, Object>>`. The configured Jackson mapper restored nested concepts, observables and `QuantityImpl`. A bare integer came back as `Long` instead of `Integer`. Compare numeric values by defined numeric semantics. |
| Traversal and validation | `KimConceptImpl.mapSyntax`, `KimObservableImpl` copies, `ExpressionStatus`, `KimObservableVisitor` and `SemanticObligationCollector` already traverse operator operands in relevant paths. Keep subjective leaves private. `KimObservableImpl.namespaces()` still returns an empty set. A category in `is` and an observation required by `where` need different binding rules. |
| Declaration and models | `ReasonerClient` offers text `RESOLVE_OBSERVABLE` and structured `DECLARE_OBSERVABLE`. Both reach declaration. `DocumentSemanticValidator` declares ports. `ModelDescriptorFactory` resolves output URNs for publication. `ModelValidationGate` fingerprints executable ports and can reparse their URNs. A lost operator affects discovery, admission, save and restart. |
| Matching and strategies | `SyntacticMatcher` (259) leaves operator matching as a TODO. Separately, `Observation.xtext`, `ObservationPlanAdapter`, `KimObservationPlan` and Jackson represent `value_operators` and `operator(…, …)` patterns. `ObservationPatternMatcher` (138–146) rejects this child, covered by `unsupportedPatternFieldsFailExplicitly`. Pattern syntax alone cannot select an execution strategy. |
| Resolution and persistence | `RuntimeClient` and `ResolverClient` send `Observation.forTransport` inside `ResolutionRequest`. It keeps the declared observable. `ResolutionCompiler` checks prior coverage before computing strategies (557–649) and recursively resolves model ports (1367–1426). No general value-operator lowering or executor was found. `KnowledgeGraphNeo4j` has URN-based restore paths. Verify dataflow replay and persisted observations as well as requests. |
| Existing runtime pieces | `ValueMediation.compile` can prepare compatible conversions. `MemberQualityResolution` requires a concrete native bearer, quantification, exact support and an unmediated request. `CollectiveSelectionBinding` handles a specialized selection. `CollectiveReductionBinding.scalarSupport` and `CollectiveReductionExecutor` handle whole-support count/presence. A grid of building footprints needs additional work. |

### Why the composer cannot build the example

- `Indexer.matchValueOperators` searches declaration and text form. `SemanticMatch` and
  `StyledKimToken` carry the selected operator and spelling. `SemanticSearchRequest/Response`
  already support revision-checked selection, literals, scopes, undo, styled code, the
  confirmed declaration and a separate resolved observable. The HTTP transport test covers
  a `>` **proposal** on a plain observable.
- `SemanticSearchSession.complete/replay` (526–542, 611) offers operators only on qualities.
  Building cannot take `whose`. The server explicitly rejects `where`. Only `by` and
  `down to` open class/countable operand choices. Other nonzero-arity operators expect
  a literal, including `is`, `when` and `without`. The literal reader (666–683) accepts
  bounded decimal numbers, booleans and quoted strings. It rejects `2000000.EUR@2015`.
  Booleans and strings are not comparison operands in this grammar.
- The JavaFX `SemanticComposer` and the embedded web `SemanticComposer.vue` use the single
  `acceptsValue` flag. They cannot distinguish a quantity from a nested test or offer both
  a number and a concept for `==`. The editor can export a confirmed fragment. JavaFX copy
  uses the declaration while submission normally uses the returned observable. Web copy
  prefers its URN. These can disagree today. `DigitalTwinControlPanel` hands the result to
  `ModelerImpl.observe` and `ObservableSubmission`, which can also promote a subject to a
  collective. A valid-looking prefix must never become an unintended twin operation.

## Proposed execution contract

Keep **one ordered tree with explicit owners** from authoring to execution. Use the existing
concept-node lists as the source of truth for parsed syntax. Project them into an immutable,
versioned expression on the declared observable. Each occurrence needs a stable operator ID,
an owner path and ordinal, and a tagged operand (none, number, quantity, concept or nested
observable). Carry source spans for diagnostics separately from identity. Accept old flat lists
as root operations only when unambiguous. Normalize equivalent duplicate representations once
and reject conflicts.

Keep the derived request's full identity separate from the semantics used to find providers.
A base model may supply an input to a transformation. Only an exact, proven derived result
can satisfy the whole request. Leave the base OWL class and source storage unchanged. Keep
the expression across copy, promotion, specialization, `observed as`, builder round trips,
transport and reload. Compile runtime bindings separately for the selected context.

### Semantics to settle with the first fixtures

These are proposed defaults. The grammar alone does not determine the result of these operations.

| Question | Recommended first contract |
| --- | --- |
| Tests and missing data | A standalone comparison filters the original quality, preserving passing values and units, following the earlier `klab` engine's `ValueOperatorResolver`. In a condition it yields true, false or unknown. Define `exists` explicitly for defined values, Boolean truth and completed discovery. A failed resolution never proves absence. |
| Ordering and equality | Preserve lexical order and repeated occurrences. Validate each step's output against the next input. Make `!=` the binary complement of `==` for known compatible operands. Use `is` for semantic membership with explicit selector rules. Reject unsupported combinations at their source span. |
| Distribution | `where` restricts spatial support and `when` temporal support. Keep excluded locations distinct from included false values and missing data. Require an explicit alignment policy for different grids, intervals or partially intersecting objects. |
| Members | `whose` filters actual members using a condition in each member's scope. Define `without` as a negative selection only where complete evidence supports it. Keep a selected view with original member identities. |
| Aggregation | `by` partitions by an admissible classifier or member. Specify the result shape and support. Treat `summed` and `averaged` as explicit choices and `total` as a reduction over stated support. Define weights, units, empty groups, intensive/extensive rules and the target hierarchy for `down to` before enabling each. |
| Authored outputs | A model that declares a derived output promises that result. Require an exact output contract and avoid applying it twice. Transform a base supplier only through an explicit plan. A derived output cannot silently supply an unrestricted base request. |

## Staged implementation and release gates

Stages 0–2 are shared prerequisites. Start the composer protocol in stage 2 and ship each
operator family with its assisted path and execution tests. Stages 4 and 5 deliver the
building query. Grouping and aggregation can proceed independently after stage 3.

### 0. Prevent silent substitution

Add the regression fixtures below to the language, Resources, Reasoner and client suites.
Detect operator-bearing syntax recursively before the Reasoner discards it. Until a versioned
declaration is available, reject unsupported executable declarations with an operator path and
source diagnostic. Cover model admission and builder calls as well as direct requests.
Keep syntax inspection and source editing available. A client with the original declaration
must detect a server that returns only its base.

**Verify that filters cannot disappear.** Plain Height still resolves. Neither threshold can execute as plain Height, even
with a warm base cache. A model with an unsupported required port cannot be published as
executable or silently run with a different input.

### 1. Stabilize the grammar, types and canonical text

Define a shared operator table for spelling, aliases, arity, owner types, operand alternatives,
result type, legal repetition and support requirements. Test both Xtext rules and API enums
against it. Repair `plus`, `!=`, `is`, monetary type mapping, grouping and formatter output.
Make canonical and reference names sensitive to the complete typed operand, including currency
year. Keep accepted input aliases separate from emitted syntax. Apply identical rules to the
standalone grammar and its four host languages.

**Verify structural round trips.** For every operator and the ambiguous pairs above, parse → encode → parse,
adapt → URN → parse and format → parse reproduce the same ordered tree. Distinct scopes,
units and years stay distinct. Malformed input produces located diagnostics without throwing
an internal exception. Rebuild and test the language artifacts consumed by services.

### 2. Carry the expression and teach the composer its structure

Add the expression contract to API/common, Jackson, local and remote Reasoner declaration,
builder operations, model ports and persistence. Define structural comparison for
`SyntacticMatcher` and implement typed `.obs` operator slots and captures in
`ObservationPatternMatcher`. Reject unsupported patterns explicitly. Distinguish references
to classes from observation dependencies during validation and preserve visibility rules.

Extend `SemanticSearchSession.Frame` with the pending operator, owner, required operand kinds,
expected dimensions, bearer, child scope and valid ways to close it. Return those expectations,
diagnostics and completion state in `SemanticSearchResponse`. Keep `acceptsValue` for compatible
clients. Parse one literal with the grammar under the existing input limits. Offer a nested
expression, a category or a quantity only where legal. Preview and validate without submitting
observations. Indicate the active operand and how to return to the parent in both clients.

| Confirmed input in the example | Next assistance |
| --- | --- |
| `presence of (` | Suggest admissible countables. Keep the presence result pending while the group is open. |
| `infrastructure:Building whose` | Suggest qualities applicable to Building. Keep the member as the bearer while composing the condition. |
| `economics:MarketValue >` | Prompt for a compatible threshold. Accept `2000000.EUR@2015` as one quantity. Diagnose an invalid amount or year without discarding the prefix. |
| `2000000.EUR@2015)` | Close the member test and the group. Show that `where` now applies to presence. |
| `where probability of earth:Flood >` | Expect a dimensionless probability in range. Accept `0.7`, then show the complete declaration and its result type. |

**Verify assisted and direct requests agree.** Local and HTTP declaration, builder, `KimModel`, `ResolutionRequest`, copy and reload
agree structurally. Compose the full example token by token, undo across both scope boundaries,
correct a currency, reopen a selection and copy/reparse it. Exercise stale edits, session
recovery, invalid literals and authority aliases. Preserve editor fragment export. Twin
submission requires a complete, supported request in the selected context. Hide unsupported
paths from older clients and reject lossy service combinations.

### 3. Execute a single quality and its model ports

In `ObservationReasoner` and `ResolutionCompiler`, first check for exact derived reuse or a
matching provider. Otherwise plan the undecorated input and apply the remaining ordered
operations once. Carry typed inputs and result descriptors through `ResolutionGraph`,
`DataflowCompiler`, actuator transport and `CompiledDataflow`. Implement arithmetic, numeric
tests, semantic category tests and supported existence checks as non-mutating storage
operations. Compile unit conversions once using `ValueMediation`. Require a pinned
`CurrencyService.Rate` for a currency or price-year change. Keep exchange and inflation separate.
Reject an unavailable conversion, incompatible dimensions or an invalid divisor before writing.

**Verify execution order.** With input 4, `times 2 minus 3` yields 5 and `minus 3 times 2` yields 2. Check strict
and inclusive boundaries, no-data, unit equivalents, dated amounts, category selectors and
the agreed comparison result type. Test direct requests, named dependencies, primary and
secondary outputs, exact derived providers and fallback to base suppliers. Reuse leaves
the stored source unchanged.

### 4. Resolve conditions and distribute values

Plan nested observable operands as child requests, including the observable alternative of
`==`. Resolve a `where` mask once on its parent support and align it before combining values.
Do the same for `when` on explicit time intervals. Start with identical support and reject
unproved resampling. Track the active dependency path across model and operator edges.
Detect cycles, bound nesting and work, share identical children within a compatible scope,
and propagate cancellation, provenance and child failures to one parent activity.

**Verify scope and reuse.** Two ports using the same flood mask resolve it once for the same context. Test
different times and observers, nested conditions, missing models, incomplete coverage,
incompatible grids and a cycle through a model dependency. No recursive work runs in
autocomplete or inside the per-cell loop.

### 5. Select members and compute spatial presence

See [member selection and spatial presence](#member-selection-and-spatial-presence)
for the execution contract and tests. The installed `imod` worldview originally
declared `economics:MarketValue` abstract and required an `EconomicAsset` role.
The local Resources edit makes it concrete and grounds it with
`describes imod:Subject or imod:Agent`. The two branches are alternatives.
A price can now be supplied for a building with no prior asset role.
The proposed implication belongs to the bearer. It stays commented pending
support for role consequences triggered by monetary observations. No role is
created by selection. Other installations need an equivalent worldview change
and concrete suppliers for the example.

### 6. Group and aggregate

See [grouping and aggregation](#grouping-and-aggregation) for the reduction
rules, projected output, coverage checks and regression cases.

### 7. Roll out and verify reuse

**Upgrade from source.** Keep the composer syntax protocol at version 1.
The executable `ValueExpression` is now version 2. Upgrade the API, clients,
Resources, Reasoner, Resolver and Runtime together. Restart the services so
Resources reconciles namespaces from source and the Reasoner rebuilds the
affected static proofs under `source-semantic-obligations-v8-value-reuse`.
Executable fingerprints include the expression version and ordered operations.
Plain declarations keep their previous representation. Redeclare old derived
descriptors and resolve again. Incompatible versions, a missing expression on
a decorated reference and an inconsistent declaration produce diagnostics.
If a historical record has lost both the expression and every marker, only
the original authored declaration can recover it.

**What can be reused.** The owning Runtime issues a bounded, process-local
receipt after commit. A transport marker can disqualify an answer. Only a
matching receipt in the same twin can authorize it. The check covers the
ordered expression, semantic field, geometry, event times, currency evidence,
actual bearer, observer, caller, model visibility and live semantic binding.
A remote registration must match the owning transaction and its visibility.
A rollback issues no receipt. Changes to membership, stored data or scheduling
invalidate dependent results. Publishing another derived quality with only
a bookkeeping change to the parent's child count preserves earlier maps.
An arithmetic expression can create a protected native input with the
same semantics as the original observation. For a plain lookup, Runtime
considers ordinary candidates first, preserving graph order within each
group. Equal coverage and observer preference therefore keep the original
observation ID even if the graph returns the protected input first.
A complete protected answer can still beat a partial ordinary answer,
and a more specific observer can still win. Once a complete plain
observation wins, Runtime skips a receipt lookup for inputs that cannot
improve its observer preference. Explicit value inputs, member requests
and expression results always require their own valid receipts.
An unchanged native leaf can survive a new
cutoff when its observation is still current. Losing the receipt through
eviction or a Runtime restart forces fresh resolution. A changed Reasoner
session or knowledge revision also causes a miss.

**Source freshness.** At most once per retained value cycle and caller,
Runtime asks each advertised Resources supplier for a compact revision.
The supplier checks read access once per project and hashes the visible
namespace identities, projects, scenario and activation flags and source text.
Namespace and supplier order do not matter. An unchanged save or a Resources
restart with the same service identity and sources can preserve the answer.
A change to either condition supplier invalidates the answer even when the
submitted expression has not changed. The revision is deliberately broad.
Edits to other readable models, including text-only changes, can also force
recomputation. Plain requests without value dependencies incur no revision
request. A missing, old or unreachable supplier disables reuse between cycles.
Fresh discovery remains usable in its issuing cycle.

Portable occurrence plans carry the catalog digest. Runtime checks it once
per restored tree and requires fresh planning for missing or stale evidence.
A serialized plan cannot issue a result receipt. Admission and observation
authorization continue to use the current execution context.

**Live regression fixtures.** Run the authenticated local VXII stack with the
two private building namespaces. Use `-Dklab.services.localOnly=true` on the
validation client to limit service discovery to this process's local stack
without editing engine preferences. Use [VxiiSuiteProfile](../tools/validation/VxiiSuiteProfile.java)
with a fresh output directory, `full`, the pass count and a fixture path.

- [Repeated query](../tools/validation/value-reuse/testsuite.kactors) checks the
  committed ID and cell, then changes one cutoff at a time.
- [Supplier restart](../tools/validation/value-reuse/Run-ValueRestart.ps1)
  runs the [restart testcase](../tools/validation/value-reuse/restart.kactors).
  Pass the Runtime classpath and a fresh output directory as for live saves.
  Restart only Resources during the 120-second pause after Runtime prints
  `VXII_VALUE_RESTART_RESOURCES`. Keep the model sources and user unchanged.
  The driver checks the local process identities and the accepted Reasoner
  generation on port 8091. A changed generation requires recomputation.
  With the same generation the map must retain its ID. Both paths must reuse
  the resulting map on one more identical request.
- [Live saves](../tools/validation/value-reuse/Run-ValueEdits.ps1) runs
  [the edit testcase](../tools/validation/value-reuse/edits.kactors) against
  a temporary private namespace. Pass `-RuntimeClasspath` pointing to the
  packaged Runtime jars with a trailing `/*`, `-RuntimeOutput` pointing to
  the running Runtime's redirected stdout and `-OutputDirectory` naming a new
  directory. The driver requires PowerShell on Windows and Java 21. It refuses
  to replace an existing namespace and checks ownership before each write and
  cleanup. Keep these disruptive checks separate from the canonical suite.

## End-to-end acceptance fixture

One submission should produce one parent result with inspectable dependencies. The two
branches can run independently. The parentheses fix where the selections apply.

```text
where → one masked presence map
├── presence on the requested grid
│   └── selected Building footprints
│       ├── discover Buildings in the parent context
│       └── within each Building, test MarketValue > 2000000.EUR@2015
└── mask on the same grid
    └── in the parent context, test probability of Flood > 0.7
```

The storage regression uses one time slice and these cases. The live test also
checks cells that overlap only part of each footprint.

| Building evidence in the cell | Flood probability | Expected result |
| --- | ---: | --- |
| A worth 2,000,001 EUR@2015 | 0.71 | True |
| Another cell of A | 0.70 | Excluded by the strict flood threshold |
| B worth exactly 2,000,000 EUR@2015 | 0.90 | False |
| Complete discovery, no building | 0.90 | False |
| C with a missing price and no known qualifying building | 0.90 | Unknown |
| A with missing flood data | Unknown | Unknown |

Resolve the flood field once and the price once per distinct building needing evaluation.
A's price is shared across its cells. Add an overlapping qualifying and nonqualifying pair
to check existential presence. Vary only the price threshold, then only the flood threshold.
Verify which child results are reused. `@2015` is the currency base year. The observation
time comes from the context. A missing required supplier fails with the child path and
cannot produce an unfiltered map.

## Verification of stage 2

The declaration fixture uses the Observable and k.IM parsers, the Resources adapter,
an in-memory OWL ontology and the Reasoner declaration and builder implementations.
Service discovery, the search vocabulary and the ontology are controlled by the fixture.
The HTTP test runs the Java client against a loopback handler with the service mapper.
It checks both declaration endpoints, a nested builder operand and every composer edit.
A response missing either the full expression or its outer clause is rejected.
The tests also compare model ports, a copied observable, an observer refinement,
a serialized `ResolutionRequest` and a reload from the full URN. The persistence check
uses the same URN lookup as graph restoration. It does not start a graph database.

The selected Maven suites passed 220 tests across the API, common transport, services core,
Reasoner, Resolver, Resources and Runtime. The IDE composer suite passed 53 tests. The
web client passed its type check and 50 Playwright tests in Chrome. The optional live
Reasoner test was skipped. The browser test uses a transport fixture to check both
thresholds and the return to the outer scope. The loopback test checks those edits
against real declaration and composition code.

For a control, 100 declarations of `test:Height` used 100 Resources calls, 2,500
instrumented Reasoner invocations, 1,941 bytes per request and 892 bytes per response
both before and after stage 2. After one warm-up, the median of four batches was
140.5 ms before and 128.4 ms after. This is a local regression check. Machine load
affects timing. Live service and multi-member benchmarks require a running deployment.

## Verification of stages 0 and 1

Built and installed all five Xtext artifacts locally with Java 17 and Tycho.
The Java 21 checks use controlled descriptors, an in-memory OWL ontology,
the service Jackson configuration and a loopback HTTP server. The building
query retains both comparisons through formatting, URN generation and JSON.
At the end of stage 1 the Reasoner rejected the outer `where` before compilation.
Removing it left a rejected `whose` in the presence operand. Stage 2 moved this
guard to execution and retained it for concept-only conversion and model admission.

For the plain-declaration check, each batch ran 100 calls to
`ReasonerService.declare` for `test:Height`. After one warm-up batch, the
median of four batches was 329.7 ms before and 193.1 ms after. Both runs
made 100 Resources calls, recorded 2,500 invocations on the instrumented
Reasoner per batch and serialized 1,941 request bytes and 892 response bytes
per declaration. These are local fixture counts. Timing varies with machine
load and does not establish a production speedup.

## Baseline evidence and limits

Reviewed the local `develop` checkouts of `klab-languages` at `f406778`,
`klab-services` at `0f0191618` and `klab-ide` at `18040aa`. Names and line references
above identify source in those snapshots. The older `klab` repository was consulted only
for historical comparison semantics.

- Ran local Java 21 probes with compiled checkout classes and the configured Jackson mapper.
  Used `ObservableStandaloneSetup` and `KimStandaloneSetup` with controlled descriptors,
  `ObservableSyntaxImpl` and `NamespaceSyntaxImpl`, then `LanguageAdapter`. Wrapped the
  example in a private namespace as a model head and separately as a named dependency.
  Compared operator owner, order, operand kind, amount and year before and after JSON and
  URN reparsing. Used separate namespace parses for the generated-name comparisons.
- For declaration, used an in-memory OWL ontology following `CollectiveReductionSemanticTest`,
  real `ReasonerService.declare` and `SemanticsBuilder`, mocked service lookups and a fresh
  `ObservationImpl`. Serialized the transport observation in a `ResolutionRequest`.
- Six existing focused tests passed through the JUnit launcher. They covered
  `ValueOperatorRetentionTest`, two `SemanticTranslationTest` cases for reparsing and
  subjective operands, both `SemanticSearchTransportTest` cases including loopback HTTP,
  and `SemanticSearchSessionTest.valueOperatorsRequireAValueAndRejectInjectedExpressions`.
  These tests do not assert preservation of the resolved constraints.
- The baseline audit preceded the implementation and timing checks above.
  The tests do not exercise a live service stack, a production worldview, JavaFX,
  a web browser or persistent twin execution.
