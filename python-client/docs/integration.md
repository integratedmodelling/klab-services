# Integration audit and verification

## Branch selection

On 5 December 2026 the 179 heads returned by `git ls-remote --heads origin` matched
their remote-tracking object IDs. Of these, 117 tips were authored by Dobbes. A
second search across **all** refs found 468 Dobbes commits touching `python-client/`,
including merges. This covers branches with non-Python names and work later folded
into another branch. [Commit and disposition for each branch](branch-heads.md)

| Source | Finding and integration decision |
|---|---|
| [feature/python-experiment-runner at 9db975b21](https://github.com/integratedmodelling/klab-services/tree/9db975b21146093a7962d29e28345a762519befd/python-client) | The combined client through PR #319. This tip contains 113 of the 117 Dobbes heads, counting itself. Imported the entire 71-module SDK, its packaging metadata, application examples and client regressions |
| [docs/java-gap-canonical-consolidation at a36784562](https://github.com/integratedmodelling/klab-services/tree/a36784562a81baf7775250fb409045f33df3383c/docs/java-service-contract-gaps) | Descends from the combined client. Its `python-client/` tree is identical. Used the later native evidence, issue reconciliation and Java handoff for the completion plan |
| [feature/python-data-access-contracts at 745e60f28](https://github.com/integratedmodelling/klab-services/blob/745e60f283af2834e4391d2cd9d3b4aa31d94e81/python-client/docs/window-chunk-time-contract.md) | Adds the independent remote scan/window/time contract. Bounded scalar reads and reference read plans are present in the SDK. Native block leases, time discovery and scientific revision guarantees remain in the plan |
| [feature/python-federation-contracts at 0c113c338](https://github.com/integratedmodelling/klab-services/blob/0c113c33897005c6586db1402d6cee22d92ca4d9/python-client/docs/federation-contract.md) | Adds the independent federation contract. The SDK routes to selected services. Migration, live composition and safe failover need provider contracts |
| [milestone/dependency-closeout-20261104 at ef289f4fa](https://github.com/integratedmodelling/klab-services/tree/ef289f4fa5dc90e1eab978258192d526a5ca494b) | Earlier combined/backend milestone. The three-dot diff from the SDK tip to this branch is empty for `python-client/`. Importing its older tree would overwrite later work |

Integration is scoped to the Python package. Importing the complete branch history
as a Git merge would also mark divergent Java, distribution, CI and governance work
as integrated. The separate [computation worker](https://github.com/integratedmodelling/klab-services/tree/9db975b21146093a7962d29e28345a762519befd/python-worker)
and [service simulator](https://github.com/integratedmodelling/klab-services/tree/9db975b21146093a7962d29e28345a762519befd/developer-tools/klab-service-simulator)
remain available at the same revision. The SDK has no runtime dependency on either.
The original branch also retains notebook media, campaign reports, external-provider
patches and tests of that campaign's infrastructure.

To reproduce the ancestry check in an up-to-date clone:

```sh
git for-each-ref --format="%(refname:short) %(objectname) %(authorname)" refs/remotes/origin
git branch -r --no-merged 9db975b21 --format="%(refname:short) %(authorname)"
git diff 9db975b21 a36784562 -- python-client
git diff 9db975b21...ef289f4fa -- python-client
git log --all --author=Dobbes --not a36784562 -- python-client
```

## Changes on develop

The former scaffold returned local placeholder results for service calls. Applications
now obtain service implementations from a configured client and receive server
results or typed errors. Local DTO and scope-tracking constructors remain available.

The integration gives the existing connection and graph reader the public names
`Engine` and `KnowledgeGraph`, adds a context-bound `DigitalTwin`, and connects
Modeler observation to its selected context. Sync and async graph reads retain both
relationship endpoint headers. Project reads use current Java's query-form route
for slash-bearing URNs and can request the manifest projection. These Python changes
run at application call sites. They add no per-candidate/port reasoning, catalog
publication, source validation, cache invalidation or server-side restart work.

## Transport comparison

The reference is the selected SDK at `9db975b21`. The old `develop` scaffold
had no equivalent remote submission or graph operation. These Windows CPython 3.12
measurements used HTTPX MockTransport and counted HTTP body bytes in both directions,
excluding headers. Each workload used one warm-up and three fresh-context trials.
Times describe Python request preparation and fixture handling.

| Workload and outcome | Reference requests → integrated | Request / response bytes per trial, both builds | Reference → integrated warm median (ms) |
|---|---:|---:|---:|
| Submit a pre-resolved observable with namespace, project, scenario and focused observer; receive job 4 | 1 → 1 | 1,371 / 1 | 0.248 → 0.247 |
| Read an empty one-hop page through the twin; check anchor membership and return a partial page | 2 → 2 | 6,205 / 1,119 | 1.127 → 1.064 |

The submission fixture is `test_observe_resolved_preserves_focused_observer_scope_and_constraints`.
The graph fixture is `test_default_filter_is_bounded_no_recursive_auto_paging_and_empty_is_partial`.
The integrated graph entry point also has a zero-request accessor assertion in
`test_java_facades.py`. Warm ranges were 0.234–0.288 and 0.226–0.279 ms for
submission, and 1.101–1.170 and 1.047–1.520 ms for graph reads. The
[repository's Java selection and publication benchmarks](https://github.com/integratedmodelling/klab-services/blob/1c9e1e73ff09f80971df00f3480922217f625b8d/docs/RESOLUTION_PROFILING.md)
exercise separate provider paths.

## Reproduce the checks

On 5 December 2026 the installed wheel passed **4,170 default SDK tests** and
**one Java wire round trip** on Windows, CPython 3.12 and JDK 21. The suite
reported 87 NumPy/rasterio warnings from raster fixtures. The type checker
passed all 72 SDK modules with `--check-untyped-defs`. The built wheel contained
the same 72 Python files as the source tree, with identical contents.

The same wheel passed **33 additional tests** from the pinned companion simulator:
four-service discovery, sync and async observation, 400-cell comparisons, provenance,
denial to another user, relationship selections, semantics, provider outage recovery
and fresh-process restoration after a simulator restart. In the restoration test,
the original context, job and observation IDs survived and restoration sent zero
create, submit or release requests. These results concern the simulator and the
installed application client. A live Java computation remains a separate milestone.
The suites were `test_vertical`, `test_integrated_restore`, `test_bootstrap_recovery`,
`test_observation_selections` and `test_semantics`.

From the repository root in an isolated Python environment:

```sh
python -m pip install build
python -m build python-client
python -m pip install "./python-client[dev,analysis,tabular,vector,local,events]"
python -m pytest -q python-client
python python-client/examples/offline_scientific_read.py
```

To test an installed distribution, install the wheel from `python-client/dist/`
in that environment, then run the same pytest command. The source distribution
includes the tests, examples and guides. The default suite exercises DTOs, service
selection, scoped observation and job lifecycle, graph reads, scientific data,
reference protocols, error handling and real loopback HTTP/subprocesses.

**Java serializer check.** With JDK 21 on the path, set `KLAB_JAVA_CLASSPATH` to
a local distribution's Runtime directory followed by `/*`. Run
`python -m pytest -q -m java_wire python-client`. The production mapper emits a
Java observable, the installed Python client resolves it through the fixture
transport and submits it, and Java deserializes the request and verifies the
semantic identity, contextualization, provenance agent and constraint. This ran
against distribution `202612051034`. The test exercises the serializer in both
directions without starting a service.

**Deployment check.** With the four service URLs/tokens, an initialized federation,
a permitted root `KLAB_TEST_CONTEXT` and a resolvable `KLAB_TEST_OBSERVABLE`,
run `python -m pytest -q -m live python-client`. This checks capabilities,
attachment, semantics and a bounded graph read when the context contains a child.
The stage 1 runner also runs this smoke test with its own disposable twin.
It exercises the real Hub, both clients' scientific submissions, and scoped
reconnect. Broker permissions and recovery after a live service restart remain
open. [Native results and reproduction](stage-one.md) · [Acceptance stages](java-parity.md)
