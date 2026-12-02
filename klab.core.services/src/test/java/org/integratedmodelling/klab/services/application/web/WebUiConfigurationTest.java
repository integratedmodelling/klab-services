package org.integratedmodelling.klab.services.application.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.klab.api.services.KlabService;
import org.junit.jupiter.api.Test;

class WebUiConfigurationTest {

  @Test
  void buildsAnAnonymousDashboardAndOrdersPanels() {
    var configuration =
        WebUiConfiguration.builder(KlabService.Type.REASONER)
            .keycloak(null, null, null)
            .panel("late", "Late", "", "late-panel", 20, false)
            .panel("early", "Early", "", "early-panel", 10, true)
            .page("later-page", "Later", "", "later-page", 20, false)
            .page("first-page", "First", "", "first-page", 10, true)
            .module("first-page", "public/ui/components/test/1.0.0/first-page.js")
            .build();

    assertEquals("k.LAB Reasoner service", configuration.title());
    assertFalse(configuration.authentication().enabled());
    assertNull(configuration.authentication().url());
    assertEquals("early", configuration.panels().getFirst().id());
    assertTrue(configuration.panels().getFirst().requiresAuthentication());
    assertEquals("first-page", configuration.pages().getFirst().name());
    assertTrue(configuration.pages().getFirst().requiresAuthentication());
    assertEquals(
        "public/ui/components/test/1.0.0/first-page.js",
        configuration.modules().get("first-page"));
  }

  @Test
  void authorityPagesAreScopedToTheProviderAndProtectBuiltInTabs() {
    var builder = WebUiConfiguration.builder(KlabService.Type.REASONER);
    builder.authorityPage("provider.land", "catalogs", "Catalogs", "land-catalogs", 20)
        .authorityPage("provider.taxa", "catalogs", "Catalogs", "taxa-catalogs", 10);
    assertEquals("taxa-catalogs", builder.build().authorityPages().getFirst().component());
    assertTrue(builder.build().pages().isEmpty());
    for (String invalid : java.util.List.of("catalogs", "search", "codelists", "../other")) {
      assertThrows(IllegalArgumentException.class,
          () -> builder.authorityPage("provider.land", invalid, "Tool", "land-tool", 0));
    }
  }

  @Test
  void boundAuthorityToolkitReplacesOnlyItsOwnInstalledTabs() {
    var dashboard = WebUiConfiguration.builder(KlabService.Type.REASONER)
        .authorityPage("land", "catalogs", "Installed catalogs", "land-catalogs", 1)
        .authorityPage("land", "retired", "Retired", "retired", 2)
        .authorityPage("soil", "catalogs", "Soils", "soil-catalogs", 3)
        .module("land-catalogs", "installed/catalogs.js")
        .module("soil-catalogs", "soil/catalogs.js");
    var catalogs = new WebUiConfiguration.AuthorityPage("land", "catalogs", "Accepted catalogs", "land-catalogs", 1);
    var crosswalking = new WebUiConfiguration.AuthorityPage("land", "crosswalking", "Crosswalking", "land-crosswalking", 2);
    dashboard.boundAuthorityPages(Set.of("land"), List.of(catalogs, crosswalking),
        Map.of("land-catalogs", "accepted/catalogs.js", "land-crosswalking", "accepted/crosswalking.js"));
    var config = dashboard.build();
    assertEquals(List.of("Accepted catalogs", "Crosswalking", "Soils"),
        config.authorityPages().stream().map(WebUiConfiguration.AuthorityPage::title).toList());
    assertEquals("accepted/catalogs.js", config.modules().get("land-catalogs"));
    assertEquals("soil/catalogs.js", config.modules().get("soil-catalogs"));
    dashboard.boundAuthorityPages(Set.of("land"), List.of(), Map.of());
    assertEquals(List.of("soil"), dashboard.build().authorityPages().stream()
        .map(WebUiConfiguration.AuthorityPage::providerUrn).toList());
  }

  @Test
  void publishesOnlyPublicKeycloakClientSettings() {
    var configuration =
        WebUiConfiguration.builder(KlabService.Type.RUNTIME)
            .keycloak("https://identity.example.org", "network", "service-dashboard")
            .build();

    assertTrue(configuration.authentication().enabled());
    assertEquals("https://identity.example.org", configuration.authentication().url());
    assertEquals("network", configuration.authentication().realm());
    assertEquals("service-dashboard", configuration.authentication().clientId());
  }

  @Test
  void rejectsPageNamesThatCannotBeMappedToAUiRoute() {
    var builder = WebUiConfiguration.builder(KlabService.Type.RUNTIME);

    assertThrows(
        IllegalArgumentException.class,
        () -> builder.page("Not Routable", "Invalid", "", "valid-component", 10, false));
  }
}
