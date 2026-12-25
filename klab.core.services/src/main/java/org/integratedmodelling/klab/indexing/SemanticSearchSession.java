package org.integratedmodelling.klab.indexing;

import org.integratedmodelling.languages.api.SemanticSyntax;
import java.util.*;
import org.integratedmodelling.common.knowledge.SemanticLabels;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticRole;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.*;
import org.integratedmodelling.klab.api.lang.kim.ObservableValidator;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.reasoner.objects.*;

/**
 * Server-owned assisted composition. Querying never edits the expression; selections refer to a
 * particular proposal response. Edits are replayed and validated before replacing accepted state,
 * so rejected edits and undo cannot leave partial graph mutations behind.
 *
 * <p>Operand categories come from the language enums. Completed expressions are resolved and checked
 * by the Reasoner; these lexical constraints are not a replacement for ontology validation.
 */
public final class SemanticSearchSession {
  @FunctionalInterface
  public interface Search {
    List<SemanticMatch> query(String text, SemanticScope scope, int limit);
  }

  public record AuthoritySelection(Concept concept, String declaration, List<String> aliases) {
    public AuthoritySelection {
      aliases = List.copyOf(aliases);
    }
    public AuthoritySelection(Concept concept, String declaration) {
      this(concept, declaration, List.of());
    }
  }
  @FunctionalInterface public interface AuthorityResolver {
    AuthoritySelection resolve(String authority, String canonicalCode);
  }
  private AuthorityResolver authorityResolver = (authority, code) -> {
    throw new UnsupportedOperationException("Authority insertion is unavailable");
  };

  public SemanticSearchSession(Reasoner reasoner, Search search, SemanticSearchRequest initial,
      SemanticClauseSupport clauseSupport, AuthorityResolver authorityResolver) {
    this(reasoner, search, initial, clauseSupport);
    this.authorityResolver = Objects.requireNonNull(authorityResolver);
  }

  private final Reasoner reasoner;
  private final boolean valueExpressions;
  private final Search search;
  private final SemanticClauseSupport clauseSupport;
  private final Set<SemanticType> resultTypes;
  private final Set<SemanticMatch.Type> matchTypes;
  private List<Object> tokens = new ArrayList<>();
  private State state;
  private List<SemanticMatch> proposals = List.of();
  private Map<String, PreparedSelection> preparedSelections = Map.of();
  private record PreparedSelection(Object token, State state) {}
  // Keep the authored name for parsing and display while checking the resolved semantics.
  private record ConceptSelection(Concept concept, String declaration) {}
  private int proposalRequestId;
  private int lastRequestId = -1;
  private final java.util.concurrent.atomic.AtomicInteger latestRequestId =
      new java.util.concurrent.atomic.AtomicInteger(-1);
  private record Literal(String code) {}
  private record Continuation(String code) {}
  // Request-local: speculative declarations can mutate the ontology, so never retain these
  // answers across requests or worldview revisions.
  private final Map<String, Observable> resolutions = new HashMap<>();
  private enum Qualifier { EACH }

  private static final class Frame {
    final int start;
    SemanticScope scope = SemanticScope.root();
    final Set<SemanticRole> used = EnumSet.noneOf(SemanticRole.class);
    Concept concept;
    Observable observable;
    boolean complete;
    boolean value;
    ValueOperator pending;
    ValueOperator parentOperator;
    Concept owner;
    Concept bearer;
    boolean tested;
    boolean reduced;
    boolean grouped;
    boolean exists;
    boolean checkedBearer;
    boolean collectiveExpression;
    Concept clauseOwner;
    SemanticRole clauseRole;
    boolean awaitingRelationshipTarget;
    int quantitativeStage;
    UnarySemanticOperator comparisonOperator;
    boolean comparisonReady;
    final List<Concept> predicates = new ArrayList<>();
    int operandStart;
    Concept enclosingOwner;
    SemanticRole enclosingRole;
    Frame(int start) { this.start = start; }

    Frame copy() {
      var copy = new Frame(start);
      copy.scope = new SemanticScope();
      copy.scope.logicalRealm.addAll(scope.logicalRealm);
      copy.scope.lexicalRealm.addAll(scope.lexicalRealm);
      copy.used.addAll(used);
      copy.concept = concept;
      copy.observable = observable;
      copy.complete = complete;
      copy.value = value;
      copy.pending = pending;
      copy.parentOperator = parentOperator;
      copy.owner = owner;
      copy.bearer = bearer;
      copy.tested = tested;
      copy.reduced = reduced;
      copy.grouped = grouped;
      copy.exists = exists;
      copy.checkedBearer = checkedBearer;
      copy.collectiveExpression = collectiveExpression;
      copy.clauseOwner = clauseOwner;
      copy.clauseRole = clauseRole;
      copy.awaitingRelationshipTarget = awaitingRelationshipTarget;
      copy.quantitativeStage = quantitativeStage;
      copy.comparisonOperator = comparisonOperator;
      copy.comparisonReady = comparisonReady;
      copy.predicates.addAll(predicates);
      copy.operandStart = operandStart;
      copy.enclosingOwner = enclosingOwner;
      copy.enclosingRole = enclosingRole;
      return copy;
    }
  }

