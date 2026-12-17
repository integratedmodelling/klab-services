package org.integratedmodelling.resources.server.controllers;

import java.net.URL;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.integratedmodelling.common.services.client.ResourcesClient;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.exceptions.KlabResourceAccessException;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.PublicationCoordinates;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowParticipant;
import org.integratedmodelling.klab.api.services.resources.workflow.WorkflowRole;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.services.resources.ResourceCatalog;
import org.integratedmodelling.klab.services.resources.workflow.WorkflowManager;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.integratedmodelling.resources.server.ResourcesServer;

final class CatalogPublication {

  private final ResourcesServer server;
  private final java.util.Set<String> publishing = ConcurrentHashMap.newKeySet();

  record Target(String id, String name, String urnHost, String defaultEditor) {}
  record Request(ResourceCatalog.Revision revision, String target, String intendedEditor, PublicationCoordinates coordinates) {}
  record Accepted(String service, String urn) {}

  CatalogPublication(ResourcesServer server) {
    this.server = server;
  }

  List<Target> targets(String urn, UserScope caller) {
    requireSource(urn, caller);
    var routes = routes();
    var authority = authority(urn);
    requireRepublicationAccess(authority, routes, caller);
    // A grant on the local publishing host alone does not make the publisher a review editor.
    var participant = WorkflowParticipant.from(new ServiceUserScope(caller.getUser(), server.klabService()));
    String workflowId = WorkflowManager.RESOURCE_REVIEW;
    boolean reviewEditor = participant.hasAnyRole(java.util.Set.of(WorkflowRole.EDITOR))
        && (participant.isWorkflowPermitted(workflowId)
            || participant.getPermittedWorkflows().stream()
                .anyMatch(grant -> grant.startsWith("urn:klab:workflow:" + workflowId + "@")));
    String username = caller.getUser().getUsername();
    List<Target> targets = new ArrayList<>();
    for (var entry : routes.entrySet()) {
      try {
        ResourcesClient.withPublicationClient(entry.getValue(), caller, client -> {
          var capabilities = client.capabilities(caller);
          if (isDestination(capabilities) && !hasAuthoritativeCopy(authority, capabilities, client, caller)) {
            boolean destinationAdministrator = capabilities.getPermissions().contains(CRUDOperation.ADMINISTER);
            targets.add(new Target(entry.getKey(), capabilities.getServiceName(),
                PublicationCoordinates.serviceComponent(capabilities.getServiceName()),
                reviewEditor || destinationAdministrator ? username : null));
          }
          return null;
        });
      } catch (RuntimeException unavailable) {
        // An unavailable or unverified destination is omitted.
      }
    }
    return targets;
  }

  Accepted publish(String urn, Request request, UserScope caller) {
    var detail = requireSource(urn, caller);
    if (request.revision() == null) throw new KlabIllegalArgumentException("A resource revision is required");
    if (!Objects.equals(request.revision(), detail.revision())) {
      throw new ConcurrentModificationException("The resource changed. Reload it and try again.");
    }
    var routes = routes();
    var destination = request.target() == null ? null : routes.get(request.target());
    if (destination == null) throw new KlabIllegalArgumentException("Choose a shared Resources service");
    var editor = request.intendedEditor() == null ? "" : request.intendedEditor().strip();
    if (!editor.matches("[^\\s,*]+")) {
      throw new KlabIllegalArgumentException("Enter the username of the intended editor");
    }
    if (request.coordinates() == null) throw new KlabIllegalArgumentException("Enter the destination URN components");
    request.coordinates().validate();
    if (!publishing.add(urn)) throw new ConcurrentModificationException("Publication is already in progress");
    try {
      var service = server.klabService();
      var authority = authority(urn);
      requireRepublicationAccess(authority, routes, caller);
      return ResourcesClient.withPublicationClient(destination, caller, client -> {
        var capabilities = client.capabilities(caller);
        if (!isDestination(capabilities)) {
          throw new KlabResourceAccessException("This service does not currently accept publications from your account");
        }
        if (hasAuthoritativeCopy(authority, capabilities, client, caller)) {
          throw new ConcurrentModificationException("The resource already exists on the authoritative service");
        }
        var prepared = (ResourceImpl) service.prepareCatalogPublication(
            urn, request.revision(), request.coordinates().urn(capabilities.getServiceName()), caller);
        rejectErrors(prepared.getNotifications());
        prepared.setServiceId(capabilities.getServiceId());
        prepared.getMetadata().put(ResourcesService.INTENDED_EDITOR_METADATA, editor);

        var results = client.submit(prepared, ResourcesService.SubmissionMode.PUBLISH, caller);
        rejectErrors(results.stream().flatMap(result -> result.getNotifications().stream()).toList());
        var authoritativeUrn = results.stream().flatMap(result -> result.getResources().stream())
            .map(ResourceSet.Resource::getResourceUrn)
            .filter(value -> value != null && !value.isBlank())
            .findFirst().orElseThrow(() -> new KlabIllegalArgumentException(
                "The shared service did not confirm acceptance"));
        if (!service.markPublished(urn, capabilities.getServiceId(), authoritativeUrn, caller)) {
          throw new ConcurrentModificationException(
              "The shared service accepted " + authoritativeUrn + ", but the local publication record could not be updated");
        }
        return new Accepted(capabilities.getServiceName(), authoritativeUrn);
      });
    } finally {
      publishing.remove(urn);
    }
  }

