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
