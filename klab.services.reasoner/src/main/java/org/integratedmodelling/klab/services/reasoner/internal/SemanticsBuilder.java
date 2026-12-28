package org.integratedmodelling.klab.services.reasoner.internal;

import org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard;
import java.util.*;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.data.mediation.Currency;
import org.integratedmodelling.klab.api.data.mediation.NumericRange;
import org.integratedmodelling.klab.api.data.mediation.Unit;
import org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException;
import org.integratedmodelling.klab.api.exceptions.KlabInternalErrorException;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.knowledge.*;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.lang.Annotation;
import org.integratedmodelling.klab.api.lang.AnnotationCollector;
import org.integratedmodelling.klab.api.lang.LogicalConnector;
import org.integratedmodelling.klab.api.lang.UnarySemanticOperator;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.lang.kim.KimConcept;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.services.reasoner.ReasonerService;

/**
 * Actual builder of concepts and observables. Uses the syntactic form for any transformations,
 * leaving the URN computation and everything else having to do with syntax in there and only
 * bridging to the ontology manager. Efficient if caching is implemented in both services and
 * clients.
 */
public class SemanticsBuilder implements Observable.Builder, AutoCloseable {
  private CandidatePublicationCoordinator<Worldview, SemanticEnvironment>.Lease readLease;
  private SemanticEnvironment readEnvironment;
  private volatile boolean completed;
  private static final java.lang.ref.Cleaner LEASE_CLEANER = java.lang.ref.Cleaner.create();
  private java.lang.ref.Cleaner.Cleanable abandonedLease;

  private static SemanticsBuilder pin(ReasonerService root,
      java.util.function.Function<ReasonerService, SemanticsBuilder> create) {
    var lease = root.candidateRuntime().lease();
    try {
      var environment = lease.state();
      synchronized (environment) {
        var builder = create.apply(environment.actor());
        builder.readLease = lease; builder.readEnvironment = environment;
        builder.abandonedLease = LEASE_CLEANER.register(builder, lease::close);
        return builder;
      }
    } catch (RuntimeException | Error failure) { lease.close(); throw failure; }
  }

  private KimConceptImpl syntax;
  private KimConceptImpl observerSyntax;
  private ReasonerService reasoner;
  private ResourcesService resourcesService;
  private Unit unit;
  private Currency currency;
  private NumericRange numericRange;
  private String statedName;
  private boolean optional;
  private boolean generic;
  private Object defaultValue;
  private Object value;
  private boolean projectedSubjective;

  public SemanticsBuilder withInlineValue(Object value) {
    this.value = value;
    return this;
  }

  private boolean subjective(Object value) {
    return org.integratedmodelling.klab.api.lang.kim.ExpressionStatus.isSubjective(value, leaf -> {
      var resolved = leaf.getName() == null ? null : reasoner.resolveConcept(leaf.getName());
      return resolved == null
          ? org.integratedmodelling.klab.api.lang.kim.ExpressionStatus.declarationTypes(leaf)
          : resolved.getType();
    });
  }
  private List<Annotation> annotations = new ArrayList<>();
  private Collection<Notification> notifications = new ArrayList<>();

  private KimConcept conceptSyntax(String definition) {
    var cache = reasoner.conceptSyntaxCache();
    return cache == null ? resourcesService.declareConcept(definition)
        : cache.get(resourcesService, definition);
  }

  public static SemanticsBuilder create(KimConcept concept, ReasonerService reasoner, Scope scope) {
    if (reasoner.candidateRuntime() != null && !reasoner.isSemanticExecution())
      return pin(reasoner, actor -> create(concept, actor, actor.serviceScope()));
    var ret = new SemanticsBuilder();
    ret.reasoner = reasoner;
    ret.resourcesService = scope.getService(ResourcesService.class);
    if (concept instanceof KimConceptImpl kimConcept) {
      // Isolate mutable builder state from Resources caches and other builders.
      ret.syntax = (KimConceptImpl) kimConcept.removeComponents();
      return ret;
    }
    throw new KlabInternalErrorException("Unexpected concept syntax implementation");
  }

  public static SemanticsBuilder create(Concept concept, ReasonerService reasoner, Scope scope) {
    if (reasoner.candidateRuntime() != null && !reasoner.isSemanticExecution())
      return pin(reasoner, actor -> create(concept, actor, actor.serviceScope()));
    var ret = new SemanticsBuilder();
    ret.reasoner = reasoner;
    ret.resourcesService = scope.getService(ResourcesService.class);
    var syntax = ret.conceptSyntax(concept.getUrn());
    ret.projectedSubjective = concept.is(SemanticType.SUBJECTIVE) && !ret.subjective(syntax);
    if (syntax instanceof KimConceptImpl kimConcept) {
      // Isolate mutable builder state from Resources caches and other builders.
      ret.syntax = (KimConceptImpl) kimConcept.removeComponents();
      return ret;
    }
    throw new KlabInternalErrorException("Unexpected concept syntax implementation");
  }