  private record State(Deque<Frame> frames, Observable observable) {
    Frame current() { return frames.peek(); }
  }

  public SemanticSearchSession(Reasoner reasoner, Search search, SemanticSearchRequest initial) {
    this(reasoner, search, initial, new SemanticClauseSupport(reasoner));
  }

  public SemanticSearchSession(Reasoner reasoner, Search search, SemanticSearchRequest initial,
      SemanticClauseSupport clauseSupport) {
    this.clauseSupport = Objects.requireNonNull(clauseSupport);
    this.reasoner = Objects.requireNonNull(reasoner);
    valueExpressions = initial.getValueExpressionVersion()
        == org.integratedmodelling.klab.api.knowledge.ValueExpression.SYNTAX_VERSION;
    this.search = Objects.requireNonNull(search);
    resultTypes = initial.getSemanticTypes() == null ? Set.of() : Set.copyOf(initial.getSemanticTypes());
    matchTypes = initial.getMatchTypes() == null ? Set.of() : Set.copyOf(initial.getMatchTypes());
    state = replay(tokens);
  }

  public SemanticSearchResponse handle(SemanticSearchRequest request, int searchId) {
    // Register before taking the session lock: the request currently holding it must be
    // able to see a newer query and stop scanning. Edits themselves remain atomic.
    latestRequestId.accumulateAndGet(request.getRequestId(), Math::max);
    return handleCurrent(request, searchId);
  }

  private synchronized SemanticSearchResponse handleCurrent(SemanticSearchRequest request, int searchId) {
    resolutions.clear();
    var response = new SemanticSearchResponse(searchId, request.getRequestId());
    if (request.getRequestId() <= lastRequestId) {
      response.getErrors().add("This request is out of order. Search again before choosing a match.");
      describeSafely(response);
      return response;
    }
    lastRequestId = request.getRequestId();
    var mode = request.getSearchMode() == null ? SemanticSearchRequest.Mode.TOKEN : request.getSearchMode();
    if (superseded(request, mode)) return supersededResponse(response);
    try {
      var next = new ArrayList<>(tokens);
      State prepared = null;
      switch (mode) {
        case TOKEN -> { }
        case UNDO -> { if (!next.isEmpty()) next.removeLast(); }
        case OPEN_SCOPE -> next.add("(");
        case CLOSE_SCOPE -> next.add(")");
        case VALUE -> {
          var frame = state.current();
          require(frame.value, "A literal value is not expected here.");
          require(request.getMatchesRequestId() == proposalRequestId,
              "The expression has changed. Check the current operand.");
          next.add(new Literal(ValueOperandSupport.literal(request.getQueryString(),
              frame.pending == null ? frame.parentOperator : frame.pending,
              frame.pending == null ? frame.owner : frame.concept)));
        }
        case IDENTITY -> {
          if (request.getMatchesRequestId() != proposalRequestId)
            throw new IllegalArgumentException("The expression has changed. Refresh before inserting an identity.");
          AuthorityIdentitySyntax.encode(request.getAuthority(), request.getIdentityCode());
          var identity = authorityResolver.resolve(request.getAuthority(), request.getIdentityCode());
          require(identity != null && identity.concept() != null
              && identity.concept().is(SemanticType.IDENTITY)
              && !identity.concept().is(SemanticType.NOTHING), "Authority identity is unavailable.");
          require(reasoner.satisfiable(identity.concept()), "Authority identity is inconsistent.");
          next.add(identity);
        }
        case SELECT -> {
          if (request.getMatchesRequestId() != proposalRequestId)
            throw new IllegalArgumentException("The result list has changed. Choose from the current results.");
          var match = proposals.stream()
              .filter(m -> Objects.equals(m.getId(), request.getSelectedMatchId()))
              .findFirst().orElseThrow(() -> new IllegalArgumentException("The selected match is no longer available."));
          var selection = preparedSelections.get(match.getId());
          if (selection == null) throw new IllegalArgumentException("Search again before choosing this match.");
          next.add(selection.token());
          prepared = selection.state();
        }
      }
      if (next.size() > 128) throw new IllegalArgumentException("The expression is too long.");
      if (mode != SemanticSearchRequest.Mode.TOKEN) {
        // The proposal was fully validated against this exact session revision. Reusing it
        // avoids another Resources declaration and ontology validation on selection.
        State candidate = prepared == null ? replay(next) : prepared;
        tokens = next;
        state = candidate;
      }
    } catch (RuntimeException ex) {
      response.getErrors().add(failureMessage(ex));
    }
    describeSafely(response);
    String text = mode == SemanticSearchRequest.Mode.TOKEN && request.getQueryString() != null
        ? request.getQueryString().strip().toLowerCase(Locale.ROOT) : "";
    if (text.length() > 256) {
      response.getErrors().add("Search text is too long.");
      text = "";
    }
    int limit = Math.max(1, Math.min(100, request.getMaxResults()));
    var matches = new ArrayList<SemanticMatch>();
    var prepared = new HashMap<String, PreparedSelection>();
    var candidates = new ArrayList<SemanticMatch>();
    Frame frame = state.current();
    if (frame.comparisonReady) {
      String connector = frame.comparisonOperator.declaration[1];
      if (connector.startsWith(text)) {
        var match = new SemanticMatch();
        match.setMatchType(SemanticMatch.Type.MODIFIER);
        match.setId(connector); match.setName(connector);
        candidates.add(match);
      }
    }
    frame.scope.searchCancelled = () -> superseded(request, mode);
    boolean eachPosition = tokens.size() == frame.start || !tokens.isEmpty()
        && tokens.getLast() instanceof SemanticLexicalElement modifier
        && modifier.role != SemanticRole.RELATIONSHIP_SOURCE
        && modifier.role != SemanticRole.RELATIONSHIP_TARGET
        && modifier != SemanticLexicalElement.WITHIN;
    if ("each".startsWith(text) && !frame.complete && !frame.value && eachPosition) {
      var each = new SemanticMatch();
      each.setMatchType(SemanticMatch.Type.MODIFIER);
      each.setId("each");
      each.setName("each");
      each.setDescription("Make the following countable concept collective, including a clause operand.");
      candidates.add(each);
    }
    try {
      // The real indexer uses this predicate before its limit. Alternative search providers
      // may ignore it; the proposal loop below still validates every returned match.
      frame.scope.candidateFilter = (id, concept) -> {
        try {
          frame.scope.checkSearchCancelled();
          var selected = new ConceptSelection(concept, id);
          var trial = new ArrayList<>(tokens);
          trial.add(selected);
          var candidate = replay(trial);
          frame.scope.checkSearchCancelled();
          prepared.put(id, new PreparedSelection(selected, candidate));
          return true;
        } catch (java.util.concurrent.CancellationException cancelled) {
          throw cancelled;
        } catch (IllegalArgumentException invalid) {
          return false;
        } catch (RuntimeException ex) {
          response.getErrors().add("A suggestion could not be checked: " + failureMessage(ex));
          return false;
        }
      };
      candidates.addAll(search.query(text, frame.scope, limit));
    } catch (java.util.concurrent.CancellationException cancelled) {
      return supersededResponse(response);
    } catch (RuntimeException ex) {
      response.getErrors().add("Suggestions are unavailable: " + failureMessage(ex));
    } finally {
      frame.scope.candidateFilter = (id, concept) -> true;
      frame.scope.searchCancelled = () -> false;
    }
    for (var match : candidates) {
      if (superseded(request, mode)) return supersededResponse(response);
      if (!matchTypes.isEmpty() && !matchTypes.contains(match.getMatchType())) continue;
      try {
        var trial = new ArrayList<>(tokens);
        var checked = prepared.get(match.getId());
        var selectedToken = checked == null ? token(match) : checked.token();
        trial.add(selectedToken);
        var candidateState = checked == null ? replay(trial) : checked.state();
        if (superseded(request, mode)) return supersededResponse(response);
        matches.add(match);
        prepared.put(match.getId(), new PreparedSelection(selectedToken, candidateState));
        if (matches.size() == limit) break;
      } catch (IllegalArgumentException ignored) {
        // An indexed lexical match is a proposal only if it is admissible in this expression.
      } catch (RuntimeException ex) {
        response.getErrors().add("A suggestion could not be checked: " + failureMessage(ex));
      }
    }
    if (superseded(request, mode)) return supersededResponse(response);
    proposals = List.copyOf(matches);
    preparedSelections = Map.copyOf(prepared);
    proposalRequestId = request.getRequestId();
    response.setMatches(matches);
    return response;
  }

