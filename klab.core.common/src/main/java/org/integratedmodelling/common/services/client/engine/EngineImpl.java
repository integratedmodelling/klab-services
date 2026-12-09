package org.integratedmodelling.common.services.client.engine;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.integratedmodelling.common.authentication.AnonymousEngineCertificate;
import org.integratedmodelling.common.authentication.Authentication;
import org.integratedmodelling.common.authentication.CertificateCatalog;
import org.integratedmodelling.common.authentication.CertificateInstallation;
import org.integratedmodelling.common.authentication.KlabCertificateImpl;
import org.integratedmodelling.common.authentication.scope.MessagingChannelImpl;
import org.integratedmodelling.common.distribution.DistributionTagCodec;
import org.integratedmodelling.common.distribution.StackImpl;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.services.client.scope.ClientScopeManager;
import org.integratedmodelling.common.services.client.scope.ClientUserScope;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.Klab;
import org.integratedmodelling.klab.api.authentication.KlabCertificate;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.configuration.Configuration;
import org.integratedmodelling.klab.api.configuration.PropertyHolder;
import org.integratedmodelling.klab.api.configuration.Setting;
import org.integratedmodelling.klab.api.configuration.Settings;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.engine.Engine;
import org.integratedmodelling.klab.api.engine.distribution.LocalInstance;
import org.integratedmodelling.klab.api.engine.distribution.Stack;
import org.integratedmodelling.klab.api.identities.Federation;
import org.integratedmodelling.klab.api.identities.Identity;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.*;

import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.objects.UserScopeNotification;
import org.integratedmodelling.klab.rest.EngineAuthenticationResponse;
import org.integratedmodelling.klab.rest.ServiceReference;

/** */
public class EngineImpl implements Engine, PropertyHolder {

  private static final long WORLDVIEW_UPDATE_INTERVAL_MINUTES = 5;
  private final AtomicBoolean online = new AtomicBoolean(false);
  private final AtomicBoolean booted = new AtomicBoolean(false);
  private final AtomicBoolean stopped = new AtomicBoolean(false);
  private volatile UserScope defaultUser;
  private final AtomicBoolean replacingCertificate = new AtomicBoolean();
  private volatile long authenticationGeneration;
  private final AtomicBoolean localServiceStartupRunning = new AtomicBoolean();
  private Pair<Identity, List<ServiceReference>> authData;
  private EngineAuthenticationResponse authenticationResponse;
  private final List<UserScope> users = new ArrayList<>();
  private final String serviceId = Utils.Names.shortUUID();
  private final Settings settings = SettingsImpl.forEngine();
  private ServiceMonitor serviceMonitor;
  private Federation federationData;
  private Consumer<Status> engineStatusMonitor;
  private BiConsumer<KlabService, KlabService.ServiceStatus> serviceStatusMonitor;
  private volatile boolean onlineStatusNotified = false;
  private final AtomicBoolean runtimeAuxiliaryCheckRunning = new AtomicBoolean(false);
  private Stack softwareStack;
  private Stack.Tag distributionTag = Stack.Tag.LATEST_STABLE;
  private String cliDistributionSelection;
  private Worldview worldview;
  private long lastWorldviewUpdate;
  private final boolean manageRuntimeAuxiliaries;
  private final ScopeAdvertisements scopeAdvertisements = new ScopeAdvertisements();

  public EngineImpl(
      Consumer<Status> engineStatusMonitor,
      BiConsumer<KlabService, KlabService.ServiceStatus> serviceStatusMonitor) {
    this(engineStatusMonitor, serviceStatusMonitor, true);
  }

  /** Construct a client whose runtime auxiliaries may be managed explicitly by its host. */
  public EngineImpl(
      Consumer<Status> engineStatusMonitor,
      BiConsumer<KlabService, KlabService.ServiceStatus> serviceStatusMonitor,
      boolean manageRuntimeAuxiliaries) {
    this.manageRuntimeAuxiliaries = manageRuntimeAuxiliaries;
    Configuration.INSTANCE.setDefaults(settings);
    this.serviceStatusMonitor = serviceStatusMonitor;
    this.engineStatusMonitor = engineStatusMonitor;
  }

