package org.integratedmodelling.klab.api.configuration;

import java.io.File;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.klab.api.engine.distribution.Distribution;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.utils.Utils;

/**
 * Settings for all products (engine, modeler, services, user etc.) that can be changed at runtime
 * through the CLI or the API. The {@link Settings} class implements the logic for storage and
 * retrieval.
 *
 * <p>By convention, any setting whose value class is {@link java.util.Map} works as an "action":
 * when that is set, the accompanying data map are the parameters to be sent. If the map contains a
 * "result" field, the type of the result sets the return value of the operation.
 */
public enum Setting {
  EMAIL_ENABLED(Page.EMAIL, "Enable outgoing email when SMTP and sender are configured", Boolean.class, false,
      EnumSet.allOf(KlabService.Type.class)),
  EMAIL_SMTP_HOST(Page.EMAIL, "SMTP server hostname", String.class, "",
      EnumSet.allOf(KlabService.Type.class)),
  EMAIL_SMTP_PORT(Page.EMAIL, "SMTP server port (typically 587 for STARTTLS or 465 for SSL)", Integer.class, 587,
      EnumSet.allOf(KlabService.Type.class)) {
    @Override public boolean validate(Object value) {
      return value instanceof Integer port && port > 0 && port <= 65535;
    }
  },
  EMAIL_FROM_ADDRESS(Page.EMAIL, "Email address used as the sender", String.class, "",
      EnumSet.allOf(KlabService.Type.class)),
  EMAIL_FROM_NAME(Page.EMAIL, "Optional sender display name", String.class, "",
      EnumSet.allOf(KlabService.Type.class)),
  EMAIL_REPLY_TO(Page.EMAIL, "Optional reply-to email address", String.class, "",
      EnumSet.allOf(KlabService.Type.class)),
  EMAIL_AUTHENTICATION(Page.EMAIL, "Authenticate to the SMTP server", Boolean.class, true,
      EnumSet.allOf(KlabService.Type.class)),
  EMAIL_USERNAME(Page.EMAIL, "SMTP authentication username", String.class, "",
      EnumSet.allOf(KlabService.Type.class)),
  EMAIL_PASSWORD(Page.EMAIL, "SMTP authentication password or application password", String.class, "",
      EnumSet.allOf(KlabService.Type.class)),
  EMAIL_SECURITY(Page.EMAIL, "SMTP security: STARTTLS (required), SSL (implicit TLS), or NONE", String.class, "STARTTLS",
      EnumSet.allOf(KlabService.Type.class)) {
    @Override public boolean validate(Object value) {
      return value instanceof String mode && Set.of("STARTTLS", "SSL", "NONE").contains(mode);
    }
  },
  EMAIL_CONNECTION_TIMEOUT_MS(Page.EMAIL, "SMTP connection timeout in milliseconds", Integer.class, 10000,
      EnumSet.allOf(KlabService.Type.class)) {
    @Override public boolean validate(Object value) { return value instanceof Integer timeout && timeout > 0; }
  },
  EMAIL_READ_TIMEOUT_MS(Page.EMAIL, "SMTP read timeout in milliseconds", Integer.class, 10000,
      EnumSet.allOf(KlabService.Type.class)) {
    @Override public boolean validate(Object value) { return value instanceof Integer timeout && timeout > 0; }
  },
  EMAIL_WRITE_TIMEOUT_MS(Page.EMAIL, "SMTP write timeout in milliseconds", Integer.class, 10000,
      EnumSet.allOf(KlabService.Type.class)) {
    @Override public boolean validate(Object value) { return value instanceof Integer timeout && timeout > 0; }
  },
  POLLING(
      Page.SERVICES,
      "Enable or disable server polling in all service clients",
      Boolean.class,
      true),
  POLLING_INTERVAL_LOCAL(
      Page.SERVICES,
      "Set the service polling interval for local services in seconds",
      Integer.class,
      5),
  POLLING_INTERVAL_REMOTE(
      Page.SERVICES,
      "Set the service polling interval for remote services in seconds",
      Integer.class,
      10),
  DO_NOT_CREATE_A_DEFAULT_OBSERVER(
      Page.GENERAL,
      "Do not create a default observer for a connected digital twin",
      Boolean.class,
      false),
  FORCE_INDIVIDUAL_OBSERVER(
      Page.GENERAL,
      "Create an individual observer for the connected digital twin even when the user is federated",
      Boolean.class,
      false),
  NOTIFICATIONS_CACHED(Page.APPEARANCE, "Number of notifications to keep", Integer.class, 100),
  WORK_DIRECTORY(
      Page.GENERAL,
      "The directory where all k.LAB files are stored",
      File.class,
      new File(
          System.getProperty("user.home") + File.separator + Configuration.KLAB_RELATIVE_WORK_PATH),
      true),
  MONOSPACE_FONT(
      Page.APPEARANCE,
      "The font to use for the monospaced text in the modeler",
      String.class,
      Utils.OS.get() == Utils.OS.WIN ? "Consolas" : "Monospaced"),
  RUN_DIRECTORY(
      Page.GENERAL,
      "The directory where PIDs and other runtime files are stored",
      File.class,
      new File(System.getProperty("user.home") + File.separator + ".klab" + File.separator + "run"),
      true),
  DISTRIBUTION_DIRECTORY(
      Page.GENERAL,
      "The directory where k.LAB distribution files will be stored. Contents will be large.",
      File.class,
      new File(
          System.getProperty("user.home")
              + File.separator
              + ".klab"
              + File.separator
              + "distribution"),
      true),
  NUMBER_OF_DISTRIBUTION_TO_KEEP(
      Page.GENERAL,
      "The number of previous k.LAB distributions to keep on disk when updating to a new one.",
      Integer.class,
      1),
  // WARNING: this is used in the graphdb local service without importing the setting. If changed,
  // the graphdb service will need to be updated to use the new setting.
  DATABASE_DIRECTORY(
      Page.SERVICES,
      "The directory where the graph database for local runtime will be hosted.",
      File.class,
      new File(
          System.getProperty("user.home")
              + File.separator
              + ".klab"
              + File.separator
              + "services"
              + File.separator
              + "graphdb"),
      true),
  UNDOCK_INSPECTOR(
      Page.GENERAL, "Show the inspector view in undocked state by default", Boolean.class, false),
  CERTIFICATE_FILE(
      Page.GENERAL,
      "The certificate file to use to connect to the k.LAB network",
      File.class,
      new File(
          System.getProperty("user.home")
              + File.separator
              + ".klab"
              + File.separator
              + "klab.cert")),
  LAUNCH_PRODUCT(
      Page.GENERAL,
      "Launch local services automatically if a distribution is available",
      Boolean.class,
      false),
  EXIT_WHEN_STOPPING_SERVICES(
      Page.GENERAL,
      "Close main and aux services and exit the engine/modeler on local services stop",
      Boolean.class,
      false),
  REMEMBER_WORKBENCH_CONFIGURATION(
      Page.APPEARANCE,
      "Record editing history and restore open workspaces and editors when a service is connected",
      Boolean.class,
      false),
  LOG_EVENTS(Page.SERVICES, "Log server-side events", Boolean.class, false),
  LOCAL_ONLY(Page.SERVICES, "Disable use of remote services", Boolean.class, false),
  AUTHENTICATION_HUB(
      Page.SERVICES,
      "URL of the authentication hub to use for user authentication when using username and password",
      String.class,
      "https://integratedmodelling.org/hub"),
  DISTRIBUTION_SOURCE_URL(
      Page.SERVICES,
      "Alternative source URL for the k.LAB stack distribution",
      String.class,
      "https://resources.integratedmodelling.org/klab/products/klab"),
  STOP_AUXILIARY_SERVICES(
      Page.SERVICES,
      "Stop local auxiliary services (graph database, AMQP broker) when k.LAB services are stopped",
      Boolean.class,
      false),
  SYNCHRONIZE_STACK_ON_STARTUP(
      Page.SERVICES,
      "Automatically update the software stack when the modeler is started with no services running",
      Boolean.class,
      false),
  CHECK_FOR_UPDATES_INTERVAL_MINUTES(
      Page.SERVICES,
      "Interval in minutes between automatic software stack update checks. Set to 0 to disable.",
      Integer.class,
      5),
  CURRENT_DISTRIBUTION_TAG(
      Page.SERVICES,
      "Physical identity of the software stack distribution selected by the user",
      String.class,
      ""),
  START_WITH_LINE_NUMBERS_VISIBLE(
      Page.EDITOR, "Start all new editors created with line numbers visible.", Boolean.class, true),
  START_WITH_MINIMAP_VISIBLE(
      Page.EDITOR, "Start all new editors created with the minimap visible.", Boolean.class, true),
  START_LSP_SERVER_ON_STARTUP(
      Page.EDITOR,
      "Automatically start and restart the k.LAB LSP language server if a software stack is available.",
      Boolean.class,
      true),
  DETECT_LOCAL_HUB(
      Page.DEBUGGING,
      "Look for a hub running on localhost for authentication",
      Boolean.class,
      false),
  MAX_RESOLVER_SERVICE_MEMORY(
      Page.RESOLVER,
      "Maximum memory for the local resolver in MB",
      Integer.class,
      Distribution.Product.Type.RESOLVER_SERVICE.defaultMaxMemoryLimitMB()),
  MAX_REASONER_SERVICE_MEMORY(
      Page.REASONER,
      "Maximum memory for the local reasoner in MB",
      Integer.class,
      Distribution.Product.Type.REASONER_SERVICE.defaultMaxMemoryLimitMB()),
  SPARK_PILOT_ENABLED(Page.RUNTIME, "Enable the gridded mean pilot and shared numeric storage for newly opened twins", Boolean.class, false),
  SILO_SHARED_WRITES(Page.RUNTIME, "Stage persistent numeric inputs on SILO while computing locally", Boolean.class, false),
  SILO_ENDPOINT(Page.RUNTIME, "S3 service URL reachable by the Runtime and Spark workers", String.class, "") {
    @Override public boolean validate(Object value) { return endpoint(value, Set.of("https", "http"), true); }
  },
  SILO_NAMESPACE(Page.RUNTIME, "Dedicated namespace, e.g. s3://klab-pilot/revisions", String.class, "") {
    @Override public boolean validate(Object value) { return endpoint(value, Set.of("s3"), true); }
  },
  SILO_REGION(Page.RUNTIME, "S3 signing region assigned by the SILO service", String.class, "us-east-1"),
  SILO_CREDENTIAL(Page.RUNTIME, "S3 credential set name or ID from Administration credentials. Leave blank for the AWS provider chain", String.class, ""),
  SPARK_MASTER(Page.RUNTIME, "Spark standalone submission address", String.class, "spark://im-spark-1:7077") {
    @Override public boolean validate(Object value) { return endpoint(value, Set.of("spark"), false); }
  },
  SPARK_HOME_DIRECTORY(Page.RUNTIME, "Spark 3.5.3 distribution directory on the Runtime host (or set SPARK_HOME)", String.class, ""),
  SPARK_DRIVER_HOST(Page.RUNTIME, "Optional driver hostname reachable from every worker", String.class, ""),
  SPARK_JAVA_HOME(Page.RUNTIME, "Java 17 installation for the standalone Spark driver (or set SPARK_JAVA_HOME)", String.class, ""),
  MAX_RUNTIME_SERVICE_MEMORY(
      Page.RUNTIME,
      "Maximum memory for the local runtime in MB",
      Integer.class,
      Distribution.Product.Type.RUNTIME_SERVICE.defaultMaxMemoryLimitMB()),
  USE_SHORT_FLOAT_REPRESENTATION(
      Page.RUNTIME,
      "Use short floats to save space instead of doubles, at the expense of precision",
      Boolean.class,
      Boolean.FALSE),
  DISABLE_CONSEQUENCE_ENGINE(
          Page.RUNTIME,
          "Disable automatic resolution of consequences such as change, role implications, configuration emergence and role conferral",
          Boolean.class,
          Boolean.FALSE),
  PARALLELIZE_OBSERVATIONS(
      Page.RUNTIME,
      "Honor configured parallelism strategy and splits when processing quality observations with multiple states",
      Boolean.class,
      // default is FALSE for now. Will eventually become true.
      Boolean.FALSE),
  MAX_CONCURRENT_SHARD_TASKS(
      Page.RUNTIME,
      "Maximum active quality-shard computations across this runtime; 0 is unrestricted, changes affect new admissions",
      Integer.class,
      0) {
    @Override
    public boolean validate(Object value) {
      return value instanceof Integer limit && limit >= 0;
    }
  },
  REINITIALIZE_DATABASE(
      Page.RUNTIME,
      "Remove all digital twins and re-initialize the knowledge graph",
      Map.class,
      Map.of("result", Boolean.class)),
  CLEAR_RUNTIME_COMPONENTS(
      Page.RUNTIME,
      "Execute to remove one or more components from the service",
      Map.class,
      Map.of("component", String.class, "result", Boolean.class)),
  /**
   * Resources administrator action, invoked with an empty map. Returns a map containing a boolean
   * {@code result} and per-project ResourceSet lists under {@code projects}. Discards local commits
   * and uncommitted/untracked files, preserves the selected branch, and never pushes to origin.
   */
  RESET_ALL_GIT_PROJECTS(
      Page.RESOURCES,
      "Discard local commits and working changes in all managed Git projects and update the current branches from origin",
      Map.class,
      Map.of("result", Boolean.class),
      EnumSet.of(KlabService.Type.RESOURCES)),
  /**
   * Reasoner administrator action, invoked with an empty map. Repeats service-owned worldview
   * discovery and waits up to five minutes for validation, ingestion and authority synchronization.
   * Returns a boolean {@code result} and structured {@code notifications}, including failures,
   * timeout or supersession. A prior accepted generation may remain available after failure.
   */
  RELOAD_WORLDVIEW(
      Page.REASONER,
      "Rediscover and reload the worldview, reporting validation, ingestion and authority synchronization errors",
      Map.class,
      Map.of("result", Boolean.class),
      EnumSet.of(KlabService.Type.REASONER)),
  UPDATE_COMPONENT(
      Page.SERVICES,
      "Update an installed component from the highest-priority available source",
      Map.class,
      Map.of(
          "component", String.class,
          "version", String.class,
          "result", Boolean.class,
          "message", String.class),
      EnumSet.allOf(KlabService.Type.class)),
  REMOVE_COMPONENT(
      Page.SERVICES,
      "Remove an installed component from the service",
      Map.class,
      Map.of(
          "component", String.class,
          "version", String.class,
          "result", Boolean.class,
          "message", String.class),
      EnumSet.allOf(KlabService.Type.class)),
  LOAD_REMOTE_RUNTIME_COMPONENTS(
      Page.RUNTIME,
      "If false, no remote components will be loaded when requested, relying only on those explicitly installed",
      Boolean.class,
      true),
  DIGITAL_TWIN_TIMEOUT_MINUTES(
      Page.RUNTIME,
      "Maximum idle lifetime in minutes for a digital twin configured to be deleted on timeout",
      Integer.class,
      60),
  DIGITAL_TWIN_REINITIALIZATION_TIMEOUT_MINUTES(
      Page.RUNTIME,
      "Maximum idle lifetime in minutes for a digital twin configured to be reinitialized on timeout",
      Integer.class,
      120),
  GRAPH_DATABASE_URL(
      Page.RUNTIME,
      "The Bolt URL for the connected neo4j database",
      String.class,
      "bolt://0.0.0.0:7687"),
  RESOLVE_COLLECTIVES_TOGETHER(
      Page.RUNTIME,
      "If a collective observation produces more than GROUP_COLLECTIVE_INSTANCES instances, use one resolution for all of them",
      Boolean.class,
      Boolean.FALSE),
  GROUP_COLLECTIVE_INSTANCES(
      Page.RUNTIME,
      "The minimum number of instances to resolve using one collective resolution instead of one per instance",
      Integer.class,
      10),
  ACCEPT_LOSSY_MEDIATIONS(
      Page.RUNTIME,
      "Accept loss of precision when mediating qualities across non-conformant extents",
      Boolean.class,
      Boolean.TRUE),
  USE_LOCAL_FEDERATION(
      Page.RUNTIME,
      "Use the local federation with the broker embedded in the runtime until downtime",
      Map.class,
      Map.of()),
  MAX_RESOURCES_SERVICE_MEMORY(
      Page.RESOURCES,
      "Maximum memory for the local resources service in MB",
      Integer.class,
      Distribution.Product.Type.RESOURCES_SERVICE.defaultMaxMemoryLimitMB()),
  MAVEN_SNAPSHOT_CHECK_INTERVAL(
      Page.RESOURCES,
      "Interval in seconds for checking for new Maven snapshot components (0 to disable)",
      Integer.class,
      0),
  GIT_REPOSITORY_CHECK_INTERVAL(
      Page.RESOURCES,
      "Interval in seconds for checking for changes in configured Git repositories (0 to disable)",
      Integer.class,
      0),
  USE_LOCAL_MESSAGE_BROKER(
      Page.MESSAGING,
      "Deploy a local message broker with the runtime service for internal communication when user is not federated",
      Boolean.class,
      true),
  SUBSCRIBE_TO_WARNING_NOTIFICATIONS(
      Page.MESSAGING,
      "Have the runtime send warning notifications to the local client through the messaging system",
      Boolean.class,
      false),
  SUBSCRIBE_TO_INFO_NOTIFICATIONS(
      Page.MESSAGING,
      "Have the runtime send informational notifications to the local client through the messaging system",
      Boolean.class,
      false),
  SUBSCRIBE_TO_DEBUG_NOTIFICATIONS(
      Page.MESSAGING,
      "Have the runtime send debug notifications to the local client through the messaging system",
      Boolean.class,
      false),
  LOGIN_ANONYMOUSLY(
      Page.DEBUGGING, "Ignore the user certificate and login anonymously", Boolean.class, false),
  USE_DEVELOPMENT_DISTRIBUTION_IF_AVAILABLE(
      Page.DEBUGGING,
      "Use the compiled binary distribution in ~/git/klab-services if available",
      Boolean.class,
      Boolean.TRUE),
  DISTRIBUTION_SOURCE_LOCATION(
      Page.DEBUGGING,
      "Location of the k.LAB software distribution",
      File.class,
      new File(
          System.getProperty("user.home")
              + File.separator
              + "git"
              + File.separator
              + "klab-services"),
      true),
  START_RESOURCES_SERVICE_IN_DEBUG_MODE(
      Page.DEBUGGING,
      "Start the local resources service in debug mode on port "
          + Distribution.Product.Type.RESOURCES_SERVICE.getDebugPort(),
      Boolean.class,
      false),
  START_RESOLVER_SERVICE_IN_DEBUG_MODE(
      Page.DEBUGGING,
      "Start the local resolver in debug mode on port "
          + Distribution.Product.Type.RESOLVER_SERVICE.getDebugPort(),
      Boolean.class,
      false),
  START_REASONER_SERVICE_IN_DEBUG_MODE(
      Page.DEBUGGING,
      "Start the local reasoner in debug mode on port "
          + Distribution.Product.Type.REASONER_SERVICE.getDebugPort(),
      Boolean.class,
      false),
  START_RUNTIME_SERVICE_IN_DEBUG_MODE(
      Page.DEBUGGING,
      "Start the local runtime service in debug mode on port "
          + Distribution.Product.Type.RUNTIME_SERVICE.getDebugPort(),
      Boolean.class,
      false),
  RESET_ALL_SERVICE_CONFIGURATION(
      Page.DEBUGGING,
      "Reset the configuration of all local services and their data",
      Map.class,
      Map.of()),
  RESET_ALL_SERVICE_DATA(
      Page.DEBUGGING,
      "Remove all data for local services but not their configuration",
      Map.class,
      Map.of()),
  LAUNCH_DATABASE_INSPECTOR(
      Page.DEBUGGING,
      "Launch the online Neo4j inspector. Connect to neo4j://0.0.0.0:7687 for local.",
      Map.class,
      Map.of()),
  LAUNCH_DEBUG_GUI(
      Page.DEBUGGING,
      "Launch a DevToolsFX debugging tool for the GUI when in graphical mode",
      Map.class,
      Map.of()),
  LIST_LOCAL_COMMIT_OPERATIONS(
      Page.DEBUGGING,
      "List local commit/push operations in project team actions",
      Boolean.class,
      Boolean.FALSE),
  CLEAR_WORKSPACE(
      Page.RESOURCES,
      "Execute to remove all workspaces from the service. This is a destructive operation.",
      Map.class,
      Map.of("result", Boolean.class)),
  CLEAR_COMPONENTS(
      Page.RESOURCES,
      "Execute to remove one or more components from the service",
      Map.class,
      Map.of("component", String.class, "result", Boolean.class));

