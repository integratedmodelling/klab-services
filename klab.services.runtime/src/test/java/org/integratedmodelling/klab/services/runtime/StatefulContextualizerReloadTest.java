package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.api.services.runtime.extension.Library;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.extension.KlabComponent;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pf4j.PluginWrapper;

class StatefulContextualizerReloadTest {
  private static final String COMPONENT = "test.stateful";
  private static final String COUNT = "test.stateful:count";

  public static class Component extends KlabComponent {
    public Component(PluginWrapper wrapper) {
      super(wrapper);
    }
  }

  @Library(name = COMPONENT, description = "Stateful contextualizer fixture")
  public static class Functions {
    @KlabFunction(name = "counter", description = "Accumulate the supplied increment")
    public static final class Counter {
      private static final AtomicInteger CONSTRUCTIONS = new AtomicInteger();
      private final AtomicInteger count = new AtomicInteger();

      public Counter() {
        CONSTRUCTIONS.incrementAndGet();
      }

      public static int constructions() {
        return CONSTRUCTIONS.get();
      }

      public void execute(
          @KlabFunction.Output(name = "self") Observation target,
          @KlabFunction.Argument(name = "step", type = Artifact.Type.NUMBER,
              description = "Increment") int step) {
        target.getMetadata().put(COUNT, count.addAndGet(step));
      }
    }

    @KlabFunction(name = "legacy", description = "Existing method declaration")
    public void legacy(Data.Builder builder) {
      builder.metadata(COUNT, 7);
    }
  }

  @Library(name = "test.standalone", description = "Directly annotated library fixture")
  @KlabFunction(name = "counter", description = "Run the directly annotated class", reentrant = true)
  public static final class StandaloneCounter {
    private final AtomicInteger count = new AtomicInteger();

    public void execute(Data.Builder builder) {
      builder.metadata(COUNT, count.incrementAndGet());
    }
  }

  @TempDir Path directory;

  @Test
  void runtimeReusesClassReceiversAndReloadStartsWithFreshState() throws Exception {
    ServiceConfiguration.injectInstantiators();
    var service = mock(BaseService.class);
    when(service.serviceId()).thenReturn("stateful-test");
    when(service.serviceType()).thenReturn(KlabService.Type.RUNTIME);
    var home = directory.resolve("registry");
    var archive = createArchive();
    var registry = ComponentRegistry.ownedBootstrap(service, null, home);
    try {
      assertEquals(COMPONENT, registry.registerComponent(archive.toFile(), null));

      var counterCall = new ServiceCallImpl(COMPONENT + ".counter", "step", 2L);
      var standaloneCall = new ServiceCallImpl("test.standalone.counter");
      var legacyCall = new ServiceCallImpl(COMPONENT + ".legacy");
      var counter = registry.getFunctionDescriptor(counterCall).getFirst();
      var standalone = registry.getFunctionDescriptor(standaloneCall).getFirst();
      var receiver = registry.implementation(counter).mainClassInstance;
      var standaloneReceiver = registry.implementation(standalone).mainClassInstance;
      assertEquals("self", counter.serviceInfo.listOutputs().getFirst().getName());
      assertEquals(Artifact.Type.NUMBER, counter.serviceInfo.getArgument("step").getType().getFirst());
      assertEquals(1, constructions(receiver));
      assertEquals(2, invoke(registry, counter, counterCall));
      assertEquals(4, invoke(registry, counter, counterCall));
      assertSame(receiver, registry.implementation(counter).mainClassInstance);
      assertEquals(1, constructions(receiver));
      assertEquals(1, invoke(registry, standalone, standaloneCall));
      assertEquals(2, invoke(registry, standalone, standaloneCall));
      assertEquals(7, invoke(registry, registry.getFunctionDescriptor(legacyCall).getFirst(), legacyCall));
      assertTrue(Files.readString(home.resolve("catalog.json")).contains(COMPONENT + ".counter"));

      assertTrue(registry.unloadComponent(COMPONENT, Version.create("1.0.0")));
      assertNull(registry.getFunctionDescriptor(counterCall));
      assertThrows(KlabIllegalStateException.class, () -> registry.implementation(counter));
      assertEquals(COMPONENT, registry.registerComponent(archive.toFile(), null));

      var reloaded = registry.getFunctionDescriptor(counterCall).getFirst();
      var reloadedReceiver = registry.implementation(reloaded).mainClassInstance;
      assertNotSame(receiver, reloadedReceiver);
      assertNotSame(receiver.getClass().getClassLoader(), reloadedReceiver.getClass().getClassLoader());
      assertEquals(1, constructions(reloadedReceiver));
      assertEquals(2, invoke(registry, reloaded, counterCall));
      var reloadedStandalone = registry.getFunctionDescriptor(standaloneCall).getFirst();
      assertNotSame(standaloneReceiver, registry.implementation(reloadedStandalone).mainClassInstance);
      assertEquals(1, invoke(registry, reloadedStandalone, standaloneCall));
      assertEquals(7, invoke(registry, registry.getFunctionDescriptor(legacyCall).getFirst(), legacyCall));
    } finally {
      registry.closeOwnedBootstrap();
    }
  }

  private Path createArchive() throws Exception {
    var path = directory.resolve("stateful.jar");
    var manifest = new Manifest();
    var attributes = manifest.getMainAttributes();
    attributes.putValue("Manifest-Version", "1.0");
    attributes.putValue("Plugin-Id", COMPONENT);
    attributes.putValue("Plugin-Version", "1.0.0");
    attributes.putValue("Plugin-Class", Component.class.getName());
    try (var archive = new JarOutputStream(Files.newOutputStream(path), manifest)) {
      for (var type : List.of(StatefulContextualizerReloadTest.class, Component.class,
          Functions.class, Functions.Counter.class, StandaloneCounter.class)) {
        var name = type.getName().replace('.', '/') + ".class";
        archive.putNextEntry(new JarEntry(name));
        try (var bytes = type.getClassLoader().getResourceAsStream(name)) {
          assertNotNull(bytes);
          bytes.transferTo(archive);
        }
        archive.closeEntry();
      }
    }
    return path;
  }

  private static int constructions(Object receiver) throws Exception {
    return (int) receiver.getClass().getMethod("constructions").invoke(null);
  }

  private static Object invoke(ComponentRegistry registry, Extensions.FunctionDescriptor descriptor,
      ServiceCallImpl call) {
    var target = ConnectionExecutionTest.observation(-10, SemanticType.SUBJECT, true, false);
    target.setGeometry(Geometry.UNIVERSAL);
    var scope = mock(ServiceContextScope.class);
    var executor = new ContextualizerExecutor(registry,
        new CompiledDataflow.CallDescriptors(null, descriptor, null, null), target,
        Map.of(), call, scope, new ShardExecution(() -> 1));
    assertTrue(executor.execute(null, scope, new ContextualizationScopeImpl(target, null)),
        () -> String.valueOf(executor.getCause()));
    return target.getMetadata().get(COUNT);
  }
}