  @Override
  public CompletableFuture<Observation> observeTable(String urn, ContextScope scope) {
    try {
      var model = TableObservation.model(urn, scope);
      var request = scope.withResolutionConstraints(TableObservation.constraint(model));
      return request.getService(RuntimeService.class).submit(TableObservation.builder(model, request).make(), request);
    } catch (RuntimeException failure) {
      return CompletableFuture.failedFuture(failure);
    }
  }

  public ServiceMonitor getServiceMonitor() {
    return serviceMonitor;
  }

  public UserScope getUser() {
    return !this.users.isEmpty() ? users.getFirst() : null;
  }

  @Override
  public List<UserScope> getUsers() {
    return users;
  }

  @Override
  public UserScope getOwner() {
    return defaultUser;
  }

  public Federation getFederation() {
    return federationData;
  }

  @Override
  public boolean shutdown() {

    stopped.set(true);
    scopeAdvertisements.close();
    booted.set(false);

    if (manageRuntimeAuxiliaries && serviceMonitor != null) {
      serviceMonitor.stopApplicationAuxiliaryServices();
    }
    ClientScopeManager.INSTANCE.close();

    return true;
  }

  @Override
  public int stopLocalServices() {
    var ret = serviceMonitor.stopLocalServices();
    // The language server is tied to the selected stack and must never survive a stack switch.
    // The monitor applies STOP_AUXILIARY_SERVICES to the database and broker internally.
    serviceMonitor.stopApplicationAuxiliaryServices();
    if (settings.get(Setting.EXIT_WHEN_STOPPING_SERVICES, Boolean.class)) {
      Executors.newScheduledThreadPool(1).schedule(() -> System.exit(0), 2, TimeUnit.SECONDS);
    }
    return ret;
  }

  @Override
  public boolean areLocalServicesStopped() {
    return serviceMonitor == null || serviceMonitor.areLocalProcessesStopped();
  }

  @Override
  public Stack getSoftwareStack() {
    return softwareStack;
  }

  @Override
  public boolean hasValidSoftwareStack() {
    return softwareStack != null
        && distributionTag != null
        && softwareStack.verify(distributionTag);
  }

  public void setDistributionTag(Stack.Tag distributionTag) {
    this.distributionTag = distributionTag;
    settings.set(Setting.CURRENT_DISTRIBUTION_TAG, DistributionTagCodec.encode(distributionTag));
  }

  static String serializeDistributionTag(Stack.Tag tag) {
    return DistributionTagCodec.encode(tag);
  }

  static Stack.Tag deserializeDistributionTag(String specification) {
    try {
      return DistributionTagCodec.decode(specification);
    } catch (RuntimeException invalidSpecification) {
      Logging.INSTANCE.warn(
          "Ignoring invalid persisted software distribution tag: " + specification);
      return null;
    }
  }

  @Override
  public boolean startAuxiliaryServices(KlabService.Type... types) {
    if (!localServiceStartupRunning.compareAndSet(false, true)) {
      throw new IllegalStateException("Local service startup is already in progress");
    }
    try {
      if (replacingCertificate.get()) throw new IllegalStateException("Certificate authentication is in progress");
      if (serviceMonitor == null || softwareStack == null || distributionTag == null) {
        return false;
      }
      if (types != null) {
        for (KlabService.Type type : types) {
          if (type == KlabService.Type.LANGUAGE_SERVER) {
            if (!serviceMonitor.startLSPServer(softwareStack, distributionTag, defaultUser)) {
              return false;
            }
          } else if (type == KlabService.Type.DATABASE || type == KlabService.Type.AMQP_BROKER) {
            if (!serviceMonitor.startAuxiliaryService(
                softwareStack, distributionTag, type, defaultUser)) {
              return false;
            }
          } else {
            throw new UnsupportedOperationException(
                "Auxiliary service type not yet supported: " + type);
          }
        }
        return true;
      }
      return false;
    } finally {
      localServiceStartupRunning.set(false);
    }
  }

  @Override
  public boolean stopAuxiliaryServices(KlabService.Type... types) {
    if (serviceMonitor == null || types == null) {
      return false;
    }
    for (var type : types) {
      if (type == KlabService.Type.LANGUAGE_SERVER) {
        serviceMonitor.stopLanguageServer();
      } else {
        throw new UnsupportedOperationException(
            "Targeted auxiliary shutdown is not supported for " + type);
      }
    }
    return true;
  }

  @Override
  public Stack.Tag getDistributionTag() {
    return distributionTag;
  }

  @Override
  public Map<KlabService.Type, KlabService> startLocalServices() {
    return startLocalServices(false);
  }

