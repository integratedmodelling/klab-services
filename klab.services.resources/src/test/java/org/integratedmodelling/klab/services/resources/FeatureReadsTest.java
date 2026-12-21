package org.integratedmodelling.klab.services.resources;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.Resource;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.resources.FeatureProjection;
import org.integratedmodelling.klab.api.services.resources.FeatureProjection.*;
import org.junit.jupiter.api.*;

class FeatureReadsTest {
  private final FeatureReads owner = new FeatureReads();
  private final Resource resource = mock(Resource.class);
  private final ContextScope scope = mock(ContextScope.class, withSettings().extraInterfaces(Bindings.class));
  private final UserIdentity caller = mock(UserIdentity.class);
  private final AtomicInteger loads = new AtomicInteger();
  private final String urn = "local:test:demo:periods";
  private final Request query = new Request(urn,"1", List.of("code"), List.of(),false);
  private String revision = "v1";
  private final Reader reader = new Reader() {
    public String featureRevision(Resource resource, Request request, Scope scope) { return revision; }
    public void readFeatures(Resource resource, Request request, Scope scope, Sink sink) {
      loads.incrementAndGet();
      sink.add("ES", "t1(1){tstart=0,tend=100}", Map.of("code","ES","unused",42));
    }
  };

  @BeforeEach void setup() {
    when(scope.getUser()).thenReturn(caller);
    when(caller.getUsername()).thenReturn("owner");
    when(scope.getId()).thenReturn("context");
    when(scope.getTransactionId()).thenReturn("tx1");
  }

  private FeatureProjection read() { return owner.read(resource,reader,query,scope); }

  @Test void concurrentShardsShareOnlyAnAuthorizedRevision() throws Exception {
    var descriptor = new Request(urn,null,List.of("code"),List.of(),false);
    assertTrue(owner.read(resource,reader,descriptor,scope).features().isEmpty());
    assertEquals(0, loads.get());
    try (var pool = Executors.newFixedThreadPool(4)) {
      var jobs = pool.invokeAll(java.util.Collections.nCopies(4,(Callable<FeatureProjection>)this::read));
      for (var job : jobs) assertSame(read(), job.get());
    }
    assertEquals(Map.of("code","ES"),read().features().getFirst().metadata());
    assertEquals(1, loads.get());
    when(scope.getTransactionId()).thenReturn("tx2");
    read();
    when(caller.getUsername()).thenReturn("other");
    read();
    when(scope.getId()).thenReturn("other");
    read();
    revision = "v2";
    read();
    assertEquals(5, loads.get());
    revision = null;
    read();
    read();
    assertEquals(7, loads.get());
  }

  @Test void boundProjectionMustMatchAndCancellationWins() {
    var binding = (Bindings)scope;
    var bound = read();
    when(binding.boundFeatures(any())).thenReturn(bound);
    revision = null;
    assertSame(bound,read());
    when(resource.getTimestamp()).thenReturn(123L);
    assertNotSame(bound,read());
    when(scope.isInterrupted()).thenReturn(true);
    assertThrows(CancellationException.class,this::read);
    assertEquals(2, loads.get());
  }

  @Test void partialStrictResponseIsNeverCached() {
    var strict = new Request(urn,"1",query.fields(),List.of(),true);
    for (int i = 0; i < 2; i++)
      assertThrows(IllegalArgumentException.class, () -> owner.read(resource,reader,strict,scope));
    assertEquals(2,loads.get());
  }
}
