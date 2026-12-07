# Resources persistence and recovery

The Resources dashboard has a **Database** tab under **Administration**. The active database
owns resource descriptors, permissions, workflow and review state, and discussions. The same
selection applies to local and remote Resources services. Certificate type determines service
identity and access. The database setting determines persistence.

## Storage audit

| State | Owner and previous storage | Database switch and recovery |
| --- | --- | --- |
| Resource descriptors and prior versions | `ResourcesKBox`, Nitrite repository `resources`, including descriptor history and original URNs | Migrates with the selected database and is backed up. The original-URN lookup remains indexed. |
| Asset metadata, permissions, owners, status and workflow summaries | `ResourcesKBox`, Nitrite repository `resourceInfo`. This includes the status records used for workspaces, projects, resources, components and flow references. | Migrates and is backed up alongside descriptors. |
| Workflow definitions, revisions, stage history and attributed review contributions | `ResourcesKBox`, Nitrite repositories `workflows` and `workflowFlows` | Migrates and is backed up. Flow revision updates retain an atomic conditional replacement. |
| Workflow attachment bytes | `ResourcesKBox`, Nitrite repository `workflowAttachments` | Migrates and is backed up. MongoDB stores large payloads in GridFS and commits their reference with the owning document. |
| Project and document discussions, replies and resolution history | `ResourcesKBox`, Nitrite repository `commentThreads` | Migrates and is backed up. |
| Project installation and workspace settings | `WorkspaceManager`, `resources.yaml`, including project source URLs, storage settings, local paths and workspaces | Included in the recovery archive. Managed checkouts under `workspaces` include Git metadata and unpushed material alongside review bundles, snapshots, evidence, editor history and archives. |
| Uploaded resource files and installed component files | Service-managed `data/resource-files` and `components` trees | Included in the recovery archive. Adapter-managed databases, external object stores and absolute paths outside these trees have their own storage owners. |
| Review notification and archive delivery receipts | Service-private atomic outbox files under `private/review-notifications` and `private/review-archives` | Included for disaster recovery. An existing receipt ledger takes precedence during a restore so later sends and commits are not replayed. Lock files and temporary writes are transient. |
| Service credentials | Resources `credentials.vault`, its encryption key and optional `credential-schemas.json`. Git, API, S3, SSH and other credential types stored in this vault are included. | Included in the encrypted archive. An existing externally configured vault key must match the archived key before restore can proceed. A saved MongoDB connection is also included and can be recovered as a saved connection without changing the restore target. |
| Semantic model discovery | `ModelKBox`, normally in-memory H2, with independent experimental model catalog options | Derived from project content and refreshed through normal Resources publication. Its backend and lifecycle are independent of durable community records. |
| Resource search and in-memory caches | Lucene `ResourceIndexer`, workspace parsing, and namespace and capability caches | The selected database supplies records for a new search index after a migration or restore. Caches are recreated normally. |
| Deployment identity and externally owned secrets | Startup certificates, OS Git credential helpers, environment or secret-manager values and other services' credentials | Supplied by the deployment when recovering the service. They are outside the Resources vault. |

The previous model-catalog JVM properties still configure the model catalog. They did not select
storage for the Resources repositories, which always opened `data/resources.db`. The first
startup with the Database page continues to use that Nitrite database in place.
The Resolver's separate local KBox opens under its own service data directory.

## Switch the database

1. Open **Administration → Database** and choose **MongoDB** or **Embedded Nitrite**. For MongoDB, supply the
   connection URI and database name. Use a database the service account can create collections and
   indexes in and read and write. The connection URI is write-only in the dashboard.
2. Save the settings and restart Resources. The service copies current records into a fresh
   generation and opens its catalog index before committing the new generation. A failed
   preparation leaves the previous database active and reports the pending change on the page.
3. Switch back to Nitrite by selecting it and restarting. The copy comes from the current MongoDB
   generation, including changes made since the original switch.

The generation selector lives under the Resources data directory at `private/database/database.json`.
One Resources process owns that directory. The generation identifier isolates this installation's
MongoDB collections from other owners of the same MongoDB database. Keep the data directory when
moving the deployment, or use a portable backup. Previous database generations are retained for
operator recovery. Automatic backup retention applies only to archive files.

## Back up and restore

Set `KLAB_RESOURCES_BACKUP_KEY` in the Resources process environment to a Base64-encoded random
32-byte key. Retain the key separately where a replacement deployment can retrieve it. Every
archive uses authenticated encryption, including manual and automatic archives. The dashboard
handles archive names, settings, and operation status. It never receives the key or vault contents.

- Set the absolute **Server backup directory**. The default is `backups` under the Resources
  service directory.
- Use **Back up now** to create a one-off archive. Set the automatic interval in minutes and the
  number of automatic backups to retain. An interval of zero disables the schedule. Retention
  leaves manual archives and archives from other installations in the directory.
- Place a recovery archive in the configured directory and choose **Restore**. Confirm and restart.
  The service authenticates the archive, imports it into a fresh generation of the configured
  database, and installs the backed-up filesystem data before opening workspaces or starting review
  workers. A queued restore can be cancelled from the Database page before restart.
- The archived project configuration keeps the registered absolute project paths. When recovering
  on another host, retain those paths or adjust `resources.yaml` for the recovered checkouts.
  Projects mounted outside managed storage need their own file backup. Managed trees containing
  filesystem links or special files cause the archive to fail instead of following them outside
  the backup inventory.

Backups take a consistent database snapshot with Resources repository writers suspended.
Workspace-backed operations using the workspace monitor are serialized with the file copy. Programs
writing directly to Git checkouts or provider storage do not use that monitor. Quiesce those writers
for an application-consistent recovery point.

## Performance and verification scope

An unchanged startup opens the configured repositories and existing search index. Backup export,
database import and full resource index reconstruction run on their respective maintenance paths.
Normal resource reads retain a primary-key lookup, and model-port matching, publication and
source-validation admission do not invoke the backup manager.

The local catalog check seeded 13 descriptors and their status records, then reopened the store
and read all 26 records on each trial. Both implementations reindexed zero records per unchanged
reopen. With one warm-up and three measured reopens per run, the embedded baseline median was
916 ms, the candidate was 1,033 ms, and a repeated baseline was 1,388 ms. These timings varied
with local build activity and do not establish a stable latency difference.
