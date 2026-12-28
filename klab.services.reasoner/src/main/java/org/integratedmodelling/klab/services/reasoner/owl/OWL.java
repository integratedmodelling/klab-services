/*******************************************************************************
 * Copyright (C) 2007, 2015:
 *
 * - Ferdinando Villa <ferdinando.villa@bc3research.org> - integratedmodelling.org - any other
 * authors listed in @author annotations
 *
 * All rights reserved. This file is part of the k.LAB software suite, meant to enable modular,
 * collaborative, integrated development of interoperable data and model components. For details,
 * see http://integratedmodelling.org.
 *
 * This program is free software; you can redistribute it and/or modify it under the terms of the
 * Affero General Public License Version 3 or any later version.
 *
 * This program is distributed in the hope that it will be useful, but without any warranty; without
 * even the implied warranty of merchantability or fitness for a particular purpose. See the Affero
 * General Public License for more details.
 *
 * You should have received a copy of the Affero General Public License along with this program; if
 * not, write to the Free Software Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA
 * 02111-1307, USA. The license is also available at: https://www.gnu.org/licenses/agpl.html
 *******************************************************************************/
package org.integratedmodelling.klab.services.reasoner.owl;

import com.google.common.collect.BiMap;
import com.google.common.collect.HashBiMap;
import com.google.common.collect.Sets;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.lang.Axiom;
import org.integratedmodelling.common.logging.Logging;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.data.Metadata;
import org.integratedmodelling.klab.api.exceptions.KlabIOException;
import org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException;
import org.integratedmodelling.klab.api.exceptions.KlabUnimplementedException;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.lang.LogicalConnector;
import org.integratedmodelling.klab.api.lang.UnarySemanticOperator;
import org.integratedmodelling.klab.api.lang.kim.KimConcept;
import org.integratedmodelling.klab.api.lang.kim.KimNamespace;
import org.integratedmodelling.klab.api.lang.kim.KimOntology;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.Authority;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.runtime.Channel;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.klab.api.utils.Utils.CamelCase;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.services.reasoner.internal.CoreOntology;
import org.integratedmodelling.klab.services.reasoner.internal.CoreOntology.NS;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.*;
import org.semanticweb.owlapi.reasoner.*;
import org.semanticweb.owlapi.search.EntitySearcher;
import org.semanticweb.owlapi.util.AutoIRIMapper;
import org.semanticweb.owlapi.util.Version;
import org.springframework.util.StringUtils;

/**
 * Import concepts and properties from OWL ontologies.
 *
 * @author Ferd
 */
public class OWL {

  public static final String DEFAULT_ONTOLOGY_PREFIX = "http://integratedmodelling.org/ks";
  public static final String INTERNAL_ONTOLOGY_PREFIX =
      "http://integratedmodelling.org/ks/internal";

  private HashMap<String, KimNamespace> namespaces = new HashMap<>();
  private HashMap<String, Ontology> ontologies = new HashMap<>();
  private HashMap<String, String> iri2ns = new HashMap<>();
  private HashMap<String, OWLClass> systemConcepts = new HashMap<>();
  private HashMap<String, ConceptImpl> xsdMappings = new HashMap<>();
  private BiMap<String, OWLClass> owlClasses = HashBiMap.create();
  private BiMap<String, ConceptImpl> conceptsById = HashBiMap.create();
  private AtomicLong classId = new AtomicLong(1L);
  private Scope scope;
  private java.util.function.BiFunction<String, String, Concept> authorityResolver;

  public void setAuthorityResolver(
      java.util.function.BiFunction<String, String, Concept> resolver) {
    this.authorityResolver = resolver;
  }

  private boolean reasonerActive;
  private boolean reasonerSynchronizing = false;
  private int declarationStagingDepth;
  private final MonotoneRefinementSupport monotoneRefinements = new MonotoneRefinementSupport(this);
  private final AuthorityDependencySupport.Cache authorityDependencyCache =
      new AuthorityDependencySupport.Cache();

  AuthorityDependencySupport.Cache authorityDependencyCache() {
    return authorityDependencyCache;
  }

  Object structuralReasonerIdentity() {
    return reasoner;
  }

  private final IdentityRequirementSupport.Cache identityRequirementCache =
      new IdentityRequirementSupport.Cache();
  public String sourceValidationFingerprint(List<String> obligations) {
    return new AuthorityDependencySupport(this).sourceFingerprint(obligations);
  }

  private OWLOntologyManager inferenceManager;
  private Object inferenceBackend;
  private Set<OWLOntology> specializationOntologies;
  private final AtomicLong inferenceRevision = new AtomicLong();
  private long retainedInferenceRevision = -1;
  private final OWLOntologyChangeListener inferenceChanges = changes -> {
    if (!changes.isEmpty()) inferenceRevision.incrementAndGet();
  };

  private void prepareInferenceCache() {
    if (inferenceBackend != reasoner) {
      inferenceBackend = reasoner;
      inferenceRevision.incrementAndGet();
    }
    if (inferenceManager != manager) {
      if (inferenceManager != null) inferenceManager.removeOntologyChangeListener(inferenceChanges);
      inferenceManager = manager;
      if (manager != null) manager.addOntologyChangeListener(inferenceChanges);
      inferenceRevision.incrementAndGet();
    }
    long revision = inferenceRevision.get();
    if (retainedInferenceRevision != revision) {
      clearInferenceAnswers();
      retainedInferenceRevision = revision;
    }
  }

  // Answers belong to this buffered DL closure, never to a service-wide or caller cache.
  private final com.github.benmanes.caffeine.cache.Cache<OWLAxiom, Boolean> entailments =
      com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(20_000).recordStats().build();
  private final com.github.benmanes.caffeine.cache.Cache<OWLClassExpression, Boolean> satisfiability =
      com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(5_000).recordStats().build();
  private record HierarchyKey(OWLClassExpression expression, boolean direct, boolean subclasses) {}
  private record SpecializationKey(OWLClassExpression candidate, OWLClassExpression bound) {}
  private final com.github.benmanes.caffeine.cache.Cache<HierarchyKey, List<Set<OWLClass>>> hierarchyAnswers =
      com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(2_000).recordStats().build();
  private final com.github.benmanes.caffeine.cache.Cache<OWLClassExpression, Set<OWLClass>> equivalenceAnswers =
      com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(5_000).recordStats().build();
  private final com.github.benmanes.caffeine.cache.Cache<SpecializationKey, Boolean> specializationAnswers =
      com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(65_536).recordStats().build();
  private final com.github.benmanes.caffeine.cache.Cache<OWLClass, List<OWLClassExpression>> specializationParents =
      com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(5_000).recordStats().build();
  private record ClauseBoundsKey(OWLClass root, boolean applicabilityOnly) {}

  private final com.github.benmanes.caffeine.cache.Cache<ClauseBoundsKey, List<OWLSemanticClauseSupport.Bound>> clauseBounds =
      com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(2_000).recordStats().build();
  private OWLSemanticClauseSupport.BoundGraph boundGraph;

  private void clearInferenceAnswers() {
    boundGraph = null;
    entailments.invalidateAll(); satisfiability.invalidateAll();
    hierarchyAnswers.invalidateAll(); equivalenceAnswers.invalidateAll(); specializationAnswers.invalidateAll();
    specializationParents.invalidateAll();
    clauseBounds.invalidateAll();
  }

  /** Shared only within this actor's unchanged manager, ontology objects, imports and backend. */
  synchronized OWLSemanticClauseSupport.BoundGraph boundGraph(
      OWLOntology root, Runnable checkpoint, Runnable verifyUnchanged) {
    requireAvailableClosure();
    prepareSpecializationCache();
    checkpoint.run();
    verifyUnchanged.run();
    if (boundGraph == null || boundGraph.root != root) {
      long before = inferenceRevision.get();
      var index = BoundAxiomIndex.build(
          manager, OWLSemanticClauseSupport::marked, checkpoint, verifyUnchanged);
      prepareSpecializationCache();
      verifyUnchanged.run();
      if (before != inferenceRevision.get())
        throw new java.util.ConcurrentModificationException("Ontology changed during bound indexing");
      boundGraph = new OWLSemanticClauseSupport.BoundGraph(root, index);
      boundIndexBuilds++;
    }
    return boundGraph;
  }

  synchronized List<OWLSemanticClauseSupport.Bound> clauseBounds(OWLClass root, boolean applicabilityOnly,
      java.util.function.Supplier<List<OWLSemanticClauseSupport.Bound>> compute, Runnable checkpoint) {
    requireAvailableClosure();
    flushReasoner();
    prepareSpecializationCache();
    checkpoint.run();
    var key = new ClauseBoundsKey(root, applicabilityOnly);
    var known = clauseBounds.getIfPresent(key);
    if (known == null && applicabilityOnly) {
      var all = clauseBounds.getIfPresent(new ClauseBoundsKey(root, false));
      if (all != null) return all.stream().filter(OWLSemanticClauseSupport.Bound::applicability).toList();
    }
    if (known != null) return known;
    long revision = inferenceRevision.get();
    var result = compute.get();
    checkpoint.run();
    prepareSpecializationCache();
    if (revision == inferenceRevision.get()) clauseBounds.put(key, result);
    return result;
  }

  /** Only completed empty-visited searches may use this cache; recursive branch answers cannot. */
  synchronized boolean cachedSpecialization(OWLClassExpression candidate, OWLClassExpression bound,
      java.util.function.BooleanSupplier compute, Runnable checkpoint) {
    requireAvailableClosure(); prepareSpecializationCache(); checkpoint.run();
    var key = new SpecializationKey(candidate, bound);
    var known = specializationAnswers.getIfPresent(key);
    if (known != null) return known;
    long revision = inferenceRevision.get();
    boolean result = compute.getAsBoolean();
    checkpoint.run();
    prepareSpecializationCache();
    if (revision == inferenceRevision.get()) specializationAnswers.put(key, result);
    return result;
  }

  private void prepareSpecializationCache() {
    prepareInferenceCache();
    // The asserted fallback includes manager ontologies outside the DL imports. Removing
    // or replacing one may produce no axiom-change event, so identity is part of its key.
    var current = manager.getOntologies();
    if (specializationOntologies == null || current.size() != specializationOntologies.size()
        || current.stream().anyMatch(ontology -> !specializationOntologies.contains(ontology))) {
      specializationOntologies = Collections.newSetFromMap(new IdentityHashMap<>());
      specializationOntologies.addAll(current);
      inferenceRevision.incrementAndGet();
      prepareInferenceCache();
    }
  }

  /** HermiT can decide one strict subsumption without classifying every named class. */
  synchronized boolean properSubclass(OWLClass child, OWLClass parent) {
    requireAvailableClosure();
    if (child != null && parent != null && !child.equals(parent)
        && reasoner instanceof org.semanticweb.HermiT.Reasoner hermit
        && hasPinnedBufferingReasoner() && !reasonerSynchronizing
        && !hermit.isPrecomputed(InferenceType.CLASS_HIERARCHY)
        // HermiT tests membership in the buffered ontology here, even when the manager has edits.
        && hermit.isDefined(child) && hermit.isDefined(parent)) {
      var factory = manager.getOWLDataFactory();
      return isEntailed(factory.getOWLSubClassOfAxiom(child, parent))
          && !isEntailed(factory.getOWLSubClassOfAxiom(parent, child));
    }
    return getSubClasses(parent, false).containsEntity(child);
  }

  private NodeSet<OWLClass> hierarchyAnswer(OWLClassExpression expression, boolean direct, boolean subclasses) {
    prepareInferenceCache();
    var saved = hierarchyAnswers.get(new HierarchyKey(expression, direct, subclasses), key -> {
      var answer = key.subclasses() ? reasoner.getSubClasses(key.expression(), key.direct())
          : reasoner.getSuperClasses(key.expression(), key.direct());
      return answer.nodes().map(node -> Set.copyOf(node.getEntities())).toList();
    });
    // OWLAPI nodes are mutable. Keep the owned snapshot private, including equivalence groups.
    return new org.semanticweb.owlapi.reasoner.impl.OWLClassNodeSet(saved.stream()
        .map(group -> (Node<OWLClass>) new org.semanticweb.owlapi.reasoner.impl.OWLClassNode(group)));
  }

  /** Asserted edges only; each caller retains its own visited set and complete DL checks. */
  synchronized List<OWLClassExpression> specializationParents(OWLClass named) {
    requireAvailableClosure();
    prepareSpecializationCache();
    return specializationParents.get(named, key -> java.util.stream.Stream.concat(
        EntitySearcher.getSuperClasses(key, manager.ontologies()),
        EntitySearcher.getEquivalentClasses(key, manager.ontologies())).toList());
  }

  public Map<String, Map<String, Long>> inferenceCacheMetrics() {
    var result = new LinkedHashMap<String, Map<String, Long>>();
    if (reasoner instanceof IncrementalHierarchyReasoner backend)
      result.put("classification", backend.hierarchyMetrics());
    Map.of("entailments", entailments, "satisfiability", satisfiability,
        "hierarchy", hierarchyAnswers, "equivalence", equivalenceAnswers,
        "specialization", specializationAnswers, "specializationParents", specializationParents,
        "clauseBounds", clauseBounds).forEach((name, cache) -> {
      var stats = cache.stats();
      result.put(name, Map.of("hits", stats.hitCount(), "misses", stats.missCount(),
          "loadNanos", stats.totalLoadTime()));
    });
    return result;
  }

  IdentityRequirementSupport.Cache identityRequirementCache() {
    return identityRequirementCache;
  }

  private void structuralChanged() {
    inferenceRevision.incrementAndGet();
    clearInferenceAnswers();
    authorityDependencyCache.changed();
    identityRequirementCache.changed();
  }

  synchronized void prepareIdentityHierarchy() {
    requireAvailableClosure();
    if (reasoner != null && !reasoner.getPendingChanges().isEmpty()) flush();
  }

  public MonotoneRefinementSupport monotoneRefinements() {
    return monotoneRefinements;
  }

  private volatile boolean derivedClosureUnavailable;

  /** A failed retraction retires this semantic actor; recovery requires a fresh accepted actor. */
  public void quarantineDerivedClosure() {
    derivedClosureUnavailable = true;
  }

  public void requireAvailableClosure() {
    if (derivedClosureUnavailable)
      throw new org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException(
          "Semantic closure unavailable after failed derived-proof retraction; reload knowledge");
  }

  private long reasonerCreations,
      flushRequests,
      actualFlushes,
      satisfiabilityQueries,
      entailmentQueries, boundIndexBuilds;

  /**
   * Private compilation suppresses partial-graph DL queries until the complete candidate exists.
   */
  public synchronized AutoCloseable stageDeclarations() {
    declarationStagingDepth++;
    return () -> {
      synchronized (this) {
        if (declarationStagingDepth <= 0)
          throw new IllegalStateException("Unbalanced declaration staging");
        declarationStagingDepth--;
      }
    };
  }

  public synchronized Map<String, Long> compilationMetrics() {
    return Map.of(
        "boundIndexBuilds",
        boundIndexBuilds,
        "reasonerCreations",
        reasonerCreations,
        "flushRequests",
        flushRequests,
        "actualFlushes",
        actualFlushes,
        "satisfiabilityQueries",
        satisfiabilityQueries,
        "entailmentQueries",
        entailmentQueries);
  }

  private Ontology mergedReasonerOntology;
  private OWLReasoner reasoner;
  // HermiT queries mutate tableau state. Queries, flush, creation and disposal must
  // share this OWL instance's monitor; interrupt deliberately remains non-blocking.

  // this is the ontology that imports all concepts including the worldview, on which the OWL
  // reasoner operates
  public static String INTERNAL_REASONER_ONTOLOGY_ID = "k.reasoner";
  // concepts that start without a namespace end up here, which eventually will import the entire
  // worldview
  public static String INTERNAL_ONTOLOGY_ID = "k.derived";

  static EnumSet<SemanticType> emptyType = EnumSet.noneOf(SemanticType.class);

  Ontology nonSemanticConcepts;
  OWLOntologyManager manager = null;

  private Concept thing;
  private Concept nothing;

  private CoreOntology coreOntology;
  private final File privateKnowledgeDirectory;

  public OWL(Scope scope) {
    this(scope, null);
  }

  public OWL(Scope scope, File privateKnowledgeDirectory) {
    this.scope = scope;
    this.privateKnowledgeDirectory = privateKnowledgeDirectory;
  }

  public Concept nothing(String urn, Throwable... exceptions) {
    // TODO return a special nothing with the passed URN and the exceptions in metadata
    return getNothing();
  }

  /**
   * Source of truth for identifier-friendly reference names
   *
   * @param namespace
   * @param name
   * @return
   */
  public static String getCleanFullId(String namespace, String name) {
    return namespace.replaceAll("\\.", "_") + "__" + CamelCase.toLowerCase(name, '_');
  }

