package org.integratedmodelling.common.services.client.digitaltwin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.services.client.RuntimeClient;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.*;
import org.integratedmodelling.klab.api.digitaltwin.impl.CommitImpl;
import org.integratedmodelling.klab.api.data.RuntimeAsset;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.provenance.Activity;
import org.integratedmodelling.klab.api.provenance.impl.ActivityImpl;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Persistence;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.Message;
import org.junit.jupiter.api.Test;

class TransitionTransportTest {
  @Test void eventDurationsAreGroupedOnlyAfterStartAndSurviveReorderedTransport() {
    var history = new TransitionHistory("context");
    var start = eventBoundary(30, Scheduler.Event.Boundary.START);
    var end = eventBoundary(31, Scheduler.Event.Boundary.END);
    history.accept(end);
    assertTrue(history.eventsByType().isEmpty());
    var restored = Utils.Json.parseObject(Utils.Json.asString(start), TransitionCommit.class);
    history.accept(restored); history.accept(start); history.accept(end);
    var bars = history.eventsByType().get("test:Earthquake");
    assertEquals(1, bars.size());
    assertEquals(1000, bars.getFirst().start()); assertEquals(9000, bars.getFirst().end());
    assertThrows(UnsupportedOperationException.class, () -> bars.clear());
  }
  private static TransitionCommit eventBoundary(long commitId, Scheduler.Event.Boundary boundary) {
    var commit = new CommitImpl(); commit.setId(commitId);
    var descriptor = new ObservedEvent(42, "test:Earthquake", "earthquake", 1000, 9000, "T0(1)", boundary);
    long instant = boundary == Scheduler.Event.Boundary.START ? 1000 : 9000;
    var journal = new SchedulerJournal(2, "observed:42:" + boundary, null, Scheduler.Event.Type.EVENT,
        instant, instant, "event:42", "plan", "T0(1)", commitId, List.of(), false, descriptor);
    return new TransitionCommit(1, "context", commit, List.of(journal), List.of());
  }

  @Test void repeatedRegistrationKeepsTwinAndReplacementDisposesOldPoller() {
    var scope=mock(org.integratedmodelling.common.services.client.scope.ClientContextScope.class);
    when(scope.getService(RuntimeService.class)).thenReturn(mock(RuntimeClient.class));
    doCallRealMethod().when(scope).createDigitalTwin(anyString());
    when(scope.getDigitalTwin()).thenCallRealMethod();
    scope.createDigitalTwin("context");
    var first=(ClientDigitalTwin)scope.getDigitalTwin();
    try {
      scope.createDigitalTwin("context");
      assertSame(first,scope.getDigitalTwin());
      scope.createDigitalTwin("replacement");
      assertTrue(first.isDisposed());
      assertNotSame(first,scope.getDigitalTwin());
    } finally { scope.getDigitalTwin().dispose();first.dispose(); }
  }

  @Test void closedTwinStopsRecoveryAndMessageIngestion() {
    var scope=mock(ContextScope.class);when(scope.getId()).thenReturn("context");
    var runtime=mock(RuntimeClient.class);when(scope.getService(RuntimeService.class)).thenReturn(runtime);
    var twin=new ClientDigitalTwin(scope,"context",false);
    twin.ingest(Message.create("context",Message.MessageClass.DigitalTwin,Message.MessageType.ContextClosed));
    assertTrue(twin.isDisposed());
    twin.recoverTransitions();
    twin.ingest(message(activity(transition(20,"a",false,Scheduler.Event.Type.EVENT))));
    assertTrue(twin.getTransitionHistory().commits().isEmpty());
    verify(runtime,never()).queryKnowledgeGraph(any(),any());
  }

