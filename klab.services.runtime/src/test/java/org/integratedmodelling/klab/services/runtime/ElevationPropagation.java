package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.common.runtime.ObserverProvenance;
import org.integratedmodelling.klab.api.data.*;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Contextualization;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.knowledge.observation.scale.time.Time;
import org.integratedmodelling.klab.api.lang.ExpressionCode;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBeginResult;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.runtime.storage.LocalTemporalWriteSet;
import org.integratedmodelling.klab.services.runtime.digitaltwin.DigitalTwinImpl;
import org.integratedmodelling.klab.services.scopes.ServiceContextScope;

/** Real storage, scalar executor, managed template and graph. The fixture supplies the vocabulary. */
final class ElevationPropagation {
  record Receipt(String parent,String child,long site,long elevation,long depth,long risk) {}
  private static final Data.ShardingStrategy LAYOUT=Data.ShardingStrategy.trivial(Storage.Type.DOUBLE);

  static Reasoner configure(Reasoner reasoner) {
    when(reasoner.beginSemanticCycleResult(anyString(),anyString(),anyString(),any())).thenReturn(
        new SemanticCycleBeginResult(SemanticCycleBeginResult.Status.BOUND,
            new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticCycleBinding(
                "semantic-cycle-v1","reasoner","session",1,"terrain","lease"),null));
    when(reasoner.bindSemanticCycle(any(),anyString(),anyString(),anyString(),any())).thenReturn(reasoner);
    for (var name:List.of("site","elevation","depth","risk")) {
      var concept=new ConceptImpl();
      concept.setUrn("terrain:"+name);
      concept.setName(name);
      concept.getType().add(name.equals("site") ? SemanticType.SUBJECT : SemanticType.QUALITY);
      if (!name.equals("site")) concept.getType().add(SemanticType.QUANTIFIABLE);
      var observable=ObservableImpl.promote(concept,null);
      when(reasoner.resolveObservable(concept.getUrn())).thenReturn(name.equals("site") ? observable :
          ((ObservableImpl)observable).as(Contextualization.QUANTIFICATION));
    }
    return reasoner;
  }

  private static ObservationImpl create(ServiceContextScope root, String name, Observation bearer,
                                        Observation source, String expression, double first, double second) {
    var o=new ObservationImpl();
    o.setName(name);
    o.setId(root.getNextObservationId());
    o.setObservable(root.getService(Reasoner.class).resolveObservable("terrain:"+name));
    o.setGeometry(Geometry.create("S2(2,1){proj=EPSG:4326,shape=EPSG:4326 POLYGON ((0 0&comma;0 1&comma;2 1&comma;2 0&comma;0 0))}"));
    o.setResolvedCoverage(1);
    var activity=Activity.of(Activity.Type.SUBMISSION);
    ObserverProvenance.recordSelection(activity,null);
    var attempt=root.withObserver(null).within(bearer).executingFresh(activity,o);
    var tx=(DigitalTwinImpl.TransactionImpl)attempt.getCurrentTransaction();
    tx.link(bearer==null ? RuntimeAsset.CONTEXT_ASSET : bearer,o,GraphModel.Relationship.HAS_CHILD);
    if (source!=null) {
      var plan=new ActuatorImpl();
      plan.setName(name); plan.setObservation(o); plan.setActuatorType(Actuator.Type.RESOLVE);
      plan.setId(o.getId()); plan.setResolvedGeometry(o.getGeometry()); plan.setShardingStrategy(LAYOUT);
      var port=new ActuatorImpl();
      port.setName(source.getName());port.setActuatorType(Actuator.Type.REFERENCE);port.setObservation(source);
      port.setId(source.getId());port.setResolvedGeometry(source.getGeometry());
      plan.getChildren().add(port);
      plan.getComputation().add(new ServiceCallImpl("klab.core.expression.resolver","expression",ExpressionCode.of(expression,"groovy")));
      var dataflow=new CompiledDataflow((RuntimeService)root.getService(
          org.integratedmodelling.klab.api.services.RuntimeService.class),o,attempt);
      assertTrue(dataflow.compile(plan));
      assertTrue(dataflow.store(tx));
      tx.registerExecutors();
      assertTrue(attempt.contextualize(o));
    } else if (bearer!=null) {
      var cd=new ObservationImpl.ContextualizationDataImpl();
      cd.setNativeShardingStrategy(LAYOUT);
      o.setContextualizationData(cd);
      var storage=root.getDigitalTwin().getStorageManager().createStorage(o);
      var scanner=storage.scan(Scheduler.Event.initialization(),LAYOUT,Storage.DoubleScanner.class,false).getFirst();
      scanner.add(first);scanner.add(second);
      storage.finalizeRun(scanner);
      storage.flush();
      tx.link(o,scanner.shard(),GraphModel.Relationship.HAS_DATA);
    }
    assertTrue(attempt.commit()>0,"create "+name);
    return o;
  }

  record Revision(String toKey) implements Scheduler.Event {
    public boolean hasTime() { return false; }
    public Type getType() {return Type.INPUT_CHANGE;}
    public Time getTime() {throw new IllegalStateException();}
    public Observation getEvent() {return null;}
  }