  private synchronized void registerOwlClass(OWLClass cls, String urn) {
    if (!owlClasses.containsValue(cls)) {
      owlClasses.put(urn, cls);
      structuralChanged();
    }
  }

  /**
   * Given a collection of namespace-specified knowledge and/or collections thereof, return the
   * ontology of a namespace that sits on top of all others in the asserted dependency chain and
   * imports all concepts. If that is not possible, return the "fallback" ontology which must
   * already import all the concepts (typically the one where the targets are used in a
   * declaration). Used to establish where to put derived concepts and restrictions so as to avoid
   * circular dependencies in the underlying OWL model while minimizing redundant concepts.
   *
   * @param targets
   * @return
   */
  public Ontology getTargetOntology(Ontology fallback, Object... targets) {

    Set<String> graph = new HashSet<>();
    if (targets != null) {
      for (Object o : targets) {
        if (o instanceof Semantics) {
          String nsid = ((Semantics) o).getNamespace();
          if (getNamespace(nsid) != null) {
            graph.add(nsid);
          }
        } else if (o instanceof Iterable) {
          for (Object u : (Iterable<?>) o) {
            if (u instanceof Semantics) {
              String nsid = ((Semantics) u).getNamespace();
              if (getNamespace(nsid) != null) {
                graph.add(nsid);
              }
            }
          }
        }
      }
    }

    String namespace = null;
    Set<String> os = new HashSet<>(graph);
    for (String a : graph) {
      if (namespace == null) {
        namespace = a;
      }
      for (String b : os) {
        KimNamespace ns = getNamespace(b);
        if (!b.equals(a) && ns.getImports().containsKey(a)) {
          namespace = b;
        }
      }
    }

    /*
     * candidate namespace must already import all the others. If not, choose the
     * fallback ontology which must be guaranteed to contain all the imports
     * already.
     */
    boolean transitive = true;
    KimNamespace ns = getNamespace(namespace);
    for (String s : graph) {
      if (!s.equals(ns.getUrn()) && !ns.getImports().containsKey(s)) {
        transitive = false;
        break;
      }
    }
    return (Ontology) (transitive && ns != null ? getOntology(ns.getUrn()) : fallback);
  }

  public Ontology requireOntology(String id) {
    return requireOntology(id == null ? INTERNAL_ONTOLOGY_ID : id, DEFAULT_ONTOLOGY_PREFIX);
  }

  public Ontology requireOntology(String id, String prefix) {

    if (manager == null)
      throw new org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException(
          "Reasoner knowledge is unavailable: OWL has not been initialized; check worldview diagnostics");
    if (ontologies.get(id) != null) {
      return ontologies.get(id);
    }

    Ontology ret = null;
    try {
      OWLOntology o = manager.createOntology(IRI.create(prefix + "/" + id));
      ret = new Ontology(this, o, id);
      ontologies.put(id, ret);
      iri2ns.put(((Ontology) ret).getPrefix(), id);
    } catch (OWLOntologyCreationException e) {
      throw new KlabInternalErrorException(e);
    }

    return ret;
  }

  /**
   * Get the IProperty corresponding to the OWL class passed. Throws an unchecked exception if not
   * found.
   *
   * @param expression
   * @return the property for the class
   */
  public Property getPropertyFor(OWLPropertyExpression expression) {

    Property ret = null;
    OWLProperty owl =
        expression instanceof OWLObjectPropertyExpression objectProperty
            ? objectProperty.getNamedProperty()
            : (OWLProperty) expression;
    String sch = owl.getIRI().getNamespace();
    if (sch.endsWith("#")) {
      sch = sch.substring(0, sch.length() - 1);
    }
    if (sch.endsWith("/")) {
      sch = sch.substring(0, sch.length() - 1);
    }
    Ontology ontology = getOntology(iri2ns.get(sch));
    if (ontology != null) {
      ret = ontology.getProperty(owl.getIRI().getFragment());
    }

    if (ret == null) {
      throw new KlabInternalErrorException(
          "internal: OWL entity " + owl + " does not correspond to a known ontology");
    }

    return ret;
  }

  /** True after OWL initialization, including when inference is disabled. */
  public boolean isInitialized() {
    return manager != null && mergedReasonerOntology != null;
  }

  public synchronized void initialize(KimOntology rootDomain) {

    reset();

    manager = OWLManager.createOWLOntologyManager();
    // this.loadPath = loadPath;
    coreOntology =
        privateKnowledgeDirectory == null
            ? new CoreOntology(ServiceConfiguration.INSTANCE.getDataPath("knowledge"), this)
            : new CoreOntology(privateKnowledgeDirectory, this, false);
    if (privateKnowledgeDirectory != null) {
      var root = privateKnowledgeDirectory.toPath().toAbsolutePath().normalize();
      var local = new AutoIRIMapper(privateKnowledgeDirectory, true);
      manager
          .getIRIMappers()
          .add(
              iri -> {
                if ("file".equalsIgnoreCase(iri.toURI().getScheme())) {
                  if (!java.nio.file.Path.of(iri.toURI())
                      .toAbsolutePath()
                      .normalize()
                      .startsWith(root))
                    throw new KlabValidationException(
                        "Candidate OWL import escaped its private catalog: " + iri);
                  return iri;
                }
                // The mapper also assigns document IRIs during creation of source/internal
                // ontologies.
                // Keep these generated documents local; a missing import then fails as a local
                // file,
                // rather than permitting an HTTP fallback. Core imports still require captured
                // bytes.
                if (iri.toString().startsWith(DEFAULT_ONTOLOGY_PREFIX + "/")) {
                  return IRI.create(
                      root.resolve("generated-" + privateDocumentHash(iri) + ".owl").toUri());
                }
                var document = local.getDocumentIRI(iri);
                if (document == null)
                  throw new KlabValidationException(
                      "Candidate OWL import is absent from its captured catalog: " + iri);
                return document;
              });
    }
    // coreOntology.load(monitor);
    load(coreOntology.getRoot());

    /*
     * FIXME manual mapping until I understand what's going on with BFO, whose
     * concepts have a IRI that does not contain the namespace.
     */
    iri2ns.put("http://purl.obolibrary.org/obo", "bfo");

    /*
     * TODO insert basic datatypes as well
     */
    this.systemConcepts.put("owl:Thing", manager.getOWLDataFactory().getOWLThing());
    this.systemConcepts.put("owl:Nothing", manager.getOWLDataFactory().getOWLNothing());

    coreOntology.validateRootDomain(rootDomain, scope);

    this.mergedReasonerOntology =
        (Ontology) requireOntology(INTERNAL_REASONER_ONTOLOGY_ID, OWL.INTERNAL_ONTOLOGY_PREFIX);
    this.mergedReasonerOntology.setInternal(true);

    /*
     * all namespaces so far are internal, and just these.
     */
    for (KimNamespace ns : this.namespaces.values()) {
      // ((Namespace) ns).setInternal(true);
      getOntology(ns.getUrn()).setInternal(true);
    }

    this.nonSemanticConcepts = requireOntology("nonsemantic", INTERNAL_ONTOLOGY_PREFIX);

    /*
     * create an independent ontology for the non-semantic types we encounter.
     */
    // if (Namespaces.INSTANCE.getNamespace(ONTOLOGY_ID) == null) {
    // Namespaces.INSTANCE.registerNamespace(new Namespace(ONTOLOGY_ID, null,
    // overall),
    // monitor);
    // }
    if (privateKnowledgeDirectory != null || ServiceConfiguration.INSTANCE.useReasoner()) {
      this.reasoner = new IncrementalHierarchyReasoner(mergedReasonerOntology.getOWLOntology());
      reasonerCreations++;
      reasonerActive = true;
    }

    for (KimNamespace ns : this.namespaces.values()) {
      registerWithReasoner(getOntology(ns.getUrn()));
    }
  }

  public synchronized void reset() {
    if (inferenceManager != null) inferenceManager.removeOntologyChangeListener(inferenceChanges);
    inferenceManager = null;
    inferenceRevision.incrementAndGet();
    clearInferenceAnswers();
    authorityDependencyCache.reset();
    identityRequirementCache.reset();
    monotoneRefinements.reset(true);
    if (reasoner != null) {
      reasoner.dispose();
      reasoner = null;
    }
    reasonerActive = false;
    mergedReasonerOntology = null;
    nonSemanticConcepts = null;
    coreOntology = null;
    thing = null;
    nothing = null;
    namespaces.clear();
    ontologies.clear();
    iri2ns.clear();
    systemConcepts.clear();
    xsdMappings.clear();
    owlClasses.clear();
    conceptsById.clear();
    classId.set(1L);
    manager = null;
    coreAliasDocumentation.reset();
  }

