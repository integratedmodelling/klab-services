package org.integratedmodelling.klab.services.resources.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.klab.api.authentication.CRUDOperation;
import org.integratedmodelling.klab.api.collections.Triple;
import org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl;
import org.integratedmodelling.klab.api.knowledge.organization.Project;
import org.integratedmodelling.klab.api.knowledge.organization.ProjectStorage;
import org.integratedmodelling.klab.api.lang.kim.KimOntology;
import org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.resources.FileProjectStorage;
import org.integratedmodelling.klab.runtime.language.WorldviewValidationScope;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class WorldviewFileChangeTest {
  @TempDir Path directory;
  private WorkspaceManager manager;
  private Path source;
  private final Map<String, KimOntology> index = new HashMap<>();
  private final AtomicInteger deletions = new AtomicInteger();

  @BeforeAll static void initialize() {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
  }

  private static void set(Object target, String name, Object value) throws Exception {
    var type = target instanceof WorkspaceManager ? WorkspaceManager.class : target.getClass();
    var field = type.getDeclaredField(name);
    field.setAccessible(true);
    field.set(target, value);
  }

  @BeforeEach void setup() throws Exception {
    manager = mock(WorkspaceManager.class, CALLS_REAL_METHODS);
    var service = mock(ResourcesProvider.class);
    when(service.serviceId()).thenReturn("local");
    when(service.getUrl()).thenReturn(URI.create("http://127.0.0.1:8092/resources").toURL());
    set(manager, "service", service);
    set(manager, "scope", mock(Scope.class));
    doReturn("workspace").when(manager).getWorkspaceForProject("imod");
    set(manager, "loading", new AtomicBoolean());
    set(manager, "syntaxOnly", ThreadLocal.withInitial(() -> false));
    set(manager, "ontologyParser", new WorkspaceManager.OntologyParser());
    set(manager, "languageValidationScope", new WorldviewValidationScope());
    var constructor = Class.forName(WorkspaceManager.class.getName() + "$ProjectDescriptor")
        .getDeclaredConstructor(WorkspaceManager.class);
    constructor.setAccessible(true);
    var descriptor = constructor.newInstance(manager);
    set(descriptor, "name", "imod");
    set(descriptor, "storage", new FileProjectStorage(directory.toFile(), "imod", null));
    var manifest = mock(Project.Manifest.class);
    when(manifest.getDefinedWorldview()).thenReturn("imod");
    set(descriptor, "manifest", manifest);
    set(manager, "projectDescriptors", Map.of("imod", descriptor));
    for (var field : List.of("_namespaceOrder", "_behaviorOrder", "_observationStrategyDocuments"))
      set(manager, field, new ArrayList<>());
    set(manager, "documentURLs", new HashMap<>());
    set(manager, "projects", new HashMap<>());
    var snapshot = new WorldviewImpl();
    snapshot.setUrn("imod");
    for (var name : List.of("imod", "chemistry", "earth")) {
      var ontology = new KimOntologyImpl();
      ontology.setUrn(name);
      ontology.setProjectName("imod");
      ontology.setSourceCode("loaded " + name);
      if (name.equals("earth")) ontology.getImportedOntologies().add("chemistry");
      index.put(name, ontology);
      snapshot.getOntologies().add(ontology);
    }
    set(manager, "_ontologyMap", index);
    set(manager, "_ontologyOrder", new ArrayList<>(snapshot.getOntologies()));
    set(manager, "_worldviewOntologies", new ArrayList<>(snapshot.getOntologies()));
    set(manager, "_worldview", snapshot);
    manager.setDocumentDeletionListener((project, result) -> deletions.incrementAndGet());
    source = Files.createDirectories(directory.resolve("src")).resolve("chemistry.kwv");
    Files.writeString(source, index.get("chemistry").getSourceCode());
  }

  private void notifyChange(CRUDOperation operation) throws Exception {
    manager.handleWatchedChange("imod", List.of(Triple.of(
        ProjectStorage.ResourceType.ONTOLOGY, operation, source.toUri().toURL())));
  }

  @Test void checkedOutSourceAlreadyLoadedIsANoOpInEitherOrder() throws Exception {
    var snapshot = manager.getWorldview();
    var loaded = index.get("chemistry");
    for (var event : List.of(CRUDOperation.CREATE, CRUDOperation.DELETE, CRUDOperation.UPDATE,
        CRUDOperation.DELETE, CRUDOperation.CREATE)) notifyChange(event);
    assertSame(loaded, index.get("chemistry"));
    assertSame(snapshot, manager.getWorldview());
    assertEquals(3, manager.resolveWorldview("imod", mock(Scope.class)).getOntologies().size());
    assertEquals(0, deletions.get());
  }

  @Test void realDeletionRetainsTheUnresolvedImportWithoutAnEmptyLoadOrderSlot() throws Exception {
    Files.delete(source);
    notifyChange(CRUDOperation.UPDATE);
    notifyChange(CRUDOperation.DELETE);
    assertFalse(index.containsKey("chemistry"));
    assertEquals(List.of("imod", "earth"),
        manager.getOntologies(true).stream().map(KimOntology::getUrn).toList());
    assertTrue(manager.getOntologies(false).stream().noneMatch(Objects::isNull));
    assertTrue(index.get("earth").getImportedOntologies().contains("chemistry"));
    assertEquals(1, deletions.get());
  }

  @Test void replacementWithBrokenSourceIsValidatedEvenWhenDeleteArrivesLast() throws Exception {
    index.get("earth").getImportedOntologies().clear();
    Files.writeString(source, " ");
    notifyChange(CRUDOperation.DELETE);
    var invalid = index.get("chemistry");
    assertEquals(" ", invalid.getSourceCode());
    assertTrue(invalid.isInactive());
    assertFalse(invalid.getNotifications().isEmpty());
    notifyChange(CRUDOperation.CREATE);
    assertSame(invalid, index.get("chemistry"));
    assertEquals(0, deletions.get());
  }

  @Test void missingSourceRestoredByASingleModifyReentersTheOrderBeforeItsImporter() throws Exception {
    Files.delete(source);
    notifyChange(CRUDOperation.DELETE);
    Files.writeString(source, " ");
    notifyChange(CRUDOperation.UPDATE);
    var restored = index.get("chemistry");
    assertNotNull(restored);
    assertTrue(restored.isInactive());
    assertFalse(restored.getNotifications().isEmpty());
    var order = manager.getOntologies(true).stream().map(KimOntology::getUrn).toList();
    assertEquals(1, Collections.frequency(order, "chemistry"));
    assertTrue(order.indexOf("chemistry") < order.indexOf("earth"));
    assertEquals(1, deletions.get());
  }
}
