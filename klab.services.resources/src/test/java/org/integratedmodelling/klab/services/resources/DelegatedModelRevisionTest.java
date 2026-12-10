package org.integratedmodelling.klab.services.resources;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.knowledge.KlabAsset.KnowledgeClass;
import org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.services.resources.ResourceInfo;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.*;
import org.integratedmodelling.klab.resources.ResourcesKBox;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;
import org.integratedmodelling.klab.services.configuration.ResourcesConfiguration;
import org.integratedmodelling.klab.services.federation.DependencyAccess;
import org.integratedmodelling.klab.services.resources.storage.WorkspaceManager;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DelegatedModelRevisionTest {
  @TempDir Path temp;

  @Test void readOneSavedModelAtItsGrantedRevisionUnderCurrentWorkspaceProjectAndModelRights() throws Exception {
    var service = mock(ResourcesProvider.class,CALLS_REAL_METHODS);
    doReturn("resources").when(service).serviceId();
    var workspace = mock(WorkspaceManager.class);
    var catalog = mock(ResourcesKBox.class);
    for (var field : List.of("workspaceManager","resourcesKbox")) {
      var slot = ResourcesProvider.class.getDeclaredField(field);
      slot.setAccessible(true);
      slot.set(service,field.equals("workspaceManager") ? workspace : catalog);
    }
    when(workspace.getConfiguration()).thenReturn(new ResourcesConfiguration());
    var source = new KimNamespaceImpl();
    source.setUrn("hydrology");
    source.setProjectName("private");
    source.setSourceCode("private namespace hydrology;");
    source.getMetadata().put(org.integratedmodelling.klab.api.services.ResourcesService.NAMESPACE_ADMISSION_METADATA,"authored claim");
    var index = ResourcesProvider.class.getDeclaredField("namespaceModelIndex");
    index.setAccessible(true);
    index.set(service,new NamespaceModelIndex());
    var model = model("hydrology.runoff");
    source.setStatements(List.of(model,model("hydrology.unpublished")));
    when(workspace.modelSource(model.getUrn())).thenReturn(model);
    when(workspace.getNamespace("hydrology")).thenReturn(source);
    when(workspace.getWorkspaceForProject("private")).thenReturn("laboratory");
    var projectInfo = info(KnowledgeClass.PROJECT);
    var modelInfo = info(KnowledgeClass.MODEL);
    when(catalog.getStatus("laboratory",null)).thenReturn(info(KnowledgeClass.WORKSPACE));
    when(catalog.getStatus("private",null)).thenReturn(projectInfo);
    when(catalog.getStatus(model.getUrn(),null)).thenReturn(modelInfo);

    String revision = ModelValidationGate.sourceRevision(source);
    assertEquals(revision,ModelValidationGate.serializedSourceRevision(Utils.Json.asString(source)));
    var dependency = new Dependency(Kind.MODEL,"resources",model.getUrn(),revision);
    var read = new DependencyRead(UUID.randomUUID(),"C",dependency,null);
    var check = new DependencyRead(read.grant(),"C",dependency,null,Use.CHECK);
    var cert = "c".repeat(64);
    var expires = System.currentTimeMillis()+300_000;
    var consent = temp.resolve("private-export.json");
    var policy = new DependencyAccess.Policy(read.grant(),"issuer","alice","A","C",dependency,expires);
    Files.writeString(consent,Utils.Json.asString(List.of(policy)));
    var calls = new AtomicInteger();
    var after = new AtomicInteger(Integer.MAX_VALUE);
    var access = new DependencyAccess(consent,query -> {
      assertEquals(new DependencyCheck(read.grant(),cert,"C",dependency),query);
      return new DependencyDecision(read.grant(),"issuer","alice","A","C",expires,dependency,
          calls.incrementAndGet()<after.get() ? List.of("HYDRO") : List.of());
    });

    assertNull(access.read(service,service,check,cert).model());
    var result = access.read(service,service,read,cert);
    assertEquals(model.getUrn(),result.model().getUrn());
    assertFalse(Utils.Json.asString(result).contains("unpublished"));
    assertEquals(4,calls.get());
    assertThrows(TwinComposition.Conflict.class,() -> access.read(service,service,
        new DependencyRead(read.grant(),"C",dependency,null,Use.PREPARE),cert));
    var reasoner = new SemanticRecipient("semantic",java.net.URI.create("https://semantic.test"));
    var forValidation = new DependencyRead(read.grant(),"C",dependency,null,Use.READ,reasoner);
    assertThrows(SourceExport.Failure.class,() -> access.read(service,service,forValidation,cert));
    var withReasoner = new DependencyAccess.Policy(read.grant(),"issuer","alice","A","C",dependency,expires,reasoner);
    Files.writeString(consent,Utils.Json.asString(List.of(withReasoner)));
    assertEquals(model.getUrn(),access.read(service,service,forValidation,cert).model().getUrn());
    var differentHost = new SemanticRecipient("semantic",java.net.URI.create("https://another.test"));
    assertThrows(SourceExport.Failure.class,() -> access.read(service,service,
        new DependencyRead(read.grant(),"C",dependency,null,Use.READ,differentHost),cert));
    after.set(calls.get()+2);
    assertThrows(SourceExport.Failure.class,() -> access.read(service,service,read,cert));
    after.set(Integer.MAX_VALUE);
    projectInfo.setRights(ResourcePrivileges.empty());
    assertThrows(SourceExport.Failure.class,() -> access.read(service,service,read,cert));
    projectInfo.setRights(ResourcePrivileges.create("HYDRO"));
    modelInfo.setRights(ResourcePrivileges.empty());
    assertThrows(SourceExport.Failure.class,() -> access.read(service,service,read,cert));
    modelInfo.setRights(ResourcePrivileges.create("HYDRO"));
    source.setStatements(List.of(model,model("hydrology.successor")));
    assertThrows(TwinComposition.Conflict.class,() -> access.read(service,service,read,cert));
    Files.writeString(consent,"[]");
    var restarted = new DependencyAccess(consent,query ->
        new DependencyDecision(read.grant(),"issuer","alice","A","C",expires,dependency,List.of("HYDRO")));
    assertThrows(SourceExport.Failure.class,() -> restarted.read(service,service,read,cert));
  }

  private static KimModelImpl model(String name) {
    var model = new KimModelImpl();
    model.setUrn(name);
    model.setNamespace("hydrology");
    model.setProjectName("private");
    return model;
  }

  private static ResourceInfo info(KnowledgeClass kind) {
    var info = new ResourceInfo();
    info.setKnowledgeClass(kind);
    info.setOwner("provider");
    info.setRights(ResourcePrivileges.create("HYDRO"));
    return info;
  }
}
