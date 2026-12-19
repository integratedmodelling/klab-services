# Project-based digital twin deployment

A standard k.IM project can define a digital twin (DT) or a template that creates new twins on demand. A direct twin runs the project's initialization once. Independent templates run it per visitor. Hierarchical templates connect private sandboxes to one live, publisher-owned parent. The chosen Runtime owns access, storage, lifecycle and browser URLs. See [choosing a topology](DIGITALTWINS.md#choose-a-topology) for collaboration, federation and guest access.

See the [provider guide](DIGITAL_TWIN_DEPLOYMENT.md) for authoring and deployment options and the [implementation reference](DIGITAL_TWIN_DEPLOYMENT_IMPLEMENTATION.md) for APIs, conventions and Java entry points.

## Existing implementation

| Area | Starting point |
| --- | --- |
| Project settings | `ProjectSettings`, `Project.Manifest` and `ProjectSettingsIO` carry project-owned settings in `META-INF/manifest.json`. Resources already has a settings editor and a save path, and the IDE has `ProjectSettingsEditor` in `WorkspaceEditor`. Extend this round trip and its existing permission and update rules. |
| Project acquisition | Resources exposes project manifest retrieval and has workspace import and project archive support. The project resolution and import paths need an explicit contract for obtaining and retaining the admitted project revision for deployment. |
| Runtime | `SessionScope.createContext` and `DigitalTwin.Configuration` cover creation, persistence, grid, default observer and a context behavior. The Runtime also supports reconnecting to a stored context. Extend creation at the lifecycle boundary so deployment can control when initialization and behavior start. |
| Browser access | `RuntimeTwinPageController` serves the standalone twin page. `RuntimeTwinViewController` provides authenticated and public twin data endpoints. The standalone page and dashboard reuse `RuntimeTwinMap.vue` and related explorer components. |
| Observation scope | `ResolutionConstraint` supports an effective lexical namespace. Trace its propagation through Runtime, Resolver and Resources, including catalog visibility, executable admission and restoration after reconnect. |

## Project settings and initial definitions

Add an optional, typed `digitalTwin` section to the project settings. Its presence enables deployment. The section carries a display name and description, a requested persistence policy and idle timeout where applicable, and an optional behavior URN. The deployer supplies Runtime and session selection and confirms access settings through the Runtime's normal policy. Runtime-assigned values such as twin ID, owner, service URL and frozen grid alignment belong to the instance. Existing projects load without the section. Settings updates distinguish an omitted field, a new value and explicit removal, so an older client can still edit unrelated settings. Removing the section affects future deployments. Existing twins keep their deployment records.

An optional `template` object inside `digitalTwin` selects template deployment. It supplies the initial idle timeout and the users and groups eligible to keep their own instances permanently. An empty promotion list grants no promotion rights. The optional boolean `template.hierarchical` selects a live parent visible read-only from each child. Its default is false so existing deployments continue to evaluate `@init` separately for each visitor. All modes use the same root namespace, declarations and behavior URN.

Resolve the root namespace by removing the first dot-separated element of the project name. For example, `esa.dt.slovakia` uses `dt.slovakia`. Match the declared namespace URN within that project. A single-element project name or a project without the derived namespace has no root initialization definitions. Scan the root's parsed declarations once at prepare time. Other namespaces participate through normal imports, dependency and visibility rules.

Recognize `@init` and `@init(order=n)` on supported root declarations. Use three ordered phases, with grid configuration first, the default observer second, and the other initial definitions third. Within each phase, the proposed rule is ascending integer `order`, defaulting to the declaration's one-based position in the root. Ties follow source order. The order value does not cross phase boundaries. The current context supports one default observer and one frozen grid definition. For the first release, fail preparation with source locations if multiple initial observers or grids are declared. Additional grids can enter a later release once their composition and persistence rules are defined.

Define the adapter from each parsed declaration kind to an existing Runtime operation. A grid configures the context lattice, and the observer is submitted and resolved through the default-observer path. Initial observations use normal observation admission and resolution. A tagged model uses the appropriate existing named-model or observable submission path after normal admission. Tagged resource and table definitions use their normal typed materialization paths. During the language and Runtime spike, identify which syntax forms preserve annotations and source positions and which types already have a submission path. Reject unsupported declaration types with a source diagnostic until an adapter is available. Report unresolved required steps as deployment errors.

The observer supplies the default observed geometry and temporal settings, including real-time mode and the default time grid. When an observer is absent or its effective geometry lacks space, the deployment pauses for a spatial extent. Initialize the map from the chosen Runtime's defaults and apply the user's selection while retaining any observer temporal settings. If there is no observer, build a default observer from the selected extent and applicable Runtime defaults. Preview the effective geometry and grid compatibility before executing. The server validates the result independent of the client. A grid definition may need the selected extent to freeze the lattice, so collect the extent during preparation and apply the grid before resolving the observer. Start the effective real-time clock when the twin becomes ready so scheduled updates cannot run against partially initialized state.

In Stage 2, **Check saved initialization** in either project settings editor shows the plan for the saved k.IM source. The check reports the root namespace, effective order and source offsets for invalid declarations. It leaves source and settings edits in their respective editors so authors can fix a definition without deploying it.

## Project acquisition and resolution scope

| Input | Acquisition on the selected Runtime |
| --- | --- |
| Local folder | The CLI or IDE passes the selected project's canonical path through a trusted host-local mechanism. Local Runtime and local Resources must be able to access the project, or the local client must stage it with local Resources. Verify locality on the receiving side. Reject filesystem sources for remote targets. |
| Project URN | Locate the authorized Resources supplier using the caller's service routing and verify the project and revision. Start with the manifest, then obtain the root definitions and the required dependency information. Report unavailable or ambiguous suppliers during preparation. |
| Git URL | Stage the checkout through Resources, using the existing import and credential mechanisms. Resolve the requested ref or default branch to an exact commit. Validate and admit the staged project before exposing it as a deployment source. A conflicting project identity or revision requires an explicit compatible installation path. |

