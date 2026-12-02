package org.integratedmodelling.klab.services.reasoner.internal;

import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarFile;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.components.ComponentRegistry.WebUiResource;
import org.integratedmodelling.klab.extension.KlabComponent;
import org.integratedmodelling.klab.services.application.web.WebUiConfiguration;
import org.pf4j.JarPluginManager;

/** Dashboard declarations and explicitly published modules from one accepted provider archive. */
public final class CapturedAuthorityWebUi {
  private final String componentId;
  private final String revision;
  private final Set<String> providers;
  private final List<WebUiConfiguration.AuthorityPage> pages;
  private final Map<String, String> modules;
  private final Map<String, byte[]> resources;

  private CapturedAuthorityWebUi(String id, String revision, Set<String> providers,
      List<WebUiConfiguration.AuthorityPage> pages, Map<String, String> modules, Map<String, byte[]> resources) {
    this.componentId = id;
    this.revision = revision;
    this.providers = Set.copyOf(providers);
    this.pages = pages;
    this.modules = Map.copyOf(modules);
    this.resources = Map.copyOf(resources);
  }

  static CapturedAuthorityWebUi withoutPages(String id, String revision, Set<String> providers) {
    return new CapturedAuthorityWebUi(id, revision, providers, List.of(), Map.of(), Map.of());
  }

  /** Read the existing component SPI, including from captures persisted before dashboard support.
   * The private PF4J loader is never started or installed in the serving Reasoner. */
  static CapturedAuthorityWebUi read(String id, String revision, Set<String> providers, byte[] archive)
      throws IOException {
    var directory = Files.createTempDirectory("klab-authority-ui-");
    var file = directory.resolve("component.jar");
    try {
      Files.write(file, archive);
      var manager = new JarPluginManager(directory);
      try (var jar = new JarFile(file.toFile())) {
        if (!id.equals(manager.loadPlugin(file))
            || !(manager.getPlugin(id).getPlugin() instanceof KlabComponent plugin)) {
          throw new IOException("Unexpected authority component entry point");
        }
        var dashboard = WebUiConfiguration.builder(KlabService.Type.REASONER);
        plugin.configureWebUi(dashboard);
        var pages = dashboard.build().authorityPages().stream()
            .filter(page -> providers.contains(page.providerUrn())).toList();
        var modules = new HashMap<String, String>();
        var resources = new HashMap<String, byte[]>();
        if (!pages.isEmpty()) {
          for (var module : plugin.webUiModules().entrySet()) {
            var path = ComponentRegistry.normalizeWebUiModulePath(module.getValue());
            var entry = jar.getJarEntry(KlabComponent.WEB_UI_RESOURCE_ROOT + path);
            if (entry == null || entry.isDirectory()) throw new IOException("Missing declared dashboard module");
            if (!resources.containsKey(path)) {
              try (var input = jar.getInputStream(entry)) {
                resources.put(path, input.readAllBytes());
              }
            }
            modules.put(module.getKey(), ComponentRegistry.webUiModuleUrl(id, revision, path));
          }
        }
        return new CapturedAuthorityWebUi(id, revision, providers, pages, modules, resources);
      } finally {
        manager.unloadPlugins();
      }
    } finally {
      Files.deleteIfExists(file);
      Files.deleteIfExists(directory);
    }
  }

  public void configure(WebUiConfiguration.Builder dashboard) {
    dashboard.boundAuthorityPages(providers, pages, modules);
  }

  public Optional<WebUiResource> resource(String id, String requestedRevision, String path) {
    if (!componentId.equals(id) || !revision.equals(requestedRevision)) return Optional.empty();
    var content = resources.get(path);
    return content == null ? Optional.empty() : Optional.of(new WebUiResource(content.clone(), path));
  }
}
