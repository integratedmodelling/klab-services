package org.integratedmodelling.resources.server;

import org.integratedmodelling.common.authentication.scope.AbstractServiceDelegatingScope;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.common.services.ServiceStartupOptions;
import org.integratedmodelling.klab.services.application.ServiceNetworkedInstance;
import org.integratedmodelling.klab.services.application.web.WebUiConfiguration;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
// TODO remove the argument when all gson dependencies are the same (never)
@EnableAutoConfiguration(
    exclude = {org.springframework.boot.autoconfigure.gson.GsonAutoConfiguration.class})
@ComponentScan(
    basePackages = {
      "org.integratedmodelling.klab.services.application.security",
      "org.integratedmodelling.klab.services.application.ui",
      "org.integratedmodelling.klab.services.messaging",
      "org.integratedmodelling.klab.services.application.controllers",
      "org.integratedmodelling.resources.server.controllers"
    })
public class ResourcesServer extends ServiceNetworkedInstance<ResourcesProvider> {

  @Override
  protected void configureWebUi(WebUiConfiguration.Builder dashboard) {
    dashboard
        .subtitle("Resource catalogs, adapters, and transport capabilities")
        .panel(
            "resources-overview",
            "Resource workspace",
            "Catalog and transport capabilities for this Resources service.",
            "resources-overview",
            100,
            false)
        .page(
            "resource-catalog",
            "Resource catalog",
            "Find resources hosted by this service and manage the resources you can edit.",
            "resources-workspace",
            100,
            true)
        .page("workspaces", "Workspaces", "Browse projects and edit workspace documents.",
            "resources-workspaces", 105, true)
        .page("workflows", "Workflows", "Browse workflow definitions and process diagrams.",
            "resources-workflows", 110, true)
        .page("review", "Ontology review", "Prepare and edit ontology review drafts.",
            "resources-review", 120, true)
        .administrationPage("database", "Database", "Configure durable Resources storage and backups.",
            "resources-database", 130);
  }

  @Override
  protected KlabService.Type serviceType() {
    return KlabService.Type.RESOURCES;
  }

  @Override
  protected List<KlabService.Type> getEssentialServices() {
    return List.of();
  }

  @Override
  protected List<KlabService.Type> getOperationalServices() {
    return List.of(/*KlabService.Type.REASONER*/ );
  }

  @Override
  protected ResourcesProvider createPrimaryService(
      ServiceScope serviceScope, ServiceStartupOptions options) {
    return new ResourcesProvider(serviceScope, options);
  }

  public static void main(String[] args) {
    ServiceNetworkedInstance.start(
        ResourcesServer.class, ServiceStartupOptions.create(KlabService.Type.RESOURCES, args));
  }
}