Keep acquisition in Resources and context creation in Runtime. A caller must be allowed to deploy on the target Runtime and use the selected project, its dependencies and any external behavior. A deployment cannot expand the privileges granted by project visibility, the parent session or the Runtime. Resolve Git credentials server-side and exclude them and local filesystem paths from the browser response and canonical URL.

Persist the source identity, Resources supplier, exact admitted revision or snapshot, root namespace and the dependency and worldview information needed to reconstruct the resolution scope. Retain the admitted source as long as a deployed instance depends on it. Where an existing transport or catalog cannot address multiple revisions of the same identity, require the exact compatible revision and report drift explicitly. A change to the authoring workspace or Git branch does not implicitly update the deployed instance.

Establish the project as the twin's default resolution scope. Use the root as its default lexical namespace where available and apply normal namespace, project-private, import and worldview rules. An observation with a more specific lexical namespace uses the existing scope rules. Carry the default into initial submissions, later explorer and client observations, context agents and scheduled work, including after a Runtime restart. Reuse an admitted definition when its proof matches. Executable validation runs in the actual context. Establish the scope once per context or resolution cycle at the existing boundary. Candidate discovery and model-port matching should consume the retained scope without fetching project metadata in their loops.

## Deployment lifecycle

Use a shared prepare, confirm and status contract for the dashboard, CLI and IDE. Names and wire shape can be finalized during the implementation spike.

1. **Prepare.** Authenticate the deployer, verify the target Runtime and parent session policy, acquire the source, validate deployability and build the ordered initialization plan. Return a preview with source revision, diagnostics, requested persistence, interface kind and the effective geometry or the inputs still needed. Preparation creates no visible twin.
2. **Confirm.** Submit the prepared plan identifier, selected inputs and a caller-scoped idempotency key. Verify the base revision, relevant admission proof and access rules again if they changed since preparation. An expired or stale plan requires a fresh preview. Runtime allocates a durable deployment record and a provisional context and returns a status handle.
3. **Initialize.** Apply the grid, resolve the default observer, then run the remaining steps in plan order through the existing context and observation APIs. Record the deployment and step identities in provenance. Journal the progress and link committed effects to the step identity, including through a restart between a commit and recording completion. Keep provisional work private and gate external observation and behavior activity on readiness. Use existing transaction boundaries for each observation and define cleanup for graph, storage, scheduler and source retention on failure.
4. **Activate.** Admit the configured behavior in the initialized context and perform any required startup. Publish the ready state and canonical URL only after required initialization succeeds. Open the visibility and scheduling gates with the ready transition. Persist failures with step and source diagnostics. On an identical retry, return the existing job or instance. On recovery, reconcile committed steps before resuming. If a step cannot be reconciled or safely retried, fail and clean up the provisional instance before allowing an explicit fresh deployment.

Initially offer durable persistence by default for projects deployed directly as twins. Allow other Runtime-supported persistence modes where their session and URL lifetime is explicit. Document the lifetime of the URL for session-bound and expiring twins. Deletion or expiry releases the instance's reference to its source. A normal open or reconnect uses stored configuration, scheduler state and observations. It runs no project acquisition or `@init` steps.

### Deploy a local project from the CLI

```text
klab scope deploy --service LOCAL_RUNTIME "C:\projects\example.water.basin"
klab scope deploy --service LOCAL_RUNTIME --extent=-3.2,43.0,-2.5,43.5 --no-open "C:\projects\example.water.basin"
```

Use the Runtime name shown by `klab runtime list`. The CLI can select the Runtime automatically when exactly one local Runtime is available. The project needs direct twin settings. The selected Runtime uses the caller's local Resources service, which imports an unregistered folder into its `deployments` workspace under the caller's import permissions. A folder that conflicts with another installed project requires a compatible installation.

The CLI opens the Runtime's standalone extent picker when the observer needs a spatial extent. In an interactive shell, copy the coordinates from the map and paste them at the prompt. For automation, pass `--extent` and `--no-open`. The CLI prints the twin's own Runtime URL after deployment succeeds.

Runtime retains the root plan in memory for 15 minutes. Prepare requests the admitted root and its project revision. Confirm checks the revision again using a response that omits the root. The journal records ordered progress and reconciles a published graph with the confirmation after a restart. An interrupted, unpublished twin is removed and a fresh deployment can be prepared. Use the same confirmation key to recover the result of an uncertain confirmation.

