package org.integratedmodelling.klab.services.reasoner.internal;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.data.Version;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.resources.ResourceSet;
import org.integratedmodelling.klab.api.services.runtime.extension.Extensions.ComponentDescriptor;
import org.integratedmodelling.klab.components.AuthorityComponentResolver;
import org.integratedmodelling.klab.services.reasoner.ReasonerService;

/** Single-flight producer of real, independently owned authority state. No deployment writes. */
public final class AuthorityBootstrap {
  static final String CONTRACT = "owned-authority-bootstrap-v1";
  private static final com.fasterxml.jackson.databind.ObjectMapper JSON = JacksonConfiguration.newObjectMapper();
  record Plan(List<ComponentDescriptor> components, ResourceSet resources, String revision) {}

  /** Exact Resources build selected by a manual component update. */
  public record ComponentUpdate(String id, Version version, String sourceServiceId, String fileHash) {
    public boolean matches(ComponentDescriptor component) {
      return id.equals(component.id()) && version.equals(component.version())
          && sourceServiceId.equals(component.sourceServiceId()) && fileHash.equals(component.fileHash());
    }

    boolean selectedBy(Plan plan) {
      return plan.resources().getResults().stream().anyMatch(resource ->
          sourceServiceId.equals(resource.getServiceId())
              && (id + "@" + version).equals(resource.getResourceUrn())
              && fileHash.equals(resource.getMetadata().get("authority.bootstrap.expected.md5")));
    }
  }
  @FunctionalInterface interface Resolver { Plan resolve(Worldview source, Scope owner); }
  @FunctionalInterface interface Producer {
    CapturedAuthorityCatalog produce(Worldview source, Scope owner, Plan plan,
        CandidatePublicationCoordinator.Cancellation cancellation) throws Exception;
  }
  static final String CLEANUP_FAILURE_CODE = "AUTHORITY_BOOTSTRAP_OWNED_CLEANUP_FAILED";
  /** Only sanitized value data crosses the provider failure boundary or enters memoization. */
  private record Failure(String message, boolean cleanupFailed, String rejectedBinding) {
    RuntimeException exception() {
      RuntimeException result = rejectedBinding == null ? new IllegalStateException(message)
          : new AuthorityBindings.Rejected(rejectedBinding, message, null);
      if (cleanupFailed) result.addSuppressed(new IllegalStateException(CLEANUP_FAILURE_CODE));
      return result;
    }
  }
  private static final class OwnedCleanupFailure extends Exception {
    OwnedCleanupFailure(Exception cleanup) { super(CLEANUP_FAILURE_CODE, cleanup); }
  }
  private record Outcome(long epoch, CapturedAuthorityCatalog catalog, Failure failure, Plan plan,
                         String providerInput) {}
  private final Resolver resolver;
  private final Producer producer;
  private final String policyRevision;
  private final BootstrapFailureDiagnostics.Reporter failureReporter;
  String policyRevision() { return policyRevision; }
  private final Map<String, Outcome> outcomes = new java.util.concurrent.ConcurrentHashMap<>();
  private final java.util.concurrent.atomic.AtomicLong epoch = new java.util.concurrent.atomic.AtomicLong();

  public AuthorityBootstrap(Path root, Map<String, byte[]> core) {
    this(BootstrapSourcePin.fromSystemProperty(),root,core);
  }
  private AuthorityBootstrap(BootstrapSourcePin pin,Path root,Map<String,byte[]> core) {
    this((source,owner)->resolve(source,owner,pin), (source, owner, plan, cancellation) ->
        produce(root, core, source, owner, plan, cancellation), pin==null?null:pin.revision());
  }
  AuthorityBootstrap(Resolver resolver, Producer producer) { this(resolver,producer,null); }
  private AuthorityBootstrap(Resolver resolver, Producer producer,String policyRevision) {
    this(resolver,producer,policyRevision,BootstrapFailureDiagnostics::report);
  }
  AuthorityBootstrap(Resolver resolver, Producer producer,String policyRevision,
      BootstrapFailureDiagnostics.Reporter failureReporter) {
    this.resolver=resolver; this.producer=producer; this.policyRevision=policyRevision;
    this.failureReporter=Objects.requireNonNull(failureReporter);
  }

  /** Metadata-only poll: never download, configure, or run provider code here. */
  String selectionRevision(Worldview source, Scope owner) {
    try { return resolver.resolve(source, owner).revision(); }
    catch (RuntimeException unavailable) {
      return "unavailable:" + unavailable.getClass().getSimpleName();
    }
  }

  String selectionRevision(Worldview source, Scope owner, ComponentUpdate update) {
    var plan = resolver.resolve(source, owner);
    if (!update.selectedBy(plan)) {
      throw new IllegalStateException(
          "The worldview no longer selects the requested build from Resources for " + update.id());
    }
    return plan.revision();
  }

