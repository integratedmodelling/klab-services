# Stage 1 qualification on the Java distribution

On 5 December 2026 the installed Python wheel and the native Java Engine submitted
`count of (each earth:Region)` to the same owner-authorized digital twin. Both
returned observation **43145**, with full resolution coverage, and read
**12, 12, 12, 12** from Runtime storage. The incoming `AFFECTS` edge led to a
collection with **12 children**, giving an independent expected value. This count
is dimensionless. Conversions between physical units still need their own cases.

## Deployment and workload

All four server processes and the Java client used `1.0.0-SNAPSHOT/develop/202612051034`.
The Python client used the installed `klab-python-client 0.1.0` wheel on Python
3.12. Its SHA-256 for the measured run was
`3cd6f76e26614f3df07519dd0d64df65c36d4ecf731579bc7fe786a29ccc9314`.

| Local service | Port | Reported service ID |
|---|---:|---|
| Reasoner | 8091 | `80a7cd9c-bc37-4735-afef-c5eff33cab32` |
| Resources | 8092 | `ef2f7d9c-6696-4cf3-80d0-7da67319610e` |
| Resolver | 8093 | `f4ba85b4-4ff2-40c9-92cb-fa01cff2aace` |
| Runtime | 8094 | `33fe76e7-5518-47bc-b085-5a96794f0dda` |

The Reasoner reported worldview `_uu_wv:60134900433300`. The Runtime advertised
`klab.component.geospatial` version `1.0.0-SNAPSHOT`. The Resources workspace
checkout for `klab.staging.vxii` was at `863686fc39275e83c669c3c7eb4309d0cee308fa`.
The selected namespace source, `src/staging/vxii/test/selection_deterministic.kim`,
had SHA-256 `df8ae20af3c6746065e603160b1e12f53594f47da9997a2b43cf0425ee954fb4`.

Python authenticated through the ENGINE certificate's issuing hub, created an
isolated session and a one-off twin, and submitted an `earth:Region` as the
common focus. The region was a 2 × 2 grid with 1,000 m square cells in EPSG:3857,
bounded by x = 3,600,000–3,602,000 and y = −800,000–−798,000. Native Java
authenticated independently and attached to the same twin. Both clients
resolved the same observable through the Reasoner, constrained resolution to
the same namespace and project, and read initialization offsets 0–3 in
`D2_XY` order. The returned spatial shape, bounds, projection, observable and
unit matched. The deployed model generates a collection whose size varies
between fresh twins, so each trial checks its own graph-derived count.

The `CONTEXTUALIZED_BY` edge identified actuator **43147**. Its persisted data
included `staging.vxii.test.selection_deterministic.count-of-__each--region__-quantifier`
and `staging.vxii.test.selection_deterministic.each--region-instantiator`.
Java computed the first result in this twin. Python submitted the same request
and recovered the same persisted observation. In a separate fresh twin Python
submitted first and Java recovered the same result. Repeated submissions in
an existing twin therefore test reuse as well as equality of the readout.

## Requests, reads and cleanup

| Path | Requests | Sent / received bytes | Elapsed |
|---|---:|---:|---:|
| Java, first computation | 30 | 107,083 / 94,767 | 4.577 s |
| Java, three warm submissions and four reads per submission | 9 per trial | 15,475 / 62,744 per trial | 0.523 s median |
| Python, three warm submissions and four reads per submission | 9 per trial | 2,749 / 43,386 per trial | 0.547 s median |

The timer includes semantic lookup, submission, polling and the four indexed
reads. Python counts HTTP body bytes. Java counts HTTP client request events
over the timed window and uses JDK Flight Recorder to measure socket bytes
on the four loopback service ports, including protocol overhead and concurrent
client traffic. The byte columns are useful baselines within each client.

With a complete local topology the previous reconnect wire request and the
updated client each used **one POST**, with **319 bytes sent and 743 received**
in the bodies. With only the Runtime in the advertised topology, the new client
received `klab-scope-advertisement: required`, advertised the four configured
services and reconnected exactly once. Those three requests sent **9,963 bytes**
and received **1,264 bytes**. The first challenge completed before observation
submission. The implementation retries only an explicitly challenged connect
and checks the acknowledgement before retrying.

The deployment smoke exercised capabilities, attachment, semantic resolution
and bounded graph inspection. A separate client presenting the native anonymous
identity and no local key received **HTTP 403** on attachment. This is the
agreed second-identity check for this qualification. Denial to a second signed-in
scientist remains unmeasured. The Runtime acknowledged release of both the
owned context and its session.

## Mixed local and remote services

Using the same certificate principal, Python selected the local Runtime, Reasoner
and Resolver together with the hub-advertised HTTPS Resources service at
`https://services.integratedmodelling.org/resources/main`. The remote Resources
service reported operational status and ID `6c5c7ca9-1270-48a5-9ef7-c28959158c6c`.
It served the `imod` project manifest using the hub-issued credential. With the
prior local topology still installed, the local Runtime challenged the first
connect, acknowledged the mixed topology and accepted the second connect. The
next attachment needed one request. In the combined Java/Python run the mixed
peer was already known, and attachment also needed just one request. The runner restored the four local services
and released its scopes. Scientific execution and the four-cell comparison used
the local model and services.

## Reproduce

From the repository root, use a Python environment with the installed wheel,
pytest and JDK 21. Choose the active distribution directory and the hub pinned
by the test owner's ENGINE certificate. The live runner creates and releases a
disposable twin and temporarily changes the owner's Runtime advertisement for
the reconnect checks. It restores the local topology before exiting.

```powershell
python -m pip install build pytest
python -m build --wheel python-client
python -m pip install --force-reinstall (Get-ChildItem python-client/dist/*.whl | Select-Object -Last 1).FullName
$env:KLAB_HUB_URL = "https://integratedmodelling.org/hub"
$runtimeDir = Resolve-Path "klab.distribution/target/distribution/klab/1.0.0-SNAPSHOT/develop/202612051034/klab.server.runtime"
$env:KLAB_JAVA_CLASSPATH = "$runtimeDir/*"
$env:KLAB_PARITY_REMOTE_RESOURCES = "https://services.integratedmodelling.org/resources/main"
python python-client/tests/live/stage_one.py
```

Omit `KLAB_PARITY_REMOTE_RESOURCES` for a local-only run. The Java companion
uses the installed native client, the declared hub and the existing services.
The Python runner supplies the twin ID, focus, model constraints and cell count.
[Python acceptance runner](../tests/live/stage_one.py) · [Native Java companion](../tests/live/StageOneObservation.java) · [Application authentication](applications.md)
