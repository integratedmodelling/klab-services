package org.integratedmodelling.common.services.client;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.*;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.knowledge.organization.impl.ProjectImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinPublication;
import org.integratedmodelling.klab.api.settings.DigitalTwinDefinition;
import org.junit.jupiter.api.Test;

class ProjectSettingsTransportTest {
  @Test void optionalPublicationDraftKeepsItsJsonAndYamlRepresentation() throws Exception {
    var definition = new DigitalTwinDefinition("Basin", null, null, null, null, null);
    var withDraft = definition.withPublicationDraft(
        new TwinPublication.Content("Basin report", "Draft summary", List.of(), List.of()));
    var yaml = new ObjectMapper(new YAMLFactory());
    JacksonConfiguration.configureObjectMapperForKlabBeanTypes(yaml);

    for (var mapper : List.of(JacksonConfiguration.newObjectMapper(), yaml)) {
      var withoutDraft = mapper.writeValueAsString(definition);
      assertFalse(mapper.readTree(withoutDraft).has("publicationDraft"));
      assertEquals(definition, mapper.readValue(withoutDraft, DigitalTwinDefinition.class));
      var withDraftText = mapper.writeValueAsString(withDraft);
      assertTrue(mapper.readTree(withDraftText).hasNonNull("publicationDraft"));
      assertEquals(withDraft, mapper.readValue(withDraftText, DigitalTwinDefinition.class));
    }
  }

  @Test void deploymentAccessIsExcludedEvenByAnUnconfiguredJacksonMapper() {
    var mapper = new ObjectMapper();
    var bean = mapper.getSerializationConfig().introspect(mapper.constructType(ContextScope.class));
    assertFalse(bean.findProperties().stream().anyMatch(property -> property.getName().equals("deploymentAccess")));
  }

  @Test void projectCoordinatesStayInBodyAndHttpFailuresAreNotEmptyResults() throws Exception {
    var path = new AtomicReference<String>(); var payload = new AtomicReference<String>();
    var status = new AtomicInteger(200);
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      path.set(exchange.getRequestURI().getRawPath());
      payload.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      byte[] body = "[]".getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", "application/json");
      exchange.sendResponseHeaders(status.get(), body.length);
      try (var output = exchange.getResponseBody()) { output.write(body); }
    });
    server.start();
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort() + "/resources", null)) {
      var client = mock(ResourcesClient.class, CALLS_REAL_METHODS);
      var field = BaseServiceClient.class.getDeclaredField("client"); field.setAccessible(true); field.set(client, http);
      var project = new ProjectImpl(); project.setUrn("local/imod");
      project.getSettings().getMetadata().put("klab.user.observer", "agency:Volitional society:HumanIndividual");
      var definition = new org.integratedmodelling.klab.api.settings.DigitalTwinDefinition(
          "Basin", null, "demo.drainage", null, null,
          new org.integratedmodelling.klab.api.settings.DigitalTwinDefinition.Template(
              90, java.util.List.of("alice"), java.util.List.of("Researchers"), true));
      project.getSettings().setDigitalTwin(definition);
      assertTrue(client.submit(project, ResourcesService.SubmissionMode.REPLACE, null).isEmpty());
      assertEquals("/resources/api/v1/submit/PROJECT/REPLACE/imod", path.get());
      var sent = Utils.Json.parseObject(payload.get(), ProjectImpl.class);
      assertEquals("local/imod", sent.getUrn()); assertNull(sent.getManifest());
      assertEquals("agency:Volitional society:HumanIndividual", sent.getSettings().getMetadata().get("klab.user.observer"));
      assertEquals(definition, sent.getSettings().getDigitalTwin());
      project.getSettings().setDigitalTwin(null);
      project.getSettings().setRemoveDigitalTwin(true);
      assertTrue(client.submit(project, ResourcesService.SubmissionMode.REPLACE, null).isEmpty());
      assertEquals(true, Utils.Json.parseObject(payload.get(), ProjectImpl.class).getSettings().getRemoveDigitalTwin());
      for (int code : new int[]{400, 403, 500}) {
        status.set(code);
        var failure = assertThrows(Utils.Http.Client.RequestFailure.class,
            () -> client.submit(project, ResourcesService.SubmissionMode.REPLACE, null));
        assertEquals(code, failure.getStatus()); assertTrue(failure.getMessage().contains("HTTP " + code));
      }
    } finally { server.stop(0); }
  }
}
