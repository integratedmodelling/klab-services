package org.integratedmodelling.klab.runtime.storage;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.integratedmodelling.common.knowledge.*;
import org.integratedmodelling.common.lang.*;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.reasoner.objects.*;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.extension.KlabFunction;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.runtime.language.InitializationOutputs;
import org.integratedmodelling.klab.runtime.language.DataflowSource;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;
import org.integratedmodelling.klab.services.runtime.CompiledDataflow;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** UNRUN focused actual executor/scalar/storage INIT, controlled semantic/native fixture.
 * This is neither full source-model admission nor live acceptance. */
class NativeConstantInitializationTest {
  @TempDir Path directory;
  static final String BASE="semantic-content-v2:"+"a".repeat(64);
  final Reasoner reasoner=mock(Reasoner.class);
  private void semantics() {
    var caps=mock(Reasoner.Capabilities.class);
    when(caps.getServiceId()).thenReturn("reasoner");when(caps.getKnowledgeRevision()).thenReturn(1L);
    when(caps.getSemanticContentFingerprint()).thenReturn(BASE);when(caps.getSemanticSessionId()).thenReturn("owner-one");
    when(reasoner.capabilities(any())).thenReturn(caps);
    when(reasoner.semanticDependencies(any(),any())).thenAnswer(call->witness(call.getArgument(0)));
  }
  static SemanticDependencyWitness witness(SemanticDependencyRequest request) {
    return new SemanticDependencyWitness(SemanticDependencyWitness.VERSION,SemanticDependencyWitness.Status.COMPLETE,
        request.expectedServiceId(),request.expectedKnowledgeRevision(),request.expectedBaseFingerprint(),request.inputHash(),List.of(),null);
  }
  class Fixture extends TemporalProcessIntegrationTest.Fixture {
    private final java.util.concurrent.atomic.AtomicLong provisionalIds =
        new java.util.concurrent.atomic.AtomicLong(-100);
    Fixture(TemporalProcessIntegrationTest owner)throws Exception{owner.super("elevation - 10");}
    @Override void configureScope(ServiceContextScope scope,UserIdentity user) {
      super.configureScope(scope,user);doReturn(reasoner).when(scope).getService(Reasoner.class);
      when(scope.getConsequenceSubmissionAdmission()).thenReturn(null);
      doReturn(null).when(scope).getObservation(any(Observation.class));
      doAnswer(call -> provisionalIds.decrementAndGet()).when(scope).getNextObservationId();
    }
  }
  private ActuatorImpl plan(Fixture f,int value,String function) {
    ((ObservableImpl)f.quality.getObservable()).setDescriptionType(Contextualization.QUANTIFICATION);
    var call=new ServiceCallImpl(function,"value",value);
    var plan=new ActuatorImpl();plan.setObservation(f.quality);plan.setActuatorType(Actuator.Type.OBSERVE);
    plan.setName("input");plan.setContextualization(Contextualization.QUANTIFICATION);plan.getComputation().add(call);
    var model=new ModelImpl();model.setUrn("fixture.input-quantifier");model.setNamespace("fixture");
    model.getObservables().add(f.quality.getObservable());model.getComputation().add(new ContextualizableImpl(call));
    attachModel(plan, model);
    return plan;
  }

  private void attachModel(ActuatorImpl plan, ModelImpl model) {
    var snapshot=ModelValidationGate.snapshot(model);var terms=ModelValidationGate.declaredSemanticObligations(snapshot);
    var request=new SemanticDependencyRequest("reasoner",1,BASE,terms);
    var receipt=new ModelValidationGate.AdmissionReceipt(model.getUrn(),model.getNamespace(),"1","b".repeat(64),
        snapshot.executableHash(),"reasoner",1,List.of(),BASE,terms,true,witness(request),"owner-one");
    plan.getData().put(Actuator.PRODUCING_MODELS_KEY,List.of(model.getUrn()));
    plan.getData().put("modelAdmissionRevision",1L);plan.getData().put("modelAdmissionReasonerId","reasoner");
    plan.getData().put(ModelValidationGate.PRODUCER_ADMISSIONS,List.of(Utils.Json.asString(receipt)));
    plan.getData().put(ModelValidationGate.PRODUCER_SNAPSHOTS,List.of(Utils.Json.asString(snapshot)));
  }

  public static class Initializer {
    public static void fill(
        @KlabFunction.Output(name = "self") Storage.DoubleScanner primary,
        @KlabFunction.Output(name = "second") Storage.DoubleScanner secondary) {
      while (primary.hasNext()) {
        primary.add(31);
        secondary.add(47);
      }
    }
  }

