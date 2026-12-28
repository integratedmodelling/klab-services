package org.integratedmodelling.klab.services.resolver;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ModelCandidateSources;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.knowledge.Model;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.lang.kim.KlabStatement;
import org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness;
import org.integratedmodelling.klab.api.services.resources.ModelCandidateRequest;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CandidatePortBatchTest {
  private static final String FINGERPRINT = "semantic-content-v2:" + "a".repeat(64);
  private final ContextScope scope = mock(ContextScope.class);
  private final Reasoner actor = mock(Reasoner.class);
  private final ResolverService resolver = mock(ResolverService.class, CALLS_REAL_METHODS);
  private final ModelCandidateSources.SharedCatalogs catalog = new ModelCandidateSources.SharedCatalogs();
  private final List<List<String>> mapped = new ArrayList<>();
  private final List<List<String>> proven = new ArrayList<>();
  private String reject;
  private String reusable;
  private boolean truncateBatch;

  @BeforeAll static void setup() {
    ServiceConfiguration.injectInstantiators();
  }

  @BeforeEach void bind() {
    var status = mock(KlabService.ServiceStatus.class);
    var metadata = Metadata.create();
    metadata.put(Reasoner.MODEL_PORT_BATCH_METADATA, true);
    when(status.getMetadata()).thenReturn(metadata);
    when(actor.status()).thenReturn(status);
    when(scope.getService(Reasoner.class)).thenReturn(actor);
    var semantic = new SemanticCycleBinding(
        SemanticCycleBinding.VERSION, "reasoner", "session", 3, FINGERPRINT, "lease");
    when(scope.getResolutionCycleBinding()).thenReturn(
        new ResolutionCycleBinding(1, "cycle", "context", "runtime", true, semantic));
    when(actor.resolveModelPorts(anyList(), anyBoolean())).thenAnswer(call -> {
      List<KimObservable> ports = call.getArgument(0);
      var names = ports.stream().map(KimObservable::getUrn).toList();
      mapped.add(names);
      if (reject != null && names.contains(reject)) throw new IllegalStateException("Bad model");
      if (truncateBatch && names.size() > 2)
        return new Reasoner.ModelPorts(List.of(value("test:Wrong")), Set.of());
      return new Reasoner.ModelPorts(names.stream().map(CandidatePortBatchTest::value).toList(),
          call.<Boolean>getArgument(1) ? Set.copyOf(names) : Set.of());
    });
    when(actor.semanticDependencies(any(), same(scope))).thenAnswer(call -> {
      SemanticDependencyRequest request = call.getArgument(0);
      proven.add(request.obligations());
      var authority = new SemanticDependencyWitness.AuthorityUse(
          "TAXA", SemanticDependencyWitness.Kind.SNAPSHOT, "b".repeat(64), Long.MAX_VALUE);
      return new SemanticDependencyWitness(SemanticDependencyWitness.VERSION,
          SemanticDependencyWitness.Status.COMPLETE, "reasoner", 3, FINGERPRINT,
          request.inputHash(), reusable != null && request.obligations().contains(reusable)
              ? List.of() : List.of(authority), null);
    });
  }

  private static Observable value(String name) {
    var concept = new ConceptImpl();
    concept.setUrn(name);
    concept.setType(EnumSet.of(SemanticType.QUALITY));
    return ObservableImpl.promote(concept, null);
  }

  private static KimObservable syntax(String name) {
    var syntax = new KimObservableImpl();
    syntax.setUrn(name);
    return syntax;
  }

  private static ResourceSet candidates(int count) {
    var namespace = new KimNamespaceImpl();
    namespace.setUrn("supply");
    namespace.setProjectName("project");
    namespace.setSourceCode("namespace supply;");
    for (int i = 0; i < count; i++) {
      var model = new KimModelImpl();
      model.setUrn("supply.m" + i);
      model.setNamespace("supply");
      model.setProjectName("project");
      model.setScope(KlabStatement.Scope.PUBLIC);
      model.getObservables().add(syntax("test:Output" + i));
      model.getDependencies().add(syntax("test:Input" + i));
      namespace.getStatements().add(model);
    }
    return ModelCandidateSources.capture(
        List.of(namespace), ModelCandidateRequest.from(null), "provider", null);
  }

  private List<Model> ingest(ResourceSet response) {
    return resolver.ingestResources(response, scope, Model.class, true);
  }

  @Test void nineAuthoritySensitiveCandidatesAcrossFiftyFiveQueries() {
    var response = candidates(9);
    var expected = response.getResults().stream().map(ResourceSet.Resource::getResourceUrn).toList();
    try (var session = catalog.openSession("owner")) {
      assertEquals(9, ingest(response).size(), () -> response.getNotifications().toString());
    }
    assertEquals(9, proven.size());
    assertTrue(proven.stream().allMatch(reads -> reads.size() == 2));
    assertEquals(9, mapped.size());
    mapped.clear();
    for (int i = 0; i < 55; i++) {
      try (var session = catalog.openSession("owner")) {
        var models = ingest(response);
        assertEquals(expected, models.stream().map(Model::getUrn).toList());
        for (var model : models) {
          var suffix = model.getUrn().substring("supply.m".length());
          assertEquals("test:Output" + suffix, model.getObservables().getFirst().getUrn());
          assertEquals("test:Input" + suffix, model.getDependencies().getFirst().getUrn());
        }
      }
    }
    assertEquals(9, proven.size());
    assertEquals(990, mapped.stream().mapToInt(List::size).sum());
    assertEquals(55, mapped.size());
  }

  @Test void hitsStayDetachedAndNewOwnerRequiresFreshProofs() {
    var response = candidates(5);
    reusable = "test:Output2";
    try (var session = catalog.openSession("owner")) {
      ingest(response);
    }
    mapped.clear();
    try (var session = catalog.openSession("owner")) {
      var models = ingest(response);
      assertEquals(5, models.size());
      assertEquals(8, mapped.stream().mapToInt(List::size).sum());
      assertFalse(mapped.stream().anyMatch(ports -> ports.contains(reusable)));
      var first = models.getFirst();
      first.getDependencies().clear();
      first.getMetadata().put("consumer", "mutated");
      mapped.clear();
      var second = ingest(response).getFirst();
      assertEquals(1, second.getDependencies().size());
      assertFalse(second.getMetadata().containsKey("consumer"));
      assertTrue(mapped.isEmpty());
    }
    assertEquals(5, proven.size());
    try (var session = catalog.openSession("other")) {
      assertEquals(5, ingest(response).size());
    }
    assertEquals(10, proven.size());
    assertEquals(5, mapped.size());
  }

  @Test void oneInvalidModelReportsIncompleteDiscoveryAndKeepsOrderedSiblings() {
    var response = candidates(3);
    reject = "test:Input1";
    var valid = response.getResults().stream().map(ResourceSet.Resource::getResourceUrn)
        .filter(urn -> !urn.equals("supply.m1")).toList();
    try (var session = ModelCandidateSources.openSession()) {
      assertEquals(valid, ingest(response).stream().map(Model::getUrn).toList());
      assertEquals(1, response.getNotifications().size());
      var warning = response.getNotifications().iterator().next().getMessage();
      assertTrue(warning.contains(ModelCandidateSources.INCOMPLETE));
      assertTrue(warning.contains("supply.m1"));
      assertEquals(List.of(6, 2, 2, 2), mapped.stream().map(List::size).toList());
    }
  }

  @Test void truncatedBatchCannotMisassignPorts() {
    truncateBatch = true;
    try (var session = ModelCandidateSources.openSession()) {
      var models = ingest(candidates(2));
      assertEquals(2, models.size());
      for (var model : models) {
        var index = model.getUrn().substring("supply.m".length());
        assertEquals("test:Output" + index, model.getObservables().getFirst().getUrn());
        assertEquals("test:Input" + index, model.getDependencies().getFirst().getUrn());
      }
      assertEquals(List.of(4, 2, 2), mapped.stream().map(List::size).toList());
    }
  }

  @Test void missingSourceModelCannotEnterTheBatch() {
    var response = candidates(3);
    var missing = response.getResults().iterator().next();
    var metadata = missing.getMetadata();
    var text = metadata.get(ModelCandidateSources.SOURCE).toString()
        .replace(missing.getResourceUrn(), "supply.absent");
    metadata.put(ModelCandidateSources.SOURCE, text);
    metadata.put(ModelCandidateSources.HASH,
        org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest.sourceHash(text));
    try (var session = ModelCandidateSources.openSession()) {
      var models = ingest(response);
      assertEquals(2, models.size());
      assertEquals(List.of(4), mapped.stream().map(List::size).toList());
      assertTrue(response.getNotifications().stream().anyMatch(n ->
          n.getMessage().contains(ModelCandidateSources.INCOMPLETE)
              && n.getMessage().contains(missing.getResourceUrn())));
    }
  }

  @Test void boundsTheBatchWithoutSplittingAModel() {
    try (var session = ModelCandidateSources.openSession()) {
      assertEquals(33, ingest(candidates(33)).size());
      assertEquals(List.of(64, 2), mapped.stream().map(List::size).toList());
    }
  }
}
