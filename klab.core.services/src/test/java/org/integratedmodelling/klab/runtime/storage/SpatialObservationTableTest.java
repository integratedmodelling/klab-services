package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.klab.api.data.Data.FillCurve;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult.Status;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.lang.kim.KimSymbolDefinition;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.UnitService;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.table.ObservationTableProcessor;
import org.integratedmodelling.klab.runtime.table.ObservationTableProcessor.Cohort;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SpatialObservationTableTest {
  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  @Test void reducesFractionalMembershipAndNestedBandsInOneScan() throws Exception {
    var def = definition(example());
    var west = zone(11, "West", "POLYGON ((0 0,1.5 0,1.5 1,1 1,1 2,0 2,0 0))");
    var east = zone(12, "East", "POLYGON ((1.5 0,2 0,2 2,1 2,1 1,1.5 1,1.5 0))");
    var visits = new AtomicInteger();
    try (var fixture = grid(2, 2)) {
      var source = bind(fixture, def);
      var storage = spy(fixture.storage);
      when(fixture.scope.getDigitalTwin().getStorageManager().getStorage(source)).thenReturn(storage);
      ObservationTableExecutionTest.overwrite(fixture, 400, 500, 1500, Double.NaN);
      var cohort = new Cohort(east, List.of(12L), List.of(east, west));
      var processor = ObservationTableProcessor.prepare(def.getUrn(), fixture.scope);
      var result = processor.compute(List.of(source, east), fixture.scope, () -> false, 5,
          (port, observable, grid) -> {
            assertEquals(1, port);
            assertSame(source, grid);
            visits.incrementAndGet();
            return cohort;
          });
      assertEquals(1, visits.get());
      assertEquals(4, result.locations());
      assertEquals(3, result.validLocations());
      assertTrue(result.inputs().get(1).revision().startsWith("cohort-v1:"));
      assertEquals(List.of("region/11", "region/12", "region/all"),
          result.root().rows().stream().map(row -> row.key()).toList());
      var cells = result.root().cells();
      double lower = area(0, 1, 1) / 10_000;
      double upper = area(1, 2, 1) / 10_000;
      assertEquals(1.5 * lower + upper, cells.get(0).scalar().realValue(), 1e-6);
      assertEquals((1150 * lower + 500 * upper) / (1.5 * lower + upper),
          cells.get(1).scalar().realValue(), 1e-8);
      assertEquals(0.5 * lower + upper, cells.get(3).scalar().realValue(), 1e-6);
      assertEquals(1500, cells.get(4).scalar().realValue(), 1e-8);
      assertEquals(2 * lower + 2 * upper, cells.get(6).scalar().realValue(), 1e-6);
      assertEquals(5, cells.get(0).scalar().eligible() + cells.get(3).scalar().eligible());
      assertEquals(4, cells.get(1).scalar().valid() + cells.get(4).scalar().valid());
      var detail = cells.get(5).table().cells();
      assertEquals(Status.EMPTY, detail.get(0).scalar().status());
      assertEquals(0.5 * lower, detail.get(4).scalar().realValue(), 1e-6);
      assertEquals(100.0, detail.get(5).scalar().realValue(), 1e-8);
      assertTrue(org.integratedmodelling.klab.runtime.table.ObservationTableText.csv(result).contains("region~112"));
      verify(storage).open(any());
      var moved = zone(12, "East", "POLYGON ((1.5 0,2 0,2 1,1.5 1,1.5 0))");
      var corrected = processor.compute(List.of(source, east), fixture.scope, () -> false, 5,
          (port, observable, grid) -> new Cohort(east, List.of(12L), List.of(west, moved)));
      assertNotEquals(result.inputs().get(1).revision(), corrected.inputs().get(1).revision());
      assertEquals(0.5 * lower, corrected.root().cells().get(3).scalar().realValue(), 1e-6);
      assertEquals(0.5 * lower + upper, cells.get(3).scalar().realValue(), 1e-6);
    }
  }

  @Test void unionsOverlapsAndKeepsOutsideAndChildIntersectionsDistinct() throws Exception {
    var west = zone(11, "Zone", "POLYGON ((0 0,0.75 0,0.75 1,0 1,0 0))");
    var east = zone(12, "Zone", "POLYGON ((0.25 0,0.9 0,0.9 1,0.25 1,0.25 0))");
    var result = areaTable("fraction", "all", List.of(west, east));
    var root = result.root();
    double cell = area(0, 1, 1);
    assertTrue(root.rows().getFirst().nonAdditive());
    assertEquals(root.rows().get(0).title(), root.rows().get(1).title());
    assertNotEquals(root.rows().get(0).key(), root.rows().get(1).key());
    assertEquals(0.75 * cell, root.cells().get(0).scalar().realValue(), 1e-4);
    assertEquals(0.65 * cell, root.cells().get(2).scalar().realValue(), 1e-4);
    assertEquals(0.10 * cell, root.cells().get(4).scalar().realValue(), 1e-4);
    assertEquals(cell, root.cells().get(6).scalar().realValue(), 1e-4);
    var westDetail = root.cells().get(1).table().cells();
    assertEquals(0.50 * cell, westDetail.get(1).scalar().realValue(), 1e-4);
    assertEquals(Status.EMPTY, westDetail.get(2).scalar().status());
    assertThrows(IllegalArgumentException.class, () -> areaTable("centre", "error", List.of(west, east)));
    assertThrows(IllegalArgumentException.class, () -> areaTable("fraction", "error", List.of(west, east)));

    var noMembers = areaTable("fraction", "error", List.of()).root();
    assertEquals("Outside", noMembers.rows().getFirst().title());
    assertEquals(cell, noMembers.cells().getFirst().scalar().realValue(), 1e-4);
  }

  @Test void usesTheLowestStableIdForACentreOnASharedBoundary() throws Exception {
    var west = zone(11, "West", "POLYGON ((0 0,0.5 0,0.5 1,0 1,0 0))");
    var east = zone(12, "East", "POLYGON ((0.5 0,1 0,1 1,0.5 1,0.5 0))");
    var root = areaTable("centre", "error", List.of(east, west)).root();
    assertEquals(area(0, 1, 1), root.cells().get(0).scalar().realValue(), 1e-4);
    assertEquals(Status.EMPTY, root.cells().get(2).scalar().status());
    assertEquals(Status.EMPTY, root.cells().get(4).scalar().status());
    var fractional = areaTable("fraction", "error", List.of(east, west)).root();
    assertEquals(Status.EMPTY, fractional.cells().get(1).table().cells().get(1).scalar().status());
  }

  @Test void handlesWrappedAndPolarFootprintsAndPolygonHoles() throws Exception {
    var east = zone(11, "East", "POLYGON ((179 89,180 89,180 90,179 90,179 89))");
    var west = zone(12, "West", "POLYGON ((-180 89,-179 89,-179 90,-180 90,-180 89))");
    var grid = ConformantScanTest.grid(1, 1, 179, 181, 89, 91)
        .replace("]}", "],world=[-180 180 -90 90]}");
    var root = areaTable("fraction", "error", List.of(east, west), grid).root();
    double part = area(89, 90, 1);
    assertEquals(part, root.cells().get(0).scalar().realValue(), 1e-4);
    assertEquals(part, root.cells().get(2).scalar().realValue(), 1e-4);
    assertEquals(Status.EMPTY, root.cells().get(4).scalar().status());
    assertEquals(2 * part, root.cells().get(6).scalar().realValue(), 1e-4);
    var centred = areaTable("centre", "error", List.of(east, west), grid).root();
    assertEquals(2 * part, centred.cells().get(0).scalar().realValue(), 1e-4);
    assertEquals(Status.EMPTY, centred.cells().get(2).scalar().status());

    var holed = zone(31, "Ring", "POLYGON ((0 0,1 0,1 1,0 1,0 0),"
        + "(0.25 0.25,0.25 0.75,0.75 0.75,0.75 0.25,0.25 0.25))");
    var cut = areaTable("fraction", "error", List.of(holed)).root();
    assertEquals(area(0.25, 0.75, 0.5), cut.cells().get(2).scalar().realValue(), 1e-4);
    assertEquals(area(0, 1, 1) - area(0.25, 0.75, 0.5), cut.cells().get(0).scalar().realValue(), 1e-4);
  }

  private static org.integratedmodelling.klab.api.data.table.ObservationTableResult areaTable(
      String membership, String overlap, List<Observation> zones) throws Exception {
    return areaTable(membership, overlap, zones, ConformantScanTest.grid(1, 1, 0, 1, 0, 1));
  }

  private static org.integratedmodelling.klab.api.data.table.ObservationTableResult areaTable(
      String membership, String overlap, List<Observation> zones, String geometry) throws Exception {
    var def = definition("""
        namespace reports.area;
        define table regional_area as {
          version: 1
          inputs: { height: {{ geography:Elevation in m }}, regions: {{ each earth:Region }} }
          support: "height"
          dimensions: { region: { objects: "regions", membership: "%s", overlap: "%s", outside: "bucket" } }
          measures: { a: { op: "area" } }
          rows: ("region") totals: ("rows")
          cells: ({ id: "area", value: "a" }, { id: "detail", table: {
            columns: ("region")
            cells: ({ id: "area", value: "a" })
          } })
        };
        """.formatted(membership, overlap));
    try (var fixture = new ConformantScanTest.Fixture(1, Storage.Type.DOUBLE, FillCurve.D2_XY, geometry)) {
      var source = bind(fixture, def);
      ObservationTableExecutionTest.overwrite(fixture, Double.NaN);
      var producer = zone(21, "Cohort", "POLYGON ((0 0,1 0,1 1,0 1,0 0))");
      return ObservationTableProcessor.prepare(def.getUrn(), fixture.scope)
          .compute(List.of(source, producer), fixture.scope, () -> false, 5,
              (port, observable, grid) -> new Cohort(producer, List.of(21L), zones));
    }
  }

  private static String example() throws Exception {
    try (var stream = SpatialObservationTableTest.class.getResourceAsStream("/tables/regional_terrain.kim")) {
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static KimSymbolDefinition definition(String source) throws Exception {
    return ObservationTableExecutionTest.definition(source, Map.of("earth:Region", SemanticSyntax.Type.SUBJECT));
  }

  private static ConformantScanTest.Fixture grid(int width, int height) {
    return new ConformantScanTest.Fixture(1, Storage.Type.DOUBLE, FillCurve.D2_XY,
        ConformantScanTest.grid(width, height, 0, width, 0, height));
  }

  private static ObservationImpl bind(ConformantScanTest.Fixture fixture, KimSymbolDefinition definition) {
    var source = ObservationTableExecutionTest.bind(fixture, definition, fixture.storage);
    ((org.integratedmodelling.common.knowledge.ObservableImpl) source.getObservable()).setUnit(
        ServiceConfiguration.INSTANCE.getService(UnitService.class).getUnit("m"));
    var required = mock(Observable.class, RETURNS_DEEP_STUBS);
    when(required.is(SemanticType.SUBJECT)).thenReturn(true);
    when(required.getSemantics().isCollective()).thenReturn(true);
    when(required.getUrn()).thenReturn("each earth:Region");
    var reasoner = fixture.scope.getService(Reasoner.class);
    when(reasoner.declareObservable(any())).thenAnswer(call -> ((KimObservable) call.getArgument(0))
        .getUrn().contains("Region") ? required : source.getObservable());
    return source;
  }

  private static Observation zone(long id, String label, String polygon) {
    var member = new ObservationImpl();
    member.setId(id);
    member.setUrn("test:region:" + id);
    member.setName(label);
    member.setGeometry(Geometry.create("S2{proj=EPSG:4326,shape=EPSG:4326 " + polygon.replace(",", "&comma;") + "}"));
    return member;
  }

  private static double area(double south, double north, double width) {
    double radius = 6_371_007.1809;
    return radius * radius * Math.toRadians(width)
        * (Math.sin(Math.toRadians(north)) - Math.sin(Math.toRadians(south)));
  }
}
