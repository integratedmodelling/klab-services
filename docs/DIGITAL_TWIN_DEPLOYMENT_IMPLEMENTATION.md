# Digital twin deployment implementation

Resources owns project admission and source acquisition. Runtime owns deployment, access to the resulting twin, and its lifetime. CLI, IDE and browser clients use the same deployment contract. The [provider guide](DIGITAL_TWIN_DEPLOYMENT.md) covers authoring and operation, and the [architecture plan](DIGITAL_TWIN_DEPLOYMENT_ARCHITECTURE.md) records the staged design and verification.

## Conventions and Java entry points

| Area | Java entry points and responsibilities |
| --- | --- |
| Settings | `ProjectSettings`, `Project.Manifest`, and `DigitalTwinDefinition` carry the optional `digitalTwin` configuration. `ProjectSettingsIO` persists it in `META-INF/manifest.json`. A partial settings update can omit the field to retain it, supply a definition, or explicitly clear it. A nested `DigitalTwinDefinition.Template` selects template mode and defines the authored timeout and keeping policy. |
| Initialization planning | `DigitalTwinInitialization.plan(Project)` derives the root URN from the portion after the first dot and reads the matching admitted namespace. Each `Step` identifies its kind, URN, effective order, one-based declaration position, and source span. It sorts by phase, order and declaration position. An invalid plan contains diagnostics and an empty executable step list. |
| Acquisition | `ResourcesService.twinSource`, `ResourcesClient`, `ResourcesProviderController` and `ResourcesProvider` resolve folders, project URNs and Git URLs. `ResourcesProvider.admittedTwinSource` uses installed-project admission. A revision-only request omits the root. The full response can carry authored settings, the parsed root and a retained revision. `retrieveProjectApplication` obtains an admitted web behavior from its Resources supplier. |
| Builder | `TwinProjectBuilder` defines the shared request, revision-bound preview and create records. `TwinProjectBuilderController` delegates to `ResourcesService.previewTwinProject` and `createTwinProject`. `TerminalTwinProjectBuilder` collects interactive input. Resources generates the manifest and root source, validates the generated project and imports it through normal project admission. |
| Deployment clients | Use `RuntimeClient.prepareDeployment`, `confirmDeployment` and `deploymentStatus` with the deployer's `UserScope`. `TerminalTwinDeployment` implements source selection, CLI extent handling and status polling. The IDE settings editor and Resources Workspaces edit the same settings. The IDE drop action preselects the project on the selected Runtime dashboard. |
| Execution and recovery | `RuntimeTwinDeploymentController` calls `RuntimeService.projectTwinDeployments()`. `ProjectTwinDeployments.prepare` validates the admitted plan and holds it for 15 minutes. `confirm` rechecks the revision and starts a journaled job or reserves a template. Initialization applies the grid through `RuntimeService.configureDeploymentGrid`, constructs the observer and submits other steps through normal observation resolution. |
| Reconnection and behavior | `RuntimeService.getConfiguration` and `connectContext` recover stored state. `twinWebSource` checks the viewer's access and exposes the admitted interface internally. `createTwinApplication` opens that app on an authorized connection to the existing twin. `UiApplicationLauncher` handles admission and viewer-specific application lifetime. |
| Template lifecycle | `ProjectTwinDeployments.template`, `launch`, `withdraw`, `setPromotionPolicy` and `promotion` implement the registry and instance operations. `RuntimeService` renews and expires temporary leases and synchronizes promotion with deletion and expiry. `KnowledgeGraphNeo4j` is the durable authority for the owner, lease, persistence and promotion event. |
| Composition notifications | `RuntimeService.watchComposition` and `RuntimeClient.watchComposition` install or remove the watch at `TwinDeployment.FEDERATED_EVENTS` using the deployment and composition context IDs. |

`GridAlignmentSupport` decodes the grid definition, and `ObservationBuilderImpl` reads authored observer geometry. `TableModel` and `TableObservation` adapt table definitions. Resource initializers supply semantics and contextualization. Initialize in the resulting twin's project and lexical namespace with the ordinary visibility rules. Each observation carries provenance metadata `im:deployment` and `im:deployment-step`.