  private boolean superseded(SemanticSearchRequest request, SemanticSearchRequest.Mode mode) {
    return mode == SemanticSearchRequest.Mode.TOKEN && latestRequestId.get() > request.getRequestId();
  }

  private SemanticSearchResponse supersededResponse(SemanticSearchResponse response) {
    response.getErrors().add("Superseded by a newer search.");
    // The abandoned query must never publish a new proposal revision or alter tokens.
    if (response.getDeclaration() == null || response.getCode().isEmpty() && !tokens.isEmpty())
      describeSafely(response);
    return response;
  }

  private static String failureMessage(RuntimeException failure) {
    return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
  }

  private void describeSafely(SemanticSearchResponse response) {
    try {
      describe(response);
    } catch (RuntimeException ex) {
      response.getErrors().add("Expression documentation is unavailable: " + failureMessage(ex));
    }
  }

  private void describe(SemanticSearchResponse response) {
    response.setDeclaration(declaration(tokens));
    response.setCode(tokens.stream().map(this::styled).toList());
    var currentFrame = state.current();
    int depth = (int) state.frames().stream().filter(f -> f.parentOperator == null).count() - 1;
    response.setParenthesisDepth(depth);
    response.setCanUndo(!tokens.isEmpty());
    response.setCanOpenScope(currentFrame.scope.lexicalRealm.contains(SemanticRole.GROUP_OPEN)
        && (tokens.isEmpty() || !"(".equals(tokens.getLast())));
    response.setCanCloseScope(depth > 0 && currentFrame.parentOperator == null && currentFrame.complete
        && !currentFrame.awaitingRelationshipTarget);
    response.setAcceptsValue(currentFrame.value);
    if (valueExpressions) {
      response.setValueExpressionVersion(org.integratedmodelling.klab.api.knowledge.ValueExpression.SYNTAX_VERSION);
      var operator = currentFrame.pending != null ? currentFrame.pending : currentFrame.parentOperator;
      if (operator != null) {
        var owner = currentFrame.pending != null ? currentFrame.concept : currentFrame.owner;
        var kinds = currentFrame.complete ? List.of("TEST") : ValueOperandSupport.kinds(operator, owner);
        String dimension = currentFrame.value ? ValueOperandSupport.expectedDimension(operator, owner) : null;
        response.setExpectation(new SemanticSearchResponse.ValueExpectation(operator.declaration,
            owner.getUrn(), kinds, dimension,
            currentFrame.bearer == null ? null : currentFrame.bearer.getUrn(),
            state.frames().size() - 1, depth == 0 ? "Complete the operand" : "Complete the operand, then close )"));
      }
    }
    Concept current = state.frames().stream().map(f -> f.concept).filter(Objects::nonNull).findFirst().orElse(null);
    response.setCurrentConcept(current);
    if (current != null) response.setClauses(clauseSupport.clauses(current));
    Observable observable = state.observable();
    if (observable != null && (!observable.is(SemanticType.PREDICATE)
        || reasoner.inherent(observable.getSemantics()) != null) && (resultTypes.isEmpty()
        || resultTypes.stream().anyMatch(observable::is))) {
      response.setObservable(observable);
      response.setComplete(true);
      response.setExecutable(org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard.executable(observable));
      response.setCurrentType(SemanticType.fundamentalType(observable.getSemantics().getType()));
      response.setDescription(observable.getUrn());
    }
  }

