package org.integratedmodelling.klab.services.reasoner.internal;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.security.*;
import java.time.Clock;
import java.util.*;
import java.util.jar.*;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.api.services.ConfiguredAuthoritySnapshot;
import org.integratedmodelling.klab.api.services.SnapshottingAuthority;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions.ComponentDescriptor;

/** Immutable public-provider catalog. Configured snapshots restore offline for candidates and
 * accepted lookups. Legacy providers replay responses; accepted runtimes may opt into their live
 * operations using owned archives. Capture itself never configures providers. */
public final class CapturedAuthorityCatalog {
  private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
  private final Map<String, Provider> providers;
  private final Map<String, byte[]> records, documentation, codelists;
  private final Map<String, byte[]> validatedRequests;
  private final String revision;
  private record FrozenConfiguredSnapshot(ConfiguredAuthoritySnapshot snapshot, String contentSha256) {}
  private final Map<String, FrozenConfiguredSnapshot> configuredSnapshots;
  public record ProviderEvidence(String implementation, String componentSha256, String policySha256, String metadataSha256) {}
  private record Provider(ComponentDescriptor component, String className, String providerUrn, String implementation,
      Authority.CachePolicy policy, Set<String> boundaries, byte[] capabilities, byte[] seeds, byte[] archive, boolean snapshotCapable, boolean subsumptionSupported) {}

  @com.fasterxml.jackson.annotation.JsonIgnoreProperties("updateable")
  private abstract static class ComponentWireMixin {}

  public static CapturedAuthorityCatalog empty() { return new CapturedAuthorityCatalog(Map.of(), Map.of(), Map.of(), Map.of(), Map.of()); }
  private CapturedAuthorityCatalog(Map<String, Provider> providers, Map<String, byte[]> records,
      Map<String, byte[]> documentation, Map<String, byte[]> codelists, Map<String, byte[]> validatedRequests) {
    this(providers, records, documentation, codelists, validatedRequests, Map.of());
  }
  private CapturedAuthorityCatalog(Map<String, Provider> providers, Map<String, byte[]> records,
      Map<String, byte[]> documentation, Map<String, byte[]> codelists, Map<String, byte[]> validatedRequests,
      Map<String, FrozenConfiguredSnapshot> configuredSnapshots) {
    this.configuredSnapshots = Map.copyOf(configuredSnapshots);
    this.providers = Map.copyOf(providers); this.records = freeze(records);
    this.documentation = freeze(documentation); this.codelists = freeze(codelists); this.validatedRequests = freeze(validatedRequests);
    var manifest = new TreeMap<String, String>();
    providers.forEach((urn, p) -> manifest.put("provider:" + urn, p.implementation() + ":" + digest(bytes(p.boundaries().stream().sorted().toList())) + ":" + canonicalMetadataDigest(p.capabilities())
        + ":" + canonicalMetadataDigest(p.seeds()) + ":" + digest(bytes(p.component())) + ":" + digest(bytes(p.policy()))));
    this.records.forEach((k, v) -> manifest.put("response:" + k, digest(v)));
    this.configuredSnapshots.forEach((k, v) -> manifest.put("configured-snapshot:" + k, v.contentSha256()));
    this.documentation.forEach((k, v) -> manifest.put("documentation:" + k, digest(v)));
    this.codelists.forEach((k, v) -> manifest.put("codelist:" + k, digest(v)));
    this.validatedRequests.forEach((k, v) -> manifest.put("validated-request:" + k, digest(v)));
    revision = digest(bytes(manifest));
  }
  private static Map<String, byte[]> freeze(Map<String, byte[]> source) {
    var owned = new LinkedHashMap<String, byte[]>(); source.forEach((k, v) -> owned.put(k, v.clone()));
    return Collections.unmodifiableMap(owned);
  }
  public String revision() { return revision; }
  static String implementationRevision(Authority authority) {
    return authority instanceof CapturedAuthorityCatalog.Snapshot frozen ? frozen.provider.implementation() : null;
  }

  static boolean replayableConfiguration(Authority authority) {
    return authority instanceof SnapshottingAuthority
        || authority instanceof CapturedAuthorityCatalog.Snapshot frozen && frozen.hasConfiguredSnapshot();
  }

