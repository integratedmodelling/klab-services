package org.integratedmodelling.klab.services.reasoner.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.integratedmodelling.klab.api.identities.UserIdentity;
import org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl;
import org.integratedmodelling.klab.api.scope.ServiceScope;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.junit.jupiter.api.Test;

class AuthorityBootstrapTest {
  @Test void persistentConfigurationIgnoresMapIterationOrderAndRetainsTypedInputs() throws Exception {
    var first = new LinkedHashMap<String, Object>();
    first.put("urn", "klab.authority.test"); first.put("endpoint", "catalog");
    var second = new LinkedHashMap<String, Object>();
    second.put("endpoint", "catalog"); second.put("urn", "klab.authority.test");
    var a = new org.integratedmodelling.klab.api.services.Authority.ConfigurationRequest(
        "world", "AREA", "test:Region", first);
    var b = new org.integratedmodelling.klab.api.services.Authority.ConfigurationRequest(
        "world", "AREA", "test:Region", second);
    var digest = AuthorityBootstrap.configurationDigest(List.of(a, "plan", "owner"));
    assertEquals(digest, AuthorityBootstrap.configurationDigest(List.of(b, "plan", "owner")));
    assertNotEquals(digest, AuthorityBootstrap.configurationDigest(List.of(b, "other", "owner")));
    assertNotEquals(digest, AuthorityBootstrap.configurationDigest(List.of(b, "plan", "other")));
    second.put("endpoint", "another catalog");
    var changed = new org.integratedmodelling.klab.api.services.Authority.ConfigurationRequest(
        "world", "AREA", "test:Region", second);
    assertNotEquals(digest, AuthorityBootstrap.configurationDigest(List.of(changed, "plan", "owner")));
  }
  private final AtomicReference<String> revision=new AtomicReference<>("provider-1");
  private final AtomicReference<String> ownerName=new AtomicReference<>("owner");
  private final AtomicInteger calls=new AtomicInteger();
  private final ServiceScope scope=mock(ServiceScope.class);
  private final CapturedAuthorityCatalog catalog=mock(CapturedAuthorityCatalog.class);
  AuthorityBootstrapTest() {
    var identity=mock(UserIdentity.class);when(identity.getUsername()).thenAnswer(i->ownerName.get());
    when(identity.getId()).thenReturn("owner-id");when(identity.getGroups()).thenReturn(List.of());
    when(scope.getIdentity()).thenReturn(identity);
    when(catalog.supports(any())).thenReturn(true);
  }
  private WorldviewImpl source(String text) {
    var document=new KimOntologyImpl();document.setUrn("w");document.setSourceCode(text);
    var world=new WorldviewImpl();world.setUrn("w");world.getOntologies().add(document);
    world.getAuthorityBindings().add(new org.integratedmodelling.klab.api.knowledge.Worldview.AuthorityBinding(
        "TAXA","w:Identity","w",0,1,"hash",new org.integratedmodelling.klab.api.services.runtime.extension.Extensions.AuthorityDescriptor(
            "klab.authority.taxa",org.integratedmodelling.klab.api.data.Version.create("1.0.0"),true,true,List.of(),List.of()),
        "klab.authority.taxa",org.integratedmodelling.klab.api.data.Version.create("1.0.0-SNAPSHOT"),null));
    return world;
  }
  private AuthorityBootstrap bootstrap(AuthorityBootstrap.Producer producer) {
    return new AuthorityBootstrap((w,s)->new AuthorityBootstrap.Plan(List.of(),new ResourceSet(),revision.get()),producer);
  }

  @Test void latestReleaseRequiresPublicExtendedReleaseMetadata() throws Exception {
    var mapper = org.integratedmodelling.common.data.jackson.JacksonConfiguration.newObjectMapper();
    var release = """
        {"key":317037,"sourceKey":3,"origin":"xrelease","deleted":false,"private":false}
        """;
    assertEquals(317037, LatestTaxaRelease.datasetKey(mapper.readTree(release)));
    for (var invalid : List.of(release.replace("xrelease", "release"), release.replace("317037", "0"),
        release.replace("\"deleted\":false", "\"deleted\":true"),
        release.replace("\"private\":false", "\"private\":true"))) {
      assertThrows(IllegalStateException.class, () -> LatestTaxaRelease.datasetKey(mapper.readTree(invalid)));
    }
  }

