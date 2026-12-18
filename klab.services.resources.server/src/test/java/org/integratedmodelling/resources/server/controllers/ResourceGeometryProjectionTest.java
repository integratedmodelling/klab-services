package org.integratedmodelling.resources.server.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

import org.integratedmodelling.common.knowledge.ResourceGeometry;
import org.integratedmodelling.common.knowledge.GeometryRepository;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.resources.server.ResourcesServer;
import org.junit.jupiter.api.Test;

class ResourceGeometryProjectionTest {
  @Test void formAndRawPreviewAgreeAfterReload() {
    var controller = new ResourceCatalogController(mock(ResourcesServer.class));
    var principal = mock(EngineAuthorization.class);
    var user = mock(UserScope.class, RETURNS_DEEP_STUBS);
    when(principal.getScope()).thenReturn(user);
    when(user.getUser().getUsername()).thenReturn("editor");
    var time = new ResourceGeometry.Timeline(0L, null, Time.Type.GRID, Time.Resolution.Type.MONTH,
        1.0, ResourceGeometry.Policy.LOGICAL);
    var edited = controller.geometry(new ResourceCatalogController.GeometryRequest(
        "S2(30,20){bbox=[0 1 0 1],proj=EPSG:4326}", time), principal);
    var encoded = GeometryRepository.INSTANCE.get(edited.encoding(), Geometry.class).encode();
    var restored = controller.geometry(new ResourceCatalogController.GeometryRequest(encoded, null), principal);
    assertEquals(time, restored.time());
    assertEquals(30L, restored.space().columns());
    assertTrue(controller.geometry(new ResourceCatalogController.GeometryRequest("t1{time=0}", null), principal).locator());
    assertThrows(KlabIllegalArgumentException.class, () -> controller.geometry(
        new ResourceCatalogController.GeometryRequest("T1{ttype=grid,tstart=1,tend=1,tunit=day}", null), principal));
  }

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