This local path uses the explorer and the existing Runtime context behavior admission. Observer time bounds and steps use the bounded simulation scheduler. A [real-time observer](KIM_DEFINE_CLASSES.md#observer) also drives that scheduler from the wall clock after publication.

The local restart fixture runs a grid, an observer with temporal bounds and two observations. It uses two Runtime JVMs with the same on-disk Neo4j store and fixture Resources and semantic inputs. The first JVM made two project-source requests and scanned the root once. The full fixture source response was 3,078 bytes and the confirmation response was 93 bytes. The second JVM loaded the same URL with three persisted observations and zero project-source requests or initialization submissions. Nine warm configuration reads after restart had a median of 4.33 ms. The reconnect counters for existing twins start at zero and the deployment path preserves that baseline.

### Deploy an installed project or a Git revision

```text
klab scope deploy --service LOCAL_RUNTIME project:example.water.basin
klab scope deploy --service LOCAL_RUNTIME https://git.example.org/example.water.basin.git#develop
```

Resources resolves an installed project URN through the caller's service routes. For Git, it uses the repository's default branch or the ref after `#`, resolves a commit, and imports the detached files. For a private repository, use `--credential` with the ID of an authorized credential in Resources. The Runtime dashboard offers the same prepare and confirm flow. Dropping a deployable project onto the IDE twin panel brings up its URN in the selected local Runtime's dashboard for review.

Resources retains a content-addressed ZIP of the acquired project files. Each twin records the supplier, admitted fingerprint and ZIP SHA-256. A Git deployment also records the full commit ID. Confirm checks the installed revision without fetching Git again. An installed project of the same identity with different files is a conflict. Existing twins keep their archive references when a branch moves. When the live catalog differs from the retained revision, new top-level semantic submissions report the mismatch. Reopening committed twin state needs no source lookup. Archive restoration into independently versioned catalogs, dependency archives, and archive reclamation are separate lifecycle work.

Grid, observer, observation, model and table initializers use the Runtime's execution paths. A resource initializer supplies observation semantics and a contextualization adapter. Trusted local anonymous service calls can use deployment while hub authentication is unavailable. The Runtime's normal browser authorization applies to private twins.

The loopback verification deployed one grid-initialized twin by project URN and one by Git URL through the live Resources and Runtime servers. Both reconnected at their original URLs after restarting both services. The verification checked each ZIP's SHA-256 and read the original file contents from both ZIPs. Moving the Git branch caused a conflicting deployment to fail, and editing the URN project's files left its existing twin's archive reference unchanged. Prepare and confirm make two supplier requests when the route has one supplier. Reconnect makes zero source requests, the same count as the Stage 3 baseline. A new top-level semantic submission for a twin with a retained revision makes one revision check at Runtime admission. On the small loopback fixtures, nine warm revision requests had an 8.02 ms median and nine warm deployment status reads had a 4.32 ms median. The Reasoner was unavailable for semantic execution in this run.

## Deploying a digital twin template

Deploying a template reserves a stable URL such as `<runtime-base>/dt-templates/{templateId}`. An independent template records the admitted project revision and initialization plan without creating a twin. A hierarchical template builds a working parent under the publisher’s account before the URL is ready. Both retain the source revision while any instance depends on it. An explicit template update changes the version used by future launches at the same link. Disabling the template stops new launches. Existing instances keep their links and follow their existing lifecycle.

### Why keep the parent live

The publisher pays the initial resolution cost once. Subsequent commits update the
world shared by the sandboxes. A stable link pins the parent's identity, project
revision and initial grid. Measurements and events continue to evolve. This lets a
course follow today's river while each student keeps a private intervention history.
The publisher must be willing to disclose every future update to every dependent
sandbox. Legacy fixed bases retain their original publication terms.

Two kinds of work cross the parent boundary. A compiled prerequisite on
an inherited quality makes its local consumer eligible for recalculation
when the parent publishes new values. The child can reconcile to the latest
state after downtime. A semantic event subscription instead tracks distinct
occurrences. A second storm should still reach the child if it happens during
the same measurement interval. The event journal and the computation cursor
therefore have different retention and retry rules.

The parent retains its clock. A child executes its own saved calculation on
the actual inherited bearer and commits its result in private storage. A
parent's inferred causal relationships cannot install computations in a child.
For independent providers and authorized delivery across nested views, see
[How digital twins communicate](DIGITAL_TWIN_COMMUNICATION.md).

The project boundary travels with a deployment. Resources applies project-private
model visibility across all namespaces, and the resolver retains the defining project
when traversing dependencies. A private declaration keeps namespace scope. Independent
projects can share observations without publishing their model choices upstream.

Each instance has a separate owner, session, graph root, activity history, writable storage and lifetime. It references the original observations, grid and value files on the same Runtime. A visitor can attach a result to an inherited subject through a child-owned graph anchor. The parent owns neither the new relationship nor its result. Initialization does not copy an actor, a scheduler, a credential or a write grant to the parent. See [the implementation contract](DIGITAL_TWIN_DEPLOYMENT_IMPLEMENTATION.md#hierarchical-templates).

Children are writable leaves. Turning a user's sandbox into another public launch point would require explicit publication rights for both inherited and private inputs, plus an immutable cut of the child's work. The current contract grants neither automatically. For capacity across machines, publish the same revision and extent separately on each Runtime and route new visitors to a host's template URL. Each host initializes its own baseline. Keep retries and instance traffic on the chosen host. Independent initialization can produce different values if inputs change between deployments.

### Concurrent launch verification

Run the optional workload from the repository root with the bundled Neo4j Spatial plugin installed.

```powershell
.\mvnw.cmd -pl klab.services.runtime -am test "-Dtest=ProjectTwinDeploymentTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dklab.test.template.load=true" "-Dklab.test.template.revisionDelayMillis=40"
```

The test uses the Runtime deployment entry points, journals, transactions and an embedded Neo4j database in a separate JVM with four visible processors. Resources and the Reasoner use test doubles. The command above simulates a 40 ms wait for every Resources revision check. Omit the delay option for a local supplier. The submission fixture persists the declared observations without running a scientific model. Each mode gets two warm-up launches, followed by 32 simultaneous signed-in visitors with distinct accounts. Time runs from launch through the first ready response, polling every 25 ms. Registration, publication and later graph reads are outside that interval.

The original fixed-parent measurements below provide a baseline for live updates.

| After warm-up, 32 visitors | Independent | Hierarchical |
| --- | ---: | ---: |
| Initialization submissions during launch | 96 | 0 |
| Revision-only checks | 32 | 32 |
| Distinct initial observations visible across all instances | 96 | 3 |
| Median visitor latency | 764 ms | 682 ms |
| 95th percentile visitor latency | 1,019 ms | 693 ms |
| Time until all visitors were ready | 1,060 ms | 694 ms |
| Range for all 32 launches | 1,023–1,065 ms | 675–720 ms |

Timing entries are medians of the corresponding metrics from three runs on the development host. Hierarchical publication ran one grid step and three submissions before the first launch. Each sandbox owns one context and one parent link. A separate `BulkShardStorageTest` verifies native and planned reads of 32,896 cells from three parent shards with no writable allocation or child data file.

Waiting for Resources inside the deployment lock previously serialized all 32 revision checks. With the same simulated delay, the median time until all hierarchical visitors were ready was 1,560 ms (1,549–1,589 ms). Allowing the checks to overlap brought that down to 694 ms. Peak concurrent checks rose from one to 32. Both runs used bounded platform threads for template jobs. In an earlier JDK 21 run, waiting for synchronized Runtime methods pinned virtual thread carriers while the embedded test driver was waiting on a lock. Template initialization now has a dedicated platform thread per active job, capped at 32.

The initial benchmark also measured 672 redundant schema statements per 32 launches in both modes. Index setup now runs once per driver owner after a successful check. Warm launches issued zero schema statements in either mode. The spatial lifecycle check looks up the requested WKB layer using `SpatialLayer.layer` in the bundled plugin. Enumerating all layers during concurrent initialization had intermittently opened another twin's busy index. Recheck layer creation, missing-layer rejection, reopen and deletion when upgrading Neo4j Spatial.

The direct-twin control still submitted three observations and configured one grid. A revision response stayed at 109 bytes and the full source at 3,094 bytes. Across nine warm reads after reopening the database, the median time to retrieve the persisted configuration was 1.99 ms before the change and 2.09 ms in the final check.

#### Live parent verification

A second source of contention appeared during the live-parent checks. Even when
the Runtime targets one layer, the bundled Spatial plugin may consult other indexes
inside `spatial.addLayer`. An intermittent `Index is read only` stopped one group of
launches. The Runtime now creates the layer before writing the context and retries
that specific failure up to three times in fresh transactions. An injected failure
verified one successful initialization and no repeated observations. A missing
layer on reopen, a name collision or a commit error still fails the operation.

The first three timed runs of the final code took 743–833 ms for 32 children
(median 819 ms). To check the variation, we alternated four runs of the earlier
live graph implementation with three runs of the final one on this host. Every run
used 32 revision checks, zero repeated initialization steps, three distinct initial
observation IDs and zero schema checks for the hierarchy. The earlier implementation
looked up children at the start of every parent transaction. The final implementation
defers that lookup until an update needs the audience.

| Workload | Earlier live graph | Final live graph |
| --- | ---: | ---: |
| All 32 children ready, median (range) | 714 ms (701–736) | 679 ms (642–826) |
| Local notices after 11 parent catalog reads | 352 | 0 |
| Revision advances after those reads | 11 | 0 |
| Warm median per catalog read | 2.54 ms | 1.91 ms |
| Local notices after 11 parent metadata writes | 352 | 352 |
| Warm median per write including local delivery | 2.35 ms | 3.64 ms |
| Additional Resources revision checks during reads or writes | 0 | 0 |

The fixed-parent reference was 694 ms for 32 launches. It supported no parent
updates. The independent control took 1,036 ms (999–1,040 ms) and performed 96
submissions in the final alternating trials. These results show variability in
launch time. Use the work counts to check sharing.

For reads and writes we discarded two warm-ups and took the median of nine
operations in each trial, then the median across trials. A live write now makes
one additional graph query for its audience, once per transaction. That cost keeps
read-only resolution work from waking 32 clients or invalidating their caches.
The three-subscriber control on an ordinary twin retained one journal row and
three pending deliveries before and after the change, about 0.38 kB per row.
The direct-twin configuration check took 2.28 ms over nine warm reads after a
restart, following 2.09 ms with a fixed parent. Both used zero supplier requests.

For a real AMQP check, start an isolated test broker on loopback with the bundled
Qpid configuration and pass `"-Dklab.test.template.amqpPort=<port>"` to the same
Maven command. The fixture uses the local test broker's guest account. It checks
one committed submission, one rollback and an unrelated exchange. A single child
received one notice and the unrelated receiver received none. A sibling with a
durable context subscription and no connected client had one pending delivery on disk.
A second JVM read it, checked the parent and observation IDs, acknowledged it and
found no further delivery. The mocked transport measured a 526-byte example notice.
The 32-listener workload measures in-process dispatch and excludes broker latency
and scientific computation.

The discovery control uses one namespace with a public, a project-private and a
private model. Enabling the twin definition changes the external candidate count
from one to zero. The defining project retains two candidates and the defining
namespace retains three. Two concurrent requests for the same catalog in a
resolution cycle still use one supplier call. The settings-only test checks that
changing the policy requires no namespace reload or project permission write.

Use these figures to verify sharing and detect regressions. Real launch time also depends on the supplier's revision check, network latency, installed applications, graph and storage services. Measure concurrent model runs and long-term resource use separately before sizing a production host.

### Opening the template link

An authorized visit starts a new instance and redirects to its own `/dt/{id}` URL when initialization succeeds. For the first release, require Runtime sign-in before creating an instance so it has a durable owner. Return to the template link after sign-in. Anonymous read-only viewing of a published twin is a separate capability.

1. The browser GET shows the template launch page. Once the authorized visitor opens it in an active tab, the page starts the launch with an authenticated, same-origin POST. Apply the Runtime's browser request protections to the POST. Link previews, crawlers, prefetch and prerender must leave the template untouched.
2. Runtime checks project access, the source revision and capacity before allocating a provisional instance for the visitor. An independent launch collects missing bounds and resolves under the visitor's account. A hierarchical launch rejects bounds and attaches the preselected generation. New work and application admission use the visitor's permissions. Publisher credentials never enter the sandbox.
3. Use the existing deployment journal and status contract. Give each deliberate new visit a distinct launch identity. Retries, refreshes during initialization, and browser restoration of the same launch should rejoin that job. Simultaneous launches by different visitors create independent instances. Bound active instances and concurrent initialization so repeated visits cannot exhaust the Runtime.
4. Redirect to the instance URL after the grid, observer, observations and required behavior initialization succeed. Failure stays on the launch page with diagnostics and releases provisional resources. The instance URL always addresses that instance, including after reload. An expired instance URL returns the usual unavailable response until the user deliberately opens the template link again.

### Idle expiry and permanent instances

Start each instance in `IDLE_TIMEOUT` using the template's validated timeout, with the idle clock starting when the twin is ready. Carry the per-instance timeout and a durable activity timestamp in Runtime state so restart neither resets the clock nor deletes a live instance early. The current maintenance loop uses a Runtime-wide timeout and `getIdleTimeMs()`. Extend it to honor the stored per-instance timeout while preserving the existing default for other twins. Define qualifying activity at the Runtime boundary. Authenticated use of that instance and authorized user-initiated work should renew the lease. Background scheduling, public read-only views, and generic status polling should leave it alone. Use the existing twin deletion path to release the graph, storage, scheduler and source reference on expiry.

Expose **Keep this twin** in the instance's explorer options when the signed-in owner is eligible. The Runtime rechecks both ownership and the approved template allowlist against the owner's current user and group membership at the time of the request. Sharing a twin does not grant the recipient the owner's promotion rights. An authorized publisher updates the effective allowlist through the Runtime's template administration. A later policy change affects future promotions, while a successfully promoted instance stays permanent.

Promote the existing instance in place to `EXPLICIT_ACTION`. Preserve its ID, URL, observations, behavior state and access policy. Persist the transition before reporting success and ensure that session shutdown or the idle sweep cannot remove a promoted twin. Review parent-session lifetime when creating the instance so the Runtime can keep or reconnect it independently of the visitor's browser session. Serialize expiry, deletion and promotion against the same authoritative state. If expiry has already claimed the instance, show it as unavailable. If promotion wins, an expiry decision based on the old lease must leave it in place. Record the change in the audit trail. The same URL remains usable subject to access policy until the owner or a Runtime administrator explicitly deletes the twin.

### Stage 8 launch and lease policy

The CLI and Runtime deployment form reserve a template URL from the admitted project. The CLI opens management for a template reservation unless `--no-open` is set. Management can update or withdraw the same URL. Launches require a signed-in visitor with current access to the project. Each launch checks that the installed source still matches the pinned revision, then uses the stored plan or the live parent. Opening the clean template URL starts a new visit. Refreshing an in-progress visit reuses its launch identifier and deployment journal.

When initialization commits, the Runtime stores the template ID, last activity, and idle deadline on that instance. Owner connections, visible browser presence, and foreground observation submissions renew the lease. Launch polling and background work leave it unchanged. Runtime startup recovers the earliest deadline from an index. The expiry task reads due IDs when that deadline arrives and uses the normal twin deletion path. Existing non-template twins keep their previous maintenance policy. A launch interrupted before publication is recovered as a failed job and can be attempted again from a fresh visit.

The local release fixture `stage8.basin` used a one-minute lease, an authored observer, a lattice, and two initial observations. CLI reservation created zero instances. Two signed-in Edge visits redirected to distinct twin URLs. Reloading the first visit during initialization returned the same job. Each distinct instance committed three observations using the same retained project archive. The launches set deadlines 28.9 seconds apart.

The Runtime stopped before the first deadline. It removed the first twin as it came back up, and the second remained available with the same deadline and observation IDs until its later expiry. Both retired URLs became unavailable. A third visit to the original template URL created a new twin with a fresh one-minute lease and the same three initialization observations.

A separate fixture verified the required extent, concurrent retries for the same visit, and withdrawal while its existing instance stayed available. Folder and project URN admission returned the same retained archive. Each new visit performs one revision check and one owner capacity lookup. Refresh and retry reuse the journal. Ordinary twin opens still use two projection requests in the fixed comparison workload. Their combined warm median was 32.1 ms after Stage 8, following 30.2 ms in the Stage 7 run.

### Stage 9 promotion verification

The loopback Runtime launched two instances with a one-minute lease and four initialization steps each. A named-user grant kept the first and a group-only grant kept the second. An unlisted owner, a signed-out caller and an allowlisted non-owner were denied. Replacing the policy between reading eligibility and submitting promotion took effect on submission. The policy override survived restart.

Both twins retained their original Runtime URLs, observed geometry, observation IDs and trees, exact source revision and archive reference, and completed initialization records after their former idle deadlines and a Runtime restart. Repeated promotion requests left one audit event per twin. A third twin that reached its deadline could no longer be promoted. The browser test saved the publisher policy and kept a twin through the explorer controls. Closing that twin's parent session preserved it, and explicit owner deletion removed it.

On disposable instances, concurrent deletion won and the promotion request returned 404. A promotion submitted at the idle boundary also returned 404 after the lease elapsed. Neither request recreated a twin. The second account was denied on the dashboard's owner deletion route and removed a verified instance through the administrator endpoint.

The direct projection workload still uses two requests per pair. Its warm median over seven pairs was 29.9 ms, following 32.1 ms in Stage 8. Ordinary reopen adds zero promotion checks, source acquisitions or initialization submissions. An eligibility request performs one targeted graph read and one template record read for an owned temporary twin. A successful promotion adds one graph transaction containing the state change and audit event. The lease sweep uses its existing deadline index. Startup adds one indexed check for missing template owners and writes a batch only when legacy records need recovery.

## Standalone Runtime URL and behavior

Use the Runtime's advertised, browser-facing base URL plus `/dt/{id}` as the canonical browser link. Preserve proxy path prefixes and round-trip opaque twin IDs, including federated IDs with a hierarchy separator. Verify the encoding across Spring Security, routing and the reverse proxy before fixing the format. Keep the Runtime service address available separately for clients. The dashboard's Open and Copy Link actions should emit the same URL that deployment returns.

Stage 1 uses a plain path segment for simple IDs and a `~`-prefixed Base64url segment for other IDs, including federated IDs. The older two-segment federated URL redirects to that canonical link. Serve the HTML under the configured servlet context path or, behind a trusted proxy that strips the external prefix, set `server.forward-headers-strategy=framework` and have the proxy set `X-Forwarded-Prefix`. Include the browser-facing twin path in the sign-in provider's allowed return URLs.

Serve a dedicated browser entry point backed by the existing twin map, observations, dataflow and provenance views and `RuntimeTwinViewController`. Keep dashboard listing, session management and creation available at their current entry points. The standalone page resolves a single ID directly and requires no prior dashboard visit or selected session on the client. Register `/dt/{id}` relative to the browser-facing base and connect the existing HTML mapping at `API_BASE + "/dt/{id}"` to the same entry point, preserving the JSON API's routing and content negotiation. Link generation and HTML/API routing must also work for already deployed twins and on refresh after restart.

`RuntimeTwinPage.vue` owns standalone page layout and sign-in. It mounts the current explorer through a twin URL key and shared API and authentication services. The explorer owns its maps, observation tools and graphs. Both the older dashboard detail route and the standalone page can reuse that explorer, and a future interface can replace it at the same entry point.

Reuse Runtime authentication and per-twin view and mutation checks at the page and API boundaries. A public twin can be viewed anonymously to the extent allowed by its policy. For a private twin, sign-in returns the user to the original twin URL and the Runtime checks access again. Use the same non-disclosing response for an unknown twin and a twin the caller cannot discover. Every data request and app connection remains authorized. A direct link is an identifier and carries no credentials.

Runtime resolves the optional behavior URN against the deployment project and its admitted Resources suppliers. Normal context behaviors use the existing context-agent lifecycle. The direct URL opens the standard explorer for twins with a normal context behavior or no behavior.

Runtime records the application URN, owning project and Resources supplier with the deployment. Each tab starts its own application instance with the viewer's authorized connection to the deployed twin. Runtime checks twin access and application project READ on launch and when the application is used. It also checks the retained source revision for an app in the deployment project. **Open standard explorer** switches views at the same URL. A failed launch opens the explorer with a status message.

A signed-in direct visit adds one small interface lookup before choosing a view. In a local Runtime run after restart, nine warm lookups for the internal app had a median round trip of 3.7 ms and the response was 103 bytes. A public guest visit still made two requests for the shell configuration and twin data. App source retrieval and the internal revision check run at launch. They add no work to observation or resolution loops.

## Opt-in anonymous, read-only view

Add an explicit publishing control for twins that should be visible without a k.LAB account. A project can carry a proposed public view in its DT settings. An authorized publisher enables it on the target Runtime after previewing the guest experience, including for an existing twin. The effective publication policy belongs to the deployed instance, defaults to off for new deployments, and can be changed or revoked on the Runtime. Preserve the visibility of twins already public under the existing Runtime policy. Decide how to migrate those twins to explicit publication settings before changing their behavior. The same canonical URL can serve the anonymous view and the authorized explorer, with server-side permissions applied to every request.

- **Content and audiences.** Define which metadata, observer extents, observations, table columns, raster and vector layers, exports, graph nodes, provenance and external links are eligible. Let publishers select from eligible fields and assets. Apply observation and dependency permissions transitively so private inputs, credentials, paths, identities, locations and upstream project details cannot leak through derived views or provenance. Decide whether an anonymous publication is discoverable in the dashboard or search, or available through its direct URL. An unlisted public URL can be shared by anyone who receives it.
- **Runtime behavior.** Serve anonymous requests through read-only projections of committed state. Enforce that boundary in the Runtime for every endpoint, including graph, export and tile requests. Anonymous visits must create no Runtime session, observer or context connection, submit no observations, invoke no agent actions and gain no messaging or write authority. Use the standard explorer initially. A custom web app needs an explicit anonymous read-only contract and a separately verified projection before it can serve this audience.
- **Lifecycle and traffic.** Show the publisher what will be exposed. Audit publishing and revocation, persist the policy across restart, and invalidate cached data and any issued asset links when access is revoked or the twin is deleted. Explain the effect of downloading published data. Define bounds for anonymous queries and downloads, cache rules that keep identities and policy revisions isolated, and traffic limits for maps and exports. Decide whether a view follows committed updates or snapshots a selected revision and expose that choice in its metadata.
- **Release checks.** From a fresh browser, verify access to a published twin and indistinguishable unavailable responses for an unpublished or unknown twin. Check that unauthenticated requests cannot read excluded assets or mutate state, even when the caller uses the endpoints directly. Exercise policy changes, deletion, restart, cached links, unlisted visibility and concurrent authorized and anonymous traffic. Count targeted reads and confirm zero context creation and observation submissions during anonymous opens.

### Stage 7 publication policy

The twin owner opens **Options → Read-only publication** in the standalone explorer. The owner can preview, publish, update, and revoke an unlisted link. A project can propose a title and summary in its Resources settings. Deployment copies that draft to the twin without granting guest access. Existing settings clients preserve the draft when saving other fields.

An explicit publication uses a separate opaque `/dt/published-{key}` URL. Its read-only explorer displays a publisher-authored snapshot of the public title, summary, optional WGS84 bounds, and up to twelve label/value facts. There is no automatic export from the twin. Live observations, observer geometry, computation results, tiles, app behaviors, graph data, and provenance stay behind their own access rules. Existing legacy public twins retain their current visibility on their original URLs.

The guest payload uses one indexed lookup and has no authentication, session, or application dependency. Public payloads and their browser shell send `Cache-Control: no-store`. The Runtime stores the snapshot, its revision, and its audit events in the graph. Changes use an expected revision. Revocation removes the lookup key and republishing issues a new one. Deleting the twin also removes its publication. A previously delivered snapshot can still be copied.

The local release check covered an ordinary private twin and a private project-deployed twin with a proposed publication. The owner previewed and explicitly published each snapshot. Both links opened in a fresh Edge context using the built Runtime assets. Each open issued one anonymous data request and started no Runtime messaging connection. Requests for private observations, provenance, exports, and mutations were denied. The audit recorded one publish and one revoke per twin, and the graph remained at 16 contexts and nine observations across the checks. After restart the retired links matched an unknown guest URL, and both owner twins remained available.

Over seven warm samples, the guest payloads were 155 and 147 bytes with median round trips of 6.1 and 5.6 ms. The two existing-twin projection requests from Stage 6 measured 30.2 ms together after the Stage 7 restart, compared with 26.1 ms in the Stage 6 restart run. Both used two projection requests per sample. The project draft is copied in the existing deployment commit. Opening or resolving a live twin requires no publication lookup.

## Client entry points and project builder

- **CLI deployment.** Add `scope deploy` in `klab.cli`, using the existing service selection and Runtime client. `--service` selects the exact Runtime. Classify the source as a filesystem path, project URN or Git URL. Print diagnostics and the job handle, wait for readiness, then print the canonical URL and open it in the default browser. A headless invocation can suppress browser launch and supply an extent explicitly. When a map is required, the interactive command opens the authenticated Runtime confirmation page and waits for the user's selection through the same deployment job. A missing input in noninteractive mode produces a diagnostic and nonzero exit status.
- **Runtime web UI.** Add Deploy Project to the dashboard's creation flow. Offer URN and Git inputs and expose local-folder deployment only through a verified host-local selector, where available. Show the plan, extent map if needed, history and status for the current deployment, and the link when ready. Reuse the Runtime's map controls and initialize them with the selected Runtime's defaults.
- **IDE.** Add create, edit and remove actions for the DT section to `ProjectSettingsEditor`, with validation and a behavior URN picker. Mark configured project nodes. Accept a drag of the whole project from `WorkspaceEditor` on a deployment drop target only when a local Runtime is selected and can access the project. Open the shared preview with the chosen Runtime and drop source supplied, including the extent map when needed. A project settings save alone does not deploy the project.
- **Resources web UI.** Add the same DT configuration fields and create, edit and remove actions to the project settings page, using the existing settings save and permissions. Provide validation feedback for invalid setting values and source diagnostics from annotated declarations.
- **Project builder.** Provide a Resources-backed builder for a local project, callable from the web UI and an interactive CLI command such as `klab project create --digital-twin`. Ask for project identity, deployment mode, grid, observer extent and time configuration, initial observables, and optional behavior URN. For a direct deployment, ask for its persistence policy. For a template, ask for the default instance timeout and the users and groups allowed to keep their own instances. Use the selected worldview, resource catalog and behavior metadata to validate choices, offer appropriate defaults, and guide dependencies, namespace visibility and order. Generate the ordinary project layout, typed manifest section and a root namespace with `@init` declarations using the project naming rule. Preview files and validation results before creating the project through the existing local Resources workspace path. Validate the generated source through normal admission and open or report the resulting project for subsequent IDE edits. Provide a deployment preview as a separate user action.
- **Template deployment.** The CLI, Runtime dashboard and IDE preview identify template mode from the same project settings. Report and offer to copy the reserved launch URL when registration succeeds. Open the link as a separate launch action so publishing the template itself does not create an instance. Manage registered templates and their policies in the Runtime. Manage an individual instance through its own explorer and normal twin administration.

```shell
klab scope deploy --service x https://github.com/integratedmodelling/esa.dt.slovakia
klab scope deploy --service x <project-urn>
klab scope deploy --service local ./esa.dt.slovakia
```

### Create a twin project on local Resources

Run `klab project create --digital-twin --service <resources-name>`, or choose **Build twin project** in Resources Workspaces. Enter a workspace and a project name such as `example.water.basin`, then choose a direct twin or a template. The builder derives the root namespace `water.basin`. The workspace can be created on confirmation. Enter the optional grid, observer, initial observables, and behavior. Observer and observable inputs require an operational Reasoner. A project with no observer extent can take its extent from the deployment request.

Preview shows the manifest, root namespace, and validation messages. Confirm to import the project through normal Resources admission. In the IDE, open the workspace on that Resources service and edit the project settings or the generated root namespace. To deploy a direct twin from that service, run `klab scope deploy --service <runtime-name> project:example.water.basin`.

The builder parses the generated namespace once per preview and once on confirmation before handing it to the existing import and admission path. An ordinary project save or twin reconnect calls the builder zero times. The local verification workload used a one-grid project and nine warm preview requests after one warm-up. The median round trip was 8.8 ms.

## Staged implementation

| Stage | Deliverable | Exit check |
| --- | --- | --- |
| 1. Independent twin URL | Finish the HTML entry point, standalone explorer, authentication return and dashboard link. Start with existing twins. | A direct link opens an existing public or authorized private twin in a fresh browser, through a configured reverse proxy and after Runtime restart. Refresh, unknown IDs, forbidden access, federated IDs and JSON API compatibility are covered. Opening the link makes no dashboard-list request. |
| 2. Definition and settings | Add the typed manifest section, settings editors and transport for both direct twin and template definitions. Trace parser support and implement root discovery, `@init` validation and deterministic plan generation. | Settings round-trip through disk, service transport, browser and IDE with create, edit, remove and older-client edits. Cover both deployment modes, template timeout and user/group validation. Real k.IM fixtures cover missing roots, empty plans, order defaults and ties, phase precedence, duplicate grid or observer, supported declarations and invalid annotations. |
| 3. Local deployment vertical slice | Implement the prepare and confirm contract, journal, project scope and local folder deployment via CLI. Use the standalone map for missing extent and the explorer for successful open. Support the standard explorer and existing context behavior path first. | Deploy a real local project with grid, spatial and temporal observer, and initial observations. Verify a project-private dependency, explicit or map-selected extent, CLI URL, and normal observation after restart. Inject failure around a commit and behavior startup, then verify cleanup, retries, concurrent confirms and zero `@init` replay on reconnect. |
| 4. Network sources and client rollout | Add URN and Git acquisition through Resources, Runtime dashboard deployment and IDE drag-and-drop. Complete all initial-definition adapters promised for release. | Deploy equivalent revisions from all three sources. Verify inaccessible suppliers, private Git credentials, moving refs, incompatible revisions, external dependencies and remote rejection of local paths. Exercise the same plan and status contract through dashboard, CLI and IDE. |
| 5a. Project builder | Ship the shared Resources builder and interactive CLI flow for direct twin and template projects. | Preview, create and edit a standard project on local Resources, then deploy the edited direct project to a local Runtime. |
| 5b. Web app at the twin URL | Add web app behavior dispatch and an authorized twin connection at the canonical entry point. | Internal and external web app URNs open the correct twin from a fresh browser. Cover two simultaneous viewers, sign-in return, private access, application failure, normal behavior and explorer fallback, and a Runtime restart. |
| 6. Release verification | Run an end-to-end pass with a representative deployment fixture. | Create a standard project on local Resources with an observer, grid, observations and a behavior. Reopen and edit in the IDE, deploy from the CLI and the Runtime UI, and reconnect to the saved URL after restart. Deploy a second revision explicitly and verify that the first twin retains its original source and state. |
| 7. Anonymous read-only publication | Add publication policy, preview and curated projections. Start with existing twins after Stage 1 and integrate the project settings after Stage 2. | Publish and revoke a view for an existing twin and a project-deployed twin. Verify the guest data boundary, absence of Runtime writes, policy restoration after restart and cache invalidation. |
| 8. Template deployment and idle instances | Add the Runtime template registry, reserved launch URLs, on-demand instantiation and per-instance expiry. Start after the Stage 3 deployment lifecycle is available. Integrate network sources and the common clients through Stage 4. | Deploy a template without creating an instance. Open its link twice and verify distinct twins, independently initialized state and redirects. Cover sign-in, a missing observer extent, reload and retry, concurrent access, withdrawn templates and a restart during launch. Verify that each instance expires at its own idle deadline across restart and that the template still creates new twins after one expires. |
| 9. Permanent template instances | Add the explorer action and enforce owner and user/group eligibility at the Runtime. Persist in-place promotion, audit it and use the existing owner and administrator deletion paths. Depends on Stage 8. | Verify direct user and group grants, denied owners and non-owners, and a group membership or policy change between loading options and submitting. Exercise promotion racing expiry and deletion. The winning promotion keeps the same URL and state across restart and parent-session closure. Verify explicit deletion by an owner and by an administrator. |

## Regression measurements

Before changing the shared settings, catalog or Runtime paths, retain comparable known-good measurements for an unchanged settings save and reload, a normal observation in a fixed context, and reopening an existing persisted twin. Use the same project, services, worldview, candidate workload and restart procedure before and after the change. Add a fixed deployment fixture with a grid, observer, multiple initial observations and a project-private model or dependency. Compare the first deploy with status polling, idempotent retry and reconnect. Record workload, results and warm median where applicable. [Resolution profiling and comparison rules](RESOLUTION_PROFILING.md#checking-changes-for-regressions)

| Path | Counters and expected frequency |
| --- | --- |
| Settings save and catalog publication | Record request count and payload bytes, project scans, namespace admission and model publication counts for unchanged saves and reloads. A DT-only metadata change should avoid new model validation when the existing proof still matches. |
| Preparation and deploy | Count supplier requests and bytes, root scans, definition admissions, and grid, observer and observation submissions. A prepared source revision is scanned once per plan, and a successful deployment commits each initialization step once. Status polls should read the deployment record without fetching source or running validation. |
| Ordinary resolution | Count scope lookups and project metadata requests alongside candidate, member and model-port counts. Attach the deployment scope at context or cycle setup. Comparing against the fixed workload should show no added fetches or scope traversal per member, candidate or port. |
| Standalone open and reconnect | Record catalog and twin requests and bytes, context restoration, Git or source fetches, and initialization submissions. Opening an existing twin should make no list-wide dashboard fetch. Reconnection should restore the saved scope with zero initialization submissions. |
| Template launches and maintenance | Compare one template registration, concurrent deliberate launches, launch retries and repeated opens of a resulting twin. Count source fetches and root scans, submitted initialization steps per distinct instance, and jobs or contexts allocated per launch identity. Record expiry and promotion writes and the maintenance sweep's graph reads against a fixed mix of idle, active and permanent twins. Check for per-instance lookups added to every sweep and for source or validation work on a passive template GET or existing instance open. |

Record before and after counters and any intentional added cost with the implementing change. Use focused transport, admission and lifecycle tests for each stage, plus browser and live service checks at the stage boundaries.

For Stage 1, the public browser fixture opened the same twin through the legacy detail page and the standalone page. API requests fell from four to two and fixture JSON dropped from 602 to 580 bytes. The standalone page reads UI authentication configuration and the selected twin projection once each per open, with zero dashboard-list requests. Tile and static asset requests are outside these counts. The projection still performs the existing ID-targeted visibility and observer queries without connecting or initializing a context.

For Stage 2, the metadata-only browser save still sends the same 325-byte body in one settings write followed by one read. No initialization preview runs on that path. The Resources settings fixture observes zero catalog writes and zero namespace scans for both a settings-only save and a save that adds a twin definition. The separate initialization check runs on demand and walks the parsed root declarations once.

## Stage 6 release verification

The local `stage.utland` project was created with the interactive CLI and edited with the native IDE project settings editor against a live Resources server. The first revision was deployed with `klab scope deploy --service runtime.stage5b-owner project:stage.utland`. The second revision moved both initial spatial observations and was previewed and deployed through the Runtime web UI. The two revisions used the same lattice, authored observer with a yearly time grid, and external web app behavior.

Both deployment journals recorded the same four steps in order, from `utland.lattice` and `utland.initial_observer` through `utland.initial_1` and `utland.initial_2`. Initialization made one configuration recovery per twin in the Reasoner and one in the Resolver. The original implementation stopped at the first recovery with a 404. The Runtime now authorizes peer access to the initializing context with a per-deployment credential tied to the owner and stops accepting it when initialization ends. Configuration body decoding also preserves the resolved grid.

After restarting the Runtime, both direct URLs reopened the web app and allowed switching to the standard explorer. Comparing persisted state before the edit, after the second deployment, and after restart confirmed that the first twin kept its URL, observer and observation IDs, geometries, completed-step journal, and source revision `dd4e5e1896a8`. The second twin retained its distinct observations and revision `c5094fea73fc`. Each retained archive matched its recorded SHA-256. The restart opened two saved contexts and executed zero initialization steps.

The warm median for a pair of direct projection reads was 20.4 ms before restart and 26.1 ms after restart, over seven measured pairs at each point. Both runs issued two projection requests per pair. This fixture exercised directly defined spatial observations. A model-backed quality without a contextual observation was rejected during fixture setup.
