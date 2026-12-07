package org.integratedmodelling.klab.services.application.web;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.klab.api.services.KlabService;

/**
 * Serializable description of the service dashboard. Concrete Spring service applications add
 * panels and links through {@code ServiceNetworkedInstance.configureWebUi(...)}; the Vue shell
 * consumes the resulting document from {@code /public/ui/config}.
 */
public record WebUiConfiguration(
    KlabService.Type serviceType,
    String title,
    String subtitle,
    String logoUrl,
    AuthenticationSettings authentication,
    List<DashboardPanel> panels,
    List<FullPageComponent> pages,
    Map<String, String> modules,
    List<DashboardLink> links,
    List<AuthorityPage> authorityPages) {

  public WebUiConfiguration {
    authorityPages = authorityPages == null ? List.of() : List.copyOf(authorityPages);
  }

  /** Retain the constructor used by dashboard clients built before nested authority pages. */
  public WebUiConfiguration(KlabService.Type serviceType, String title, String subtitle, String logoUrl,
      AuthenticationSettings authentication, List<DashboardPanel> panels, List<FullPageComponent> pages,
      Map<String, String> modules, List<DashboardLink> links) {
    this(serviceType, title, subtitle, logoUrl, authentication, panels, pages, modules, links, List.of());
  }

  /** A tab within an authority, matched by its declared provider URN across worldview-local names. */
  public record AuthorityPage(String providerUrn, String name, String title, String component, int order) {}

  /** Public OpenID Connect settings needed by the Keycloak JavaScript adapter. */
  public record AuthenticationSettings(
      boolean enabled, String url, String realm, String clientId) {}

  /** A named Vue panel contributed by a service application. */
  public record DashboardPanel(
      String id,
      String title,
      String description,
      String component,
      int order,
      boolean requiresAuthentication) {}

  /** A Vue component at {@code /ui/<name>}, optionally presented in Administration. */
  public record FullPageComponent(
      String name,
      String title,
      String description,
      String component,
      int order,
      boolean requiresAuthentication,
      boolean administration) {
    public FullPageComponent(String name, String title, String description, String component, int order,
        boolean requiresAuthentication) {
      this(name, title, description, component, order, requiresAuthentication, false);
    }
  }

  /** A service-specific navigation link displayed in the dashboard header. */
  public record DashboardLink(String label, String href, boolean external) {}

  public static Builder builder(KlabService.Type serviceType) {
    return new Builder(serviceType);
  }

  public static final class Builder {

    private final KlabService.Type serviceType;
    private String title;
    private String subtitle = "Status and capabilities for this k.LAB service";
    private String logoUrl = "klab-logo.svg";
    private AuthenticationSettings authentication =
        new AuthenticationSettings(false, null, "im", "k.LAB");
    private final List<DashboardPanel> panels = new ArrayList<>();
    private final List<FullPageComponent> pages = new ArrayList<>();
    private final List<AuthorityPage> authorityPages = new ArrayList<>();
    private final Map<String, String> modules = new LinkedHashMap<>();
    private final List<DashboardLink> links = new ArrayList<>();

    private Builder(KlabService.Type serviceType) {
      this.serviceType = serviceType;
      this.title = "k.LAB " + humanize(serviceType.name()) + " service";
    }

    public Builder title(String title) {
      this.title = title;
      return this;
    }

    public Builder subtitle(String subtitle) {
      this.subtitle = subtitle;
      return this;
    }

    public Builder logoUrl(String logoUrl) {
      this.logoUrl = logoUrl;
      return this;
    }

    public Builder keycloak(String url, String realm, String clientId) {
      boolean enabled = url != null && !url.isBlank();
      this.authentication =
          new AuthenticationSettings(
              enabled,
              enabled ? url : null,
              blankToDefault(realm, "im"),
              blankToDefault(clientId, "k.LAB"));
      return this;
    }

    public Builder panel(DashboardPanel panel) {
      panels.add(panel);
      return this;
    }

    public Builder panel(
        String id,
        String title,
        String description,
        String component,
        int order,
        boolean requiresAuthentication) {
      return panel(
          new DashboardPanel(
              id, title, description, component, order, requiresAuthentication));
    }

    public Builder link(String label, String href, boolean external) {
      links.add(new DashboardLink(label, href, external));
      return this;
    }

    public Builder page(FullPageComponent page) {
      if (page == null
          || page.name() == null
          || !page.name().matches("[a-z0-9][a-z0-9-]*")) {
        throw new IllegalArgumentException("Full-page component names must be lowercase kebab-case");
      }
      if (page.component() == null || !page.component().matches("[a-z0-9][a-z0-9-]*")) {
        throw new IllegalArgumentException("Vue component IDs must be lowercase kebab-case");
      }
      if (pages.stream().anyMatch(existing -> existing.name().equals(page.name()))) {
        throw new IllegalArgumentException("Duplicate full-page component name: " + page.name());
      }
      pages.add(page);
      return this;
    }

    public Builder page(
        String name,
        String title,
        String description,
        String component,
        int order,
        boolean requiresAuthentication) {
      return page(
          new FullPageComponent(
              name, title, description, component, order, requiresAuthentication));
    }

    public Builder administrationPage(String name, String title, String description, String component, int order) {
      return page(new FullPageComponent(name, title, description, component, order, true, true));
    }

    public Builder authorityPage(String providerUrn, String name, String title, String component, int order) {
      if (providerUrn == null || providerUrn.isBlank() || title == null || title.isBlank()) {
        throw new IllegalArgumentException("An authority page requires a provider URN and a title");
      }
      if (name == null || !name.matches("[a-z0-9][a-z0-9-]*") || name.equals("codelists") || name.equals("search")) {
        throw new IllegalArgumentException("Invalid or reserved authority page name: " + name);
      }
      if (component == null || !component.matches("[a-z0-9][a-z0-9-]*")) {
        throw new IllegalArgumentException("Vue component IDs must be lowercase kebab-case");
      }
      if (authorityPages.stream().anyMatch(page -> providerUrn.equals(page.providerUrn()) && name.equals(page.name()))) {
        throw new IllegalArgumentException("Duplicate authority page: " + providerUrn + "/" + name);
      }
      authorityPages.add(new AuthorityPage(providerUrn, name, title, component, order));
      return this;
    }

    /** Use the bound provider's toolkit even if another snapshot is installed locally. */
    public Builder boundAuthorityPages(Set<String> providers, List<AuthorityPage> pages,
        Map<String, String> pageModules) {
      authorityPages.removeIf(page -> providers.contains(page.providerUrn()));
      for (var page : pages) {
        authorityPage(page.providerUrn(), page.name(), page.title(), page.component(), page.order());
        var url = pageModules.get(page.component());
        if (url != null) modules.put(page.component(), url);
      }
      return this;
    }

    /** Register a same-origin ESM implementation for a panel, page or authority tab. */
    public Builder module(String component, String moduleUrl) {
      if (component == null || !component.matches("[a-z0-9][a-z0-9-]*")) {
        throw new IllegalArgumentException("Vue component IDs must be lowercase kebab-case");
      }
      if (moduleUrl == null || moduleUrl.isBlank()) {
        throw new IllegalArgumentException("A Web UI module URL is required for " + component);
      }
      if (modules.putIfAbsent(component, moduleUrl) != null) {
        throw new IllegalArgumentException("Duplicate Web UI module ID: " + component);
      }
      return this;
    }

    public WebUiConfiguration build() {
      var orderedPanels = new ArrayList<>(panels);
      orderedPanels.sort(Comparator.comparingInt(DashboardPanel::order));
      var orderedPages = new ArrayList<>(pages);
      orderedPages.sort(Comparator.comparingInt(FullPageComponent::order));
      return new WebUiConfiguration(
          serviceType,
          title,
          subtitle,
          logoUrl,
          authentication,
          List.copyOf(orderedPanels),
          List.copyOf(orderedPages),
          Map.copyOf(modules),
          List.copyOf(links),
          authorityPages.stream().sorted(Comparator.comparingInt(AuthorityPage::order)
              .thenComparing(AuthorityPage::name)).toList());
    }

    private static String humanize(String value) {
      var lower = value.toLowerCase().replace('_', ' ');
      return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    private static String blankToDefault(String value, String defaultValue) {
      return value == null || value.isBlank() ? defaultValue : value;
    }
  }
}
