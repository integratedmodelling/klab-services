package org.integratedmodelling.klab.services.reasoner.owl;

import java.util.*;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.lang.*;
import org.integratedmodelling.klab.api.services.reasoner.objects.*;
import org.integratedmodelling.klab.indexing.SemanticClauseSupport;
import org.integratedmodelling.klab.services.reasoner.internal.CoreOntology.NS;
import org.semanticweb.owlapi.model.*;
import org.semanticweb.owlapi.reasoner.InferenceType;
import org.semanticweb.owlapi.search.EntitySearcher;

/** Preserves complete OWL fillers: a union is one bound, multiple restrictions are conjunctive. */
public final class OWLSemanticClauseSupport extends SemanticClauseSupport {
  private final OWL owl;
  private final AssertedHierarchyIndex hierarchy;
  private final ThreadLocal<BoundPropertyMemo> propertyMemos = new ThreadLocal<>();
  private final ThreadLocal<BoundAxiomIndex> assertedAxioms = new ThreadLocal<>();
  static final Runnable NO_CHECKPOINT = () -> {};
  public static final IRI UNIVERSAL_BEARER = IRI.create("urn:klab:validation:universal-bearer");

  /** Authored bearer bounds remain distinguishable from description-derived intersections. */
  public static final IRI AUTHORED_BEARER = IRI.create("urn:klab:validation:authored-bearer");

  record Bound(
      SemanticRole role,
      OWLClassExpression filler,
      boolean inherited,
      boolean applicability,
      String source,
      OWLObjectPropertyExpression property,
      OWLClassExpression restriction,
      boolean semantic) {}

  private record BoundsKey(String urn, boolean applicabilityOnly) {}