  private static String privateDocumentHash(IRI iri) {
    try {
      return java.util.HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(iri.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  private final CoreAliasDocumentation coreAliasDocumentation = new CoreAliasDocumentation(this);

  public CoreAliasDocumentation coreAliasDocumentation() {
    return coreAliasDocumentation;
  }

  public CoreOntology getCoreOntology() {
    return this.coreOntology;
  }

  /** Reject unavailable operator bases before creating a definition or writing any axioms. */
  private void requireOperatorSuperclass(String coreId) {
    if (getConcept(coreId) == null) {
      throw new KlabValidationException(
          "Required operator superclass is unavailable in the core ontology: " + coreId);
    }
  }

  String importOntology(
      OWLOntology ontology, String resource, String namespace, boolean imported, Channel monitor) {

    if (!ontologies.containsKey(namespace)) {
      ontologies.put(namespace, new Ontology(this, ontology, namespace));
    }

    /*
     * seen already?
     */
    if (this.namespaces.containsKey(namespace)) {
      return namespace;
    }

    // FIXME needs a local namespace implementation for ontologies
    // Namespace ns = new Namespace(namespace, new File(resource),
    // ontologies.get(namespace));
    //
    // this.namespaces.put(namespace, ns);

    return namespace;
  }

  /*
   * the three knowledge manager methods we implement, so we can serve as delegate
   * to a KM for these.
   */
  public Concept getConcept(String concept) {

    Concept result = null;

    if (concept.equals("owl:Nothing")) {
      return nothing;
    }

    if (QualifiedName.validate(concept)) {

      QualifiedName st = new QualifiedName(concept);

      if (Character.isUpperCase(st.getNamespace().charAt(0))) {

        if (authorityResolver != null)
          result =
              authorityResolver.apply(
                  st.getNamespace(),
                  org.integratedmodelling.klab.api.services.reasoner.objects.AuthorityIdentitySyntax
                      .decode(removeTicks(st.getName())));

      } else {

        if (authorityResolver != null) {
          result = authorityResolver.apply(st.getNamespace(), st.getName());
          if (result != null) return result;
        }
        Ontology o = ontologies.get(st.getNamespace());
        if (o == null) {
          OWLClass systemConcept = this.systemConcepts.get(st.toString());
          if (systemConcept != null) {
            result =
                makeConcept(
                    systemConcept,
                    st.getName(),
                    st.getNamespace(),
                    emptyType,
                    st.getNamespace() + ":" + st.getName());
          }
        } else {
          result = o.getConcept(st.getName());
        }
      }
    }

    if (result != null && CoreOntology.CORE_ONTOLOGY_NAME.equals(result.getNamespace()))
      coreAliasDocumentation.track(result);
    return result;
  }

  // careful: not reentrant on purpose. Can't already have the class in the caches or an exception
  // will be thrown. Must release the ontology in advance. Used in Ontology but should be private.
  synchronized Concept makeConcept(
      OWLClass owlClass,
      String id,
      String ontologyName,
      Collection<SemanticType> type,
      String klabUrl) {

    var existingId = owlClasses.inverse().get(owlClass);
    if (existingId != null) {
      ConceptImpl existing = conceptsById.get(existingId);
      if (existing != null) {
        if (existing.getName() == null) {
          existing.setName(id);
        }
        if (existing.getNamespace() == null) {
          existing.setNamespace(ontologyName);
        }
        if (existing.getUrn() == null) {
          existing.setUrn(ontologyName + ":" + id);
        }
        existing.getType().addAll(type);
        return existing;
      }
    }

    ConceptImpl ret = new ConceptImpl();

    if (CoreOntology.CORE_ONTOLOGY_NAME.equals(ontologyName)) {
      ret.setAbstract(true);
      ret.setReferenceName(CoreOntology.CORE_ONTOLOGY_NAME + "_" + id.toLowerCase());
    }

    /*
    This will throw an exception if the class is already there. Count on the releaseOntology() having
    been called and having worked before this happens.
     */
    ret.setUrn(klabUrl == null ? (ontologyName + ":" + id) : klabUrl);
    registerOwlClass(owlClass, ret.getUrn());
    // TODO name and namespace may live as metadata
    ret.setName(id);
    ret.setNamespace(ontologyName);
    ret.getType().addAll(type);
    var relationshipAxes =
        RelationshipOntologySupport.read(owlClass, manager.ontologies().toList());
    if (relationshipAxes != null) relationshipAxes.apply(ret.getType());
    registerConcept(ret);
    return ret;
  }

  private String removeTicks(String id) {
    if (id.startsWith("'") || id.startsWith("\"")) {
      id = id.substring(1);
    }
    if (id.endsWith("'") || id.endsWith("\"")) {
      id = id.substring(0, id.length() - 1);
    }
    return id;
  }

  public Property getProperty(String concept) {

    Property result = null;

    if (QualifiedName.validate(concept)) {
      String[] conceptSpaceAndLocalName = QualifiedName.splitIdentifier(concept);
      Ontology o = ontologies.get(conceptSpaceAndLocalName[0]);
      if (o != null) {
        result = o.getProperty(conceptSpaceAndLocalName[1]);
        if (result == null && !conceptSpaceAndLocalName[1].startsWith("p")) {
          result = o.getProperty("p" + conceptSpaceAndLocalName[1]);
        }
      }
    }
    return result;
  }

  // public KConcept getLeastGeneralCommonConcept(Collection<KConcept> cc) {
  // KConcept ret = null;
  // KConcept tmpConcept;
  //
  // for (KConcept concept : cc) {
  // if (ret == null) {
  // ret = concept;
  // } else {
  // tmpConcept = ((Concept) ret).getLeastGeneralCommonConcept(concept);
  // if (tmpConcept != null) {
  // ret = tmpConcept;
  // }
  // }
  // }
  //
  // return ret;
  // }

  /**
   * Return the ontology for the given namespace ID (short name).
   *
   * @param ns
   * @return the ontology
   */
  public Ontology getOntology(String ns) {
    return (Ontology) ontologies.get(ns);
  }

  public Concept getRootConcept() {
    if (this.thing == null) {
      this.thing = new ConceptImpl();
      registerOwlClass(manager.getOWLDataFactory().getOWLThing(), "owl:Thing");
      ((ConceptImpl) this.thing).setUrn("owl:Thing");
      ((ConceptImpl) this.thing).setNamespace("owl");
      registerConcept((ConceptImpl) this.thing);
    }
    return this.thing;
  }

  public synchronized void registerConcept(ConceptImpl concept) {
    this.conceptsById.put(concept.getUrn(), concept);
  }

  /** Read an already owned canonical meaning without authority lookup, parsing or invention. */
  public synchronized Concept existingMeaning(String urn) {
    return conceptsById.get(urn);
  }

  /**
   * Change the semantic URN of a generated concept without leaving the OWL registries keyed by its
   * previous URN. Canonical concepts returned for aliases must never be passed here.
   */
  public synchronized void setConceptUrn(ConceptImpl concept, String urn) {
    String previousUrn = concept.getUrn();
    if (Objects.equals(previousUrn, urn)) {
      return;
    }
    structuralChanged();

    if (conceptsById.get(previousUrn) == concept) {
      OWLClass owlClass = owlClasses.remove(previousUrn);
      conceptsById.remove(previousUrn);
      concept.setUrn(urn);
      if (owlClass != null) {
        owlClasses.put(urn, owlClass);
      }
      conceptsById.put(urn, concept);
    } else {
      concept.setUrn(urn);
    }
  }

  public String getConceptSpace(IRI iri) {

    if (iri2ns.containsKey(iri.toString())) {
      return iri2ns.get(iri.toString());
    }

    String oIri = removeEntity(iri);
    String ret = iri2ns.get(oIri);

    if (ret == null) {
      /*
       * happens, whenever we depend on a concept from a server ontology not loaded
       * yet. Must find a way to deal with this.
       */
      ret = Utils.URLs.getNameFromURL(oIri);
    }

    return ret;
  }

  private String removeEntity(IRI iri) {
    String eiri = iri.toString();
    if (eiri.contains("#")) {
      eiri = eiri.substring(0, eiri.lastIndexOf('#'));
    } else {
      eiri = eiri.substring(0, eiri.lastIndexOf('/'));
    }
    return eiri;
  }

  /**
   * Load OWL files from given directory and in its subdirectories, using a prefix mapper to resolve
   * URLs internally and deriving ontology names from the relative paths. This uses the resolver
   * passed at initialization only to create the namespace. It's only meant for core knowledge not
   * seen by users.
   *
   * @param kdir
   */
  public void load(File kdir) {

    AutoIRIMapper imap = new AutoIRIMapper(kdir, true);
    manager.addIRIMapper(imap);

    File[] files = kdir.listFiles();
    // null in error
    if (files != null) {
      for (File fl : files) {
        loadInternal(fl, "", false, null);
      }
    } else {
      throw new KlabIOException("Errors reading core ontologies: system will be nonfunctional.");
    }
  }

  /**
   * @param f
   * @param path
   * @param forcePath disregard directory structure and use passed path as prefix for ontology
   * @param monitor
   */
  private void loadInternal(File f, String path, boolean forcePath, Channel monitor) {

    String pth =
        path == null
            ? ""
            : (path
                + (path.isEmpty() ? "" : ".")
                + org.integratedmodelling.klab.services.reasoner.internal.CoreOntologyCatalog
                    .segment(f.getName()));

    if (forcePath) {
      pth = path;
    }

    if (f.isDirectory()) {
      if (!f.getName().startsWith(".")) {
        for (File fl : Objects.requireNonNull(f.listFiles())) {
          loadInternal(fl, pth, false, monitor);
        }
      }
    } else if (Utils.Files.getFileExtension(f.toString()).equals("owl")) {

      try (InputStream input = new FileInputStream(f)) {

        OWLOntology ontology = manager.loadOntologyFromOntologyDocument(input);
        input.close();
        Ontology ont = new Ontology(this, ontology, pth);
        ont.setResourceUrl(f.toURI().toURL().toString());
        ontologies.put(pth, ont);
        iri2ns.put(ont.getPrefix(), pth);

      } catch (OWLOntologyAlreadyExistsException e) {

        /*
         * already imported- wrap it and use it as is.
         */
        OWLOntology ont = manager.getOntology(e.getOntologyID());
        if (ont != null && ontologies.get(pth) == null) {
          Ontology o = new Ontology(this, ont, pth);
          try {
            o.setResourceUrl(f.toURI().toURL().toString());
          } catch (MalformedURLException e1) {
          }
          ontologies.put(pth, o);
          Optional<IRI> ontologyIri = ont.getOntologyID().getOntologyIRI();
          if (ontologyIri.isPresent()) {
            iri2ns.put(ontologyIri.get().toString(), pth);
          }
        }

      } catch (Exception e) {

        if (privateKnowledgeDirectory != null)
          throw new KlabValidationException(
              "Candidate core ontology could not be loaded: " + f + ": " + e.getMessage());

        /*
         * everything else is probably an error
         */
        if (monitor != null) {
          monitor.error(new KlabIOException("reading " + f + ": " + e.getMessage()));
        } else {
          Logging.INSTANCE.error(e);
        }
      }

      Ontology o = ontologies.get(pth);
      if (o != null) {
        /*
         * FIXME create namespace
         */
        // Namespace ns = new Namespace(pth, f, o);
        // // ns.setId(pth);
        // // ns.setResourceUrl(f.toString());
        // // ns.setOntology(o);
        // this.namespaces.put(pth, ns);
      }
    }
  }

  public Concept getAuthorityConcept(Authority.Identity identity) {

    if (identity == null) {
      return null;
    }

    if (Utils.Notifications.hasErrors(identity.getNotifications())) {
      return null;
    }

    String oid = "auth_" + Utils.Paths.getFirst(identity.getAuthorityName(), ".").toLowerCase();
    boolean isNew = getOntology(oid) == null;
    Ontology ontology = requireOntology(oid, OWL.INTERNAL_ONTOLOGY_PREFIX);

    if (isNew) {
      ontology.setInternal(true);
      registerWithReasoner(ontology);
      // authorityOntologyIds.add(oid);
    }

    Concept ret = ontology.getConcept(identity.getConceptName());
    if (ret == null) {

      List<Axiom> axioms = new ArrayList<>();
      Set<SemanticType> type = UnarySemanticOperator.getType("identity", null);
      type.add(SemanticType.AUTHORITY_IDENTITY);

      // lookup parent if any; otherwise ensure we have a suitable parent
      String baseIdentity = identity.getBaseIdentity();
      if (baseIdentity == null) {
        baseIdentity = StringUtils.capitalize(oid.toLowerCase()) + "Identity";
      } else {
        // TODO recursively resolve the base identity
        throw new KlabUnimplementedException(
            "explicit base identities for authority concepts are still unimplemented");
      }

      String pName = "is" + baseIdentity;
      Concept base = ontology.getConcept(baseIdentity);
      if (base == null) {
        axioms.add(Axiom.ClassAssertion(baseIdentity, type));
        // TODO check - there should be a base identity per leaf vocabulary
        axioms.add(Axiom.AnnotationAssertion(baseIdentity, NS.BASE_DECLARATION, "true"));
        axioms.add(
            Axiom.AnnotationAssertion(
                baseIdentity, NS.AUTHORITY_ID_PROPERTY, identity.getAuthorityName()));
        axioms.add(
            Axiom.AnnotationAssertion(
                baseIdentity,
                NS.REFERENCE_NAME_PROPERTY,
                "auth_"
                    + identity.getAuthorityName().toLowerCase()
                    + "_"
                    + baseIdentity.toLowerCase()));
        axioms.add(Axiom.ObjectPropertyAssertion(pName));
        axioms.add(Axiom.ObjectPropertyRange(pName, baseIdentity));
        axioms.add(Axiom.SubObjectProperty(NS.HAS_IDENTITY_PROPERTY, pName));
        axioms.add(
            Axiom.AnnotationAssertion(
                baseIdentity, NS.TRAIT_RESTRICTING_PROPERTY, oid + ":" + pName));
      }

      // if we created the parent, add the restricting property and prepare to
      // give it to the new identity

      axioms.add(Axiom.ClassAssertion(identity.getConceptName(), type));
      axioms.add(Axiom.SubClass(baseIdentity, identity.getConceptName()));
      axioms.add(
          Axiom.AnnotationAssertion(
              identity.getConceptName(),
              NS.REFERENCE_NAME_PROPERTY,
              "auth_"
                  + identity.getAuthorityName().toLowerCase()
                  + "_"
                  + identity.getConceptName().toLowerCase()));
      axioms.add(
          Axiom.AnnotationAssertion(
              identity.getConceptName(), Metadata.DC_LABEL, identity.getLabel()));
      axioms.add(
          Axiom.AnnotationAssertion(
              identity.getConceptName(), NS.DISPLAY_LABEL_PROPERTY, identity.getLabel()));
      axioms.add(
          Axiom.AnnotationAssertion(
              identity.getConceptName(), NS.AUTHORITY_ID_PROPERTY, identity.getAuthorityName()));
      axioms.add(
          Axiom.AnnotationAssertion(
              identity.getConceptName(), Metadata.DC_COMMENT, identity.getDescription()));
      axioms.add(
          Axiom.AnnotationAssertion(
              identity.getConceptName(), NS.CONCEPT_DEFINITION_PROPERTY, identity.getLocator()));

      ontology.define(axioms);

      ret = ontology.getConcept(identity.getConceptName());
    }

    return ret;
  }

  public Ontology refreshOntology(URL url, String id) {

    InputStream input;
    Ontology ret = null;

    try {
      input = url.openStream();
      OWLOntology ontology = manager.loadOntologyFromOntologyDocument(input);
      input.close();
      ret = new Ontology(this, ontology, id);
      ret.setResourceUrl(url.toString());
      ontologies.put(id, ret);
      iri2ns.put(ret.getPrefix(), id);

    } catch (OWLOntologyAlreadyExistsException e) {

      /*
       * already imported- wrap it and use it as is.
       */
      OWLOntology ont = manager.getOntology(e.getOntologyID());
      if (ont != null && ontologies.get(id) == null) {
        Ontology ontology = new Ontology(this, ont, id);
        ontologies.put(id, ontology);
        iri2ns.put(ontology.getPrefix(), id);
      }

    } catch (Exception e) {

      /*
       * everything else is probably an error
       */
      throw new KlabIOException(e);
    }

    Ontology o = ontologies.get(id);
    if (o != null) {
      /*
       * FIXME create namespace
       */
      // Namespace ns = new Namespace(id, new File(url.getFile()), o);
      // // INamespaceDefinition ns = (INamespaceDefinition) _resolver
      // // .newLanguageObject(INamespace.class, null);
      // // ns.setId(id);
      // // ns.setResourceUrl(url.toString());
      // // ns.setOntology(o);
      // this.namespaces.put(id, ns);
    }

    return ret;
  }

  public ConceptImpl getDatatypeMapping(String string) {
    return this.xsdMappings.get(string);
  }

  public ConceptImpl registerDatatypeMapping(String xsd, ConceptImpl concept) {
    return this.xsdMappings.put(xsd, concept);
  }

  public void releaseOntology(Ontology ontology) {
    structuralChanged();
    var documentedSubjects = coreAliasDocumentation.documentedSubjects(ontology);
    this.namespaces.remove(ontology.getName());
    var onto = ontologies.remove(ontology.getName());
    for (var concept : onto.getConcepts()) {
      if (concept instanceof ConceptImpl conceptImpl) {
        conceptsById.remove(conceptImpl.getUrn());
        owlClasses.remove(conceptImpl.getUrn());
      }
    }
    iri2ns.remove(((Ontology) ontology).getPrefix());
    manager.removeOntology(((Ontology) ontology).ontology);
    coreAliasDocumentation.refresh(documentedSubjects);
  }

  public void clear() {
    Collection<String> keys = new HashSet<>(ontologies.keySet());
    for (String o : keys) {
      releaseOntology(getOntology(o));
    }
  }

  public Collection<Ontology> getOntologies(boolean includeInternal) {
    ArrayList<Ontology> ret = new ArrayList<>();
    for (Ontology o : ontologies.values()) {
      if (((Ontology) o).isInternal() && !includeInternal) continue;
      ret.add(o);
    }
    return ret;
  }

  public KimNamespace getNamespace(String ns) {
    return this.namespaces.get(ns);
  }

  public Collection<KimNamespace> getNamespaces() {
    return this.namespaces.values();
  }

  public Collection<Concept> listConcepts(boolean includeInternal) {

    ArrayList<Concept> ret = new ArrayList<>();

    for (Ontology o : ontologies.values()) {
      if (((Ontology) o).isInternal() && !includeInternal) continue;
      ret.addAll(o.getConcepts());
    }
    return ret;
  }

  public synchronized Concept getNothing() {
    if (this.nothing == null) {
      this.nothing = new ConceptImpl();
      this.nothing.getType().add(SemanticType.NOTHING);
      ((ConceptImpl) this.nothing).setNonSemanticId(ConceptImpl.NOTHING_ID);
      ((ConceptImpl) this.nothing).setUrn("owl:Nothing");
      ((ConceptImpl) this.nothing).setNamespace("owl");
    }
    if (manager != null && !owlClasses.containsKey("owl:Nothing")) {
      registerOwlClass(manager.getOWLDataFactory().getOWLNothing(), "owl:Nothing");
      registerConcept((ConceptImpl) this.nothing);
    }
    return this.nothing;
  }

  public Collection<Concept> unwrap(OWLClassExpression cls) {

    Set<Concept> ret = new HashSet<>();
    if (cls instanceof OWLObjectIntersectionOf) {
      for (OWLClassExpression o : ((OWLObjectIntersectionOf) cls).getOperands()) {
        ret.addAll(unwrap(o));
      }
    } else if (cls instanceof OWLObjectUnionOf) {
      for (OWLClassExpression o : ((OWLObjectUnionOf) cls).getOperands()) {
        ret.addAll(unwrap(o));
      }
    } else if (cls instanceof OWLClass) {
      ret.add(getExistingOrCreate(cls.asOWLClass()));
    }
    return ret;
  }

  /**
   * Get the restricted classes only if the target concept of the restriction is the one passed.
   * This simply returns one class - TODO improve API.
   *
   * @param target
   * @param restricted
   * @return
   */
  public Concept getDirectRestrictedClass(Concept target, Property restricted) {
    OWLClass owl = getOWLClass(target);
    if (owl == null) {
      return null;
    }
    synchronized (owl) {
      for (OWLClassExpression s :
          EntitySearcher.getSuperClasses(owl, manager.ontologies()).toList()) {
        if (s instanceof OWLQuantifiedRestriction<?> restriction) {
          if (getPropertyFor(restriction.getProperty()).is(restricted, this)
              && restriction.getFiller() instanceof OWLClassExpression filler) {
            Collection<Concept> concepts = unwrap(filler);
            if (concepts != null) {
              return concepts.iterator().next();
            }
          }
        }
      }
    }
    return null;
  }

  /**
   * Return all the concepts directly restricted by this property.
   *
   * @param target
   * @param restricted
   * @return
   */
  public Collection<Concept> getDirectRestrictedClasses(Concept target, Property restricted) {
    Set<Concept> ret = new HashSet<>();
    OWLClass owl = getOWLClass(target);
    if (owl == null) {
      Logging.INSTANCE.warn("no OWL class for concept " + target.getUrn());
      return ret;
    }
    synchronized (owl) {
      for (OWLClassExpression s :
          EntitySearcher.getSuperClasses(owl, manager.ontologies()).toList()) {
        if (s instanceof OWLQuantifiedRestriction<?> restriction) {
          if (getPropertyFor(restriction.getProperty()).is(restricted, this)
              && restriction.getFiller() instanceof OWLClassExpression filler) {
            ret.addAll(unwrap(filler));
          }
        }
      }
    }
    return ret;
  }

  /**
   * Return the concept or concepts (if a union) restricted by the passed object property in the
   * restriction closest to the passed concept in its asserted parent hierarchy.
   *
   * @param target
   * @param restricted
   * @return the concepts restricted in the target by the property
   */
  public Collection<Concept> getRestrictedClasses(Concept target, Property restricted) {
    return new SpecializingRestrictionVisitor(target, restricted, true, this).getResult();
  }

  /** Asserted origins of an effective restriction, including named ancestors and intersections. */
  public String restrictionProvenance(Concept source, Property property, Concept target) {
    var origins = new java.util.TreeSet<String>();
    var visited = new java.util.HashSet<org.semanticweb.owlapi.model.OWLClass>();
    class Origins {
      void visit(org.semanticweb.owlapi.model.OWLClassExpression expression, String origin) {
        if (expression instanceof org.semanticweb.owlapi.model.OWLClass named) {
          if (!visited.add(named)) return;
          for (var ontology : manager.getOntologies()) {
            for (var axiom : ontology.getSubClassAxiomsForSubClass(named))
              visit(axiom.getSuperClass(), ontology.getOntologyID() + " " + axiom);
            for (var axiom : ontology.getEquivalentClassesAxioms(named))
              for (var equivalent : axiom.getClassExpressions())
                if (!equivalent.equals(named))
                  visit(equivalent, ontology.getOntologyID() + " " + axiom);
          }
        } else if (expression
            instanceof org.semanticweb.owlapi.model.OWLObjectIntersectionOf intersection) {
          for (var operand : intersection.getOperands()) visit(operand, origin);
        } else if (expression
                instanceof org.semanticweb.owlapi.model.OWLQuantifiedRestriction<?> restriction
            && restriction.getFiller()
                instanceof org.semanticweb.owlapi.model.OWLClassExpression filler
            && getPropertyFor(restriction.getProperty()).equals(property)
            && unwrap(filler).contains(target)) origins.add(origin);
      }
    }
    new Origins().visit(getOWLClass(source), source.getUrn());
    return origins.isEmpty()
        ? "Entailed: " + source.getUrn() + " " + property + " " + target.getUrn()
        : String.join("\n", origins);
  }

  public Collection<Concept> getRestrictedClasses(
      Concept target, Property restricted, boolean useSuperproperties) {
    return new SpecializingRestrictionVisitor(target, restricted, useSuperproperties, this)
        .getResult();
  }

  public void restrictSome(Concept target, Property property, Concept filler, Ontology ontology) {
    getTargetOntology(ontology, target, property, filler)
        .define(
            Collections.singleton(
                Axiom.SomeValuesFrom(
                    target.getNamespace() + ":" + target.getName(),
                    property.toString(),
                    filler.getNamespace() + ":" + filler.getName())));
  }

  public void restrictAll(
      Concept target,
      Property property,
      LogicalConnector how,
      Collection<Concept> fillers,
      Ontology ontology) {

    if (fillers.size() == 1) {
      restrictAll(target, property, fillers.iterator().next(), ontology);
      return;
    }

    if (!(how.equals(LogicalConnector.INTERSECTION) || how.equals(LogicalConnector.UNION))) {
      throw new IllegalArgumentException("connectors can only be union or intersection");
    }

    Set<OWLClassExpression> classes = new HashSet<>();
    for (Concept c : fillers) {
      classes.add(getOWLClass(c));
    }
    OWLDataFactory factory = manager.getOWLDataFactory();
    OWLClassExpression union =
        how.equals(LogicalConnector.UNION)
            ? factory.getOWLObjectUnionOf(classes)
            : factory.getOWLObjectIntersectionOf(classes);
    OWLClassExpression restriction =
        factory.getOWLObjectAllValuesFrom(property._owl.asOWLObjectProperty(), union);
    manager.addAxiom(
        (getTargetOntology(ontology, target, property, fillers)).ontology,
        factory.getOWLSubClassOfAxiom(getOWLClass(target), restriction));
  }

  public void restrictSome(
      Concept target,
      Property property,
      LogicalConnector how,
      Collection<Concept> fillers,
      Ontology ontology) {

    if (fillers.size() == 1) {
      restrictSome(target, property, fillers.iterator().next(), ontology);
      return;
    }

    if (!(how.equals(LogicalConnector.INTERSECTION) || how.equals(LogicalConnector.UNION))) {
      throw new IllegalArgumentException("connectors can only be union or intersection");
    }

    Set<OWLClassExpression> classes = new HashSet<>();
    for (Concept c : fillers) {
      classes.add(getOWLClass(c));
    }
    OWLDataFactory factory = manager.getOWLDataFactory();
    OWLClassExpression union =
        how.equals(LogicalConnector.UNION)
            ? factory.getOWLObjectUnionOf(classes)
            : factory.getOWLObjectIntersectionOf(classes);
    OWLClassExpression restriction =
        factory.getOWLObjectSomeValuesFrom(property._owl.asOWLObjectProperty(), union);
    manager.addAxiom(
        getTargetOntology(ontology, target, property, fillers).ontology,
        factory.getOWLSubClassOfAxiom(getOWLClass(target), restriction));
  }

  public void restrictAll(Concept target, Property property, Concept filler, Ontology ontology) {
    getTargetOntology(ontology, target, property, filler)
        .define(
            Collections.singleton(
                Axiom.AllValuesFrom(
                    target.getNamespace() + ":" + target.getName(),
                    property.toString(),
                    filler.getNamespace() + ":" + filler.getName())));
  }

  public void restrictAtLeast(
      Concept target,
      Property property,
      LogicalConnector how,
      Collection<Concept> fillers,
      int min,
      Ontology ontology) {

    if (fillers.size() == 1) {
      restrictAtLeast(target, property, fillers.iterator().next(), min, ontology);
      return;
    }

    if (!(how.equals(LogicalConnector.INTERSECTION) || how.equals(LogicalConnector.UNION))) {
      throw new IllegalArgumentException("connectors can only be union or intersection");
    }

    Set<OWLClassExpression> classes = new HashSet<>();
    for (Concept c : fillers) {
      classes.add(getOWLClass(c));
    }
    OWLDataFactory factory = manager.getOWLDataFactory();
    OWLClassExpression union =
        how.equals(LogicalConnector.UNION)
            ? factory.getOWLObjectUnionOf(classes)
            : factory.getOWLObjectIntersectionOf(classes);
    OWLClassExpression restriction =
        factory.getOWLObjectMinCardinality(min, property._owl.asOWLObjectProperty(), union);
    manager.addAxiom(
        (getTargetOntology(ontology, target, property, fillers)).ontology,
        factory.getOWLSubClassOfAxiom(getOWLClass(target), restriction));
  }

  public void restrictAtLeast(
      Concept target, Property property, Concept filler, int min, Ontology ontology) {
    getTargetOntology(ontology, target, property, filler)
        .define(
            Collections.singleton(
                Axiom.AtLeastNValuesFrom(
                    target.getNamespace() + ":" + target.getName(),
                    property.toString(),
                    filler.getNamespace() + ":" + filler.getName(),
                    min)));
  }

  public void restrictAtMost(
      Concept target,
      Property property,
      LogicalConnector how,
      Collection<Concept> fillers,
      int max,
      Ontology ontology) {

    if (fillers.size() == 1) {
      restrictAtMost(target, property, fillers.iterator().next(), max, ontology);
      return;
    }
    if (!(how.equals(LogicalConnector.INTERSECTION) || how.equals(LogicalConnector.UNION))) {
      throw new IllegalArgumentException("connectors can only be union or intersection");
    }
    Set<OWLClassExpression> classes = new HashSet<>();
    for (Concept c : fillers) {
      classes.add(getOWLClass(c));
    }
    OWLDataFactory factory = manager.getOWLDataFactory();
    OWLClassExpression union =
        how.equals(LogicalConnector.UNION)
            ? factory.getOWLObjectUnionOf(classes)
            : factory.getOWLObjectIntersectionOf(classes);
    OWLClassExpression restriction =
        factory.getOWLObjectMaxCardinality(
            max, ((Property) property)._owl.asOWLObjectProperty(), union);
    manager.addAxiom(
        (getTargetOntology(ontology, target, property, fillers)).ontology,
        factory.getOWLSubClassOfAxiom(getOWLClass(target), restriction));
  }

  public void restrictAtMost(
      Concept target, Property property, Concept filler, int max, Ontology ontology) {
    getTargetOntology(ontology, target, property, filler)
        .define(
            Collections.singleton(
                Axiom.AtMostNValuesFrom(
                    target.getNamespace() + ":" + target.getName(),
                    property.toString(),
                    filler.getNamespace() + ":" + filler.getName(),
                    max)));
  }

  public void restrictExactly(
      Concept target,
      Property property,
      LogicalConnector how,
      Collection<Concept> fillers,
      int howmany,
      Ontology ontology) {

    if (fillers.size() == 1) {
      restrictExactly(target, property, fillers.iterator().next(), howmany, ontology);
      return;
    }
    if (!(how.equals(LogicalConnector.INTERSECTION) || how.equals(LogicalConnector.UNION))) {
      throw new IllegalArgumentException("connectors can only be union or intersection");
    }
    Set<OWLClassExpression> classes = new HashSet<>();
    for (Concept c : fillers) {
      classes.add(getOWLClass(c));
    }
    OWLDataFactory factory = manager.getOWLDataFactory();
    OWLClassExpression union =
        how.equals(LogicalConnector.UNION)
            ? factory.getOWLObjectUnionOf(classes)
            : factory.getOWLObjectIntersectionOf(classes);
    OWLClassExpression restriction =
        factory.getOWLObjectExactCardinality(howmany, property._owl.asOWLObjectProperty(), union);
    manager.addAxiom(
        (getTargetOntology(ontology, target, property, fillers)).ontology,
        factory.getOWLSubClassOfAxiom(getOWLClass(target), restriction));
  }

  public void restrictExactly(
      Concept target, Property property, Concept filler, int howMany, Ontology ontology) {
    getTargetOntology(ontology, target, property, filler)
        .define(
            Collections.singleton(
                Axiom.ExactlyNValuesFrom(
                    target.getNamespace() + ":" + target.getName(),
                    property.toString(),
                    filler.getNamespace() + ":" + filler.getName(),
                    howMany)));
  }

  /**
   * Return whether the restriction on type involving concept is optional. If there is no such
   * restriction, return false.
   *
   * @param type
   * @param concept
   * @return true if restriction exists and is optional
   */
  public boolean isRestrictionOptional(Concept type, Concept concept) {
    return new ConceptRestrictionVisitor(type, concept, this).isOptional();
  }

  /**
   * Return whether the restriction on type involving concept is a negation. If there is no such
   * restriction, return false.
   *
   * @param type
   * @param concept
   * @return true if restriction exists and is a negation
   */
  public boolean isRestrictionDenied(Concept type, Concept concept) {
    return new ConceptRestrictionVisitor(type, concept, this).isDenied();
  }

  public org.integratedmodelling.klab.api.services.Reasoner reasoner() {
    return scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
  }

  public ResourcesService resources() {
    return scope.getService(ResourcesService.class);
  }

  public Property getRestrictingProperty(Concept type, Concept concept) {
    ConceptRestrictionVisitor visitor = new ConceptRestrictionVisitor(type, concept, this);
    if (visitor.getRestriction() != null) {
      return getPropertyFor(visitor.getRestriction().getProperty());
    }
    return null;
  }

  public Concept getExistingOrCreate(OWLClass owl) {

    var id = owlClasses.inverse().get(owl);
    if (id != null) {
      Concept concept = conceptsById.get(id);
      if (concept != null) {
        return concept;
      }
    }

    String conceptId = owl.getIRI().getFragment();
    String namespace = getConceptSpace(owl.getIRI());

    Concept ret = null;
    Ontology ontology = ontologies.get(namespace);
    if (ontology == null) {
      throw new IllegalArgumentException("getExistingOrCreate: ontology not found: " + namespace);
    }

    ret = ontology.getConcept(conceptId);
    if (ret == null) {
      ret = ((Ontology) ontology).createConcept(conceptId, emptyType);
    }

    return ret;
  }

  /** Check correlated choices in authored boolean ancestry, not just its common flags. */
  public boolean permitsRelationshipAxes(
      Concept concept, org.integratedmodelling.klab.api.knowledge.RelationshipAxes requested) {
    return permitsRelationshipAxes(List.of(concept), requested);
  }

  public boolean permitsRelationshipAxes(
      Collection<Concept> constraints,
      org.integratedmodelling.klab.api.knowledge.RelationshipAxes requested) {
    for (var nature :
        List.of(
            org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Nature.STRUCTURAL,
            org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Nature.FUNCTIONAL))
      for (var orientation :
          List.of(
              org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Orientation.DIRECTED,
              org.integratedmodelling.klab.api.knowledge.RelationshipAxes.Orientation.BOND)) {
        var candidate =
            new org.integratedmodelling.klab.api.knowledge.RelationshipAxes(nature, orientation);
        try {
          requested.merge(candidate);
          if (constraints.stream()
              .allMatch(c -> permitsAxesExpression(getOWLClass(c), candidate, new HashSet<>())))
            return true;
        } catch (IllegalArgumentException conflict) {
          /* No realization with this axis pair. */
        }
      }
    return false;
  }

  private boolean permitsAxesExpression(
      OWLClassExpression expression,
      org.integratedmodelling.klab.api.knowledge.RelationshipAxes candidate,
      Set<OWLClass> visiting) {
    if (expression instanceof OWLObjectUnionOf union)
      return union.operands().anyMatch(o -> permitsAxesExpression(o, candidate, visiting));
    if (expression instanceof OWLObjectIntersectionOf intersection)
      return intersection.operands().allMatch(o -> permitsAxesExpression(o, candidate, visiting));
    if (!(expression instanceof OWLClass cls) || cls.isOWLThing()) return true;
    if (cls.isOWLNothing()) return false;
    if (!visiting.add(cls)) return true;
    try {
      var concept = getExistingOrCreate(cls);
      org.integratedmodelling.klab.api.knowledge.RelationshipAxes.of(concept.getType())
          .merge(candidate);
      return EntitySearcher.getSuperClasses(cls, manager.ontologies())
          .allMatch(o -> permitsAxesExpression(o, candidate, visiting));
    } catch (IllegalArgumentException conflict) {
      return false;
    } finally {
      visiting.remove(cls);
    }
  }

  private org.integratedmodelling.klab.api.knowledge.RelationshipAxes relationshipExpressionAxes(
      Collection<Concept> concepts, boolean union) {
    if (concepts.stream().noneMatch(c -> c.is(SemanticType.RELATIONSHIP))) return null;
    if (concepts.stream().anyMatch(c -> !c.is(SemanticType.RELATIONSHIP)))
      throw new IllegalArgumentException(
          "RELATIONSHIP_AXIS_CONFLICT: mixed relationship expression");
    org.integratedmodelling.klab.api.knowledge.RelationshipAxes result = null;
    for (var concept : concepts) {
      var next = org.integratedmodelling.klab.api.knowledge.RelationshipAxes.of(concept.getType());
      result = result == null ? next : union ? result.common(next) : result.merge(next);
    }
    return result;
  }

  public Concept getIntersection(
      Collection<Concept> concepts, Ontology destination, Collection<SemanticType> stype) {

    EnumSet<SemanticType> type = EnumSet.copyOf(stype);
    type.add(SemanticType.INTERSECTION);
    var axes = relationshipExpressionAxes(concepts, false);
    if (axes != null) axes.apply(type);

    List<String> ids = new ArrayList<>();
    Set<OWLClassExpression> classes = new HashSet<>();
    for (Concept c : concepts) {
      classes.add(getOWLClass(c));
      ids.add(c.toString().replace(':', '_'));
    }

    Collections.sort(ids);
    StringBuilder id = new StringBuilder();
    for (String iid : ids) {
      id.append((id.isEmpty()) ? "" : "__and__").append(iid);
    }

    Concept ret = ((Ontology) destination).getConcept(id.toString());
    if (ret != null) {
      if (axes != null) {
        axes.apply(ret.getType());
        RelationshipOntologySupport.compileEffective(this, destination, ret);
      }
      return ret;
    }

    OWLDataFactory factory = manager.getOWLDataFactory();
    OWLClassExpression union = factory.getOWLObjectIntersectionOf(classes);
    ret = (ConceptImpl) ((Ontology) destination).createConcept(id.toString(), type);
    manager.addAxiom(
        ((Ontology) destination).ontology, factory.getOWLSubClassOfAxiom(getOWLClass(ret), union));

    if (axes != null) RelationshipOntologySupport.compileEffective(this, destination, ret);
    setDisplayLabel(
        ret,
        concepts.stream()
            .map(Concept::displayLabel)
            .sorted()
            .collect(java.util.stream.Collectors.joining(" and ")));
    return ret;
  }

  public Concept getUnion(
      Collection<Concept> concepts, Ontology destination, Collection<SemanticType> stype) {

    EnumSet<SemanticType> type = EnumSet.copyOf(stype);
    type.add(SemanticType.UNION);
    var axes = relationshipExpressionAxes(concepts, true);
    if (axes != null) axes.apply(type);

    List<String> ids = new ArrayList<>();
    Set<OWLClassExpression> classes = new HashSet<>();
    for (Concept c : concepts) {
      classes.add(getOWLClass(c));
      ids.add(c.toString().replace(':', '_'));
    }

    Collections.sort(ids);
    StringBuilder id = new StringBuilder();
    for (String iid : ids) {
      id.append((id.isEmpty()) ? "" : "__or__").append(iid);
    }

    Concept ret = ((Ontology) destination).getConcept(id.toString());
    if (ret != null) {
      if (axes != null) {
        axes.apply(ret.getType());
        RelationshipOntologySupport.compileEffective(this, destination, ret);
      }
      return ret;
    }

    OWLDataFactory factory = manager.getOWLDataFactory();
    OWLClassExpression union = factory.getOWLObjectUnionOf(classes);
    ret = (ConceptImpl) ((Ontology) destination).createConcept(id.toString(), type);
    manager.addAxiom(
        ((Ontology) destination).ontology, factory.getOWLSubClassOfAxiom(getOWLClass(ret), union));

    if (axes != null) RelationshipOntologySupport.compileEffective(this, destination, ret);
    setDisplayLabel(
        ret,
        concepts.stream()
            .map(Concept::displayLabel)
            .sorted()
            .collect(java.util.stream.Collectors.joining(" or ")));
    return ret;
  }

  public ConceptImpl getConsequentialityEvent(Collection<Concept> concepts, Ontology destination) {
    // TODO
    return null;
  }

  public String importExternal(String url, String prefix, Channel monitor) {

    // TODO must handle the situation when the prefix is already there better than
    // this.

    if (iri2ns.containsKey(url)) {
      return iri2ns.get(url);
    }

    File out = new File(/*
         * Configuration.INSTANCE.getDataPath("knowledge/.imports") + File.separator +
         */ prefix + ".owl");
    try {
      Utils.URLs.copyChanneled(new URI(url).toURL(), out);
      loadInternal(out, prefix, true, monitor);
    } catch (Exception e) {
      monitor.error(e);
      return null;
    }

    return prefix;
  }

  public Concept getNonsemanticPeer(String name, Artifact.Type type) {

    String conceptId =
        Utils.Strings.capitalize(type.name().toLowerCase()) + CamelCase.toUpperCamelCase(name, '.');
    SemanticType qualityType =
        switch (type) {
          case TEXT -> SemanticType.CATEGORY;
          case NUMBER -> SemanticType.QUANTITY;
          case CONCEPT -> SemanticType.CLASS;
          case BOOLEAN -> SemanticType.PRESENCE;
          case OBJECT -> SemanticType.SUBJECT;
          case EVENT -> SemanticType.EVENT;
          default ->
              throw new IllegalArgumentException(
                  "wrong type passed for non-semantic peer generation:" + " " + type);
        };
    EnumSet<SemanticType> identity =
        type.isCountable()
            ? EnumSet.of(SemanticType.SUBJECT, SemanticType.OBSERVABLE, SemanticType.COUNTABLE)
            : EnumSet.of(SemanticType.QUALITY, SemanticType.OBSERVABLE, qualityType);

    Concept ret = nonSemanticConcepts.getConcept(conceptId);
    if (ret != null) {
      if (!ret.is(qualityType)) {
        throw new KlabInternalErrorException(
            "non-semantic peer concept for "
                + name
                + " was declared previously with a "
                + "different type");
      }
      return ret;
    }

    nonSemanticConcepts.define(
        Collections.singletonList(Axiom.ClassAssertion(conceptId, identity)));

    return nonSemanticConcepts.getConcept(conceptId);
  }

  /**
   * True if the passed object has true semantics, i.e. is not a non-semantic object.
   *
   * @param observable
   * @return
   */
  public boolean isSemantic(Semantics observable) {
    return !observable.getNamespace().equals(nonSemanticConcepts.getName());
  }

  public Ontology readOntology(String string) {
    try {
      return new Ontology(
          this, manager.loadOntology(IRI.create(string)), Utils.URLs.getURLBaseName(string));
    } catch (OWLOntologyCreationException e) {
      throw new KlabIOException(e);
    }
  }

  public void restrict(
      Concept target,
      Property property,
      LogicalConnector how,
      Collection<Concept> fillers,
      Ontology ontology)
      throws KlabValidationException {

    /*
     * divide up in bins according to base trait; take property from annotation;
     * restrict each group.
     */
    Map<Concept, List<Concept>> pairs = new HashMap<>();
    for (Concept t : fillers) {
      // A lexical-family property has the positive family as its OWL range.
      // Route a denial through the generic attribute property, not that range.
      if (t.getMetadata().get(NS.IS_NEGATION_OF) != null) {
        restrictSome(target, property, t, ontology);
        continue;
      }
      Concept base =
          scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class).lexicalRoot(t);
      if (base == null) {
        if (CoreOntology.isCore(t)) {
          base = t;
          pairs.put(base, new ArrayList<>());
        } else {
          // No family-specific property is available. Preserve this predicate using
          // the supplied generic property; unrelated unknown families must not be unioned.
          restrictSome(target, property, how, List.of(t), ontology);
          continue;
        }
      } else if (!pairs.containsKey(base)) {
        pairs.put(base, new ArrayList<>());
      }
      pairs.get(base).add(t);
    }

    for (Concept base : pairs.keySet()) {

      String prop =
          base.getMetadata().get(CoreOntology.NS.TRAIT_RESTRICTING_PROPERTY, String.class);
      if (prop == null || getProperty(prop) == null) {
        if (CoreOntology.isCore(base)) {
          // use the property itself for an abstract core property
          prop = CoreOntology.getBaseTraitProperty(base);
        } else if (base.is(SemanticType.SUBJECTIVE)) {
          // we can assign any subjective traits to anything
          prop = CoreOntology.NS.HAS_SUBJECTIVE_TRAIT_PROPERTY;
        } else {
          throw new KlabValidationException("cannot find a property to restrict for trait " + base);
        }
      }
      restrictSome(target, getProperty(prop), how, pairs.get(base), (Ontology) ontology);
    }
  }

  /**
   * Set the "applied to" clause for a trait or observable. Should also validate.
   *
   * @param type
   * @param applicables
   */
  public void setApplicableObservables(Concept type, List<Concept> applicables, Ontology ontology) {
    // TODO validate
    restrictSome(
        type,
        getProperty(CoreOntology.NS.APPLIES_TO_PROPERTY),
        LogicalConnector.UNION,
        applicables,
        ontology);
    if (!applicables.isEmpty()) {
      var fillers =
          applicables.stream().map(this::getOWLClass).collect(java.util.stream.Collectors.toSet());
      OWLSemanticClauseSupport.markUniversalBearer(
          this,
          type,
          getProperty(NS.APPLIES_TO_PROPERTY),
          fillers.size() == 1
              ? fillers.iterator().next()
              : manager.getOWLDataFactory().getOWLObjectUnionOf(fillers),
          ontology);
    }
  }

  public void defineRelationship(
      Concept relationship, Concept source, Concept target, Ontology ontology) {
    Property hasSource = getProperty(CoreOntology.NS.IMPLIES_SOURCE_PROPERTY);
    Property hasTarget = getProperty(CoreOntology.NS.IMPLIES_DESTINATION_PROPERTY);
    restrictSome(
        relationship, hasSource, LogicalConnector.UNION, Collections.singleton(source), ontology);
    restrictSome(
        relationship, hasTarget, LogicalConnector.UNION, Collections.singleton(target), ontology);
  }

  /**
   * Analyze an observable concept and return the main observable with all the original identities
   * and realms but no attributes; separately, return the list of the attributes that were removed.
   *
   * @param observable
   * @return attribute profile
   */
  public Pair<Concept, Collection<Concept>> separateAttributes(Concept observable) {

    var reas = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
    Concept obs = reas.coreObservable(observable);
    ArrayList<Concept> tret = new ArrayList<>();
    ArrayList<Concept> keep = new ArrayList<>();

    for (Concept zt : reas.traits(observable)) {
      if (reas.is(zt, getConcept(CoreOntology.NS.CORE_IDENTITY))
          || reas.is(zt, getConcept(CoreOntology.NS.CORE_REALM))) {
        keep.add(zt);
      } else {
        tret.add(zt);
      }
    }

    Concept root = obs;
    // Services.INSTANCE.getReasoner().declareObservable((obs == null ? observable :
    // obs), keep,
    // Services.INSTANCE.getReasoner().context(observable),
    // Services.INSTANCE.getReasoner().inherent(observable));

    return Pair.of(root, tret);
  }

  public void addTrait(Concept main, Concept trait, Ontology ontology) {
    if (trait.is(SemanticType.ROLE)) {
      restrictSome(main, getProperty(CoreOntology.NS.HAS_ROLE_PROPERTY), trait, ontology);
      return;
    }
    if (!trait.is(SemanticType.IDENTITY)
        && !trait.is(SemanticType.REALM)
        && !trait.is(SemanticType.ATTRIBUTE))
      throw new KlabValidationException("inherits requires a trait or role");
    Property property = null;
    if (trait.is(SemanticType.IDENTITY)) {
      property = getProperty(CoreOntology.NS.HAS_IDENTITY_PROPERTY);
    } else if (trait.is(SemanticType.REALM)) {
      property = getProperty(CoreOntology.NS.HAS_REALM_PROPERTY);
    } else if (trait.is(SemanticType.ATTRIBUTE)) {
      property = getProperty(CoreOntology.NS.HAS_ATTRIBUTE_PROPERTY);
    }
    if (property != null) {
      restrict(
          main,
          property,
          LogicalConnector.UNION,
          Collections.singleton(trait),
          (Ontology) ontology);
    }
  }

  public Concept makeNegation(Concept attribute) {
    String orig = attribute.getMetadata().get(NS.IS_NEGATION_OF, String.class);
    if (orig != null) {
      return getConcept(orig);
    }

    if (!attribute.is(SemanticType.ATTRIBUTE))
      throw new KlabValidationException("Only attributes can be negated");

    Ontology aontology = getOntology(attribute.getNamespace());
    String prop =
        attribute.getMetadata().get(CoreOntology.NS.TRAIT_RESTRICTING_PROPERTY, String.class);
    // Labels are authored presentation and must never determine semantic identity.
    String conceptId = "Not" + attribute.getName();
    Concept ret = aontology.getConcept(conceptId);
    if (ret != null) {
      if (!attribute.getUrn().equals(ret.getMetadata().get(NS.IS_NEGATION_OF, String.class)))
        throw new KlabValidationException(
            "Negation name already in use: " + aontology.getName() + ":" + conceptId);
      return ret;
    }

    if (ret == null) {

      EnumSet<SemanticType> newType = EnumSet.copyOf(attribute.getType());

      aontology.add(Axiom.ClassAssertion(conceptId, newType));
      // A complement includes everything outside the original class. Inheriting its
      // parent would incorrectly constrain that complement (and can make it empty).
      aontology.add(Axiom.AnnotationAssertion(conceptId, CoreOntology.NS.BASE_DECLARATION, "true"));
      aontology.add(
          Axiom.AnnotationAssertion(
              conceptId,
              CoreOntology.NS.REFERENCE_NAME_PROPERTY,
              "not_" + attribute.getReferenceName()));
      aontology.add(
          Axiom.AnnotationAssertion(conceptId, "rdfs:label", "Not" + getCleanId(attribute)));
      aontology.add(
          Axiom.AnnotationAssertion(
              conceptId, NS.CONCEPT_DEFINITION_PROPERTY, "not " + attribute.getUrn()));

      if (prop != null) {
        aontology.add(Axiom.AnnotationAssertion(conceptId, NS.TRAIT_RESTRICTING_PROPERTY, prop));
      }

      aontology.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.NOT, attribute.displayLabel(), null)));
      var factory = manager.getOWLDataFactory();
      var negationOf =
          factory.getOWLAnnotationProperty(
              IRI.create("http://integratedmodelling.org/ks/klab.owl#negationOf"));
      manager.addAxiom(aontology.getOWLOntology(), factory.getOWLDeclarationAxiom(negationOf));
      manager.addAxiom(
          aontology.getOWLOntology(),
          factory.getOWLAnnotationAssertionAxiom(
              negationOf,
              IRI.create(aontology.getPrefix() + "#" + conceptId),
              factory.getOWLLiteral(attribute.getUrn())));
      aontology.define();

      ret = aontology.getConcept(conceptId);
      ret.getMetadata().put(NS.IS_NEGATION_OF, attribute.getUrn());

      manager.addAxiom(
          aontology.getOWLOntology(),
          factory.getOWLEquivalentClassesAxiom(
              getOWLClass(ret), factory.getOWLObjectComplementOf(getOWLClass(attribute))));
    }