## Deployment and source API

Paths are relative to the selected service base URL and include any service or reverse-proxy prefix through that base. Send authenticated requests in the caller's scope. Trusted host-local service calls support local deployment when the hub is unavailable.

| Method and path | Contract |
| --- | --- |
| `GET /api/v1/workspaces/project?workspace=…&project=…` | Resources reads the authorized project's settings and settings revision. |
| `PUT /api/v1/workspaces/project?workspace=…&project=…` | Resources saves settings with a revision check and the project's existing update permission. |
| `GET /api/v1/workspaces/project/twin-initialization?workspace=…&project=…` | Resources checks the admitted saved source using `DigitalTwinInitialization.plan`. |
| `POST /api/v1/twin-deployments/prepare` | Runtime accepts `TwinDeployment.Prepare(folder, kind, credentialId)`. The wire field `folder` carries the source string for all kinds. `kind` is `FOLDER`, `PROJECT` or `GIT`. `credentialId` selects a Resources Git credential. Returns `Preview` with plan ID, admitted revision, geometry or `needsExtent`, diagnostics, lifetime, behavior and template mode. |
| `POST /api/v1/twin-deployments/confirm` | Runtime accepts `Confirm(plan, key, bounds, templateId)`. Use a caller-scoped confirmation key and reuse it for a retry of the same request. Optional WGS84 bounds are `[west, south, east, north]`. Supply a template ID to update its registration. An expired or stale plan needs a fresh prepare. |
| `GET /api/v1/twin-deployments/{id}` | Reads the caller's job. `Status` contains `INITIALIZING`, `READY` or `FAILED`, ordered completed steps, the resulting URL when ready, an error on failure, and the retained archive digest and optional Git commit. |
| `POST /api/v1/twin-deployment-source` | Resources accepts `SourceRequest(folder, revisionOnly, kind, credentialId)`. Host-local authorization is required for `FOLDER`. Use `revisionOnly` when comparing an installed revision. |
| `GET /api/v1/twin-deployment-source/application?project=…&urn=…` | Resources returns the authorized, admitted project behavior. |
| `POST /api/v1/twin-project-builder/preview` | Resources accepts `TwinProjectBuilder.Request` and returns the generated files, namespace, diagnostics and revision. |
| `POST /api/v1/twin-project-builder/create` | Resources accepts `TwinProjectBuilder.Create(project, revision)` with the preview revision and returns workspace, project and namespace. |

During initialization the Runtime marks the graph context provisional. Ordinary reads and connection paths exclude it. Peer reasoning and resolution can recover configuration with `ServicesAPI.DEPLOYMENT_ACCESS_HEADER` (`klab-deployment-access`) through `ServiceAuthorizationManager` and `ScopeManager`. Runtime binds the credential to the owner, provisional context and deployment lifetime. The deployment gate closes when initialization completes.

`KnowledgeGraphNeo4j.publishDeployment` commits visibility and the deployment source, along with a publication draft or starting lease when applicable. The Runtime journals progress and publishes the canonical URL when ready. Recovery reconciles an already-published graph against an unfinished journal. An interrupted provisional context is discarded and the job records a failure so the caller can prepare a fresh deployment. A regular reconnect reconstructs the saved configuration, grid, observer, and project scope without acquiring source or replaying initialization. The first admission of new top-level semantic work checks the retained source revision against the active catalog. This check belongs at admission, outside model discovery and model-port matching.

## Browser and publication API

