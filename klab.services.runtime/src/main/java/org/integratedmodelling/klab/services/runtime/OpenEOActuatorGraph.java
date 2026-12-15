package org.integratedmodelling.klab.services.runtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.util.Map;
import org.integratedmodelling.klab.api.documentation.OpenEOProcessGraph;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.services.runtime.Actuator;

/** Attach display metadata from the descriptor already selected by Runtime resource binding. */
public final class OpenEOActuatorGraph {
  private static final ObjectReader GRAPH_READER = new ObjectMapper().readerFor(Map.class);

  private OpenEOActuatorGraph() {}

  public static void capture(Actuator actuator, int index, Resource resource) {
    if (resource == null || !"openeo".equals(resource.getAdapterType())) return;
    if (!(resource.getMetadata().get(OpenEOProcessGraph.RESOURCE_GRAPH) instanceof String json)
        || json.length() > 2_000_000) return;
    Map<?, ?> document;
    try {
      document = GRAPH_READER.readValue(json);
    } catch (JsonProcessingException ignored) {
      return;
    }
    if (document != null) {
      OpenEOProcessGraph.capture(actuator, index, resource.getUrn(),
          resource.getMetadata().get(OpenEOProcessGraph.RESOURCE_DIGEST), document);
    }
  }
}