  private Object token(SemanticMatch match) {
    if (state.current().comparisonReady
        && Objects.equals(match.getId(), state.current().comparisonOperator.declaration[1]))
      return new Continuation(match.getId());
    if (match.getMatchType() == SemanticMatch.Type.CONCEPT) {
      Concept concept = reasoner.resolveConcept(match.getId());
      if (concept == null || concept.is(SemanticType.NOTHING))
        throw new IllegalArgumentException("This concept is unavailable.");
      return new ConceptSelection(concept, match.getId());
    }
    if (match.getMatchType() == SemanticMatch.Type.MODIFIER && "each".equals(match.getId()))
      return Qualifier.EACH;
    if (match.getUnaryOperator() != null) return match.getUnaryOperator();
    if (match.getBinaryOperator() != null) return match.getBinaryOperator();
    if (match.getValueOperator() != null) return match.getValueOperator();
    if (match.getModifier() != null) return match.getModifier();
    if ("(".equals(match.getId()) || ")".equals(match.getId())) return match.getId();
    throw new IllegalArgumentException("This kind of component is not yet supported by assisted composition.");
  }

  private State replay(List<Object> input) {
    Deque<Frame> frames = new ArrayDeque<>();
    int start = 0;
    // Append to a private snapshot of the already validated prefix. Replaying it for
    // every suggestion repeats Resources calls (including incomplete predicates) and
    // DL checks. Undo still rebuilds from the beginning; trials never mutate accepted state.
    if (state != null && input.size() == tokens.size() + 1
        && input.subList(0, tokens.size()).equals(tokens)) {
      state.frames().forEach(frame -> frames.addLast(frame.copy()));
      start = tokens.size();
    } else {
      frames.push(new Frame(0));
    }
    for (int i = start; i < input.size(); i++) {
      Object token = input.get(i);
      if (token instanceof ConceptSelection selected) token = selected.concept();
      if (token instanceof AuthoritySelection identity) token = identity.concept();
      Frame frame = frames.peek();
      if ("(".equals(token)) {
        require(frame.scope.lexicalRealm.contains(SemanticRole.GROUP_OPEN), "A group cannot start here.");
        require(i == 0 || !"(".equals(input.get(i - 1)), "Choose a component before opening another group.");
        var nested = new Frame(i + 1);
        nested.scope = operands(frame.scope.logicalRealm);
        nested.predicates.addAll(frame.predicates);
        nested.bearer = frame.bearer;
        frame.value = false;
        // Carry a clause bound into a directly grouped operand so its choices are filtered too.
        // A group used inside a unary operator is checked when that operator completes instead.
        if (frame.clauseRole != null && (i == frame.operandStart
            || i == frame.operandStart + 1 && input.get(i - 1) == Qualifier.EACH)) {
          nested.enclosingOwner = frame.clauseOwner; nested.enclosingRole = frame.clauseRole;
        } else if (i == frame.start || i == frame.start + 1 && input.get(i - 1) == Qualifier.EACH) {
          nested.enclosingOwner = frame.enclosingOwner; nested.enclosingRole = frame.enclosingRole;
        }
        frames.push(nested);
      } else if (")".equals(token)) {
        require(frames.size() > 1 && frame.complete && !frame.awaitingRelationshipTarget,
            "Complete the grouped expression before closing it.");
        require(frame.parentOperator == null, "Finish the condition before closing the group.");
        Concept grouped = frame.concept;
        boolean tested = frame.tested;
        boolean nestedGroup = frame.grouped;
        boolean nestedReduction = frame.reduced;
        frames.pop();
        frame = frames.peek();
        frame.tested |= tested;
        frame.grouped |= nestedGroup;
        frame.reduced |= nestedReduction;
        require(admits(frame.scope, grouped), "This grouped expression is not a valid operand here.");
        complete(frame, input, i);
      } else if (token == Qualifier.EACH) {
        // The grammar permits each at the beginning of a ConceptExpression or directly after
        // a semantic clause such as 'of'. Binary logical operands require a group around each.
        boolean atStart = i == frame.start;
        boolean afterClause = i > 0 && input.get(i - 1) instanceof SemanticLexicalElement modifier
            && modifier.role != SemanticRole.RELATIONSHIP_SOURCE
            && modifier.role != SemanticRole.RELATIONSHIP_TARGET
            && modifier != SemanticLexicalElement.WITHIN;
        require(!frame.complete && !frame.value && (atStart || afterClause),
            "The each qualifier must start a concept or follow a semantic clause.");
        frame.collectiveExpression |= atStart;
        var required = ObservableValidator.conceptAttributeRules().stream()
            .filter(rule -> rule.attribute() == ObservableValidator.ConceptAttribute.EACH)
            .findFirst().orElseThrow().requiredConceptType();
        var narrowed = new SemanticScope();
        for (var constraint : frame.scope.logicalRealm) {
          for (var type : required) narrowed.logicalRealm.add(SemanticScope.Constraint.of(constraint, type));
        }
        narrowed.logicalRealm.add(SemanticScope.Constraint.of(SemanticType.PREDICATE));
        narrowed.lexicalRealm.add(SemanticRole.GROUP_OPEN);
        if (atStart) narrowed.lexicalRealm.add(SemanticRole.UNARY_OPERATOR);
        frame.scope = narrowed;
      } else if (token instanceof Continuation continuation) {
        require(frame.comparisonReady && continuation.code().equals(frame.comparisonOperator.declaration[1]),
            "This operator is not waiting for a comparison operand.");
        frame.scope = operands(frame.comparisonOperator == UnarySemanticOperator.RATIO
            ? Set.of(SemanticType.QUANTIFIABLE) : Set.of(SemanticType.OBSERVABLE, SemanticType.CONFIGURATION));
        // Comparison operands are terminal sequences; nested derivations need parentheses.
        frame.scope.lexicalRealm.remove(SemanticRole.UNARY_OPERATOR);
        frame.comparisonReady = false;
        frame.comparisonOperator = null;
        frame.complete = false;
        frame.predicates.clear();
      } else if (token instanceof Concept concept) {
        frame.value = false;
        if (frame.quantitativeStage == 1) {
          require(concept.is(SemanticType.IDENTITY) && !concept.isCollective(),
              "Quantitative within requires a whole identity.");
          frame.quantitativeStage = 2;
          frame.scope = new SemanticScope();
          frame.scope.logicalRealm.add(SemanticScope.Constraint.of(SemanticType.QUALITY));
          frame.scope.lexicalRealm.add(SemanticRole.GROUP_OPEN);
          continue;
        }
        boolean predicate = concept.is(SemanticType.PREDICATE) && !concept.is(SemanticType.OBSERVABLE);
        require(admits(frame.scope, concept) || (predicate && !frame.scope.logicalRealm.isEmpty()),
            "This concept is not a valid operand here.");
        if (predicate) {
          var combined = new ArrayList<>(frame.predicates);
          combined.add(concept);
          // Satisfiability alone does not enforce one predicate per lexical family. Check
          // here so conflicting identities cannot fill the indexer's candidate limit.
          var roots = new HashSet<Concept>();
          var predicates = new HashSet<String>();
          for (var entered : combined) {
            var root = reasoner.lexicalRoot(entered);
            require(predicates.add(entered.getUrn()) && (root == null || roots.add(root)),
                "A predicate from this base trait is already present.");
          }
          require(clauseSupport.predicatesCompatible(combined), "This predicate is disjoint with an entered predicate.");
          frame.predicates.add(concept);
          frame.complete = false;
          var operandConstraints = new HashSet<>(frame.scope.logicalRealm);
          // A predicate may complete a unary expression (e.g. type of), or prefix a future head.
          try {
            complete(frame, input, i);
            // A bare predicate can still prefix a head. Preserve the operand categories
            // from before completion, including any enclosing operator/clause restrictions.
            if (frame.concept.is(SemanticType.PREDICATE))
              frame.scope.logicalRealm.addAll(operandConstraints);
          } catch (IllegalArgumentException incomplete) { }
        } else {
          complete(frame, input, i);
          frame.predicates.clear();
        }
      } else if (token instanceof UnarySemanticOperator operator) {
        frame.value = false;
        require(frame.scope.lexicalRealm.contains(SemanticRole.UNARY_OPERATOR), "A unary operator cannot occur here.");
        var resultTypes = operator.apply(Set.of());
        if (resultTypes == null) resultTypes = Set.of(operator.returnType);
        var producedTypes = resultTypes;
        require(frame.scope.logicalRealm.stream().anyMatch(constraint -> constraint.admitsResult(producedTypes)),
            "This operator produces a result of the wrong category for this operand.");
        frame.scope = operands(ObservableValidator.unaryOperatorRules().stream()
            .filter(rule -> rule.operator() == operator).findFirst()
            .map(ObservableValidator.UnaryOperatorRule::requiredOperandType)
            .orElse(operator.getAllowedOperandTypes()));
        if (operator.declaration.length > 1) {
          frame.comparisonOperator = operator;
          frame.comparisonReady = false;
        }
        frame.complete = false;
      } else if (token instanceof SemanticLexicalElement modifier) {
        if (modifier == SemanticLexicalElement.WITHIN) {
          require(i == frame.start + 1 && frame.concept != null
              && frame.concept.is(SemanticType.IDENTITY) && !frame.concept.isCollective(),
              "Quantitative within must follow a single portion identity.");
          frame.predicates.clear();
          frame.quantitativeStage = 1;
          frame.complete = false;
          frame.scope = new SemanticScope();
          frame.scope.logicalRealm.add(SemanticScope.Constraint.of(SemanticType.IDENTITY));
          continue;
        }
        require(frame.awaitingRelationshipTarget == (modifier == SemanticLexicalElement.TO),
            "A linking source must be followed by to and a target.");
        require(frame.complete && modifier.role != null && modifier.argument != null
            && modifier.applicable.stream().anyMatch(frame.concept::is)
            && !frame.used.contains(modifier.role), "This clause is not applicable here.");
        frame.clauseOwner = frame.concept;
        frame.comparisonOperator = null;
        frame.comparisonReady = false;
        frame.predicates.clear();
        frame.clauseRole = modifier.role;
        frame.operandStart = i + 1;
        frame.used.add(modifier.role);
        frame.scope = operands(ObservableValidator.clauseRules().stream()
            .filter(rule -> rule.clause().role == modifier.role).findFirst()
            .map(ObservableValidator.ClauseRule::requiredArgumentType).orElse(modifier.argumentTypes(frame.concept)));
        frame.complete = false;
      } else if (token instanceof BinarySemanticOperator operator) {
        require(!frame.awaitingRelationshipTarget, "Complete linking ... to ... first.");
        require(frame.complete, "A binary operator needs a complete left operand.");
        require(operator != BinarySemanticOperator.FOLLOWS || frame.concept.is(SemanticType.EVENT),
            "The follows operator requires events.");
        frame.scope = operands(Set.of(SemanticType.fundamentalType(frame.concept.getType())));
        frame.comparisonOperator = null;
        frame.comparisonReady = false;
        frame.complete = false;
      } else if (token instanceof ValueOperator operator) {
        require(valueExpressions && frame.complete && !frame.awaitingRelationshipTarget
                && ValueOperandSupport.accepts(operator, frame.concept),
            "This operator is not applicable to the current expression.");
        var spec = ValueOperandSupport.contract(operator);
        if (spec.effect == SemanticSyntax.ValueOperator.Effect.GROUP) {
          require(!frame.grouped, "Choose one grouping key for this expression.");
          frame.grouped = true;
        }
        if (spec.repetition() == SemanticSyntax.ValueOperator.Repetition.ONE_REDUCTION) {
          require(!frame.reduced, "Choose one reduction for this expression.");
          // A suffix immediately after a group key would be parsed on the key itself.
          require(!frame.grouped || ")".equals(input.get(i - 1)), "Close the group before reducing it.");
        }
        if (operator == ValueOperator.EXISTS) require(!frame.exists, "Existence is already tested.");
        frame.reduced |= spec.effect == SemanticSyntax.ValueOperator.Effect.REDUCTION;
        frame.exists |= operator == ValueOperator.EXISTS;
        frame.tested |= spec.effect == SemanticSyntax.ValueOperator.Effect.TEST;
        frame.comparisonOperator = null;
        frame.comparisonReady = false;
        frame.complete = false;
        frame.scope = new SemanticScope();
        frame.pending = operator;
        if (operator.nArguments == 0) complete(frame, input, i);
        else {
          var kinds = ValueOperandSupport.kinds(operator, frame.concept);
          boolean numeric = kinds.contains("NUMBER") || kinds.contains("QUANTITY");
          if (spec.operand == SemanticSyntax.ValueOperator.Operand.NUMBER
              || spec.operand == SemanticSyntax.ValueOperator.Operand.THRESHOLD) {
            frame.value = true;
          } else {
            var child = new Frame(i + 1);
            child.parentOperator = operator;
            child.owner = frame.concept;
            child.bearer = operator == ValueOperator.WHOSE || operator == ValueOperator.WITHOUT
                ? frame.concept : frame.bearer;
            child.value = numeric;
            child.scope = switch (spec.operand) {
              case GROUP -> operands(Set.of(SemanticType.CLASS, SemanticType.COUNTABLE));
              case CONCEPT -> operands(Set.of(SemanticType.PREDICATE));
              case COMPARISON -> operands(Set.of(SemanticType.QUALITY));
              default -> operands(Set.of(SemanticType.OBSERVABLE, SemanticType.QUALITY,
                  SemanticType.COUNTABLE));
            };
            if (operator == ValueOperator.IS) child.scope.lexicalRealm.remove(SemanticRole.UNARY_OPERATOR);
            frames.push(child);
            frame = child;
          }
          if (numeric) frame.scope.lexicalRealm.add(SemanticRole.INLINE_VALUE);
        }
      } else if (token instanceof Literal) {
        require(frame.value, "A literal value is not expected here.");
        if (frame.pending == null) {
          require(frame.parentOperator != null && frame.start == i, "Finish the current expression first.");
          frames.pop();
          frame = frames.peek();
        }
        complete(frame, input, i);
      } else throw new IllegalArgumentException("Unsupported component.");

      // Implicit operand frames do not emit parentheses. Collapse only a complete
      // condition, keeping a bare numeric quality open for its test.
      while (frame.parentOperator != null && frame.complete && !frame.awaitingRelationshipTarget) {
        if (frame.bearer != null && !frame.checkedBearer && frame.concept.is(SemanticType.QUALITY)) {
          require(clauseSupport.applicableTo(frame.concept, frame.bearer),
              "This quality is not applicable to the selected member.");
          frame.checkedBearer = true;
        }
        if (frame.parentOperator != ValueOperator.IS && frame.concept.is(SemanticType.PREDICATE)) break;
        if (frame.parentOperator == ValueOperator.IS)
          require(frame.concept.is(SemanticType.PREDICATE), "Choose a semantic category.");
        if (frame.parentOperator == ValueOperator.BY || frame.parentOperator == ValueOperator.DOWN_TO)
          require(frame.concept.is(SemanticType.CLASS) || frame.concept.is(SemanticType.COUNTABLE),
              "Choose a class or countable grouping key.");
        if ((frame.parentOperator == ValueOperator.WHERE || frame.parentOperator == ValueOperator.WHEN
            || frame.parentOperator == ValueOperator.WHOSE) && frame.concept.is(SemanticType.QUALITY)
            && !frame.concept.is(SemanticType.PRESENCE) && !frame.tested) break;
        frames.pop();
        frame = frames.peek();
        complete(frame, input, i);
      }
    }
    Observable observable = null;
    if (frames.size() == 1 && frames.peek().complete && !frames.peek().awaitingRelationshipTarget) {
      observable = frames.peek().observable;
      require(observable.is(SemanticType.PREDICATE) && reasoner.inherent(observable.getSemantics()) == null
          || resultTypes.isEmpty() || resultTypes.stream().anyMatch(observable::is),
          "This observable does not match the requested result category.");
    }
    return new State(frames, observable);
  }

