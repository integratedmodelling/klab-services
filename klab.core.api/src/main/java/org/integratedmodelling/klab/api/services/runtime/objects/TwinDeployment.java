package org.integratedmodelling.klab.api.services.runtime.objects;

import java.util.List;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.settings.DigitalTwinDefinition;
import org.integratedmodelling.klab.api.settings.DigitalTwinInitialization;

/** Transport for deploying direct twins and templates from admitted projects. */
public interface TwinDeployment {
  String PREPARE = "/api/v1/twin-deployments/prepare";
  String CONFIRM = "/api/v1/twin-deployments/confirm";
  String STATUS = "/api/v1/twin-deployments/{id}";
  String FEDERATED_EVENTS = STATUS + "/federated-events/{composition}";
  String TEMPLATE = "/api/v1/twin-templates/{id}";
  String PROMOTION_POLICY = TEMPLATE + "/promotion-policy";
  String PROMOTION = "/runtime-twin/{id}/promotion";
  String LOCAL_SOURCE = "/api/v1/twin-deployment-source";
  String SOURCE_APPLICATION = LOCAL_SOURCE + "/application";

  enum SourceKind { FOLDER, PROJECT, GIT }

  /** A null dependency list uses the project settings. An explicit list replaces them. */
  record Prepare(String folder, SourceKind kind, String credentialId, List<String> dependencies) {
    public Prepare(String folder) { this(folder, SourceKind.FOLDER, null); }
    public Prepare(String folder, SourceKind kind, String credentialId) {
      this(folder, kind, credentialId, null);
    }
    public Prepare {
      if (kind == null) kind = SourceKind.FOLDER;
      if (dependencies != null) dependencies = DigitalTwinDefinition.normalizeDependencies(dependencies);
    }
  }

  record SourceRequest(String folder, boolean revisionOnly, SourceKind kind, String credentialId,
                       boolean dependency) {
    public SourceRequest(String folder, boolean revisionOnly) {
      this(folder, revisionOnly, SourceKind.FOLDER, null);
    }
    public SourceRequest(String folder, boolean revisionOnly, SourceKind kind, String credentialId) {
      this(folder, revisionOnly, kind, credentialId, false);
    }
    public SourceRequest {
      if (kind == null) kind = SourceKind.FOLDER;
    }
  }

  /** Immutable source identity. The archive is addressed by its SHA-256 on the supplier. */
  record Revision(String archive, String commit) {}

  record Dependency(String project, String supplier, String revision, Revision retained) {}

  record LocalSource(String project, String revision, DigitalTwinDefinition definition,
                     KimNamespace root, Revision retained) {
    public LocalSource(String project, String revision, DigitalTwinDefinition definition, KimNamespace root) {
      this(project, revision, definition, root, null);
    }
  }

  record Preview(
      String id, String project, String revision, String name,
      String geometry, boolean needsExtent, DigitalTwinInitialization.Plan initialization,
      org.integratedmodelling.klab.api.scope.Persistence persistence,
      Integer idleTimeoutMinutes, String behaviorUrn, boolean template, boolean hierarchical,
      List<Dependency> dependencies) {
    public Preview {
      dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
    }

    public Preview(String id, String project, String revision, String name, String geometry,
        boolean needsExtent, DigitalTwinInitialization.Plan initialization,
        org.integratedmodelling.klab.api.scope.Persistence persistence,
        Integer idleTimeoutMinutes, String behaviorUrn, boolean template, boolean hierarchical) {
      this(id, project, revision, name, geometry, needsExtent, initialization, persistence,
          idleTimeoutMinutes, behaviorUrn, template, hierarchical, List.of());
    }

    public Preview(String id, String project, String revision, String name, String geometry,
        boolean needsExtent, DigitalTwinInitialization.Plan initialization,
        org.integratedmodelling.klab.api.scope.Persistence persistence,
        Integer idleTimeoutMinutes, String behaviorUrn, boolean template) {
      this(id, project, revision, name, geometry, needsExtent, initialization, persistence,
          idleTimeoutMinutes, behaviorUrn, template, false);
    }

    public boolean extentAtDeployment() {
      return needsExtent && (!template || hierarchical);
    }

    public Preview(String id, String project, String revision, String name, String geometry,
        boolean needsExtent, DigitalTwinInitialization.Plan initialization,
        org.integratedmodelling.klab.api.scope.Persistence persistence,
        Integer idleTimeoutMinutes, String behaviorUrn) {
      this(id, project, revision, name, geometry, needsExtent, initialization, persistence,
          idleTimeoutMinutes, behaviorUrn, false);
    }
  }

