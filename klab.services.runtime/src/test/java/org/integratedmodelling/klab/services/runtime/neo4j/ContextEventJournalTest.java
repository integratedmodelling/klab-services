package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.integratedmodelling.klab.services.runtime.neo4j.ObservationBindingStore.State.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.integratedmodelling.klab.api.digitaltwin.ContextEvent;
import org.integratedmodelling.klab.services.runtime.digitaltwin.AgentPerception;
import org.junit.jupiter.api.*;
import org.neo4j.driver.Driver;

class ContextEventJournalTest {
  private Driver driver;
  private ObservationBindingStore store;
  private ContextEventJournal journal;
  private ObservationBindingStore.Binding binding;
  private final List<String> keys =
      List.of(
          ContextEvent.COMMITTED,
          ContextEvent.ADVANCED,
          ContextEvent.EVENT_LITERAL + "earth:Storm");

  @BeforeAll
  static void start() {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
    ClassificationPersistenceTest.start();
  }

  @AfterAll
  static void stop() {
    ClassificationPersistenceTest.stop();
  }

  @BeforeEach
  void setUp() {
    ClassificationPersistenceTest.rows("MATCH(n) DETACH DELETE n", Map.of());
    ClassificationPersistenceTest.rows(
        "CREATE (:Context{id:'test'}),(:Context{id:'other'})", Map.of());
    driver =
        new EmbeddedBindingGraph(
                ClassificationPersistenceTest.database.defaultDatabaseService(), "test", "runtime")
            .driver;
    store = new ObservationBindingStore(driver, "test");
    journal = store.events();
    try (var session = driver.session();
        var tx = session.beginTransaction()) {
      var intent =
          ObservationBindingStore.Binding.initial(0, "test.monitor", "BEHAVIOR", "v1", "alice");
      ObservationBindingStore.insertContext(tx, "test", intent);
      ContextEventJournal.declare(tx, "test", 0, keys, 1);
      tx.commit();
    }
    binding = store.transition(store.recoverable(true).getFirst(), RUNNING, null, null);
  }

  private boolean publish(long commit, boolean rollback) {
    var fact =
        new ContextEvent.Fact(
            ContextEvent.COMMITTED, 42, "earth:Region", null, false, Map.of("observationId", 42));
    try (var session = driver.session();
        var tx = session.beginTransaction()) {
      boolean recorded = ContextEventJournal.append(tx, "test", commit, List.of(fact));
      if (rollback) tx.rollback();
      else tx.commit();
      return recorded;
    }
  }

  @Test
  void parentCommitReplaysOnTheChildAndParentClockControlsInheritedAlarms() {
    var selector = new ContextEvent.Selector("earth:Storm", ContextEvent.Phase.BEFORE_START, 100);
    var stopped = store.transition(binding, SUSPENDED, null, null);
    var subscribed = new java.util.ArrayList<>(keys);
    subscribed.add(selector.key());
    binding = store.transition(stopped, RUNNING, null, null, subscribed);
    ClassificationPersistenceTest.rows("""
        MATCH (p:Context{id:'other'}), (c:Context{id:'test'})
        SET c.templateParentId=p.id,p.templateLive=true
        CREATE (c)-[:INHERITS]->(p),(:Context{id:'expired',templateDeadline:0})-[:INHERITS]->(p),
               (:Observation{ownerContextId:p.id,id:42})
        """, Map.of());
    for (boolean abort : List.of(true, false)) {
      try (var session = driver.session(); var tx = session.beginTransaction()) {
        KnowledgeGraphNeo4j.lockContext(tx, "other");
        var route = ContextEventJournal.pendingParent(tx, "other");
        tx.run("MATCH (p:Context{id:'other'}) SET p.inheritanceRevision=$revision",
            Map.of("revision", route.revision())).consume();
        assertTrue(route.local().isEmpty());
        assertTrue(route.interests().contains(ContextEvent.COMMITTED));
        assertEquals(List.of("test"), route.children());
        assertEquals(1, route.revision());
        route.append(tx, "other", 11, List.of(
            new ContextEvent.Fact(ContextEvent.COMMITTED, 42, "earth:Storm", null, false, Map.of()),
            new ContextEvent.Fact(ContextEvent.REGISTERED, 42, "earth:Storm", null, true,
                Map.of("phase", "BEFORE_START", "offset", 100, "modelTime", 400))));
        if (abort) tx.rollback(); else tx.commit();
      }
      if (abort) assertNull(journal.next(binding));
    }
    var offline = new ContextEventJournal(driver, "test");
    var event = offline.next(binding);
    assertEquals("test", event.event().contextId());
    assertEquals("other", event.event().data().get("sourceContextId"));
    assertEquals(1, ((Number) event.event().data().get("sourceRevision")).longValue());
    assertEquals(42, event.subject());
    assertTrue(offline.acknowledge(binding, event.position(), "received"));
    assertNull(journal.next(binding));
    assertFalse(offline.releaseDue(500));
    var parent = new ContextEventJournal(driver, "other");
    var destinations = new java.util.ArrayList<String>();
    assertFalse(parent.releaseDue(400, (children, revision) -> destinations.addAll(children)));
    assertEquals(List.of("test"), destinations);
    var alarm = journal.next(binding);
    assertEquals(List.of(selector.key()), alarm.keys());
    assertTrue(journal.acknowledge(binding, alarm.position(), "prepared"));
    assertFalse(parent.advance(12, 300, 500, (children, revision) -> destinations.addAll(children)));
    assertEquals("other", journal.next(binding).event().data().get("timeline"));
    assertEquals(List.of("test", "test"), destinations);
  }