  public Map<KlabService.Type, KlabService> startLocalServices(boolean detached) {
    if (!localServiceStartupRunning.compareAndSet(false, true)) {
      throw new IllegalStateException("Local service startup is already in progress");
    }
    try {
      if (replacingCertificate.get()) throw new IllegalStateException("Certificate authentication is in progress");
      // this will force a re-advertising of services when they all come up, as long as the engine
      // becomes operational again only when the 4 local are available
      onlineStatusNotified = false;
      scopeAdvertisements.clear();
      if (detached) prepareLocalStack();
      return serviceMonitor.startLocalServices(softwareStack, distributionTag, defaultUser, detached);
    } finally {
      localServiceStartupRunning.set(false);
    }
  }

  @Override
  public LocalInstance getServiceInstance(KlabService.Type type) {
    return serviceMonitor.getServiceInstance(type);
  }

  @Override
  public void boot() {
    boot(null);
  }

  /** Boot the terminal client without resolving a distribution until lifecycle work needs it. */
  public void bootCli(boolean skipAuthentication) {
    boot(skipAuthentication);
  }

  /** Make the next terminal lifecycle command load the updated distribution catalog. */
  public void invalidateCliStack() {
    softwareStack = null;
    distributionTag = Stack.Tag.LATEST_STABLE;
  }

  private void boot(Boolean cliSkipAuthentication) {
    Klab.INSTANCE.setExecutionContext(
        new Klab.ExecutionContext(KlabService.Type.ENGINE) {
          @Override
          public String uptime() {
            return Utils.Time.formatDuration(getBootTime(), System.currentTimeMillis());
          }
        });

    if (this.defaultUser == null) {
      this.defaultUser = cliSkipAuthentication == null
          ? authenticate() : authenticateCliStartup(cliSkipAuthentication);
    }

    setupUserMessaging();
    if (cliSkipAuthentication == null) {
      loadLocalStack(settings.get(Setting.CURRENT_DISTRIBUTION_TAG, String.class));
      ensureRuntimeAuxiliariesForLocalRuntime(null);
    }
  }

  private void prepareLocalStack() {
    // The CLI holds the lifecycle lock here. Read selections made by another invocation.
    var persisted = SettingsImpl.forEngine().get(Setting.CURRENT_DISTRIBUTION_TAG, String.class);
    if (softwareStack == null || !Objects.equals(cliDistributionSelection, persisted)) {
      softwareStack = StackImpl.installed("klab", settings);
      cliDistributionSelection = persisted;
    }
    distributionTag =
        selectInstalledDistributionTag(softwareStack, settings, persisted, this::hasDeveloperGroup);
  }

  private void loadLocalStack(String persisted) {
    softwareStack = Stack.of("klab", settings);
    distributionTag = selectDistributionTag(softwareStack, settings, persisted, this::hasDeveloperGroup);
  }

  /** Resolve the saved selection or apply the engine's source, stable and developer defaults. */
  public static Stack.Tag selectDistributionTag(
      Stack stack, Settings settings, String persisted, BooleanSupplier developer) {
    var restoredTag = stack.resolve(deserializeDistributionTag(persisted));
    if (restoredTag != null && restoredTag.availableLocally()) {
      return restoredTag;
    }
    if (settings.get(Setting.USE_DEVELOPMENT_DISTRIBUTION_IF_AVAILABLE, Boolean.class)) {
      var source = stack.tags().stream().filter(tag -> tag.version() == Version.HEAD).findFirst();
      if (source.isPresent()) {
        return source.get();
      }
    }
    return developer.getAsBoolean() ? Stack.Tag.LATEST_DEVELOP : Stack.Tag.LATEST_STABLE;
  }

  /** Choose a build the CLI can use immediately, even when its preferred channel is absent. */
  public static Stack.Tag selectInstalledDistributionTag(
      Stack stack, Settings settings, String persisted, BooleanSupplier developer) {
    var preferred = selectDistributionTag(stack, settings, persisted, developer);
    if (preferred != Stack.Tag.LATEST_STABLE && preferred != Stack.Tag.LATEST_DEVELOP) {
      return preferred;
    }
    var resolved = stack.resolve(preferred);
    if (resolved != null && resolved.availableLocally()) {
      return resolved;
    }
    var installed = stack.tags().stream().filter(Stack.Tag::availableLocally).toList();
    if (preferred == Stack.Tag.LATEST_STABLE) {
      var stable = installed.stream().filter(tag -> "master".equals(tag.release())).findFirst();
      if (stable.isPresent()) {
        return stable.get();
      }
    }
    return installed.isEmpty() ? null : installed.getFirst();
  }