  private static void publish(ServiceContextScope scope,long elevation,int revision,boolean rollback) {
    var attempt=scope.withObserver(null).executingFresh(Activity.of(Activity.Type.SIMULATION));
    var writes=new LocalTemporalWriteSet(new Revision("survey-"+revision),attempt);
    var scanner=writes.scan(scope.getObservation(elevation),LAYOUT,Storage.DoubleScanner.class,TemporalWriteSet.Access.WRITE).getFirst();
    scanner.add(100-revision);scanner.add(90-revision);
    writes.prepare();
    if (rollback) attempt.fail(new IllegalStateException("cancelled survey"));
    else assertTrue(attempt.commit()>0);
  }

  static Receipt seed(ServiceContextScope parent,ServiceContextScope child) throws Exception {
    var site=create(parent,"site",null,null,null,0,0);
    var elevation=create(parent,"elevation",site,null,null,100,90);
    var local=child.getObservation(site.getId());
    var input=child.getObservation(elevation.getId());
    assertTrue(input.isInherited());
    var depth=create(child,"depth",local,input,"110 - elevation",0,0);
    var risk=create(child,"risk",local,depth,"depth * 2",0,0);
    var receipt=new Receipt(parent.getId(),child.getId(),site.getId(),elevation.getId(),depth.getId(),risk.getId());
    assertTrue(parent.getDigitalTwin().getKnowledgeGraph().getLinks(elevation,
        GraphModel.Relationship.Direction.OUTGOING,parent,GraphModel.Relationship.AFFECTS).isEmpty());
    publish(parent,receipt.elevation(),1,true);
    verifyValues(child,receipt,0);
    var localGraph = (ProjectTwinDeploymentTest.FixtureGraph)child.getDigitalTwin().getKnowledgeGraph();
    var publisher = (ProjectTwinDeploymentTest.FixtureGraph)parent.getDigitalTwin().getKnowledgeGraph();
    int checks = localGraph.inputChecks.get();
    publisher.update(site,parent,"name","renamed site");
    verifyValues(child,receipt,0);
    // verifyValues calls hasPendingParentWork twice. Any further checks are worker probes.
    int probes = localGraph.inputChecks.get() - checks - 2;
    System.out.println("Parent rename, automatic prerequisite probes=" + probes);
    assertEquals(0,probes,"Renaming a site must not schedule its value dependents");
    assertEquals("renamed site",child.getObservation(site.getId()).getName());
    var elsewhere=create(parent,"site",null,null,null,0,0);
    var unrelated=create(parent,"elevation",elsewhere,null,null,100,90);
    publish(parent,unrelated.getId(),1,false);
    verifyValues(child,receipt,0);
    publish(parent,receipt.elevation(),2,false);
    verifyValues(child,receipt,2);
    publish(parent,receipt.elevation(),2,false);
    verifyValues(child,receipt,2);
    ((DigitalTwinImpl)child.getDigitalTwin()).shutdown();
    publish(parent,receipt.elevation(),3,false);
    ((DigitalTwinImpl)parent.getDigitalTwin()).shutdown();
    return receipt;
  }

  static void recover(Receipt saved,ServiceContextScope parent,ServiceContextScope child) throws Exception {
    verifyValues(child,saved,3);
    long[] elapsed=new long[3];
    for (int i=0;i<elapsed.length;i++) {
      long start=System.nanoTime();
      publish(parent,saved.elevation(),4+i,false);
      verifyValues(child,saved,4+i);
      elapsed[i]=System.nanoTime()-start;
    }
    Arrays.sort(elapsed);
    System.out.printf("Private terrain, two cells, two outputs per changed survey, warm median %.2f ms (%.2f-%.2f) including verification%n",
        elapsed[1]/1e6,elapsed[0]/1e6,elapsed[2]/1e6);
    ((DigitalTwinImpl)child.getDigitalTwin()).shutdown();
    ((DigitalTwinImpl)parent.getDigitalTwin()).shutdown();
  }

  private static void verifyValues(ServiceContextScope child,Receipt saved,int revision) throws Exception {
    var scheduler = (org.integratedmodelling.klab.services.runtime.digitaltwin.scheduler.SchedulerImpl)
        child.getDigitalTwin().getScheduler();
    long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(25);
    while (scheduler.hasPendingParentWork(child) && System.nanoTime()<deadline) Thread.sleep(25);
    assertFalse(scheduler.hasPendingParentWork(child),"pending parent inputs at "+revision);
    for (long id:List.of(saved.depth(),saved.risk())) {
      var o=child.getObservation(id);
      assertEquals(saved.site(),o.getParentId());
      var history=o.getMetadata().get(org.integratedmodelling.klab.runtime.storage.StateRevisionHistory.KEY);
      int count=history==null ? 0 : org.integratedmodelling.klab.utilities.Utils.Json.parseObject(history.toString(),
          org.integratedmodelling.klab.runtime.storage.StateRevisionHistory.class).revisions().size();
      assertEquals(Math.max(0,revision-1),count,"Exactly one result revision per effective input change");
      var storage=child.getDigitalTwin().getStorageManager().getStorage(o);
      var scan=storage.scan(Scheduler.Event.initialization(),storage.getNativeShardingStrategy(),Storage.DoubleScanner.class,true).getFirst();
      int multiplier=id==saved.risk()?2:1;
      assertEquals((10+revision)*multiplier,scan.get());
      assertEquals((20+revision)*multiplier,scan.get());
    }
    System.out.println("Terrain survey "+revision+" verified in private sandbox");
  }
}