  @Test
  void cursorAndStateMoveTogetherAcrossGenerations() {
    assertFalse(publish(1, false));
    assertTrue(publish(2, true));
    assertNull(journal.next(binding));
    assertTrue(publish(3, false));
    var first = journal.next(binding);
    assertEquals("test/3/" + ContextEvent.COMMITTED + "/42", first.event().eventId());
    assertEquals(first, journal.next(binding));
    var suspended = store.transition(binding, SUSPENDED, "before", null);
    assertTrue(publish(4, false));
    var resumed = store.transition(suspended, RUNNING, "before", null);
    assertFalse(journal.acknowledge(binding, first.position(), "stale"));
    assertEquals(first, journal.next(resumed));
    assertTrue(journal.acknowledge(resumed, first.position(), "after"));
    assertEquals("after", store.recoverable(true).getFirst().checkpoint());
    var second = journal.next(resumed);
    assertEquals(4, second.event().commitId());
    assertTrue(journal.acknowledge(resumed, second.position(), "final"));
    assertNull(journal.next(resumed));
    assertTrue(
        ClassificationPersistenceTest.rows("MATCH(e:ContextEvent) RETURN e.sequence", Map.of())
            .isEmpty());
  }

  @Test
  void beforeAndAfterAreDurableModeledInstants() {
    var before =
        new ContextEvent.Selector("earth:Storm", ContextEvent.Phase.BEFORE_START, 100).key();
    var after = new ContextEvent.Selector("earth:Storm", ContextEvent.Phase.AFTER_END, 50).key();
    ClassificationPersistenceTest.rows(
        "CREATE(:Observation{ownerContextId:'test',id:42})", Map.of());
    try (var session = driver.session();
        var tx = session.beginTransaction()) {
      ContextEventJournal.declare(tx, "test", 0, List.of(before, after), 1);
      for (var selector : List.of(before, after)) {
        var phase = ContextEvent.Selector.parse(selector);
        long at = phase.phase() == ContextEvent.Phase.BEFORE_START ? 400 : 750;
        ContextEventJournal.append(
            tx,
            "test",
            3,
            List.of(
                new ContextEvent.Fact(
                    ContextEvent.REGISTERED,
                    42,
                    "earth:Storm",
                    null,
                    true,
                    Map.of(
                        "phase",
                        phase.phase().name(),
                        "modelTime",
                        at,
                        "offset",
                        phase.offset(),
                        "observationId",
                        42))));
      }
      tx.commit();
    }
    assertNull(journal.next(binding));
    assertFalse(journal.releaseDue(399));
    assertTrue(journal.releaseDue(400));
    var preparation = journal.next(binding);
    assertEquals(List.of(before), preparation.keys());
    assertEquals("BEFORE_START", preparation.event().data().get("phase"));
    assertTrue(journal.acknowledge(binding, preparation.position(), "prepared"));
    var suspended = store.transition(binding, SUSPENDED, "prepared", null);
    assertTrue(store.events().releaseDue(800));
    var resumed = store.transition(suspended, RUNNING, "prepared", null);
    var cleanup = journal.next(resumed);
    assertEquals(List.of(after), cleanup.keys());
    assertTrue(journal.acknowledge(resumed, cleanup.position(), "finished"));
    assertFalse(journal.releaseDue(900));
  }