  //  private Setting<Double> minModelCoverage = new Setting<Double>();
  //  private Setting<Double> minTotalCoverage = new Setting<Double>();
  //  private Setting<Double> minCoverageImprovement = new Setting<Double>();

  //  private Setting<Boolean> startWithCLI = new Setting<Boolean>();
  //  private Setting<Boolean> detectLocalHub = new Setting<Boolean>();
  //  private Setting<Boolean> resetAllBuilds = new Setting<Boolean>();
  //  // private Setting<Boolean> resetAllBuildsButLatest = new Setting<Boolean>();
  //  private Setting<Boolean> updateAutomatically = new Setting<Boolean>();
  //  private Setting<Boolean> resetKnowledge = new Setting<Boolean>();
  //  private Setting<Boolean> resetModelerWorkspace = new Setting<Boolean>();
  //  private Setting<Integer> buildsToKeep = new Setting<Integer>();
  //  private Setting<Integer> maxEngineMemory = new Setting<Integer>();
  //  private Setting<Integer> productUpdateInterval = new Setting<Integer>();
  //  private Setting<Integer> sessionIdleMaximum = new Setting<Integer>();
  //  private Setting<Integer> maxLocalSessions = new Setting<Integer>();
  //  private Setting<Integer> maxRemoteSessions = new Setting<Integer>();
  //  private Setting<Integer> maxSessionsPerUser = new Setting<Integer>();
  //  private Setting<Integer> enginePort = new Setting<Integer>();
  //  private Setting<Boolean> useUTMProjection = new Setting<Boolean>();
  //  private Setting<Boolean> useGeocoding = new Setting<Boolean>();
  //  private Setting<Integer> localResourceValidationInterval = new Setting<Integer>();
  //  private Setting<Integer> publicResourceValidationInterval = new Setting<Integer>();
  //  private Setting<Boolean> revalidatePublicResources = new Setting<Boolean>();
  //  private Setting<Boolean> revalidateLocalResources = new Setting<Boolean>();
  //  private Setting<Integer> maxPolygonCoordinates = new Setting<Integer>();
  //  private Setting<Integer> maxPolygonSubdivisions = new Setting<Integer>();
  //  private Setting<Boolean> useNanosecondResolution = new Setting<Boolean>();
  //  private Setting<String> parallelismStrategy = new Setting<String>();
  //  private Setting<Boolean> useInMemoryStorage = new Setting<Boolean>();
  //  private Setting<Boolean> resolveModelsFromNetwork = new Setting<Boolean>();
  //  private Setting<Boolean> visualizeResolutionGraphs = new Setting<Boolean>();
  //  private Setting<Boolean> visualizeSpatialDebuggingAids = new Setting<Boolean>();
  //  private Setting<Boolean> resolveObservationsFromNetwork = new Setting<Boolean>();
  //  private Setting<Boolean> loadRemoteContext = new Setting<Boolean>();
  //  private Setting<File> workDirectory = new Setting<File>();
  //  private Setting<File> workspaceDirectory = new Setting<File>();
  //  private Setting<File> exportDirectory = new Setting<File>();
  //  private Setting<File> certificateFile = new Setting<File>();
  //  private Setting<File> tempDirectory = new Setting<File>();
  //  private Setting<File> releaseDirectory = new Setting<File>();
  //  private Setting<String> releaseUrl = new Setting<String>();
  //  private Setting<String> releasePolicy = new Setting<String>();
  //  private Setting<String> selectedRelease = new Setting<String>();
  //