  @Test void latestReleaseUsesOneLookupPerReloadAndSeparatesProviderProofs() throws Exception {
    var upstream = new AtomicInteger(317037);
    var lookups = new AtomicInteger();
    var releases = new LatestTaxaRelease(() -> { lookups.incrementAndGet(); return upstream.get(); });
    var source = source("saved TAXA declaration");
    var declaration = new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl();
    declaration.setUrn("Identity");
    declaration.setNamespace("w");
    declaration.setAuthorityRequired("TAXA");
    declaration.setAuthorityParameters(Map.of("urn", "klab.authority.taxa", "datasetKey", 312578));
    source.getOntologies().getFirst().getStatements().add(declaration);

    var pinned = BeanIngestionPreflight.snapshot(source);
    String pinnedKey = AuthorityBootstrap.key(pinned, scope);
    releases.pin(pinned, true, true);
    assertEquals(0, lookups.get());
    assertEquals(pinnedKey, AuthorityBootstrap.key(pinned, scope));

    declaration.setAuthorityParameters(Map.of("urn", "klab.authority.taxa", "datasetKey", "latest"));
    var bootstrap = bootstrap((w,s,p,c) -> { calls.incrementAndGet(); return catalog; });
    var startup = BeanIngestionPreflight.snapshot(source);
    releases.pin(startup, false, true);
    assertEquals(317037, startup.allConceptStatements().getFirst().getAuthorityParameters().get("datasetKey"));
    String startupKey = AuthorityBootstrap.key(startup, scope);
    bootstrap.prepare(startup, scope, startupKey, () -> false);

    upstream.set(317777);
    var ordinaryRefresh = BeanIngestionPreflight.snapshot(source);
    releases.pin(ordinaryRefresh, false, false);
    assertEquals(startupKey, AuthorityBootstrap.key(ordinaryRefresh, scope));
    bootstrap.prepare(ordinaryRefresh, scope, startupKey, () -> false);
    assertEquals(1, lookups.get());
    assertEquals(1, calls.get());

    var explicitReload = BeanIngestionPreflight.snapshot(source);
    releases.pin(explicitReload, true, false);
    assertEquals(317777, explicitReload.allConceptStatements().getFirst().getAuthorityParameters().get("datasetKey"));
    assertEquals("latest", declaration.getAuthorityParameters().get("datasetKey"));
    String reloadKey = AuthorityBootstrap.key(explicitReload, scope);
    assertNotEquals(startupKey, reloadKey);
    assertNotEquals(AuthorityBootstrap.providerInput(startup, scope), AuthorityBootstrap.providerInput(explicitReload, scope));
    bootstrap.prepare(explicitReload, scope, reloadKey, () -> false);
    assertEquals(2, lookups.get());
    assertEquals(2, calls.get());
  }