| Method and path | Contract |
| --- | --- |
| `GET /dt/{id}` | Standalone twin HTML shell. `RuntimeTwinPageController` also handles `/dt/{federation}/{id}` and the existing content-negotiated Runtime route. `TwinWebId` and the browser link utility use a tilde followed by unpadded base64url for IDs requiring a single encoded path segment. |
| `GET /deployment-extent` | Standalone map picker for WGS84 bounds. |
| `GET /runtime-twin/{id}`, `GET /public/runtime-twin/{id}` | Authorized and ordinary public explorer projections through `RuntimeTwinViewController`. Observation trees, layers and related projections sit under the same prefixes. |
| `GET /runtime-twin/{id}/interface` | Authorized interface lookup for the twin page. When an admitted app is present, the existing application launcher connects the viewer to that twin. |
| `GET /runtime-twin/{id}/publication` | Owner-only settings including the current revision, active public key, published content and optional project draft. |
| `POST /runtime-twin/{id}/publication/preview` | Validates and returns the submitted `TwinPublication.Content`. |
| `PUT /runtime-twin/{id}/publication` | Publishes `{revision, content}` with optimistic revision checking. |
| `DELETE /runtime-twin/{id}/publication?revision=…` | Revokes the public link with optimistic revision checking. |
| `GET /public/twin-publications/{key}` | Anonymous, non-cacheable curated content. The opaque key is `published-` followed by 32 lowercase hexadecimal characters. Revoked keys return 404. The guest shell opens at `/dt/{key}`. |

`RuntimeTwinPage.vue` owns the standalone shell's authentication and interface choice. The independently imported `RuntimeTwinMap.vue` and its explorer components are also used from the dashboard. The actor app renderer binds to an authorized Runtime connection through its own lifecycle. A guest publication uses a separate projection in `RuntimeTwinPublicationController`, with no context connection, application startup or observation submission. Ordinary authorization still applies to every live twin route. Publication content and revocation persist through Neo4j.

## Hierarchical templates

The optional boolean `digitalTwin.template.hierarchical` selects this mode. Its absence means
independent initialization, including when reading older project manifests and registry records.
Keep the Runtime, Resources, dashboard, CLI and IDE on a revision that understands the flag.
An older project editor that rewrites the entire definition may lose the setting.

| Operation | Contract |
| --- | --- |
| Prepare | `Preview.template` and `Preview.hierarchical` are true. `Preview.extentAtDeployment()` tells Java clients when to ask the publisher for bounds. |
| Confirm or update | Supply bounds only if requested. Poll the returned job. A successful response names the template URL. Publishing a replacement creates a new generation before switching the registry. |
| Inspect | `TemplateView.hierarchical` is true and `needsExtent` is false. `live` distinguishes a living parent from a legacy fixed base. Only the publisher's management response includes `parentId` for opening the parent. |
| Launch | Send a new UUID and null bounds. Reuse that key for a retry. The normal owner, admission and capacity checks apply. The completed step list is empty because this launch ran no initialization declarations. |
| Read | `Observation.isInherited()` and `Cohort.isInherited()` indicate a read-only projection in this scope. The same assets retain their IDs and URNs and are writable in the parent. |
| Write | Store results in the sandbox. Referencing an inherited input or focusing a new observation on it leaves its original values, membership, observer geometry and semantics unchanged. Attempts to change the parent fail. |

### Ownership and recovery

1. `ProjectTwinDeployments.confirm` starts a publisher job with a `registrationId`.
   A visitor job carries a `templateId`. Runtime creates a durable parent and evaluates
   the project as the publisher. The parent and each child admit and run their own
   context behavior. The publisher keeps a working twin with its own ACL and scheduler.
2. `KnowledgeGraphNeo4j.stageTemplateParent` adds `TemplateBase` to the provisional
   `Context` and records its registration, geometry and deployment source. The atomic
   replacement of the template JSON is the publication point. Activation clears
   `deploymentPending`. Startup reconciles an interrupted activation against the
   journal. Legacy bases without `templateLive` retain their fixed snapshot. Making
   them live automatically would expand the original publication grant.
3. A launch rechecks the pinned project revision under the visitor's account. Up to 32
   checks can overlap. Concurrent retries with the same key wait for the first admission.
   If a publisher withdraws or replaces the template during a check, Runtime rejects the
   stale launch. It checks capacity and registers the job under the same lock. The server
   records `TwinDeployment.Source.parentId` and creates one `INHERITS` edge in the transaction
   that creates the child. The graph verifies the registration, supplier, project, revision
   and extent and restores the grid and worldview. On reopen it also checks the observer.
   The server owns this binding. No request parameter can nominate a parent.