  private ResourceCatalog.Detail requireSource(String urn, UserScope caller) {
    var service = server.klabService();
    if (!service.isUserCertificateAuthenticated() || !caller.getUser().isAuthenticated()) {
      throw new KlabResourceAccessException("Publish from a Resources service authenticated with a user certificate");
    }
    var detail = service.catalogResource(urn, caller);
    if (detail == null || !detail.canPublish()) {
      throw new KlabResourceAccessException("Publication requires resource ownership or administration rights");
    }
    return detail;
  }

  private record Authority(String serviceId, String urn) {}

  private Authority authority(String urn) {
    var info = server.klabService().getResourcesKbox().getStatus(urn, null);
    return info != null && info.isPublished()
        ? new Authority(info.getAuthoritativeServiceId(), info.getAuthoritativeResourceUrn()) : null;
  }

  private void requireRepublicationAccess(Authority authority, Map<String, URL> routes, UserScope caller) {
    if (authority == null || server.klabService().capabilities(caller).getPermissions().contains(CRUDOperation.ADMINISTER))
      return;
    var route = routes.get(authority.serviceId());
    if (route != null && ResourcesClient.withPublicationClient(route, caller,
        client -> client.capabilities(caller) != null)) {
      throw new KlabResourceAccessException("This resource is already authoritative on " + authority.serviceId());
    }
  }

  private static boolean hasAuthoritativeCopy(
      Authority authority, ResourcesService.Capabilities capabilities, ResourcesClient client, UserScope caller) {
    return authority != null && Objects.equals(authority.serviceId(), capabilities.getServiceId())
        && (authority.urn() == null || client.retrieve(authority.urn(), Resource.class, caller) != null);
  }

  private Map<String, URL> routes() {
    Map<String, URL> routes = new LinkedHashMap<>();
    // Startup advertisements come from the authenticating hub. Browser requests select only an ID.
    for (var reference : server.publicationServiceReferences()) {
      if (reference.getIdentityType() != KlabService.Type.RESOURCES || reference.getId() == null
          || reference.getUrls() == null) continue;
      reference.getUrls().stream().filter(CatalogPublication::sharedHttpsEndpoint).findFirst()
          .ifPresent(url -> routes.putIfAbsent(reference.getId(), url));
    }
    return routes;
  }

  private static boolean sharedHttpsEndpoint(URL url) {
    return url != null && "https".equals(url.getProtocol()) && !url.getHost().isBlank()
        && url.getUserInfo() == null && url.getQuery() == null && url.getRef() == null
        && !org.integratedmodelling.klab.api.utils.Utils.URLs.isLocalHost(url);
  }

  private static boolean isDestination(ResourcesService.Capabilities capabilities) {
    return capabilities != null && capabilities.isResourcePublicationAllowed()
        && capabilities.getServiceId() != null && !capabilities.getServiceId().isBlank()
        && capabilities.getServiceName() != null && !capabilities.getServiceName().isBlank();
  }

  private static void rejectErrors(List<Notification> notifications) {
    var errors = notifications.stream()
        .filter(notice -> notice.getLevel().severity >= Notification.Level.Error.severity)
        .map(Notification::getMessage).distinct().toList();
    if (!errors.isEmpty()) throw new KlabIllegalArgumentException(String.join(" · ", errors));
  }
}
