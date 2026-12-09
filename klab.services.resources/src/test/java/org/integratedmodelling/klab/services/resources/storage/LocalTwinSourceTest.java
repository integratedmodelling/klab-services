package org.integratedmodelling.klab.services.resources.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.integratedmodelling.klab.api.knowledge.organization.Project;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.scope.UserScope;
import org.integratedmodelling.klab.api.settings.DigitalTwinDefinition;
import org.integratedmodelling.klab.api.settings.ProjectSettings;
import org.integratedmodelling.klab.services.configuration.ResourcesConfiguration;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalTwinSourceTest {
  @TempDir Path temp;

  @Test void rechecksTheAdmittedRevisionWithoutResendingTheRoot() throws Exception {
    var name = "example.water.basin";
    var folder = Files.createDirectories(temp.resolve(name));
    Files.writeString(Files.createDirectory(folder.resolve("META-INF")).resolve("manifest.json"), "{}");
    assertEquals(name, WorkspaceManager.localImportProjectName(folder.toUri().toString()));

    var manager = mock(WorkspaceManager.class);
    var configuration = new ResourcesConfiguration();
    var installed = new ResourcesConfiguration.ProjectConfiguration();
    installed.setLocalPath(folder.toFile());
    configuration.getProjectConfiguration().put(name, installed);
    when(manager.getConfiguration()).thenReturn(configuration);

    var project = new ProjectImpl();
    project.setUrn(name);
    project.setManifest(new ProjectImpl.ManifestImpl());
    var settings = new ProjectSettings();
    settings.setDigitalTwin(new DigitalTwinDefinition("Basin", null, null, null, null, null));
    project.setSettings(settings);
    var root = new KimNamespaceImpl();
    root.setUrn("water.basin");
    root.setProjectName(name);
    root.setSourceCode("namespace water.basin;");
    project.getNamespaces().add(root);

    var caller = mock(UserScope.class);
    var resources = mock(ResourcesProvider.class);
    var workspace = ResourcesProvider.class.getDeclaredField("workspaceManager");
    workspace.setAccessible(true);
    workspace.set(resources, manager);
    when(resources.retrieve(name, Project.class, caller)).thenReturn(project);
    doCallRealMethod().when(resources).localTwinSource(anyString(), anyBoolean(), same(caller));

    var prepared = resources.localTwinSource(folder.toString(), false, caller);
    var rechecked = resources.localTwinSource(folder.toString(), true, caller);
    assertEquals("water.basin", prepared.root().getUrn());
    assertEquals(prepared.revision(), rechecked.revision());
    assertNull(rechecked.root());
    assertNull(rechecked.definition());
    root.setSourceCode("namespace water.basin; define flag as true;");
    assertNotEquals(prepared.revision(), resources.localTwinSource(folder.toString(), true, caller).revision());
    verify(resources, times(3)).retrieve(name, Project.class, caller);
  }
}