4. Contextual reads cover the child and its one parent. The query compiler hides
   internal links. A child-owned `SandboxFocus` anchors results on an inherited subject.
   Membership, semantic changes, observer perception, cessation and data writes
   require ownership. Inherited shard descriptors route reads to the parent's value
   directory or shared revision store. New buffers, results and behaviors belong to
   the child. Server checks enforce this even if a client removes the inherited flag.
5. The normal lease, promotion and deletion paths apply to the child. Replacing or
   withdrawing a template retires its live parent from launches. This preserves
   the original link for earlier children. Retirement leaves the publisher's graph
   and files intact. Deletion requires retirement and zero dependent children. Back
   up the registry, journals, Neo4j, value storage and retained sources together.

The launch contract is **one parent to many writable leaves**. A child cannot spawn,
write back, change its parent or export a combined source. A native federation export
of a linked sandbox returns `PROFILE`. A single grant cannot describe both owners.

### Events and current reads

- The native graph transaction locks the publisher root. When a write needs its
  audience, `ContextEventJournal.pendingParent` reads eligible child IDs and the
  union of handler keys once under that lock. Pending and expired children are
  excluded. The writer persists `inheritanceRevision` with the usual last-update
  timestamp. Catalog reads take the ordinary lock and skip both the child lookup
  and notification. A failed write rolls back its revision with its events.
- `ContextEventFacts` collects a batch once when there is interest. Each subscribing
  child journals the matching facts with its own audience, perception, alarms and
  cursor. The child envelope preserves the handler key, subject ID and source commit.
  `data.sourceContextId` and `data.sourceRevision` identify the origin. Scheduled parent
  occurrences use the parent clock. A rollback publishes neither facts nor wakeups.
- After commit the graph advances the shared parent cache generation. Observation,
  semantic and storage metadata refresh on subsequent reads. Existing scans keep
  their pages. The generation is process-local. Durable identity and event ordering
  come from Neo4j. Prior child calculations retain their history. To recompute, bind
  a behavior to the relevant event and issue a new child request.
- `RuntimeService.notifyDownstream` wakes any active behavior subscribers and posts
  `DigitalTwin / UpstreamChanged` to the child's own AMQP exchange on `Queue.Events`.
  REST connects a request copy to that exchange. The registered scope shares the
  publisher for that context. The payload is
  `ContextEvent.UpstreamChange(contextId, sourceContextId, revision)`.
  `ClientDigitalTwin` passes accepted notices to its consumers. `ClientKnowledgeGraph`
  discards duplicate and older hints per source and invalidates loaded entries and
  adjacency lists. The next scoped query retrieves the current graph. The hint is
  cumulative and carries no observation values, grants or actor messages.
  In `klab-ide`, `IDEContextScope` forwards this notification to the existing
  `knowledgeGraphModified` callback without selecting a new observation.
- The Runtime descriptor returns `getTemplateParentId()` for history display. The
  Runtime still determines graph access from the stored relationship. The client's
  existing paged activity scan admits transitions from that parent and the child,
  preserving their original context IDs and deduplicating by Runtime commit ID.
  A direct activity message cannot add a foreign commit to the child's history.
  The two schedulers and behavior checkpoints remain independent.