  //
  //  private Setting<Boolean> useDebugParameters = new Setting<Boolean>();
  //  private Setting<Boolean> deleteTempStorage = new Setting<Boolean>();
  //
  //  private Setting<String> googleApiKey = new Setting<String>();
  //  private Setting<String> bingApiKey = new Setting<String>();
  //  private Setting<String> mapboxLayerURL = new Setting<String>();
  //  private Setting<String> mapboxLayerName = new Setting<String>();
  //  private Setting<String> mapboxLayerAttribution = new Setting<String>();
  //  private Setting<String> authenticationEndpoint = new Setting<String>();
  //  private Setting<Integer> debugPort = new Setting<>();

  public enum Page {
    GENERAL,
    APPEARANCE,
    EDITOR,
    SERVICES,
    EMAIL,
    MESSAGING,
    RESOURCES,
    REASONER,
    RESOLVER,
    RUNTIME,
    DEBUGGING
  }

  // if this is null, any string value is admitted
  public final String[] values;
  public final Class<?> valueClass;
  public final String description;
  public final Page page;
  public final Object defaultValue;

  /** Whether this File-valued setting denotes a directory rather than a regular file. */
  public final boolean directory;

  /** Additional service types accepting this setting independently of its presentation page. */
  private final Set<KlabService.Type> serviceTypes;

