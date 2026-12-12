# Agent communication in a digital twin

A bound k.Actors behavior can react to committed changes, subscribe to an individual modeled event by
semantics, and find peers through the Context actor. The context behavior's `self` is the unfocused
Context peer. Observation behaviors can borrow their Context peer with `context.current`.

A preserving stop retains the handler's state, subscription and consumed position. On restart the
Runtime checks the original principal, issuer and source revision and runs `resume` before delivering
pending work. Direct `tell` and `ask` use the recipient's current incarnation.
[Agent messages](AGENTS.md#43-agent-messages-and-handle) ·
[Binding lifecycle](PERSISTENT_TWINS.md#context-behavior)

## Which actors receive which events

Declaring an effective `@handle(TYPE)` opts a bound actor into that type. Inheritance and overrides
select one handler, as they do for custom messages. An actor declaring no canonical handler receives no
context events.

| Subscriber | Default audience for each declared type |
| --- | --- |
| Context behavior | All matching facts visible to its original principal in this twin. Its `self` is the unfocused Context peer. A context-level `task` has the same event visibility under that principal and retains read-only twin access. |
| Behavior on an agent observation | Facts about its own observation and facts inside that agent's committed perception. Relationship and membership events also require visibility of the parties disclosed. A clock subscription follows the agent's perceived modeled time. |
| Task on a passive observation | Facts about its host observation, including its visible membership changes. A clock subscription covers its host's modeled interval. A task has no independent observer perception. For a forwarded occurrence it uses the host’s occupied geometry. |

A binding can narrow a subscription by subject, semantics, area or modeled interval. A
wider monitoring assignment, including twin-wide coverage for a particular event type, requires an
explicit grant from the twin owner within the original principal's existing read rights. Declaring a
handler or borrowing a differently focused Context peer confers no additional visibility. Unbound session
agents continue to use direct messages. A monitor cannot bypass the spatial check for a forwarded occurrence.

### Canonical event catalogue

The Runtime publishes seven canonical event types. Each has the same durable envelope and its own
`data` fields.

| `@handle` constant | When the fact becomes visible | Event-specific `data` |
| --- | --- | --- |
| `CONTEXT_OBSERVATION_COMMITTED` | An observation first becomes visible to authorized graph queries, or a commit updates its observable state, occupied geometry or data revision. Emit once per observation per commit. | `observationId`, canonical `observableUrn`, `operation` (`CREATED` or `UPDATED`), and `changed` listing the changed fields. Include a storage revision reference for a value change. For a relationship, use its observation ID for an authorized participant query. |
| `CONTEXT_OBSERVATION_CEASED` | A committed cessation changes a current observation to historical. This is its lifecycle event for that commit. Match perception against the last visible occupied footprint. Retirement also stops the subject actor, so another subscriber must handle any cleanup that requires delivery. | `observationId`, `observableUrn`, the cessation `activityId`, and the effective modeled time when recorded. Keep scientific evidence in its authorized provenance record. |
| `CONTEXT_TIME_ADVANCED` | The twin's committed modeled-time frontier moves forward. Emit once for the advance, after the facts made visible by that advance. Rebuilding the scheduler and completing several registrations at the same instant generate no extra ticks. | `from`, `to` and a timeline identifier. An interval subscription matches an advance that crosses it. Both endpoints are modeled instants. |
| `CONTEXT_FEDERATION_ADVANCED` | A [watched composition](FEDERATED_TWINS.md#notify-a-deployed-twin) publishes a new coherent revision. Use a context behavior for this twin-wide fact. | `sourceContextId` and `sourceRevision`. Read the composition through its authorized API. |
| `CONTEXT_COHORT_MEMBERSHIP_CHANGED` | A commit adds or removes a member. One record per changed pair keeps payload size bounded. Deliver to a subscriber that can see the cohort and member and whose scope includes the member or the monitored cohort. | `cohortId`, `memberId`, `operation` (`ADDED` or `REMOVED`). Removal uses the last visible membership. |
| `CONTEXT_PERCEPTION_CHANGED` | A committed observation, reuse, query or explicit edit actually changes an observer's perceived extent. Deliver to that observer and authorized context monitors. | `observerId`, `previousRevision` (nullable on first assignment), `revision`, and `dimensions` such as `SPACE` or `TIME`. Fetch geometry separately if needed. |
| `CONTEXT_OCCURRENCE_BOUNDARY` | The scheduler commits `START` or `END` for an individual modeled event. Match the event's occupied support and boundary instant. This lets a behavior react to a flood starting even when the clock also advances. | `observationId`, `observableUrn`, `boundary`, `instant`, and the scheduler's stable `boundaryId`. |

Within one graph transaction, repeated links of the same cohort and member produce a single addition.
Opposite changes to the pair cancel. Different cohorts have distinct event IDs even when the member
and commit are the same. A removal records the parties' last visible footprints. A `:subject` filter
can name either the cohort or the member. For a pending modeled event, cohort membership becomes
visible at the successful `START` commit. When a subscriber requests membership, the Runtime
reads the existing placements for all starts in that transaction in one graph query. Retiring a
pending event before that boundary produces no public membership removal.

Perception revisions belong to the observer. The Runtime compares the committed extent with its
previous extent and lists the dimensions that changed. Reapplying an equal extent preserves its
revision. The first assignment has a null `previousRevision`. Other observation actors need an
explicit monitoring grant to receive another observer's perception changes.

An occurrence boundary carries the scheduler journal's `boundaryId` and modeled `instant`. A
`:during` filter includes a boundary at its lower limit and excludes one at its upper limit. A
`BOTH` semantic handler and a canonical boundary handler can subscribe independently.

A rollback, an unchanged write or an intermediate commit produces no fact. Membership, perception and
cessation use their specific types. A commit that also changes a quality value yields a distinct
observation update with the same commit ID. A pending modeled event becomes eligible at its visible
boundary. The clock event needs a persisted twin-wide frontier because individual scheduler registrations
can advance independently. A relationship uses the observation lifecycle, with ordered source and target
for a directed relationship or unordered participants for a bond. Reopening an actor changes its
directory entry while preserving its observation identity.
[Relationship observations](CONNECTION.md#persistence-and-queries) ·
[Perceived geometry](OBSERVERS.md#perceived-geometry-and-notifications) ·
[Occurrence boundaries](OCCURRENCE.md#individual-event-production-and-boundaries)

### Reacting to an individual modeled event

A semantic literal selects a resolved individual event by meaning. The Reasoner admits an event
concept and matches specializations. For example, a handler for `earth:MeteorologicalEvent` receives
an individual `earth:Storm`. A bare literal runs at the commit that registers the individual, even
when its modeled start lies in the future. A collective event instantiator produces individuals that
can trigger the handler. Rolling back their creation discards their notifications.

| Declaration on the event literal | When the action becomes eligible | Value of the action argument `phase` |
| --- | --- | --- |
| No phase, or `phase = REGISTERED` | First committed registration | `REGISTERED` |
| `phase = START` | Successful modeled start boundary | `START` |
| `phase = END` | Successful modeled end boundary | `END` |
| `phase = BOTH` | Each successful boundary in order | `START`, then `END` |
| `phase = BEFORE_START, offset = 1.hour` | Modeled start minus the positive duration | `BEFORE_START` |
| `phase = AFTER_END, offset = 1.hour` | Modeled end plus the positive duration | `AFTER_END` |

```kactors
@handle({{ earth:MeteorologicalEvent }}, phase = BEFORE_START, offset = 1.hour)
action prepare(storm, phase):
    set expected_storm [storm.data.observationId]

@handle({{ earth:MeteorologicalEvent }}, phase = BOTH)
action boundary(storm, phase):
    set last_boundary [phase.value]
```

The optional formal argument named `phase` receives a k.Actors constant. The ordinary payload
argument receives the envelope. Its `data` contains `observationId`, `observableUrn`, and the phase
name. Timed notifications also carry `modelTime` in epoch milliseconds and shifted notifications
carry `offset` in milliseconds. One event can match multiple distinct declarations on a binding.

The scheduler uses modeled time for preparation and cleanup. Registration records shifted
notifications with the individual and its eligible subscribers. A lead time already passed on the
committed clock is skipped. A preserving restart retains future notifications. Advancing across
several boundaries orders the pending actions by modeled instant. An offline actor can receive a
retained preparation notification after reconnecting, so handlers that act on wall-clock deadlines
should compare the modeled instant with their own deadline.

### Payload and handler contract

Every event carries `type`, `schemaVersion`, an immutable `eventId`, `contextId`, `commitId`, UTC
`recordedAt` and typed `data`. Phases and clock advances with a modeled instant also expose
`modelTime` in scheduler epoch milliseconds. The Runtime assigns each fact its own ID and
preserves it across subscribers, retries and restarts.

```json
{
  "type": "CONTEXT_OBSERVATION_COMMITTED",
  "schemaVersion": 1,
  "eventId": "watershed.example/418/CONTEXT_OBSERVATION_COMMITTED/92",
  "contextId": "watershed.example",
  "commitId": 418,
  "recordedAt": "2026-12-02T10:15:00Z",
  "data": {"observationId": 92, "observableUrn": "earth:Region", "operation": "CREATED", "changed": ["observation"]}
}
```

An action receives the envelope as its ordinary payload argument. Small references keep observations,
rasters, credentials and live handles off the event stream. A later authorized query sees current state
unless it explicitly requests an available revision. The Runtime currently writes and reads schema version 1.

```kactors
@handle(CONTEXT_OBSERVATION_COMMITTED)
action observation_changed(event):
    set last_subject [event.data.observationId]
```

Canonical names are accepted on handlers and reserved to the hosting Runtime as a publisher. Dispatch
verifies the producer and binding generation before invoking the action. A user-sent custom message with
the same spelling is rejected. For these notifications the reserved `sender` argument is empty. Direct
peer messages keep their sender and correlated reply behavior. Requests, handler-directed tells,
console input and lifecycle commands reach the executing actor. Client listeners receive actor reports
and console output. A reply is consumed by its matching request once. Late or duplicate replies are
discarded. Ordinary AMQP publications retain their origin tag and suppress their own broker echo.
The Runtime sends a journal wakeup to its exclusive broker queue. Its one-use ticket belongs to the
current incarnation. Applications can use `eventId` to deduplicate external effects.

## Live parent events

A [hierarchical child](DIGITALTWINS.md#how-a-hierarchy-works) uses the same handlers
for local and parent facts. For example, `@handle(CONTEXT_OBSERVATION_COMMITTED)`
can react to an inherited reading by its usual observation ID. Check
`data.sourceContextId` for the parent and `data.sourceRevision` for the change.
The envelope's `contextId` is the child. Event IDs include the origin so one child
can distinguish local and inherited events. Treat the ID as opaque. An ongoing
subscription begins with new facts. The client can display earlier transitions from
both timelines without submitting past events to a newly installed behavior.

The source write and downstream pending deliveries commit together. Visibility
uses the child's own audience and perception. For a forwarded modeled start
or end, time-bounded recipients must cover the actual instant. An observation
uses its perceived area and a passive task its occupied area. A monitoring
grant cannot override this check. An offset on a parent occurrence
follows the parent's modeled clock. Behaviors and direct messages stay in their
own twin. A handler can add a local result without changing an inherited subject.

The public client hint `UpstreamChanged` only invalidates a cached view. Actor
delivery still uses a private wakeup and a journal checkpoint. A broker reconnect
may coalesce or miss client hints. Reopen to read a fresh view and use the journal
when each occurrence matters.

## Observed events from a federation

Install a [watch](FEDERATED_TWINS.md#notify-a-deployed-twin) on a local composition.
A context behavior can use `@handle({{ earth:Storm }})` with its own worldview's
concept. This receives the registration of an individual storm. A separate
`@handle(CONTEXT_FEDERATION_ADVANCED)` receives a revision notice for each
directly watched view. The composition waits for any pending calculations
on that revision before publishing either kind of notification.

Use `data.sourceEventId` to recognize the same event across compositions.
`sourceContextId` and `sourceRevision` identify the delivering composition.
`originId` and `sourceSequence` identify the source observation and replay position.
The optional `observationId` belongs to the delivering composition.

For a source exporting event evidence, use the same `phase = START`, `END` or
`BOTH` selectors as for native observations. A bare selector still means
registration. Each phase carries `data.sourcePhaseId` and a modeled boundary
carries `data.modelTime`. The general `@handle(CONTEXT_OCCURRENCE_BOUNDARY)`
receives `boundary`, `instant` and `boundaryId` for that same transition.
Subscribing to both mechanisms can run two handlers. Offset alarms remain local
to native scheduling. A context behavior sees the authorized feed. Observation
behaviors and passive tasks need an intersecting perceived or occupied footprint
respectively. This applies even to a monitor and is checked again on replay.
Header-only exports have no shape or phase evidence.

The same account's live child can receive semantic phases through a watched
parent. Register a separate authorized watch for another account. Receipts collapse
duplicate delivery paths to a single occurrence per recipient and phase. Checkpoint
retries can still repeat an external action. See the [multi-hop storm example](DIGITAL_TWIN_COMMUNICATION.md#federated-registrations-across-hops).

## Subscriptions, delivery and restart

1. **Register by durable binding.** Use the twin ID, binding kind (context or observation), permanent
   observation ID when applicable, and event type as the subscription key. Derive the handler list once
   from the admitted behavior and its inherited source revisions. Store the original principal and
   issuer, source proof, filter and delivery cursor. Install the initial interest at the
   binding's creation commit. Eligibility starts immediately after that commit, including facts committed
   while `init` and `main` start. Open delivery once the actor can handle messages. Its own initial state
   is already available during startup.
2. **Change a subscription explicitly.** For example,
   `ctx.subscribe(CONTEXT_OBSERVATION_COMMITTED :semantics {{ society:HumanIndividual }} :match SUBTYPES)`
   refines a declared handler. Filters are `:subject`, `:semantics`, `:match`, `:intersects` and
   `:during`. Repeating a configuration is idempotent. Each pending delivery retains the filter
   in effect at its commit. `ctx.unsubscribe(TYPE)` disables future delivery and cancels outstanding
   unstarted deliveries for that selector. A semantic declaration with a phase uses the same
   `:phase` and `:offset` when subscribing or unsubscribing.
   The twin owner's context behavior can call `self.monitor(ref, TYPE)` to assign a wider monitor, or
   `self.monitor(ref, TYPE, !enabled)` to revoke it. An assignment requires a declared handler.
3. **Record facts in the committing transaction.** Write a durable event record alongside the owning
   change, with a unique source key to make native transaction retries idempotent. Keep ordered
   positions per twin and a deterministic order within a commit. Dispatch
   after commit, outside the graph lock. Consult durable interest by type before geometry work,
   reasoning, serialization or AMQP publication. Suspended subscribers still count. Serialize first
   registration and journal admission against the same twin boundary.
4. **Deliver at least once while authorized and retained.** Use a single ordered delivery stream per
   binding across its subscriptions, with one unacknowledged handler at a time. The Runtime awaits
   handler completion and atomically persists its portable state and consumed position when it retires
   the pending delivery. Broker wakeups do not advance the cursor. If
   the handler made an external change before its position was saved, a retry can repeat the change. Use
   `eventId` as its idempotency key. Publish through the current incarnation and fence stale
   acknowledgements by binding generation. The durable cursor is independent of AMQP delivery tags.
5. **Preserve and reopen.** On a clean stop, stop admitting deliveries to the old incarnation, quiesce
   in-flight work, and checkpoint state and cursors together. On reopening, revalidate the original
   principal, twin and source access. Restore state, invoke `resume` once for that incarnation, attach
   the replacement handle, then release the retained backlog. `init` and `main` run only on first
   activation. The Runtime restores canonical subscriptions. When an upgrade recognizes a canonical
   handler already present in the unchanged behavior, its subscription starts at authorized reopen.
   Earlier unsubscribe choices, pending deliveries and consumed positions survive the upgrade.
   Authored `resume` can still reinstall
   external listeners and timers. An unexpected process death with a binding still marked `RUNNING`
   follows the existing `PAUSED` recovery policy. An old mailbox or an outstanding `ask` never transfers
   to the replacement handle.
   [Existing recovery states](PERSISTENT_TWINS.md#observation-behavior-bindings)
6. **Respect visibility during replay.** Determine eligibility from the committed fact and the
   subscriber's perception or monitoring grant at that revision. Recheck current read rights and the
   current perception or grant before delivery. A later expansion cannot reveal previously invisible
   history. For a still-authorized binding, skip facts outside its current scope, including any with a
   hidden required reference, and advance its cursor. For removals, evaluate the recorded pre-change
   footprint under today's rights. When the original binding authority cannot be revalidated, retain the
   cursor in `WAITING_AUTHORITY`. A changed source stays paused. Completed and retired bindings stop
   consuming. Twin deletion removes their subscriptions and retained events.

The Runtime bounds retained delivery by age and byte budget. The JVM properties
`klab.context.events.hours` and `klab.context.events.maxBytes` default to 168 hours and 32 MiB per twin.
A broker outage retries from durable positions with backoff. An escaping handler failure pauses its
binding with the unacknowledged event. A retention gap pauses delivery with a `REPLAY_GAP`
diagnostic. Operator-driven resynchronization from a snapshot remains a separate recovery operation.

## Finding and contacting peers

Use the Context peer already available as `self` for a context behavior, or borrow one with
`context.current` inside an observation behavior. Discovery runs against committed observations and
currently running bindings of that twin. The existing `ctx.query(AGENT)` returns provenance Agent assets.
Agent discovery needs a separate result and authorization contract.
[Context queries](DIGITALTWINS.md#extracting-assets-with-query)

| Context verb | Result |
| --- | --- |
| `ctx.agents(...)` | A bounded page with `items` and `nextCursor`. Each item carries a stable `ref`, the host observation ID, canonical observable URN, binding kind and optional distance in metres when requested. Default to running agent observations and exclude the caller. `:kind TASK` selects contactable passive tasks explicitly. Address the context actor directly. |
| `ctx.agent(ref)` | Resolve a stable reference to a **message-only** handle for its current incarnation. Also accept an authorized observation or `CONTEXT` for the root binding. Return an empty result for a missing, stopped or undiscoverable peer. A denied caller scope or unavailable backend reports a query error. |

`ref` contains the twin ID and binding identity. Returning references lets a caller select one peer
without opening a broker connection to each match. Persist the reference if future contact is needed and
resolve it again after reconnect or a stale-handle result. The messaging grant covers `tell`, `ask` and a
correlated reply. Start, stop and control remain with the binding authority. Default contact to the same
authenticated principal and issuer within an authorized scope. Cross-principal contact requires an
explicit grant on the receiver. Its behavior calls `ctx.grantcontact(principal, classes)` with the
issuer-qualified `klab.user:<uuid>` and the direct message handlers it accepts. An empty list revokes
the grant. The Runtime checks current access at discovery, resolution and AMQP receipt. A passive task
can use permitted contacts through its read-only scope.
[Current owner handle check](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/digitaltwin/ObservationBehaviors.java)

### Query rules

| Criterion | Semantics |
| --- | --- |
| Perception and focus | For an observation agent, use the represented agent's committed `geometry(PERCEIVES)`. Intersect its permitted space and time with the caller's authorized scope and focus. A narrower proxy or explicit anchor can only narrow the search. Absent or unconstrained perception gives no ambient peer visibility without an explicit monitoring grant. A passive task uses its assigned scope. The root actor can search its authorized twin, and supplies an anchor for distance queries. Directory reads leave the observer's perceived geometry untouched. |
| Semantics and behavior | `:semantics` accepts a semantic literal or resolved observable. `:match EXACT` is the default and compares canonical observable identity. `:match SUBTYPES` also admits candidates whose semantics specialize the requested meaning in the twin's committed worldview. `:behavior` selects an exact behavior URN. `:handles` selects peers that handle a given direct message class and allow this caller to send it. |
| Relationships | `:relatedTo` supplies an authorized observation anchor. `:relationship` selects the meaning of a current, visible relationship observation. `:direction OUTGOING` follows the anchor as source, `INCOMING` as target, `BOND` either unordered participant, and `EITHER` all three. Return the other participant's binding once. Authorize the relationship and its endpoints. `:within` denotes observational containment. A geometric intersection has its own predicate. |
| Distance and area | `:intersects` takes an area. Intersect each target's occupied footprint with the caller's perceived or granted area first. `:near` accepts an authorized observation or geometry. For an observation agent an omitted distance anchor means its **occupied** geometry. `:radius` is a nonnegative length with units and an inclusive boundary. Measure the shortest edge-to-edge horizontal distance to the visible part of the target, zero for intersection. Both shapes are projected to the metric UTM CRS selected for the anchor. Missing target geometry excludes it from a spatial match. |
| Modeled time | `:at` accepts an instant, including `MODEL_NOW` for the committed frontier. `:during` selects overlap with a half-open interval `[start, end)`. Match using the target's committed occupied support at that time and the caller's visible interval. A temporal filter still returns only **currently contactable** bindings. Missing target support excludes that target. Missing anchor, unsupported historical geometry or unavailable modeled clock produces an explicit query error. |

Combine predicates by intersection. Order radius and proximity queries by ascending distance, then by
permanent observation ID to break ties. Otherwise use observation ID order. Start with a default page of
32 and a maximum of 128. Bind an opaque continuation to the caller, normalized filters, graph revision,
binding-directory revision and perception/authority proof. Expire it when the underlying view changes and
let the caller restart the search. Resolve the chosen peer again at contact time.
[Observer geometry](OBSERVERS.md#perceived-geometry-and-notifications) ·
[Directed relationships and bonds](KNOWLEDGE_GRAPH.md#relationship-observations)

An agent can ask the nearest visible human within two kilometres for a status
report. Here `hit.ref` can be saved across restarts. Store application request IDs for operations that
may be retried after a timeout.

```kactors
ctx <- context.current
nearby <- ctx.agents(:semantics {{ society:HumanIndividual }} :match SUBTYPES :handles REPORT_STATUS
                     :radius 2.km :at MODEL_NOW :limit 1)
for hit in [nearby.items] (
    peer <- ctx.agent([hit.ref])
    if [peer != null] reply <- peer.ask(REPORT_STATUS, request_id :timeout 5.s)
)
```

A relationship query can instead use
`ctx.agents(:relatedTo station :relationship route :direction OUTGOING)`, where `station` is a visible
observation and `route` is the resolved relationship observable. Neither discovery verb instantiates,
resumes or moves an agent. If the recipient stops between lookup and send, report unavailability or the
ordinary request timeout. The caller chooses whether to resolve the reference and send again.

## Verification

Run the [live verification harness](../tools/validation/ContextBehaviorLiveCheck.java) from the repository root.
Run `seed` with a private state file, stop the hosting Runtime cleanly, restart it against the same
graph and broker, then run `reopen` with that file. The `cessation` entry point exercises just the
modeled-cessation check against an existing seeded project. Both restart invocations require the same authenticated
principal and the rebuilt parser bundles in the local services. Supply these JVM system properties
on both invocations for the full check.

| Property set to `true` | What the check exercises |
| --- | --- |
| `klab.verifyCommunication` | Federated ask/reply, canonical observation commits, semantic registration, and discovery of both a bound person and a passive task. |
| `klab.verifyPhases` | The context behavior advances modeled time, verifies preparation and start, then reopens with the same storm's end and cleanup pending. |
| `klab.verifyChanges` | With communication, phases and cessation enabled, compare cohort additions and removals, observer revisions and occurrence start/end receipts across a preserving restart. The passive task monitors membership and occurrences. Only the context and the represented observer receive the perception edit. |
| `klab.verifyMonitoring` | The owner assigns both observation bindings as monitors. All three must receive the same commit event ID. A saved peer reference must resolve to the resumed incarnation. |
| `klab.verifyDistance` | The context selects an agent through a parent concept and an inclusive zero-metre radius. |
| `klab.verifyRouting` | A second client listener receives a host status report. One tell and one ask run the target handler twice in total, and protocol traffic causes zero listener callbacks. |
| `klab.verifyCessation` | A testcase publishes a model that requests cessation of a specific committed observation. The context reports the resulting event ID. The next `reopen` checks the saved receipt through the replacement handle before exercising a new cessation. |

On 2 December 2026 the live check used the five rebuilt parser bundles, federated AMQP and a
preserving Runtime restart on `ESA_INSTITUTIONAL.afiv78guk`. The context, bound person and passive
task received commit 19300 before shutdown and commit 19334 through their replacement handles.
All three reported the same event ID for each commit. Storm 19306 delivered preparation and start
before shutdown, then end and cleanup after reopening. Storm 19339 delivered all four phases in
the new process. Both runs received modeled-clock advances, resolved a saved peer reference and
found the person at zero metres through its parent concept. One tell plus one ask invoked the
handler twice on each side. A second client received the host's status report and saw zero
request or reply callbacks.

A separately created persistent twin reported the modeled cessation of observation 19316 at
commit 19323 after its creating testcase ended. Its replacement context handle returned the
same receipt after the Runtime restart. A second model then retired observation 19353 and its
context reported a fresh cessation at commit 19360.

The six-event live check on `ESA_INSTITUTIONAL.bno5a7bek` stopped Runtime process 16100 while
storm 19927 was active and reopened the same twin on process 25300 with the same five rebuilt
parser bundles. The context, person and passive task acquired fresh federated AMQP handles and
reported `resume`. Their saved state, subscriptions and original monitoring grants survived.

| Event | Before shutdown | After reopening |
| --- | --- | --- |
| Membership | All three actors received lake 19922 joining cohort 19920 at commit 19921. A modeled cessation removed member 19937 at commit 19944 in the testcase's own twin. | Lake 19957 joined the same cohort at commit 19956. The replacement cessation monitor returned the saved removal. A second modeled cessation removed member 19975 at commit 19984. Each removal shared its cessation's commit ID. |
| Perception | The context and person 19911 reported the same first spatial assignment, with a null previous revision and revision 1. | The same observer reported revision 1 advancing to 2. The passive task received no perception event on either side. |
| Occurrence | A semantic handler reported storm 19927's registration at commit 19926. Its membership became visible to all three actors with `observed:19927:START` at commit 19931. | All three received `observed:19927:END`. Storm 19961 also stayed out of membership notifications until its start at commit 19965. All three returned the same IDs for its start and end. |

Embedded Neo4j tests cover publication rollback, the subscription birth boundary, canceled
deliveries, atomic cursor and state changes, stale acknowledgements, clock deduplication and
promotion of shifted notifications across suspension. The separate modeled-cessation integration
uses the native commit and checks a distinct persisted cessation for the subject, its dependent and
the incident relationship. Additional native transactions cover repeated membership links, canceled
changes, perception revision reuse, and subscription upgrades. Directed and undirected discovery
tests cover retired links and twin boundaries.

The 13-member instantiation check committed all 13 observations with zero behavior lookups,
launches, event writes and event-state reads on both builds when no one subscribed. After eight
warm-ups, the median of 15 trials was 75.6 ms on the candidate and 78.2 ms and 68.6 ms on the
reference runs bracketing it. With three eligible subscribers, one observed commit produced one
journal record, three deliveries and 381–382 accounted retention bytes in the embedded graph.
With one membership subscriber, two changed pairs in one native transaction produced two rows,
two deliveries and 328 accounted retention bytes. A repeated link and a foreign member added zero rows.

The six-event build repeated the unsubscribed instantiation check. All 13 observations committed
with zero behavior lookups, launches, event writes and event-state reads on both builds. Warm
medians over 15 trials were 111.7 ms on the candidate and 113.3 and 170.3 ms on the two reference
runs that bracketed it.

An embedded Neo4j comparison counted every native transaction query while linking 13 existing
observations to a cohort. Both builds made 67 queries with zero event rows or deliveries when
unsubscribed. With one membership monitor, the six-event build made 71 queries, retained 13 event
rows and 13 deliveries, and accounted for about 2.1 kB. It read each member's visibility in the
existing cohort-lock query. With three warm-ups and seven timed transactions, the unsubscribed
median was 209 ms between reference runs of 316 and 338 ms. The final pending-occurrence guard
reproduced the same query and delivery counts.

On the final Runtime, the fixed selection passed all four assertions in each of four fresh
contexts. Each trial reproduced the reference 13-cell geometry digest, 55 characterizations,
69 `NO_MODEL` jobs and one resolved job. After one warm-up, the three timed trials took
95.522–99.457 s with a 95.975 s median. The reference median was 104.187 s (102.075–117.410 s).
The median span of the 55 characterization completions was 34.653 s on the final Runtime and
36.658 s on the reference. The median time from the last Resolver outcome to the end of the
testcase was 46.443 s and 50.678 s respectively. An earlier six-event build on the shared stack
measured 130.220 s on the same workload.

One additional cold trial stopped at the first selection assertion. A graph lookup for observation
19987 also matched a `Data` node with the same numeric ID. The Reasoner rejected the returned
asset while authorizing the inspector's proof check. That trial is excluded from elapsed-time
comparisons. The shared stack ran with per-call mapping profiling disabled.
[Fixed workload, reference digest and historical measurements](RESOLUTION_PROFILING.md#checking-changes-for-regressions)