  public boolean hasDeveloperGroup() {
    return getUser().getUser().getGroups().stream()
        .anyMatch(group -> "DEVELOPERS".equals(group.getName()));
  }

  public CompletableFuture<Void> stopInstalledLocalServices() {
    prepareLocalStack();
    return serviceMonitor.stopInstalledServices(softwareStack, distributionTag);
  }

  private void setupUserMessaging() {
    // This instruments the user scope with the federation queues. Only meant for federation-wide
    // messaging. TODO check which queues are used and whether they should be persistent or not.
    // TODO probably the federation queue should be independent and temporary. Also check that
    // the session scope do not get instrumented at client side.
    var federation =
        this.defaultUser
            .getIdentity()
            .getData()
            .get(UserIdentity.FEDERATION_DATA_PROPERTY, Federation.class);

    /* No federation even with local services, which will message to downstream scopes */
    if (federation != null
        && !Federation.LOCAL_FEDERATION_ID.equals(federation.getId())
        && this.defaultUser instanceof MessagingChannelImpl messagingChannel) {
      messagingChannel.setupMessaging(
          federation, federation.getId(), messagingChannel.defaultQueues());
    }

  }

  private void notifyLocalEngine(Engine.Status status) {

    ensureRuntimeAuxiliariesForLocalRuntime(status);

    if (engineStatusMonitor != null) {
      engineStatusMonitor.accept(status);
    }
    if (!onlineStatusNotified
        && status.getCondition() != Status.EngineCondition.TRANSITIONING
        && status.isOperational()) {
      // Subsequent service changes refresh the advertisement for every online peer.
      onlineStatusNotified = true;
      notifyScopeToServices(defaultUser);
    }
  }

  private void ensureRuntimeAuxiliariesForLocalRuntime(Engine.Status status) {
    if (!manageRuntimeAuxiliaries || replacingCertificate.get()) return;
    if (serviceMonitor == null || softwareStack == null || distributionTag == null) {
      return;
    }
    if (status != null) {
      var runtimeProvision = status.getServicesProvision().get(KlabService.Type.RUNTIME);
      if (runtimeProvision == null || !runtimeProvision.isLocal()) {
        return;
      }
    }
    if (runtimeAuxiliaryCheckRunning.compareAndSet(false, true)) {
      // Pair with the install guard without taking engine locks in status callbacks.
      if (replacingCertificate.get()) {
        runtimeAuxiliaryCheckRunning.set(false);
        return;
      }
      Thread.ofVirtual()
          .name("klab-runtime-auxiliary-ensure")
          .start(
              () -> {
                try {
                  serviceMonitor.ensureRuntimeAuxiliaryServices(
                      softwareStack, distributionTag, defaultUser);
                } catch (Throwable throwable) {
                  Logging.INSTANCE.error(throwable);
                } finally {
                  runtimeAuxiliaryCheckRunning.set(false);
                }
              });
    }
  }

  private synchronized void notifyScopeToServices(UserScope userScope) {

    var request = createScopeNotification(userScope);

    for (var service : getUser().getServices(KlabService.class)) {
      if (service instanceof BaseServiceClient client) {
        scopeAdvertisements.submit(client, request);
      }
    }
    scopeAdvertisements.deliverPending();
  }

  private UserScopeNotification createScopeNotification(UserScope userScope) {
    return BaseServiceClient.scopeNotification(userScope, serviceMonitor == null
        ? userScope.getServices(KlabService.class) : serviceMonitor.getAllServices(KlabService.class));
  }

  private void notifyLocalService(
      KlabService klabService, KlabService.ServiceStatus serviceStatus) {
    if (serviceStatusMonitor != null) {
      serviceStatusMonitor.accept(klabService, serviceStatus);
    }
    if (defaultUser != null
        && onlineStatusNotified
        && serviceStatus != null
        && serviceStatus.isOperational()
        && serviceStatus.getServiceId() != null) {
      // Every peer needs the updated topology, including peers already notified at startup.
      notifyScopeToServices(defaultUser);
    }
  }

