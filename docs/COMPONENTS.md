# k.LAB Components

Components are the extension mechanism used by k.LAB services to add capabilities without
rebuilding the service that hosts them. A component is a PF4J plug-in that implements the k.LAB
component contract and is packaged as a `.kar` archive by the k.LAB Maven packaging goal. The
`.kar` is intended to be a stripped, dependency-free archive: it contains the component code and
metadata, while common k.LAB and service dependencies are supplied by the hosting service.

Once imported, a component is registered in the service's local component registry. The registry
loads the archive, scans it for k.LAB extension annotations, builds a descriptor, publishes the
new capabilities through the service, and keeps enough source information to support maintenance
and optional updates.

## Repository Layout

Each service keeps its own component repository. In the standard service data layout this is under:

```text
services/<service-type>/components/
```

The repository contains three separate concerns:

```text
components/
  catalog.json
  history.jsonl
  cache/
    catalog.json
    ...
  plugins/
    *.jar
```

`plugins/` is the only directory scanned by PF4J. Imported `.kar` files are copied or installed
there with a `.jar` extension, because PF4J loads Java archives. Keeping loadable archives under
`plugins/` prevents unrelated repository files, including the Maven cache, from being interpreted
as plug-ins.

`cache/` is used for Maven-sourced artifacts. It records the component archive discovered in the
local Maven repository or downloaded from a remote repository, together with content hashes and
timestamps used to decide whether an update is needed.

`catalog.json` is the registry's local component catalog. It records the descriptors for components
known to the service, including the source archive, source hash, Maven coordinates when applicable,
usage rights, exported capabilities, and the time of registration or update.

`history.jsonl` is an append-only service-local audit trail. Each line is an independent JSON
event, so a damaged final write does not invalidate the earlier history. Events identify the
component and version, hosting service, import type, source service, outcome, message, and any
source-specific details.

When an older repository contains loadable `.jar` files directly in the repository root, startup
migrates them into `plugins/` when possible. Files that are not plug-ins should remain outside
`plugins/`.

## What A Component Can Add

A component can contribute several kinds of service-visible functionality. A single component may
bring any combination of these.

### Libraries

A library is a namespace for k.LAB service verbs and language extensions. It can define:

- k.IM, observation-language, or runtime functions through `@KlabFunction`.
- k.Actors verbs through `@Verb`.
- k.LAB annotations and handlers through `@KlabAnnotation`.
- Import schemata through `@Importer`.
- Export schemata through `@Exporter`.

Library names become part of the public name of the contributed functions, verbs, annotations,
importers, and exporters. This keeps component contributions distinguishable from core k.LAB
extensions and from other components.

### Actors

Actors are specialized libraries for k.Actors use. They can expose singleton actors or actor
classes that behaviors import with a `using` clause. Actor classes may also define verbs that
apply to the actor. Component actors should use explicit path-like names so they remain unique
outside the core distribution.

### Resource Adapters

Resource adapters teach a Resources service how to understand, validate, contextualize, publish,
inspect, or encode a class of resources. A resource adapter declares a unique adapter name,
version, supported geometry, resource type, parameter schema, concurrency model, and optional
runtime constraints such as split behavior or maximum geometry size.

Adapter methods can implement lifecycle operations such as:

- URN syntax validation.
- Local import and staging validation.
- Pre-contextualization checks and cache preparation.
- Encoding and contextualization.
- Inspection, sanitization, publication, and type attribution.

Adapters may be embeddable or service-bound. An embeddable adapter can be used locally by a
runtime close to the data. A service-bound adapter must be invoked through the Resources service
that provides it, which is appropriate when the adapter depends on server-side state or protected
infrastructure.

#### Selecting an output type from invocation parameters

Leave the adapter's fixed `type` unset for dynamic attribution. A plain
`@ResourceAdapter.Type` method still determines the saved type during import. Use
`@ResourceAdapter.Type(perInvocation = true)` when the selected output can change, for
example from a numeric field to the objects represented by the same table.

The method returns a concrete `Artifact.Type` or, with `perInvocation` enabled,
an `Adapter.Binding`. It can take the configured `Resource` and
the invocation `Urn`. Read the saved schema from `resource.getParameters()` and the
selectors from `urn.getParameters()`. Reject unknown or incompatible selections. Keep
the method deterministic and free of source reads and service calls. An invocation may
be retrieved during both admission and execution. Adapters whose type checks need
external data should save the supported choices at import before opting in.