  static String key(Worldview source, Scope owner) {
    try {
      var value=new ArrayList<Object>(Arrays.asList(CONTRACT, new TreeMap<>(SemanticEnvironmentFactory.sources(source)),
          SemanticEnvironmentFactory.sourceOrder(source), source.getAuthorityBindings(),
          source.getMetadata().get(AuthorityComponentResolver.REVISION_METADATA),
          source.getMetadata().get(AuthorityComponentResolver.SELECTION_METADATA),
          AuthorityComponentResolver.bootstrapOwnerRevision(owner)));
      if (source.getMetadata().containsKey(AuthorityRepositories.REVISION))
        value.add(source.getMetadata().get(AuthorityRepositories.REVISION));
      if (source.getMetadata().containsKey(LatestTaxaRelease.PIN_METADATA))
        value.add(List.of(LatestTaxaRelease.PIN_METADATA, source.getMetadata().get(LatestTaxaRelease.PIN_METADATA)));
      return digest(JSON.writer().with(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsBytes(value));
    } catch (Exception failure) { throw new IllegalArgumentException("Cannot fingerprint authority bootstrap input"); }
  }
  /** Provider configuration and identity lookups do not depend on unrelated worldview source text.
   * Keep the full source key above for candidate cancellation and failed-attempt retry semantics. */
  static String providerInput(Worldview source, Scope owner) {
    var roots = source.allConceptStatements().stream().filter(s -> s.getAuthorityRequired() != null).toList();
    var declarations = roots.stream()
        .map(s -> new org.integratedmodelling.klab.api.services.Authority.ConfigurationRequest(
            source.getUrn(), s.getAuthorityRequired(), s.getNamespace() + ":" + s.getUrn(), s.getAuthorityParameters()))
        .sorted(Comparator.comparing(org.integratedmodelling.klab.api.services.Authority.ConfigurationRequest::name)).toList();
    var bindings = source.getAuthorityBindings().stream().sorted(Comparator.comparing(Worldview.AuthorityBinding::localId))
        .map(b -> List.of(b.localId(), b.rootIdentity(), b.provider(), b.componentUrn(), b.componentVersion())).toList();
    var namespaces = new HashSet<String>();
    source.getAuthorityBindings().forEach(b -> namespaces.add(b.localId()));
    var repositoryLists = new HashMap<String, RepositoryCodelists.Definition>();
    for (var root : roots) {
      if (root.authorityCodelistNamespaces() instanceof Map<?, ?> lists)
        lists.values().stream().filter(String.class::isInstance).map(String.class::cast).forEach(namespaces::add);
      if (root.getAuthorityParameters().containsKey("repository"))
        repositoryLists.putAll(AuthorityRepositories.frozen(root).codelists());
    }
    var references = new TreeSet<String>();
    java.util.function.Consumer<org.integratedmodelling.klab.runtime.language.KimObservableVisitor> collect = visitor -> {
      for (var concept : visitor.getConcepts())
        if (concept.getAuthority() != null)
          references.add(org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityIdentitySyntax
              .encode(concept.getAuthority(), concept.getAuthorityTerm()));
      for (var reference : visitor.getReferences()) {
        String urn = reference.urn();
        if (urn != null && namespaces.stream().anyMatch(n -> urn.startsWith(n + ":") || urn.startsWith(n + ".")))
          references.add(urn);
      }
    };
    for (var ontology : source.getOntologies()) {
      var visitor = new org.integratedmodelling.klab.runtime.language.KimOntologyVisitor(
          new org.integratedmodelling.klab.runtime.language.KimOntologyVisitor.LenientValidator(), null);
      visitor.visit(ontology); collect.accept(visitor);
    }
    for (var document : source.getObservationStrategies()) {
      var visitor = new org.integratedmodelling.klab.runtime.language.KimObservationStrategyDocumentVisitor(
          new org.integratedmodelling.klab.runtime.language.KimObservationStrategyDocumentVisitor.LenientValidator(), null);
      visitor.visit(document); collect.accept(visitor);
    }
    // A changed alias used by source may require a new provider answer. Unreferenced changes
    // publish a new semantic generation while reusing the existing authorized provider capture.
    var canonicalReferences = new TreeMap<String,String>();
    for (var reference : references) {
      int split = reference.indexOf(':');
      if (split <= 0) continue;
      var list = repositoryLists.get(reference.substring(0, split));
      if (list != null) canonicalReferences.put(reference, list.entries().getOrDefault(reference.substring(split + 1), ""));
    }
    try {
      var input = new ArrayList<Object>(List.of(source.getUrn(), declarations, bindings, references, AuthorityComponentResolver.bootstrapOwnerRevision(owner)));
      if (!canonicalReferences.isEmpty()) input.add(canonicalReferences);
      return digest(JSON.writer().with(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
          .writeValueAsBytes(input));
    } catch (Exception failure) { throw new IllegalArgumentException("Cannot fingerprint authority provider input"); }
  }
  /** Failed input is remembered too. Only changed input or explicit invalidation retries side effects. */
  synchronized CapturedAuthorityCatalog prepare(Worldview source, Scope owner, String expectedKey,
      CandidatePublicationCoordinator.Cancellation cancellation) throws Exception {
    CandidateTrace.checkpoint(cancellation,expectedKey,epoch.get(),CandidateTrace.Reason.PREPARE_ENTRY);
    long startedEpoch=epoch.get();
    CandidateTrace.stage(CandidateTrace.Event.BOOTSTRAP_ENTER,expectedKey,startedEpoch,CandidateTrace.Reason.NONE);
    if (!expectedKey.equals(key(source,owner))) throw new IllegalStateException("Authority bootstrap owner/input changed");
    var previous=outcomes.get(expectedKey);
    if (previous!=null && previous.epoch()!=startedEpoch) {
      outcomes.remove(expectedKey,previous); previous=null;
    }
    if (previous != null) {
      CandidateTrace.stage(CandidateTrace.Event.CACHE_HIT,expectedKey,startedEpoch,
          previous.failure()==null ? CandidateTrace.Reason.EXACT_SUCCESS : CandidateTrace.Reason.EXACT_FAILURE);
      requireEpoch(startedEpoch);
      if (previous.failure()!=null) throw previous.failure().exception();
      verify(source,owner,previous.plan(),expectedKey); requireEpoch(startedEpoch); return previous.catalog();
    }
    var phase=BootstrapFailureDiagnostics.Phase.RESOLVE_PLAN;
    String planHash="-";
    try {
      var plan=resolver.resolve(source,owner); cancellation.checkpoint();
      planHash=CandidateTrace.digest(plan.revision());
      var selectedRevision = source.getMetadata().get(AuthorityComponentResolver.SELECTION_METADATA);
      if (selectedRevision != null && !selectedRevision.equals(plan.revision()))
        throw new IllegalStateException("Authority selection changed after preflight");
      phase=BootstrapFailureDiagnostics.Phase.PROVIDER_INPUT;
      var providerInput = providerInput(source, owner);
      if (CandidateTrace.enabled()) {
        CandidateTrace.emit(CandidateTrace.Event.FIELD_PROVIDER_INPUT,CandidateTrace.job(),-1,startedEpoch,
            expectedKey,providerInput,CandidateTrace.Reason.NONE);
        CandidateTrace.emit(CandidateTrace.Event.FIELD_PLAN,CandidateTrace.job(),-1,startedEpoch,
            expectedKey,CandidateTrace.digest(plan.revision()),CandidateTrace.Reason.NONE);
      }
      for (var outcome : outcomes.values()) {
        if (outcome.epoch() == startedEpoch && outcome.failure() == null
            && providerInput.equals(outcome.providerInput()) && plan.revision().equals(outcome.plan().revision())
            && !outcome.catalog().hasExpiredResponses()) {
          phase=BootstrapFailureDiagnostics.Phase.VERIFY_PROOF;
          verify(source, owner, plan, expectedKey); cancellation.checkpoint();
          CandidateTrace.stage(CandidateTrace.Event.CACHE_REUSE,expectedKey,startedEpoch,CandidateTrace.Reason.PROVIDER_REUSE);
          remember(expectedKey, new Outcome(startedEpoch, outcome.catalog(), null, plan, providerInput));
          return outcome.catalog();
        }
      }
      CandidateTrace.stage(CandidateTrace.Event.PRODUCER_START,expectedKey,startedEpoch,CandidateTrace.Reason.NONE);
      phase=BootstrapFailureDiagnostics.Phase.PRODUCE;
      var catalog=producer.produce(source,owner,plan,cancellation);
      phase=BootstrapFailureDiagnostics.Phase.VERIFY_PROOF;
      CandidateTrace.checkpoint(cancellation,expectedKey,startedEpoch,CandidateTrace.Reason.POST_PRODUCER);
      if (catalog==null || source.getAuthorityBindings().stream().anyMatch(b->!catalog.supports(b)))
        throw new IllegalStateException("Producer supplied no matching configured proof");
      verify(source,owner,plan,expectedKey); cancellation.checkpoint();
      remember(expectedKey,new Outcome(startedEpoch,catalog,null,plan,providerInput)); return catalog;
    } catch (java.util.concurrent.CancellationException cancelled) {
      CandidateTrace.stage(CandidateTrace.Event.CHECKPOINT_CANCELLED,expectedKey,startedEpoch,CandidateTrace.Reason.CANCELLED);
      throw cancelled;
    }
    catch (Exception failure) {
      CandidateTrace.stage(CandidateTrace.Event.BOOTSTRAP_FAILURE,expectedKey,startedEpoch,CandidateTrace.Reason.FAILURE);
      try {
        failureReporter.report(new BootstrapFailureDiagnostics.Context(phase,
            CandidateTrace.digest(expectedKey),planHash,CandidateTrace.digest(source.getAuthorityBindings()),
            source.getAuthorityBindings().stream().map(binding ->
                org.integratedmodelling.klab.components.OwnedBootstrapDiagnostics.identifier(
                    binding.componentUrn()+"@"+binding.componentVersion())).distinct().sorted().toList(),
            source.getAuthorityBindings().size()),failure);
      } catch (Throwable loggingUnavailable) { /* Logging must never replace the bootstrap failure. */ }
      // Provider exceptions can contain private parameters, URLs, or headers.
      var rejection = failure instanceof AuthorityBindings.Rejected rejected ? rejected : null;
      var sanitized = new Failure(failure instanceof AuthorityIdentityResolver.LookupFailure lookup
          ? lookup.diagnostic() : rejection != null ? rejection.getMessage()
          : "AUTHORITY_BOOTSTRAP_FAILED: "+failure.getClass().getSimpleName(),
          failure instanceof OwnedCleanupFailure || failure.getSuppressed().length > 0,
          rejection == null ? null : rejection.binding);
      remember(expectedKey,new Outcome(startedEpoch,null,sanitized,null,null));
      throw sanitized.exception();
    }
  }
  void verify(Worldview source, Scope owner, Plan plan, String expectedKey) {
    if (!expectedKey.equals(key(source,owner)) || !plan.revision().equals(resolver.resolve(source,owner).revision()))
      throw new IllegalStateException("Authority bootstrap owner/provider metadata changed");
  }
  private void requireEpoch(long expected) {
    if(epoch.get()!=expected) throw new java.util.concurrent.CancellationException("Bootstrap invalidated");
  }
  private void remember(String key, Outcome outcome) {
    requireEpoch(outcome.epoch());
    outcomes.put(key,outcome);
    // Invalidation never waits for this producer or the map operation. The epoch tag is
    // authoritative even if invalidation cleared the map before this old put completed.
    if(epoch.get()!=outcome.epoch()) {
      outcomes.remove(key,outcome);
      throw new java.util.concurrent.CancellationException("Bootstrap invalidated");
    }
    var entries=outcomes.keySet().iterator();
    while(outcomes.size()>4 && entries.hasNext()) outcomes.remove(entries.next());
  }
  // Called under the runtime lifecycle lock: never wait on provider network/configuration.
  void invalidate() { epoch.incrementAndGet(); outcomes.clear();
    CandidateTrace.stage(CandidateTrace.Event.BOOTSTRAP_INVALIDATED,null,epoch.get(),CandidateTrace.Reason.EXPLICIT);
  }

  /** Retry failed work without throwing away independently reusable successful captures. */
  void retryFailures() { outcomes.entrySet().removeIf(entry -> entry.getValue().failure() != null); }

  synchronized void incompleteCapture(String key) {
    var previous = outcomes.get(key);
    if (previous == null || previous.failure() != null) return;
    outcomes.entrySet().removeIf(entry -> Objects.equals(previous.providerInput(), entry.getValue().providerInput()));
    remember(key, new Outcome(epoch.get(), null,
        new Failure("AUTHORITY_IDENTITY_CACHE_MISS: retry live capture", false, null), null, null));
  }

  static Plan resolve(Worldview source, Scope owner) { return resolve(source,owner,null); }
  static Plan resolve(Worldview source, Scope owner,BootstrapSourcePin pin) {
    boolean localBootstrap = AuthorityComponentResolver.localBootstrapScope(owner);
    var identity = owner instanceof org.integratedmodelling.klab.api.scope.UserScope user ? user.getUser()
        : owner != null && owner.getIdentity() instanceof org.integratedmodelling.klab.api.identities.UserIdentity user ? user : null;
    if (!localBootstrap && !AuthorityComponentResolver.publicServiceScope(owner)
        && (identity==null || identity.isAnonymous() || identity.getUsername()==null || identity.getId()==null))
      throw new SecurityException("Authority bootstrap requires an authenticated user or service scope");
    var selectionScope=pin==null?owner:pin.scope(owner);
    var components=new ArrayList<ComponentDescriptor>(); var resources=new ResourceSet(); var revisions=new TreeMap<String,String>();
    if(pin!=null)revisions.put("explicit.approval",pin.revision());
    // Validate pins before starting any network lookup, then resolve independent providers together.
    if (pin != null) source.getAuthorityBindings().forEach(pin::requireBinding);
    var requiredAuthorities = source.getAuthorityBindings().stream()
        .map(binding -> binding.provider().urn() + "@" + binding.provider().version()).toList();
    var resolutions = localBootstrap
        ? AuthorityComponentResolver.resolveLocalBootstrap(requiredAuthorities, owner, selectionScope)
        : AuthorityComponentResolver.resolveAll(requiredAuthorities, selectionScope);
    for (var binding:source.getAuthorityBindings()) {
      var resolution=resolutions.get(binding.provider().urn()+"@"+binding.provider().version());
      var selected=resolution.components().stream().filter(c->c.id().equals(binding.componentUrn())
          && c.version().equals(binding.componentVersion()) && c.authorities().contains(binding.provider())).toList();
      if (selected.size()!=1) throw new IllegalStateException("Exact authorized provider metadata unavailable");
      var component=selected.getFirst();
      // Current immutable catalog explicitly rejects non-public capture; do not invent a principal grant.
      if (component.usageRights()==null || !component.usageRights().isPublic()
          || (identity != null && !component.usageRights().checkAuthorization(identity.getUsername(),identity.getGroups()==null?List.of():identity.getGroups())))
        throw new SecurityException("Unsupported or denied capture rights");
      if (component.fileHash()==null || !component.fileHash().matches("[0-9a-fA-F]{32}"))
        throw new IllegalStateException("Provider has no verifiable artifact pin");
      var selectedResources=resolution.resources().getResults().stream().filter(r->
          r.getResourceUrn().equals(component.id()+"@"+component.version()) && component.version().equals(r.getResourceVersion())).toList();
      if (selectedResources.size()!=1) throw new IllegalStateException("Provider has no unique authorized component source");
      var resource=selectedResources.getFirst();
      if (pin != null) {
        pin.pinResource(component, resource, resolution.resources());
      } else if (localBootstrap) {
        var url = resolution.resources().getServices().get(resource.getServiceId());
        resource.getMetadata().put("authority.bootstrap.source.url", url.toExternalForm().replaceFirst("/+$", ""));
      }
      resource.getMetadata().put("authority.bootstrap.expected.md5",component.fileHash());
      resources.getResults().add(resource);resources.getServices().putAll(resolution.resources().getServices());
      components.add(component);revisions.put(binding.localId(),resolution.revision());
    }
    resources.setEmpty(resources.getResults().isEmpty());
    return new Plan(List.copyOf(components),resources,digest(JSON.valueToTree(revisions).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
  }

  private static void traceCapture(String configuration, String input, CandidateTrace.Reason reason) {
    // Both values are existing cache digests. Never inspect or serialize a provider for tracing.
    if (CandidateTrace.enabled())
      CandidateTrace.emit(CandidateTrace.Event.PERSISTENT_CAPTURE, CandidateTrace.job(), -1, -1,
          configuration, input, reason);
  }

  private static CapturedAuthorityCatalog produce(Path root, Map<String,byte[]> core, Worldview source,
      Scope owner, Plan plan, CandidatePublicationCoordinator.Cancellation cancellation) throws Exception {
    boolean localBootstrap = AuthorityComponentResolver.localBootstrapScope(owner);
    var requests = source.allConceptStatements().stream().filter(s -> s.getAuthorityRequired() != null)
        .map(s -> new org.integratedmodelling.klab.api.services.Authority.ConfigurationRequest(
            source.getUrn(), s.getAuthorityRequired(), s.getNamespace() + ":" + s.getUrn(), s.getAuthorityParameters()))
        .sorted(Comparator.comparing(org.integratedmodelling.klab.api.services.Authority.ConfigurationRequest::name)).toList();
    var configurationInputs = Arrays.asList("persistent-authorities-v1",
        source.getUrn(), requests, source.getAuthorityBindings().stream()
            .sorted(Comparator.comparing(Worldview.AuthorityBinding::localId)).toList(),
        plan.revision(), AuthorityComponentResolver.bootstrapOwnerRevision(owner));
    String configuration = configurationDigest(configurationInputs);
    var input = providerInput(source, owner);
    var persistent = root.resolve("persistent");
    var store = new PersistentAuthorityStore(persistent, configuration, input);
    cancellation.checkpoint();
    var cached = store.exact();
    if (cached != null && source.getAuthorityBindings().stream().allMatch(cached::supports)) {
      traceCapture(configuration, input, CandidateTrace.Reason.EXACT_CAPTURE);
      if (localBootstrap) warnCachedStartup(owner, "a verified local authority capture");
      return cached;
    }
    // An older installation may already hold this exact authorized capture under the
    // configuration's previous serialization. Only import a verified match of that key.
    String legacy = digest(JSON.writeValueAsBytes(configurationInputs));
    if (!configuration.equals(legacy)) {
      var prior = new PersistentAuthorityStore(persistent, legacy, input).exact();
      if (prior != null && source.getAuthorityBindings().stream().allMatch(prior::supports)) {
        store.save(prior);
        traceCapture(configuration, input, CandidateTrace.Reason.LEGACY_CAPTURE);
        if (localBootstrap) warnCachedStartup(owner, "a verified local authority capture");
        return prior;
      }
    }
    var previous = store.previous();
    if (previous != null && source.getAuthorityBindings().stream().allMatch(previous::supports)) {
      traceCapture(configuration, input, CandidateTrace.Reason.REFRESH_CAPTURE);
      if (localBootstrap) warnCachedStartup(owner, "a verified local authority capture");
      return refresh(root, core, source, owner, previous, store, cancellation);
    }
    traceCapture(configuration, input, CandidateTrace.Reason.NEW_CAPTURE);
    Files.createDirectories(root);var job=Files.createTempDirectory(root,"capture-");
    var knowledge=Files.createDirectories(job.resolve("knowledge"));var state=Files.createDirectories(job.resolve("data/services/reasoner"));
    ReasonerService actor=null;
    Throwable failure=null;
    try {
      try { store.seedIdentities(state); }
      catch (Exception cacheUnavailable) { cacheWarning(cacheUnavailable); }
      for(var entry:core.entrySet()) {
        var target=knowledge.resolve(entry.getKey()).normalize();if(!target.startsWith(knowledge))throw new IllegalArgumentException("Core escapes staging");
        Files.createDirectories(target.getParent());Files.write(target,entry.getValue());
      }
      cancellation.checkpoint();var scope=new SemanticEnvironmentScope(new CapturedSemanticSourceResolver(source).service(),owner);
      actor=new ReasonerService(scope,knowledge,state,CapturedAuthorityCatalog.empty(),true);
      actor.bootstrapDisposalBindings(source);
      // Preserve UserScope HTTP authorization at the export boundary; the private compiler
      // scope carries source/identity only and must never stand in for the requesting owner.
      if (!actor.getComponentRegistry().loadComponents(plan.resources(),owner)) throw new IllegalStateException("Authorized component load failed");
      CandidateTrace.stage(CandidateTrace.Event.COMPONENTS_LOADED,null,-1,CandidateTrace.Reason.NONE);
      for(var expected:plan.components()) {
        var installed=actor.getComponentRegistry().getComponent(expected.id(),expected.version());
        if(installed==null || !expected.version().equals(installed.version()) || !expected.fileHash().equals(installed.fileHash())
            || !expected.authorities().equals(installed.authorities())
            || !JSON.valueToTree(expected.usageRights()).equals(JSON.valueToTree(installed.usageRights())))
          throw new IllegalStateException("Installed provider differs from selected content or permissions");
      }
      CandidateTrace.stage(CandidateTrace.Event.DESCRIPTORS_VERIFIED,null,-1,CandidateTrace.Reason.NONE);
      CandidateTrace.checkpoint(cancellation,null,-1,CandidateTrace.Reason.POST_COMPONENTS);
      var evidence=CapturedAuthorityCatalog.captureProviderEvidence(state);
      var un = evidence.get("klab.authority.un");
      if (localBootstrap && un != null) {
        try {
          var snapshots = store.publicCaliperSnapshots(requests, un.implementation());
          actor.useBootstrapSnapshots(snapshots);
          if (!snapshots.isEmpty()) {
            warnCachedStartup(owner, snapshots.size() + " verified local Caliper authority snapshots");
          }
        } catch (java.io.IOException unavailable) {
          cacheWarning(unavailable);
        }
      }
      CandidateTrace.stage(CandidateTrace.Event.BEFORE_PRIVATE_LOAD,null,-1,CandidateTrace.Reason.NONE);
      org.integratedmodelling.klab.api.services.resources.ResourceSet loaded;
      try (var phase=CandidateTrace.phase(CandidateTrace.Phase.BOOTSTRAP_LOAD,null)) {
        loaded=actor.compilePrivateKnowledge(source,scope,cancellation);
      }
      CandidateTrace.stage(CandidateTrace.Event.AFTER_PRIVATE_LOAD,null,-1,CandidateTrace.Reason.NONE);
      CandidateTrace.checkpoint(cancellation,null,-1,CandidateTrace.Reason.POST_PRIVATE_LOAD);
      var versions=actor.successfulAuthorityConfigurations();
      if(scope.hasErrors() || org.integratedmodelling.klab.api.utils.Utils.Notifications.hasErrors(loaded.getNotifications())
          || source.getAuthorityBindings().stream().anyMatch(b->!versions.containsKey(b.localId())))
        throw new IllegalStateException("Real provider configuration did not finish successfully");
      if(!evidence.equals(CapturedAuthorityCatalog.captureProviderEvidence(state))) throw new IllegalStateException("Configured provider provenance changed");
      var result=captureConfigured(actor,state,source,evidence);cancellation.checkpoint();
      try { store.save(result); }
      catch (Exception cacheUnavailable) { cacheWarning(cacheUnavailable); }
      CandidateTrace.stage(CandidateTrace.Event.CAPTURE_COMPLETE,null,-1,CandidateTrace.Reason.SUCCESS);
      return result;
    } catch (Throwable error) {
      failure=error;
      if (error instanceof AuthorityIdentityResolver.LookupFailure && actor != null) {
        // Provider configuration succeeded before declaration materialization. Preserve that
        // proof and the successful answers even though one code prevented full ingestion.
        try { store.savePartial(captureConfigured(actor, state, source,
            CapturedAuthorityCatalog.captureProviderEvidence(state))); }
        catch (Exception cacheUnavailable) { cacheWarning(cacheUnavailable); }
        throw error;
      }
      // The plan/configuration/owner key is unchanged and verified again by prepare(). An
      // immutable prior catalog can answer known codes even if the live provider cannot boot.
      // Unseen codes still fail in the captured resolver and keep that candidate unaccepted.
      if (error instanceof Exception && !(error instanceof java.util.concurrent.CancellationException)
          && !(error instanceof SecurityException || error instanceof AuthorityBindings.Rejected)) {
        cancellation.checkpoint();
        var retained = store.previous();
        if (retained != null && source.getAuthorityBindings().stream().allMatch(retained::supports)) return retained;
      }
      throw error;
    } finally {
      // Retain successful leaves/ancestors even when a later identity aborts this batch.
      try {
        if (actor != null) PersistentAuthorityStore.activeEntries(state, actor.activeAuthorityCacheFingerprints());
        store.retainIdentities(state);
      }
      catch (Exception cacheUnavailable) { cacheWarning(cacheUnavailable); }
      CandidateTrace.stage(CandidateTrace.Event.PRODUCER_DISPOSE,null,-1,CandidateTrace.Reason.NONE);
      try {
      Throwable cleanupFailure=failure;
      try {
        if(actor!=null) {
          try { actor.disposeSemanticEnvironment(); }
          catch (Exception | Error cleanup) {
            if (failure != null) { if(cleanup!=failure) failure.addSuppressed(cleanup); }
            else { cleanupFailure=cleanup; throw cleanup; }
          }
        }
      } finally { SemanticEnvironment.removeAssetsAfterFailure(job,cleanupFailure); }
      } catch (Exception cleanup) {
        if (failure == null) throw new OwnedCleanupFailure(cleanup);
        throw cleanup;
      }
    }
  }
  /** Freeze a successfully configured producer before handing ownership to a fresh actor. */
  static CapturedAuthorityCatalog captureConfigured(ReasonerService actor, Path state,
      Worldview source, Map<String, CapturedAuthorityCatalog.ProviderEvidence> evidence) throws Exception {
    var versions = actor.successfulAuthorityConfigurations();
    if (source.getAuthorityBindings().stream().anyMatch(b -> !versions.containsKey(b.localId()))
        || !evidence.equals(CapturedAuthorityCatalog.captureProviderEvidence(state)))
      throw new IllegalStateException("No successful authority configuration proof");
    PersistentAuthorityStore.activeEntries(state, actor.activeAuthorityCacheFingerprints());
    var capture=Files.createDirectories(state.resolve("captured-authority-state"));
    copy(state.resolve("components"),capture.resolve("provider-components"));
    var documents=new TreeMap<String,Path>();
    var cache = state.resolve("authority-cache");
    long now = System.currentTimeMillis();
    if(Files.isDirectory(cache))try(var files=Files.walk(cache)) {
      for(var file:files.filter(Files::isRegularFile).filter(p->p.toString().endsWith(".json")).toList()) {
        var answer = AuthorityCache.readForCapture(cache, file, now);
        if (answer != null) documents(answer.value(), documents);
      }
    }
    captureDocumentation(capture, documents);
    var snapshotHashes = new TreeMap<String, String>();
    for (var entry : actor.configuredAuthoritySnapshots().entrySet()) {
      var bytes = JSON.writeValueAsBytes(entry.getValue());
      var folder = Files.createDirectories(capture.resolve("configured-snapshots"));
      Files.write(folder.resolve(digest(entry.getKey().getBytes(java.nio.charset.StandardCharsets.UTF_8))+".json"), bytes);
      snapshotHashes.put(entry.getKey(), digest(bytes));
    }
    var sourceBytes=JSON.writeValueAsBytes(source);Files.write(capture.resolve("source.json"),sourceBytes);
    var proof=Map.of("inputSha256",digest(sourceBytes),"authorityVersions",versions,"providerEvidence",evidence,
        "configuredSnapshots",snapshotHashes);
    Files.write(capture.resolve("proof.json"),JSON.writeValueAsBytes(proof));
    return CapturedAuthorityCatalog.capture(state);
  }

  static void captureDocumentation(Path capture, Map<String, Path> documents) throws Exception {
    var ownedDocuments=new ArrayList<Map<String,Object>>();var temp=Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
    for(var entry:documents.entrySet()) {
      Path original;
      byte[] bytes;
      try {
        original=entry.getValue().toRealPath();
        if((!original.startsWith(temp) && !CapturedDocumentation.inPubChemCache(entry.getValue(), original))
            || Files.size(original)>4*1024*1024 || !Files.isRegularFile(original))
          continue;
        bytes=Files.readAllBytes(original);
      }
      catch (NoSuchFileException missing) {
        // Seeded partitions may contain unused answers whose temporary documentation was lost.
        ownedDocuments.add(Map.of("originalUri",entry.getKey(),"missingAtCapture",true));
        continue;
      }
      catch (java.io.IOException unreadable) { continue; }
      var hash=digest(bytes);
      var uri=java.net.URI.create(entry.getKey());
      if (bytes.length == 0 || !CapturedDocumentation.matchesContentAddress(uri, hash)) {
        if (CapturedDocumentation.isPubChemGif(uri))
          ownedDocuments.add(Map.of("originalUri",entry.getKey(),"missingAtCapture",true));
        continue;
      }
      var relative=Path.of("provider-documentation",original.getFileName().toString());
      Files.createDirectories(capture.resolve(relative).getParent());Files.write(capture.resolve(relative),bytes);
      ownedDocuments.add(Map.of("originalUri",entry.getKey(),"bundlePath",relative.toString().replace('\\','/'),"sha256",hash,"bytes",bytes.length,"missingAtCapture",false));
    }
    Files.write(capture.resolve("documentation-materialization.json"),JSON.writeValueAsBytes(ownedDocuments));
  }
  private static void cacheWarning(Exception failure) {
    org.slf4j.LoggerFactory.getLogger(AuthorityBootstrap.class).warn(
        "Persistent authority cache unavailable; continuing with verified provider/capture state",
        BootstrapFailureDiagnostics.snapshot(failure));
  }

  private static void warnCachedStartup(Scope scope, String cachedState) {
    scope.warn("Anonymous Reasoner is using " + cachedState
        + ". Identities that require an unreachable provider remain unavailable.");
  }

  /** Reuse frozen providers first; only a cache miss can lazily configure its owning archive. */
  static CapturedAuthorityCatalog refresh(Path root, Map<String, byte[]> core, Worldview source,
      Scope owner, CapturedAuthorityCatalog previous, PersistentAuthorityStore store,
      CandidatePublicationCoordinator.Cancellation cancellation) throws Exception {
    Files.createDirectories(root);
    var job = Files.createTempDirectory(root, "refresh-");
    var knowledge = Files.createDirectories(job.resolve("knowledge"));
    var state = Files.createDirectories(job.resolve("data/services/reasoner"));
    ReasonerService actor = null;
    Throwable failure = null;
    try {
      for (var entry : core.entrySet()) {
        var target = knowledge.resolve(entry.getKey()).normalize();
        if (!target.startsWith(knowledge)) throw new IllegalArgumentException("Core escapes staging");
        Files.createDirectories(target.getParent()); Files.write(target, entry.getValue());
      }
      try { store.seedIdentities(state); } catch (Exception unavailable) { cacheWarning(unavailable); }
      var scope = new SemanticEnvironmentScope(new CapturedSemanticSourceResolver(source).service(), owner);
      actor = new ReasonerService(scope, knowledge, state, previous, true);
      actor.bootstrapDisposalBindings(source);
      var loaded = actor.compilePrivateKnowledge(source, scope, cancellation);
      cancellation.checkpoint();
      if (scope.hasErrors() || org.integratedmodelling.klab.api.utils.Utils.Notifications.hasErrors(loaded.getNotifications()))
        throw new IllegalStateException("Authority refresh compilation failed");
      PersistentAuthorityStore.activeEntries(state, actor.activeAuthorityCacheFingerprints());
      var result = previous.refreshed(state);
      try { store.save(result); } catch (Exception unavailable) { cacheWarning(unavailable); }
      return result;
    } catch (Exception unavailable) {
      failure = unavailable;
      if (unavailable instanceof java.util.concurrent.CancellationException || unavailable instanceof SecurityException)
        throw unavailable;
      org.integratedmodelling.common.logging.Logging.INSTANCE.warn(
          unavailable instanceof AuthorityIdentityResolver.LookupFailure lookup ? lookup.diagnostic()
              : "AUTHORITY_CACHE_REFRESH_PENDING: " + unavailable.getClass().getSimpleName());
      // Compilation with the old catalog still succeeds for known codes. Missing codes fail
      // admission and schedule another live refresh; no invented or negative answers are stored.
      try {
        if (actor != null) PersistentAuthorityStore.activeEntries(state, actor.activeAuthorityCacheFingerprints());
        var partial = previous.refreshed(state);
        store.savePartial(partial);
        return partial;
      } catch (Exception cacheUnavailable) { cacheWarning(cacheUnavailable); return previous; }
    } finally {
      try {
        if (actor != null) PersistentAuthorityStore.activeEntries(state, actor.activeAuthorityCacheFingerprints());
        store.retainIdentities(state);
      } catch (Exception unavailable) { cacheWarning(unavailable); }
      Exception cleanupFailure = null;
      try { if (actor != null) actor.disposeSemanticEnvironment(); }
      catch (Exception cleanup) { cleanupFailure = cleanup; }
      try { SemanticEnvironment.removeAssetsAfterFailure(job, cleanupFailure); }
      catch (Exception cleanup) { cleanupFailure = cleanup; }
      if (cleanupFailure != null) throw new OwnedCleanupFailure(cleanupFailure);
    }
  }
  private static void copy(Path from,Path to)throws Exception {
    try(var files=Files.walk(from)){for(var p:files.toList()) {
      if(Files.isSymbolicLink(p))throw new IllegalStateException("Capture contains symbolic link");
      var target=to.resolve(from.relativize(p));if(Files.isDirectory(p))Files.createDirectories(target);else Files.copy(p,target);
    }}
  }
  private static void documents(com.fasterxml.jackson.databind.JsonNode tree,Map<String,Path> found) {
    if(tree.isObject()) {
      var docs=tree.path("documentation");if(docs.isObject())docs.elements().forEachRemaining(value->{
        var uri=java.net.URI.create(value.asText());if(CapturedDocumentation.supportedOriginal(uri))found.put(uri.toString(),Path.of(uri));
      });
    }
    if(tree.isArray())tree.elements().forEachRemaining(value->documents(value,found));
  }
  static String configurationDigest(List<?> inputs) throws com.fasterxml.jackson.core.JsonProcessingException {
    return digest(JSON.writer().with(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
        .writeValueAsBytes(inputs));
  }

  private static String digest(byte[] bytes) {
    try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    catch(Exception impossible){throw new IllegalStateException(impossible);}
  }
}
