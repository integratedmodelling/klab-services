package org.integratedmodelling.klab.services.reasoner.internal;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.authentication.ResourcePrivileges;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.impl.WorldviewImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.*;
import org.integratedmodelling.klab.api.services.*;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinDelegation.*;
import org.integratedmodelling.klab.services.federation.DependencyAccess;
import org.integratedmodelling.klab.services.reasoner.ReasonerService;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CapturedConfiguredAuthorityTest {
  @TempDir Path directory;
  private final ObjectMapper json=JacksonConfiguration.newObjectMapper();
  private record Fixture(Path data,Path archive,Path state,WorldviewImpl source,
      Worldview.AuthorityBinding binding,Authority.ConfigurationRequest request,Map<String,String> hashes){}
  private String digest(byte[] bytes)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
  private Fixture fixture()throws Exception{
    Path data=Files.createDirectories(directory.resolve("data with space")),plugins=Files.createDirectories(data.resolve("components/plugins"));
    Path archive=plugins.resolve("snapshot.jar");
    try(var out=new JarOutputStream(Files.newOutputStream(archive))){
      for(String suffix:List.of("SnapshotProvider","SnapshotProvider$SnapshotCapabilities")){
        String name="org/integratedmodelling/klab/authority/snapshot/"+suffix+".class";out.putNextEntry(new JarEntry(name));
        try(var input=getClass().getClassLoader().getResourceAsStream(name)){assertNotNull(input);input.transferTo(out);}out.closeEntry();
      }
    }
    var descriptor=new Extensions.AuthorityDescriptor("test.snapshot",Version.create("1.0.0"),true,true,List.of(),List.of());
    var component=new Extensions.ComponentDescriptor("fixture.bundle",Version.create("1.0.0-SNAPSHOT"),"fixture",archive.toFile(),
        HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(Files.readAllBytes(archive))),null,ResourcePrivileges.PUBLIC,
        List.of(),List.of(),List.of(descriptor),Map.of(),Map.of(),Map.of(),Map.of(),Map.of(),"source",1,null,null,0);
    Files.write(data.resolve("components/catalog.json"),json.writeValueAsBytes(List.of(component)));
    var request=new Authority.ConfigurationRequest("w","UN.M49","w:Identity",Map.of("urn","test.snapshot","semanticBoundaries",Map.of("COUNTRY","w:Country")));
    var snapshot=new ConfiguredAuthoritySnapshot("fixture-v1","test.snapshot",request,"frozen-vocabulary".getBytes(StandardCharsets.UTF_8));
    Path folder=Files.createDirectories(data.resolve("captured-authority-state/configured-snapshots"));
    Path state=folder.resolve(digest("UN.M49".getBytes(StandardCharsets.UTF_8))+".json");Files.write(state,json.writeValueAsBytes(snapshot));
    var root=new KimConceptStatementImpl();root.setUrn("Identity");root.setNamespace("w");root.setAuthorityRequired("UN.M49");root.setAuthorityParameters(request.parameters());
    var ontology=new KimOntologyImpl();ontology.setUrn("w");ontology.getStatements().add(root);
    var source=new WorldviewImpl();source.setUrn("w");source.setWorldviewId("w");source.setEmpty(false);source.getOntologies().add(ontology);
    var binding=new Worldview.AuthorityBinding("UN.M49","w:Identity","w",0,1,"hash",descriptor,component.id(),component.version(),null);source.getAuthorityBindings().add(binding);
    return new Fixture(data,archive,state,source,binding,request,Map.of("UN.M49",digest(Files.readAllBytes(state))));
  }
  private CapturedAuthorityCatalog capture(Fixture f)throws Exception{
    return CapturedAuthorityCatalog.captureRecorded(f.data,f.source,Map.of("UN.M49",0L),CapturedAuthorityCatalog.captureProviderEvidence(f.data),f.hashes);
  }

  private CapturedAuthorityCatalog changedCapture(Fixture f, Map<String,Object> extra, String state)
      throws Exception {
    var parameters = new LinkedHashMap<>(f.request.parameters());
    parameters.putAll(extra);
    var request = new Authority.ConfigurationRequest("w", "UN.M49", "w:Identity", parameters);
    ((KimConceptStatementImpl) f.source.allConceptStatements().getFirst()).setAuthorityParameters(parameters);
    var snapshot = new ConfiguredAuthoritySnapshot("fixture-v1", "test.snapshot",
        AuthorityBindings.providerRequest(request), state.getBytes(StandardCharsets.UTF_8));
    Files.write(f.state, json.writeValueAsBytes(snapshot));
    return capture(new Fixture(f.data, f.archive, f.state, f.source, f.binding, request,
        Map.of("UN.M49", digest(Files.readAllBytes(f.state)))));
  }

  @Test void onlyReadyInteractiveActorsOfferPreviewFingerprints() throws Exception {
    var actor = org.mockito.Mockito.mock(ReasonerService.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    var state = new SemanticValidationState();
    var consistent = new java.util.concurrent.atomic.AtomicBoolean(true);
    for (var entry : Map.of("semanticOnly", true, "knowledgeReady", true,
        "semanticValidationState", state, "consistent", consistent).entrySet()) {
      var field = ReasonerService.class.getDeclaredField(entry.getKey());
      field.setAccessible(true);
      field.set(actor, entry.getValue());
    }
    String provider = "test.snapshot";
    String seal = "semantic-content-v2:" + "0".repeat(64);
    String preview = "authority-preview-v1:" + "1".repeat(64);
    var requests = new java.util.concurrent.atomic.AtomicInteger();
    actor.sealSemanticContent(seal, urn -> {
      requests.incrementAndGet();
      return provider.equals(urn) ? preview : null;
    });
    state.settle(1, true);
    assertNull(actor.authorityPreviewFingerprint(provider)); // Candidate compilation
    actor.enableInteractiveAuthorities();
    state.begin(2);
    assertNull(actor.authorityPreviewFingerprint(provider));
    state.settle(2, true);
    consistent.set(false);
    assertNull(actor.authorityPreviewFingerprint(provider));
    assertEquals(0, requests.get());
    consistent.set(true);
    assertEquals(preview, actor.authorityPreviewFingerprint(provider));
    assertEquals(seal, actor.semanticContentFingerprint());
    actor.sealSemanticContent(seal);
    assertNull(actor.authorityPreviewFingerprint(provider));
    assertEquals(1, requests.get());
  }

  @Test void previewKeySeparatesRuleInputsFromAcceptedContentAndOtherProviders() throws Exception {
    var f = fixture();
    ((KimOntologyImpl) f.source.getOntologies().getFirst()).setSourceCode("ontology w;");
    var core = Map.of("odo.owl", new byte[]{1});
    var inputs = SemanticContentFingerprint.inputs(f.source, core, Map.of(), "compiler", "operands");
    var original = capture(f);
    var lists = Map.of("UN.M49", "first mapping", "OTHER", "external mapping");
    var context = inputs.previews(original, lists);
    assertNull(context.authorityPreviewFingerprint("unbound"));
    var key = context.authorityPreviewFingerprint("test.snapshot");
    assertTrue(key.matches("authority-preview-v1:[0-9a-f]{64}"));
    assertSame(key, context.authorityPreviewFingerprint("test.snapshot"));
    assertEquals(key, inputs.previews(capture(f), lists).authorityPreviewFingerprint("test.snapshot"));

    var full = inputs.compute(original.semanticRecipe(f.source), lists);
    var changed = changedCapture(f, Map.of("repositoryEntryDefinitions", Map.of("class", "new rule")),
        "new frozen rules");
    assertNotEquals(full, inputs.compute(changed.semanticRecipe(f.source), lists));
    assertEquals(key, inputs.previews(changed, Map.of("UN.M49", "updated", "OTHER", "external mapping"))
        .authorityPreviewFingerprint("test.snapshot"));
    assertNotEquals(key, inputs.previews(original, Map.of("UN.M49", "first mapping", "OTHER", "changed"))
        .authorityPreviewFingerprint("test.snapshot"));
    // The same inputs remain fully significant in any other provider's preview.
    assertEquals(changed.semanticRecipe(f.source), changed.previewRecipe(inputs.bindings(), "other.provider"));
    assertNotEquals(original.previewRecipe(inputs.bindings(), "other.provider"),
        changed.previewRecipe(inputs.bindings(), "other.provider"));

    var policy = changedCapture(f, Map.of("policy", Map.of("repositoryEntryDefinitions", "retain nested field")),
        "new frozen rules");
    assertNotEquals(key, inputs.previews(policy, lists).authorityPreviewFingerprint("test.snapshot"));
    assertNotEquals(key, SemanticContentFingerprint.inputs(f.source, core, Map.of(), "next compiler", "operands")
        .previews(original, lists).authorityPreviewFingerprint("test.snapshot"));
    ((KimOntologyImpl) f.source.getOntologies().getFirst()).setSourceCode("ontology changed;");
    assertNotEquals(key, SemanticContentFingerprint.inputs(f.source, core, Map.of(), "compiler", "operands")
        .previews(original, lists).authorityPreviewFingerprint("test.snapshot"));
  }
  @Test void delegatedAuthorityChecksTheFrozenDatasetAndCurrentComponentRightsTwice() throws Exception {
    var f = fixture();
    var catalog = capture(f);
    var service = org.mockito.Mockito.mock(ReasonerService.class,org.mockito.Mockito.CALLS_REAL_METHODS);
    org.mockito.Mockito.doReturn("reasoner").when(service).serviceId();
    var component = org.mockito.Mockito.mock(Extensions.ComponentDescriptor.class);
    org.mockito.Mockito.when(component.id()).thenReturn(f.binding.componentUrn());
    org.mockito.Mockito.when(component.version()).thenReturn(f.binding.componentVersion());
    org.mockito.Mockito.when(component.usageRights()).thenReturn(ResourcePrivileges.create("GEOGRAPHY"));
    var registry = org.mockito.Mockito.mock(org.integratedmodelling.klab.components.ComponentRegistry.class);
    org.mockito.Mockito.doReturn(registry).when(service).getComponentRegistry();
    org.mockito.Mockito.doReturn(List.of(component)).when(registry).getInstalledComponents(org.mockito.Mockito.any());
    var bindings = new AuthorityBindings(f.data.resolve("private-cache"));
    var provider = catalog.provider(f.binding,f.request,directory.resolve("owned-private"));
    bindings.configure(f.request,provider,null,true);
    var owl = org.mockito.Mockito.mock(org.integratedmodelling.klab.services.reasoner.owl.OWL.class);
    var concept = new org.integratedmodelling.common.knowledge.ConceptImpl();
    concept.setType(java.util.EnumSet.of(SemanticType.IDENTITY));
    concept.setUrn("geography:Spain");
    org.mockito.Mockito.doReturn(concept).when(owl).getConcept("UN.M49:[Spain]");
    for (var entry : Map.of("worldview",f.source,"capturedAuthorities",catalog,"owl",owl,"authorityBindings",bindings).entrySet()) {
      var field = ReasonerService.class.getDeclaredField(entry.getKey());
      field.setAccessible(true);
      field.set(service,entry.getValue());
    }
    var asset = new Dependency(Kind.AUTHORITY,"reasoner","UN.M49",catalog.dependencyProof(f.binding).proof());
    var check = new DependencyRead(UUID.randomUUID(),"C",asset,null,Use.CHECK);
    var consent = directory.resolve("export.json");
    var expires = System.currentTimeMillis()+300_000;
    var policy = new DependencyAccess.Policy(check.grant(),"issuer","alice","A","C",asset,expires);
    Files.write(consent,json.writeValueAsBytes(List.of(policy)));
    String cert = "d".repeat(64);
    var groups = new java.util.concurrent.atomic.AtomicInteger();
    var after = new java.util.concurrent.atomic.AtomicInteger(Integer.MAX_VALUE);
    var access = new DependencyAccess(consent,request -> {
      assertEquals(new DependencyCheck(check.grant(),cert,"C",asset),request);
      return new DependencyDecision(check.grant(),"issuer","alice","A","C",expires,asset,
          groups.incrementAndGet()<after.get() ? List.of("GEOGRAPHY") : List.of());
    });
    var reply = access.read(service,service,check,cert);
    assertEquals(asset,reply.dependency());
    assertNull(reply.term());
    assertEquals(2,groups.get());
    after.set(4);
    assertThrows(SecurityException.class,() -> access.read(service,service,check,cert));
    after.set(Integer.MAX_VALUE);
    var read = new DependencyRead(check.grant(),"C",asset,"Spain");
    assertEquals(new AuthorityTerm("UN.M49:[Spain]","geography:Spain"),access.read(service,service,read,cert).term());
    org.mockito.Mockito.verify(registry,org.mockito.Mockito.never()).getComponents(org.mockito.Mockito.any());
    Files.write(f.state,json.writeValueAsBytes(new ConfiguredAuthoritySnapshot("fixture-v1","test.snapshot",f.request,
        "successor dataset".getBytes(StandardCharsets.UTF_8))));
    var next = new Fixture(f.data,f.archive,f.state,f.source,f.binding,f.request,
        Map.of("UN.M49",digest(Files.readAllBytes(f.state))));
    var captured = ReasonerService.class.getDeclaredField("capturedAuthorities");
    captured.setAccessible(true);
    captured.set(service,capture(next));
    assertThrows(TwinComposition.Conflict.class,() -> access.read(service,service,check,cert));
    bindings.clear();
  }
  @Test void deterministicConfiguredSnapshotCertifiesContentAndOpaqueStateBytesRemainSignificant() throws Exception {
    var f=fixture(); var catalog=capture(f);
    assertTrue(catalog.certifiesDurableContent(f.source));
    var proof=catalog.dependencyProof(f.binding);
    assertEquals(org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.Kind.SNAPSHOT,proof.kind());
    assertTrue(proof.proof().matches("[a-f0-9]{64}"));assertEquals(Long.MAX_VALUE,proof.expiresAt());

    var original=SemanticContentFingerprint.canonical(catalog.semanticContent(f.source));
    assertArrayEquals(original,SemanticContentFingerprint.canonical(capture(f).semanticContent(f.source)));
    var changed=new ConfiguredAuthoritySnapshot("fixture-v1","test.snapshot",f.request,
        "frozen-vocabulary-with-different-content".getBytes(StandardCharsets.UTF_8));
    Files.write(f.state,json.writeValueAsBytes(changed));
    var next=new Fixture(f.data,f.archive,f.state,f.source,f.binding,f.request,
        Map.of("UN.M49",digest(Files.readAllBytes(f.state))));
    assertFalse(Arrays.equals(original,SemanticContentFingerprint.canonical(capture(next).semanticContent(f.source))));
    assertArrayEquals("frozen-vocabulary-with-different-content".getBytes(StandardCharsets.UTF_8),changed.state());
  }
  @Test void zeroTtlConfiguredStateReplaysFromOwnedArchiveWithoutLiveConfigure()throws Exception{
    var f=fixture();var catalog=capture(f);assertTrue(catalog.supports(f.binding));Files.delete(f.archive);
    var interactive=new java.util.concurrent.atomic.AtomicBoolean();
    var provider=catalog.provider(f.binding,f.request,directory.resolve("owned"),interactive::get);
    assertEquals("test.snapshot",provider.getUrn());
    String id=provider.configure(AuthorityBindings.providerRequest(f.request));
    assertEquals(0,provider.getCachePolicy().identitySeconds());
    assertEquals(Authority.HierarchyStatus.DEFERRED,provider.resolveIdentity(id,"Spain").getHierarchyStatus());
    assertFalse(provider.resolveIdentity(id,"Europe").getSemanticBoundaries().contains("COUNTRY"));
    assertEquals(List.of("Europe"),provider.resolveIdentity(id,"Spain",Authority.ResolutionMode.FULL_HIERARCHY).getParentIds());
    interactive.set(true);assertEquals("Spain",provider.search("Spain",null,id).getFirst().getLabel());
    assertEquals("Spain",provider.reconcile(id,Map.of("name","Spain")).getId());
    assertFalse(Files.exists(directory.resolve("owned/interactive-authority-cache")));
    provider.releaseConfiguration(id);assertThrows(IllegalStateException.class,()->provider.resolveIdentity(id,"Spain"));
  }
  @Test void restoredVocabularySupersedesAnOlderCachedIdentityForTheSameLookup() throws Exception {
    var f = fixture();
    var catalog = capture(f);
    var cache = f.data.resolve("authority-cache");
    var provider = catalog.provider(f.binding, f.request, directory.resolve("seed"));
    var wrapper = new CachedAuthority(provider, cache, true);
    var seedId = wrapper.configure(f.request);
    assertEquals("Spain", wrapper.resolveIdentity(seedId, "Spain").getId());
    wrapper.releaseConfiguration(seedId);
    Path file;
    try (var files = Files.walk(cache)) {
      file = files.filter(Files::isRegularFile).findFirst().orElseThrow();
    }
    var envelope = json.readTree(Files.readAllBytes(file));
    ((com.fasterxml.jackson.databind.node.ObjectNode) envelope.path("value")).put("id", "retired");
    Files.write(file, json.writeValueAsBytes(envelope));
    var retiredFile = file.resolveSibling(CachedAuthority.digest(json.writeValueAsString(List.of("identity", "", "retired"))) + ".json");
    Files.write(retiredFile, json.writeValueAsBytes(envelope));

    var replay = capture(f).provider(f.binding, f.request, directory.resolve("offline"));
    var id = replay.configure(AuthorityBindings.providerRequest(f.request));
    assertEquals("Spain", replay.resolveIdentity(id, "Spain").getId());
    assertNull(replay.resolveIdentity(id, "retired"));
    replay.releaseConfiguration(id);
    var bindings = new AuthorityBindings(cache);
    var owned = bindings.configure(f.request, replay, null, true);
    assertNull(bindings.get("UN.M49").provider().resolveIdentity(owned, "retired"));
    assertEquals("Spain", bindings.get("UN.M49").provider().resolveIdentity(owned, "Spain").getId());
    assertTrue(bindings.persistentCacheFingerprints().isEmpty());
    bindings.clear();
  }
  @Test void configuredSnapshotDistanceUsesFrozenStateBeforeDuringAndAfterInteractiveUse()throws Exception{
    var f=fixture();var catalog=capture(f);Files.delete(f.archive);
    var interactive=new java.util.concurrent.atomic.AtomicBoolean();
    var provider=catalog.provider(f.binding,f.request,directory.resolve("distance-owned"),interactive::get);
    assertTrue(provider.getCapabilities().isSemanticDistanceSupported());
    String id=provider.configure(AuthorityBindings.providerRequest(f.request));
    assertEquals(0,provider.getCachePolicy().identitySeconds());
    assertEquals("Spain",provider.resolveIdentity(id,"Spain").getId());
    assertEquals(Authority.DistanceStatus.COMPATIBLE,provider.semanticDistance(id,"Europe","Spain").status());
    assertEquals(2,provider.semanticDistance(id,"Europe","Spain").distance());
    interactive.set(true);
    var distance=provider.semanticDistance(id,"Europe","Spain");
    assertEquals(Authority.DistanceStatus.COMPATIBLE,distance.status());assertEquals(2,distance.distance());
    interactive.set(false);
    assertEquals(Authority.DistanceStatus.COMPATIBLE,provider.semanticDistance(id,"Europe","Spain").status());
    assertEquals(2,provider.semanticDistance(id,"Europe","Spain").distance());
    assertFalse(Files.exists(directory.resolve("distance-owned/interactive-authority-cache")));
    provider.releaseConfiguration(id);
    assertThrows(IllegalStateException.class,()->provider.semanticDistance(id,"Europe","Spain"));
  }
  @Test void configuredStateRequiresSuccessfulExactProducerProof()throws Exception{
    var f=fixture();
    assertThrows(UnsupportedOperationException.class,()->CapturedAuthorityCatalog.captureRecorded(f.data,f.source,Map.of("UN.M49",0L),CapturedAuthorityCatalog.captureProviderEvidence(f.data)));
    Files.writeString(f.state,"{}");assertThrows(Exception.class,()->capture(f));
  }
  @Test void configuredSnapshotsPersistIndependentlyOfProducerJsonFormatting() throws Exception {
    var original = fixture();
    // Producer bytes are authenticated separately; durable snapshots use canonical value hashes.
    Files.write(original.state, json.writerWithDefaultPrettyPrinter().writeValueAsBytes(
        json.readValue(Files.readAllBytes(original.state), ConfiguredAuthoritySnapshot.class)));
    var f = new Fixture(original.data, original.archive, original.state, original.source,
        original.binding, original.request, Map.of("UN.M49", digest(Files.readAllBytes(original.state))));
    var captured = capture(f);
    var file = directory.resolve("persistent.json");
    captured.writePersistent(file);
    var restored = CapturedAuthorityCatalog.readPersistent(file);
    assertEquals(captured.revision(), restored.revision());
    assertTrue(restored.certifiesDurableContent(f.source));
    Files.delete(f.archive);
    var provider = restored.provider(f.binding, f.request, directory.resolve("restored"));
    var id = provider.configure(AuthorityBindings.providerRequest(f.request));
    assertEquals("Spain", provider.resolveIdentity(id, "Spain").getId());
    provider.releaseConfiguration(id);
    var tree = json.readTree(Files.readAllBytes(file));
    ((com.fasterxml.jackson.databind.node.ObjectNode) tree.path("configuredSnapshots")
        .path("UN.M49").path("snapshot")).put("state", Base64.getEncoder().encodeToString("tampered".getBytes(StandardCharsets.UTF_8)));
    Files.write(file, json.writeValueAsBytes(tree));
    assertThrows(java.io.IOException.class, () -> CapturedAuthorityCatalog.readPersistent(file));
  }
  @Test void configuredCodelistsReplayWithoutConfigureOrInteractiveFallbackAndObeyRelease()throws Exception{
    var f=fixture();var catalog=capture(f);Files.delete(f.archive);
    var provider=catalog.provider(f.binding,f.request,directory.resolve("codelist-offline"),()->false);
    var id=provider.configure(AuthorityBindings.providerRequest(f.request));
    var definitions=provider.getCodelistDefinitions(id);
    assertEquals(1,definitions.get("countries").codelist().size());
    assertEquals("UN.M49",definitions.get("countries").codelist().getAuthorityId());
    assertFalse(definitions.get("countries").acceptsProposals());
    assertEquals(definitions.keySet(),provider.getCodelists(id).keySet());
    assertThrows(IllegalStateException.class,()->provider.getCodelistDefinitions("wrong"));
    provider.releaseConfiguration(id);
    assertThrows(IllegalStateException.class,()->provider.getCodelistDefinitions(id));
    assertFalse(Files.exists(directory.resolve("codelist-offline/interactive-authority-cache")));
  }
  @Test void missingConfiguredSnapshotCannotCertifyAnUnusedBridge()throws Exception{
    var f=fixture();Files.delete(f.state);
    assertThrows(UnsupportedOperationException.class,()->CapturedAuthorityCatalog.captureRecorded(f.data,f.source,Map.of("UN.M49",0L),CapturedAuthorityCatalog.captureProviderEvidence(f.data),Map.of()));
  }
  @Test void changedConfigurationAndArtifactRemainRejected()throws Exception{
    var f=fixture();var catalog=capture(f);
    var changed=new Authority.ConfigurationRequest("w","UN.M49","w:Identity",Map.of("urn","test.snapshot","catalog","different"));
    assertThrows(UnsupportedOperationException.class,()->catalog.provider(f.binding,changed,directory.resolve("bad")));
    Files.writeString(f.archive,"changed");assertThrows(UnsupportedOperationException.class,()->capture(f));
  }

  @Test void failedSnapshotRestoreRetainsTheAcceptedProviderAndGeneration()throws Exception{
    var fixture=fixture();var current=new java.util.concurrent.atomic.AtomicReference<>(fixture);
    record State(Authority provider,String id) implements AutoCloseable {
      public void close(){provider.releaseConfiguration(id);}
    }
    try(var coordinator=new CandidatePublicationCoordinator<String,State>((input,cancellation)->{
      var f=current.get();var catalog=capture(f);
      var provider=catalog.provider(f.binding,f.request,directory.resolve(input.payload()));
      var id=provider.configure(AuthorityBindings.providerRequest(f.request));
      return new CandidatePublicationCoordinator.Result<>(new State(provider,id),CandidatePublicationCoordinator.LogicalStatus.VALID,true,List.of());
    }, input->true)){
      coordinator.submit(new CandidatePublicationCoordinator.Input<>(Map.of("worldview","good"),List.of("worldview"),"dependencies","configuration","good",CandidatePublicationCoordinator.BeanStatus.VALID,List.of()));
      assertTrue(coordinator.awaitIdle(java.time.Duration.ofSeconds(10)));
      var bad=new ConfiguredAuthoritySnapshot("fixture-v1","test.snapshot",fixture.request,"invalid-state".getBytes(StandardCharsets.UTF_8));
      Files.write(fixture.state,json.writeValueAsBytes(bad));
      current.set(new Fixture(fixture.data,fixture.archive,fixture.state,fixture.source,fixture.binding,fixture.request,Map.of("UN.M49",digest(Files.readAllBytes(fixture.state)))));
      coordinator.submit(new CandidatePublicationCoordinator.Input<>(Map.of("worldview","bad"),List.of("worldview"),"dependencies","configuration","bad",CandidatePublicationCoordinator.BeanStatus.VALID,List.of()));
      assertTrue(coordinator.awaitIdle(java.time.Duration.ofSeconds(10)));
      assertEquals(CandidatePublicationCoordinator.LogicalStatus.FAILED,coordinator.status().logicalStatus());
      assertEquals(1,coordinator.status().acceptedGeneration());assertEquals(Map.of("worldview","good"),coordinator.status().acceptedSources());
      try(var lease=coordinator.accepted().orElseThrow()){
        assertEquals("Spain",lease.state().provider.resolveIdentity(lease.state().id,"Spain").getId());
      }
    }
  }
}