Resources keeps the catalog key and stored default unchanged. It invokes the opt-in hook
on the detached record for a parameterized retrieval before returning it to the caller.
For a type-only hook, unparameterized retrieval uses the saved type. Runtime also
binds opt-in inline definitions and caches them under the full invocation.

#### Configured profiles

Return `Adapter.Binding(profile, type, geometry, unit, attributes, outputs)` when
selectors change more than the type. The local import validator must establish the
schema and coverage for every allowed profile before the descriptor is committed.
The default is bound without invocation parameters. All profiles use the resource's
existing access policy and inputs. Use separate resources for different rights or inputs.
The adapter must reject unknown profiles, measures and predicates from the saved schema.

Resources checks catalog read access on profiled lookups, including the default.
The selected descriptor retains the complete invocation and the source version.
Discovery carries a compact summary in `im:resourceProfile`, `im:resourceProfileType`
and `im:resourceProfileCoverage`, with optional `im:resourceProfileUnit` and
`im:resourceProfileOutput`. The catalog editor preserves these service-owned entries.
The summary allows model compatibility checks without transferring the full resource.
Units currently require an exact textual match, with `1` for dimensionless values.
Numeric, boolean and concept declarations carry temporal availability. Object validity is tested
by the instantiator against the request.

### Remote quality observations

An encoder serving multiple quality types can accept `Storage.Scanner`. Resources
chooses the writer from the bound type. Numeric encoders may still request a
specific numeric scanner. Supply exactly one value per cell of the requested
shard, including missing cells. Use `BooleanScanner.addMissing()` or
`KeyScanner.add(null)`. Boolean readers must check `isValid()` before advancing.

The Avro schema is unchanged. For typed qualities, `Instance.intData` carries
the dense array and `dataKey["@klab"]` identifies its interpretation.

| Tag | Payload | Dictionary |
| --- | --- | --- |
| `boolean/1` | 0 false, 1 true, 2 missing | Only the tag |
| `concept/1` | 0 missing, 1 through N local codes | Decimal keys 1 through N map to distinct canonical URNs |

Use at most 4,096 terms with at most 1,024 characters per URN. The receiver
checks the tag, dictionary, codes, geometry, array length and destination type.
Runtime validates the terms against the target's committed worldview and
type before writing cells. The observation owns the persistent codes. Each
response may assign different wire codes. Both types use the numeric path's
fill-curve conversion and one job per requested shard. Update Resources
and Runtime together. Older readers reject the tagged integer array.

Runtime checks the actual target again when compiling or replaying a resource call.
Service-bound profiles run at the owning Resources service even if the same plugin
is present in Runtime. Use `Data.Builder.object` with singular semantics, the native
geometry, a human-readable name and a stable two-part identity. Remote registration
preserves the name independently from the identity. Child observables are resolved
once per distinct semantics per response.

#### Instant samples in a requested step

An adapter with a `@ResourceAdapter.Contextualizer` can use
`ResourceTime.publishSamples(copy, samples)` when its encoder collects point samples
inside a requested step. Publish sorted, distinct `Span(t, t, t, null)` entries
for the selected invocation on the detached copy. A point at the right boundary
belongs to the next step. A request for a single instant matches only that instant.

The Resolver verifies native evidence before assigning each occupied step once.
The encoder receives the step and is responsible for filtering and reducing its
samples. Missing steps remain available to other producers. Keep using
`ResourceTime.publish` for continuous support and for points that are valid only
at the exact timestamp. Detaching a resource clears either selection.

### Reading object features without instantiation

Implement `FeatureProjection.Reader` on a thread-safe resource adapter to offer read-only
geometry and metadata to other adapters. `ResourcesService.readFeatures(request, scope)`
checks catalog read permission and binds the requested invocation to an object profile.
The Resources client also exposes this through `POST /readFeatures`. The serving catalog
must own the resource. The operation has no observation, target scanner or twin writes.

* A null request geometry asks for a descriptor. Validate the requested fields where
  the schema is known. A data request carries the exact context and a sorted field list.
  Forward `request.nextPath()` to dependencies so cycles fail even across profile changes.