  @Test void secondaryInitializationRollsBackBothFilesAndRestoresBothOutputsAfterCommit()
      throws Exception {
    TemporalProcessIntegrationTest.configure();
    semantics();
    var owner = new TemporalProcessIntegrationTest();
    owner.directory = directory;
    try (var f = new Fixture(owner)) {
      f.measureUsage();
      when(f.root.getConfiguration().getWorldviewCommitment()).thenReturn(null);
      var workspace = directory.resolve("workspace").toFile();
      var persisted = directory.resolve("persisted");
      var storedPlan = directory.resolve("initialization.json");
      f.installJavaFunction(Initializer.class.getMethod("fill", Storage.DoubleScanner.class,
          Storage.DoubleScanner.class), "self", "second");
      for (boolean fail : List.of(true, false)) {
        var primary = owner.observation("firstOutput", SemanticType.QUALITY, -42);
        var semantic = owner.observation("secondOutput", SemanticType.QUALITY, -43).getObservable();
        ((ObservableImpl) primary.getObservable()).setDescriptionType(Contextualization.QUANTIFICATION);
        ((ObservableImpl) semantic).setDescriptionType(Contextualization.QUANTIFICATION);
        ((ObservableImpl) semantic).setStatedName("second");
        primary.setParentId(f.bearer.getId());
        primary.setSubstantialQuality(true);
        primary.setResolvedCoverage(1);
        var context = new ObservationImpl.ContextualizationDataImpl();
        context.setNativeShardingStrategy(f.layout);
        primary.setContextualizationData(context);
        var plan = new ActuatorImpl();
        plan.setObservation(primary);
        plan.setName("first");
        plan.setActuatorType(Actuator.Type.OBSERVE);
        var call = new ServiceCallImpl("fixture.atomic.fill");
        plan.getComputation().add(call);
        var model = new ModelImpl();
        model.setUrn("fixture.atomic");
        model.setNamespace("fixture");
        model.getObservables().addAll(List.of(primary.getObservable(), semantic));
        model.getComputation().add(new ContextualizableImpl(call));
        attachModel(plan, model);
        plan.getData().put(InitializationOutputs.DATA_KEY,
            Utils.Json.asString(new InitializationOutputs(model.getUrn(), Map.of("second", semantic))));
        Files.writeString(storedPlan, Utils.Json.asString(plan));
        var restored = Utils.Json.parseObject(Files.readString(storedPlan), ActuatorImpl.class);
        restored.setObservation(primary);
        var manager = durableStorage(f.root, workspace, persisted);
        when(f.twin.getStorageManager()).thenReturn(manager);
        var scope = f.root.executingFresh(Activity.of(Activity.Type.SUBMISSION), f.bearer);
        var tx = scope.getCurrentTransaction();
        tx.add(primary);
        tx.link(f.bearer, primary, GraphModel.Relationship.HAS_CHILD);
        tx.resolveWith(primary, new CompiledDataflow(f.runtime, primary, scope).restoreLeafExecutor(restored));
        assertTrue(f.scheduler.executeDependency(primary, primary.getGeometry(),
            Scheduler.Event.initialization(), scope), f::failureDescription);
        f.failCommit = fail;
        if (fail) {
          assertTrue(scope.commit() <= 0, f::failureDescription);
          assertTrue(f.measurements.isEmpty());
          assertThrows(org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException.class,
              () -> manager.getStorage(primary));
          assertFalse(f.observations.values().stream().anyMatch(o -> "second".equals(o.getName())));
          try (var files = Files.walk(persisted)) {
            assertFalse(files.anyMatch(path -> path.toString().endsWith(".dat")));
          }
        } else {
          assertTrue(scope.commit() > 0, f::failureDescription);
          var secondary = f.observations.values().stream().filter(o -> "second".equals(o.getName()))
              .findFirst().orElseThrow();
          assertEquals(primary.getParentId(), secondary.getParentId());
          var receipt = f.measurements.getFirst();
          assertEquals(1,receipt.work().size());
          var work = receipt.work().getFirst();
          assertEquals("3",work.quantity());
          assertEquals("fixture.atomic",work.assets().getFirst().urn());
          assertEquals("b".repeat(64),work.assets().getFirst().revision());
          assertEquals(java.util.Set.of(""+primary.getId(),""+secondary.getId()),
              java.util.Set.copyOf(work.outputs()));
          manager.close();
          var restarted = durableStorage(f.root, workspace, persisted);
          for (var output : List.of(primary, secondary)) {
            when(f.graph.query(Storage.Shard.class, f.root).source(output)
                .along(GraphModel.Relationship.HAS_DATA).run(f.root))
                .thenReturn(f.data.get(output.getId()));
            var storage = restarted.createStorage(output);
            var scanner = storage.scan(Scheduler.Event.initialization(), f.layout,
                Storage.DoubleScanner.class, true).getFirst();
            var values = new ArrayList<Double>();
            while (scanner.hasNext()) values.add(scanner.get());
            double expected = output == primary ? 31 : 47;
            assertEquals(List.of(expected, expected, expected), values);
          }
          restarted.close();
        }
        if (fail) manager.close();
      }
    }
  }

