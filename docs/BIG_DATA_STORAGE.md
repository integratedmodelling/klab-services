# Big data storage and distributed computation in k.LAB

**Recommendation.** Keep one Runtime responsible for resolving an observation and committing its results. Give it a storage provider that can read and write bounded parts of an immutable observation revision. Use that provider on one machine first. Add Apache Spark as an optional batch executor for computations that can run independently on those parts. For a new deployment, pilot an S3-compatible object store colocated with the workers. For a site that already operates Hadoop, use Spark on YARN with HDFS and the same k.LAB contracts.

The first investment is **the ability to compute one tile, release its resources, and reopen its committed result after a restart**. That benefits a large context on one host and gives a cluster a unit of work it can safely retry. The first cluster workload should be a single-output numeric quality derived from two aligned, committed grids. Its result can be checked cell for cell against the existing Runtime. A Spark installation alone would leave the current storage and transaction limits in place.

This is a design decision for future capacity. The audit follows the working tree based on `cef1fa7bd` on 30 November 2026. The [Stage 1 measurements](#stage-1-bounded-local-storage) cover bounded local I/O. [Stage 2](#stage-2-recoverable-shared-storage) records shared publication, recovery tests and the remaining deployment check. [Stage 3](#stage-3-opt-in-spark-grid-pilot) adds the optional Spark kernel, SILO administration fields and a workstation comparison. The sizing example below is illustrative. The repository supplies local correctness and I/O evidence. The break-even size, operating cost and throughput of a deployed cluster still require measurement.

## Runtime audit before Stage 1

### Allocation and layout

`CompiledDataflow.harmonizeSharding()` records the producer's native strategy on the observation. The Runtime uses geometry, primitive type, parallelization settings and local cores. In `StorageImpl.getGeometries()`, an explicit split count of one returns the entire geometry. Other positive counts bypass the maximum-size calculation. [Attribution][CompiledDataflow] · [Runtime defaults][RuntimeService] · [Native allocation][StorageImpl]

Today's split count is a scheduling hint. It cannot guarantee that a buffer fits a worker. Record the logical layout and choose physical chunks by bytes, access pattern and supported indexing.

### Working buffers and durable files

Each `DigitalTwinImpl` constructs a `StorageManagerImpl`. It indexes storage by observation ID within that twin. Working shards use typed ojAlgo buffers mapped to scratch files. For persistent initialization, a single maintenance executor per manager writes a temporary file, syncs it and moves it to `<context>/<shard URN>.dat`. Version 1 has a 24-byte header, exact primitive widths and big-endian payloads. A legacy reader accepts headerless native-endian data. [Twin ownership][DigitalTwinImpl] · [Manager][StorageManagerImpl] · [Codec and measurements](BULK_SHARD_IO.md)

The writer's 64 KiB scratch bound applies to encoding. Scratch mappings, durable copies, pending writers and restored data have separate costs. A second host needs an addressable revision and byte ranges or chunks.

### Read planning and restoration

`Storage.plan(Request)` validates the slice, layout, partitions, semantics, precision and budgets. `open(plan)` rechecks ownership and generation and leases the storage. It opens a reader for **every source shard in the plan**. A cold reader restores the entire shard and rebuilds its histogram when enabled. Restored buffers stay in the storage map. The internal `IndexedStorageReader` already supports exact primitives and bounded block reads. [Storage contract][Storage] · [Scan records][StorageScan] · [Open and restore][StorageImpl] · [Block reader][IndexedStorageReader]

Seeking to one cell can be cheap after opening and expensive on a cold twin. Implement lazy partition-level opens, a bounded byte cache and range coalescing beneath scanners. A serializable scan description is evidence. Its local generation token cannot identify durable bytes across hosts.

### Execution and admission

For quality initialization, `AbstractExecutor` plans each named quality dependency against the output partitions, opens its sessions, obtains writable scanners and builds task maps before entering `ShardExecution`. The shared `MAX_CONCURRENT_SHARD_TASKS` limit controls active invocations on one Runtime. Secondary initialization outputs also require aligned partitions and complete writes. [Executor][AbstractExecutor] · [Admission and cancellation](SHARD_EXECUTION.md)

Queued work can already hold readers and output buffers. More splits can increase memory and descriptor traffic before a worker runs. Admit a bounded partition batch before opening its handles. Preserve named bindings and validate all output contracts before writing.

### Publication and restart

The graph stores observation metadata and `HAS_DATA` shard descriptors. On a positive-ID cache miss the manager reconstructs storage from the recorded strategy and graph descriptors. The graph can assign a permanent ID and rekey provisional storage before database commit. Fresh multi-output initialization claims supply rollback cleanup. A temporal or untimed state write set stages separate revision buffers, links descriptors and installs the in-memory state after commit. `stageVersion()` visits the covered cells of every layout partition it prepares, even for sparse changes. [Graph implementation][KnowledgeGraphNeo4j] · [Write set][LocalTemporalWriteSet] · [Revision staging][StorageImpl] · [Restart behavior](PERSISTENT_TWINS.md)

Files and graph updates have separate failure boundaries. Upload success cannot make an observation visible. Retaining one graph object per small chunk or rewriting a whole slice for a small event would also make long histories costly.

### Client and resource access

`POST /api/v1/observation/value` resolves a positive source ID in the caller's context, seeks a dense offset in the requested view and returns one text value. Export negotiates a representation and streams it to the caller. Detached quality queries resolve to their authorized positive-ID source. `ClientDigitalTwin.getStorageManager()` returns null. The remote Resources adapter route has a different purpose. Its client builds an Avro `DataRequest`, serializes the request into memory and polls for a result. [HTTP controller][RuntimeServerController] · [Read binding][StorageReads] · [Client twin][ClientDigitalTwin] · [Resources client][ResourcesClient] · [Transport][Utils]

Keep point reads and exports for their callers. Give workers an authorized bulk-read path, with bounded requests and bytes. Ingest large external resources by window or reuse a pinned source object where its adapter supports that contract.

**Where to extend the API.** Keep the typed scanners, `writeLayout`, `StorageScan.Request` and the local planner as component-facing contracts. The existing `StorageManager` lifecycle has no portable operation to prepare and publish a revision. Close/delete, temporal write sets and multi-output completion still depend on concrete local classes. A new implementation of the public interface alone cannot cover those paths. Start with an internal provider for revision lookup, bounded reads, attempt-scoped writes, sealing, abort and release. Route the concrete call sites through it as each capability is delivered. Keep scientific components portable across executors. [Manager API][StorageManager] · [Twin lifecycle][DigitalTwinImpl] · [Executor][AbstractExecutor] · [Storage mediation plan](STORAGE_PLAN.md#stage-8--hardening-and-provider-portability)

**Where scale comes from.** One large gridded quality has relatively few semantic decisions and many cell operations. A collective with a million members may have small individual values and a million membership, identity or dependency decisions. For example, `CollectiveReductionExecutor` collects and verifies member observations. Distributing its final arithmetic leaves that cost in the Runtime. Measure the two workloads independently. Connected twins introduce a third concern, access to data owned and versioned by another Runtime. The origin-aware read contract can serve that work later. The first cluster trial needs only one owning twin. [Collective reduction][CollectiveReductionExecutor] · [Connected twin storage](FEDERATED_TWINS_IMPLEMENTATION_PLAN.md#storage)

## Local evidence before Stage 1

The storage fixture persisted a 128 × 257 DOUBLE grid and reopened it with the descriptors in reverse order. Four requested splits produced three native shards. Reconstructing the descriptor set allocated **zero** payload buffers. Opening the planned native read raised the allocation counter to **three**. A subsequent native scan verified all 32,896 values, including missing data, with **zero additional** allocations. All four storage tests passed, including the failed-file-replacement cases. The fixture uses real local persistence, in-memory working buffers and a mocked graph. This supplies a reproducible counter for the lazy-reader work. [Storage fixture](../klab.core.services/src/test/java/org/integratedmodelling/klab/runtime/storage/BulkShardStorageTest.java)

The 11 shard-execution integration tests also passed. With two four-shard observations sharing a two-slot controller, the fixture observed two active and six queued tasks. Cancelling the queued observation invoked and finalized zero of its shards. The other observation finalized four shards and returned all 20 expected values. This exercises compiled executors, storage and cancellation within one JVM, with mocked service and graph infrastructure. [Execution fixture](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/ShardExecutionIntegrationTest.java)

To repeat these checks from the repository root with JDK 21, run `mvnw.cmd -pl klab.services.runtime -am -Dtest=BulkShardStorageTest,ShardExecutionIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test`.

## Stage 0 baseline on the local Runtime

### Workload and measurement boundary

The reference model estimates daily mean air temperature as the midpoint of daily minimum and maximum temperature on two aligned, rectangular EPSG:3857 grids. Its inexpensive arithmetic makes the cost of getting values into and out of the contextualizer visible. Inputs are generated locally and persisted before execution. The geometry grows from 64 × 64 to 512 × 512 and 2,048 × 2,048 one-metre cells. Each observation has one initialization slice, native FLOAT in kelvin, `D2_YX` traversal (x varies fastest), four requested splits and a shared two-task admission limit.

For integer coordinates starting at the southwest corner, the minimum is `260 + (x % 64)/8 + (y % 32)/4` K. The maximum adds `8 + (y % 8)/2` K to the minimum. The maximum is missing wherever `(x + 3*y) % 257 == 0`. The output is half the sum of both inputs, propagating missing values. These dyadic values admit an exact FLOAT oracle. The benchmark checks every reopened output cell against its coordinate-derived value, verifies aggregate sums separately and hashes the full traversal with canonical NaNs.

The deployment is a single Windows 11 x64 workstation (build 26300.9974), Intel Core i7-9700, eight logical processors, 31.84 GiB physical RAM, OpenJDK 21+35, and local C: storage. The benchmark calls the current `AbstractExecutor.execute`, production admission, planned scanners, histogram finalization, mapped scratch buffers, asynchronous file writer, synchronous flush and restore code in the Runtime Maven module. An isolated descriptor catalog supplies the observation and `HAS_DATA` lookup results. It retains the output shard geometry, order and URNs so a second JVM can read the same durable files. Timings exclude HTTP, model discovery, Resources transport, input synthesis, Neo4j transactions and semantic admission. The local service endpoint was offline. The cost envelope for this experiment was the existing workstation and zero purchased compute. No deployment owner has specified a response-time SLA. A provisional diagnostic budget of 1 MiB transferred for one cold point makes read amplification visible.

### Costs on 30 November 2026

**A single cold point restored the same four files as a full scan at every size.** At 2,048² the Runtime transferred 16,777,312 bytes to return one FLOAT. The repeated point read transferred zero durable-file bytes. The centered 32 × 32 window straddles all four 1,024 × 1,024 shards at that size. Opening only intersecting shards would help a point, but that window also needs reads smaller than a shard.

The table gives wall-clock milliseconds as **median (minimum–maximum)** over three fresh-context trials after warm-up. Execution begins at the quality executor with both inputs on local disk. It includes input reconstruction, planning and opening, output allocation, task admission, arithmetic and finalization. Durable completion adds the wait for all output files to finish syncing and moving into place. The first executions at each size took 971.0, 363.4 and 1,560.9 ms through flush, respectively. Only the first 64² execution was also first in its JVM.

| Operation, ms | 64² | 512² | 2,048² |
| --- | ---: | ---: | ---: |
| Execute | 66.0 (63.3–70.5) | 180.9 (152.2–214.8) | 1,600.2 (1,329.8–2,071.8) |
| Wait for outstanding writes after execute | 26.1 (19.2–26.3) | 46.5 (24.2–115.5) | 158.1 (143.1–746.2) |
| **Execute through durable flush** | 92.3 (82.4–96.6) | 227.4 (176.4–330.3) | 2,229.9 (1,472.9–2,346.4) |
| File writer, including sync | 17.1 (14.7–21.6) | 71.9 (55.0–158.7) | 473.6 (321.5–1,357.0) |
| Sum of task admission waits | 11.3 (10.0–13.0) | 116.1 (101.4–139.1) | 1,331.3 (1,139.5–1,568.0) |
| Sum of admitted task times | 7.4 (6.7–8.5) | 185.9 (137.9–268.1) | 2,735.6 (2,267.9–2,769.5) |

The file writer overlaps execution. Queue and task times are sums across four tasks, with up to two running concurrently. Only the execute and subsequent flush spans add to wall time within an individual trial. The medians are calculated independently. The 2,048² flush wait ranged from 143 to 746 ms, so the workstation baseline supports an order-of-magnitude estimate rather than a tight latency target.

| Read operation, ms | 64² | 512² | 2,048² |
| --- | ---: | ---: | ---: |
| Point, empty buffers | 19.4 (18.0–22.0) | 24.5 (18.9–29.9) | 133.4 (83.6–145.8) |
| Point, resident | 1.5 (1.1–1.6) | 1.1 (0.8–1.6) | 1.2 (1.0–1.4) |
| 32 × 32 window, empty buffers | 18.2 (18.0–22.4) | 19.3 (18.8–22.4) | 126.2 (97.2–392.4) |
| 32 × 32 window, resident | 1.9 (1.9–3.4) | 1.4 (1.4–1.5) | 1.1 (1.0–1.1) |
| Full scan, empty buffers | 21.0 (17.8–39.0) | 38.4 (37.6–111.5) | 476.1 (307.6–560.5) |
| Full scan, resident | 2.3 (2.1–4.4) | 30.5 (15.6–43.8) | 259.1 (213.6–275.6) |

| Grid | Cells | Missing outputs | Two inputs read during execution | Output written / read on each empty-buffer access | Mapped compute scratch at flush |
| --- | ---: | ---: | ---: | ---: | ---: |
| 64² | 4,096 | 1 | 32,960 B | 16,480 B | 48 KiB |
| 512² | 262,144 | 1,020 | 2,097,344 B | 1,048,672 B | 3 MiB |
| 2,048² | 4,194,304 | 16,320 | 33,554,624 B | 16,777,312 B | 48 MiB |

Counts were identical in all five runs per size. Each execution restored eight input files and wrote four output files. Each empty-buffer read restored four files. Each resident repeat restored zero. Byte counts include the 24-byte header on every durable file. Mapped scratch is the sum of the compute manager's file lengths after flush. OS cache hits, physical disk traffic and peak process RSS were not instrumented. The largest case fits comfortably on this host.

**Stage 1 acceptance case.** The 512² cold point first exceeded the provisional 1 MiB transfer budget, by its 96 header bytes. At 2,048² the point read transferred over four million times the useful four bytes. Reading a whole 1,024² shard would still cost 4 MiB. Repeat the same point and seam-crossing window after introducing bounded reads. Preserve the output digest and missing count, bring both reads within the byte budget, and compare the small-context and full-scan timings against the ranges above. The observed limit is unnecessary I/O on selective reads. These trials establish neither a maximum context size nor a Spark crossover.

**Fresh-JVM restart.** A second Maven invocation opened the persisted 2,048² output from the last trial. Its first point returned 264 K in 1,650.8 ms and the immediate repeat took 4.2 ms. This includes first-use JVM/library initialization within the read call. It excludes JVM launch and keeps the OS file cache intact. With fresh managers later in that process, the window took 90.3 ms and the full scan 306.5 ms. The full scan recovered 16,320 missing values and exactly the same SHA-256 digest as the writer-side verification. All three first opens read four files and 16,777,312 bytes each.

### Reference rasters

The following SHA-256 digests cover the uncompressed, big-endian FLOAT values in global traversal order. They exclude shard headers and URNs. An independent row-wise generator produced the reference hashes for both inputs and the mean, and the benchmark computes the output hash from the restored scanners.

| Grid side | Minimum input | Maximum input | Mean output |
| ---: | --- | --- | --- |
| 64 | `b3a203b343313aa09e1e832a731b0bd23edb267f3ef5cf2410932b3689bd49d8` | `381b2e59d2ee308da0ee9be831d7cb10458c3e9c82c270bb6c202bb37aa8df30` | `769399958fc43e19817d0096b6e2dacf312ef7c6a59092d0b2429e98d3e642da` |
| 512 | `7198ad7a452f83dd1db04bf0221892bc44a87cf28410149716a38a42ee079c0c` | `442d2a27d74876778757a8976aac56fa352fcd45654a251d456635baf21cc147` | `223b9c94c64b2a90e6ebeacf9c0c3dfd1d6cf30bccce87eabe7b2ed528d70691` |
| 2048 | `bafd19f225b951152f5b37daf3c49a93cf03109fd0682cab0a134ccc9b754054` | `1d40cced9c6394a22b8109a32c1785fbb82d8bb6a4a12cd1c220e54da82e4d98` | `97e78c0d60060d1c8dd8426980d10d762ffbdd86931084cfb638758c2f5fb278` |

### Reproducing the measurements

Run the opt-in benchmark from the repository root with JDK 21. It creates a new directory under `klab.services.runtime/target`, prints its absolute path as `GRID directory`, and reports millisecond timings and file counters for each trial. Allow approximately 1 GiB of local build space for the saved trials and Windows scratch mappings. Run the second command in a fresh process, replacing `<run-directory>` with that path. The suffix preserves the first Surefire report. On Unix use `./mvnw`. [Benchmark workload](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/GridStorageBaselineIT.java) · [File-transfer counters](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/runtime/storage/GridBenchmarkStorage.java)

```text
mvnw.cmd -pl klab.services.runtime -am -Dtest=GridStorageBaselineIT -Dsurefire.failIfNoSpecifiedTests=false test
mvnw.cmd -pl klab.services.runtime -am -Dtest=GridStorageBaselineIT -Dsurefire.failIfNoSpecifiedTests=false "-Dklab.grid.reopen=<run-directory>/2048-4" -Dsurefire.reportNameSuffix=restart test
```

For each grid, round 0 is the first run at that size and round 1 is a discarded warm-up. Rounds 2–4 use fresh context IDs, scopes, directories and storage managers in the same JVM. Every execution starts with both previously persisted inputs absent from the compute manager. Each read operation opens its own manager, runs once with empty buffers, then repeats with the same buffers resident. The centered window seeks once per row in a single planned traversal. The full scan sums every valid value. Closing and recreating a manager does not evict the operating system's file cache. Independent digest verification and test assertions are outside the reported timings.

## Stage 1 bounded local storage

**On the 2,048² temperature grid, a cold point now reads one 16 KiB page and one header.** Bytes transferred fell from 16,777,312 to 16,408. The centered window still touches four files, but transfers only 262,240 bytes. Both meet the 1 MiB selective-read target. Full execution through durable flush fell from a warm median of 2,229.9 ms to 1,243.3 ms.

### What changed

The local storage manager shares 16 KiB pages across input files, output writers and observations in a twin. The default of 256 slots allows **4 MiB of resident page payload**. A positive JVM property `-Dklab.storage.pageSlots=N` sets the capacity when the manager is created. Up to 32 shard handles remain open in the pool. A planned session still leases the input and checks its generation, geometry and semantics. Numeric and boolean readers open a file on first value access, validate its header and length, and fetch the containing page. A keyed partition retains the existing dictionary and whole-shard histogram verification on first use. The local reader also accepts the original native-endian headerless files. [Page pool](../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/LocalPages.java) · [Scan and binding][StorageImpl]

During quality initialization the executor validates all input plans and output descriptors before dispatch. Queued local tasks hold writer factories. An admitted task acquires its partition's writer and first touches scratch when it writes. Eviction spills dirty pages to a private file. Finalization drains the remaining dirty pages, copies the staged payload under the existing version-1 header, syncs and replaces the destination. Rewriting a shard waits for its pending seal. Graph publication, temporal transaction ownership and public scanner contracts continue to use the existing paths. [Executor][AbstractExecutor] · [Persistence][StorageManagerImpl]

### Stage 0 workload rerun

The Stage 1 working tree based on `8b93bc4ee` uses the same workstation, generated values, four shards per layer, two execution slots and trial selection as Stage 0. A cold read starts with an empty Runtime manager. Bytes count durable headers and payload actually read by the provider. Amplification divides those bytes by 4 for a point and by 4,096 for the 32 × 32 window. The OS file cache may serve those requests.

| Grid | Cold point bytes, before → after | Point amplification, before → after | Cold window bytes, before → after | Window amplification, before → after |
| --- | ---: | ---: | ---: | ---: |
| 64² | 16,480 → 4,120 | 4,120× → 1,030× | 16,480 → 16,480 | 4.02× → 4.02× |
| 512² | 1,048,672 → 16,408 | 262,168× → 4,102× | 1,048,672 → 65,632 | 256.02× → 16.02× |
| 2,048² | 16,777,312 → 16,408 | 4,194,328× → 4,102× | 16,777,312 → 262,240 | 4,096.02× → 64.02× |

Every cold point opened one file, down from four. All cold windows and full scans opened four. Repeating a point or window read zero durable bytes at all sizes. At 2,048² a full second pass reread the 16 MiB payload through the four already-open handles. Stage 0 served that pass from its retained mappings. This is the I/O cost of keeping a working set smaller than a complete layer.

| Grid | Stage 0 compute mappings at flush | Stage 1 peak compute page payload | Stage 1 scratch files at flush | Durable input / output bytes in both runs |
| --- | ---: | ---: | ---: | ---: |
| 64² | 48 KiB | 192 KiB | 16 KiB | 32,960 / 16,480 |
| 512² | 3 MiB | 3 MiB | 1 MiB | 2,097,344 / 1,048,672 |
| 2,048² | 48 MiB | 4 MiB | 16 MiB | 33,554,624 / 16,777,312 |

Stage 0 measured the logical size of all three mapped layers. Stage 1 counts the backing arrays allocated by the compute manager's page pool and separately sums the output scratch files after flush. The small grid uses twelve partially filled slots, so the pool reserves four times the old mapped extent there. At 2,048² it reserves one twelfth of that extent. Input pages come directly from durable files, removing the two input scratch copies at all sizes. These figures exclude cursor and histogram objects, transfer buffers, component allocations, OS cache and process RSS. Metadata can still grow with the number of shards.

| Operation, warm median ms, Stage 0 → Stage 1 | 64² | 512² | 2,048² |
| --- | ---: | ---: | ---: |
| Execute | 66.0 → 28.9 | 180.9 → 91.4 | 1,600.2 → 1,127.1 |
| **Execute through durable flush** | **92.3 → 44.7** | **227.4 → 103.2** | **2,229.9 → 1,243.3** |
| Cold point | 19.4 → 3.9 | 24.5 → 2.2 | 133.4 → 2.8 |
| Cold window | 18.2 → 6.1 | 19.3 → 4.8 | 126.2 → 5.1 |
| Cold full scan | 21.0 → 5.2 | 38.4 → 20.4 | 476.1 → 273.4 |
| Repeat point | 1.5 → 1.2 | 1.1 → 0.6 | 1.2 → 0.8 |
| Repeat window | 1.9 → 2.3 | 1.4 → 1.3 | 1.1 → 1.2 |
| Repeat full scan | 2.3 → 2.1 | 30.5 → 17.3 | 259.1 → 273.5 |

Rounds 2–4 spanned 44.3–49.1, 96.6–178.8 and 1,151.8–1,484.1 ms through flush. Each run read eight input files and wrote four output files. All 15 trials recovered every expected cell, the three Stage 0 output digests and missing counts of 1, 1,020 and 16,320. Use the [same benchmark commands](#reproducing-the-measurements) to repeat this comparison. Round-to-round timings reflect local scheduling and file sync. The byte counts and raster checks are deterministic.

A fresh JVM reopened the last 2,048² output. Its first point returned 264 K from 16,408 bytes. The window transferred 262,240 bytes and the full traversal reproduced the Stage 0 digest and all 16,320 missing values.

### Verification and limits

The provider tests force dirty evictions and reordered access with one page, and traverse 64 scratch partitions with two pages. They check delayed access, a pending seal, retry after a missing or malformed file, native-endian legacy values and a sparse file position above 2³¹. The conformant geometry codec also round-trips global index 9,000,000,007. The codec comparison checks the complete staged version-1 file against the earlier scalar writer for every native type. Version 1 verifies the header and length. Detecting arbitrary same-length payload corruption requires the checksum or content identity planned for Stage 2. [Page tests](../klab.core.services/src/test/java/org/integratedmodelling/klab/runtime/storage/LocalPagesTest.java) · [Storage fixture](../klab.core.services/src/test/java/org/integratedmodelling/klab/runtime/storage/BulkShardStorageTest.java) · [Coordinate tests](../klab.core.services/src/test/java/org/integratedmodelling/klab/runtime/storage/ConformantScanTest.java)

The focused regression run passed 170 core-storage and 65 Runtime tests. These cover scanner leases, delayed acquisition, exporter and point agreement, admission and cancellation, immutable temporal revisions and reconstruction after rollback. A rewrite test verifies that a completed first partition cannot expose the previous generation of its queued siblings. [Scan contracts](../klab.core.services/src/test/java/org/integratedmodelling/klab/runtime/storage/StorageScanTest.java) · [Export and point reads](../klab.core.services/src/test/java/org/integratedmodelling/klab/runtime/storage/StorageConsumerIntegrationTest.java) · [Runtime admission](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/ShardExecutionIntegrationTest.java)

The out-of-core test wrote a physical **33 GiB version-1 LONG file** on the same workstation (34,190,172,160 bytes of RAM), then traversed it once through the local indexed block reader in a JVM capped at 128 MiB. Four 16 KiB pages served all 4,429,185,024 values. The reader transferred exactly 35,433,480,216 bytes including the header, and the sum was −2,214,592,512. The timed scan took 140.7 seconds, excluding file generation. This exercises the provider sequentially and independently of the model executor. [Larger-than-memory fixture](../klab.core.services/src/test/java/org/integratedmodelling/klab/runtime/storage/LocalPagedScanIT.java)

To reproduce the physical-file test, allow at least 34 GiB of free temporary disk space. Omitting the scan-size property runs a 256 MiB file against the same heap cap.

```text
mvnw.cmd -pl klab.core.services -am -Dtest=LocalPagedScanIT -Dsurefire.failIfNoSpecifiedTests=false -DargLine=-Xmx128m -Dklab.storage.scanMiB=33792 test
```

The byte limit applies per twin. Cache misses and dirty evictions share a manager lock. A running JVM can also hold multiple twins, component state, transaction overlays and OS-cached scratch and durable files. Full histogram reconstruction and existing-shard rewrites can still visit every value. These measurements cover the local storage and execution paths with an isolated descriptor catalog.

## Stage 2 recoverable shared storage

**Deployment choice.** The default remains the Stage 1 local provider and the executor still runs inside the Runtime. A site can install endpoint settings while its Spark cluster is offline. Configuring the endpoint alone does not redirect new writes or open a network connection on startup. Set these JVM properties on the Runtime and reopen the twin to change the selection.

| Property | Meaning |
| --- | --- |
| `klab.storage.provider` | `local` by default. Select `shared` explicitly to write persistent numeric and BOOLEAN shards to shared storage. |
| `klab.storage.shared.uri` | Immutable object namespace, e.g. `s3://klab-pilot/revisions-v1` or a `file:` URI on a shared filesystem that supports cross-process file locks and atomic moves. Required for shared writes and for reading a committed shared revision. |
| `klab.storage.s3.endpoint` | Optional S3-compatible service URL, e.g. `https://objects.example.org`. An override uses path-style bucket addressing. Without it the AWS SDK resolves the service endpoint for the region. |
| `klab.storage.s3.region` | Signing region, e.g. `us-east-1`. When omitted the SDK resolves the region using the deployment configuration. Supply credentials through the service's AWS credential chain. |
| `klab.storage.publicationMillis` | Publication grant lifetime, default 3,600,000 ms. A grant that expires during preparation or before graph commit cannot advance the head. |

The S3 client uses conditional single-object PUT and bounded GET. Give the Runtime read/create access to its data prefixes. Give the offline maintenance identity list/delete access separately. The service derives a namespace from the owning twin ID and accepts only SHA-256 object keys within it. This implementation has one trusted coordinator. Stage 3 adds the Runtime administration settings and worker grants described below. [S3 implementation](../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/S3RevisionObjects.java) · [Conditional writes](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html)

**Publication and recovery.** Before writing a slice, the Runtime records its operation UUID, observation, expected predecessor and expiry in the twin's durable `storage-operations` directory. Each partition stages its version-1 native representation, splits its payload into 16 KiB chunks and records a receipt. Each receipt binds the partition ordinal, native type, layout, geometry, time and value count to its payload index. A 128-way index bounds each metadata page to 4 KiB. The coordinator verifies the ordered receipts against the planned shards and seals a versioned manifest. Repeating an identical upload reuses its content address after verification. Readers verify every object they fetch and report missing or damaged data. Existing local descriptors continue to use local files. KEYED shards and transient twins keep their existing storage paths. [Manifest implementation](../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/SharedRevisionStore.java)

Neo4j publishes the head, descriptors, operation receipt and the transaction's other effects together. The transaction checks the owning observation, expected predecessor, expiry, cancellation and completeness of the partition set. An upload alone has no reader-visible effect. After an uncertain commit, look up `KnowledgeGraph.committedStorageRevision(operation)` in the owning context. A matching receipt identifies the committed root even after a newer publication. After fencing an uncommitted writer, start a new operation against the current head. A retry must not blindly replay scientific or scheduler effects. The receipt ledger and per-shard graph nodes currently grow with committed history. [Graph publication](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/RevisionPublication.java)

**Backup and reclamation.** Take a consistent Neo4j backup and retain the ordinary Runtime storage directory, including legacy shard files, dictionaries, worldview information and operation journals. From the **backup's** graph export one root per line using `MATCH (r:StorageRevision {ownerContextId:$context}) RETURN DISTINCT r.root`. Run the following class on the Runtime classpath. Copy traverses all supplied roots, verifies object hashes and writes each manifest last. An interrupted copy can be repeated. Restore the graph and local directory together and point the restored Runtime at the copied namespace. Keep the original namespace available to older snapshots.

```text
org.integratedmodelling.klab.runtime.storage.SharedStorageMaintenance copy SOURCE_URI CONTEXT ROOTS_FILE DEST_URI
org.integratedmodelling.klab.runtime.storage.SharedStorageMaintenance collect-offline URI CONTEXT ROOTS_FILE CUTOFF_ISO MAX_DELETES
```

For collection, stop writers and fence new admissions, wait for readers to finish or pin their roots, then include all live, historical and retained backup roots that rely on this namespace. Use a cutoff older than the longest outstanding grant and a positive deletion limit. Collection verifies every retained tree before deleting anything, stores its marks on local disk and limits removals per invocation. It can scan the complete twin namespace. It refuses an empty root inventory. Keep bucket version retention and dangling multipart cleanup under the site's lifecycle policy. This provider uses single PUTs. [Maintenance implementation](../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/SharedStorageMaintenance.java)

### Stage 2 workstation results

On 30 November 2026 the Stage 0 temperature workload ran five fresh 512 × 512 contexts per provider on the same Windows workstation, with four FLOAT shards and two execution slots. The shared provider used a dedicated `file:` namespace on the workstation disk. Each run checked all 262,144 values and reproduced 1,020 missing cells and SHA-256 `223b9c94c64b2a90e6ebeacf9c0c3dfd1d6cf30bccce87eabe7b2ed528d70691`. A separate JVM reopened the shared output with the **local write provider** and the shared URI configured and reproduced that digest.

| Measurement, rounds 2–4 | Default local | Immutable chunks on filesystem |
| --- | ---: | ---: |
| Compute through flush/seal, median (range) | 122.7 ms (121.8–171.1) | 1,352.5 ms (1,215.9–1,413.9) |
| Execute / subsequent wait, independent medians | 111.1 / 18.4 ms | 240.0 / 1,112.5 ms |
| Compute read operations / bytes, including seal verification | 8 opens / 2,097,344 B | 164 GETs / 2,109,284 B |
| Cold point operations / bytes / median time | 1 / 16,408 B / 4.1 ms | 5 / 17,750 B / 8.4 ms |
| Cold 32 × 32 seam window operations / bytes / median time | 4 / 65,632 B / 5.7 ms | 20 / 70,992 B / 24.5 ms |
| Cold full scan operations / bytes / median time | 4 / 1,048,672 B / 26.0 ms | 80 / 1,054,032 B / 104.3 ms |
| Resident point and window, additional bytes | 0 | 0 |
| Peak compute page payload / scratch at flush | 3 MiB / 1 MiB | 3 MiB / 1 MiB |

An open counts a local file handle. A GET counts one verified object including index, receipt and manifest reads. The cold point fetched the root, a partition index page, the selected receipt, a chunk index page and one payload chunk. Amplification was 4,102× local and 4,437.5× shared for the four-byte point, and 16.02× and 17.33× for the 4,096-byte window. Both remained below the 1 MiB selective-read budget. The page-payload counter excludes transfer and metadata buffers, the OS cache and process RSS. The longer shared publication time includes content hashing, verified reuse and individually synced new files. These workstation timings exclude Neo4j commit and cluster/network latency. The request count gives the deployment pilot a reason to evaluate larger independently readable objects before enabling remote computation.

To reproduce, run `GridStorageBaselineIT` using the [Stage 0 Maven command](#reproducing-the-measurements) with `-Dklab.grid.side=512`. Repeat with `-Dklab.storage.provider=shared -Dklab.storage.shared.uri=file:///.../pilot` or the candidate S3 namespace. Use `-Dklab.grid.reopen=<printed-directory>/512-4` and retain the shared URI in a fresh JVM for the restart check. Directory-specific context IDs isolate repeated runs against the same bucket. [Grid workload](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/GridStorageBaselineIT.java)

### Failure and restart results

| Drill | Observed result |
| --- | --- |
| Halt the writer JVM after uploading the partition receipt, after uploading the manifest, and after issuing the Neo4j publication query but before native commit | Each following JVM reopened the same on-disk Neo4j database and read the original value (8,193) through its committed root. Lookup of the interrupted update returned no receipt. |
| Halt immediately after native commit, before acknowledgment | The next JVM found the update by operation ID and read 8,194. The original operation remained queryable. The graph contained exactly two committed receipts and two data effects across all four halts. |
| Race two writers expecting the same predecessor | Exactly one committed. The loser could not advance the head. Expired, cancelled and duplicate operations left the winner in place. A lookup in another twin returned no receipt. |
| Retry an upload, cross a twin boundary, corrupt a same-length chunk | An identical upload and seal reproduced the same keys. Conflicting receipts and incomplete seals were rejected. Another twin could not read the root. A four-byte overwrite of the terminal FLOAT chunk failed checksum verification on read and on attempted reuse. |
| Collect and restore | A grace cutoff preserved recent orphans. Two passes capped at one deletion removed two eligible orphans and preserved the live revision. A damaged retained tree aborted collection before deletion. A snapshot of the stopped database plus a verified copy of both reachable object trees reopened in a new directory and a new JVM with the expected head and value. |
| Use a custom S3-compatible URL | The AWS SDK sent signed requests to a loopback HTTP fixture. Both PUTs carried `If-None-Match: *`. An existing key was read and checked, a foreign-prefix GET returned 403, and a modified response failed verification. |

The process tests use `Runtime.halt` and disk-backed Neo4j. The graph adapter executes the production publication Cypher through embedded transactions. These tests cover process death. Power loss, WAN faults, bucket replication, multi-host filesystem locking and the selected site's S3 service are deployment checks. For backup, check local journals, dictionaries and legacy data alongside the graph if the twin contains them. The fixture's restored revision is numeric. [Crash/restart tests](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/neo4j/StorageRevisionRecoveryIT.java) · [Provider, index and collection tests](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/runtime/storage/SharedRevisionStoreTest.java) · [S3 wire fixture](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/runtime/storage/S3RevisionObjectsTest.java)

The final publication and recovery suite passed all 26 tests, including the ordinary graph transaction that links a sealed shard and rolls back incomplete publication. A separate Maven regression run passed 60 storage, execution and recovery checks, including KEYED and temporal storage. The two selections overlap.

Run the publication and recovery checks from the repository root with JDK 21. The S3 fixture binds to loopback, and the hard-stop drill starts child JVMs in temporary directories.

```text
mvnw.cmd -pl klab.services.runtime -am -Dtest=StorageRevisionRecoveryIT,SharedRevisionStoreTest,S3RevisionObjectsTest,ClassificationPersistenceTest -Dsurefire.failIfNoSpecifiedTests=false test
```

On 30 November 2026 the standalone UI advertised Spark 3.5.3 and `spark://im-spark-1:7077`. On 1 December its read-only status endpoint reported an active master, two live workers and 32 free cores. The HTTP UI and the Spark submission address serve different purposes. [Local Spark master UI](http://192.168.250.140:8080/)

## Stage 3 opt-in Spark grid pilot

The Runtime can now dispatch the registered `klab.grid.mean` initialization from its ordinary contextualizer path. With both switches off, a fresh installation computes and stores new observations locally. Saving an endpoint, bucket or vault reference alone starts no Spark job and sends no S3 request. A twin takes a configuration snapshot when its storage manager opens. Drain active work and reopen the twin after changing these settings. Keep the original endpoint, namespace and read credentials available for any previously published shared revisions. Ordinary fields persist in `services/runtime/settings.properties`. The credential reference is resolved against its bound endpoint when the manager first opens the S3 client. Reopen the twin after replacing the vault keys.

### Configure SILO and the Runtime

1. On SILO, create an S3 access key for **spark-klab-user**, a member of **spark-klab-group**. The supplied bucket is **spark-klab**. Reserve the prefix `pilot/revisions-v1/` for this pilot. Give the service identity object GET and PUT on `spark-klab/pilot/revisions-v1/*`. Immutable publication uses `If-None-Match: *` and verifies existing content after a 412 response. Scratch objects use ordinary PUT. Configure expiration for **only** `pilot/revisions-v1/attempts/` (one day is sufficient for the 15-minute jobs). Coordinate separate list/delete access for offline Stage 2 garbage collection. Published chunks and manifests must survive the scratch expiration policy.
2. In the **Runtime service → Administration → Credentials** tab, add an S3 credential set named `spark-klab-silo`. Bind it to `https://impstore.integratedmodelling.org/`. Enter the issued access key ID and secret access key, plus the session token if SILO issued temporary credentials. The account and group names identify the SILO principal. The vault takes the generated key pair. Keep the secrets in the vault.
3. In **Administration → General → SILO storage and Spark pilot**, save the values below. The credential field accepts a vault name or ID. A blank credential field uses the Runtime host's AWS SDK provider chain. Confirm the signing region with the SILO administrator before enabling writes.
4. On the Runtime host install a matching Spark 3.5.3 / Scala 2.12 distribution and Java 17. Build `./mvnw -f support/spark-pilot/pom.xml package` from the checkout and copy `support/spark-pilot/target/klab-spark-pilot.jar` into the Spark distribution root. Package the updated Runtime with the administration UI using `./mvnw -pl klab.services.runtime.server -am -Pwebui -DskipTests package` and deploy it using the site’s normal service procedure. The Runtime stays on Java 21. The separate Java 17 driver uses the distribution's Spark classes and supplies the kernel JAR to standalone executors. Each worker needs a compatible JDK, network access to the driver and HTTPS access to SILO. The Runtime host needs access to SILO and to the master's advertised hostname and port. Set the driver hostname if the host's default address is unreachable from workers. [Worker module](../support/spark-pilot/pom.xml) · [Spark application deployment](https://spark.apache.org/docs/3.5.7/submitting-applications.html)
5. For deployment qualification, enable **Use SILO storage with local execution** first. Open a disposable persistent twin, initialize and commit both FLOAT inputs, compute the local control and reopen its result from a second Runtime host with the same graph and namespace. Then enable **Enable Spark grid pilot**, reopen the twin and request a fresh output of the same kernel on the same committed inputs. In a k.IM model with FLOAT dependencies named `low` and `high`, the computation clause is `using klab.grid.mean();`. Use the same unit and native tile layout for both dependencies and the output. Both switches off select local writes and local execution for new twins. The Stage 2 JVM provider settings remain a compatibility fallback when the corresponding UI settings have never been saved.

| Runtime field | Value for this deployment |
| --- | --- |
| SILO service URL | `https://impstore.integratedmodelling.org/` |
| S3 bucket and prefix | `s3://spark-klab/pilot/revisions-v1` (proposed dedicated prefix) |
| Signing region | SILO's assigned signing region. The form initially shows `us-east-1`, which still needs confirmation. |
| S3 credential set | `spark-klab-silo` (suggested vault name) |
| Spark master | `spark://im-spark-1:7077` |
| Spark installation directory / Spark Java 17 directory | Absolute paths on the Runtime host, or `SPARK_HOME` / `SPARK_JAVA_HOME` |
| Spark driver hostname | A Runtime-host address reachable from the workers, if an override is needed |
| Enable Spark grid pilot / Use SILO storage with local execution | Both off by default. Enabling Spark also enables shared numeric publication for that twin. |

### Execution and publication

The planner checks two committed FLOAT input revisions, an empty persistent output, matching native tile geometry and fill order, and a single rectangular 2-D initialization with no effective mask or value mediation. Other contextualizers follow their existing execution path. The coordinator admits one job through shard admission before acquiring local output buffers. Once dispatched, a failure fails the activity. The pilot caps an application at 256 partitions, 1,024 pages of at most 16 KiB each, two executor cores in total and 512 MiB per executor. One Spark partition handles one native tile. The distributed operation is the versioned kernel `klab-grid-mean-v1`. Its arithmetic and missing-value handling match the local FLOAT implementation. [Runtime dispatch](../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/AbstractExecutor.java) · [Kernel](../support/spark-pilot/src/main/java/org/integratedmodelling/klab/spark/GridMean.java)

Workers receive time-limited, object-specific signed GETs for the pinned inputs and signed PUTs for job-private pages. They verify input length and SHA-256, write deterministic page bytes and return partition ordinals and digests. A retry of the same logical page overwrites the same scratch key. The Runtime rereads and verifies each output page, accumulates the histogram where enabled and imports it into the Stage 2 immutable index. Only the owning Runtime seals the root and submits the graph transaction. Its activity records the operation UUID, input roots, partition/page counts, state and the successful Spark application ID. A sealed root becomes visible on graph commit. Cancellation or expiry before sealing leaves scratch eligible for expiration. Treat signed URLs as bearer credentials and restrict access to the Spark installation, executor logs and Runtime scratch directory. [Coordinator](../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/SparkGridPilot.java) · [S3 presigned access](https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-presigned-url.html)

### Workstation results on 1 December 2026

The registered kernel ran on the Stage 0 temperature grid (512 × 512 cells, four native tiles, two committed FLOAT inputs in kelvin). All modes had a path-style S3 endpoint configured on loopback. With both switches off, the fixture observed zero S3 requests throughout seeding, computation and reopening. The two shared modes used that endpoint for all revision objects. Spark 3.5.3 ran in a separate Java 17 process with two local task threads and one retry available. Each trial used fresh observations, a fresh Runtime storage manager and, for Spark, a fresh driver. The table shows medians of rounds 1–3 after one warm-up per mode. Timings cover contextualizer execution through durable seal. They exclude input seeding, the graph commit and the independent output scan. [Benchmark and oracle](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/GridStorageBaselineIT.java) · [Wire fixture](../klab.services.runtime/src/test/java/org/integratedmodelling/klab/services/runtime/PilotSiloFixture.java)

| Per 512² initialization | Default local files | Local executor over shared storage | Spark over shared storage |
| --- | ---: | ---: | ---: |
| Warm median through flush or seal (range) | 0.843 s (0.125–1.514) | 2.067 s (1.114–2.218) | 4.870 s (4.771–6.918) |
| Warm median execute, before subsequent flush | 0.112 s | 0.638 s | 4.869 s |
| Runtime admissions / output tiles | 4 / 4 | 4 / 4 | 1 / 4 |
| Runtime file opens or object GETs / bytes read, including seal verification | 8 / 2,097,344 B | 164 / 2,109,324 B | 100 / 1,060,692 B |
| Worker input GETs / attempt PUTs | 0 / 0 | 0 / 0 | 128 / 64 |
| Worker input / output payload | 0 / 0 | 0 / 0 | 2 MiB / 1 MiB |
| Runtime compute page-pool peak / output scratch files | 3 MiB / 1 MiB | 3 MiB / 1 MiB | 0 / 0 |
| Bytes written to local durable shard files by the Runtime | 1,048,672 | 1,048,672 | 0 |

All twelve 512² trials reopened the output and verified all 262,144 cells, 1,020 NaNs and SHA-256 `223b9c94c64b2a90e6ebeacf9c0c3dfd1d6cf30bccce87eabe7b2ed528d70691`. The Spark output reopened with five GETs (17,748 bytes) for one point and 20 GETs (70,984 bytes) for a 32 × 32 seam window. Repeating either request fetched zero additional bytes. The local shared output used the same request counts. The small byte differences come from metadata. The zero page-pool count measures the Runtime's scanner pages. Workers, Spark, the coordinator's temporary transfer buffers and the OS cache all consume additional memory. Spark took 2.36 times as long through seal as local execution over the same shared store. The default local executor reproduced the Stage 2 input and output byte counts and its 111 ms compute median within 2 ms. Local file flush waits varied from 12 to 1,417 ms for the same four writes, accounting for most of the wall-time variation.

The first Spark trial stored an output page and lost its acknowledgement. The retry used two extra input GETs and one extra PUT (130 / 65 total), produced one sealed result and matched the reference digest. Two separate 64² runs cancelled the owning scope after the first worker read and served a same-length corrupt input, respectively. Both failed before publication, left the output head empty and performed zero local shard writes. The successful run checked that the output head advanced only after the transaction's commit callback. This fixture uses an isolated descriptor catalog. The Stage 2 disk-backed Neo4j drills exercise the graph commit and restart boundary separately. A third failure drill rolled back a sealed private Spark output before graph commit and verified that its shard descriptors disappeared. A separate run with legacy local-file inputs and the pilot enabled finished through the local executor with zero worker requests. All shared outputs reopened with both switches off.

The settings persistence tests verified the off defaults, endpoint validation and saved values after reload. The vault test reopened an encrypted credential set and refused to use it for a different endpoint. Four administration browser checks passed, including editing the SILO URL and explicitly saving the switch. The production dashboard build and Vue type check passed. The S3 fixture checks request shape, object scope and content integrity. SILO itself must verify SigV4, permissions, TLS and conditional-write semantics during deployment.

To reproduce, install the pilot JAR in the test Spark directory as above. Run from the repository root with the Runtime JDK 21. The test sets its own localhost S3 endpoint and Spark master. The two paths below select the Java 17 driver and matching Spark installation.

```text
./mvnw -pl klab.services.runtime -am test '-Dtest=GridStorageBaselineIT#sparkPilot' -Dsurefire.failIfNoSpecifiedTests=false -Dklab.grid.sparkHome=/opt/spark-3.5.3 -Dklab.grid.javaHome=/opt/jdk-17
```

### Deployment gate

**SILO and multi-host qualification are pending.** The site has supplied the endpoint, bucket and access policy. The signing region, Runtime vault entry, gateway installation paths and worker-to-driver routing still need deployment verification. No application was submitted to the site's master and no data was written to its bucket during setup. On deployment, repeat the local control, one-worker and two-worker runs. Capture the Stage 0 digest, missing count, input roots, application ID, worker count, S3 traffic and latency. Kill a worker during a tile, cancel a job and restart the Runtime across commit acknowledgement. Resolve the operation from the graph and reopen its result. Check credential revocation and the attempt-prefix lifecycle in the disposable namespace. These are release gates before enabling the pilot for routine use.

A small pointwise mean has little computation per byte. The current coordinator constructs a bounded grant list and reads every output byte back through the Runtime for verification. A fresh driver starts for each admitted job. Scaling beyond the pilot requires paged grant delivery, larger transfer units or lower request costs, worker-produced summaries and a measured benefit on the deployed workload. The general distributed dataflow, multi-stage reductions and temporal publications remain later stages.

## A capacity case for choosing partitions

Consider a 65,536 × 65,536 grid with two FLOAT inputs and one FLOAT output. One layer is 4,294,967,296 cells or 16 GiB. A full pass reads 32 GiB and writes 16 GiB before compression, replication, masks and retries. Retaining all three layers for 365 slices would take about 17.1 TiB. This crosses the signed 32-bit offset boundary in a single slice. `Data.FillCurve.map(int, ...)` and a narrowing cast in its mapper make this a correctness test even when every individual buffer fits. The conformant scan path has checked long-index mapping for supported curves. Exercise both the write and read paths. [Fill curves][Data] · [Conformant scanning](STORAGE.md#conformance-and-traversal)

A 2,048 × 2,048 tile would hold 16 MiB per layer and give 1,024 tiles per slice. A worker holding two input tiles and one output needs 48 MiB of primitive payload alone. Four concurrent tasks on that worker need 192 MiB before decoding, masks, component workspace, prefetch, JVM and shuffle. One object per tile per layer per day would produce 1,121,280 objects in the example. Vary the **chunk size**, the **number of chunks per object** and the **number of chunks per compute task** independently. Record the cost of reading one cell or a thin window as well as the cost of a full scan. Choose deployment defaults from those measurements.

## Stack choices

| Option | When it earns its cost | Limit or decision |
| --- | --- | --- |
| Local Java executor with bounded file-backed storage | Interactive contexts, one large sequential scan, or computation that needs the live Runtime. Lowest deployment cost and the reference for semantics. | Host disk bandwidth, capacity and compute set the ceiling. Ship the bounded local path first and retain it wherever it meets the workload. |
| Small JVM worker pool over shared chunks | A few long-running, independent kernels on a batch system that already supplies queues, placement and retries. The same worker contract can run directly there. | A simpler option for map-only work. Once joins, repartitioning or distributed reductions dominate, maintaining scheduling, shuffle and failure recovery in k.LAB would duplicate machinery Spark supplies. |
| **Spark JVM workers with S3-compatible storage** | Large repeatable array maps, grouped reductions and joins. Spark can schedule partitions, retry failed tasks and shuffle intermediate data. Workers can run Java kernels beside the data. Use a managed service or an existing Kubernetes deployment where available. | Best first multi-host trial. Startup, object requests, shuffle, spill and egress can dominate cheap arithmetic. A small worker SDK, direct data access and idempotent outputs are prerequisites. [Spark execution model](https://spark.apache.org/docs/latest/cluster-overview.html) · [Partition and shuffle operations](https://spark.apache.org/docs/latest/rdd-programming-guide.html) |
| **Spark on Hadoop YARN with HDFS** | An institution already operates a secured, monitored Hadoop cluster with data on HDFS. YARN allocates resources, HDFS supplies replicated blocks and locality, and Spark executes the batch job. | Reuse that investment. Qualify HDFS file layout and permissions separately. Classic Hadoop MapReduce also fits an isolated batch transform, but would impose map/reduce job boundaries and intermediate I/O on multi-stage contextualizations. Building a new HDFS/YARN installation solely for this pilot adds operations before demand is known. [HDFS architecture](https://hadoop.apache.org/docs/current/hadoop-project-dist/hadoop-hdfs/HdfsDesign.html) · [YARN](https://hadoop.apache.org/docs/current/hadoop-yarn/hadoop-yarn-site/YARN.html) · [MapReduce](https://hadoop.apache.org/docs/current/hadoop-mapreduce-client/hadoop-mapreduce-client-core/MapReduceTutorial.html) |
| Dask and Xarray over Zarr | A science group already has Python kernels, labeled multidimensional arrays and Zarr data. A strong alternative if that becomes the dominant workload. | Reuse the manifest and commit protocol. Qualify cross-language precision, coordinate order, dictionary and missing-value behavior. Porting arbitrary Java contextualizers would be a separate investment. [Xarray distributed arrays](https://docs.xarray.dev/en/stable/user-guide/dask.html) · [Zarr specification](https://zarr-specs.readthedocs.io/en/latest/v3/core/index.html) |
| Spark SQL with Parquet, optionally Iceberg | Member attributes, event records or sparse observations queried by selected columns, joined and aggregated across many rows. Iceberg provides table snapshots and file tracking. | Add as a provider when a tabular workload justifies it. Flattening dense grids to rows adds coordinate and reconstruction work. Pin any table snapshot reached from a k.LAB revision and retain it for the same lifetime. [Parquet](https://parquet.apache.org/docs/overview/) · [Iceberg table specification](https://iceberg.apache.org/spec/) |

For the first storage prototype, put one bounded version-1 primitive payload in each immutable object. This reuses a byte-level oracle and isolates the cost of distribution. If external array consumers, compression or small-object overhead matter, trial **Zarr v3** on the same grid, including its indexed sharding codec. Change the encoding only after comparing window-read amplification, bulk throughput and interoperability with the chosen JVM and Python readers. k.LAB still owns the mask, fill-curve mapping, units, dictionaries and revision semantics for either encoding. [Native codec](BULK_SHARD_IO.md) · [Zarr indexed sharding](https://zarr-specs.readthedocs.io/en/latest/v3/codecs/sharding-indexed/index.html)

## Proposed execution and publication contract

1. **Plan once in the owning Runtime.** After ordinary resolution, admission and dependency binding, classify the actuator. Admit only a registered, version-pinned kernel with declared inputs, outputs, geometry support, memory estimate and retry semantics. Start with deterministic pointwise arithmetic on aligned grids. Send a kernel identifier, typed parameters, pinned input revisions and partition windows. Construct scanners on each worker. A live scope, transaction, reflective component instance or local scanner cannot travel with a Spark closure. Components that call services, start observations or emit side effects continue to use their local execution contract. Select that route only when its local resource budget can accommodate the work. Otherwise report the unsupported operator or required capacity before dispatch. [Existing execution boundary][AbstractExecutor] · [Spark closure behavior](https://spark.apache.org/docs/latest/rdd-programming-guide.html#understanding-closures)
2. **Name the data independently of the worker.** Give each committed revision a small, immutable root manifest. Allocate a stable output key before Neo4j assigns the final observation ID and record their association at commit. Record schema version, origin twin and generation, observation identity, event/slice and parent revision, semantic definitions, native type and byte order, precision and validity rules, geometry with CRS and axis order, coverage mask, traversal, dictionary and worldview hashes where applicable. Index chunks by bounds and time. Each entry carries an immutable provider object reference, optional byte range, element count, integrity digest and summary. For partial reads, include independently verifiable block digests or fetch and verify the bounded chunk. Page the index so the driver, graph, activity and each worker need only the parts they consume. Preserve the native strategy on existing observations.
3. **Move work to the bytes.** Use one Spark application per admitted batch in the pilot. In `mapPartitions`, process a bounded sequence of tile descriptors using reusable buffers. Partition aligned inputs by the same spatial key so pointwise arithmetic avoids a shuffle. For an admitted reduction, combine partials on workers before exchanging them. Each worker validates the pinned kernel and input metadata, reads bounded ranges directly, applies the declared mediation and writes to its own attempt namespace. Return receipts and mergeable histogram/count summaries. Keep the output cells off the driver and the Runtime HTTP connection. Use a bounded cache keyed by origin, generation, revision, representation and chunk, and check access on every new grant. Give workers short-lived credentials scoped to their inputs and attempt outputs. Only the coordinator can publish. When a source must stay behind its owner's access boundary, use an authorized range gateway or keep execution there.
4. **Make publication a Runtime transaction.** Reserve a durable operation ID, expected predecessor and fencing token. Accept at most one complete receipt for each logical output partition. Verify type, coverage without gaps or overlaps, counts, checksums and dictionary identity. Reject conflicting deterministic retries. Seal immutable pages and manifest before committing the manifest reference, observation, activity, provenance and scheduler effects together in Neo4j. Link all outputs of one actuator in that same transaction. Recheck ownership, cancellation, required input freshness and the output predecessor under a lock or conditional update. This graph commit is the visibility point. Streaming preparation may last minutes and must occur outside the final database transaction.
5. **Recover by operation ID.** If a worker dies, retry its partition against the same input revisions. If the coordinator dies before commit, resume from verified receipts or expire the attempt. If it dies after commit but before acknowledgement, look up the committed operation and return the existing result. Fence late attempts after cancellation or supersession. Collect unreachable objects and incomplete uploads after a grace period, accounting for active jobs, readers, retained history and backups. A reader finding an unavailable or corrupt committed object reports the affected revision. It must never silently read another generation. Object-store directory rename cannot supply these semantics. Verify conditional creation, range reads, checksum behavior and multipart cleanup on the chosen implementation. [Hadoop S3A committer rationale](https://hadoop.apache.org/docs/current/hadoop-aws/tools/hadoop-aws/committer_architecture.html) · [S3 conditional writes](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html)

For example, a worker that finishes tile 17 and loses its acknowledgement may leave two valid attempt objects after Spark retries. Both receipts name the same logical tile and input revisions. The committed manifest references one, the histogram includes its values once, and the other becomes eligible for cleanup. A scheduler restart can tell which result won by reading the graph without listing the bucket.

Dispatch belongs between compiled input binding and acquisition of writable output scanners. The pilot accepts committed inputs only. A dataflow reading an upstream output from its own uncommitted transaction remains on the local route. A later implementation can pass a transaction-private manifest between consecutive stages and publish all dependent outputs together. That extension needs its own rollback and stale-input tests.

The provider must also honor the twin's persistence policy. Job scratch needs a lease long enough for retries. A persistent twin needs graph and object retention across restart. Explicit deletion retires its graph references and lets cleanup reclaim the bytes after active leases expire. Backups must pin all reachable manifests, dictionaries, masks and chunks for the lifetime of the backup. Opening a twin or saving a model should require no cluster submission or eager payload inventory.

## Blockers that determine which computations can move

| Blocker | Implementation decision and test |
| --- | --- |
| Correct coordinates and scientific values | Use checked 64-bit arithmetic for global shapes, indices and byte offsets, and bounded primitive buffers per chunk. Compare seams, uneven last tiles, different input/output curves, masks and sparse coverage with the local scanner. Preserve LONG beyond 2⁵³, signed zero, floating NaN validity, valid integer zero and boolean false. A mask seek addresses a dense offset, including positions outside support. Preserve the current precision and lossy-mediation policy. Reject unsupported geometry or conversions at planning. [Scanner contract][Storage] · [Spatial mediation](STORAGE.md#non-conformant-spatial-read-mediation-s6) |
| Categories and worldview | A local observation uses a synchronized dictionary allocator. Workers independently assigning the next code can give two concepts the same value. Start with read-only frozen dictionaries. For new categories, collect distinct definitions per task, validate them in batches against the committed worldview, assign canonical codes centrally, then remap before publication. Preserve reserved zero, unknown-code rejection and dictionary-bound histograms. [Keyed storage](STORAGE.md#keyed-storage-and-categorical-mediation-s7) |
| Nonlocal algorithms and event order | For neighborhood operations, declare a halo and boundary condition, read overlapping inputs and write disjoint interiors. For reductions, specify the merge operation, missing-data rule, stable order or numerical tolerance. Iterative, stateful and graph-mutating contextualizers need an explicit coordination protocol. Temporal execution must preserve PRIOR versus transaction-local CURRENT, visibility of pending changes, causal order and rollback. Later use copy-on-write manifests sharing untouched chunks. [Write-set implementation][LocalTemporalWriteSet] · [Temporal read contract](STORAGE.md#transactional-temporal-reads) |
| Metadata and graph growth | A plan can describe many source/consumer relationships. The default scan budget allows 65,536 partitions and 65,536 values per block. `StorageReads.record` serializes an executed description per binding. More shards can amplify graph writes, provenance JSON and exports even with constant cell count. Store an indexed manifest and compact execution evidence by reference. Version graph reconstruction and graph query projections that currently expect `HAS_DATA` shard nodes. Preserve meaningful consumer order and access checks for detached queries. [Scan budget][StorageScan] · [Evidence recording][StorageReads] · [Graph implementation][KnowledgeGraphNeo4j] |
| Placement, packaging and operations | Profile peak memory including mapped/direct buffers and spill, input bandwidth, data residency, quotas and concurrent twins. Keep Spark and Hadoop dependencies in the driver/worker distribution. Pin the worker artifact, component digest, JDK and connector versions. Test compatibility against the repository's JDK 21 build. Carry job, transaction and attempt IDs into logs. Limit outstanding bytes and tasks per tenant and propagate cancellation to readers, jobs and publication. [Build configuration](../pom.xml) · [Spark application packaging](https://spark.apache.org/docs/latest/submitting-applications.html) |

## Delivery stages and release gates

| Stage | Deliverable | Evidence required to advance |
| --- | --- | --- |
| 0. Establish demand and a baseline | The [local measurement record](#stage-0-baseline-on-the-local-runtime) covers the workstation reference. For a production deployment, select a representative numeric model, dataset and deployment with its owner. Record geometry, native layouts, input residency, precision, hardware, latency target and cost ceiling. Run local point, window, full scan, persist/reopen and two-input initialization at increasing sizes. Include the small interactive case and a cold restart. | Save exact reference outputs and counts. Find the first limit reached (offset, memory, disk, time or graph metadata). Revisit the engine choice if the limiting workload is member resolution or Python array processing. |
| [1. Bound the local path](#stage-1-bounded-local-storage) | Introduce partition-scoped lazy readers and staged writers behind the existing API. Validate all bindings on metadata, grant a byte budget, then open the admitted partitions. Retain the current local layout reader. Exercise the provider interface with delayed, missing, reordered and corrupt blocks. | Local component, point and export results agree with the current provider. A cold point read opens only intersecting data. Peak open bytes follow the configured budget as the number of tiles grows. Run a synthetic global index beyond 2³¹ and a real larger-than-memory scan. |
| [2. Make shared storage recoverable](#stage-2-recoverable-shared-storage) | Add immutable native chunks, paged manifests, scoped data access and a graph revision pointer. Run identical computations with the local executor against files and the deployment object store, including after restart. | Kill the writer around manifest and graph publication. Race two writers, expire a grant, cancel a job and corrupt one chunk. Verify safe retry, bounded cleanup and graph-plus-object restoration. Qualify the deployment endpoint when available. |
| 3. Pilot Spark on two or more hosts | Package one deterministic JVM kernel and a driver that consumes manifest pages. Start from an ordinary observation request. The Runtime chooses the backend before allocating local output buffers. Workers perform reads and writes. Provide per-job status, cancellation and failure details to the owning activity. | Match local outputs and provenance. Kill an executor, duplicate an attempt, lose the driver's acknowledgement and restart the Runtime. Compare local files, local executor over shared storage, one Spark executor and multiple hosts on the same inputs. Enable opt-in use only for a demonstrated capacity, cost or latency benefit. |
| 4. Expand the supported operations | Qualify mergeable reductions first, followed by masks and halos, categorical data, multiple outputs and temporal copy-on-write. Add Zarr or tabular snapshots when a named consumer warrants the format. | Each capability passes local differential tests through the normal component, query, export and restore paths. Verify event replay, dictionary mismatch, provenance, rollback and sparse-update write amplification before enabling those capabilities. |
| 5. Roll out per deployment | Enable by capability and tenant. Use measured input bytes, compute cost and locality to select local or remote execution. Keep local as the default below the observed crossover. Add quotas, retention, cleanup and operational dashboards. | Demonstrate mixed-version restart and a rollback drill. Stopping new remote submissions leaves committed remote revisions readable. Capacity and cost remain inside the workload owner's limits under concurrent use. |

**Compatibility and migration.** Treat missing provider metadata as a legacy local observation. Continue reading existing graph descriptors, version-1 files and eligible legacy files on their original byte-order platform. For opt-in migration, freeze the source revision, copy bounded chunks, verify values, coverage, summaries and semantic commitments, then publish the new reference conditionally. Retain the original until readers and rollback policy release it. Advertise provider and manifest versions before submitting work. An older Runtime that cannot open a remote-only revision needs routing to a capable reader or an explicitly prepared local copy. Turning off the Spark executor is independent of reading persisted results.

**How to judge the pilot.** Time from observation submission through durable graph visibility, with planning, queueing, data transfer, compute, shuffle and commit measured separately. Count source chunks opened, GET/range requests and transferred bytes per useful byte, output objects and retries, peak resident/direct memory, peak scratch disk, driver descriptor bytes, graph writes per revision, and spill. For a two-input pointwise pass there should be zero per-cell service calls and no payload collection on the driver. For sparse updates report rewritten bytes per changed byte. Report the cold trial separately. Exclude one warm-up and report the median and range of three fresh-context warm trials per configuration with input and result digests. Vary tile size, executor count and concurrent observations. Include cluster startup, compute time, storage requests and transfer charges in cost per completed observation. At fixed small workload, explain any increase in service calls or response bytes. [Repository comparison rules](RESOLUTION_PROFILING.md#checking-changes-for-regressions)

A historical local reference is 4,194,304 DOUBLE values (32 MiB), with median bulk write of 26.503 ms including sync and warm read of 13.935 ms. That benchmark excluded temporary-file publication, histogram rebuild and graph commit. Use it to catch codec regressions. Use the observation workload above to decide whether to buy cluster capacity. If bounded single-host execution meets the stated targets, stop after the storage stages. [Benchmark setup and raw measurement scope](BULK_SHARD_IO.md#reproducible-measurements)

[CompiledDataflow]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/CompiledDataflow.java
[RuntimeService]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/RuntimeService.java
[StorageImpl]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/StorageImpl.java
[DigitalTwinImpl]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/digitaltwin/DigitalTwinImpl.java
[StorageManagerImpl]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/StorageManagerImpl.java
[Storage]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/data/Storage.java
[StorageScan]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/data/StorageScan.java
[IndexedStorageReader]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/IndexedStorageReader.java
[AbstractExecutor]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/AbstractExecutor.java
[LocalTemporalWriteSet]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/LocalTemporalWriteSet.java
[RuntimeServerController]: ../klab.services.runtime.server/src/main/java/org/integratedmodelling/klab/services/runtime/server/controllers/RuntimeServerController.java
[StorageReads]: ../klab.core.services/src/main/java/org/integratedmodelling/klab/runtime/storage/StorageReads.java
[ClientDigitalTwin]: ../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/digitaltwin/ClientDigitalTwin.java
[ResourcesClient]: ../klab.core.common/src/main/java/org/integratedmodelling/common/services/client/ResourcesClient.java
[Utils]: ../klab.core.common/src/main/java/org/integratedmodelling/common/utils/Utils.java
[StorageManager]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/digitaltwin/StorageManager.java
[CollectiveReductionExecutor]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/CollectiveReductionExecutor.java
[Data]: ../klab.core.api/src/main/java/org/integratedmodelling/klab/api/data/Data.java
[KnowledgeGraphNeo4j]: ../klab.services.runtime/src/main/java/org/integratedmodelling/klab/services/runtime/neo4j/KnowledgeGraphNeo4j.java
