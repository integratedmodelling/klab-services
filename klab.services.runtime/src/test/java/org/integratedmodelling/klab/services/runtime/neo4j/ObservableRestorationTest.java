package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.services.client.engine.TableObservation;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.data.KnowledgeGraph.ConsequenceAssetSnapshot;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel.Fields;
import org.integratedmodelling.klab.api.digitaltwin.GraphModel.Labels;
import org.integratedmodelling.klab.api.exceptions.KlabStorageException;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Cohort;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.KlabService;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding;
import org.integratedmodelling.klab.api.services.runtime.objects.ResolutionCycleBinding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.EagerResult;
import org.neo4j.driver.Record;
import org.neo4j.driver.Values;

class ObservableRestorationTest {
  private static final String ELEVATION = "geography:Elevation";
  private static final String REGION = "earth:Region";
  private static final String TABLE = TableObservation.PREFIX + "test.summary";

  private final KnowledgeGraphNeo4j graph = mock(KnowledgeGraphNeo4j.class, CALLS_REAL_METHODS);
  private final ContextScope scope = mock(ContextScope.class);
  private final Reasoner reasoner = mock(Reasoner.class);
  private final KlabService.ServiceStatus status = mock(KlabService.ServiceStatus.class);

  @BeforeEach
  void bind() throws Exception {
    var pin = new SemanticCycleBinding(
        SemanticCycleBinding.VERSION, "reasoner", "session", 3, "fingerprint", "lease");
    when(scope.getResolutionCycleBinding())
        .thenReturn(new ResolutionCycleBinding(1, "cycle", "context", "runtime", false, pin));
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    when(reasoner.status()).thenReturn(status);
    when(status.getMetadata()).thenReturn(Metadata.create(Reasoner.OBSERVABLE_BATCH_METADATA, true));
    when(reasoner.resolveObservable(anyString())).thenAnswer(call -> meaning(call.getArgument(0)));
    when(reasoner.resolveObservables(anyList())).thenAnswer(call -> {
      List<String> definitions = call.getArgument(0);
      return definitions.stream().map(ObservableRestorationTest::meaning).toList();
    });
    var runtime = mock(RuntimeService.class);
    when(scope.getService(RuntimeService.class)).thenReturn(runtime);
    when(runtime.getUrl()).thenReturn(URI.create("http://127.0.0.1/runtime").toURL());
    doReturn(null).when(graph).query(anyString(), anyMap(), same(scope));
  }

  private static Observable meaning(String urn) {
    var concept = new ConceptImpl();
    concept.setUrn(urn);
    concept.setName(urn.substring(urn.indexOf(':') + 1));
    concept.getType().add(REGION.equals(urn) ? SemanticType.SUBJECT : SemanticType.QUALITY);
    return ObservableImpl.promote(concept, null);
  }

  private static Map<String, Object> properties(int index, String definition) {
    long id = 100L + index;
    return Map.of(
        Fields.ID, id, Fields.PARENT_ID, 9L, Fields.CHILDREN_COUNT, 0,
        Fields.NAME, "member" + id, Fields.URN, "context." + id,
        Fields.OBSERVABLE, definition, Fields.EVENT_TIMESTAMPS, List.of(id),
        Fields.RESOLVED_COVERAGE, index == 0 ? 0.375 : 1.0, Fields.ADAPTER_ID, "source" + id);
  }

  private static EagerResult rows(List<String> definitions) {
    var records = IntStream.range(0, definitions.size()).mapToObj(index -> {
      var fields = Values.value(properties(index, definitions.get(index)));
      var record = mock(Record.class);
      when(record.values()).thenReturn(List.of(fields));
      return record;
    }).toList();
    var result = mock(EagerResult.class);
    when(result.records()).thenReturn(records);
    return result;
  }

  @Test
  void oneOrderedRequestPerReadPreservesRepeatedMeaningsAndNativeFields() {
    var definitions = IntStream.range(0, 13).mapToObj(i -> i % 3 == 0 ? REGION : ELEVATION).toList();
    var input = rows(definitions);
    var restored = graph.adapt(input, Observation.class, scope);
    verify(reasoner).resolveObservables(definitions);
    assertEquals(definitions, restored.stream().map(o -> o.getObservable().getUrn()).toList());
    for (int i = 0; i < restored.size(); i++) {
      var observation = restored.get(i);
      long id = 100L + i;
      assertEquals(id, observation.getId());
      assertEquals("context." + id, observation.getUrn());
      assertEquals(List.of(id), observation.getEventTimestamps());
      assertEquals(i == 0 ? 0.375 : 1.0, observation.getResolvedCoverage());
      assertEquals("source" + id, observation.getContextualizationData().getAdapterId());
    }
    var first = restored.get(1).getObservable();
    var second = restored.get(2).getObservable();
    assertNotSame(first, second);
    first.getMetadata().put("local", "changed");
    assertFalse(second.getMetadata().containsKey("local"));
    var refreshed = graph.adapt(input, Observation.class, scope);
    assertFalse(refreshed.get(1).getObservable().getMetadata().containsKey("local"));
    verify(reasoner, times(2)).resolveObservables(definitions);
    verify(reasoner, never()).resolveObservable(anyString());
  }

  @Test
  void cohortRowsRetainTheirOwnIdsAndParents() {
    var definitions = List.of(REGION, "test:River", REGION);
    var restored = graph.adapt(rows(definitions), Cohort.class, scope);
    assertEquals(List.of(100L, 101L, 102L), restored.stream().map(Cohort::getId).toList());
    assertTrue(restored.stream().allMatch(row -> row.getParentId() == 9));
    assertEquals(definitions, restored.stream().map(o -> o.getObservable().getUrn()).toList());
    verify(reasoner).resolveObservables(definitions);
    verify(reasoner, never()).resolveObservable(anyString());
  }

