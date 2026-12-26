# Selecting CORINE values through LAND

For an accounting layer published as `type of land:LandCover`, request a shared classification in the same context. In a model with a dependency named `cover`, the clause can be written as follows.

```kim
observing type of land.dependencies:SealedSurface named cover
```

The observation retains CORINE identities on accepted cells. For example, a consumer can still distinguish continuous urban fabric (111) from discontinuous urban fabric (112). Other codes, unknown matches and missing input produce no data. Class absence in a returned map has no implication about physical absence on the ground.

Keep the producer's qualification. Adding `of earth:Location` to this request alone changes the key. A producer which explicitly declares that bearer is eligible for a request with the same bearer. The provider must have admitted the requested identity under its current RULES binding. ENTRY_ONLY, deferred hierarchies and unresolved identities do not open a general model lookup.

## How it works

1. The Reasoner adds the classification of an eligible rule's lexical root to the normal set of lookup keys. The full and candidate-limited searches use the same logic. Existing visibility, model admission, revision, context, ranking and coverage checks still apply. The model-to-request semantic distance retains its previous direction.
2. The Resolver limits broad producers for these requests to a single classified output with an executable final mapping. It binds the requested category to a private copy of that action. The original source, mapping revision and unrestricted model remain reusable.
3. Runtime verifies the transported category against the described type of the target. It resolves the mapping as usual, then calls `Reasoner.is(sourceValue, requestedIdentity)` once per distinct result identity during compilation. Two code keys can share one result. Filtering never falls through to a later rule or substitutes the requested identity for the native class. A lookup with dynamically computed result expressions cannot be used for this narrowing.
4. Keyed storage admits concrete, canonical authority terms at their own fully resolved identity. Other roots still need strict subclasses. The output's identity remains available for mapping, export and provenance.

The eligibility check does not examine a complete legend while ranking each model. A selected classification may contain no qualifying classes. It may also contain such classes outside the sampled area. Both cases produce an empty mask. Do not combine counts from overlapping requests as though they partition the input.

## Reproducing the CORINE check

Use a matched build of Reasoner, Resolver and Runtime with the Stage 8 LAND component, the five-catalog `imod` binding and the published aliases. Revalidate the worldview and model source. A configuration update alone will not upgrade an older service. The installed model must have access to the four accounting resources and their CODES mapping on `im.resources-main`.

* Run the existing `imp.data.land.eu.testsuite` for the general control. Run `imp.data.land.eu.shared` as a separate test. The latter uses `inspector.celltext` on a 100 m Lyon grid in 2018. It compares retained cells with the original canonical identities at the same offsets, checks nulls, and rechecks the input after both masks. The reference cells are CLC 142 at 100, 121 at 300 and 112 at 700, in D2_YX order. If the grid or provider edition changes, verify the controls first.
* For a full legend check, run `LandPilotAudit` in the LAND project with the published document. Use its independent `coverage.tsv` as an assertion fixture. [CorineClassificationChecks.java](CorineClassificationChecks.java) is a test helper in the Resolver package. Compile it on the Resolver test classpath. Call `CorineClassificationChecks.check(producer, scope, requests, coverage)` with the mapped accounting model, a single pinned ContextScope providing Reasoner and Resources, and the 48 unqualified requested observables keyed by short alias. The helper also accepts a recorded Resources projection if revision and worldview evidence match. It round-trips the calls and checks all official codes, their 44 alternate grid keys, and missing inputs. It does not host a service stack.
* [Discovery results](discovery.tsv) record the index and direct matching checks. [Selected classes](filters.tsv) record the accepted codes per request and counts for four bounded Lyon subsets. These expected outcomes are test evidence only. No production code reads them. The 2006 subset uses EPSG:3035 and a slightly larger enclosing box. Counts are not estimates of area change.

## Scope of verification

The candidate ran with an isolated accepted Reasoner, an in-memory Nitrite model index and the actual mapped `data.land.eu.corine.corine_accounting-categorizer`. The external CODES projection and small native WCS clips were replayed locally. A fresh authorized read of the remote revision and four sample counts agreed with the inputs. The tests cover the index, semantic matching, service-call transport and value execution. They do not measure arbitration between multiple competing producers or a deployed end-to-end stack.

All 48 bare requests and the general control found the producer. Both deliberately mismatched location requests were refused. There were 89 matches in 2,112 class/request checks. Five requests had no supplier in this edition of CORINE. Of 647,952 cell/request comparisons, 29,759 retained a native identity and 618,193 returned no data. All matched the independently measured LAND grid.

| Request | Accepted CORINE codes | 2018 cells out of 2,914 |
| --- | --- | ---: |
| ArtificialSurface | 111, 112, 121, 123, 124 | 2,453 |
| SealedSurface | 111, 112 | 1,719 |
| RecreationSite | 142 | 129 |
| WaterChannel | 511, 522 | 177 |
| Trees | 311, 312, 313 | 0 |
| WasteAccumulation | 132 | 0 |

For example, Trees has valid CORINE suppliers outside the window. DenseTallTrees has no supplier anywhere in this legend. MaterialCut admits 131. WasteAccumulation excludes 131 and admits 132.

The generated scalar reader ran six cases, each with 88 legend keys followed by the 2,914 cells for 2018. It kept the original identities in every accepted case. The [validation record](validation.json) includes the source revisions, checksums, counts and timing samples.

On the existing installation the companion project test read three distinct source values and then failed the SealedSurface viability assertion. The observation was empty and carried errors. This is the deployment control. Re-run the project test after upgrading the matched services to verify the complete installed pipeline.

## Work counts

The previously measured Stage 8 index admitted none of the five shared bare dependencies it tested against this producer. All five are now eligible. A repeated cold/warm check of 39 discovery calls over two forms required two authority-root checks in total. The candidate gate performs at most one described-type call for the candidate set. The selected mapping performs one more when bound and one when its target is verified. For 88 source keys the unrestricted table needed 44 resolutions and zero extra membership checks. A restricted table needed the same 44 resolutions plus 44 membership checks, with zero semantic calls during the 13,499-cell scan.

In a local run with one warm-up and five measured runs the median time for 51 index lookups was 40.86 ms. Median unfiltered and ArtificialSurface scan times were 4.44 and 4.10 ms. The corresponding table compilation medians were 0.305 and 59.30 ms. These are diagnostic timings on a shared developer machine. They exclude network transport. The fixed 13-member and full VXII comparisons require matching deployed distributions and were not performed.