  record Confirm(String plan, String key, double[] bounds, String templateId) {
    public Confirm(String plan, String key, double[] bounds) { this(plan, key, bounds, null); }
  }

  record TemplateView(String name, String project, boolean needsExtent, int idleTimeoutMinutes,
                      boolean owner, boolean withdrawn,
                      DigitalTwinDefinition.PromotionPolicy promotionPolicy, boolean hierarchical,
                      boolean live, String parentId) {
    public TemplateView(String name, String project, boolean needsExtent, int idleTimeoutMinutes,
        boolean owner, boolean withdrawn, DigitalTwinDefinition.PromotionPolicy promotionPolicy, boolean hierarchical) {
      this(name, project, needsExtent, idleTimeoutMinutes, owner, withdrawn, promotionPolicy, hierarchical, false, null);
    }
    public TemplateView(String name, String project, boolean needsExtent, int idleTimeoutMinutes,
        boolean owner, boolean withdrawn, DigitalTwinDefinition.PromotionPolicy promotionPolicy) {
      this(name, project, needsExtent, idleTimeoutMinutes, owner, withdrawn, promotionPolicy, false);
    }
  }

  record Promotion(boolean eligible, boolean permanent) {}

  record Launch(String key, double[] bounds) {}

  enum State { INITIALIZING, READY, FAILED }

  record Status(String id, State state, List<String> completed, String url, String error,
                Revision retained) {
    public Status(String id, State state, List<String> completed, String url, String error) {
      this(id, state, completed, url, error, null);
    }
  }

  /** The admitted application and the Resources service that supplies it. */
  record WebApplication(String urn, String project, String supplier) {}

  /** Persisted on the context. Pending instances are inaccessible through ordinary reads. */
  record Source(String project, String revision, String supplier, String namespace,
                String geometry, Long observer, boolean pending, Revision retained,
                WebApplication webApplication, String templateId, String parentId,
                List<Dependency> dependencies) {
    public Source {
      dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
    }

    public Source(String project, String revision, String supplier, String namespace,
                  String geometry, Long observer, boolean pending, Revision retained,
                  WebApplication webApplication, String templateId, String parentId) {
      this(project, revision, supplier, namespace, geometry, observer, pending, retained,
          webApplication, templateId, parentId, List.of());
    }

    public Source(String project, String revision, String supplier, String namespace,
                  String geometry, Long observer, boolean pending, Revision retained,
                  WebApplication webApplication, String templateId) {
      this(project, revision, supplier, namespace, geometry, observer, pending, retained,
          webApplication, templateId, null);
    }
    public Source(String project, String revision, String supplier, String namespace,
                  String geometry, Long observer, boolean pending, Revision retained,
                  WebApplication webApplication) {
      this(project, revision, supplier, namespace, geometry, observer, pending, retained,
          webApplication, null);
    }
    public Source(String project, String revision, String supplier, String namespace,
                  String geometry, Long observer, boolean pending, Revision retained) {
      this(project, revision, supplier, namespace, geometry, observer, pending, retained, null);
    }

    public Source(String project, String revision, String supplier, String namespace,
                  String geometry, Long observer, boolean pending) {
      this(project, revision, supplier, namespace, geometry, observer, pending, null);
    }
    public Source ready(Long observerId) {
      return ready(observerId, webApplication);
    }

    public Source ready(Long observerId, WebApplication application) {
      return new Source(project, revision, supplier, namespace, geometry, observerId, false,
          retained, application, templateId, parentId, dependencies);
    }

    public static Geometry extent(double[] bounds) {
      if (bounds == null || bounds.length != 4
          || !java.util.Arrays.stream(bounds).allMatch(Double::isFinite)
          || bounds[0] < -180 || bounds[2] > 180 || bounds[1] < -90 || bounds[3] > 90
          || bounds[0] >= bounds[2] || bounds[1] >= bounds[3]) {
        throw new IllegalArgumentException("Enter west,south,east,north in WGS84.");
      }
      return Geometry.builder().space().projection("EPSG:4326")
          .boundingBox(bounds[0], bounds[2], bounds[1], bounds[3]).size(1).build().build();
    }
  }
}