  @Test
  void discoveryUsesCurrentDirectedAndUndirectedRelationshipsWithinTheTwin() {
    ClassificationPersistenceTest.rows(
        """
        CREATE (a:Observation {ownerContextId:'test',id:10}),
               (b:Observation {ownerContextId:'test',id:11}),
               (c:Observation {ownerContextId:'test',id:12}),
               (foreign:Observation {ownerContextId:'other',id:13}),
               (r:Observation {ownerContextId:'test',id:20,observable:'test:Flow'}),
               (s:Observation {ownerContextId:'test',id:21,observable:'test:Bond'}),
               (retired:Observation {ownerContextId:'test',id:22,observable:'test:Old',klabCurrent:false}),
               (r)-[:HAS_RELATIONSHIP_SOURCE]->(a), (r)-[:HAS_RELATIONSHIP_TARGET]->(b),
               (s)-[:HAS_RELATIONSHIP_PARTICIPANT]->(a), (s)-[:HAS_RELATIONSHIP_PARTICIPANT]->(c),
               (s)-[:HAS_RELATIONSHIP_PARTICIPANT]->(foreign),
               (retired)-[:HAS_RELATIONSHIP_SOURCE]->(b), (retired)-[:HAS_RELATIONSHIP_TARGET]->(a)
        """,
        Map.of());
    var flow = new ContextEventJournal.Link(11, "test:Flow", null);
    var bond = new ContextEventJournal.Link(12, "test:Bond", null);
    assertEquals(List.of(flow), journal.related(10, "OUTGOING"));
    assertTrue(journal.related(10, "INCOMING").isEmpty());
    assertEquals(
        List.of(new ContextEventJournal.Link(10, "test:Flow", null)),
        journal.related(11, "INCOMING"));
    assertEquals(List.of(bond), journal.related(10, "BOND"));
    assertEquals(java.util.Set.of(flow, bond), java.util.Set.copyOf(journal.related(10, "EITHER")));
  }

  @Test
  void oneFactIsStoredForAllAuthorizedSubscribers() {
    journal.configure(binding, ContextEvent.COMMITTED, Map.of(), false);
    assertFalse(publish(2, false));
    assertEquals(0, journalCounts().get("rows"));
    journal.configure(binding, ContextEvent.COMMITTED, Map.of(), true);
    assertTrue(publish(3, false));
    assertEquals(1, journalCounts().get("rows"));
    assertEquals(1, journalCounts().get("deliveries"));
    var first = journal.next(binding);
    assertTrue(journal.acknowledge(binding, first.position(), "root"));

    for (long id : List.of(10L, 11L)) {
      try (var session = driver.session();
          var tx = session.beginTransaction()) {
        tx.run("CREATE (:Observation {id:$id,ownerContextId:'test'})", Map.of("id", id)).consume();
        ObservationBindingStore.insert(tx, "test", id, "test.monitor", "TASK", "v1", "alice");
        ContextEventJournal.declare(tx, "test", id, List.of(ContextEvent.COMMITTED), 4);
        tx.commit();
      }
      journal.monitor(binding, id, ContextEvent.COMMITTED, true);
    }
    assertTrue(publish(5, false));
    var all = journalCounts();
    assertEquals(1, all.get("rows"));
    assertEquals(3, all.get("deliveries"));
    assertTrue(all.get("bytes") > 0);
    System.out.printf(
        "CONTEXT_EVENT_FANOUT observations=1 subscribers=3 rows=%d deliveries=%d"
            + " retainedBytes=%d%n",
        all.get("rows"), all.get("deliveries"), all.get("bytes"));
  }

