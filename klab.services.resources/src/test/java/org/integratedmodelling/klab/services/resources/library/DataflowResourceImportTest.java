package org.integratedmodelling.klab.services.resources.library;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.runtime.language.LanguageService;
import org.integratedmodelling.klab.services.resources.ResourcesProvider;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class DataflowResourceImportTest {
  @Test
  void obsImporterValidatesBeforeIngestionAndPreservesSuggestedUrn(@TempDir Path home)
      throws Exception {
    var service = mock(ResourcesProvider.class);
    when(service.serviceId()).thenReturn("resources");
    when(service.serviceType()).thenReturn(KlabService.Type.RESOURCES);
    var scope = mock(ServiceUserScope.class);
    when(scope.getService()).thenReturn(service);
    var expected = new ResourceSet();
    when(service.ingestResource(any(), eq(scope))).thenReturn(expected);
    var registry = ComponentRegistry.ownedBootstrap(service, null, home.resolve("registry"));
    try {
      registry.loadExtensions(ResourcesLibrary.class.getPackageName());
      var language = new LanguageService();
      language.setComponentRegistry(registry);
      var file = home.resolve("input.obs");
      var call = ServiceCallImpl.create("resources.dataflow");
      call.getParameters().putUnnamed(file.toFile());
      call.getParameters().put("URN", "local:test:demo:basin");

      Files.writeString(file, "dataflow broken");
      var invalid = language.execute(call, scope, ResourceSet.class);
      assertTrue(invalid.getNotifications().stream()
          .anyMatch(notification -> notification.getLevel() == Notification.Level.Error));
      verify(service, never()).ingestResource(any(), any());

      var source = """
          dataflow demo.reconstruction version 1.0 mode replay;
          define observation basin {
            observable {{ geography:Region }};
            identity "ruaha";
            geometry "1";
          };
          """;
      Files.writeString(file, source);
      assertSame(expected, language.execute(call, scope, ResourceSet.class));
      var capture = ArgumentCaptor.forClass(Resource.class);
      verify(service).ingestResource(capture.capture(), eq(scope));
      var resource = capture.getValue();
      assertEquals("local:test:demo:basin", resource.getUrn());
      assertEquals("resources", resource.getServiceId());
      assertEquals("dataflow", resource.getAdapterType());
      assertEquals(source, resource.getParameters().get("source"));
      assertEquals("basin", resource.getOutputs().iterator().next().getName());
    } finally {
      registry.closeOwnedBootstrap();
    }
  }
}
