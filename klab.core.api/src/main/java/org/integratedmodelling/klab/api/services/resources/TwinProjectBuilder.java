package org.integratedmodelling.klab.api.services.resources;

import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.settings.DigitalTwinDefinition;

/** Transport for previewing and creating a standard, editable twin project in Resources. */
public interface TwinProjectBuilder {
  String PREVIEW = "/api/v1/twin-project-builder/preview";
  String CREATE = "/api/v1/twin-project-builder/create";

  record Grid(double longitude, double latitude, double spanMetres) {}

  record Observer(String semantics, List<Double> bounds, Integer startYear, Integer endYear, String step) {
    public Observer {
      bounds = bounds == null ? List.of() : List.copyOf(bounds);
    }
  }

  record Request(String workspace, String project, DigitalTwinDefinition definition,
                 Grid grid, Observer observer, List<String> observations) {
    public Request {
      observations = observations == null ? List.of() : List.copyOf(observations);
    }
  }

  record Preview(String revision, String namespace, Map<String, String> files,
                 List<String> errors, List<String> warnings) {}

  record Create(Request project, String revision) {}

  record Created(String workspace, String project, String namespace) {}
}