  private Map<String, Long> journalCounts() {
    try (var session = driver.session()) {
      return session.executeRead(
          tx -> {
            var row =
                tx.run(
                        """
                        MATCH(c:Context{id:'test'})
                        OPTIONAL MATCH(e:ContextEvent{ownerContextId:'test'})<-[r:PENDING_EVENT]-()
                        RETURN count(DISTINCT e) AS rows,count(r) AS deliveries,coalesce(c.eventBytes,0) AS bytes
                        """,
                        Map.of())
                    .single();
            return Map.of(
                "rows",
                row.get("rows").asLong(),
                "deliveries",
                row.get("deliveries").asLong(),
                "bytes",
                row.get("bytes").asLong());
          });
    }
  }

  @Test
  void admitsNewDeclarationsWithoutReenablingCanceledOnesAndKeepsMembershipPairsDistinct()
      throws Exception {
    journal.configure(binding, ContextEvent.COMMITTED, Map.of(), false);
    var stopped = store.transition(binding, SUSPENDED, "original", null);
    var updated = new java.util.ArrayList<>(keys);
    updated.add(ContextEvent.MEMBERSHIP);
    binding = store.transition(stopped, RUNNING, "original", null, updated);
    assertFalse(publish(2, false));
    var graph = new ModeledCessationPersistenceTest.Graph("test");
    var scope = ModeledCessationPersistenceTest.scope("test");
    ClassificationPersistenceTest.rows(
        """
        MATCH (c:Context{id:'test'}) CREATE (o:Observation{id:41,ownerContextId:'test',observable:'test:Tree'}),
          (foreign:Observation{id:42,ownerContextId:'other',observable:'test:Tree'}),
          (c)-[:HAS_CHILD]->(:Cohort{id:10,geometry:'1'}),(c)-[:HAS_CHILD]->(:Cohort{id:11,geometry:'1'})
        """,
        Map.of());
    var first = new org.integratedmodelling.common.knowledge.CohortImpl();
    var second = new org.integratedmodelling.common.knowledge.CohortImpl();
    first.setId(10);
    second.setId(11);
    var member = new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    member.setId(41);
    var foreign = new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    foreign.setId(42);
    var link = org.integratedmodelling.klab.api.digitaltwin.GraphModel.Relationship.HAS_MEMBER;
    try (var tx = graph.createTransaction(scope)) {
      tx.link(first, member, link);
      tx.fail(new IllegalStateException("rollback"));
    }
    assertNull(journal.next(binding));
    try (var tx = graph.createTransaction(scope)) {
      tx.link(first, member, link);
      tx.link(second, member, link);
      tx.link(first, member, link);
      assertTrue(tx.appendContextEvents(91, List.of()));
    }
    assertThrows(org.integratedmodelling.klab.api.exceptions.KlabStorageException.class, () -> {
      try (var tx = graph.createTransaction(scope)) { tx.link(first, foreign, link); }
    });
    var counts = journalCounts();
    assertEquals(2L, counts.get("rows"));
    assertEquals(2L, counts.get("deliveries"));
    System.out.printf("COHORT_EVENT_FANOUT changedPairs=2 rows=%d deliveries=%d retainedBytes=%d%n",
        counts.get("rows"), counts.get("deliveries"), counts.get("bytes"));
    var seen = new java.util.HashSet<Long>();
    for (var entry = journal.next(binding); entry != null; entry = journal.next(binding)) {
      long cohort = ((Number) entry.event().data().get("cohortId")).longValue();
      assertEquals("ADDED", entry.event().data().get("operation"));
      assertEquals(41, entry.subject());
      assertEquals(
          "test/91/" + ContextEvent.MEMBERSHIP + "/" + cohort + "/41", entry.event().eventId());
      assertTrue(seen.add(cohort));
      assertTrue(journal.acknowledge(binding, entry.position(), "saw " + cohort));
    }
    assertEquals(java.util.Set.of(10L, 11L), seen);
  }

