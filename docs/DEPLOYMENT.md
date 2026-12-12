# Deploying and operating k.LAB

A site can contribute a single catalog, host digital twins, or run the entire k.LAB service stack. Most sites join an existing k.LAB network and use its Hub. Choose what your institution will own and keep available. The other services can belong to another provider.

This guide covers the Java 21 services in this repository and the separate Hub used with them. [Choosing a deployment](#choose-a-deployment), [installing the services](#install-the-services), [network Hub installation](#operate-a-network-hub), [monitoring](#monitor-the-installation) and [recovery](#maintain-upgrade-and-recover) are the main operator tasks.

## Choose a deployment

| What the site will provide | What to run at the site | What the deployment accomplishes |
| --- | --- | --- |
| Catalog or data publisher | Resources and durable storage for its catalog and files | Other authorized people and services can find, retrieve and maintain the site's published projects, models and data. A small installation can use the built-in database. |
| Shared vocabulary or semantic catalog | Reasoner with access to a Resources provider of the worldview. Host Resources as well if your site publishes it. | Users of participating services can interpret terms consistently. A Resources provider with an operational Reasoner can also index models by meaning. |
| Planning service | Resolver | The network gains a provider that selects data and models and assembles an execution plan. The Resolver uses the services visible in the caller's scope. |
| Twin host | Runtime, its managed Neo4j service and durable storage for retained values | The site owns the lifetime, access and recovery of its twins. Resources, Reasoner and Resolver can all be remote. |
| Complete ordinary installation | Resources, Reasoner, Resolver and Runtime, plus the Runtime's graph and value storage | One organization provides the whole path from published knowledge to hosted results. The roles can share a machine or run on separate hosts. |
| Workstation or evaluation | An Engine client and the local products needed for the evaluation | One operator can try the software using loopback services and a private data directory. An Engine can also connect to existing services. |
| Composed twins across providers | Two source Runtimes, durable storage and a host for the composition. Add delegated authority or coordinated discovery when the deployment calls for them. | A person or application can use one twin to read observations from both sources. [Federated operations](FEDERATED_TWINS_OPERATIONS.md) |
| A new network or recovery of its identity authority | Hub, its database, identity infrastructure and signing material | One logical authority enrolls identities and supplies authenticated clients with the services they may use. A site joining that network normally uses this existing authority. |

### What the names mean

**Resources** is the library. It stores and publishes projects, model descriptions, data references, files and permissions. **Reasoner** interprets their meaning using a *worldview*, a community's shared vocabulary, definitions and observation strategies. **Resolver** is the planner. **Runtime** executes work and keeps the resulting records, their values and their provenance. A *digital twin* is the continuing record of what is known about a subject, for example a river basin. Its owner chooses how long to retain it. [Service contracts](SERVICES.md) · [Twin lifetimes](DIGITAL_TWIN_DEPLOYMENT.md)

The **Engine** runs on behalf of a client, such as the CLI or Modeler. After authentication, the **Hub** advertises the services available to that identity. The Engine carries the selection into a *scope*, the information accompanying work about who is asking, which services they can use and, where applicable, which session or twin they are using. The Runtime uses the services in that scope. A network provider therefore needs the correct advertisements, routes and permissions for its clients, with no requirement to install the other three roles beside the Runtime. Each provider enforces access to its own assets. [Scopes](SCOPES.md) · [Modeler and Engine](MODELER.md)

## Install the services

### 1. Stage one release

1. Use a clean checkout of the intended revision, JDK 21, the repository's Maven wrapper and Maven settings that can resolve that revision's k.LAB snapshot and language dependencies. On Windows use `.\mvnw.cmd` in place of `./mvnw`. Build a deployable service distribution from the repository root.

   ```sh
   ./mvnw -Pwebui -DskipTests clean install
   ```

   Use **`-Pwebui` for a clean server release**, including servers used only through the API. All four register a controller that loads `static/index.html` at startup. The profile installs the pinned Node/npm toolchain and generates those assets. A Java-only build can finish successfully and still leave a server unable to start. The `install` phase assembles the distribution. Run the release's tests separately if packaging with `-DskipTests`. [Dashboard build](WEBUI_ARCHITECTURE.md#build-and-packaging) · [Dashboard controller](../klab.core.services/src/main/java/org/integratedmodelling/klab/services/application/controllers/KlabWebUiController.java)

2. Locate `klab.distribution/target/distribution/klab/<version>/<release>/<build>/`. This is the **build directory** in the commands below. Each product directory contains `product.properties`, its application JAR and its runtime libraries. Copy each required **whole product directory**, including subdirectories such as the graph's `plugins/`. Deploy matching products to the participating machines. Record the source revision, build ID, product checksums and JVM version.
3. Keep the versioned release read-only for the service accounts. In the examples, `/opt/klab/current` points to one staged build. Verify the dashboard asset in the staged product before promotion. This example checks Resources. Substitute the corresponding product for a site hosting a different role.

   ```sh
   export BUILD=/opt/klab/current
   version=1.0.0-SNAPSHOT
   jar tf "$BUILD/klab.server.resources/klab.core.services-$version.jar" | grep -Fx 'static/index.html'
   ```

   Substitute the staged version. If your network publishes prebuilt distributions, its installed k.LAB CLI can also list them with `stack list --remote`. Use `stack sync VERSION/RELEASE/BUILD`, `stack verify VERSION/RELEASE/BUILD` and `stack use VERSION/RELEASE/BUILD` to install, verify and select a specific published build for subsequent local service starts. [CLI distribution commands](../klab.cli/src/main/java/org/integratedmodelling/cli/TerminalStackCommands.java)

### 2. Prepare identity, routes and storage

| Item | Operator action |
| --- | --- |
| Client or workstation | Use the established Engine authentication for that user and network. A loopback service can run with the local user's identity. Keep its local `server-key` private to the account that owns it. |
| Certified network provider | Obtain the service certificate and advertised HTTPS base URL from the network operator. Agree on the role, provider, Hub and permissions. Mount the certificate read-only and pass its absolute path with `-cert`. Check that the account can read the file before starting. An absent service certificate can lead to user or anonymous startup. Verify enrollment through the Hub. Keep the k.LAB identity certificate separate from the HTTPS server certificate and key. |
| Reachability | Arrange DNS, TLS and firewall rules for the base URL as used by the Engine **and by the services that call it**. A proxy must preserve the service context path and authorization/scope headers. Test from each relevant network. Keep the graph, backing databases and administrative interfaces on private routes. |
| Persistent service data | Give each instance a writable, backed-up absolute data root outside the release. `-dataDir /var/lib/klab` places role configuration in `/var/lib/klab/services/<role>/`. Use a separate root for another instance of the same role. Persist the role YAML, service ID, private state, credentials and any external mounts. Keep secret values in the site's secret store. |

On loopback the servers advertise the host, listening port and context path together. For a certified server the certificate supplies the advertised URL. For a non-loopback `-url`, the current server uses the supplied URL as its base. Include the externally visible context path and any non-default public port when configuring this route. Compare the `url` in `/public/capabilities` with the route returned to a real client, especially behind a proxy. [Startup options](../klab.core.common/src/main/java/org/integratedmodelling/common/services/ServiceStartupOptions.java) · [URL construction](../klab.core.services/src/main/java/org/integratedmodelling/klab/services/base/BaseService.java)

For private dashboard administration, set `klab.webui.keycloak.url`, `klab.webui.keycloak.realm` and `klab.webui.keycloak.client-id` to the network's identity provider and public browser client. Register its exact dashboard redirect URIs and web origins in Keycloak. When startup authentication does not supply the trusted Hub, configure `klab.webui.hub.url` (HTTPS, including its context) and `klab.webui.hub.issuer` on the service. Test sign-in and the assigned service permissions with the intended administrator. [Dashboard identity configuration](WEBUI_ARCHITECTURE.md#keycloak-integration)

### 3. Start the selected role

| Role | Distribution product | Default local base |
| --- | --- | --- |
| Resources | `klab.server.resources` | `http://127.0.0.1:8092/resources` |
| Reasoner | `klab.server.reasoner` | `http://127.0.0.1:8091/reasoner` |
| Resolver | `klab.server.resolver` | `http://127.0.0.1:8093/resolver` |
| Runtime | `klab.server.runtime` | `http://127.0.0.1:8094/runtime` |

The following POSIX launcher can be installed as `/opt/klab/bin/start-role`. It reads the Java entry point shipped with the product. Give the service account read access to the release and write access to its data root. Start the graph first when the role is Runtime.

```sh
#!/bin/sh
set -eu
role=${1:?supply resources, reasoner, resolver or runtime}
shift
case "$role" in
  resources|reasoner|resolver|runtime) ;;
  *) exit 2 ;;
esac
product="${BUILD:?set BUILD to the staged build}/klab.server.$role"
main=$(sed -n 's/^klab\.build\.main=//p' "$product/product.properties" | tr -d '\r')
test -n "$main"
cd "$product"
exec java -Dserver.address="${BIND_ADDRESS:-127.0.0.1}" -cp "$product/*" "$main" \
  -dataDir "${KLAB_DATA:?set an absolute persistent data root}" "$@"
```

For example, on a host with a local HTTPS reverse proxy, run the following in the foreground to commission a certified catalog. The loopback binding keeps the backend on the proxy's machine. A proxy on another host requires a reachable private bind address and a restricted backend route.

```sh
export BUILD=/opt/klab/current KLAB_DATA=/var/lib/klab
/opt/klab/bin/start-role resources -cert /etc/klab/resources/service.cert
```

For a custom backend port or context, set both the Spring listener properties and the k.LAB startup options. The packaged Reasoner and Resolver each have an `application.yml` that sets their defaults. For example, the following Resolver listens on port 8193 at `/planner` and uses those settings in its startup options. For a certified service, route the URL in its certificate to this backend.

```sh
JAVA_TOOL_OPTIONS='-Dserver.port=8193 -Dserver.servlet.context-path=/planner' \
  /opt/klab/bin/start-role resolver -port 8193 -contextPath /planner \
  -cert /etc/klab/resolver/service.cert
```

On Windows, the same distribution can be run directly. This example starts a local Resources instance. Supply `-cert C:\...\service.cert` for a certified instance and set the service account's data directory and working directory explicitly in the Windows service wrapper.

```powershell
$build = 'C:\klab\current'
$data = 'D:\klab-data'
java '-Dserver.address=127.0.0.1' -cp "$build\klab.server.resources\*" `
  org.integratedmodelling.resources.server.ResourcesServer -dataDir $data
```

In production, give each process one supervisor. For example, on Linux this unit runs the launcher above as a pre-provisioned `klab-resources` account. Create `/var/lib/klab-resources` owned by that account and install the network-issued certificate at `/etc/klab/resources/service.cert` readable only by the service account and its administrators. Install the unit under the site's systemd unit directory, make the launcher executable, then run `systemctl daemon-reload` and `systemctl enable --now klab-resources`. Use the corresponding role, account, paths and prerequisites for other units. Give shutdown time for active work and storage flushes.

```ini
# klab-resources.service
[Unit]
Description=k.LAB Resources catalog
After=network-online.target
Wants=network-online.target

[Service]
User=klab-resources
Environment=BUILD=/opt/klab/current
Environment=KLAB_DATA=/var/lib/klab-resources
ExecStartPre=/usr/bin/test -r /etc/klab/resources/service.cert
ExecStart=/opt/klab/bin/start-role resources -cert /etc/klab/resources/service.cert
Restart=on-failure
RestartSec=10s
UMask=0077

[Install]
WantedBy=multi-user.target
```

### 4. Install the Runtime's graph

1. Place `klab.support.graphdb` from the same build on the Runtime host. Give the graph account a stable home on persistent storage. The default data, installed plugins and logs are under `<user.home>/.klab/services/graphdb/`. The graph is a separate application with its own configuration. Changing Runtime's `-dataDir` does not relocate it.
2. **Start in the graph product directory.** At startup the graph copies the shipped spatial plugin from `./plugins` into its configured plugin directory. Set this working directory in the supervisor too. This command uses `/var/lib/klab-graph` as the account's persistent home.

   ```sh
   cd "$BUILD/klab.support.graphdb"
   exec java -Duser.home=/var/lib/klab-graph -cp './*' \
     org.integratedmodelling.klab.support.graphdb.KlabNeo4jStarter
   ```

3. From the graph host, check the management responses below. Expect `status` equal to `UP` and the intended `neo4j.boltUrl`, data directory and plugins directory. The default Bolt listener is `127.0.0.1:7687`. The managed graph disables Neo4j's browser HTTP connector. Its own HTTP management listener uses port 8382. The Runtime's Bolt driver uses a trusted connection without database credentials. Keep that listener on loopback for the ordinary installation.

   ```sh
   curl -fsS http://127.0.0.1:8382/health
   curl -fsS http://127.0.0.1:8382/capabilities
   ```

4. In `<data>/services/runtime/runtime.yaml`, set `graphDatabaseUrl` to the reachable Bolt URI, normally `"bolt://127.0.0.1:7687"`. On an existing host preserve the other fields, especially `serviceId`. On a fresh host the first launch generates the configuration and ID. If correcting the generated endpoint, stop the Runtime, edit its file and restart it. Record the ID and check Runtime readiness against the connected graph. Include the local value storage or configured shared revision store in the backup plan. [Graph configuration](../support/klab.support.graphdb/src/main/resources/application.yml) · [Graph startup](../support/klab.support.graphdb/src/main/java/org/integratedmodelling/klab/support/graphdb/neo4j/EmbeddedNeo4jManager.java) · [Runtime storage choices](BIG_DATA_STORAGE.md#stage-2-recoverable-shared-storage)

5. Point Spring's Neo4j health indicator at the **same Bolt URI**. Set `SPRING_NEO4J_URI` in the Runtime supervisor's environment, for example `SPRING_NEO4J_URI=bolt://127.0.0.1:7687`. This matters when using a non-default host or port. In a restart check, setting only `graphDatabaseUrl` left Runtime operational while `/public/health` reported `DOWN`. Setting `spring.neo4j.uri` to the same endpoint brought the aggregate health back to `UP`.

## Commission the deployment you chose

### Resources provider

1. Start Resources with its durable root. A new provider uses embedded Nitrite. To use MongoDB, open **Administration → Database**, test the site's connection and follow the database migration and restart procedure. Keep one Resources process in charge of each catalog and workspace. [Database deployment and migration](RESOURCES_PERSISTENCE.md)
2. Register the institution's projects in a Resources workspace, provision read access to any private Git or adapter sources and set publication rights for the intended users or groups. If the site publishes a worldview, make its defining project and required dependencies available to the participating Reasoner. Record the project revision and worldview ID with the release. [Resources contract](RESOURCES.md) · [Provider credentials](CREDENTIALS.md)
3. Check `/public/status` and `/public/capabilities` at the Resources base. Use an ordinary enrolled reader to list a **known visible project** at `GET /api/v1/list/PROJECT`. A successful empty list on a fresh catalog says little about intended users' access. If the provider offers semantic model search, also check `semanticSearchCapable` after its Reasoner and model index are ready. Basic catalog service can operate independently of that feature.

### Reasoner or Resolver provider

- **Reasoner.** Arrange for the intended Resources service to be reachable and visible to the Reasoner's service identity. It is an essential startup peer and may be remote. Start the Reasoner and allow time for knowledge loading. Check `operational` and the advertised `worldviewId`. Record the Reasoner's accepted `knowledgeRevision` alongside the source project revisions your provider published. A rejected candidate can leave an earlier accepted revision in service. Keep the provider's validation diagnostics so you can explain a revision mismatch. [Worldview validation](STAGED_WORLDVIEW_VALIDATION.md)
- **Resolver.** Start the Resolver with its own data root and certificate. It can start independently. Have the network operator confirm the Resolver's ID, role and HTTPS base appear for an authorized client. Check its status and capabilities through that address. Planning for users depends on the Resources, Reasoner and Runtime available in their scopes. A provider offering only this role needs neither a local graph nor companion service JVMs. [Resolver](RESOLUTION.md) · [Service selection in scopes](SCOPES.md)

### Runtime provider

1. Commission the matching graph, then the Runtime. Give the Runtime sufficient disk space for the retained value files, or configure the shared revision store chosen for that site. Include external storage credentials and reachability in the service account's deployment. A dedicated Runtime can join an existing network with **only the Runtime and its graph running locally**. [Runtime storage](STORAGE.md)
2. Check the Runtime's `serviceId`, `available` and `operational`. Ask the network operator to check that an authorized Engine receives the intended Runtime and peer URLs from the Hub. Test those network routes from the hosts that use them. A local status request alone cannot establish that a remote client's service selection works. [Service advertisement and propagation](SCOPES.md)
3. For a host that promises persistence, keep the ID of an existing, authorized test twin with an explicit retention policy. During a scheduled restart check that it reopens at the same address with its existing IDs, values and read permissions. A twin configured to expire at shutdown is unsuitable for this check. [Twin lifetime policies](DIGITAL_TWIN_DEPLOYMENT.md) · [Graph recovery boundary](KNOWLEDGE_GRAPH.md#backup-and-restore-boundary)

### Runtime hosting private sandboxes

A [hierarchical template](DIGITAL_TWIN_DEPLOYMENT.md#follow-a-live-parent) lets a
team work in private sessions that follow a changing parent. One Runtime hosts the
graph and value store. The Hub and routed services supply identity and project access.
This topology needs no CDS or ZooKeeper.

- Publish only data the full set of child owners may continue to read. A new
  template version changes the parent for future launches. Withdrawing the launch
  link leaves existing children connected to their original parent.
- Configure the usual AMQP transport for live clients. Check connections, consumer
  queues and publish errors on the child exchanges. A small notice per connected
  child signals a committed change. Look for `Unable to notify downstream context`
  or AMQP transport errors if clients lag. Reconnect to restore a fresh view.
- Monitor pending behavior deliveries, oldest unacknowledged event and journal
  retention alongside AMQP. A quiet queue alone cannot establish that handlers
  have checkpointed. See [handler recovery](AGENT_COMMUNICATION.md#subscriptions-delivery-and-restart).
  Include parent update frequency and subscriber counts in capacity tests.
- Back up `twin-deployments/`, Neo4j, the value store and the Resources source archives at
  a consistent recovery point. Keep the parent data directories even if no corresponding
  twin appears on the dashboard. Old generations may still serve kept sandboxes.
- Monitor launch latency, failed jobs, temporary and kept instances, open file counts,
  graph memory and free space. A baseline is shared, but every active instance still
  needs a context, scheduler, private graph state and space for its own results.
- The Runtime admits up to 32 simultaneous template initializations and five pending
  or unexpired temporary instances per owner. Allow for one worker thread per active
  initialization and up to 32 simultaneous revision checks against Resources. These are
  admission limits. Size the host using a representative project and concurrent workload.
- To distribute load, publish the same project on each Runtime and direct **new visits**
  to the corresponding host-specific launch URLs. Keep the selected route for launch
  retries and subsequent access to that twin. Each host stores its own initialized
  generation. A child URL always opens the existing sandbox. Children cannot spawn
  descendants or transfer ownership to another host.

To check one sandbox after a reported delay, use a read-only Neo4j session on the
Runtime store. Bind `$child` to the authorized sandbox ID. This query reads the
parent revision and counts outstanding behavior deliveries for that child.

```cypher
MATCH (c:Context {id:$child})-[:INHERITS]->(p:TemplateBase)
OPTIONAL MATCH ()-[r:PENDING_EVENT]->(e:ContextEvent {ownerContextId:c.id})
RETURN p.id AS parent, coalesce(p.templateLive, false) AS live,
       p.inheritanceRevision AS parentRevision, count(r) AS pending,
       min(e.created) AS oldestPendingEpochMillis
```

A rising revision with a growing backlog points to behavior delivery or
checkpointing. Check for suspended handlers, missing authority and replay gaps
before restarting. Zero pending deliveries is normal when the child has no
matching handler. It says nothing about a particular AMQP client. A legacy fixed
base has `live=false`. Republish the template for future visits if the publisher
agrees to share future updates.

### Full stack or workstation

1. Decide who supervises the processes. A workstation Engine can launch installed local products. For an always-on site, run the selected products under service accounts and have clients use the advertised instances. Avoid running two supervisors for the same address or writable data root.
2. For a self-contained stack, start the graph and Resources. Make the chosen worldview available through Resources, then start Reasoner. Start Resolver and Runtime, with the Runtime pointed at the graph. Confirm each role separately. On a multi-host installation apply the same dependency order across hosts and test the public routes. A site may instead use any combination of remote providers advertised by its Hub.
3. With an enrolled operator identity, run `resources list`, `reasoner list`, `resolver list` and `runtime list` in the k.LAB CLI to see the services available to that user. Match their advertised URLs and status IDs to your inventory. Check the Reasoner's worldview and the Runtime's graph. For a private workstation use loopback addresses and the user's own data root. For a shared stack check the same inventory from a second host under a representative user's permissions. This ordinary deployment can run without CDS or ZooKeeper. [CLI service commands](../klab.cli/src/main/java/org/integratedmodelling/cli/TerminalServiceCommands.java) · [Public service endpoints](SERVICES.md#public-discovery)

### Optional components

| Component | When to install it | Operational check |
| --- | --- | --- |
| CLI, Modeler and language server | Install a client where people connect. The `klab.shell` product is the CLI. The `klab.lsp` product serves authoring tools that need language support. | Authenticate through the client and inspect its service inventory. Check the language server through its editor integration when offered. [Modeler](MODELER.md) |
| AMQP broker | Install or configure a broker when a selected client or service needs messaging. The shipped `klab.amqp.server` is a local Qpid broker. The bundled broker listens on loopback port 20937. Restrict its separate shutdown listener on 20938 to the host. | For the local product, launch the `klab.build.main` in its `product.properties` with the product JARs on the classpath. Verify a client can subscribe and receive a test notification. [Bundled broker](../support/klab.amqp.server/src/main/java/org/integratedmodelling/amqp/AmqpServerApplication.java) |
| Storage and data adapters | Provision external databases, files, object stores or component credentials only for the data and storage profiles you offer. For shared Runtime revisions, set `klab.storage.provider=shared` and `klab.storage.shared.uri` consistently on hosts that must read them. | Test access **as the service account** and record who backs up the underlying data. [Storage profiles](BIG_DATA_STORAGE.md#stage-2-recoverable-shared-storage) · [Component installation](COMPONENTS.md) |

### Federated twins

Twin federation connects records that different Runtimes already host. For example, two agencies can each retain control of its source twin while a third twin presents a combined, read-only view. A connected Engine can refresh a fixed-host composition using the existing authenticated routes. This is a separate choice from spreading the four ordinary services across multiple machines.

A fixed host can combine up to 16 independent source selections. A scientific
host can recalculate a result from aligned measurements. A watched composition
can inform other deployed twins about events such as storms across multiple
source connections. The coordinator may have its own Runtime with no native
inputs. For a storm feed, authorize `EVENTS` on the participating providers
to deliver modeled boundaries to observations in its path while unattended.
With stable authenticated routes, these arrangements can
operate without CDS or ZooKeeper. A federation can join another federation
on a different host with a separate database and a different owner. Agree on
[which results or feeds to share](TWIN_LINK_PERMISSIONS.md) before connecting
organizations. Owners can authorize individual accounts or
[Hub groups](TWIN_LINK_PERMISSIONS.md#manage-access-through-hub-groups).
A publisher can keep its own inputs private. The downstream
host needs authenticated routes to each included provider. Count one selection
per distinct included feed and one for each remote federation, even if its own
publication stream is empty. Each composition has one writer. Coordinated replacement is qualified only
for flat, on-demand read-only compositions.
[Choose a topology and see what crosses each connection](DIGITAL_TWIN_COMMUNICATION.md).

The ordinary server build includes federation support. Add **Hub-issued, revocable delegation** when the composition must continue to follow its sources after the user disconnects. Each source enforces its own export policy. Add the **Coordination and Discovery Service (CDS)** and its **ZooKeeper quorum** when the installation needs dynamic discovery or coordinated transfer of ownership. The qualified replacement-host arrangement uses a shared authoritative Neo4j database and shared revision storage. Size and back up those systems alongside the Runtimes. For installation, certificate and policy setup, quorum maintenance, monitoring, recovery drills and the supported handoff limits, use the [federated twins operations guide](FEDERATED_TWINS_OPERATIONS.md).

## Operate a network Hub

The Hub is the trust authority for a network. It authenticates identities, represents enrollment and group membership, and advertises authorized service routes. Its loss can affect new authentication and credential renewal across many sites. Most providers need only their existing Hub's URL, registration and certificate. Install a Hub when you operate a separate trust domain or are restoring the existing authority. Preserve the canonical issuer identity and URL across a host replacement.

1. **Obtain the Hub distribution or build it separately.** The deployed code line is `klab-hub` on `develop`, with the legacy `0.11.0-SNAPSHOT` parent and API. Its Jenkins build uses a JDK 17 agent. Use that checkout's wrapper, matching dependency repository and Maven settings. The Hub is a separate release from the Java 21 services. [Hub source and Jenkinsfile](https://github.com/integratedmodelling/klab-hub/tree/develop)

   ```sh
   # From the matching klab-hub checkout
   ./mvnw -U clean install -DskipTests
   ```

   Stage the repackaged `target/klab.hub-0.11.0-SNAPSHOT.jar` or the site's qualified CI artifact. The available local legacy API lacked `CustomPropertyRest` and Hub notification routes during qualification. If those symbols are missing, obtain the exact legacy dependencies or known-good artifact from the Hub build operator. Include authenticated integration checks before promotion. [Hub qualification record](FEDERATED_TWINS_OPERATIONS.md#6-enable-delegated-replay-and-scientific-execution)

2. **Provision the authority's state and secrets.** Arrange the network-issued `hub.cert`, license/signing material and keyrings, a persistent MongoDB `hub` database, and the production directory and identity integrations. For browser sign-in configure the Keycloak realm and client. Set the site's HTTPS URLs, allowed origins and mail delivery for the account workflows the site offers. Coordinate signing material and membership data with the authority operator. Escrow secrets separately from database backups.
3. **Configure this Hub revision.** Start from `src/main/resources/application.yml.example` in the Hub checkout. Supply actual values in a protected external `application.yml`. Review the `mongo`, `ldap`, `keycloak`, `license`, `site` and `email` sections. Select the `production` Spring profile. Its `MongoConfig` builds the connection from `mongo.hostname` and `mongo.port` and selects database `hub`. It does not consume a general credential-bearing Spring Mongo URI. Have the database administrator qualify the site's protected connection mechanism against that code before rollout. Keep example identities, keys and endpoints out of production. [Hub configuration example](https://github.com/integratedmodelling/klab-hub/blob/develop/src/main/resources/application.yml.example) · [Production Mongo client](https://github.com/integratedmodelling/klab-hub/blob/develop/src/main/java/org/integratedmodelling/klab/hub/config/MongoConfig.java)
4. **Start and publish the authority.** Use a dedicated account with stable writable state and an HTTPS proxy or the site's TLS configuration. The following example uses filesystem configuration, the standard `/hub` context, and a proxy on the same host. Make file-backed keyrings and configured paths readable by that account. Run under the site's supervisor.

   ```sh
   java -Dserver.address=127.0.0.1 -Dspring.profiles.active=production \
     -Dspring.config.additional-location=file:/etc/klab-hub/ \
     -jar /opt/klab-hub/klab.hub-0.11.0-SNAPSHOT.jar \
     -cert /etc/klab-hub/hub.cert -port 8284
   ```

5. **Accept the Hub at its canonical HTTPS URL.** `GET <hub-base>/ping` should return its version and request timestamp. Authenticate a designated Engine user and a certified service, then check the service IDs and URLs advertised for that user. Where the dashboard uses Keycloak, check `GET <hub-base>/api/v2/users/me?remote=true` using an enrolled test account's access token. Expect HTTP 202 and its Hub profile. HTTP 204 means the identity lacks a Hub profile. Keep the response and tokens out of monitoring logs. A new private Hub needs its own enrollment, provider registrations and trust configuration. [Dashboard authentication contract](HUB_IMPROVEMENT.md#current-bridge)
6. **Rehearse recovery as an authority.** Back up MongoDB, the signing keys/keyrings and certificate, configuration, and the external directory/realm with their respective owners. Restore into an isolated network before pointing any live clients at it. Verify the issuer, memberships, denied or revoked access, advertised routes and normal renewal. Coordinate cutover so only the intended authority issues credentials. If serving detached federations, verify grant issuance, revocation and persistence as well. [Delegation operations](FEDERATED_TWINS_OPERATIONS.md#6-enable-delegated-replay-and-scientific-execution)

## Monitor the installation

On each **1.0 service**, start with these three requests. Set `BASE` to the actual service URL including its context. Use the same requests through the published URL from a client network. Inspect the JSON body as well as the HTTP result.

```sh
BASE=http://127.0.0.1:8092/resources
curl -fsS --max-time 10 "$BASE/public/health"
curl -fsS --max-time 10 "$BASE/public/status"
curl -fsS --max-time 10 "$BASE/public/capabilities"
```

| Signal | What to check | Where to investigate first |
| --- | --- | --- |
| Process and HTTP | Supervisor running, no repeated exits, `status` equals `UP` in the health response. Compare local and published URLs. | Startup log, bind address, DNS/TLS, reverse proxy, context path. A startup error naming `static/index.html` calls for the dashboard-enabled build. |
| Service readiness and identity | In the **status** response check `serviceType`, `serviceId`, `available` and `operational`. A Reasoner can report health `UP` while it waits for Resources and its worldview. Record normal restarts and treat an unexpected ID change as a deployment incident. | Role data root, role YAML, service account, certificate and essential dependencies. `busy` may reflect useful work. |
| Provider-specific capability | Resources offers the intended catalog and, where required, `semanticSearchCapable`. Reasoner advertises the expected worldview and accepted revision. Resolver and Runtime appear at the advertised routes for the intended identities. | Catalog rights, knowledge loading and indexing, Hub advertisements, reachability from the caller and service hosts. |
| Twin persistence | Graph `/health` and `/capabilities` answer privately, Runtime is operational, a retained test twin's existing state and values are readable. | Check both Bolt settings, loaded plugins, graph and value-store space/permissions, configured retention and any shared-storage credentials. [Runtime graph setup](#4-install-the-runtimes-graph) |
| Identity and federation | Hub ping, sign-in or renewal and returned service inventory. If enabled, check CDS quorum/leases, source replay progress and storage access. | Hub database, issuer and directory. Use the dedicated [federation monitoring procedures](FEDERATED_TWINS_OPERATIONS.md#7-monitor-the-running-system) for coordinated deployments. |

Monitor free space on the actual data, log and backup volumes, JVM/process memory, restart rate, request failure rate and latency from the client network. Set thresholds from the site's service objectives and normal workload. Collect backup age, last successful restore drill and certificate expiry. Use read-only probes and a least-privileged test identity for protected reads. Keep bearer tokens, local keys, database connection secrets and Hub profile bodies out of telemetry.

The four service logs normally roll under `<data>/services/<role>/logs/<role>.log`. The graph has its own log under its configured home. Use supervisor or container output for failures before HTTP starts. For the sample Linux unit, run `systemctl status klab-resources` and `journalctl -u klab-resources --since today`. Authorized administrators also have bounded, redacted log queries through the service. [Service status and capabilities](SERVICES.md#public-discovery) · [Administrative logs](ADMIN_LOGS.md)

## Maintain, upgrade and recover

| Owner | Back up together | Evidence to collect after an isolated restore |
| --- | --- | --- |
| Resources | Configure `KLAB_RESOURCES_BACKUP_KEY` with a Base64-encoded random 32-byte key. Escrow it independently. In **Administration → Database** choose a backup directory, schedule and retention, create an encrypted archive, and keep an off-host copy. Back up external checkouts, adapter-owned data and external secrets separately. | Select the recovery archive and restart into the restored generation as documented. Verify a known project revision, file and permissions as an intended reader. Preserve registered absolute paths or update the restored configuration. [Resources recovery](RESOURCES_PERSISTENCE.md#back-up-and-restore) |
| Reasoner and Resolver | Retain each service's configuration, ID, installed components and credentials. Retain the authoritative worldview projects, dependencies and authority dataset revisions at their providers. | Verify the same service IDs and the expected Reasoner worldview after reload. Allow for index and cache rebuild time before returning traffic. |
| Runtime and graph | Quiesce writes and take a consistent copy of the authoritative Neo4j data **and** the value files, dictionaries or immutable objects referenced by that copy. Preserve Runtime state/configuration, project archives, component versions and external mounts. | Restore with compatible Runtime, Neo4j and spatial plugin versions. Reopen an existing persistent twin and compare IDs, values, permissions and provenance. Isolate restored timers, notifications and outbound connections during the rehearsal. [Graph backup boundary](KNOWLEDGE_GRAPH.md#backup-and-restore-boundary) |
| Hub and optional coordination | Preserve authority data and key material as described above. A coordinated federation also needs the CDS configuration, quorum state and the recovery material for its host and source journals. | Check issuer continuity, enrollment, denial and renewal. For CDS follow the documented quorum and fencing recovery sequence. [Federation recovery](FEDERATED_TWINS_OPERATIONS.md#9-maintain-recover-and-retire-the-installation) |

Use the following sequence for a planned upgrade or host replacement.

1. Inventory the deployed build, stable service IDs, URLs, actual data roots, storage versions, active integrations and backup locations. Record healthy status and the role-specific values in the monitoring table. Stage the new binaries alongside the old release.
2. Test the candidate against an isolated restored copy and the intended peer versions. Arrange a maintenance window, stop admitting new work to the affected provider and allow outstanding writes and background jobs to finish. For a Runtime/graph pair, stop the Runtime before stopping the graph. Take the recoverable backup point described above.
3. Switch the supervisor to the new release, retain the intended data mounts and identities, then restart in dependency order. For an ordinary replacement, keep the old writer stopped while the replacement owns the state. For a coordinated federated host transfer, use the CDS transfer procedure. Check the service IDs, advertised routes, storage reads and backup job before restoring traffic.
4. If acceptance fails, withdraw traffic and retain the logs. Roll the binaries back when the on-disk state is compatible. If the release migrated state, recover the matching backup and binaries together and account for writes since that backup before reopening. Record the recovery time and last recoverable data point so the next maintainer knows what the site can promise.