* Emit a stable source identity, original geometry including any validity, and scalar
  metadata through the sink. Signal page failures with an exception. Only call
  `completeKeyDomain()` when the result establishes **all** keys before context filtering.
  The collector enforces identity uniqueness, field selection, a 50,000-feature limit
  and a 16 MiB budget for serialized entries.
* Leave `featureRevision` null unless a leaf snapshot is safe to share across authorized
  calls in one context and transaction. Vary it with the source and settings. The owner
  rechecks permission before a cache hit and does not cache thrown errors. A trusted
  in-process scope can provide an explicitly bound projection via `FeatureProjection.Bindings`.
  The binding provider owns its transaction lifetime and must withdraw stale projections.
* A saved consumer with `FeatureProjection.LINKED` set to true can receive the original
  spatial dimension in `FeatureProjection.REGION` when a remote numeric request uses
  a smaller scanner shard. The transport sends this optional header for encodings up to
  3,000 bytes. Keep writing into the requested shard. Larger regions use shard-local reads.

See `klab.component.table/docs/STAGE4.md` for the country example and cache measurements.

### Service-bound adapters with a shared implementation

`@ResourceAdapter(inheritMethods = true)` lets a concrete provider reuse public
annotated lifecycle methods from its base class. The registry skips inherited
static methods, including file importers, and compiler-generated bridges.
The default continues to inspect methods declared on the provider itself.

A provider implementing `Adapter.SettingsAware` receives a supplier through
`bindSettings` at registration. Retain the supplier and obtain the current
version-specific settings at the start of each operation. This also covers
direct calls such as feature and mapping projections. Keep host settings private.
Authorize the caller and resolve any named vault credential before snapshot reuse.

The table component uses this contract for `table.sql`, `table.sdmx` and
`table.sparql`. An empty host catalog disables access. Reviewed queries and
endpoints live on the owning Resources service. PostgreSQL vault entries use
`postgresql://host:port/database` with an explicit port and one database name.
A different host, port or database requires a matching grant. Credentials,
queries and fragments are invalid in the endpoint URI.

See `klab.component.table/docs/STAGE6.md` for the configuration examples,
snapshot lifetime, publication checks and export permissions.

### Component compatibility and archive delivery

Installation checks `Plugin-Requires` before copying the incoming JAR. Verify
a replacement in an isolated registry first, including a restart. An alpha
version alone cannot distinguish builds that use different API snapshots.
The Stage 7 table plugin checks for mapping projection v2 when it starts.

Direct component export checks the installed descriptor's usage rights and
requires a registered archive hash. A restricted archive requires an authorized
authenticated identity. The usage grant controls distribution of the code.
Data reads still require their own caller and resource checks. Keep a trusted
digest of the approved build for verification after transfer.

### Extended lookup columns

Resource-backed lookups with interval or exact concept inputs use version 2
of `MappingProjection`. Ordinary literals, wildcards and code tables keep the
version 1 wire contract. Extended columns can only classify inputs. Intervals
become ordinary bounded numeric matchers. Concept matching resolves each
distinct term once per binding, pins the semantic fingerprint and compares
canonical URNs in the scalar loop. Runtime rechecks the owner and protocol
when restoring the plan. Hosts can disable v2 actions with
`-Dklab.mapping.classifiers.enabled=false` or all resource-backed actions
with `-Dklab.mapping.resources.enabled=false`. Inline tables are independent.
See `klab.component.table/docs/STAGE7.md` for migration and rollback checks.

### Compiled mapping actions

An adapter can implement `MappingProjection.Reader` for `MAP` profiles. The caller
uses `ResourcesService.readMapping` with a resource invocation, `CODES` or `LOOKUP`,
and an optional revision. The owning Resources service checks read access, binds the
profile and invokes the reader. A reader must authorize any additional sources, reject
partial reads, and make its revision depend on all data, configuration and dependency
versions that can affect the result. It must support concurrent reads.

Return ordered, typed literals. Use canonical decimal text for integer keys and
represent wildcard cells separately. A full projection is nonempty and bounded by
4,096 rows, 64 columns, 65,536 cells and 4 MiB. For a revision check the reader must
verify freshness and return an empty row list with the same revision. Never interpret
file contents as code. The resource descriptor and source model keep references and
schema, without copying the rows.

