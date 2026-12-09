package org.integratedmodelling.common.data.jackson;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.GridAlignment;
import org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl;
import org.junit.jupiter.api.Test;

class GridAlignmentTransportTest {

  @Test
  void resolvedGridSurvivesTwinConfigurationTransport() throws Exception {
    var configuration = (ConfigurationImpl) DigitalTwin.Configuration.builder().id("session.twin").build();
    var grid = new GridAlignment(1, "project.grid", "fingerprint", "EPSG:4326",
        1, 2, 0.01, 0.01, true, true, List.of(1.0, 2.0), List.of());
    configuration.setGridAlignment(grid);
    var mapper = JacksonConfiguration.newObjectMapper();

    var restored = mapper.readValue(mapper.writeValueAsBytes(configuration),
        DigitalTwin.Configuration.class);

    assertEquals(grid, restored.getGridAlignment());
  }
}
