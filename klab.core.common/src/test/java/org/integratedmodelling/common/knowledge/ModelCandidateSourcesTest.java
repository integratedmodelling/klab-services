package org.integratedmodelling.common.knowledge;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.integratedmodelling.klab.api.lang.kim.*;
import org.integratedmodelling.klab.api.lang.kim.impl.*;
import org.integratedmodelling.klab.api.services.resources.*;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.junit.jupiter.api.Test;
class ModelCandidateSourcesTest {
  @Test void siblingAttemptsCoalesceByCycleOwnerAndLexicalQuery() throws Exception {
    var cache = new ModelCandidateSources.SharedCatalogs();
    var entered = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var request = ModelCandidateRequest.from(null);
    java.util.function.Supplier<ResourceSet> fetch = () -> {
      calls.incrementAndGet();
      entered.countDown();
      try {
        if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("Fetch blocked");
      } catch (InterruptedException failure) {
        throw new AssertionError(failure);
      }
      return ModelCandidateSources.capture(List.of(namespace()), request, "provider", null);
    };
    try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
      var first = executor.submit(() -> {
        try (var session = cache.openSession("owner/cycle")) {
          return ModelCandidateSources.freeze("provider", request, fetch);
        }
      });
      try {
        assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        var second = executor.submit(() -> {
          try (var session = cache.openSession("owner/cycle")) {
            return ModelCandidateSources.freeze("provider", request, fetch);
          }
        });
        release.countDown();
        var firstReply = first.get(5, java.util.concurrent.TimeUnit.SECONDS);
        var secondReply = second.get(5, java.util.concurrent.TimeUnit.SECONDS);
        firstReply.getResults().clear();
        assertEquals(1, secondReply.getResults().size());
        assertEquals(1, calls.get());
      } finally {
        release.countDown();
      }
    }
    try (var session = cache.openSession("different-owner/cycle")) {
      ModelCandidateSources.freeze("provider", request, fetch);
    }
    try (var session = cache.openSession("owner/cycle")) {
      ModelCandidateSources.freeze("provider", new ModelCandidateRequest(1, List.of("ns"), List.of(), List.of()), fetch);
    }
    assertEquals(3, calls.get());
  }

  @Test void twinProjectCapsVisibilityThroughTransportAndRestoresAuthoredScopes() {
    var source = namespace();
    var outside = ModelCandidateRequest.from(null);
    var home = new ModelCandidateRequest(1, List.of(), List.of("project"), List.of());
    var lexical = new ModelCandidateRequest(1, List.of("ns"), List.of("project"), List.of());
    var other = new ModelCandidateRequest(1, List.of(), List.of("another"), List.of("ns"));
    source.applyTwinProject(true);
    assertTrue(ModelCandidateSources.capture(List.of(source), outside, "s", null).isEmpty());
    assertTrue(ModelCandidateSources.capture(List.of(source), other, "s", null).isEmpty());
    var captured = ModelCandidateSources.capture(List.of(source), home, "s", null);
    assertEquals(2, captured.getResults().size());
    var copy = ModelCandidateSources.read(captured.getResults().iterator().next());
    for (var statement : copy.getStatements())
      assertEquals(statement.getUrn().endsWith(".PRIVATE") ? KlabStatement.Scope.PRIVATE
          : KlabStatement.Scope.PROJECT_PRIVATE, statement.getScope());
    assertEquals(3, ModelCandidateSources.capture(List.of(source), lexical, "s", null).getResults().size());
    source.applyTwinProject(false);
    assertEquals(1, ModelCandidateSources.capture(List.of(source), outside, "s", null).getResults().size());
  }

  @Test void compactCatalogRoundTripRestoresDetachedSources() {
    var request = new ModelCandidateRequest(2, List.of("ns"), List.of("project"), List.of());
    var compact = ModelCandidateSources.capture(List.of(namespace()), request, "provider", null);
    assertEquals(3, compact.getResults().size());
    assertEquals(1, compact.getNamespaces().size());
    for (var result : compact.getResults())
      assertFalse(result.getMetadata().containsKey(ModelCandidateSources.SOURCE));
    var expanded = ModelCandidateSources.expand(compact);
    for (var result : expanded.getResults())
      assertEquals("ns", ModelCandidateSources.read(result).getUrn());
  }
  @Test void learningDeclarationsRemainInSourceButAreNeverDiscoveryCandidates() {
    var source = namespace();
    source.getStatements().stream().filter(KimModelImpl.class::isInstance)
        .map(KimModelImpl.class::cast).forEach(model -> {
          model.setLearningModel(true);
          model.setLearnedResourceId("trained");
        });
    var captured = ModelCandidateSources.capture(List.of(source),
        new ModelCandidateRequest(1, List.of(), List.of(), List.of()), "supplier", null);
    assertTrue(captured.getResults().isEmpty());
    assertFalse(source.getStatements().isEmpty());
  }
  @Test void failedSupplierIsCapturedOncePerAttempt() {
    var calls=new java.util.concurrent.atomic.AtomicInteger();
    var failure=new IllegalStateException("offline");
    for(int attempt=0;attempt<2;attempt++)try(var session=ModelCandidateSources.openSession()) {
      for(int dependency=0;dependency<3;dependency++)
        assertSame(failure,assertThrows(IllegalStateException.class,()->ModelCandidateSources.freeze(
            "supplier",ModelCandidateRequest.from(null),()->{calls.incrementAndGet();throw failure;})));
      assertSame(failure,assertThrows(IllegalStateException.class,()->ModelCandidateSources.freeze(
          "supplier",new ModelCandidateRequest(1,List.of("different"),List.of(),List.of()),
          ()->{calls.incrementAndGet();throw failure;})));
    }
    assertEquals(2,calls.get());
  }
  @Test void projectionsAreDetachedAndScopedToAttemptAndSemanticBinding() {
    var scope=org.mockito.Mockito.mock(org.integratedmodelling.klab.api.scope.ContextScope.class);
    var semantic=new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding(
        org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding.VERSION,"reasoner","session",3,"fingerprint","lease");
    var binding=new org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding(
        1,"cycle","context","runtime",true,semantic);
    org.mockito.Mockito.when(scope.getResolutionCycleBinding()).thenReturn(binding);
    var item=ModelCandidateSources.capture(List.of(namespace()),ModelCandidateRequest.from(null),"supplier",null)
        .getResults().iterator().next();
    var calls=new java.util.concurrent.atomic.AtomicInteger();
    java.util.function.Function<KimNamespace,org.integratedmodelling.klab.api.knowledge.Model> mapper=source->{
      calls.incrementAndGet();var model=new ModelImpl();model.setUrn(item.getResourceUrn());
      model.setCoverage(org.integratedmodelling.klab.api.geometry.Geometry.create("*"));
      model.getMetadata().put("original","value");return model;
    };
    try(var session=ModelCandidateSources.openSession()) {
      var first=ModelCandidateSources.project(item,scope,mapper);
      first.getMetadata().put("admission","consumer-specific");
      var second=ModelCandidateSources.project(item,scope,mapper);
      assertNotSame(first,second);assertEquals(1,calls.get());
      assertEquals("value",second.getMetadata().get("original"));
      assertFalse(second.getMetadata().containsKey("admission"));
      assertNotNull(second.getCoverage());
      org.mockito.Mockito.when(scope.getResolutionCycleBinding()).thenReturn(
          new org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding(
              1,"other","context","runtime",true,semantic));
      ModelCandidateSources.project(item,scope,mapper);assertEquals(2,calls.get());
      item.getMetadata().put(ModelCandidateSources.HASH,"invalid");
      assertThrows(IllegalArgumentException.class,()->ModelCandidateSources.project(item,scope,mapper));
    }
    item.getMetadata().put(ModelCandidateSources.HASH,
        org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest.sourceHash(
            item.getMetadata().get(ModelCandidateSources.SOURCE).toString()));
    try(var session=ModelCandidateSources.openSession()) {
      ModelCandidateSources.project(item,scope,mapper);assertEquals(3,calls.get());
    }
  }

  @Test void provenProjectionsCrossSiblingAttemptsOnlyForExactSourceAndOwner() {
    var scope = org.mockito.Mockito.mock(org.integratedmodelling.klab.api.scope.ContextScope.class);
    var semantic = new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding(
        "semantic-cycle-v1", "reasoner", "session", 3, "fingerprint", "lease");
    var binding = new org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding(
        1, "cycle", "context", "runtime", true, semantic);
    org.mockito.Mockito.when(scope.getResolutionCycleBinding()).thenReturn(binding);
    var item = ModelCandidateSources.capture(List.of(namespace()), ModelCandidateRequest.from(null),
        "supplier", null).getResults().iterator().next();
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    java.util.function.BiFunction<KimNamespace, Boolean, ModelCandidateSources.CandidateProjection>
        mapper = (ns, prove) -> {
          calls.incrementAndGet();
          var model = new ModelImpl();
          model.setUrn(item.getResourceUrn());
          return new ModelCandidateSources.CandidateProjection(model, prove);
        };
    var cache = new ModelCandidateSources.SharedCatalogs();
    try (var session = cache.openSession("owner")) {
      var first = ModelCandidateSources.project(item, scope, mapper);
      first.getMetadata().put("attempt", "mutable");
    }
    try (var session = cache.openSession("owner")) {
      var sibling = ModelCandidateSources.project(item, scope, mapper);
      assertFalse(sibling.getMetadata().containsKey("attempt"));
      assertEquals(1, calls.get());
      var original = item.getMetadata().get(ModelCandidateSources.SOURCE);
      item.getMetadata().put(ModelCandidateSources.SOURCE, original + " ");
      assertThrows(IllegalArgumentException.class, () -> ModelCandidateSources.project(item, scope, mapper));
      item.getMetadata().put(ModelCandidateSources.SOURCE, original);
    }
    try (var session = cache.openSession("other-owner")) {
      ModelCandidateSources.project(item, scope, mapper);
      assertEquals(2, calls.get());
    }
    org.mockito.Mockito.when(scope.getResolutionCycleBinding()).thenReturn(
        new org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding(
            1, "other-cycle", "context", "runtime", true, semantic));
    try (var session = cache.openSession("owner")) {
      ModelCandidateSources.project(item, scope, mapper);
      assertEquals(3, calls.get());
    }
  }

  @Test void declinedProofPreservesPerAttemptMapping() {
    var scope = org.mockito.Mockito.mock(org.integratedmodelling.klab.api.scope.ContextScope.class);
    var semantic = new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding(
        "semantic-cycle-v1", "reasoner", "session", 3, "fingerprint", "lease");
    org.mockito.Mockito.when(scope.getResolutionCycleBinding()).thenReturn(
        new org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding(
            1, "cycle", "context", "runtime", true, semantic));
    var item = ModelCandidateSources.capture(List.of(namespace()), ModelCandidateRequest.from(null),
        "supplier", null).getResults().iterator().next();
    var cache = new ModelCandidateSources.SharedCatalogs();
    for (var shouldProve : List.of(true, false)) {
      try (var session = cache.openSession("owner")) {
        var model = ModelCandidateSources.project(item, scope, (ns, prove) -> {
          assertEquals(shouldProve, prove);
          var mapped = new ModelImpl();
          mapped.getMetadata().put("invocation", prove);
          return new ModelCandidateSources.CandidateProjection(mapped, false);
        });
        assertEquals(shouldProve, model.getMetadata().get("invocation"));
      }
    }
  }

  static KimNamespaceImpl namespace() {
    var source=new KimNamespaceImpl();source.setUrn("ns");source.setProjectName("project");source.setScope(KlabStatement.Scope.PUBLIC);
    source.setSourceCode("namespace ns; model test:Width named width;");source.setLastUpdateTimestamp(1);
    for(var visibility:KlabStatement.Scope.values()) {
      var model=new KimModelImpl();model.setUrn("ns."+visibility.name());model.setNamespace("ns");model.setProjectName("project");model.setScope(visibility);source.getStatements().add(model);
    }
    return source;
  }
  @Test void sourceSnapshotsAreDetachedAndCarryNoProviderAdmissionGrant() {
    var source=namespace();source.getMetadata().put(ResourcesService.NAMESPACE_ADMISSION_METADATA,"provider-grant");
    var captured=ModelCandidateSources.capture(List.of(source),new ModelCandidateRequest(1,List.of(),List.of(),List.of()),"supplier",null);
    assertEquals(1,captured.getResults().size());var item=captured.getResults().iterator().next();
    source.setSourceCode("changed");source.setLastUpdateTimestamp(2);
    var restored=ModelCandidateSources.read(item);assertEquals(1,restored.getLastUpdateTimestamp());assertFalse(restored.getMetadata().containsKey(ResourcesService.NAMESPACE_ADMISSION_METADATA));
    assertFalse(restored.getSourceCode().equals("changed"));
    item.getMetadata().put(ModelCandidateSources.HASH,"wrong");assertThrows(IllegalArgumentException.class,()->ModelCandidateSources.read(item));
  }
  @Test void lexicalNamespaceProjectScenarioAndInactiveRulesRemainIndependent() {
    var source=namespace();
    source.setScope(KlabStatement.Scope.PRIVATE);
    assertEquals(1,ModelCandidateSources.capture(List.of(source),ModelCandidateRequest.from(null),"s",null).getResults().size(),
        "A public model remains discoverable without lexical request constraints; namespace scope does not replace model visibility");
    assertEquals(3,ModelCandidateSources.capture(List.of(source),new ModelCandidateRequest(1,List.of("ns"),List.of("project"),List.of()),"s",null).getResults().size());
    source.setScenario(true);
    assertTrue(ModelCandidateSources.capture(List.of(source),new ModelCandidateRequest(1,List.of(),List.of(),List.of()),"s",null).isEmpty());
    assertEquals(1,ModelCandidateSources.capture(List.of(source),new ModelCandidateRequest(1,List.of(),List.of(),List.of("ns")),"s",null).getResults().size());
    source.setInactive(true);assertTrue(ModelCandidateSources.capture(List.of(source),new ModelCandidateRequest(1,List.of("ns"),List.of("project"),List.of()),"s",null).isEmpty());
  }
}
