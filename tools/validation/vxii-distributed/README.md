# Distributed measurements in VXII

The staging project in the Resources workspace is `klab.staging.vxii`.
Copy the four `.kim` files to `src/staging/vxii/test/` and
`distributed_quality.kactors` to `testcases/klab/staging/vxii/` in that project.
Keep the existing `testsuite.kactors`. The new testcase has its own URN,
`klab.staging.vxii.distributed_quality`. The model namespaces are private.
The fixture functions require a permit on the testcase's own Runtime context.

Run individual actions or the full testcase. The fourth argument to
`VxiiSuiteProfile` selects the local testcase file. For example, with the
profile launcher compiled and the stack using the fixture sources, pass
`<fresh-report-directory> distributed_members 5 tools/validation/vxii-distributed/distributed_quality.kactors`
as the program arguments. Keep first-run and warm timings separate.

| Action | Expected evidence |
| --- | --- |
| `direct_quality` | Direct value 77 in a Region, zero discovery |
| `direct_distribution` | Direct value 88 for the full collective request on explicit geometry, zero discovery |
| `native_quality` | One native observation at 10, zero discovery or projection |
| `distributed_members` | Three discoveries and classifications, two measurements at 10 and 30, no additional work on repeat |
| `distributed_elevation` | Three classifications, two Terrestrial members measured at 10 and 30 |
| `contained_quality` | Three native measurements and one explicit maximum of 30 on the Region grid, no second projection on repeat |
| `changed_constraints` | Disabling consequences forces a fresh discovery proof and projection. The new field is stable on repeat, and the original snapshots remain readable. |
| `monthly_members` | First observe the whole grid. Twelve monthly Erosion commits lower the same native Elevation by one each month in 2014. |
| `monthly_direct` | Repeat with an explicit grid and no observer, checking the same twelve historical slices and the absence of an observer. |

The observations use a 5 by 10 grid with 100 m spacing. The three artificial
native footprints lie inside that grid. The odd member receives the alternate
classification. Using Freshwater for CatchmentArea and Terrestrial for Elevation
respects the current IMOD requirements. The numbers and maximum are synthetic.
The Elevation tests obtain the grid from an explicit observer. A Region used
for this purpose would participate in the discovery it is intended to test.
The view is reopened with the same observer. Other geometry-only requests
explicitly suppress automatic observer provisioning.

The monthly cases check that the process reuses its target. The two
selected members cause exactly two measurement calls in total. The first
starts at 10 and reaches −2 in December. Each interval must have a matching
commit, event, source shard and temporal history entry. The explicit
observer starts with a direct measurement on the requested area so that
the native measurements are within its perceived support. An expansion
of perceived space changes the semantic revision and can require a new
measurement. The ID assertion applies to unchanged support.

All nine actions finish by calling `inspector.awaitcycles(ctx)` on
the original context. This waits up to 90 seconds for already admitted
resolution and its causal work, including any optional change observations.
It requires the active testcase's fixture permit and refuses a scope that
holds a cycle or transaction. A timeout fails the action. Closing a context
revokes its semantic pins immediately, so returning from the action while
consequences still use the observer can cause a 403 after all value checks
have passed. Check the Resolver and Runtime logs alongside the assertion
counts. The wait does not submit another observation.

## Resources restart

Keep `restart.kactors` separate from unattended suites. On a dedicated
authenticated stack, run the following command from the Services root with
PowerShell 7. Use a fresh report directory. Set `$runtime` to the Runtime
distribution directory with the matching client JARs.

```powershell
& ./tools/validation/vxii-distributed/Run-DistributedRestart.ps1 `
  -RuntimeClasspath "$runtime/*" -OutputDirectory results/distributed-restart
```

Wait for `VXII_DISTRIBUTED_RESTART_RESOURCES` on **Runtime standard output**.
The regular service log may omit console messages. Restart only Resources,
leaving Runtime, the owning context, Reasoner, Resolver and the client alive.
The action checks the existing service monitors every five seconds for up
to 50 minutes. It resumes once the new Resources process is operational and
the Reasoner has accepted a different generation. Run this probe on a stack
that rebuilds its semantic generation on Resources restart. The wrapper records service identities
and accepted generations in `before.json` and `after.json`. It fails if
Resources did not restart or any other service changed process.

The action reads the original pair list and field, issues both requests
again, and reports whether the first post-restart projection reused or
recomputed the result. The subsequent request must retain that ID. A changed
accepted generation must force recomputation. Record the marker time
alongside the process transition so the restart can be distinguished from
an unrelated service restart during setup.