  private StorageManagerImpl durableStorage(ServiceContextScope scope, java.io.File workspace,
      Path persisted) {
    return new StorageManagerImpl(scope, workspace, persisted.toFile()) {
      @Override public synchronized org.ojalgo.array.BufferArray getDoubleBuffer(long size) {
        // Keep scratch on heap so Windows can remove the test directory deterministically.
        return (org.ojalgo.array.BufferArray) org.ojalgo.array.BufferArray.R064.make(size);
      }
    };
  }
  @Test void portableResourceExecutesOnNativeTargetStorageWithoutOriginalWorldview() throws Exception {
    TemporalProcessIntegrationTest.configure();
    semantics();
    var owner = new TemporalProcessIntegrationTest();
    owner.directory = directory;
    try (var f = new Fixture(owner)) {
      f.quality.setEventTimestamps(new ArrayList<>());
      ((ObservableImpl) f.quality.getObservable()).setDescriptionType(Contextualization.QUANTIFICATION);
      var scope = f.root.executingFresh(Activity.of(Activity.Type.SUBMISSION), f.bearer);
      var source = """
          dataflow demo version 1.0.0 mode replay;
          define value amount type "integer" as literal 42;
          observe height as {{ elsewhere:Altitude }} {
            apply "klab.core.constant.resolver" version "%s" (value = ref amount) output result;
          };
          """.formatted(Version.CURRENT);
      doReturn(scope).when(scope).within(null);
      doCallRealMethod().when(f.runtime).replay(any(DataflowDocument.class), any(), any(),
          any(), any(), anyString(), anyMap());
      assertTrue(f.runtime.replay(DataflowSource.parse(source), scope, f.quality.getGeometry(),
          f.quality, Scheduler.Event.initialization(), "height", Map.of()), f::failureDescription);
      assertTrue(scope.commit() > 0, f::failureDescription);
      assertArrayEquals(new double[]{42, 42, 42}, f.values(TemporalProcessIntegrationTest.START));
      verify(reasoner, never()).resolveObservable("elsewhere:Altitude");
    }
  }

  @Test void nativeZeroAndNonzeroExecuteScalarInitializationAndIssueOriginalAccounting()throws Exception {
    TemporalProcessIntegrationTest.configure();semantics();
    for(int value:new int[]{0,7}) {
      var owner=new TemporalProcessIntegrationTest();owner.directory=directory;
      try(var f=new Fixture(owner)) {
        f.measureUsage();
        f.quality.setEventTimestamps(new ArrayList<>());
        var scope=f.root.executingFresh(Activity.of(Activity.Type.SUBMISSION),f.bearer);
        var plan=plan(f,value,org.integratedmodelling.klab.api.services.RuntimeService.CoreFunctor.CONSTANT_RESOLVER.getServiceCallName());
        var executor=assertDoesNotThrow(()->new CompiledDataflow(f.runtime,f.quality,scope).restoreLeafExecutor(plan));
        scope.getCurrentTransaction().resolveWith(f.quality,executor);
        assertTrue(f.scheduler.executeDependency(f.quality,f.quality.getGeometry(),Scheduler.Event.initialization(),scope),f::failureDescription);
        var actual=scope.getCurrentTransaction().incoming(f.quality).stream()
            .filter(link->link.type()==GraphModel.Relationship.forContextualization(Contextualization.QUANTIFICATION))
            .map(link->(Activity)link.source()).findFirst().orElseThrow();
        assertEquals(Activity.Outcome.SUCCESS,actual.getOutcome());
        var proof=Utils.Json.parseObject(actual.getMetadata().get(SemanticEvidenceBinding.DATA_KEY).toString(),SemanticEvidenceBinding.class);
        assertTrue(proof.complete(),actual.getMetadata().toString());assertNotNull(proof.witness());
        assertTrue(proof.obligations().contains(f.quality.getObservable().getSemantics().getUrn()));
        assertTrue(scope.commit()>0,f::failureDescription);
        assertArrayEquals(new double[]{value,value,value},f.values(TemporalProcessIntegrationTest.START));
        assertEquals("3",f.measurements.getFirst().work().getFirst().quantity());
        assertEquals("fixture.input-quantifier",f.measurements.getFirst().work().getFirst().assets().getFirst().urn());
      }
    }
  }
  @Test void arbitraryMissingDescriptorStillCannotCompileAnExecutor()throws Exception {
    TemporalProcessIntegrationTest.configure();semantics();var owner=new TemporalProcessIntegrationTest();owner.directory=directory;
    try(var f=new Fixture(owner)) {
      var scope=f.root.executingFresh(Activity.of(Activity.Type.SUBMISSION),f.bearer);
      assertThrows(RuntimeException.class,()->new CompiledDataflow(f.runtime,f.quality,scope)
          .restoreLeafExecutor(plan(f,0,"unregistered.arbitrary")));
      scope.fail(new IllegalStateException("test cleanup"));
    }
  }
}