  private final Map<BoundsKey, List<Bound>> cache =
      new LinkedHashMap<>(64, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<BoundsKey, List<Bound>> entry) {
          return size() > 512;
        }
      };
  private static final Map<SemanticRole, String> PROPERTIES =
      Map.ofEntries(
          Map.entry(SemanticRole.INHERENT, NS.IS_INHERENT_TO_PROPERTY),
          Map.entry(SemanticRole.GOAL, NS.HAS_PURPOSE_PROPERTY),
          Map.entry(SemanticRole.COMPRESENT, NS.HAS_COMPRESENT_PROPERTY),
          Map.entry(SemanticRole.CAUSANT, NS.HAS_CAUSANT_PROPERTY),
          Map.entry(SemanticRole.CAUSED, NS.HAS_CAUSED_PROPERTY),
          Map.entry(SemanticRole.ADJACENT, NS.IS_ADJACENT_TO_PROPERTY),
          Map.entry(SemanticRole.COOCCURRENT, NS.OCCURS_DURING_PROPERTY),
          Map.entry(SemanticRole.RELATIONSHIP_SOURCE, NS.IMPLIES_SOURCE_PROPERTY),
          Map.entry(SemanticRole.RELATIONSHIP_TARGET, NS.IMPLIES_DESTINATION_PROPERTY));

  public OWLSemanticClauseSupport(OWL owl) {
    this(owl, null);
  }

  OWLSemanticClauseSupport(OWL owl, AssertedHierarchyIndex hierarchy) {
    super(owl.reasoner());
    this.owl = owl;
    this.hierarchy = hierarchy;
  }

  /** Complete bearer constraints; unions stay intact and independent bounds are conjunctive. */
  public record BearerConstraint(
      OWLClassExpression filler,
      String source,
      boolean inherited,
      OWLObjectPropertyExpression property,
      OWLClassExpression restriction,
      boolean semantic,
      boolean applicability) {}

  public List<BearerConstraint> bearerConstraints(Concept concept) {
    return bearerConstraints(concept, NO_CHECKPOINT);
  }

  List<BearerConstraint> bearerConstraints(Concept concept, Runnable checkpoint) {
    checkpoint.run();
    return bounds(concept, checkpoint).stream()
        .filter(b -> constrains(b, concept, SemanticRole.INHERENT))
        .map(
            b ->
                new BearerConstraint(
                    b.filler(),
                    b.source(),
                    b.inherited(),
                    b.property(),
                    b.restriction(),
                    b.semantic(),
                    b.applicability()))
        .toList();
  }

  /** Authored application domains of a configuration, never native-bearer or emergence evidence. */
  List<BearerConstraint> configurationApplicationConstraints(Concept concept, Runnable checkpoint) {
    if (!concept.is(SemanticType.CONFIGURATION)) return List.of();
    return bounds(concept, checkpoint).stream()
        .filter(b -> b.applicability() && b.semantic())
        .map(
            b ->
                new BearerConstraint(
                    b.filler(),
                    b.source(),
                    b.inherited(),
                    b.property(),
                    b.restriction(),
                    true,
                    true))
        .toList();
  }

  /**
   * Called only by k.LAB semantic translation, never inferred from arbitrary imported existentials.
   */
  public static void markUniversalBearer(
      OWL owl, Concept owner, Property property, Concept filler, Ontology ontology) {
    markUniversalBearer(owl, owner, property, owl.getOWLClass(filler), ontology);
  }

  public static void markUniversalBearer(
      OWL owl, Concept owner, Property property, OWLClassExpression filler, Ontology ontology) {
    var f = owl.manager.getOWLDataFactory();
    var marker =
        f.getOWLAnnotation(f.getOWLAnnotationProperty(UNIVERSAL_BEARER), f.getOWLLiteral(true));
    owl.manager.addAxiom(
        ontology.getOWLOntology(),
        f.getOWLSubClassOfAxiom(
            owl.getOWLClass(owner),
            f.getOWLObjectSomeValuesFrom(property.getOWLEntity().asOWLObjectProperty(), filler),
            Set.of(marker)));
  }

  public boolean subPropertyOf(
      OWLObjectPropertyExpression property, OWLObjectPropertyExpression parent) {
    return subPropertyOf(property, parent, NO_CHECKPOINT);
  }

  boolean subPropertyOf(
      OWLObjectPropertyExpression property,
      OWLObjectPropertyExpression parent,
      Runnable checkpoint) {
    checkpoint.run();
    var supers = new HashSet<OWLObjectPropertyExpression>();
    collectSuperProperties(property, supers, checkpoint);
    return supers.contains(parent)
        || (owl.hasReasoner()
            && entails(
                owl.manager.getOWLDataFactory().getOWLSubObjectPropertyOfAxiom(property, parent)));
  }

  public boolean specializes(Concept concept, Concept parent) {
    return specializes(concept, parent, NO_CHECKPOINT);
  }

  boolean specializes(Concept concept, Concept parent, Runnable checkpoint) {
    checkpoint.run();
    return concept != null
        && parent != null
        && specializes(
            owl.getOWLClass(concept), owl.getOWLClass(parent), new HashSet<>(), checkpoint);
  }

  public boolean hasDescription(Concept concept) {
    return hasDescription(concept, NO_CHECKPOINT);
  }

  boolean hasDescription(Concept concept, Runnable checkpoint) {
    return hasDescription(owl.getOWLClass(concept), new HashSet<>(), checkpoint);
  }

  private boolean hasDescription(
      OWLClassExpression expression, Set<OWLClassExpression> visited, Runnable checkpoint) {
    checkpoint.run();
    if (expression == null || !visited.add(expression)) return false;
    if (expression instanceof OWLClass named) {
      if (java.util.stream.Stream.concat(
              EntitySearcher.getSuperClasses(named, owl.manager.ontologies()),
              EntitySearcher.getEquivalentClasses(named, owl.manager.ontologies()))
          .anyMatch(c -> hasDescription(c, visited, checkpoint))) return true;
      if (owl.hasReasoner()) {
        owl.flushReasoner();
        return java.util.stream.Stream.concat(
                owl.getSuperClasses(named, false).entities(),
                owl.getEquivalentClasses(named).entities())
            .anyMatch(c -> hasDescription(c, visited, checkpoint));
      }
    } else if (expression instanceof OWLObjectIntersectionOf intersection)
      return intersection.operands().anyMatch(c -> hasDescription(c, visited, checkpoint));
    else if (expression instanceof OWLObjectSomeValuesFrom restriction) {
      var properties = new HashSet<OWLObjectPropertyExpression>();
      collectSuperProperties(restriction.getProperty(), properties);
      if (matchesProperty(properties, "odo:describes"))
        return observableDescriptionTarget(restriction.getFiller(), checkpoint);
      return List.of(
              "describesQuality",
              "marksQuality",
              "classifiesQuality",
              "discretizesQuality",
              "increasesWith",
              "decreasesWith")
          .stream()
          .anyMatch(p -> matchesProperty(properties, "odo:" + p));
    }
    return false;
  }

  private boolean observableDescriptionTarget(OWLClassExpression expression, Runnable checkpoint) {
    checkpoint.run();
    var observable = owl.getConcept("odo:Observable");
    if (observable != null
        && specializes(expression, owl.getOWLClass(observable), new HashSet<>(), checkpoint))
      return true;
    if (expression instanceof OWLClass named) {
      var concept = owl.getConceptFor(named);
      return WorldviewDeclarationSupport.isObservableDescriptionTarget(concept);
    }
    if (expression instanceof OWLObjectIntersectionOf intersection)
      return intersection.operands().anyMatch(c -> observableDescriptionTarget(c, checkpoint));
    if (expression instanceof OWLObjectUnionOf union)
      return union.operands().allMatch(c -> observableDescriptionTarget(c, checkpoint));
    return false;
  }

  /** Unknown compatibility is retained, never mistaken for disjointness or established overlap. */
  public enum Compatibility {
    COMPATIBLE,
    IMPOSSIBLE,
    UNRESOLVED
  }

  // Reuse only DL answers within one pinned, buffering reasoner computation.
  // Asserted indexing has its own private phase; false entailment never means incompatible.
  private final ThreadLocal<Map<OWLAxiom, Boolean>> compatibilityEntailments = new ThreadLocal<>();

  public Compatibility bearerCompatibility(Collection<OWLClassExpression> constraints) {
    return bearerCompatibility(constraints, NO_CHECKPOINT);
  }

  Compatibility bearerCompatibility(
      Collection<OWLClassExpression> constraints, Runnable checkpoint) {
    checkpoint.run();
    synchronized (owl) {
      if (owl.hasPinnedBufferingReasoner())
        compatibilityEntailments.set(
            new LinkedHashMap<>(128, .75f, true) {
              @Override
              protected boolean removeEldestEntry(Map.Entry<OWLAxiom, Boolean> eldest) {
                return size() > 8192;
              }
            });
      try {
        return checkBearerCompatibility(constraints, checkpoint);
      } finally {
        compatibilityEntailments.remove();
      }
    }
  }

  private Compatibility checkBearerCompatibility(
      Collection<OWLClassExpression> constraints, Runnable checkpoint) {
    checkpoint.run();
    if (constraints.isEmpty()) return Compatibility.UNRESOLVED;
    if (impossible(new LinkedHashSet<>(constraints), new int[] {4096}, checkpoint))
      return Compatibility.IMPOSSIBLE;
    var intersection =
        owl.manager.getOWLDataFactory().getOWLObjectIntersectionOf(new HashSet<>(constraints));
    if (owl.hasReasoner()) {
      // A flush can change DL meaning. Nothing is reused across it or the next call.
      compatibilityEntailments.remove();
      owl.flushReasoner();
      return owl.isSatisfiable(intersection) ? Compatibility.COMPATIBLE : Compatibility.IMPOSSIBLE;
    }
    return Compatibility.UNRESOLVED;
  }

  private boolean entails(OWLAxiom axiom) {
    var memo = compatibilityEntailments.get();
    return memo == null ? owl.isEntailed(axiom) : memo.computeIfAbsent(axiom, owl::isEntailed);
  }

  private boolean impossible(
      Set<OWLClassExpression> constraints, int[] budget, Runnable checkpoint) {
    checkpoint.run();
    var expanded = new LinkedHashSet<OWLClassExpression>();
    for (var constraint : constraints) expandTypes(constraint, expanded, checkpoint);
    return impossibleExpanded(expanded, budget, checkpoint);
  }

  private boolean impossibleExpanded(
      Set<OWLClassExpression> expanded, int[] budget, Runnable checkpoint) {
    checkpoint.run();
    if (--budget[0] < 0) return false;
    if (expanded.stream().anyMatch(OWLClassExpression::isOWLNothing)
        || disjoint(expanded, checkpoint)
        || cardinalityConflict(expanded, checkpoint)) return true;
    for (var expression : expanded) {
      if (expression instanceof OWLObjectComplementOf complement
          && expanded.stream()
              .anyMatch(c -> specializes(c, complement.getOperand(), new HashSet<>(), checkpoint)))
        return true;
      if (expression instanceof OWLObjectUnionOf union)
        return union
            .operands()
            .allMatch(
                branch -> {
                  var next = new LinkedHashSet<>(expanded);
                  next.remove(expression);
                  expandTypes(branch, next, checkpoint);
                  next.remove(expression);
                  return impossibleExpanded(next, budget, checkpoint);
                });
    }
    return false;
  }

  /** Sound bootstrap bounds only: never sum independent witnesses or assume their identity. */
  private boolean cardinalityConflict(Set<OWLClassExpression> constraints, Runnable checkpoint) {
    checkpoint.run();
    for (var expression : constraints) {
      checkpoint.run();
      if (!(expression instanceof OWLObjectMaxCardinality
          || expression instanceof OWLObjectExactCardinality)) continue;
      var maximum = (OWLObjectCardinalityRestriction) expression;
      for (var required : constraints) {
        checkpoint.run();
        int count;
        OWLObjectPropertyExpression property;
        OWLClassExpression filler;
        if (required instanceof OWLObjectSomeValuesFrom some) {
          count = 1;
          property = some.getProperty();
          filler = some.getFiller();
        } else if (required instanceof OWLObjectMinCardinality
            || required instanceof OWLObjectExactCardinality) {
          var minimum = (OWLObjectCardinalityRestriction) required;
          count = minimum.getCardinality();
          property = minimum.getProperty();
          filler = minimum.getFiller();
        } else continue;
        if (count <= maximum.getCardinality()
            || !subPropertyOf(property, maximum.getProperty(), checkpoint)) continue;
        var effective = new LinkedHashSet<OWLClassExpression>();
        effective.add(filler);
        for (var restriction : constraints)
          if (restriction instanceof OWLObjectAllValuesFrom all
              && subPropertyOf(property, all.getProperty(), checkpoint))
            effective.add(all.getFiller());
        var witnessType =
            effective.size() == 1
                ? filler
                : owl.manager.getOWLDataFactory().getOWLObjectIntersectionOf(effective);
        if (specializes(witnessType, maximum.getFiller(), new HashSet<>(), checkpoint)) return true;
      }
    }
    return false;
  }

  private void expandTypes(
      OWLClassExpression expression, Set<OWLClassExpression> result, Runnable checkpoint) {
    checkpoint.run();
    if (!result.add(expression)) return;
    if (expression instanceof OWLObjectIntersectionOf intersection)
      intersection.operands().forEach(c -> expandTypes(c, result, checkpoint));
    else if (expression instanceof OWLClass named) {
      EntitySearcher.getSuperClasses(named, owl.manager.ontologies())
          .forEach(c -> expandTypes(c, result, checkpoint));
      EntitySearcher.getEquivalentClasses(named, owl.manager.ontologies())
          .forEach(c -> expandTypes(c, result, checkpoint));
    }
  }

  private boolean disjoint(Set<OWLClassExpression> constraints, Runnable checkpoint) {
    checkpoint.run();
    if (hierarchy != null && hierarchy.usable(owl)) {
      // Check manager membership on entry and exit of this read-only scan. Nested
      // specializations still observe the change listener and cancellation checkpoints.
      return hierarchy.query(() -> {
        for (var axiom : hierarchy.disjoint(checkpoint)) {
          checkpoint.run();
          long matched =
              axiom.stream()
                  .filter(
                      bound ->
                          constraints.stream()
                              .anyMatch(c -> specializes(c, bound, new HashSet<>(), checkpoint)))
                  .count();
          if (matched > 1) return true;
        }
        return false;
      }, checkpoint);
    }
    for (var ontology : owl.manager.getOntologies())
      for (var axiom : ontology.getAxioms(AxiomType.DISJOINT_CLASSES)) {
        checkpoint.run();
        long matched =
            axiom
                .classExpressions()
                .filter(
                    bound ->
                        constraints.stream()
                            .anyMatch(c -> specializes(c, bound, new HashSet<>(), checkpoint)))
                .count();
        if (matched > 1) return true;
      }
    return false;
  }

  @Override
  public boolean predicatesCompatible(Collection<Concept> predicates) {
    if (predicates.size() < 2) return true;
    var classes = predicates.stream().map(owl::getOWLClass).toList();
    if (classes.stream().anyMatch(Objects::isNull)) return false;
    if (owl.hasReasoner()) {
      owl.flushReasoner();
      return owl.isSatisfiable(
          owl.manager.getOWLDataFactory().getOWLObjectIntersectionOf(new HashSet<>(classes)));
    }
    // Also support asserted disjointness during bootstrap, before the DL reasoner exists.
    for (var ontology : owl.manager.getOntologies()) {
      for (var axiom : ontology.getAxioms(AxiomType.DISJOINT_CLASSES)) {
        int matched = 0;
        for (var alternative : axiom.getClassExpressions())
          if (classes.stream()
              .anyMatch(candidate -> specializes(candidate, alternative, new HashSet<>())))
            matched++;
        if (matched > 1) return false;
      }
    }
    return true;
  }

  private List<Bound> bounds(Concept concept) {
    return bounds(concept, NO_CHECKPOINT);
  }

  private List<Bound> bounds(Concept concept, Runnable checkpoint) {
    return bounds(concept, false, checkpoint);
  }

  private List<Bound> bounds(Concept concept, boolean applicabilityOnly, Runnable checkpoint) {
    checkpoint.run();
    synchronized (owl) {
      var root = owl.getOWLClass(concept);
      if (root == null) throw new IllegalArgumentException("No ontology class for " + concept.getUrn());
      if (owl.hasReasoner())
        return owl.clauseBounds(root, applicabilityOnly,
            () -> computeBounds(root, applicabilityOnly, checkpoint), checkpoint);
      return cache.computeIfAbsent(new BoundsKey(concept.getUrn(), applicabilityOnly),
          key -> computeBounds(root, applicabilityOnly, checkpoint));
    }
  }

  /**
   * Full asserted walks of named owners always start with inherited=true and a fresh visited
   * set. They are independent of the query root. Keep the two query-specific filters and the
   * DL proof outside this cache. Only complete walks are retained under the OWL monitor.
   */
  static final class BoundGraph {
    final OWLOntology root;
    final BoundAxiomIndex index;
    private final Map<OWLClass, List<Bound>> walks = new HashMap<>();
    private Map<OWLClass, Set<OWLClassExpression>> applications;
    private final Map<OWLClass, List<OWLClassExpression>> applicationWalks = new HashMap<>();
    private List<OWLEntity> propertyKeys;
    private int records;

    BoundGraph(OWLOntology root, BoundAxiomIndex index) {
      this.root = root;
      this.index = index;
    }

    void bindProperties(BoundPropertyMemo properties) {
      // The k.LAB name mapping can change independently of an OWL axiom edit.
      var keys = new ArrayList<OWLEntity>(PROPERTIES.size() + 1);
      for (String name : PROPERTIES.values()) {
        var property = properties.property(name);
        keys.add(property == null ? null : property.getOWLEntity());
      }
      var applies = properties.property(NS.APPLIES_TO_PROPERTY);
      keys.add(applies == null ? null : applies.getOWLEntity());
      if (!keys.equals(propertyKeys)) {
        walks.clear();
        applications = null;
        applicationWalks.clear();
        records = 0;
        propertyKeys = keys;
      }
    }

    void remember(OWLClass owner, List<Bound> complete) {
      if (walks.size() < 4096 && records + complete.size() <= 16384) {
        walks.put(owner, complete);
        records += complete.size();
      }
    }
  }

  private List<Bound> computeBounds(OWLClass root, boolean applicabilityOnly, Runnable checkpoint) {
    var previous = propertyMemos.get();
    var previousAxioms = assertedAxioms.get();
    try (var properties = new BoundPropertyMemo(owl)) {
      propertyMemos.set(properties);
      var graph = owl.boundGraph(properties.root, checkpoint, properties::verifyUnchanged);
      assertedAxioms.set(graph.index);
      var result = new ArrayList<Bound>();
      visit(root, false, new HashSet<>(), result, checkpoint);
      // Prove inheritance only for owners that contribute bounds. Enumerating the full
      // hierarchy reclassifies every speculative expression added by semantic search.
      if (owl.hasReasoner()) {
        owl.flushReasoner();
        if (owl.isPrecomputed(InferenceType.CLASS_HIERARCHY)) {
          // Reuse an existing classification; targeted owner discovery is only
          // needed when a new speculative expression has invalidated it.
          for (var parent : owl.getSuperClasses(root, false).getFlattened())
            if (!parent.isOWLThing() && !parent.equals(root))
              visit(parent, true, new HashSet<>(), result, checkpoint);
          for (var equivalent : owl.getEquivalentClasses(root).getEntities())
            if (!equivalent.isOWLThing() && !equivalent.equals(root))
              visit(equivalent, true, new HashSet<>(), result, checkpoint);
        } else {
          // Match the reasoner's import scope: an unsatisfiable root also entails
          // subclasshood of names in unrelated manager ontologies.
          if (applicabilityOnly) result.removeIf(bound -> !bound.applicability());
          var established = new HashSet<>(result);
          var outside = outsideReasonerScope(properties, checkpoint);
          if (outside != null) graph.bindProperties(properties);
          var candidates = new LinkedHashMap<OWLClass, List<Bound>>();
          for (var owner : owl.reasonerClassSignature()) {
            checkpoint.run();
            if (owner.isOWLThing() || owner.equals(root)) continue;
            var edges = graph.index.parents(owner);
            if (edges.isEmpty()) continue;
            boolean mayDelegate = outside != null && !outside.contains(owner);
            // With only named parents the owner cannot introduce its own restriction.
            // Each parent is checked separately, including sources in an equivalence cycle.
            if (mayDelegate && onlyNamedParents(edges, root)) continue;
            List<Bound> inherited = outside == null ? null : graph.walks.get(owner);
            if (inherited == null) {
              var complete = new ArrayList<Bound>();
              visit(owner, true, new HashSet<>(), complete, checkpoint);
              inherited = List.copyOf(complete);
              if (outside != null) graph.remember(owner, inherited);
            }
            // Only owners contributing a requested bound can affect the result.
            if (applicabilityOnly) inherited = inherited.stream().filter(Bound::applicability).toList();
            if (established.containsAll(inherited)) continue;
            if (mayDelegate && coveredByParents(owner, root, inherited, established)) continue;
            candidates.put(owner, inherited);
          }
          addInferredBounds(root, candidates, established, result, outside != null, checkpoint);
        }
      }
      var computed =
          result.stream()
              .filter(bound -> !applicabilityOnly || bound.applicability())
              .distinct()
              .sorted(
                  Comparator.comparing((Bound b) -> b.role().name())
                      .thenComparing(Bound::inherited)
                      .thenComparing(b -> b.filler().toString()))
              .toList();
      properties.verifyUnchanged();
      return computed;
    } finally {
      if (previousAxioms == null) assertedAxioms.remove();
      else assertedAxioms.set(previousAxioms);
      if (previous == null) propertyMemos.remove();
      else propertyMemos.set(previous);
    }
  }

  private void addInferredBounds(OWLClass root, Map<OWLClass, List<Bound>> candidates,
      Set<Bound> established, List<Bound> result, boolean pinned, Runnable checkpoint) {
    var factory = owl.manager.getOWLDataFactory();
    // If root is a subclass of any individual owner, it must be a subclass of their
    // union. A negative DL answer therefore rules out every owner in one operation.
    // A positive answer proves nothing about individual members (including for an
    // unsatisfiable root). Keep every individual proof and its own provenance then.
    if (pinned && candidates.size() >= 8) {
      checkpoint.run();
      var union = factory.getOWLObjectUnionOf(candidates.keySet());
      if (!entails(factory.getOWLSubClassOfAxiom(root, union))) return;
    }
    for (var entry : candidates.entrySet()) {
      checkpoint.run();
      var inherited = entry.getValue();
      if (!established.containsAll(inherited)
          && entails(factory.getOWLSubClassOfAxiom(root, entry.getKey()))) {
        established.addAll(inherited);
        result.addAll(inherited);
      }
    }
  }

  // The asserted walk covers the whole manager. Only delegate across edges known to
  // the flushed backend, under the same change/import fence as the bounds themselves.
  private Set<OWLClass> outsideReasonerScope(BoundPropertyMemo snapshot, Runnable checkpoint) {
    if (!owl.hasPinnedBufferingReasoner()
        || !(snapshot.reasoner instanceof org.semanticweb.HermiT.Reasoner dl)
        || !dl.getPendingChanges().isEmpty()
        || snapshot.root.getOWLOntologyManager() != snapshot.manager) return null;
    var imports = Collections.newSetFromMap(new IdentityHashMap<OWLOntology, Boolean>());
    snapshot.root.importsClosure().forEach(imports::add);
    var outside = new HashSet<OWLClass>();
    for (var ontology : snapshot.ontologies) {
      checkpoint.run();
      if (!imports.contains(ontology)) outside.addAll(ontology.getClassesInSignature());
    }
    return outside;
  }

  // If root <= owner then root <= each asserted named parent. The signature loop
  // tests those parents independently with exactly the same inherited provenance.
  private static boolean onlyNamedParents(List<BoundAxiomIndex.Edge> edges, OWLClass root) {
    for (var edge : edges)
      if (!(edge.parent() instanceof OWLClass parent) || parent.isOWLThing() || parent.equals(root))
        return false;
    return true;
  }

  // Even in a cycle we keep the check at every source of a new restriction. Retain
  // the full walk for compound edges and parents excluded from the signature loop.
  private boolean coveredByParents(
      OWLClass owner, OWLClass root, List<Bound> inherited, Set<Bound> established) {
    var source = owner.getIRI().toString();
    for (var bound : inherited)
      if (source.equals(bound.source()) && !established.contains(bound)) return false;
    for (var edge : assertedAxioms.get().parents(owner)) {
      if (edge.parent() instanceof OWLObjectIntersectionOf) return false;
      if (edge.parent() instanceof OWLClass parent && (parent.isOWLThing() || parent.equals(root)))
        return false;
    }
    return true;
  }

  private void visit(
      OWLClassExpression expression,
      boolean inherited,
      Set<OWLClass> visited,
      List<Bound> result,
      Runnable checkpoint) {
    checkpoint.run();
    visit(expression, inherited, visited, result, "unknown", false, checkpoint);
  }

  private void visit(
      OWLClassExpression expression,
      boolean inherited,
      Set<OWLClass> visited,
      List<Bound> result,
      String source,
      boolean semantic,
      Runnable checkpoint) {
    checkpoint.run();
    if (expression instanceof OWLClass named) {
      if (!visited.add(named)) return;
      source = named.getIRI().toString();
      for (var edge : assertedAxioms.get().parents(named)) {
        var parent = edge.parent();
        visit(
            parent,
            inherited || parent instanceof OWLClass,
            visited,
            result,
            source,
            edge.semantic(),
            checkpoint);
      }
    } else if (expression instanceof OWLObjectIntersectionOf intersection) {
      for (var operand : intersection.getOperands())
        visit(
            operand,
            inherited || operand instanceof OWLClass,
            visited,
            result,
            source,
            semantic,
            checkpoint);
    } else if (expression instanceof OWLQuantifiedRestriction<?> restriction
        && restriction.getFiller() instanceof OWLClassExpression filler) {
      if (!(restriction.getProperty() instanceof OWLObjectPropertyExpression property)) return;
      // Imported vocabularies (e.g. PROV) need not have a k.LAB namespace. Match OWL
      // properties directly, retaining semantic subproperties without resolving unrelated IRIs.
      var properties = new HashSet<OWLObjectPropertyExpression>();
      collectSuperProperties(property, properties, checkpoint);
      for (var entry : PROPERTIES.entrySet())
        if (matchesProperty(properties, entry.getValue()))
          result.add(
              new Bound(
                  entry.getKey(),
                  filler,
                  inherited,
                  false,
                  source,
                  property,
                  expression,
                  semantic && property.equals(semanticProperty(entry.getValue()).getOWLEntity())));
      if (matchesProperty(properties, NS.APPLIES_TO_PROPERTY))
        result.add(
            new Bound(
                SemanticRole.INHERENT,
                filler,
                inherited,
                true,
                source,
                property,
                expression,
                semantic
                    && property.equals(semanticProperty(NS.APPLIES_TO_PROPERTY).getOWLEntity())));
      var inherent = semanticProperty(NS.IS_INHERENT_TO_PROPERTY);
      if (expression instanceof OWLObjectAllValuesFrom
          && inherent != null
          && !matchesProperty(properties, NS.IS_INHERENT_TO_PROPERTY)
          && subPropertyOf(inherent.getOWLEntity().asOWLObjectProperty(), property, checkpoint))
        result.add(
            new Bound(
                SemanticRole.INHERENT,
                filler,
                inherited,
                false,
                source,
                property,
                expression,
                false));
    }
    // A union in the superclass hierarchy does not assert either branch individually.
  }

  static boolean marked(OWLAxiom axiom) {
    return axiom
        .annotations()
        .anyMatch(
            a ->
                a.getProperty().getIRI().equals(UNIVERSAL_BEARER)
                    && a.getValue() instanceof OWLLiteral value
                    && value.isBoolean()
                    && value.parseBoolean());
  }

  private void collectSuperProperties(
      OWLObjectPropertyExpression property, Set<OWLObjectPropertyExpression> properties) {
    collectSuperProperties(property, properties, NO_CHECKPOINT);
  }

  private void collectSuperProperties(
      OWLObjectPropertyExpression property,
      Set<OWLObjectPropertyExpression> properties,
      Runnable checkpoint) {
    var memo = propertyMemos.get();
    if (memo == null) collectSuperPropertiesUncached(owl.manager, property, properties, checkpoint);
    else memo.collect(property, properties, checkpoint);
  }

  private static void collectSuperPropertiesUncached(
      OWLOntologyManager manager,
      OWLObjectPropertyExpression property,
      Set<OWLObjectPropertyExpression> properties,
      Runnable checkpoint) {
    checkpoint.run();
    if (!properties.add(property)) return;
    EntitySearcher.getSuperProperties(property, manager.ontologies())
        .forEach(parent -> collectSuperPropertiesUncached(manager, parent, properties, checkpoint));
  }

  /** Asserted-property scratch space for one bounds computation, never a cross-request proof. */
  static final class BoundPropertyMemo implements AutoCloseable {
    private static final int CAPACITY = 512, MAX_CLOSURE_SIZE = 4096;
    private final OWL owl;
    private final OWLOntologyManager manager;
    private final Object reasoner;
    private final OWLOntology root;
    private final Set<OWLOntology> ontologies = Collections.newSetFromMap(new IdentityHashMap<>());
    private final java.util.concurrent.atomic.AtomicBoolean changed =
        new java.util.concurrent.atomic.AtomicBoolean();
    private final OWLOntologyChangeListener listener = changes -> {
      // OWLAPI also notifies listeners when an idempotent update applies no changes.
      if (!changes.isEmpty()) changed.set(true);
    };
    private final Map<OWLObjectPropertyExpression, Set<OWLObjectPropertyExpression>> values =
        new LinkedHashMap<>(32, .75f, true) {
          @Override
          protected boolean removeEldestEntry(
              Map.Entry<OWLObjectPropertyExpression, Set<OWLObjectPropertyExpression>> entry) {
            return size() > CAPACITY;
          }
        };
    private boolean closed;
    private final Map<String, Optional<Property>> named = new LinkedHashMap<>(16, .75f, true) {
      @Override
      protected boolean removeEldestEntry(Map.Entry<String, Optional<Property>> entry) {
        return size() > CAPACITY;
      }
    };

    BoundPropertyMemo(OWL owl) {
      this.owl = owl;
      this.manager = owl.manager;
      this.reasoner = owl.structuralReasonerIdentity();
      this.root =
          reasoner instanceof org.semanticweb.owlapi.reasoner.OWLReasoner dl
              ? dl.getRootOntology()
              : null;
      manager.addOntologyChangeListener(listener);
      boolean initialized = false;
      try {
        ontologies.addAll(manager.getOntologies());
        initialized = true;
      } finally {
        if (!initialized) manager.removeOntologyChangeListener(listener);
      }
    }

    Property property(String name) {
      if (closed) throw new IllegalStateException("Property memo is closed");
      // These names recur for every restriction visited. Cache missing properties too, within
      // the same verified ontology/reasoner lease as the superproperty closures.
      return named.computeIfAbsent(name, key -> Optional.ofNullable(owl.getProperty(key)))
          .orElse(null);
    }

    void collect(
        OWLObjectPropertyExpression property,
        Set<OWLObjectPropertyExpression> result,
        Runnable checkpoint) {
      checkpoint.run();
      if (closed) throw new IllegalStateException("Property memo is closed");
      var closure = values.get(property);
      if (closure == null) {
        // Complete each key independently: a recursive partial closure can omit an ancestor
        // already present in its caller's visited set, especially in cyclic property graphs.
        var complete = new HashSet<OWLObjectPropertyExpression>();
        collectSuperPropertiesUncached(manager, property, complete, checkpoint);
        closure = Set.copyOf(complete);
        if (closure.size() <= MAX_CLOSURE_SIZE) values.put(property, closure);
      }
      result.addAll(closure);
    }

    void verifyUnchanged() {
      var current = manager.getOntologies();
      var backend = owl.structuralReasonerIdentity();
      var currentRoot =
          backend instanceof org.semanticweb.owlapi.reasoner.OWLReasoner dl
              ? dl.getRootOntology()
              : null;
      if (changed.get()
          || owl.manager != manager
          || backend != reasoner
          || currentRoot != root
          || current.size() != ontologies.size()
          || current.stream().anyMatch(ontology -> !ontologies.contains(ontology)))
        throw new ConcurrentModificationException(
            "Property graph changed during bounds computation");
    }

    @Override
    public void close() {
      if (closed) return;
      try {
        verifyUnchanged();
      } finally {
        manager.removeOntologyChangeListener(listener);
        values.clear();
        named.clear();
        closed = true;
      }
    }
  }

  private boolean matchesProperty(Set<OWLObjectPropertyExpression> properties, String name) {
    var semanticProperty = semanticProperty(name);
    return semanticProperty != null && properties.contains(semanticProperty.getOWLEntity());
  }

  private Property semanticProperty(String name) {
    var memo = propertyMemos.get();
    return memo == null ? owl.getProperty(name) : memo.property(name);
  }

  @Override
  public boolean hasBounds(Concept owner, SemanticRole role) {
    if (role == SemanticRole.INHERENT && owner.is(SemanticType.CONFIGURATION)) return false;
    // Predicate of a substantial uses application bounds, including authored of restrictions.
    if (role == SemanticRole.INHERENT && owner.is(SemanticType.PREDICATE))
      return bounds(owner).stream().anyMatch(b -> b.role() == role);
    return bounds(owner).stream().anyMatch(b -> constrains(b, owner, role));
  }

  private boolean constrains(Bound bound, Concept owner, SemanticRole role) {
    return bound.role() == role
        && (!bound.applicability() || SemanticType.isDependent(owner.getType()));
  }

  @Override
  public boolean applicableTo(Concept concept, Concept target) {
    var candidate = owl.getOWLClass(target.isCollective() ? target.singular() : target);
    return candidate != null
        && bounds(concept, true, NO_CHECKPOINT).stream()
            .allMatch(bound -> specializes(candidate, bound.filler(), new HashSet<>()));
  }

  /** Conservatively prove that every bearer allowed by source is also allowed by target. */
  public boolean attributionApplicabilityEntails(Concept source, Concept target) {
    var sourceBounds = bounds(source, true, NO_CHECKPOINT);
    return bounds(target, true, NO_CHECKPOINT).stream().allMatch(required ->
        sourceBounds.stream().anyMatch(asserted ->
            specializes(asserted.filler(), required.filler(), new HashSet<>())));
  }

  /**
   * Resolve transported names canonically inside the selected OWL actor without exposing raw
   * lookup.
   */
  public boolean configurationApplicableTo(String configurationUrn, String contextUrn) {
    var owner = configurationUrn == null ? null : owl.existingMeaning(configurationUrn);
    var target = contextUrn == null ? null : owl.existingMeaning(contextUrn);
    if (owner == null
        || owner.is(SemanticType.NOTHING)
        || contextUrn != null && (target == null || target.is(SemanticType.NOTHING)))
      throw new IllegalStateException(
          "Configuration application meaning is unavailable in this view");
    return configurationApplicableTo(owner, target);
  }

  /** Complete configuration domain check, retaining inherited and Boolean authored bounds. */
  public boolean configurationApplicableTo(Concept configuration, Concept context) {
    owl.requireAvailableClosure();
    if (configuration == null || !configuration.is(SemanticType.CONFIGURATION))
      throw new IllegalArgumentException(
          "Configuration applicability requires configuration semantics");
    if (context == null) return bounds(configuration, true, NO_CHECKPOINT).isEmpty();
    return applicableTo(configuration, context);
  }

  @Override
  public boolean accepts(Concept owner, SemanticRole role, Concept operand) {
    if (role == SemanticRole.INHERENT && owner.is(SemanticType.CONFIGURATION)) return true;
    var candidate = owl.getOWLClass(operand.isCollective() ? operand.singular() : operand);
    if (candidate == null) return false;
    if (role == SemanticRole.INHERENT && owner.is(SemanticType.PREDICATE)
        && SemanticType.isEnumerableSubstantial(operand.getType())) {
      // Reuse the authored application projection used by clauseCompatibility. In particular,
      // description-derived quality bearers must not constrain the subject being characterized.
      var required = new LinkedHashSet<OWLClassExpression>();
      applicationBounds(owl.getOWLClass(owner), new HashSet<>(), required);
      return required.stream().allMatch(bound -> specializes(candidate, bound, new HashSet<>()));
    }
    return bounds(owner).stream()
        .filter(b -> constrains(b, owner, role))
        .allMatch(b -> specializes(candidate, b.filler(), new HashSet<>()));
  }

  /**
   * Source-clause membership is proved specialization, rather than possible overlap. A predicate
   * applied to a substantial requests classification/characterization of that substantial; its
   * described quality can have a separate bearer (e.g. a configuration).
   */
  public Compatibility clauseCompatibility(Concept owner, SemanticRole role, Concept operand) {
    var candidate = owl.getOWLClass(operand.isCollective() ? operand.singular() : operand);
    if (candidate == null) return Compatibility.UNRESOLVED;
    synchronized (owl) {
      var required = new LinkedHashSet<OWLClassExpression>();
      if (role == SemanticRole.INHERENT
          && owner.is(SemanticType.PREDICATE)
          && SemanticType.isEnumerableSubstantial(operand.getType())) {
        var visited = new HashSet<OWLClass>();
        var root = owl.getOWLClass(owner);
        applicationBounds(root, visited, required);
        if (owl.hasReasoner()) inferredApplicationBounds(root, visited, required);
      } else {
        bounds(owner).stream()
            .filter(b -> constrains(b, owner, role))
            .map(Bound::filler)
            .forEach(required::add);
      }
      var conjunction = new LinkedHashSet<>(required);
      conjunction.add(candidate);
      if (bearerCompatibility(conjunction) == Compatibility.IMPOSSIBLE)
        return Compatibility.IMPOSSIBLE;
      return required.stream().allMatch(bound -> specializes(candidate, bound, new HashSet<>()))
          ? Compatibility.COMPATIBLE
          : Compatibility.UNRESOLVED;
    }
  }

  /**
   * Only a name that contributes an application restriction can add a new test. Asking HermiT
   * for every superclass after each speculative concept forces a global classification. For
   * an unclassified, pinned backend, prove inheritance of just the contributing names instead.
   * Keep the ordinary traversal for other backends and already classified hierarchies.
   */
  private void inferredApplicationBounds(OWLClass root, Set<OWLClass> visited,
      Set<OWLClassExpression> required) {
    owl.flushReasoner();
    if (!owl.isPrecomputed(InferenceType.CLASS_HIERARCHY) && owl.hasPinnedBufferingReasoner()) {
      var previous = propertyMemos.get();
      try (var properties = new BoundPropertyMemo(owl)) {
        propertyMemos.set(properties);
        var outside = outsideReasonerScope(properties, NO_CHECKPOINT);
        if (outside != null) {
          var graph = owl.boundGraph(properties.root, NO_CHECKPOINT, properties::verifyUnchanged);
          graph.bindProperties(properties);
          // A predicate has the same required bounds for every candidate bearer.
          // Reuse the complete walk, never the compatibility decision for a bearer.
          var known = graph.applicationWalks.get(root);
          if (known != null) {
            required.addAll(known);
            properties.verifyUnchanged();
            return;
          }
          if (graph.applications == null) {
            var contributions = applicationContributions(properties, outside);
            properties.verifyUnchanged();
            graph.applications = contributions;
          }
          var candidates = new ArrayList<OWLClass>();
          graph.applications.forEach((owner, bounds) -> {
            if (!visited.contains(owner) && !required.containsAll(bounds)) candidates.add(owner);
          });
          proveApplications(root, graph.applications, candidates, required);
          properties.verifyUnchanged();
          if (graph.applicationWalks.size() < 4096 && graph.records + required.size() <= 16384) {
            graph.applicationWalks.put(root, List.copyOf(required));
            graph.records += required.size();
          }
          return;
        }
      } finally {
        if (previous == null) propertyMemos.remove();
        else propertyMemos.set(previous);
      }
    }
    var necessary = new LinkedHashSet<>(owl.getSuperClasses(root, false).getFlattened());
    necessary.addAll(owl.getEquivalentClasses(root).getEntities());
    for (var parent : necessary)
      if (!parent.isOWLThing() && !parent.isOWLNothing())
        applicationBounds(parent, visited, required);
  }

  // A negative union proof excludes every owner in the batch. A positive proof does
  // not identify an owner. Split positive batches so one inferred restriction cannot
  // force individual DL queries for every unrelated declaration in the worldview.
  private void proveApplications(OWLClass root, Map<OWLClass, Set<OWLClassExpression>> contributions,
      List<OWLClass> owners, Set<OWLClassExpression> required) {
    var factory = owl.manager.getOWLDataFactory();
    if (owners.size() >= 8) {
      if (owners.stream().allMatch(owner -> required.containsAll(contributions.get(owner)))) return;
      var union = factory.getOWLObjectUnionOf(owners);
      if (!entails(factory.getOWLSubClassOfAxiom(root, union))) return;
      int mid = owners.size() / 2;
      proveApplications(root, contributions, owners.subList(0, mid), required);
      proveApplications(root, contributions, owners.subList(mid, owners.size()), required);
      return;
    }
    for (var owner : owners) {
      var bounds = contributions.get(owner);
      if (!required.containsAll(bounds) && entails(factory.getOWLSubClassOfAxiom(root, owner)))
        required.addAll(bounds);
    }
  }

  private Map<OWLClass, Set<OWLClassExpression>> applicationContributions(
      BoundPropertyMemo properties, Set<OWLClass> outside) {
    var visible = new HashSet<>(owl.reasonerClassSignature());
    visible.removeIf(c -> c.isOWLThing() || c.isOWLNothing());
    var result = new LinkedHashMap<OWLClass, Set<OWLClassExpression>>();
    var factory = owl.manager.getOWLDataFactory();
    for (var ontology : properties.ontologies) {
      for (var axiom : ontology.getAxioms(AxiomType.ANNOTATION_ASSERTION)) {
        if (axiom.getProperty().getIRI().equals(AUTHORED_BEARER)
            && axiom.getSubject() instanceof IRI subject && axiom.getValue() instanceof IRI iri) {
          var owner = factory.getOWLClass(subject);
          if (visible.contains(owner))
            result.computeIfAbsent(owner, k -> new LinkedHashSet<>()).add(factory.getOWLClass(iri));
        }
      }
      for (var axiom : ontology.getAxioms(AxiomType.SUBCLASS_OF)) {
        if (axiom.getSubClass() instanceof OWLClass owner && visible.contains(owner)
            && !descriptionBearer(axiom))
          addApplicationEdge(owner, axiom.getSuperClass(), outside, visible, result);
      }
      for (var axiom : ontology.getAxioms(AxiomType.EQUIVALENT_CLASSES)) {
        if (descriptionBearer(axiom)) continue;
        for (var expression : axiom.getClassExpressions())
          if (expression instanceof OWLClass owner && visible.contains(owner))
            for (var other : axiom.getClassExpressionsMinus(owner))
              addApplicationEdge(owner, other, outside, visible, result);
      }
    }
    return result;
  }

  private void addApplicationEdge(OWLClass owner, OWLClassExpression parent,
      Set<OWLClass> outside, Set<OWLClass> visible,
      Map<OWLClass, Set<OWLClassExpression>> result) {
    // For imported edges root <= owner implies root <= each named conjunct. Test their
    // contributions directly. At the imports boundary the asserted walk also sees
    // manager-only axioms, so retain its complete result on the last visible owner.
    if (parent instanceof OWLObjectIntersectionOf intersection) {
      for (var operand : intersection.getOperands())
        addApplicationEdge(owner, operand, outside, visible, result);
    } else if (parent instanceof OWLQuantifiedRestriction<?>
        || parent instanceof OWLClass named && (outside.contains(owner) || !visible.contains(named))) {
      var bounds = new LinkedHashSet<OWLClassExpression>();
      applicationBounds(parent, new HashSet<>(), bounds);
      if (!bounds.isEmpty()) result.computeIfAbsent(owner, k -> new LinkedHashSet<>()).addAll(bounds);
    }
  }

  public static void markAuthoredBearer(OWL owl, Concept owner, Concept bearer, Ontology ontology) {
    var f = owl.manager.getOWLDataFactory();
    owl.manager.addAxiom(
        ontology.getOWLOntology(),
        f.getOWLAnnotationAssertionAxiom(
            f.getOWLAnnotationProperty(AUTHORED_BEARER),
            owl.getOWLClass(owner).getIRI(),
            owl.getOWLClass(bearer).getIRI()));
  }

  private void applicationBounds(
      OWLClassExpression expression, Set<OWLClass> visited, Set<OWLClassExpression> result) {
    if (expression instanceof OWLClass named) {
      if (!visited.add(named)) return;
      for (var ontology : owl.manager.getOntologies()) {
        for (var annotation : ontology.getAnnotationAssertionAxioms(named.getIRI()))
          if (annotation.getProperty().getIRI().equals(AUTHORED_BEARER)
              && annotation.getValue() instanceof IRI iri)
            result.add(owl.manager.getOWLDataFactory().getOWLClass(iri));
        for (var axiom : ontology.getSubClassAxiomsForSubClass(named))
          if (!descriptionBearer(axiom)) applicationBounds(axiom.getSuperClass(), visited, result);
        for (var axiom : ontology.getEquivalentClassesAxioms(named))
          if (!descriptionBearer(axiom))
            for (var equivalent : axiom.getClassExpressionsMinus(named))
              applicationBounds(equivalent, visited, result);
      }
    } else if (expression instanceof OWLObjectIntersectionOf intersection) {
      for (var operand : intersection.getOperands()) applicationBounds(operand, visited, result);
    } else if (expression instanceof OWLQuantifiedRestriction<?> restriction
        && restriction.getFiller() instanceof OWLClassExpression filler
        && restriction.getProperty() instanceof OWLObjectPropertyExpression property) {
      var properties = new HashSet<OWLObjectPropertyExpression>();
      collectSuperProperties(property, properties);
      if (matchesProperty(properties, NS.APPLIES_TO_PROPERTY)
          || matchesProperty(properties, NS.IS_INHERENT_TO_PROPERTY)) result.add(filler);
    }
    // A superclass union does not establish either branch's individual bounds.
  }

  private static boolean descriptionBearer(OWLAxiom axiom) {
    return axiom
        .annotations()
        .anyMatch(
            a ->
                a.getProperty().getIRI().equals(DescriptionBearerSupport.PROVENANCE)
                    && a.getValue() instanceof OWLLiteral literal
                    && literal.getLiteral().equals("derived:description-bearer-intersection"));
  }

  private boolean specializes(
      OWLClassExpression candidate, OWLClassExpression bound, Set<OWLClassExpression> visited) {
    return specializes(candidate, bound, visited, NO_CHECKPOINT);
  }

  private boolean specializes(
      OWLClassExpression candidate,
      OWLClassExpression bound,
      Set<OWLClassExpression> visited,
      Runnable checkpoint) {
    checkpoint.run();
    // Recursive answers depend on the visited set. Only complete, empty-visited
    // searches may read/write this memo (including complete negative answers).
    if (visited.isEmpty() && owl.hasReasoner())
      return owl.cachedSpecialization(candidate, bound,
          () -> specializesUncached(candidate, bound, visited, checkpoint), checkpoint);
    boolean root = visited.isEmpty() && hierarchy != null && hierarchy.usable(owl);
    if (!root) return specializesUncached(candidate, bound, visited, checkpoint);
    return hierarchy.query(() -> {
      var known = hierarchy.root(candidate, bound, checkpoint);
      if (known != null) return known;
      long revision = hierarchy.revision();
      boolean answer = specializesUncached(candidate, bound, visited, checkpoint);
      checkpoint.run();
      hierarchy.remember(candidate, bound, answer, revision);
      return answer;
    }, checkpoint);
  }

  private boolean specializesUncached(
      OWLClassExpression candidate,
      OWLClassExpression bound,
      Set<OWLClassExpression> visited,
      Runnable checkpoint) {
    checkpoint.run();
    if (candidate.equals(bound) || bound.isOWLThing()) return true;
    if (owl.hasReasoner()
        && entails(owl.manager.getOWLDataFactory().getOWLSubClassOfAxiom(candidate, bound)))
      return true;
    // k.IM gives a composed union its own name. OWL.getUnion records the
    // disjunction as a superclass of that name, so entailment in the reverse
    // direction alone cannot prove a native bearer. Only expand actual k.IM
    // union expressions, never arbitrary named classes bounded by a union.
    if (visited.isEmpty() && bound instanceof OWLClass named) {
      var concept = owl.getConceptFor(named);
      if (concept != null && concept.is(SemanticType.UNION)) {
        for (var option : owl.getOperands(concept)) {
          var branch = owl.getOWLClass(option);
          if (branch != null && !named.equals(branch)
              && specializes(candidate, branch, new HashSet<>(Set.of(named)), checkpoint)) return true;
        }
      }
    }
    // During worldview loading, the DL reasoner may not yet exist. Check asserted
    // inheritance without weakening unions or multiple independent restrictions.
    if (bound instanceof OWLObjectUnionOf union)
      return union
          .operands()
          .anyMatch(value -> specializes(candidate, value, new HashSet<>(visited), checkpoint));
    if (bound instanceof OWLObjectIntersectionOf intersection)
      return intersection
          .operands()
          .allMatch(value -> specializes(candidate, value, new HashSet<>(visited), checkpoint));
    if (!visited.add(candidate)) return false;
    if (candidate instanceof OWLClass named && hierarchy != null && hierarchy.usable(owl))
      return hierarchy.parents(named, checkpoint).stream()
          .anyMatch(value -> specializes(value, bound, new HashSet<>(visited), checkpoint));
    if (candidate instanceof OWLClass named && owl.hasReasoner())
      return owl.specializationParents(named).stream()
          .anyMatch(value -> specializes(value, bound, new HashSet<>(visited), checkpoint));
    if (candidate instanceof OWLClass named)
      return java.util.stream.Stream.concat(
              EntitySearcher.getSuperClasses(named, owl.manager.ontologies()),
              EntitySearcher.getEquivalentClasses(named, owl.manager.ontologies()))
          .anyMatch(value -> specializes(value, bound, new HashSet<>(visited), checkpoint));
    if (candidate instanceof OWLObjectIntersectionOf intersection)
      return intersection
          .operands()
          .anyMatch(value -> specializes(value, bound, new HashSet<>(visited), checkpoint));
    if (candidate instanceof OWLObjectUnionOf union)
      return union
          .operands()
          .allMatch(value -> specializes(value, bound, new HashSet<>(visited), checkpoint));
    return false;
  }

  @Override
  public List<SemanticClauseRestriction> clauses(Concept concept) {
    var result = new ArrayList<SemanticClauseRestriction>();
    var projected = new HashSet<String>();
    for (var bound : bounds(concept)) {
      if (concept.is(SemanticType.CONFIGURATION) && bound.role() == SemanticRole.INHERENT) continue;
      if (bound.applicability() && !SemanticType.isDependent(concept.getType())) continue;
      if (!projected.add(
          bound.role()
              + ":"
              + bound.filler()
              + ":"
              + bound.inherited()
              + ":"
              + bound.applicability())) continue;
      var clause =
          new SemanticClauseRestriction(
              bound.role(),
              bound.filler() instanceof OWLClass named ? owl.getConceptFor(named) : null,
              bound.inherited());
      var code = new ArrayList<StyledKimToken>();
      if (bound.applicability()) {
        var token = new StyledKimToken();
        token.setValue("applies to");
        code.add(token);
      } else
        Arrays.stream(SemanticLexicalElement.values())
            .filter(m -> m.role == bound.role())
            .findFirst()
            .ifPresent(m -> code.add(StyledKimToken.create(m)));
      style(bound.filler(), code);
      clause.setCode(code);
      result.add(clause);
    }
    return result;
  }

  private void style(OWLClassExpression expression, List<StyledKimToken> code) {
    if (expression instanceof OWLClass named && owl.getConceptFor(named) != null) {
      code.add(StyledKimToken.create(owl.getConceptFor(named)));
    } else if (expression instanceof OWLNaryBooleanClassExpression group) {
      code.add(StyledKimToken.create("("));
      boolean first = true;
      for (var operand : group.operands().sorted(Comparator.comparing(Object::toString)).toList()) {
        if (!first)
          code.add(
              StyledKimToken.create(
                  expression instanceof OWLObjectUnionOf
                      ? BinarySemanticOperator.UNION
                      : BinarySemanticOperator.INTERSECTION));
        style(operand, code);
        first = false;
      }
      code.add(StyledKimToken.create(")"));
    } else {
      var token = new StyledKimToken();
      token.setValue(expression.toString());
      code.add(token);
    }
  }
}
