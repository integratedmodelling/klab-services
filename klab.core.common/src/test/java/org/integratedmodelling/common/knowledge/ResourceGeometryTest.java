package org.integratedmodelling.common.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.services.ResourcesService.ResourceFootprint;
import org.junit.jupiter.api.Test;

class ResourceGeometryTest {
  @Test void openGridRoundTripsWithoutCountingUnboundedSteps() {
    var spatial = Geometry.create("S2(30,20){bbox=[-4 -1 39 42],proj=EPSG:4326}");
    for (var unit : java.util.List.of(Time.Resolution.Type.MONTH, Time.Resolution.Type.DAY))
      for (var policy : ResourceGeometry.Policy.values()) {
        var edit = new ResourceGeometry.Timeline(0L, null, Time.Type.GRID, unit, 1d, policy);
        var open = ResourceGeometry.updateTime(spatial, edit);
        assertFalse(open.encode().contains("tend="));
        assertEquals(Geometry.UNDEFINED, open.dimension(Geometry.Dimension.Type.TIME).size());
        assertEquals(edit, ResourceGeometry.timeline(Geometry.create(open.encode())));
        assertEquals(ResourceGeometry.footprint(spatial), ResourceGeometry.footprint(open));
        assertSame(open, ResourceGeometry.updateTime(open, edit));
        ResourceGeometry.validate(open);
      }
    var physical = new ResourceGeometry.Timeline(0L, null, Time.Type.PHYSICAL, null, null);
    assertEquals(physical, ResourceGeometry.timeline(ResourceGeometry.updateTime(spatial, physical)));
    for (String invalid : java.util.List.of("T1{ttype=grid,tunit=day}", "T1{ttype=grid,tstart=1}",
        "T1{ttype=grid,tstart=1,tunit=month,tscope=0.5}", "t1{ttype=physical,tstart=3,tend=2}"))
      assertThrows(IllegalArgumentException.class, () -> ResourceGeometry.validate(Geometry.create(invalid)));
    ResourceGeometry.validate(Geometry.create("t1{ttype=grid,tstart=1}"));
  }

  @Test void timeGridUsesItsStepAndPreservesTheSpatialExtent() {
    var original = Geometry.create("S2(30,20){bbox=[-4 -1 39 42],proj=EPSG:4326}");
    long start = Instant.parse("2026-01-01T06:00:00Z").toEpochMilli();
    long end = Instant.parse("2026-01-05T06:00:00Z").toEpochMilli();
    var time = new ResourceGeometry.Timeline(start, end, Time.Type.GRID, Time.Resolution.Type.DAY, 2.0);
    var updated = ResourceGeometry.updateTime(original, time);
    assertEquals(time, ResourceGeometry.timeline(updated));
    assertEquals(3L, updated.dimension(Geometry.Dimension.Type.TIME).size());
    assertEquals(new ResourceFootprint(-4, 39, -1, 42, true, 30L, 20L),
        ResourceGeometry.footprint(updated));
    assertSame(updated, ResourceGeometry.updateTime(updated, time));
  }

  @Test void readsLegacyPeriodAndBuildsATimeOnlyGeometry() {
    var period = Geometry.create("t1(1){period=[500 1500],ttype=physical,tunit=second,tscope=1}");
    var time = ResourceGeometry.timeline(period);
    assertEquals(500L, time.start());
    assertEquals(1500L, time.end());
    assertEquals(time, ResourceGeometry.timeline(ResourceGeometry.updateTime(Geometry.UNIVERSAL, time)));
    assertNull(ResourceGeometry.footprint(period));
    assertThrows(IllegalArgumentException.class, () -> ResourceGeometry.updateTime(period,
        new ResourceGeometry.Timeline(1500L, 500L, Time.Type.GRID, Time.Resolution.Type.SECOND, 1.0)));
  }

  @Test void parsesLegacyGridUnitsWithoutServiceConfiguration() {
    var geometry = Geometry.create("T1(3){tstart=0,tend=345600000,ttype=grid,tgrid=2.day}");
    var time = ResourceGeometry.timeline(geometry);
    assertEquals(Time.Resolution.Type.DAY, time.unit());
    assertEquals(2.0, time.step());
    var projected = Geometry.create("S2{bbox=[0 1000 0 1000],proj=EPSG:3857}");
    assertNull(ResourceGeometry.footprint(projected));
    assertTrue(ResourceGeometry.hasEncodedFootprint(projected));
  }

  @Test void previewsLegacyCopernicusBoundsInWestSouthEastNorthOrder() {
    var geometry = Geometry.create("t1{tstart=1577836800000,ttype=grid}"
        + "s2{bbox=[-179.9999999 -60.0 179.9999999 84.0],proj=EPSG:4326}");
    var encoding = geometry.encode();

    assertEquals(new ResourceFootprint(-179.9999999, -60, 179.9999999, 84, false, null, null),
        ResourceGeometry.footprint(geometry));
    assertEquals(encoding, geometry.encode());
  }

  @Test void geographicPreviewPrefersNativeBoundsWhenBothOrdersArePossible() {
    var geometry = Geometry.create("s2{bbox=[-10 -1 4 25],proj=EPSG:4326}");
    assertEquals(new ResourceFootprint(-10, 4, -1, 25, false, null, null),
        ResourceGeometry.footprint(geometry));
    assertNull(ResourceGeometry.footprint(
        Geometry.create("s2{bbox=[-10 10 -95 95],proj=EPSG:4326}")));
  }

  @Test void previewsAMosevGridWhoseLongitudeSpanExceedsAFullTurn() {
    var geometry = Geometry.create(
        "τ1{tend=1072915200000,tstart=1041379200000,ttype=logical}"
            + "S2(122029,44065){bbox=[-179.99999999945132 180.00075446754116 -59.99912519143105 69.99999999370779],proj=EPSG:4326}");
    var encoding = geometry.encode();

    assertEquals(new ResourceFootprint(
        -180, -59.99912519143105, 180, 69.99999999370779, true, 122029L, 44065L),
        ResourceGeometry.footprint(geometry));
    assertEquals(encoding, geometry.encode());
  }
}
