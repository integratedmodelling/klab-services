package org.integratedmodelling.klab.services.reasoner.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse;
import org.integratedmodelling.klab.services.reasoner.ReasonerService;
import org.junit.jupiter.api.Test;

class AcceptedAuthoritySearchTest {
  @Test void catalogDiscoveryCanFinishDuringDocumentValidation() throws Exception {
    var state = mock(SemanticEnvironment.class);
    var actor = mock(ReasonerService.class);
    when(state.actor()).thenReturn(actor);
    var factory = AcceptedSemanticObserverScopeTest.factory(new AtomicReference<>(state));
    var host = mock(ReasonerService.class, CALLS_REAL_METHODS);
    var scope = mock(ContextScope.class);
    var metadata = new AuthoritySearchRequest("LAND", "", null, 0, 20, null, true);
    var names = new AuthoritySearchResponse(AuthoritySearchResponse.Status.OK,
        List.of(), 0, -1, List.of(), Map.of("land", "land"), List.of("land.cover"), Map.of());
    when(actor.searchAuthority(metadata, scope)).thenAnswer(call -> {
      assertFalse(Thread.holdsLock(host));
      assertFalse(Thread.holdsLock(state));
      return names;
    });
    try (var runtime = new AcceptedSemanticRuntime(factory);
        var executor = Executors.newSingleThreadExecutor()) {
      var field = ReasonerService.class.getDeclaredField("candidateRuntime");
      field.setAccessible(true);
      field.set(host, runtime);
      assertThrows(IllegalStateException.class, () -> host.searchAuthority(metadata, scope));
      runtime.submit(AcceptedSemanticObserverScopeTest.world());
      assertTrue(runtime.awaitIdle(Duration.ofSeconds(5)));
      // Simulate validatePinned retaining the generation's semantic monitor.
      synchronized (state) {
        var discovery = executor.submit(() -> host.searchAuthority(metadata, scope));
        assertEquals(names, discovery.get(5, TimeUnit.SECONDS));
      }
      verify(scope, never()).getObserver();
      verify(actor).searchAuthority(metadata, scope);
      when(actor.searchAuthority(metadata, null)).thenThrow(new SecurityException("No scope"));
      assertThrows(SecurityException.class, () -> host.searchAuthority(metadata, null));

      var caller = mock(Scope.class);
      for (var search : List.of(
          new AuthoritySearchRequest("LAND", "tree", null, 0, 20),
          new AuthoritySearchRequest("LAND", "", "land.cover", 0, 20, null, true),
          new AuthoritySearchRequest("LAND", "", null, 0, 20, "land", true))) {
        when(actor.searchAuthority(eq(search), any(Scope.class))).thenAnswer(call -> {
          assertFalse(Thread.holdsLock(host));
          assertTrue(Thread.holdsLock(state));
          return names;
        });
        assertEquals(names, host.searchAuthority(search, caller));
      }
    }
  }
}