  @Test void cachedBindingRejectionReachesCandidateDiagnosticsAtItsDeclaration() throws Exception {
    String clause = "requires authority TAXA";
    String text = "ontology w\n\nabstract identity Identity /* requires authority TAXA */\n  " + clause + ";";
    var source = source(text);
    ((KimOntologyImpl) source.getOntologies().getFirst()).setProjectName("imod");
    var binding = source.getAuthorityBindings().getFirst();
    source.getAuthorityBindings().set(0, new org.integratedmodelling.klab.api.knowledge.Worldview.AuthorityBinding(
        binding.localId(), binding.rootIdentity(), binding.sourceOntology(), 12, text.length() - 12,
        org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest.sourceHash(text),
        binding.provider(), binding.componentUrn(), binding.componentVersion(), binding.reasonerUrl()));
    var bootstrap = bootstrap((w,s,p,c) -> {
      calls.incrementAndGet();
      throw new AuthorityBindings.Rejected("TAXA", "Dataset was deleted. Fix: Set datasetKey", null);
    });
    try (var coordinator = new CandidatePublicationCoordinator<org.integratedmodelling.klab.api.knowledge.Worldview,
        SemanticEnvironment>((input, cancellation) -> {
          var candidate = input.payload();
          bootstrap.prepare(candidate, scope, AuthorityBootstrap.key(candidate, scope), cancellation);
          throw new AssertionError("Rejected configuration was accepted");
        }, input -> true)) {
      var input = new CandidatePublicationCoordinator.Input<org.integratedmodelling.klab.api.knowledge.Worldview>(
          SemanticEnvironmentFactory.sources(source), SemanticEnvironmentFactory.sourceOrder(source), "deps", "config",
          source, CandidatePublicationCoordinator.BeanStatus.VALID, List.of());
      for (int attempt = 0; attempt < 2; attempt++) {
        coordinator.submit(input);
        assertTrue(coordinator.awaitIdle(java.time.Duration.ofSeconds(5)));
        var status = coordinator.status();
        assertEquals(CandidatePublicationCoordinator.LogicalStatus.INVALID, status.logicalStatus());
        var diagnostic = status.sourceDiagnostics().getFirst();
        assertTrue(diagnostic.belongsTo(source.getOntologies().getFirst()));
        assertEquals(text.lastIndexOf(clause), diagnostic.offset());
        assertEquals(clause.length(), diagnostic.length());
        assertEquals("Dataset was deleted. Fix: Set datasetKey", diagnostic.message());
        var request = org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest
            .of(source.getOntologies().getFirst(), "initial-load");
        var response = AcceptedSemanticRuntime.unavailableValidation(request,
            org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationResponse.forRequest(request), status);
        assertEquals(text.lastIndexOf(clause),
            response.getNotifications().getFirst().getLexicalContext().getOffsetInDocument());
      }
    }
    assertEquals(1, calls.get());
  }
  @Test void unchangedSuccessfulInputDoesNotRepeatProducerOperations() throws Exception {
    var bootstrap=bootstrap((w,s,p,c)->{calls.incrementAndGet();return catalog;});var source=source("first");var key=AuthorityBootstrap.key(source,scope);
    for(int i=0;i<5;i++) assertSame(catalog,bootstrap.prepare(source,scope,key,()->false));
    assertEquals(1,calls.get());
  }
  @Test void retryingFailuresKeepsSuccessfulProviderCaptures() throws Exception {
    var bootstrap = bootstrap((w,s,p,c) -> {
      calls.incrementAndGet();
      if ("bad".equals(w.getOntologies().getFirst().getSourceCode())) throw new IllegalStateException();
      return catalog;
    });
    var good = source("good");
    bootstrap.prepare(good, scope, AuthorityBootstrap.key(good, scope), () -> false);
    // A changed provider request forces an independent attempt, which fails.
    var bad = source("bad");
    var root = new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl();
    root.setUrn("Root"); root.setNamespace("w"); root.setAuthorityRequired("OTHER");
    root.getAuthorityParameters().put("urn", "test.authority");
    bad.getOntologies().getFirst().getStatements().add(root);
    assertThrows(Exception.class, () -> bootstrap.prepare(bad, scope, AuthorityBootstrap.key(bad, scope), () -> false));
    bootstrap.retryFailures();
    assertSame(catalog, bootstrap.prepare(good, scope, AuthorityBootstrap.key(good, scope), () -> false));
    assertEquals(2, calls.get());
    assertThrows(Exception.class, () -> bootstrap.prepare(bad, scope, AuthorityBootstrap.key(bad, scope), () -> false));
    assertEquals(3, calls.get());
  }
  @Test void failedConfigurationIsNotRepeatedByPollingOrLeakedInDiagnostic() {
    var bootstrap=bootstrap((w,s,p,c)->{calls.incrementAndGet();throw new IllegalStateException("private parameters secret");});
    var source=source("first");var key=AuthorityBootstrap.key(source,scope);
    for(int i=0;i<4;i++) {
      var failure=assertThrows(IllegalStateException.class,()->bootstrap.prepare(source,scope,key,()->false));
      assertFalse(failure.getMessage().contains("secret"));
    }
    assertEquals(1,calls.get());
  }
  @Test void unrelatedSourceChangesReuseSuccessfulProviderCapture() throws Exception {
    var bootstrap=bootstrap((w,s,p,c)->{calls.incrementAndGet();return catalog;});
    for(String text:List.of("first","second")) {var source=source(text);bootstrap.prepare(source,scope,AuthorityBootstrap.key(source,scope),()->false);}
    assertEquals(1,calls.get());
  }
  @Test void newAuthorityIdentityAndChangedConfigurationRequireFreshCapture() throws Exception {
    var bootstrap=bootstrap((w,s,p,c)->{calls.incrementAndGet();return catalog;});
    var world=source("first");
    var root=new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl();
    root.setUrn("Identity");root.setNamespace("w");root.setAuthorityRequired("TAXA");
    root.getAuthorityParameters().put("urn","klab.authority.taxa");
    world.getOntologies().getFirst().getStatements().add(root);
    bootstrap.prepare(world,scope,AuthorityBootstrap.key(world,scope),()->false);
    // A new unrelated document changes the compilation manifest, not the provider inputs.
    var unrelated=new KimOntologyImpl();unrelated.setUrn("unrelated");unrelated.setSourceCode("unrelated");
    world.getOntologies().add(unrelated);
    bootstrap.prepare(world,scope,AuthorityBootstrap.key(world,scope),()->false);
    assertEquals(1,calls.get());
    var identity=new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl();
    identity.setAuthority("TAXA");identity.setAuthorityTerm("new-code");root.setDeclaredParent(identity);
    ((KimOntologyImpl)world.getOntologies().getFirst()).setSourceCode("new identity");
    bootstrap.prepare(world,scope,AuthorityBootstrap.key(world,scope),()->false);
    assertEquals(2,calls.get());
    root.getAuthorityParameters().put("datasetKey",123);
    ((KimOntologyImpl)world.getOntologies().getFirst()).setSourceCode("new configuration");
    bootstrap.prepare(world,scope,AuthorityBootstrap.key(world,scope),()->false);
    assertEquals(3,calls.get());
  }
  @Test void failuresStillRetryAfterSourceChangesAndExpiredResponsesAreNotReused() throws Exception {
    var bootstrap=bootstrap((w,s,p,c)->{if(calls.incrementAndGet()==1)throw new IllegalStateException();return catalog;});
    var first=source("first");
    assertThrows(IllegalStateException.class,()->bootstrap.prepare(first,scope,AuthorityBootstrap.key(first,scope),()->false));
    var second=source("second");bootstrap.prepare(second,scope,AuthorityBootstrap.key(second,scope),()->false);
    when(catalog.hasExpiredResponses()).thenReturn(true);
    var third=source("third");bootstrap.prepare(third,scope,AuthorityBootstrap.key(third,scope),()->false);
    assertEquals(3,calls.get());
  }
  @Test void changedDescriptorRevisionInvalidatesSuccessfulReuse() throws Exception {
    var bootstrap=bootstrap((w,s,p,c)->{calls.incrementAndGet();return catalog;});var source=source("first");var key=AuthorityBootstrap.key(source,scope);
    bootstrap.prepare(source,scope,key,()->false);revision.set("changed-artifact-or-rights");
    assertThrows(IllegalStateException.class,()->bootstrap.prepare(source,scope,key,()->false));assertEquals(1,calls.get());
    source.getMetadata().put("authority.catalog.revision","changed-artifact-or-rights");
    bootstrap.prepare(source,scope,AuthorityBootstrap.key(source,scope),()->false);assertEquals(2,calls.get());
  }
  @Test void ownerChangeDuringRealConfigurationCannotPublishOrReuseCapture() {
    var bootstrap=bootstrap((w,s,p,c)->{calls.incrementAndGet();ownerName.set("different-owner");return catalog;});
    var source=source("first");var key=AuthorityBootstrap.key(source,scope);
    assertThrows(IllegalStateException.class,()->bootstrap.prepare(source,scope,key,()->false));assertEquals(1,calls.get());
  }
  @Test void providerChangeDuringConfigurationCannotPublishCapture() {
    var bootstrap=bootstrap((w,s,p,c)->{revision.set("changed-during-produce");return catalog;});
    var source=source("first");assertThrows(IllegalStateException.class,()->bootstrap.prepare(source,scope,AuthorityBootstrap.key(source,scope),()->false));
  }
  @Test void supersededCaptureDoesNotBecomeReusableSuccess() {
    var cancelled=new AtomicBoolean();var bootstrap=bootstrap((w,s,p,c)->{calls.incrementAndGet();cancelled.set(true);return catalog;});
    var source=source("first");var key=AuthorityBootstrap.key(source,scope);
    assertThrows(CancellationException.class,()->bootstrap.prepare(source,scope,key,cancelled::get));
    cancelled.set(false);assertThrows(CancellationException.class,()->bootstrap.prepare(source,scope,key,cancelled::get));
    assertEquals(2,calls.get());
  }
  @Test void explicitInvalidationAllowsOneFreshAttempt() {
    var bootstrap=bootstrap((w,s,p,c)->{calls.incrementAndGet();throw new IllegalStateException("denied");});var source=source("first");var key=AuthorityBootstrap.key(source,scope);
    assertThrows(Exception.class,()->bootstrap.prepare(source,scope,key,()->false));bootstrap.invalidate();
    assertThrows(Exception.class,()->bootstrap.prepare(source,scope,key,()->false));assertEquals(2,calls.get());
  }
  @Test void missingSuccessfulConfiguredProofCannotBeMemoizedAsAcceptedCapture() {
    when(catalog.supports(any())).thenReturn(false);
    var bootstrap=bootstrap((w,s,p,c)->catalog);var source=source("first");
    assertThrows(IllegalStateException.class,()->bootstrap.prepare(source,scope,AuthorityBootstrap.key(source,scope),()->false));
  }
  @Test void invalidationNeverWaitsOnPendingProviderAndDiscardsItsResult() throws Exception {
    var entered=new CountDownLatch(1);var finish=new CountDownLatch(1);
    var bootstrap=bootstrap((w,s,p,c)->{entered.countDown();assertTrue(finish.await(5,TimeUnit.SECONDS));return catalog;});
    var source=source("first");var key=AuthorityBootstrap.key(source,scope);
    try(var executor=Executors.newSingleThreadExecutor()) {
      var pending=executor.submit(()->bootstrap.prepare(source,scope,key,()->false));assertTrue(entered.await(5,TimeUnit.SECONDS));
      assertTimeoutPreemptively(java.time.Duration.ofSeconds(1),bootstrap::invalidate);finish.countDown();
      var failure=assertThrows(ExecutionException.class,()->pending.get(5,TimeUnit.SECONDS));assertInstanceOf(CancellationException.class,failure.getCause());
    }
  }
  @Test void invalidationDuringSuccessCacheInsertionForcesFreshProducer() throws Exception {
    invalidationDuringCacheInsertion(false);
  }
  @Test void invalidationDuringFailureCacheInsertionForcesFreshProducer() throws Exception {
    invalidationDuringCacheInsertion(true);
  }
  private void invalidationDuringCacheInsertion(boolean failFirst) throws Exception {
    var entered=new CountDownLatch(1);var finish=new CountDownLatch(1);var firstPut=new AtomicBoolean(true);
    var bootstrap=bootstrap((w,s,p,c)->{
      int call=calls.incrementAndGet();
      if(failFirst && call==1) throw new IllegalStateException("private failed configuration");
      return catalog;
    });
    // Deterministically pause after the producer's epoch check, before the map insertion.
    var field=AuthorityBootstrap.class.getDeclaredField("outcomes");field.setAccessible(true);
    field.set(bootstrap,new ConcurrentHashMap<String,Object>() {
      @Override public Object put(String key,Object value) {
        if(firstPut.getAndSet(false)) {
          entered.countDown();
          try {assertTrue(finish.await(5,TimeUnit.SECONDS));}
          catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw new AssertionError(interrupted);}
        }
        return super.put(key,value);
      }
    });
    var source=source("first");var key=AuthorityBootstrap.key(source,scope);
    try(var executor=Executors.newSingleThreadExecutor()) {
      var pending=executor.submit(()->bootstrap.prepare(source,scope,key,()->false));
      assertTrue(entered.await(5,TimeUnit.SECONDS));
      assertTimeoutPreemptively(java.time.Duration.ofSeconds(1),bootstrap::invalidate);
      finish.countDown();
      var stale=assertThrows(ExecutionException.class,()->pending.get(5,TimeUnit.SECONDS));
      assertInstanceOf(CancellationException.class,stale.getCause());
      assertSame(catalog,bootstrap.prepare(source,scope,key,()->false));
      assertSame(catalog,bootstrap.prepare(source,scope,key,()->false));
      assertEquals(2,calls.get(),"explicit invalidation must discard both obsolete successes and failures");
    } finally {finish.countDown();}
  }
}
