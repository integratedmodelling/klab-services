package org.integratedmodelling.klab.api.digitaltwin.impl;

import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.runtime.Notification;

public class ConfigurationImpl implements DigitalTwin.Configuration {

  private transient org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source deploymentSource;

  /** Internal Runtime state, deliberately outside the client configuration properties. */
  public org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source deploymentSource() {
    return deploymentSource;
  }

  public void deploymentSource(
      org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source source) {
    deploymentSource = source;
    templateParentId = source == null ? null : source.parentId();
  }

  // Client display and history replay only. The Runtime uses its own stored deployment source.
  private String templateParentId;
  @Override public String getTemplateParentId() { return templateParentId; }
  void setTemplateParentId(String id) { templateParentId = id; }

  private ResourcePrivileges accessRights;
  private Persistence persistence;
  private String name;
  private String id;
  private long timeout;
  private TimeUnit timeoutUnit;
  private URL url;
  private String behavior;
  //  private long creationTime;
  //  private long idleTimeMs;
  private URL serviceUrl;
  private List<Notification> notifications = new ArrayList<>();
  private boolean createWhenAbsent;
  private String serviceId;
  private String description;
  private Observation observer;
  private Data.ShardingStrategy shardingStrategy = new Data.ShardingStrategy();
  private String owner;
  private String sessionFederationId;
  public String getSessionFederationId() { return sessionFederationId; }
  public void setSessionFederationId(String value) { sessionFederationId = value; }
  private boolean empty;
  private String behaviorUrn;
  private String gridUrn;
  private java.util.Map<String, Object> gridDefinition;
  public java.util.Map<String, Object> getGridDefinition() { return gridDefinition; }
  public void setGridDefinition(java.util.Map<String, ?> value) {
    gridDefinition = value == null ? null : org.integratedmodelling.klab.api.digitaltwin.GridSpecification.copyOf(value);
    if (value != null) {
      String urn = org.integratedmodelling.klab.api.digitaltwin.GridSpecification.urn(gridDefinition);
      if (gridUrn != null && !gridUrn.equals(urn)) throw new IllegalArgumentException("Only one grid instruction is allowed per twin");
      gridUrn = urn;
    }
  }
  private org.integratedmodelling.klab.api.digitaltwin.GridAlignment gridAlignment;
  public String getGridUrn() { return gridUrn; }
  public void setGridUrn(String value) { gridUrn = value; }
  public org.integratedmodelling.klab.api.digitaltwin.GridAlignment getGridAlignment() { return gridAlignment; }
  public void setGridAlignment(org.integratedmodelling.klab.api.digitaltwin.GridAlignment value) {
    gridAlignment = value;
    if (value != null) gridUrn = value.definitionUrn();
  }
  private org.integratedmodelling.klab.api.knowledge.WorldviewCommitment worldviewCommitment;
  public org.integratedmodelling.klab.api.knowledge.WorldviewCommitment getWorldviewCommitment() { return worldviewCommitment; }
  public void setWorldviewCommitment(org.integratedmodelling.klab.api.knowledge.WorldviewCommitment value) { worldviewCommitment = value; }

  // for the object mapper, do not remove
  ConfigurationImpl() {}

  ConfigurationImpl(
      ResourcePrivileges accessRights,
      Persistence persistence,
      String name,
      String id,
      long timeout,
      TimeUnit timeoutUnit,
      URL url,
      URL serviceUrl,
      List<Notification> notifications,
      boolean createWhenAbsent,
      String serviceId,
      String description,
      String owner,
      boolean empty,
      Observation observer,
      String behaviorUrn) {
    this.accessRights = accessRights;
    this.persistence = persistence;
    this.name = name;
    this.id = id;
    this.timeout = timeout;
    this.timeoutUnit = timeoutUnit;
    this.url = url;
    this.serviceUrl = serviceUrl;
    this.notifications.addAll(notifications);
    this.createWhenAbsent = createWhenAbsent;
    this.serviceId = serviceId;
    this.description = description;
    this.owner = owner;
    this.empty = empty;
    this.observer = observer;
    this.behaviorUrn = behaviorUrn;
  }

  @Override
  public long getTimeout() {
    return timeout;
  }

  @Override
  public TimeUnit getTimeoutUnit() {
    return timeoutUnit;
  }

  @Override
  public ResourcePrivileges getAccessRights() {
    return accessRights;
  }

  @Override
  public String getOwner() {
    return owner;
  }

  public void setOwner(String owner) {
    this.owner = owner;
  }

  @Override
  public Persistence getPersistence() {
    return persistence;
  }

  @Override
  public String getName() {
    return name;
  }

  @Override
  public String getId() {
    return id;
  }

  @Override
  public boolean isEmpty() {
    return empty;
  }

  public void setEmpty(boolean empty) {
    this.empty = empty;
  }

  @Override
  public String getBehaviorUrn() {
    return behaviorUrn == null ? behavior : behaviorUrn;
  }

  public void setBehaviorUrn(String behaviorUrn) {
    this.behaviorUrn = behaviorUrn;
  }