  @Override
  public UserScope authenticate() {
    return authenticate(null);
  }

  @Override
  public synchronized UserScope authenticate(KlabCertificate certificate) {
    if (this.defaultUser != null) {
      return this.defaultUser;
    }

    var data =
        certificate == null
            ? Authentication.INSTANCE.authenticate(settings)
            : Authentication.INSTANCE.authenticate(certificate, settings);
    return activateAuthentication(data, Authentication.INSTANCE.getLastEngineAuthenticationResponse());
  }

  /**
   * Establish the initial CLI identity. Only the invocation's explicit skip flag bypasses
   * an installed certificate, leaving the persisted engine preferences untouched.
   */
  private synchronized UserScope authenticateCliStartup(boolean skipAuthentication) {
    if (defaultUser != null) return defaultUser;
    var file = certificateDirectory().resolve(KlabCertificate.DEFAULT_ENGINE_CERTIFICATE_FILENAME);
    var certificate = !skipAuthentication && Files.isRegularFile(file)
        ? KlabCertificateImpl.createFromFile(file.toFile())
        : new AnonymousEngineCertificate();
    var data = Authentication.INSTANCE.authenticateCertificate(certificate, settings);
    return activateAuthentication(data, Authentication.INSTANCE.getLastEngineAuthenticationResponse());
  }

  /** Activate the installed certificate from an already started anonymous CLI session. */
  public UserScope loginWithInstalledCertificate() {
    beginCertificateChange();
    try {
      synchronized (this) {
        requireStoppedLocalServices();
        var file = certificateDirectory().resolve(KlabCertificate.DEFAULT_ENGINE_CERTIFICATE_FILENAME);
        if (!Files.isRegularFile(file)) throw new IllegalStateException("No k.LAB certificate is installed");
        var certificate = KlabCertificateImpl.createFromFile(file.toFile());
        var candidate = Authentication.INSTANCE.authenticateCertificate(certificate, settings);
        var response = Authentication.INSTANCE.getLastEngineAuthenticationResponse();
        if (!(candidate.getFirst() instanceof UserIdentity identity)
            || !identity.isAuthenticated() || identity.isAnonymous()) {
          throw new IllegalStateException("The installed certificate could not authenticate");
        }
        requireStoppedLocalServices();
        return switchAuthentication(certificateCatalog(), file, candidate, response, false);
      }
    } catch (IOException failure) {
      throw new IllegalStateException("Cannot activate the installed certificate", failure);
    } finally {
      replacingCertificate.set(false);
    }
  }

  private UserScope activateAuthentication(
      Pair<Identity, List<ServiceReference>> data, EngineAuthenticationResponse response) {
    this.authData = data;
    this.authenticationResponse = response;
    if (this.authenticationResponse == null
        && authData.getFirst() instanceof UserIdentity user
        && user.isAuthenticated()
        && !user.isAnonymous()) {
      Logging.INSTANCE.warn(
          "Authenticated engine user "
              + user.getUsername()
              + " has no hub authentication response available for local service startup handoff");
    }

    /*
     * If user is federated, we don't start the local broker. Otherwise, we set up a local
     * federated identity and tell the runtime service to create an embedded broker on the default
     * URL and port.
     *
     * FIXME check if this still applies (federation is a group)
     */
    this.federationData =
        authData.getFirst().getData().get(UserIdentity.FEDERATION_DATA_PROPERTY, Federation.class);

    if (federationData == null
        || federationData.getBroker() == null
        || federationData.getBroker().isBlank()) {
      federationData = Federation.local();
    }

    // The synthetic local federation is part of the user's effective execution identity. Scope
    // creation and agent instrumentation happen after authentication and must not depend on the
    // later UI callback that announces an operational Runtime.
    authData.getFirst().getData().put(UserIdentity.FEDERATION_DATA_PROPERTY, federationData);

    /* federation must be already established at this point */
    this.defaultUser = new ClientUserScope((UserIdentity) authData.getFirst(), this);

    this.users.add(this.defaultUser);
    long generation = authenticationGeneration;
    this.serviceMonitor =
        new ServiceMonitor(
            this.defaultUser,
            settings,
            true,
            authData.getSecond(),
            (service, status) -> {
              synchronized (EngineImpl.this) {
                if (generation == authenticationGeneration) notifyLocalService(service, status);
              }
            },
            status -> {
              synchronized (EngineImpl.this) {
                if (generation == authenticationGeneration) notifyLocalEngine(status);
              }
            },
            manageRuntimeAuxiliaries);
    this.serviceMonitor.setLocalAuthenticationResponse(this.authenticationResponse);

    return this.defaultUser;
  }

