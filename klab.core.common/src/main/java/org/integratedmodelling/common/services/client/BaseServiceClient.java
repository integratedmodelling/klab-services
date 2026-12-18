package org.integratedmodelling.common.services.client;

import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.Serializable;
import java.net.URL;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import org.integratedmodelling.common.authentication.scope.AbstractServiceDelegatingScope;
import org.integratedmodelling.common.authentication.scope.MessagingChannelImpl;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.client.engine.SettingsImpl;
import org.integratedmodelling.common.services.client.resources.CredentialsRequest;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.authentication.ExternalAuthenticationCredentials;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.configuration.Configuration;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.lang.kactors.KActorsBehavior;
import org.integratedmodelling.klab.api.scope.*;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.impl.ServiceStatusImpl;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.ResourceTransport;
import org.integratedmodelling.klab.api.services.runtime.Message;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.objects.ScopeRequest;
import org.integratedmodelling.klab.api.services.runtime.objects.UserScopeNotification;

public abstract class BaseServiceClient implements KlabService {

  protected final Scope userScope;
  private final ServiceClientCatalog.ClientMonitor monitor;
  protected final Utils.Http.Client client;
  private final ServiceScope serviceScope;
  protected final Settings settings;
  protected ServiceCapabilities capabilities;

  List<BiConsumer<ServiceStatus, Boolean>> statusListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

  @SafeVarargs
  public BaseServiceClient(
      ServiceClientCatalog.ClientMonitor monitor,
      Scope scope,
      Settings settings,
      BiConsumer<ServiceStatus, Boolean>... statusListeners) {
    this.monitor = monitor;
    this.userScope = scope;
    this.client = monitor.getClient().withIdentity(scope.getIdentity());
    // Service settings are always the remote service's settings. The settings passed by the
    // owning engine/service remain monitor configuration and must not become a second setting API.
    this.settings = SettingsImpl.forService(this, monitor.getType());
    this.monitor.registerClient(this);
    this.serviceScope =
        new AbstractServiceDelegatingScope(scope) {
          @Override
          public <T extends KlabService> T getService(Class<T> serviceClass) {
            throw new KlabIllegalStateException(
                "Service clients don't hold other services in their scopes");
          }

          @Override
          public <T extends KlabService> Optional<T> findService(
              Class<T> serviceClass, Predicate<T> selector) {
            return Optional.empty();
          }

          @Override
          public <T extends KlabService> Collection<T> getServices(Class<T> serviceClass) {
            throw new KlabIllegalStateException(
                "Service clients don't hold other services in their scopes");
          }
        };

    var secret = Configuration.INSTANCE.getServiceSecret(monitor.getType());
    if (secret != null && monitor.isLocal()) {
      client.setHeader(ServicesAPI.SERVER_KEY_HEADER, secret);
    }
    if (statusListeners != null) {
      this.statusListeners.addAll(List.of(statusListeners));
    }
  }

  @Override
  public ServiceStatus status() {
    return monitor.getStatus().get();
  }

  protected final ServiceClientCatalog.ClientMonitor serviceMonitor() {
    return monitor;
  }

  @Override
  public byte[] adapt(String source, String mediaType, KlabAsset.KnowledgeClass assetClass,
      UserScope scope) {
    return requestClient(scope).accepting(List.of(mediaType))
        .postRequired(ServicesAPI.ADAPT, source, byte[].class, "assetClass", assetClass);
  }

  /** Subclasses may supply data without participating in the caller's graph workflow. */
  protected Utils.Http.Client requestClient(Scope scope) { return client.withScope(scope); }

