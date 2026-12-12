package org.integratedmodelling.klab.api.digitaltwin.impl;

import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.utils.Utils;

public class ConfigurationBuilder {
  private ResourcePrivileges accessRights;
  private Persistence persistence;
  private String name;
  private String id;
  private long timeout;
  private TimeUnit timeoutUnit;
  private URL url;
  private URL serverUrl;
  private final List<Notification> notifications = new ArrayList<>();
  private boolean createWhenAbsent;
  private String serviceId;
  private String description;
  private String owner;
  private String sessionFederationId;
  public ConfigurationBuilder sessionFederationId(String value) { sessionFederationId = value; return this; }
  private Observation observer;
  private boolean empty;
  private String behaviorUrn;
  private String gridUrn;
  private String templateParentId;
  private java.util.Map<String, Object> gridDefinition;

  /** Supply one inline grid with the same fields as a k.IM define grid instruction. */
  public ConfigurationBuilder grid(java.util.Map<String, ?> specification) {
    var frozen = org.integratedmodelling.klab.api.digitaltwin.GridSpecification.copyOf(specification);
    grid(org.integratedmodelling.klab.api.digitaltwin.GridSpecification.urn(frozen));
    gridDefinition = frozen;
    return this;
  }
  private org.integratedmodelling.klab.api.digitaltwin.GridAlignment gridAlignment;

  /** Install one named grid before observations are made. */
  public ConfigurationBuilder grid(String definitionUrn) {
    if (definitionUrn == null || definitionUrn.isBlank()) throw new IllegalArgumentException("Missing grid definition URN");
    if (gridUrn != null && !gridUrn.equals(definitionUrn)) throw new IllegalArgumentException("Only one grid instruction is allowed per twin");
    gridUrn = definitionUrn;
    return this;
  }

  /** Used to carry a server-resolved lattice when copying or reconnecting configuration. */
  public ConfigurationBuilder gridAlignment(org.integratedmodelling.klab.api.digitaltwin.GridAlignment value) {
    gridAlignment = value;
    if (value != null) grid(value.definitionUrn());
    return this;
  }
  private org.integratedmodelling.klab.api.knowledge.WorldviewCommitment worldviewCommitment;
  public ConfigurationBuilder worldviewCommitment(org.integratedmodelling.klab.api.knowledge.WorldviewCommitment value) { worldviewCommitment = value; return this; }

  public ConfigurationBuilder() {}

  public ConfigurationBuilder(DigitalTwin.Configuration configuration) {
    this.gridUrn = configuration.getGridUrn();
    this.gridDefinition = configuration.getGridDefinition() == null ? null : org.integratedmodelling.klab.api.digitaltwin.GridSpecification.copyOf(configuration.getGridDefinition());
    this.gridAlignment = configuration.getGridAlignment();
    this.templateParentId = configuration.getTemplateParentId();
    this.worldviewCommitment = configuration.getWorldviewCommitment();
    this.accessRights = configuration.getAccessRights();
    this.persistence = configuration.getPersistence();
    this.name = configuration.getName();
    this.id = configuration.getId();
    this.timeout = configuration.getTimeout();
    this.timeoutUnit = configuration.getTimeoutUnit();
    this.url = configuration.getUrl();
    this.serverUrl = configuration.getServiceUrl();
    this.notifications.addAll(configuration.getNotifications());
    this.createWhenAbsent = configuration.isCreateWhenAbsent();
    this.serviceId = configuration.getServiceId();
    this.description = configuration.getDescription();
    this.owner = configuration.getOwner();
    this.sessionFederationId = configuration.getSessionFederationId();
    this.observer = configuration.getObserver();
    this.empty = configuration.isEmpty();
    this.behaviorUrn = configuration.getBehaviorUrn();
  }

