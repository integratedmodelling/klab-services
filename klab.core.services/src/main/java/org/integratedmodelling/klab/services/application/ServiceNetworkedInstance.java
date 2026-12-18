package org.integratedmodelling.klab.services.application;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.File;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import javax.annotation.PreDestroy;
import org.integratedmodelling.common.authentication.KlabCertificateImpl;
import org.integratedmodelling.common.authentication.Authentication;
import org.integratedmodelling.common.authentication.scope.ChannelImpl;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.services.application.security.HubWebAuthentication;
import org.integratedmodelling.klab.api.authentication.KlabCertificate;
import org.integratedmodelling.klab.api.branding.Branding;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.identities.Identity;
import org.integratedmodelling.klab.api.identities.PartnerIdentity;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.api.services.runtime.Channel;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.rest.ServiceReference;
import org.integratedmodelling.klab.services.ServiceInstance;
import org.integratedmodelling.klab.services.application.security.ServiceAuthorizationManager;
import org.integratedmodelling.klab.services.application.web.WebUiConfiguration;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.services.base.BaseService;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Abstract wrapper for a {@link org.integratedmodelling.klab.api.services.KlabService} that is
 * served as an online service through REST endpoints handled by Spring controllers. The base
 * packages scanned below should be ALSO present in the final derived class, which should add its
 * own. That way all services can use the same security model and present the same common API.
 *
 * <p>The {@link org.integratedmodelling.klab.api.scope.ServiceScope} is produced using a service
 * certificate located in the configured service dataspace. If that isn't available, the service
 * will use the strategy from the superclass and will only be available within the local network if
 * the user is authenticated, or the local machine if anonymous.
 */
@Component
// TODO remove the argument when all gson dependencies are the same (probably never)
@EnableAutoConfiguration(
    exclude = {org.springframework.boot.autoconfigure.gson.GsonAutoConfiguration.class})
// These must be repeated in any derived class
@ComponentScan(
    basePackages = {
      "org.integratedmodelling.klab.services.application.security",
      "org.integratedmodelling.klab.services.application.ui",
      "org.integratedmodelling.klab.services.messaging",
      "org.integratedmodelling.klab.services.application.controllers"
    })
