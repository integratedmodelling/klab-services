package org.integratedmodelling.klab.components;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.lang.annotation.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.api.services.runtime.extension.Library;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.extension.KlabComponent;
import org.integratedmodelling.klab.services.base.BaseService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pf4j.*;

class ComponentRegistryOwnedArchiveTest {
  @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.TYPE)
  public @interface Marker {}
  @Marker public static class OwnedContribution {}
  @Marker public static class HostOnlyContribution {}
  public static class Component extends KlabComponent {
    public Component(PluginWrapper wrapper) { super(wrapper); }
  }
  @TempDir Path directory;

  @Library(name = "test.restarted", description = "Restart fixture")
  public static class SavedLibrary {
    @KlabFunction(name = "inspect", description = "Inspect a named quality")
    public static void inspect(
        @KlabFunction.Input(name = "source", optional = true) Observation observation,
        @KlabFunction.Argument(name = "limit", type = Artifact.Type.NUMBER,
            description = "Limit") int limit) {}
  }

  @Test void savedCatalogAndInstalledArchiveRestoreExplicitPortsAndTypedSettings() throws Exception {
    ServiceConfiguration.injectInstantiators();
    var service = mock(BaseService.class);
    when(service.serviceId()).thenReturn("registry-test");
    when(service.serviceType()).thenReturn(KlabService.Type.RUNTIME);
    var home = directory.resolve("initial");
    var copiedHome = directory.resolve("restart");
    var original = ComponentRegistry.ownedBootstrap(service, null, home);
    var installed = home.resolve("plugins/restarted.jar");
    try {
      var manifest = new Manifest();
      var attributes = manifest.getMainAttributes();
      attributes.putValue("Manifest-Version", "1.0");
      attributes.putValue("Plugin-Id", "test.restarted");
      attributes.putValue("Plugin-Version", "1.0.0");
      attributes.putValue("Plugin-Class", Component.class.getName());
      try (var archive = new JarOutputStream(Files.newOutputStream(installed), manifest)) {
        for (var type : List.of(Component.class, SavedLibrary.class)) {
          var entry = type.getName().replace('.', '/') + ".class";
          archive.putNextEntry(new JarEntry(entry));
          try (var contents = getClass().getClassLoader().getResourceAsStream(entry)) {
            assertNotNull(contents);
            contents.transferTo(archive);
          }
          archive.closeEntry();
        }
      }
      original.initializeComponents(home.toFile());
      assertRestoredDescriptor(original);
      assertTrue(Files.readString(home.resolve("catalog.json")).contains("test.restarted.inspect"));
    } finally {
      original.closeOwnedBootstrap();
    }
    var restarted = ComponentRegistry.ownedBootstrap(service, null, copiedHome);
    try {
      Files.copy(installed, copiedHome.resolve("plugins/restarted.jar"));
      Files.copy(home.resolve("catalog.json"), copiedHome.resolve("catalog.json"),
          StandardCopyOption.REPLACE_EXISTING);
      restarted.initializeComponents(copiedHome.toFile());
      assertRestoredDescriptor(restarted);
    } finally {
      restarted.closeOwnedBootstrap();
    }
  }

  private void assertRestoredDescriptor(ComponentRegistry registry) {
    var call = new ServiceCallImpl("test.restarted.inspect", "limit", 3L);
    var descriptor = registry.getFunctionDescriptor(call).getFirst();
    var input = descriptor.serviceInfo.listInputs().getFirst();
    assertEquals("source", input.getName());
    assertTrue(input.isOptional());
    assertEquals(Artifact.Type.NUMBER, descriptor.serviceInfo.getArgument("limit").getType().getFirst());
    var method = registry.implementation(descriptor).method;
    assertEquals(List.of(3), new ArrayList<>(ContextualizerArguments.prepare(method, call).values()));
  }

  @Test void developmentDiscoveryUsesItsClassRootWithoutScanningHostContributions() throws Exception {
    var root=Files.createDirectories(directory.resolve("development"));
    var classes=Files.createDirectories(root.resolve("target/classes"));
    String name=OwnedContribution.class.getName().replace('.','/')+".class";
    var target=classes.resolve(name);Files.createDirectories(target.getParent());
    try(var source=getClass().getClassLoader().getResourceAsStream(name)) {
      assertNotNull(source);Files.copy(source,target);
    }
    var descriptor=mock(PluginDescriptor.class);
    when(descriptor.getPluginId()).thenReturn("test.development");when(descriptor.getVersion()).thenReturn("1.0.0");
    var wrapper=mock(PluginWrapper.class);when(wrapper.getDescriptor()).thenReturn(descriptor);
    when(wrapper.getPluginPath()).thenReturn(root);
    try(var loader=new PluginClassLoader(mock(PluginManager.class),descriptor,getClass().getClassLoader())) {
      loader.addFile(classes.toFile());when(wrapper.getPluginClassLoader()).thenReturn(loader);
      var registry=new ComponentRegistry(mock(BaseService.class),null,null,List.of());
      var found=new ArrayList<String>();
      registry.scanPackage(new Component(wrapper),Map.of(Marker.class,(marker,type)->found.add(type.getName())));
      assertEquals(List.of(OwnedContribution.class.getName()),found);
    }
    Files.delete(target);
  }

  @Test void repeatedDiscoveryScansOnlyOwnedArchiveAndReleasesIdenticalCopies() throws Exception {
    byte[] archive;
    var bytes=new java.io.ByteArrayOutputStream();
    try(var jar=new JarOutputStream(bytes)) {
      String name=OwnedContribution.class.getName().replace('.','/')+".class";
      jar.putNextEntry(new JarEntry(name));
      try(var source=getClass().getClassLoader().getResourceAsStream(name)) {
        assertNotNull(source);source.transferTo(jar);
      }
      jar.closeEntry();
    }
    archive=bytes.toByteArray();
    for(int cycle=0;cycle<6;cycle++) {
      var folder=Files.createDirectories(directory.resolve("cycle-"+cycle));
      var original=folder.resolve("original.jar");var owned=folder.resolve("owned.jar");
      Files.write(original,archive);Files.write(owned,archive);
      var descriptor=mock(PluginDescriptor.class);
      when(descriptor.getPluginId()).thenReturn("test.owned");when(descriptor.getVersion()).thenReturn("1.0.0");
      var wrapper=mock(PluginWrapper.class);when(wrapper.getDescriptor()).thenReturn(descriptor);
      when(wrapper.getPluginPath()).thenReturn(owned);
      try(var loader=new PluginClassLoader(mock(PluginManager.class),descriptor,getClass().getClassLoader())) {
        loader.addFile(original.toFile());loader.addFile(owned.toFile());
        when(wrapper.getPluginClassLoader()).thenReturn(loader);
        var registry=new ComponentRegistry(mock(BaseService.class),null,null,List.of());
        var found=new ArrayList<String>();
        registry.scanPackage(new Component(wrapper),Map.of(Marker.class,(marker,type)->found.add(type.getName())));
        assertEquals(List.of(OwnedContribution.class.getName()),found,
            "Discovery must not admit a same-package contribution from the host classpath");
      } finally {
        // These must succeed immediately on Windows too, after explicit loader/scan closure.
        Files.delete(owned);Files.delete(original);
      }
    }
  }
}
