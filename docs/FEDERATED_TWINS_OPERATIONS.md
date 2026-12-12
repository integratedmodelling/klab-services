# Deploying and operating federated twins

**Start with two Runtimes and the managed graph service.** A user can connect two source
twins, browse their observations through a third twin, and recover that twin after restart
without installing ZooKeeper or the Coordination and Discovery Service (CDS). Add CDS when
services must discover one another dynamically or when operators need to transfer ownership
of a composition to a replacement Runtime.

Throughout this guide **A** and **B** are source twins. **C** is the composition, initially
hosted by A's Runtime. The examples call the Runtime service IDs `rt-a`, `rt-b` and
`rt-next`. Substitute the IDs your services actually advertise. Each twin also has a
context ID. C's creation request, a source generation and a host transfer each have their
own UUID. Keep those identifiers separately in the operating record.

| What the installation must do | What to deploy | Acceptance check |
| --- | --- | --- |
| Browse and refresh C while the user is connected | Existing authenticated k.LAB stack, two reachable source Runtimes, managed Neo4j on the sources and durable storage for C's graph | Complete steps 1–3. Retry one creation request and recover the same C. |
| Follow source changes after the Engine disconnects | Add the delegation-enabled Hub, its Mongo database, service certificates and consent from both owners. Fixed HTTPS source routes suffice. | Complete step 6. Edit B while the Engine is offline and observe C's source cut advance. |
| Compute and retain a cross-source result | Add immutable revision storage, named model and authority revisions, provider consent and the approved Reasoner for unattended work | Complete step 6 and the two-cell calculation. Reopen its values and provenance after restart. |
| Discover late-arriving services | Add a ZooKeeper voting ensemble and CDS front ends. Clients can use a configured CDS URL or obtain it from the Hub. | Complete steps 4–5. See a new lease appear through a second front end. |
| Move C to another host | Add a certified replacement Runtime, quorum placement, one authoritative Neo4j database and shared revision storage accessible to both hosts | Complete step 8 on a flat, on-demand read-only C. Verify the successor epoch and observation IDs. |

CDS stores routes, leases and ownership epochs. Source Runtimes serve observations and
enforce access. The Hub issues delegated authority. C checkpoints imports in Neo4j and
reads data revisions from the authorized storage providers. Federation replay polls the
source journals. It needs no additional message broker.

### Choose the scale and failure boundary

| Workload | Layout and limit | Where to add capacity | Coordination |
| --- | --- | --- | --- |
| Many private analyses of one data set | One live parent and its one-level sandboxes on a Runtime | Split independent user groups over template deployments. Each active child executes its own private calculations. | No CDS or source lease for the local parent link |
| One joint analysis | One fixed C with up to 16 streams after expanding whole inputs. Up to 64 retained outputs per C, 32 named ports per output and 8,192 aligned cells per retained partition | Give C sufficient local CPU and access to storage. Separate independent compositions across several fixed hosts. | Known authenticated routes suffice, including for automatic replay |
| Several interested consumers of a weather feed | Prefer one watched composition per authorized account and host with local recipients. Allow up to 32 local ancestor checks and 16 distinct streams after expansion. | Account for **each** independently enrolled leaf lease. A local watch adds none. Each source allows 16 live leases. | No CDS for watches or known routes. Use CDS if source hosts must be discovered dynamically. |
| Two regional federations and a joint view | Use separate fixed hosts and databases for each. The joint host must reach both publishers and every included original provider. | Budget a stream for each remote federation, even if it has no results yet. Bind separate grants for each unattended view. | Stable authenticated routes suffice. CDS can supply routes. |
| Coordinated replacement | One flat, on-demand read-only C on shared Neo4j and shared revision storage | Prepare a second eligible Runtime and rehearse a fenced transfer | Quorum-backed CDS required. Delegated, scientific and nested hosts are outside this transfer procedure. |

A nested view opens its own leases directly on original providers and independent
publishers. An intermediate view can publish its own results. Each provider
remains responsible for its own data and access grants. Deduplication
within a view saves a lease for an identical selection reached twice. Different
views still cost separate leases. For example, twelve independent compositions
following one source consume twelve of its sixteen slots, leaving four for all
other readers and recovery work. Inspect actual lease use before rollout.
Adding CDS changes route discovery and writer fencing. It leaves these data
limits and the cost of each advancing source journal in place.

For a new directory, size the **serialized domain** as well as the process.
With 50 UUID-named services and 128 history entries, a local sizing sample used
about 94 kB before placements. A native placement added about 282 bytes, a
managed projection about 735 bytes, or about 1,659 bytes after a transfer.
At the 768 KiB domain limit this example fits roughly 530 disjoint managed
pairs with their two native placements, or 310 after transfer, before safety
margin. This is a storage estimate. It says nothing about supported request
rates. Repeat with your own identifier lengths, service roster and churn,
and leave room for transfers. Monitor the domain limit separately from lag.