  /** Add only successful immutable answers from an owned refresh; original provider proof stays fixed. */
  CapturedAuthorityCatalog refreshed(Path state) throws Exception {
    var answers = new LinkedHashMap<>(records);
    var docs = new LinkedHashMap<>(documentation);
    var cache = state.resolve("authority-cache");
    long now = Clock.systemUTC().millis();
    if (Files.isDirectory(cache)) try (var files = Files.walk(cache)) {
      for (var file : files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".json")).toList()) {
        var entry = AuthorityCache.readForCapture(cache, file, now);
        if (entry == null || entry.expires() != Long.MAX_VALUE) continue;
        var entryDocs = new LinkedHashMap<String, byte[]>();
        try {
          refreshDocuments(entry.value(), state, docs, entryDocs);
        } catch (IOException | IllegalArgumentException unusable) {
          continue;
        }
        answers.put(entry.key(), entry.bytes());
        docs.putAll(entryDocs);
      }
    }
    return new CapturedAuthorityCatalog(providers, answers, docs, codelists, validatedRequests, configuredSnapshots);
  }

  private static void refreshDocuments(JsonNode value, Path state, Map<String, byte[]> existing,
      Map<String, byte[]> result) throws IOException {
    if (value.isArray()) {
      for (var item : value) refreshDocuments(item, state, existing, result);
      return;
    }
    for (var location : value.path("documentation")) {
      String name = location.textValue();
      var uri = URI.create(name);
      if (!"file".equals(uri.getScheme()) || result.containsKey(name)) continue;
      boolean optional = CapturedDocumentation.isPubChemGif(uri);
      var previous = existing.get(name);
      if (previous != null && previous.length > 0) continue;
      try {
        var original = Path.of(uri);
        var path = original.toRealPath();
        if ((!path.startsWith(Path.of(System.getProperty("java.io.tmpdir")).toRealPath())
            && !path.startsWith(state.toRealPath()) && !CapturedDocumentation.inPubChemCache(original, path))
            || !Files.isRegularFile(path) || Files.size(path) > 4L * 1024 * 1024)
          throw new IOException("Provider documentation is outside the owned capture boundary");
        var contents = Files.readAllBytes(path);
        result.put(name, optional && (contents.length == 0 || !CapturedDocumentation.matchesContentAddress(uri, digest(contents)))
            ? new byte[0] : contents);
      } catch (NoSuchFileException missing) {
        if (!optional) throw missing;
        result.put(name, new byte[0]);
      }
    }
  }
  private record PersistentSnapshot(int format, String revision, Map<String, Provider> providers,
      Map<String, byte[]> records, Map<String, byte[]> documentation, Map<String, byte[]> codelists,
      Map<String, byte[]> validatedRequests, Map<String, FrozenConfiguredSnapshot> configuredSnapshots) {}

  /** Already validated, owned value data. Reading this format never constructs a provider. */
  void writePersistent(Path file) throws IOException {
    var mapper = JacksonConfiguration.newObjectMapper().addMixIn(ComponentDescriptor.class, ComponentWireMixin.class);
    // Search/reconciliation TTLs must not make immutable identity captures unusable at restart.
    var durableRecords = new LinkedHashMap<String, byte[]>();
    for (var entry : records.entrySet())
      if (JSON.readTree(entry.getValue()).path("expires").asLong() == Long.MAX_VALUE)
        durableRecords.put(entry.getKey(), entry.getValue());
    var durable = new CapturedAuthorityCatalog(providers, durableRecords, documentation, codelists,
        validatedRequests, configuredSnapshots);
    Files.write(file, mapper.writeValueAsBytes(new PersistentSnapshot(1, durable.revision(), providers, durableRecords,
        documentation, codelists, validatedRequests, configuredSnapshots)));
  }

  static CapturedAuthorityCatalog readPersistent(Path file) throws Exception {
    return readPersistent(file, false);
  }

  static CapturedAuthorityCatalog readPersistent(Path file, boolean requireComplete) throws Exception {
    if (Files.size(file) > 256L * 1024 * 1024) throw new IOException("Authority capture exceeds cache limit");
    var mapper = JacksonConfiguration.newObjectMapper().addMixIn(ComponentDescriptor.class, ComponentWireMixin.class);
    var snapshot = mapper.readValue(Files.readAllBytes(file), PersistentSnapshot.class);
    if (snapshot.format() != 1) throw new IOException("Unknown authority capture format");
    var result = new CapturedAuthorityCatalog(snapshot.providers(), snapshot.records(), snapshot.documentation(),
        snapshot.codelists(), snapshot.validatedRequests(), snapshot.configuredSnapshots());
    if (!result.revision().equals(snapshot.revision())) throw new IOException("Authority capture checksum mismatch");
    for (var provider : result.providers.values()) {
      var md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(provider.archive()));
      if (!md5.equalsIgnoreCase(provider.component().fileHash())
          || !provider.implementation().endsWith(":" + digest(provider.archive())))
        throw new IOException("Authority capture archive checksum mismatch");
    }
    for (var snapshotEntry : result.configuredSnapshots.values())
      if (!digest(bytes(snapshotEntry.snapshot())).equals(snapshotEntry.contentSha256()))
        throw new IOException("Authority configured snapshot checksum mismatch");
    return result.usableResponses(Clock.systemUTC().millis(), requireComplete);
  }

  /** After verifying the whole capture, an older writer's unusable answers can seed a refresh.
   * Only a complete, verified capture can satisfy an exact input without another compilation. */
  CapturedAuthorityCatalog usableResponses(long now, boolean requireComplete) {
    Map<String, byte[]> usable = null;
    for (var entry : records.entrySet()) {
      if (AuthorityCache.decode(entry.getKey(), entry.getValue(), now) != null) continue;
      if (requireComplete) return null;
      if (usable == null) usable = new LinkedHashMap<>(records);
      usable.remove(entry.getKey());
    }
    return usable == null ? this : new CapturedAuthorityCatalog(
        providers, usable, documentation, codelists, validatedRequests, configuredSnapshots);
  }
  /** Only deterministic restored providers certify unseen answers across process restarts.
   * Legacy interactive providers remain enabled, but cannot issue a durable content certificate. */
  boolean certifiesDurableContent(Worldview worldview) {
    return worldview.getAuthorityBindings().stream().allMatch(binding -> {
      var provider = providers.get(binding.provider().urn());
      return supports(binding) && provider.snapshotCapable()
          && configuredSnapshots.containsKey(binding.localId());
    });
  }

  /** Typed semantic projection. Admission rights, TTLs and installation bookkeeping stay
   * independently enforced, but do not redefine unchanged semantic content. */
  Object semanticContent(Worldview worldview) {
    return semanticContent(worldview.getAuthorityBindings(), null);
  }

  /** Only a preview may substitute its own independently keyed rule inputs. All other
   * bindings contribute exactly the same fields as in the accepted static recipe. */
  Map<String,Object> previewRecipe(Collection<Worldview.AuthorityBinding> bindings, String providerUrn) {
    return semanticContent(bindings, Objects.requireNonNull(providerUrn));
  }

  private static Authority.ConfigurationRequest previewRequest(Authority.ConfigurationRequest request) {
    var parameters = new LinkedHashMap<>(request.parameters());
    parameters.remove("repositoryEntryDefinitions");
    return new Authority.ConfigurationRequest(request.worldview(), request.name(), request.rootIdentity(), parameters);
  }

  private Map<String,Object> semanticContent(Collection<Worldview.AuthorityBinding> bindings, String previewProvider) {
    var result = new TreeMap<String,Object>();
    for (var binding : bindings.stream()
        .sorted(Comparator.comparing(Worldview.AuthorityBinding::localId)).toList()) {
      var p = providers.get(binding.provider().urn());
      if (!supports(binding)) throw unresolved("unproved fingerprint provider " + binding.localId());
      try {
        var request = JSON.readValue(validatedRequests.get(binding.localId()), Authority.ConfigurationRequest.class);
        var stored = configuredSnapshots.get(binding.localId());
        var snapshot = stored == null ? null : stored.snapshot();
        boolean own = p.providerUrn().equals(previewProvider);
        Object frozen = snapshot == null ? null : Arrays.asList(snapshot.format(), snapshot.providerUrn(),
            own ? previewRequest(snapshot.request()) : snapshot.request(), own ? null : digest(snapshot.state()));
        var fields = new ArrayList<Object>(Arrays.asList(p.providerUrn(), p.className(), p.implementation(),
            digest(p.archive()), p.boundaries().stream().sorted().toList(),
            JSON.readValue(p.capabilities(), Object.class), JSON.readValue(p.seeds(), Object.class),
            p.policy().revision(), own ? previewRequest(request) : request, frozen));
        result.put(binding.localId(), fields);
        if (previewProvider != null) continue; // Static recipes always exclude mutable answer corpora.
        var responses = new TreeMap<String,Object>();
        String fingerprint = digest(bytes(List.of("authority-cache-v2", request.worldview(), request.name(),
            request.rootIdentity(), request.parameters(), binding.provider().urn(), p.implementation(), p.policy())));
        String prefix = segment("wv", request.worldview()) + "/" + segment("configuration", request.name()) + "/" + fingerprint + "/";
        for (var response : records.entrySet()) if (response.getKey().startsWith(prefix)) {
          String leaf = response.getKey().substring(prefix.length());
          if (!leaf.matches("[a-f0-9]{64}\\.json")) throw unresolved("invalid fingerprint response leaf");
          responses.put(leaf, JSON.convertValue(JSON.readTree(response.getValue()).get("value"), Object.class));
        }
        fields.add(responses);
      } catch (IOException error) { throw new IllegalArgumentException("Invalid captured semantic authority content", error); }
    }
    return result;
  }
  /** Static accepted recipe. Mutable answer corpora are scoped dependencies, not global identity. */
  Object semanticRecipe(Worldview worldview) {
    @SuppressWarnings("unchecked") var full=(Map<String,Object>)semanticContent(worldview);
    var result=new TreeMap<String,Object>();
    full.forEach((name,value)-> {
      var fields=new ArrayList<>((List<?>)value);
      fields.remove(fields.size()-1); // typed captured response corpus, retained separately below
      result.put(name,fields);
    });
    return result;
  }
  public org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.AuthorityUse
      dependencyProof(Worldview.AuthorityBinding binding) {
    var snapshot=configuredSnapshots.get(binding.localId());
    if(supports(binding) && snapshot!=null && providers.get(binding.provider().urn()).snapshotCapable()) {
      var p=providers.get(binding.provider().urn());
      String proof=digest(SemanticContentFingerprint.canonical(Arrays.asList(p.implementation(),p.policy().revision(),
          JSON.convertValue(snapshot.snapshot().request(),Object.class),snapshot.snapshot().format(),
          snapshot.snapshot().providerUrn(),digest(snapshot.snapshot().state()))));
      return new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.AuthorityUse(
          binding.localId(),org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.Kind.SNAPSHOT,
          proof,Long.MAX_VALUE);
    }
    return new org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.AuthorityUse(
        binding.localId(),org.integratedmodelling.klab.api.services.reasoner.objects.SemanticDependencyWitness.Kind.UNVERSIONED,null,0);
  }
  /** Expired provider responses need a fresh capture before compiling another candidate. */
  public boolean hasExpiredResponses() {
    for (var response : records.values()) {
      try { if (JSON.readTree(response).path("expires").asLong() <= Clock.systemUTC().millis()) return true; }
      catch (IOException malformed) { return true; }
    }
    return false;
  }

  /** Lifetime of this owned corpus; this is not evidence of a fresh provider response. */
  public long sourceCaptureExpiresAt() {
    long expiry = Long.MAX_VALUE;
    for (var response : records.values()) {
      try { expiry = Math.min(expiry, JSON.readTree(response).path("expires").asLong()); }
      catch (IOException malformed) { return 0; }
    }
    return expiry;
  }

  /** Owned public descriptors for discovery; callers cannot mutate the captured catalog. */
  public List<ComponentDescriptor> components() {
    var mapper = JacksonConfiguration.newObjectMapper().addMixIn(ComponentDescriptor.class, ComponentWireMixin.class);
    var result = new TreeMap<String, ComponentDescriptor>();
    for (var provider : providers.values()) {
      var component = provider.component();
      result.putIfAbsent(component.id(), mapper.convertValue(component, ComponentDescriptor.class));
    }
    return List.copyOf(result.values());
  }

  /** Include each bound public component once, even when it backs multiple local authorities. */
  public List<CapturedAuthorityWebUi> webUi(Worldview worldview) {
    var byComponent = new TreeMap<String, Set<String>>();
    for (var binding : worldview.getAuthorityBindings()) {
      if (supports(binding)) {
        byComponent.computeIfAbsent(binding.componentUrn(), id -> new TreeSet<>()).add(binding.provider().urn());
      }
    }
    var result = new ArrayList<CapturedAuthorityWebUi>();
    byComponent.forEach((id, urns) -> {
      var provider = providers.get(urns.iterator().next());
      String revision = "sha256-" + digest(provider.archive());
      try {
        result.add(CapturedAuthorityWebUi.read(id, revision, urns, provider.archive()));
      } catch (Exception | LinkageError failure) {
        result.add(CapturedAuthorityWebUi.withoutPages(id, revision, urns));
        org.integratedmodelling.common.logging.Logging.INSTANCE.warn(
            "Unable to read the accepted authority dashboard for " + id + " (" + failure.getClass().getSimpleName() + ")");
      }
    });
    return List.copyOf(result);
  }

  /** Read a previously captured local Reasoner data directory, with its original public rights. */
  public static CapturedAuthorityCatalog capture(Path data) throws Exception {
    var sourceFile = data.resolve("captured-authority-state/source.json");
    var proofFile = data.resolve("captured-authority-state/proof.json");
    if (!Files.exists(sourceFile) && !Files.exists(proofFile)) return captureRaw(data);
    if (!Files.isRegularFile(sourceFile) || !Files.isRegularFile(proofFile)) throw unresolved("authority capture source/proof is incomplete");
    byte[] source = Files.readAllBytes(sourceFile); var proof = JSON.readTree(Files.readAllBytes(proofFile));
    if (!digest(source).equals(proof.path("inputSha256").asText())) throw unresolved("authority capture source differs from its successful producer input");
    var bindings = JSON.convertValue(proof.get("authorityVersions"), new com.fasterxml.jackson.core.type.TypeReference<Map<String, Long>>() {});
    if (bindings == null) throw unresolved("authority capture has no successful configured-binding proof");
    var evidence = JSON.convertValue(proof.get("providerEvidence"), new com.fasterxml.jackson.core.type.TypeReference<Map<String, ProviderEvidence>>() {});
    if (evidence == null) throw unresolved("authority capture has no configured provider provenance");
    var snapshotHashes = proof.has("configuredSnapshots") ? JSON.convertValue(proof.get("configuredSnapshots"),
        new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() {}) : Map.<String,String>of();
    return captureRecorded(data, JacksonConfiguration.newObjectMapper().readValue(source, Worldview.class), bindings, evidence, snapshotHashes);
  }
  private static CapturedAuthorityCatalog captureRaw(Path data) throws Exception {
    return captureRaw(data, null);
  }
  private static Map<String, Provider> readProviders(Path data) throws Exception {
    var mutableComponents = data.resolve("components");
    var immutableComponents = data.resolve("captured-authority-state/provider-components");
    boolean hasImmutableComponents = Files.isRegularFile(immutableComponents.resolve("catalog.json"));
    var components = hasImmutableComponents ? immutableComponents : mutableComponents;
    var metadata = components.resolve("catalog.json");
    if (!Files.isRegularFile(metadata)) return Map.of();
    var mapper = JacksonConfiguration.newObjectMapper().addMixIn(ComponentDescriptor.class, ComponentWireMixin.class);
    var descriptors = mapper.readValue(Files.readAllBytes(metadata), ComponentDescriptor[].class);
    if (hasImmutableComponents) verifyRegisteredComponents(mutableComponents, descriptors, mapper);
    var providers = new LinkedHashMap<String, Provider>();
    for (var descriptor : descriptors) {
      if (descriptor.authorities().isEmpty()) continue;
      // The current anonymous fixture only has public components. Never infer private grants.
      var rights = mapper.valueToTree(descriptor.usageRights());
      if (rights == null || !rights.path("public").asBoolean(false))
        throw unresolved("non-public component requires a captured authorized principal: " + descriptor.id());
      Path artifact = components.resolve("plugins").resolve(descriptor.sourceArchive().getName());
      byte[] archive = Files.readAllBytes(artifact);
      if (!HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(archive)).equals(descriptor.fileHash()))
        throw unresolved("installed component content disagrees with its descriptor: " + descriptor.id());
      for (String className : CapturedProviderImplementations.discover(artifact, descriptor)) {
      var loader = new CapturedLoader(archive, className.substring(0, className.lastIndexOf('.') + 1));
      Authority instance = null;
      try {
        var type = loader.loadClass(className);
        instance = (Authority)type.getConstructor().newInstance();
        var annotation = type.getAnnotation(org.integratedmodelling.klab.api.services.reasoner.Authority.class);
        if (annotation == null || !annotation.urn().equals(instance.getUrn())) throw unresolved("provider annotation mismatch");
        boolean snapshotCapable = instance instanceof SnapshottingAuthority;
        if (!snapshotCapable && !CapturedProviderImplementations.legacy(descriptor, className))
          throw unresolved("provider requires a configured snapshot capability: " + descriptor.id());
        var advertised = descriptor.authorities().stream().filter(a -> a.urn().equals(annotation.urn())).findFirst().orElseThrow();
        if (!advertised.version().toString().equals(annotation.version())) throw unresolved("provider version mismatch");
        boolean configuredCodelists = type.getMethod("getCodelists", String.class).getDeclaringClass() != Authority.class
            || type.getMethod("getCodelistDefinitions", String.class).getDeclaringClass() != Authority.class;
        if (configuredCodelists && !snapshotCapable)
          throw unresolved("configuration-dependent provider codelists need an explicit frozen response");
        var capabilities = mapper.valueToTree(instance.getCapabilities());
        ((com.fasterxml.jackson.databind.node.ObjectNode)capabilities).put("subAuthoritiesSearchFilters", instance.getCapabilities().areSubAuthoritiesSearchFilters());
        var record = new Provider(mapper.convertValue(descriptor, ComponentDescriptor.class), className, instance.getUrn(),
            className + ":" + annotation.version() + ":" + digest(archive), instance.getCachePolicy(),
            Set.copyOf(instance.getSemanticBoundaries()), mapper.writeValueAsBytes(capabilities),
            mapper.writeValueAsBytes(configuredCodelists ? Map.of() : instance.getCodelistDefinitions(null)), archive, snapshotCapable,
            type.getMethod("subsumption", String.class, String.class, String.class).getDeclaringClass() != Authority.class);
        if (providers.put(instance.getUrn(), record) != null) throw unresolved("duplicate provider: " + instance.getUrn());
      } finally {
        try { if (instance != null) closeOwnedProvider(instance); }
        finally { loader.clear(); }
      }
      }
    }
    return providers;
  }

  private static CapturedAuthorityCatalog captureRaw(Path data, Map<String, String> producerHashes) throws Exception {
    var providers = readProviders(data);
    if (providers.isEmpty()) return empty();
    var records = new LinkedHashMap<String, byte[]>(); var documents = new LinkedHashMap<String, byte[]>();
    var ownedDocuments = CapturedDocumentation.read(data.resolve("captured-authority-state"));
    // An immutable transport must never discover replacement bytes through original URLs.
    // Empty means reject any file documentation URI until its owned manifest is supplied.
    if (ownedDocuments == null && (Files.isRegularFile(data.resolve("captured-authority-state/provider-components/catalog.json"))
        || Files.exists(data.resolve("captured-authority-state/proof.json")))) ownedDocuments = Map.of();
    var cache = data.resolve("authority-cache"); long total = 0;
    long now = Clock.systemUTC().millis();
    if (Files.isDirectory(cache)) try (var paths = Files.walk(cache)) {
      for (var file : paths.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
        var entry = AuthorityCache.readForCapture(cache, file, now);
        if (entry == null) continue;
        var entryDocuments = new LinkedHashMap<String, byte[]>();
        try {
          captureDocuments(entry.value(), entryDocuments, documents, ownedDocuments);
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException unusable) {
          continue;
        }
        total += entry.bytes().length;
        if (total > 256L * 1024 * 1024) throw unresolved("provider capture exceeds total limit");
        records.put(entry.key(), entry.bytes());
        documents.putAll(entryDocuments);
      }
    }
    var ledgers = new LinkedHashMap<String, byte[]>(); var ledger = data.resolve("authority-codelists");
    if (Files.isDirectory(ledger)) try (var paths = Files.list(ledger)) {
      for (var file : paths.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".json")).sorted().toList())
        ledgers.put(file.getFileName().toString(), Files.readAllBytes(file));
    }
    var snapshots = new TreeMap<String, FrozenConfiguredSnapshot>();
    Path snapshotRoot = data.resolve("captured-authority-state/configured-snapshots"); long snapshotBytes = 0;
    if (Files.isDirectory(snapshotRoot)) try (var paths = Files.list(snapshotRoot)) {
      for (var file : paths.filter(Files::isRegularFile).sorted().toList()) {
        if (Files.isSymbolicLink(file) || Files.size(file) > 48L * 1024 * 1024)
          throw unresolved("configured snapshot exceeds file bounds");
        snapshotBytes += Files.size(file);
        if (snapshotBytes > 384L * 1024 * 1024) throw unresolved("configured snapshots exceed total bounds");
        var contents = Files.readAllBytes(file);
        var snapshot = JSON.readValue(contents, ConfiguredAuthoritySnapshot.class);
        // Authenticate the exact producer bytes, then retain a canonical value hash that
        // survives serialization into the persistent catalog.
        if (producerHashes != null && snapshot != null
            && !digest(contents).equals(producerHashes.get(snapshot.request().name())))
          throw unresolved("configured snapshot differs from its successful producer proof");
        if (snapshot == null || !file.getFileName().toString().equals(digest(snapshot.request().name().getBytes(java.nio.charset.StandardCharsets.UTF_8))+".json")
            || snapshots.putIfAbsent(snapshot.request().name(), new FrozenConfiguredSnapshot(snapshot, digest(bytes(snapshot)))) != null)
          throw unresolved("invalid configured snapshot identity");
      }
    }
    return new CapturedAuthorityCatalog(providers, records, documents, ledgers, Map.of(), snapshots);
  }
  /** Registration rewrites installation bookkeeping, not the proved configuration contract.
   * Immutable proof metadata remains byte-pinned; current permissions/contributions and actual
   * installed code must still match before that snapshot can serve authority requests. */
  private static void verifyRegisteredComponents(Path currentRoot, ComponentDescriptor[] proved,
      ObjectMapper mapper) throws Exception {
    var file = currentRoot.resolve("catalog.json");
    if (!Files.isRegularFile(file)) throw unresolved("registered component catalog is unavailable");
    var registered = mapper.readValue(Files.readAllBytes(file), ComponentDescriptor[].class);
    for (var expected : proved) {
      if (expected.authorities().isEmpty()) continue;
      var matches = Arrays.stream(registered).filter(c -> c.id().equals(expected.id())).toList();
      if (matches.size() != 1 || !Arrays.equals(componentContract(matches.getFirst(), mapper), componentContract(expected, mapper)))
        throw unresolved("registered provider permissions or configuration contract changed: " + expected.id());
      var actual = matches.getFirst();
      if (actual.sourceArchive() == null || expected.sourceArchive() == null)
        throw unresolved("registered provider has no archive: " + expected.id());
      var installed = currentRoot.resolve("plugins").resolve(actual.sourceArchive().getName());
      var frozen = currentRoot.getParent().resolve("captured-authority-state/provider-components/plugins").resolve(expected.sourceArchive().getName());
      if (!digest(Files.readAllBytes(installed)).equals(digest(Files.readAllBytes(frozen))))
        throw unresolved("registered provider archive differs from immutable successful proof: " + expected.id());
    }
  }
  private static byte[] componentContract(ComponentDescriptor descriptor, ObjectMapper mapper) throws Exception {
    var tree = (com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(descriptor);
    // These fields identify installation location/update bookkeeping, not provider behavior,
    // version, permissions, advertised authority contracts or contribution definitions.
    tree.remove(List.of("sourceArchive", "timestamp", "latestVersionTimestamp", "updateStatus", "sourceServiceId", "updateable"));
    return bytes(JSON.convertValue(tree, Object.class));
  }
  /** The producer must supply the exact source and bindings successfully configured by its real compiler.
   * Response cache presence alone is insufficient proof for a configuration that fetched no identities. */
  public static CapturedAuthorityCatalog captureRecorded(Path data, Worldview source,
      Map<String, Long> successfullyConfiguredBindings, Map<String, ProviderEvidence> configuredProviderEvidence) throws Exception {
    return captureRecorded(data, source, successfullyConfiguredBindings, configuredProviderEvidence, Map.of());
  }
  public static CapturedAuthorityCatalog captureRecorded(Path data, Worldview source,
      Map<String, Long> successfullyConfiguredBindings, Map<String, ProviderEvidence> configuredProviderEvidence,
      Map<String, String> configuredSnapshotHashes) throws Exception {
    var captured = captureRaw(data, configuredSnapshotHashes); var requests = new LinkedHashMap<String, byte[]>();
    if (configuredSnapshotHashes == null || !configuredSnapshotHashes.keySet().equals(captured.configuredSnapshots.keySet()))
      throw unresolved("configured snapshots differ from successful producer proof");
    if (!source.getAuthorityBindings().stream().map(Worldview.AuthorityBinding::localId).toList()
        .containsAll(captured.configuredSnapshots.keySet())) throw unresolved("unbound configured snapshot");
    var currentEvidence = providerEvidence(captured.providers);
    for (var binding : source.getAuthorityBindings()) {
      if (!successfullyConfiguredBindings.containsKey(binding.localId())
          || successfullyConfiguredBindings.get(binding.localId()) < 0) throw unresolved("configuration has no successful producer proof: " + binding.localId());
      var providerUrn = binding.provider().urn();
      if (configuredProviderEvidence == null || !Objects.equals(currentEvidence.get(providerUrn), configuredProviderEvidence.get(providerUrn))
          || !currentEvidence.containsKey(providerUrn))
        throw unresolved("provider implementation or configuration metadata differs from successful producer proof: " + binding.localId());
      var declaration = source.allConceptStatements().stream().filter(statement ->
          binding.localId().equals(statement.getAuthorityRequired())
          && (statement.getNamespace() + ":" + statement.getUrn()).equals(binding.rootIdentity())).findFirst().orElseThrow();
      var request = new Authority.ConfigurationRequest(source.getUrn(), binding.localId(), binding.rootIdentity(), declaration.getAuthorityParameters());
      var provider = captured.providers.get(providerUrn);
      var frozenSnapshot = captured.configuredSnapshots.get(binding.localId());
      var snapshot = frozenSnapshot == null ? null : frozenSnapshot.snapshot();
      if (provider.snapshotCapable() && (snapshot == null || !snapshot.providerUrn().equals(providerUrn)
          || !snapshot.request().equals(AuthorityBindings.providerRequest(request))))
        throw unresolved("configured snapshot is absent or changed: " + binding.localId());
      if (!provider.snapshotCapable() && snapshot != null) throw unresolved("provider cannot restore configured state");
      long revision = request.parameters().containsKey("repository")
          ? AuthorityCodelists.publishedRevision(AuthorityRepositories.frozen(declaration))
          : captured.ledgerRevision(request);
      if (revision != successfullyConfiguredBindings.get(binding.localId()))
        throw unresolved("authority codelists differ from successful producer revision: " + binding.localId());
      requests.put(binding.localId(), bytes(request));
    }
    return new CapturedAuthorityCatalog(captured.providers, captured.records, captured.documentation, captured.codelists, requests, captured.configuredSnapshots);
  }

  private long ledgerRevision(Authority.ConfigurationRequest request) throws IOException {
    String key = request.worldview() + "\0" + request.name() + "\0"
        + request.rootIdentity() + "\0" + request.parameters().get("urn");
    byte[] ledger = codelists.get(CachedAuthority.digest(key) + ".json");
    if (ledger == null) return 0;
    var state = JSON.readValue(ledger, AuthorityCodelists.State.class);
    if (state == null || state.proposals() == null || state.revision() < 0)
      throw unresolved("invalid captured authority ledger: " + request.name());
    return state.revision();
  }
  /** Capture this before the real producer configures providers; retain it with its successful result.
   * Reading current metadata later is not evidence that an earlier producer configured that code. */
  public static Map<String, ProviderEvidence> captureProviderEvidence(Path data) throws Exception {
    return providerEvidence(readProviders(data));
  }
  private static Map<String, ProviderEvidence> providerEvidence(Map<String, Provider> providers) {
    var result = new TreeMap<String, ProviderEvidence>();
    providers.forEach((urn, p) -> result.put(urn, new ProviderEvidence(p.implementation(),
        digest(bytes(p.component())), digest(bytes(p.policy())),
        digest(bytes(List.of(p.boundaries().stream().sorted().toList(), canonicalMetadataDigest(p.capabilities()), canonicalMetadataDigest(p.seeds())))))));
    return Map.copyOf(result);
  }
  private static void captureDocuments(JsonNode value, Map<String, byte[]> result, Map<String, byte[]> existing,
      Map<String, byte[]> ownedDocuments) throws IOException {
    if (value.isArray()) { for (var item : value) captureDocuments(item, result, existing, ownedDocuments); return; }
    for (var document : value.path("documentation")) {
      var uri = URI.create(document.asText());
      if ("file".equals(uri.getScheme()) && !result.containsKey(uri.toString()) && !existing.containsKey(uri.toString())) {
        if (ownedDocuments != null) {
          result.put(uri.toString(), CapturedDocumentation.lookup(ownedDocuments, uri.toString())); continue;
        }
        Path file = Path.of(uri);
        var base = Path.of(System.getProperty("java.io.tmpdir"));
        boolean allowed = false;
        for (var provider : List.of("klab.authority.taxa", "klab.authority.pubchem")) {
          var root = base.resolve(provider).resolve("documentation").toAbsolutePath().normalize();
          if (file.toAbsolutePath().normalize().startsWith(root)
              && (!Files.exists(file) || (Files.exists(root) && file.toRealPath().startsWith(root.toRealPath())))) allowed = true;
        }
        if (!allowed && !CapturedDocumentation.inPubChemCache(file, Files.exists(file) ? file.toRealPath() : null))
          throw unresolved("provider documentation escapes declared capture roots: " + file);
        if (!Files.exists(file)) { result.put(uri.toString(), new byte[0]); continue; }
        if (!Files.isRegularFile(file) || Files.size(file) > 4 * 1024 * 1024) throw unresolved("captured documentation is missing or too large: " + file);
        result.put(uri.toString(), Files.readAllBytes(file));
      }
    }
  }
  public boolean supports(Worldview.AuthorityBinding binding) {
    var provider = providers.get(binding.provider().urn());
    return provider != null && validatedRequests.containsKey(binding.localId()) && provider.component().id().equals(binding.componentUrn())
        && provider.component().version().equals(binding.componentVersion())
        && provider.component().authorities().stream().anyMatch(a -> a.equals(binding.provider()));
  }

  ConfiguredAuthoritySnapshot publicSnapshot(Authority.ConfigurationRequest request, String implementation) {
    var frozen = configuredSnapshots.get(request.name());
    if (frozen == null || !request.equals(frozen.snapshot().request())) return null;
    var provider = providers.get(frozen.snapshot().providerUrn());
    return provider != null && provider.snapshotCapable() && provider.component().usageRights().isPublic()
        && provider.implementation().equals(implementation) ? frozen.snapshot() : null;
  }
  public void materializeCodelists(Path state) throws IOException {
    if (!codelists.isEmpty()) {
      var root = Files.createDirectories(state.resolve("authority-codelists"));
      for (var entry : codelists.entrySet()) Files.write(root.resolve(entry.getKey()), entry.getValue());
    }
  }
  public Authority provider(Worldview.AuthorityBinding binding, Authority.ConfigurationRequest request, Path assets) {
    return provider(binding, request, assets, () -> false);
  }
  /** Only an accepted runtime may opt into live operations; compilation keeps replay-only providers. */
  public Authority provider(Worldview.AuthorityBinding binding, Authority.ConfigurationRequest request, Path assets,
      java.util.function.BooleanSupplier interactive) {
    if (!supports(binding)) throw unresolved("provider binding is absent or changed: " + binding.localId());
    if (!Arrays.equals(validatedRequests.get(binding.localId()), bytes(request)))
      throw unresolved("authority configuration changed since its validated capture: " + binding.localId());
    var provider = providers.get(binding.provider().urn());
    String fingerprint = digest(bytes(List.of("authority-cache-v2", request.worldview(), request.name(),
        request.rootIdentity(), request.parameters(), binding.provider().urn(), provider.implementation(), provider.policy())));
    String prefix = segment("wv", request.worldview()) + "/" + segment("configuration", request.name()) + "/" + fingerprint + "/";
    return new Snapshot(provider, request, prefix, assets, "", new BridgeState(), interactive);
  }
  public boolean authorized(Worldview.AuthorityBinding binding, org.integratedmodelling.klab.api.scope.Scope scope) {
    return supports(binding) && providers.get(binding.provider().urn()).component().usageRights().checkAuthorization(scope);
  }
  private static final class BridgeState {
    volatile String configured;
    Authority live, implementation;
    String liveId;
    CapturedLoader loader;
  }
  private final class Snapshot implements org.integratedmodelling.klab.api.services.WorldviewBoundAuthority {
    private final Provider provider; private final ConfigurationRequest original;
    private final String prefix, view; private final Path assets; private final BridgeState bridge;
    private final java.util.function.BooleanSupplier interactive;
    Snapshot(Provider provider, ConfigurationRequest original, String prefix, Path assets, String view, BridgeState bridge,
        java.util.function.BooleanSupplier interactive) {
      this.provider = provider; this.original = original; this.prefix = prefix; this.assets = assets; this.view = view; this.bridge = bridge;
      this.interactive = interactive;
    }
    @Override public String getUrn() { return provider.providerUrn(); }
    @Override public CachePolicy getCachePolicy() { return provider.policy(); }
    @Override public Set<String> getSemanticBoundaries() { return provider.boundaries(); }
    @Override public Map<String, CodelistDefinition> getCodelistDefinitions(String id) {
      synchronized (bridge) {
        check(id);
        // Only a proven configured snapshot can supply configured codelists offline.
        // Never invoke ordinary configure or an interactive fallback for this path.
        if (configuredSnapshots.containsKey(original.name()))
          return live().getCodelistDefinitions(bridge.liveId);
      }
      try { return JacksonConfiguration.newObjectMapper().readValue(provider.seeds(),
          new com.fasterxml.jackson.core.type.TypeReference<Map<String, CodelistDefinition>>() {}); }
      catch (IOException failure) { throw new IllegalStateException(failure); }
    }
    @Override public String preview(String id, String page, String json, org.integratedmodelling.klab.api.services.Reasoner reasoner, PreviewData published) {
      Authority implementation;
      String configured;
      synchronized (bridge) {
        check(id);
        if (!interactive.getAsBoolean()) throw new UnsupportedOperationException("Preview requires an accepted provider");
        implementation = live();
        configured = bridge.liveId;
      }
      return implementation.preview(configured, page, json, reasoner, published);
    }

    @Override public EntryEditor codelistEntryEditor(String id, String list, String code) {
      synchronized (bridge) {
        check(id);
        if (!interactive.getAsBoolean()) throw new UnsupportedOperationException("Entry editing requires an accepted provider");
        return live().codelistEntryEditor(bridge.liveId, list, code);
      }
    }
    @Override public String validateCodelistEntry(String id, String list, String code, String json) {
      synchronized (bridge) {
        check(id);
        if (!interactive.getAsBoolean()) throw new UnsupportedOperationException("Entry editing requires an accepted provider");
        return live().validateCodelistEntry(bridge.liveId, list, code, json);
      }
    }
    @Override public Map<String, org.integratedmodelling.klab.api.knowledge.Codelist> getCodelists(String id) {
      var result = new LinkedHashMap<String, org.integratedmodelling.klab.api.knowledge.Codelist>();
      getCodelistDefinitions(id).forEach((name, definition) -> result.put(name, definition.codelist())); return result;
    }
    @Override public Capabilities getCapabilities() {
      try {
        var data = JSON.readTree(provider.capabilities());
        return (Capabilities)java.lang.reflect.Proxy.newProxyInstance(Capabilities.class.getClassLoader(), new Class<?>[]{Capabilities.class}, (proxy, method, arguments) -> {
          String name = method.getName();
          String property = name.startsWith("get") ? Character.toLowerCase(name.charAt(3)) + name.substring(4)
              : name.startsWith("is") ? Character.toLowerCase(name.charAt(2)) + name.substring(3) : "subAuthoritiesSearchFilters";
          return JacksonConfiguration.newObjectMapper().convertValue(data.get(property),
              JacksonConfiguration.newObjectMapper().getTypeFactory().constructType(method.getGenericReturnType()));
        });
      } catch (IOException failure) { throw new IllegalStateException(failure); }
    }
    @Override public String prepareConfiguration(ConfigurationRequest request) { return configure(request); }
    @Override public void validateConfiguration(String id, org.integratedmodelling.klab.api.services.Reasoner reasoner) {
      synchronized (bridge) {
        check(id);
        // Only a restored, owned implementation participates. Never awaken an interactive provider.
        if (configuredSnapshots.containsKey(original.name()))
          org.integratedmodelling.klab.api.services.WorldviewBoundAuthority.validate(bridge.live, bridge.liveId, reasoner);
      }
    }
    @Override public synchronized String configure(ConfigurationRequest request) {
      if (!AuthorityBindings.providerRequest(original).equals(request)) throw unresolved("provider parameters changed since capture: " + original.name());
      // A configured snapshot must prove it can restore before a candidate can publish its handle.
      // SnapshottingAuthority.restoreConfiguration is offline; other providers remain lazy.
      if (configuredSnapshots.containsKey(original.name())) live();
      bridge.configured = "snapshot:" + revision + ":" + original.name();
      return bridge.configured;
    }
    @Override public synchronized void releaseConfiguration(String id) {
      check(id);
      synchronized (bridge) {
        bridge.configured = null;
        try { if (bridge.live != null) bridge.live.releaseConfiguration(bridge.liveId); }
        finally { closeLive(); }
      }
    }
    private void closeLive() {
      try { if (bridge.implementation != null) closeOwnedProvider(bridge.implementation); }
      finally {
        if (bridge.loader != null) bridge.loader.clear();
        bridge.live = null; bridge.implementation = null; bridge.loader = null; bridge.liveId = null;
      }
    }
    private Authority live() {
      synchronized (bridge) {
        if (bridge.live == null) {
          try {
            // Use owned archive bytes, never a mutable installed plug-in or its original path.
            bridge.loader = new CapturedLoader(provider.archive(), provider.className().substring(0, provider.className().lastIndexOf('.') + 1));
            bridge.implementation = (Authority)bridge.loader.loadClass(provider.className()).getConstructor().newInstance();
            var snapshot = configuredSnapshots.get(original.name());
            if (snapshot != null) {
              if (!(bridge.implementation instanceof SnapshottingAuthority restoring))
                throw unresolved("configured snapshot implementation lost its restore capability");
              bridge.liveId = restoring.restoreConfiguration(AuthorityBindings.providerRequest(original), snapshot.snapshot());
              if (bridge.liveId == null || bridge.liveId.isBlank()) throw unresolved("snapshot restore returned no bridge");
              bridge.live = restoring;
            } else {
              var cached = new CachedAuthority(bridge.implementation, assets.resolve("interactive-authority-cache"),
                  Clock.systemUTC(), provider.implementation());
              bridge.liveId = cached.configure(original);
              bridge.live = cached;
            }
          } catch (Exception failure) {
            closeLive();
            throw new IllegalStateException("Cannot initialize accepted authority provider", failure);
          }
        }
        Authority result = bridge.live;
        if (!view.isEmpty()) for (var segment : view.split("/")) {
          result = result.subAuthority(segment);
          if (result == null) throw new IllegalStateException("Accepted authority view is unavailable");
        }
        return result;
      }
    }
    private void check(String id) { if (bridge.configured == null || !bridge.configured.equals(id)) throw new IllegalStateException("Unknown or released captured authority bridge"); }
    private JsonNode response(Object operation) {
      var contents = records.get(prefix + digest(bytes(operation)) + ".json");
      if (contents == null) throw unresolved("uncaptured provider response for " + original.name() + ": " + operation);
      try {
        var entry = JSON.readTree(contents);
        if (entry.path("expires").asLong() <= Clock.systemUTC().millis()) throw unresolved("captured provider response expired: " + original.name());
        return entry.get("value");
      } catch (IOException failure) { throw new IllegalStateException(failure); }
    }
    private Identity identity(JsonNode source) {
      var owned = source.deepCopy();
      if (owned.path("documentation") instanceof ObjectNode docs) {
        var entries = docs.fields();
        while (entries.hasNext()) {
          var entry = entries.next();
          String location = entry.getValue().asText();
          var bytes = documentation.get(location);
          var uri = URI.create(location);
          boolean optional = "image/gif".equals(entry.getKey()) && CapturedDocumentation.isPubChemGif(uri);
          if (optional && (bytes == null || bytes.length == 0)) {
            // A depiction can be absent without changing the verified identity.
            entries.remove();
            continue;
          }
          if ("file".equals(uri.getScheme()) && (bytes == null || bytes.length == 0))
            throw unresolved("captured provider documentation is unavailable: " + location);
          if (bytes != null) try {
            var target = CapturedDocumentation.materialize(assets, location, bytes);
            docs.put(entry.getKey(), target.toUri().toString());
          } catch (Exception failure) {
            throw new IllegalStateException("Cannot materialize owned documentation", failure);
          }
        }
      }
      try { return JSON.treeToValue(owned, CachedAuthority.StoredIdentity.class); }
      catch (IOException failure) { throw new IllegalStateException(failure); }
    }
    @Override public synchronized Subsumption subsumption(String id, String target, String candidate) {
      check(id);
      if (!provider.subsumptionSupported()) return Subsumption.UNSUPPORTED;
      if (configuredSnapshots.containsKey(original.name()) || interactive.getAsBoolean())
        return live().subsumption(bridge.liveId, target, candidate);
      return Subsumption.UNKNOWN;
    }
    @Override public synchronized SemanticDistance semanticDistance(String id, String target, String candidate) {
      check(id);
      if (!getCapabilities().isSemanticDistanceSupported()) return SemanticDistance.unsupported();
      if (configuredSnapshots.containsKey(original.name()) || interactive.getAsBoolean())
        return live().semanticDistance(bridge.liveId, target, candidate);
      // Candidate compilation must not instantiate a mutable live provider or invent uncaptured results.
      return SemanticDistance.unknown("Authority distance is not captured for candidate compilation");
    }

    @Override public synchronized Identity resolveIdentity(String id, String code) { return resolveIdentity(id, code, ResolutionMode.CONFIGURED); }
    private boolean hasConfiguredSnapshot() { return configuredSnapshots.containsKey(original.name()); }
    @Override public synchronized Identity resolveIdentity(String id, String code, ResolutionMode mode) {
      check(id);
      if (hasConfiguredSnapshot()) return live().resolveIdentity(bridge.liveId, code, mode);
      var operation = List.of(mode == ResolutionMode.FULL_HIERARCHY ? "identity-full" : "identity", view, code);
      var contents = records.get(prefix + digest(bytes(operation)) + ".json");
      if (contents != null) try {
        var entry = JSON.readTree(contents);
        if (entry.path("expires").asLong() > Clock.systemUTC().millis()) return identity(entry.get("value"));
      } catch (IOException | IllegalStateException | IllegalArgumentException | UnsupportedOperationException unusable) {
        if (!interactive.getAsBoolean()) throw unresolved("unusable captured provider response for " + original.name());
      }
      if (interactive.getAsBoolean()) return live().resolveIdentity(bridge.liveId, code, mode);
      throw unresolved("no current captured provider response for " + original.name());
    }
    @Override public synchronized List<Identity> search(String query, String filter, String id) {
      check(id); var result = new ArrayList<Identity>();
      if (configuredSnapshots.containsKey(original.name()) || interactive.getAsBoolean()) return live().search(query, filter, bridge.liveId);
      response(Arrays.asList("search", view, query, filter)).forEach(item -> result.add(identity(item))); return result;
    }
    @Override public synchronized Identity reconcile(String id, Map<String, String> fields) {
      check(id);
      if (configuredSnapshots.containsKey(original.name()) || interactive.getAsBoolean()) return live().reconcile(bridge.liveId, fields);
      return identity(response(List.of("reconcile", view, fields)));
    }
    @Override public Authority subAuthority(String name) {
      if (provider.boundaries().contains(name)) {
        return new Snapshot(provider, original, prefix, assets, view.isEmpty() ? name : view + "/" + name, bridge, interactive);
      }
      return null;
    }
  }
  private static String suffix(String location) {
    String path = URI.create(location).getPath(); int dot = path.lastIndexOf('.');
    return dot < 0 ? "bin" : path.substring(dot + 1).replaceAll("[^A-Za-z0-9]", "");
  }
  private static String segment(String prefix, String value) {
    String readable = value.replaceAll("[^A-Za-z0-9_.-]", "_"); if (readable.length() > 48) readable = readable.substring(0, 48);
    return prefix + "_" + readable + "_" + CachedAuthority.digest(value).substring(0, 16);
  }
  private static byte[] bytes(Object value) {
    try { return JSON.writeValueAsBytes(value); } catch (IOException failure) { throw new IllegalArgumentException(failure); }
  }
  /** Provider JSON object-member order can differ between JVMs. Preserve every value and
   * array order, but encode nested object members canonically before provenance comparison. */
  static String canonicalMetadataDigest(byte[] contents) {
    try { return digest(bytes(JSON.readValue(contents, Object.class))); }
    catch (IOException failure) { throw new IllegalArgumentException("Invalid provider metadata", failure); }
  }
  private static String digest(byte[] bytes) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
  }
  private static UnsupportedOperationException unresolved(String reason) {
    return new UnsupportedOperationException("CANDIDATE_ISOLATION_UNSUPPORTED: " + reason);
  }
  public static void closeOwnedProvider(Authority provider) {
    try {
      try { if (provider instanceof AutoCloseable closeable) closeable.close(); }
      finally { closeOwnedClients(provider, provider.getClass().getClassLoader(), Collections.newSetFromMap(new IdentityHashMap<>())); }
    }
    catch (Exception failure) { throw new IllegalStateException("Owned provider cleanup failed", failure); }
  }
  private static void closeOwnedClients(Object value, ClassLoader owner, Set<Object> seen) throws Exception {
    if (value == null || !seen.add(value)) return;
    if (value instanceof HttpClient client) { client.close(); return; }
    if (value.getClass().getClassLoader() != owner) return;
    for (var field : value.getClass().getDeclaredFields()) if (!Modifier.isStatic(field.getModifiers())) {
      field.setAccessible(true); closeOwnedClients(field.get(value), owner, seen);
    }
  }
  private static final class CapturedLoader extends ClassLoader {
    private final Map<String, byte[]> files = new HashMap<>(); private final String prefix;
    CapturedLoader(byte[] archive, String prefix) throws IOException {
      super(Authority.class.getClassLoader()); this.prefix = prefix;
      try (var jar = new JarInputStream(new ByteArrayInputStream(archive))) {
        JarEntry entry; while ((entry = jar.getNextJarEntry()) != null) if (!entry.isDirectory()) files.put(entry.getName(), jar.readAllBytes());
      }
    }
    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
      if (!name.startsWith(prefix)) return super.loadClass(name, resolve);
      synchronized (getClassLoadingLock(name)) {
        var loaded = findLoadedClass(name);
        if (loaded == null) { var contents = files.get(name.replace('.', '/') + ".class"); if (contents == null) throw new ClassNotFoundException(name); loaded = defineClass(name, contents, 0, contents.length); }
        if (resolve) resolveClass(loaded); return loaded;
      }
    }
    @Override public InputStream getResourceAsStream(String name) { var bytes = files.get(name); return bytes == null ? super.getResourceAsStream(name) : new ByteArrayInputStream(bytes); }
    void clear() { files.clear(); }
  }
}
