package org.integratedmodelling.klab.components;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.resources.adapters.ResourceAdapter;
import org.integratedmodelling.klab.components.settingsfixture.ConfigurableAdapter;
import org.integratedmodelling.klab.services.base.BaseService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ComponentRegistryAdapterSettingsTest {

  @TempDir Path temp;

  @Test
  void savesAreAtomicVisibleToNextBindingAndRetainedByTheNextRegistry() throws Exception {
    var root = temp.resolve("host");
    var stored = root.resolve("adapter-settings.properties");
    var registry = boot(root);
    try {
      var entry = registry.getAdapterSettings().getFirst();
      var defaults = invokeEncoder(registry);
      assertEquals(Map.of("Label", "Default name", "Enabled", true, "Scale", new BigDecimal("1.5")), defaults);
      assertTrue(validate(registry));
      assertFalse(Files.exists(stored));

      assertThrows(IllegalArgumentException.class, () -> registry.saveAdapterSettings(
          entry.id(), Map.of("Label", "Invalid update", "Scale", "NaN")));
      assertEquals(defaults, invokeEncoder(registry));
      assertFalse(Files.exists(stored));

      // Force the atomic replacement to fail and check that the running adapter keeps its values.
      Files.createDirectory(stored);
      assertThrows(java.io.UncheckedIOException.class, () ->
          registry.saveAdapterSettings(entry.id(), Map.of("Label", "Unwritten")));
      assertEquals(defaults, invokeEncoder(registry));
      Files.delete(stored);

      registry.saveAdapterSettings(entry.id(), Map.of("Label", "Updated name", "Scale", "2.75"));
      registry.saveAdapterSettings(entry.id(), Map.of("Enabled", "false"));
      assertEquals(Map.of("Label", "Updated name", "Enabled", false, "Scale", new BigDecimal("2.75")),
          invokeEncoder(registry));
      assertFalse(validate(registry));
      assertEquals("Default name", defaults.get("Label"));
      var serialized = Files.readString(stored);
      registry.saveAdapterSettings(entry.id(), Map.of("Enabled", "false"));
      assertEquals(serialized, Files.readString(stored));
    } finally {
      registry.closeOwnedBootstrap();
    }

    var restarted = boot(temp.resolve("restarted"), stored);
    try {
      assertEquals(Map.of("Label", "Updated name", "Enabled", false, "Scale", new BigDecimal("2.75")),
          invokeEncoder(restarted));
      assertFalse(validate(restarted));
    } finally {
      restarted.closeOwnedBootstrap();
    }

    var otherHost = boot(temp.resolve("other-host"));
    try {
      assertEquals("Default name", invokeEncoder(otherHost).get("Label"));
    } finally {
      otherHost.closeOwnedBootstrap();
    }
  }

  private ComponentRegistry boot(Path path) throws Exception {
    return boot(path, null);
  }

  private ComponentRegistry boot(Path path, Path stored) throws Exception {
    var host = mock(BaseService.class);
    when(host.serviceType()).thenReturn(KlabService.Type.RESOURCES);
    var capabilities = mock(KlabService.ServiceCapabilities.class);
    when(capabilities.getType()).thenReturn(KlabService.Type.RESOURCES);
    when(capabilities.getServiceId()).thenReturn("settings-host");
    when(host.serviceId()).thenReturn("settings-host");
    when(host.capabilities(null)).thenReturn(capabilities);
    var registry = ComponentRegistry.ownedBootstrap(host, null, path);
    if (stored != null) Files.copy(stored, path.resolve(stored.getFileName()));
    registry.loadExtensions(ConfigurableAdapter.class.getPackageName());
    return registry;
  }

  private Map<?, ?> invokeEncoder(ComponentRegistry registry) {
    var adapter = registry.getAdapter("settingsfixture", Version.ANY_VERSION, null);
    var result = ComponentRegistry.executeMethod(registry.implementation(adapter.getEncoder()),
        null, null, null, null, null, null, Parameters.create("urn-option", true),
        null, null, null, null, null, null, null, null);
    return assertInstanceOf(Map.class, result);
  }

  private boolean validate(ComponentRegistry registry) {
    var adapter = registry.getAdapter("settingsfixture", Version.ANY_VERSION, null);
    return adapter.validate(Resource.builder("urn:klab:settingsfixture:test:fixture").build(), null,
        ResourceAdapter.Validator.LifecyclePhase.PrePublication);
  }
}
