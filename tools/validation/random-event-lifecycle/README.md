# Random event lifecycle testcase

Use a local k.LAB stack built from this checkout and install the current
`klab.component.generators` add-on in Resources and Runtime. Copy the fixture sources to
these locations in the Resources workspace.

| Source | Workspace destination |
| --- | --- |
| `random_lifecycle.kim` | `klab.staging.vxii/src/staging/vxii/test/events/random_lifecycle.kim` |
| `random-event-lifecycle.kactors` | `klab.staging.vxii/testcases/klab/staging/vxii/random_event_lifecycle.kactors` |
| `individual_events.obs` | `imod/strategies/individual_events.obs` |

The separate observation strategy gives concrete individual events a route to their own
models. The Resources catalog and Reasoner must publish the changed project and worldview
before the run. Run the `outliving_event` action of `klab.staging.vxii.random_event_lifecycle`
through the local authenticated Runtime. The testcase owns a fresh context and uses the
ordinary submission path for the region, the collective, and the generated individuals.

The generator emits a storm at each monthly tick of the 2014 context. An individual
model calls the event boundary recorder. The recorder also works in ordinary observations and
can write only to the event targeted by the scheduled transaction. It records the injected instant
at START and END and rejects a repeated callback, an END without a START, and execution
outside a boundary. The inspector reads the committed observations and requires an
individual whose END is later than the producing interval recorded in its identity. The inspector
requires the testcase's live fixture permit. Both
recorded instants must equal that same individual's modeled endpoints.

If resolution reports `Component synchronization did not install service implementation
klab.generators.random.events`, check the installed generators archive in both Resources and
Runtime. An older archive can have the same `1.0-SNAPSHOT` version while lacking the event
generator. The November 30 failing stack had the October 30 archive, which exposed only
random relationships, random categories and terrain. `inspector.present` only checks for null;
an empty failed submission passes it. The boundary inspector now fails that assertion with the
submission notifications, before enumerating members. `RuntimeService.getMembers` also rejects
empty or semantically incomplete inputs explicitly.

The focused checks are `NativeTestFixturesTest` and `RuntimeServiceQueryTest`. They exercise the
inspector and runtime entry points, including an event that outlives its generating interval,
missing END evidence, and an empty submission with the missing-component diagnostic. The valid
inspector path retains one member enumeration per invocation and zero additional Reasoner or
graph lookups; the new validation runs once before enumeration, outside the member loop.
Invalid inspector inputs reach no member lookup after evidence authorization; invalid runtime
inputs reach no scope or Reasoner lookup. This changes input validation only;
the November 29 live timing below is retained as the known-good event workload, not a timing
measurement of this guard change.

In the local stack run on November 29, 2026, each of the three warm runs passed all four
assertions and committed both callbacks for all 12 storms. Before the resolver fix, the
same workload produced 12 `NO_MODEL` outcomes and zero callback pairs. The warm action
median was 10.38 seconds, with a range of 10.34 to 10.76 seconds. One event's START ran on
January 20, 2014 at 08:02:17.900 UTC. Its generating interval ended on February 1, and its
END ran on October 29 at 19:25:08.310 UTC.