  private void complete(Frame frame, List<Object> input, int end) {
    Concept operand = null;
    if (frame.clauseRole != null) {
      operand = resolve(declaration(input.subList(frame.operandStart, end + 1))).getSemantics();
      // Predicates may prefix an operand, but cannot consume the clause's required head.
      // In particular, preserve the countable scope after 'of Red' so Tree stays available.
      require(!operand.is(SemanticType.PREDICATE) || operand.is(SemanticType.OBSERVABLE),
          "Qualify the required clause operand with this predicate.");
      require(admits(frame.scope, operand), "The clause still requires an operand of the expected type.");
      validatePredicates(frame, operand);
    }
    // A source is a complete operand, but 'R linking S' is deliberately not a complete
    // Observable expression. Keep the relationship owner until the mandatory target arrives.
    if (frame.clauseRole == SemanticRole.RELATIONSHIP_SOURCE) {
      require(clauseSupport.accepts(frame.clauseOwner, frame.clauseRole, operand),
          "The linking source must specialize its inherited links filler.");
      frame.concept = frame.clauseOwner;
      frame.clauseRole = null;
      frame.clauseOwner = null;
      frame.complete = true;
      frame.awaitingRelationshipTarget = true;
      frame.scope = new SemanticScope();
      frame.scope.lexicalRealm.add(SemanticRole.RELATIONSHIP_TARGET);
      return;
    }
    var expression = input.subList(frame.start, end + 1);
    Observable observable = resolve(declaration(expression));
    if (valueExpressions && expression.stream().anyMatch(ValueOperator.class::isInstance))
      require(observable.getValueExpression() != null
              && observable.getValueExpression().operations().size()
                  == expression.stream().filter(ValueOperator.class::isInstance).count(),
          "The Reasoner did not preserve the requested value operators.");
    if (frame.clauseRole == null) validatePredicates(frame, observable.getSemantics());
    if (frame.collectiveExpression) {
      var required = ObservableValidator.conceptAttributeRules().stream()
          .filter(rule -> rule.attribute() == ObservableValidator.ConceptAttribute.EACH)
          .findFirst().orElseThrow().requiredConceptType();
      require(required.stream().anyMatch(observable::is) && observable.getSemantics().isCollective(),
          "The each qualifier must produce a collective countable observable.");
    }
    if (frame.enclosingRole != null) {
      require(clauseSupport.accepts(frame.enclosingOwner, frame.enclosingRole, observable.getSemantics()),
          "The grouped operand must specialize its enclosing clause restriction.");
    }
    if (frame.clauseRole != null) {
      // Resolve the whole operand, including predicates, unary operators and closed groups.
      // Checking only the final lexical concept would reject valid compound specializations.
      if (clauseSupport.hasBounds(frame.clauseOwner, frame.clauseRole)) {
        require(clauseSupport.accepts(frame.clauseOwner, frame.clauseRole, operand),
            "The clause operand must specialize its existing direct or inherited restriction.");
      }
      frame.clauseRole = null;
      frame.clauseOwner = null;
      frame.awaitingRelationshipTarget = false;
    }
    frame.concept = observable.getSemantics();
    frame.observable = observable;
    frame.complete = true;
    frame.comparisonReady = frame.comparisonOperator != null;
    frame.value = false;
    frame.pending = null;
    frame.scope = new SemanticScope();
    frame.scope.lexicalRealm.add(SemanticRole.BINARY_OPERATOR);
    if (valueExpressions && frame.concept.is(SemanticType.OBSERVABLE))
      frame.scope.lexicalRealm.add(SemanticRole.VALUE_OPERATOR);
    for (var modifier : SemanticLexicalElement.values()) {
      if (modifier == SemanticLexicalElement.WITHIN) {
        if (end == frame.start && frame.concept.is(SemanticType.IDENTITY)
            && !frame.concept.isCollective()) frame.scope.lexicalRealm.add(modifier.role);
        continue;
      }
      if (modifier.role != null && modifier != SemanticLexicalElement.TO && !frame.used.contains(modifier.role)
          && modifier.applicable.stream().anyMatch(frame.concept::is))
        frame.scope.lexicalRealm.add(modifier.role);
    }
  }