  public static SemanticsBuilder create(
      Observable observable, ReasonerService reasoner, Scope scope) {
    if (reasoner.candidateRuntime() != null && !reasoner.isSemanticExecution())
      return pin(reasoner, actor -> create(observable, actor, actor.serviceScope()));
    var ret = new SemanticsBuilder();
    ret.reasoner = reasoner;
    ret.resourcesService = scope.getService(ResourcesService.class);
    var syntax =
        ret.conceptSyntax(observable.getValueExpression() == null ? observable.getSemantics().getUrn()
            : observable.getValueExpression().declaration());
    if (observable.getValueExpression() != null
        && !observable.getValueExpression().equals(
            org.integratedmodelling.klab.api.knowledge.ValueExpression.project(syntax).expression()))
      throw new KlabValidationException("Resources did not preserve the observable's value operators");
    ret.defaultValue = observable.getDefaultValue();
    ret.value = observable.getValue();
    ret.projectedSubjective = observable.is(SemanticType.SUBJECTIVE)
        && !ret.subjective(syntax) && !ret.subjective(ret.defaultValue) && !ret.subjective(ret.value);
    if (syntax instanceof KimConceptImpl kimConcept) {
      // Isolate mutable builder state from Resources caches and other builders.
      ret.syntax = (KimConceptImpl) kimConcept.removeComponents();
      if(observable.getObserverSemantics()!=null)
        ret.observerSyntax=(KimConceptImpl)ret.conceptSyntax(observable.getObserverSemantics().getUrn());
      ret.unit = observable.getUnit();
      ret.currency = observable.getCurrency();
      ret.statedName = observable.getStatedName();
      ret.optional = observable.isOptional();
      ret.generic = observable.isGeneric();
      ret.numericRange = observable.getRange();
      ret.annotations = AnnotationCollector.merge(observable.getAnnotations());
      return ret;
    }
    throw new KlabInternalErrorException("Unexpected concept syntax implementation");
  }

  @Override
  public Observable.Builder of(Concept inherent) {
    syntax.setInherent(conceptSyntax(inherent.getUrn()));
    syntax.resetDefinition();
    return this;
  }

  /** An ordinary named head with an explicit bearer is registered under its syntax URN. */
  public boolean canBuildResolutionHead(Set<String> candidateUrns) {
    if (syntax.getName() == null || syntax.isCollective() || syntax.getSemanticModifier() != null
        || syntax.getInherent() == null || syntax.getModifiers().size() != 1
        || !syntax.getTraits().isEmpty() || !syntax.getRoles().isEmpty()
        || !syntax.getValueOperators().isEmpty() || !syntax.getOperands().isEmpty()
        || syntax.getPortionIdentity() != null || syntax.getWholeIdentity() != null)
      return true; // Complex builders retain the full semantic path.
    return candidateUrns.contains(syntax.getUrn());
  }

  @Override
  public Observable.Builder with(Concept compresent) {
    syntax.setCompresent(conceptSyntax(compresent.getUrn()));
    syntax.resetDefinition();
    return this;
  }

  @Override
  public Observable.Builder withGoal(Concept goal) {
    syntax.setGoal(conceptSyntax(goal.getUrn()));
    syntax.resetDefinition();
    return this;
  }

  @Override
  public Observable.Builder withCausant(Concept causant) {
    syntax.setCausant(conceptSyntax(causant.getUrn()));
    syntax.resetDefinition();
    return this;
  }

  @Override
  public Observable.Builder withCaused(Concept caused) {
    syntax.setCaused(conceptSyntax(caused.getUrn()));
    syntax.resetDefinition();
    return this;
  }

  @Override
  public Observable.Builder withRole(Concept role) {
    syntax.getRoles().add(conceptSyntax(role.getUrn()));
    syntax.resetDefinition();
    return this;
  }

  @Override
  public Observable.Builder as(UnarySemanticOperator type, Concept... participants)
      throws KlabValidationException {
    // Consume the whole expression, including its predicates, roles, modifiers and arity.
    // Setting a modifier on that same node moves operand qualifiers onto the result:
    // count of (each Terrestrial Region) would become Terrestrial (count of Region).
    // The same wrapper also preserves nested operators, including rates in ratio operands.
    var operand = syntax;
    syntax = new KimConceptImpl();
    syntax.setObservable(operand);
    syntax.setArgumentType(EnumSet.copyOf(operand.getType()));
    var transformed = type.getApplicableType(operand.getType());
    syntax.setType(transformed == null ? EnumSet.copyOf(operand.getType()) : transformed);
    if (transformed == null) syntax.setCollective(operand.isCollective());
    syntax.setSemanticModifier(type);
    if (type == UnarySemanticOperator.CHANGED && participants != null && participants.length > 0) {
      if (participants.length != 2 || participants[0] == null || participants[1] == null)
        throw new KlabValidationException("changed requires both from and to endpoints");
      syntax.setChangedFrom(conceptSyntax(participants[0].getUrn()));
      syntax.setChangedTo(conceptSyntax(participants[1].getUrn()));
    } else if (participants != null && participants.length > 0) {
      syntax.setComparisonConcept(conceptSyntax(participants[0].getUrn()));
    }
    syntax.resetDefinition();
    return this;
  }

  @Override
  public Observable.Builder withTrait(Concept... concepts) {
    return withTrait(Arrays.asList(concepts));
  }

