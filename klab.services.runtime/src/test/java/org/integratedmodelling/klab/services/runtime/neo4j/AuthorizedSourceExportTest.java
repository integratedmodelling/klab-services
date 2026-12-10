package org.integratedmodelling.klab.services.runtime.neo4j;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.WorldviewCommitment;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;
import org.integratedmodelling.klab.services.scopes.ServiceUserScope;
import org.integratedmodelling.klab.support.graphdb.neo4j.SourceExportProcedures;
import org.junit.jupiter.api.Test;
import org.neo4j.configuration.GraphDatabaseSettings;
import org.neo4j.configuration.connectors.BoltConnector;
import org.neo4j.harness.Neo4jBuilders;

class AuthorizedSourceExportTest {
  @Test void persistedAuthorityAndTypedPagesSurviveSerializationAndRevocation() {
    try (var db = Neo4jBuilders.newInProcessBuilder().withDisabledServer().withConfig(BoltConnector.enabled,false)
        .withConfig(GraphDatabaseSettings.procedure_unrestricted,List.of("klab.federation.*"))
        .withProcedure(SourceExportProcedures.class).build()) {
      var commitment = new WorldviewCommitment(1,"wv",Map.of("project","a".repeat(64)));
      var nativeDb = db.defaultDatabaseService();
      nativeDb.executeTransactionally("""
          CREATE (:Context {id:'source',user:'alice',rights:'*,!bob',worldviewCommitment:$commitment}),
          (:Observation {ownerContextId:'source',id:1,name:'header',storageRevision:'revision'})
          """,Map.of("commitment",Utils.Json.asString(commitment)));
      var graph = new EmbeddedBindingGraph(nativeDb,"source","host");
      var user = mock(UserIdentity.class);
      when(user.getUsername()).thenReturn("bob");
      when(user.getGroups()).thenReturn(Set.of());
      var caller = mock(ServiceUserScope.class);
      when(caller.getUser()).thenReturn(user);
      when(caller.authenticatedIssuer()).thenReturn("hub-a");
      var open = SourceExport.Request.open(new TwinComposition.Source("host","source",List.of(),null));
      assertEquals(SourceExport.Reason.FORBIDDEN,
          assertThrows(SourceExport.Failure.class, () -> graph.exportSource(open,caller)).reason);
      when(user.getUsername()).thenReturn("carol");
      var receipt = graph.exportSource(open,caller);
      assertEquals(commitment.fingerprint(),receipt.grant().worldviewCommitmentFingerprint());
      assertEquals(SourceExport.PROFILE,receipt.profile().name());
      var read = receipt.resume(SourceExport.Operation.SNAPSHOT,receipt.grant().snapshot(),1);
      var page = graph.exportSource(read,caller);
      assertEquals(page,Utils.Json.parseObject(Utils.Json.asString(page),SourceExport.Reply.class));
      assertEquals("revision",page.page().records().getFirst().record().properties().get("storageRevision"));
      assertEquals(1L,page.page().records().getFirst().record().id());
      var shard = new ShardImpl();
      shard.setShardCount(1);
      shard.setShardIndex(0);
      shard.preparePublication(new ShardImpl.Publication("source","revision","write-2",System.currentTimeMillis()+60_000));
      shard.acceptReceipt("test-receipt");
      shard.setStorageRevision("revision-2");
      var publication = new RevisionPublication();
      publication.include("source",1,shard);
      try (var session = graph.driver.session(); var tx = session.beginTransaction()) {
        KnowledgeGraphNeo4j.lockContext(tx,"source");
        publication.publish(tx,"source",() -> false);
        tx.commit();
      }
      var delta = graph.exportSource(receipt.resume(SourceExport.Operation.CHANGES,receipt.grant().changesStart(),64),caller);
      assertEquals(1,delta.page().records().size());
      assertEquals("revision-2",delta.page().records().getFirst().record().properties().get("storageRevision"));
      when(caller.authenticatedIssuer()).thenReturn("hub-b");
      assertEquals(SourceExport.Reason.FORBIDDEN,assertThrows(SourceExport.Failure.class, () -> graph.exportSource(read,caller)).reason);
      when(caller.authenticatedIssuer()).thenReturn("hub-a");
      nativeDb.executeTransactionally("MATCH (c:Context) SET c.rights='alice'");
      assertEquals(SourceExport.Reason.FORBIDDEN,assertThrows(SourceExport.Failure.class, () -> graph.exportSource(read,caller)).reason);
      nativeDb.executeTransactionally("MATCH (c:Context) SET c.rights='carol'");
      assertEquals(SourceExport.Reason.EXPIRED,assertThrows(SourceExport.Failure.class, () -> graph.exportSource(read,caller)).reason);
      nativeDb.executeTransactionally("MATCH (c:Context) SET c.deploymentPending=true");
      assertEquals(SourceExport.Reason.NOT_FOUND,assertThrows(SourceExport.Failure.class, () -> graph.exportSource(open,caller)).reason);
    }
  }
}