  @Test void missingOneOffContextStopsHistoryRecoveryWhenCloseMessageWasMissed() {
    var scope = mock(ContextScope.class);
    var configuration = mock(DigitalTwin.Configuration.class);
    var runtime = mock(RuntimeClient.class);
    when(scope.getConfiguration()).thenReturn(configuration);
    when(scope.getService(RuntimeService.class)).thenReturn(runtime);
    when(configuration.getPersistence()).thenReturn(Persistence.ONE_OFF);
    var missing = new KnowledgeGraph.QueryException(KnowledgeGraph.QueryException.Code.EXECUTION_FAILED,
        "Scope unavailable", new Utils.Http.Client.RequestFailure(404, "Not found", null));
    when(runtime.queryKnowledgeGraph(any(), eq(scope))).thenThrow(missing);
    var twin = new ClientDigitalTwin(scope, "context", false);
    try {
      for (int attempt = 0; attempt < 4; attempt++) twin.recoverTransitions();
      verify(runtime, times(1)).queryKnowledgeGraph(any(), eq(scope));
      assertTrue(twin.isDisposed());
    } finally {
      twin.dispose();
    }
  }
  static TransitionCommit transition(long id,String event,boolean changed,Scheduler.Event.Type kind) {
    var commit=new CommitImpl();commit.setId(id);commit.getModifiedAssets().add(10L);
    var journal=new SchedulerJournal(1,event,null,kind,1000,2000,"registration","plan","T0(1)",id,
        changed?List.of(10L):List.of(),changed);
    return new TransitionCommit(1,"context",commit,List.of(journal),changed?
        List.of(new TemporalStateDelta(1,10,event,"T0(1)",List.of("shard-"+id))):List.of());
  }
  static ActivityImpl activity(TransitionCommit transition) {
    var activity=new ActivityImpl();activity.setId(transition.commit().getId()+1000);
    activity.setType(Activity.Type.SIMULATION);activity.setOutcome(Activity.Outcome.SUCCESS);
    activity.getMetadata().put(TransitionCommit.METADATA_KEY,Utils.Json.asString(transition));
    return activity;
  }
  static Message message(Activity activity) {
    return Message.create("context",Message.MessageClass.DigitalTwin,Message.MessageType.ActivityFinished,activity);
  }
  @Test void committedActivityTransportPreservesTypedJournalDeltaAndCommit() throws Exception {
    var transition=transition(20,"event-a",true,Scheduler.Event.Type.TEMPORAL_TRANSITION);
    var mapper=JacksonConfiguration.newObjectMapper();
    var transported=mapper.readValue(mapper.writeValueAsString(message(activity(transition))),Message.class);
    var envelope=Utils.Json.parseObject(transported.getPayload(Activity.class).getMetadata().get(TransitionCommit.METADATA_KEY).toString(),TransitionCommit.class);
    assertEquals(20,envelope.commit().getId());assertEquals(Set.of(10L),envelope.commit().getModifiedAssets());
    assertEquals(transition.journals(),envelope.journals());assertEquals(transition.qualities(),envelope.qualities());
  }
  @Test void duplicatesReorderingEqualTimesAndNoOpsConverge() {
    var a=transition(20,"a",true,Scheduler.Event.Type.TEMPORAL_TRANSITION);
    var b=transition(21,"b",true,Scheduler.Event.Type.TEMPORAL_TRANSITION);
    var none=transition(22,"none",false,Scheduler.Event.Type.TEMPORAL_TRANSITION);
    var observed=transition(23,"observed:42",false,Scheduler.Event.Type.EVENT);
    var reference=new TransitionHistory("context");var reordered=new TransitionHistory("context");
    List.of(a,b,none,observed).forEach(reference::accept);
    List.of(observed,b,none,a,b).forEach(reordered::accept);
    assertEquals(reference.timeline(),reordered.timeline());assertEquals(3,reordered.timeline().size());
    assertEquals(reference.qualityStates(10),reordered.qualityStates(10));
    assertThrows(IllegalArgumentException.class,()->new TransitionHistory("other").accept(a));
    assertThrows(IllegalArgumentException.class,()->new TransitionCommit(2,"context",a.commit(),a.journals(),a.qualities()));
  }
  @Test void clientInvalidatesDataBeforeNotificationAndRecoversWithoutCommitCache() {
    var scope=mock(ContextScope.class);when(scope.getId()).thenReturn("context");
    var runtime=mock(RuntimeClient.class);when(scope.getService(RuntimeService.class)).thenReturn(runtime);
    var twin=new ClientDigitalTwin(scope,"context",false);
    try {
      var old=new ObservationImpl();old.setId(10);twin.getKnowledgeGraph().ingest(old);
      var fresh=new ObservationImpl();fresh.setId(10);fresh.setEventTimestamps(List.of(2000L));
      when(runtime.getAsset(10,RuntimeAsset.class,scope)).thenReturn(fresh);
      when(runtime.getAsset(10,org.integratedmodelling.klab.api.knowledge.observation.Observation.class,scope)).thenReturn(fresh);
      var notifications=new ArrayList<Message>();
      twin.addEventConsumer(m -> {
        assertSame(fresh,twin.getKnowledgeGraph().getAsset(10,scope,RuntimeAsset.class));notifications.add(m);
      });
      var record=activity(transition(20,"a",true,Scheduler.Event.Type.TEMPORAL_TRANSITION));
      when(runtime.queryKnowledgeGraph(any(),eq(scope))).thenReturn((List)List.of(record));
      twin.recoverTransitions();twin.ingest(message(record));twin.recoverTransitions();
      assertEquals(1,notifications.size());assertEquals(1,twin.getTransitionHistory().timeline().size());
      verify(runtime,never()).getCommit(anyLong(),any());
    } finally { twin.dispose(); }
  }
  @Test void sandboxReplaysBothTimelinesOnlyThroughItsAuthorizedGraph() throws Exception {
    var descriptor = (org.integratedmodelling.klab.api.digitaltwin.impl.ConfigurationImpl)
        DigitalTwin.Configuration.builder().id("context").build();
    descriptor.deploymentSource(new org.integratedmodelling.klab.api.services.runtime.objects.TwinDeployment.Source(
        "project", "revision", "private-supplier", "namespace", "T0(1)", null, false,
        null, null, "template", "parent"));
    var mapper = JacksonConfiguration.newObjectMapper();
    var wire = mapper.writeValueAsString(descriptor);
    assertFalse(wire.contains("private-supplier"));
    var configuration = DigitalTwin.Configuration.builder(
        mapper.readValue(wire, DigitalTwin.Configuration.class)).build();
    assertEquals("parent", configuration.getTemplateParentId());

    var scope = mock(ContextScope.class);
    when(scope.getId()).thenReturn("context");
    when(scope.getConfiguration()).thenReturn(configuration);
    var runtime = mock(RuntimeClient.class);
    when(scope.getService(RuntimeService.class)).thenReturn(runtime);
    var published = transition(20, "upstream", false, Scheduler.Event.Type.EVENT);
    var parent = activity(new TransitionCommit(1, "parent", published.commit(), published.journals(), List.of()));
    var local = activity(transition(21, "local", false, Scheduler.Event.Type.EVENT));
    when(runtime.queryKnowledgeGraph(any(), eq(scope))).thenReturn((List) List.of(parent, local));
    var twin = new ClientDigitalTwin(scope, "context", false);
    try {
      assertThrows(IllegalArgumentException.class, () -> twin.ingest(message(parent)));
      twin.recoverTransitions();
      twin.recoverTransitions();
      assertEquals(List.of("parent", "context"), twin.getTransitionHistory().commits().stream()
          .map(TransitionCommit::contextId).toList());
      assertEquals(2, twin.getTransitionHistory().timeline().size());
      verify(runtime, times(2)).queryKnowledgeGraph(any(), eq(scope));
      verify(runtime, never()).getCommit(anyLong(), any());
    } finally { twin.dispose(); }
  }

