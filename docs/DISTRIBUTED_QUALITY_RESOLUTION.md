# Distributed and contained quality resolution

An observation of `Q of each S` asks for the native Q of each selected individual.
A request for `Q` in a containing observation asks for a single Q there.
They share a discovery and measurement path, with different publication rules.

| Request | Action after direct resolution fails | Result |
| --- | --- | --- |
| `hydrology:CatchmentArea of each earth:Freshwater hydrology:SurfaceCatchment` | Discover the qualified collective on the request support. Use the existing lexical-family classifier fallback if necessary. Observe CatchmentArea inside each selected SurfaceCatchment. | A virtual query with a page of references to native observations. |
| `hydrology:CatchmentArea` in an observed Region | Require a unique permitted native type and a model explicitly mapping its collection to this output. Discover intersecting SurfaceCatchments and compute on each whole native support. | One ordinary output of the selected model in the Region, or an unresolved request when no mapping is available. |
| `geography:Elevation of each earth:Freshwater earth:Region` | Declaration fails on the current IMOD baseline. The compatible `earth:Terrestrial` version now has a distributed strategy. | No attempt to bypass the inherited Elevation constraint. |

## Using the member result

Submit the observable with a concrete geometry, or in a context that supplies
the requested support. The modeler and runtime accept a geometry without a
focus for this collective-inherent quality. The existing direct model path
retains precedence. Where the authored direct strategy needs a focus, a
geometry-only request first checks for a provider declaring the full
observable. A model for the native Q alone cannot answer that request.
An empty provider lookup is reused only in this resolution attempt.
The fallback runs only for a complete request without a
partially resolved parent. Its query has no storage or synthetic children.

```java
var result = runtime.submit(request, scope).join();
if (!result.isEmpty() && result.getMetadata().containsKey(DistributedQualityBinding.VIEW_KEY)) {
  var view = DistributedQualityView.from(result);
  for (int offset = 0; offset < view.size(); offset += 64) {
    for (var entry : view.page(scope, offset, 64)) {
      var member = entry.getMember();
      var measurement = entry.getQuality();
      // Read measurement on its native geometry, with member as its parent.
    }
  }
}
```

The membership list is a snapshot. Page reads look up only the requested
pairs in the original scope. They check visibility, parent identity, semantics,
support and completion. A changed value on the same support is visible.
Resubmit to obtain the current selection after membership or predicate changes.
A successful empty selection has no entries. Incomplete discovery or a missing
native result cannot produce a partial view. Discovery and member submissions
can commit independently. A later failure withholds the view or parent, and
valid committed native knowledge remains available for reuse.

## Declaring a containment mapper

For an example of the model shape, assume a locally installed, scientifically
appropriate function named `example.catchment.project`. The function determines
what the aggregate represents. The example supplies no hydrological formula.

```kim
model hydrology:CatchmentArea
  observing hydrology:CatchmentArea of each hydrology:SurfaceCatchment named parts
  using example.catchment.project();
```

Use a single output, one explicitly named input of the same quantity and unit
with a collective atomic inherent, and one installed typed consumer. Its Java
parameter is `@KlabFunction.Input(name="parts") MemberQualityCollection parts`.
The usual output scanner and context arguments determine the target. Each
entry exposes the contributor and its native quality. The consumer must use
the actual intersection with the requested geometry where appropriate, define
the treatment of overlaps and missing data, and produce the requested units.
Positive areal overlap includes crossing members and excludes boundary-only
contact. A crossing member retains its full native support. There is no general
rule for allocating outlet flow or whole-basin volume by area.

The source validator records a typed input obligation. Executable validation
checks the actual container. The Resolver sets this model aside while trying
direct producers and uses its ranked candidate and admission receipt only for
a matching containment strategy. A request inside a native member cannot
recursively use the container mapper. A model claiming a contradictory native
bearer cannot acquire a new inherent through containment.

## Change tracking

A successful mapping records its cohort, candidate identities, selected native
result IDs and mapping plan with the outer output. First publication creates
one cohort edge, one per candidate and one per contributing measurement. An
unchanged replay adds none. Subscription metadata changes participate in
rollback. Modeled membership changes recheck the fresh selection. Scheduled
native changes can propagate across the typed dependencies. Unscheduled edits
invalidate reuse and require fresh resolution when the result is requested.
There is no background polling of all Regions.

