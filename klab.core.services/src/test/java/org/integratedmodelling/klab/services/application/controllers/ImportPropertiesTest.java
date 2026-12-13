package org.integratedmodelling.klab.services.application.controllers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.resources.ResourceTransport;
import org.integratedmodelling.klab.services.JobManager;
import org.integratedmodelling.klab.services.application.ServiceNetworkedInstance;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.base.BaseService;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ImportPropertiesTest {
  @Test
  void submitsOneImportJobForBrowserJson() throws Exception {
    assertImportJob(false);
  }

  @Test
  void submitsOneImportJobForJavaClientJson() throws Exception {
    assertImportJob(true);
  }

  private void assertImportJob(boolean javaClient) throws Exception {
    var schema = ResourceTransport.Schema.create("component.maven.import",
        ResourceTransport.Schema.Type.PROPERTIES, KlabAsset.KnowledgeClass.COMPONENT,
        "Import a Maven component");
    var capabilities = mock(KlabService.ServiceCapabilities.class);
    when(capabilities.getImportSchemata()).thenReturn(Map.of("component.maven", List.of(schema)));
    var scope = mock(ServiceUserScope.class);
    var jobs = new JobManager();
    when(scope.getJobManager()).thenReturn(jobs);
    var authorization = mock(EngineAuthorization.class);
    when(authorization.getScope()).thenReturn(scope);
    var service = mock(BaseService.class);
    when(service.capabilities(scope)).thenReturn(capabilities);
    when(service.importAsset(eq(schema), any(), eq(Urn.UNDEFINED_URN), eq(scope)))
        .thenReturn(CompletableFuture.completedFuture(new ResourceSet()));
    var controller = new KlabServiceController();
    controller.instance = mock(ServiceNetworkedInstance.class);
    doReturn(service).when(controller.instance).klabService();
    var mapper = Utils.Json.newObjectMapper();
    var mvc = MockMvcBuilders.standaloneSetup(controller)
        .setControllerAdvice(new KlabErrorHandler())
        .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
        .build();

    Map<String, Object> coordinates = Map.of(
        "groupId", "org.integratedmodelling",
        "artifactId", "klab.component.opendata",
        "version", "1.0.0-SNAPSHOT");
    String body = mapper.writeValueAsString(javaClient ? Parameters.create(coordinates) : coordinates);
    var response = mvc.perform(post(ServicesAPI.IMPORT, schema.getSchemaId(), Urn.UNDEFINED_URN)
            .principal(authorization)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andExpect(status().isOk())
        .andReturn().getResponse();

    var asset = ArgumentCaptor.forClass(ResourceTransport.Schema.Asset.class);
    verify(service).importAsset(eq(schema), asset.capture(), eq(Urn.UNDEFINED_URN), eq(scope));
    assertEquals(coordinates, asset.getValue().getProperties());
    long job = Long.parseLong(response.getContentAsString());
    assertEquals(Scope.Status.FINISHED, jobs.status(job).getStatus());
  }
}