- The AMQP hint is best effort. Reopen after a transport gap to read the current view.
  Behavior replay uses the [context journal](AGENT_COMMUNICATION.md#subscriptions-delivery-and-restart),
  with its existing retention, checkpoint and retry rules. Its private AMQP wakeups
  remain separate from client fanout.
- `RuntimeService.watchComposition` binds a deployed context to a local composition
  after checking ownership and source authority. `FederatedEvents.publish` journals
  registrations, modeled phases with spatial perception and the direct `CONTEXT_FEDERATION_ADVANCED` notification
  when a complete revision and its pending outputs are ready. See the
  [watch API](FEDERATED_TWINS.md#notify-a-deployed-twin).

### Executable dependencies on inherited values

In a live sandbox `CompiledDataflow` retains references to previously committed
inputs. The compiler resolves each distinct reference once in the execution
context. For a compiled quality prerequisite, `InheritedInputs.bind` verifies
the plan, current values, issuer and account, and the same positive parent
observation ID on the input and target. The child owns the `SandboxFocus` from
which the visible `AFFECTS` link starts. The edge stores the plan hash and
`inputSeen`. No new child links are attached to a parent observation.

The live publisher stamps the affected observations in one batch when linking
new value shards. `SchedulerImpl.parentCommitted` coalesces arrivals into one
worker per connected child that has bindings. Metadata edits still refresh
client views without waking the calculation worker. Owner reconnect also checks for
missed work. `InheritedRecompute` groups dirty inputs by bearer and restores
the affected plans in computational order, including local dependents whose
input values changed. `LocalTemporalWriteSet` reads inherited storage through
the read-only manager. It stages private outputs under their canonical owner.
An untimed `INPUT_CHANGE` uses its state key. A timed input supplies the
modeled instant.

Publication locks the parent and then the child, checks both revisions and
the previously consumed input versions, and commits the new values, activities
and edge acknowledgements together. A failed attempt leaves the work pending.
After three failed attempts the worker waits for the next value publication or reconnect.
Use `SchedulerImpl.hasPendingParentWork` to check the graph backlog and local
storage activation. A graph acknowledgement may be visible just before the
in-memory storage callback runs. See the [communication contract](DIGITAL_TWIN_COMMUNICATION.md)
for the difference between latest-state reconciliation and event replay.

### Model selection

`WorkspaceManager` applies the project manifest on startup, namespace replacement
and a change in deployment mode. `KimNamespaceImpl.applyTwinProject` caps each
`KimModelImpl` at `PROJECT_PRIVATE`, preserving `PRIVATE`. The workspace retains the
authored scope, and field-based transport carries the effective scope.
`NamespaceModelIndex` fingerprints the policy along with source and semantic evidence.
An unchanged save leaves publication eligible for reuse.

`ServiceContextScope.withDeploymentResolutionScope` obtains `DeploymentProject` from
the server's deployment record. The root namespace and project set initial lexical
scope. Nested models may change `ResolutionNamespace` and `ResolutionProject` while
retaining the ordered deployment projects. `ModelCandidateRequest`, the document
catalog and the SQL catalog include those projects. `PrioritizerImpl` applies their
precedence within the eligible observer and semantic partitions. A private model
needs the matching lexical namespace.

Prepare admits each distinct dependency project, records its supplier and retained
revision, and resolves its dependency declarations without transferring its root
syntax tree. A missing request list uses the saved declaration. An explicit list
replaces it. A cycle rejects the preview. Runtime stores the resolved closure in
the template registration and the published twin's deployment source. Confirmation,
template launch, and the existing root semantic revision gate recheck each recorded
dependency once per operation. This keeps recursive declarations and archive
validation out of catalog and model-port loops. Project dependencies add content
to the existing resolution scope. Template parent edges and federation watches
continue to govern access to observations and events across twins.

The deployment fixture measures zero dependency source requests when preparing
without dependencies, as before. A three-project closure with a shared ancestor
on one supplier uses three source requests in prepare. Each successful revision gate adds one
request per distinct dependency. In the single-namespace Resources fixture, the
full project reply was 946 bytes, the dependency prepare reply was 369 bytes, and
the revision-only reply was 245 bytes. The local revision check had a 17.82 ms
warm median over nine reads of that fixture. Archive size and supplier latency
affect the cost of checking deployed projects.

This governs model discovery and ranking. Protect raw project source and shared data
with their own access rules. Supplying an authorized namespace can include its entire
syntax tree. A Hub grant for a named dependency revision still needs provider admission.

## Template and promotion API

| Method and path | Contract |
| --- | --- |
| `GET /dt-templates/{id}` | Template HTML shell. `?manage=1` opens publisher controls. The shell's GET creates no instance. |
| `GET /api/v1/twin-templates/{id}?manage=true` | Reads template availability, extent requirement and idle timeout under an authenticated user. Management responses expose the effective policy and source project to the publisher. |
| `POST /api/v1/twin-templates/{id}/launch` | Accepts JSON `Launch(key, bounds)`. Use a UUID for each deliberate visit. Retry with the same ID and bounds. Runtime checks source admission and capacity under the visitor's scope, and returns a deployment status. The browser redirects to its canonical URL when ready. |
| `PUT /api/v1/twin-templates/{id}/promotion-policy` | Publisher-only replacement of `PromotionPolicy(users, groups)` as JSON. Returns the normalized policy. Explicit names are trimmed, deduplicated and sorted. Empty lists deny all promotions. A later source update installs the new authored policy. |
| `DELETE /api/v1/twin-templates/{id}` | Publisher-only withdrawal. Existing twins and their leases or permanent lifetimes remain usable. |
| `POST /runtime-dashboard/twins/{id}/presence` | Extends an eligible temporary instance's deadline during active owner use. Connection and authorized owner activity can also renew the lease. A kept twin has no lease to renew. |
| `GET /runtime-twin/{id}/promotion` | Returns `Promotion(eligible, permanent)` to the verified owner. A temporary owner can see a false eligibility result. |
| `POST /runtime-twin/{id}/promotion` | Empty body. Checks the current policy and keeps the existing instance. An ineligible owner receives 403. An expired, unknown, ordinary, or foreign twin returns 404. A repeated successful action returns `{eligible:false, permanent:true}`. |
| `DELETE /runtime-dashboard/twins/{id}` | Explicit deletion via the dashboard owner path, using the dashboard twin ID. |
| `DELETE /api/v1/admin/digital-twins/{id}` | Administrator-only explicit deletion. Accepts the twin key and uses the same graph and storage cleanup. |

`RuntimeTwinTemplate.vue` keeps the launch key in browser history for retry and uses an authenticated POST from an active page. It polls the deployment status and replaces the browser location on success. Its publisher view edits policy independently of the project and source revision. The standard explorer fetches promotion eligibility when Options opens for a temporary owner. A promotion can also be requested by other authorized clients through the Runtime API.

The graph stores the launch owner as `authenticatedIssuer/username`. The user and group lists compare exact names. `EngineAuthorization.authenticatedGroupNames()` reads membership from the current verified credential, independently of cached scope membership. The hub's signed service token supplies `perms`, the browser bridge supplies trusted groups, and trusted local service authentication uses the local user's groups. An administrator also needs ownership and a policy grant to promote.

The registry monitor serializes publisher updates and promotion policy checks. While holding it, a successful request enters the Runtime monitor used by lease renewal, expiry and explicit deletion. `KnowledgeGraphNeo4j.promoteTemplateInstance` checks owner, template, readiness and an unexpired lease. In the same graph transaction it sets `expiration=EXPLICIT_ACTION`, removes `templateDeadline` and `deploymentTimeoutMinutes`, and writes one `TwinPromotionEvent` with twin ID, template ID, actor, previous deadline and time. Runtime updates the live configuration after commit. Promotion keeps the existing context, template lineage, source, application and observations. Closing the parent session preserves promoted template twins. Explicit twin deletion still removes them.

## Durable records and recovery

| Store | Contents |
| --- | --- |
| Runtime configuration directory, `twin-deployments/<job-id>.json` | Owner, confirmation identity, provisional or ready twin ID, completed initialization steps and status. |
| Runtime configuration directory, `twin-deployments/templates/<template-id>.json` | Publisher, admitted registration and supplier, preview, withdrawal state and optional Runtime policy override. Records are replaced atomically. |
| Runtime Neo4j and twin storage | Source, grid, observer, state and access rights. Temporary twins also carry the lease and their origin template. Promotion and publication audit records live in the graph. Startup fills missing owners of legacy template twins from their deployment journals. |
| Resources configuration directory, `deployment-sources/` | Content-addressed source archives keyed by SHA-256. Git acquisition also records the exact commit. Resource and dependency admission still use the compatible installed catalog. |

Preserve the Runtime records, graph and twin storage, and the Resources archives when moving or restoring a deployment. The persisted source reference identifies the exact admitted ZIP. Installing historical revisions in independent catalogs, retaining separate dependency archives and reclaiming unused source archives are separate lifecycle work.