KIM `classified according to <urn>` and one-way `lookup(...) into <urn>` use these
profiles. Resolution validates model bindings and records revisions in admission
receipts. The Resolver lowers the rows into normal LUT service calls. Runtime checks
the pin before scalar compilation, including when restoring a plan. The optional
`im:mappingPaletteV1` observation metadata contains a revision line followed by
canonical concept URNs and signed ARGB values separated by a tab. An effective
`@colormap` replaces this fallback at render time.

Use the `1.0.1-SNAPSHOT` KIM and KIM IDE bundles together. The `klab.lsp` editor
archive and Services POMs select these versions. See `klab.component.table/docs/STAGE5.md`
for the build sequence and authoring examples.

### Authorities

Authorities connect the Reasoner to external terminologies and classifications that are too large
or too specialized to load into a worldview in full. Component classes implementing
`org.integratedmodelling.klab.api.services.Authority` are discovered through the Java `@Authority`
annotation. Their descriptors
advertise a stable provider URN, whether the provider is embeddable, and any known sub-authorities.

Resources services advertise and deliver authority components but do not host authority
implementations. A Reasoner instantiates them. Embeddable providers may be transferred from
Resources and installed by a Reasoner on demand; non-embeddable providers are available only on
Reasoners where their component was explicitly installed. A worldview binds the provider URN to a
local name and configuration, independently for each `requires authority` declaration. The full
provider, binding, and reasoning contract is documented in [Authorities](AUTHORITIES.md).