  @Override
  public Observable.Builder withTrait(Collection<Concept> concepts) {
    syntax.addTraits(
        concepts.stream().map(c -> conceptSyntax(c.getUrn())).toList(),
        (added, original) -> {
          var baseTraitAdded = reasoner.lexicalRoot(reasoner.resolveConcept(added.getUrn()));
          var baseTraitOriginal = reasoner.lexicalRoot(reasoner.resolveConcept(original.getUrn()));
          // An unresolved root is not evidence that two traits belong to the same family.
          // Keep both occurrences so buildConcept can warn about the missing root without losing constraints.
          return added.getUrn().equals(original.getUrn())
              || (baseTraitAdded != null && baseTraitAdded.equals(baseTraitOriginal));
        });

    return this;
  }

  @Override
  public Observable.Builder without(Collection<Concept> concepts) {
    return without(concepts.toArray(new Concept[0]));
  }

  @Override
  public Observable.Builder without(Concept... concepts) {
    for (var concept : concepts) {
      syntax.remove(conceptSyntax(concept.getUrn()));
    }
    return this;
  }

  @Override
  public Observable.Builder withCooccurrent(Concept cooccurrent) {
    syntax.setCooccurrent(conceptSyntax(cooccurrent.getUrn()));
    syntax.resetDefinition();
    return this;
  }

  @Override
  public Observable.Builder withAdjacent(Concept adjacent) {
    syntax.setAdjacent(conceptSyntax(adjacent.getUrn()));
    syntax.resetDefinition();
    return this;
  }

  @Override
  public Observable.Builder withoutAny(Collection<Concept> concepts) {
    // TODO
    return this;
  }

  @Override
  public Observable.Builder withoutAny(SemanticType... type) {
    // TODO
    return this;
  }

  @Override
  public Observable.Builder withoutAny(Concept... concepts) {
    // TODO
    return this;
  }

  @Override
  public Observable.Builder withUnit(Unit unit) {
    this.unit = unit;
    return this;
  }

  @Override
  public Observable.Builder withCurrency(Currency currency) {
    this.currency = currency;
    return this;
  }

  @Override
  public Observable.Builder withValueOperator(ValueOperator operator, Object valueOperand) {
    syntax.getValueOperators().add(Pair.of(operator, valueOperand));
    syntax.resetDefinition();
    return this;
  }

  @Override
  public Collection<Concept> removed(Semantics result) {
    // TODO
    return List.of();
  }

  @Override
  public Observable.Builder linking(Concept source, Concept target) {
    if (source == null
        || target == null
        || !source.is(SemanticType.COUNTABLE)
        || !target.is(SemanticType.COUNTABLE))
      throw new KlabValidationException("linking requires two substantial endpoints");
    syntax.setRelationshipSource(conceptSyntax(source.getUrn()));
    syntax.setRelationshipTarget(conceptSyntax(target.getUrn()));
    syntax.resetDefinition();
    return this;
  }

  @Override
  public Observable.Builder named(String name) {
    this.statedName = name;
    return this;
  }

  @Override
  public Observable.Builder withoutValueOperators() {
    this.syntax = this.syntax.mapSyntax(node -> node.getValueOperators().clear());
    return this;
  }

  @Override
  public Observable.Builder optional(boolean optional) {
    this.optional = optional;
    return this;
  }

  @Override
  public Observable.Builder generic(boolean generic) {
    this.generic = generic;
    return this;
  }

  @Override
  public Observable.Builder without(SemanticRole... roles) {
    this.syntax = (KimConceptImpl) this.syntax.removeComponents(roles);
    return this;
  }

  @Override
  public Observable.Builder withTemporalInherent(Concept concept) {
    // TODO check
    //    this.syntax.setCooccurrent(conceptSyntax(concept.getUrn()));
    return this;
  }

  @Override
  public Observable.Builder named(String name, String referenceName) {
    this.statedName = name;
    return this;
  }

  @Override
  public Observable.Builder withUnit(String unit) {
    if (unit == null) return withUnit((Unit) null);
    if (unit.isBlank()) throw new KlabValidationException("Invalid empty unit definition");
    return withUnit(org.integratedmodelling.klab.configuration.ServiceConfiguration.INSTANCE
        .getService(org.integratedmodelling.klab.api.services.UnitService.class).getUnit(unit.trim()));
  }

  @Override
  public Observable.Builder withCurrency(String currency) {
    return withCurrency(currency==null ? null : new org.integratedmodelling.klab.api.data.mediation.impl.CurrencyImpl(currency));
  }

  @Override
  public Observable.Builder withDefaultValue(Object defaultValue) {
    this.defaultValue = defaultValue;
    return this;
  }

  @Override
  public Observable.Builder withResolutionException(
      Observable.ResolutionDirective resolutionDirective) {
    return this;
  }

  @Override
  public Observable.Builder withRange(NumericRange range) {
    this.numericRange = range;
    return this;
  }

  @Override
  public Observable.Builder withObserverSemantics(Concept observerSemantics) {
    this.observerSyntax = observerSemantics==null ? null :
        (KimConceptImpl) conceptSyntax(observerSemantics.getUrn());
    return this;
  }

  @Override
  public Observable.Builder collective(boolean collective) {
    if (syntax.isCollective() != collective) {
      syntax.setCollective(collective);
    }
    syntax.resetDefinition();
    return this;
  }

  @Override
  public Observable.Builder withAnnotation(Annotation annotation) {
    annotations = AnnotationCollector.merge(annotations, List.of(annotation));
    return this;
  }

  @Override
  public Collection<Notification> getNotifications() {
    return notifications;
  }

