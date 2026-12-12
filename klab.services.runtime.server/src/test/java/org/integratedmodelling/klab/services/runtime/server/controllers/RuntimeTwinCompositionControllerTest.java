package org.integratedmodelling.klab.services.runtime.server.controllers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.WorldviewCommitment;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.services.application.controllers.KlabErrorHandler;
import org.integratedmodelling.klab.services.application.security.EngineAuthorization;
import org.integratedmodelling.klab.services.application.security.Role;
import org.integratedmodelling.klab.services.runtime.RuntimeService;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.services.runtime.server.RuntimeServer;
import org.integratedmodelling.klab.services.scopes.ScopeManager;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RuntimeTwinCompositionControllerTest {
  private final RuntimeService runtime = mock(RuntimeService.class);
  private final ServiceUserScope caller = mock(ServiceUserScope.class);
  private final EngineAuthorization principal = new EngineAuthorization(
      "hub", "viewer", "viewer-credential", Map.of(), List.of(), List.of(Role.ROLE_USER));
  private final TwinComposition request = new TwinComposition(1, UUID.randomUUID(),
      new TwinComposition.Source("runtime-a", "session.source", List.of(), null),
      new TwinComposition.Source("runtime-b", "session.source", List.of(), null));
  private MockMvc mvc;

  @BeforeEach void setUp() {
    var user = mock(UserIdentity.class);
    when(user.getUsername()).thenReturn("viewer");
    when(user.getGroups()).thenReturn(Set.of());
    when(caller.getType()).thenReturn(Scope.Type.USER);
    when(caller.getUser()).thenReturn(user);
    principal.setAuthenticated(true);
    principal.setScope(caller);
    var server = mock(RuntimeServer.class);
    when(server.klabService()).thenReturn(runtime);
    when(runtime.serviceId()).thenReturn("runtime-a");
    mvc = MockMvcBuilders.standaloneSetup(new RuntimeTwinCompositionController(server),
            new RuntimeTwinDeploymentController(server))
        .setControllerAdvice(new KlabErrorHandler()).build();
  }

  @Test void linkPolicyAcceptsExactlyOneSelectorAndKeepsLegacyAccountBodies() throws Exception {
    var path=ServicesAPI.RUNTIME.TWIN_LINKS;
    var id="session.source";
    var body="""
        {"revision":2,"rules":[{"reader":{"issuer":"hub","group":"HYDRO"},
        "expires":2000000000000,"exposure":"PUBLISHED","permissions":["HEADERS"],"observations":[]}]}
        """;
    var account=body.replace("\"group\":\"HYDRO\"","\"subject\":\"HYDRO\"");
    var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
    var groupRule=mapper.readValue(body,TwinLinkPolicy.class);
    var userRule=mapper.readValue(account,TwinLinkPolicy.class);
    assertNotEquals(groupRule.rules().getFirst().reader().principal(),userRule.rules().getFirst().reader().principal());
    for (var invalid:List.of(body.replace("\"revision\":2,",""),body.replace("\"group\"","\"groups\""),
        body.replace("\"group\"","\"subject\":\"alice\",\"group\""),body.replace("HYDRO","*"),
        body.replace(",\"group\":\"HYDRO\"",""),body.replace("\"issuer\":\"hub\",",""))) {
      mvc.perform(post(path,id).principal(principal).contentType(MediaType.APPLICATION_JSON).content(invalid))
          .andExpect(status().isBadRequest());
    }
    verify(runtime,never()).setTwinLinks(any(),any(),any());
    for (var json:List.of(body,account)) {
      var policy=mapper.readValue(json,TwinLinkPolicy.class);
      var expected=new TwinLinkPolicy(3,policy.rules());
      when(runtime.setTwinLinks(id,policy,caller)).thenReturn(expected);
      var response=mvc.perform(post(path,id).principal(principal).contentType(MediaType.APPLICATION_JSON).content(json))
          .andExpect(status().isOk()).andReturn().getResponse();
      assertEquals(expected,mapper.readValue(response.getContentAsString(),TwinLinkPolicy.class));
    }
  }

  @Test void onlyAnAuthenticatedOwnerCanReplaceTheExactLinkPolicy() throws Exception {
    var policy=new TwinLinkPolicy(0,List.of(new TwinLinkPolicy.Rule(new TwinLinkPolicy.Account("hub","recipient"),
        2000000000000L,TwinLinkPolicy.Exposure.PUBLISHED,
        Set.of(org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.Permission.HEADERS),List.of(8L,7L))));
    var installed=new TwinLinkPolicy(1,policy.rules());
    var path=ServicesAPI.RUNTIME.TWIN_LINKS;
    var id="session.source";
    var body=Utils.Json.asString(policy);
    when(runtime.setTwinLinks(id,policy,caller)).thenReturn(installed);
    when(runtime.twinLinks(id,caller)).thenReturn(installed);
    mvc.perform(get(path,id)).andExpect(status().isForbidden());
    mvc.perform(post(path,id).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
    for (var invalid:List.of(body.replace("observations","other"),body.replace("HEADERS","ADMIN"),
        body.replace("PUBLISHED","ALL"),body.replace("\"revision\":0","\"revision\":0,\"revision\":1"))) {
      mvc.perform(post(path,id).principal(principal).contentType(MediaType.APPLICATION_JSON).content(invalid))
          .andExpect(status().isBadRequest());
    }
    verify(runtime,never()).setTwinLinks(any(),any(),any());
    var written=mvc.perform(post(path,id).principal(principal).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isOk()).andReturn().getResponse();
    assertEquals(installed,Utils.Json.parseObject(written.getContentAsString(),TwinLinkPolicy.class));
    var read=mvc.perform(get(path,id).principal(principal)).andExpect(status().isOk()).andReturn().getResponse();
    assertEquals("no-store",read.getHeader("Cache-Control"));
    assertEquals(installed,Utils.Json.parseObject(read.getContentAsString(),TwinLinkPolicy.class));
  }

  @Test void watchRequiresUserAndPreservesBothContextIdentifiers() throws Exception {
    String path = "/api/v1/twin-deployments/session.child/federated-events/session.composed";
    mvc.perform(put(path)).andExpect(status().isForbidden());
    verify(runtime, never()).watchComposition(any(), any(), anyBoolean(), any());
    mvc.perform(put(path).principal(principal)).andExpect(status().isNoContent());
    mvc.perform(delete(path).principal(principal)).andExpect(status().isNoContent());
    verify(runtime).watchComposition("session.child", "session.composed", true, caller);
    verify(runtime).watchComposition("session.child", "session.composed", false, caller);
  }

  @Test void headerUsesRuntimeConfigurationAccessWithoutAttachingOrDisclosingTheDescriptor() throws Exception {
    var commitment = new WorldviewCommitment(1, "wv", Map.of("root", "1".repeat(64)));
    var configuration = DigitalTwin.Configuration.builder().id("session.source").owner("viewer")
        .description("private detail").worldviewCommitment(commitment).build();
    var context = mock(ContextScope.class);
    when(context.getConfiguration()).thenReturn(configuration);
    var manager = mock(ScopeManager.class);
    when(runtime.getScopeManager()).thenReturn(manager);
    when(manager.getScope("session.source", ContextScope.class)).thenReturn(context);
    doCallRealMethod().when(runtime).getConfiguration("session.source", caller);
    var getHeader = get(ServicesAPI.RUNTIME.COMPOSITION_SOURCE, "session.source");
    mvc.perform(getHeader).andExpect(status().isForbidden());
    verify(runtime, never()).getConfiguration(any(), any());
    var response = mvc.perform(getHeader.principal(principal)).andExpect(status().isOk())
        .andReturn().getResponse();
    var json = Utils.Json.parseObject(response.getContentAsString(), Map.class);
    assertEquals(Set.of("version", "runtimeId", "contextId", "worldviewCommitmentFingerprint"), json.keySet());
    assertEquals(new TwinComposition.SourceHeader(1, "runtime-a", "session.source", commitment.fingerprint()),
        Utils.Json.parseObject(response.getContentAsString(), TwinComposition.SourceHeader.class));
    assertEquals("no-store", response.getHeader("Cache-Control"));
    System.out.println("Authorized composition header bytes: " + response.getContentAsByteArray().length);
    when(context.getConfiguration()).thenReturn(
        DigitalTwin.Configuration.builder().id("session.source").owner("someone-else").build());
    mvc.perform(getHeader).andExpect(status().isForbidden());
    mvc.perform(get(ServicesAPI.RUNTIME.COMPOSITION_SOURCE, "unknown").principal(principal))
        .andExpect(status().isNotFound());
    verify(runtime, never()).connectContext(any(), any());
  }

  @Test void scopedScientificSubmissionReturnsTheObservationWithoutLeavingAJobResult() throws Exception {
    var context=mock(org.integratedmodelling.klab.services.scopes.ServiceContextScope.class);
    when(context.isProjected()).thenReturn(true);
    when(context.withResolutionConstraints(any(org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint[].class))).thenReturn(context);
    var server=mock(RuntimeServer.class);
    when(server.klabService()).thenReturn(runtime);
    var api=MockMvcBuilders.standaloneSetup(new RuntimeTwinCompositionController(server))
        .setMessageConverters(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(Utils.Json.newObjectMapper()))
        .setControllerAdvice(new KlabErrorHandler()).build();
    var observation=new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    observation.getMetadata().put(org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.CALCULATION,"selected");
    var wire=new org.integratedmodelling.klab.api.services.resolver.objects.ResolutionRequest();
    wire.setObservation(observation);
    var post=post(ServicesAPI.RUNTIME.COMPOSITION_OBSERVATION).principal(principal).contentType(MediaType.APPLICATION_JSON).content(Utils.Json.asString(wire));
    api.perform(post).andExpect(status().isBadRequest());
    principal.setScope(context);
    var result=new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    result.setId(41); result.setStorageRevision("b".repeat(64));
    when(runtime.submit(any(),same(context))).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(result));
    var received=api.perform(post).andExpect(status().isOk()).andReturn().getResponse();
    assertEquals("no-store",received.getHeader("Cache-Control"));
    var header=Utils.Json.parseObject(received.getContentAsString(),org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl.class);
    assertEquals(41,header.getId());
    assertEquals(result.getStorageRevision(),header.getStorageRevision());
    verify(context,never()).getJobManager();
    verify(runtime).submit(argThat(o -> "selected".equals(o.getMetadata().get(org.integratedmodelling.klab.api.services.runtime.objects.SourceValues.CALCULATION))),same(context));
  }

  @Test void activationRequiresTheCallerAndCorrectHostAndTheStockProviderReportsUnsupported() throws Exception {
    var postRequest = post(ServicesAPI.RUNTIME.COMPOSE_CONTEXTS).contentType(MediaType.APPLICATION_JSON)
        .content(Utils.Json.asString(request));
    mvc.perform(postRequest).andExpect(status().isForbidden());
    var wrongHost = new TwinComposition(1, request.requestId(), request.right(), request.left());
    mvc.perform(post(ServicesAPI.RUNTIME.COMPOSE_CONTEXTS).principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content(Utils.Json.asString(wrongHost)))
        .andExpect(status().isBadRequest());
    mvc.perform(post(ServicesAPI.RUNTIME.COMPOSE_CONTEXTS).principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
    var extended = Utils.Json.asString(request).replace("\"right\":{", "\"right\":{\"limitTo\":12,");
    mvc.perform(post(ServicesAPI.RUNTIME.COMPOSE_CONTEXTS).principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content(extended)).andExpect(status().isBadRequest());
    verify(runtime, never()).composeContexts(any(), any());
    doCallRealMethod().when(runtime).composeContexts(request, caller);
    mvc.perform(postRequest.principal(principal)).andExpect(status().isNotImplemented());
    verify(runtime).composeContexts(request, caller);
    verify(runtime, never()).declareContextScope(any(), any(), any());
    verify(runtime, never()).connectContext(any(), any());
    verify(runtime, never()).getConfiguration(any(), any());
  }

  @Test void coldLegacyHeaderUsesOneAuthorizedLookupAndLeavesCommitmentUnknown() throws Exception {
    var graph = mock(KnowledgeGraphNeo4j.class);
    ReflectionTestUtils.setField(runtime, "knowledgeGraph", graph);
    when(runtime.getScopeManager()).thenReturn(mock(ScopeManager.class));
    when(runtime.getUrl()).thenReturn(java.net.URI.create("http://127.0.0.1/runtime").toURL());
    doCallRealMethod().when(runtime).getConfiguration("session.cold", caller);
    when(graph.getAuthorizedConfiguration("session.cold", caller)).thenReturn(
        DigitalTwin.Configuration.builder().id("session.cold").owner("viewer").build());
    var response = mvc.perform(get(ServicesAPI.RUNTIME.COMPOSITION_SOURCE, "session.cold").principal(principal))
        .andExpect(status().isOk()).andReturn().getResponse();
    assertEquals(new TwinComposition.SourceHeader(1, "runtime-a", "session.cold", null),
        Utils.Json.parseObject(response.getContentAsString(), TwinComposition.SourceHeader.class));
    verify(graph).getAuthorizedConfiguration("session.cold", caller);
    verifyNoMoreInteractions(graph);
    verify(runtime, never()).connectContext(any(), any());
  }

  @Test void explicitCoordinatorIsPartOfTheAuthenticatedIntent() throws Exception {
    var intent = new TwinComposition(2, request.requestId(), request.right(),
        new TwinComposition.Source("runtime-c","session.remote",java.util.List.of(),null)).onHost("runtime-a");
    when(runtime.composeContexts(intent,caller)).thenReturn(
        new TwinComposition.Activated(intent.requestId(),"runtime-a","session.joint"));
    mvc.perform(post(ServicesAPI.RUNTIME.COMPOSE_CONTEXTS).principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content(Utils.Json.asString(intent)))
        .andExpect(status().isOk());
    mvc.perform(post(ServicesAPI.RUNTIME.COMPOSE_CONTEXTS).principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content(Utils.Json.asString(intent.onHost("runtime-d"))))
        .andExpect(status().isBadRequest());
    verify(runtime).composeContexts(intent,caller);
  }

  @Test void readOnlyProfileReportsRetryConflictAndPrivateOutcome() throws Exception {
    var create = new TwinComposition(2,request.requestId(),request.left(),request.right());
    var post = post(ServicesAPI.RUNTIME.COMPOSE_CONTEXTS).principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content(Utils.Json.asString(create));
    when(runtime.composeContexts(create,caller)).thenThrow(new TwinComposition.Pending())
        .thenThrow(new TwinComposition.Conflict("payload changed"))
        .thenReturn(new TwinComposition.Activated(request.requestId(),"runtime-a","session.composed"));
    mvc.perform(post).andExpect(status().isServiceUnavailable());
    mvc.perform(post).andExpect(status().isConflict());
    mvc.perform(post).andExpect(status().isOk());
    var outcome = new TwinComposition.Outcome(request.requestId(),TwinComposition.State.ACTIVE,"session.composed",1);
    when(runtime.compositionOutcome(request.requestId(),caller)).thenReturn(outcome);
    var url = ServicesAPI.RUNTIME.COMPOSITION_OUTCOME;
    mvc.perform(get(url,request.requestId())).andExpect(status().isForbidden());
    var response = mvc.perform(get(url,request.requestId()).principal(principal)).andExpect(status().isOk()).andReturn().getResponse();
    assertEquals("no-store",response.getHeader("Cache-Control"));
    assertEquals(outcome,Utils.Json.parseObject(response.getContentAsString(),TwinComposition.Outcome.class));
    mvc.perform(delete(url,request.requestId()).principal(principal)).andExpect(status().isNoContent());
    verify(runtime).deleteComposition(request.requestId(),caller);
  }

  @Test void exportHttpBindsThePrincipalAndKeepsCursorFailuresDistinct() throws Exception {
    var open = SourceExport.Request.open(request.left());
    String body = Utils.Json.asString(open);
    String endpoint = ServicesAPI.RUNTIME.SOURCE_EXPORT;
    mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
    mvc.perform(post(endpoint).principal(principal).contentType(MediaType.APPLICATION_JSON)
        .content(body.replace("\"focusPath\":", "\"unknownSelector\":2,\"focusPath\":"))).andExpect(status().isBadRequest());
    mvc.perform(post(endpoint).principal(principal).contentType(MediaType.APPLICATION_JSON)
        .content(body.replace("\"version\":1", "\"version\":2"))).andExpect(status().isBadRequest());
    var describe = new SourceExport.Request(1,SourceExport.Operation.DESCRIBE,request.left(),null,null,null,null,0);
    var profile = new SourceExport.Profile(SourceExport.PROFILE,List.of("Observation"),List.of("name"),
        List.of("AFFECTS"),List.of("weight"),new SourceExport.Limits(128,524288,65536,8192,16,600_000,3_600_000),null);
    var description = new SourceExport.Reply(1,"runtime-a","session.source",null,null,profile,null,null,false);
    when(runtime.exportSource(describe,caller)).thenReturn(description);
    var header = mvc.perform(get(ServicesAPI.RUNTIME.COMPOSITION_SOURCE,"session.source")
        .param("exportVersion","1").principal(principal)).andExpect(status().isOk()).andReturn().getResponse();
    assertEquals("no-store",header.getHeader("Cache-Control"));
    assertEquals(description,Utils.Json.parseObject(header.getContentAsString(),SourceExport.Reply.class));
    var key = UUID.randomUUID();
    var grant = new SourceExport.Grant(key,100,1,key,key,null);
    var reply = new SourceExport.Reply(1,"runtime-a","session.source",key,key,null,grant,null,false);
    when(runtime.exportSource(open,caller)).thenReturn(reply);
    var accepted = mvc.perform(post(endpoint).principal(principal).contentType(MediaType.APPLICATION_JSON)
        .content(body)).andExpect(status().isOk()).andReturn().getResponse();
    assertEquals(reply,Utils.Json.parseObject(accepted.getContentAsString(),SourceExport.Reply.class));
    var read = reply.resume(SourceExport.Operation.CHANGES,key,2);
    for (var entry : Map.of(SourceExport.Reason.FORBIDDEN,403, SourceExport.Reason.GENERATION,409,
        SourceExport.Reason.EXPIRED,410, SourceExport.Reason.SELECTION,422).entrySet()) {
      doThrow(new SourceExport.Failure(entry.getKey())).when(runtime).exportSource(read,caller);
      mvc.perform(post(endpoint).principal(principal).contentType(MediaType.APPLICATION_JSON)
          .content(Utils.Json.asString(read))).andExpect(status().is(entry.getValue()));
    }
    verify(runtime,never()).connectContext(any(),any());
  }
}