  @Override
  public <T> T info(
      String urn, KlabAsset.KnowledgeClass objectClass, Class<T> infoClass, UserScope scope) {
    if (infoClass == String.class
        && (objectClass == KlabAsset.KnowledgeClass.CONCEPT
            || objectClass == KlabAsset.KnowledgeClass.WORLDVIEW
            || objectClass == KlabAsset.KnowledgeClass.OBSERVABLE)) {
      return requestClient(scope).accepting(List.of("text/markdown"))
          .get(ServicesAPI.INFO, infoClass, "urn", urn, "knowledgeClass", objectClass);
    }
    if (infoClass == java.awt.image.BufferedImage.class) {
      var bytes = requestClient(scope).accepting(List.of("image/png"))
          .getBytes(ServicesAPI.INFO, "urn", urn, "knowledgeClass", objectClass);
      if (bytes == null) return null;
      try {
        var image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes));
        if (image == null) throw new KlabInternalErrorException("Service returned an invalid PNG image");
        return infoClass.cast(image);
      } catch (java.io.IOException e) {
        throw new KlabInternalErrorException(e);
      }
    }

    return requestClient(scope)
        .get(
            ServicesAPI.INFO,
            infoClass,
            "urn",
            urn,
            "knowledgeClass",
            objectClass,
            "infoClass",
            infoClass.getCanonicalName());
  }

  @Override
  public <T> List<T> query(
      Parameters<String> query,
      KlabAsset.KnowledgeClass objectClass,
      Class<T> infoClass,
      UserScope scope) {
    return requestClient(scope)
        .postCollection(
            ServicesAPI.QUERY,
            query == null ? Parameters.create() : query,
            infoClass,
            "knowledgeClass",
            objectClass,
            "infoClass",
            infoClass.getCanonicalName());
  }

  @Override
  public URL getUrl() {
    return monitor.getUrl();
  }

  @Override
  public String serviceName() {
    return this.capabilities == null
        ? capabilities(userScope).getServiceName()
        : capabilities.getServiceName();
  }

  @Override
  public String serviceId() {
    return monitor.getServiceId();
  }

  @Override
  public Settings settings() {
    return settings;
  }

  /** Retrieve a bounded page of vetted diagnostics using this service's administration identity. */
  public org.integratedmodelling.klab.api.services.logging.LogPage queryLogs(
      org.integratedmodelling.klab.api.services.logging.LogQuery query) {
    return client.withScope(userScope).postWithStatus(ServicesAPI.ADMIN.LOGS_QUERY, query,
        org.integratedmodelling.klab.api.services.logging.LogPage.class);
  }

  public org.integratedmodelling.klab.api.services.logging.LogCapabilities logCapabilities() {
    return client.withScope(userScope).get(ServicesAPI.ADMIN.LOGS_CAPABILITIES,
        org.integratedmodelling.klab.api.services.logging.LogCapabilities.class);
  }

  /** Read the settings exposed by this service's administration API. */
  public Map<String, Object> readSettings() {
    return client.withScope(userScope).get(ServicesAPI.ADMIN.SETTINGS, Map.class);
  }

  /** Submit a setting change through the administration API and poll its job to completion. */
  public <T> CompletableFuture<T> postSetting(Setting setting, Object value, Class<T> returnType) {
    return client
        .withScope(userScope)
        .postAsync(
            ServicesAPI.ADMIN.SET,
            Utils.Json.asString(value),
            returnType,
            "setting",
            setting.name());
  }

  /** Update an installed component and retrieve the administration job's result. */
  public CompletableFuture<Map<?, ?>> updateComponent(String component, Version version) {
    return componentAction(ServicesAPI.ADMIN.UPDATE_COMPONENT, component, version);
  }

  /** Remove an installed component and retrieve the administration job's result. */
  public CompletableFuture<Map<?, ?>> removeComponent(String component, Version version) {
    return componentAction(ServicesAPI.ADMIN.REMOVE_COMPONENT, component, version);
  }

  private CompletableFuture<Map<?, ?>> componentAction(
      String endpoint, String component, Version version) {
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("component", component);
    if (version != null) request.put("version", version.toString());
    return client.withScope(userScope).postAsync(endpoint, request, Map.class)
        .thenApply(result -> result);
  }

  @Override
  public Scope serviceScope() {
    return serviceScope;
  }

  public boolean isLocal() {
    return monitor.isLocal();
  }

  @Override
  public boolean shutdown() {
    int refCount = monitor.release(this);
    if (refCount == 0 && monitor.isLocal()) {
      // FIXME needs the admin user scope
      return requestShutdown();
    }
    return false;
  }

  /**
   * Ask the service process to shut down without unregistering this client from status monitoring.
   */
  /** Release this identity's client without sending a shutdown request to the service. */
  public void disconnect() {
    statusListeners.clear();
    monitor.release(this);
  }

  public boolean requestShutdown() {
    if (monitor.isLocal()) {
      // FIXME needs the admin user scope
      return Boolean.TRUE.equals(
          client.withScope(serviceScope).put(ServicesAPI.ADMIN.SHUTDOWN, null, Boolean.class));
    }
    return false;
  }

  /** Poll status immediately and return the monitor's current status without unregistering. */
  public ServiceStatus refreshStatus() {
    return monitor.refreshStatus();
  }

  @Override
  public String declareSessionScope(
      SessionScope sessionScope, UserScope userScope, KActorsBehavior behavior) {

    ScopeRequest request = new ScopeRequest();
    request.setConfiguration(
        DigitalTwin.Configuration.builder()
            .id(sessionScope.getId())
            .name(sessionScope.getName())
            .build());
    request
        .getServiceIds()
        .addAll(
            sessionScope.getServices(KlabService.class).stream()
                .map(KlabService::serviceId)
                .toList());

    try {
      var scopeId =
          client.withScope(userScope).post(ServicesAPI.CREATE_SESSION, request, String.class);
      return scopeId == null ? null : setupMessaging(sessionScope, userScope, scopeId);

    } catch (Throwable t) {
      Logging.INSTANCE.error(this.serviceName() + " failed to declare session scope", t);
    }
    return null;
  }

  @Override
  public DigitalTwin.Configuration declareContextScope(
      ContextScope contextScope, SessionScope sessionScope, UserScope userScope) {

    ScopeRequest request = new ScopeRequest();
    request.setConfiguration(contextScope.getConfiguration());
    request
        .getServiceIds()
        .addAll(
            contextScope.getServices(KlabService.class).stream()
                .map(KlabService::serviceId)
                .toList());

    try {
      var configuration =
          client
              .withScope(sessionScope)
              .post(ServicesAPI.CREATE_CONTEXT, request, DigitalTwin.Configuration.class);
      if (configuration != null && !configuration.isEmpty()
          && configuration.getId() != null && !configuration.getId().isBlank()) {
        if (contextScope instanceof org.integratedmodelling.common.services.client.scope.ClientContextScope peer) {
          peer.setFromConfiguration(configuration);
        }
        setupMessaging(contextScope, sessionScope, configuration.getId());
      }
      return configuration == null
          ? DigitalTwin.Configuration.empty(
              Notification.error("No valid return value from server at context creation"))
          : configuration;

    } catch (Throwable t) {
      return DigitalTwin.Configuration.empty(
          Notification.error(this.serviceName() + " failed to declare context scope", t));
    }
  }

  private String setupMessaging(SessionScope sessionScope, UserScope userScope, String scopeId) {
    var federation = Klab.INSTANCE.getFederationData(userScope.getUser());
    if (federation != null && sessionScope instanceof MessagingChannelImpl messagingChannel) {
      var queues =
          getQueuesFromHeader(
              sessionScope, client.getResponseHeader(ServicesAPI.MESSAGING_QUEUES_HEADER));
      if (queues == null) {
        // TODO error recovery
        Logging.INSTANCE.error("no queues found in messaging header");
      }
      messagingChannel.setupMessaging(federation, scopeId, queues);
    }
    return scopeId;
  }

  protected Set<Message.Queue> getQueuesFromHeader(SessionScope scope, String responseHeader) {
    if (responseHeader != null) {
      var ret = EnumSet.noneOf(Message.Queue.class);
      if (!responseHeader.isBlank()) {
        String[] qq = responseHeader.split(", ");
        for (var q : qq) {
          ret.add(Message.Queue.valueOf(q));
        }
      }
      return ret;
    }
    return scope.defaultQueues();
  }

  @Override
  public ResourcePrivileges getRights(String resourceUrn, Scope scope) {
    return client
        .withScope(scope)
        .get(ServicesAPI.RESOURCES.RIGHTS, ResourcePrivileges.class, "urn", resourceUrn);
  }

  @Override
  public boolean setRights(String resourceUrn, ResourcePrivileges resourcePrivileges, Scope scope) {
    return client
        .withScope(scope)
        .put(
            ServicesAPI.RESOURCES.RIGHTS,
            resourcePrivileges,
            Boolean.class,
            "urn",
            resourceUrn);
  }

  @Override
  public List<ExternalAuthenticationCredentials.CredentialInfo> getCredentialInfo(Scope scope) {
    return client
        .withScope(scope)
        .getCollectionOrThrow(
            ServicesAPI.ADMIN.CREDENTIALS, ExternalAuthenticationCredentials.CredentialInfo.class);
  }

  @Override
  public ExternalAuthenticationCredentials.CredentialInfo addCredentials(
      String host, ExternalAuthenticationCredentials credentials, Scope scope) {
    var request = new CredentialsRequest();
    request.setHost(host);
    request.setCredentials(credentials);
    return client
        .withScope(scope)
        .postWithStatus(
            ServicesAPI.ADMIN.CREDENTIALS,
            request,
            ExternalAuthenticationCredentials.CredentialInfo.class);
  }

  @Override
  public java.util.List<org.integratedmodelling.klab.api.authentication.CredentialSchema> getCredentialSchemas(Scope scope) {
    return client.withScope(scope).getCollectionOrThrow(ServicesAPI.ADMIN.CREDENTIAL_SCHEMAS,
        org.integratedmodelling.klab.api.authentication.CredentialSchema.class);
  }

  @Override
  public boolean removeCredentials(String id, Scope scope) {
    return client.withScope(scope).deleteCollectionOrThrow(ServicesAPI.ADMIN.CREDENTIALS, Boolean.class, "id", id)
        .stream().anyMatch(Boolean.TRUE::equals);
  }

  @Override
  public <T extends Serializable> T retrieveAsset(
      String urn, Scheduler.Event locator, Class<T> assetClass, Scope scope) {
    return null;
  }

  @Override
  public InputStream exportAsset(
      String urn,
      KlabAsset.KnowledgeClass knowledgeClass,
      String mediaType,
      Parameters<String> parameters,
      Scope scope) {
    try {
      var params = new ArrayList<Object>();
      params.addAll(List.of("urn", urn, "class", knowledgeClass.name()));
      parameters.forEach(
          (k, v) -> {
            params.add(k);
            params.add(v);
          });
      var file =
          client
              .withScope(scope)
              .accepting(List.of(mediaType))
              .download(ServicesAPI.EXPORT, params.toArray(new Object[0]));
      return new FileInputStream(file);
    } catch (FileNotFoundException e) {
      throw new RuntimeException(e);
    }
  }

  @Override
  public CompletableFuture<ResourceSet> importAsset(
      ResourceTransport.Schema schema,
      ResourceTransport.Schema.Asset assetCoordinates,
      String suggestedUrn,
      Scope scope) {

    if (schema.getType() == ResourceTransport.Schema.Type.PROPERTIES) {
      return client
          .withScope(scope)
          .postAsync(
              ServicesAPI.IMPORT,
              assetCoordinates.getProperties(),
              ResourceSet.class,
              "schema",
              schema.getSchemaId(),
              "urn",
              suggestedUrn == null ? Urn.UNDEFINED_URN : suggestedUrn);
    } else if (schema.getType() == ResourceTransport.Schema.Type.STREAM) {
      var file = assetCoordinates.getFile();
      if (file == null && assetCoordinates.getUrl() != null) {
        file = Utils.URLs.getFileForURL(assetCoordinates.getUrl());
      }

      if (file != null && file.exists()) {

        if (schema.getMediaTypes().isEmpty()) {
          throw new KlabInternalErrorException(
              "Cannot import a binary asset with a schema that " + "does not specify a media type");
        }

        return client
            .withScope(scope)
            .providing(schema.getMediaTypes())
            .uploadAsync(
                ServicesAPI.IMPORT,
                assetCoordinates.getFile(),
                ResourceSet.class,
                "schema",
                schema.getSchemaId(),
                "urn",
                suggestedUrn);
      }
    }

    return null;
  }

  protected <T extends ServiceCapabilities> T getCapabilities(Scope scope, Class<T> tClass) {
    try {
      var capabilities =
          requestClient(scope).get(ServicesAPI.CAPABILITIES, tClass, Notification.Mode.Silent);
      if (capabilities instanceof ServiceCapabilities) {
        this.capabilities = capabilities;
      }
      return capabilities;
    } catch (Throwable t) {
      // not ready yet
      return null;
    }
  }

  /** Discard advertised metadata so the next capabilities request reflects server-side changes. */
  public void invalidateCapabilities() {
    capabilities = null;
  }

  public void addListener(BiConsumer<ServiceStatus, Boolean> listener) {
    statusListeners.add(listener);
  }

  /**
   * Advertise the scope to the remote service. If the remote service is not OK with them,
   * deactivate.
   *
   * @param request
   */
  public boolean notifyScope(UserScopeNotification request) {
    return notifyScope(request, null);
  }

  /** Advertise service topology using the identity of the caller that will use it. */
  public boolean notifyScope(UserScopeNotification request, UserScope caller) {
    /*
    If we're notifying a remote service, do not add local services to the request.
     */
    var notification = isLocal() ? request.copy() : request.withoutLocalServices();

    if (notification.getServices().isEmpty()) {
      return false;
    }

    // Scheduled advertisements are retried until acknowledged. Gateway errors and unavailable
    // peers are ordinary failed deliveries, not client-side semantic errors.
    return Boolean.TRUE.equals(
        client.withScope(caller).postQuietly(ServicesAPI.NOTIFY_USER_SCOPE, notification, Boolean.class));
  }

  /** The same caller-owned topology is used for engine advertisements and cold Runtime reconnects. */
  public static UserScopeNotification scopeNotification(UserScope scope, Collection<? extends KlabService> services) {
    var request = new UserScopeNotification();
    request.setEmailAddress(scope.getUser().getEmailAddress());
    var federation = Klab.INSTANCE.getFederationData(scope.getUser());
    request.setLocalFederation(federation != null && Federation.LOCAL_FEDERATION_ID.equals(federation.getId()));
    for (var service : services) {
      var info = new UserScopeNotification.ServiceInfo();
      var status = service.status();
      info.setId(status != null && status.getServiceId() != null ? status.getServiceId() : service.serviceId());
      info.setUrl(service.getUrl());
      info.setType(status != null && status.getServiceType() != null ? status.getServiceType() : KlabService.Type.classify(service));
      if (status instanceof ServiceStatusImpl known) info.setStatus(known);
      if (info.getId() != null && info.getUrl() != null && info.getType() != null) {
        request.getServices().add(info);
      } else {
        Logging.INSTANCE.debug("Skipping incomplete service advertisement for " + service.getClass().getSimpleName()
            + ": id=" + info.getId() + ", url=" + info.getUrl() + ", type=" + info.getType());
      }
    }
    return request;
  }

  public boolean isAlive() {
    return client.isAlive();
  }

  @Override
  public boolean loadResources(ResourceSet resourceSet, Scope scope) {
    // TODO this can be done through the API so it should be provided, although there are so far
    //  no use cases for it. It's definitely an admin endpoint.
    throw new KlabUnimplementedException("loadResources() is not implemented on clients yet");
  }
}
