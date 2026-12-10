# Federated twins on a fixed host

A Runtime can present observation headers from two independently owned twins as one read-only
twin. The left Runtime hosts the composition in the requesting user's default session. Use this
profile to browse observations, inspect membership and participant links, or track published data
heads. A source may also allow access to numeric values and their producing activities.
On a host with scientific execution enabled, C can own a numeric result computed from both
sources and update it while the Engine is disconnected.

Administrators can use the [deployment and operations guide](FEDERATED_TWINS_OPERATIONS.md)
to prepare the hosts and verify a connection.

## Connect and browse

Both source Runtimes must support the managed Neo4j source journal. Make the right Runtime
visible to the left through the caller's service advertisements or the deployment's CDS.
Attach both sources normally, including any
desired focus or observer selection. Save a fresh request UUID before the first call.

```java
ContextScope composed = left.connectReadOnly(right, requestId);
var cut = host.compositionOutcome(requestId, user);
var first = composed.getDigitalTwin().getKnowledgeGraph().query(Observation.class, composed)
    .order("name").limit(20).atProjectionRevision(cut.projectionRevision()).run(composed);
```

In a subsequent page, set the offset, keep the same ordering and pass the same projection revision.
The returned observations have IDs and URNs in the composed twin. Their metadata identifies
the source twin, generation and numeric observation ID. Two source observations numbered 7
therefore remain distinct. The outcome lists source sequences in left-to-right order.

## Retry and refresh

If the creating request times out, repeat it with the original UUID and the same selections.
The host can return a pending outcome while its private import progresses. Only an active outcome
contains an attachable context ID. After a Runtime restart the same UUID resumes at its committed
page. A second UUID creates a separate twin.

Call `host.refreshComposition(requestId, user)` to read changes from both source journals. A
changed cut gets a new projection revision. Restart a paged query at its first page if the
previous revision has expired. If a grant has expired, retry the same request to reacquire the
selection and reconcile the branch. Observations from the same origin and generation retain
their composed IDs. A source outage can delay a read or refresh.

The creator needs current access to both selections, including when reusing an existing
attachment. A source owner revokes access through the source twin's normal access policy.
The provider checks both authorities on graph reads, reconnects and active outcome lookups.
Previously returned data remains in the recipient's possession.

## Detach or delete

Closing the peer leaves the durable composition available for reconnection. Call
`host.deleteComposition(requestId, user)` to delete an active twin or abandon a staged import.
Deletion retires the request and releases each source export lease. If a source is unreachable,
retry deletion with the same UUID. The original source twins keep their own lifetimes.

## Let C follow the sources after disconnect

1. Connect the two sources and read the ordered source cuts from the active receipt. Keep the
   composition request UUID and the C context ID.
2. Authenticate to the Hub and issue a grant naming C, its Runtime, the two selected source
   routes and their exact twin and generation UUIDs. Request `HEADERS` for following changes,
   `VALUES` for numeric windows and `PROVENANCE` for production receipts as needed.
3. Each source owner records consent on their own Runtime for the grant, grantee, C, selection,
   expiry and permitted operations. The two owners can grant different access.
4. Call `host.bindCompositionDelegation(requestId, grantId, user)`. C re-enrolls its source
   leases with the delegation and preserves its observation IDs. The host can then follow both
   journals without the Engine. An unchanged poll keeps the projection revision. Source revocation
   also applies to an existing attachment. The Hub can revoke the whole grant.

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

The host needs shared revision storage and `klab.federation.science.enabled=true`. Bind the
named model and authority dataset to C as above. Both source owners and the Hub must permit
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

A whole on-demand composed root on the left host can be an input to another read-only connection.
For example, connecting C to a third source gives one ordered view of three origins. Selecting an
already included leaf with the same focus and observer opens one lease for that leaf. Deleting a
parent prevents access through its descendants. Each descendant retains its own request UUID for cleanup.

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
