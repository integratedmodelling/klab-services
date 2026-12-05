# Stage 2 scientific qualification

**Normal distribution `develop/202612051251` with geospatial component `98dc46e` passed the USGS and both control-band cases.** Python point reads and standalone GeoTIFFs agreed with the staging sources cell by cell. Rasterio recovered metres, the grid and the missing-cell mask directly from each file. [Component change](https://github.com/integratedmodelling/klab.component.geospatial/commit/98dc46e04f3d04d6a67a3915fe90ab52a2d69e2f) · [Before and after measurements](stage-two-results.json)

## Normal distribution and exporter qualification

On 5 December 2026 the Maven distribution reactor produced local distribution `202612051251` from services commit `b111e0ff9`. All four server JVMs ran their packaged product classpaths. Their shared API JAR had SHA-256 `61de5908b2e0272111050042b5122e6fc12a26c7bd91575eda5b04bc9aabe00f`. Resources retrieved the three complete catalog URNs in fresh sessions and the observations resolved with full coverage. The Reasoner, Resources, Resolver and Runtime retained the service IDs recorded in stage 1.

The first run used the previous geospatial component on the normal build. All point values matched. Its GeoTIFFs omitted the band unit and counted the two missing cells on each control band as valid. The second run changed only the installed component on Resources and Runtime. The qualified archive has SHA-256 `1ec0049a29e85b2acb7cc8f9710a596fc0513530fd04d384fe86d8d763290f5a`. The exporter writes the observable's unit to the GDAL band metadata and declares floating-point NaN as NoData in the TIFF directory. This adds metadata once per export and retains the existing single scanner pass.

| Staging case | Python point reads and standalone Rasterio read | Export warm median, before → after | File bytes, before → after |
|---|---|---:|---:|
| USGS DEM, EPSG:4269 | All 400 elevations and their positions matched, 533.1734619140625–764.7381591796875 m. All 400 cells valid. | 1.281 → 1.312 s | 3,620 → 3,731 |
| Constant, EPSG:3857 | All 20 cells equaled 123.25 m. | 1.187 → 1.125 s | 580 → 691 |
| Two-band control, first band | All 18 valid cells matched, including 0, −3.25, 0.125 and 1,000,000.5 m. Both missing cells were masked. | 1.141 → 1.328 s | 580 → 691 |
| Same control, second band | All 18 valid cells matched the first band plus 100 m. The same two positions were masked. | 1.157 → 1.218 s | 580 → 691 |

Both bands were selected separately. Rasterio's north-first mask identified zero-based (row, column) positions (0, 3) and (2, 1) on each. All four files retained the source CRS and affine transform. Each selected daily export of the constant grid also reported `m` and matched all 20 expected values.

The runner checked one warm-up and three timed exports and point-read trials per observation. Each export used two HTTP requests before and after the change, including the capabilities read. File size and received body bytes increased by exactly 111 bytes per export for the unit and NoData fields. Point reads still required one request per offset, with identical body-byte budgets on each build configuration. The complete observations, byte counts and timings are under `normal_distribution` in the [qualification data](stage-two-results.json).

## Earlier distribution and Resources-only comparison

The runs used the four local services, service IDs and worldview recorded in [stage 1](stage-one.md). All model namespaces were served by **`klab.staging.vxii`**, the Java harness project. The installed service did not have the historical USGS project. Python authenticated with the local ENGINE certificate through its hub and used the selected local services. Each case created a disposable session and twin. The source rasters and model namespaces were retained locally for repeat runs.

| Configuration | Evidence |
|---|---|
| Original distribution, all four services | Literal elevation resolved. Registering each of the three resource URNs succeeded, but fetching by full URN returned no asset. The DEM and both control-band jobs failed with empty dataflows. A null scanner cannot be diagnosed from those jobs. |
| Same distribution with a Resources-only patch | Full URN retrieval, DEM resolution, raster contextualization and both control-band observations succeeded. The historical null-scanner failure did not recur on this path. Reasoner, Resolver and Runtime ran their original binaries throughout. |
| Patch identity | Original Resources API JAR SHA-256 `7d6f274d2711d649252d7cbafa948bab84b8ade693410d49b622971d10549bde`. The two compiled `Urn` classes were loaded ahead of it from JAR `eecf984cb3beeb65e020ea11bfdd6358894704ffbad38ce2897d5746b6689af3`. Both geospatial plugin JARs had SHA-256 `f06dc763458d47a93c8a4232d893cbe8568f58bd5ca7e9f3a762af1145d7de93`. |
| Python | Python 3.12, installed `klab-python-client 0.1.0` wheel SHA-256 `cec0abce0490c633ccfb44924029d86a793cf51e87abadc145e6aa2518330426`. |

`Urn.removeParameters` truncated the catalog key at its first colon. The fix removes the fragment beginning at `#` and preserves all colon-separated fields, including a version. `applyParameters` now separates successive parameters with `&`. Each catalog retrieval still performs one lookup. No service request or model-port traversal was added. [URN implementation](../../klab.core.api/src/main/java/org/integratedmodelling/klab/api/knowledge/Urn.java) · [Regression test](../../klab.core.api/src/test/java/org/integratedmodelling/klab/api/knowledge/UrnParametersTest.java)

## Source inputs and results with the earlier exporter

The DEM oracle was the **USGS 3DEP 1 arc-second historical n38w080 tile, 2021-12-29**, SHA-256 `026ec5429ddb1197b46247dd97832e2abe246be112e7133f4fce5029fea50de5`. The 20 × 20 window begins at zero-based source row 700, column 3240. Rasterio read the values and affine transform directly from the 3,612 × 3,612 EPSG:4269 tile. All 400 samples and the transform also matched the historical crop, SHA-256 `2c9fcd0748b9ef3d8c036a59af5c1419a826ba14262a3a80d089b1d59023fb26`. The staged crop carries the parent CRS and publisher's elevation unit, metres. The original tile lacked a GDAL band unit. No interpolation or vertical conversion was applied. [Source GeoTIFF](https://prd-tnm.s3.amazonaws.com/StagedProducts/Elevation/1/TIFF/historical/n38w080/USGS_1_n38w080_20211229.tif) · [USGS elevation product description](https://www.usgs.gov/faqs/what-types-elevation-datasets-are-available-what-formats-do-they-come-and-where-can-i-download) · [Historical DEM report](https://github.com/integratedmodelling/klab-services/blob/a36784562a81baf7775250fb409045f33df3383c/notes/python-roadmap-execution/MODELER_REAL_DEM_REMEDIATION_REPORT.md)

| Case on patched Resources | Bounded Python point reads | Native GeoTIFF opened independently with Rasterio |
|---|---|---|
| 20 × 20 USGS elevation | 400/400 exact, 533.1734619140625–764.7381591796875 m. No missing cells in the source window. | CRS, affine, dimensions, mask and all 400 elevations matched. Band unit absent. |
| 5 × 4 historical constant grid | 20/20 equal to 123.25 m, also on the original distribution. | Grid, mask and all 20 values matched. Band unit absent on both builds. |
| 5 × 4 control, first band | 18 valid cells and two `None` at source row/column (0, 3) and (2, 1). Included valid 0, −3.25, 0.125 and 1,000,000.5 m. | All 18 valid samples matched. The two missing cells contained floating-point NaN. No GDAL NoData value or mask identified them. Rasterio counted 20 valid cells. Band unit absent. |
| Same file, second band | All 18 valid cells equaled the first band's value plus 100 m. Both missing positions matched. | Both missing positions again held unmarked NaN. All 18 valid samples matched. Band unit absent. |

The constant model and independent file use the historical 5 × 4 EPSG:3857 layout with 100 m cells. The historical export has SHA-256 `940b21aee3d6eaa7e70c7baef52d29d48d577398b0352ccb0e43347ca37ba2ce`. Its constant value cannot reveal coordinate-order mistakes. The asymmetric control and the real DEM check each position. Native `D2_XY` advances Y fastest from the south. The source comparison uses north-first raster rows. The two bands were registered separately against the same source file, with zero-based adapter bands 0 and 1. This covers explicit band selection and single-band export. [Historical GeoTIFF case](https://github.com/integratedmodelling/klab-services/blob/a36784562a81baf7775250fb409045f33df3383c/developer-tools/java-gap-governance/fixtures/native-geotiff-missing-unit.json)

## Earlier request and byte budgets

Each raster point trial reads the full committed observation after one warm-up. Three timed trials had identical counts, body bytes and zero value differences. The SDK accepts up to 256 offsets per call and currently issues one native HTTP request per offset. Bytes below exclude headers, authentication, observation creation and cleanup.

| Case on patched Resources | Requests per trial | Sent / received body bytes | Warm median | Export requests / received bytes |
|---|---:|---:|---:|---:|
| USGS | 400 | 62,290 / 6,603 | 1.844 s | 2 / 529,174 |
| Constant | 20 | 3,090 / 120 | 0.141 s | 2 / 526,134 |
| Control band 1 | 20 | 3,090 / 82 | 0.172 s | 2 / 526,134 |
| Control band 2 | 20 | 3,090 / 104 | 0.093 s | 2 / 526,134 |

The unchanged build's constant workload used 20 requests and 3,090 / 120 body bytes, median 0.094 s. The same count and byte budget held on the patched run. Each export includes the Runtime capabilities read used to select the advertised exporter. Exporting a small grid can therefore transfer more bytes than reading its cells. Point reads and exports have different missing-value guarantees.

## Table, temporal, vector and categorical access on the earlier build

* **Native table.** A Java Engine attached to the Python-owned twin and submitted the Java harness's named table. Python read the committed table through the native Runtime job endpoint. The nested count equaled the grid's 20 locations, both input observations had revisions, and the impedance/resistance aliases referred to one input. For table observation 44080 the primary source was 44082 and the committed plan was 44083. Three warm reads each used four HTTP requests, five bytes sent and 3,812 bytes received. Median 0.531 s. Decoder regressions cover nested headers, exact 64-bit counts, malformed rectangles, context and plan evidence, and all three missing statuses. [Application API](api.md#read-a-native-observation-table)
* **Temporal.** The daily grid covered 2020-01-01 through 2020-01-03 UTC. Initialization plus two transitions produced a time dimension of size three. Both explicitly selected days returned all 20 expected values through point reads and export. Each point trial used 20 requests and 4,150 / 120 body bytes. The three-run medians were 0.125 s and 0.110 s. Both exports lacked the metre unit. A constant source cannot detect an exporter silently selecting the same day twice.
* **Vector.** The Runtime exported the staged observation's 500 × 400 m EPSG:3857 footprint as one GeoJSON polygon. Its closed boundary matched the independently transformed source corners to six decimal places in longitude and latitude. This qualifies polygon export. A source vector layer with features, attributes and missing attributes still needs a separate round trip.
* **Category.** The Java staging selection namespace generated classified regions. Python read the native unfiltered count and matched it against individual graph member IDs. In one twin all 20 cells returned eight and the source contained eight members. The terrestrial count was one. Re-reading that source and checking its distinct classified observables with the Reasoner found zero terrestrial members, and the filtered observation had no incoming observation dependency identifying its selected collection. The sources of the two counts could differ. A separate twin gave 12 total, two filtered, and one matching member in the inspected source. This remains an unreconciled selection result. Neither run establishes a raster code-to-label mapping.

## Restoration after the earlier comparison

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

## Ordered bands and a changing source on the qualified build

On distribution `develop/202612051251`, the installed Python client produced one EPSG:3857 GeoTIFF with both staging bands in source order. Both 4 × 5 bands retained metres, the valid zero in the first band and all 18 valid cells per band. Values, grid and masks matched the source exactly. Native export still takes one observation per request. Python assembles the file locally. Each band used the same two requests and 526,245 response bytes as a standalone export. The pair took four requests, zero request-body bytes and 1,052,490 response bytes in each of three warm trials. Median wall time was 2.157 s.

The daily STAC inputs contained different values and different missing cells. Against the 1 and 2 January 2020 sources, separately bounded observations matched all 40 indexed values (including missing values), both file masks and both band units. Their combined output has date descriptions in chronological order. Zero-based missing (row, column) positions were (0, 3) and (2, 1) on the first day and (1, 3) and (3, 1) on the second.

A single observation covering both dates failed the same comparison. Selecting day one, day two and day one again returned the identical latest-valid mosaic for all three reads. All 20 cells appeared valid. The point-read mismatch counts were 18, 2 and 18. The adapter fetched both source TIFFs for the wide observation and only the appropriate TIFF for each bounded observation. Use one observation per date for this resource until the native path can store and select distinct transitions. [Per-cell comparison counts, source hashes and trials](stage-two-series.json)

## Remaining work to close stage 2

1. **Strengthen slice and category provenance.** Trace the wide observation from STAC time filtering through Runtime storage events. Commit distinct transitions and repeat the day-one/day-two/day-one comparison on the same observation. Add an authored categorical codebook with a valid zero code, check all labels and masks, and expose the source member IDs behind a filtered result.
2. **Broaden application coverage.** Add a vector source with attributes, a native single-request multiband export, and a Python entry point for submitting a named table. Keep the existing native table read as the interoperability check. Qualify a bounded multi-cell endpoint before making large remote scans a supported workflow.

## Reproduce from the repository root

The measured services build used `.\mvnw.cmd -o -pl klab.distribution -am -DskipTests "-Dmaven.install.skip=true" install`. The release and distribution plugins generated the normal products under `klab.distribution/target/distribution`. The skip flag avoids replacing Maven-cache JARs held by the previous service processes. In the matching geospatial checkout, `.\mvnw.cmd -o package` builds the component archive. Use the same archive on both Resources and Runtime.

Install the wheel with the `local` and `analysis` extras. Use the existing ENGINE certificate, its hub and the four local services. Set `KLAB_JAVA_CLASSPATH` to the distribution's Runtime directory followed by `/*` for the table case. Download the historical tile linked above and substitute its path below. Source preparation checks the original tile digest and reads the two archived fixtures from local Git revision `a36784562a`. Provisioning registers the named staging inputs and checks the source of each existing namespace.

```powershell
$fixtures = "$env:USERPROFILE/.klab/services/resources/workspaces/klab.staging.vxii/resources/python-parity"
python python-client/tests/live/stage_two_sources.py C:/data/USGS_1_n38w080_20211229.tif $fixtures
python python-client/tests/live/stage_two.py $fixtures --provision-only
python python-client/tests/live/stage_two.py $fixtures --report rasters.json
python python-client/tests/live/stage_two_views.py $fixtures --provision --report views.json
python python-client/tests/live/stage_two_series.py $fixtures ./series-results
```

The runners emit per-case evidence, release the test scopes, and exit nonzero for unresolved comparisons. Preserve the JSON when repeating these tests on a different distribution. [Source preparation](../tests/live/stage_two_sources.py) · [Raster runner](../tests/live/stage_two.py) · [Table and view runner](../tests/live/stage_two_views.py)