  private void validatePredicates(Frame frame, Concept target) {
    if (target.is(SemanticType.PREDICATE) && !target.is(SemanticType.OBSERVABLE)) return;
    for (var predicate : frame.predicates)
      require(clauseSupport.applicableTo(predicate, target),
          "This predicate cannot qualify a concept outside its applies to domain.");
  }

  private Observable resolve(String declaration) {
    var known = resolutions.get(declaration);
    if (known != null) return known;
    Observable observable;
    try {
      observable = reasoner.resolveObservable(declaration);
      require(observable != null && observable.getSemantics() != null
          && (observable.is(SemanticType.OBSERVABLE) || observable.is(SemanticType.PREDICATE))
          && !observable.is(SemanticType.NOTHING) && reasoner.satisfiable(observable.getSemantics()),
          "The expression does not resolve to a consistent observable.");
    } catch (RuntimeException ex) {
      throw new IllegalArgumentException("The Reasoner cannot validate this expression: " + declaration, ex);
    }
    resolutions.put(declaration, observable);
    return observable;
  }

  private static SemanticScope operands(Collection<?> types) {
    var scope = new SemanticScope();
    for (Object type : types) scope.logicalRealm.add(type instanceof SemanticScope.Constraint constraint
        ? constraint : SemanticScope.Constraint.of(type));
    scope.logicalRealm.add(SemanticScope.Constraint.of(SemanticType.PREDICATE));
    scope.lexicalRealm.add(SemanticRole.GROUP_OPEN);
    scope.lexicalRealm.add(SemanticRole.UNARY_OPERATOR);
    return scope;
  }

