package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import javax.imageio.ImageIO;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.view.modeler.visualization.ColorRamp;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class StoragePreviewTest {
  @BeforeAll
  static void configure() {
    ServiceConfiguration.injectInstantiators();
  }

  @Test
  void rendersCommittedValuesNorthUpAcrossShardsAndKeepsCoverageHolesTransparent() throws Exception {
    try (var fixture = new ConformantScanTest.Fixture(
        3, Storage.Type.DOUBLE, Data.FillCurve.D2_XInvY,
        SpatialCoverageTest.geometry(SpatialCoverageTest.HOLE))) {
      var observation = fixture.storage.temporalOwner();
      var preview = StoragePreview.render(observation, fixture.storage);
      assertNotNull(preview);
      assertArrayEquals(new double[] {0, 0, 5, 4}, preview.bounds(), 0.000001);
      var image = ImageIO.read(new ByteArrayInputStream(preview.png()));
      int right = image.getWidth() - 1;
      int bottom = image.getHeight() - 1;
      int northeast = image.getRGB(right, 0);
      int southwest = image.getRGB(0, bottom);
      var ramp = ColorRamp.fromObservation(observation);
      assertEquals(ramp.argb(403.25, 0.25, 403.25), northeast);
      assertEquals(ramp.argb(0.25, 0.25, 403.25), southwest);
      assertEquals(ramp.argb(3.25, 0.25, 403.25), image.getRGB(0, 0));
      assertEquals(0, image.getRGB(image.getWidth() / 2, image.getHeight() / 3) >>> 24);

      var samples = new long[9];
      for (int run = 0; run < 12; run++) {
        long start = System.nanoTime();
        assertNotNull(StoragePreview.render(observation, fixture.storage));
        if (run >= 3) samples[run - 3] = System.nanoTime() - start;
      }
      Arrays.sort(samples);
      System.out.printf("Quality preview warm median (5 x 4 grid, 3 shards, 9 runs): %.2f ms, %d PNG bytes%n",
          samples[4] / 1_000_000.0, preview.png().length);
    }
  }
}
