package org.integratedmodelling.klab.services.reasoner.internal;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.jar.*;
import com.fasterxml.jackson.databind.*;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.services.Authority;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class CapturedAuthorityCatalogTest {
  @Test void knownCodesDoNotBootProvidersAndNewAnswersExtendTheFrozenAncestryCache() throws Exception {
    var fixture = fixture(); response(fixture, "", "1", Long.MAX_VALUE);
    var catalog = captured(fixture);
    var state = Files.createDirectories(directory.resolve("refresh"));
    var lazy = catalog.provider(fixture.binding(), request(), state, () -> true);
    var wrapper = new CachedAuthority(lazy, state.resolve("authority-cache"), true);
    var id = wrapper.configure(request());
    String previous = System.getProperty("klab.test.authority.failConstruction");
    try {
      System.setProperty("klab.test.authority.failConstruction", "true");
      assertEquals("1", wrapper.resolveIdentity(id, "1").getId());
    } finally {
      if (previous == null) System.clearProperty("klab.test.authority.failConstruction");
      else System.setProperty("klab.test.authority.failConstruction", previous);
    }
    assertEquals("new", wrapper.resolveIdentity(id, "new").getId());
    var extended = catalog.refreshed(state);
    wrapper.releaseConfiguration(id);
    var offline = extended.provider(fixture.binding(), request(), directory.resolve("offline"));
    var offlineId = offline.configure(AuthorityBindings.providerRequest(request()));
    assertEquals("new", offline.resolveIdentity(offlineId, "new", Authority.ResolutionMode.FULL_HIERARCHY).getId());
    offline.releaseConfiguration(offlineId);
  }
  @Test void persistentCatalogRestartsWithoutProviderConfigurationAndRejectsUnseenLegacyCodes() throws Exception {
    var fixture = fixture();
    response(fixture, "", "1", Long.MAX_VALUE);
    var original = captured(fixture);
    var root = directory.resolve("persistent");
    var store = new PersistentAuthorityStore(root, "configuration", "a".repeat(64));
    store.save(original);
    // No dependency on the old staging directory or a live provider instance.
    SemanticEnvironment.removeAssetsAfterFailure(fixture.data(), null);
    var restarted = new PersistentAuthorityStore(root, "configuration", "a".repeat(64)).exact();
    assertNotNull(restarted);
    assertEquals(original.revision(), restarted.revision());
    var provider = restarted.provider(fixture.binding(), request(), directory.resolve("restored"));
    var id = provider.configure(AuthorityBindings.providerRequest(request()));
    assertEquals("1", provider.resolveIdentity(id, "1").getId());
    assertThrows(UnsupportedOperationException.class, () -> provider.resolveIdentity(id, "unseen"));
    assertNull(new PersistentAuthorityStore(root, "changed-configuration", "a".repeat(64)).exact());
    var nextInput = new PersistentAuthorityStore(root, "configuration", "b".repeat(64));
    assertNull(nextInput.exact());
    assertNotNull(nextInput.previous());
    var partial = new PersistentAuthorityStore(root, "partial-configuration", "c".repeat(64));
    partial.savePartial(original);
    assertNull(partial.exact(), "A partially materialized input must still retry unseen codes");
    assertNotNull(partial.previous(), "Configured providers and successful codes survive a failed batch");
    provider.releaseConfiguration(id);
    Files.writeString(root.resolve("catalogs/configuration/" + "a".repeat(64) + "/catalog.json"), "broken");
    assertNull(store.exact());
  }

  @Test void persistedIdentityReplaysWithoutItsOptionalPubChemGif() throws Exception {
    var fixture = fixture();
    response(fixture, "", "1", Long.MAX_VALUE);
    response(fixture, "", "2", Long.MAX_VALUE);
    byte[] depiction = "depiction".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(depiction));
    var gifFile = directory.resolve("klab.authority.pubchem/documentation").resolve(hash + ".gif");
    var gif = gifFile.toUri().toString();
    var markdown = directory.resolve("klab.authority.taxa/documentation/absent.md").toUri().toString();
    var state = Files.createDirectories(fixture.data().resolve("captured-authority-state"));
    var manifest = json.createArrayNode();
    for (var uri : List.of(gif, markdown)) {
      manifest.addObject().put("originalUri", uri).put("missingAtCapture", true);
    }
    Files.write(state.resolve("documentation-materialization.json"), json.writeValueAsBytes(manifest));
    addDocumentation(fixture, "1", "image/gif", gif);
    addDocumentation(fixture, "1", "image/png", "https://example.org/water.png");
    addDocumentation(fixture, "2", "text/markdown", markdown);
    var store = new PersistentAuthorityStore(directory.resolve("persistent"), "configuration", "a".repeat(64));
    store.save(captured(fixture));

    var restored = store.exact();
    var provider = restored.provider(fixture.binding(), request(), directory.resolve("restored"));
    var id = provider.configure(AuthorityBindings.providerRequest(request()));
    var identity = provider.resolveIdentity(id, "1");
    assertEquals("1", identity.getId());
    assertEquals(Set.of("image/png"), identity.getDocumentation().keySet());
    assertThrows(UnsupportedOperationException.class, () -> provider.resolveIdentity(id, "2"));

    Files.createDirectories(gifFile.getParent());
    Files.write(gifFile, depiction);
    assertFalse(provider.resolveIdentity(id, "1").getDocumentation().containsKey("image/gif"));
    provider.releaseConfiguration(id);

    var refreshed = restored.refreshed(fixture.data());
    var refreshedProvider = refreshed.provider(fixture.binding(), request(), directory.resolve("refreshed"));
    var refreshedId = refreshedProvider.configure(AuthorityBindings.providerRequest(request()));
    var ownedGif = refreshedProvider.resolveIdentity(refreshedId, "1").getDocumentation().get("image/gif");
    assertArrayEquals(depiction, Files.readAllBytes(Path.of(ownedGif.toURI())));
    refreshedProvider.releaseConfiguration(refreshedId);
  }

  private void addDocumentation(Fixture fixture, String id, String type, String uri) throws Exception {
    var file = fixture.responses().resolve(
        CachedAuthority.digest(json.writeValueAsString(List.of("identity", "", id))) + ".json");
    var envelope = json.readTree(Files.readAllBytes(file));
    ((com.fasterxml.jackson.databind.node.ObjectNode) envelope.path("value").path("documentation")).put(type, uri);
    Files.write(file, json.writeValueAsBytes(envelope));
  }

  @Test void acceptedSearchUsesOwnedProviderWhileCandidatesRemainReplayOnly() throws Exception {
    var fixture = fixture(); var catalog = captured(fixture);
    var enabled = new java.util.concurrent.atomic.AtomicBoolean();
    var provider = catalog.provider(fixture.binding(), request(), directory.resolve("interactive"), enabled::get);
    var id = provider.configure(AuthorityBindings.providerRequest(request()));
    assertTrue(provider.getCapabilities().isSearchable());
    assertTrue(provider.getCapabilities().isSemanticDistanceSupported());
    assertEquals(Authority.DistanceStatus.UNKNOWN,provider.semanticDistance(id,"target","candidate").status());
    assertEquals(Authority.Subsumption.UNSUPPORTED,provider.subsumption(id,"target","candidate"),
        "Legacy provider with no strict hook must retain asserted-hierarchy fallback");
    assertThrows(UnsupportedOperationException.class, () -> provider.search("new-query", null, id));
    // The original installation can disappear after capture: accepted requests use owned bytes.
    Files.delete(fixture.data().resolve("components/plugins/klab.authority.taxa-1.0.0-SNAPSHOT-component.jar"));
    enabled.set(true);
    assertEquals(2,provider.semanticDistance(id,"target","candidate").distance());
    assertEquals("new-query", provider.search("new-query", "SPECIES", id).getFirst().getId());
    assertEquals("selected-code", provider.resolveIdentity(id, "selected-code").getId());
    var view = provider.subAuthority("SPECIES");
    assertEquals("other-code", view.resolveIdentity(id, "other-code").getId());
    var bindings = new AuthorityBindings();
    bindings.configure(request(), provider);
    var reply = bindings.search(new org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchRequest(
        "TAXA", "fresh-search", "SPECIES", 0, 10));
    assertEquals(org.integratedmodelling.klab.api.services.reasoner.objects.AuthoritySearchResponse.Status.OK, reply.status());
    assertEquals("fresh-search", reply.matches().getFirst().getId());
    assertEquals("TAXA", reply.matches().getFirst().getAuthorityName());
    var frozen = catalog.provider(fixture.binding(), request(), directory.resolve("frozen"));
    var frozenId = frozen.configure(AuthorityBindings.providerRequest(request()));
    assertThrows(UnsupportedOperationException.class, () -> frozen.search("new-query", null, frozenId));
    provider.releaseConfiguration(id);
    assertThrows(IllegalStateException.class, () -> view.search("new-query", null, id));
    frozen.releaseConfiguration(frozenId);
  }
  @Test void discoveryDescriptorsAreDetachedFromCapturedAuthorityState() throws Exception {
    var catalog = captured(fixture());
    var descriptor = catalog.components().getFirst();
    assertEquals("klab.authority.taxa", descriptor.id());
    var hash = descriptor.fileHash();
    descriptor.authorities().clear();
    assertFalse(catalog.components().getFirst().authorities().isEmpty());
    assertEquals(hash, catalog.components().getFirst().fileHash());
  }
  @Test void semanticProjectionExcludesOuterExpiryButRetainsResponseValuesAndLegacyIsUncertified() throws Exception {
    var fixture=fixture(); response(fixture,"","1",Long.MAX_VALUE);
    var w=new org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl();
    w.setAuthorityBindings(new ArrayList<>(List.of(fixture.binding())));
    var first=captured(fixture);
    assertFalse(first.certifiesDurableContent(w), "Legacy live provider cannot certify unseen mutable responses");
    var expected=SemanticContentFingerprint.canonical(first.semanticContent(w));
    var staticRecipe=SemanticContentFingerprint.canonical(first.semanticRecipe(w));
    assertEquals(org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.Kind.UNVERSIONED,
        first.dependencyProof(fixture.binding()).kind());

    response(fixture,"","1",Long.MAX_VALUE-1);
    assertArrayEquals(expected,SemanticContentFingerprint.canonical(captured(fixture).semanticContent(w)));
    Path file; try(var files=Files.list(fixture.responses())) { file=files.findFirst().orElseThrow(); }
    var envelope=json.readTree(Files.readAllBytes(file));
    ((com.fasterxml.jackson.databind.node.ObjectNode)envelope.get("value")).put("timestamp",123);
    Files.write(file,json.writeValueAsBytes(envelope));
    assertFalse(Arrays.equals(expected,SemanticContentFingerprint.canonical(captured(fixture).semanticContent(w))),
        "Semantic response properties are not recursively stripped by name");
    assertArrayEquals(staticRecipe,SemanticContentFingerprint.canonical(captured(fixture).semanticRecipe(w)),
        "Unrelated mutable responses live in scoped authority evidence, not the v2 static recipe");

    var provider=first.provider(fixture.binding(),request(),directory.resolve("still-enabled"),()->true);
    var id=provider.configure(AuthorityBindings.providerRequest(request()));
    assertEquals("unseen",provider.resolveIdentity(id,"unseen").getId());
    provider.releaseConfiguration(id);
    assertTrue(CapturedAuthorityCatalog.empty().certifiesDurableContent(new org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl()));
  }
  @Test void durationOnlyPolicyRecaptureNormalizesTheVerifiedResponsePrefix() throws Exception {
    var f=fixture(); response(f,"","1",Long.MAX_VALUE);
    var w=new org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl();
    w.setAuthorityBindings(new ArrayList<>(List.of(f.binding())));
    var before=captured(f);
    byte[] original=SemanticContentFingerprint.canonical(before.semanticContent(w));
    String implementation="org.integratedmodelling.klab.authority.taxa.TaxaAuthority:1.0.0:"
        +HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(f.artifact()));
    var changedPolicy=new Authority.CachePolicy("fixture-1",3600,86400,86400);
    String key=CachedAuthority.digest(json.writeValueAsString(List.of("authority-cache-v2","w","TAXA","w:Identity",
        request().parameters(),"klab.authority.taxa",implementation,changedPolicy)));
    Path changed=Files.createDirectories(f.responses().getParent().resolve(key));
    try(var files=Files.list(f.responses())) {
      for(var file:files.toList()) Files.copy(file,changed.resolve(file.getFileName()));
    }
    String previous=System.getProperty("klab.test.authority.identitySeconds");
    try {
      System.setProperty("klab.test.authority.identitySeconds","3600");
      assertArrayEquals(original,SemanticContentFingerprint.canonical(captured(f).semanticContent(w)));
      assertNotEquals(before.revision(),captured(f).revision(),"Admission capture still records retention policy changes");
    } finally {
      if(previous==null)System.clearProperty("klab.test.authority.identitySeconds");
      else System.setProperty("klab.test.authority.identitySeconds",previous);
    }
  }

  @Test void compiledCodelistProjectionIgnoresPendingAuditButRetainsManagedMappingsAndNamespaces() throws Exception {
    var provider=new org.integratedmodelling.klab.authority.taxa.TaxaAuthority();
    var bindings=new AuthorityBindings();
    var configured=new Authority.ConfigurationRequest("w","TAXA","w:Identity",Map.of("urn","klab.authority.taxa",
        "codelists",Map.of("SPECIES","w.species")));
    bindings.configure(configured,provider);
    byte[] before=SemanticContentFingerprint.canonical(bindings.semanticCodelists());
    var lists=bindings.codelists("TAXA");
    lists.execute(new org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest(
        org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest.Operation.SUBMIT,
        "TAXA","w.species","Pending","one",null,0,null,null,"audit",null),"author");
    assertArrayEquals(before,SemanticContentFingerprint.canonical(bindings.semanticCodelists()));
    lists.execute(new org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest(
        org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityCodelistRequest.Operation.CREATE,
        "TAXA","w.species","Managed","two",null,1,null,null,"managed",null),"reviewer");
    assertFalse(Arrays.equals(before,SemanticContentFingerprint.canonical(bindings.semanticCodelists())));
    assertTrue(new String(before,java.nio.charset.StandardCharsets.UTF_8).contains("w.species"));
    bindings.clear();
  }
  @TempDir Path directory;
  private final ObjectMapper json = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
  private Authority.ConfigurationRequest request() { return new Authority.ConfigurationRequest("w","TAXA","w:Identity",Map.of("urn","klab.authority.taxa")); }
  private String segment(String prefix,String value) { return prefix+"_"+value+"_"+CachedAuthority.digest(value).substring(0,16); }
  private record Fixture(Worldview.AuthorityBinding binding, Path data, byte[] artifact, Path responses) {}
  private Fixture fixture() throws Exception {
    var data=Files.createDirectories(directory.resolve("source"));var plugins=Files.createDirectories(data.resolve("components/plugins"));
    var jar=plugins.resolve("klab.authority.taxa-1.0.0-SNAPSHOT-component.jar");
    try(var output=new JarOutputStream(Files.newOutputStream(jar))) {
      for(var name:List.of("TaxaAuthority","TaxaAuthority$FixtureCapabilities")) {
        String resource="org/integratedmodelling/klab/authority/taxa/"+name+".class";
        output.putNextEntry(new JarEntry(resource));try(var input=getClass().getClassLoader().getResourceAsStream(resource)){assertNotNull(input);input.transferTo(output);}output.closeEntry();
      }
    }
    byte[] artifact=Files.readAllBytes(jar);
    var descriptor=json.createObjectNode();descriptor.put("id","klab.authority.taxa");
    descriptor.putObject("version").put("major",1).put("minor",0).put("build",0).put("modifier","SNAPSHOT").putArray("constraints");
    descriptor.put("sourceArchive",jar.toString());descriptor.put("fileHash",HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(artifact)));
    descriptor.putObject("usageRights").put("public",true);
    for(var name:List.of("libraries","adapters","exporters","importers")) descriptor.putArray(name);
    for(var name:List.of("services","annotations","actors")) descriptor.putObject(name);
    var provider=descriptor.putArray("authorities").addObject();provider.put("urn","klab.authority.taxa");
    provider.putObject("version").put("major",1).put("minor",0).put("build",0).putNull("modifier").putArray("constraints");
    provider.put("embeddable",true).put("searchable",true);provider.putArray("subAuthorities").add("SPECIES");provider.putArray("codelists");
    Files.write(data.resolve("components/catalog.json"),json.writeValueAsBytes(List.of(descriptor)));
    var mapper=JacksonConfiguration.newObjectMapper();
    var component=mapper.treeToValue(descriptor,org.integratedmodelling.klab.api.services.runtime.extension.Extensions.ComponentDescriptor.class);
    var binding=new Worldview.AuthorityBinding("TAXA","w:Identity","w",0,10,"hash",component.authorities().getFirst(),component.id(),component.version(),null);
    var policy=new Authority.CachePolicy("fixture-1",Long.MAX_VALUE,86400,86400);
    String implementation="org.integratedmodelling.klab.authority.taxa.TaxaAuthority:1.0.0:"+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(artifact));
    String fingerprint=CachedAuthority.digest(json.writeValueAsString(List.of("authority-cache-v2","w","TAXA","w:Identity",request().parameters(),"klab.authority.taxa",implementation,policy)));
    var responses=Files.createDirectories(data.resolve("authority-cache").resolve(segment("wv","w")).resolve(segment("configuration","TAXA")).resolve(fingerprint));
    return new Fixture(binding,data,artifact,responses);
  }
  private org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl source(Fixture fixture) {
    var statement=new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl();
    statement.setUrn("Identity");statement.setNamespace("w");statement.setAuthorityRequired("TAXA");statement.setAuthorityParameters(request().parameters());
    var ontology=new org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl();ontology.setUrn("w");ontology.getStatements().add(statement);
    var source=new org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl();source.setUrn("w");source.setWorldviewId("w");source.setEmpty(false);
    source.setOntologies(new ArrayList<>(List.of(ontology)));source.setAuthorityBindings(new ArrayList<>(List.of(fixture.binding())));
    return source;
  }
  private CapturedAuthorityCatalog captured(Fixture fixture) throws Exception {
    return CapturedAuthorityCatalog.captureRecorded(fixture.data(),source(fixture),Map.of("TAXA",0L),CapturedAuthorityCatalog.captureProviderEvidence(fixture.data()));
  }
  private void response(Fixture fixture, String view, String id, long expires) throws Exception {
    var envelope=json.createObjectNode();envelope.put("expires",expires);var identity=envelope.putObject("value");
    identity.put("id",id).put("conceptName","taxon_"+id).put("authorityName","TAXA").put("label",id).put("description",id).put("score",1).put("locator","TAXA:"+id);
    identity.putArray("parentIds");identity.putArray("parentRelationship");identity.putObject("documentation");identity.putArray("semanticBoundaries").add("SPECIES");identity.put("hierarchyStatus","COMPLETE");
    var file=fixture.responses().resolve(CachedAuthority.digest(json.writeValueAsString(List.of("identity",view,id)))+".json");Files.write(file,json.writeValueAsBytes(envelope));
  }
  @Test void frozenExactResponsesAndSubauthorityViewsShareBridgeLifetime() throws Exception {
    var fixture=fixture();response(fixture,"SPECIES","1",Long.MAX_VALUE);response(fixture,"","1",Long.MAX_VALUE);
    var catalog=captured(fixture);assertTrue(catalog.supports(fixture.binding()));
    var provider=catalog.provider(fixture.binding(),request(),directory.resolve("owned"));var id=provider.configure(AuthorityBindings.providerRequest(request()));
    var view=provider.subAuthority("SPECIES");assertNotNull(view);assertEquals("1",view.resolveIdentity(id,"1").getId());
    Files.writeString(fixture.responses().resolve(CachedAuthority.digest(json.writeValueAsString(List.of("identity","SPECIES","1")))+".json"),"corrupted after capture");
    assertEquals("1",view.resolveIdentity(id,"1").getId());
    assertThrows(UnsupportedOperationException.class,()->provider.resolveIdentity(id,"unknown"));
    provider.releaseConfiguration(id);assertThrows(IllegalStateException.class,()->view.resolveIdentity(id,"1"));
  }
  @Test void changedParametersExpiredResponsesAndChangedArtifactDoNotFallBack() throws Exception {
    var fixture=fixture();response(fixture,"","1",0);var catalog=captured(fixture);
    var provider=catalog.provider(fixture.binding(),request(),directory.resolve("owned"));
    var changed=new Authority.ConfigurationRequest("w","TAXA","w:Identity",Map.of("urn","klab.authority.taxa","datasetKey",99));
    assertThrows(UnsupportedOperationException.class,()->provider.configure(changed));
    assertThrows(UnsupportedOperationException.class,()->catalog.provider(fixture.binding(),changed,directory.resolve("other")));
    var id=provider.configure(AuthorityBindings.providerRequest(request()));assertThrows(UnsupportedOperationException.class,()->provider.resolveIdentity(id,"1"));
    Files.writeString(fixture.data().resolve("components/plugins/klab.authority.taxa-1.0.0-SNAPSHOT-component.jar"),"changed");
    assertThrows(UnsupportedOperationException.class,()->CapturedAuthorityCatalog.capture(fixture.data()));
  }
  @Test void producerProofCannotCertifyAChangedApprovedLedger() throws Exception {
    var fixture=fixture();
    String key=request().worldview()+"\0"+request().name()+"\0"+request().rootIdentity()+"\0"+request().parameters().get("urn");
    var ledger=Files.createDirectories(fixture.data().resolve("authority-codelists")).resolve(CachedAuthority.digest(key)+".json");
    Files.write(ledger,json.writeValueAsBytes(new AuthorityCodelists.State(3,List.of())));
    assertThrows(UnsupportedOperationException.class,()->captured(fixture));
    Files.write(ledger,json.writeValueAsBytes(new AuthorityCodelists.State(0,List.of())));
    assertTrue(captured(fixture).supports(fixture.binding()));
  }

  @Test void bootstrapVerifiesThePublishedGitDocumentUsedByTheProducer() throws Exception {
    var fixture = fixture();
    var source = source(fixture);
    var root = (org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl) source.allConceptStatements().getFirst();
    var parameters = Map.<String, Object>of("urn", "klab.authority.taxa", "repository", "https://example.org/codelists.git");
    root.setAuthorityParameters(parameters);
    var request = new Authority.ConfigurationRequest("w", "TAXA", "w:Identity", parameters);
    var published = new RepositoryCodelists(1, Map.of("species",
        new RepositoryCodelists.Definition("SPECIES", true, false, Map.of("Oak", "1"))));
    root.getMetadata().put("authority.repository.document", new String(published.bytes(), java.nio.charset.StandardCharsets.UTF_8));
    var bindings = new AuthorityBindings();
    bindings.configure(request, new org.integratedmodelling.klab.authority.taxa.TaxaAuthority(), AuthorityRepositories.frozen(root));
    var versions = bindings.codelistRevisions();
    assertNotEquals(0L, versions.get("TAXA"));
    var actor = org.mockito.Mockito.mock(org.integratedmodelling.klab.services.reasoner.ReasonerService.class);
    org.mockito.Mockito.when(actor.successfulAuthorityConfigurations()).thenReturn(versions);
    var evidence = CapturedAuthorityCatalog.captureProviderEvidence(fixture.data());
    assertTrue(AuthorityBootstrap.captureConfigured(actor, fixture.data(), source, evidence).supports(fixture.binding()));

    root.getMetadata().put("authority.repository.document", "{\"format\":1,\"codelists\":{}}");
    assertThrows(UnsupportedOperationException.class, () ->
        CapturedAuthorityCatalog.captureRecorded(fixture.data(), source, versions, evidence));
    root.getMetadata().remove("authority.repository.document");
    assertThrows(IllegalStateException.class, () ->
        CapturedAuthorityCatalog.captureRecorded(fixture.data(), source, versions, evidence));
  }

  @Test void bootstrapAndRefreshKeepHealthyNeighborsOfUnusableCacheEntries() throws Exception {
    var fixture = fixture();
    response(fixture, "", "valid", Long.MAX_VALUE);
    response(fixture, "", "expired", 0);
    for (var code : List.of("obsolete", "incomplete")) {
      var file = fixture.responses().resolve(CachedAuthority.digest(json.writeValueAsString(List.of("identity", "", code))) + ".json");
      Files.writeString(file, code.equals("obsolete") ? "{broken" : "{\"expires\":9223372036854775807,\"value\":{}}");
    }
    Files.writeString(fixture.responses().resolve("obsolete-format.json"), "{}");
    var nested = Files.createDirectories(fixture.responses().resolve("old-format"));
    var validFile = CachedAuthority.digest(json.writeValueAsString(List.of("identity", "", "valid"))) + ".json";
    Files.copy(fixture.responses().resolve(validFile), nested.resolve(validFile));
    var actor = org.mockito.Mockito.mock(org.integratedmodelling.klab.services.reasoner.ReasonerService.class);
    org.mockito.Mockito.when(actor.successfulAuthorityConfigurations()).thenReturn(Map.of("TAXA", 0L));
    org.mockito.Mockito.when(actor.activeAuthorityCacheFingerprints()).thenReturn(Set.of(fixture.responses().getFileName().toString()));
    var evidence = CapturedAuthorityCatalog.captureProviderEvidence(fixture.data());
    var cold = AuthorityBootstrap.captureConfigured(actor, fixture.data(), source(fixture), evidence);
    assertDoesNotThrow(() -> cold.semanticContent(source(fixture)));
    response(fixture, "", "later", Long.MAX_VALUE);
    var warm = cold.refreshed(fixture.data());
    var store = new PersistentAuthorityStore(directory.resolve("retained"), "configuration", "1".repeat(64));
    store.save(warm);
    for (var catalog : List.of(cold, warm, store.exact())) {
      var provider = catalog.provider(fixture.binding(), request(), directory.resolve("replay"));
      var id = provider.configure(AuthorityBindings.providerRequest(request()));
      for (var code : List.of("expired", "obsolete", "incomplete"))
        assertThrows(UnsupportedOperationException.class, () -> provider.resolveIdentity(id, code));
      assertEquals("valid", provider.resolveIdentity(id, "valid").getId());
      if (catalog != cold) assertEquals("later", provider.resolveIdentity(id, "later").getId());
      provider.releaseConfiguration(id);
    }
  }
  @Test void expiredAnswerRequiresRefreshAndLeavesOtherVerifiedEntriesAvailable() throws Exception {
    var fixture = fixture();
    long expires = System.currentTimeMillis() + 60_000;
    response(fixture, "", "valid", Long.MAX_VALUE);
    response(fixture, "", "temporary", expires);
    var original = captured(fixture);
    assertSame(original, original.usableResponses(expires - 1, true));
    assertNull(original.usableResponses(expires, true));
    var partial = original.usableResponses(expires, false);
    var provider = partial.provider(fixture.binding(), request(), directory.resolve("offline"));
    var id = provider.configure(AuthorityBindings.providerRequest(request()));
    assertThrows(UnsupportedOperationException.class, () -> provider.resolveIdentity(id, "temporary"));
    assertEquals("valid", provider.resolveIdentity(id, "valid").getId());
    provider.releaseConfiguration(id);
  }
  @Test void provenanceIgnoresOnlyJsonObjectMemberOrderAndPreservesArrayOrder() {
    byte[] first="{\"b\":{\"x\":1,\"y\":2},\"a\":[1,2]}".getBytes();
    byte[] reordered="{\"a\":[1,2],\"b\":{\"y\":2,\"x\":1}}".getBytes();
    byte[] changedArray="{\"a\":[2,1],\"b\":{\"y\":2,\"x\":1}}".getBytes();
    assertEquals(CapturedAuthorityCatalog.canonicalMetadataDigest(first),CapturedAuthorityCatalog.canonicalMetadataDigest(reordered));
    assertNotEquals(CapturedAuthorityCatalog.canonicalMetadataDigest(first),CapturedAuthorityCatalog.canonicalMetadataDigest(changedArray));
  }
  @Test void immutableProofSurvivesInstallationBookkeepingButRejectsChangedRightsAndCode() throws Exception {
    var fixture=fixture();var evidence=CapturedAuthorityCatalog.captureProviderEvidence(fixture.data());
    var frozen=Files.createDirectories(fixture.data().resolve("captured-authority-state/provider-components/plugins"));
    Files.copy(fixture.data().resolve("components/catalog.json"),frozen.getParent().resolve("catalog.json"));
    Files.copy(fixture.data().resolve("components/plugins/klab.authority.taxa-1.0.0-SNAPSHOT-component.jar"),frozen.resolve("klab.authority.taxa-1.0.0-SNAPSHOT-component.jar"));
    var file=fixture.data().resolve("components/catalog.json");var entries=json.readTree(Files.readAllBytes(file));
    var descriptor=(com.fasterxml.jackson.databind.node.ObjectNode)entries.get(0);
    descriptor.put("sourceArchive",directory.resolve("relocated/components/plugins/klab.authority.taxa-1.0.0-SNAPSHOT-component.jar").toString());
    descriptor.put("timestamp",12345).put("latestVersionTimestamp",12345).put("sourceServiceId","relocated-deployment");
    Files.write(file,json.writeValueAsBytes(entries));
    assertEquals(evidence,CapturedAuthorityCatalog.captureProviderEvidence(fixture.data()));
    assertTrue(captured(fixture).supports(fixture.binding()));
    ((com.fasterxml.jackson.databind.node.ObjectNode)descriptor.get("usageRights")).put("public",false);Files.write(file,json.writeValueAsBytes(entries));
    assertThrows(UnsupportedOperationException.class,()->CapturedAuthorityCatalog.captureProviderEvidence(fixture.data()));
    ((com.fasterxml.jackson.databind.node.ObjectNode)descriptor.get("usageRights")).put("public",true);Files.write(file,json.writeValueAsBytes(entries));
    Files.writeString(fixture.data().resolve("components/plugins/klab.authority.taxa-1.0.0-SNAPSHOT-component.jar"),"replacement code");
    assertThrows(UnsupportedOperationException.class,()->CapturedAuthorityCatalog.captureProviderEvidence(fixture.data()));
  }
  @Test void privateComponentPermissionsRequireAnExplicitAuthorizedCapture() throws Exception {
    var fixture=fixture();var file=fixture.data().resolve("components/catalog.json");var descriptors=json.readTree(Files.readAllBytes(file));
    ((com.fasterxml.jackson.databind.node.ObjectNode)descriptors.get(0).get("usageRights")).put("public",false);Files.write(file,json.writeValueAsBytes(descriptors));
    assertThrows(UnsupportedOperationException.class,()->CapturedAuthorityCatalog.capture(fixture.data()));
  }
  @Test void productionPrivateActorConfiguresAndMaterializesOnlyFrozenProviderFacts() throws Exception {
    var fixture=fixture();response(fixture,"","1",Long.MAX_VALUE);var catalog=captured(fixture);
    var statement=new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl();
    statement.setUrn("Identity");statement.setNamespace("w");statement.setOffsetInDocument(0);statement.setLength(10);
    statement.setType(EnumSet.of(org.integratedmodelling.klab.api.knowledge.SemanticType.IDENTITY,org.integratedmodelling.klab.api.knowledge.SemanticType.PREDICATE));
    var parent=new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl();parent.setName("w:RootIdentity");parent.setUrn("w:RootIdentity");
    statement.setDeclaredParent(parent);statement.setAuthorityRequired("TAXA");statement.setAuthorityParameters(request().parameters());
    var ontology=new org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl();ontology.setUrn("w");ontology.setProjectName("fixture");ontology.setSourceCode(" ".repeat(200));var rootIdentity=new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl();
    rootIdentity.setUrn("RootIdentity");rootIdentity.setNamespace("w");rootIdentity.setOffsetInDocument(11);
    rootIdentity.setType(EnumSet.of(org.integratedmodelling.klab.api.knowledge.SemanticType.IDENTITY,org.integratedmodelling.klab.api.knowledge.SemanticType.PREDICATE));
    rootIdentity.setUpperConceptDefined("odo:Identity");ontology.getStatements().add(rootIdentity);ontology.getStatements().add(statement);
    var binding=fixture.binding();binding=new Worldview.AuthorityBinding(binding.localId(),binding.rootIdentity(),"w",0,10,
        org.integratedmodelling.klab.api.services.reasoner.objects.SemanticValidationRequest.sourceHash(ontology.getSourceCode()),binding.provider(),binding.componentUrn(),binding.componentVersion(),null);
    var worldview=new org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl();worldview.setUrn("w");worldview.setWorldviewId("w");worldview.setEmpty(false);
    worldview.setOntologies(new ArrayList<>(List.of(ontology)));worldview.setAuthorityBindings(new ArrayList<>(List.of(binding)));
    byte[] core;try(var input=getClass().getClassLoader().getResourceAsStream("knowledge/odo.owl")){assertNotNull(input);core=input.readAllBytes();}
    var factory=new SemanticEnvironmentFactory(directory.resolve("actors"),Map.of("odo.owl",core),Map.of(),Map.of(),catalog);
    var prepared=factory.capture(worldview);assertEquals(CandidatePublicationCoordinator.BeanStatus.VALID,prepared.beanStatus(),prepared.diagnostics().toString());
    var result=factory.build(prepared,()->false);
    try(var state=result.state()) {
      assertEquals(CandidatePublicationCoordinator.LogicalStatus.VALID,result.logicalStatus(),result.diagnostics().toString());
      assertFalse(state.actor().resolveConcept("TAXA:1").is(org.integratedmodelling.klab.api.knowledge.SemanticType.NOTHING));
      assertThrows(AuthorityIdentityResolver.LookupFailure.class,()->state.actor().resolveConcept("TAXA:unknown"));
    }
    // Exercise the actual bootstrap refresh compiler, not just the response wrapper.
    var alias = new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl();
    alias.setUrn("Known"); alias.setNamespace("w"); alias.setAlias(true);
    alias.setType(EnumSet.of(org.integratedmodelling.klab.api.knowledge.SemanticType.IDENTITY,
        org.integratedmodelling.klab.api.knowledge.SemanticType.PREDICATE));
    var reference = new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl();
    reference.setName("TAXA:1"); reference.setUrn("TAXA:1"); reference.setNamespace("w");
    alias.setDeclaredParent(reference); ontology.getStatements().add(alias);
    var persistent = new PersistentAuthorityStore(directory.resolve("store"), "same-configuration", "a".repeat(64));
    String previousProperty = System.getProperty("klab.test.authority.failConstruction");
    try {
      System.setProperty("klab.test.authority.failConstruction", "true");
      AuthorityBootstrap.refresh(directory.resolve("refresh-actors"), Map.of("odo.owl", core), worldview,
          null, catalog, persistent, () -> false);
      assertNotNull(persistent.exact(), "Known aliases compile even when the authority cannot boot");
    } finally {
      if (previousProperty == null) System.clearProperty("klab.test.authority.failConstruction");
      else System.setProperty("klab.test.authority.failConstruction", previousProperty);
    }
    reference.setName("TAXA:new"); reference.setUrn("TAXA:new");
    var changedInput = new PersistentAuthorityStore(directory.resolve("store"), "same-configuration", "b".repeat(64));
    var refreshed = AuthorityBootstrap.refresh(directory.resolve("refresh-actors"), Map.of("odo.owl", core), worldview,
        null, catalog, changedInput, () -> false);
    assertNotNull(changedInput.exact(), "An unseen code extends the capture using its owned provider");
    var offline = refreshed.provider(fixture.binding(), request(), directory.resolve("new-code-offline"));
    var offlineId = offline.configure(AuthorityBindings.providerRequest(request()));
    assertEquals("new", offline.resolveIdentity(offlineId, "new").getId());
    offline.releaseConfiguration(offlineId);
  }

  @Test void configuredSourceProofIsRequiredAndPinnedBeforeDefaultCatalogCanServeBindings() throws Exception {
    var fixture=fixture();assertFalse(CapturedAuthorityCatalog.capture(fixture.data()).supports(fixture.binding()));
    var statement=new org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl();
    statement.setUrn("Identity");statement.setNamespace("w");statement.setAuthorityRequired("TAXA");statement.setAuthorityParameters(request().parameters());
    var ontology=new org.integratedmodelling.klab.api.lang.kim.impl.KimOntologyImpl();ontology.setUrn("w");ontology.getStatements().add(statement);
    var source=new org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl();source.setUrn("w");source.setWorldviewId("w");source.setEmpty(false);
    source.setOntologies(new ArrayList<>(List.of(ontology)));source.setAuthorityBindings(new ArrayList<>(List.of(fixture.binding())));
    byte[] contents=JacksonConfiguration.newObjectMapper().writeValueAsBytes(source);
    var state=Files.createDirectories(fixture.data().resolve("captured-authority-state"));Files.write(state.resolve("source.json"),contents);
    var proof=json.createObjectNode();proof.put("inputSha256",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(contents)));proof.putObject("authorityVersions").put("TAXA",0);
    proof.set("providerEvidence",json.valueToTree(CapturedAuthorityCatalog.captureProviderEvidence(fixture.data())));
    Files.write(state.resolve("proof.json"),json.writeValueAsBytes(proof));
    assertTrue(CapturedAuthorityCatalog.capture(fixture.data()).supports(fixture.binding()));
    var archive=fixture.data().resolve("components/plugins/klab.authority.taxa-1.0.0-SNAPSHOT-component.jar");
    var entries=new LinkedHashMap<String,byte[]>();
    try(var input=new JarInputStream(Files.newInputStream(archive))) {
      JarEntry entry;while((entry=input.getNextJarEntry())!=null)entries.put(entry.getName(),input.readAllBytes());
    }
    entries.put("replacement.txt","same URN/version, different implementation artifact".getBytes());
    try(var output=new JarOutputStream(Files.newOutputStream(archive))) {
      for(var entry:entries.entrySet()){output.putNextEntry(new JarEntry(entry.getKey()));output.write(entry.getValue());output.closeEntry();}
    }
    var descriptorFile=fixture.data().resolve("components/catalog.json");var descriptors=json.readTree(Files.readAllBytes(descriptorFile));
    ((com.fasterxml.jackson.databind.node.ObjectNode)descriptors.get(0)).put("fileHash",HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(Files.readAllBytes(archive))));
    Files.write(descriptorFile,json.writeValueAsBytes(descriptors));
    // Both archive and its descriptor agree, but the old successful configuration did not use them.
    assertThrows(UnsupportedOperationException.class,()->CapturedAuthorityCatalog.capture(fixture.data()));
    Files.writeString(state.resolve("source.json"),"modified producer input");
    assertThrows(UnsupportedOperationException.class,()->CapturedAuthorityCatalog.capture(fixture.data()));
  }

}