The intended source integrity rule limits authority offerings to the certified Resources services
contributing to the loaded worldview, including authorized higher-tier contributors. Generic
component distribution by an ordinary Resources service does not confer that role. Enforcement
and an explicit full-local development association remain pending; see
[worldview provider integrity](AUTHORITIES.md#worldview-provider-integrity-rule).

### Import And Export Schemata

Importers and exporters describe transport formats for k.LAB assets. They may be defined in a
library or attached to a resource adapter. A schema can be based on binary content, such as a file
or stream, or on named properties.

The built-in component I/O library currently defines:

- `component.kar.import`: import a component by uploading a `.kar` archive.
- `component.maven.import`: import a component from Maven coordinates.
- `component.jar.export`: export an installed component archive.

Other components can add domain-specific import and export schemata for resources or other assets.

### Runtime Services

`@KlabFunction` contributions become executable service implementations. Depending on their
signature and metadata, they may serve as contextualizers, filters, producers, value functions, or
other runtime functions used by k.IM, k.Actors, and the observation language. Their descriptors
include declared parameters, inputs, outputs, geometry constraints, artifact type, fill curve, and
parallelization hints.

## Import Paths

### Direct `.kar` Import

A direct import uploads a component archive to a service. The registry validates that the archive
looks like a Java archive with a manifest, copies it into `plugins/`, loads it with PF4J, and scans
it for k.LAB contributions.

Direct imports are intentionally local. They do not record Maven coordinates, so the registry
cannot automatically rediscover a newer build. The hosting service therefore reports the imported
archive as up to date until a replacement `.kar` is uploaded. Updating a directly imported
component means uploading that replacement or importing a newer version. Services that copied the
component as a dependency can still discover the replacement through the hosting Resources
service's component descriptor.

### Maven Import

A Maven import identifies the component with:

```text
groupId:artifactId:version
```

The registry asks the Maven component cache for the artifact with classifier `component` and
suffix `kar`. The cache first looks in the local Maven repository, then in configured remote Maven
repositories when needed. The resulting `.kar` is cached, installed into `plugins/` as a `.jar`,
loaded with PF4J, and registered with its Maven coordinates.

Maven-sourced components keep their coordinates in the component descriptor. That source
information is what enables later update checks.

### Service-to-Service Transfer

An installed component can be exported as a Java archive and imported by another service. A
component resolved from a Resources service is recorded as a `DEPENDENCY`, including that source
service id and timestamp. When known, Resources also transports the component's Maven coordinates
as provenance. Those coordinates permit a local Maven override; they do not turn the dependency
into an independently Maven-managed import. A manually exported archive uploaded without that
provenance is a direct local `FILE` import instead.

The four acquisition paths and their update owners are therefore:

| Acquisition path | Installed type | Update owner |
| --- | --- | --- |
| Local `.kar` uploaded to a Resources service | `FILE` | An administrator uploads a replacement. |
| Local Maven repository | `MAVEN` | The importing service's Maven cache checks a changed local artifact for a SNAPSHOT. |
| Remote Maven repository | `MAVEN` | The importing service's Maven cache checks remote SNAPSHOT metadata and downloads when required. |
| Local or remote Resources service | `DEPENDENCY` | The consumer first accepts a newer same-version SNAPSHOT from its local Maven repository; otherwise the advertising Resources service is authoritative. |

The Resources host may itself have acquired the component through any of the first three paths. A
dependent service never queries or downloads from a remote Maven repository. Its complete priority
order is: a newer local Maven SNAPSHOT, then the descriptor and archive installed at the exact
advertising Resources service. Thus a developer's local `mvn install` takes precedence, while in
all other cases Resources remains authoritative even if a newer remote Maven artifact exists.

## Registration And Discovery

After PF4J loads a component, the registry scans it and builds a `ComponentDescriptor`. The
descriptor records:

- The component id, version, and description from the plug-in descriptor.
- The local source archive and its file hash.
- Maven coordinates, when the component came from Maven.
- Usage rights inferred from the plug-in manifest.
- Libraries, actors, adapters, authorities, services, annotations, verbs, importers, and exporters.
- The source service id, when applicable.
- The registration or update timestamp.
- The import type: `BUILT_IN`, `FILE`, `MAVEN`, or `DEPENDENCY`.
- The last computed update status and timestamp of the latest version known at the source.

The update status is one of `NOT_UPDATEABLE`, `UNKNOWN`, `UP_TO_DATE`, or `UPDATE_AVAILABLE`.
`latestVersionTimestamp` is zero when the source cannot provide an authoritative timestamp. These
fields are computed for advertised descriptors and do not alter or install components. Stable
Maven releases and the built-in service component are not updateable; Maven SNAPSHOTs, directly
imported `.kar` archives, and dependency copies are updateable through their respective sources.

The descriptor is saved to `catalog.json` and indexed by contribution type. Service verbs,
adapters, authorities, annotations, verbs, importers, and exporters can then be resolved by name.
Authorities are indexed by their provider URN; the worldview-local name is a separate Reasoner
binding and is not a component-registry key. When more than one descriptor can satisfy a request,
the registry prefers the highest version compatible with the requested version. Exact version
requests are matched exactly.

The registry also has a local service component. This makes built-in service libraries, adapters,
and authorities visible through the same lookup mechanism used for imported components.

## Component History

Each service records the lifecycle and synchronization events that affect its own copy of a
component. This applies equally to primary `FILE` or `MAVEN` installations and to `DEPENDENCY`
copies held by secondary services. Recorded events include registration, discovery of a newer
build, update start and completion, unload, deferred restart installation, rollback, and failures.
Routine update checks that find no new build are deliberately not recorded.

Events produced after an update candidate is selected include a machine-readable decision and
policy in `details` (for example `LOCAL_MAVEN_PRECEDENCE` or `RESOURCES_AUTHORITY` and
`LOCAL_MAVEN_THEN_RESOURCES`). This makes the selected source and its rationale visible in the IDE
History dialog. The typed event retains service IDs for correlation and also carries user-facing
service names when the service is visible; clients should display the name and use the ID only as a
fallback.

History is exposed as a typed projection through the generic service `info` API. A client can use:

```java
service.info(
    componentId + "@" + componentVersion,
    KlabAsset.KnowledgeClass.COMPONENT,
    ComponentHistory.class,
    userScope);
```

Omitting `@version` returns events for all retained versions of that component. Events are returned
newest first. The same visibility check used for component descriptors is applied before history
is returned, so an IDE can fetch this projection when a ComponentCard history action is opened
without a separate administration endpoint.

## Versioning And Compatibility

Component versions are independent from the k.LAB service version, but they must declare whether
they can run with the hosting k.LAB version. Compatibility is controlled through the plug-in
manifest's PF4J version requirement, conventionally `Plugin-Requires`.

At startup the component manager sets the PF4J system version to the current k.LAB version. During
update checks, a candidate replacement archive is opened before installation and its version
requirement is checked against the current k.LAB version. If the requirement is absent, blank, or
`*`, the archive is accepted as compatible. If it declares an incompatible requirement, the update
is skipped and the existing component remains installed.

For predictable maintenance:

- Use stable semantic versions for released components.
- Use `-SNAPSHOT` only for components that are expected to change in place.
- Set `Plugin-Requires` narrowly enough to prevent loading against incompatible k.LAB releases.
- Keep the PF4J plug-in id stable across versions of the same component.
- Use unique names for libraries, actors, adapters, authorities, and service verbs.

Side-by-side descriptors for multiple component versions can exist in the catalog, but PF4J plug-in
ids are unique in the running plug-in manager. In practice, the runtime should be maintained as one
active version of a plug-in id at a time, with the registry selecting the best compatible
descriptor for lookups.

## Update Modes

Components can be updated manually or automatically. Scheduled repository polling applies only to
Maven-sourced SNAPSHOT components. Dependency copies are checked on demand when a secondary
service resolves a library service call, Java actor, adapter, or authority contribution.

Update discovery follows the component's import type:

- A hosted `MAVEN` SNAPSHOT checks the Maven component cache and configured repositories. Its
  latest timestamp comes from the selected local artifact or remote snapshot metadata.
- A hosted `FILE` component has no external repository to poll. Its current registration timestamp
  is also its latest-known timestamp; uploading a replacement advances both.
- A `DEPENDENCY` component with SNAPSHOT coordinates first checks only the local Maven repository.
  A different, newer local artifact makes its status `UPDATE_AVAILABLE`. If there is none, it asks
  the `ResourcesService` identified by `sourceServiceId` for the matching hosted descriptor. A
  newer hosted registration or an update advertised by that service then makes the dependency's
  status `UPDATE_AVAILABLE`. Remote Maven repositories are never consulted by this path.
- `BUILT_IN` components and stable Maven versions report `NOT_UPDATEABLE`.

This separation is important operationally: a local Maven install is an explicit developer
override. Otherwise the Resources service owns and serves hosted components, and Runtime,
Reasoner, and other secondary services refresh dependency copies from that Resources service.

### Dependency Refresh During Resolution

Before resolving a library service call, Java actor, adapter, or authority from a dependency
component, the consuming service first checks for a newer local Maven SNAPSHOT. If none is selected,
it checks whether the exact source Resources service is currently visible and compares the
installed timestamp of the matching source descriptor with the timestamp of its local dependency
copy. Only a source component that is already installed with a newer timestamp triggers
replacement; an upstream update merely advertised by the source is not copied until the source has
installed it.

Runtime services use this scope-aware lookup before compiling or executing a component-provided
`ServiceCall` reactor and before resolving a Java actor or agent adapter. Replacement therefore
precedes selection of reflective methods and classes, avoiding new executions retaining a
descriptor from the older build. Objects and agents already executing from the old class loader
are not migrated; update them during a quiet maintenance window when stateful implementations are
in use.

When the contribution is not installed at all, the consumer resolves its full ServiceCall URN as
`SERVICE_IMPLEMENTATION` through the scope's merged Resources client. A current Resources service
must return the embeddable `COMPONENT` descriptor that provides the implementation. After transfer,
the Runtime verifies that the requested function is registered and adds a
`SERVICE_IMPLEMENTATION` result to the requirements returned to the Resolver; this is what makes
the newly available prototype visible while the resolution graph and dataflow are compiled. All
services participating in a stack should therefore run the same version of this discovery
contract.

Resource URNs have a separate adapter-discovery path. A universal resource has the form
`klab:<adapter>:...`; it contains no stored data and therefore has no resource-catalog entry. When
Runtime resolves such a RESOURCE and the named adapter is not installed locally, it first uses any
COMPONENT dependency returned with the resource. If none was returned, it explicitly resolves the
second URN element as a `RESOURCE_ADAPTER` through the merged Resources client. That resolution
returns the providing COMPONENT, which is transferred and installed before dataflow compilation
continues. Runtime then verifies that the component registered an
embeddable adapter with the requested version. The synthetic RESOURCE descriptor is retained in the
resolution result, but it is not passed to catalog retrieval: the now-local adapter synthesizes the
Resource when the compiled dataflow uses it.

Embeddability is an execution choice, not a condition for resolving a universal resource. When the
hosting Resources service advertises a non-embeddable adapter, Runtime retains the synthetic
RESOURCE descriptor and its source service ID without requesting the component. The compiled
dataflow retrieves the synthesized Resource from that service and selects `RemoteAdapterExecutor`,
which obtains data through the Resources contextualization/Avro transport route. Component
synchronization is used only for an adapter advertised as embeddable.

An install or actual same-version build replacement sends informational start and completion
notifications through the initiating scope. Runtime messaging subscribes to the Info queue by
default, so these notifications can be displayed by the submitting client during a longer
submission, resolution, or contextualization cycle. Checks that find no newer build remain silent
and are not added to component history.

The source service is not required to be present when the consumer initializes. If it is absent,
resolution continues with the local copy and the same check is made again on later resolutions.
When a newer source installation is available, the replacement archive is exported and validated
before the consumer attempts to unload the active component. A successful replacement is registered
and started before resolution continues. The registry preserves or restores the installed
component whenever possible if replacement fails. A scope-aware library service-call or Java actor
lookup then rejects the request instead of selecting that known-stale component; update-check APIs
that do not immediately consume the contribution simply report that no replacement was installed.

If the validated replacement cannot be installed immediately, for example because Windows still
holds the active archive open, it is saved in the component repository's `pending-updates/`
directory. On the next service restart it is copied into `plugins/` before PF4J initializes and its
dependency provenance is restored from the local marker. This startup operation is entirely local
and does not depend on the source Resources service being available. If export or validation fails
before an archive can be staged, no restart action is possible and a later resolution retries the
source check instead.

### Manual Direct Update

Upload a new `.kar` archive with `component.kar.import`, or use the service path that verbs the
same importer. This is the right path for local development builds, private hand-offs, and
components that are not published to Maven.

The update is local to the service that receives the archive. The registry loads the replacement,
rescans its contributions, updates the descriptor, and saves the catalog.

### Manual Maven Update

Import the desired Maven version with `component.maven.import`, or call the registry's Maven
installation path. This works for stable releases and snapshots.

For stable releases, prefer publishing a new version and importing that explicit version. Stable
versions are not expected to change in place, so they are not part of the automatic SNAPSHOT update
loop.

### Explicit SNAPSHOT Check

`ComponentRegistry.checkForUpdates()` performs a read-only update check for Maven-sourced SNAPSHOT
components. It walks the registered components and considers only descriptors that have Maven
coordinates whose version identifies a SNAPSHOT build. It does not synchronize an artifact,
unload a component, or install a replacement.

For each candidate, the Maven cache determines whether:

- The cached artifact is up to date.
- A different artifact exists in the local Maven repository.
- A newer snapshot appears to exist in a configured remote repository.
- The status cannot be established.

The result reports available updates and diagnostics. The component descriptors advertised by the
service provide the structured `updateStatus` and `latestVersionTimestamp` used by administration
clients.

### SNAPSHOT Update Actions

`ComponentRegistry.updateMavenSnapshotComponents()` composes discovery with updates for all changed
Maven SNAPSHOTs, preserving the existing automatic behavior. `updateComponent(id, version, scope)`
is the service-aware targeted action: for dependencies it applies the same local-Maven-then-
Resources precedence used during resolution. When an update is indicated, these actions
synchronize the artifact, compare the candidate file hash to the installed descriptor hash,
verify k.LAB compatibility, unload the current component, install the replacement archive,
register the new descriptor, and save the updated catalog.

Administrators invoke targeted update and removal through the common settings API by posting a Map
to `UPDATE_COMPONENT` or `REMOVE_COMPONENT`. Both maps require `component` and accept `version`;
their result map contains `result`, `message`, `action`, `component`, and `version`. The settings
controller independently enforces `CRUDOperation.ADMINISTER`, and the IDE enables the matching
ComponentCard actions only when the target service advertises that permission. Removal of the
built-in service component is rejected. Explicit removals are recorded in component history with
an `ADMINISTRATOR_SETTING` trigger; update events retain the source-selection rationale described
above. A no-op update request that finds no newer build is not added to history.

Hash comparison is important because SNAPSHOT timestamps and repository metadata can be noisy. If
the retrieved archive has the same content hash as the installed archive, the registry does not
replace the component.

### Startup Update

Services can request a one-time check and update after component registry initialization. The
startup option is:

```text
-updateComponents
```

The current service startup options enable this by default. Implementations that only use the
`StartupOptions` interface inherit the same default unless they override it.

### Periodic Automatic Update

Services can also schedule repeated SNAPSHOT checks and updates:

```text
-autoUpdateComponents
-componentUpdateIntervalMinutes <minutes>
```

The interval defaults to five minutes and is clamped to at least one minute. Scheduled checks run
quietly: successful updates are logged, and failures are reported through service logging without
stopping the service.

Periodic updates should be enabled deliberately. They are useful for controlled development and
integration environments where SNAPSHOT components are expected to move. Production services
should normally prefer explicit stable versions or an explicit maintenance operation.

## Cache Behavior

The Maven cache keeps a small catalog for each synchronized artifact. Its entries include the Maven
coordinates, cached file, content hash, and last-modified time. The update strategy is:

1. Prefer the local Maven repository when the requested artifact exists there.
2. Compare the local artifact hash with the cached hash.
3. For SNAPSHOT versions not available locally, check remote snapshot metadata.
4. Download or copy only when the cache says an update is needed.
5. Keep the previous cached artifact if retrieval fails.

This makes local development fast: installing a new SNAPSHOT into the local Maven repository is
enough for the next explicit or scheduled check to notice a content change.

## Operational Guidance

Component loading is hot-swappable, but the practical safety of replacing a component depends on
what is using it. Updating a component that is actively serving contextualization, resource
validation, or long-running operations can leave callers with references to classes from the old
plug-in. Windows file locking can also prevent immediate replacement of archives in some cases.

For low-risk operation:

- Update during service startup or a quiet maintenance window when possible.
- Prefer explicit update checks over frequent automatic checks in production.
- Keep component archives dependency-free and small.
- Do not put non-component files in `plugins/`.
- Treat imported components as trusted code. Manifest usage rights govern resource visibility and
  sharing, but they are not a security sandbox.
- Keep stable releases immutable. Publish a new version instead of replacing an old release.
- Use SNAPSHOT automatic updates only where changing artifacts in place is acceptable.

## Packaging Checklist

For a new component, use the `org.integratedmodelling:klab.component.archetype` archetype rather
than assembling the PF4J and packaging boilerplate by hand. It always creates the required
`KlabComponent` entry point and can independently add compilable starters for libraries and
contextualizers, agents, resource adapters, importers/exporters, and authorities. The complete
command, property reference, build workflow, and Central deployment setup are documented in
[Maven Builds And Component Archetype](MAVEN.md#create-a-component-project).

A component archive should include:

- A unique PF4J plug-in id that is also meaningful as the component id.
- A component version.
- A plug-in class implementing the k.LAB component contract.
- A human-readable description.
- A provider or vendor identity when available.
- A license or rights declaration that can initialize usage rights.
- A `Plugin-Requires` constraint for the compatible k.LAB version range.
- Only the classes and resources needed by the component itself.
- The project license; generated components include GNU Affero GPL version 3 by default.

The Maven artifact intended for component import should be published with classifier `component`
and suffix `kar`, so the registry can resolve it as:

```text
groupId:artifactId:version:component:kar
```

The import-facing coordinate remains the simpler:

```text
groupId:artifactId:version
```

## Minimal Workflows

Install a component from a local archive:

```text
component.kar.import(file = my-component.kar)
```

Install a component from Maven:

```text
component.maven.import(
  groupId = org.example,
  artifactId = my-component,
  version = 1.2.0
)
```

Install a development SNAPSHOT and let the service check for newer local or remote builds:

```text
component.maven.import(
  groupId = org.example,
  artifactId = my-component,
  version = 1.3.0-SNAPSHOT
)
```

Then run the explicit bulk or targeted update action from the hosting service, or start the service
with periodic updates enabled:

```text
-autoUpdateComponents -componentUpdateIntervalMinutes 10
```

The automatic path will update only if the component is Maven-sourced, its version is a SNAPSHOT,
the retrieved archive hash differs from the installed archive hash, and the candidate archive is
compatible with the current k.LAB version.