  // TODO use a cache
  /** Retain ordered partial-quantity operands while replaying parsed syntax. */
  public SemanticsBuilder quantitativeWithin(KimConcept portion, KimConcept whole) {
    syntax.setPortionIdentity(portion);
    syntax.setWholeIdentity(whole);
    syntax.resetDefinition();
    return this;
  }

  /**
   * Install only the axioms the ordinary builder will write for this narrow shape. The authority
   * replays every builder after all such writes, so one flush sees the completed conjunctions.
   * Keep the path free of DL calls, including expression-status projection in resolveConcept.
   */
  public boolean predeclareAttribution() {
    if (completed || readEnvironment != null || !reasoner.isSemanticExecution()
        || reasoner.candidateRuntime() != null || reasoner.semanticContentFingerprint() != null
        || observerSyntax != null || defaultValue != null || value != null
        || syntax.getUrn() == null || !syntax.getUrn().contains(" ")
        || !bareName(syntax) || syntax.getTraits().isEmpty() || !syntax.getRoles().isEmpty())
      return false;
    var owl = reasoner.owl();
    var head = owl.existingMeaning(syntax.getName());
    if (head == null || !head.is(SemanticType.SUBJECT) || head.is(SemanticType.NOTHING)
        || !head.getUrn().equals(syntax.getName())) return false;

    var traits = new ArrayList<Concept>();
    var families = new HashSet<Concept>();
    for (var term : syntax.getTraits()) {
      if (!bareName(term) || !term.getTraits().isEmpty() || !term.getRoles().isEmpty()
          || !term.getName().equals(term.getUrn())) return false;
      var trait = owl.existingMeaning(term.getName());
      if (trait == null || !term.getName().equals(trait.getUrn())
          || trait.is(SemanticType.NOTHING) || trait.is(SemanticType.AUTHORITY_IDENTITY)
          || trait.is(SemanticType.ROLE) || trait.getMetadata().get(CoreOntology.NS.IS_NEGATION_OF) != null
          || !(trait.is(SemanticType.ATTRIBUTE) || trait.is(SemanticType.REALM)
              || trait.is(SemanticType.IDENTITY))) return false;
      var family = reasoner.lexicalRoot(trait);
      if (family == null || !families.add(family)) return false;
      traits.add(trait);
    }

    // One filler per family means addTrait writes exactly the same existential restrictions
    // as the grouped call in buildConcept. No conflicts or applicability checks run here.
    var ontology = owl.getOntology(head.getNamespace());
    var joint = (ConceptImpl) owl.makeSubclass(head, syntax.getUrn());
    owl.recordAssertedPredicates(joint, traits);
    for (var trait : traits) owl.addTrait(joint, trait, ontology);
    owl.setDisplayLabel(joint,
        org.integratedmodelling.common.knowledge.SemanticLabels.describe(syntax, owl::existingMeaning, false));
    owl.setConceptUrn(joint, syntax.getUrn());
    return true;
  }

  private static boolean bareName(KimConcept node) {
    return node.getName() != null && Urn.isAtomicConcept(node.getName())
        && node.getObservable() == null && !node.isCollective() && !node.isNegated()
        && !node.isPattern() && node.getPatternVariables().isEmpty()
        && node.getAuthority() == null && node.getAuthorityTerm() == null
        && node.getSemanticModifier() == null && node.getComparisonConcept() == null
        && node.getChangedFrom() == null && node.getChangedTo() == null
        && node.getPortionIdentity() == null && node.getWholeIdentity() == null
        && node.getAbout().isEmpty() && node.getModifiers().isEmpty()
        && (node.getExpressionType() == null || node.getExpressionType() == KimConcept.Expression.SINGLETON)
        && node.getOperands().isEmpty() && node.getValueOperators().isEmpty()
        && !node.is(SemanticType.ANY) && !node.is(SemanticType.ALL) && !node.is(SemanticType.NONE);
  }

