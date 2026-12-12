# Sharing twins between organizations

A flood service runs a twin that computes water depth. A regional agency wants to
use the depth in its own flood model. The survey office that supplies elevation
agrees to share the result with the agency and keeps its measurements private.
Each organization signs in with its own account and keeps control of its own
twin. No one needs the other organization's login.

For a team, use [Hub groups](#manage-access-through-hub-groups) to manage
membership centrally. The following convention supports both named accounts
and groups.

There are three separate decisions.

1. **Who may connect?** The owner of each source, including a federation used as
   a source, sets a link policy. The owner chooses the reader, observations,
   operations, expiry and whether to disclose the input routes.
2. **What may run?** The consumer chooses its inputs and owns a new twin. For
   unattended work the Hub delegates to that twin on its host. Each selected
   source owner approves a policy for that grant. Model and authority providers
   approve their own named revisions.
3. **Who may receive results further downstream?** The producer chooses which
   results to offer. Every provider whose input contributes to those results
   must also approve the recipient on the producer's grant. An intermediary
   cannot give another account access just by publishing a calculation.

A link carries data downstream. It gives the publisher no access back into the
consumer, and the consumer cannot edit the publisher, manage its permissions,
attach to a private composition or reuse its grant. For two-way exchange, each
side publishes its own selections. A new composition must have acyclic inputs.

## Choose a boundary

| Source and exposure | What the consumer can discover and request | What else is required |
| --- | --- | --- |
| Native twin, `PUBLISHED` | Selected observations owned by this twin, including eligible events | Ordinary access to the native twin, plus a matching rule once the owner installs a list |
| Composition, `PUBLISHED` | Its own selected study areas and retained results. Its input list is empty for this reader | Producer approval and onward consent from contributors. The consumer needs a route to the publisher, which remains responsible for checking its own inputs |
| Composition, `WITH_INPUTS` | The publisher's selection **and** the upstream routes and identity pins in its cut | The consumer needs routes and independent authorization at every included source. A denied branch blocks the combined view |

Use `PUBLISHED` for the flood service. Choose `WITH_INPUTS` when a regional view
should also follow the original storm feed. With the latter, the owner's list of
observation IDs limits **that owner's stream only**. It does not filter the
routes or the observations owned by other sources. Each of those owners chooses
its own limits. Treat route disclosure as sensitive. The recipient can learn
service and context IDs, selections and generation identifiers and, with
provenance, input revision metadata.

**Keep the native access policy in mind.** Link rules apply to federation
exports. Ordinary access, public views, project visibility and live parent to
child inheritance remain separate. A native reader with direct access may be
able to see more through that access. If the partner must never open the native
twin, keep it private and publish results from a composition. Review the
information conveyed by the results themselves. For instance, knowing both
surface level and water depth can reveal the bed elevation by subtraction.

## Install a link policy

Deploy the matching Runtime and Neo4j plugin on every exporting host, including
the publishers behind a composed input. Restart the graph services after
upgrading the plugin. Upgrade the consumers as well. Keep older Runtimes away
from the authoritative stores once you rely on these rules. See the
[installation guide](FEDERATED_TWINS_OPERATIONS.md) for builds, TLS, routing
and grant setup. CDS can locate services. It cannot grant access. With fixed
hosts and known routes this works without CDS.

1. Identify the source's **context ID**, its Runtime service ID and the
   recipient's authenticated Hub issuer and subject. Use the actual issuer
   identifier and account name from the identity system. A matching name on a
   different issuer is a different reader. The deployment must already trust
   and authenticate the participating identities. These rules do not establish
   trust between Hubs. For group access, use the exact Hub group name in
   place of the subject. Wildcards and domain rules are unsupported.
2. Sign in as the native owner or composition creator. On the source Runtime
   send `GET /api/v1/twin-compositions/sources/{id}/links` using the authenticated
   user scope. Use the context ID for `{id}`. Only the owner can read or
   replace the list. A new source returns `{"revision":0,"rules":[]}`.
3. Review existing consumers **before the first write**. At revision zero native
   federation keeps its ordinary access checks and compositions are private to
   the creator. The first write opts into an explicit list. Even an empty list
   now closes export to all other accounts. Include all intended readers and
   plan to renew any prior external enrollments and grant policies. The owner
   retains access without a self-rule.
4. Send the complete replacement as JSON with `POST` to the same URL. Keep
   all other readers that should remain. The example below is a first write
   on the flood service's composition. Substitute its own study area and depth
   observation IDs, issuer, account and an appropriate expiry in epoch
   milliseconds.

```json
{
  "revision": 0,
  "rules": [
    {
      "reader": { "issuer": "https://hub.example.org", "subject": "regional" },
      "expires": 1893456000000,
      "exposure": "PUBLISHED",
      "permissions": ["HEADERS", "VALUES", "PROVENANCE", "DERIVE", "RETAIN", "HISTORY"],
      "observations": [42, 87]
    }
  ]
}
```

5. Save the returned revision. A stale revision yields HTTP 409. Fetch the
   current list and merge the change before retrying. Reordering the same list
   or resubmitting an unchanged installed policy preserves the revision.

Supply one rule per account or group, up to 128 in total. Use up to 256 positive, durable
observation IDs from the exporting twin. Include needed bearers explicitly.
A downstream projection can assign different IDs. **An empty `observations`
array permits all current and future observations eligible for that stream.**
Use explicit IDs when future additions require review. The rule applies to the
context. A delegated selection additionally pins its twin and generation.

| Permission | What it permits within a selection |
| --- | --- |
| `HEADERS` | Required for linking, snapshot, replay, observation metadata, links between included endpoints and observed registrations |
| `EVENTS` | Modeled event phases and associated time and spatial information |
| `VALUES` | Reading authorized numeric windows |
| `PROVENANCE` | Checking production and bearer evidence. Review model names, semantics and other identifying metadata before granting it |
| `DERIVE` | Using input in a calculation |
| `RETAIN` | Keeping a derived result |
| `HISTORY` | Access to eligible earlier revisions with the corresponding read permissions |

These permissions are upper bounds. Listing `VALUES` does not give a partner
interactive access to a private numeric window. For a retained calculation
use the six permissions in the example on each contributing selection in the
link rule, Hub grant and source policy. Use only `HEADERS` for a simple view.
Omitting `EVENTS` still allows a selected event's registration. To keep even the
existence of a storm private, exclude its observation from the selection.

The same management operations are available on the Java Runtime service
and client. For example, to replace one reader's rule without dropping others,
use a user scope authenticated as the owner.

```java
var regional = new TwinLinkPolicy.Account("https://hub.example.org", "regional");
var current = provider.twinLinks(sourceId, owner);
var rules = new ArrayList<>(current.rules());
rules.removeIf(rule -> rule.reader().equals(regional));
rules.add(new TwinLinkPolicy.Rule(regional, expiryMillis,
    TwinLinkPolicy.Exposure.PUBLISHED,
    EnumSet.of(TwinDelegation.Permission.HEADERS), List.of(42L, 87L)));
var updated = provider.setTwinLinks(sourceId,
    new TwinLinkPolicy(current.revision(), rules), owner);
```

This Java example allows headers only. Select the operations needed for the
actual use case before enrolling the consumer.

## Manage access through Hub groups

Use a group when the organization should control membership without asking
twin owners to edit their rules for each person. A publisher can grant the
`REGIONAL` group permission to link, while the providers that contribute
to a water-depth calculation allow only the `DEPTH` group to receive that
result. A reader of this publication must satisfy both decisions. Team
members sign in individually. Their contexts, grants and cursors stay
separate.

### Configure the organizations

1. Have the Hub administrator create or select the groups and assign them
   to the intended members. Check the exact names returned by the Hub.
   The issuer is the authenticated Hub identifier, which may differ from
   its HTTPS endpoint. Names are case-sensitive. An account named
   `REGIONAL` and a group named `REGIONAL` are different identities.
   Use the Hub's effective membership, including any validity dates.
   The Runtime does no local expansion of a group hierarchy.
2. Upgrade the Runtimes along the entire publication chain. They use the
   Hub's existing interactive claims and delegation inspection. No
   membership directory in CDS or new Hub endpoint is required. A Hub
   that supplies no groups cannot satisfy a group rule. In the current
   `klab-hub` source on `develop`, both the JWT permission claim and grant
   inspection use `ProfileResource.getGroupsIds()`. That method currently
   reads valid group entries from the first agreement. If a member is
   unexpectedly denied, check which group names the Hub actually returns.
3. On the publishing composition, read its policy and replace the reader
   in the [link example](#install-a-link-policy) with
   `{"issuer":"https://hub.example.org","group":"REGIONAL"}`. Keep the
   observation IDs, exposure, permitted operations and expiry as narrow
   as practical. For an original native feed, also authorize the group
   in the native twin's rights. Native group entries use uppercase names.
   These ordinary rights can also allow direct access. Keep the survey
   office's native twin private when only derived results are intended.
4. On **each contributing provider**, include
   `{"issuer":"https://hub.example.org","group":"DEPTH"}` in
   `publishTo` on the **producer's** grant. The list admits any named
   account or group in it. All contributors have to agree. No membership
   is needed in an upstream data-access group simply to receive a result.
5. Sign in as a member of both groups and create the regional view. For
   a delegated view, obtain its normal Hub grant. In the complete policy
   approving that grant on the publisher, use the same issuer as the Hub
   decision and replace the top-level `subject` with `"group":"REGIONAL"`.
   Keep the grant UUID, host, destination context, expiry and exact source
   selection. The owner approves a particular use under the group rule
   without entering the member's username. Each separately delegated view
   still needs its own grant and provider approvals.
6. For another hop, the receiving organization sets a link rule on its
   own output. Add the final recipient's group to each relevant
   `publishTo` list, including the original providers' policies. The
   original producers' memberships cannot substitute for the final
   reader's membership.

### Example group policies

Choose exactly one of `subject` and `group` for each selector. The issuer
is required for both. For example, on a dedicated weather twin an owner
can use the following first link policy to give regional staff access to
all current and future storms. The native twin's rights must also admit
these readers.

```json
{
  "revision": 0,
  "rules": [{
    "reader": { "issuer": "https://hub.example.org", "group": "REGIONAL" },
    "expires": 1893456000000,
    "exposure": "PUBLISHED",
    "permissions": ["HEADERS", "EVENTS"],
    "observations": []
  }]
}
```

For unattended storm delivery use the same `issuer` and `group` at the
top level of the source's grant policy, alongside `grant`, `host`, `context`,
`expires` and `selection`. The selection still names this weather source
and its exact twin and generation UUIDs. Include both permissions in it.
The Hub grant lasts at most 24 hours. Choose a policy expiry within both
the grant and the link rule.

Returning to water depth, Java callers can express the three decisions
as follows. The last two examples refer to different grants.

```java
var regional = TwinLinkPolicy.Account.group(issuer, "REGIONAL");
var depthReaders = TwinLinkPolicy.Account.group(issuer, "DEPTH");
var link = new TwinLinkPolicy.Rule(regional, linkExpiry,
    TwinLinkPolicy.Exposure.PUBLISHED, allowedOperations, List.of(42L, 87L));
var regionalUse = new TwinDelegation.Policy(regionalGrant, regional,
    regionalHostId, regionalContextId, grantExpiry, depthSelection, bearers, List.of());
var onward = surveyPolicy.withPublishTo(List.of(depthReaders));
```

The example replaces the onward list. Merge any other approved selectors
when updating an existing policy.

### Resolve overlaps and withdraw membership

* A personal link rule takes precedence. An expired personal rule blocks
  the reader until the owner renews or removes it. Removing a personal
  exception can expose an underlying group rule.
* Otherwise exactly one unexpired group rule must match on that source.
  Two matches block the link. Choose one group for that source or add a
  personal rule. The Runtime never combines permissions, observations or
  exposure settings from multiple rules. A delegated source policy must
  bind to the same effective rule.
* Removing a member at the Hub affects subsequent delegated checks as
  soon as Hub inspection returns the new groups. Interactive checks use
  the current verified credential. Already issued tokens and signed-in
  browser sessions can retain their old claims until refreshed or expired.
  For urgent withdrawal, close the relevant link or grant at the source,
  or remove the onward approval. Check for other matching approvals.
* Verify with a refreshed login and an existing delegated view. Remove
  only `DEPTH` first. The reader should lose access to the result even
  with `REGIONAL` intact. Then restore `DEPTH` and remove `REGIONAL`.
  The link itself should fail. Check that a second eligible member can
  still use their own view. Restoring membership can restore access to a
  still-valid lease. Replacing the link rule invalidates the old lease.

## Publish water depth without opening the elevation feed

Suppose C on the hydrology Runtime consumes surface level from A and elevation
from B. E on the regional Runtime will combine C's depth with a local asset
inventory. The following order avoids exposing a partial configuration.

1. Hydrology creates C, obtains its own Hub grant and has A and B approve it.
   It verifies the common study area and publishes depth. Record the IDs of
   the area and depth **in C**. Keep the two original feeds private.
2. On A and B, each owner takes the full policy for **C's existing grant**
   and adds the regional account to its `publishTo` array. Use
   `PUT /api/v1/twin-compositions/sources/{id}/policies/{grant}` on the
   corresponding provider. Retain the original grantee, host, context, expiry,
   selection, bearer declarations and any previously approved readers. The
   change to the JSON body is the following member.

   ```json
   {
     "publishTo": [
       { "issuer": "https://hub.example.org", "subject": "regional" }
     ]
   }
   ```

   That fragment alone is not a valid PUT body. In Java,
   `policy.withPublishTo(approvedReaders)` returns a copy with the complete
   replacement list. This option requires `DERIVE` and `RETAIN`, accepts up to
   128 accounts or groups in total and defaults to no external recipients
   on existing policies.
   It covers derivations under this grant and selection. It grants no direct
   access to A or B. For separate release decisions use distinct grants and
   limit the published output IDs on C.
3. Hydrology installs the `PUBLISHED` rule on C shown above. A and B must
   both approve the regional account for the selected result. If one declines,
   release of the selection fails. Even the list of inputs returned by a
   successful `LINEAGE` request for C is empty for this reader.
4. The agency signs in as `regional` and connects by the published service
   and context IDs. Save the UUID before sending the request. This example
   uses a header view for inspection. Use `TwinComposition.VERSION` with
   a separate UUID for scientific execution.

   ```java
   var depth = new TwinComposition.Source(hydrologyHostId, depthTwinId, List.of(), null);
   var assets = new TwinComposition.Source(inventoryHostId, assetsTwinId, List.of(), null);
   var intent = new TwinComposition(TwinComposition.READ_ONLY_VERSION, requestId, depth, assets)
       .onHost(regionalRuntime.serviceId());
   var joint = intent.connect(regionalRuntime, consumer);
   ```

   Only the new context is attached. For retries keep the account, UUID,
   mode, host and ordered sources unchanged. The ordinary `ContextScope`
   connection methods are convenient when both contexts are already open.
5. For unattended work the agency obtains **E's own** Hub delegation, scoped
   to E, its host and its ordered cut. Here that cut contains C and the asset
   inventory. Hydrology approves E's grant on C, naming the regional grantee
   and the exact selected generation, within the rule's permissions and expiry.
   The inventory owner approves its selection. Bind the grant at E. For
   calculation, also declare the common bearer, approve named model and
   authority revisions and verify the input ports as described in
   [scientific setup](FEDERATED_TWINS_OPERATIONS.md#6-enable-delegated-replay-and-scientific-execution).
6. Change elevation at B. Check the depth revision first, then E's recorded
   input revision. The hosts advance independently. If E later offers its
   own calculation to a third organization, E must name that reader, and
   contributing policies through C, A, B and the inventory must also allow
   that recipient. E cannot pass along C's credentials.

## Share a storm across organizations

To send original events through a federation, grant `WITH_INPUTS` at the
intermediate composition and give the regional reader access at the original
weather source. On that native source choose `PUBLISHED`, `HEADERS` and
`EVENTS`. Select a storm's own observation ID for a bounded exercise, or use
an empty observation list on a dedicated feed intended to include future
storms. Approve the other included sources independently. A publisher that
offers only its own results does not relay its private input storms.

For a continuous feed include `EVENTS` in the weather selection in both the
Hub grant and its source policy. Refresh or delegate the regional composition.
Subscribe a receiving twin on the regional host under the same account that
owns the regional composition. Check for one start and one end for each
eligible receiver in the storm path, even if the same original feed arrived
via two routes. The [event contract](DIGITAL_TWIN_COMMUNICATION.md#where-and-when-a-storm-is-visible)
explains spatial perception. Local watches and child sandboxes retain their
existing ownership rules.

## Withdraw consent and check recovery

- **Stop a reader.** Fetch the list, remove that rule and post the remainder.
  An empty installed list leaves only the owner. Expiry is enforced on access.
  Changing a group rule invalidates leases and source policy bindings
  that used that rule for all its members. Readers whose effective rule
  stays the same keep their access. Adding the same reader
  back cannot revive an earlier cursor or grant policy. Re-enroll and obtain
  fresh provider approval. Reconcile history and outstanding event work
  before establishing a replacement baseline.
- **Stop onward publication only.** A contributing provider removes the
  recipient from `publishTo` on the producer's grant. This leaves the producer's
  own leases and calculations intact. The next release to the downstream
  account is denied, including reads of already retained results. Restoring
  that approval can resume access if all other checks still pass.
- **Stop the producer's delegated use.** Revoke the grant at the Hub or delete
  the source policy for the grant. This affects the producer and its
  dependants. Preserve the audit trail before retiring the view.

Verify denial with an existing attachment, a fresh lookup and a restart.
Check the failing host's grant expiry, native access, link rule, dependency
approvals and contributor policies before retrying. Treat a degraded follower
or a history gap as a reason to investigate. Never bypass it by editing
cursors. See [monitoring and recovery](FEDERATED_TWINS_OPERATIONS.md#7-monitor-the-running-system).

Revocation controls future authorized operations. It cannot recall data
already delivered, cancel every request in flight or erase independent
copies, backups or actions already taken by event handlers. Establish the
recipient's retention and deletion obligations before sharing.
