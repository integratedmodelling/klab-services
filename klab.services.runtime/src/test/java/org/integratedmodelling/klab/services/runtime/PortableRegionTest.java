package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.runtime.DataflowImpl;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.data.mediation.NumericRange;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.digitaltwin.Scheduler;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.api.services.runtime.*;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.libraries.DataflowAdapter;
import org.integratedmodelling.klab.services.runtime.neo4j.EmbeddedBindingGraph;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.Test;
import org.neo4j.configuration.connectors.BoltConnector;
import org.neo4j.harness.Neo4jBuilders;

/** Sanitized topology and computations of the 19-observation staging.vxii.basic:cotechino twin. */
class PortableRegionTest {
  private static final String POLYGONS = "klab:random:objects:polygons";
  private static final String TERRAIN = "klab.generators.geospatial.terrain";
  private static final String REGION = """
      CREATE (c:Context {id:$id})-[:HAS_PROVENANCE]->(p:Provenance),
        (p)-[:HAS_CHILD]->(first:Activity {id:101,type:'SUBMISSION',start:1,urn:'setup'}),
        (first)-[:CREATED]->(observer:Observation {id:1,name:'observer',urn:'demo:observer',
          observable:'society:HumanIndividual',`klab.observer.automatic`:true}),
        (p)-[:HAS_CHILD]->(submit:Activity {id:102,type:'SUBMISSION',start:2,urn:'submit'}),
        (submit)-[:CREATED]->(region:Observation {id:2,name:'cotechino',
          urn:'test:individuals:staging.vxii.basic:cotechino',observable:'earth:Terrestrial earth:Region'}),
        (submit)-[:TRIGGERED]->(resolution:Activity {id:103,type:'RESOLUTION'}),
        (resolution)-[:RESOLVED]->(region),
        (resolution)-[:HAS_PLAN]->(root:Actuator {id:201,name:'region',childrenCount:3,computationJson:[]}),
        (submit)-[:TRIGGERED]->(generate:Activity {id:104,type:'INSTANTIATION'}),
        (generate)-[:INSTANTIATED]->(water:Observation {id:3,name:'Freshwater regions',
          observable:'each earth:Freshwater earth:Region'}),
        (root)-[:HAS_CHILD {position:0}]->(source:Actuator {id:202,name:'water',childrenCount:0,
          computationJson:[$random],dataJson:$core}),
        (water)-[:CONTEXTUALIZED_BY]->(source),
        (water)-[:AFFECTS {position:0,port:'water'}]->(region),
        (g:Geometry {definition:$geometry})
      FOREACH (i IN range(1,12) |
        CREATE (generate)-[:TRIGGERED]->(member:Activity {id:110+i,type:'SUBMISSION'}),
          (member)-[:CREATED]->(instance:Observation {id:10+i,name:'generated_'+toString(i),
             observable:'earth:Freshwater earth:Region'}),
          (member)-[:TRIGGERED]->(:Activity {id:150+i,type:'RESOLUTION',
             resolutionOutcome:'NO_MODEL'})-[:CREATED]->(instance),
          (water)-[:HAS_CHILD]->(instance))
      FOREACH (i IN [1,2] |
        CREATE (region)-[:HAS_CHILD]->(q:Observation {id:3+i,name:$names[i],observable:$qualities[i]}),
          (q)-[:AFFECTS {position:i,port:$names[i]}]->(region),
          (root)-[:HAS_CHILD {position:i}]->(plan:Actuator {id:202+i,name:$names[i],childrenCount:0,
             computationJson:[$calls[i]],dataJson:$component}),
          (q)-[:CONTEXTUALIZED_BY]->(plan),
          (q)-[:HAS_DATA]->(:Data),
          (submit)-[:TRIGGERED]->(consequence:Activity {id:130+i,type:'CONSEQUENCE_SUBMISSION'}),
          (consequence)-[:CREATED]->(change:Observation {id:5+i,name:'change_'+$names[i],
             observable:'change in '+$qualities[i]+' optional',resolvedCoverage:0.0}),
          (consequence)-[:TRIGGERED]->(:Activity {id:140+i,type:'RESOLUTION',
             resolutionOutcome:'NO_MODEL'})-[:CREATED]->(change),
          (region)-[:HAS_CHILD]->(change))
      WITH g MATCH (o:Observation)
      SET o.ownerContextId=$id, o.parentId=-1, o.eventTimestamps=[], o.urn=coalesce(o.urn,'test.'+o.id),
          o.childrenCount=COUNT { (o)-[:HAS_CHILD]->() }
      CREATE (o)-[:HAS_GEOMETRY]->(g)
      WITH DISTINCT g MATCH (a:Activity) SET a.ownerContextId=$id, a.outcome='SUCCESS'
      WITH DISTINCT g MATCH (plan:Actuator)
      SET plan.ownerContextId=$id, plan.actuatorSchemaVersion=1, plan.actuatorType='OBSERVE',
          plan.operationObservable=coalesce(head([(plan)--(o:Observation) | o.observable]),'earth:Terrestrial earth:Region')
      """;

