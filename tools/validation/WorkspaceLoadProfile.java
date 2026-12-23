package org.integratedmodelling.klab.services.resources;

import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.services.resources.storage.WorkspaceManager;

/**
 * One fresh JVM per trial. Use a disposable home with a local-only Resources configuration
 * and copies of imod and klab.staging.vxii. The normal startup log times workspace construction.
 */
public final class WorkspaceLoadProfile {
  public static void main(String[] args) {
    try {
      run();
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0); // End this trial, including its workspace scheduler.
  }

  private static void run() throws Exception {
    var root = Path.of(System.getProperty("user.home")).toRealPath();
    if (!root.equals(Path.of(System.getProperty("klab.data.directory")).toRealPath())
        || !Files.isRegularFile(root.resolve("services/resources/resources.yaml"))
        || !Files.isRegularFile(root.resolve("workspace-profile.fixture"))) {
      throw new IllegalArgumentException("Expected a disposable workspace profile fixture");
    }
    System.setProperty("klab.resources.traceStartup", "true");
    ServiceConfiguration.injectInstantiators();
    var options = ServiceStartupOptions.defaultOptions(KlabService.Type.RESOURCES);
    options.setDataDir(root.toFile());
    options.setUpdateComponents(false);
    options.setAutoUpdateComponents(false);
    var scope = mock(ServiceScope.class, RETURNS_DEEP_STUBS);
    var service = new ResourcesProvider(scope, options);
    var manager = service.getWorkspaceManager();
    check(manager);

    var thread = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    for (int i = 0; i <= 3; i++) {
      long allocated = thread.getCurrentThreadAllocatedBytes();
      long cpu = thread.getCurrentThreadCpuTime();
      long start = System.nanoTime();
      if (!manager.loadWorkspace()) throw new IllegalStateException("Workspace reload failed");
      long nanos = System.nanoTime() - start;
      long cpuNanos = thread.getCurrentThreadCpuTime() - cpu;
      long bytes = thread.getCurrentThreadAllocatedBytes() - allocated;
      check(manager);
      System.out.println("RELOAD trial=" + i + " micros=" + nanos / 1000
          + " cpuMicros=" + cpuNanos / 1000 + " bytes=" + bytes);
    }
    var info = manager.getLanguageDescriptor().getLanguages();
    if (info.size() != 4 || info.values().stream().anyMatch(language -> language.getKeywords().isEmpty()))
      throw new IllegalStateException("Missing language metadata");
  }

  private static void check(WorkspaceManager manager) {
    var ontologies = manager.getOntologies(true);
    var namespaces = manager.getNamespaces();
    var strategies = manager.getStrategyDocuments();
    var behaviors = manager.getBehaviors();
    int statements = namespaces.stream().mapToInt(ns -> ns.getStatements().size()).sum();
    long errors = Stream.of(ontologies, namespaces, strategies, behaviors)
        .flatMap(List::stream).filter(doc -> Utils.Notifications.hasErrors(doc.getNotifications())).count();
    if (ontologies.size() != 26 || namespaces.size() != 32 || statements != 102
        || strategies.size() != 2 || behaviors.size() != 5 || errors != 0)
      throw new IllegalStateException("Unexpected workspace inventory or validation errors");
  }
}
