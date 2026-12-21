package org.integratedmodelling.klab.runtime.libraries;

import java.io.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.adapters.Exporter;
import org.integratedmodelling.klab.api.services.resources.adapters.Importer;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.api.services.runtime.extension.Library;
import org.integratedmodelling.klab.services.base.BaseService;

@Library(
    name = "component",
    description = "Importers for components shared by all services",
    version = Version.CURRENT)
public class ComponentIOLibrary {

  @Importer(
      schema = "kar.import",
      knowledgeClass = KlabAsset.KnowledgeClass.COMPONENT,
      description = "Import a component by directly uploading a kar file",
      mediaType = "application/java-archive",
      fileExtensions = {"kar"})
  public static ResourceSet importComponentDirect(
      Parameters<String> properties, File file, BaseService service, Scope scope) {

    // TODO this should load the plug-in, and if successful, copy the kar in the component registry,
    //  without setting it into the Maven cache at all. This can only be updated by uploading a new
    //  kar for the same component.
    if (file == null || !file.exists()) {
      return ResourceSet.empty(Notification.error("Non existing .kar file."));
    }

    String manifestPath = "META-INF/MANIFEST.MF";

    try (ZipFile zipFile = new ZipFile(file.getAbsolutePath())) {
      ZipEntry entry = zipFile.getEntry(manifestPath);

      if (entry == null) {
        System.err.println("Entry not found: " + manifestPath);
        return ResourceSet.empty(Notification.error("Cannot find definition of .kar file."));
      }
    } catch (IOException e) {
      System.err.println("Exception while reading kar file: " + e.getMessage());
    }

    var componentRegistry = service.getComponentRegistry();
    var result = componentRegistry.installComponent(file, null);
    if (result != null) {
      return result.getSecond();
    }

    return ResourceSet.empty(Notification.error("Kar import not yet implemented"));
  }

  /**
   * Maven import also registers the component's rights if the service it's registered with is a
   * resources service. For now direct file import does not.
   *
   * @param properties
   * @param service
   * @param scope
   * @return
   */
  @Importer(
      schema = "maven.import",
      knowledgeClass = KlabAsset.KnowledgeClass.COMPONENT,
      description = "Register a component using the archive's Maven coordinates",
      properties = {
        @KlabFunction.Argument(
            name = "groupId",
            type = Artifact.Type.TEXT,
            description = "Maven group ID"),
        @KlabFunction.Argument(
            name = "artifactId",
            type = Artifact.Type.TEXT,
            description = "Maven artifact ID"),
        @KlabFunction.Argument(
            name = "version",
            type = Artifact.Type.TEXT,
            description = "Maven version"),
        @KlabFunction.Argument(
            name = "repository",
            type = Artifact.Type.TEXT,
            description = "Non-standard Maven repository",
            optional = true)
      })
  public static ResourceSet importComponentMaven(
      Parameters<String> properties, BaseService service, Scope scope) {

    try {
      var componentRegistry = service.getComponentRegistry();
      var ret =
          componentRegistry.installMavenComponent(
              properties.get("groupId", String.class),
              properties.get("artifactId", String.class),
              properties.get("version", String.class));

      if (ret != null && ret.getFirst() != null && service instanceof ResourcesService) {

        var component = ret.getFirst();
        var result = new ResourceSet();
        result.setEmpty(false);
        result
            .getResults()
            .add(
                new ResourceSet.Resource(
                    service.serviceId(),
                    component.id(),
                    null,
                    component.version() != null ? component.version() : Version.ANY_VERSION,
                    KlabAsset.KnowledgeClass.COMPONENT,
                    component.timestamp(),
                    false));
        result
            .getNotifications()
            .add(
                Notification.info(
                    "Import of component "
                        + component.id()
                        + " successful with version "
                        + component.version()));

        Logging.INSTANCE.warn(
            "TO BE IMPLEMENTED: register imported component ownership and privileges through submit");

        return result;
      }
      if (ret == null) {
        return ResourceSet.empty(
            Notification.error(
                "Maven artifact "
                    + properties.get("groupId")
                    + ":"
                    + properties.get("artifactId")
                    + ":"
                    + properties.get("version")
                    + " not found in configured repositories"));
      }
      if (ret.getFirst() == null) {
        return ret.getSecond();
      }
    } catch (Throwable t) {
      return ResourceSet.empty(Notification.error("Component import failed: ", t.getMessage()));
    }

    return null;
  }

  @Exporter(
      schema = "jar.export",
      description = "Export a component as a jar archive",
      mediaType = "application/java-archive",
      knowledgeClass = KlabAsset.KnowledgeClass.COMPONENT)
  public static InputStream exportComponentDirect(
      String componentId, BaseService service, Scope scope) {
    var componentRegistry = service.getComponentRegistry();
    var version = Version.splitVersion(componentId);
    var component = componentRegistry.getComponent(version.getFirst(), version.getSecond());
    if (component == null || component.sourceArchive() == null) return null;
    // URI exporters can be invoked without going through component discovery.
    var rights = component.usageRights();
    var user = scope instanceof org.integratedmodelling.klab.api.scope.UserScope caller
        ? caller.getUser() : null;
    boolean authorized = rights != null && (user == null || !user.isAuthenticated()
        ? rights.isPublic()
        : rights.checkAuthorization(user.getUsername(),
            user.getGroups() == null ? java.util.List.of() : user.getGroups()));
    if (!authorized || component.fileHash() == null || component.fileHash().isBlank()) {
      throw new org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException(
          "Component is unavailable for distribution");
    }
    try {
      return new FileInputStream(component.sourceArchive());
    } catch (FileNotFoundException e) {
      Logging.INSTANCE.error(e.getMessage(), e);
      return null;
    }
  }
}
