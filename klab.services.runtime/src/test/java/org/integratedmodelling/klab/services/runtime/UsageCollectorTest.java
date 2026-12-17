package org.integratedmodelling.klab.services.runtime;

import static org.integratedmodelling.klab.api.services.runtime.objects.UsageProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.integratedmodelling.common.runtime.ActuatorImpl;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.junit.jupiter.api.Test;

class UsageCollectorTest {
  @Test void logicalDeliveriesCountOnlyAcceptedPartitionsAndRetainNativeSupport() {
    org.integratedmodelling.klab.configuration.ServiceConfiguration.injectInstantiators();
    var collector = new UsageCollector(new Authority(Principal.UNKNOWN,null,null,null,false));
    var resource = mock(Resource.class);
    when(resource.getUrn()).thenReturn("im:test:grid?token=SECRET");
    when(resource.getServiceId()).thenReturn("remote");
    var target = mock(Observation.class,RETURNS_DEEP_STUBS);
    when(target.getId()).thenReturn(41L);
    var support = Geometry.create("S2(3,2){bbox=[0 3 0 2],proj=EPSG:4326}");
    when(target.getGeometry()).thenReturn(support);
    var strategy = Data.ShardingStrategy.trivial(Storage.Type.FLOAT);
    when(target.getContextualizationData().getNativeShardingStrategy()).thenReturn(strategy);
    var plan = new ActuatorImpl();
    var delivery = collector.begin(plan,"remote",support,null);
    delivery.partitions(List.of(new StorageScan.Partition("first",support.encode(),6),
        new StorageScan.Partition("second",support.encode(),6)),List.of(target));
    var scanner = mock(Storage.Scanner.class);
    when(scanner.size()).thenReturn(6L);
    when(scanner.position()).thenReturn(6L);
    for (int i=0;i<2;i++) {
      delivery.resource(resource);
      delivery.accepted(scanner);
    }
    delivery.complete(target,List.of());
    var features = collector.begin(plan,"features",support,null);
    for (int i=0;i<10;i++) features.resource(resource);
    features.complete(target,List.of());
    var result = collector.finish(List.of(target),List.of(target),"bookkeeping");
    assertEquals(2,result.work().size());
    assertEquals(Meter.resourceUse,result.work().getFirst().meter());
    assertEquals("1",result.work().getFirst().quantity());
    assertEquals(Meter.deliveredByte,result.work().getLast().meter());
    assertEquals("48",result.work().getLast().quantity());
    assertEquals(1,result.work().getLast().assets().size());
    assertEquals("remote",result.work().getLast().assets().getFirst().provider());
    assertFalse(result.toString().contains("SECRET"));
    assertTrue(result.gaps().containsAll(List.of("identity","groups","revision")));
    assertEquals(1,result.observations().size());
    assertEquals(List.of(support.encode()),result.geometries());
    assertEquals(support.encode(),StorageScan.parseGeometry(result.geometries().getFirst()).encode());
    assertTrue(new Event(Kind.COMMIT,"1",1,new Twin("https://rt/dt/one",null,null,null,null),
        null,"SUBMISSION",null,result).valid());
  }
}