  @Test
  void pendingPlacementBecomesEligibleOnlyAtItsCommittedStart() throws Exception {
    binding = store.transition(binding, RUNNING, null, null, List.of(ContextEvent.MEMBERSHIP));
    ClassificationPersistenceTest.rows("""
        MATCH (c:Context{id:'test'})
        CREATE (c)-[:HAS_CHILD]->(:Cohort{id:10,geometry:'1'}),
               (:Observation{id:41,ownerContextId:'test',observable:'earth:Storm',`klab.event.pending`:true})
        """, Map.of());
    var graph = new ModeledCessationPersistenceTest.Graph("test");
    var scope = ModeledCessationPersistenceTest.scope("test");
    var cohort = new org.integratedmodelling.common.knowledge.CohortImpl();
    cohort.setId(10);
    var event = new org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl();
    event.setId(41);
    try (var tx = graph.createTransaction(scope)) {
      tx.link(cohort, event, org.integratedmodelling.klab.api.digitaltwin.GraphModel.Relationship.HAS_MEMBER);
      tx.stageStartedEventMemberships(List.of(41L));
      assertFalse(tx.appendContextEvents(92, List.of()));
    }
    assertNull(journal.next(binding));
    ClassificationPersistenceTest.rows("MATCH(o:Observation{id:41}) SET o.`klab.event.pending`=false", Map.of());
    try (var tx = graph.createTransaction(scope)) {
      tx.stageStartedEventMemberships(List.of(41L));
      assertTrue(tx.appendContextEvents(93, List.of()));
      tx.fail(new IllegalStateException("rolled back start"));
    }
    assertNull(journal.next(binding));
    try (var tx = graph.createTransaction(scope)) {
      tx.stageStartedEventMemberships(List.of(41L));
      assertTrue(tx.appendContextEvents(94, List.of()));
    }
    var start = journal.next(binding);
    assertEquals("test/94/" + ContextEvent.MEMBERSHIP + "/10/41", start.event().eventId());
    assertTrue(journal.acknowledge(binding, start.position(), "start"));
    assertNull(journal.next(binding));
  }

  @Test
  void nativePerceptionCoalescesWritesAndSkipsUnchangedReusedAndForeignExtents() throws Exception {
    binding = store.transition(binding, RUNNING, null, null, List.of(ContextEvent.PERCEPTION));
    ClassificationPersistenceTest.rows(
        "CREATE (:Observation{id:41,ownerContextId:'test'})", Map.of());
    var graph = new ModeledCessationPersistenceTest.Graph("test");
    var scope = ModeledCessationPersistenceTest.scope("test");
    var fixture = new PerceivedGeometryPersistenceTest();
    var observer = fixture.observer();
    try (var tx = graph.createTransaction(scope)) {
      tx.perceive(observer, fixture.geometry(0, 10));
      tx.perceive(observer, fixture.geometry(0, 20));
    }
    var first = journal.next(binding);
    assertEquals(ContextEvent.PERCEPTION, first.event().type());
    assertNull(first.event().data().get("previousRevision"));
    assertEquals(List.of("TIME"), first.event().data().get("dimensions"));
    long revision = ((Number) first.event().data().get("revision")).longValue();
    assertTrue(journal.acknowledge(binding, first.position(), "first"));
    try (var tx = graph.createTransaction(scope)) {
      tx.perceive(observer, fixture.geometry(0, 20));
    }
    assertNull(journal.next(binding));
    try (var tx = graph.createTransaction(scope)) {
      tx.perceive(observer, fixture.geometry(0, 30));
      tx.fail(new IllegalStateException("rollback"));
    }
    assertNull(journal.next(binding));
    assertEquals(
        revision,
        ClassificationPersistenceTest.rows(
                "MATCH(o:Observation{id:41}) RETURN o.perceptionRevision AS r", Map.of())
            .getFirst()
            .get("r"));
    ClassificationPersistenceTest.rows(
        "MATCH(o:Observation{id:41}) SET o.ownerContextId='other'", Map.of());
    assertThrows(org.integratedmodelling.klab.api.exceptions.KlabStorageException.class, () -> {
      try (var tx = graph.createTransaction(scope)) { tx.perceive(observer, fixture.geometry(0, 40)); }
    });
    assertNull(journal.next(binding));
  }