For multi-hop events upgrade receiving Runtimes before publishing the new
`individualEvent` field. Upgrade the source Runtime and its matching managed
graph plugin together. An old consumer can reject an unknown header field.
Older sources cannot certify individual occurrences or committed boundaries.
For unattended spatial feeds upgrade the Hub issuer to accept `EVENTS`, then
include it alongside `HEADERS` in the Hub and owner selections for each event
provider. The permission discloses a footprint and phase times to the coordinator.
Protect its graph, pending journals and backups accordingly. Granting `VALUES`
alone does not enable this. The directory continues to advertise the base
protocol. New leases negotiate `observation-events-v1` directly with the source.
Existing header leases remain limited. Use a fresh view or re-enroll under a
new grant, allowing for a quiet baseline. Reconcile any events during cutover.
Confirm with one new
storm in a staging environment using the [watch procedure](FEDERATED_TWINS.md#notify-a-deployed-twin).
Source replay itself needs no extra broker. For interactive change hints
and behavior wakeups keep the existing Runtime messaging setup.

For directory operators, go to [ZooKeeper installation](#4-install-zookeeper-for-coordinated-deployments),
[CDS installation](#5-install-cds-and-register-services), [monitoring](#7-monitor-the-running-system)
or [maintenance and recovery](#9-maintain-recover-and-retire-the-installation).

## 1. Build and stage the release

1. Use a clean build checkout of one revision of `klab-services`, JDK 21, the repository
   Maven wrapper and the Maven settings that resolve the installation's k.LAB snapshot
   dependencies. Keep release output separate from an IDE's incremental compilation. Record
   the Git revision, distribution build ID and artifact checksums for rollback. On Windows,
   substitute `.\mvnw.cmd` for `./mvnw`.

   Maven defines `project.build.directory` in its project model. The repository parent
   gives every module explicit `target/classes` and `target/test-classes` paths. If an
   existing IntelliJ project writes resources under a directory literally named
   `${project.build.directory}`, select **Sync Project** on the root Maven project.
   Verify the module output paths after the sync. To use the same Java/Groovy compiler
   as the release build, select **Delegate IDE build/run actions to Maven** under
   **Settings → Build Tools → Maven → Runner**. Let one builder finish before packaging
   from that checkout. [Maven build defaults](https://maven.apache.org/ref/3.9.5/maven-model-builder/super-pom.html) ·
   [IntelliJ Maven sync and delegation](https://www.jetbrains.com/help/idea/delegate-build-and-run-actions-to-maven.html)
2. From the repository root, build the ordinary services distribution with its required
   dashboard assets. The default reactor includes federation. Runtime settings select
   the operating profile. [Service packaging and installation](DEPLOYMENT.md#install-the-services)

   ```sh
   ./mvnw -Pwebui -DskipTests clean install
   ```

   The `install` phase assembles the distribution. Its service directories are under
   `klab.distribution/target/distribution/klab/<version>/<release>/<build>/`. Deploy the
   matching Engine/client libraries, Runtime servers and `klab.support.graphdb`. The
   Hub-advertised Resources, Resolver and Reasoner in a user's scope can be remote. Preserve each
   service's configuration and data directories across binary updates.
3. If installing CDS, assemble its **standalone** application and runtime libraries. The
   ordinary distribution does not install a CDS daemon or provision voters. From the same
   checkout run the following command.

   ```sh
   ./mvnw -pl support/klab.support.cds -am package dependency:copy-dependencies -DskipTests -DincludeScope=runtime
   ```

   From `support/klab.support.cds/target/`, copy the application JAR
   `klab.support.cds-<version>.jar` and the complete `dependency/` directory, preserving
   that layout. For example, on a fresh Linux staging host with the build artifacts
   available at that path, run the following as the deployment account with install
   permissions. Use a new release directory on each upgrade. The service unit in step 5
   uses the `current` link. The `klab.tests.federation` module supplies tests to Maven
   using POM packaging.

   ```sh
   CDS_BUILD=support/klab.support.cds/target
   CDS_RELEASE=/opt/klab/cds/releases/$(git rev-parse --short HEAD)
   install -d "$CDS_RELEASE/dependency"
   install -m 0644 "$CDS_BUILD"/klab.support.cds-*.jar "$CDS_RELEASE/"
   install -m 0644 "$CDS_BUILD"/dependency/*.jar "$CDS_RELEASE/dependency/"
   ln -s "$CDS_RELEASE" /opt/klab/cds/current
   ```
4. Run the acceptance tests **with tests enabled** on the release revision. The first
   command exercises authorized export, interrupted two-source import and the client. The
   second starts three local voters and exercises the directory and fenced Neo4j handoff.
   Expect a Surefire report for each named class, zero failures and zero skipped tests in
   those reports. The fixtures use temporary stores and ports.

   ```sh
   ./mvnw -pl klab.services.runtime.server -am test -Dtest=SourceExportRecoveryTest,AuthorizedSourceExportTest,FixedHostCompositionRecoveryTest,ClientTwinCompositionTest,RuntimeTwinCompositionControllerTest -Dsurefire.failIfNoSpecifiedTests=false
   ./mvnw -pl support/klab.tests.federation -am test -Dtest=CoordinationDirectoryTest -Dsurefire.failIfNoSpecifiedTests=false
   ```

   If the two-cell test reports `The selected actuator requires the closed numeric expression
   profile` on this fixture, set `CORE_JAR` to the **packaged** `klab.core.services-<version>.jar`
   from the failing build. One local build omitted the Groovy closure generated for
   `ExpressionBase.class`. A clean checkout built both classes and passed the same
   calculation. The shell quotes below preserve the dollar sign.

   ```sh
   jar tf "$CORE_JAR" | grep -Fx 'org/integratedmodelling/klab/runtime/computation/ExpressionBase$_getReasoner_closure1.class'
   ```

   If this entry is absent, repeat the clean build and tests before promoting that artifact.

## 2. Bring up the native sources and their coordinator

1. Give each source Runtime its own durable service configuration and native graph. For
   the initial fixed-host deployment, A's graph also holds C's import, ID mappings and
   source cursors. Keep each Runtime's existing `serviceId` in
   `<k.LAB-data-directory>/services/runtime/runtime.yaml`. A fresh
   configuration generates a new identity. Copying A's service identity to B or to a
   prospective replacement causes registration conflicts.
2. Start the matching graph service on each native host. For a distribution unpacked under
   `$BUILD`, this is the foreground Java entry point. Use a service account with durable
   data, plugin and log directories. Set the working directory to the graph product so
   it can copy its bundled spatial plugin. The local defaults bind the graph service to loopback.

   ```sh
   cd "$BUILD/klab.support.graphdb"
   java -cp './*' org.integratedmodelling.klab.support.graphdb.KlabNeo4jStarter
   ```

   From the **same host**, run the following checks. Expect `status: UP` and a
   `neo4j.boltUrl` respectively. Set `graphDatabaseUrl` in that Runtime's `runtime.yaml`
   to the reachable Bolt URI, for example `bolt://127.0.0.1:7687`. The shipped graph
   service and Runtime Bolt client use a trusted connection without database credentials.
   Keep it local, or use a deployment-managed private authenticated transport for the
   shared-graph profile. Expose the authenticated Runtime API to federation peers.

   ```sh
   curl -fsS http://127.0.0.1:8382/health
   curl -fsS http://127.0.0.1:8382/capabilities
   ```

3. Start the regular authenticated services using the distribution's existing launcher.
   Start the graph before the Runtime. Runtime must be able to open Bolt. A's authenticated
   caller must have a default session on A and access to both source selections. On fixed
   routes the online Engine advertises B to A. The per-source URL overrides in step 6
   serve the **delegated** client. Record each service ID from its actual status response.

   For a supervisor launching the Runtime directly, the following is the foreground
   entry point. Set the data path and existing Hub service login certificate to the
   values for that host. Supply TLS and the JVM properties for the chosen profile in
   a protected argument file. Keep the installation's usual endpoint and port options.

   ```sh
   java @/etc/klab-runtime/java.args -cp "$BUILD/klab.server.runtime/*" \
     org.integratedmodelling.klab.services.runtime.server.RuntimeServer \
     -dataDir /var/lib/klab -cert /etc/klab-runtime/service.cert
   ```
4. Check `GET <runtime-base>/public/health` and `GET <runtime-base>/public/status` on
   both hosts. Check `available`, `operational` and `serviceId`. In the examples
   `A_URL=https://a.example.org/runtime`. Include the deployment's real context path in
   every service base URL. Set `OWNER_CURL` to a protected curl configuration that
   reproduces the creator's authenticated **user-scope** request. The source and request
   management endpoints require that scope. An Engine or SDK session can perform the
   same calls.
5. Test the journal as an authorized source reader. Repeat on B with its own context ID.
   Expect HTTP 200 and `profile.name` equal to `observation-headers-v1`. The managed
   graph build registers the Neo4j procedures, transaction listener, indexes and expired
   lease sweeper. HTTP 501 on the profile check is a reason to check that graph build.

   ```sh
   curl -fsS --config "$OWNER_CURL" "$A_URL/api/v1/twin-compositions/sources/$A_CONTEXT?exportVersion=1"
   ```

## 3. Prove fixed-host federation first

1. Create a small observation on each disposable test twin. Save a new request UUID before
   connecting them. With both sources attached to the authenticated Engine, issue
   `ContextScope c = a.connectReadOnly(b, requestId);`. For an HTTP acceptance test,
   the equivalent request for **two whole twins** is below. Set `A_ID` and `B_ID` from
   the status checks, `A_CONTEXT` and `B_CONTEXT` from the attached twins, and
   `REQUEST` to the saved UUID. Use the same user scope and its advertised routes.

   ```sh
   jq -n --arg request "$REQUEST" --arg a "$A_ID" --arg ac "$A_CONTEXT" \
     --arg b "$B_ID" --arg bc "$B_CONTEXT" \
     '{version:2,requestId:$request,left:{runtimeId:$a,contextId:$ac,focusPath:[],observerId:null},
       right:{runtimeId:$b,contextId:$bc,focusPath:[],observerId:null}}' > create.json
   curl -fsS --config "$OWNER_CURL" -H 'Content-Type: application/json' \
     --data-binary @create.json "$A_URL/api/v1/twin-compositions"
   ```

   To use a dedicated host H instead, set `coordinatorId` to H's advertised
   Runtime ID in the JSON body and send it to H. In Java call
   `a.connectReadOnlyOn(host, b, requestId)`. H needs authenticated routes
   to A and B, durable storage for C and a session for the caller. Use H for
   C's endpoints throughout the procedure. Keep A and B for provider operations.
   An explicit coordinator changes where C is created. Moving an existing C
   requires the [managed placement procedure](#8-transfer-an-enrolled-read-only-c-to-a-replacement-host).

   Save C's context ID and one C-local observation ID from each branch. The creator can
   inspect the committed cut and use a revision-pinned observation query to check the IDs.
   [Provider query example](FEDERATED_TWINS.md#connect-and-browse)

   ```sh
   curl -fsS --config "$OWNER_CURL" "$A_URL/api/v1/twin-compositions/requests/$REQUEST"
   ```

2. Expect `state=ACTIVE`, `followStatus=ON_DEMAND`, a positive `projectionRevision` and
   ordered source cuts containing `twin`, `generation` and `sequence`. A bounded import
   can return 503 with `Retry-After`. Retry the original creation with the same UUID and
   selections. A new UUID creates another C.
3. Edit one native observation on B. As the creator, send
   `POST <A-base>/api/v1/twin-compositions/requests/{requestId}/refresh`. Verify that
   B's cut advances and its edited observation keeps its C-local ID. Reopen C after a
   staging Runtime restart and repeat the lookup. If the requirement is connected browsing
   and on-demand refresh, the deployment can go directly to monitoring in step 7.

## 4. Install ZooKeeper for coordinated deployments

An existing operator-managed ZooKeeper ensemble is suitable if the team can supply **three
distinct voting endpoints**, secure client ports, a private CDS identity, capacity and a
tested backup. Use a unique CDS domain per installation. The following example provisions a
new three-voter cluster on Linux. Two voters form a majority, so the cluster can tolerate one
voter outage. Place the voters on separate failure domains. CDS front ends can run on separate
hosts and do not vote.

1. Install the Apache **binary** distribution or the site's supported package on each voter.
   Verify the downloaded archive against the published signature and digest. The CDS module
   pins its ZooKeeper **client** to 3.9.3. That version was used in the repository's quorum
   checks. Select a maintained server patch under your site's support policy and qualify it
   with the packaged CDS before rollout. Record the server and client versions independently.
   [Apache releases](https://zookeeper.apache.org/releases/) · [Artifact verification](https://www.apache.org/info/verification.html)
2. Reserve DNS names `zk1.example.org`, `zk2.example.org` and `zk3.example.org`. In
   this example CDS reaches their secure client port **2281**. Only voters need reach one
   another on **2888** (replication) and **3888** (election). Clients reach **8096** on
   the CDS HTTPS endpoint. These are example deployment ports. Synchronize clocks on the
   voters, front ends and services because CDS leases and Hub grants have absolute expiries.
3. Provision a dedicated OS account on each voter, local persistent directories
   `/var/lib/zookeeper/data` and `/var/lib/zookeeper/txn`, and sufficient disk space for
   snapshots and transaction logs. For a **new** ensemble, write a single line to
   `/var/lib/zookeeper/data/myid` containing `1` on zk1, `2` on zk2 or `3` on zk3.
   Preserve this file and both directories across upgrades. If using the binary archive,
   unpack the verified binary tree at `/opt/zookeeper` and make JDK 21 available to
   the service account. Use the same binary version on all voters.
4. Have the deployment CA issue a distinct keypair and certificate for each voter, with
   its advertised DNS name in its SAN and client/server usages for peer TLS. Issue a CDS
   **ZooKeeper client** certificate for the domain. ZooKeeper creates the domain znode with
   a creator-only ACL. Each CDS replica must authenticate as a principal authorized by that
   ACL. With the standard X.509 provider, provision replica certificates for the same
   authorized subject DN. Keep the CDS HTTPS identity and service-client roster from step 5
   separate from this backend identity.
5. Install the voter key and CA trust in PKCS12 stores readable by the service account.
   The example uses the same voter key for its secure listener and peer connections.
   Put the corresponding store passwords in protected files. If the CA delivers PEM
   files, the following commands prepare one voter's stores. Run in its protected TLS
   directory with its own leaf, private key, issuer chain, trusted root and password
   files. Confirm the trusted root's fingerprint through the site's PKI before accepting
   the `keytool` prompt. Use the same procedure with the appropriate identity and trust
   anchors for each CDS store in step 5. [OpenSSL PKCS12 export](https://docs.openssl.org/3.5/man1/openssl-pkcs12/) ·
   [JDK 21 keytool](https://docs.oracle.com/en/java/javase/21/docs/specs/man/keytool.html)

   ```sh
   umask 077
   openssl pkcs12 -export -name voter -in voter.pem -inkey voter.key \
     -certfile issuer-chain.pem -out voter.p12 -passout file:key.pass
   keytool -importcert -alias deployment-root -file deployment-root.pem \
     -keystore ca.p12 -storetype PKCS12 -storepass:file trust.pass
   ```

   Set the following in
   `/etc/zookeeper/zoo.cfg` on all three voters. The store paths refer to **that voter's**
   own files. The purge settings are an example local retention policy. Backups have their
   own retention. [ZooKeeper administration and quorum TLS](https://zookeeper.apache.org/doc/r3.9.3/zookeeperAdmin.html)

   ```properties
   tickTime=2000
   initLimit=10
   syncLimit=5
   dataDir=/var/lib/zookeeper/data
   dataLogDir=/var/lib/zookeeper/txn
   server.1=zk1.example.org:2888:3888
   server.2=zk2.example.org:2888:3888
   server.3=zk3.example.org:2888:3888
   serverCnxnFactory=org.apache.zookeeper.server.NettyServerCnxnFactory
   secureClientPort=2281
   ssl.clientAuth=need
   ssl.hostnameVerification=true
   ssl.keyStore.location=/etc/zookeeper/tls/voter.p12
   ssl.keyStore.passwordPath=/etc/zookeeper/tls/key.pass
   ssl.trustStore.location=/etc/zookeeper/tls/ca.p12
   ssl.trustStore.passwordPath=/etc/zookeeper/tls/trust.pass
   sslQuorum=true
   ssl.quorum.clientAuth=need
   ssl.quorum.hostnameVerification=true
   ssl.quorum.keyStore.location=/etc/zookeeper/tls/voter.p12
   ssl.quorum.keyStore.passwordPath=/etc/zookeeper/tls/key.pass
   ssl.quorum.trustStore.location=/etc/zookeeper/tls/ca.p12
   ssl.quorum.trustStore.passwordPath=/etc/zookeeper/tls/trust.pass
   admin.enableServer=false
   autopurge.snapRetainCount=5
   autopurge.purgeInterval=24
   ```

6. If the OS package supplied a service unit, point it at that configuration. For the
   Apache archive on a systemd host, install the following as
   `/etc/systemd/system/klab-zookeeper.service`. Create the log directory writable by
   `zookeeper`, and set `JAVA_HOME` in the unit if Java is outside the service's PATH.
   [Apache startup script](https://github.com/apache/zookeeper/blob/release-3.9.3/bin/zkServer.sh)

   ```ini
   [Unit]
   Description=ZooKeeper voter for k.LAB CDS
   Wants=network-online.target
   After=network-online.target

   [Service]
   User=zookeeper
   Group=zookeeper
   Environment=ZOO_LOG_DIR=/var/log/zookeeper
   ExecStart=/opt/zookeeper/bin/zkServer.sh --config /etc/zookeeper start-foreground
   Restart=on-failure
   RestartSec=5

   [Install]
   WantedBy=multi-user.target
   ```

7. On **each** voter, run `systemctl daemon-reload` and
   `systemctl enable --now klab-zookeeper` (use the package's unit name if applicable).
   Inspect `journalctl -u klab-zookeeper` and the voter logs or management telemetry
   for one leader and two synchronized followers. Confirm the data paths and IDs
   match the inventory. Then bring up CDS.

## 5. Install CDS and register services

### Prepare the identity roster

1. Assign a logical HTTPS address such as `https://cds.example.org:8096`. For two front
   ends, use a TCP/TLS pass-through load balancer and certificates valid for this address.
   The front end reads the verified TLS peer's leaf certificate. Preserve that handshake
   all the way to CDS. Each replica reads its settings once at process start.
2. Obtain the public **leaf** certificate each Runtime or provider will actually present
   as an outbound client. Also issue a dedicated monitor client certificate. Compute
   each SHA-256 fingerprint over DER and record its lowercase hex value. Use the TLS
   client certificate for this binding. The ordinary k.LAB service login certificate
   supplies the service's Hub identity.

   ```sh
   openssl x509 -in rt-a-client.pem -outform DER | openssl dgst -sha256 -r | awk '{print $1}'
   ```

3. Install `/etc/klab-cds/cds-settings.json` on each replica. Below, repeated letters
   stand for **different** 64-hex fingerprints. Replace every key. `endpoint` includes the
   real service context path. `readableServices` lists the other IDs a caller can see.
   A peer with null `endpoint` and `type` can read its authorized view. `mayReplace` on
   the **destination** lists the hosts whose enrolled twins it may take over. Omit the
   standby entry or use an empty list in a discovery-only deployment. Bind the front end
   to an interface reachable on the intended service network.

   ```json
   {
     "domain": "hydrology",
     "ensemble": "zk1.example.org:2281,zk2.example.org:2281,zk3.example.org:2281",
     "bind": "0.0.0.0",
     "port": 8096,
     "history": 128,
     "certificates": {
       "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa": {
         "id": "rt-a", "endpoint": "https://a.example.org/runtime", "type": "RUNTIME",
         "readableServices": ["rt-b"], "mayReplace": []
       },
       "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb": {
         "id": "rt-b", "endpoint": "https://b.example.org/runtime", "type": "RUNTIME",
         "readableServices": [], "mayReplace": []
       },
       "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc": {
         "id": "rt-next", "endpoint": "https://next.example.org/runtime", "type": "RUNTIME",
         "readableServices": ["rt-a", "rt-b"], "mayReplace": ["rt-a"]
       },
       "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd": {
         "id": "ops-read", "endpoint": null, "type": null,
         "readableServices": ["rt-a", "rt-b", "rt-next"], "mayReplace": []
       }
     }
   }
   ```

   For scientific discovery add the actual provider certificates with types `RESOURCES`
   and `REASONER`, their HTTPS endpoints, and their IDs in the coordinator's
   `readableServices`. A participating Resolver uses `RESOLVER`. Include the provider IDs
   in the monitor's view if its operators should see them. Keep the roster identical
   across replicas. The ID in each publisher entry must equal its stable k.LAB service ID.
   Use 1–128 letters, digits, periods, underscores or hyphens. `domain` accepts 1–80
   letters, digits, underscores or hyphens.
   `history` holds 1–256 **service transitions**. Lease renewals consume this history.

### Install the process and check it before routing traffic

1. Use a dedicated CDS service account with read access to the application, roster,
   keystores and secret files. Create a protected Java argument file
   `/etc/klab-cds/java.args`. Render the two JSSE password placeholders from the site's
   secret manager. ZooKeeper accepts separate password files for its client connection.
   Limit the argument file, keystores and password files to their service account, for
   example root ownership with the service's group and mode `0640` on Linux.
   The first six settings configure the CDS HTTPS listener. The remaining settings
   configure its connection to the voters.

   ```text
   -Djavax.net.ssl.keyStore=/etc/klab-cds/tls/https.p12
   -Djavax.net.ssl.keyStoreType=PKCS12
   -Djavax.net.ssl.keyStorePassword=RENDER_HTTPS_KEYSTORE_PASSWORD
   -Djavax.net.ssl.trustStore=/etc/klab-cds/tls/service-ca.p12
   -Djavax.net.ssl.trustStoreType=PKCS12
   -Djavax.net.ssl.trustStorePassword=RENDER_HTTPS_TRUSTSTORE_PASSWORD
   -Dzookeeper.ssl.keyStore.location=/etc/klab-cds/tls/zk-client.p12
   -Dzookeeper.ssl.keyStore.type=PKCS12
   -Dzookeeper.ssl.keyStore.passwordPath=/etc/klab-cds/tls/zk-key.pass
   -Dzookeeper.ssl.trustStore.location=/etc/klab-cds/tls/zk-ca.p12
   -Dzookeeper.ssl.trustStore.type=PKCS12
   -Dzookeeper.ssl.trustStore.passwordPath=/etc/klab-cds/tls/zk-trust.pass
   ```

2. Run the application under a supervisor. This example unit is
   `/etc/systemd/system/klab-cds.service`. Set the Java path to JDK 21. On Windows run
   the same main class under the service supervisor and use `;` between classpath entries.

   ```ini
   [Unit]
   Description=k.LAB Coordination and Discovery Service
   Wants=network-online.target
   After=network-online.target

   [Service]
   User=klab-cds
   Group=klab-cds
   ExecStart=/usr/bin/java @/etc/klab-cds/java.args -cp /opt/klab/cds/current/*:/opt/klab/cds/current/dependency/* org.integratedmodelling.klab.cds.CdsServer /etc/klab-cds/cds-settings.json
   Restart=on-failure
   RestartSec=5
   NoNewPrivileges=true

   [Install]
   WantedBy=multi-user.target
   ```

   Start one front end, verify it, then repeat on the second. First startup creates
   `/klab-cds-hydrology` on the ensemble. Subsequent processes open that same persistent
   znode. The application allows 15 seconds for its initial quorum connection.

   ```sh
   systemctl daemon-reload
   systemctl enable --now klab-cds
   journalctl -u klab-cds -n 50
   ```

3. On the monitoring host, define the following probe once. Use a service-CA bundle that
   verifies the CDS server and a rostered monitor identity. A successful domain lookup
   checks the TLS identity, the roster and a version through the quorum.

   ```sh
   CDS_URL=https://cds.example.org:8096
   cds() {
     curl --silent --show-error --fail-with-body --connect-timeout 3 --max-time 12 \
       --cacert /etc/klab-monitor/service-ca.pem --cert /etc/klab-monitor/monitor.pem \
       --key /etc/klab-monitor/monitor.key "$@"
   }
   cds "$CDS_URL/api/v1/cds/domain"
   ```

   Expect HTTP 200 and `{"domain":"hydrology"}`. Use the logical hostname with curl's
   `--resolve cds.example.org:8096:<replica-IP>` to check each front end directly when
   testing failover. Both should report the same domain. A newly created directory returns
   an empty services list to a snapshot until a visible publisher registers.

### Connect Runtimes, Resources, Resolver and Reasoner

Choose **one** source for the CDS URL per participating service. Use JVM `-D` properties
in the service launch configuration, before the Java main class. This also reaches Runtime
code that reads Java system properties directly. For Spring servers configure their inbound
TLS listener and the outbound JVM client TLS identity separately. Select key and trust
stores for that service's own certificate. For delegated calls the receiving servlet must
see the verified client certificate. A TLS pass-through load balancer preserves it.

For example, on a Runtime serving both ordinary users and certificate-authenticated
services, these Spring settings request an optional client certificate on the listener.
Federation endpoints that require one check the verified certificate on the request.
Use the six `javax.net.ssl.*` settings from the CDS argument-file example for the
Runtime's **outbound** identity, substituting its client keystore and a trust store
covering its destinations. Each service needs its own client identity. Render the
password placeholders into a protected argument file before launch.
[Spring Boot server TLS properties](https://docs.spring.io/spring-boot/3.4/appendix/application-properties/index.html#application-properties.server.server.ssl.client-auth)

```text
-Dserver.ssl.enabled=true
-Dserver.ssl.key-store=file:/etc/klab-runtime/tls/server.p12
-Dserver.ssl.key-store-type=PKCS12
-Dserver.ssl.key-store-password=RENDER_SERVER_PASSWORD
-Dserver.ssl.trust-store=file:/etc/klab-runtime/tls/service-clients.p12
-Dserver.ssl.trust-store-type=PKCS12
-Dserver.ssl.trust-store-password=RENDER_CLIENT_TRUST_PASSWORD
-Dserver.ssl.client-auth=want
```

| Route source | Settings | Check |
| --- | --- | --- |
| Operator-provided CDS | `-Dklab.federation.cds.url=https://cds.example.org:8096` | Use the domain probe, then look up the certified service ID. This is sufficient for coordinated discovery with an existing user-authentication Hub. |
| Hub bootstrap | On the Hub set `klab.federation.directory.domain=hydrology` and `klab.federation.directory.endpoint=https://cds.example.org:8096`. On each client set `-Dklab.federation.cds.hub=<https-hub-base>`, `-Dklab.federation.cds.domain=hydrology` and `-Dklab.federation.delegations.issuer=<authenticated-Hub-name>`. | With that service's enrolled certificate, `GET <hub-base>/api/v2/federation/directory` must return version 1, the expected issuer, domain and HTTPS endpoint. The client also verifies the domain at CDS. |

Hub bootstrap accepts certificates enrolled for delegation or dependency provision. Additional
discovery-only clients, such as a Resolver, use `klab.federation.directory.certificates` on
the Hub, a comma-separated list of lowercase leaf fingerprints. A certificate needs a CDS
roster entry to use the returned route. Successful bootstrap is cached for the life of the
client. Roll the client processes when changing the logical URL.

Start A, then B. Participating services renew their 60-second lease every 20 seconds. A
Runtime advertises `observation-headers-v1`. An opted-in Resources or Reasoner provider
advertises `dependency-revisions-v1`. Observe each ID, certified endpoint, `ready=true`,
incarnation and future `expiresAt` from the monitor. Verify B appears without restarting A.
Repeat the step 3 connection through this route. An active CDS configuration makes CDS the
routing authority. Plan for dependent lookups to become unavailable during quorum loss.

## 6. Enable delegated replay and scientific execution

1. **Install the Hub extension if the profile needs it.** The issuer and directory bootstrap
   endpoints live in the separate `klab-hub` checkout. Use its matching legacy
   `0.11.0-SNAPSHOT` parent/API, its Maven settings and its existing authenticated
   MongoDB deployment. Its normal build is `./mvnw -U clean install -DskipTests`. The
   federation service build does not rebuild the Hub. The isolated issuer and bootstrap
   tests passed against the installed legacy libraries. Building that complete checkout
   locally still requires the legacy API containing `CustomPropertyRest` and the Hub
   notification routes. Qualify the assembled Hub with the deployment's own PKI before
   enabling detached grants. The Hub's `production` Mongo configuration uses the `hub`
   database. Give its existing application account access to insert, read and update
   `TwinDelegations`, including collection creation on first use. Check persistence by
   issuing a staging grant, restarting the Hub, confirming an authorized read, revoking
   it and checking that the next read is denied.
2. **Configure trust.** On the Hub set `klab.federation.delegations.enabled=true` and
   `klab.federation.delegations.certificates=<fpA>=rt-a,<fpB>=rt-b`, substituting the
   full fingerprints and registered IDs. For private dependencies set
   `klab.federation.delegations.providers=<fpResources>=MODEL/resources-1,<fpReasoner>=AUTHORITY/reasoner-1`.
   On each participating Runtime, and each participating dependency provider, set
   `-Dklab.federation.delegations.hub=<https-hub-base>` and
   `-Dklab.federation.delegations.issuer=<authenticated-Hub-name>`. Preserve the usual
   login path for users. Configure TLS to request and verify service client certificates
   on the service routes. The Hub checks the source or provider's certificate when it
   introspects a grant.
3. **Configure fixed routes if using them.** On A set both
   `-Dklab.federation.source.rt-a.url=https://a.example.org/runtime` and
   `-Dklab.federation.source.rt-b.url=https://b.example.org/runtime`, including A's
   own source. Add the same property for every other original source Runtime,
   including upstream composition hosts and the native leaves of a nested view.
   For private assets add `-Dklab.federation.dependency.resources-1.url=<resources-base>`
   and `-Dklab.federation.dependency.reasoner-1.url=<reasoner-base>`. In a coordinated
   deployment CDS supplies these routes from the peer roster and live lease.
   When configured, CDS takes precedence. An unavailable or incompatible lease
   blocks that operation, even if a fixed URL remains configured.
4. **Grant and bind one C.** For following headers, start with the active step 3 C.
   Record its ordered `sources` from the outcome. The signed-in creator calls
   `HubDelegations.issue` or `POST <hub-base>/api/v2/twin-delegations` with version 1,
   a new grant-request UUID, A's service ID, C's exact context ID, a future expiry in
   Unix milliseconds within 24 hours, and all distinct streams with their twin UUIDs,
   generations and `HEADERS` permission. Save the returned `grant` and expiry. Each
   **source owner** calls `PUT <source-base>/api/v1/twin-compositions/sources/{sourceContextId}/policies/{grant}`
   with that grant, issuer, grantee's username or approved Hub group,
   host, C, expiry and the **one** corresponding selection. The creator then posts `{"grant":"<grant-UUID>"}` to
   `<A-base>/api/v1/twin-compositions/requests/{requestId}/delegation`. After the
   Engine disconnects, change one selected source in staging. Reconnect as the creator
   and check that C advanced automatically with the original observation IDs.
5. **For a retained scientific result**, configure the source Runtimes to publish
   immutable numeric revisions and C's host to write its results. For a mounted
   filesystem provider, use `-Dklab.storage.provider=shared` and
   `-Dklab.storage.shared.uri=file:///srv/klab/revisions/` in each relevant Runtime.
   Provision the directories, service-account access and backup coverage first. Each
   source serves its own bytes. Replacement hosts for the same C must see the **same**
   object namespace. Configure source delegation before producing the inputs so their
   native publications can record scientific provenance. Enable
   `-Dklab.federation.science.enabled=true` on C's host. Create the scientific C with
   `a.connect(b, requestId)` on two whole native roots, or
   `a.connectAll(List.of(b, d), requestId)` for three. Use a matching Hub build
   that accepts 2–16 source selections for wider or nested grants. Include
   every publisher and original selection from the final cut.
6. Issue a version-2 grant naming the exact published model and authority revisions.
   Each contributing owner must allow `HEADERS`, `VALUES`, `PROVENANCE`, `DERIVE`, `RETAIN`
   and `HISTORY` for this retained calculation. Other selections require `HEADERS`.
   Have each provider set
   `-Dklab.federation.delegations.dependency-policy=<absolute-path-to-json>`. Install its
   provider-owned consent array atomically. Each entry identifies grant, issuer, subject,
   host, C, dependency and expiry. The model provider also approves the semantic
   recipient's service ID and exact HTTPS endpoint. The provider rereads this file on
   use. Bind the named dependencies with the grant and run the provider guide's two-cell
   example. Unattended execution requires the approved co-resident Reasoner and aligned
   numeric inputs. Expect `[2, 10]` mm initially and `[2, 5]` mm after the example
   edit, with one C observation ID and distinct source and result activities.
   [Provider walkthrough](FEDERATED_TWINS.md#compute-and-retain-an-observation) ·
   [Grant and policy schemas](FEDERATED_TWINS_IMPLEMENTATION.md#hub-delegation-and-disconnected-replay)

**Treat a grant change as a data lifecycle operation.** A repeat bind of the same grant and
manifest is idempotent. Binding a **different** grant resets the imports and retained cut
references. For scientific C it also clears the previous C-owned calculations, activities
and revision records. Record required history under the existing consents and agree on the
new baseline with the owner before rebinding. To revoke, the source owner deletes its policy,
the dependency provider atomically withdraws its file entry, or the creator deletes
`<hub-base>/api/v2/twin-delegations/{grant}`. Verify refusal on an existing attachment
as well as on a new one. [Binding implementation](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/FixedHostCompositions.java)

### Operate group-based sharing

Use [the Hub group procedure](TWIN_LINK_PERMISSIONS.md#manage-access-through-hub-groups)
when each organization manages team membership centrally. The same Hub can
serve several organizations. Each rule names the trusted issuer and exactly
one group or subject. Keep separate accounts, per-twin grants and source
policies. Group access never transfers ownership of a destination twin.

- Upgrade each participating Runtime, including intermediate publishers,
  before enabling group sharing. Check that the signed-in user and the Hub
  delegation inspection report the intended active groups under the same
  issuer. An older publisher may reject an unfamiliar release request.
- In staging, try a member, a nonmember, a second issuer with the same group
  name and a member with overlapping group rules. Check access again after
  removing a membership and renewing the login. Test a retained result
  through every contributing publisher.
- During an incident, revoke the affected source permission or grant if
  active credentials may still include the old group. A rule change affects
  all readers using that rule. A Hub membership change leaves the policy
  and other members' leases intact.

### Connect two independently hosted federations

1. Install matching Runtime and graph plugin builds on each publishing host
   and the downstream host. Restart the graph services after upgrading the
   plugin. Back up each host's database and its referenced revisions together.
   A separate store per host is supported. Preserve service IDs across restart.
2. Keep the three compositions on fixed hosts. Each may have a different
   creator. Follow [the sharing guide](TWIN_LINK_PERMISSIONS.md) to record
   the authenticated reader, permitted operations, observation IDs and
   expiry at each publisher. Use `WITH_INPUTS` to follow original feeds.
   With `PUBLISHED` the publisher checks its private inputs and the joint
   host follows just that publisher's own output stream. Give the downstream
   Runtime a route to both parents and every included original provider. With CDS, check
   the live registrations of all these Runtimes. With fixed routes, configure
   one source URL per service ID. A single Runtime can serve multiple contexts.
3. Create and, if appropriate, delegate the parents first. Wait for active
   cuts and finish publishing the results needed downstream. Connect their
   **whole** roots using the [provider example](FEDERATED_TWINS.md#nest-a-composition-or-move-its-host).
   Use [the lineage request](FEDERATED_TWINS_IMPLEMENTATION.md#discover-a-composed-input)
   to match the expanded cut to its source IDs before issuing the downstream
   grant. An identical weather feed used in both regions should have one entry
   in that cut.
4. For continuous following, repeat the grant and policy steps above for the
   new host and context. Each parent owner installs a policy on the **parent
   composition ID**. Include `HEADERS` even for an empty publication stream.
   Grant `EVENTS` at each original storm provider. For a calculated input
   include the scientific permissions in step 6 on its publishing composition
   and declare the output's study area as a bearer. The downstream model and
   authority revisions require their own provider approvals. For a different
   reader, each contributor to the published calculation must approve that
   account or one of its Hub groups in `publishTo` on the **producer's**
   grant. Check the partner's access and verify denial for an unrelated
   account before production.
5. Exercise a feed change in staging. Record each host's revision, ordered
   source positions, pending work and follow status. Expect distinct clocks
   and a delay of one or more sweeps per computing host. Compare the upstream
   output digest to the downstream model's input digest. Test revocation
   before accepting the installation.
6. If a parent becomes unavailable, restore its service route, database and
   approvals before resuming the consumer. Restarting alone preserves its
   pins. A replacement generation, lost journal history or different grant
   can require a new downstream baseline. Record the last confirmed cut and
   reconcile missed events at the source. Remove unused descendants before
   their parents to release leases promptly. A flat, on-demand read-only
   publisher must have no live downstream leases before it can enter the
   coordinated handoff procedure. Inspecting its lineage alone creates no
   such lease.

## 7. Monitor the running system

### Directory, voters and registrations

Use the read-only monitor certificate from step 5. Sample each replica's domain probe and the
logical address. Record HTTP status, latency and the domain received. At the same interval
record the expected publishers and their readiness. For example, these commands use `jq`
and the `cds` shell function to read the first page of visible header-capable Runtimes.

```sh
FILTER='{"type":"RUNTIME","protocol":"observation-headers-v1"}'
scan=$(jq -nc --argjson f "$FILTER" '{filter:$f,revision:0,afterId:null,limit:64}')
page=$(cds -H 'Content-Type: application/json' --data "$scan" "$CDS_URL/api/v1/cds/snapshot")
printf '%s\n' "$page" | jq '{revision,nextAfterId,services:[.services[]|{id,endpoint,incarnation,ready,expiresAt}]}'
cds "$CDS_URL/api/v1/cds/services/rt-a"
```

For a complete inventory, page with the original filter and returned `revision`, passing
`nextAfterId` as `afterId` until it is null. A 409 during paging means the catalog changed.
Start again at revision zero. To follow future changes, seed a watch from the completed
snapshot's revision. This single poll illustrates the wire request.

```sh
revision=$(printf '%s\n' "$page" | jq -r '.revision')
watch=$(jq -nc --argjson f "$FILTER" --argjson r "$revision" '{filter:$f,after:$r,limit:64}')
cds -H 'Content-Type: application/json' --data "$watch" "$CDS_URL/api/v1/cds/watch"
```

Apply the `changes`, persist the returned `next` cursor and drain while `more=true`.
A null `service` withdraws that ID from the view. A 410 means the monitor fell behind the
retained history. Rebuild its inventory from a snapshot. Rates of renewals, including other
services in the domain, determine how much wall time the history covers. A CDS revision
orders directory changes. Each twin's projection revision and source sequences describe data.

| Watch | Expected behavior | Operator action |
| --- | --- | --- |
| Voters, disk and time | One leader and a majority of synchronized voters. Disk space for snapshots and transaction logs. Clocks agree. | Alert on loss of a voter as reduced redundancy. Page on loss of majority. Check peer TLS, network, disk latency, elections and clock offsets. |
| CDS front ends | Each replica returns the expected domain through mTLS. Quorum operations succeed through the logical address. | If one replica fails, drain it and inspect its supervisor logs, key material, roster and ZooKeeper connection. If both fail, check the ensemble first. |
| Publisher leases | A renewal advances `expiresAt` (epoch milliseconds). The same process retains its incarnation. After a controlled restart a new incarnation appears. | Sample, for example, every 20 seconds. Investigate two missed renewals and alert on an expired required service. Compare the service's own `/public/status` with its CDS entry. |
| HTTP capacity and latency | Baseline the latency of `GET /domain`, `GET /services/{id}` and the filtered snapshot at the expected load. | Count 429 and 503 by route. CDS limits concurrent requests to 64 per front end, request bodies to 16 KiB, pages to 64 services and serialized domain state to 768 KiB. Bound watch polling and back off with jitter. Investigate persistent capacity errors before adding replicas. |

ZooKeeper can export Prometheus metrics independently of CDS. If the installed package
includes the Prometheus metrics provider, add the following to the voter configuration,
roll one voter at a time, and scrape `http://127.0.0.1:7000/metrics` from a local collector.
Monitor quorum state, outstanding requests, request latency, leader elections and disk
usage alongside the CDS domain probe. An existing secured JMX collector can serve the
same purpose. For CDS, collect process restarts from the supervisor and run the authenticated
HTTP probes above. A TLS pass-through load balancer can supply connection counters.
[ZooKeeper monitoring](https://zookeeper.apache.org/doc/r3.9.3/zookeeperMonitor.html) ·
[Metrics listener configuration](https://github.com/apache/zookeeper/blob/release-3.9.3/zookeeper-metrics-providers/zookeeper-prometheus-metrics/src/main/java/org/apache/zookeeper/metrics/prometheus/PrometheusMetricsProvider.java)

```properties
metricsProvider.className=org.apache.zookeeper.metrics.prometheus.PrometheusMetricsProvider
metricsProvider.httpHost=127.0.0.1
metricsProvider.httpPort=7000
```

**Rehearse loss of redundancy on a staging ensemble.** With three healthy voters and
two CDS front ends, drain one front end. Use the logical URL to fetch the same domain and
a known live service. Stop one voter and verify that a service still renews and appears
in the monitor's watch. Restore that voter and wait for synchronization before ending the
drill. The Maven quorum fixture in step 1 also exercises loss of the majority during a
transfer and retries the same transfer after quorum returns.

### Twin freshness, scientific results and logs

Use a staging or monitoring **canary C** owned by a dedicated user with legitimate access
to both sources. A CDS monitor certificate alone only sees the directory. Query the canary
through the Runtime API with its owner's credentials. The ordinary outcome probe rechecks
source authorization for an active C. Space these probes according to the number of sources.

```sh
curl -fsS --config "$OWNER_CURL" "$A_URL/api/v1/twin-compositions/requests/$REQUEST" |
  jq '{state,contextId,followStatus,projectionRevision,sources}'
```

- **Import and replay.** `PREPARING` covers an unpublished import. Finish an interrupted
  on-demand import with the original create request. `ACTIVE` exposes the context and
  committed cuts. `ON_DEMAND` is healthy for an ordinary read-only C. `CURRENT`,
  `RESYNCING` and `DEGRADED` describe the delegated follower. Once a test change is
  committed on B, measure time until B's sequence and C's visible result advance.
  An idle source can legitimately keep the same sequence indefinitely.
- **Backlog.** By default the delegated worker waits five seconds after each sweep
  and inspects up to eight subscriptions on the next sweep. Allow for the number of subscriptions and computation time when
  setting a lag alert. Baseline a known change, record its old and new cuts, and alert on a
  sustained delay against that baseline. For a retained calculation also check its output
  revision and activity. A latest-result read can return 503 while work is pending.
- **Retention.** Ordinary export leases start at ten minutes and can renew up to one hour
  from enrollment. A delegated history lease can extend to the common Hub/source consent
  expiry, at most 24 hours. Each source admits 16 live leases and retains at most 65,536
  change records per lease. A burst can exhaust history before a time limit. Monitor
  grant expiries, native graph disk usage and immutable storage capacity. An expired history
  with retained calculations or semantic event watchers stops replay. Record the
  affected origin and last sequence. Reconcile missed effects with the source
  owner before establishing a new baseline. A snapshot cannot recreate every
  storm that came and went during the gap.
- **Diagnostics.** Inspect the Runtime's `logs/runtime.log` under its configured service
  directory and the other services' corresponding logs. Search for
  `Could not renew this Runtime's CDS lease`, `Could not renew service discovery registration`
  and `Could not read the composition replay queue`. An individual subscription can set
  `DEGRADED` without producing a queue-level warning. The graph service's default log is
  `~/.klab/services/graphdb/logs/graphdb.log`. Correlate timestamps, request UUID,
  source generation/sequence, service incarnation and placement epoch. Keep credentials,
  exported values and private model contents out of the monitoring stream.

If the creator cannot obtain an outcome, a trusted graph maintainer can inspect this
**read-only diagnostic** locally on the authoritative C database for a specific context.
The fields are implementation details. The Runtime API remains the supported monitoring
contract. A pending count of zero and a null history gap are expected after catch-up.

```cypher
MATCH (c:KlabComposition {context: $context})
RETURN c.state AS state, c.followStatus AS followStatus, c.revision AS revision,
       coalesce(c.pendingCount, 0) AS pending, c.historyGap AS gapOrigin,
       c.gapSequence AS lastConsumedSequence
```

### Check replay and event delivery

The coordinator uses one serial replay worker per Runtime. To change the
defaults, supply the following JVM properties on that Runtime and restart it.

```text
-Dklab.federation.replay.delaySeconds=5
-Dklab.federation.replay.batch=8
```

The delay accepts 1–60 seconds. The batch accepts 1–64 subscriptions.
A pass handles at most eight pending outputs per selected composition.
For 24 subscriptions at the default batch, allow at least three sweeps for a
rotation, plus network, provider and calculation time. Shorter delays increase
idle source polls. A wider batch can delay the next rotation. Measure lag
under load before changing either. For independent workloads place new
compositions on different fixed hosts. Never start a second unfenced writer.

Prefer the authorized outcome and output checks above. A database operator
can also run these read-only diagnostics in the coordinator's Neo4j database.
Set `$context` to the composition ID, not its request UUID.

```cypher
MATCH (c:KlabComposition {context:$context})
OPTIONAL MATCH (c)-[q:QUEUED_REGISTRATION]->()
RETURN c.state, c.revision, c.followStatus, coalesce(c.pendingCount,0) AS pendingOutputs,
       count(q) AS stagedEvents, c.historyGap, c.gapSequence
```

Check which leaves negotiated event evidence without printing the lease
tokens in their manifests. The branch number follows the flattened source
order. A pending enrollment has no manifest yet.

```cypher
MATCH (b:KlabImport {context:$context})
RETURN b.side, b.phase, b.manifest CONTAINS '"observation-events-v1"' AS eventEvidence
ORDER BY b.side
```

A staged registration or phase can wait for a complete import or a calculation. Investigate
a queue that fails to drain across healthy sweeps. Check the source route,
grant expiry, provider consent and latest result before restarting the host.
For a canary, register a new individual event after installing a semantic
handler and watch. Verify one registration per intended destination even if
two routes carry it. A same-account sandbox can inherit the registration
from its watched parent. Other accounts need their own authorized route.
For a spatial canary subscribe two observation behaviors to `phase = BOTH`.
Place one inside the test storm and the other outside the path but inside its
bounding rectangle. Advance the source through start. Stop the coordinator,
advance the source through end, restart and refresh twice. Only the first
behavior should have a start and end. Inspect `sourcePhaseId` and `modelTime`
in the test handler. Check the source profile, grant, footprint, time window
and the receiver's current perception before investigating broker delivery.
An event header exceeding 8,192 characters cannot be replayed as a coarse
shape. Split an overly detailed path into smaller modeled segments.

Monitor receipt growth with
`MATCH (r:KlabEventReceipt {ownerContextId:$recipient}) RETURN count(r)`.
These are deduplication records. Acknowledging a delivery leaves its receipt
in place. Never delete them to clear a backlog.

For a live hierarchy, use the child database and set `$child` to its ID.

```cypher
MATCH (c:Context {id:$child})-[:INHERITS]->(p:TemplateBase),
      (c)-[:HAS_FOCUS]->(f:SandboxFocus)-[r:AFFECTS]->(t:Observation),
      (i:Observation {id:f.focusId,ownerContextId:p.id})
WHERE i.inputRevision > r.inputSeen AND i.parentId=t.parentId
  AND coalesce(i.klabCurrent,true) AND coalesce(t.klabCurrent,true)
RETURN count(r) AS pendingPrerequisites
```

An offline child can have a backlog until its owner reconnects. If a connected
child stays behind, check its lifetime, original project revision and provider
availability. Look for `Child computation is still pending` in the Runtime log.
A lost client hint can be repaired by reopening the view. A failed computation
needs its cause fixed before retry. Test the result read as well as the graph
counter. Storage activation finishes just after the durable commit.

## 8. Transfer an enrolled read-only C to a replacement host

1. Rehearse this on a **flat, on-demand read-only projection**. Prepare both Runtimes
   with CDS registration, `-Dklab.federation.placement.shared=true`, access to the
   **same authoritative Neo4j database** and the **same writable immutable revision
   namespace**. Configure the shared provider as in step 6. Check both leases, the
   destination's `mayReplace` roster and its authorized routes to all source Runtimes.
   The native sources retain their original placements and must remain reachable. A
   change of C's host cannot recover a lost native source.
2. The creator enrolls the active C on its original host. Save the returned `twin` UUID,
   `generation`, `context`, `host`, `epoch` and the original **creation** UUID. Enrollment
   records an immutable storage witness and installs the initial writer fence.

   ```sh
   curl -fsS --config "$OWNER_CURL" -X POST "$A_URL/api/v1/twin-compositions/requests/$REQUEST/placement"
   ```

3. Generate one **transfer** UUID. Put it and the exact enrolled twin UUID and current
   epoch in `transfer.json`. The destination administrator posts the file to the
   **destination Runtime**. The sample values illustrate the wire format.

   ```json
   {"request":"86e3c739-3586-40da-a4b3-e74680d531fa","twin":"df672a77-1b2b-44c5-8207-39b12a7cb15a","expectedEpoch":1}
   ```

   ```sh
   curl -fsS --config "$DEST_ADMIN_CURL" -H 'Content-Type: application/json' \
     --data-binary @transfer.json "$DEST_URL/api/v1/twin-compositions/handoffs"
   ```

4. The destination obtains a ticket from CDS, verifies the storage witness, installs
   the new graph fence and confirms it with the quorum. A pending ticket withholds
   the usable placement. On a timeout or interrupted acknowledgement, retry **the same
   transfer body at the same destination**. Once confirmed, query
   `GET /api/v1/cds/placements/{twin}` as a peer allowed to see the new host. Expect its
   ID, the next epoch, the original context and generation. Reattach through the new
   Runtime as the creator and read the same observation IDs at the expected cut.
5. To return to the original host, perform a new authorized transfer from the current
   epoch, with the reverse `mayReplace` permission. A restarted managed writer can also
   need a transfer to its **own** host at the next epoch to bind its new process
   incarnation. Complete an outstanding ticket first. Preserve the writer fence
   throughout. Scientific, delegated, nested and independent-disk transfers require
   additional recovery and authorization work and fall outside this release profile.
   [Host replacement contract](FEDERATED_TWINS_IMPLEMENTATION.md#replacing-the-projection-host)

## 9. Maintain, recover and retire the installation

### Routine changes

| Change | Procedure and acceptance check |
| --- | --- |
| Restart or patch a voter | Confirm three healthy members. Stop one member, preserve its `myid`, directories and TLS identity, update it, and wait for it to synchronize. Check the CDS domain probe before touching the next voter. Qualify the server upgrade path with the installed client and archive the previous binaries. |
| Replace one failed voter disk | With a healthy majority, fence the failed instance first. Provision its replacement using the ensemble's supported follower recovery procedure, the intended voter ID, host mapping and peer credentials. Wait for synchronization and check a real CDS operation. Loss of the majority's durable state requires the disaster recovery procedure below. |
| Upgrade CDS or change its roster | Back up domain state and config. Stage the complete new JAR **and its matching dependencies** side by side. Drain one front end, switch its release/configuration, restart, and probe its domain, visible services and an existing placement directly. Return it to traffic and repeat. Keep mixed versions only after verifying they read and write the same persisted domain schema. |
| Onboard a new publisher | Obtain its actual service ID, HTTPS endpoint and outbound leaf certificate. Assign its type and visibility, then add its ID to the intended consumers' and monitor's rosters. Roll CDS to load the roster before starting the new service with its CDS route. A running consumer can now discover the new lease without a restart. |
| Rotate a service certificate | Preload the new CA chain as needed. Add the new leaf fingerprint with the same service ID and permissions to every CDS roster and, where used, the Hub's Runtime/provider/bootstrap bindings. Roll the front ends and Hub, switch the service key, then verify registration, bootstrap and a scoped read. Remove the old binding everywhere and roll again. Withdraw an old service process before starting a replacement with its ID, or allow its 60-second lease to expire. |
| Rotate CDS or voter credentials | Roll HTTPS listener keys behind the logical service name. For the CDS-to-ZooKeeper key, retain the authorized X.509 subject or arrange an authorized ACL migration with the ZooKeeper operator first. Rotate voters one at a time, distributing new trusted issuers before switching identities. Verify actual mTLS probes after each change. |
| Change domain, endpoint or trust policy | Save the previous roster and issuing identities. A new domain name selects another znode. Migrate or reenroll placements deliberately before switching clients. Roll clients after changing a cached bootstrap route. Treat removal of a compromised identity as urgent and drain replicas that still accept it. |
| Service upgrade rollback | Restore the previous binary set and its compatible configuration. Verify graph, revision and CDS schema compatibility before reopening writes. Quorum-managed twins retain their current epoch. Use the managed transfer procedure to change ownership. |

### Backups and disaster recovery

1. Record each Runtime's service identity and config, source twin/generation IDs, C request
   and context IDs, current source cuts and, for managed C, the confirmed host and epoch.
   Record the CDS domain, voter IDs and last verified domain/placement response.
2. Back up Neo4j **and** the immutable objects reachable from the backed-up graph cut,
   including storage witnesses. Keep the allocator, journal, cursors, native storage and
   pending work with their owning database. Back up provider policy files, the Hub's
   `TwinDelegations` collection and revocation state, and the inputs needed to reopen the
   named revisions. Use the site's key escrow for identities and trust stores.
   [Graph backup boundary](KNOWLEDGE_GRAPH.md#backup-and-restore-boundary) ·
   [Shared revision storage](BIG_DATA_STORAGE.md#stage-2-recoverable-shared-storage)
3. Back up the **ensemble data**, including the CDS znode, its ACL, placement epochs and
   pending tickets, independently of the stateless CDS application directories. Archive
   `zoo.cfg`, the ID-to-host mapping, CDS JSON and service configuration. Use the
   operator's supported consistent ZooKeeper backup. For a planned cold backup, quiesce
   clients, stop the ensemble cleanly and preserve each member's data and transaction-log
   directories together. The upstream online snapshot/restore procedure requires a
   separately secured, authorized AdminServer. The voter example in step 4 leaves that
   management listener disabled. [Apache snapshot and restore](https://zookeeper.apache.org/doc/r3.9.3/zookeeperSnapshotAndRestore.html)
4. Rehearse recovery in an isolated network with client traffic and old writers fenced.
   Restore the chosen consistent ensemble recovery point, confirm a majority and verify
   the restored ACL with the CDS backend identity. Restore graph, objects, Hub policy
   state and service config from a compatible cut. Reconcile any revocations since the
   backup before allowing access. Compare placement epoch, host, graph fence and storage
   witness before admitting a writer. If they disagree, keep writes stopped and reconcile
   with the authoritative deployment record. Preserve both stores for diagnosis.
5. Restart CDS and then the services, checking the selected domain on each replica.
   Register fresh process incarnations. Complete any pending transfers through the normal
   destination API. Verify the step 3 observation IDs, source cuts, authorized historic
   reads and the current revocation policy in the recovered deployment. A regular process
   restart keeps the generation. Treat an independent source clone or rewind as a new
   baseline requiring a new generation and grants before it serves consumers.

### Troubleshooting by symptom

| Symptom | First checks and recovery |
| --- | --- |
| CDS fails at startup or the handshake fails | Verify the single JSON settings-file argument, JDK and classpath, certificate SANs and validity, trust chains, secrets and file permissions. Check all three secure voter addresses, their majority and the backend subject authorized for this domain. |
| CDS 403 or an expected service returns 404 | For 403, match the verified leaf fingerprint to the caller's roster entry and operation. For a service lookup returning 404, check the exact ID, the caller's `readableServices` and the live lease. If the lookup succeeds but Runtime routing fails, check `ready` and the advertised protocol. Check each replica after roster changes. Bootstrap has its own Hub certificate list. |
| CDS 409 / 410 | Restart a stale snapshot or compacted watch as in step 7. For registration, check for two running processes with the same service ID. For placement, compare the actual epoch and any pending transfer before retrying. An authorized lookup of a retired managed twin returns 410. |
| CDS 503 or loss of two voters | Restore connectivity or restart the original voting members with intact state. The logical route and managed writer checks require majority. Keep the original transfer UUID and retry after quorum returns. If the majority lost its disks, follow the isolated restore procedure. |
| Runtime 403 / 404 on an active C | Check the creator, session, source ACLs and selections, Hub identity and expiry, link revision, certificate roles, source policies, contributor `publishTo` lists and named provider consent. Renew consent through the owners. Recovery of a database or cached receipt does not grant access. |
| Runtime 409 / 410 / 422 / 429 | Check the original request body, projection revision and source generation for 409. An expired source lease requires resynchronization. For 422 inspect selection, geometry or producing evidence. For 429 inspect source lease usage and retry with backoff after releasing completed work or expiry. |
| Runtime 501 or sustained 503 | Verify the requested profile, graph journal, required JVM properties and shared store. For a pending import follow `Retry-After` with the original request. For `DEGRADED`, check source and Hub reachability, lease retention, private revisions and the approved local Reasoner. A scientific history gap needs a new baseline. |

### Retirement

Have the creator delete C via `DELETE <coordinator-base>/api/v1/twin-compositions/requests/{requestId}`.
Retry the same deletion if a source is temporarily unavailable so its export lease can be
released. A managed deletion retires the directory placement. Revoke the Hub grant and
withdraw owner/provider policies. Confirm that A and B remain available to their owners.
Before retiring CDS itself, retire or explicitly rehome every managed C and migrate dynamic
clients to their intended routes. Withdraw service registrations and archive the final
state, claims and backup manifest under the deployment retention policy.

The voter configuration, CDS argument file and roster in this guide were exercised on
JDK 21 with three ZooKeeper 3.9.3 voting processes and two packaged CDS processes. The
monitor saw both Runtime registrations, followed the second through a watch and received
403 on a publish attempt. Restarting one front end preserved the catalog revision, both
incarnations and their lease expiries. Site PKI, the assembled legacy Hub and restoration
of the site's own stores are deployment acceptance checks.
[Implementation contract](FEDERATED_TWINS_IMPLEMENTATION.md) ·
[Release qualification](FEDERATED_TWINS_IMPLEMENTATION_PLAN.md#10-december-qualification)