  @Override
  public boolean canChangeCertificate() {
    return !replacingCertificate.get() && !localServiceActivity();
  }

  private boolean localServiceActivity() {
    var monitor = serviceMonitor;
    return localServiceStartupRunning.get() || runtimeAuxiliaryCheckRunning.get()
        || (monitor != null && monitor.hasActiveLocalServices());
  }

  private void requireStoppedLocalServices() {
    if (localServiceActivity()) {
      throw new IllegalStateException("Stop all local services before changing certificates");
    }
  }

  private CertificateCatalog certificateCatalog() {
    return new CertificateCatalog(certificateDirectory());
  }

  @Override
  public List<String> getCertificateUsers() {
    try {
      return List.copyOf(certificateCatalog().entries().keySet());
    } catch (IOException e) {
      throw new IllegalStateException("Cannot read the certificate catalog", e);
    }
  }

  @Override
  public String importCertificate(File file) {
    beginCertificateChange();
    try {
      synchronized (this) {
        requireStoppedLocalServices();
        return certificateCatalog().importCertificate(file == null ? null : file.toPath());
      }
    } catch (IOException e) {
      throw new IllegalStateException("Cannot save the certificate", e);
    } finally {
      replacingCertificate.set(false);
    }
  }

  @Override
  public UserScope switchCertificateUser(String username) {
    beginCertificateChange();
    try {
      synchronized (this) {
        requireStoppedLocalServices();
        var catalog = certificateCatalog();
        var source = username == null ? null : catalog.entries().get(username);
        if (source == null) throw new IllegalArgumentException("No saved certificate for " + username);
        var certificate = KlabCertificateImpl.createFromFile(source.toFile());
        if (!certificate.isValid()) {
          throw new IllegalArgumentException("The certificate for " + username + " is invalid or expired");
        }
        var candidate = Authentication.INSTANCE.authenticateCertificate(certificate, settings);
        var response = Authentication.INSTANCE.getLastEngineAuthenticationResponse();
        if (!(candidate.getFirst() instanceof UserIdentity identity)
            || !identity.isAuthenticated() || identity.isAnonymous()
            || !username.equals(identity.getUsername())) {
          throw new IllegalStateException("Could not authenticate " + username + " with the saved certificate");
        }
        requireStoppedLocalServices();
        return switchAuthentication(catalog, source, candidate, response, true);
      }
    } catch (IOException e) {
      throw new IllegalStateException("Cannot activate the saved certificate", e);
    } finally {
      replacingCertificate.set(false);
    }
  }

  private UserScope switchAuthentication(CertificateCatalog catalog, Path source,
      Pair<Identity, List<ServiceReference>> candidate, EngineAuthenticationResponse response,
      boolean updateAnonymousSetting) throws IOException {
    var previousData = authData;
    var previousResponse = authenticationResponse;
    boolean anonymous = updateAnonymousSetting && settings.get(Setting.LOGIN_ANONYMOUSLY, Boolean.class);
    var directory = certificateDirectory();
    catalog.retainActiveCertificate();
    var installation = source.equals(directory.resolve("klab.cert"))
        ? null : CertificateInstallation.install(source, directory);
    boolean disconnecting = false;
    UserScope result;
    try {
      if (anonymous) settings.set(Setting.LOGIN_ANONYMOUSLY, false).get();
      disconnecting = true;
      disconnectAuthentication();
      result = activateAuthentication(candidate, response);
      setupUserMessaging();
    } catch (Exception failure) {
      try {
        if (installation != null) installation.restore();
      } catch (IOException recovery) {
        failure.addSuppressed(recovery);
      }
      try {
        if (disconnecting) {
          disconnectAuthentication();
          if (previousData != null) {
            activateAuthentication(previousData, previousResponse);
            setupUserMessaging();
          }
        }
      } catch (Exception recovery) {
        failure.addSuppressed(recovery);
      }
      try {
        if (anonymous) settings.set(Setting.LOGIN_ANONYMOUSLY, true).get();
      } catch (Exception recovery) {
        failure.addSuppressed(recovery);
      }
      if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
      throw new IllegalStateException("Could not activate the authenticated user", failure);
    }

    if (installation != null && installation.backup() != null) {
      try {
        Files.deleteIfExists(installation.backup());
      } catch (IOException e) {
        Logging.INSTANCE.warn("Could not remove the temporary certificate backup", e);
      }
    }
    return result;
  }