  @Test
  void forwardedPhasesRecheckSpaceAndPhaseInstantRegardlessOfTheLocalId() {
    var area = "S2(1,1){proj=EPSG:4326,shape=EPSG:4326 POLYGON ((0 0&comma;0 2&comma;2 0&comma;0 0))}";
    var away = "S2(1,1){proj=EPSG:4326,shape=EPSG:4326 POLYGON ((2 2&comma;2 3&comma;3 2&comma;2 2))}";
    var period = "T0(1){ttype=PHYSICAL,tstart=1000,tend=2000}";
    var data = Map.<String,Object>of("phase","END","modelTime",2000L,"sourceEventId","native/o:42");
    var end = new ContextEvent.Fact(ContextEvent.REGISTERED,42,"earth:Storm",period+area,true,data)
        .fromSource("weather",3);
    assertTrue(AgentPerception.visible(10,"BEHAVIOR",AgentPerception.scale(area),end));
    assertFalse(AgentPerception.visible(42,"BEHAVIOR",AgentPerception.scale(away),end));
    assertFalse(AgentPerception.visible(42,"TASK",AgentPerception.scale(period+area),end));
    assertTrue(AgentPerception.visible(42,"TASK",AgentPerception.scale(
        "T0(1){ttype=PHYSICAL,tstart=2000,tend=3000}"+area),end));
    assertFalse(AgentPerception.visible(42,"BEHAVIOR",null,end));
    assertTrue(AgentPerception.visible(0,"BEHAVIOR",null,end));
  }

  @Test
  void audienceRequiresBothMembershipExtentsAndUsesTheActualBoundaryInstant() {
    var fixture = new PerceivedGeometryPersistenceTest();
    var domain =
        org.integratedmodelling.klab.services.runtime.digitaltwin.AgentPerception.scale(
            fixture.geometry(10, 20));
    var member = fixture.geometry(11, 19).encode();
    var hidden =
        new ContextEvent.Fact(
            ContextEvent.MEMBERSHIP,
            42,
            "test:Tree",
            member,
            false,
            Map.of("memberId", 42, "cohortId", 11),
            fixture.geometry(30, 40).encode());
    assertFalse(
        org.integratedmodelling.klab.services.runtime.digitaltwin.AgentPerception.visible(
            10, "BEHAVIOR", domain, hidden));
    var view =
        new ContextEvent.Fact(ContextEvent.PERCEPTION, 42, "test:Agent", member, false, Map.of());
    assertFalse(
        org.integratedmodelling.klab.services.runtime.digitaltwin.AgentPerception.visible(
            10, "BEHAVIOR", domain, view));
    assertTrue(
        org.integratedmodelling.klab.services.runtime.digitaltwin.AgentPerception.visible(
            42, "BEHAVIOR", domain, view));
    for (long instant : List.of(10L, 20L)) {
      var boundary =
          new ContextEvent.Fact(
              ContextEvent.BOUNDARY,
              42,
              "earth:Storm",
              fixture.geometry(5, 25).encode(),
              false,
              Map.of("instant", instant));
      assertEquals(
          instant == 10,
          org.integratedmodelling.klab.services.runtime.digitaltwin.AgentPerception.visible(
              10, "BEHAVIOR", domain, boundary));
    }
  }

  @Test
  void filtersAndClockSurviveReopen() {
    journal.configure(binding, ContextEvent.COMMITTED, Map.of("subject", 42L), true);
    assertTrue(publish(3, false));
    journal.configure(binding, ContextEvent.COMMITTED, Map.of(), false);
    assertTrue(journal.next(binding).keys().isEmpty());
    assertFalse(publish(4, false));
    var cancelled = journal.next(binding);
    assertTrue(journal.acknowledge(binding, cancelled.position(), "unchanged"));
    assertTrue(journal.advance(5, 100, 200));
    assertFalse(store.events().advance(6, 100, 200));
    var tick = journal.next(binding);
    assertEquals(ContextEvent.ADVANCED, tick.event().type());
    assertEquals(200, journal.frontier());
    store.transition(binding, PAUSED, "unchanged", "test");
    assertFalse(publish(7, false));
  }
}