  /**
   * Build a scope from a digital twin URL. The ID may not mention the session, which will be added
   * according to conventions.
   *
   * @param url
   * @param scope
   */
  public ConfigurationBuilder(URL url, Scope scope) {
    // set from a full URL with query options that determine what to do if the DT does not exist.
    var query = url.getQuery();
    var path = url.getPath();
    var index = path.lastIndexOf(ServicesAPI.RUNTIME.DIGITAL_TWIN_PREFIX);
    var undex = url.toString().lastIndexOf(ServicesAPI.RUNTIME.DIGITAL_TWIN_PREFIX);
    var serviceUrl = url.toString().substring(0, undex);
    this.url = url;
    this.serverUrl = Utils.URLs.newURL(serviceUrl);
    this.id = path.substring(index + ServicesAPI.RUNTIME.DIGITAL_TWIN_PREFIX.length());
    if (!this.id.contains(".") && scope instanceof UserScope userScope) {
      /*
      Add the default session ID from the scope
       */
      var federation = Klab.INSTANCE.getFederationData(userScope.getUser());
      this.id =
          (federation == null ? userScope.getUser().getUsername() : federation.getId())
                  .replace(".", "_")
              + "."
              + this.id;
    }
    this.createWhenAbsent = true; // default when creating from a URL
    this.persistence = Persistence.IDLE_TIMEOUT;
    this.timeout = 3;
    this.timeoutUnit = TimeUnit.HOURS;
    this.accessRights = ResourcePrivileges.create(scope);
    if (query != null) {
      var options = query.split("&");
      for (var option : options) {
        var parts = option.split("=");
        if (parts.length == 2) {
          switch (parts[0]) {
            case "rights":
              this.accessRights = ResourcePrivileges.create(parts[1]);
              break;
            case "persistence":
              this.persistence = Persistence.valueOf(parts[1]);
              break;
            case "behavior":
              this.behaviorUrn = parts[1];
              break;
          }
        }
      }
    }
  }

  public ConfigurationBuilder accessRights(ResourcePrivileges accessRights) {
    this.accessRights = accessRights;
    return this;
  }

  public ConfigurationBuilder persistence(Persistence persistence) {
    this.persistence = persistence;
    return this;
  }

  public ConfigurationBuilder name(String name) {
    this.name = name;
    return this;
  }

  public ConfigurationBuilder owner(String owner) {
    this.owner = owner;
    return this;
  }

  public ConfigurationBuilder behaviorUrn(String behaviorUrn) {
    this.behaviorUrn = behaviorUrn;
    return this;
  }

  public ConfigurationBuilder empty() {
    this.empty = true;
    return this;
  }

  public ConfigurationBuilder createWhenAbsent(boolean b) {
    this.createWhenAbsent = b;
    return this;
  }

  public ConfigurationBuilder id(String id) {
    this.id = id;
    return this;
  }

  public ConfigurationBuilder serviceId(String id) {
    this.serviceId = id;
    return this;
  }

  public ConfigurationBuilder url(URL url) {
    this.url = url;
    return this;
  }

  public ConfigurationBuilder serverUrl(URL serverUrl) {
    this.serverUrl = serverUrl;
    return this;
  }

  public ConfigurationBuilder withNotification(Notification notification) {
    this.notifications.add(notification);
    return this;
  }

  public ConfigurationBuilder description(String description) {
    this.description = description;
    return this;
  }

  public ConfigurationBuilder timeout(long timeout, TimeUnit timeoutUnit) {
    this.timeout = timeout;
    this.timeoutUnit = timeoutUnit;
    return this;
  }

  public ConfigurationBuilder observer(Observation observer) {
    this.observer = observer;
    return this;
  }

  public DigitalTwin.Configuration build() {
    var result = new ConfigurationImpl(
        accessRights,
        persistence,
        name,
        id,
        this.timeout,
        this.timeoutUnit,
        this.url,
        this.serverUrl,
        this.notifications,
        this.createWhenAbsent,
        this.serviceId,
        this.description,
        this.owner,
        this.empty,
        this.observer,
        this.behaviorUrn);
    result.setWorldviewCommitment(worldviewCommitment);
    result.setSessionFederationId(sessionFederationId);
    result.setGridUrn(gridUrn);
    result.setGridDefinition(gridDefinition);
    result.setGridAlignment(gridAlignment);
    result.setTemplateParentId(templateParentId);
    return result;
  }
}
