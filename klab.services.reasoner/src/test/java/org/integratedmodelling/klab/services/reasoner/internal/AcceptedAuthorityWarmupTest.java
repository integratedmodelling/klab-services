package org.integratedmodelling.klab.services.reasoner.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.services.reasoner.ReasonerService;
import org.junit.jupiter.api.Test;

class AcceptedAuthorityWarmupTest {
  private static void set(ReasonerService actor, String name, Object value) throws Exception {
    var field = ReasonerService.class.getDeclaredField(name);
    field.setAccessible(true);
    field.set(actor, value);
  }

  @Test void statusRetainsAuthorizationAndNeedsNoRepositoryOrOntologyScan() throws Exception {
    var actor = mock(ReasonerService.class, CALLS_REAL_METHODS);
    var scope = mock(Scope.class);
    var world = mock(Worldview.class);
    var definition = mock(Worldview.AuthorityBinding.class);
    var captured = mock(CapturedAuthorityCatalog.class);
    var bindings = mock(AuthorityBindings.class);
    var provider = mock(Authority.class);
    var request = new Authority.ConfigurationRequest("imod", "LAND", "land:LandCover",
        Map.of("urn", "klab.authority.land", "repository", "https://example.org/codelists.git"));
    set(actor, "semanticOnly", true);
    set(actor, "worldview", world);
    set(actor, "capturedAuthorities", captured);
    set(actor, "authorityBindings", bindings);
    when(definition.localId()).thenReturn("LAND");
    when(world.getAuthorityBindings()).thenReturn(List.of(definition));
    when(bindings.get("LAND")).thenReturn(new AuthorityBindings.Binding(request, provider, "admitted"));
    assertThrows(SecurityException.class, () -> actor.previewAuthority("LAND", "audit-status", "{}", true, scope));
    verifyNoInteractions(provider);
    when(captured.authorized(definition, scope)).thenReturn(true);
    when(provider.preview("admitted", "audit-status", "{}", actor, null)).thenReturn("progress");
    assertEquals("progress", actor.previewAuthority("LAND", "audit-status", "{}", true, scope));
    verify(world, never()).allConceptStatements();
    assertThrows(IllegalStateException.class, () -> actor.previewAuthority("LAND", "audit", "{}", false, scope));
  }

  @Test @org.junit.jupiter.api.parallel.ResourceLock(org.junit.jupiter.api.parallel.Resources.SYSTEM_PROPERTIES)
  void disabledWarmupNeverReportsAQueuedTask() throws Exception {
    var actor = mock(ReasonerService.class, CALLS_REAL_METHODS);
    set(actor, "semanticOnly", true);
    set(actor, "previewWarmups", new LinkedHashMap<>());
    var key = "klab.reasoner.warmAuthorityPreviews";
    var before = System.setProperty(key, "false");
    try {
      assertFalse(actor.tryRegisterAuthorityPreviewWarmup("LAND", stop -> true));
      System.setProperty(key, "true");
      assertTrue(actor.tryRegisterAuthorityPreviewWarmup("LAND", stop -> true));
    } finally {
      if (before == null) System.clearProperty(key);
      else System.setProperty(key, before);
    }
  }

  @Test void onlyOperationalWorkGetsThePinAndForegroundLeasesPreemptBetweenCells() throws Exception {
    var state = mock(SemanticEnvironment.class);
    var actor = mock(ReasonerService.class, CALLS_REAL_METHODS);
    set(actor, "semanticOnly", true);
    set(actor, "knowledgeReady", true);
    set(actor, "consistent", new AtomicBoolean(true));
    set(actor, "previewWarmups", new LinkedHashMap<>());
    var validation = new SemanticValidationState();
    validation.settle(1, true);
    set(actor, "semanticValidationState", validation);
    when(state.actor()).thenReturn(actor);
    var factory = AcceptedSemanticObserverScopeTest.factory(new AtomicReference<>(state));
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var signal = new AtomicReference<BooleanSupplier>();
    var thread = new AtomicReference<Thread>();
    var pins = new CopyOnWriteArrayList<String>();
    var order = new CopyOnWriteArrayList<String>();
    actor.registerAuthorityPreviewWarmup("LAND", stop -> {
      order.add("LAND");
      pins.add(actor.authorityPreviewFingerprint("provider"));
      if (thread.compareAndSet(null, Thread.currentThread())) {
        signal.set(stop);
        started.countDown();
        try { release.await(10, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
        return false;
      }
      finished.countDown();
      return true;
    });
    actor.registerAuthorityPreviewWarmup("broken", stop -> {
      order.add("broken");
      throw new IllegalStateException("Optional work failed");
    });
    actor.registerAuthorityPreviewWarmup("ECOSYSTEM", stop -> order.add("ECOSYSTEM"));
    actor.sealSemanticContent("semantic-content-v2:" + "a".repeat(64), ignored -> "warm");
    try (var runtime = new AcceptedSemanticRuntime(factory)) {
      runtime.submit(AcceptedSemanticObserverScopeTest.world());
      assertTrue(runtime.awaitIdle(Duration.ofSeconds(5)));
      assertTrue(order.isEmpty());
      var generation = runtime.status().acceptedGeneration();
      runtime.warmAuthorityPreviews(generation);
      try {
        assertTrue(started.await(5, TimeUnit.SECONDS));
        assertEquals(Thread.MIN_PRIORITY, thread.get().getPriority());
        assertTrue(thread.get().isDaemon());
        // A foreground request can lease and enter the same generation while warming is paused.
        try (var lease = runtime.lease()) {
          synchronized (lease.state()) {
            assertSame(actor, lease.state().actor());
            assertTrue(signal.get().getAsBoolean());
            assertNull(actor.authorityPreviewFingerprint("provider"));
            runtime.warmAuthorityPreviews(generation);
          }
        }
      } finally {
        release.countDown();
      }
      assertTrue(finished.await(5, TimeUnit.SECONDS));
      assertTrue(thread.get().join(Duration.ofSeconds(3)));
      runtime.warmAuthorityPreviews(generation);
      assertEquals(List.of("LAND", "broken", "ECOSYSTEM", "LAND"), order);
      assertEquals(List.of("warm", "warm"), pins);
      assertNull(actor.authorityPreviewFingerprint("provider"));
      verify(actor, times(4)).warmAuthorityPreviews(any());
    }
  }
}
