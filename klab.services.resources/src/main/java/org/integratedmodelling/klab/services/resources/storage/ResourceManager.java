package org.integratedmodelling.klab.services.resources.storage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalArgumentException;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.adapters.ResourceAdapter;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.impl.NotificationImpl;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.resources.ResourcesKBox;
import org.integratedmodelling.klab.services.resources.ResourceCatalogValidator;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;

public class ResourceManager {

  private final ResourcesKBox resourcesKbox;
  private final ResourcesProvider service;
  private final UrnManager urnManager;

  public ResourceManager(ResourcesKBox resourcesKbox, ResourcesProvider service) {
    this.resourcesKbox = resourcesKbox;
    this.service = service;
    this.urnManager = new UrnManager();
  }

  /**
   * Record the passed resource, handling the adapter validation and ingestion if any
   *
   * @param resource
   * @param adapter
   * @param scope
   * @return
   */
  public ResourceSet ingestResource(Resource resource, Adapter adapter, UserScope scope) {
    return ingestResource(resource, adapter, scope, null, null);
  }

  /**
   * Ingest a resource, optionally as a publication with a fixed destination URN. The
   * authoritative URN must be new.
   */
  public ResourceSet ingestResource(
      Resource resource, Adapter adapter, UserScope scope, String destinationUrn, Resource previous) {

    var ret = new ResourceSet();
    var submitted = resource;
    var submittedVersion = resource.getVersion();
    var submittedAdapter = resource.getAdapterType();
    var submittedHistory = previous == null ? null : new ArrayList<>(resource.getHistory());

    // validate mandatory parameters for the adapter
    var notifications =
        Utils.Resources.validateParameters(adapter.getParameters(), resource.getParameters());
    ret.getNotifications().addAll(notifications);

    if (Utils.Notifications.hasErrors(notifications)) {
      return ret;
    }

    try {

      if (adapter.hasValidator(ResourceAdapter.Validator.LifecyclePhase.LocalImport)) {

        var validationResult =
            ComponentRegistry.executeMethod(
                service
                    .getComponentRegistry()
                    .implementation(
                        adapter.getValidator(ResourceAdapter.Validator.LifecyclePhase.LocalImport)),
                resource,
                resource.getGeometry(),
                null,
                null,
                null,
                Urn.of(resource.getUrn()),
                resource.getParameters(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                scope);

        Notification adapterNotification = null;
        boolean invalid =
            switch (validationResult) {
              case Notification notification -> {
                adapterNotification = notification;
                yield notification.getLevel() == Notification.Level.Error;
              }
              case Boolean booleanResult -> !booleanResult;
              case Throwable failure -> throw new IllegalArgumentException("Resource validation failed", failure);
              case Resource resourceResult -> {
                // substitute a 'fixed' resource
                resource = resourceResult;
                if (!resource.getNotifications().isEmpty()) {
                  ret.getNotifications().addAll(resource.getNotifications());
                }
                yield Utils.Notifications.hasErrors(resource.getNotifications());
              }
              default -> false;
            };

        if (invalid) {
          return ResourceSet.empty(
              adapterNotification == null
                  ? Notification.error(
                      "Adapter " + adapter.getName() + " did not validate resource " + resource)
                  : adapterNotification);
        }

        if (adapterNotification != null) {
          ret.getNotifications().add(adapterNotification);
        } else if (ret.getNotifications().isEmpty()) {
          ret.getNotifications()
              .add(
                  Notification.info(
                      "Adapter "
                          + adapter.getName()
                          + " successfully validated resource "
                          + resource));
        }
      }

      // Validators may have replaced the resource or selected a different asset.
      if (previous != null && (!previous.getUrn().equals(resource.getUrn())
          || !java.util.Objects.equals(previous.getAdapterType(), resource.getAdapterType())
          || !java.util.Objects.equals(submittedVersion, resource.getVersion()))) {
        return ResourceSet.empty(Notification.error("Adapter validation changed the resource identity, adapter, or version"));
      }
      if (previous != null) {
        var descriptor = (org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl) resource;
        descriptor.setTimestamp(Math.max(System.currentTimeMillis(), previous.getTimestamp() + 1));
        // A validator can return a newly built descriptor without version history.
        descriptor.setHistory(submittedHistory);
        if (resource != submitted) {
          var files = new java.util.LinkedHashSet<>(resource.getLocalFiles());
          files.addAll(submitted.getLocalFiles());
          descriptor.setLocalFiles(new ArrayList<>(files));
        }
      }
      if (adapter.hasProfiles()) {
        if (!Urn.of(resource.getUrn()).getParameters().isEmpty())
          throw new IllegalArgumentException("Save the default resource without invocation parameters");
        adapter.bind(resource, scope).applyTo(
            (org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl) resource);
      } else {
        var type = adapter.resourceType(resource, scope);
        if (type != null && type != org.integratedmodelling.klab.api.knowledge.Artifact.Type.VOID) {
          ((org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl) resource).setType(type);
        }
      }
      // Establish the proper local name and URN for the new resource
      var currentName = resource.getLocalName();
      var currentUrn = destinationUrn == null ? resource.getUrn() : destinationUrn;
      boolean replacingExisting =
          previous != null || resourcesKbox.getResource(currentUrn, Version.ANY_VERSION) != null;

      if (destinationUrn != null && replacingExisting) {
        return ResourceSet.empty(
            Notification.error("Resource " + currentUrn + " is already present"));
      }
      if (destinationUrn != null) {
        ret.getNotifications().addAll(publicationValidation(resource, adapter,
            ResourceAdapter.Validator.LifecyclePhase.PostPublication, Urn.of(currentUrn), scope));
        if (Utils.Notifications.hasErrors(ret.getNotifications())) return ret;
      }

      // Create or sanitize the URN using the UrnManager
      String sanitizedUrn =
          destinationUrn != null || replacingExisting
              ? currentUrn
              : urnManager.createOrSanitizeUrn(
                  resource,
                  service,
                  ResourceInfo.Stage.STAGING,
                  scope,
                  // Uniqueness checker callback
                  urn -> resourcesKbox.getResource(urn, Version.ANY_VERSION) == null);

      // Update the resource with the sanitized URN
      ((org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl) resource)
          .setUrn(sanitizedUrn);

      // If the resource doesn't have a local name, extract it from the URN
      if (currentName == null || currentName.isEmpty()) {
        String[] components = sanitizedUrn.split(":");
        if (components.length == 4) {
          String resourceName = components[3];
          ((org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl) resource)
              .setLocalName(resourceName);
        }
      }

      // add the ResourceInfo with the original rights and the rest.
      var resourceInfo = createInitialMetadata(resource, scope);
      var catalogAdapter = adapter;
      if (!Objects.equals(submittedAdapter, resource.getAdapterType()) && resource.getAdapterType() != null) {
        var typeAndVersion = Version.splitVersion(resource.getAdapterType());
        catalogAdapter = service.getComponentRegistry().getAdapter(typeAndVersion.getFirst(), typeAndVersion.getSecond(), scope);
      }
      resourceInfo.setEditorValid(ResourceCatalogValidator.validForEditor(resource, service.serviceName(), catalogAdapter));
      if (destinationUrn != null) {
        resourceInfo.setStage(ResourceInfo.Stage.REVIEWING);
        resourceInfo.setReviewStatus(1);
        var editor = resource.getMetadata().get(ResourcesService.INTENDED_EDITOR_METADATA, String.class);
        if (editor != null && !editor.isBlank()) resourceInfo.getRights().getAllowedUsers().add(editor.strip());
      }
      if (!resourcesKbox.storeResource(
          (org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl) resource,
          resourceInfo)) {
        return ResourceSet.empty(
            Notification.error(
                "Failed to store resource " + sanitizedUrn, Notification.Outcome.Failure));
      }

      // Add success notification
      ret.getNotifications()
          .add(
              Notification.info(
                  "Resource " + sanitizedUrn + " successfully stored",
                  Notification.Outcome.Success));

      // Create a ResourceSet.Resource from the Resource and add it to the result set
      org.integratedmodelling.klab.api.services.resources.ResourceSet.Resource resourceSetResource =
          new ResourceSet.Resource(
              service.serviceId(),
              sanitizedUrn,
              resource.getLocalProjectName(),
              resource.getVersion(),
              KlabAsset.KnowledgeClass.RESOURCE,
              System.currentTimeMillis(),
              false);

      ret.getResources().add(resourceSetResource);

    } catch (Exception e) {

      return ResourceSet.empty(
          Notification.error(
              "Ingestion of resource "
                  + resource.getUrn()
                  + " failed with a server error: "
                  + e.getMessage(),
              e,
              Notification.Outcome.Failure));
    }

    return ret;
  }

  /**
   * Create resource metadata with initial, scope-only rights. If we get here the resource has been
   * deemed available.
   *
   * <p>TODO a decent short label should be extracted for the UI if not present. One day maybe even
   * a thumbnail and whatever machine learning support we want, computed in a slower thread.
   */
  private ResourceInfo createInitialMetadata(Resource resource, UserScope scope) {
    ResourceInfo ret = resourcesKbox.getStatus(resource.getUrn(), null);
    boolean existing = ret != null;
    if (!existing) ret = new ResourceInfo();
    ret.setUrn(resource.getUrn());
    ret.setType(ResourceInfo.Type.AVAILABLE);
    if (!existing) {
      ret.setRights(ResourcePrivileges.create(scope));
      ret.setOwner(scope.getUser().getUsername());
      ret.setReviewStatus(0);
    }
    ret.setMetadata(Metadata.create(resource.getMetadata()));
    ret.setKnowledgeClass(KlabAsset.KnowledgeClass.RESOURCE);
    ret.setServiceId(service.serviceId());
    ret.setNotifications(
        new ArrayList<>(
            resource.getNotifications().stream().map(n -> (NotificationImpl) n).toList()));
    ret.setRetryTimeSeconds(180); // TODO configure
    return ret;
  }

  public List<Notification> publicationValidation(Resource resource, Adapter adapter,
      ResourceAdapter.Validator.LifecyclePhase phase, Urn publicationUrn, UserScope scope) {
    if (!adapter.hasValidator(phase)) return List.of();
    var result = ComponentRegistry.executeMethod(
        service.getComponentRegistry().implementation(adapter.getValidator(phase)),
        resource, resource.getGeometry(), null, null, null, publicationUrn, resource.getParameters(),
        null, null, null, null, null, null, null, scope);
    return switch (result) {
      case Notification notice -> List.of(notice);
      case Collection<?> notices -> notices.stream().map(notice -> {
        if (notice instanceof Notification notification) return notification;
        throw new KlabIllegalArgumentException("Publication validation must return notifications");
      }).toList();
      case Boolean success -> success ? List.of() : List.of(Notification.error("Adapter rejected publication"));
      case Throwable failure -> List.of(Notification.error("Adapter publication validation failed", failure));
      case Resource validated -> List.copyOf(validated.getNotifications());
      case null -> List.of();
      default -> List.of(Notification.error("Unexpected result from adapter publication validation"));
    };
  }

  List<ResourceInfo> queryResources(String query) {
    return resourcesKbox.queryResources(query);
  }
}