  private static String pin(String version) {
    var data = Parameters.create();
    data.put("replayVersion.0", version);
    return Utils.Json.asString(data);
  }

  private static ObservableImpl meaning(String urn) {
    boolean collective = urn.startsWith("each ");
    boolean process = urn.startsWith("change in");
    boolean quality = urn.startsWith("geography:");
    var observable = (ObservableImpl) (quality ? PortableDataflowTest.quality(1, urn)
        : InstantiationPolicyTest.observation(1, "sample", collective, InstantiationPolicyTest.FULL))
        .getObservable();
    var concept = (ConceptImpl) observable.getSemantics();
    concept.setUrn(urn);
    observable.setUrn(urn);
    observable.setName(urn.replaceAll("[^A-Za-z]+", "_"));
    if (process) {
      concept.setType(EnumSet.of(SemanticType.CHANGE, SemanticType.PROCESS, SemanticType.OBSERVABLE));
      observable.setOptional(true);
      observable.setDescriptionType(Contextualization.SIMULATION);
      observable.setArtifactType(Artifact.Type.PROCESS);
    }
    return observable;
  }

  @Test void regionOwnsItsChildActuatorsAndGeneratedMembersAreNotConstants() throws Exception {
    ServiceConfiguration.injectInstantiators();
    var f = new SubmissionCancellationTest.Fixture();
    f.scope.setId("test");
    when(f.reasoner.resolveObservable(anyString())).thenAnswer(call -> meaning(call.getArgument(0)));
    try (var db = Neo4jBuilders.newInProcessBuilder().withDisabledServer()
        .withConfig(BoltConnector.enabled, false).build()) {
      var database = db.defaultDatabaseService();
      database.executeTransactionally(REGION, Map.of(
          "id", f.scope.getId(), "geometry", InstantiationPolicyTest.FULL.encode(),
          "random", Utils.Json.asString(new ServiceCallImpl("klab.core.urn.resolver", "urns", List.of(Urn.of(POLYGONS)))),
          "core", pin(Version.CURRENT), "component", pin("1.0.0-SNAPSHOT"),
          "names", List.of("", "elevation", "slope"),
          "qualities", List.of("", "geography:Elevation in m", "geography:Slope in degree_angle"),
          "calls", List.of("", Utils.Json.asString(new ServiceCallImpl(TERRAIN)),
              Utils.Json.asString(new ServiceCallImpl(TERRAIN, "detail", 9, "roughness", 0.9,
                  "range", NumericRange.create(0, 80))))));
      var graph = new EmbeddedBindingGraph(database, f.scope.getId(), "runtime");
      when(f.twin.getKnowledgeGraph()).thenReturn(graph);
      doCallRealMethod().when(f.runtime).exportDataflowSnapshot(f.scope);
      var exported = f.runtime.exportDataflowSnapshot(f.scope);
      verify(f.reasoner, times(7)).resolveObservable(anyString());
      assertEquals("19", exported.metadata().get("reconstruction.observations"));
      assertEquals("12", exported.metadata().get("reconstruction.generatedMembers"));
      assertEquals("3", exported.metadata().get("reconstruction.calls"));
      assertEquals("staging.vxii.basic:cotechino", exported.submission());
      assertFalse(exported.source().contains("generated_"));
      var resource = DataflowAdapter.fromSource("local:test:plans:region", exported.source());
      var doc = DataflowAdapter.document(resource);
      assertEquals(7, resource.getOutputs().size());
      assertEquals(Set.of("slope_detail", "slope_roughness"), resource.getInputs().stream()
          .filter(Resource.Attribute::isOptional).map(Resource.Attribute::getName)
          .collect(java.util.stream.Collectors.toSet()));
      assertEquals(2, resource.getInputs().size());
      assertEquals(POLYGONS, doc.requirements().getFirst().identity());
      var roots = doc.declarations().stream().filter(DataflowDocument.ObservationStep.class::isInstance)
          .map(DataflowDocument.ObservationStep.class::cast).toList();
      assertEquals(1, roots.size());
      assertEquals("cotechino", roots.getFirst().name());
      assertEquals(List.of("water", "elevation", "slope"), roots.getFirst().children().stream()
          .map(DataflowDocument.ObservationStep::name).toList());
      assertEquals("cotechino", resource.getMetadata().get("dataflow.output.slope.actuatorParent"));
      assertTrue(exported.source().contains("\n  observe slope as "), exported.source());
      assertTrue(exported.source().contains("\n  observe elevation as "));
      assertTrue(exported.source().contains("\nobserve cotechino as "));
      assertTrue(exported.source().contains("within cotechino"));
      replay(doc, 2);
      replay(doc, 4);

      // Independently submitted members remain ordinary definitions even under a collective.
      database.executeTransactionally("""
          MATCH (a:Activity {id:104})-[r:TRIGGERED]->(member:Activity {id:111}), (root:Activity {id:102})
          DELETE r CREATE (root)-[:TRIGGERED]->(member)
          """);
      var independent = f.runtime.exportDataflowSnapshot(f.scope);
      assertEquals("11", independent.metadata().get("reconstruction.generatedMembers"));
      assertTrue(independent.source().contains("generated_1"));
      database.executeTransactionally("""
          MATCH (o:Observation {id:12}),(q:Observation {id:4}),(a:Actuator {id:203})
          SET a.childrenCount=1 CREATE (o)-[:AFFECTS {position:0,port:'fixed'}]->(q)
          """);
      var ex = assertThrows(IllegalStateException.class, () -> f.runtime.exportDataflowSnapshot(f.scope));
      assertTrue(ex.getMessage().contains("fixed reference to generated member"), ex::getMessage);
    }
  }

