package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import com.google.common.cache.CacheBuilder;
import org.integratedmodelling.common.knowledge.*;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.lang.ServiceInfoImpl;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.collections.Parameters;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.ObservableBuildStrategy;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.*;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.lang.ExpressionCode;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.lang.UnarySemanticOperator;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.provenance.impl.ActivityImpl;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.resources.impl.ResourceImpl;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.extension.AdapterDescriptor;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.components.ComponentRegistry;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.computation.ScalarComputationGroovy;
import org.integratedmodelling.klab.runtime.libraries.DataflowAdapter;
import org.integratedmodelling.klab.services.resolver.RasterModelFixture;
import org.integratedmodelling.klab.services.runtime.*;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.runtime.digitaltwin.CycleFixtureSupport;
import org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler.*;
import org.integratedmodelling.klab.services.runtime.neo4j.KnowledgeGraphNeo4j;
import org.integratedmodelling.klab.services.runtime.neo4j.ReconstructionSnapshot;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;
import org.ojalgo.array.BufferArray;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class TemporalProcessIntegrationTest {
  @BeforeAll static void configure() { ServiceConfiguration.injectInstantiators(); }
  @TempDir Path directory;
  static long date(String date) { return Instant.parse(date+"T00:00:00Z").toEpochMilli(); }
  static final long START=date("2014-01-01"), END=date("2015-01-01");
  static void field(Object target,String name,Object value) throws Exception {
    var field=DigitalTwinImpl.class.getDeclaredField(name); field.setAccessible(true); field.set(target,value);
  }
  ObservationImpl observation(String name,SemanticType type,long id) {
    var concept=new ConceptImpl(); concept.setUrn("test:"+name); concept.setName(name); concept.getType().add(type);
    if(type==SemanticType.QUALITY) concept.getType().add(SemanticType.QUANTIFIABLE);
    var observation=new ObservationImpl(); observation.setId(id); observation.setUrn("context."+name);
    observation.setObservable(ObservableImpl.promote(concept,null));
    observation.setGeometry(Geometry.create("T1(365){ttype=GRID,tstart="+START+",tend="+END+",tscope=1,tunit=DAY,tgrid=86400000}S2(3,1){proj=EPSG:4326,shape=EPSG:4326 POLYGON ((0 0&comma;0 1&comma;3 1&comma;3 0&comma;0 0))}"));
    return observation;
  }
  class Fixture implements AutoCloseable {
    final DigitalTwinImpl twin=mock(DigitalTwinImpl.class);
    final KnowledgeGraphNeo4j graph=mock(KnowledgeGraphNeo4j.class,RETURNS_DEEP_STUBS);
    final KnowledgeGraphNeo4j.TransactionImpl graphTx=mock(KnowledgeGraphNeo4j.TransactionImpl.class);
    final List<org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.Measurement>
        measurements = new ArrayList<>();

    void measureUsage() {
      when(graph.measuresUsage()).thenReturn(true);
      var snapshot = new org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.Authority(
          org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.Principal.USER,
          "user:" + "1".repeat(64),List.of("research"),"tester",false);
      when(graph.newUsage(any())).thenAnswer(call ->
          new org.integratedmodelling.klab.services.runtime.UsageCollector(snapshot));
      doAnswer(call -> {
        var measurement = call.getArgument(0,
            org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.Measurement.class);
        staged.add(() -> measurements.add(measurement));
        return null;
      }).when(graphTx).measured(any());
    }
    final StorageManagerImpl manager=mock(StorageManagerImpl.class);
    final RuntimeService runtime=org.integratedmodelling.klab.services.runtime.ShardExecutionTestSupport.runtime(2);
    final ServiceContextScope root=mock(ServiceContextScope.class,RETURNS_DEEP_STUBS);
    final ObservationImpl process=observation("erosion",SemanticType.PROCESS,100);
    ObservationImpl quality;
    final ObservationImpl bearer=observation("region",SemanticType.SUBJECT,20);
    final Data.ShardingStrategy layout=Data.ShardingStrategy.trivial(Storage.Type.DOUBLE);
    final BufferArray initialBuffer;
    final Map<Long,Observation> observations=new HashMap<>();
    final Map<Long,StorageImpl> stores=new HashMap<>();
    final Map<Long,List<Storage.Shard>> data=new HashMap<>();
    final List<Runnable> staged=new ArrayList<>();
    final List<SchedulerJournal> journals=new ArrayList<>();
    final List<TemporalStateDelta> deltas=new ArrayList<>();
    final List<TransitionCommit> envelopes=new ArrayList<>();
    final List<KnowledgeGraph.Link> links=new ArrayList<>();
    final Map<Long,List<Activity>> creators=new HashMap<>();
    final Map<Long,List<Activity>> activityParents=new HashMap<>();
    final Map<Long,List<Observation>> activityObservers=new HashMap<>();
    final List<Activity> storedActivities = new ArrayList<>();
    final AtomicLong keys=new AtomicLong(1000);
    SchedulerImpl scheduler;
    boolean failCommit;
    Throwable failure;
    Observation observer;
    final RasterSeries rasters;
    final Map<Long, String> committedObservations = new HashMap<>();
    final Map<Long, Long> parents = new HashMap<>();
    Fixture(String expression) throws Exception {
      this(expression, null);
    }
    Fixture(String expression, RasterSeries rasters) throws Exception {
      this.rasters = rasters;
      quality = observation(rasters == null ? "relief" : "Relief", SemanticType.QUALITY, 101);
      if (rasters == null) observations.put(100L,process);
      else {
        var annual = Geometry.create("T1(8){ttype=GRID,tstart=" + START + ",tend="
            + date("2022-01-01") + ",tscope=1,tunit=YEAR}" + RasterSeries.SPACE);
        quality.setGeometry(annual);
        quality.setObservable(((ObservableImpl) quality.getObservable()).as(
            org.integratedmodelling.klab.api.knowledge.Contextualization.QUANTIFICATION));
        quality.setResolvedCoverage(1);
        bearer.setGeometry(annual);
        layout.setCurve(Data.FillCurve.D2_XY);
        when(runtime.getComponentRegistry()).thenReturn(rasters.registry);
      }
      observations.put(101L,quality); observations.put(20L,bearer);
      quality.setParentId(20); quality.setSubstantialQuality(true);
      var cd=new ObservationImpl.ContextualizationDataImpl(); cd.setNativeShardingStrategy(layout); quality.setContextualizationData(cd);
      field(twin,"knowledgeGraph",graph); field(twin,"commitCache",CacheBuilder.newBuilder().build());
      when(twin.getKnowledgeGraph()).thenReturn(graph); when(twin.getStorageManager()).thenReturn(manager);
      when(twin.getScheduler()).thenAnswer(call -> scheduler);
      var user=mock(UserIdentity.class); when(user.getUsername()).thenReturn("tester");
      configureScope(root,user);
      // This numeric fixture's observation map is its committed lifecycle inventory.
      when(graph.isObservationCurrent(any(),any())).thenAnswer(call -> {
        var observation=call.getArgument(0,Observation.class);
        var requestScope=call.getArgument(1,ContextScope.class);
        if(observation==null || requestScope==null || !"context".equals(requestScope.getId())
            || requestScope.getDigitalTwin()!=twin) return false;
        if(requestScope.getCurrentTransaction() instanceof DigitalTwinImpl.TransactionImpl transaction) {
          var pending=transaction.currentStatusFor(observation);
          if(pending.isPresent())return pending.get();
        }
        return observation.getId()>0 && observations.containsKey(observation.getId());
      });
      CycleFixtureSupport.isolate(twin);
      for(var observation:observations.values())recordInitialSelection(observation);
      doAnswer(call ->
          creators.values().stream().flatMap(List::stream)
              .filter(activity->activity.getId()==call.getArgument(0,Long.class)).findFirst().orElse(null)).when(graph).getAsset(anyLong(),any(),eq(Activity.class));
      when(graph.query(eq(Activity.class),any())).thenAnswer(call ->
          new org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery<Activity>(
              org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery.AssetType.ACTIVITY));
      when(graph.query(eq(Observation.class),any())).thenAnswer(call ->
          new org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery<Observation>(
              org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery.AssetType.OBSERVATION));
      when(graph.query(any(KnowledgeGraph.Query.class),eq(Activity.class),any())).thenAnswer(call -> {
        var query=(org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery<?>)call.getArgument(0);
        if(query.getTarget()==null)return List.of();
        return query.getRelationship()==GraphModel.Relationship.CREATED
            ? creators.getOrDefault(query.getTarget().getId(),List.of())
            : query.getRelationship()==GraphModel.Relationship.TRIGGERED
                ? activityParents.getOrDefault(query.getTarget().getId(),List.of()):List.of();
      });
      when(graph.query(any(KnowledgeGraph.Query.class),eq(Observation.class),any())).thenAnswer(call -> {
        var query=(org.integratedmodelling.common.services.client.runtime.KnowledgeGraphQuery<?>)call.getArgument(0);
        if (query.getSource()==null && query.getTarget()==null) {
          for (var criterion : query.getCriteria())
            if (!GraphModel.Fields.ID.equals(criterion.field()) || criterion.operator()!=KnowledgeGraph.Query.Operator.EQUALS
                || !(criterion.argument() instanceof Number)) throw new IllegalArgumentException("Unsupported fixture observation criterion");
          return observations.values().stream().filter(o -> query.getCriteria().stream()
              .allMatch(c -> o.getId()==((Number)c.argument()).longValue())).toList();
        }
        return query.getSource()!=null && query.getRelationship()==GraphModel.Relationship.HAS_OBSERVER
            ? activityObservers.getOrDefault(query.getSource().getId(),List.of()):List.of();
      });
      when(graph.nextKey()).thenAnswer(call -> keys.incrementAndGet());
      when(graph.createTransaction(any())).thenReturn(graphTx);
      when(graph.getLinks(any(),any(),any(),eq(GraphModel.Relationship.AFFECTS))).thenAnswer(call -> {
        var asset=call.getArgument(0,RuntimeAsset.class);
        var direction=call.getArgument(1,GraphModel.Relationship.Direction.class);
        return links.stream().filter(link -> (direction==GraphModel.Relationship.Direction.INCOMING ? link.target() : link.source()).getId()==asset.getId()).toList();
      });
      if (rasters == null) when(graph.getScheduledObservations(root)).thenReturn(List.of(process));
      else when(graph.getScheduledObservations(root)).thenAnswer(call -> observations.values().stream()
          .filter(o -> o.getMetadata().containsKey(OccurrenceRegistration.METADATA_KEY)).toList());
      when(manager.isRecordHistogram()).thenReturn(true);
      when(manager.getDoubleBuffer(anyLong())).thenAnswer(call -> (BufferArray)BufferArray.R064.make(call.getArgument(0,Long.class)));
      when(manager.getStorageFile(any())).thenAnswer(call -> directory.resolve(call.getArgument(0,Storage.Shard.class).getUrn()+".dat").toFile());
      doCallRealMethod().when(manager).persistTemporalShard(any(),any());
      when(manager.loadBufferArray(any(),any(),any())).thenCallRealMethod();
      when(manager.createStorage(any())).thenAnswer(call -> store(call.getArgument(0)));
      when(manager.getStorage(any())).thenAnswer(call -> store(call.getArgument(0)));
      when(manager.finalizeStorage(anyLong(),anyLong())).thenAnswer(call -> {
        stores.put(call.getArgument(1),stores.remove(call.getArgument(0)));return true;
      });
      when(runtime.getComputationBuilder(any(),any(),any(),anyMap())).thenAnswer(call ->
          ScalarComputationGroovy.builder(call.getArgument(0),call.getArgument(1),call.getArgument(2),call.getArgument(3)));
      when(runtime.getDefaultShardingStrategy(any(),any())).thenReturn(layout);
      doAnswer(call -> {
        if (rasters != null && call.getArgument(0) instanceof Observation observation)
          stageSnapshot(observation);
        if(call.getArgument(0) instanceof Activity activity && activity.getMetadata().containsKey(SchedulerJournal.METADATA_KEY)) {
          var serialized=new ArrayList<>((List<String>)activity.getMetadata().get(SchedulerJournal.METADATA_KEY));
          var envelope=activity.getMetadata().get(TransitionCommit.METADATA_KEY);
          if(envelope!=null) {
            var encoded=envelope.toString();
            staged.add(() -> envelopes.add(Utils.Json.parseObject(encoded,TransitionCommit.class)));
          }
          staged.add(() -> serialized.forEach(s -> journals.add(Utils.Json.parseObject(s,SchedulerJournal.class))));
          var encodedDeltas=activity.getMetadata().get(TemporalStateDelta.METADATA_KEY);
          if(encodedDeltas instanceof List<?> values) {
            var snapshot=new ArrayList<>(values);
            staged.add(() -> snapshot.forEach(s -> deltas.add(Utils.Json.parseObject(s.toString(),TemporalStateDelta.class))));
          }
        }
        return null;
      }).when(graphTx).update(any());
      doAnswer(call -> { if(failCommit) throw new IllegalStateException("injected graph failure"); staged.forEach(Runnable::run); return null; }).when(graphTx).close();
      if (rasters == null) {
        var nativeStorage=store(quality);
        var initial=nativeStorage.scan(Scheduler.Event.initialization(),layout,Storage.DoubleScanner.class,false).getFirst();
        initialBuffer=((StorageImpl.BaseScanner)initial).data;
        initial.add(100);initial.add(200);initial.add(350); nativeStorage.finalizeRun(initial);
        manager.persistTemporalShard(initial.shard(),((StorageImpl.BaseScanner)initial).data);
        data.computeIfAbsent(101L,ignored->new ArrayList<>()).add(initial.shard());
      } else initialBuffer = null;
      // Capture descriptors as graph store operations, and associate them with their owner via HAS_DATA.
      var descriptors=new HashMap<Long,Storage.Shard>();
      doAnswer(call -> {
        Object asset=call.getArgument(0);
        if(asset instanceof org.integratedmodelling.klab.common.data.impl.ShardImpl shard) { shard.setId(keys.incrementAndGet()); descriptors.put(shard.getId(),shard); }
        else if(asset instanceof ActivityImpl activity) {
          activity.setId(keys.incrementAndGet());
          staged.add(() -> storedActivities.add(activity));
        }
        else if(asset instanceof ObservationImpl observation) {
          observation.setId(keys.incrementAndGet());
          staged.add(() -> observations.put(observation.getId(),observation));
          if (rasters != null) stageSnapshot(observation);
        }
        return null;
      }).when(graphTx).store(any());
      doAnswer(call -> {
        long source=call.getArgument(0,RuntimeAsset.class).getId(),target=call.getArgument(1,RuntimeAsset.class).getId();
        var type=call.getArgument(2,GraphModel.Relationship.class);
        if (type == GraphModel.Relationship.HAS_CHILD && rasters != null
            && call.getArgument(1) instanceof Observation)
          staged.add(() -> parents.put(target, source));
        if (type == GraphModel.Relationship.AFFECTS && rasters != null) {
          var properties = Parameters.create((Object[]) call.getRawArguments()[3]);
          var edge = mock(KnowledgeGraph.Link.class);
          when(edge.source()).thenAnswer(ignored -> observations.get(source));
          when(edge.target()).thenAnswer(ignored -> observations.get(target));
          doReturn(properties).when(edge).properties();
          staged.add(() -> links.add(edge));
        }
        if(type==GraphModel.Relationship.CREATED && call.getArgument(0) instanceof Activity activity)
          staged.add(()->creators.computeIfAbsent(target,ignored->new ArrayList<>()).add(activity));
        if(type==GraphModel.Relationship.TRIGGERED && call.getArgument(0) instanceof Activity activity)
          staged.add(()->activityParents.computeIfAbsent(target,ignored->new ArrayList<>()).add(activity));
        if(type==GraphModel.Relationship.HAS_OBSERVER && call.getArgument(1) instanceof Observation selected)
          staged.add(()->activityObservers.computeIfAbsent(source,ignored->new ArrayList<>()).add(selected));
        if(call.getArgument(2)==GraphModel.Relationship.HAS_DATA)
          staged.add(() -> data.computeIfAbsent(source,ignored->new ArrayList<>()).add(descriptors.get(target)));
        return null;
      }).when(graphTx).link(any(),any(),any(),any(Object[].class));
      if (rasters != null) {
        scheduler = new SchedulerImpl(root, twin);
        return;
      }
      var plan=new ActuatorImpl(); plan.setName("erosion");plan.setObservation(process);plan.setActuatorType(Actuator.Type.RESOLVE);plan.setExecutionRole(Actuator.ExecutionRole.PROCESS);
      var child=new ActuatorImpl();child.setName("elevation");child.setObservation(quality);child.setActuatorType(Actuator.Type.REFERENCE);plan.getChildren().add(child);
      var schedule=new OccurrenceSchedule(1,"","",1,Time.Resolution.Type.MONTH,true,OccurrenceSchedule.Source.MODEL);
      plan.getOccurrenceSchedules().put(0,schedule);
      plan.getData().put(ProcessPlan.DATA_KEY,Utils.Json.asString(new ProcessPlan(2,20,"test:erosion",List.of(
          new ProcessPlan.Binding("elevation",quality.getObservable(),ProcessPlan.Effect.AFFECTED,true,true,List.of("AFFECTS"))),List.of())));
      plan.getComputation().add(new ServiceCallImpl("klab.core.expression.resolver","_targetId","elevation","expression",ExpressionCode.of(expression,"groovy")));
      process.getMetadata().put(OccurrenceRegistration.METADATA_KEY,Utils.Json.asString(new OccurrenceRegistration(1,"erosion","v1",Actuator.ExecutionRole.PROCESS,20,
          List.of(new OccurrenceRegistration.Schedule(0,schedule,schedule.bind(GeometryRepository.INSTANCE.scale(process.getGeometry()).getTime()))),Utils.Json.asString(CompiledDataflow.portableOccurrencePlan(plan)))));
      scheduler=new SchedulerImpl(root,twin);
    }
    void link(Observation source,Observation target,String role) {
      var link=mock(KnowledgeGraph.Link.class);when(link.source()).thenReturn(source);when(link.target()).thenReturn(target);
      when(link.properties()).thenReturn(org.integratedmodelling.klab.api.collections.Parameters.create(ProcessPlan.EDGE_ROLE,role));links.add(link);
    }
    void installJavaFunction(java.lang.reflect.Method method, String... outputs) {
      var registry = mock(ComponentRegistry.class);
      var descriptor = new Extensions.FunctionDescriptor();
      descriptor.staticMethod = true;
      var prototype = new ServiceInfoImpl();
      for (var name : outputs) {
        var port = new ServiceInfoImpl.ArgumentImpl();
        port.setName(name);
        prototype.getOutputs().add(port);
      }
      descriptor.serviceInfo = prototype;
      var implementation = new ComponentRegistry.ServiceImplementation();
      implementation.method = method;
      when(registry.implementation(descriptor)).thenReturn(implementation);
      when(registry.getFunctionDescriptor(any(ServiceCall.class), any(Scope.class)))
          .thenReturn(List.of(descriptor));
      when(runtime.getComponentRegistry()).thenReturn(registry);
    }
    void createPrecipitation() {
      createPrecipitation(ProcessPlan.Bearer.CONTEXT);
    }
    void actions(ServiceCall... calls) {
      actionsInUnit(null, calls);
    }

    void actionsInUnit(org.integratedmodelling.klab.api.data.mediation.Unit unit, ServiceCall... calls) {
      var registration = Utils.Json.parseObject(process.getMetadata()
          .get(OccurrenceRegistration.METADATA_KEY).toString(), OccurrenceRegistration.class);
      var plan = Utils.Json.parseObject(registration.plan(), Actuator.class);
      if (unit != null)
        ((ObservableImpl)plan.getChildren().getFirst().getObservation().getObservable()).setUnit(unit);
      var first = registration.schedules().getFirst();
      var schedules = new ArrayList<OccurrenceRegistration.Schedule>();
      plan.getComputation().clear();
      for (int i = 0; i < calls.length; i++) {
        plan.getComputation().add(calls[i]);
        plan.getOccurrenceSchedules().put(i, first.declaration());
        schedules.add(new OccurrenceRegistration.Schedule(i, first.declaration(), first.bound()));
      }
      process.getMetadata().put(OccurrenceRegistration.METADATA_KEY, Utils.Json.asString(
          new OccurrenceRegistration(1, registration.id(), registration.planRevision(),
              registration.role(), 20, schedules, Utils.Json.asString(plan))));
      scheduler.close();
      scheduler = new SchedulerImpl(root, twin);
    }
    void createPrecipitation(ProcessPlan.Bearer qualityBearer) {
      var registration=Utils.Json.parseObject(process.getMetadata().get(OccurrenceRegistration.METADATA_KEY).toString(),OccurrenceRegistration.class);
      var plan=Utils.Json.parseObject(registration.plan(),Actuator.class);
      var precipitation=observation("precipitation",SemanticType.QUALITY,-1).getObservable();
      plan.getData().put(ProcessPlan.DATA_KEY,Utils.Json.asString(new ProcessPlan(3,20,"test:rain",List.of(
          new ProcessPlan.Binding("elevation",quality.getObservable(),ProcessPlan.Effect.INPUT,true,false),
          new ProcessPlan.Binding("precipitation",precipitation,ProcessPlan.Effect.CREATED,false,true,List.of("CREATES"),qualityBearer)),List.of())));
      plan.getComputation().clear();plan.getComputation().add(new ServiceCallImpl("klab.core.expression.resolver",
          "_targetId","precipitation","expression",ExpressionCode.of("0","groovy")));
      process.getMetadata().put(OccurrenceRegistration.METADATA_KEY,Utils.Json.asString(new OccurrenceRegistration(1,
          registration.id(),registration.planRevision(),registration.role(),20,registration.schedules(),Utils.Json.asString(plan))));
      scheduler.close();scheduler=new SchedulerImpl(root,twin);
    }
    Observation secondAssignment(boolean reverse) {
      var second=downstream("previous",102,quality,"elevation","elevation",0);
      links.clear();link(process,quality,ProcessPlan.INFLUENCE);link(process,second,ProcessPlan.INFLUENCE);
      var registration=Utils.Json.parseObject(process.getMetadata().get(OccurrenceRegistration.METADATA_KEY).toString(),OccurrenceRegistration.class);
      var plan=Utils.Json.parseObject(registration.plan(),Actuator.class);
      var child=new ActuatorImpl();child.setName("previous");child.setObservation(second);child.setActuatorType(Actuator.Type.REFERENCE);plan.getChildren().add(child);
      var old=Utils.Json.parseObject(plan.getData().get(ProcessPlan.DATA_KEY).toString(),ProcessPlan.class);
      var bindings=new ArrayList<>(old.bindings());bindings.add(new ProcessPlan.Binding("previous",second.getObservable(),ProcessPlan.Effect.AFFECTED,true,true,List.of("AFFECTS")));
      plan.getData().put(ProcessPlan.DATA_KEY,Utils.Json.asString(new ProcessPlan(2,20,old.model(),bindings,List.of())));
      var call=new ServiceCallImpl("klab.core.expression.resolver","_targetId","previous","expression",ExpressionCode.of("elevation","groovy"));
      if(reverse) plan.getComputation().addFirst(call);else plan.getComputation().add(call);
      plan.getOccurrenceSchedules().put(1,plan.getOccurrenceSchedules().get(0));
      var schedules=new ArrayList<>(registration.schedules());
      schedules.add(new OccurrenceRegistration.Schedule(1,schedules.getFirst().declaration(),schedules.getFirst().bound()));
      process.getMetadata().put(OccurrenceRegistration.METADATA_KEY,Utils.Json.asString(new OccurrenceRegistration(1,
          registration.id(),registration.planRevision(),registration.role(),20,schedules,Utils.Json.asString(plan))));
      scheduler.close();scheduler=new SchedulerImpl(root,twin);
      return second;
    }
    ObservationImpl downstream(String name,long id,Observation input,String inputName,String expression,double value) {
      var output=observation(name,SemanticType.QUALITY,id);output.setParentId(20);
      output.setObservable(((ObservableImpl)output.getObservable()).as(org.integratedmodelling.klab.api.knowledge.Contextualization.QUANTIFICATION));
      var cd=new ObservationImpl.ContextualizationDataImpl();cd.setNativeShardingStrategy(layout);output.setContextualizationData(cd);observations.put(id,output);
      recordInitialSelection(output);
      var storage=store(output);var scanner=storage.scan(Scheduler.Event.initialization(),layout,Storage.DoubleScanner.class,false).getFirst();
      scanner.add(value);scanner.add(value);scanner.add(value);storage.finalizeRun(scanner);
      manager.persistTemporalShard(scanner.shard(),((StorageImpl.BaseScanner)scanner).data);data.put(id,new ArrayList<>(List.of(scanner.shard())));
      var plan=new ActuatorImpl();plan.setName(name);plan.setObservation(output);plan.setActuatorType(Actuator.Type.RESOLVE);
      var child=new ActuatorImpl();child.setName(inputName);child.setObservation(input);child.setActuatorType(Actuator.Type.REFERENCE);plan.getChildren().add(child);
      plan.getComputation().add(new ServiceCallImpl("klab.core.expression.resolver","expression",ExpressionCode.of(expression,"groovy")));
      output.getMetadata().put(Scheduler.PLAN_METADATA_KEY,Utils.Json.asString(CompiledDataflow.portableOccurrencePlan(plan)));
      link(input,output,ProcessPlan.PREREQUISITE);return output;
    }
    void configureScope(ServiceContextScope scope,UserIdentity user) {
      CycleFixtureSupport.transparentCycleOverlay(scope);
      // No semantic service is provisioned by this numeric scheduler fixture. In particular,
      // Mockito's generic deep stub is not a Reasoner or a completeness certificate.
      doReturn(null).when(scope).getService(org.integratedmodelling.klab.api.services.Reasoner.class);
      when(scope.getConsequenceCause()).thenReturn(null); // Diagnostic fixture: no consequence submission is active.
      when(scope.getObserver()).thenAnswer(call -> observer);
      when(scope.getId()).thenReturn("context");when(scope.getUser()).thenReturn(user);when(scope.getContextObservation()).thenReturn(bearer);
      when(scope.within(bearer)).thenReturn(scope);
      when(scope.within(process)).thenReturn(scope);
      when(scope.getDigitalTwin()).thenReturn(twin);when(scope.getConfiguration().getPersistence()).thenReturn(Persistence.EXPLICIT_ACTION);
      when(scope.getObservation(anyLong())).thenAnswer(call -> observations.get(call.getArgument(0)));
      doReturn(runtime).when(scope).getService(RuntimeService.class);
      if (rasters != null) {
        when(scope.getParentOf(any(Observation.class))).thenAnswer(call ->
            observations.get(parents.get(call.getArgument(0, Observation.class).getId())));
        doReturn(rasters.service).when(scope).getService(ResourcesService.class);
        doReturn(Parameters.create()).when(scope).getData();
      }
      doCallRealMethod().when(scope).of(any(Observation.class));
      when(scope.withObserver(nullable(Observation.class))).thenAnswer(call -> {
        var copy=mock(ServiceContextScope.class,RETURNS_DEEP_STUBS);configureScope(copy,user);
        when(copy.getObserver()).thenReturn(call.getArgument(0));
        when(copy.getCurrentTransaction()).thenAnswer(ignored->scope.getCurrentTransaction());
        return copy;
      });
      doAnswer(call->{failure=call.getArgument(0,Throwable.class);return null;}).when(scope).error(any(Throwable.class));
      when(scope.executingFresh(any(Activity.class),any(Observation.class))).thenAnswer(call -> {
        staged.clear();var fresh=mock(ServiceContextScope.class,RETURNS_DEEP_STUBS);configureScope(fresh,user);
        when(fresh.getObserver()).thenAnswer(ignored->scope.getObserver());
        var tx=twin.new TransactionImpl(call.getArgument(0),fresh,RuntimeAsset.PROVENANCE_ASSET,call.getArgument(1,Observation.class));
        when(fresh.getCurrentTransaction()).thenReturn(tx);when(fresh.commit()).thenAnswer(ignored->tx.commit());
        doAnswer(failed->{failure=failed.getArgument(0,Throwable.class);tx.fail(failure);return null;}).when(fresh).fail(any(Throwable.class));
        return fresh;
      });
      when(scope.executingFresh(any(Activity.class),any(Observation.class),any(Activity.class))).thenAnswer(call -> {
        staged.clear();var fresh=mock(ServiceContextScope.class,RETURNS_DEEP_STUBS);configureScope(fresh,user);
        when(fresh.getObserver()).thenAnswer(ignored->scope.getObserver());
        var tx=twin.new TransactionImpl(call.getArgument(0),fresh,RuntimeAsset.PROVENANCE_ASSET,call.getArgument(1,Observation.class),call.getArgument(2,Activity.class));
        when(fresh.getCurrentTransaction()).thenReturn(tx);when(fresh.commit()).thenAnswer(ignored->tx.commit());
        doAnswer(failed->{failure=failed.getArgument(0,Throwable.class);tx.fail(failure);return null;}).when(fresh).fail(any(Throwable.class));
        return fresh;
      });
      when(scope.executing(any(Activity.class),any(Observation.class))).thenAnswer(call -> {
        var child=mock(ServiceContextScope.class,RETURNS_DEEP_STUBS);configureScope(child,user);
        when(child.getObserver()).thenAnswer(ignored->scope.getObserver());
        var tx=scope.getCurrentTransaction().getChild(call.getArgument(0),child,call.getArgument(1,Observation.class));
        when(child.getCurrentTransaction()).thenReturn(tx);when(child.commit()).thenAnswer(ignored->tx.commit());
        doAnswer(callFailure->{failure=callFailure.getArgument(0,Throwable.class);tx.fail(failure);return null;}).when(child).fail(any(Throwable.class));
        return child;
      });
    }
    void recordInitialSelection(Observation observation) {
      var creation=Activity.of(Activity.Type.SUBMISSION);creation.setId(keys.incrementAndGet());
      org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(creation,null);
      creators.put(observation.getId(),new ArrayList<>(List.of(creation)));
    }
    void selectInitialObserver(Observation selected) {
      observer=selected;observations.put(selected.getId(),selected);
      for(var activities:creators.values())for(var creation:activities) {
        org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(creation,selected);
        activityObservers.put(creation.getId(),List.of(selected));
      }
    }
    String failureDescription(){return failure==null?"No recorded runtime failure":Utils.Exceptions.stackTrace(failure);}
    StorageImpl store(Observation observation) {
      return stores.computeIfAbsent(observation.getId(),id -> {
        when(graph.query(Storage.Shard.class,root).source(observation).along(GraphModel.Relationship.HAS_DATA).run(root))
            .thenAnswer(call -> new ArrayList<>(data.getOrDefault(observation.getId(),List.of())));
        return new StorageImpl(observation,layout,root,manager);
      });
    }
    double[] values(long at) {
      return values(quality,at);
    }
    double[] values(Observation observation,long at) {
      var s=store(observation); var shards=s.temporalBaseline(new TransitionEvent("read",at,at+1,null),false);
      return new double[]{(Double)s.nativeValue(shards.getFirst(),0),(Double)s.nativeValue(shards.getFirst(),1),(Double)s.nativeValue(shards.getFirst(),2)};
    }
    void stageSnapshot(Observation observation) {
      if (observation.getId() == bearer.getId()) return; // Root scope stays open.
      long id = observation.getId();
      var snapshot = Utils.Json.asString(Observation.forTransport(observation));
      staged.add(() -> committedObservations.put(id, snapshot));
    }
    void restart() {
      scheduler.close();
      stores.values().forEach(s -> s.close(null));
      stores.clear();
      if (rasters != null) {
        observations.clear();
        committedObservations.forEach((id, json) ->
            observations.put(id, Utils.Json.parseObject(json, Observation.class)));
        observations.put(bearer.getId(), bearer);
        quality = (ObservationImpl) observations.get(quality.getId());
      }
      scheduler = new SchedulerImpl(root, twin);
    }
    long files() throws Exception { try(var paths=Files.list(directory)){return paths.count();} }
    public void close(){scheduler.close();stores.values().forEach(s->s.close(null));}
  }

  private record RasterRead(long start, String urn) {}

  /** Local TIFFs and the service boundaries used by the annual model. */
  private class RasterSeries {
    static final String SPACE = "S2(3,2){proj=EPSG:4326,bbox=[0 3 0 2]}";
    final ResourcesService service = mock(ResourcesService.class);
    final ComponentRegistry registry = mock(ComponentRegistry.class);
    final Map<String, Resource> members = new LinkedHashMap<>();
    final List<RasterRead> reads = new ArrayList<>();
    final List<String> lookups = new ArrayList<>();
    boolean unavailable;

    static String urn(int year) { return "test.data:maps:relief:r" + year; }

    RasterSeries() throws Exception {
      for (int year : List.of(2021, 2011, 2015)) {
        var image = new BufferedImage(3, 2, BufferedImage.TYPE_USHORT_GRAY);
        for (int i = 0; i < 6; i++)
          image.getRaster().setSample(i % 3, i / 3, 0, year * 10 + i);
        var file = directory.resolve(year + ".tif").toFile();
        assertTrue(ImageIO.write(image, "TIFF", file));
        var resource = new ResourceImpl();
        resource.setUrn(urn(year));
        resource.setAdapterType("raster");
        resource.setType(Artifact.Type.NUMBER);
        resource.setGeometry(Geometry.create("T0(1){ttype=PHYSICAL,tstart=" + date(year + "-01-01")
            + ",tend=" + date((year + 1) + "-01-01") + "}" + SPACE));
        resource.setLocalFiles(List.of(file));
        members.put(resource.getUrn(), resource);
      }
      when(service.retrieve(anyString(), eq(Resource.class), any())).thenAnswer(call -> {
        String id = call.getArgument(0);
        lookups.add(id);
        return unavailable && id.equals(urn(2021)) ? null : members.get(id);
      });
      var adapter = mock(Adapter.class);
      when(registry.getAdapter(eq("raster"), eq(Version.ANY_VERSION), any())).thenReturn(adapter);
      when(adapter.getAdapterInfo()).thenReturn(new AdapterDescriptor());
      when(adapter.validate(any(), any(), any())).thenReturn(true);
      when(adapter.encode(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
          .thenAnswer(call -> {
            var resource = call.getArgument(0, Resource.class);
            var event = call.getArgument(2, Scheduler.Event.class);
            var scanner = call.getArgument(4, Storage.DoubleScanner.class);
            var id = call.getArgument(7, Urn.class).getUrn();
            assertEquals(resource.getUrn(), id);
            reads.add(new RasterRead(event.getType() == Scheduler.Event.Type.INITIALIZATION
                ? 0 : event.getTime().getStart().getMilliseconds(), id));
            var raster = ImageIO.read(resource.getLocalFiles().getFirst()).getRaster();
            var xy = new long[2];
            while (scanner.hasNext()) {
              scanner.spatialCoordinates(xy);
              scanner.add(raster.getSample((int) xy[0], (int) xy[1], 0));
            }
            return true;
          });
    }
  }

  @Test void portableReplayReadsCurrentRasterOncePerDestination() throws Exception {
    var maps = new RasterSeries();
    var urn = RasterSeries.urn(2015);
    String source;
    try (var f = new Fixture(null, maps)) {
      var scope = f.root.executingFresh(Activity.of(Activity.Type.SUBMISSION), f.quality);
      var producer = new ActuatorImpl();
      producer.setId(f.quality.getId());
      producer.setName("height");
      producer.setActuatorType(Actuator.Type.RESOLVE);
      producer.setObservation(f.quality);
      producer.setType(f.quality.getObservable().getArtifactType());
      producer.setCoverage(f.quality.getGeometry());
      producer.getComputation().add(new ServiceCallImpl("klab.core.urn.resolver", "urns", List.of(Urn.of(urn))));
      assertTrue(new CompiledDataflow(f.runtime, f.quality, scope).compile(producer));
      assertEquals(Version.CURRENT, producer.getData().get("replayVersion.0"));
      assertEquals(List.of(urn), maps.lookups);
      var snapshot = new ReconstructionSnapshot("committed", List.of(
          new ReconstructionSnapshot.Entry(f.quality, producer, null, List.of(), "first")));
      doReturn(snapshot).when(f.graph).reconstructionSnapshot(f.root);
      doCallRealMethod().when(f.runtime).exportDataflow(f.root);
      source = f.runtime.exportDataflow(f.root);
      assertEquals(List.of(urn), maps.lookups);
      maps.lookups.clear();
    }
    var resource = DataflowAdapter.fromSource("local:test:plans:relief", source);
    var document = DataflowAdapter.document(resource);
    assertEquals(urn, resource.getMetadata().get("dataflow.requirement.0.identity"));
    for (int value : List.of(17, 25)) {
      var file = maps.members.get(urn).getLocalFiles().getFirst();
      var image = ImageIO.read(file);
      for (int i = 0; i < 6; i++) image.getRaster().setSample(i % 3, i / 3, 0, value);
      assertTrue(ImageIO.write(image, "TIFF", file));
      try (var f = new Fixture(null, maps)) {
        f.quality.setEventTimestamps(new ArrayList<>());
        var scope = f.root.executingFresh(Activity.of(Activity.Type.SUBMISSION), f.quality);
        doReturn(scope).when(scope).within(null);
        doCallRealMethod().when(f.runtime).replay(any(), any(), any(), any(), any(), anyString(), anyMap());
        assertTrue(f.runtime.replay(document, scope, f.quality.getGeometry(), f.quality,
            Scheduler.Event.initialization(), "height", Map.of()), f::failureDescription);
        assertTrue(scope.commit() > 0, f::failureDescription);
        assertArrayEquals(new double[]{value, value, value}, f.values(START));
      }
    }
    assertEquals(List.of(urn, urn), maps.lookups);
    assertEquals(List.of(new RasterRead(0, urn), new RasterRead(0, urn)), maps.reads);
  }

  @Test void yearlyMosaicResumesAfterRestart() throws Exception {
    var maps = new RasterSeries();
    try (var f = new Fixture(null, maps)) {
      var submission = Activity.of(Activity.Type.SUBMISSION);
      org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(submission, null);
      var scope = f.root.executingFresh(submission, f.quality);
      var tx = (DigitalTwinImpl.TransactionImpl) scope.getCurrentTransaction();
      tx.add(f.quality);
      var reasoner = mock(Reasoner.class);
      doReturn(reasoner).when(scope).getService(Reasoner.class);
      when(scope.getNextObservationId()).thenReturn(-101L);
      var change = observation("changeInRelief", SemanticType.CHANGE, -1).getObservable();
      change.getSemantics().getType().add(SemanticType.PROCESS);
      when(reasoner.buildObservable(any(), same(scope))).thenAnswer(call -> {
        var strategy = call.getArgument(0, ObservableBuildStrategy.class);
        assertEquals(f.quality.getObservable(), strategy.getBaseObservable());
        assertEquals(UnarySemanticOperator.CHANGE, strategy.getOperations().getFirst().getOperator());
        return change;
      });
      var compiled = new CompiledDataflow(f.runtime, f.quality, scope);
      var plan = RasterModelFixture.compile(f.quality, scope);
      assertTrue(compiled.compile(plan), f::failureDescription);
      assertTrue(compiled.store(tx), f::failureDescription);
      assertEquals(Actuator.ExecutionRole.SAMPLED_RESOURCE, plan.getExecutionRole());
      assertTrue(f.scheduler.submit(f.quality, scope), f::failureDescription);
      // INIT must use the earliest map even though 2015 is closer to the first annual interval.
      assertEquals(List.of(new RasterRead(0, RasterSeries.urn(2011))), maps.reads);
      assertEquals(List.copyOf(maps.members.keySet()), maps.lookups);
      // Lose the last map after compilation. The first interval needing it must remain pending.
      maps.unavailable = true;
      assertTrue(scope.commit() > 0, f::failureDescription);
      assertTrue(tx.hasTemporalDispatchFailure());
      assertEquals(1, f.links.size());
      var edge = f.links.getFirst();
      var process = assertInstanceOf(Observation.class, edge.source());
      assertEquals(change, process.getObservable());
      assertEquals(f.bearer.getId(), process.getParentId());
      assertSame(f.quality, edge.target());
      assertEquals(ProcessPlan.INFLUENCE, edge.properties().get(ProcessPlan.EDGE_ROLE));
      assertTrue(CycleFixtureSupport.changeCovered(f.quality, f.root));
      assertEquals(plan.getData().get(Actuator.PRODUCING_MODELS_KEY), List.of(edge.properties().get("model")));
      assertEquals(5, f.journals.size(), f::failureDescription);
      assertEquals(6, maps.reads.size());
      assertEquals(Collections.nCopies(5, RasterSeries.urn(2015)), maps.lookups.subList(3, 8));
      assertEquals(List.of(RasterSeries.urn(2021)), maps.lookups.subList(8, maps.lookups.size()));
      var original = f.quality;
      maps.unavailable = false;
      f.failure = null;
      f.restart();
      assertNotSame(original, f.quality);
      assertSame(f.quality, edge.target());
      assertEquals(change.getUrn(), ((Observation) edge.source()).getObservable().getUrn());
      assertTrue(CycleFixtureSupport.changeCovered(f.quality, f.root));
      assertEquals(List.of(f.quality), f.graph.getScheduledObservations(f.root));
      var registration = Utils.Json.parseObject(f.quality.getMetadata().get(
          OccurrenceRegistration.METADATA_KEY).toString(), OccurrenceRegistration.class);
      assertEquals(Actuator.ExecutionRole.SAMPLED_RESOURCE, registration.role());
      assertTrue(f.scheduler.advanceTo(date("2022-01-01")), f::failureDescription);
      assertEquals(8, f.journals.size());
      assertEquals(9, maps.reads.size());
      // A second restart at the same horizon may neither duplicate reads nor append commits.
      f.restart();
      assertTrue(f.scheduler.advanceTo(date("2022-01-01")), f::failureDescription);
      assertEquals(8, f.journals.size());
      var expected = new ArrayList<RasterRead>();
      expected.add(new RasterRead(0, RasterSeries.urn(2011)));
      var storage = f.store(f.quality);
      int year = 2014;
      // 2018 is equidistant from 2015 and 2021. The earlier map wins the tie.
      for (int source : List.of(2015, 2015, 2015, 2015, 2015, 2021, 2021, 2021)) {
        long start = date(year + "-01-01"), end = date((year + 1) + "-01-01");
        var journal = f.journals.get(year - 2014);
        assertEquals(start, journal.start());
        assertEquals(end, journal.end());
        expected.add(new RasterRead(start, RasterSeries.urn(source)));
        var shards = storage.temporalBaseline(new TransitionEvent("read", start, end, null), true);
        assertEquals(1, shards.size(), "year " + year);
        for (int x = 0; x < 3; x++)
          for (int y = 0; y < 2; y++)
            assertEquals((double) (source * 10 + y * 3 + x),
                storage.nativeValue(shards.getFirst(), x * 2 + y),
                "year " + year + " cell " + x + "," + y);
        year++;
      }
      assertEquals(expected, maps.reads);
      // One unavailable lookup, then three successful annual reads.
      assertEquals(Collections.nCopies(4, RasterSeries.urn(2021)), maps.lookups.subList(8, maps.lookups.size()));
    }
  }

  public static class JavaProcess {
    public static void write(
        @KlabFunction.Output(name = "elevation") Storage.DoubleScanner existing,
        @KlabFunction.Output(name = "precipitation") Storage.DoubleScanner created,
        @KlabFunction.Argument(name = "loss", type = Artifact.Type.NUMBER,
            description = "Change per cell") double loss,
        Data.Builder builder) {
      while (existing.hasNext()) {
        existing.add(existing.peek() - loss);
        created.add(loss);
      }
      builder.activityMetadata("example:loss", loss);
    }

    public static void writeAtBoundary(
        @KlabFunction.Output(name = "elevation") Storage.DoubleScanner affected,
        Scheduler.Event event) {
      assertNotEquals(Scheduler.Event.Boundary.NONE, event.getBoundary());
      assertEquals(1, affected.size());
      while (affected.hasNext()) affected.add(affected.peek() - 10);
    }
  }

  @Test
  void restoredJavaProcessWritesNamedEffectsAndPublishesMetadataOnlyOnCommit() throws Exception {
    try (var f = new Fixture("elevation")) {
      ((ObservableImpl) f.process.getObservable()).setDescriptionType(
          org.integratedmodelling.klab.api.knowledge.Contextualization.SIMULATION);
      f.createPrecipitation(ProcessPlan.Bearer.OCCURRENT);
      var key = OccurrenceRegistration.METADATA_KEY;
      var registration = Utils.Json.parseObject(f.process.getMetadata().get(key).toString(),
          OccurrenceRegistration.class);
      var actuator = Utils.Json.parseObject(registration.plan(), Actuator.class);
      var original = Utils.Json.parseObject(
          actuator.getData().get(ProcessPlan.DATA_KEY).toString(), ProcessPlan.class);
      var bindings = new ArrayList<>(original.bindings());
      bindings.set(0, new ProcessPlan.Binding("elevation", f.quality.getObservable(),
          ProcessPlan.Effect.AFFECTED, true, false, List.of("AFFECTS")));
      actuator.getData().put(ProcessPlan.DATA_KEY, Utils.Json.asString(new ProcessPlan(
          original.version(), original.bearerId(), original.model(), bindings, original.obligations())));
      var call = new ServiceCallImpl("example.process.write", "loss", 5);
      actuator.getComputation().clear();
      actuator.getComputation().add(call);
      f.process.getMetadata().put(key, Utils.Json.asString(new OccurrenceRegistration(
          registration.version(), registration.id(), registration.planRevision(), registration.role(),
          registration.bearerId(), registration.schedules(), Utils.Json.asString(actuator))));

      f.installJavaFunction(JavaProcess.class.getMethod("write", Storage.DoubleScanner.class,
          Storage.DoubleScanner.class, double.class, Data.Builder.class),
          "elevation", "precipitation");
      f.restart();

      var createdKey = "klab.process.created.precipitation";
      var metadataKey = Metadata.IM_CONTEXTUALIZER_METADATA;
      long first = date("2014-02-01");
      f.failCommit = true;
      assertFalse(f.scheduler.advanceTo(first));
      assertNull(f.process.getMetadata().get(createdKey));
      assertTrue(f.storedActivities.stream().noneMatch(a -> a.getMetadata().containsKey(metadataKey)));
      assertArrayEquals(new double[] {100, 200, 350}, f.values(first));

      f.failCommit = false;
      assertTrue(f.scheduler.advanceTo(first), f::failureDescription);
      long created = ((Number) f.process.getMetadata().get(createdKey)).longValue();
      assertEquals(f.process.getId(), f.observations.get(created).getParentId());
      assertArrayEquals(new double[] {95, 195, 345}, f.values(first));
      assertArrayEquals(new double[] {5, 5, 5}, f.values(f.observations.get(created), first));
      assertTrue(f.storedActivities.stream().anyMatch(a ->
          Map.of("example:loss", 5.0).equals(a.getMetadata().get(metadataKey))));
      assertFalse(f.process.getMetadata().containsKey(metadataKey));

      f.restart();
      long next = date("2014-03-01");
      assertTrue(f.scheduler.advanceTo(next), f::failureDescription);
      assertEquals(created, ((Number) f.process.getMetadata().get(createdKey)).longValue());
      assertArrayEquals(new double[] {90, 190, 340}, f.values(next));
      assertArrayEquals(new double[] {5, 5, 5}, f.values(f.observations.get(created), next));
    }
  }

  @Test void restoredRegistrationUsesDurableActivationForIndependentSimulationTransactions() throws Exception {
    try(var f=new Fixture("elevation - 10")) {
      var activation=Activity.of(Activity.Type.INITIALIZATION);
      activation.setId(901);activation.setUrn("context.activation");
      activation.setObservationUrn(f.process.getUrn());
      org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(activation,null);
      f.creators.put(f.process.getId(),new ArrayList<>(List.of(activation)));
      var old=Utils.Json.parseObject(f.process.getMetadata().get(OccurrenceRegistration.METADATA_KEY).toString(),OccurrenceRegistration.class);
      f.process.getMetadata().put(OccurrenceRegistration.METADATA_KEY,Utils.Json.asString(
          new OccurrenceRegistration(2,old.id(),old.planRevision(),old.role(),old.bearerId(),old.schedules(),old.plan(),901)));
      f.restart();
      assertTrue(f.scheduler.advanceTo(END),()->f.failureDescription());
      assertEquals(12,f.journals.size());
      assertEquals(12,f.activityParents.values().stream().flatMap(List::stream).filter(a->a.getId()==901).count());
      assertEquals(12,f.activityParents.entrySet().stream().filter(e->e.getValue().contains(activation)).map(Map.Entry::getKey).distinct().count());
      f.restart();assertTrue(f.scheduler.advanceTo(END));assertEquals(12,f.journals.size());
    }
  }

  @Test void missingOrWrongProcessActivationCannotRunRestoredSchedule() throws Exception {
    for(boolean foreign:List.of(false,true))try(var f=new Fixture("elevation - 10")) {
      var activation=Activity.of(Activity.Type.INITIALIZATION);activation.setId(901);
      activation.setObservationUrn("context.other");
      org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(activation,null);
      if(foreign) f.creators.put(f.process.getId(),new ArrayList<>(List.of(activation)));
      var old=Utils.Json.parseObject(f.process.getMetadata().get(OccurrenceRegistration.METADATA_KEY).toString(),OccurrenceRegistration.class);
      f.process.getMetadata().put(OccurrenceRegistration.METADATA_KEY,Utils.Json.asString(
          new OccurrenceRegistration(2,old.id(),old.planRevision(),old.role(),old.bearerId(),old.schedules(),old.plan(),901)));
      f.restart();assertFalse(f.scheduler.advanceTo(END));assertTrue(f.journals.isEmpty());
      assertArrayEquals(new double[]{100,200,350},f.values(START));
    }
  }

  @Test void middayLaunchCompletesTheDayAtMidnightAndRestartsWithoutReplayingIt() throws Exception {
    try (var f = new Fixture("elevation - 10")) {
      long noon = START + 43_200_000L;
      long midnight = date("2014-01-02");
      long following = date("2014-01-03");
      var time = "T1(1){ttype=GRID,tstart=" + START + ",tend=" + noon
          + ",tscope=1,tunit=day,trealtime=true,tendatlaunch=true}";
      var options = (org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl)
          DigitalTwin.Configuration.builder().build();
      options.deploymentSource(new org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source(
          "project", "rev", "resources", "ns", time, 10L, false));
      when(f.twin.getOptions()).thenReturn(options);
      var previous = f.scheduler.getOccurrenceRegistrations().get(f.process.getId());
      var daily = new OccurrenceSchedule(1, "", "", 1, Time.Resolution.Type.DAY, true,
          OccurrenceSchedule.Source.MODEL);
      var bound = daily.bind(GeometryRepository.INSTANCE.scale(Geometry.create(time)).getTime());
      var plan = Utils.Json.parseObject(previous.plan(), Actuator.class);
      plan.getOccurrenceSchedules().put(0, daily);
      f.process.getMetadata().put(OccurrenceRegistration.METADATA_KEY, Utils.Json.asString(
          new OccurrenceRegistration(1, previous.id(), previous.planRevision(), previous.role(),
              previous.bearerId(), List.of(new OccurrenceRegistration.Schedule(0, daily, bound)),
              Utils.Json.asString(plan))));
      f.restart();
      assertTrue(f.scheduler.advanceTo(noon), f::failureDescription);
      assertEquals(1, f.journals.size());
      for (long now : List.of(midnight - 1, midnight, following)) {
        f.scheduler.close();
        f.scheduler = new SchedulerImpl(f.root, f.twin) {
          @Override protected long wallTime() { return now; }
        };
        assertTrue(f.scheduler.switchToRealTime(now));
        verify(f.twin, timeout(10000)).publishModeledAdvance(anyLong(), eq(now));
        assertEquals(now, f.scheduler.currentModeledInstant().orElseThrow(), f::failureDescription);
        assertEquals(now < midnight ? 1 : now == midnight ? 2 : 3, f.journals.size());
      }
      assertEquals(List.of(START, noon, midnight), f.journals.stream().map(SchedulerJournal::start).toList());
      assertEquals(List.of(noon, midnight, following), f.journals.stream().map(SchedulerJournal::end).toList());
      assertArrayEquals(new double[]{70,170,320}, f.values(following));
    }
  }

  @Test void observerClockContinuesStoredMonthlyValuesBeyondTheInitialYear() throws Exception {
    try (var f = new Fixture("elevation - 10")) {
      assertTrue(f.scheduler.advanceTo(END), f::failureDescription);
      assertEquals(12, f.journals.size());
      var options = (org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl)
          DigitalTwin.Configuration.builder().build();
      options.deploymentSource(new org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source(
          "project", "rev", "resources", "ns",
          "T1(12){ttype=GRID,tstart=" + START + ",tend=" + END + ",tscope=1,tunit=month,trealtime=true}",
          10L, false));
      when(f.twin.getOptions()).thenReturn(options);
      long first = date("2015-02-15");
      long now = date("2015-03-15");
      var clock = new AtomicLong(first);
      doAnswer(call -> {
        clock.set(now);
        return null;
      }).when(f.twin).publishModeledAdvance(anyLong(), eq(first));
      f.scheduler.close();
      f.scheduler = new SchedulerImpl(f.root, f.twin) {
        @Override protected long wallTime() { return clock.get(); }
      };
      assertTrue(f.scheduler.switchToRealTime(now));
      verify(f.twin, timeout(10000)).publishModeledAdvance(anyLong(), eq(now));
      verify(f.twin).publishModeledAdvance(END, first);
      assertEquals(now, f.scheduler.currentModeledInstant().orElseThrow(), f::failureDescription);
      assertEquals(14, f.journals.size());
      assertArrayEquals(new double[]{-30,70,220}, f.values(first));
      assertArrayEquals(new double[]{-40,60,210}, f.values(now));
      assertArrayEquals(new double[]{-20,80,230}, f.values(END));
      f.restart();
      assertArrayEquals(new double[]{-40,60,210}, f.values(now));
    }
  }

  @Test void registrationCommitAutomaticallyRunsMonthlyScalarTransitions() throws Exception {
    try (var f = new Fixture("elevation - 10")) {
      var registration = Utils.Json.parseObject(f.process.getMetadata()
          .remove(OccurrenceRegistration.METADATA_KEY).toString(), OccurrenceRegistration.class);
      var plan = Utils.Json.parseObject(registration.plan(), Actuator.class);
      f.scheduler.close();
      when(f.graph.getScheduledObservations(f.root)).thenReturn(List.of());
      f.scheduler = new SchedulerImpl(f.root, f.twin);
      var submission=Activity.of(Activity.Type.SUBMISSION);
      org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(submission,f.root.getObserver());
      var scope = f.root.executingFresh(submission, f.bearer);
      f.creators.remove(f.process.getId());
      var resolution = Activity.of(Activity.Type.RESOLUTION, submission);
      var compilation = (DigitalTwinImpl.TransactionImpl) scope.getCurrentTransaction()
          .getChild(resolution, scope);
      compilation.add(f.process);
      compilation.recordObservationCreation(f.process, scope.getObserver());
      compilation.recordObservationCreation(f.process, scope.getObserver());
      scope.getCurrentTransaction().resolveWith(f.process, new DigitalTwin.Executor() {
        public List<org.integratedmodelling.klab.api.lang.ServiceCall> serialized() { return plan.getComputation(); }
        public Actuator getActuator() { return plan; }
        public boolean run(Geometry geometry, Scheduler.Event event,
            org.integratedmodelling.klab.api.scope.ContextScope context) {
          assertEquals(Scheduler.Event.Type.INITIALIZATION, event.getType());
          return true; // This fixture already persisted the prerequisite's INIT storage.
        }
      });
      assertTrue(f.scheduler.submit(f.process, scope));
      assertTrue(f.journals.isEmpty());
      assertTrue(scope.commit() > 0);
      assertFalse(((DigitalTwinImpl.TransactionImpl) scope.getCurrentTransaction())
          .hasTemporalDispatchFailure());
      assertEquals(12, f.journals.size(), () -> f.failureDescription());
      assertEquals(12L, f.storedActivities.stream()
          .filter(a -> a.getType() == Activity.Type.SIMULATION)
          .filter(a -> a.getMetadata().containsKey(TransitionCommit.METADATA_KEY)).count());
      assertEquals(1L, f.creators.get(f.process.getId()).stream()
          .filter(activity -> activity.getType() == Activity.Type.RESOLUTION).count(),
          "Repeated staging records the dependency's creating resolution once");
      assertEquals(13, f.data.get(101L).size());
      assertArrayEquals(new double[]{-20,80,230}, f.values(END));
      assertArrayEquals(new double[]{100,200,350}, f.values(START));
      assertEquals(12, f.envelopes.size());
      when(f.graph.getScheduledObservations(f.root)).thenReturn(List.of(f.process));
      f.restart();
      assertTrue(f.scheduler.advanceTo(END));
      assertEquals(13, f.data.get(101L).size());
      assertEquals(12, f.journals.size());
    }
  }

  @Test void absentProcessCannotRunFromRetainedScheduleMetadata() throws Exception {
    try(var f=new Fixture("elevation - 10")) {
      f.observations.remove(f.process.getId());
      f.scheduler.advanceTo(date("2014-02-01"));
      assertTrue(f.journals.isEmpty());
      assertEquals(1,f.data.get(f.quality.getId()).size());
      assertArrayEquals(new double[]{100,200,350},f.values(START));
    }
  }

  private static ServiceCall procedure(String code) {
    return new ServiceCallImpl("klab.core.expression.procedure", "expression", ExpressionCode.of(code,"groovy"));
  }

  private static ServiceCall integrate(String name, String code) {
    return new ServiceCallImpl("klab.core.expression.integrator", "_targetId", name,
        "expression", ExpressionCode.of(code,"groovy"));
  }

  @Test void procedureRunsOncePerInvocationAcrossThreeCellsAndIgnoresItsReturnValue() throws Exception {
    try (var f = new Fixture("elevation")) {
      var endTimes = new ArrayList<Long>();
      f.process.getMetadata().put("endTimes", endTimes);
      f.actions(procedure("scope.getObservation(self.id).metadata.endTimes.add(time.end.milliseconds); false"));
      assertTrue(endTimes.isEmpty());
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")), f::failureDescription);
      f.restart();
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")), f::failureDescription);
      assertTrue(f.scheduler.advanceTo(date("2014-03-01")), f::failureDescription);
      assertEquals(List.of(date("2014-02-01"), date("2014-03-01")), endTimes);
      assertEquals(1, f.data.get(101L).size());
      assertEquals(2, f.journals.size());
      verify(f.runtime, never()).getComputationBuilder(any(), any(), any(), anyMap());
    }
  }

  @Test void integratesEachPriorStateOverTheActualIntervalAndRetriesAtomically() throws Exception {
    try (var f = new Fixture("elevation")) {
      var calls = new ArrayList<Long>();
      f.process.getMetadata().put("calls", calls);
      f.actions(procedure("scope.currentTransaction.afterCommit { scope.getObservation(self.id).metadata.calls.add(elevation.id) }"),
          integrate("elevation", "elevation / 8640000d"));
      f.failCommit = true;
      assertFalse(f.scheduler.advanceTo(date("2014-02-01")));
      assertTrue(calls.isEmpty());
      assertArrayEquals(new double[]{100,200,350}, f.values(START));
      f.failCommit = false;
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")), f::failureDescription);
      assertArrayEquals(new double[]{131,262,458.5}, f.values(date("2014-02-01")), 1e-9);
      f.restart();
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")), f::failureDescription);
      assertTrue(f.scheduler.advanceTo(date("2014-03-01")), f::failureDescription);
      assertArrayEquals(new double[]{167.68,335.36,586.88}, f.values(date("2014-03-01")), 1e-9);
      assertEquals(List.of(101L,101L), calls);
      assertEquals(3, f.data.get(101L).size());
      assertEquals(2, f.journals.size());
    }
  }

  @Test void createdIntegralStartsAtZeroOnlyOnItsFirstTransition() throws Exception {
    try (var f = new Fixture("elevation")) {
      f.createPrecipitation();
      f.actions(integrate("precipitation", "-elevation / 8640000d"));
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")), f::failureDescription);
      long id = ((Number)f.process.getMetadata().get("klab.process.created.precipitation")).longValue();
      assertArrayEquals(new double[]{-31,-62,-108.5}, f.values(f.observations.get(id),date("2014-02-01")), 1e-9);
      f.restart();
      assertTrue(f.scheduler.advanceTo(date("2014-03-01")), f::failureDescription);
      assertArrayEquals(new double[]{-59,-118,-206.5}, f.values(f.observations.get(id),date("2014-03-01")), 1e-9);
      assertEquals(2, f.data.get(id).size());
    }
  }

  @Test void rateUsesDeclaredUnitsAndWritesTheNativeStock() throws Exception {
    try (var f = new Fixture("elevation")) {
      var units = new org.integratedmodelling.klab.data.mediation.UnitServiceImpl();
      ((ObservableImpl)f.quality.getObservable()).setUnit(units.getUnit("m"));
      f.actionsInUnit(units.getUnit("cm"), integrate("elevation", "(self / 100d + 100d) / 86400d"));
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")), f::failureDescription);
      assertArrayEquals(new double[]{162,293,489.5}, f.values(date("2014-02-01")), 1e-9);
    }
  }

  @Test void zeroRatePreservesStockAndFailingProcedureRollsBackEarlierIntegration() throws Exception {
    try (var f = new Fixture("elevation")) {
      f.actions(integrate("elevation", "0"));
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")), f::failureDescription);
      assertEquals(1, f.data.get(101L).size());
      assertEquals(1, f.journals.size());
      f.actions(integrate("elevation", "1"), procedure("throw new IllegalStateException('stop')"));
      assertFalse(f.scheduler.advanceTo(date("2014-03-01")));
      assertArrayEquals(new double[]{100,200,350}, f.values(date("2014-03-01")));
      assertEquals(1, f.data.get(101L).size());
      assertEquals(1, f.journals.size());
    }
  }

  @Test void integrationPreservesMissingValuesAndIntegralStoragePrecision() {
    assertTrue(Double.isNaN(ScalarComputationGroovy.accumulate(Double.NaN, 2, 0.5, Storage.Type.DOUBLE).doubleValue()));
    assertTrue(Float.isNaN(ScalarComputationGroovy.accumulate(4f, null, 0.5, Storage.Type.FLOAT).floatValue()));
    assertEquals(Integer.MIN_VALUE, ScalarComputationGroovy.accumulate(Integer.MIN_VALUE, 2, 0.5, Storage.Type.INTEGER));
    assertEquals(5, ScalarComputationGroovy.accumulate(4, 2, 0.5, Storage.Type.INTEGER));
    assertEquals(9_007_199_254_740_994L,
        ScalarComputationGroovy.accumulate(9_007_199_254_740_993L, 2, 0.5, Storage.Type.LONG));
    assertThrows(ArithmeticException.class, () -> ScalarComputationGroovy.accumulate(4, 1, 0.5, Storage.Type.INTEGER));
    assertThrows(IllegalArgumentException.class, () -> ScalarComputationGroovy.accumulate(4, "rate", 1, Storage.Type.DOUBLE));
  }

  @Test void inlineMonthlyErosionPreservesDataThroughFailedCommitRetryAndRestart() throws Exception {
    try(var f=new Fixture("elevation - 10")) {
      f.failCommit=true;assertFalse(f.scheduler.advanceTo(date("2014-02-01")));
      assertArrayEquals(new double[]{100,200,350},f.values(START));assertEquals(1,f.files());assertEquals(1,f.data.get(101L).size());
      f.failCommit=false;assertTrue(f.scheduler.advanceTo(date("2014-02-01")),()->f.failureDescription());
      assertArrayEquals(new double[]{90,190,340},f.values(date("2014-02-01")));assertEquals(2,f.files());
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")));assertEquals(2,f.data.get(101L).size());
      f.restart();assertTrue(f.scheduler.advanceTo(date("2014-03-01")));
      assertArrayEquals(new double[]{80,180,330},f.values(date("2014-03-01")));
      assertArrayEquals(new double[]{100,200,350},f.values(START));assertEquals(3,f.files());assertEquals(3,f.data.get(101L).size());
      assertEquals(2,f.journals.size());assertTrue(f.journals.stream().allMatch(j->j.changedAssets().equals(List.of(101L))));
      assertEquals(2,f.deltas.size());
      assertEquals(2,f.envelopes.size());
      assertTrue(f.envelopes.stream().allMatch(e -> e.consequential() && e.contextId().equals("context")));
      for(var delta:f.deltas) {
        assertEquals(101,delta.observationId());
        assertTrue(f.data.get(101L).stream().anyMatch(s -> delta.shards().contains(s.getUrn()) && s.getGeometry().encode().equals(delta.support())));
      }
    }
  }

  @Test void unknownHistoricalSelectionDoesNotDispatchOrBorrowCurrentObserver() throws Exception {
    try(var f=new Fixture("elevation-10")) {
      f.selectInitialObserver(observation("observer",SemanticType.AGENT,30));
      f.creators.remove(f.process.getId());
      assertFalse(f.scheduler.advanceTo(date("2014-02-01")));
      assertNotNull(f.failure);assertTrue(f.failure.getMessage().contains("resubmit"));
      assertTrue(f.journals.isEmpty());assertEquals(1,f.files());
      assertArrayEquals(new double[]{100,200,350},f.values(START));
    }
  }

  @Test void inlineNoOpCommitsOnlyCompletionAndSurvivesRestart() throws Exception {
    try(var f=new Fixture("elevation")) {
      f.selectInitialObserver(observation("observer",SemanticType.AGENT,30));
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")),()->f.failureDescription());
      f.restart();assertTrue(f.scheduler.advanceTo(date("2014-02-01")));
      assertEquals(1,f.files());assertEquals(1,f.data.get(101L).size());assertTrue(f.quality.getEventTimestamps().isEmpty());
      assertEquals(1,f.journals.size());assertTrue(f.journals.getFirst().changedAssets().isEmpty());assertFalse(f.journals.getFirst().publicationPending());
      assertTrue(f.deltas.isEmpty());
      assertEquals(1,f.envelopes.size());assertFalse(f.envelopes.getFirst().consequential());
      verify(f.graphTx,never()).perceive(any(),any());
    }
  }

  @Test void fullYearRestartedRunMatchesUninterruptedValuesAndDataSupports() throws Exception {
    double[][] reference = new double[12][];
    List<String> supports;
    try (var f = new Fixture("elevation - 10")) {
      assertTrue(f.scheduler.advanceTo(END), () -> f.failureDescription());
      for (int month = 1; month <= 12; month++)
        reference[month - 1] = f.values(java.time.LocalDate.of(2014,1,1).plusMonths(month)
            .atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli());
      supports = f.data.get(101L).stream().map(s -> s.getGeometry().encode()).toList();
      assertEquals(13, supports.size());
    }
    try (var f = new Fixture("elevation - 10")) {
      for (int month = 1; month <= 12; month++) {
        long end = java.time.LocalDate.of(2014,1,1).plusMonths(month)
            .atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
        f.failCommit = month == 5;
        if (f.failCommit) assertFalse(f.scheduler.advanceTo(end));
        f.failCommit = false;
        assertTrue(f.scheduler.advanceTo(end), () -> f.failureDescription());
        f.restart();
        assertTrue(f.scheduler.advanceTo(end));
        assertArrayEquals(reference[month - 1], f.values(end));
        assertEquals(month + 1, f.data.get(101L).size());
      }
      assertEquals(supports, f.data.get(101L).stream().map(s -> s.getGeometry().encode()).toList());
      assertEquals(12, f.journals.size());
      assertArrayEquals(new double[]{100,200,350}, f.values(START));
    }
  }

  @Test void downstreamActuatorsReadPendingValuesAndStopAtUnchangedOutputs() throws Exception {
    try(var f=new Fixture("elevation - 10")) {
      f.link(f.process,f.quality,ProcessPlan.INFLUENCE);
      var difference=f.downstream("difference",102,f.quality,"elevation","elevation - elevation",0);
      var untouched=f.downstream("untouched",103,difference,"difference","difference + 1",1);
      var doubled=f.downstream("doubled",104,f.quality,"elevation","elevation * 2",0);
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")),()->f.failureDescription());
      assertEquals(1,f.data.get(102L).size());assertEquals(1,f.data.get(103L).size());
      assertEquals(List.of(101L,104L),f.journals.getFirst().changedAssets());
      assertArrayEquals(new double[]{180,380,680},f.values(doubled,date("2014-02-01")));
      assertTrue(difference.getEventTimestamps().isEmpty());assertTrue(untouched.getEventTimestamps().isEmpty());
      assertEquals(6,f.files());
    }
  }

  @Test void multipleNamedOutputsReadPriorStateRegardlessOfAssignmentOrder() throws Exception {
    for(boolean reverse : List.of(false,true)) try(var f=new Fixture("elevation - 10")) {
      var second=f.secondAssignment(reverse);
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")),()->f.failureDescription());
      assertArrayEquals(new double[]{90,190,340},f.values(date("2014-02-01")));
      assertArrayEquals(new double[]{100,200,350},f.values(second,date("2014-02-01")));
      assertEquals(List.of(101L,102L),f.journals.getFirst().changedAssets());
      f.restart();assertTrue(f.scheduler.advanceTo(date("2014-03-01")));
      assertArrayEquals(new double[]{90,190,340},f.values(second,date("2014-03-01")));
    }
  }

  @Test void expressionFailureAfterPartialWritesDoesNotBecomeANoOpReceipt() throws Exception {
    try(var f=new Fixture("elevation == 200 ? 'not a number' : elevation - 10")) {
      assertFalse(f.scheduler.advanceTo(date("2014-02-01")));
      assertEquals(1,f.files());assertEquals(1,f.data.get(101L).size());assertTrue(f.journals.isEmpty());
      assertFalse(f.process.getMetadata().containsKey(DispatchProgress.KEY));
      f.restart();assertFalse(f.scheduler.advanceTo(date("2014-02-01")));
      assertArrayEquals(new double[]{100,200,350},f.values(START));assertTrue(f.journals.isEmpty());
    }
  }

  @Test void scalarTimeParameterUsesNativeMonthlyTransition() throws Exception {
    try(var f=new Fixture("(time.end.milliseconds - time.start.milliseconds) / 86400000")) {
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")),()->f.failureDescription());
      assertArrayEquals(new double[]{31,31,31},f.values(date("2014-02-01")));
      f.restart();assertTrue(f.scheduler.advanceTo(date("2014-03-01")),()->f.failureDescription());
      assertArrayEquals(new double[]{28,28,28},f.values(date("2014-03-01")));
    }
  }

  @Test void creationIsDeferredAtomicAndReusesTheCreatedObservationAfterRestart() throws Exception {
    try(var f=new Fixture("elevation")) {
      f.createPrecipitation();assertEquals(3,f.observations.size());
      f.failCommit=true;assertFalse(f.scheduler.advanceTo(date("2014-02-01")));
      assertEquals(3,f.observations.size());assertEquals(1,f.files());assertFalse(f.process.getMetadata().containsKey("klab.process.created.precipitation"));
      f.failCommit=false;assertTrue(f.scheduler.advanceTo(date("2014-02-01")),()->f.failureDescription());
      long createdId=((Number)f.process.getMetadata().get("klab.process.created.precipitation")).longValue();
      var created=f.observations.get(createdId);assertNotNull(created);assertEquals(20,created.getParentId());
      assertEquals(List.of(date("2014-02-01")),created.getEventTimestamps());assertEquals(1,f.data.get(createdId).size());
      assertEquals(List.of(createdId),f.journals.getFirst().changedAssets());
      f.restart();assertTrue(f.scheduler.advanceTo(date("2014-03-01")),()->f.failureDescription());
      assertEquals(createdId,((Number)f.process.getMetadata().get("klab.process.created.precipitation")).longValue());
      assertEquals(2,f.data.get(createdId).size());assertEquals(4,f.observations.size());assertEquals(3,f.files());
      var scanner=f.store(created).scan(new TransitionEvent("query",date("2014-02-01"),date("2014-03-01"),null),f.layout,Storage.DoubleScanner.class,true).getFirst();
      assertEquals(0,scanner.get());assertEquals(0,scanner.get());assertEquals(0,scanner.get());
    }
  }

  @Test void individualEventRunsAtBothBoundariesWithPartialEffectsRetryAndRestart() throws Exception {
    verifyEventEffects(false);
  }

  @Test void namedJavaEventWritesStayInsideTheEventFootprintOnRetryAndRestart() throws Exception {
    verifyEventEffects(true);
  }

  private void verifyEventEffects(boolean java) throws Exception {
    try (var f = new Fixture("elevation - 10")) {
      var event = observation("earthquake", SemanticType.EVENT, 102);
      long start = date("2014-02-01"), end = date("2016-01-01");
      event.setGeometry(Geometry.create("T0(1){ttype=PHYSICAL,tstart=" + start + ",tend=" + end
          + "}S2(1,1){proj=EPSG:4326,bbox=[1 2 0 1]}"));
      event.setParentId(999); // Its producing collective is distinct from the quality's bearer.
      var consequence = f.downstream("doubled", 103, f.quality, "elevation", "elevation * 2", 0);
      f.link(event, f.quality, ProcessPlan.INFLUENCE);
      event.getMetadata().put(ObservedEvent.PENDING, true);
      var registration = Utils.Json.parseObject(f.process.getMetadata().get(OccurrenceRegistration.METADATA_KEY).toString(), OccurrenceRegistration.class);
      var plan = (ActuatorImpl) Utils.Json.parseObject(registration.plan(), Actuator.class);
      plan.setObservation(event); plan.setExecutionRole(Actuator.ExecutionRole.EVENT);
      if (java) {
        ((ObservableImpl) event.getObservable()).setDescriptionType(
            org.integratedmodelling.klab.api.knowledge.Contextualization.ACKNOWLEDGEMENT);
        plan.getComputation().clear();
        plan.getComputation().add(new ServiceCallImpl("example.process.writeatboundary"));
        f.installJavaFunction(JavaProcess.class.getMethod("writeAtBoundary",
            Storage.DoubleScanner.class, Scheduler.Event.class), "elevation");
      }
      ((ActuatorImpl) plan.getChildren().getFirst()).setCoverage(event.getGeometry());
      plan.getOccurrenceSchedules().clear();
      event.getMetadata().put(Scheduler.PLAN_METADATA_KEY, Utils.Json.asString(plan));
      f.observations.put(event.getId(), event);f.recordInitialSelection(event);
      when(f.graph.getScheduledObservations(f.root)).thenReturn(List.of(event));
      f.restart();
      assertTrue(f.scheduler.advanceTo(start - 1));
      assertTrue(f.journals.isEmpty());
      f.failCommit = true;
      assertFalse(f.scheduler.advanceTo(start));
      assertTrue(ObservedEvent.pending(event));
      assertArrayEquals(new double[] {100, 200, 350}, f.values(start));
      f.failCommit = false;
      assertTrue(f.scheduler.advanceTo(start), () -> f.failureDescription());
      assertFalse(ObservedEvent.pending(event));
      assertArrayEquals(new double[] {100, 190, 350}, f.values(start));
      assertArrayEquals(new double[] {0, 380, 0}, f.values(consequence, start));
      assertEquals(Scheduler.Event.Boundary.START, f.journals.getFirst().observedEvent().boundary());
      assertEquals(end, f.journals.getFirst().observedEvent().end());
      f.restart();
      assertTrue(f.scheduler.advanceTo(END));
      assertEquals(1, f.journals.size(), "The event outlives the instantiation horizon");
      assertTrue(f.scheduler.advanceTo(end), () -> f.failureDescription());
      assertArrayEquals(new double[] {100, 180, 350}, f.values(end));
      assertArrayEquals(new double[] {0, 360, 0}, f.values(consequence, end));
      assertEquals(2, f.journals.size());
      assertEquals(Scheduler.Event.Boundary.END, f.journals.getLast().observedEvent().boundary());
      f.restart(); assertTrue(f.scheduler.advanceTo(end)); assertEquals(2, f.journals.size());
    }
  }

  @Test void noExplanationEventRetainsStartEndAtomicRetryAndRestartWithoutNumericalEffects() throws Exception {
    verifyObservedBoundaries(false);
  }

  @Test void lateSourceReportDispatchesItsOriginalBoundariesOnceAcrossRestart() throws Exception {
    try (var f = new Fixture("elevation - 10")) {
      when(f.graph.getScheduledObservations(f.root)).thenReturn(List.of());
      f.restart();
      long start = date("2014-02-01"), end = date("2014-02-08"), received = date("2014-02-10");
      assertTrue(f.scheduler.advanceTo(received));
      var event = observation("reported-event", SemanticType.EVENT, 102);
      event.setGeometry(Geometry.create("T0(1){ttype=PHYSICAL,tstart=" + start + ",tend=" + end + "}"));
      event.getMetadata().put(ObservedEvent.SOURCE_REPORTED, true);
      event.getMetadata().put(ObservedEvent.PENDING, true);
      org.integratedmodelling.klab.services.runtime.EventSupport.validate(event, Scheduler.event(received, received + 1));
      var plan = InstantiationPolicyTestSupport.acknowledgment(event);
      event.getMetadata().put(Scheduler.PLAN_METADATA_KEY, Utils.Json.asString(plan));
      f.observations.put(event.getId(), event);
      f.recordInitialSelection(event);
      assertTrue(f.scheduler.dispatchObserved(event), f::failureDescription);
      var reports = f.journals.stream().map(entry -> entry.observedEvent()).toList();
      assertEquals(List.of(Scheduler.Event.Boundary.START, Scheduler.Event.Boundary.END),
          reports.stream().map(ObservedEvent::boundary).toList());
      assertTrue(reports.stream().allMatch(report -> report.start() == start && report.end() == end));
      when(f.graph.getScheduledObservations(f.root)).thenReturn(List.of(event));
      f.restart();
      assertTrue(f.scheduler.advanceTo(received));
      assertEquals(2, f.journals.size());
    }
  }

  @Test void boundaryRecorderRunsWithoutATestcaseAndRetriesAfterRollback() throws Exception {
    verifyObservedBoundaries(true);
  }

  private void verifyObservedBoundaries(boolean recordBoundaries) throws Exception {
    try(var f=new Fixture("elevation - 10")) {
      var event=observation("unexplained-event",SemanticType.EVENT,102);
      long start=date("2014-02-01"),end=date("2016-01-01");
      event.setGeometry(Geometry.create("T0(1){ttype=PHYSICAL,tstart="+start+",tend="+end+"}S2(1,1){proj=EPSG:4326,bbox=[1 2 0 1]}"));
      event.setParentId(999);event.getMetadata().put(ObservedEvent.PENDING,true);
      event.getMetadata().put("klab.instantiation.resolution.mode","none");
      var plan=InstantiationPolicyTestSupport.acknowledgment(event);
      assertEquals(Actuator.ExecutionRole.EVENT,plan.getExecutionRole());assertTrue(plan.getComputation().isEmpty());
      if (recordBoundaries) {
        ((ObservableImpl) event.getObservable()).setDescriptionType(
            org.integratedmodelling.klab.api.knowledge.Contextualization.ACKNOWLEDGEMENT);
        plan.getComputation().add(new ServiceCallImpl("klab.tests.fixtures.eventboundary"));
        f.installJavaFunction(
            org.integratedmodelling.klab.runtime.libraries.NativeTestFixtures.class.getMethod(
                "eventboundary", Data.Builder.class, Observation.class, Scheduler.Event.class,
                org.integratedmodelling.klab.api.knowledge.observation.scale.time.TimeInstant.class,
                ContextScope.class),
            "self");
      }
      event.getMetadata().put(Scheduler.PLAN_METADATA_KEY,Utils.Json.asString(plan));
      f.observations.put(event.getId(),event);f.recordInitialSelection(event);
      when(f.graph.getScheduledObservations(f.root)).thenReturn(List.of(event));f.restart();
      assertTrue(f.scheduler.advanceTo(start-1));assertTrue(f.journals.isEmpty());
      f.failCommit=true;assertFalse(f.scheduler.advanceTo(start));assertTrue(ObservedEvent.pending(event));
      assertFalse(event.getMetadata().containsKey("test.fixture:event-start"));
      f.failCommit=false;assertTrue(f.scheduler.advanceTo(start),f::failureDescription);
      assertFalse(ObservedEvent.pending(event));assertEquals(1,f.journals.size());
      assertArrayEquals(new double[]{100,200,350},f.values(start));
      f.restart();
      if (recordBoundaries) {
        f.failCommit = true;
        assertFalse(f.scheduler.advanceTo(end));
        assertEquals(start, event.getMetadata().get("test.fixture:event-start"));
        assertFalse(event.getMetadata().containsKey("test.fixture:event-end"));
        f.failCommit = false;
      }
      assertTrue(f.scheduler.advanceTo(end), f::failureDescription);
      assertEquals(2,f.journals.size());
      assertEquals(Scheduler.Event.Boundary.END,f.journals.getLast().observedEvent().boundary());
      assertEquals(List.of(Activity.Type.ACKNOWLEDGEMENT, Activity.Type.ACKNOWLEDGEMENT),
          f.storedActivities.stream()
              .filter(a -> a.getMetadata().containsKey(TransitionCommit.METADATA_KEY))
              .map(Activity::getType).toList());
      if (recordBoundaries) {
        assertEquals(start, event.getMetadata().get("test.fixture:event-start"));
        assertEquals(end, event.getMetadata().get("test.fixture:event-end"));
      }
      assertArrayEquals(new double[]{100,200,350},f.values(end));
      f.restart();assertTrue(f.scheduler.advanceTo(end));assertEquals(2,f.journals.size());
    }
  }

  @Test void javaEventBindingsUseOneCellAndGrantWritesOnlyForAffectedQualities() throws Exception {
    for (boolean affected : new boolean[] {false, true}) {
      try (var f = new Fixture("elevation")) {
        var event = observation("earthquake", SemanticType.EVENT, 102);
        long start = date("2014-02-01");
        event.setGeometry(Geometry.create("T0(1){ttype=PHYSICAL,tstart=" + start + ",tend=" + (start + 1000)
            + "}S2(1,1){proj=EPSG:4326,bbox=[1 2 0 1]}"));
        var boundary = new TransitionEvent("java-start", start, start, event, Scheduler.Event.Boundary.START);
        var scope = f.root.executingFresh(Activity.of(Activity.Type.SIMULATION), event);
        var writes = new LocalTemporalWriteSet(boundary, scope);
        var reasoner = mock(org.integratedmodelling.klab.api.services.Reasoner.class);
        doReturn(reasoner).when(scope).getService(org.integratedmodelling.klab.api.services.Reasoner.class);
        when(reasoner.affectedBy(f.quality.getObservable(), event.getObservable())).thenReturn(affected);
        var executor = new org.integratedmodelling.klab.services.runtime.AbstractExecutor(
            mock(CompiledDataflow.CallDescriptors.class), event, scope, Map.of("elevation", f.quality),
            org.integratedmodelling.klab.services.runtime.ShardExecutionTestSupport.controller(2)) {
          public boolean validate() { return true; }
          public boolean run(Scheduler.Event invocation, Map<String, Storage.Scanner> bindings,
              org.integratedmodelling.klab.api.scope.ContextScope context,
              org.integratedmodelling.klab.api.services.RuntimeService.ContextualizationScope contextualization) {
            var scanner = assertInstanceOf(Storage.DoubleScanner.class, bindings.get("elevation"));
            assertEquals(1, scanner.size()); assertEquals(200, scanner.peek());
            if (affected) scanner.add(42);
            else assertThrows(IllegalStateException.class, () -> scanner.add(42));
            return true;
          }
        };
        assertTrue(executor.execute(boundary, scope,
            new org.integratedmodelling.klab.services.runtime.ContextualizationScopeImpl(event, boundary)),
            () -> String.valueOf(executor.getCause()));
        writes.prepare(); assertTrue(scope.commit() > 0);
        assertArrayEquals(new double[] {100, affected ? 42 : 200, 350}, f.values(start));
      }
    }
  }

  @Test void occurrenceOwnedCreationRetainsItsBearerAcrossRestart() throws Exception {
    try (var f = new Fixture("elevation")) {
      f.createPrecipitation(ProcessPlan.Bearer.OCCURRENT);
      assertTrue(f.scheduler.advanceTo(date("2014-02-01")), () -> f.failureDescription());
      long id = ((Number) f.process.getMetadata().get("klab.process.created.precipitation")).longValue();
      assertEquals(f.process.getId(), f.observations.get(id).getParentId());
      verify(f.graphTx).link(eq(f.process), eq(f.observations.get(id)),
          eq(GraphModel.Relationship.HAS_CHILD), any(Object[].class));
      f.restart();
      assertTrue(f.scheduler.advanceTo(date("2014-03-01")), () -> f.failureDescription());
      assertEquals(id, ((Number) f.process.getMetadata().get("klab.process.created.precipitation")).longValue());
      assertEquals(f.process.getId(), f.observations.get(id).getParentId());
      assertEquals(2, f.data.get(id).size());
    }
  }
  @Test void processExistenceProvenanceRecoversActualObserverAndRollsBackWithRegistration() throws Exception {
    for (boolean selected : List.of(false,true)) for (boolean fail : List.of(false,true)) {
      try (var f=new Fixture("elevation - 10")) {
        var observer=selected?observation("selectedObserver",SemanticType.AGENT,500):null;
        if(observer!=null)f.selectInitialObserver(observer);
        f.quality.setEventTimestamps(new ArrayList<>(List.of(0L)));
        f.creators.remove(f.process.getId());
        var registration=Utils.Json.parseObject(f.process.getMetadata().remove(OccurrenceRegistration.METADATA_KEY).toString(),OccurrenceRegistration.class);
        var plan=Utils.Json.parseObject(registration.plan(),Actuator.class);
        f.scheduler.close();when(f.graph.getScheduledObservations(f.root)).thenReturn(List.of());
        f.scheduler=new SchedulerImpl(f.root,f.twin);
        var submission=Activity.of(Activity.Type.SUBMISSION);
        org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(submission,observer);
        var scope=f.root.executingFresh(submission,f.bearer);
        if(observer!=null)scope.getCurrentTransaction().link(submission,observer,GraphModel.Relationship.HAS_OBSERVER);
        var executor=new CompiledDataflow(f.runtime,f.process,scope).restoreOccurrenceExecutor(plan);
        scope.getCurrentTransaction().resolveWith(f.process,executor);
        assertTrue(f.scheduler.submit(f.process,scope),()->f.failureDescription());
        assertFalse(org.integratedmodelling.common.runtime.ObserverProvenance.recover(f.root,f.process).known());
        assertTrue(f.journals.isEmpty());assertArrayEquals(new double[]{100,200,350},f.values(START));
        f.failCommit=fail;
        if(fail) {
          assertTrue(scope.commit()<0);
          assertFalse(f.creators.containsKey(f.process.getId()));
          assertFalse(f.process.getMetadata().containsKey(OccurrenceRegistration.METADATA_KEY));
          assertTrue(f.journals.isEmpty());assertEquals(1,f.data.get(101L).size());
        } else {
          assertTrue(scope.commit()>0,()->f.failureDescription());
          var selection=org.integratedmodelling.common.runtime.ObserverProvenance.recover(f.root,f.process);
          assertTrue(selection.known());assertEquals(observer==null?0:observer.getId(),selection.observer()==null?0:selection.observer().getId());
          var initialization=f.creators.get(f.process.getId()).stream().filter(a->a.getType()==Activity.Type.INITIALIZATION).toList();
          assertEquals(1,initialization.size());assertFalse(initialization.getFirst().getType().isContextualization());
          var registered=Utils.Json.parseObject(f.process.getMetadata().get(OccurrenceRegistration.METADATA_KEY).toString(),OccurrenceRegistration.class);
          assertEquals(2,registered.version());
          assertEquals(initialization.getFirst().getId(),registered.activationActivityId());
          var simulations=f.activityParents.values().stream().flatMap(List::stream)
              .filter(a->a.getId()==registered.activationActivityId()).count();
          assertEquals(12,simulations);
          assertEquals(12,f.journals.size(),()->f.failureDescription());
          assertArrayEquals(new double[]{-20,80,230},f.values(END));
          assertArrayEquals(new double[]{100,200,350},f.values(START));
          assertTrue(TemporalInspector.scheduleCheck(f.root,f.process,1,Time.Resolution.Type.MONTH,
              "2014-01-01T00:00:00Z","2015-01-01T00:00:00Z",12));
          assertFalse(TemporalInspector.scheduleCheck(f.root,f.process,1,Time.Resolution.Type.DAY,
              "2014-01-01T00:00:00Z","2015-01-01T00:00:00Z",12));
          assertFalse(TemporalInspector.scheduleCheck(f.root,f.process,1,Time.Resolution.Type.MONTH,
              "2014-01-01T00:00:00Z","2015-01-01T00:00:00Z",11));
          assertTrue(TemporalInspector.relativeCheck(f.root,f.process,f.quality,12,-10,1e-8));
          assertFalse(TemporalInspector.relativeCheck(f.root,f.process,f.quality,12,-9,1e-8));
          assertTrue(TemporalInspector.provenanceCheck(f.root,f.process));
        }
      }
    }
  }

  @Test void processExistenceProvenanceDoesNotInitializeCreatesQualities() throws Exception {
    try(var f=new Fixture("elevation")) {
      f.createPrecipitation();f.quality.setEventTimestamps(new ArrayList<>(List.of(0L)));f.creators.remove(f.process.getId());
      var registration=Utils.Json.parseObject(f.process.getMetadata().remove(OccurrenceRegistration.METADATA_KEY).toString(),OccurrenceRegistration.class);
      var plan=Utils.Json.parseObject(registration.plan(),Actuator.class);
      assertEquals(1,plan.getChildren().size());assertEquals("elevation",plan.getChildren().getFirst().getName());
      f.scheduler.close();when(f.graph.getScheduledObservations(f.root)).thenReturn(List.of());f.scheduler=new SchedulerImpl(f.root,f.twin);
      var submission=Activity.of(Activity.Type.SUBMISSION);org.integratedmodelling.common.runtime.ObserverProvenance.recordSelection(submission,null);
      var scope=f.root.executingFresh(submission,f.bearer);
      scope.getCurrentTransaction().resolveWith(f.process,new CompiledDataflow(f.runtime,f.process,scope).restoreOccurrenceExecutor(plan));
      assertTrue(f.scheduler.submit(f.process,scope),()->f.failureDescription());
      assertEquals(3,f.observations.size());assertFalse(f.process.getMetadata().containsKey("klab.process.created.precipitation"));
      assertTrue(f.journals.isEmpty());assertEquals(1,f.files());
      assertTrue(scope.commit()>0,()->f.failureDescription());
      long createdId=((Number)f.process.getMetadata().get("klab.process.created.precipitation")).longValue();
      var created=f.observations.get(createdId);assertNotNull(created);
      assertEquals(date("2014-02-01"),created.getEventTimestamps().getFirst());
      assertFalse(created.getEventTimestamps().contains(0L));assertEquals(12,f.data.get(createdId).size());
      assertTrue(f.creators.getOrDefault(createdId,List.of()).stream().noneMatch(a->a.getType()==Activity.Type.INITIALIZATION));
      assertEquals(12,f.journals.size());assertTrue(f.scheduler.advanceTo(date("2015-02-01")));assertEquals(12,f.journals.size());
      assertTrue(TemporalInspector.provenanceCheck(f.root,f.process));
      assertEquals(12,f.data.get(createdId).size(),"Inspector must not allocate INIT storage");
    }
  }}

