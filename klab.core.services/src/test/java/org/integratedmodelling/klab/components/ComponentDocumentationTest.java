package org.integratedmodelling.klab.components;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.collections.DomainObject;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.documentation.FixtureDocumentation;
import org.integratedmodelling.klab.api.documentation.FixtureDocumentation.Kind;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.integratedmodelling.klab.services.base.BaseService;
import org.junit.jupiter.api.Test;

class ComponentDocumentationTest {

  @Test
  void readsBuiltInFixtureCatalogWithoutUpdateChecksOrComponentLoading() {
    var host = mock(BaseService.class);
    when(host.serviceId()).thenReturn("resources-fixture");
    when(host.serviceType()).thenReturn(KlabService.Type.RESOURCES);
    var universal = new AdapterDescriptor();
    universal.setName("fixture");
    universal.setVersion(Version.create("1.0.0"));
    universal.setUniversal(true);
    universal.getMetadata().put(Metadata.DC_DESCRIPTION, "Universal test data");
    var privateComponent = component("private.fixture", mock(ResourcePrivileges.class), List.of());
    var publicComponent = component("public.fixture", ResourcePrivileges.PUBLIC, List.of(universal));
    var registry = spy(new ComponentRegistry(host, null, null, List.of(privateComponent, publicComponent)));
    registry.loadExtensions("org.integratedmodelling.klab.runtime.libraries");
    var scope = mock(UserScope.class);

    var catalog = registry.documentation(EnumSet.allOf(Kind.class), Set.of(), scope);
    var entries = catalog.getChildren();
    var types = entries.stream().map(DomainObject::type).collect(Collectors.toSet());
    assertTrue(types.containsAll(
        Set.of("component", "library", "function", "agent", "universal-adapter", "importer", "exporter")),
        types.toString());
    assertTrue(entries.stream().noneMatch(entry -> "private.fixture".equals(entry.urn())));
    var agent = entries.stream().filter(entry -> "core.ui".equals(entry.urn())).findFirst().orElseThrow();
    var verb = agent.getChildren().stream()
        .filter(entry -> "core.ui.text".equals(entry.urn())).findFirst().orElseThrow();
    assertTrue(verb.get(FixtureDocumentation.SYNTAX, String.class).startsWith("text("));
    assertFalse(verb.get(FixtureDocumentation.SYNTAX, String.class).contains("…"));
    assertEquals(List.of("resources-fixture"),
        verb.getList(FixtureDocumentation.SERVICE_IDS, String.class));

    var exact = registry.documentation(Set.of(Kind.VERB), Set.of("core.ui.text"), scope);
    assertEquals(List.of("core.ui.text"), exact.getChildren().stream().map(DomainObject::urn).toList());
    var adapter = registry.documentation(
        Set.of(Kind.UNIVERSAL_ADAPTER), Set.of("klab:fixture:catalog:item#mode=text"), scope)
        .getChildren().getFirst();
    assertEquals("klab:fixture:<namespace>:<resource>", adapter.get(FixtureDocumentation.SYNTAX));
    assertEquals("Universal test data", adapter.description());
    verify(registry, times(3)).getInstalledComponents(scope);
    verify(registry, never()).getComponents(any());
    verify(registry, never()).loadComponents(any(), any());
  }

  private static Extensions.ComponentDescriptor component(
      String id, ResourcePrivileges rights, List<AdapterDescriptor> adapters) {
    return new Extensions.ComponentDescriptor(id, Version.create("1.0.0"), "Fixture documentation",
        null, null, null, rights, null, adapters, null, null, null, null, null, null,
        null, 0, null, null, 0);
  }
}
