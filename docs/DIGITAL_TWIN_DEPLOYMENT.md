# Deploying digital twins from k.LAB projects

Deploy a k.IM project directly when you need one working digital twin for a
specific decision. The project gives the study its scientific setup and
resolution scope. The Runtime runs the saved initialization and gives the
resulting twin a URL. Open that URL to add observations, inspect the evidence
behind a result, and continue the same study with authorized colleagues.

## Deploy one twin for a decision

For example, a watershed team deciding which sub-basins to survey before the
next wet season can deploy one basin twin. The project identifies the basin,
the relevant period, the observer and any grid alignment. It supplies the models
and data references that the team uses to estimate runoff. A map and a table by
sub-basin can organize the evidence for the field plan. The decision still
depends on the coverage, methods and inputs behind those results.

1. **Define the case.** Save the relevant k.IM project and choose **Digital twin** in its deployment settings. Choose **Until explicitly deleted** for a study that should survive a Runtime restart. Use the root namespace to initialize the observer and any observations needed at opening.
2. **Review and deploy.** Run **Check saved initialization** to review the saved project. Open **Deploy project** on the Runtime dashboard, or drag the project to the twin panel in the IDE with a local Runtime selected. Preview the source, dependencies and initialization. Supply a spatial extent if the observer leaves it open, then confirm. The [command-line route](#deploy-and-open) uses the same deployment.
3. **Check the resulting study.** Open the twin and confirm its subject, observer, extent and initial results. For a decision-driving observation, inspect the supplying activity, source, coverage and method. [Observation provenance](PROVENANCE.md) and [observation tables](TABLES.md) describe the checks and summaries available.
4. **Return to the study.** Save the twin URL. Give collaborators access to the working twin under the appropriate permissions. For a guest audience, use a [read-only publication](#publish-a-read-only-guest-view) and select the facts that can be shared.

[Project dependencies](#compose-a-twin-from-project-dependencies) let you use
shared domain projects in this same twin. The main project controls
initialization and its eligible models take precedence. Deploy the project again
with a different dependency list or extent to create a separate working record
for another case.

The standard explorer lets the team inspect the twin at its URL. If the project
needs a dedicated decision interface, set `behaviorUrn` to an admitted web app
behavior. Authorized users then open the application at the same twin URL and
can switch to the explorer to inspect the underlying observations.

## Other launch and sharing patterns

Choose a template when the study calls for a new instance per visitor. Choose a
federation when the inputs are independently maintained running twins. [Choose a topology](DIGITALTWINS.md#choose-a-topology)

| Deployment mode | When initialization runs | Who chooses missing bounds | Typical use |
| --- | --- | --- | --- |
| **Digital twin** | Once, when you deploy | Publisher | One working record that authorized people reopen |
| **Independent template** | Once per visit, as the visitor | Visitor | Different regions, private inputs, editable starting data |
| **Hierarchical template** | Once per published version, as the publisher | Publisher | Many private scenarios using one live parent’s observations, values and events read-only |

Keep the **twin URL** to revisit an instance, the **template URL** to create another instance, or the **read-only publication URL** to share selected information with guests. For combining existing twins from different providers, see [choosing a topology](DIGITALTWINS.md#choose-a-topology).

## Set up the project

Open project settings in the **klab-ide** workspace editor or in Resources **Workspaces**. Under **Digital twin deployment**, choose **Digital twin** for one continuing study, or choose the template mode suited to your visitors. Save the settings and source edits. Use **Check saved initialization** to review the root namespace, step order and diagnostics. Changing or removing the project's deployment settings leaves existing instances on their deployed revision.

The settings live in the `digitalTwin` section of `META-INF/manifest.json`. Its presence makes a project deployable.

| Setting | Options |
| --- | --- |
| `name` | Optional display name. The Runtime uses the project name when omitted. |
| `description` | Optional description. |
| `behaviorUrn` | Optional URN of a behavior in this project or another project visible to the caller. Use a URN without spaces. A web app behavior opens at the twin URL. A context behavior runs in the twin while the standard explorer provides the interface. |
| `dependencies` | Optional ordered list of project URNs to include in the twin's resolution scope. [Project dependencies](#compose-a-twin-from-project-dependencies) |
| `persistence` | Direct-twin lifetime. The default is `EXPLICIT_ACTION`. See the table below. |
| `idleTimeoutMinutes` | Positive whole minutes for a direct twin using `IDLE_TIMEOUT` or `REINITIALIZED_ON_TIMEOUT`. Required for those two policies. |
| `template` | Selects template mode. It requires its own `idleTimeoutMinutes` and accepts the optional `persistentUsers` and `persistentGroups` lists. Omit the direct-twin persistence and timeout fields in this mode. |
| `template.hierarchical` | Set to `true` to share a live parent read-only with every sandbox. Omit it or use `false` for independent initialization. |
| `publicationDraft` | Optional starter content for the owner's read-only publication. Publication requires an explicit action on each twin. |

| Direct-twin persistence | Lifetime |
| --- | --- |
| `EXPLICIT_ACTION` | Retains state across Runtime restart. The twin remains until explicitly deleted. |
| `IDLE_TIMEOUT` | Deletes the twin after the configured inactivity interval. |
| `REINITIALIZED_ON_TIMEOUT` | Resets the twin to an empty state after the configured inactivity interval. Its URL remains available. |
| `SERVICE_SHUTDOWN` | The twin's lifetime ends when its host Runtime shuts down. |
| `ONE_OFF` | The twin's lifetime is bound to its containing scope and ends on Runtime shutdown. |

### Build a starter project

Choose **Build twin project** in Resources Workspaces, or run the interactive command below. Use the local Resources service name. The wizard asks for a workspace, dot-separated project name, deployment mode, name, description, behavior and the relevant persistence fields. You can add a grid with a WGS84 anchor and cell span in metres, an observer with semantics, bounds and an optional time range and step, and initial observables. Semantic inputs require a Reasoner. Choose the Runtime's default observer to defer the spatial extent to deployment or launch.

```text
klab project create --digital-twin --service LOCAL_RESOURCES
```

At the CLI deployment mode prompt enter `direct` (the default), `template` or `hierarchical`. Both template modes ask for the timeout and keeping policy. The web builder offers the same choices as the project editor.

Review the generated manifest, namespace and diagnostics, then confirm creation. Resources can create the workspace as part of this action. Open the workspace from the same Resources service in the IDE to edit the generated settings and k.IM source. Deployment is a separate action.

The CLI choices `durable`, `idle`, `session`, `shutdown` and `reset` map to `EXPLICIT_ACTION`, `IDLE_TIMEOUT`, `ONE_OFF`, `SERVICE_SHUTDOWN` and `REINITIALIZED_ON_TIMEOUT`. The default choice is `durable` for direct twins. The wizard defaults to 60 minutes where it asks for a timeout and to a longitude/latitude anchor of `0,0` when you supply a grid span. Enter the observer's end year as an exclusive bound.

### Initialize the twin

Drop the first dot-separated element of the project name to get its root namespace. The project `example.water.basin` uses `water.basin`. The declared namespace name determines the match. A single-element project name or a project with no matching namespace can deploy with an empty initialization plan.

In the root namespace, put `@init` or `@init(order=n)` on declarations to run at creation. Use at most one grid and one observer. The Runtime processes the grid first, the observer second, and observations, models, tables and resources last. Within each phase, it sorts by ascending integer order. An omitted order uses the declaration's one-based source position, and ties follow source order. Unsupported, duplicate or invalid declarations appear in the check with source locations. A required step that fails to resolve fails deployment.

```text
namespace water.basin;

@init
define grid lattice as { anchor: "POINT (1 2)", span: "1000 m" };

@init
define observer initial_observer as {
  semantics: "imod:FieldObserver",
  space: {
    projection: "EPSG:4326",
    shape: "POLYGON ((1 2, 1.02 2, 1.02 2.02, 1 2.02, 1 2))"
  },
  time: { start: 2020, end: 2022, step: "1 year" }
};

@init(order=1)
define observation initial_1 as {
  semantics: "imod:FieldObserver",
  space: { projection: "EPSG:4326", shape: "POINT (1.006 2.006)" }
};
```

Use semantics from the project's worldview. A grid uses a point `anchor`, a positive `span` in CRS units or as a length or angular quantity, and an optional `projection` that defaults to `EPSG:4326`. The optional booleans `strict` and `snap` both default to true. False `strict` allows normalization of grid spacing. `snap` controls snapping the anchor for a global grid. Optional `resolutions` lists supported spans, including the base span, with equal scale factors on both axes. With no list, the lattice has power-of-two resolution levels.

The observer uses a concrete singular agent and sets the default observed geometry and temporal settings. If it has no observed space or the root has no observer, choose a spatial extent on the Runtime map. This preserves authored time settings. Use a separate `occupied` map for the agent's own space or time. It defaults to universal occupancy.

For a twin that keeps running after initialization, use an observer time such as
`time: { start: 2024, step: 1.day, realtime: true }`. With no `end`, the preview shows
the current time. Each independent launch captures a fresh cutoff for the observer and
observations that inherit its time. The daily grid in this example stays aligned to midnight
UTC even when deployment happens during the day. A hierarchical child inherits its parent's extent.
The clock starts after publication and resumes when the twin is reopened.
[Observer example](KIM_DEFINE_CLASSES.md#observer) · [Scheduling and limits](OCCURRENCE.md#real-time-observers)

Put `space` and `time` directly in the observer or under a `geometry` object. In `space`, use a WKT `shape`, a `projection` or `crs`, and an optional `grid` resolution such as `"100 m"`. In `time`, use numeric `start` and `end` as years or epoch milliseconds, or specify a single numeric `year` such as `2026`. Set the optional `step` to a time quantity.

A resource initialized with `@init` needs observation `semantics` and a `contextualization` map with a quoted adapter ID. Tagged models follow ordinary admission and observation submission. A table needs a focal subject, so request the report after selecting its subject in the new twin. [Resource initializer example](KIM_DEFINE_CLASSES.md#resource) · [Table submission requirements](KIM_DEFINE_CLASSES.md#table)

Initialization, later observations and behaviors all use the project's resolution scope. Project-private definitions, imports, dependencies, and worldview rules still apply. The selected Runtime and its routed services need access to those inputs.

## Deploy and open

| Source | Example or selection |
| --- | --- |
| Local project folder | `./example.water.basin` or an absolute path. Use a host-local client, a local Runtime, and local Resources that can open the folder. Resources can import an unregistered folder into its `deployments` workspace with your import permissions. |
| Project URN | `project:example.water.basin`. The Runtime resolves an admitted project through the Resources services available to your account. The CLI also accepts the bare project name when it does not name a local folder. |
| Git URL | `https://git.example.org/example.water.basin.git#develop`. Omit the fragment for the default branch. The ref resolves to an exact commit. Git staging requires administration permission on the supplying Resources service. For private Git, use the ID of an authorized Resources credential. |

Use **Deploy project** on the Runtime dashboard for a project URN or Git URL. For private Git, fill in **Saved credential ID**. In the IDE, select a local Runtime and drag the deployable project from the workspace editor to the twin panel. This opens the Runtime preview for the project's URN. Review the source revision, initialization plan and requested extent before confirming.

```text
klab runtime list
klab scope deploy --service LOCAL_RUNTIME ./example.water.basin
klab scope deploy --service LOCAL_RUNTIME --extent=-3.2,43.0,-2.5,43.5 --no-open project:example.water.basin
klab scope deploy --service MY_RUNTIME --credential MY_GIT_CREDENTIAL https://git.example.org/example.water.basin.git#develop
```

Omit `--service` when exactly one eligible Runtime is available. If a direct twin or hierarchical template requires space, the interactive CLI opens the Runtime extent picker and asks you to paste the selected coordinates. Use `--extent=west,south,east,north` for unattended deployment. Use WGS84 degrees with increasing west/east and south/north values within longitude and latitude limits. The CLI prints the resulting URL and opens it unless you use `--no-open`. For a template it opens the management page and prints the separate launch URL. Only independent templates collect missing bounds from each visitor.

### Compose a twin from project dependencies

Set **Dependency project URNs** in the project's digital twin settings. The saved
`digitalTwin` configuration takes a `dependencies` array, for example
`"dependencies": ["project:example.water.shared", "project:example.terrain"]`.
Each entry must identify an admitted project with digital twin settings on a Resources
service available to the deployer. Dependencies can declare their own dependencies.
The deployment preview lists the resolved projects in precedence order.

For a one-off deployment, select **Override project dependencies** in the Runtime
form, including when you open it from the IDE. Enter the replacement list or
leave the field blank to deploy with no dependencies. The CLI accepts the same
replacement through `--dependencies` and an empty replacement through `--no-dependencies`.

```text
klab scope deploy --dependencies project:example.water.shared,project:example.terrain project:example.water.basin
```

The master project supplies initialization, observer and grid settings, behavior,
persistence, and publication. Dependency content is available through the normal
Resources routes, including project-private models in the inherited namespaces.
Namespace-private models still require their lexical namespace. Among eligible models,
the master project takes precedence, followed by dependencies in declaration order
with each project's ancestors visited before the next sibling. Composition deploys
one twin. A template launch or hierarchical child uses the dependency revisions
stored when its template was published.

The Runtime URL is `<runtime-base>/dt/<twin-id>`. It opens directly and also works for existing twins created without a project. Copy it from the dashboard or browser. A private twin requires an account with access. If the behavior URN resolves to an admitted web app, the Runtime opens it for the authorized viewer. Use **Open standard explorer** to switch, or **Open application** to return. The explorer also opens when the configured app is unavailable.

Resources retains a ZIP of the admitted source. Each deployment records its exact project revision and archive digest, plus the full commit ID for Git. A moving branch or saved project edit affects future deployments. Deploy a new revision explicitly to get a new twin. An installed project with conflicting files can block Git acquisition. After the catalog moves away from a twin's revision, its existing state can still open, while new semantic submissions require the matching revision. Reopening stored state does not run `@init` again.

## Follow a live parent

For example, to prepare a common basin for a workshop, add this section to the project manifest. Keep the project's other manifest fields.

```json
{
  "digitalTwin": {
    "name": "Basin workshop",
    "template": {
      "hierarchical": true,
      "idleTimeoutMinutes": 90,
      "persistentGroups": ["instructors"]
    }
  }
}
```

1. Check that all visitors may read **current and future** observations, values, provenance and events from the parent. A visitor who keeps a child keeps that access. The keeping policy controls lifetime only.
2. Deploy and confirm the common extent. Runtime evaluates the grid, observer and `@init` steps with your permissions. A failed initialization leaves the previous version available.
3. On the management page choose **Open live parent**. Keep the parent URL for the publisher. Share the **template URL** with visitors. Each launch checks access to the project, the source revision and capacity. It creates a private twin using the same grid, extent, initial observer and observation IDs without repeating the declarations or copying the graph and value files.
4. Add a measurement in the parent. In a sandbox, open its details and look for **Template · read-only**. Visitors can use inherited subjects as the focus for local results. Use the usual [context handlers](AGENT_COMMUNICATION.md) to react to parent events. A newly published fact can trigger a sandbox action even if the publisher has no handler for it.
5. Update the template only to establish another generation. New visitors use the replacement parent. Existing sandboxes continue following their original parent. Withdrawal stops launches. It leaves access for earlier sandboxes intact. Delete a retired parent only after all of its children are gone.

Older installations may have published fixed baselines. These stay fixed. Publish a new version to opt in to sharing future changes and give users the launch link for a new sandbox. A child URL always reopens that child. It cannot spawn another generation.

To keep a local model up to date, use the actual inherited observation as its
input on the same inherited subject. With an executable saved plan the child
can update local values automatically and keep its own result history. No
handler or extra configuration is required for this calculation. A disconnected
child catches up on owner reconnect. For each storm or other distinct occurrence,
use a semantic handler. A bare handler sees registration. To react at the
modeled start and end, use `@handle({{ earth:Storm }}, phase = BOTH)` with
the project's storm concept. Put it on the observation behavior for each
site that should react within its perception. Put it on the context behavior
to cover the entire authorized feed. See the [elevation and storm examples](DIGITAL_TWIN_COMMUNICATION.md).

For multiple hosts see [Runtime hosting private sandboxes](DEPLOYMENT.md#runtime-hosting-private-sandboxes) and the [32-visitor test](DIGITAL_TWIN_DEPLOYMENT_ARCHITECTURE.md#concurrent-launch-verification). To react to independent sources see [federated notifications](FEDERATED_TWINS.md#notify-a-deployed-twin).

Keep the admitted project available. Reopening stored results does not rerun initialization. New work that needs a retained project revision still checks the installed catalog. If a replacement changes that revision, use a separate project or supplier for the new version to keep the older exercises executable.

## Model visibility for every deployment mode

Declaring `digitalTwin` in the project manifest applies the project boundary to all
k.IM models when Resources loads the project or saves the settings. This includes
models outside the root namespace, even before anyone launches a twin. A declared
`private` model remains namespace-only. All others have at most `project private`
visibility. A child resolves within the defining project and prefers eligible local
models. Public dependencies remain available as fallback. Federation does not add
source projects to the resolver's scope. Put models intended for general network
discovery in a separate project. Removing the DT definition restores authored
visibility on the next catalog update.

## Offer a template

In project settings choose template mode and enter a positive idle timeout in whole minutes. Set **Persistent users** and **Persistent groups** to exact, case-sensitive names. Either list can grant permission. Empty lists mean no owner can make a twin permanent. Use explicit names, without wildcards or exclusions.

Deploy the project and share the `<runtime-base>/dt-templates/<template-id>` link. Opening the link in an active tab starts an authenticated launch and redirects to a new twin URL. An independent template runs the project under the visitor's permissions. A hierarchical template attaches the prepared state. Refreshing a launch in progress returns to the same job. A fresh visit creates a separate twin. The Runtime allows up to five pending or unexpired temporary instances per owner and up to 32 simultaneous template initializations.

Each instance has its own idle deadline. Active owner use can refresh it. The Runtime tracks the deadline across restarts and removes expired state. Use the publisher's management page, at the same template link with `?manage=1`, for these actions.

| Action | Effect |
| --- | --- |
| **Open template** | Start a new instance as a visitor. |
| **Save keeping policy** | Replace the effective lists on this Runtime immediately. Enter one username or group per line, or separate names with commas. The policy applies when owners try to keep any still-temporary instance of the template. |
| **Update template** | Deploy an admitted revision at the same template URL for future launches. Its authored lists replace any Runtime policy override. Existing twins retain the revision they used. |
| **Withdraw template** | Stop new launches while existing instances follow their current lifecycles. The publisher can still manage the policy or update the registration. |

To keep a template twin, sign in as its owner and choose **Options → Keep this twin** in the standard explorer. The option appears when the current template policy grants the owner permission through their username or through a verified group membership. The Runtime checks the policy again on submission. A successful action keeps the same URL, state and revision and removes the idle deadline. Later policy edits apply to future keep requests. The owner can delete a kept twin from the Runtime dashboard. An administrator can delete it through Runtime administration. [Administrator API](DIGITAL_TWIN_DEPLOYMENT_IMPLEMENTATION.md#template-and-promotion-api)

## Publish a read-only guest view

Open the twin's standard explorer as its owner and choose **Options → Read-only publication**. Enter the content, choose **Preview public view**, and select **Publish view**. Copy the generated URL. Anyone with that link can see the published content without signing in. The guest view shows the authored snapshot and cannot browse the twin's internal assets, run observations, start behaviors, or modify the twin. Existing twin permissions still govern the regular URL.

| Field | Limits |
| --- | --- |
| Public title | Required. Up to 120 characters. |
| Summary | Optional. Up to 2,000 characters. |
| Bounds | Optional `west,south,east,north` in WGS84. Use finite, increasing coordinates within the world bounds. The guest map shows the resulting rectangle. |
| Facts | Optional. Up to 12 label and value pairs. Enter `label \| value` on each line. Labels are limited to 80 characters and values to 300. |

In a project manifest, `publicationDraft` uses `title`, `summary`, `bounds` as a four-number array, and `facts` as an array of objects with `label` and `value`. A draft seeds the deployed twin's publication editor. Publishing edits while a view is active updates the existing guest link. Choose **Revoke link** to disable guest access. Revocation survives Runtime restart. Publishing again creates a fresh link.

For service integration and lifecycle details, see the [implementation reference](DIGITAL_TWIN_DEPLOYMENT_IMPLEMENTATION.md).