  @Test void failedActivitiesCannotPublishPreparedEnvelopes() {
    var scope=mock(ContextScope.class);when(scope.getId()).thenReturn("context");
    var runtime=mock(RuntimeClient.class);when(scope.getService(RuntimeService.class)).thenReturn(runtime);
    var twin=new ClientDigitalTwin(scope,"context",false);
    try {
      var record=activity(transition(20,"a",true,Scheduler.Event.Type.TEMPORAL_TRANSITION));
      record.setOutcome(Activity.Outcome.INTERNAL_FAILURE);twin.ingest(message(record));
      assertTrue(twin.getTransitionHistory().commits().isEmpty());
    } finally { twin.dispose(); }
  }

  @Test void reconnectRetriesFailedHistoryAndASecondClientRebuildsTheSameTimeline() {
    var scope=mock(ContextScope.class);when(scope.getId()).thenReturn("context");
    var runtime=mock(RuntimeClient.class);when(scope.getService(RuntimeService.class)).thenReturn(runtime);
    var a=activity(transition(20,"a",true,Scheduler.Event.Type.TEMPORAL_TRANSITION));
    var b=activity(transition(21,"b",true,Scheduler.Event.Type.TEMPORAL_TRANSITION));
    var fresh=new ObservationImpl();fresh.setId(10);
    when(runtime.getAsset(eq(10L),any(),eq(scope))).thenReturn(fresh);
    when(runtime.queryKnowledgeGraph(any(),eq(scope))).thenThrow(new IllegalStateException("offline"))
        .thenReturn((List)List.of(b,a));
    var client=new ClientDigitalTwin(scope,"context",false);
    try {
      client.recoverTransitions();assertTrue(client.getTransitionHistory().commits().isEmpty());
      client.recoverTransitions();assertEquals(2,client.getTransitionHistory().timeline().size());
      var restored=new ClientDigitalTwin(scope,"context",false);
      try {
        restored.recoverTransitions();
        assertEquals(client.getTransitionHistory().timeline(),restored.getTransitionHistory().timeline());
        assertEquals(client.getTransitionHistory().qualityStates(10),restored.getTransitionHistory().qualityStates(10));
      } finally { restored.dispose(); }
    } finally { client.dispose(); }
  }

  @Test void aMissingQualitySnapshotRemainsPendingUntilRecoveryCanFetchIt() {
    var scope=mock(ContextScope.class);when(scope.getId()).thenReturn("context");
    var runtime=mock(RuntimeClient.class);when(scope.getService(RuntimeService.class)).thenReturn(runtime);
    var record=activity(transition(20,"a",true,Scheduler.Event.Type.TEMPORAL_TRANSITION));
    when(runtime.queryKnowledgeGraph(any(),eq(scope))).thenReturn((List)List.of(record));
    var twin=new ClientDigitalTwin(scope,"context",false);
    try {
      var delivered=new ArrayList<Message>();twin.addEventConsumer(delivered::add);
      twin.recoverTransitions();assertTrue(delivered.isEmpty());assertTrue(twin.getTransitionHistory().timeline().isEmpty());
      var fresh=new ObservationImpl();fresh.setId(10);
      when(runtime.getAsset(eq(10L),any(),eq(scope))).thenReturn(fresh);
      twin.recoverTransitions();assertEquals(1,delivered.size());assertEquals(1,twin.getTransitionHistory().timeline().size());
    } finally { twin.dispose(); }
  }
}
