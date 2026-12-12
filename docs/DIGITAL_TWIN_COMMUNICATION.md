# How digital twins communicate

A **source** owns observations and decides who can read them. A **consumer** can
use those observations in a calculation or subscribe to events. The consumer owns
the new result, its history and any work performed by its handlers. Following an
input never grants write access to the source.

For example, a surveyor publishes elevation. A flood service computes water depth
for the same site. The service can update that calculation automatically when the
survey changes. A storm is different. Each newly observed storm has an identity
and can trigger an action even if the latest elevation stays unchanged.

## Who can connect

The creator administers a twin. A different organization can consume it
under its own Hub account. A source may authorize a named account or a
[Hub group](TWIN_LINK_PERMISSIONS.md#manage-access-through-hub-groups) for
particular observations and operations until an expiry. Membership gives
each person their own access. A personal rule takes precedence, and
overlapping active group rules block a link. A composed source can offer only
its own publications or also disclose its upstream routes. Every included
origin still checks the reader independently. Releasing a retained
calculation to another account also requires approval from the providers
that contributed to it, including earlier hops. See
[sharing twins between organizations](TWIN_LINK_PERMISSIONS.md).

A local watch still belongs to the owner of the receiving twin and its
local composition. To watch a partner's storm feed, include it in that
composition with permission from the partner and the original source.
Watching a feed gives no right to publish results back or open a partner's
private workspace.

## Choose a connection

| Deployment | What crosses the boundary | Who drives the next update | CDS requirement |
| --- | --- | --- | --- |
| Standalone or project-deployed twin | Its own observations, schedules, model permissions and behaviors | Its Runtime | None |
| Guest publication | The owner's selected public view | The reader refreshes the view | None |
| Independent template instances | The project recipe is run for each visitor. No ongoing connection to the template or siblings exists | Each instance works independently | None |
| Live hierarchical template | All committed parent observations are readable in a private child. Eligible computational dependencies, native event facts and client change notices flow down | Parent commit and child owner reconnect | None. Parent and children share a Runtime and graph |
| Fixed-host read-only composition | Authorized headers and links from original sources and upstream publications. Watches can deliver revision notices, registrations and modeled event phases | An authorized refresh or a delegated follower | Optional with known routes |
| Fixed-host scientific composition | Selected, revision-bound inputs from whole native or composed roots and durable calculations on the combined view | Delegated replay on the composing Runtime | Optional with known routes |
| Federation of independently hosted compositions | One cursor per distinct origin, including each remote parent's own publications. Shared events retain their original identities. Calculations can consume the results of other calculations. | Each fixed host replays its own authorized streams | Optional with known routes to each included origin |
| Composition watched by a deployed twin | A completed revision and each eligible storm registration, start and end to authorized handlers. Reading values requires a separate authorized operation | Publication on the watcher's Runtime | None for the watch itself |
| Operator-managed host replacement | The right to advance one flat, on-demand read-only composition on shared storage | The new writer after fencing and confirmation | Required, with ZooKeeper quorum |

Older frozen template generations stay frozen. A new publication establishes a new
generation. A sandbox URL reopens the existing sandbox. Only a template launch URL
creates instances. There is one live parent layer. Use a federation for independently
operated sources and a pool of templates for multiple groups of private users.

## What makes a calculation reactive

A semantic assertion that elevation `affects` flood risk describes a possible
influence. To execute a particular model, the Runtime also needs its bound inputs,
its bearer, its spatial and temporal support, and a way to restore the calculation.
Two measurements at the same coordinates can describe different subjects.

### One parent and many private consumers

1. Deploy a [live hierarchical template](DIGITAL_TWIN_DEPLOYMENT.md#follow-a-live-parent).
   Create a site in the parent and measure its elevation.
2. In a sandbox, use the inherited site as the bearer of the new quality. Resolve a
   model whose named input is that site's inherited elevation. For example, with a
   fixed surface at 110 m, compute `depth = 110 - elevation` in metres. A second
   local model might use `depth` to compute a risk score.
3. When the parent commits new values, the child's scheduler finds its own
   `AFFECTS` prerequisites with newer value revisions. It checks the original
   bearer, current observations, compatible support, saved plan and original
   observer. It opens a fresh execution transaction with the child's project scope.
   It executes each affected target once in dependency order. A downstream
   calculation runs when its input changed.
4. Read the updated result in the child. Elevations of `[100, 90]` give depths of
   `[10, 20]`. A survey of `[98, 88]` changes them to `[12, 22]`. A different
   site's elevation, a rolled-back survey and an unchanged value leave them alone.

The private prerequisite starts at a child-owned graph anchor. The parent cannot
traverse it to find a child's results. Child project models and private namespaces
retain their original visibility. No sibling inherits a child's work. The scheduler
does not copy or execute the parent's producers. A descriptive edge alone cannot
create a model, and a missing portable plan needs fresh resolution. Resolve old
calculations again to create bindings that predate this feature.

**Freshness.** The parent and child commit separately. The parent can be newer
than the last successful child result. The child commits changed values, provenance
and the consumed input versions together. If either side moves during execution,
the pending calculation can retry against the new state. A closed sandbox catches
up on an authenticated owner reconnect. A metadata edit refreshes the view without
scheduling the calculation. Multiple surveys may coalesce into the
latest state. Use an event handler when each individual occurrence matters.
A current-state update needs no invented simulation date. A timed input carries
its modeled instant. Each twin retains its own clock and execution queue.

### Independent sources and one result owner

Call the combined twin **C**. Use `a.connect(b, requestId)` for two roots or
`a.connectAll(List.of(b, d), requestId)` for a wider composition on A's Runtime.
To run C on a separate Runtime, use `a.connectOn(coordinator, b, requestId)`
or `a.connectOn(coordinator, List.of(b, d), TwinComposition.Mode.SCIENTIFIC, requestId)`.
Keep the coordinator, order, mode and request UUID on retries. Bind an independent Hub grant to C,
obtain consent from every source and bind the model and authority revisions.
Follow the [worked publication example](FEDERATED_TWINS.md#compute-and-retain-an-observation).

For example, one provider supplies water surface heights of `[102, 100]` m and
another supplies elevations of `[100, 90]` m. A third provider may contribute
additional observations to C. Bind the first two ports to the same authority
identity and aligned grid. Depth changes from `[2, 10]` to `[2, 5]` and then
`[2, 2.5]` as the second elevation changes from 90 to 95 and 97.5 m. No input
port is required for unrelated content from the third provider.

C publishes a **cut**, an ordered list of complete source transaction positions.
A source observation has a stable local ID for its origin, generation and key.
Independent sources can use the same local number. The authority match identifies
a common bearer. The model's named ports identify its computational prerequisites.
An authorized `getLinks` walk on a current result or projected input exposes these
ports as incoming or outgoing `AFFECTS` links. The current supported calculations
are the aligned numeric models described in the
[implementation contract](FEDERATED_TWINS_IMPLEMENTATION.md). An input may
be a native observation or a result published by another composition.

For example, create E on a second Runtime with
`c.connectOn(secondHost, a, anotherRequestId)`. E subscribes to C's own
publications and the original source feeds. A is already present through C,
so it has one position in E's cut. A model in E can subtract C's depth from
surface height. The second cell then reads 90, 95 and 97.5 m as the three
depth revisions arrive. Bind both models independently and authorize the
study area under the same bearer identity. A watch alone does not establish
a computational input.

The hosts need no shared graph or clock. E can see a new elevation before C
publishes the matching depth. With provenance permission, the graph in E
shows the named incoming dependencies of the projected depth when their
heads match. Any new calculation in E follows its own declared inputs.
An update flows downstream along those bindings. It cannot change a
provider's original values or feed back into its own ancestry.

A scientific follower advances one contributing source transaction at a time.
Concurrent changes on different sources can produce successive complete cuts.
A pending output holds the next advance. Readers can encounter a pending response
while the output is rebuilt. The last successful computation or reuse releases the
watch notification for that cut. A retry or restart keeps the output observation ID
and creates a new activity and immutable value revision only for a new computation.
Source and provider permissions are checked again. Loss of required history stops
replay and requires an explicit new baseline.

## Earthquakes, storms and other observed events

### Native events

A child can declare a semantic handler such as `@handle({{ earth:Storm }})`
in its own behavior. Use a concept present in the deployment's worldview.
[Native event handlers](AGENT_COMMUNICATION.md#live-parent-events) support
registration and modeled phases. The parent's clock controls offsets on parent
occurrences. A handler's own perception and access rules still apply. The
child can record a new local consequence without changing the source event.

### Federated registrations across hops

Consider three sources, two compositions, a forecasting service and its sandboxes.

```text
weather B ──┐
            ├─ C = A + B ──┐
basins A ───┘              ├─ E = C + D ── watch ── forecast ── same-owner sandbox
stations D ────────────────┘
```

1. Create C on one Runtime and E on another as [nested compositions](FEDERATED_TWINS.md#nest-a-composition-or-move-its-host).
   E follows A, B and D directly and opens a publication stream on C. It can
   therefore replay B even if C has yet to poll B. A shared origin has one
   cursor in E. C must still be active and accessible.
2. Deploy the forecast project on E's Runtime. Declare a bare event handler for
   registrations, or `@handle({{ earth:Storm }}, phase = BOTH)` on each station
   behavior to react when the storm starts and ends. Optionally add
   `@handle(CONTEXT_FEDERATION_ADVANCED)` for general revision notices.
3. As the same authenticated owner, [install the watch](FEDERATED_TWINS.md#notify-a-deployed-twin)
   with the forecast and E context IDs. Install a watch for each independent
   receiver. A watched live template can also deliver events to its own
   same-account children. A visitor with another account must obtain their own
   authorized composition and watch. No upstream or sibling broadcast occurs.
4. Refresh E or delegate its expanded source list to follow it after disconnect.
   C can remain on demand or follow its own sources. Use separate grants for C
   and E. Include C's publication stream in E's grant and allow `EVENTS` at B.
5. Register a **new individual event** at B. Confirm one semantic registration per
   recipient subscribed to registration even when it watches both C and E.
   Advance B through the start and end. Expect one callback at each committed
   boundary for each eligible station subscribed to both phases. To recognize
   one storm across views, use `data.sourceEventId`. It contains the native
   twin UUID, generation and observation key. Check `sourceContextId`,
   `sourceRevision`, `sourceSequence`, `originId` and `observableUrn` in `data`.
   An `observationId`, when present, addresses the delivering composition. A
   transient observation may already be absent when its handler runs.

Only authorized event headers participate. The source must mark the observation
as an individual event and supply its observable URN. A collection, instantiator
or legacy header without the individual marker cannot trigger a registration.
The initial snapshot establishes a baseline. So does a fresh delegation enrollment.
Install the grant and watch before starting the event feed, or reconcile events
at the source across an enrollment change.
Metadata edits, resnapshotting an existing registration and duplicate paths do
not announce the event again. A new real-world occurrence needs a new source
observation ID. Failed and partial imports remain invisible. Per-phase receipts
live with the receiving context, including across restart.

### Where and when a storm is visible

The source scheduler commits `START` and `END`. Forecast dates, a rolled-back
transition and the receiver's wall clock never trigger phases. A disconnected
host can recover both boundaries in one refresh while the source history is
retained. A storm that was already registered at enrollment can still end later.
Use `data.sourcePhaseId` for idempotent effects per phase and `data.modelTime`
for the source instant in milliseconds. Use a separate action key if both a
semantic handler and a general boundary handler should perform distinct work.

For a federated occurrence the source supplies its authorized geometry. An
observation behavior must perceive an area intersecting the actual shape.
A passive task uses its occupied area. A time-bounded recipient must also
include the phase instant in its time window (start inclusive, end exclusive).
A station outside a curved track receives nothing even inside its bounding
rectangle. A station that moves outside between phases can receive the start
alone. The Runtime checks perception at enqueue and again on delivery. A
matching local ID or monitoring flag cannot turn an off-path observation into
a recipient. Twin-wide handlers deliberately cover the whole authorized feed.

Model the storm's footprint at the source. A single corridor represents its
whole swept area. For location-specific arrival times, publish the corresponding
time-bounded segments as individual occurrences. The receiver neither predicts
a trajectory nor schedules federated offset alarms. A handler decides the local
consequence. A storm alone creates no computational dependency.

For unattended delivery, include `HEADERS` and `EVENTS` for the relevant source
in **both** the Hub grant and its source policy. An older or header-only route
can announce a registration to a context behavior. It supplies no spatial proof
or modeled phase. Interactive access uses current source authorization. The
recipient journal retains authorized geometry for perception checks. Ordinary
projection metadata, handler data and AMQP hints omit the shape. Watches do
not distribute values, private models or credentials.

## Delivery, recovery and operations

| Channel | Durable evidence | Recovery |
| --- | --- | --- |
| Parent value publication | Parent input version and last version consumed on each private edge | Reconcile on commit or owner reconnect |
| Native or federated behavior event | Recipient's pending journal and behavior checkpoint | Resume under the original authority within journal retention. Make external actions idempotent because a crash can follow delivery and precede checkpointing |
| AMQP `UpstreamChanged` | A small client invalidation hint on the destination exchange | Reopen or refresh the authorized view after a broker gap. The hint contains no values or credentials |
| Remote source to C | Authorized snapshot, paged changes, per-source cursor and generation | Retry the same composition request or let the follower resume. Do not silently skip a lost event or calculation history |
| C to result reader | Output ID, port revisions, activity, authority evidence and predecessor | Recheck access and request the latest successful result or a specific retained version |
| CDS | Certified service routes, time-limited leases and managed writer epochs | Restore quorum and verify the current host and epoch before a managed transfer |

See [deployment scenarios](DEPLOYMENT.md#federated-twins), [capacity and monitoring](FEDERATED_TWINS_OPERATIONS.md#7-monitor-the-running-system)
and [API and storage details](FEDERATED_TWINS_IMPLEMENTATION.md), including the
[Neo4j restart checks and measurements](FEDERATED_TWINS_IMPLEMENTATION.md#cross-twin-regression-checks). The coordination
service never brokers observations, executes models or replaces a source journal.