  private Concept buildConcept(KimConcept kimConcept) {

    if (kimConcept == null) {
      return null;
    }

    // Collectivity is an observation property. Materializing a second OWL subclass
    // for a qualified member loses entailment against its singular application
    // bound. Keep the public collective projection, including its qualified URN.
    if (kimConcept.isCollective() && kimConcept.getSemanticModifier() == null
        && (kimConcept.is(SemanticType.SUBJECT) || kimConcept.is(SemanticType.AGENT))
        && (!kimConcept.getTraits().isEmpty() || !kimConcept.getRoles().isEmpty()
            || kimConcept.getObservable() != null || !kimConcept.getModifiers().isEmpty())) {
      return buildConcept(memberSyntax(kimConcept)).collective();
    }

    String definition = kimConcept.getSemanticModifier() == UnarySemanticOperator.RATE
            || kimConcept.getSemanticModifier() == UnarySemanticOperator.RATIO
            || kimConcept.getSemanticModifier() == UnarySemanticOperator.CHANGED
        ? reasoner.owl().canonicalOperatorDefinition(kimConcept) : kimConcept.getUrn();

    var ret =
        (ConceptImpl)
            (kimConcept.getName() != null
                ? reasoner.resolveConcept(kimConcept.getName())
                : buildConcept(kimConcept.getObservable()));
    var resolvedConcept = ret;
    boolean linking =
        kimConcept.getRelationshipSource() != null || kimConcept.getRelationshipTarget() != null;
    if (linking
        && (!ret.is(SemanticType.RELATIONSHIP)
            || kimConcept.getRelationshipSource() == null
            || kimConcept.getRelationshipTarget() == null))
      throw new KlabValidationException(
          "linking ... to ... requires a relationship or bond and both endpoints");

    if (ret.is(SemanticType.NOTHING)) {
      return ret;
    }

    // A denied lexical reference (including a named denial alias) may carry the
    // negation flag without a NOT operator. Do not recover its positive base by accident.
    if (kimConcept.isNegated()
        && kimConcept.getSemanticModifier() != UnarySemanticOperator.NOT
        && ret.getMetadata().get(CoreOntology.NS.IS_NEGATION_OF) == null)
      ret = (ConceptImpl) reasoner.owl().makeNegation(ret);

    // transform with the unary op if any
    if (kimConcept.getSemanticModifier() != null) {

      // TODO all these must make the concept NOTHING on error
      ret =
          (ConceptImpl)
              switch (kimConcept.getSemanticModifier()) {
                case NOT -> reasoner.owl().makeNegation(ret);
                case PRESENCE -> reasoner.owl().makePresence(ret);
                case PROPORTION ->
                    reasoner
                        .owl()
                        .makeProportion(
                            ret, buildConcept(kimConcept.getComparisonConcept()), false);
                case PERCENTAGE ->
                    reasoner
                        .owl()
                        .makeProportion(ret, buildConcept(kimConcept.getComparisonConcept()), true);
                case RATIO ->
                    reasoner.owl().makeRatio(ret, buildConcept(kimConcept.getComparisonConcept()));
                case DISTANCE -> reasoner.owl().makeDistance(ret);
                case PROBABILITY -> reasoner.owl().makeProbability(ret);
                case UNCERTAINTY -> reasoner.owl().makeUncertainty(ret);
                case COUNT -> reasoner.owl().makeCount(ret);
                case VALUE ->
                    reasoner
                        .owl()
                        .makeValue(ret, buildConcept(kimConcept.getComparisonConcept()), false);
                case MONETARY_VALUE ->
                    reasoner
                        .owl()
                        .makeValue(ret, buildConcept(kimConcept.getComparisonConcept()), true);
                case OCCURRENCE -> reasoner.owl().makeOccurrence(ret);
                case CHANGE -> reasoner.owl().makeChange(ret);
                case CHANGED -> reasoner.owl().makeChanged(ret,
                    buildConcept(kimConcept.getChangedFrom()), buildConcept(kimConcept.getChangedTo()));
                case RATE -> reasoner.owl().makeRate(ret);
                case MAGNITUDE -> reasoner.owl().makeMagnitude(ret);
                case LEVEL -> reasoner.owl().makeLevel(ret);
                case TYPE -> reasoner.owl().makeType(ret);
              };

      if (ret.is(SemanticType.NOTHING)) {
        return ret;
      }
    }

    // Restrict with traits, roles and semantic modifiers.
    var modifiers = kimConcept.getModifiers();
    var traits = kimConcept.getTraits();
    var roles = kimConcept.getRoles();
    var ontology = reasoner.owl().getOntology(ret.getNamespace());

    org.integratedmodelling.klab.services.reasoner.owl.QuantitativeContainmentSupport.validate(
        reasoner.owl(), ret, kimConcept, this::buildConcept);

    var attributes = new ArrayList<Concept>();
    var realms = new ArrayList<Concept>();
    var identities = new ArrayList<Concept>();
    var acceptedRoles = new ArrayList<Concept>();
    var appliedPredicates = new ArrayList<Concept>();

    if ((modifiers.size() + traits.size()) + roles.size() > 0
        || kimConcept.getPortionIdentity() != null || kimConcept.getWholeIdentity() != null) {

      var parent = ret;
      ret = (ConceptImpl) reasoner.owl().makeSubclass(ret, definition);

      org.integratedmodelling.klab.services.reasoner.owl.QuantitativeContainmentSupport.apply(
          reasoner.owl(), ret, kimConcept, this::buildConcept);
      Set<Concept> baseTraits = new HashSet<>();
      // add traits and the proper axioms for each (move restrictions to OWL, handle the base trait)
      for (var trait : Utils.Collections.join(roles, traits)) {

        var traitConcept = buildConcept(trait);

        if (traitConcept.is(SemanticType.NOTHING)) {
          ret.error("predicate " + traitConcept.getUrn() + " is inconsistent");
          continue;
        }
        appliedPredicates.add(traitConcept);

        var baseTrait = reasoner.lexicalRoot(traitConcept);
        if (baseTrait == null) {
          String message = "Predicate " + trait.getUrn()
              + " has no identifiable lexical root; the predicate is retained, but its trait family cannot be checked";
          if (ret.getNotifications().stream().noneMatch(n ->
              n.getLevel() == Notification.Level.Warning && message.equals(n.getMessage())))
            ret.getNotifications().add(Notification.warning(message));
        } else if (!baseTraits.add(baseTrait)) {
          ret.error(
              "cannot add predicate "
                  + trait.getUrn()
                  + " in expression "
                  + kimConcept.getUrn()
                  + " as it adopts more than one predicates of type "
                  + baseTrait.getUrn());
          continue;
        }

        if (traitConcept.is(SemanticType.IDENTITY)) {
          identities.add(traitConcept);
        } else if (traitConcept.is(SemanticType.REALM)) {
          realms.add(traitConcept);
        } else if (traitConcept.is(SemanticType.ATTRIBUTE)) {
          attributes.add(traitConcept);
        } else if (traitConcept.is(SemanticType.ROLE)) {
          acceptedRoles.add(traitConcept);
        }
      }

      // Each accepted lexical predicate is explicitly attributed at this expression node.
      reasoner.owl().recordAssertedPredicates(ret, Utils.Collections.join(attributes, realms, identities));
      if (!identities.isEmpty()) {
        reasoner
            .owl()
            .restrict(
                ret,
                reasoner.owl().getProperty(CoreOntology.NS.HAS_IDENTITY_PROPERTY),
                LogicalConnector.UNION,
                identities,
                ontology);
      }
      if (!realms.isEmpty()) {
        reasoner
            .owl()
            .restrict(
                ret,
                reasoner.owl().getProperty(CoreOntology.NS.HAS_REALM_PROPERTY),
                LogicalConnector.UNION,
                realms,
                ontology);
      }
      if (!attributes.isEmpty()) {
        reasoner
            .owl()
            .restrict(
                ret,
                reasoner.owl().getProperty(CoreOntology.NS.HAS_ATTRIBUTE_PROPERTY),
                LogicalConnector.UNION,
                attributes,
                ontology);
      }
      // Distinct lexical families qualify the same subject conjunctively. One existential
      // over a union would only require one of the roles. A compound authored role retains
      // its own meaning as the filler of its single existential.
      for (var role : acceptedRoles) {
        reasoner
            .owl()
            .restrictSome(
                ret,
                reasoner.owl().getProperty(CoreOntology.NS.HAS_ROLE_PROPERTY),
                role,
                ontology);
      }

      // restrict with modifiers
      for (var modifier : modifiers) {

        // validate with parent class first!
        var modifying = buildConcept(modifier.getSecond());
        if (modifier.getFirst() == SemanticRole.INHERENT && parent.is(SemanticType.CONFIGURATION)) {
          if (modifying == null || modifying.is(SemanticType.NOTHING))
            throw new KlabValidationException("Unresolved configuration emergence ingredient");
          if (!modifying.is(SemanticType.OBSERVABLE) && !modifying.is(SemanticType.CONFIGURATION)
              && !modifying.is(SemanticType.EXTENT)
              && java.util.Collections.disjoint(modifying.getType(),SemanticType.BASE_OBSERVABLE_TYPES))
            throw new KlabValidationException("Configuration emergence requires an observable ingredient");
          // Head-kind-dependent 'of' never creates native inherency for configurations.
          reasoner.owl().restrictSome(ret, reasoner.owl().getProperty("odo:emergesFrom"), modifying, ontology);
          continue;
        }
        var inherited =
            switch (modifier.getFirst()) {
              // A generated quality subclass has not yet been classified. Validate
              // its bearer against the established parent, before adding 'of'.
              case INHERENT -> reasoner.inherent(parent.is(SemanticType.QUALITY) ? parent : ret);
              case ADJACENT -> reasoner.adjacent(ret);
              case CAUSED -> reasoner.caused(ret);
              case CAUSANT -> reasoner.causant(ret);
              case COMPRESENT -> reasoner.compresent(ret);
              case GOAL -> reasoner.goal(ret);
              case COOCCURRENT -> reasoner.cooccurrent(ret);
              case RELATIONSHIP_SOURCE -> reasoner.relationshipSource(ret);
              case RELATIONSHIP_TARGET -> reasoner.relationshipTarget(ret);
              default ->
                  throw new KlabInternalErrorException("Unexpected modifier in semantic builder");
            };

        // Restrictions constrain the member type. Public semantic projections preserve
        // collective inherence, so normalize both sides for this type comparison.
        if (modifying == null || modifying.is(SemanticType.NOTHING))
          throw new KlabValidationException("Unresolved semantic modifier " + modifier.getFirst());
        if (modifier.getFirst() == SemanticRole.INHERENT
            && SemanticType.isDependent(parent.getType())
            && !new org.integratedmodelling.klab.services.reasoner.owl.OWLSemanticClauseSupport(
                    reasoner.owl())
                .applicableTo(parent, modifying))
          throw new KlabValidationException(
              "The inherent is outside the dependent's applies to domain");
        boolean relationshipEndpoint =
            modifier.getFirst() == SemanticRole.RELATIONSHIP_SOURCE
                || modifier.getFirst() == SemanticRole.RELATIONSHIP_TARGET;
        if (relationshipEndpoint
            && (!modifying.is(SemanticType.COUNTABLE)
                || !new org.integratedmodelling.klab.services.reasoner.owl.OWLSemanticClauseSupport(
                        reasoner.owl())
                    .accepts(resolvedConcept, modifier.getFirst(), modifying)))
          throw new KlabValidationException(
              "linking endpoints must specialize all inherited links fillers");
        if (!relationshipEndpoint
            && inherited != null
            && !reasoner.is(modifying.singular(), inherited.singular())) {
          ret.error(
              "cannot set concept "
                  + modifying.getUrn()
                  + " in role "
                  + modifier.getFirst().name()
                  + " within "
                  + kimConcept.getUrn()
                  + " because it is incompatible with inherited "
                  + inherited.getUrn()
                  + " in the same role");
          continue;
        } else if (modifying.is(SemanticType.NOTHING)) {
          ret.error("definition is inconsistent because of modifier " + modifying.getUrn());
          continue;
        }

        reasoner
            .owl()
            .restrictSome(
                ret,
                reasoner
                    .owl()
                    .getProperty(
                        switch (modifier.getFirst()) {
                          case INHERENT -> CoreOntology.NS.IS_INHERENT_TO_PROPERTY;
                          case ADJACENT -> CoreOntology.NS.IS_ADJACENT_TO_PROPERTY;
                          case CAUSED -> CoreOntology.NS.HAS_CAUSED_PROPERTY;
                          case CAUSANT -> CoreOntology.NS.HAS_CAUSANT_PROPERTY;
                          case COMPRESENT -> CoreOntology.NS.HAS_COMPRESENT_PROPERTY;
                          case GOAL -> CoreOntology.NS.HAS_PURPOSE_PROPERTY;
                          case COOCCURRENT -> CoreOntology.NS.OCCURS_DURING_PROPERTY;
                          case RELATIONSHIP_SOURCE -> CoreOntology.NS.IMPLIES_SOURCE_PROPERTY;
                          case RELATIONSHIP_TARGET -> CoreOntology.NS.IMPLIES_DESTINATION_PROPERTY;
                          default ->
                              throw new KlabInternalErrorException(
                                  "Unexpected modifier in semantic builder");
                        }),
                modifying,
                ontology);
        if (modifier.getFirst() == SemanticRole.INHERENT)
          org.integratedmodelling.klab.services.reasoner.owl.OWLSemanticClauseSupport.markUniversalBearer(
              reasoner.owl(), ret, reasoner.owl().getProperty(CoreOntology.NS.IS_INHERENT_TO_PROPERTY),
              modifying, ontology);
      }

      ret.setDescriptionType(Contextualization.forSemantics(kimConcept));

      reasoner.owl().finalizeConcept(ret);
    }

    var applicability =
        new org.integratedmodelling.klab.services.reasoner.owl.OWLSemanticClauseSupport(
            reasoner.owl());
    appliedPredicates.addAll(reasoner.traits(ret));
    appliedPredicates.addAll(reasoner.roles(ret));
    for (var predicate : appliedPredicates) {
      if (!applicability.applicableTo(predicate, ret)) {
        // Semantic identities only: retain the actual failed combination even when exception
        // messages are redacted by the transport/logging boundary.
        org.integratedmodelling.common.logging.Logging.INSTANCE.warn(
            "Predicate applicability rejected: predicate="+predicate.getUrn()+"; target="+ret.getUrn());
        throw new KlabValidationException(
            "Predicate "
                + predicate.getUrn()
                + " cannot qualify "
                + ret.getUrn()
                + ": outside its applies to domain");
      }
    }
    if (SemanticType.isDependent(ret.getType())) {
      var inherent = reasoner.inherent(ret);
      if (inherent != null && !applicability.applicableTo(ret, inherent))
        throw new KlabValidationException(
            "The inherited inherent is outside the dependent's applies to domain");
    }

    var attributionConflict = reasoner.attributionConflictDetail(ret);
    if (attributionConflict != null && ret.getNotifications().stream().noneMatch(n ->
        n.getLevel() == Notification.Level.Error && attributionConflict.equals(n.getMessage())))
      ret.getNotifications().add(Notification.error(attributionConflict));

    if (ret != resolvedConcept) {
      reasoner.owl().setDisplayLabel(ret,
          org.integratedmodelling.common.knowledge.SemanticLabels.describe(kimConcept, reasoner::resolveConcept, false));
    }

    // set collective and abstract FIXME make this semantic and that's it
    if (kimConcept.isCollective()) {
      ret = ret.collective();
    } else {
      ret = ret.singular();
    }

    // set other metadata

    // TODO code name should be same as reference name and equal the lowercase URN with changed : ->
    //  _, ' ' -> __, '()' -> ___ and any value op with a base64 hash of the value

    /*
     * An atomic worldview alias resolves to the canonical core concept. Do not relabel that shared
     * object with the alias URN. Generated concepts, on the other hand, may adopt the source URN as
     * long as the OWL registry is rekeyed with them.
     */
    if (ret != resolvedConcept) {
      reasoner.owl().setConceptUrn(ret, definition);
    }
    ret.setDescriptionType(Contextualization.forSemantics(kimConcept));
    reasoner.owl().monotoneRefinements().register(ret, kimConcept, reasoner);

    return ret;
  }