  private static boolean admits(SemanticScope scope, Concept concept) {
    return scope.logicalRealm.stream().anyMatch(c -> c.matches(concept));
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new IllegalArgumentException(message);
  }

  private StyledKimToken styled(Object token) {
    if (token instanceof ConceptSelection selected) {
      var styled = StyledKimToken.create(selected.concept());
      styled.setValue(selected.declaration());
      return styled;
    }
    if (token instanceof Continuation continuation) {
      var styled = new StyledKimToken();
      styled.setValue(continuation.code());
      styled.setFont(org.integratedmodelling.klab.api.lang.kim.style.KimStyle.FontStyle.BOLD);
      styled.setNeedsWhitespaceBefore(true); styled.setNeedsWhitespaceAfter(true);
      return styled;
    }
    if (token instanceof AuthoritySelection identity) {
      var styled = StyledKimToken.create(identity.concept());
      styled.setValue(identity.declaration());
      styled.setDisplayLabel(SemanticLabels.annotatedLabel(identity.concept()));
      styled.setAliases(identity.aliases());
      return styled;
    }
    if (token == Qualifier.EACH) {
      var styled = new StyledKimToken();
      styled.setValue("each");
      styled.setColor(org.integratedmodelling.klab.api.lang.kim.style.KimStyle.Color.KEYWORD);
      styled.setFont(org.integratedmodelling.klab.api.lang.kim.style.KimStyle.FontStyle.BOLD);
      styled.setNeedsWhitespaceBefore(true);
      styled.setNeedsWhitespaceAfter(true);
      return styled;
    }
    if (token instanceof Literal literal) {
      var styled = new StyledKimToken();
      styled.setValue(literal.code());
      styled.setNeedsWhitespaceBefore(true);
      styled.setNeedsWhitespaceAfter(true);
      return styled;
    }
    return StyledKimToken.create(token);
  }

  private String declaration(List<Object> input) {
    return String.join(" ", input.stream().map(t -> t instanceof AuthoritySelection identity
        ? identity.declaration() : styled(t).getValue()).toList());
  }
}