public abstract class ServiceNetworkedInstance<T extends BaseService> extends ServiceInstance<T>
    implements WebMvcConfigurer, InitializingBean {

  /*
   * overridden through properties in application.yml, if only it worked.
   * TODO take from certificate
   */
  private String version = Version.CURRENT;
  private String basePackage = "org.integratedmodelling.klab.services.reasoner.controllers";
  private String title = "k.LAB Reasoner API";
  private String description =
      "API documentation for the k.LAB reasoner service. POST methods use valid "
          + "concepts obtained through the resolve endpoints.";
  private String contactName = "Integrated Modelling Partnership";
  private String contactEmail = "info@integratedmodelling.org";
  @Autowired private ConfigurableApplicationContext applicationContext;
  @Autowired private Environment environment;
  @Autowired protected ServiceAuthorizationManager authorizationManager;
  @Autowired private HubWebAuthentication webAuthentication;
  @Autowired protected ApplicationAvailability applicationAvailability;
  private SimpMessagingTemplate webSocket;

  @Override
  protected Pair<Identity, List<ServiceReference>> authenticateService() {
    /*
     * TODO lookup service certificate in configuration path; if found, use that to build the
     * identity. Otherwise proceed as per default. If service is certified, record the privileges
     * and adjust the service scope.
     */
    File cert = getStartupOptions().getCertificateFile();
    if (cert.isFile()) {
      KlabCertificate certificate = KlabCertificateImpl.createFromFile(cert);
      if (!certificate.isValid()) {
        throw new KlabAuthorizationException(
            "Certificate is invalid: " + certificate.getInvalidityCause());
      }
      return authorizationManager.authenticateService(certificate, getStartupOptions());
    }
    File config =
        new File(
            BaseService.getConfigurationDirectory(getStartupOptions())
                + File.separator
                + KlabCertificate.DEFAULT_SERVICE_CERTIFICATE_FILENAME);
    if (config.isFile()) {
      return authorizationManager.authenticateService(
          KlabCertificateImpl.createFromFile(config), getStartupOptions());
    }
    var identity = super.authenticateService();
    var authentication = Authentication.INSTANCE.getLastEngineAuthenticationResponse();
    if (authentication != null && authentication.getHub() != null) {
      var hub = authentication.getHub();
      var url =
          hub.getUrls() == null
              ? null
              : hub.getUrls().stream()
                  .filter(Objects::nonNull)
                  .filter(candidate -> candidate.regionMatches(true, 0, "https://", 0, 8))
                  .findFirst()
                  .orElse(null);
      webAuthentication.configureHub(url, hub.getId());
    }
    return identity;
  }

  @Override
  protected ServiceScope createServiceScope() {
    var ret = super.createServiceScope();
    // TODO if we're certified, adjust the scope's locality and service discovery capabilities
    ret.setLocality(ServiceScope.Locality.LOCALHOST);
    if (ret.getIdentity() instanceof UserIdentity user && !user.isAnonymous()) {
      ret.setLocality(ServiceScope.Locality.LAN);
    } else if (ret.getIdentity() instanceof PartnerIdentity) {
      ret.setLocality(ServiceScope.Locality.WAN);
    }
    /* else if certified by partner/institution and configured for cloud, set to WAN */
    return ret;
  }

  @Override
  public void afterPropertiesSet() throws Exception {
    authorizationManager.setKlabService(() -> this);
    super.start(
        environment.getRequiredProperty("klab.service.options", ServiceStartupOptions.class));
  }

  /**
   * Call this in main() using the concrete subclass of ServiceNetworkedInstance and the desired
   * startup options.
   *
   * @param cls
   * @param options
   * @return
   */
  public static boolean start(
      Class<? extends ServiceNetworkedInstance<?>> cls, ServiceStartupOptions options) {

    options.prepareDataRoot();
    File logDirectory = BaseService.getConfigurationSubdirectory(options, "logs");
    File logFile =
        new File(
            logDirectory + File.separator + options.getServiceType().name().toLowerCase() + ".log");

    try {
      SpringApplication app = new SpringApplication(cls);
      Map<String, Object> props = new HashMap<>();
      String filePattern =
          "[%d{yyyy-MM-dd HH:mm:ss.SSS}] - ${PID:- } %-5level [%thread] --- %logger{39}: %msg%n";
      String rolloverPattern = "${LOG_FILE}.%d{yyyy-MM-dd}.%i";
      String loggingConfig = "classpath:klab-service-logback.xml";

      /*
       * Logging is initialized very early in the Spring lifecycle; set system properties explicitly
       * so every service picks up the same file format and rolling policy.
       */
      System.setProperty("logging.config", loggingConfig);
      System.setProperty("logging.file.name", logFile.toPath().toString());
      System.setProperty("logging.pattern.file", filePattern);
      System.setProperty("logging.logback.rollingpolicy.file-name-pattern", rolloverPattern);
      System.setProperty("logging.logback.rollingpolicy.max-file-size", "10MB");
      System.setProperty("logging.logback.rollingpolicy.max-history", "10");
      System.setProperty("logging.logback.rollingpolicy.total-size-cap", "100MB");
      System.setProperty("logging.async.file.queue-size", "2048");
      System.setProperty("logging.async.file.max-flush-time-ms", "1000");
      System.setProperty("logging.async.console.queue-size", "512");
      System.setProperty("logging.async.console.max-flush-time-ms", "500");

      props.put("klab.service.options", options);
      props.put("server.port", "" + options.getPort());
      props.put("spring.main.banner-mode", "off");
      props.put("logging.config", loggingConfig);
      props.put("logging.file.name", logFile.toPath().toString());
      props.put("logging.pattern.file", filePattern);
      props.put("logging.logback.rollingpolicy.file-name-pattern", rolloverPattern);
      props.put("logging.logback.rollingpolicy.max-file-size", "10MB");
      props.put("logging.logback.rollingpolicy.max-history", "10");
      props.put("logging.logback.rollingpolicy.total-size-cap", "100MB");
      props.put("logging.async.file.queue-size", "2048");
      props.put("logging.async.file.max-flush-time-ms", "1000");
      props.put("logging.async.console.queue-size", "512");
      props.put("logging.async.console.max-flush-time-ms", "500");
      props.put("server.servlet.contextPath", options.getContextPath());
      props.put("spring.servlet.multipart.max-file-size", options.getMaxMultipartFileSize());
      props.put("spring.servlet.multipart.max-request-size", options.getMaxMultipartRequestSize());
      app.setDefaultProperties(props);
      app.run(options.getArguments());
      System.out.println("\n" + Branding.SERVICE_BANNER);
      System.out.println(
          "\nStartup successful: "
              + "k.LAB service "
              + options.getContextPath().toUpperCase()
              + " v"
              + Version.CURRENT
              + " on "
              + new Date());
      String url;
      try {
        URL serviceHostUrl = (new URI(options.getServiceHostUrl())).toURL();
        if (Utils.URLs.isLocalHost(serviceHostUrl)) {
          url = options.getServiceHostUrl() + ":" + options.getPort() + options.getContextPath();
        } else {
          url = serviceHostUrl.toString();
        }
      } catch (MalformedURLException | URISyntaxException e) {
        throw new KlabIllegalStateException(e);
      }
      System.out.println("Capabilities: " + url + ServicesAPI.CAPABILITIES);
    } catch (Throwable e) {
      Logging.INSTANCE.error(e);
      return false;
    }
    return true;
  }

  @Bean
  public ObjectMapper objectMapper() {
    ObjectMapper objectMapper =
        new ObjectMapper()
            .enable(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
            .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
            .enable(SerializationFeature.WRITE_NULL_MAP_VALUES);
    // objectMapper.getSerializerProvider().setNullKeySerializer(new Jsr310NullKeySerializer());
    JacksonConfiguration.configureObjectMapperForKlabTypes(objectMapper);
    return objectMapper;
  }

  protected Channel createChannel(UserIdentity identity) {
    // this channel will be fed a Websockets template supplier for pairing with remote scopes
    return new ChannelImpl(identity) {
      @Override
      public String getDispatchId() {
        return klabService().serviceId();
      }
    };
  }

  private void setPropertiesFromEnvironment(Environment environment) {
    MutablePropertySources propSrcs = ((ConfigurableEnvironment) environment).getPropertySources();
    StreamSupport.stream(propSrcs.spliterator(), false)
        .filter(ps -> ps instanceof EnumerablePropertySource)
        .map(ps -> ((EnumerablePropertySource) ps).getPropertyNames())
        .flatMap(Arrays::<String>stream)
        .forEach(
            propName -> {
              if (propName.contains("klab.")) {
                ServiceConfiguration.INSTANCE
                    .getProperties()
                    .setProperty(propName, environment.getProperty(propName));
              }
            });
  }

  @PreDestroy
  public void stopService() {
    Logging.INSTANCE.info("Stopping service...");
    super.stop();
  }

  public void shutdown() {
    Logging.INSTANCE.info(klabService().serviceName() + " shutting down in 5 seconds...");
    var executor = Executors.newSingleThreadScheduledExecutor();
    try {
      executor.schedule(
          () -> {
            int exitCode = SpringApplication.exit(applicationContext, () -> 0);
            System.exit(exitCode);
          },
          5,
          TimeUnit.SECONDS);
    } catch (Throwable t) {
      // just exit
      System.exit(255);
    } finally {
      // Retain the delayed task, but release this HTTP request before Tomcat drains requests.
      // ExecutorService.close() would wait here for the task that shuts down this very server.
      executor.shutdown();
    }
  }

  /**
   * Build the public configuration consumed by the shared Vue dashboard. Derived service
   * applications customize it by overriding {@link #configureWebUi(WebUiConfiguration.Builder)}.
   */
  public WebUiConfiguration webUiConfiguration() {
    var builder =
        WebUiConfiguration.builder(serviceType())
            .keycloak(
                environment.getProperty("klab.webui.keycloak.url"),
                environment.getProperty("klab.webui.keycloak.realm", "im"),
                environment.getProperty("klab.webui.keycloak.client-id", "k.LAB"))
            .link("OpenAPI", "swagger-ui/index.html", false);
    configureWebUi(builder);
    configureComponentWebUi(builder);
    return builder.build();
  }

  protected void configureComponentWebUi(WebUiConfiguration.Builder builder) {
    var registry = klabService().getComponentRegistry();
    if (registry != null) registry.configureWebUi(builder);
  }

  public Optional<ComponentRegistry.WebUiResource> componentWebUiResource(
      String componentId, String revision, String path) {
    var registry = klabService().getComponentRegistry();
    return registry == null ? Optional.empty() : registry.getWebUiResource(componentId, revision, path);
  }

  /** Hook for a concrete Spring service to add dashboard panels, links, and branding. */
  protected void configureWebUi(WebUiConfiguration.Builder dashboard) {}

  @Override
  public void addInterceptors(InterceptorRegistry registry) {

    /**
     * Handle maintenance mode and wait mode, defaulting to maintenance mode after configurable
     * timeout
     */
    registry.addInterceptor(
        new HandlerInterceptor() {
          @Override
          public boolean preHandle(
              HttpServletRequest request, HttpServletResponse response, Object handler)
              throws Exception {
            if (!klabService().serviceScope().isAvailable()) {
              // response.sendRedirect(maintenanceMapping); return false;
            } else if (!klabService().serviceScope().isBusy()) {
              // TODO wait a configurable interval; if it's still not available, redirect, otherwise
            }
            return HandlerInterceptor.super.preHandle(request, response, handler);
          }
        });
  }

  @Bean
  public BCryptPasswordEncoder bCryptPasswordEncoder() {
    return new BCryptPasswordEncoder();
  }

  /**
   * Called by the scope controller after injection so we can send the handler to the channel.
   *
   * @param webSocket
   */
  public void setMessagingTemplate(SimpMessagingTemplate webSocket) {
    this.webSocket = webSocket;
  }
}