  /** Remove only the distribution flag and transparent copies of it on a grouped head. */
  public static KimConcept memberSyntax(KimConcept syntax) {
    if (!syntax.isCollective()) return syntax;
    var member = (KimConceptImpl) ((KimConceptImpl) syntax).removeComponents();
    member.setCollective(false);
    if (member.getObservable() != null && member.getSemanticModifier() == null
        && member.getObservable().isCollective()) {
      member.setObservable(memberSyntax(member.getObservable()));
    }
    member.resetDefinition();
    return member;
  }

  @Override
  public Concept buildConcept() throws KlabValidationException {
    if (completed) throw new IllegalStateException("Leased semantic builder is complete");
    if (readEnvironment == null) return buildConceptUnleased();
    synchronized (readEnvironment) {
      if (completed) throw new IllegalStateException("Leased semantic builder is complete");
      try { return (Concept)AcceptedSemanticRuntime.copy(buildConceptUnleased()); }
      finally { close(); }
    }
  }

  private Concept buildConceptUnleased() throws KlabValidationException {
    // Defer this until build so an explicit withoutValueOperators() still works.
    ValueOperatorGuard.requireExecutable(syntax);
    return buildBase(syntax);
  }

  private Concept buildBase(KimConceptImpl syntax) {
    ValueOperatorGuard.requireExecutable(observerSyntax);

    if (syntax.isPattern()) {
      throw new KlabIllegalStateException("Cannot build a concept pattern: " + syntax.getUrn());
    }
    var concept = buildConcept(syntax);
    if (concept == null) return null;
    var result = new org.integratedmodelling.klab.services.reasoner.owl.IdentityRequirementSupport(
        reasoner.owl(), reasoner::identityEligible).project((ConceptImpl) concept, syntax);
    if (result.is(SemanticType.QUALITY) && hasRescalingTrait(result)) {
      result = new ConceptImpl(result);
      result.getMetadata().put(org.integratedmodelling.klab.api.data.Metadata.IM_IS_RESCALED, true);
      result.getMetadata().remove("odo:unit");
    }
    if (projectedSubjective || subjective(defaultValue) || subjective(value)) {
      result.getType().add(SemanticType.SUBJECTIVE);
    }
    result.setAnnotations(AnnotationCollector.collect(syntax, reasoner::resolveConcept));
    return result;
  }

