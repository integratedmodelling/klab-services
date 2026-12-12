# Federated twins on a fixed host

A Runtime can present observation headers from independently owned twins as one read-only
view. By default the first source's Runtime hosts the view in the user's default session. Use this
profile to browse observations, inspect membership and participant links, or track published data
heads. A source may also allow access to numeric values and their producing activities.
On a host with scientific execution enabled, C can own a numeric result computed from selected
sources and update it while the Engine is disconnected. [Connect whole
federations](#nest-a-composition-or-move-its-host) to use measurements or
calculated results across independently hosted views. For the difference between
following a measurement and reacting to a new earthquake or storm, see
[How digital twins communicate](DIGITAL_TWIN_COMMUNICATION.md).

For many private experiments following one evolving local source, use a
[hierarchical template](DIGITAL_TWIN_DEPLOYMENT.md#follow-a-live-parent).
One Runtime hosts both the publisher's working twin and the private sandboxes.
A child cannot grant a federation client export rights over the parent. See the
[topology guide](DIGITALTWINS.md#choose-a-topology) for the other sharing options.

**Working across organizations?** Keep separate creator accounts. Decide
which observations and operations to offer, whether to disclose the input
routes and who may receive derived results. Start with the
[link policy and worked examples](TWIN_LINK_PERMISSIONS.md). To give a
team access, name [Hub groups](TWIN_LINK_PERMISSIONS.md#manage-access-through-hub-groups)
in link rules, grant policies and onward approvals. Each member keeps
their own identity, credentials and destination twin.

Administrators can use the [deployment and operations guide](FEDERATED_TWINS_OPERATIONS.md)
to prepare the hosts and verify a connection.

## Connect and browse

Both source Runtimes must support the managed Neo4j source journal. Make every source
visible to the chosen host through the caller's service advertisements or CDS.
Attach both sources normally, including any
desired focus or observer selection. Save a fresh request UUID before the first call.

```java
ContextScope composed = left.connectReadOnly(right, requestId);
var cut = host.compositionOutcome(requestId, user);
var first = composed.getDigitalTwin().getKnowledgeGraph().query(Observation.class, composed)
    .order("name").limit(20).atProjectionRevision(cut.projectionRevision()).run(composed);
```

The coordinator can also be a third Runtime. Choose an authenticated
`RuntimeService` that can reach every input. For example, a regional operator
can keep a view of independent river and weather networks close to its users.
Use one of these alternatives, with a different UUID for each new view.

```java
var regional = left.connectReadOnlyOn(host, right, regionalId);
var wider = left.connectOn(host, List.of(right, gauges), TwinComposition.Mode.READ_ONLY, widerId);
var scientific = left.connectOn(host, right, scientificId);
```

The client opens and attaches the view on `host`. Use that same service for
outcome, refresh, watches and deletion. Persist its ID along with the UUID,
mode and ordered inputs for retries. Each host has its own request registry.
The `klab-ide` context wrapper forwards the same methods.
Changing the destination of a retry can create another view. Use managed
handoff for a move. A dedicated host with stable routes needs no CDS.

In a subsequent page, set the offset, keep the same ordering and pass the same projection revision.
The returned observations have IDs and URNs in the composed twin. Their metadata identifies
the source twin, generation and numeric observation ID. Two source observations numbered 7
therefore remain distinct. The outcome lists source sequences in left-to-right order.

## Retry and refresh

If the creating request times out, repeat it with the original UUID and the same selections.
The host can return a pending outcome while its private import progresses. Only an active outcome
contains an attachable context ID. After a Runtime restart the same UUID resumes at its committed
page. A second UUID creates a separate twin.

Call `host.refreshComposition(requestId, user)` to read changes from the source journals. A
changed cut gets a new projection revision. Restart a paged query at its first page if the
previous revision has expired. On a header-only view without semantic subscribers,
an expired cursor can be recovered by re-enrolling the selection. Observations
from the same origin and generation retain their composed IDs. With retained
calculations or an event subscription the host stops on a history gap. Reconcile
the missed work with the providers and establish a new baseline. A source outage
can delay a read or refresh.

The creator needs current access to every selection, including when reusing an existing
attachment. Source owners control federation access through their
[link rules and delegated policies](TWIN_LINK_PERMISSIONS.md). Ordinary native
access rules also apply.
The provider checks all authorities on graph reads, reconnects and active outcome lookups.
Previously returned data remains in the recipient's possession.

## Notify a deployed twin

A deployed twin or private sandbox can react when a local composition publishes
a new revision. For example, a basin model can request another calculation after
either agency updates the joint view. The receiving twin keeps its own models,
lifetime and writable results. The composition retains control over each read.

1. Sign in as the owner of the deployed twin and the creator of the composition.
   Both must be on the Runtime handling the request. Obtain the deployed **twin ID**
   and the active **composition context ID**. The launch link, job ID and composition
   request UUID identify different objects.
2. In the receiving context behavior, declare `@handle(CONTEXT_FEDERATION_ADVANCED)`
   for complete revisions, a bare semantic selector such as `@handle({{ earth:Storm }})`
   for individual registrations, or `@handle({{ earth:Storm }}, phase = BOTH)`
   for modeled start and end. Read `data.sourceContextId` and
   `data.sourceRevision` from the [event envelope](AGENT_COMMUNICATION.md#payload-and-handler-contract).
   Make external writes idempotent using the event ID.
3. Send an authenticated `PUT` without a body to
   `/api/v1/twin-deployments/{id}/federated-events/{composition}`. Encode each ID
   as a path segment. Runtime checks every source selection, verifies the same
   issuer and account on both twins, and records the subscription. Success returns
   HTTP 204. Repeating the request leaves a single watch.
4. Refresh the composition or configure [delegated following](#let-c-follow-the-sources-after-disconnect).
   A revision handler gets one signal per completed cut, after pending results are ready. The watch starts with future
   revisions. A partial import, unchanged refresh or failed transaction emits none.
   A watch alone does not start a background follower.
5. Send `DELETE` to the same path to stop future events. Removal does not require
   any source to be online. Previously journaled signals remain subject to the
   recipient's retention and replay rules.

A revision notice discloses the composition ID, revision and timing. A semantic
registration also carries the event's observable, origin identity and sequence.
Use `data.sourceEventId` to identify a storm and `data.sourcePhaseId` to deduplicate
actions per phase. Subscribe before the source commits the relevant transition.
For unattended spatial and phase delivery, authorize `EVENTS` alongside `HEADERS`
on the relevant leaves. Observation handlers need intersecting perception.
A watched live parent can pass events to
its same-account children. Revision notices go to direct watchers. A visitor with a
different account needs a separate authorized view and watch. No watch transfers
values, credentials or model permissions. See the [storm example across hops](DIGITAL_TWIN_COMMUNICATION.md#federated-registrations-across-hops).

## Detach or delete

Closing the peer leaves the durable composition available for reconnection. Call
`host.deleteComposition(requestId, user)` to delete an active twin or abandon a staged import.
Deletion retires the request and releases each source export lease. If a source is unreachable,
retry deletion with the same UUID. The original source twins keep their own lifetimes.

## Let C follow the sources after disconnect

1. Connect the sources and read the ordered source cuts from the active receipt. Keep the
   composition request UUID and the C context ID.
2. Authenticate to the Hub and issue a grant naming C, its Runtime, all selected source
   routes and their exact twin and generation UUIDs. For nested views, use
   [the final root's lineage](FEDERATED_TWINS_IMPLEMENTATION.md#discover-a-composed-input)
   to identify the routes for each position. Request `HEADERS` for following changes,
   `VALUES` for numeric windows and `PROVENANCE` for production receipts as needed.
3. Each source owner records consent on their own Runtime for the grant, grantee, C, selection,
   expiry and permitted operations. The owners can grant different access.
4. Call `host.bindCompositionDelegation(requestId, grantId, user)`. C re-enrolls its source
   leases with the delegation and preserves its observation IDs. The host can then follow all
   journals without the Engine. An unchanged poll keeps the projection revision. Source revocation
   also applies to an existing attachment. The Hub can revoke the whole grant.

Bind before starting an event feed. Replacing a grant establishes a new baseline
and can clear retained calculations. A snapshot of current events cannot
reconstruct missed occurrences. Follow the [grant change procedure](FEDERATED_TWINS_OPERATIONS.md#6-enable-delegated-replay-and-scientific-execution).

Read a window using a C-local observation ID, the published C revision, the source storage
digest, partition, offset and count. The window identifies the native source observation and
its origin. The production receipt can be read separately under its own permission.

```java
var range = new SourceValues.InProjection(observationId, cut.projectionRevision(),
    storageRevision, 0, 0, 2);
var cells = host.readCompositionValues(requestId, range, user);
var producer = host.readCompositionEvidence(requestId, range.publication(), user);
```

To reopen an earlier published cut, give C the additional `HISTORY` permission in both
the Hub grant and the relevant source's export policy. Save the C-local ID, projection
revision and storage digest. Pass the original range to `readCompositionHistoricalValues`
or its publication to `readCompositionHistoricalEvidence`. Each source checks the original
lease, the publication at that cut and the reader's current visibility. C keeps the last
256 published cut references. Source lease expiry, deletion or a change of grant can end
access sooner.

### Give C access to a private dependency

Ask the Resources or Reasoner provider for the service ID, asset name and revision digest.
Include those exact dependencies in a version-2 Hub grant for C. Each provider also installs
its own consent for your account, C's host, the grant and the revision. The provider can
withdraw its consent independently. A later model edit or new authority dataset requires
a new grant and the provider's consent to that revision.

```java
var dependencies = List.of(runoffModelRevision, sitesAuthorityRevision);
var cut = host.bindCompositionDependencies(requestId,
    new TwinDelegation.Binding(grantId, dependencies), user);
var site = new SourceValues.AuthorityIdentity(sitesAuthorityRevision, "station-1");
var selected = new SourceValues.Inputs(cut.projectionRevision(), List.of(
    new SourceValues.Port("rainfall", rainfallId, rainfallRevision),
    new SourceValues.Port("imperviousFraction", fractionId, fractionRevision)), site);
var evidence = host.verifyCompositionInputs(requestId, selected, user);
```

To establish that both qualities describe the same site, each source owner declares its own
recorded bearer as that authority identity in the source policy. C checks both declarations,
the named dataset and the selected model ports. The reply identifies the source observations
and producing activities. For model preparation, include `runoffModelRevision` as the fourth
argument to `SourceValues.Inputs`. Both source owners must permit `DERIVE`. Resources must
have published this exact model. C admits it on the verified bearer, obtains the observation
strategy and compiles the named references. The reply identifies the strategy, executable
digest and C-local observation ID wired to each port.

## Compute and retain an observation

Create a scientific twin from two whole native roots, retaining the request UUID.

```java
ContextScope composed = left.connect(right, requestId);
```

For three to sixteen distinct native roots use the first as the host and pass
the others in order. Save the UUID and the order for retries.

```java
ContextScope basin = left.connectAll(List.of(right, gauges), basinRequestId);
```

All sources must permit header access. Select the inputs the calculation needs.
They must identify a common bearer through the named authority. A source
contributing only context needs no value permission. A [composed provider](#nest-a-composition-or-move-its-host)
can supply a result as an input. Obtain permission for the published result,
including its history and producing activity, and map its study area to the
same authority identity.

The host needs shared revision storage and `klab.federation.science.enabled=true`. Bind the
named model and authority dataset to C as above. Each contributing owner and the Hub must permit
`HEADERS`, `PROVENANCE`, `VALUES`, `DERIVE`, `RETAIN` and `HISTORY` for retained results.
The model provider must also approve the ID and HTTPS endpoint of the Reasoner that will
validate its private model. Save an output UUID for each distinct model and port selection.

```java
var cut = host.bindCompositionDependencies(requestId,
    new TwinDelegation.Binding(grantId, List.of(runoffModelRevision, sitesAuthorityRevision)), user);
var inputs = new SourceValues.Inputs(cut.projectionRevision(), List.of(
    new SourceValues.Port("rainfall", rainfallId, rainfallRevision),
    new SourceValues.Port("imperviousFraction", fractionId, fractionRevision)), site, runoffModelRevision);
var output = new SourceValues.Output(outputId, new SourceValues.Calculation(inputs, 0, 0, 2));
var runoff = composed.observation(runoffObservable).geometry(grid)
    .metadata(SourceValues.CALCULATION, Utils.Json.asString(output)).submit().join();
var result = host.readCompositionResult(requestId, new SourceValues.ResultLookup(outputId, null), user);
var cells = java.nio.ByteBuffer.wrap(result.window().doubles());
double first = cells.getDouble();
double second = cells.getDouble();
```

In the two-cell example the model multiplies daily rainfall depths of `[10, 20]` mm by
impervious fractions of `[0.2, 0.5]`. The result is `[2, 10]` mm. C owns the observation and
its producing activity. Each named input points to its original source, data revision and
activity. Save `result.version().revision()` to reopen that exact output later.

If B publishes `[0.2, 0.25]`, C publishes `[2, 5]` mm under the same observation ID with a
new activity. Retry an interrupted submission with the original output UUID and selection.
Use `composed.getObservation(runoff.getId())` for the current authorized observation header.
Use a single-observation `getLinks` traversal with `AFFECTS` to inspect the named
prerequisites of a current result or the results using a projected input.
Pass a saved output digest in `ResultLookup` for earlier values and provenance. While a new
result is pending, a latest-result read asks the client to retry. Withdrawal of consent from
a contributing source or dependency provider can also prevent reading an earlier result.

This execution profile supports a named model with one closed numeric expression and aligned
inputs. Retained outputs occupy one complete partition of up to 8,192 cells with the same
grid, temporal slice and traversal order. To run unattended the host must have the approved
Reasoner available in its process. Source and Resources providers can be remote. If the
source journal expires with dependent results present, C records the gap and reports
`DEGRADED`. A fresh composition can establish a new baseline. [Deployment and API contract](FEDERATED_TWINS_IMPLEMENTATION.md)

## Nest a composition or move its host

Use whole composed roots just like other inputs. Each connection can have its own
Runtime, Neo4j store and request UUID. For example, two regions can combine their
local measurements with one weather feed, then contribute to a third view.

```java
var west = rivers.connectReadOnlyOn(westHost, weather, westKey);
var east = stations.connectReadOnlyOn(eastHost, weather, eastKey);
var regional = west.connectReadOnlyOn(regionalHost, east, regionalKey);
```

The example uses two already open views. When the owners are different
organizations, sign in with the regional account and use
[`TwinComposition.connect` with the published IDs](TWIN_LINK_PERMISSIONS.md#publish-water-depth-without-opening-the-elevation-feed).
For this storm scenario, both regional publishers grant `WITH_INPUTS` to
the reader. The joint host must reach and obtain approval from all three
original providers and both regional hosts. It opens five streams. The two paths
to weather share a single cursor, so a storm crosses the region once per phase
for each eligible receiver. Each regional host contributes its own publication
stream, even when empty. Deleting either view blocks access through the combined
view. Save all three keys for retry and cleanup.

For a calculation use `connectOn` on the hosts that will execute models. For
example, west can publish water depth from surface level and elevation. The
regional model can use that depth as a named input. Publish and authorize the
upstream result before binding the downstream model. To share only the
depth and its study area, use `PUBLISHED`, name their IDs and obtain
`publishTo` approval from both contributing providers. The regional host can
then use the depth without opening the elevation feed. When elevation changes,
west computes a new depth. The regional host follows each committed depth
revision and runs its own model. Each calculation has its own output ID, input
revisions, authority and release checks. Independent hosts can catch up at
different times.

Each view needs its own permissions from each participating provider. To follow
unattended, obtain a grant for the final context covering its entire ordered
cut, including the publication streams. Grant `EVENTS` at the original event
provider. The creator of an upstream result must separately authorize its use
and both sets of provider approvals must remain valid. Allow up to 16 distinct
streams after expansion. A local on-demand read-only input uses a local check
instead of another stream, with a bound of 32 such ancestors. Use fixed,
unfenced hosts for these connections.

In a deployment with a CDS quorum, shared Neo4j and shared revision storage, the creator can
enroll a flat on-demand C for operator-managed host replacement. Reattach to the confirmed CDS
placement using the same C ID and original request UUID. The sources keep their own placements
and their availability requirements. The implementation contract lists the enablement settings,
roles and retry operations. [Implementation contract](FEDERATED_TWINS_IMPLEMENTATION.md)

```java
var placement = host.enrollCompositionPlacement(requestId, user);
var transfer = new Coordination.Transfer(transferId, placement.twin(), placement.epoch());
var moved = destination.acceptCompositionHandoff(transfer, administrator);
var reopened = destination.connectContext(destination.getConfiguration(moved.context(), user), user);
```

Save the transfer UUID before calling the destination. A pending transfer can return 503 while
the graph fence or the quorum acknowledgement is outstanding. Repeat the same transfer on the
destination. After confirmation, use the new host with C's original observation IDs.
