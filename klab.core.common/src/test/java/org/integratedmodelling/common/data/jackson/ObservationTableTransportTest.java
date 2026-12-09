package org.integratedmodelling.common.data.jackson;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.integratedmodelling.klab.api.data.table.ObservationTableResult.Header;
import org.junit.jupiter.api.Test;

class ObservationTableTransportTest {
  @Test
  void preservesTheHeaderWireFormatAndReadsOlderPayloads() throws Exception {
    var mapper = JacksonConfiguration.newObjectMapper();
    var ordinary = new Header("band/0", "Low", "", false, 1, List.of());
    // The original wire format is the plain record without its new default-valued property.
    var legacyPayload = """
        {"key":"band/0","title":"Low","subtitle":"","total":false,"span":1,"children":[]}
        """.strip();
    assertEquals(legacyPayload, mapper.writeValueAsString(ordinary));
    assertEquals(ordinary, mapper.readValue(legacyPayload, Header.class));

    var overlapping = new Header("region/1", "West", "", false, 1, List.of(), true);
    var payload = mapper.writeValueAsString(overlapping);
    assertTrue(mapper.readTree(payload).get("nonAdditive").booleanValue());
    assertEquals(overlapping, mapper.readValue(payload, Header.class));
    assertEquals(overlapping, new ObjectMapper().readValue(payload, Header.class));
  }
}
