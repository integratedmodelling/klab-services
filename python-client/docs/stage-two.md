# Stage 2 scientific qualification

**Python read every USGS elevation correctly once Resources could retrieve the registered raster.** On the unchanged `develop/202612051034` distribution the DEM stopped at resolution. On both configurations the constant observation reported metres and its GeoTIFF omitted the band unit. On the patched configuration the two control exports also omitted NoData metadata. Applications that need a verified missing-cell mask can use native point reads for the qualified cases.

## What ran

The runs used the four local services, service IDs and worldview recorded in [stage 1](stage-one.md). All model namespaces were served by **`klab.staging.vxii`**, the Java harness project. The installed service did not have the historical USGS project. Python authenticated with the local ENGINE certificate through its hub and used the selected local services. Each case created a disposable session and twin. The source rasters and model namespaces were retained locally for repeat runs.

| Configuration | Evidence |
|---|---|
| Original distribution, all four services | Literal elevation resolved. Registering each of the three resource URNs succeeded, but fetching by full URN returned no asset. The DEM and both control-band jobs failed with empty dataflows. A null scanner cannot be diagnosed from those jobs. |
| Same distribution with a Resources-only patch | Full URN retrieval, DEM resolution, raster contextualization and both control-band observations succeeded. The historical null-scanner failure did not recur on this path. Reasoner, Resolver and Runtime ran their original binaries throughout. |
| Patch identity | Original Resources API JAR SHA-256 `7d6f274d2711d649252d7cbafa948bab84b8ade693410d49b622971d10549bde`. The two compiled `Urn` classes were loaded ahead of it from JAR `eecf984cb3beeb65e020ea11bfdd6358894704ffbad38ce2897d5746b6689af3`. Both geospatial plugin JARs had SHA-256 `f06dc763458d47a93c8a4232d893cbe8568f58bd5ca7e9f3a762af1145d7de93`. |
| Python | Python 3.12, installed `klab-python-client 0.1.0` wheel SHA-256 `cec0abce0490c633ccfb44924029d86a793cf51e87abadc145e6aa2518330426`. |

`Urn.removeParameters` truncated the catalog key at its first colon. The fix removes the fragment beginning at `#` and preserves all colon-separated fields, including a version. `applyParameters` now separates successive parameters with `&`. Each catalog retrieval still performs one lookup. No service request or model-port traversal was added. [URN implementation](../../klab.core.api/src/main/java/org/integratedmodelling/klab/api/knowledge/Urn.java) · [Regression test](../../klab.core.api/src/test/java/org/integratedmodelling/klab/api/knowledge/UrnParametersTest.java)

## Source comparisons

The DEM oracle was the **USGS 3DEP 1 arc-second historical n38w080 tile, 2021-12-29**, SHA-256 `026ec5429ddb1197b46247dd97832e2abe246be112e7133f4fce5029fea50de5`. The 20 × 20 window begins at zero-based source row 700, column 3240. Rasterio read the values and affine transform directly from the 3,612 × 3,612 EPSG:4269 tile. All 400 samples and the transform also matched the historical crop, SHA-256 `2c9fcd0748b9ef3d8c036a59af5c1419a826ba14262a3a80d089b1d59023fb26`. The staged crop carries the parent CRS and publisher's elevation unit, metres. The original tile lacked a GDAL band unit. No interpolation or vertical conversion was applied. [Source GeoTIFF](https://prd-tnm.s3.amazonaws.com/StagedProducts/Elevation/1/TIFF/historical/n38w080/USGS_1_n38w080_20211229.tif) · [USGS elevation product description](https://www.usgs.gov/faqs/what-types-elevation-datasets-are-available-what-formats-do-they-come-and-where-can-i-download) · [Historical DEM report](https://github.com/integratedmodelling/klab-services/blob/a36784562a81baf7775250fb409045f33df3383c/notes/python-roadmap-execution/MODELER_REAL_DEM_REMEDIATION_REPORT.md)