  private boolean hasRescalingTrait(Concept concept) {
    var pending = new ArrayDeque<Concept>(reasoner.traits(concept));
    var visited = new HashSet<String>();
    while (!pending.isEmpty()) {
      var predicate = pending.removeFirst();
      if (!visited.add(predicate.getUrn())) continue;
      if (predicate.is(SemanticType.RESCALING)) return true;
      pending.addAll(reasoner.parents(predicate));
    }
    return false;
  }

  @Override
  public Observable buildObservable() {
    if (completed) throw new IllegalStateException("Leased semantic builder is complete");
    if (readEnvironment == null) return buildObservableUnleased();
    synchronized (readEnvironment) {
      if (completed) throw new IllegalStateException("Leased semantic builder is complete");
      try { return (Observable)AcceptedSemanticRuntime.copy(buildObservableUnleased()); }
      finally { close(); }
    }
  }

  private Observable buildObservableUnleased() {

    var projection = org.integratedmodelling.klab.api.knowledge.ValueExpression.project(syntax);
    Concept obs = buildBase((KimConceptImpl) projection.base());

    var ret = ObservableImpl.promote(obs, reasoner.serviceScope());

    if(observerSyntax!=null) {
      // Delegate complete Agent expressions, including boolean operands, to canonical construction.
      var observer=reasoner.declareConcept(observerSyntax);
      if(observer==null || !observer.is(SemanticType.AGENT))
        throw new org.integratedmodelling.klab.api.exceptions.KlabValidationException("OBSERVER_AGENT_REQUIRED: observed as requires a resolved Agent class");
      ret.setObserverSemantics(observer);
      ret.setUrn(ret.getUrn()+" observed as "+observer.getUrn());
      ret.setReferenceName(ret.getReferenceName()+"_observed_as_"+observer.getReferenceName());
    }

    boolean rescaled = Boolean.TRUE.equals(obs.getMetadata().get(
        org.integratedmodelling.klab.api.data.Metadata.IM_IS_RESCALED));
    if (!rescaled && currency != null) {
      ret.setCurrency(currency);
      ret.setUrn(ret.getUrn() + " in " + ret.getCurrency());
    } else if (!rescaled && unit != null) {
      ret.setUnit(unit);
      ret.setUrn(ret.getUrn() + " in " + ret.getUnit());
    }


    ret.setStatedName(this.statedName);
    ret.setOptional(this.optional);
    ret.getAnnotations().addAll(annotations);
    ret.setGeneric(this.generic);
    if (this.generic) ret.setAbstract(true);
    ret.setRange(this.numericRange);
    ret.setDefaultValue(this.defaultValue);
    ret.setValue(this.value);
    //
    //    if (unitStatement != null) {
    //      /* TODO CHECK */
    //      Unit unit = new UnitImpl(this.unitStatement);
    //      ret.setUnit(unit);
    //      ret.setUrn(ret.getUrn() + " in " + ret.getCurrency());
    //    }
    //    if (currencyStatement != null) {
    //      /* TODO CHECK */
    //      Currency currency = Currency.create(currencyStatement);
    //      ret.setCurrency(currency);
    //      ret.setUrn(ret.getUrn() + " in " + ret.getCurrency());
    //    }
    //
    //    if (this.inlineValue != null) {
    //      ret.setValue(this.inlineValue);
    //    }
    //
    //    if (this.range != null) {
    //      /* TODO CHECK */
    //      ret.setRange(this.range);
    //      ret.setUrn(ret.getUrn() + " " + this.range);
    //    }

    if (this.optional) {
      ret.setOptional(true);
      ret.setUrn(ret.getUrn() + " optional");
    }

    ret.applyValueExpression(projection.expression());
    return ret;
  }
  @Override public void close() {
    if (readLease == null || completed) return;
    synchronized (readEnvironment) {
      if (!completed) {
        completed = true; readLease.close();
        if (abandonedLease != null) abandonedLease.clean();
        readLease = null; reasoner = null; resourcesService = null;
      }
    }
  }
}
