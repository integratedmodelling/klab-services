package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.*;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.observation.scale.Scale;
import org.integratedmodelling.klab.api.lang.Quantity;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.scale.space.ShapeImpl;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ObserverUniversalGeometryTest {
  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  static Geometry monthlyGrid() {
    var definition = Geometry.builder().space()
        .shape("EPSG:3857 POLYGON ((200000 6000000,200000 6001000,200500 6001000,200500 6000000,200000 6000000))")
        .resolution("100 m").projection("EPSG:3857").build()
        .time().year(2014).step(Quantity.create("1.month")).build().build();
    return Geometry.forTransport(GeometryRepository.INSTANCE.scale(definition));
  }

  /** Same strict interior rectangles as NativeTestFixtures.fixed(members=3). */
  static Geometry member(Geometry support, int index) {
    var scale = GeometryRepository.INSTANCE.scale(support);
    var shape = ShapeImpl.create(200000 + 500 * (index + 0.1) / 3, 6000200,
        200000 + 500 * (index + 0.9) / 3, 6000800, scale.getSpace().getProjection());
    return Geometry.forTransport(scale.with(shape));
  }

  @Test void coveredMemberRetainsTheOriginalGrid() {
    var grid = monthlyGrid();
    assertEquals(50, GeometryRepository.INSTANCE.scale(grid).getSpace().size());
    var merged = KnowledgeGraphNeo4j.mergePerceivedGeometry(grid, member(grid, 0));
    assertEquals(grid.encode(), merged.encode());
  }

  @Test void coveredPhysicalYearRetainsTheMonthlyObservationGrid() {
    var grid = monthlyGrid();
    // Intersecting with the request during discovery yields a singleton physical interval.
    var physical = GeometryRepository.INSTANCE.getIntersection(grid, grid, Scale.class);
    var merged = KnowledgeGraphNeo4j.mergePerceivedGeometry(grid, member(physical, 2));
    assertEquals(grid.encode(), merged.encode());
  }

  @Test void repeatedObservationPreservesTheDeclaredGrid() {
    var grid = monthlyGrid();
    var merged = KnowledgeGraphNeo4j.mergePerceivedGeometry(grid, Geometry.create(grid.encode()));
    assertEquals(grid.encode(), merged.encode());
  }

  @Test void disjointMembersExpandPerceptionWithoutFillingTheGap() {
    var grid = monthlyGrid();
    var first = member(grid, 0);
    var third = member(grid, 2);
    var merged = KnowledgeGraphNeo4j.mergePerceivedGeometry(first, third);
    var shape = GeometryRepository.INSTANCE.scale(merged).getSpace().getGeometricShape();
    assertTrue(shape.contains(new double[] {200075, 6000500}));
    assertFalse(shape.contains(new double[] {200250, 6000500}));
    assertTrue(shape.contains(new double[] {200425, 6000500}));
    var middle = member(merged, 1);
    var expanded = KnowledgeGraphNeo4j.mergePerceivedGeometry(merged, middle);
    assertTrue(GeometryRepository.INSTANCE.scale(expanded).getSpace().getGeometricShape()
        .contains(new double[] {200250, 6000500}));
  }

  @Test void aWiderIncomingGridStillExpandsTheFootprint() {
    var grid = monthlyGrid();
    var first = member(grid, 0);
    var expanded = KnowledgeGraphNeo4j.mergePerceivedGeometry(first, grid);
    var shape = GeometryRepository.INSTANCE.scale(expanded).getSpace().getGeometricShape();
    assertTrue(shape.contains(new double[] {200010, 6000010}));
    assertTrue(shape.contains(new double[] {200490, 6000990}));
  }

  @Test void firstObservationReplacesUniversalPerceivedGeometry() {
    var observed = Geometry.create("S2(2,2)");
    var perceived = KnowledgeGraphNeo4j.mergePerceivedGeometry(Geometry.UNIVERSAL, observed);
    assertEquals(observed.encode(), perceived.encode());
    assertFalse(perceived.isUniversal());
    assertSame(perceived, KnowledgeGraphNeo4j.mergePerceivedGeometry(perceived, Geometry.UNIVERSAL));
  }
}