  private void beginCertificateChange() {
    if (!replacingCertificate.compareAndSet(false, true)) {
      throw new IllegalStateException("Certificate authentication is already in progress");
    }
  }

  @Override
  public UserScope installCertificate(File file) {
    beginCertificateChange();
    try {
      synchronized (this) {
        requireStoppedLocalServices();
        if (file == null || !CertificateInstallation.accepts(file.toPath())) {
          throw new IllegalArgumentException("Drop one readable file named klab.cert or starting with klab.cert");
        }
        var certificate = KlabCertificateImpl.createFromFile(file);
        try {
          if (!certificate.isValid() || certificate.getType() != KlabCertificate.Type.ENGINE
              || certificate.getProperty(KlabCertificate.KEY_CERTIFICATE) == null) {
            throw new IllegalArgumentException("Invalid certificate contents");
          }
        } catch (RuntimeException invalid) {
          throw new IllegalArgumentException("The file is not a valid k.LAB engine certificate", invalid);
        }
        var installation = CertificateInstallation.install(
            file.toPath(), certificateDirectory());
        boolean anonymous = settings.get(Setting.LOGIN_ANONYMOUSLY, Boolean.class);
        try {
          disconnectAuthentication();
          settings.set(Setting.LOGIN_ANONYMOUSLY, false).get();
          var result = authenticate();
          setupUserMessaging();
          return result;
        } catch (Exception failure) {
          try {
            disconnectAuthentication();
            installation.restore();
            settings.set(Setting.LOGIN_ANONYMOUSLY, anonymous).get();
            authenticate();
            setupUserMessaging();
          } catch (Exception recovery) {
            failure.addSuppressed(recovery);
          }
          throw new IllegalStateException("Certificate authentication failed; the previous certificate was retained as a backup", failure);
        }
      }
    } catch (IOException e) {
      throw new IllegalStateException("Cannot install the certificate", e);
    } finally {
      replacingCertificate.set(false);
    }
  }

  protected Path certificateDirectory() {
    return Configuration.INSTANCE.getDataPath().toPath();
  }

  private void disconnectAuthentication() {
    authenticationGeneration++;
    scopeAdvertisements.clear();
    ClientScopeManager.INSTANCE.disconnect(this);
    if (serviceMonitor != null) serviceMonitor.disconnect();
    for (var user : List.copyOf(users)) user.close();
    users.clear();
    defaultUser = null;
    serviceMonitor = null;
    authData = null;
    authenticationResponse = null;
    federationData = null;
    worldview = null;
    lastWorldviewUpdate = 0;
    onlineStatusNotified = false;
    online.set(false);
  }

  @Override
  public boolean isOnline() {
    return this.online.get();
  }

  @Override
  public String configurationPath() {
    return "engine/client";
  }

  private boolean isStopped() {
    return this.stopped.get();
  }

  public String serviceId() {
    return serviceId;
  }

  @Override
  public Settings getSettings() {
    return settings;
  }

  public boolean resetWorldview() {
    var ret = this.worldview != null;
    this.worldview = null;
    return ret;
  }

  public Worldview getWorldview() {

    if (worldview == null) {

      var resources =
          Utils.Resources.queryResources(
              this.defaultUser,
              ResourcesService.class,
              // FIXME use the worldview ID from the certificate
              service ->
                  service.resolve("imod", KlabAsset.KnowledgeClass.WORLDVIEW, this.defaultUser));

      if (resources.isEmpty() || Utils.Notifications.hasErrors(resources.getNotifications())) {
        return Worldview.empty(resources.getNotifications().toArray(Notification[]::new));
      }

      this.worldview = Utils.Resources.collectWorldview(resources, this.defaultUser);
      this.lastWorldviewUpdate = System.currentTimeMillis();

    } else if (Duration.ofMillis(System.currentTimeMillis() - lastWorldviewUpdate).toMinutes()
        > WORLDVIEW_UPDATE_INTERVAL_MINUTES) {
      this.worldview.update(this.defaultUser);
      this.lastWorldviewUpdate = System.currentTimeMillis();
    }

    return this.worldview;
  }
}
