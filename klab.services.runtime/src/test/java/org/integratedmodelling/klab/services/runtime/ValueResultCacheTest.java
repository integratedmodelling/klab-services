package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.digitaltwin.impl.CommitImpl;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.runtime.ValueResultReuse;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding;
import org.integratedmodelling.klab.api.services.resolver.ResolutionConstraint;
import org.integratedmodelling.klab.api.services.resources.ValueSourceRevision;
import org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.lifecycle.ResolutionCycle;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ValueResultCacheTest {
  private static final String BUILDING = "infrastructure:Building";
  private static final String MONEY = "economics:MarketValue";
  private static final String FLOOD = "probability of earth:Flood";
  private static final String PRICE_MODEL = "private model 2000001 as economics:MarketValue in EUR@2015;";
  private static final String RISK_MODEL = "private model 0.71 as probability of earth:Flood;";

  private final ServiceContextScope scope = mock(ServiceContextScope.class);
  private final DigitalTwin twin = mock(DigitalTwin.class);
  private final KnowledgeGraph graph = mock(KnowledgeGraph.class);
  private final ResourcesService resources = mock(ResourcesService.class);
  private final UserIdentity caller = mock(UserIdentity.class);
  private final ValueResultCache cache = new ValueResultCache();
  private final KimNamespaceImpl prices = source("prices", PRICE_MODEL);
  private final KimNamespaceImpl risk = source("risk", RISK_MODEL);

  private static KimNamespaceImpl source(String id, String model) {
    var source = new KimNamespaceImpl();
    source.setUrn(id);
    source.setProjectName("klab.staging.vxii");
    source.setSourceCode("private namespace " + id + ";\n" + model);
    return source;
  }

  private void cycle(String id, String session) {
    var semantics = new SemanticCycleBinding(SemanticCycleBinding.VERSION, "reasoner", session, 7,
        "worldview", "lease-" + id);
    var binding = new ResolutionCycleBinding(1, id, "ctx", "runtime", false, semantics);
    var cycle = new ResolutionCycle<>(id, "ctx", false, binding, () -> {});
    doReturn(cycle).when(scope).getResolutionCycle();
    when(scope.getResolutionCycleBinding()).thenReturn(binding);
  }

  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }

  @BeforeEach void setup() {
    when(scope.getId()).thenReturn("ctx");
    when(scope.getUser()).thenReturn(caller);
    when(caller.getId()).thenReturn("principal");
    when(caller.getUsername()).thenReturn("owner");
    when(scope.getObserverId()).thenReturn(11L);
    when(scope.getDigitalTwin()).thenReturn(twin);
    when(twin.getKnowledgeGraph()).thenReturn(graph);
    when(graph.isObservationCurrent(any(), eq(scope))).thenReturn(true);
    when(scope.getService(ResourcesService.class)).thenReturn(resources);
    when(resources.valueSourceRevision(scope)).thenAnswer(call ->
        ValueSourceRevision.capture("resources", List.of(prices, risk)));
    cycle("initial", "session");
  }

  private static ObservableImpl observable(String name, SemanticType type) {
    var concept = new ConceptImpl();
    concept.setName(name);
    concept.setUrn(name);
    concept.setReferenceName(name.replace(' ', '_'));
    concept.getType().add(type);
    if (type != SemanticType.SUBJECT) concept.getType().add(SemanticType.QUALITY);
    return ObservableImpl.promote(concept, null);
  }

  private static ValueExpression.Operation field(String owner, ValueOperator operator, String term) {
    return new ValueExpression.Operation(owner, 0, operator,
        new ValueExpression.Operand(ValueExpression.Kind.OBSERVABLE, term, null, null, null), -1, 0);
  }

  private static ObservationImpl map(long id, String cutoff, String probability) {
    var observable = observable("presence of " + BUILDING, SemanticType.PRESENCE);
    var selector = field("semantics.observable.observable", ValueOperator.WHOSE,
        MONEY + " > " + cutoff + ".EUR@2015");
    var where = field("semantics", ValueOperator.WHERE, FLOOD + " > " + probability);
    String declaration = "presence of (" + BUILDING + " whose " + selector.operand().source()
        + ") where " + where.operand().source();
    observable.applyValueExpression(new ValueExpression(ValueExpression.VERSION, declaration, List.of(
        where, new ValueExpression.Operation(where.operandOwner(), 0, ValueOperator.GREATER,
            new ValueExpression.Operand(ValueExpression.Kind.NUMBER, probability, probability, null, null), -1, 0),
        selector, new ValueExpression.Operation(selector.operandOwner(), 0, ValueOperator.GREATER,
            new ValueExpression.Operand(ValueExpression.Kind.QUANTITY, cutoff + ".EUR@2015",
                cutoff, null, "EUR@2015"), -1, 0))));
    return observation(id, observable);
  }

  private static ObservationImpl observation(long id, ObservableImpl field) {
    var result = new ObservationImpl();
    result.setId(id);
    result.setUrn("test:" + id);
    result.setObservable(field);
    result.setGeometry(Geometry.create(StorageConsumerExecutionTest.GRID));
    result.setResolvedCoverage(1.0);
    result.setEventTimestamps(List.of(0L));
    return result;
  }

  private void commit(Observation observation, boolean raw) {
    var tx = mock(DigitalTwin.Transaction.class);
    var action = new AtomicReference<Runnable>();
    doAnswer(call -> { action.set(call.getArgument(0)); return null; }).when(tx).afterCommit(any());
    cache.stage(observation, raw, scope, tx);
    assertFalse(cache.current(observation, observation, scope));
    action.get().run();
  }

  private void useNativeCache() {
    var local = mock(DigitalTwinImpl.class);
    when(scope.getDigitalTwin()).thenReturn(local);
    when(local.getKnowledgeGraph()).thenReturn(graph);
    when(local.valueResults()).thenReturn(cache);
  }

  private static ActuatorImpl affected(Observation quality) {
    var reference = new ActuatorImpl();
    reference.setName("elevation");
    reference.setActuatorType(Actuator.Type.REFERENCE);
    reference.setObservation(quality);
    return reference;
  }

  @Test void affectedNativeReferencesKeepTheCheckedCatalogAcrossPortableReplay() throws Exception {
    useNativeCache();
    var targets = new java.util.ArrayList<ActuatorImpl>();
    for (int i = 0; i < 13; i++) {
      var nativeInput = observation(17 + i, observable("geography:Elevation", SemanticType.LENGTH));
      commit(nativeInput, true);
      targets.add(affected(nativeInput));
    }
    var digest = ValueSourceRevision.capture("resources", List.of(prices, risk)).digest();
    cycle("process", "session");
    for (var target : targets) {
      ValueResultCache.bindAffectedReference(target, target.getObservation(), scope);
      assertEquals(digest, target.getData().get(ValueResultCache.PLAN_REVISION));
    }
    verify(resources, times(2)).valueSourceRevision(scope); // one read per admitted cycle
    var reference = targets.getFirst();
    var quality = reference.getObservation();
    var mapper = JacksonConfiguration.newObjectMapper();
    var portable = CompiledDataflow.portableOccurrencePlan(reference);
    var restored = mapper.readValue(mapper.writerFor(Actuator.class).writeValueAsBytes(portable),
        Actuator.class);
    assertEquals(Actuator.Type.REFERENCE, restored.getActuatorType());
    assertEquals(quality.getId(), restored.getObservation().getId());
    assertEquals(digest, restored.getData().get(ValueResultCache.PLAN_REVISION));
    var replay = new ValueResultCache.Replay(scope);
    replay.check(restored);
    replay.check(restored);
    verify(resources, times(3)).valueSourceRevision(scope);

    risk.setSourceCode(risk.getSourceCode().replace("0.71", "0.70"));
    cycle("changed", "session");
    var fresh = affected(quality);
    var stale = assertThrows(IllegalStateException.class, () ->
        ValueResultCache.bindAffectedReference(fresh, quality, scope));
    assertTrue(stale.getMessage().contains("VALUE_OPERATOR_REPLAN"));
    assertFalse(fresh.getData().containsKey(ValueResultCache.PLAN_REVISION));
    assertThrows(IllegalStateException.class, () -> new ValueResultCache.Replay(scope).check(restored));
    verify(resources, times(5)).valueSourceRevision(scope);
  }

  @Test void unknownDerivedOrInvalidatedProcessTargetsCannotAcquireACatalogKey() {
    useNativeCache();
    var quality = observation(17, observable("geography:Elevation", SemanticType.LENGTH));
    var reference = affected(quality);
    assertThrows(IllegalStateException.class, () ->
        ValueResultCache.bindAffectedReference(reference, quality, scope));
    verifyNoInteractions(resources);
    commit(quality, false);
    assertThrows(IllegalStateException.class, () ->
        ValueResultCache.bindAffectedReference(reference, quality, scope));
    cache.changed(List.of(quality.getId()));
    commit(quality, true);
    cache.changed(List.of(quality.getId()));
    assertThrows(IllegalStateException.class, () ->
        ValueResultCache.bindAffectedReference(reference, quality, scope));
    assertFalse(reference.getData().containsKey(ValueResultCache.PLAN_REVISION));
    verify(resources).valueSourceRevision(scope);
  }

  @Test void nativeProcessTargetNeedsBothTheOriginalCatalogAndAnActiveCycle() {
    useNativeCache();
    var quality = observation(17, observable("geography:Elevation", SemanticType.LENGTH));
    var reference = affected(quality);
    commit(quality, true);
    doReturn(null).when(scope).getResolutionCycle();
    assertThrows(IllegalStateException.class, () ->
        ValueResultCache.bindAffectedReference(reference, quality, scope));
    cycle("unknown", "session");
    when(resources.valueSourceRevision(scope)).thenReturn(null);
    var unavailable = observation(18, observable("geography:Elevation", SemanticType.LENGTH));
    commit(unavailable, true);
    var missing = affected(unavailable);
    assertThrows(IllegalStateException.class, () ->
        ValueResultCache.bindAffectedReference(missing, unavailable, scope));
    assertFalse(missing.getData().containsKey(ValueResultCache.PLAN_REVISION));
    verify(resources, times(2)).valueSourceRevision(scope);
  }

  @Test void distributedLeafRetainsItsReceiptUntilPublicationInvalidatesInputs() {
    useNativeCache();
    var output = observation(17, observable("test:Projection", SemanticType.QUALITY));
    var plan = new ActuatorImpl();
    plan.setActuatorType(Actuator.Type.OBSERVE);
    plan.setObservation(output);
    plan.getData().put(org.integratedmodelling.klab.api.knowledge.DistributedQualityBinding.DATA_KEY,
        "{\"members\":\"each test:Region\",\"quality\":\"test:Flow\",\"contained\":true}");
    var tx = mock(DigitalTwin.Transaction.class);
    var action = new AtomicReference<Runnable>();
    doAnswer(call -> { action.set(call.getArgument(0)); return null; }).when(tx).afterCommit(any());
    ValueResultCache.bind(java.util.Map.of(plan, output), scope, tx);
    assertFalse(cache.current(output, output, scope));
    action.get().run();
    for (int i = 0; i < 10; i++) assertTrue(cache.current(output, output, scope));
    verify(resources, times(1)).valueSourceRevision(scope);
    cache.changed(List.of(23L));
    assertFalse(cache.current(output, output, scope));
  }

  @Test void noOpSaveAndSupplierRestartRetainResultsButEitherConditionModelInvalidates() {
    var output = map(13, "2000000", "0.7");
    var request = map(-2, "2000000", "0.7");
    commit(output, false);
    assertTrue(cache.current(request, output, scope));
    prices.setLastUpdateTimestamp(222);
    cycle("noop", "session");
    assertTrue(cache.current(request, output, scope));
    var restarted = mock(ResourcesService.class);
    when(restarted.valueSourceRevision(scope)).thenAnswer(call ->
        ValueSourceRevision.capture("resources", List.of(risk, prices)));
    when(scope.getService(ResourcesService.class)).thenReturn(restarted);
    cycle("restart", "session");
    assertTrue(cache.current(request, output, scope));
    prices.setSourceCode(prices.getSourceCode().replace("2000001", "2000000"));
    cycle("price", "session");
    assertFalse(cache.current(request, output, scope));
    prices.setSourceCode(source("prices", PRICE_MODEL).getSourceCode());
    risk.setSourceCode(risk.getSourceCode().replace("0.71", "0.70"));
    cycle("flood", "session");
    assertFalse(cache.current(request, output, scope));
    risk.setSourceCode(source("risk", RISK_MODEL).getSourceCode());
    cycle("reasoner", "restarted");
    assertFalse(cache.current(request, output, scope));
    assertFalse(new ValueResultCache().current(request, output, scope));
  }

  @Test void twoCutoffsKeepEligibleNativeInputsAndOneCatalogReadPerCycle() {
    var output = map(13, "2000000", "0.7");
    commit(output, false);
    var flood = observation(14, observable(FLOOD, SemanticType.PROBABILITY));
    commit(flood, true);
    assertFalse(cache.current(map(-2, "2000001", "0.7"), output, scope));
    assertFalse(cache.current(map(-2, "2000000", "0.71"), output, scope));
    assertTrue(cache.current(flood, flood, scope));
    for (long id = 100; id < 113; id++) {
      var building = observation(id, observable(BUILDING, SemanticType.SUBJECT));
      when(scope.getContextObservation()).thenReturn(building);
      var price = observation(1000 + id, observable(MONEY, SemanticType.MONEY));
      commit(price, true);
      assertTrue(cache.current(price, price, scope));
      when(scope.getContextObservation()).thenReturn(null);
      assertFalse(cache.current(price, price, scope));
    }
    verify(resources).valueSourceRevision(scope);
    cache.changed(List.of());
    assertFalse(cache.current(output, output, scope));
    assertTrue(cache.current(flood, flood, scope));
    cache.changed(List.of(flood.getId()));
    assertFalse(cache.current(flood, flood, scope));
  }

  @Test void siblingMapPreservesAnEarlierResultButChangesToItsInputsDoNot() {
    var first = map(13, "2000000", "0.7");
    var second = map(14, "2000001", "0.7");
    commit(first, false);
    commit(second, false);
    var added = new CommitImpl();
    added.getAddedAssets().add(14L);
    added.getAddedObservations().add(14L);
    added.getModifiedAssets().addAll(List.of(11L, 14L));
    added.getBookkeepingOnlyAssets().add(11L);
    cache.published(added, List.of(second), false);
    assertTrue(cache.current(first, first, scope));
    added.getModifiedAssets().add(17L);
    cache.published(added, List.of(second), false);
    assertFalse(cache.current(first, first, scope));
    commit(first, false);
    added.getModifiedAssets().remove(17L);
    cache.published(added, List.of(second), true);
    assertFalse(cache.current(first, first, scope));
  }

  @Test void scopeMediationSupportAndAuthorityMustStillMatch() {
    var output = map(13, "2000000", "0.7");
    var request = map(-2, "2000000", "0.7");
    commit(output, false);
    when(scope.getObserverId()).thenReturn(12L);
    assertFalse(cache.current(request, output, scope));
    when(scope.getObserverId()).thenReturn(11L);
    when(caller.getId()).thenReturn("another-identity");
    assertFalse(cache.current(request, output, scope));
    when(caller.getId()).thenReturn("principal");
    when(scope.getResolutionConstraints()).thenReturn(List.of(
        ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionNamespace, "another")));
    assertFalse(cache.current(request, output, scope));
    when(scope.getResolutionConstraints()).thenReturn(List.of());
    request.getMetadata().put(ValueOperatorPlan.RATE_KEY, "different quote");
    assertFalse(cache.current(request, output, scope));
    request.getMetadata().remove(ValueOperatorPlan.RATE_KEY);
    assertTrue(cache.current(request, output, scope));
    request.setGeometry(Geometry.create("T0(1){tstart=0,tend=10,ttype=PHYSICAL}"));
    assertFalse(cache.current(request, output, scope));
    when(graph.isObservationCurrent(any(), eq(scope))).thenReturn(false);
    assertFalse(cache.current(output, output, scope));
  }

  @Test void rollbackAndUnavailableSuppliersNeverAuthorizeAnOldAnswer() {
    var output = map(13, "2000000", "0.7");
    var tx = mock(DigitalTwin.Transaction.class);
    var rollback = new AtomicReference<Runnable>();
    doAnswer(call -> { rollback.set(call.getArgument(0)); return null; }).when(tx).afterRollback(any());
    cache.stage(output, false, scope, tx);
    rollback.get().run();
    assertFalse(output.getMetadata().containsKey(ValueOperatorPlan.PROTECTED));
    assertFalse(cache.current(output, output, scope));
    commit(output, false);
    when(tx.isFailed()).thenReturn(true);
    when(scope.getCurrentTransaction()).thenReturn(tx);
    assertFalse(cache.current(output, output, scope));
    when(scope.getCurrentTransaction()).thenReturn(null);
    cycle("legacy", "session");
    when(resources.valueSourceRevision(scope)).thenReturn(null);
    assertFalse(cache.current(output, output, scope));
    cycle("offline", "session");
    when(resources.valueSourceRevision(scope)).thenThrow(new IllegalStateException("unavailable"));
    assertFalse(cache.current(output, output, scope));
  }

  @Test void registrationRequiresTheOwningLiveTransactionAndEffectiveModelVisibility() {
    var flood = observation(14, observable(FLOOD, SemanticType.PROBABILITY));
    commit(flood, true);
    var remote = mock(ServiceContextScope.class);
    var tx = mock(DigitalTwinImpl.TransactionImpl.class);
    when(remote.getDigitalTwin()).thenReturn(twin);
    when(remote.getUser()).thenReturn(caller);
    when(remote.getObserverId()).thenReturn(11L);
    when(remote.getId()).thenReturn("ctx");
    doReturn(scope.getResolutionCycleBinding()).when(remote).getResolutionCycleBinding();
    when(graph.isObservationCurrent(any(), eq(remote))).thenReturn(true);
    var request = observation(-2, observable(FLOOD, SemanticType.PROBABILITY));
    request.getMetadata().put(ValueOperatorPlan.INPUT_REQUEST, ValueResultReuse.visibility(scope));
    assertFalse(cache.current(request, flood, remote));
    when(remote.getCurrentTransaction()).thenReturn(tx);
    when(tx.executionScope()).thenReturn(scope);
    assertTrue(cache.current(request, flood, remote));
    when(remote.getResolutionConstraints()).thenReturn(List.of(
        ResolutionConstraint.of(ResolutionConstraint.Type.ResolutionNamespace, "private.other")));
    request.getMetadata().put(ValueOperatorPlan.INPUT_REQUEST, ValueResultReuse.visibility(remote));
    assertFalse(cache.current(request, flood, remote));
    request.getMetadata().put(ValueOperatorPlan.INPUT_REQUEST, ValueResultReuse.visibility(scope));
    when(remote.getResolutionCycleBinding()).thenReturn(null);
    assertFalse(cache.current(request, flood, remote));
    doReturn(scope.getResolutionCycleBinding()).when(remote).getResolutionCycleBinding();
    when(tx.isFailed()).thenReturn(true);
    assertFalse(cache.current(request, flood, remote));
  }

  @Test void portableBuildingPlanRechecksItsSourcesOnceAndDoesNotGrantReuse() throws Exception {
    var output = map(13, "2000000", "0.7");
    var plan = new ActuatorImpl();
    plan.setObservation(output);
    plan.setName("building_prices");
    plan.setActuatorType(Actuator.Type.OBSERVE);
    var revision = ValueSourceRevision.capture("resources", List.of(prices, risk));
    plan.getData().put(ValueResultCache.PLAN_REVISION, revision.digest());
    var mapper = JacksonConfiguration.newObjectMapper();
    var portable = CompiledDataflow.portableOccurrencePlan(plan);
    var restored = mapper.readValue(mapper.writerFor(Actuator.class).writeValueAsBytes(portable),
        Actuator.class);
    var replay = new ValueResultCache.Replay(scope);
    replay.check(restored);
    replay.check(restored);
    verify(resources, times(1)).valueSourceRevision(scope);
    assertEquals(output.getObservable().getValueExpression(),
        restored.getObservation().getObservable().getValueExpression());
    assertFalse(cache.current(output, restored.getObservation(), scope));
    risk.setSourceCode(risk.getSourceCode().replace("0.71", "0.70"));
    assertThrows(IllegalStateException.class, () -> new ValueResultCache.Replay(scope).check(restored));
    restored.getData().remove(ValueResultCache.PLAN_REVISION);
    assertThrows(IllegalStateException.class, () -> replay.check(restored));
    var plain = new ActuatorImpl();
    plain.setObservation(observation(15, observable(FLOOD, SemanticType.PROBABILITY)));
    new ValueResultCache.Replay(scope).check(plain);
    verify(resources, times(2)).valueSourceRevision(scope);
  }

  @Test void completeSupplierSetsSurviveCompactTransport() throws Exception {
    var one = ValueSourceRevision.capture("r1", List.of(prices, risk));
    var two = ValueSourceRevision.capture("r2", List.of(risk));
    assertEquals(one, ValueSourceRevision.capture("r1", List.of(risk, prices)));
    assertNotEquals(one, ValueSourceRevision.capture("r1", List.of(risk)));
    assertNull(ValueSourceRevision.capture("r1", List.of(prices, prices)));
    assertNull(ValueSourceRevision.merge(java.util.Arrays.asList(one, null)));
    var merged = ValueSourceRevision.merge(List.of(one, two));
    assertEquals(merged, ValueSourceRevision.merge(List.of(two, one)));
    var mapper = JacksonConfiguration.newObjectMapper();
    var wire = mapper.writeValueAsBytes(merged);
    assertTrue(wire.length < 128);
    assertEquals(merged, mapper.readValue(wire, ValueSourceRevision.class));
    assertThrows(IllegalArgumentException.class, () -> new ValueSourceRevision(2, merged.digest()));
  }
}
