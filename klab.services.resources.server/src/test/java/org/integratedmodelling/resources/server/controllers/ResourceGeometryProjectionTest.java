package org.integratedmodelling.resources.server.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.integratedmodelling.klab.api.geometry.Geometry;
import org.junit.jupiter.api.Test;

class ResourceGeometryProjectionTest {
  @Test void transformsProjectedBoundsAndRetainsGridDimensions() {
    var geometry = Geometry.create("S2(30,20){bbox=[0 111319.49 0 111325.14],proj=EPSG:3857}");

    var footprint = ResourceCatalogController.projectFootprint(geometry);

    assertNotNull(footprint);
    assertEquals(0.0, footprint.west(), 0.00001);
    assertEquals(0.0, footprint.south(), 0.00001);
    assertEquals(1.0, footprint.east(), 0.00001);
    assertEquals(1.0, footprint.north(), 0.00001);
    assertTrue(footprint.grid());
    assertEquals(30L, footprint.columns());
    assertEquals(20L, footprint.rows());
  }
}