| Case on patched Resources | Bounded Python point reads | Native GeoTIFF opened independently with Rasterio |
|---|---|---|
| 20 × 20 USGS elevation | 400/400 exact, 533.1734619140625–764.7381591796875 m. No missing cells in the source window. | CRS, affine, dimensions, mask and all 400 elevations matched. Band unit absent. |
| 5 × 4 historical constant grid | 20/20 equal to 123.25 m, also on the original distribution. | Grid, mask and all 20 values matched. Band unit absent on both builds. |
| 5 × 4 control, first band | 18 valid cells and two `None` at source row/column (0, 3) and (2, 1). Included valid 0, −3.25, 0.125 and 1,000,000.5 m. | All 18 valid samples matched. The two missing cells contained floating-point NaN. No GDAL NoData value or mask identified them. Rasterio counted 20 valid cells. Band unit absent. |
| Same file, second band | All 18 valid cells equaled the first band's value plus 100 m. Both missing positions matched. | Both missing positions again held unmarked NaN. All 18 valid samples matched. Band unit absent. |

The constant model and independent file use the historical 5 × 4 EPSG:3857 layout with 100 m cells. The historical export has SHA-256 `940b21aee3d6eaa7e70c7baef52d29d48d577398b0352ccb0e43347ca37ba2ce`. Its constant value cannot reveal coordinate-order mistakes. The asymmetric control and the real DEM check each position. Native `D2_XY` advances Y fastest from the south. The source comparison uses north-first raster rows. The two bands were registered separately against the same source file, with zero-based adapter bands 0 and 1. This covers explicit band selection and single-band export. [Historical GeoTIFF case](https://github.com/integratedmodelling/klab-services/blob/a36784562a81baf7775250fb409045f33df3383c/developer-tools/java-gap-governance/fixtures/native-geotiff-missing-unit.json)

## Request and byte budgets

Each raster point trial reads the full committed observation after one warm-up. Three timed trials had identical counts, body bytes and zero value differences. The SDK accepts up to 256 offsets per call and currently issues one native HTTP request per offset. Bytes below exclude headers, authentication, observation creation and cleanup.

| Case on patched Resources | Requests per trial | Sent / received body bytes | Warm median | Export requests / received bytes |
|---|---:|---:|---:|---:|
| USGS | 400 | 62,290 / 6,603 | 1.844 s | 2 / 529,174 |
| Constant | 20 | 3,090 / 120 | 0.141 s | 2 / 526,134 |
| Control band 1 | 20 | 3,090 / 82 | 0.172 s | 2 / 526,134 |
| Control band 2 | 20 | 3,090 / 104 | 0.093 s | 2 / 526,134 |

The unchanged build's constant workload used 20 requests and 3,090 / 120 body bytes, median 0.094 s. The same count and byte budget held on the patched run. Each export includes the Runtime capabilities read used to select the advertised exporter. Exporting a small grid can therefore transfer more bytes than reading its cells. Point reads and exports have different missing-value guarantees.

## Table, temporal, vector and categorical access

* **Native table.** A Java Engine attached to the Python-owned twin and submitted the Java harness's named table. Python read the committed table through the native Runtime job endpoint. The nested count equaled the grid's 20 locations, both input observations had revisions, and the impedance/resistance aliases referred to one input. For table observation 44080 the primary source was 44082 and the committed plan was 44083. Three warm reads each used four HTTP requests, five bytes sent and 3,812 bytes received. Median 0.531 s. Decoder regressions cover nested headers, exact 64-bit counts, malformed rectangles, context and plan evidence, and all three missing statuses. [Application API](api.md#read-a-native-observation-table)
* **Temporal.** The daily grid covered 2020-01-01 through 2020-01-03 UTC. Initialization plus two transitions produced a time dimension of size three. Both explicitly selected days returned all 20 expected values through point reads and export. Each point trial used 20 requests and 4,150 / 120 body bytes. The three-run medians were 0.125 s and 0.110 s. Both exports lacked the metre unit. A constant source cannot detect an exporter silently selecting the same day twice.
* **Vector.** The Runtime exported the staged observation's 500 × 400 m EPSG:3857 footprint as one GeoJSON polygon. Its closed boundary matched the independently transformed source corners to six decimal places in longitude and latitude. This qualifies polygon export. A source vector layer with features, attributes and missing attributes still needs a separate round trip.
* **Category.** The Java staging selection namespace generated classified regions. Python read the native unfiltered count and matched it against individual graph member IDs. In one twin all 20 cells returned eight and the source contained eight members. The terrestrial count was one. Re-reading that source and checking its distinct classified observables with the Reasoner found zero terrestrial members, and the filtered observation had no incoming observation dependency identifying its selected collection. The sources of the two counts could differ. A separate twin gave 12 total, two filtered, and one matching member in the inspected source. This remains an unreconciled selection result. Neither run establishes a raster code-to-label mapping.

## Remaining work to close stage 2

The original Resources launch configuration was restored after the comparison.
All four original service IDs reported operational. On fresh twins the original
build again failed all three catalog-backed raster cases. Its constant grid,
table and polygon passed the value and geometry checks. The table job used
4, 6 and 4 requests across the three trials as its poll count varied. The final
polygon check used two requests and 526,492 received body bytes per trial,
median 1.172 s. The restored category run returned two terrestrial members
versus one identified in the inspected 11-member source. The staged source
files were retained in local staging-project commit `771b01d`.
[Per-case observations, trial budgets and outcomes](stage-two-results.json)

1. **Ship and qualify the catalog fix.** Build a normal distribution containing the URN correction, restart it, and rerun full-URN retrieval and all four raster cases. Retain the unchanged-build result as the regression baseline.
2. **Preserve scientific metadata in the geospatial exporter.** Write the observable unit to the GeoTIFF band and declare an interoperable NoData value or validity mask. Require a standalone file reader to recover the unit, both missing positions and every valid value, including zero, without observation metadata.
3. **Strengthen slice and category provenance.** Supply a two-date staging source with different values and missing positions per date. Match each selected slice against its own source. Add an authored categorical codebook with a valid zero code, check all labels and masks, and expose the source member IDs behind a filtered result.
4. **Broaden application coverage.** Add a vector source with attributes, a multiband artifact that preserves band order and metadata in one export, and a Python entry point for submitting a named table. Keep the existing native table read as the interoperability check. Qualify a bounded multi-cell endpoint before making large remote scans a supported workflow.

## Reproduce from the repository root

Install the wheel with the `local` and `analysis` extras. Use the existing ENGINE certificate, its hub and the four local services. Set `KLAB_JAVA_CLASSPATH` to the distribution's Runtime directory followed by `/*` for the table case. Download the historical tile linked above and substitute its path below. Source preparation checks the original tile digest and reads the two archived fixtures from local Git revision `a36784562a`. Provisioning registers the named staging inputs and checks the source of each existing namespace.

```powershell
$fixtures = "$env:USERPROFILE/.klab/services/resources/workspaces/klab.staging.vxii/resources/python-parity"
python python-client/tests/live/stage_two_sources.py C:/data/USGS_1_n38w080_20211229.tif $fixtures
python python-client/tests/live/stage_two.py $fixtures --provision-only
python python-client/tests/live/stage_two.py $fixtures --report rasters.json
python python-client/tests/live/stage_two_views.py $fixtures --provision --report views.json
```

The runners emit per-case evidence, release the test scopes, and exit nonzero for unresolved comparisons. Preserve the JSON when repeating these tests on a different distribution. [Source preparation](../tests/live/stage_two_sources.py) · [Raster runner](../tests/live/stage_two.py) · [Table and view runner](../tests/live/stage_two_views.py)
