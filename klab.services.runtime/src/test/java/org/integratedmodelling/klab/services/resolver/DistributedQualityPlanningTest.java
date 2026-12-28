package org.integratedmodelling.klab.services.resolver;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding;
import org.integratedmodelling.klab.api.knowledge.DistributedQualityPlan;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;
import org.integratedmodelling.klab.api.services.resolver.objects.ObservationStrategyImpl;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class DistributedQualityPlanningTest {
  @BeforeAll static void configure() { CollectiveReductionPlanningTest.configure(); }
  final CollectiveReductionPlanningTest f = new CollectiveReductionPlanningTest();
  final org.integratedmodelling.klab.api.knowledge.Observable target =
      CollectiveReductionPlanningTest.observable("test:Height of each test:Tree", SemanticType.QUALITY);
  final org.integratedmodelling.klab.api.knowledge.observation.Observation request =
      f.observation(-14, "request", target);
  final DistributedQualityBinding binding =
      new DistributedQualityBinding(f.trees.getUrn(), "test:Height", false);
  final ObservationStrategyImpl fallback = new ObservationStrategyImpl();

  DistributedQualityPlanningTest() {
    when(f.scope.getId()).thenReturn("district");
    fallback.setUrn("test:distributed");
    fallback.setRank(1);
    fallback.setDistributedQuality(binding);
    var direct = CollectiveReductionPlanningTest.flat(target);
    direct.setUrn(DistributedQualityBinding.DIRECT_PROVIDER);
    doReturn(List.of(direct, fallback))
        .when(f.reasoner).computeObservationStrategies(request, f.scope);
    doReturn(List.of()).when(f.compiler).queryModels(eq(target), any(), eq(f.scope), any());
  }

  @Test void geometryAloneProducesPortableContinuationAndNoSyntheticObservation() throws Exception {
    when(f.scope.getContextObservation()).thenReturn(null);
    var graph = f.compiler.resolve(request, f.scope);
    assertFalse(graph.isEmpty());
    assertNotNull(graph.memberResult);
    var flow = new DataflowCompiler(request, graph, f.scope).compile();
    var mapper = JacksonConfiguration.newObjectMapper();
    var sent = mapper.readValue(mapper.writeValueAsBytes(flow), Dataflow.class);
    assertFalse(sent.isEmpty());
    assertTrue(sent.getComputation().isEmpty());
    var plan = Utils.Json.parseObject(
        sent.getMetadata().get(DistributedQualityBinding.DATA_KEY).toString(), DistributedQualityPlan.class);
    assertEquals(binding, plan.binding());
    plan.require(request, f.scope, "reasoner", 3, null, null);
    assertThrows(IllegalStateException.class, () -> plan.require(request, f.scope, "reasoner", 4, null, null));
    when(f.scope.getContextObservation()).thenReturn(f.context);
    assertThrows(IllegalStateException.class, () -> plan.require(request, f.scope, "reasoner", 3, null, null));
    verify(f.scope, never()).observation(f.trees);
  }

  @Test void directModelPreemptsMemberWork() {
    when(f.scope.getContextObservation()).thenReturn(null);
    when(f.model.getObservables()).thenReturn(List.of(target));
    doReturn(List.of(f.model)).when(f.compiler).queryModels(eq(target), any(), eq(f.scope), any());
    var graph = f.compiler.resolve(request, f.scope);
    assertFalse(graph.isEmpty());
    assertNull(graph.memberResult);
    assertFalse(new DataflowCompiler(request, graph, f.scope).compile().getComputation().isEmpty());
    verify(f.scope, never()).observation(f.trees);
    verify(f.compiler, never()).queryModels(eq(f.trees), any(), any(), any());
  }

  @Test void nativeHeadAloneCannotReplaceTheDistributedResult() {
    when(f.scope.getContextObservation()).thenReturn(null);
    when(f.model.getObservables()).thenReturn(List.of(
        CollectiveReductionPlanningTest.observable(binding.quality(), SemanticType.QUALITY)));
    doReturn(List.of(f.model)).when(f.compiler).queryModels(eq(target), any(), eq(f.scope), any());
    assertNotNull(f.compiler.resolve(request, f.scope).memberResult);
    verify(f.compiler, times(1)).queryModels(eq(target), any(), eq(f.scope), any());
  }

  @Test void permissionAloneCannotSynthesizeAContainedMerge() {
    fallback.setDistributedQuality(new DistributedQualityBinding(f.trees.getUrn(), target.getUrn(), true));
    assertTrue(f.compiler.resolve(request, f.scope).isEmpty());
    verify(f.scope, never()).observation(f.trees);
  }

  @Test void detachedCollectiveInputPreservesSavedSourceRevision() {
    var namespace = new KimNamespaceImpl();
    namespace.setUrn("test");
    var model = new KimModelImpl();
    model.setNamespace("test");
    model.setUrn("test:mapper");
    namespace.getStatements().add(model);
    var member = new KimConceptImpl();
    member.setName("test:Tree");
    member.setCollective(true);
    member.setType(java.util.EnumSet.of(SemanticType.SUBJECT, SemanticType.COUNTABLE,
        SemanticType.OBSERVABLE));
    var meaning = new KimConceptImpl();
    meaning.setName("test:Height");
    meaning.setInherent(member);
    var port = new KimObservableImpl();
    port.setSemantics(meaning);
    port.setFormalName("measurements");
    port.setUrn(target.getUrn());
    model.getDependencies().add(port);
    var original = ModelValidationGate.sourceRevision(namespace);
    var detached = Utils.Json.parseObject(Utils.Json.asString(namespace), KimNamespace.class);
    assertEquals(original, ModelValidationGate.sourceRevision(detached));
    member.setCollective(false);
    assertNotEquals(original, ModelValidationGate.sourceRevision(namespace));
  }
}
