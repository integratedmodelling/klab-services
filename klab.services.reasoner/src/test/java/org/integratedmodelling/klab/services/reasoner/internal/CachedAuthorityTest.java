package org.integratedmodelling.klab.services.reasoner.internal;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.integratedmodelling.klab.api.knowledge.Codelist;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.api.services.ConfiguredAuthoritySnapshot;
import org.integratedmodelling.klab.api.services.SnapshottingAuthority;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CachedAuthorityTest {
  @Test void ownedSnapshotRestoresOnlyTheExactConfigurationWithoutLiveConfigure() {
    var provider = org.mockito.Mockito.mock(SnapshottingAuthority.class);
    var request = request();
    var snapshot = new ConfiguredAuthoritySnapshot("fixture", "test.authority", request, new byte[] {1});
    org.mockito.Mockito.when(provider.getUrn()).thenReturn("test.authority");
    org.mockito.Mockito.when(provider.getCachePolicy()).thenReturn(new Authority.CachePolicy("fixture", 0, 0, 0));
    org.mockito.Mockito.when(provider.restoreConfiguration(request, snapshot)).thenReturn("restored");
    var cached = new CachedAuthority(provider, directory, true, true);

    assertThrows(IllegalArgumentException.class,
        () -> cached.configure(request("wv", "TAXA", "bio:Root", 124), snapshot));
    var id = cached.configure(request, snapshot);
    assertNotNull(id);
    cached.releaseConfiguration(id);
    org.mockito.Mockito.verify(provider).restoreConfiguration(request, snapshot);
    org.mockito.Mockito.verify(provider).releaseConfiguration("restored");
    org.mockito.Mockito.verify(provider, org.mockito.Mockito.never()).configure(org.mockito.Mockito.any());
  }

  @Test void restartRegeneratesMissingTemporaryDocumentationBeforeReturningCachedIdentity() throws Exception {
    var provider = new Provider();
    provider.document = directory.resolve("temporary/documentation/taxon.md");
    var first = new CachedAuthority(provider, directory.resolve("cache"), true);
    var firstId = first.configure(request());
    first.resolveIdentity(firstId, "alias");
    first.releaseConfiguration(firstId);
    Files.delete(provider.document);
    Files.delete(provider.document.getParent());

    var restarted = new CachedAuthority(provider, directory.resolve("cache"), true);
    var id = restarted.configure(request());
    var identity = restarted.resolveIdentity(id, "alias", Authority.ResolutionMode.FULL_HIERARCHY);
    assertEquals("A", identity.getId());
    assertEquals("provider documentation", Files.readString(Path.of(identity.getDocumentation().get("text/markdown").toURI())));
    assertEquals(2, provider.lookups, "missing documentation must trigger provider materialization");
    restarted.resolveIdentity(id, "A");
    assertEquals(2, provider.lookups, "restored documentation must keep canonical aliases cacheable");
  }
  @Test void validIdentityWithOptionalDocumentationWarningsStillSurvivesProviderOutage() {
    var firstProvider = new Provider(); firstProvider.warnings = true;
    var first = new CachedAuthority(firstProvider, directory, true);
    var firstId = first.configure(request());
    assertEquals(Notification.Level.Warning, first.resolveIdentity(firstId, "A").getNotifications().getFirst().getLevel());
    first.releaseConfiguration(firstId);
    var unavailable = new Provider(); unavailable.fail = true;
    var restored = new CachedAuthority(unavailable, directory, true);
    var id = restored.configure(request());
    assertEquals("A", restored.resolveIdentity(id, "A").getId());
    assertEquals(0, unavailable.lookups);
  }

  @Test void cachedIdentityWithMissingPubChemGifSurvivesProviderOutage() throws Exception {
    var source = org.mockito.Mockito.mock(Authority.class);
    var request = request();
    org.mockito.Mockito.when(source.getUrn()).thenReturn("klab.authority.pubchem");
    org.mockito.Mockito.when(source.getCachePolicy()).thenReturn(new Authority.CachePolicy("v1", 100, 100, 100));
    org.mockito.Mockito.when(source.configure(request)).thenReturn("transient");
    var gif = directory.resolve("klab.authority.pubchem/documentation/water.gif");
    Files.createDirectories(gif.getParent());
    Files.writeString(gif, "depiction");
    var identity = new CachedAuthority.StoredIdentity("CID:962", "CID_962", "CHEM", null,
        List.of(), List.of(), "Water", "Water", 1, "CHEM:CID_962",
        Map.of("image/gif", gif.toUri().toURL(), "image/png", documentationUrl()));
    org.mockito.Mockito.when(source.resolveIdentity("transient", "CID:962")).thenReturn(identity)
        .thenThrow(new IllegalStateException("provider offline"));
    var first = new CachedAuthority(source, directory.resolve("cache"), Clock.systemUTC(), "implementation");
    var firstId = first.configure(request);
    assertTrue(first.resolveIdentity(firstId, "CID:962").getDocumentation().containsKey("image/gif"));
    first.releaseConfiguration(firstId);
    Files.delete(gif);

    var restarted = new CachedAuthority(source, directory.resolve("cache"), Clock.systemUTC(), "implementation");
    var id = restarted.configure(request);
    var cached = restarted.resolveIdentity(id, "CID:962");
    assertEquals("CID:962", cached.getId());
    assertEquals(Set.of("image/png"), cached.getDocumentation().keySet());
    org.mockito.Mockito.verify(source).resolveIdentity("transient", "CID:962");
  }
  @Test void durableIdentityAndAncestryAreCacheFirstAcrossRestartsAndExpireOnlyWithConfiguration() {
    var clock = new Time();
    var firstProvider = new Provider();
    var first = new CachedAuthority(firstProvider, directory, clock, true);
    var firstId = first.configure(request());
    first.resolveIdentity(firstId, "alias");
    first.resolveIdentity(firstId, "Parent", Authority.ResolutionMode.FULL_HIERARCHY);
    assertEquals(2, firstProvider.lookups);
    first.releaseConfiguration(firstId);

    clock.millis += java.time.Duration.ofDays(3650).toMillis();
    var unavailable = new Provider(); unavailable.fail = true;
    var restarted = new CachedAuthority(unavailable, directory, clock, true);
    var id = restarted.configure(request());
    assertEquals("A", restarted.resolveIdentity(id, "alias", Authority.ResolutionMode.FULL_HIERARCHY).getId());
    assertEquals("Parent", restarted.resolveIdentity(id, "Parent").getId());
    assertEquals(0, unavailable.lookups);
    assertThrows(IllegalStateException.class, () -> restarted.resolveIdentity(id, "unseen"));

    var changed = new CachedAuthority(unavailable, directory, clock, true);
    var changedId = changed.configure(request("wv", "TAXA", "bio:Root", 124));
    assertThrows(IllegalStateException.class, () -> changed.resolveIdentity(changedId, "alias"));
  }
  @TempDir Path directory;

  private static java.net.URL documentationUrl() {
    try { return java.net.URI.create("https://example.org/taxon.md").toURL(); }
    catch (java.net.MalformedURLException e) { throw new AssertionError(e); }
  }

  @Test void distanceForwardsTheTransientBridgeAndIsNeverPersistentlyCached() {
    var source=org.mockito.Mockito.mock(Authority.class);
    var request=request();
    org.mockito.Mockito.when(source.getUrn()).thenReturn("test.authority");
    org.mockito.Mockito.when(source.getCachePolicy()).thenReturn(new Authority.CachePolicy("v1",100,100,100));
    org.mockito.Mockito.when(source.configure(request)).thenReturn("transient");
    org.mockito.Mockito.when(source.semanticDistance("transient","target","candidate"))
        .thenReturn(new Authority.SemanticDistance(Authority.DistanceStatus.COMPATIBLE,1,List.of()))
        .thenReturn(Authority.SemanticDistance.unknown("changed"));
    var wrapper=new CachedAuthority(source,directory,Clock.systemUTC(),"implementation");
    String id=wrapper.configure(request);
    assertEquals(1,wrapper.semanticDistance(id,"target","candidate").distance());
    assertEquals(Authority.DistanceStatus.UNKNOWN,wrapper.semanticDistance(id,"target","candidate").status());
    org.mockito.Mockito.verify(source,org.mockito.Mockito.times(2)).semanticDistance("transient","target","candidate");
    wrapper.releaseConfiguration(id);
    assertThrows(IllegalArgumentException.class,()->wrapper.semanticDistance(id,"target","candidate"));
  }

  @Test void strictSubsumptionForwardsUncachedThroughRootAndViewAndRejectsReleasedBridge() {
    var source=org.mockito.Mockito.mock(Authority.class);
    var view=org.mockito.Mockito.mock(Authority.class);
    var request=request();
    org.mockito.Mockito.when(source.getUrn()).thenReturn("test.authority");
    org.mockito.Mockito.when(source.getCachePolicy()).thenReturn(new Authority.CachePolicy("v1",100,100,100));
    org.mockito.Mockito.when(source.configure(request)).thenReturn("transient");
    org.mockito.Mockito.when(source.subAuthority("CHILD")).thenReturn(view);
    org.mockito.Mockito.when(source.subsumption("transient","target","candidate"))
        .thenReturn(Authority.Subsumption.SUBSUMES).thenReturn(Authority.Subsumption.UNKNOWN);
    org.mockito.Mockito.when(view.subsumption("transient","target","candidate"))
        .thenReturn(Authority.Subsumption.INCOMPATIBLE);
    var wrapper=new CachedAuthority(source,directory,Clock.systemUTC(),"implementation");
    var id=wrapper.configure(request);
    assertEquals(Authority.Subsumption.SUBSUMES,wrapper.subsumption(id,"target","candidate"));
    assertEquals(Authority.Subsumption.UNKNOWN,wrapper.subsumption(id,"target","candidate"));
    var child=wrapper.subAuthority("CHILD");
    assertEquals(Authority.Subsumption.INCOMPATIBLE,child.subsumption(id,"target","candidate"));
    wrapper.releaseConfiguration(id);
    assertThrows(IllegalArgumentException.class,()->wrapper.subsumption(id,"target","candidate"));
    assertThrows(IllegalArgumentException.class,()->child.subsumption(id,"target","candidate"));
  }

  private Authority.ConfigurationRequest request(String worldview, String name, String root, int release) {
    return new Authority.ConfigurationRequest(worldview, name, root,
        Map.of("urn", "test.authority", "release", release));
  }
  private Authority.ConfigurationRequest request() { return request("wv", "TAXA", "bio:Root", 123); }

  private static final class Time extends Clock {
    long millis = 1000;
    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId zone) { return this; }
    @Override public Instant instant() { return Instant.ofEpochMilli(millis); }
    @Override public long millis() { return millis; }
  }
  private static final class Provider implements Authority {
    int configurations, lookups, searches, matches, releases;
    boolean fail, diagnostics, warnings;
    Path document;
    String codelistConfiguration;
    CachePolicy policy = new CachePolicy("1", 10, 10, 10);
    ConfigurationRequest request;
    @Override public String getUrn() { return "test.authority"; }
    @Override public CachePolicy getCachePolicy() { return policy; }
    @Override public String configure(ConfigurationRequest request) { this.request=request; return "session-" + ++configurations; }
    @Override public void releaseConfiguration(String id) { releases++; }
    private Identity identity(String id) {
      if (fail) throw new IllegalStateException("HTTP 429");
      java.net.URL documentation = documentationUrl();
      if (document != null) try {
        Files.createDirectories(document.getParent());
        Files.writeString(document, "provider documentation");
        documentation = document.toUri().toURL();
      } catch (java.io.IOException e) { throw new IllegalStateException(e); }
      var result = new CachedAuthority.StoredIdentity(id.equals("alias") ? "A" : id, "Concept", request.name(),
          request.rootIdentity(), List.of("Parent"), List.of(), "Description", "Label", 1, request.name()+":"+id,
          Map.of("text/markdown", documentation));
      if (!diagnostics && !warnings) return result;
      return new Identity() {
        @Override public String getId() { return result.getId(); }
        @Override public String getConceptName() { return result.getConceptName(); }
        @Override public String getAuthorityName() { return result.getAuthorityName(); }
        @Override public String getBaseIdentity() { return result.getBaseIdentity(); }
        @Override public List<String> getParentIds() { return result.getParentIds(); }
        @Override public List<String> getParentRelationship() { return result.getParentRelationship(); }
        @Override public String getDescription() { return result.getDescription(); }
        @Override public String getLabel() { return result.getLabel(); }
        @Override public float getScore() { return result.getScore(); }
        @Override public String getLocator() { return result.getLocator(); }
        @Override public List<Notification> getNotifications() {
          return List.of(warnings ? Notification.warning("Optional documentation unavailable") : Notification.error("Unavailable"));
        }
      };
    }
    @Override public Set<String> getSemanticBoundaries() { return Set.of("SPECIES"); }
    @Override public Identity resolveIdentity(String config, String id) {
      lookups++;
      var result = identity(id);
      return request.semanticBoundaries().isEmpty() ? result
          : new ClassifiedIdentity(result, Set.of("SPECIES"), HierarchyStatus.DEFERRED);
    }
    @Override public Identity resolveIdentity(String config, String id, ResolutionMode mode) {
      if (mode == ResolutionMode.CONFIGURED) return resolveIdentity(config, id);
      lookups++; return identity(id);
    }
    @Override public List<Identity> search(String query, String sub, String config) { searches++; return List.of(identity("A")); }
    @Override public Identity reconcile(String config, Map<String,String> fields) { matches++; return identity("A"); }
    @Override public Capabilities getCapabilities() { return null; }
    @Override public Map<String,Codelist> getCodelists() { return Map.of(); }
    @Override public Map<String,Codelist> getCodelists(String id) { codelistConfiguration = id; return Map.of(); }
    @Override public Map<String,CodelistDefinition> getCodelistDefinitions(String id) {
      codelistConfiguration = id;
      return Map.of("official", new CodelistDefinition(
          new org.integratedmodelling.klab.api.knowledge.impl.CodelistImpl(), false));
    }
    @Override public Authority subAuthority(String catalog) { return this; }
  }

  @Test void codelistsReceiveProviderConfigurationRatherThanCacheKey() {
    var provider = new Provider();
    var cached = new CachedAuthority(provider, directory);
    String id = cached.configure(request());
    cached.getCodelists(id);
    assertEquals("session-1", provider.codelistConfiguration);
    var definitions = cached.getCodelistDefinitions(id);
    assertFalse(definitions.get("official").acceptsProposals());
    assertEquals("session-1", provider.codelistConfiguration);
    assertFalse(cached.subAuthority("rank").getCodelistDefinitions(id).get("official").acceptsProposals());
    assertThrows(IllegalArgumentException.class, () -> cached.getCodelistDefinitions("unconfigured"));
    assertThrows(IllegalArgumentException.class, () -> cached.getCodelists("unconfigured"));
  }

  @Test void deferredAndFullRecordsPersistSeparatelyAndMappingsIsolateConfigurations() {
    var parameters = new HashMap<String, Object>(request().parameters());
    parameters.put("semanticBoundaries", Map.of("SPECIES", "bio:Species"));
    var request = new Authority.ConfigurationRequest("wv", "TAXA", "bio:Root", parameters);
    var source = new Provider();
    var first = new CachedAuthority(source, directory);
    String id = first.configure(request);
    assertEquals(Authority.HierarchyStatus.DEFERRED, first.resolveIdentity(id, "alias").getHierarchyStatus());
    assertEquals(Set.of("SPECIES"), first.resolveIdentity(id, "A").getSemanticBoundaries());
    assertEquals(1, source.lookups);
    assertEquals(Authority.HierarchyStatus.COMPLETE,
        first.resolveIdentity(id, "A", Authority.ResolutionMode.FULL_HIERARCHY).getHierarchyStatus());
    assertEquals(2, source.lookups);
    var restoredProvider = new Provider();
    var restored = new CachedAuthority(restoredProvider, directory);
    String restoredId = restored.configure(request);
    assertEquals(Authority.HierarchyStatus.DEFERRED, restored.resolveIdentity(restoredId, "A").getHierarchyStatus());
    assertFalse(restored.resolveIdentity(restoredId, "A", Authority.ResolutionMode.FULL_HIERARCHY).getParentIds().isEmpty());
    assertEquals(0, restoredProvider.lookups);
    parameters.put("semanticBoundaries", Map.of("SPECIES", "bio:Other"));
    var changed = new CachedAuthority(new Provider(), directory);
    assertNotEquals(restoredId, changed.configure(new Authority.ConfigurationRequest("wv", "TAXA", "bio:Root", parameters)));
  }

  @Test void persistsIdentitiesSearchAndReconciliationAcrossRestartWithStableBridgeId() {
    var clock = new Time();
    var original = new Provider();
    var first = new CachedAuthority(original, directory, clock);
    String id = first.configure(request());
    assertTrue(id.contains("wv:TAXA:"));
    var identity = first.resolveIdentity(id, "alias");
    first.search("name", "SPECIES", id);
    first.reconcile(id, Map.of("scientificName", "Name", "kingdom", "Plantae"));
    first.releaseConfiguration(id);
    assertThrows(IllegalArgumentException.class, () -> first.resolveIdentity(id, "A"));
    var restored = new Provider();
    var next = new CachedAuthority(restored, directory, clock);
    String restoredId = next.configure(request());
    assertEquals(id, restoredId);
    assertEquals(identity.getId(), next.resolveIdentity(restoredId, "alias").getId());
    assertEquals("A", next.resolveIdentity(restoredId, "A").getId());
    assertEquals(List.of("Parent"), next.resolveIdentity(restoredId, "A").getParentIds());
    assertEquals("bio:Root", next.resolveIdentity(restoredId, "A").getBaseIdentity());
    assertEquals(Map.of("text/markdown", documentationUrl()), next.resolveIdentity(restoredId, "A").getDocumentation());
    assertEquals(identity.getDocumentation(), next.search("name", "SPECIES", restoredId).getFirst().getDocumentation());
    assertEquals(identity.getDocumentation(), next.reconcile(restoredId, Map.of("scientificName", "Name", "kingdom", "Plantae")).getDocumentation());
    assertEquals(1, next.search("name", "SPECIES", restoredId).size());
    assertEquals("A", next.reconcile(restoredId, new LinkedHashMap<>(Map.of("kingdom","Plantae","scientificName","Name"))).getId());
    assertEquals(0, restored.lookups + restored.searches + restored.matches);
    assertEquals(1, restored.configurations);
    assertEquals(1, original.releases);
  }

  @Test void expirationAndOptOutRefetchInsteadOfReusingStaleData() {
    var clock = new Time();
    var provider = new Provider();
    var cached = new CachedAuthority(provider, directory, clock);
    String id = cached.configure(request());
    cached.resolveIdentity(id, "A");
    clock.millis += 10001;
    cached.resolveIdentity(id, "A");
    assertEquals(2, provider.lookups);
    provider.policy = new Authority.CachePolicy("disabled", 0, 0, 0);
    var disabled = new CachedAuthority(provider, directory, clock);
    String disabledId = disabled.configure(request());
    disabled.resolveIdentity(disabledId, "A");
    disabled.resolveIdentity(disabledId, "A");
    assertEquals(4, provider.lookups);
  }

  @Test void immutableIdentitiesDoNotOverflowExpiryAndConcurrentMissesCallProviderOnce() throws Exception {
    var time = new Time();
    var source = new Provider();
    source.policy = new Authority.CachePolicy("immutable",Long.MAX_VALUE,10,10);
    var cache = new CachedAuthority(source,directory,time);
    String id = cache.configure(request());
    try (var threads = java.util.concurrent.Executors.newFixedThreadPool(4)) {
      var futures = new ArrayList<java.util.concurrent.Future<Authority.Identity>>();
      for (int i=0;i<12;i++) futures.add(threads.submit(() -> cache.resolveIdentity(id,"A")));
      for (var future : futures) assertEquals("A",future.get().getId());
    }
    assertEquals(1,source.lookups);
    time.millis += 365L * 86400 * 1000;
    var restarted = new Provider();
    restarted.policy = source.policy;
    var resumed = new CachedAuthority(restarted,directory,time);
    resumed.resolveIdentity(resumed.configure(request()),"A");
    assertEquals(0,restarted.lookups);
  }

  @Test void isolatesWorldviewsBindingsRootsParametersAndProviderPolicyRevisions() {
    var provider = new Provider();
    var initial = new CachedAuthority(provider, directory);
    String original = initial.configure(request());
    initial.resolveIdentity(original, "A");
    for (var request : List.of(request("different", "TAXA", "bio:Root",123),
        request("wv", "OTHER", "bio:Root",123), request("wv", "TAXA", "bio:Other",123),
        request("wv", "TAXA", "bio:Root",124))) {
      var other = new Provider();
      var cached = new CachedAuthority(other, directory);
      String id = cached.configure(request);
      assertNotEquals(original, id);
      cached.resolveIdentity(id, "A");
      assertEquals(1, other.lookups);
    }
    var upgraded = new Provider();
    upgraded.policy = new Authority.CachePolicy("2",10,10,10);
    var cached = new CachedAuthority(upgraded, directory);
    assertNotEquals(original, cached.configure(request()));
  }

  @Test void neverPersistsFailuresOrDiagnosticBearingResults() {
    var provider = new Provider();
    var cached = new CachedAuthority(provider, directory);
    String id = cached.configure(request());
    provider.fail = true;
    assertThrows(IllegalStateException.class, () -> cached.resolveIdentity(id,"A"));
    assertThrows(IllegalStateException.class, () -> cached.resolveIdentity(id,"A"));
    provider.fail = false;
    provider.diagnostics = true;
    cached.resolveIdentity(id,"A");
    cached.resolveIdentity(id,"A");
    assertEquals(4,provider.lookups);
    provider.diagnostics = false;
    cached.resolveIdentity(id,"A");
    cached.resolveIdentity(id,"A");
    assertEquals(5,provider.lookups);
  }

  @Test void corruptionAndUnavailableDiskFallBackToProviderAndMemory() throws Exception {
    var first = new CachedAuthority(new Provider(), directory);
    String id = first.configure(request());
    first.resolveIdentity(id, "A");
    try (var files = Files.walk(directory)) {
      for (var file : files.filter(p -> p.toString().endsWith(".json")).toList()) Files.writeString(file, "broken");
    }
    var source = new Provider();
    var restored = new CachedAuthority(source, directory);
    restored.resolveIdentity(restored.configure(request()), "A");
    assertEquals(1, source.lookups);
    var file = directory.resolve("not-a-directory");
    Files.writeString(file,"occupied");
    var unavailable = new Provider();
    var cached = new CachedAuthority(unavailable,file);
    String live = cached.configure(request());
    cached.resolveIdentity(live,"A");
    cached.resolveIdentity(live,"A");
    assertEquals(1,unavailable.lookups);
  }

  @Test void queryCandidatesDoNotBypassIdentityValidationAndRankViewsAreIsolated() {
    var provider = new Provider();
    var cached = new CachedAuthority(provider,directory);
    String id = cached.configure(request());
    cached.search("name",null,id);
    cached.resolveIdentity(id,"A");
    assertEquals(1,provider.lookups);
    cached.subAuthority("SPECIES").search("name",null,id);
    cached.subAuthority("GENUS").search("name",null,id);
    cached.subAuthority("SPECIES").search("name",null,id);
    assertEquals(3,provider.searches);
  }

  @Test void bindingReloadRetainsDataAndIdenticalDeclarationsReuseTheLiveHandle() {
    var source = new Provider();
    var first = new AuthorityBindings(directory);
    String id = first.configure(request(),source);
    assertEquals(id,first.configure(request(),source));
    assertEquals(1,source.configurations);
    first.get("TAXA").provider().resolveIdentity(id,"A");
    first.clear();
    var restored = new Provider();
    var second = new AuthorityBindings(directory);
    String other = second.configure(request(),restored);
    assertEquals(id,other);
    second.get("TAXA").provider().resolveIdentity(other,"A");
    assertEquals(0,restored.lookups);
  }
}