## Investigation baseline

The following observations describe Services `150c2f145` and IMOD `1cfedfe`
**before** the extension. The [acceptance test](../klab.services.resources/src/test/java/org/integratedmodelling/klab/services/resources/storage/StrawmanBearerSourceAcceptanceTest.java)
now checks the additional rank-one bindings with and without a Region, the
contained binding only in a compatible context, and source and executable
validation of the typed projection. It retains the incompatible Elevation
case as a negative control.

The distinction is in the worldview. `geography.kwv` defines Elevation as Height
of Location and makes it describe `TerrestrialSurfaceArrangement`, applicable
to Terrestrial Regions. `WorldviewDescriptionStaging` and `DescriptionBearerSupport`
propagate that restriction. Keep Elevation's requirement intact.

The Freshwater question is separate. In `earth.kwv`, Freshwater is concrete
under Aquatic, which is declared disjoint from Terrestrial. Predicate
[`inherits`](ONTOLOGY_LANGUAGE.md#73-inherits) would add a taxonomic parent.
[`implies`](ONTOLOGY_LANGUAGE.md#77-emerges-from-and-implies) requests an
attribution on the same bearer after commit, too late to make the original
expression admissible. Review the disjoint partition first. If the intended
distinction is inland versus marine, consider representing that separately from
aquatic versus terrestrial. No worldview change is required to develop the
resolution paths against compatible controls.

`BaseflowWaterVolume` is a proposed quantity. The inspected `src/*.kwv` files
supply `SurfaceCatchment` and `CatchmentArea` in `hydrology.kwv` but no literal
`Watershed` or `Country` substantial under those names. The example uses these
as domain roles. Verify the intended Region specializations or qualified Regions
in the target deployment. CatchmentArea tests the containment structure only.
Define whether the volume means local generation over an interval, flow past an
outlet or a different quantity before specifying the country mapping.

To reproduce, use JDK 21, set `IMOD` to the IMOD checkout and `CORE` to a
directory with the distribution's `dc.owl`, `klab.owl` and the exact
`odo-im/releases/0.2.2/odo.owl` from commit `f5e996b`. The latter matched
the pinned SHA-256 `008d603a91eb345c4c4e69e8a90267c0f74d39f56a24373e5e9cc5ba251ea549`.
Run from the Services root in PowerShell.

```powershell
mvn -pl klab.services.resources -am test "-Dsurefire.failIfNoSpecifiedTests=false" `
  "-Dtest=StrawmanBearerSourceAcceptanceTest#distributedQualityAndContainmentStrategies" `
  "-Dklab.test.strawman.directory=$env:IMOD" "-Dklab.test.core.directory=$env:CORE"
```

The report is `klab.services.resources/target/distributed-quality-strategies.txt`.

## Execution boundaries

- A precomputed quality is an ordinary direct answer. A direct producer of
  the qualified collective supplies its members to the fallback. Otherwise
  the existing selection strategy obtains the bare cohort, resolves one directive
  per distinct lexical family and returns the selected identities. For example,
  the Freshwater family is `earth:PhysicalEnvironment`. A classified member
  can retain the base Region as its declared type. Runtime consumes the issued
  selection proof directly. Before commit, classification can read discovery
  under a provisional ID only through the transaction's own successful
  instantiation activity. Reuse after commit requires the usual current receipt.
- The terminal continuation binds the request URN, native measurement, members,
  geometry, focus, observer, context and semantic generation. It is valid at the
  request root. Ordinary scalar model ports cannot consume it. A selected
  mapping model receives a typed collection instead. Replay checks its original
  saved source, declared port, installed consumer and actual container.
- Native resolution uses ordinary per-member submissions. One provider may
  supply a direct answer, but there is no separate keyed batch-output protocol
  for a single computation over the fallback cohort. Native geometry must be
  inside the support for the terminal view. Crossing members are supported for
  an explicit containment projection. Time and other nonspatial dimensions of
  a projecting member must match the request.
- These strategies cover concrete measurement and quantification. They do
  not automatically distribute a value expression, currency, explicit observer
  qualifier, range, arbitrary nested collection input or partial parent mix.
  The observation scope's observer is retained.
- A mapping must be installed and admitted. The test function takes the maximum
  of two scalar Stream gradients, 0.2 and 0.4, and writes 0.4 in the Region.
  It is a fixture for the input and storage contract. The proposed
  `BaseflowWaterVolume` still needs its scientific definition and an appropriate
  allocation model. Nothing here declares it, changes IMOD or turns whole-basin
  volume into a spatially uniform field.

## Verification

Run the following JDK 21 checks from the Services root after compiling the
changed modules together. Direct invocation of the Surefire goal alone can
pick up older installed sibling jars.

```powershell
mvn -pl klab.services.runtime,klab.services.resources,klab.modeler -am test `
  "-Dsurefire.failIfNoSpecifiedTests=false" `
  "-Dtest=DistributedQuality*Test,DistributedProjectionHistoryTest,ClassificationPersistenceTest,MemberQuality*Test,ContextualRequestAdmissionTest,ObservationalContainment*Test,ContainedTierZeroAcceptanceTest,CollectiveSelection*Test,ModeledMembershipCountTest,ValueResultCacheTest"
```

| Check | What it exercises |
| --- | --- |
| `DistributedQualityPlanningTest`, `ContainedTierZeroAcceptanceTest` | Direct precedence, absent mapper, plan transport, changed context and revision, saved port identity |
| `CollectiveSelectionSubmissionScopeTest` | Public geometry-only submission, one direct provider miss, discovery over a persisted unclassified Region, one audited classifier invocation and a native measurement with the selected Region's parent ID checked after commit |
| `MemberQualityResolutionTest`, `DistributedQualityViewTest` | Actual member keys, measured units, geometry-only support, selected IDs, boundary contact, pagination and stale or missing inputs |
| `MemberQualityParentPipelineTest` | Saved explicit consumer, serialized actuator, native storage and actual mapped output. Catalog, semantic and graph boundaries are controlled. |
| `DistributedQualityDependenciesTest`, `ModeledMembershipCountTest`, `ValueResultCacheTest` | Subscription costs, changed and retired dependencies, rollback, stale plans, cache reuse and modeled membership dispatch |
| `DistributedQualityCostTest` | Fixed 13-member base selection, repeated twice per trial. See [measurements](RESOLUTION_PROFILING.md#distributed-quality-checks). |
| `DistributedProjectionHistoryTest` | Initialized projection, three native changes across a Neo4j shutdown and reopen, historical reads, persisted scheduler dependencies and stale mapping refusal |

The IMOD probe verifies declarations, strategy selection and admission. For
classification, the test uses the installed core test function with a live
test permit. An arbitrary classifier without evidence of its semantic
dependencies cannot certify an exhaustive selection.

The embedded history test drives explicit temporal transactions on controlled
members. It uses the real scheduler dependency closure, compiled mapper,
Neo4j graph and storage. The maximum moves from 0.4 to 0.7 and back to 0.4.
After a full database shutdown it opens a fresh twin, reads the old slices
and updates the maximum to 0.9. The expected cost is four total mapper
invocations and five dependency edges. A changed source revision forces
replanning before another write.

The [VXII staging cases](../tools/validation/vxii-distributed/README.md)
exercise synthetic measurements through Runtime. Both monthly cases check
the quality ID, measurement count, twelve consecutive commits and their
values. One runs on an already observed grid. The other supplies geometry
without an observer. Both wait for causal work to finish before the test
context closes. The embedded history test covers changes through the
projection itself. A scientific hydrology model still needs independent
validation of its allocation rule.

For an affected process input, a miss in the ordinary dependency query
asks the owning Runtime to check the native receipt at registration.
The scheduled reference carries the original source revision. A stale
or absent receipt cannot certify a reference. A fully covered measurement
on the same time interval preserves an existing perceived grid. Extending
the observer's support still invalidates earlier receipts. Resubmit a
distributed request after such a change to obtain current pairs.

The separate restart probe keeps Runtime, the owning context, Resolver
and Reasoner alive. It restarts Resources only and waits for an accepted
replacement generation. The original snapshots remain readable. Fresh
discovery and the mapped output must satisfy current evidence, and a
second unchanged request must reuse the newly verified field.
