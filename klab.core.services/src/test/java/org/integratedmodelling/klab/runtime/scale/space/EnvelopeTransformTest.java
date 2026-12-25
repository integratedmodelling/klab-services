package org.integratedmodelling.klab.runtime.scale.space;

import static org.junit.jupiter.api.Assertions.*;

import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.junit.jupiter.api.Test;

class EnvelopeTransformTest {
  @Test void wcsAuthorityUriAndShortCodeGiveTheSameEastingAndNorthing() {
    var latLon = new ProjectionImpl("EPSG:4326");
    var greece = EnvelopeImpl.create(21.268388, 21.910626, 38.793643, 39.040009, latLon);
    assertSame(greece, greece.transform(latLon, false));
    assertThrows(KlabValidationException.class, () -> greece.transform(null, true));

    // The WCS 2 description uses a north-first CRS URI. k.LAB envelopes always use x and y.
    var uri = new ProjectionImpl("http://www.opengis.net/def/crs/EPSG/0/3035");
    var projected = greece.transform(uri, true);
    var shortCode = greece.transform(new ProjectionImpl("EPSG:3035"), true);
    assertEquals("EPSG:3035", projected.getProjection().getCode());
    assertEquals(5298597, projected.getMinX(), 2);
    assertEquals(5357654, projected.getMaxX(), 2);
    assertEquals(1817938, projected.getMinY(), 2);
    assertEquals(1853395, projected.getMaxY(), 2);
    assertArrayEquals(shortCode.getCenterCoordinates(), projected.getCenterCoordinates(), 1e-5);

    var declared = EnvelopeImpl.create(projected.getMinX(), projected.getMaxX(),
        projected.getMinY(), projected.getMaxY(), uri);
    var roundTrip = declared.transform(latLon, true);
    assertTrue(roundTrip.getMinX() <= greece.getMinX() && roundTrip.getMaxX() >= greece.getMaxX());
    assertTrue(roundTrip.getMinY() <= greece.getMinY() && roundTrip.getMaxY() >= greece.getMaxY());
    assertTrue(roundTrip.getWidth() < 1 && roundTrip.getHeight() < 1);
    assertEquals(21.268388, greece.getMinX());
  }
}