  Setting(Page page, String description, Class<?> valueClass, Object defaultValue) {
    this(page, description, valueClass, defaultValue, false, Set.of());
  }

  Setting(
      Page page, String description, Class<?> valueClass, Object defaultValue, boolean directory) {
    this(page, description, valueClass, defaultValue, directory, Set.of());
  }

  Setting(
      Page page,
      String description,
      Class<?> valueClass,
      Object defaultValue,
      Set<KlabService.Type> serviceTypes) {
    this(page, description, valueClass, defaultValue, false, serviceTypes);
  }

  Setting(
      Page page,
      String description,
      Class<?> valueClass,
      Object defaultValue,
      boolean directory,
      Set<KlabService.Type> serviceTypes) {
    this.directory = directory;
    this.description = description;
    this.valueClass = valueClass;
    this.page = page;
    this.defaultValue = defaultValue;
    this.values = new String[] {};
    this.serviceTypes = Set.copyOf(serviceTypes);
  }

  Setting(Page page, String description, String defaultValue, String... stringValues) {
    this.description = description;
    this.values = stringValues;
    this.directory = false;
    this.valueClass = String.class;
    this.defaultValue = defaultValue;
    this.page = page;
    this.serviceTypes = Set.of();
  }

  private static boolean endpoint(Object value, Set<String> schemes, boolean optional) {
    if (!(value instanceof String text)) return false;
    if (text.isEmpty()) return optional;
    try {
      var uri = java.net.URI.create(text);
      if (uri.getScheme() == null || !schemes.contains(uri.getScheme()) || uri.getHost() == null
          || uri.getUserInfo() != null || uri.getPort() == 0 || uri.getPort() > 65535
          || uri.getQuery() != null || uri.getFragment() != null) return false;
      if ("spark".equals(uri.getScheme())) return uri.getPort() > 0 && uri.getPort() <= 65535 && uri.getPath().isEmpty();
      return !"s3".equals(uri.getScheme()) || uri.getPort() == -1;
    } catch (IllegalArgumentException ex) { return false; }
  }

  public boolean validate(Object value) {
    if (String.class.equals(valueClass)) {
      if (value instanceof String && values != null && values.length > 0) {
        for (var v : values) {
          if (value.equals(v)) {
            return true;
          }
        }
        return false;
      }
    }
    return value != null && valueClass.isAssignableFrom(value.getClass());
  }

  /** Return whether this setting belongs to the configuration category for a service type. */
  public boolean appliesTo(KlabService.Type serviceType) {
    return serviceType != null
        && (serviceTypes.contains(serviceType) || page.name().equals(serviceType.name()));
  }
}
