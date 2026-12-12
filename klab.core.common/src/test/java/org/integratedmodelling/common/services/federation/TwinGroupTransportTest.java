package org.integratedmodelling.common.services.federation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.*;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy.Account;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinLinkPolicy.Identity;
import org.junit.jupiter.api.Test;

class TwinGroupTransportTest {
  private final ObjectMapper wire=new ObjectMapper();
  private final UUID grant=UUID.randomUUID();
  private final Account reader=new Account("hub","alice");
  private final Account regional=Account.group("hub","REGIONAL");

  @Test void delegatedChecksCarryTheFinalReadersIssuerQualifiedKeysOnlyOnRelease() throws Exception {
    var decision=new Authorization(grant,"downstream","upstream",Permission.HEADERS);
    var plain=DelegatedSources.authorizationBody(decision);
    assertEquals(Set.of("grant","context","sourceContext","permission"),plain.keySet());
    var named=Authorization.release(grant,"downstream","upstream",Permission.RETAIN,
        new Identity(reader.principal(),List.of()));
    var before=wire.writeValueAsBytes(DelegatedSources.authorizationBody(named));
    assertFalse(wire.readTree(before).has("resultGroups"));
    assertEquals(named,wire.readValue(before,Authorization.class));
    var member=Identity.verified(reader.principal(),"hub",List.of("REGIONAL","WATER","REGIONAL"));
    assertEquals(member,Identity.verified(reader.principal(),"hub",List.of("WATER","REGIONAL")));
    var request=Authorization.release(grant,"downstream","upstream",Permission.RETAIN,member);
    var after=wire.writeValueAsBytes(DelegatedSources.authorizationBody(request));
    var received=wire.readValue(after,Authorization.class);
    assertEquals(member,received.recipient());
    assertTrue(received.recipient().matches(regional));
    assertFalse(received.recipient().matches(Account.group("other","REGIONAL")));
    assertFalse(received.recipient().matches(new Account("hub","REGIONAL")));
    assertFalse(wire.readTree(after).toString().contains("REGIONAL"));
    assertThrows(IllegalArgumentException.class,()->new Authorization(grant,"c","a",Permission.RETAIN,null,member.groups()));
    assertThrows(IllegalArgumentException.class,()->new Authorization(grant,"c","a",Permission.RETAIN,reader.principal(),List.of("REGIONAL")));
    assertThrows(IllegalArgumentException.class,()->Authorization.release(grant,"c","a",Permission.VALUES,member));
    System.out.printf("Onward consent payload, account %d bytes, two groups %d bytes%n",before.length,after.length);
  }

  @Test void persistedReaderAndPolicyCanUseEitherShape() throws Exception {
    var source=new TwinComposition.Source("host","context",List.of(),null);
    var selection=new Selection(source,UUID.randomUUID(),UUID.randomUUID(),
        Set.of(Permission.HEADERS,Permission.DERIVE,Permission.RETAIN));
    var named=new Policy(grant,"hub","alice","destination","joint",2000000000000L,selection,
        List.of(),List.of(reader));
    var stored=Utils.Json.asString(named);
    assertFalse(wire.readTree(stored).has("group"));
    assertFalse(wire.readTree(stored).path("publishTo").get(0).has("group"));
    assertEquals(named,wire.readValue(stored,Policy.class));
    var grouped=new Policy(grant,regional,"destination","joint",named.expires(),selection,
        List.of(),List.of(reader,regional));
    var json=Utils.Json.asString(grouped);
    assertFalse(wire.readTree(json).has("subject"));
    assertEquals(grouped,wire.readValue(json,Policy.class));
    assertEquals(regional,grouped.withPublishTo(List.of()).reader());
    assertThrows(IllegalArgumentException.class,()->new Account("hub","alice","REGIONAL"));
    assertThrows(IllegalArgumentException.class,()->Account.group("hub","*"));
  }
}