  private void replay(DataflowDocument doc, int count) throws Exception {
    var f = new InstantiationSubmissionPolicyTest().fixture();
    when(f.reasoner.resolveObservable(anyString())).thenAnswer(call -> meaning(call.getArgument(0)));
    var owner = mock(Extensions.ComponentDescriptor.class);
    when(owner.version()).thenReturn(Version.create("1.0.0-SNAPSHOT"));
    when(f.runtime.getComponentRegistry().resolveServiceCall(eq(TERRAIN), any())).thenReturn(List.of(owner));
    var plans = new LinkedHashMap<String,DataflowImpl>();
    var ids = new AtomicLong(-100);
    doAnswer(call -> {
      var target = call.getArgument(0, ObservationImpl.class);
      target.setId(ids.decrementAndGet());
      var scope = call.getArgument(1, ServiceContextScope.class);
      var recorded = call.getArgument(2, DataflowReplay.Recorded.class);
      var plan = (DataflowImpl) recorded.plan(target, scope).join();
      assertNull(plans.put(recorded.name(), plan));
      return target;
    }).when(f.runtime).submitRecorded(any(),any(),any());
    var support = InstantiationPolicyTest.time(0, count * 1000);
    var outputs = new DataflowReplay(f.runtime, f.scope).run(doc, support, null, null, null, Map.of());
    assertEquals(7, outputs.size());
    assertEquals(2, plans.values().stream().filter(plan ->
        plan.getResolutionOutcome() == Dataflow.ResolutionOutcome.NO_MODEL && plan.getResolvedCoverage() == 0).count());
    assertEquals(4, plans.size()); // observer, region and the two separate consequence submissions
    var root = plans.get("cotechino").getComputation().getFirst();
    assertEquals(List.of("water", "elevation", "slope"), root.getChildren().stream().map(Actuator::getName).toList());
    assertEquals(3, root.getChildren().stream().map(Actuator::getId).distinct().count());
    for (var child : root.getChildren()) {
      assertEquals(Actuator.Type.OBSERVE, child.getActuatorType());
      assertSame(outputs.get(child.getName()), child.getObservation());
      if (!child.getName().equals("water")) assertEquals(root.getId(), child.getObservation().getParentId());
    }
    var slope = root.getChildren().getLast().getComputation().getFirst();
    var range = assertInstanceOf(NumericRange.class, slope.getParameters().get("range"));
    assertTrue(range.contains(0));
    assertFalse(range.contains(80));
    assertEquals(80, range.getUpperBound());
    var plan = root.getChildren().getFirst();
    assertEquals(1, plan.getComputation().size());
    assertEquals(List.of(POLYGONS), plan.getComputation().getFirst().getParameters().get("urns"));
    var target = outputs.get("water");
    assertSame(support, target.getGeometry());
    var adapter = mock(Adapter.class);
    when(f.runtime.getComponentRegistry().getAdapter(eq("random"), any(), any())).thenReturn(adapter);
    when(adapter.getVersion()).thenReturn(Version.create(Version.CURRENT));
    when(adapter.resourceType(any(Urn.class))).thenReturn(Artifact.Type.OBJECT);
    when(adapter.getAdapterInfo()).thenReturn(new AdapterDescriptor());
    when(adapter.validate(any(), any(), any())).thenReturn(true);
    when(f.runtime.register(any(), any())).thenAnswer(call -> {
      var member = call.getArgument(0, ObservationImpl.class);
      if (member.getId() == -1) member.setId(ids.decrementAndGet());
      return member;
    });
    when(adapter.encode(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
        .thenAnswer(call -> {
          assertEquals(POLYGONS, call.getArgument(7, Urn.class).getUrn());
          var builder = call.getArgument(3, Data.Builder.class);
          for (int i = 0; i < count; i++)
            builder.object("fresh" + i, meaning("earth:Freshwater earth:Region"), support, Urn.of("demo:fresh" + i));
          return true;
        });
    try (var shards = new ShardExecution(() -> 1)) {
      when(f.runtime.shardExecution()).thenReturn(shards);
      if (count == 2) {
        var compiled = new CompiledDataflow(f.runtime, target, f.scope);
        assertTrue(compiled.compile(plan), () -> target.getNotifications().toString());
        assertTrue(compiled.executeRoot(support, Scheduler.Event.initialization(),
            f.scope), () -> target.getNotifications().toString());
      } else {
        // Bind a nested resource output to the caller's existing observation and bearer.
        var area = outputs.get("cotechino");
        var water = doc.allDeclarations().stream().filter(d -> d.name().equals("water"))
            .map(DataflowDocument.ObservationStep.class::cast).findFirst().orElseThrow();
        var child = new DataflowDocument.ObservationStep(water.name(), water.observable(), "area",
            water.strategy(), water.geometry(), water.computation(), water.metadata());
        var group = new DataflowDocument.ObservationStep("area", area.getObservable().getUrn(),
            null, null, null, List.of(), Map.of(), List.of(child));
        var request = new DataflowDocument(doc.name(), doc.version(), doc.mode(),
            doc.requirements(), List.of(group));
        var rebound = new DataflowReplay(f.runtime, f.scope.within(area)).run(request, support,
            target, Scheduler.Event.initialization(), "water", Map.of());
        assertSame(target, rebound.get("water"));
        assertSame(area, rebound.get("area"));
        verify(f.rootTransaction, never()).resolveWith(same(target), any());
        verify(f.runtime, times(4)).submitRecorded(any(), any(), any());
      }
    }
    verify(adapter).encode(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    verify(f.scheduler, times(count)).submit(any(), any());
    verify(f.resolver, never()).resolve(any(), any());
  }
}