  @Override
  public DigitalTwin.Configuration validate(Scope scope) throws KlabValidationException {

    var statedScopeID = this.id;

    /*
    is URL filled in?
     */
    if (url != null) {

      /*
      Do we have a scope ID? Was the URL specifying a different one?
       */
      if (url.getPath().startsWith(ServicesAPI.RUNTIME.DIGITAL_TWIN_PREFIX)) {
        var urlId = url.getPath().substring(ServicesAPI.RUNTIME.DIGITAL_TWIN_PREFIX.length());
        if (statedScopeID != null && !statedScopeID.equals(urlId)) {
          throw new KlabValidationException("URL path and scope ID do not match");
        } else {
          this.id = statedScopeID = urlId;
        }
      }
    }

    switch (scope.getType()) {
      case SESSION -> {}
      case CONTEXT -> {}
      case USER -> {}
      case SERVICE -> {}
      default ->
          throw new KlabValidationException(
              "Cannot validate a digital twin configuration against a scope of type: "
                  + scope.getType());
    }

    /*
    Are we asking for rights that are incompatible with the scope?
     */
    if (this.accessRights == null) {}

    return this;
  }

  @Override
  public URL getUrl() {
    return url;
  }

  public void setAccessRights(ResourcePrivileges accessRights) {
    this.accessRights = accessRights;
  }

  public void setPersistence(Persistence persistence) {
    this.persistence = persistence;
  }

  public void setName(String name) {
    this.name = name;
  }

  public void setId(String id) {
    this.id = id;
  }

  public void setTimeout(long timeout) {
    this.timeout = timeout;
  }

  public void setTimeoutUnit(TimeUnit timeoutUnit) {
    this.timeoutUnit = timeoutUnit;
  }

  public void setUrl(URL url) {
    this.url = url;
  }

  public String getBehavior() {
    return behavior;
  }

  public void setBehavior(String behavior) {
    this.behavior = behavior;
  }

  @Override
  public URL getServiceUrl() {
    return serviceUrl;
  }

  public void setServiceUrl(URL serviceUrl) {
    this.serviceUrl = serviceUrl;
  }

  public List<Notification> getNotifications() {
    return notifications;
  }

  public void setNotifications(List<Notification> notifications) {
    this.notifications = notifications;
  }

  @Override
  public boolean isCreateWhenAbsent() {
    return createWhenAbsent;
  }

  public void setCreateWhenAbsent(boolean createWhenAbsent) {
    this.createWhenAbsent = createWhenAbsent;
  }

  @Override
  public String getServiceId() {
    return serviceId;
  }

  public void setServiceId(String serviceId) {
    this.serviceId = serviceId;
  }

  @Override
  public String getDescription() {
    return description;
  }

  @Override
  public void defineFromExisting(DigitalTwin.Configuration descriptor) {
    if (getBehaviorUrn() != null && !getBehaviorUrn().equals(descriptor.getBehaviorUrn()))
      notifications.add(Notification.warning("Existing twin behavior differs from the requested behavior"));
    this.behavior = null;
    this.behaviorUrn = descriptor.getBehaviorUrn();
    this.sessionFederationId = descriptor.getSessionFederationId();
    this.owner = descriptor.getOwner();
    this.serviceId = descriptor.getServiceId();
    this.worldviewCommitment = descriptor.getWorldviewCommitment();
    this.shardingStrategy = descriptor.getShardingStrategy();
    this.gridUrn = descriptor.getGridUrn();
    setGridDefinition(descriptor.getGridDefinition());
    this.gridAlignment = descriptor.getGridAlignment();
    this.templateParentId = descriptor.getTemplateParentId();
    this.observer = descriptor.getObserver();
    if (descriptor.getAccessRights() != null) {
      if (this.accessRights != null
          && !this.accessRights.toString().equals(descriptor.getAccessRights().toString())) {
        notifications.add(
            Notification.warning("Existing access rights do not match those requested"));
      }
      this.accessRights = descriptor.getAccessRights();
    }
    if (descriptor.getPersistence() != null) {
      if (this.persistence != null && this.persistence != descriptor.getPersistence()) {
        notifications.add(
            Notification.warning("Existing persistence settings do not match those requested"));
      }
      this.persistence = descriptor.getPersistence();
    }
    if (descriptor.getName() != null) {
      if (this.name != null && !this.name.equals(descriptor.getName())) {
        notifications.add(Notification.warning("Existing name does not match those requested"));
      }
      this.name = descriptor.getName();
    }
    if (descriptor.getDescription() != null) {
      this.description = descriptor.getDescription();
    }
    if (descriptor.getUrl() != null) {
      this.url = descriptor.getUrl();
    }
    if (descriptor.getId() != null) {
      this.id = descriptor.getId();
    }
    if (descriptor.getName() != null) {
      this.name = descriptor.getName();
    }
    if (descriptor.getTimeout() > 0) {
      this.timeout = descriptor.getTimeout();
    }
    if (descriptor.getTimeoutUnit() != null) {
      this.timeoutUnit = descriptor.getTimeoutUnit();
    }
    if (descriptor.getServiceUrl() != null) {
      this.serviceUrl = descriptor.getServiceUrl();
    }
  }

  @Override
  public Observation getObserver() {
    return observer;
  }

  public void setObserver(Observation observer) {
    this.observer = observer;
  }

  @Override
  public Data.ShardingStrategy getShardingStrategy() {
    return shardingStrategy;
  }

  public void setShardingStrategy(Data.ShardingStrategy shardingStrategy) {
    this.shardingStrategy = shardingStrategy;
  }

  public void setDescription(String description) {
    this.description = description;
  }
}
