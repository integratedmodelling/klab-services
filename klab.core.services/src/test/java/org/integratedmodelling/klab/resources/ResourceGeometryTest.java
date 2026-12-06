package org.integratedmodelling.klab.resources;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.junit.jupiter.api.Test;

class ResourceGeometryTest {
  @Test void timeGridUsesItsStepAndPreservesTheSpatialExtent() {
    var original = Geometry.create("S2(30,20){bbox=[-4 -1 39 42],proj=EPSG:4326}");
    long start = Instant.parse("2026-01-01T06:00:00Z").toEpochMilli();
    long end = Instant.parse("2026-01-05T06:00:00Z").toEpochMilli();
    var time = new ResourceGeometry.Timeline(start, end, Time.Type.GRID, Time.Resolution.Type.DAY, 2.0);
    var updated = ResourceGeometry.updateTime(original, time);
    assertEquals(time, ResourceGeometry.timeline(updated));
    assertEquals(3L, updated.dimension(Geometry.Dimension.Type.TIME).size());
    assertEquals(new ResourceGeometry.Footprint(-4, 39, -1, 42, true, 30L, 20L),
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
}