    return ret;
  }

  /**
   * Return all atomic components of a concept, recursing any logical combination irrespective of
   * the operator.
   *
   * @param trigger
   * @return
   */
  public Collection<Concept> flattenOperands(Concept trigger) {
    Set<Concept> ret = new HashSet<>();
    _flattenOperands(trigger, ret);
    return ret;
  }

  void _flattenOperands(Concept trigger, Set<Concept> ret) {
    var reas = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
    if (trigger.is(SemanticType.INTERSECTION) || trigger.is(SemanticType.UNION)) {
      for (Concept tr : reas.operands(trigger)) {
        _flattenOperands(tr, ret);
      }
    } else {
      ret.add(trigger);
    }
  }

  public static String getCleanId(Concept main) {
    String id = main.getMetadata().get(Metadata.DC_LABEL, String.class);
    if (id == null) {
      id = main.getName();
    }
    return id;
  }

  /** Existing complete expression only; does not parse, resolve or materialize anything. */
  synchronized OWLClass getMaterializedClass(String definition) {
    return definition == null ? null : owlClasses.get(definition);
  }

  synchronized OWLClass getOWLClass(Concept concept) {
    requireAvailableClosure();
    var owlClass = owlClasses.get(concept.getUrn());
    // Collectivity belongs to observation semantics, not OWL identity. Generated classes
    // may be registered with either form, depending on which expression was resolved first.
    if (owlClass == null) {
      String counterpart =
          concept.isCollective() ? concept.singular().getUrn() : concept.collective().getUrn();
      owlClass = owlClasses.get(counterpart);
    }
    return owlClass;
  }

  /**
   * Create a subclass of this concept in the internal ontology with the same metadata and type as
   * the original. This is called when constructing a new concept that will be restricted with new
   * restrictions not appropriate for the original concept.
   *
   * <p>The semantic type of the concept must be finalized when this is called.
   *
   * <p>The concept obtained must be passed back to {@link #finalizeConcept(ConceptImpl)} once the
   * definition is complete to be registered with the reasoner and for its full metadata to be
   * completed.
   *
   * @param ret
   * @param urn the final URN of the concept after the finalized definition. Must not exist already.
   * @return
   */
  public synchronized Concept makeSubclass(Concept ret, String urn) {

    var ontology = requireOntology(INTERNAL_ONTOLOGY_ID);
    var name = ontology.createIdForDefinition(urn);
    Concept existing = ontology.getConcept(name);
    if (existing != null) {
      return existing;
    }
    List<Axiom> ax = new ArrayList<>();
    var subclassTypes = new HashSet<>(ret.getType());
    subclassTypes.remove(SemanticType.ABSTRACT);
    ax.add(Axiom.ClassAssertion(name, subclassTypes));
    ax.add(Axiom.SubClass(ret.getNamespace() + ":" + ret.getName(), name));
    ax.add(Axiom.AnnotationAssertion(name, NS.CONCEPT_DEFINITION_PROPERTY, urn));
    ax.add(
        Axiom.AnnotationAssertion(
            name,
            NS.DISPLAY_LABEL_PROPERTY,
            org.integratedmodelling.common.knowledge.SemanticLabels.expression(urn)));
    ontology.define(ax);
    var specialized = ontology.getConcept(name);
    QuantitativeContainmentSupport.inherit(this, specialized, ret);
    return specialized;
  }

  /** Presentation metadata is independent of generated OWL and reference identifiers. */
  public synchronized void setDisplayLabel(Concept concept, String label) {
    if (label == null || label.isBlank()) return;
    if (label.equals(concept.getMetadata().get(Metadata.DISPLAY_LABEL))) return;
    var ontology = getOntology(concept.getNamespace());
    var owlClass = getOWLClass(concept);
    if (owlClass != null) {
      var previous =
          ontology.ontology.getAnnotationAssertionAxioms(owlClass.getIRI()).stream()
              .filter(
                  ax ->
                      Metadata.DISPLAY_LABEL.equals(
                          OWLMetadata.translate(ax.getProperty().getIRI().toString())))
              .collect(java.util.stream.Collectors.toSet());
      manager.removeAxioms(ontology.ontology, previous);
    }
    ontology.define(
        List.of(Axiom.AnnotationAssertion(concept.getName(), NS.DISPLAY_LABEL_PROPERTY, label)));
    concept.getMetadata().put(Metadata.DISPLAY_LABEL, label);
  }

  private static final IRI ASSERTED_PREDICATE =
      IRI.create(DEFAULT_ONTOLOGY_PREFIX + "/klab.owl#assertedAttribution");

  /** Keep authored same-node predicate evidence separate from legacy OWL restrictions. */
  public synchronized void recordAssertedPredicates(Concept bearer, Collection<Concept> predicates) {
    var cls = getOWLClass(bearer);
    if (cls == null || predicates.isEmpty()) return;
    var factory = manager.getOWLDataFactory();
    var property = factory.getOWLAnnotationProperty(ASSERTED_PREDICATE);
    var ontology = getOntology(bearer.getNamespace()).ontology;
    for (var predicate : predicates) {
      var predicateClass = getOWLClass(predicate);
      if (predicateClass != null)
        manager.addAxiom(ontology, factory.getOWLAnnotationAssertionAxiom(
            property, cls.getIRI(), predicateClass.getIRI()));
    }
  }

  /** Read positive/denied evidence, never unions or the fillers of semantic modifiers. */
  public synchronized Set<Concept> directlyAttributedPredicates(Concept bearer) {
    Set<Concept> result = new LinkedHashSet<>();
    Set<OWLClassExpression> visited = new HashSet<>();
    var ontologies = manager.getOntologies();
    class Evidence {
      void visit(OWLClassExpression expression) {
        if (expression == null || !visited.add(expression)) return;
        if (expression instanceof OWLObjectIntersectionOf intersection) {
          intersection.operands().forEach(this::visit);
        } else if (expression instanceof OWLClass named) {
          for (var ontology : ontologies) {
            for (var axiom : ontology.getAnnotationAssertionAxioms(named.getIRI())) {
              if (axiom.getProperty().getIRI().equals(ASSERTED_PREDICATE)
                  && axiom.getValue() instanceof IRI iri) {
                var predicate = getConceptFor(manager.getOWLDataFactory().getOWLClass(iri));
                if (predicate != null) result.add(predicate);
              }
            }
            for (var axiom : ontology.getSubClassAxiomsForSubClass(named))
              visit(axiom.getSuperClass());
            for (var axiom : ontology.getEquivalentClassesAxioms(named))
              axiom.classExpressions().forEach(this::visit);
          }
        }
      }
    }
    new Evidence().visit(getOWLClass(bearer));
    return result;
  }

  public synchronized void finalizeConcept(ConceptImpl concept) {
    if (reasoner != null) {
      if (!isSatisfiable(getOWLClass(concept))) {
        concept.error("concept definition is semantically inconsistent");
      }
    }
  }

  /**
   * Turn a concept into its change if it's not already one, implementing the corresponding semantic
   * operator.
   *
   * @param concept the untransformed concept
   * @return the transformed concept
   */
  public synchronized Concept makeChange(Concept concept) {

    if (concept.is(SemanticType.CHANGE)) {
      return concept;
    }

    String cName = getCleanId(concept) + "Change";

    if (!concept.is(SemanticType.QUALITY)) {
      return null;
    }

    // this.hasUnaryOp = true;
    var reas = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);

    String definition = UnarySemanticOperator.CHANGE.declaration[0] + " " + concept.getUrn();
    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);
    Concept context = reas.inherent(concept);

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);

      String reference =
          UnarySemanticOperator.CHANGE.getReferenceName(concept.getReferenceName(), null);

      Set<SemanticType> newType = UnarySemanticOperator.CHANGE.apply(concept.getType());

      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_CHANGE, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.CHANGE, concept.displayLabel(), null)));
      ontology.define(ax);

      Concept ret = ontology.getConcept(conceptId);

      restrictSome(
          ret, getProperty(CoreOntology.NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
      restrictSome(ret, getProperty(CoreOntology.NS.CHANGES_PROPERTY), concept, ontology);

      /*
       * inherency of the change is the context of the quality it describes, as the change is in the
       * independent and the quality change is a consequence of it.
       */
      if (context != null) {
        restrictSome(ret, getProperty(NS.IS_INHERENT_TO_PROPERTY), context, ontology);
      }
    }

    return ontology.getConcept(conceptId);
  }

  /**
   * Construct a signed numeric temporal derivative. Reapplying RATE produces a distinct higher
   * derivative; the same operand still reuses its existing definition.
   */
  public synchronized Concept makeRate(Concept concept) {
    if (concept == null
        || !concept.is(SemanticType.QUALITY)
        || !concept.is(SemanticType.QUANTIFIABLE)
        || concept.is(SemanticType.CLASS)
        || concept.is(SemanticType.ORDERING)
        || concept.is(SemanticType.PRESENCE))
      throw new KlabValidationException("Temporal derivatives require a numeric quality operand");

    String cName = getCleanId(concept) + "ChangeRate";

    // this.hasUnaryOp = true;
    var reas = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);

    requireOperatorSuperclass(NS.CORE_CHANGE_RATE);

    // Resolve/validate units before allocating a generated definition. Missing units on an
    // abstract numeric quality remain unknown, never silently dimensionless.
    String operandUnit = derivativeOperandUnit(concept);
    String derivativeUnit = null;
    if (operandUnit != null) {
      var units =
          ServiceConfiguration.INSTANCE.getService(
              org.integratedmodelling.klab.api.services.UnitService.class);
      derivativeUnit =
          ((org.integratedmodelling.klab.api.data.mediation.impl.UnitImpl)
                  units.temporalDerivative(units.getUnit(operandUnit)))
              .getDefinition();
    }

    String definition = UnarySemanticOperator.RATE.declaration[0] + " (" + concept.getUrn() + ")";
    // Definition IDs must use the same syntax normalization as subsequent source
    // resolution. Otherwise constructing every derivative first can distinguish
    // equivalent atomic parentheses and allocate duplicate OWL classes.
    definition = canonicalOperatorDefinition(definition);
    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);
    Concept context = reas.inherent(concept);

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);

      String reference =
          UnarySemanticOperator.RATE.getReferenceName(concept.getReferenceName(), null);

      Set<SemanticType> newType = UnarySemanticOperator.RATE.apply(concept.getType());

      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_CHANGE_RATE, conceptId));
      if (concept.is(SemanticType.EXTENSIVE))
        ax.add(Axiom.SubClass(NS.CORE_EXTENSIVE_PHYSICAL_PROPERTY, conceptId));
      if (concept.is(SemanticType.INTENSIVE))
        ax.add(Axiom.SubClass(NS.CORE_INTENSIVE_PHYSICAL_PROPERTY, conceptId));
      if (derivativeUnit != null)
        ax.add(Axiom.AnnotationAssertion(conceptId, NS.SI_UNIT_PROPERTY, derivativeUnit));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.RATE, concept.displayLabel(), null)));
      ontology.define(ax);

      Concept ret = ontology.getConcept(conceptId);

      restrictSome(
          ret, getProperty(CoreOntology.NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
      restrictSome(ret, getProperty(NS.DESCRIBES_QUALITY_PROPERTY), concept, ontology);

      /*
       * context of the change is the same context as the quality it describes - FIXME
       * this shouldn't be needed as the inherency is an alternative place to look for
       * context.
       */
      if (context != null) {
        restrictSome(ret, getProperty(NS.IS_INHERENT_TO_PROPERTY), context, ontology);
      }
    }

    return ontology.getConcept(conceptId);
  }

  /**
   * Normalize syntax and already verified exact aliases, without authority lookup or equivalence
   * based on units, subclassing, algebra or operator commutation.
   */
  private String canonicalOperatorDefinition(String definition) {
    var parsed = scope.getService(ResourcesService.class).declareConcept(definition);
    return canonicalOperatorDefinition(parsed);
  }

  /** Canonical identity text for a builder-owned syntax tree; source metadata stays authored. */
  public String canonicalOperatorDefinition(
      org.integratedmodelling.klab.api.lang.kim.KimConcept parsed) {
    if (!(parsed instanceof org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl syntax)
        || syntax.is(SemanticType.NOTHING))
      throw new KlabValidationException("Cannot normalize operator definition");
    var canonical =
        syntax.mapSyntax(
            node -> {
              if (node.getSemanticModifier() == UnarySemanticOperator.CHANGED) {
                var operand = node.getObservable();
                while (operand != null && operand.getName() == null
                    && operand.getSemanticModifier() == null && bareChangedOperand(operand)
                    && operand.getObservable() != null) operand = operand.getObservable();
                if (operand != null && operand.getSemanticModifier() == UnarySemanticOperator.TYPE
                    && bareChangedOperand(operand) && operand.getObservable() != null)
                  node.setObservable(operand.getObservable());
              }
              if (node.getName() == null || !QualifiedName.validate(node.getName())) return;
              var name = new QualifiedName(node.getName());
              var ontology = getOntology(name.getNamespace());
              // Ontology delegates contain exact, previously verified aliases. Do not
              // call getConcept here: its authority resolver can perform external discovery.
              var resolved = ontology == null ? null : ontology.getConcept(name.getName());
              if (resolved != null && QualifiedName.validate(resolved.getUrn()))
                node.setName(resolved.getUrn());
            });
    canonical.resetDefinition();
    return canonical.getUrn();
  }

  /** Only erase type-of syntax when no quality-level qualification would be lost. */
  private static boolean bareChangedOperand(KimConcept operand) {
    return !operand.isCollective() && !operand.isNegated()
        && !operand.is(SemanticType.ANY) && !operand.is(SemanticType.ALL) && !operand.is(SemanticType.NONE)
        && operand.getModifiers().isEmpty() && operand.getTraits().isEmpty() && operand.getRoles().isEmpty()
        && operand.getAbout().isEmpty() && operand.getValueOperators().isEmpty() && operand.getOperands().isEmpty()
        && operand.getComparisonConcept() == null && operand.getChangedFrom() == null && operand.getChangedTo() == null
        && operand.getPortionIdentity() == null && operand.getWholeIdentity() == null;
  }

  /**
   * Nearest unit on each asserted ancestor branch; differing branches require an authored unit. No
   * reasoner flush or mutable service discovery is required during staged compilation.
   */
  private String derivativeOperandUnit(Concept concept) {
    var pending = new ArrayList<Concept>();
    pending.add(concept);
    var visited = new HashSet<String>();
    var units = new TreeSet<String>();
    while (!pending.isEmpty()) {
      var next = new ArrayList<Concept>();
      for (var current : pending) {
        if (!visited.add(current.getUrn())) continue;
        if (visited.size() > 1024)
          throw new KlabValidationException("Derivative unit ancestry exceeds bounds");
        var value = current.getMetadata().get(NS.SI_UNIT_PROPERTY);
        if (value != null) {
          if (!(value instanceof String text) || text.isBlank())
            throw new KlabValidationException("Invalid derivative operand unit");
          units.add((String) value);
        } else {
          // Imported foundation annotations need not be materialized in Concept metadata.
          // Read the pinned OWL annotations without altering canonical alias documentation.
          var declared = new TreeSet<String>();
          manager
              .ontologies()
              .flatMap(o -> EntitySearcher.getAnnotations(getOWLClass(current), o))
              .filter(
                  a ->
                      a.getProperty()
                          .getIRI()
                          .toString()
                          .equals("http://integratedmodelling.org/odo#unit"))
              .forEach(a -> a.getValue().asLiteral().ifPresent(l -> declared.add(l.getLiteral())));
          if (declared.isEmpty()) next.addAll(getParents(current));
          else units.addAll(declared);
        }
      }
      if (units.size() > 1)
        throw new KlabValidationException(
            "Ambiguous derivative operand units require an explicit unit");
      pending = next;
    }
    return units.isEmpty() ? null : units.first();
  }

  private boolean changedEndpointMatches(Concept endpoint, Concept classified) {
    // Staged compilation may not yet have flushed newly declared predicate ancestry.
    var pending = new ArrayDeque<Concept>();
    var visited = new HashSet<Concept>();
    pending.add(endpoint);
    while (!pending.isEmpty()) {
      var current = pending.removeFirst();
      if (!visited.add(current)) continue;
      if (current.equals(classified)) return true;
      pending.addAll(getParents(current));
    }
    return is(endpoint, classified);
  }

  /** Construct a change event; a predicate operand implicitly denotes its type-of quality. */
  public synchronized Concept makeChanged(Concept concept) {
    return makeChanged(concept, null, null);
  }

  /**
   * Construct a categorical transition as a subclass of the unqualified change event.
   * Validation precedes writes; the generic event and specialization are created under
   * the same OWL construction lock, including when the specialization is requested first.
   */
  public synchronized Concept makeChanged(Concept concept, Concept from, Concept to) {
    if (concept == null || !(concept.is(SemanticType.QUALITY) || concept.is(SemanticType.PREDICATE)))
      throw new KlabValidationException("changed must target a quality or a classified predicate");
    if ((from == null) != (to == null))
      throw new KlabValidationException("changed requires both from and to endpoints");
    var reas = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
    // Preserve the authored predicate shorthand as the event identity. Explicit type-of
    // operands describe that same event; the quality is the implicit resolution target.
    Concept classified = concept.is(SemanticType.PREDICATE) ? concept
        : concept.is(SemanticType.CLASS) ? reas.describedType(concept) : null;
    if (from != null) {
      if (classified == null)
        throw new KlabValidationException("changed from/to requires a categorical quality or its classified predicate");
      if (!classified.is(SemanticType.PREDICATE)
          || !from.is(SemanticType.PREDICATE) || !to.is(SemanticType.PREDICATE)
          || !changedEndpointMatches(from, classified)
          || !changedEndpointMatches(to, classified))
        throw new KlabValidationException("changed endpoints must specialize the classified predicate");
    }
    requireOperatorSuperclass(NS.CORE_EVENT);
    Concept target = concept;
    if (classified != null && classified.is(SemanticType.PREDICATE) && !concept.is(SemanticType.PREDICATE)) {
      // Only the unqualified type delegate is interchangeable with the shorthand.
      // A refined quality may carry its own bearer or predicates, which must survive.
      var classifiedOntology = getOntology(classified.getNamespace());
      var typeId = classifiedOntology.getIdForDefinition("type of " + classified.getUrn());
      if (typeId != null && concept.equals(classifiedOntology.getConcept(typeId))) target = classified;
    }
    String definition = "changed (" + target.getUrn() + ")";
    if (from != null) definition += " from (" + from.getUrn() + ") to (" + to.getUrn() + ")";
    definition = canonicalOperatorDefinition(definition);
    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);
    if (conceptId != null) return ontology.getConcept(conceptId);

    Concept parent = from == null ? null : makeChanged(target);
    Concept quality = concept.is(SemanticType.PREDICATE) ? makeType(concept) : concept;
    conceptId = ontology.createIdForDefinition(definition);
    String reference = UnarySemanticOperator.CHANGED.getReferenceName(target.getReferenceName(), null);
    String label = org.integratedmodelling.common.knowledge.SemanticLabels.unary(
        UnarySemanticOperator.CHANGED, target.displayLabel(), null);
    if (from != null) {
      reference += "_from_" + from.getReferenceName() + "_to_" + to.getReferenceName();
      label += " from " + from.displayLabel() + " to " + to.displayLabel();
    }
    List<Axiom> axioms = new ArrayList<>();
    axioms.add(Axiom.ClassAssertion(conceptId, UnarySemanticOperator.CHANGED.apply(concept.getType())));
    axioms.add(Axiom.SubClass(parent == null ? NS.CORE_EVENT : parent.getNamespace() + ":" + parent.getName(), conceptId));
    axioms.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
    axioms.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
    axioms.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", label));
    axioms.add(Axiom.AnnotationAssertion(conceptId, NS.DISPLAY_LABEL_PROPERTY, label));
    axioms.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
    ontology.define(axioms);
    Concept ret = ontology.getConcept(conceptId);
    if (parent == null) {
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), quality, ontology);
      restrictSome(ret, getProperty(NS.CHANGED_PROPERTY), quality, ontology);
      Concept context = reas.inherent(quality);
      if (context != null) restrictSome(ret, getProperty(NS.IS_INHERENT_TO_PROPERTY), context, ontology);
    } else {
      restrictSome(ret, getProperty(NS.CHANGED_FROM_PROPERTY), from, ontology);
      restrictSome(ret, getProperty(NS.CHANGED_TO_PROPERTY), to, ontology);
    }
    return ret;
  }

  /**
   * Turn a concept into its count/numerosity if it's not already one, implementing the
   * corresponding semantic operator. Also makes the original concept the numerosity's inherent.
   *
   * @param concept the untransformed concept
   * @return the transformed concept
   */
  public synchronized Concept makeCount(Concept concept) {

    if (concept.is(SemanticType.NUMEROSITY)) {
      return concept;
    }

    /*
     * first, ensure we're counting countable things.
     */
    if (!concept.is(SemanticType.COUNTABLE)) {
      throw new KlabValidationException("cannot count a non-countable observable");
    }

    // this.hasUnaryOp = true;

    String cName = getCleanId(concept) + "Count";

    /*
     * make a ConceptCount if not there, and ensure it's a continuously quantifiable
     * quality. Must be in same ontology as the original concept.
     */
    // A collective operand must remain a single expression when this generated identity is
    // reparsed (e.g. by the inherent projection before the caller installs its final source URN).
    // Bare "count of each ..." is not a concept expression in the observable grammar.
    String operandDefinition =
        concept.isCollective() ? "(" + concept.getUrn() + ")" : concept.getUrn();
    String definition = UnarySemanticOperator.COUNT.declaration[0] + " " + operandDefinition;
    String reference =
        UnarySemanticOperator.COUNT.getReferenceName(concept.getReferenceName(), null);
    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);

      Set<SemanticType> newType = UnarySemanticOperator.COUNT.apply(concept.getType());
      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_COUNT, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.COUNT, concept.displayLabel(), null)));
      ontology.define(ax);
      Concept ret = ontology.getConcept(conceptId);

      /*
       * numerosity is inherent to the thing that's counted.
       */
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
    }

    return ontology.getConcept(conceptId);
  }

  /**
   * Turn a concept into the distance from it if it's not already one, implementing the
   * corresponding semantic operator.
   *
   * @param concept the untransformed concept
   * @return the transformed concept
   */
  public synchronized Concept makeDistance(Concept concept) {

    if (concept.is(SemanticType.DISTANCE)) {
      return concept;
    }

    if (!concept.is(SemanticType.COUNTABLE)) {
      throw new KlabValidationException(
          "cannot compute the distance to a non-countable observable");
    }

    // this.hasUnaryOp = true;

    String cName = "DistanceTo" + getCleanId(concept);
    String definition = UnarySemanticOperator.DISTANCE.declaration[0] + " " + concept.getUrn();
    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);
      String reference =
          UnarySemanticOperator.DISTANCE.getReferenceName(concept.getReferenceName(), null);

      Set<SemanticType> newType = UnarySemanticOperator.DISTANCE.apply(concept.getType());

      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_DISTANCE, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.DISTANCE, concept.displayLabel(), null)));
      ontology.define(ax);

      Concept ret = ontology.getConcept(conceptId);

      /*
       * distance is inherent to the thing that's present.
       */
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
    }

    return ontology.getConcept(conceptId);
  }

  /**
   * Turn a concept into its presence if it's not already one, implementing the corresponding
   * semantic operator. Also makes the original concept the numerosity's inherent.
   *
   * @param concept the untransformed concept
   * @return the transformed concept
   */
  public synchronized Concept makePresence(Concept concept) {

    if (concept.is(SemanticType.PRESENCE)) {
      return concept;
    }

    if (concept.is(SemanticType.QUALITY)
        || concept.is(SemanticType.CONFIGURATION)
        || concept.is(SemanticType.PREDICATE)
        || concept.is(SemanticType.ROLE)) {
      throw new KlabValidationException(
          "presence can be observed only for subjects, events, processes and relationships");
    }

    // this.hasUnaryOp = true;

    String cName = getCleanId(concept) + "Presence";
    String definition = UnarySemanticOperator.PRESENCE.declaration[0] + " " + concept.getUrn();
    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);

      String reference =
          UnarySemanticOperator.PRESENCE.getReferenceName(concept.getReferenceName(), null);

      Set<SemanticType> newType = UnarySemanticOperator.PRESENCE.apply(concept.getType());
      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_PRESENCE, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.PRESENCE, concept.displayLabel(), null)));
      ontology.define(ax);
      Concept ret = ontology.getConcept(conceptId);

      /*
       * presence is inherent to the thing that's present.
       */
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
    }

    return ontology.getConcept(conceptId);
  }

  /**
   * Turn a concept into its occurrence (probability of presence) if it's not already one,
   * implementing the corresponding semantic operator. Also makes the original concept the
   * numerosity's inherent.
   *
   * @param concept the untransformed concept. Must be a direct observable.
   * @return the transformed concept
   */
  public synchronized Concept makeOccurrence(Concept concept) {

    if (concept.is(SemanticType.OCCURRENCE)) {
      return concept;
    }

    if (!concept.is(SemanticType.COUNTABLE)) {
      throw new KlabValidationException(
          "occurrences (probability of presence) can be observed only for subjects, events, "
              + "processes and "
              + "relationships");
    }

    // this.hasUnaryOp = true;

    requireOperatorSuperclass(NS.CORE_OCCURRENCE);

    String cName = getCleanId(concept) + "Occurrence";
    String definition = UnarySemanticOperator.OCCURRENCE.declaration[0] + " " + concept.getUrn();
    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);

    if (conceptId == null) {

      String reference =
          UnarySemanticOperator.OCCURRENCE.getReferenceName(concept.getReferenceName(), null);

      conceptId = ontology.createIdForDefinition(definition);
      Set<SemanticType> newType = UnarySemanticOperator.OCCURRENCE.apply(concept.getType());

      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_OCCURRENCE, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.OCCURRENCE, concept.displayLabel(), null)));
      ontology.define(ax);
      Concept ret = ontology.getConcept(conceptId);

      /*
       * occurrence is inherent to the event that's possible.
       */
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
    }

    return ontology.getConcept(conceptId);
  }

  /**
   * Turn a concept into its probability if it's not already one, implementing the corresponding
   * semantic operator. Also makes the original concept the numerosity's inherent.
   *
   * @param concept the untransformed concept. Must be an event.
   * @return the transformed concept
   */
  public synchronized Concept makeMagnitude(Concept concept) {

    if (concept.is(SemanticType.MAGNITUDE)) {
      return concept;
    }

    if (Sets.intersection(concept.getType(), SemanticType.CONTINUOUS_QUALITY_TYPES).size() == 0) {
      throw new KlabValidationException(
          "magnitudes can only be observed only for quantifiable " + "qualities");
    }

    // this.hasUnaryOp = true;

    requireOperatorSuperclass(NS.CORE_MAGNITUDE);

    String cName = getCleanId(concept) + "Magnitude";
    String definition = UnarySemanticOperator.MAGNITUDE.declaration[0] + " " + concept.getUrn();
    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);

      String reference =
          UnarySemanticOperator.MAGNITUDE.getReferenceName(concept.getReferenceName(), null);

      Set<SemanticType> newType = UnarySemanticOperator.MAGNITUDE.apply(concept.getType());

      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_MAGNITUDE, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.MAGNITUDE, concept.displayLabel(), null)));
      ontology.define(ax);
      Concept ret = ontology.getConcept(conceptId);

      /*
       * probability is inherent to the event that's possible.
       */
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
    }

    return ontology.getConcept(conceptId);
  }

  /**
   * Turn a concept into its probability if it's not already one, implementing the corresponding
   * semantic operator. Also makes the original concept the numerosity's inherent.
   *
   * @param concept the untransformed concept. Must be an event.
   * @return the transformed concept
   */
  public synchronized Concept makeLevel(Concept concept) {

    if (concept.is(SemanticType.ORDERING)) {
      return concept;
    }

    if (Sets.intersection(concept.getType(), SemanticType.CONTINUOUS_QUALITY_TYPES).size() == 0) {
      throw new KlabValidationException(
          "magnitudes can only be observed only for quantifiable " + "qualities");
    }

    // this.hasUnaryOp = true;

    requireOperatorSuperclass(NS.CORE_LEVEL);

    String cName = getCleanId(concept) + "Level";
    String definition = UnarySemanticOperator.LEVEL.declaration[0] + " " + concept.getUrn();
    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);

      Set<SemanticType> newType = UnarySemanticOperator.LEVEL.apply(concept.getType());

      String reference =
          UnarySemanticOperator.LEVEL.getReferenceName(concept.getReferenceName(), null);

      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_LEVEL, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.LEVEL, concept.displayLabel(), null)));
      ontology.define(ax);
      Concept ret = ontology.getConcept(conceptId);

      /*
       * probability is inherent to the event that's possible.
       */
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
    }

    return ontology.getConcept(conceptId);
  }

  /**
   * Turn a concept into its probability if it's not already one, implementing the corresponding
   * semantic operator. Also makes the original concept the numerosity's inherent.
   *
   * @param concept the untransformed concept. Must be an event.
   * @return the transformed concept
   */
  public synchronized Concept makeProbability(Concept concept) {

    if (concept.is(SemanticType.PROBABILITY)) {
      return concept;
    }

    if (!concept.is(SemanticType.EVENT)) {
      throw new KlabValidationException("probabilities can only be observed only for events");
    }

    // this.hasUnaryOp = true;

    String cName = getCleanId(concept) + "Probability";
    String definition = UnarySemanticOperator.PROBABILITY.declaration[0] + " " + concept.getUrn();
    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);

      Set<SemanticType> newType = UnarySemanticOperator.PROBABILITY.apply(concept.getType());

      String reference =
          UnarySemanticOperator.PROBABILITY.getReferenceName(concept.getReferenceName(), null);

      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_PROBABILITY, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.PROBABILITY, concept.displayLabel(), null)));
      ontology.define(ax);
      Concept ret = ontology.getConcept(conceptId);

      /*
       * probability is inherent to the event that's possible.
       */
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
    }

    return ontology.getConcept(conceptId);
  }

  /**
   * Turn a concept into its uncertainty if it's not already one, implementing the corresponding
   * semantic operator. Also makes the original concept the numerosity's inherent.
   *
   * @param concept the untransformed concept.
   * @return the transformed concept
   */
  public synchronized Concept makeUncertainty(Concept concept) {

    if (concept.is(SemanticType.UNCERTAINTY)) {
      return concept;
    }

    String cName = "UncertaintyOf" + getCleanId(concept);
    String definition = UnarySemanticOperator.UNCERTAINTY.declaration[0] + " " + concept.getUrn();
    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);

    // this.hasUnaryOp = true;

    if (conceptId == null) {

      String reference =
          UnarySemanticOperator.UNCERTAINTY.getReferenceName(concept.getReferenceName(), null);

      conceptId = ontology.createIdForDefinition(definition);
      Set<SemanticType> newType = UnarySemanticOperator.UNCERTAINTY.apply(concept.getType());

      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_UNCERTAINTY, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.UNCERTAINTY, concept.displayLabel(), null)));
      ontology.define(ax);
      Concept ret = ontology.getConcept(conceptId);
      /*
       * uncertainty is inherent to the thing that's present.
       */
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
    }

    return ontology.getConcept(conceptId);
  }

  public synchronized Concept makeProportion(
      Concept concept, Concept comparison, boolean isPercentage) {

    if (concept.is(SemanticType.PROPORTION) || concept.is(SemanticType.PERCENTAGE)) {
      return concept;
    }

    if (!(concept.is(SemanticType.QUALITY) || concept.is(SemanticType.PREDICATE))
        && (comparison != null && !comparison.is(SemanticType.QUALITY))) {
      throw new KlabValidationException("proportion must be of qualities or traits to qualities");
    }

    String cName =
        getCleanId(concept)
            + (isPercentage ? "Percentage" : "Proportion")
            + (comparison == null ? "" : getCleanId(comparison));

    // this.hasUnaryOp = true;

    String definition =
        (isPercentage
                ? UnarySemanticOperator.PERCENTAGE.declaration[0]
                : UnarySemanticOperator.PROPORTION.declaration[0])
            + " ("
            + concept.getUrn()
            + ")"
            + (comparison == null
                ? ""
                : (" "
                    + (isPercentage
                        ? UnarySemanticOperator.PERCENTAGE.declaration[1]
                        : UnarySemanticOperator.PROPORTION.declaration[1])
                    + " ("
                    + comparison.getUrn()
                    + ")"));

    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);

      String reference =
          isPercentage
              ? UnarySemanticOperator.PERCENTAGE.getReferenceName(
                  concept.getReferenceName(),
                  comparison == null ? null : comparison.getReferenceName())
              : UnarySemanticOperator.PROPORTION.getReferenceName(
                  concept.getReferenceName(),
                  comparison == null ? null : comparison.getReferenceName());

      Set<SemanticType> newType =
          isPercentage
              ? UnarySemanticOperator.PERCENTAGE.apply(concept.getType())
              : UnarySemanticOperator.PROPORTION.apply(concept.getType());

      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_PROPORTION, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  (isPercentage
                      ? UnarySemanticOperator.PERCENTAGE
                      : UnarySemanticOperator.PROPORTION),
                  concept.displayLabel(),
                  comparison == null ? null : comparison.displayLabel())));
      ontology.define(ax);

      Concept ret = ontology.getConcept(conceptId);
      /*
       * proportion is inherent to the thing that's present.
       */
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
      if (comparison != null) {
        restrictSome(ret, getProperty(NS.IS_COMPARED_TO_PROPERTY), comparison, ontology);
      }
    }

    return ontology.getConcept(conceptId);
  }

  public synchronized Concept makeRatio(Concept concept, Concept comparison) {

    if (concept.is(SemanticType.RATIO)) {
      return concept;
    }

    // An omitted comparison denotes a self-ratio. Preserve that spelling while
    // using the same property as both semantic operands, without another resolution.
    var denominator = comparison == null ? concept : comparison;

    /*
     * accept only two qualities of the same physical nature (TODO)
     */
    if (!(concept.is(SemanticType.QUALITY) || concept.is(SemanticType.PREDICATE))
        || !denominator.is(SemanticType.QUALITY)) {
      throw new KlabValidationException(
          "ratios must be between qualities of the same nature or traits to qualities");
    }

    // this.hasUnaryOp = true;

    String cName = getCleanId(concept) + "To" + getCleanId(denominator) + "Ratio";

    String definition =
        UnarySemanticOperator.RATIO.declaration[0]
            + " ("
            + concept.getUrn()
            + ")"
            + (comparison == null
                ? ""
                : " "
                    + (UnarySemanticOperator.RATIO.declaration[1]
                        + " ("
                        + comparison.getUrn()
                        + ")"));

    definition = canonicalOperatorDefinition(definition);

    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);

      String reference =
          UnarySemanticOperator.RATIO.getReferenceName(
              concept.getReferenceName(),
              comparison == null ? null : comparison.getReferenceName());

      Set<SemanticType> newType = UnarySemanticOperator.RATIO.apply(concept.getType());

      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(NS.CORE_RATIO, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));

      // unit for ratios of physical properties
      if ((concept.is(SemanticType.EXTENSIVE) || concept.is(SemanticType.INTENSIVE))
          && (denominator.is(SemanticType.EXTENSIVE) || denominator.is(SemanticType.INTENSIVE))) {
        Object unit1 = concept.getMetadata().get(NS.SI_UNIT_PROPERTY);
        Object unit2 = denominator.getMetadata().get(NS.SI_UNIT_PROPERTY);
        if (unit1 != null && unit2 != null) {
          String unit = unit1 + "/" + unit2;
          ax.add(Axiom.AnnotationAssertion(conceptId, NS.SI_UNIT_PROPERTY, unit));
        }
      }

      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.RATIO,
                  concept.displayLabel(),
                  comparison == null ? null : comparison.displayLabel())));
      ontology.define(ax);

      Concept ret = ontology.getConcept(conceptId);

      /*
       * ratio is inherent to the thing that's present.
       */
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
      restrictSome(ret, getProperty(NS.IS_COMPARED_TO_PROPERTY), denominator, ontology);
    }

    return ontology.getConcept(conceptId);
  }

  public synchronized Concept makeValue(Concept concept, Concept comparison, boolean monetary) {

    if (concept.is(SemanticType.VALUE) || concept.is(SemanticType.MONETARY_VALUE)) {
      return concept;
    }

    String cName =
        (monetary ? "MonetaryValueOf" : "ValueOf")
            + getCleanId(concept)
            + (comparison == null ? "" : ("Vs" + getCleanId(comparison)));

    String definition =
        (monetary
                ? UnarySemanticOperator.MONETARY_VALUE.declaration[0]
                : UnarySemanticOperator.VALUE.declaration[0])
            + " ("
            + concept.getUrn()
            + ")"
            + (comparison == null
                ? ""
                : " "
                    + (UnarySemanticOperator.VALUE.declaration[1]
                        + " ("
                        + comparison.getUrn()
                        + ")"));

    Ontology ontology = getOntology(concept.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);

    // this.hasUnaryOp = true;

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);

      String reference =
          monetary
              ? UnarySemanticOperator.MONETARY_VALUE.getReferenceName(
                  concept.getReferenceName(),
                  comparison == null ? null : comparison.getReferenceName())
              : UnarySemanticOperator.VALUE.getReferenceName(
                  concept.getReferenceName(),
                  comparison == null ? null : comparison.getReferenceName());

      Set<SemanticType> newType =
          monetary
              ? UnarySemanticOperator.MONETARY_VALUE.apply(concept.getType())
              : UnarySemanticOperator.VALUE.apply(concept.getType());

      ArrayList<Axiom> ax = new ArrayList<>();
      ax.add(Axiom.ClassAssertion(conceptId, newType));
      ax.add(Axiom.SubClass(monetary ? NS.CORE_MONETARY_VALUE : NS.CORE_VALUE, conceptId));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      ax.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", cName));
      ax.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ax.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  (monetary ? UnarySemanticOperator.MONETARY_VALUE : UnarySemanticOperator.VALUE),
                  concept.displayLabel(),
                  comparison == null ? null : comparison.displayLabel())));
      ontology.define(ax);

      Concept ret = ontology.getConcept(conceptId);

      /*
       * value is inherent to the thing that's present.
       */
      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), concept, ontology);
      if (comparison != null) {
        restrictSome(ret, getProperty(NS.IS_COMPARED_TO_PROPERTY), comparison, ontology);
      }
    }

    return ontology.getConcept(conceptId);
  }

  /**
   * type of <trait> makes a CLASS that incarnates the trait as a quality and whose values are the
   * concrete children of the trait.
   *
   * @param classified
   * @return
   */
  public synchronized Concept makeType(Concept classified) {

    if (classified.is(SemanticType.CLASS)) {
      return classified;
    }

    String traitID = getCleanId(classified) + "Type";
    String definition = UnarySemanticOperator.TYPE.declaration[0] + " " + classified.getUrn();
    Ontology ontology = getOntology(classified.getNamespace());
    String conceptId = ontology.getIdForDefinition(definition);
    var reas = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);

    // this.hasUnaryOp = true;

    if (conceptId == null) {

      conceptId = ontology.createIdForDefinition(definition);

      Set<SemanticType> newType = UnarySemanticOperator.TYPE.apply(classified.getType());

      String reference =
          UnarySemanticOperator.TYPE.getReferenceName(classified.getReferenceName(), null);

      List<Axiom> axioms = new ArrayList<>();
      axioms.add(Axiom.ClassAssertion(conceptId, newType));
      axioms.add(Axiom.SubClass(NS.CORE_TYPE, conceptId));
      axioms.add(Axiom.AnnotationAssertion(conceptId, NS.BASE_DECLARATION, "true"));
      axioms.add(Axiom.AnnotationAssertion(conceptId, NS.REFERENCE_NAME_PROPERTY, reference));
      axioms.add(Axiom.AnnotationAssertion(conceptId, NS.IS_TYPE_DELEGATE, "true"));
      axioms.add(Axiom.AnnotationAssertion(conceptId, "rdfs:label", traitID));
      axioms.add(
          Axiom.AnnotationAssertion(
              conceptId,
              NS.DISPLAY_LABEL_PROPERTY,
              org.integratedmodelling.common.knowledge.SemanticLabels.unary(
                  UnarySemanticOperator.TYPE, classified.displayLabel(), null)));
      axioms.add(Axiom.AnnotationAssertion(conceptId, NS.CONCEPT_DEFINITION_PROPERTY, definition));
      ontology.define(axioms);
      Concept ret = ontology.getConcept(conceptId);

      restrictSome(ret, getProperty(NS.DESCRIBES_OBSERVABLE_PROPERTY), classified, ontology);

      /*
       * types inherit the context from their trait
       */
      Concept context = reas.inherent(classified);
      if (context != null) {
        restrictSome(ret, getProperty(NS.IS_INHERENT_TO_PROPERTY), context, ontology);
      }
    }

    return ontology.getConcept(conceptId);
  }

  synchronized Concept getConceptFor(OWLClass cls) {
    var id = owlClasses.inverse().get(cls);
    return id == null ? null : conceptsById.get(id);
  }

  public synchronized void registerWithReasoner(Ontology o) {
    if (mergedReasonerOntology != null) {
      mergedReasonerOntology.addImport(o);
      if (reasoner != null && reasonerSynchronizing) {
        structuralChanged();
        reasoner.flush();
      }
    }
  }

  public synchronized void flushReasoner() {
    flushRequests++;
    if (reasoner != null && !reasonerSynchronizing && declarationStagingDepth == 0
        && !reasoner.getPendingChanges().isEmpty()) {
      actualFlushes++;
      structuralChanged();
      reasoner.flush();
    }
  }

  public boolean isOn() {
    return reasonerActive;
  }

  public Ontology getOntology() {
    return mergedReasonerOntology;
  }

  /**
   * Only check for direct subsumption. Default inference when the reasoner is not active.
   *
   * <p>Annotation properties only use asserted methods.
   *
   * <p>TODO handle exceptions and/or default to is() when the ontology is inconsistent and we're
   * not running in strict mode.
   *
   * @param c1
   * @param c2
   * @return true
   */
  public boolean is(Semantics c1, Semantics c2) {

    var reas = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);

    if (c1 instanceof Concept && c2 instanceof Concept) {

      if (reasoner == null) {
        return reas.is(c1, c2);
      }
      return properSubclass(getOWLClass(c1.asConcept()), getOWLClass(c2.asConcept()));

    } else if (c1 instanceof Property && c2 instanceof Property) {

      if (reasoner == null || (((Property) c1).isAnnotation() && ((Property) c2).isAnnotation())) {
        return ((Property) c1).is(c2, this);
      }

      if (((Property) c1).isObjectProperty() && ((Property) c2).isObjectProperty()) {
        return getSubObjectProperties(((Property) c2).getOWLEntity().asOWLObjectProperty(), false)
            .containsEntity(((Property) c1).getOWLEntity().asOWLObjectProperty());
      } else if (((Property) c1).isLiteralProperty() && ((Property) c2).isLiteralProperty()) {
        return getSubDataProperties(((Property) c2).getOWLEntity().asOWLDataProperty(), false)
            .containsEntity(((Property) c1).getOWLEntity().asOWLDataProperty());
      }
    }

    return false;
  }

  /**
   * Return if concept is consistent. If reasoner is off, assume true.
   *
   * @param c
   * @return true if concept is consistent.
   */
  public boolean isSatisfiable(Semantics c) {
    return reasoner == null || isSatisfiable(getOWLClass(c.asConcept()));
  }

  /**
   * Synonym of getAllParents(), in Concept; defaults to asserted parents if reasoner is off. Will
   * not return owl:Thing (which should never appear anyway) or owl:Nothing, even if the concept is
   * inconsistent.
   *
   * @param main
   * @return the parent closure of the concept
   */
  public Set<Concept> getParentClosure(Concept main) {

    var reas = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);

    Set<Concept> ret = new HashSet<>();
    if (reasoner != null) {
      for (OWLClass cls : getSuperClasses(getOWLClass(main.asConcept()), false).getFlattened()) {
        if (cls.isBottomEntity() || cls.isTopEntity()) {
          continue;
        }
        Concept cc = getConceptFor(cls);
        if (cc != null) {
          ret.add(cc);
        }
      }
    } else {
      ret.addAll(reas.allParents(main));
    }
    return ret;
  }

  /**
   * Reflexive inferred closure in Concepts. Includes satisfiable self and strict inferred subclass
   * nodes; defaults to self plus asserted children if the reasoner is off. Excludes the bottom
   * equivalence node and an unsatisfiable target.
   *
   * @param main
   * @return the semantic closure of the concept
   */
  public Collection<Concept> getSemanticClosure(Concept main) {

    if (reasoner != null) {
      Set<Concept> ret = new HashSet<>();
      // Semantic closure is reflexive; getSubClasses supplies only strict descendants.
      if (!main.is(SemanticType.NOTHING) && isSatisfiable(main)) ret.add(main);
      for (var node : getSubClasses(getOWLClass(main.asConcept()), false).getNodes()) {
        // Every unsatisfiable named class is equivalent to owl:Nothing and is
        // returned beneath every class. Exclude the whole node before flattening.
        if (node.isBottomNode() || node.isTopNode()) continue;
        for (OWLClass cls : node.getEntities()) {
          if (cls.isBottomEntity() || cls.isTopEntity()) {
            continue;
          }
          Concept cc = getConceptFor(cls);
          if (cc != null) {
            ret.add(cc);
          }
        }
      }
      return ret;
    }
    var reas = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);
    var ret = new HashSet<>(reas.allChildren(main));
    if (!main.is(SemanticType.NOTHING)) ret.add(main);
    return ret;
  }

  /*
   * Delegate methods. TODO align with k.LAB API instead of OWLAPI.
   */

  public synchronized void flush() {
    if (reasoner != null && !reasoner.getPendingChanges().isEmpty()) {
      structuralChanged();
      reasoner.flush();
    }
  }

  public synchronized NodeSet<OWLClass> getDataPropertyDomains(OWLDataProperty arg0, boolean arg1)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getDataPropertyDomains(arg0, arg1);
  }

  public synchronized Set<OWLLiteral> getDataPropertyValues(
      OWLNamedIndividual arg0, OWLDataProperty arg1)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getDataPropertyValues(arg0, arg1);
  }

  public synchronized NodeSet<OWLNamedIndividual> getDifferentIndividuals(OWLNamedIndividual arg0)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getDifferentIndividuals(arg0);
  }

  public synchronized NodeSet<OWLClass> getDisjointClasses(OWLClassExpression arg0)
      throws ReasonerInterruptedException,
          TimeOutException,
          FreshEntitiesException,
          InconsistentOntologyException {
    requireAvailableClosure();
    return reasoner.getDisjointClasses(arg0);
  }

  public synchronized NodeSet<OWLDataProperty> getDisjointDataProperties(
      OWLDataPropertyExpression arg0)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getDisjointDataProperties(arg0);
  }

  public synchronized NodeSet<OWLObjectPropertyExpression> getDisjointObjectProperties(
      OWLObjectPropertyExpression arg0)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getDisjointObjectProperties(arg0);
  }

  public synchronized Node<OWLClass> getEquivalentClasses(OWLClassExpression arg0)
      throws InconsistentOntologyException,
          ClassExpressionNotInProfileException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    prepareInferenceCache();
    return new org.semanticweb.owlapi.reasoner.impl.OWLClassNode(equivalenceAnswers.get(arg0,
        expression -> Set.copyOf(reasoner.getEquivalentClasses(expression).getEntities())));
  }

  public synchronized Node<OWLDataProperty> getEquivalentDataProperties(OWLDataProperty arg0)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getEquivalentDataProperties(arg0);
  }

  public synchronized Node<OWLObjectPropertyExpression> getEquivalentObjectProperties(
      OWLObjectPropertyExpression arg0)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getEquivalentObjectProperties(arg0);
  }

  public synchronized NodeSet<OWLNamedIndividual> getInstances(
      OWLClassExpression arg0, boolean arg1)
      throws InconsistentOntologyException,
          ClassExpressionNotInProfileException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getInstances(arg0, arg1);
  }

  public synchronized Node<OWLObjectPropertyExpression> getInverseObjectProperties(
      OWLObjectPropertyExpression arg0)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getInverseObjectProperties(arg0);
  }

  public synchronized NodeSet<OWLClass> getObjectPropertyDomains(
      OWLObjectPropertyExpression arg0, boolean arg1)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getObjectPropertyDomains(arg0, arg1);
  }

  public synchronized NodeSet<OWLClass> getObjectPropertyRanges(
      OWLObjectPropertyExpression arg0, boolean arg1)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getObjectPropertyRanges(arg0, arg1);
  }

  public synchronized NodeSet<OWLNamedIndividual> getObjectPropertyValues(
      OWLNamedIndividual arg0, OWLObjectPropertyExpression arg1)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getObjectPropertyValues(arg0, arg1);
  }

  public synchronized String getReasonerName() {
    requireAvailableClosure();
    return reasoner.getReasonerName();
  }

  public synchronized Version getReasonerVersion() {
    requireAvailableClosure();
    return reasoner.getReasonerVersion();
  }

  public synchronized Node<OWLNamedIndividual> getSameIndividuals(OWLNamedIndividual arg0)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getSameIndividuals(arg0);
  }

  public synchronized NodeSet<OWLClass> getSubClasses(OWLClassExpression arg0, boolean arg1)
      throws ReasonerInterruptedException,
          TimeOutException,
          FreshEntitiesException,
          InconsistentOntologyException,
          ClassExpressionNotInProfileException {
    requireAvailableClosure();
    return hierarchyAnswer(arg0, arg1, true);
  }

  public synchronized NodeSet<OWLDataProperty> getSubDataProperties(
      OWLDataProperty arg0, boolean arg1)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getSubDataProperties(arg0, arg1);
  }

  public synchronized NodeSet<OWLObjectPropertyExpression> getSubObjectProperties(
      OWLObjectPropertyExpression arg0, boolean arg1)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getSubObjectProperties(arg0, arg1);
  }

  public synchronized boolean hasReasoner() {
    return reasoner != null && declarationStagingDepth == 0;
  }

  // Only the caller holding this monitor can pin a buffering reasoner between flushes.
  boolean hasPinnedBufferingReasoner() {
    return Thread.holdsLock(this)
        && declarationStagingDepth == 0
        && reasoner != null
        && reasoner.getBufferingMode() == org.semanticweb.owlapi.reasoner.BufferingMode.BUFFERING;
  }

  public synchronized NodeSet<OWLClass> getSuperClasses(OWLClassExpression arg0, boolean arg1)
      throws InconsistentOntologyException,
          ClassExpressionNotInProfileException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return hierarchyAnswer(arg0, arg1, false);
  }

  /** Named classes visible to this reasoner, without classifying its hierarchy. */
  synchronized List<OWLClass> reasonerClassSignature() {
    requireAvailableClosure();
    if (reasoner == null) return List.of();
    return reasoner
        .getRootOntology()
        .importsClosure()
        .flatMap(ontology -> ontology.getClassesInSignature().stream())
        .distinct()
        .sorted(Comparator.comparing(concept -> concept.getIRI().toString()))
        .toList();
  }

  public synchronized NodeSet<OWLDataProperty> getSuperDataProperties(
      OWLDataProperty arg0, boolean arg1)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getSuperDataProperties(arg0, arg1);
  }

  public synchronized NodeSet<OWLObjectPropertyExpression> getSuperObjectProperties(
      OWLObjectPropertyExpression arg0, boolean arg1)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getSuperObjectProperties(arg0, arg1);
  }

  public synchronized long getTimeOut() {
    requireAvailableClosure();
    return reasoner.getTimeOut();
  }

  public synchronized NodeSet<OWLClass> getTypes(OWLNamedIndividual arg0, boolean arg1)
      throws InconsistentOntologyException,
          FreshEntitiesException,
          ReasonerInterruptedException,
          TimeOutException {
    requireAvailableClosure();
    return reasoner.getTypes(arg0, arg1);
  }

  public synchronized Node<OWLClass> getUnsatisfiableClasses()
      throws ReasonerInterruptedException, TimeOutException, InconsistentOntologyException {
    requireAvailableClosure();
    return reasoner.getUnsatisfiableClasses();
  }

  public void interrupt() {
    reasoner.interrupt();
  }

  public synchronized boolean isConsistent() throws ReasonerInterruptedException, TimeOutException {
    requireAvailableClosure();
    return reasoner.isConsistent();
  }

  public synchronized boolean isEntailed(OWLAxiom arg0)
      throws ReasonerInterruptedException,
          UnsupportedEntailmentTypeException,
          TimeOutException,
          AxiomNotInProfileException,
          FreshEntitiesException,
          InconsistentOntologyException {
    entailmentQueries++;
    requireAvailableClosure();
    prepareInferenceCache();
    return entailments.get(arg0, reasoner::isEntailed);
  }

  public synchronized boolean isEntailed(Set<? extends OWLAxiom> arg0)
      throws ReasonerInterruptedException,
          UnsupportedEntailmentTypeException,
          TimeOutException,
          AxiomNotInProfileException,
          FreshEntitiesException,
          InconsistentOntologyException {
    entailmentQueries++;
    requireAvailableClosure();
    return reasoner.isEntailed(arg0);
  }

  public synchronized boolean isEntailmentCheckingSupported(AxiomType<?> arg0) {
    requireAvailableClosure();
    return reasoner.isEntailmentCheckingSupported(arg0);
  }

  public synchronized boolean isPrecomputed(InferenceType arg0) {
    requireAvailableClosure();
    return reasoner.isPrecomputed(arg0);
  }

  public synchronized boolean isSatisfiable(OWLClassExpression arg0)
      throws ReasonerInterruptedException,
          TimeOutException,
          ClassExpressionNotInProfileException,
          FreshEntitiesException,
          InconsistentOntologyException {
    satisfiabilityQueries++;
    requireAvailableClosure();
    prepareInferenceCache();
    return satisfiability.get(arg0, reasoner::isSatisfiable);
  }

  public void registerWithReasoner(KimOntology parsed) {
    Ontology ontology = getOntology(parsed.getUrn());
    if (ontology != null) {
      registerWithReasoner(ontology);
    }
  }

  public Collection<Concept> getParents(Concept concept) {
    Set<Concept> concepts = new HashSet<>();
    OWLClass owl = getOWLClass(concept);
    synchronized (owl) {
      Set<OWLClassExpression> set =
          EntitySearcher.getSuperClasses(owl, manager.ontologies())
              .collect(java.util.stream.Collectors.toSet());
      for (OWLClassExpression s : set) {
        if (!s.equals(owl) && !(s.isAnonymous() || s.asOWLClass().isBuiltIn()))
          concepts.add(getExistingOrCreate(s.asOWLClass()));
      }
    }
    return concepts;
  }

  public Collection<Concept> getChildren(Concept concept) {
    Set<Concept> concepts = new HashSet<>();
    OWLClass owl = getOWLClass(concept);
    synchronized (owl) {
      Set<OWLClassExpression> set =
          EntitySearcher.getSubClasses(owl, manager.ontologies())
              .collect(java.util.stream.Collectors.toSet());
      for (OWLClassExpression s : set) {
        if (!(s.isAnonymous() || s.isOWLNothing() || s.isOWLThing()))
          concepts.add(getExistingOrCreate(s.asOWLClass()));
      }
      if (set.isEmpty() && owl.isOWLThing()) {
        for (Ontology onto : ontologies.values()) {
          concepts.addAll(onto.getConcepts());
        }
      }
    }
    return concepts;
  }

  public Concept getLeastGeneralCommonConcept(Concept reference, Concept otherConcept) {

    var reas = scope.getService(org.integratedmodelling.klab.api.services.Reasoner.class);

    Concept ret = null;
    if (otherConcept == null) {
      ret = reference;
    }
    if (reas.is(reference, otherConcept)) {
      ret = otherConcept;
    } else if (reas.is(otherConcept, reference)) {
      ret = reference;
    } else {
      for (Concept pp : getParents(reference)) {
        Concept c1 = getLeastGeneralCommonConcept(pp, otherConcept);
        if (c1 != null) {
          ret = c1;
          break;
        }
      }
    }
    return ret;
  }

  public Set<Concept> getOperands(Concept asConcept) {
    Set<Concept> ret = new HashSet<>();
    OWLClass _owl = getOWLClass(asConcept);
    Set<OWLClassExpression> set =
        EntitySearcher.getSuperClasses(_owl, manager.ontologies())
            .collect(java.util.stream.Collectors.toSet());
    for (OWLClassExpression s : set) {
      if (s instanceof OWLNaryBooleanClassExpression) {
        for (OWLClassExpression cls : ((OWLNaryBooleanClassExpression) s).getOperandsAsList()) {
          if (cls instanceof OWLClass) {
            ret.add(getExistingOrCreate(cls.asOWLClass()));
          }
        }
      }
    }
    return ret;
  }

  public boolean exportOntology(String namespace, File directory) {
    Ontology ret = getOntology(namespace);
    if (ret != null) {
      directory.mkdirs();
      return ret.write(new File(directory + File.separator + namespace + ".owl"), true);
    }
    return false;
  }
}