  @Test
  void tablesStayLocalAndDoNotShiftTheRemainingAnswers() {
    var definitions = List.of(TABLE, REGION, TABLE, ELEVATION);
    var restored = graph.adapt(rows(definitions), Observation.class, scope);
    assertEquals(definitions, restored.stream().map(o -> o.getObservable().getUrn()).toList());
    assertTrue(TableObservation.isTable(restored.getFirst().getObservable()));
    assertEquals(2, graph.adapt(rows(List.of(TABLE, TABLE)), Observation.class, scope).size());
    verify(reasoner).resolveObservables(List.of(REGION, ELEVATION));
    verify(reasoner, times(1)).resolveObservables(anyList());
    verify(reasoner, never()).resolveObservable(anyString());
  }

  @Test
  void batchesAreBoundedAndTheLastSingleRowUsesScalarResolution() {
    int limit = Reasoner.MAX_OBSERVABLE_BATCH_SIZE;
    var definitions = IntStream.range(0, limit * 2 + 1).mapToObj(i -> "test:Quality" + i).toList();
    var restored = graph.adapt(rows(definitions), Observation.class, scope);
    assertEquals(definitions, restored.stream().map(o -> o.getObservable().getUrn()).toList());
    var order = inOrder(reasoner);
    order.verify(reasoner).resolveObservables(definitions.subList(0, limit));
    order.verify(reasoner).resolveObservables(definitions.subList(limit, 2 * limit));
    order.verify(reasoner).resolveObservable(definitions.getLast());
    verify(reasoner, times(2)).resolveObservables(anyList());
    verify(reasoner, times(1)).resolveObservable(anyString());
  }

  @Test
  void singletonMissingSupportAndUnboundReadsKeepScalarResolution() {
    var repeated = rows(List.of(ELEVATION, ELEVATION));
    assertEquals(1, graph.adapt(rows(List.of(ELEVATION)), Observation.class, scope).size());
    when(reasoner.status()).thenReturn(null);
    assertEquals(2, graph.adapt(repeated, Observation.class, scope).size());
    when(reasoner.status()).thenReturn(status);
    when(scope.getResolutionCycleBinding()).thenReturn(null);
    assertEquals(2, graph.adapt(repeated, Observation.class, scope).size());
    verify(reasoner, times(5)).resolveObservable(ELEVATION);
    verify(reasoner, never()).resolveObservables(anyList());
  }

  @Test
  void oneBatchRestoresOnlyTheCapturedObservationsAndTheirOwnSupport() {
    var region = new ConsequenceAssetSnapshot(
        100, "a", List.of(Labels.OBSERVATION), properties(0, REGION), "S2", "S3");
    var elevation = new ConsequenceAssetSnapshot(
        101, "b", List.of(Labels.OBSERVATION), properties(1, ELEVATION), "S3", null);
    var restored = graph.materializeConsequenceObservations(List.of(region, elevation), scope);
    assertEquals(List.of(100L, 101L), restored.stream().map(Observation::getId).toList());
    assertEquals(List.of(REGION, ELEVATION), restored.stream().map(o -> o.getObservable().getUrn()).toList());
    assertEquals(Geometry.create("S2").encode(), restored.getFirst().getGeometry().encode());
    assertEquals(Geometry.create("S3").encode(), restored.getLast().getGeometry().encode());
    assertEquals(Geometry.create("S3").encode(),
        ((ObservationImpl) restored.getFirst()).getPerceivedGeometry().encode());
    assertNull(((ObservationImpl) restored.getLast()).getPerceivedGeometry());
    assertEquals(0.375, restored.getFirst().getResolvedCoverage());
    assertEquals(1.0, restored.getLast().getResolvedCoverage());
    verify(reasoner).resolveObservables(List.of(REGION, ELEVATION));
    verify(reasoner, never()).resolveObservable(anyString());
    verify(graph, never()).query(anyString(), anyMap(), any());
  }

  @Test
  void invalidCapturedRowsRejectTheWholeReadBeforeSemanticResolution() {
    var good = new ConsequenceAssetSnapshot(
        100, "a", List.of(Labels.OBSERVATION), properties(0, REGION), "S2", null);
    var wrongId = new ConsequenceAssetSnapshot(
        102, "b", List.of(Labels.OBSERVATION), properties(1, ELEVATION), "S2", null);
    var fields = new java.util.HashMap<>(properties(1, ELEVATION));
    fields.put(KnowledgeGraph.CURRENT_PROPERTY, false);
    var inactive = new ConsequenceAssetSnapshot(
        101, "b", List.of(Labels.OBSERVATION), fields, "S2", null);
    for (var invalid : List.of(wrongId, inactive)) {
      assertThrows(KlabStorageException.class,
          () -> graph.materializeConsequenceObservations(List.of(good, invalid), scope));
    }
    verify(reasoner, never()).resolveObservables(anyList());
    verify(reasoner, never()).resolveObservable(anyString());
  }

  @Test
  void incompleteAndRejectedBatchesFailWithoutRetryingAgainstAnotherView() {
    var definitions = List.of(REGION, ELEVATION);
    var input = rows(definitions);
    when(reasoner.resolveObservables(definitions))
        .thenReturn(List.of(meaning(REGION)))
        .thenThrow(new SecurityException("Expired lease"));
    assertThrows(IllegalStateException.class, () -> graph.adapt(input, Observation.class, scope));
    assertThrows(SecurityException.class, () -> graph.adapt(input, Observation.class, scope));
    verify(reasoner, times(2)).resolveObservables(anyList());
    verify(reasoner, never()).resolveObservable(anyString());
  }
}
