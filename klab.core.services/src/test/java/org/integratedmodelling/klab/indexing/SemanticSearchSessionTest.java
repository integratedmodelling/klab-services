package org.integratedmodelling.klab.indexing;

import static org.junit.jupiter.api.Assertions.*;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.*;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.reasoner.objects.*;
import org.junit.jupiter.api.Test;

class SemanticSearchSessionTest {
  @Test void ratioSupportsSelfRatioAndAnOptionalSecondOperand() {
    concept("test:Volume", SemanticType.OBSERVABLE, SemanticType.QUALITY, SemanticType.QUANTIFIABLE);
    concept("test:Area", SemanticType.OBSERVABLE, SemanticType.QUALITY, SemanticType.QUANTIFIABLE);
    concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.COUNTABLE, SemanticType.SUBJECT);
    candidates.add(new SemanticMatch(UnarySemanticOperator.RATIO));
    valid.put("ratio of test:Volume", valid.get("test:Volume"));
    valid.put("ratio of test:Volume to test:Area", valid.get("test:Volume"));
    call(SemanticSearchRequest.Mode.TOKEN);
    select("ratio of");
    var numerator = select("test:Volume");
    assertNotNull(numerator.getObservable());
    assertTrue(numerator.getMatches().stream().anyMatch(m -> m.getId().equals("to")));
    var denominator = select("to");
    assertNull(denominator.getObservable());
    assertEquals(List.of("test:Area"), denominator.getMatches().stream().map(SemanticMatch::getId).toList());
    assertNotNull(select("test:Area").getObservable());
    assertEquals("ratio of test:Volume to", call(SemanticSearchRequest.Mode.UNDO).getDeclaration());
    assertEquals("ratio of test:Volume", call(SemanticSearchRequest.Mode.UNDO).getDeclaration());
    assertNotNull(last.getObservable());
    assertTrue(last.getMatches().stream().anyMatch(m -> m.getId().equals("to")));
  }

  @Test void optionalWholeAndValueComparisonsUseGrammarSpelling() {
    concept("test:Event", SemanticType.OBSERVABLE, SemanticType.EVENT, SemanticType.COUNTABLE);
    concept("test:Region", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    concept("test:Result", SemanticType.OBSERVABLE, SemanticType.QUALITY, SemanticType.QUANTIFIABLE);
    for (var operator : List.of(UnarySemanticOperator.PROPORTION, UnarySemanticOperator.PERCENTAGE,
        UnarySemanticOperator.VALUE, UnarySemanticOperator.MONETARY_VALUE)) {
      candidates.add(new SemanticMatch(operator));
      String prefix = operator.declaration[0];
      String operand = operator == UnarySemanticOperator.PERCENTAGE ? "test:Result" : "test:Event";
      String primary = prefix + " " + operand;
      valid.put(primary, valid.get("test:Result"));
      valid.put(primary + " " + operator.declaration[1] + " test:Region", valid.get("test:Result"));
      call(SemanticSearchRequest.Mode.TOKEN); select(prefix);
      assertNotNull(select(operand).getObservable(), primary);
      assertNull(select(operator.declaration[1]).getObservable());
      assertNotNull(select("test:Region").getObservable());
      while (!last.getDeclaration().isEmpty()) call(SemanticSearchRequest.Mode.UNDO);
    }
    assertEquals("proportion", UnarySemanticOperator.PROPORTION.declaration[0]);
    assertEquals("percentage", UnarySemanticOperator.PERCENTAGE.declaration[0]);
  }

  @Test void binaryOfIsNotProposedForIndependentHeads() {
    concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.COUNTABLE, SemanticType.SUBJECT);
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    candidates.add(new SemanticMatch(SemanticLexicalElement.WITHIN));
    call(SemanticSearchRequest.Mode.TOKEN);
    var tree = select("test:Tree");
    assertTrue(tree.getMatches().stream().noneMatch(m -> Set.of("of", "within").contains(m.getId())));
  }
  @Test void quantitativeWithinKeepsOrderedIdentitiesSeparateFromPredicateFamiliesAndNativeOf() {
    var oxygen = concept("test:Oxygen", SemanticType.IDENTITY, SemanticType.PREDICATE);
    var air = concept("test:Air", SemanticType.IDENTITY, SemanticType.PREDICATE);
    when(reasoner.lexicalRoot(oxygen)).thenReturn(oxygen);
    when(reasoner.lexicalRoot(air)).thenReturn(oxygen); // Same family is legal across the ordered pair.
    concept("test:Volume", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    concept("test:Temperature", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    candidates.add(new SemanticMatch(SemanticLexicalElement.WITHIN));
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    valid.put("test:Oxygen within test:Air test:Volume", valid.get("test:Volume"));
    valid.put("test:Oxygen within test:Air test:Volume of test:Tree", valid.get("test:Volume"));
    call(SemanticSearchRequest.Mode.TOKEN);
    assertTrue(select("test:Oxygen").getMatches().stream().anyMatch(m -> m.getId().equals("within")));
    var whole = select("within");
    assertNull(whole.getObservable()); assertFalse(whole.isCanOpenScope());
    assertTrue(whole.getMatches().stream().allMatch(m -> m.getConceptType().contains(SemanticType.IDENTITY)));
    clearInvocations(reasoner);
    var property = select("test:Air");
    assertNull(property.getObservable());
    verify(reasoner, never()).resolveObservable("test:Oxygen within test:Air");
    assertTrue(property.getMatches().stream().anyMatch(m -> m.getId().equals("test:Volume")));
    assertTrue(property.getMatches().stream().noneMatch(m -> m.getId().equals("test:Temperature")));
    assertNotNull(select("test:Volume").getObservable());
    assertNull(select("of").getObservable());
    assertNotNull(select("test:Tree").getObservable());
    call(SemanticSearchRequest.Mode.UNDO);
    call(SemanticSearchRequest.Mode.UNDO);
    assertEquals("test:Oxygen within test:Air", call(SemanticSearchRequest.Mode.UNDO).getDeclaration());
    assertEquals("test:Oxygen within", call(SemanticSearchRequest.Mode.UNDO).getDeclaration());
    assertTrue(last.getMatches().stream().anyMatch(m -> m.getId().equals("test:Air")));
    assertEquals("test:Oxygen", call(SemanticSearchRequest.Mode.UNDO).getDeclaration());
  }

  @Test void configurationOfAdmitsQualityAndProcessIngredientsWithoutApplicationBearerBounds() {
    var configuration = concept("test:Terrain", SemanticType.OBSERVABLE, SemanticType.CONFIGURATION);
    concept("test:Elevation", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    concept("test:Erosion", SemanticType.OBSERVABLE, SemanticType.PROCESS);
    var region = concept("test:Region", SemanticType.OBSERVABLE, SemanticType.COUNTABLE, SemanticType.SUBJECT);
    when(reasoner.applicableObservables(configuration)).thenReturn(List.of(region));
    when(reasoner.inherent(configuration)).thenReturn(region); // Legacy projection is not a bearer.
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    valid.put("test:Terrain of test:Elevation", valid.get("test:Terrain"));
    valid.put("test:Terrain of test:Erosion", valid.get("test:Terrain"));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Terrain");
    var ingredients = select("of").getMatches().stream().map(SemanticMatch::getId).toList();
    assertTrue(ingredients.containsAll(List.of("test:Elevation", "test:Erosion")), ingredients.toString());
    assertNotNull(select("test:Elevation").getObservable());
  }

  @Test void clauseOperandIsResolvedOnlyOncePerRequest() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    var tree = concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    when(reasoner.inherent(reasoner.resolveConcept("test:Height"))).thenReturn(tree);
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    valid.put("test:Height of test:Tree", valid.get("test:Height"));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Height");
    clearInvocations(reasoner);
    select("of");
    verify(reasoner, times(1)).resolveObservable("test:Tree");
    clearInvocations(reasoner);
    select("test:Tree");
    verify(reasoner, never()).resolveObservable("test:Height of test:Tree");
  }

  @Test void appendingSuggestionsDoesNotRevalidateTheAcceptedPrefix() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    candidates.add(new SemanticMatch(BinarySemanticOperator.UNION));
    call(SemanticSearchRequest.Mode.TOKEN);
    clearInvocations(reasoner);
    var accepted = select("test:Height");
    assertNotNull(accepted.getObservable());
    assertTrue(accepted.getMatches().stream().anyMatch(m -> m.getId().equals("of")));
    verify(reasoner, never()).resolveObservable("test:Height");
    assertEquals("test:Height of", select("of").getDeclaration());
    assertEquals("test:Height", call(SemanticSearchRequest.Mode.UNDO).getDeclaration());
  }

  private final Reasoner reasoner = mock(Reasoner.class);
  private final List<SemanticMatch> candidates = new ArrayList<>();
  private final Map<String, Observable> valid = new HashMap<>();
  private int sequence;
  private SemanticSearchResponse last;
  private final SemanticSearchSession session;

  SemanticSearchSessionTest() {
    when(reasoner.resolveObservable(anyString())).thenAnswer(call -> valid.get(call.getArgument(0)));
    when(reasoner.satisfiable(any())).thenReturn(true);
    session = new SemanticSearchSession(reasoner, (text, scope, limit) -> candidates,
        versioned());
  }

  private static SemanticSearchRequest versioned() {
    var request = new SemanticSearchRequest();
    request.setValueExpressionVersion(1);
    return request;
  }

  @Test void legacyClientsDoNotReceiveOperatorProposals() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    candidates.add(new SemanticMatch(ValueOperator.GREATER));
    var legacy = new SemanticSearchSession(reasoner, (text, scope, limit) -> candidates, new SemanticSearchRequest());
    var first = legacy.handle(request(SemanticSearchRequest.Mode.TOKEN), 42);
    var head = request(SemanticSearchRequest.Mode.SELECT);
    head.setSelectedMatchId("test:Height");
    head.setMatchesRequestId(first.getRequestId());
    assertTrue(legacy.handle(head, 42).getMatches().stream().noneMatch(m -> m.getValueOperator() != null));
  }

  @Test void queryingDoesNotEditAndSelectionRequiresCurrentProposalList() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    var first = call(SemanticSearchRequest.Mode.TOKEN);
    assertEquals("", first.getDeclaration()); assertNull(first.getObservable());
    call(SemanticSearchRequest.Mode.TOKEN);
    var stale = request(SemanticSearchRequest.Mode.SELECT);
    stale.setSelectedMatchId("test:Height"); stale.setMatchesRequestId(first.getRequestId());
    var rejected = session.handle(stale, 42);
    assertFalse(rejected.getErrors().isEmpty()); assertEquals("", rejected.getDeclaration());
    last = rejected;
    var selected = select("test:Height");
    assertEquals("test:Height", selected.getDeclaration()); assertNotNull(selected.getObservable());
  }

  @Test void parenthesesMustCloseAndUndoRestoresTheirState() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    valid.put("( test:Height )", valid.get("test:Height"));
    call(SemanticSearchRequest.Mode.TOKEN); call(SemanticSearchRequest.Mode.OPEN_SCOPE);
    var inner = select("test:Height");
    assertNull(inner.getObservable()); assertEquals(1, inner.getParenthesisDepth());
    assertTrue(inner.isCanCloseScope());
    assertNotNull(call(SemanticSearchRequest.Mode.CLOSE_SCOPE).getObservable());
    var undone = call(SemanticSearchRequest.Mode.UNDO);
    assertNull(undone.getObservable()); assertTrue(undone.isCanCloseScope());
    call(SemanticSearchRequest.Mode.UNDO);
    assertFalse(call(SemanticSearchRequest.Mode.CLOSE_SCOPE).getErrors().isEmpty());
    assertEquals("(", last.getDeclaration());
  }

  @Test void clausesConstrainOperandsAndNeverAcceptInvalidCompletion() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    valid.put("test:Height of test:Tree", valid.get("test:Height"));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Height");
    var clause = select("of"); assertNull(clause.getObservable());
    assertTrue(clause.getMatches().stream().noneMatch(m -> m.getId().equals("test:Height")));
    assertNotNull(select("test:Tree").getObservable());
  }

  @Test void unaryOperandCategoriesUseLanguageMetadata() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    candidates.add(new SemanticMatch(UnarySemanticOperator.COUNT));
    valid.put("count of test:Tree", valid.get("test:Height"));
    call(SemanticSearchRequest.Mode.TOKEN);
    var operand = select("count of");
    assertTrue(operand.getMatches().stream().noneMatch(m -> m.getId().equals("test:Height")));
    assertNotNull(select("test:Tree").getObservable());
  }

  @Test void valueOperatorsRequireAValueAndRejectInjectedExpressions() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    candidates.add(new SemanticMatch(ValueOperator.GREATER));
    var filtered = mock(Observable.class, org.mockito.AdditionalAnswers.delegatesTo(valid.get("test:Height")));
    var operand = new ValueExpression.Operand(ValueExpression.Kind.NUMBER, "5", "5", null, null);
    var expression = new ValueExpression(ValueExpression.VERSION, "test:Height > 5", List.of(
        new ValueExpression.Operation("semantics", 0, ValueOperator.GREATER, operand, 0, 0)));
    doReturn(expression).when(filtered).getValueExpression();
    valid.put("test:Height > 5", filtered);
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Height");
    var operator = select(">"); assertTrue(operator.isAcceptsValue()); assertNull(operator.getObservable());
    var bad = request(SemanticSearchRequest.Mode.VALUE); bad.setQueryString("5 of test:Tree");
    assertFalse(session.handle(bad, 42).getErrors().isEmpty());
    var good = request(SemanticSearchRequest.Mode.VALUE); good.setQueryString("5");
    assertNotNull(session.handle(good, 42).getObservable());
    assertTrue(call(SemanticSearchRequest.Mode.UNDO).isAcceptsValue());
  }

  @Test void binaryOperatorsUseLanguageSpellingAndMatchingCategories() {
    concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    candidates.add(new SemanticMatch(BinarySemanticOperator.UNION));
    valid.put("test:Tree or test:Tree", valid.get("test:Tree"));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Tree"); select("or");
    assertNotNull(select("test:Tree").getObservable());
    assertEquals("or", StyledKimToken.create(BinarySemanticOperator.UNION).getValue());
  }

  @Test void rejectedUnsatisfiableCandidatesAndOutOfOrderRequestsDoNotMutate() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Height");
    var stale = new SemanticSearchRequest(); stale.setRequestId(1); stale.setSearchMode(SemanticSearchRequest.Mode.UNDO);
    var result = session.handle(stale, 42);
    assertEquals("test:Height", result.getDeclaration()); assertFalse(result.getErrors().isEmpty());
    call(SemanticSearchRequest.Mode.UNDO);
    when(reasoner.satisfiable(any())).thenReturn(false);
    assertTrue(call(SemanticSearchRequest.Mode.TOKEN).getMatches().stream()
        .noneMatch(match -> match.getMatchType() == SemanticMatch.Type.CONCEPT));
  }

  @Test void constraintsHandleNestedNegationAndUnknownArgumentsSafely() {
    var quality = concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    assertTrue(SemanticScope.Constraint.not(SemanticType.ABSTRACT).matches(quality));
    assertFalse(SemanticScope.Constraint.not(SemanticType.QUALITY).matches(quality));
    assertTrue(SemanticScope.Constraint.of(SemanticType.QUALITY,
        SemanticScope.Constraint.not(SemanticType.ABSTRACT)).matches(quality));
    assertFalse(SemanticScope.Constraint.of("unknown constraint").matches(quality));
  }

  @Test void duringUsesTheSharedValidatorRuleRatherThanTheBroaderLexicalEnum() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    concept("test:Growth", SemanticType.OBSERVABLE, SemanticType.PROCESS);
    concept("test:Storm", SemanticType.OBSERVABLE, SemanticType.EVENT);
    candidates.add(new SemanticMatch(SemanticLexicalElement.DURING));
    valid.put("test:Height during test:Storm", valid.get("test:Height"));
    valid.put("test:Height during test:Growth", valid.get("test:Height"));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Height");
    var response = select("during");
    assertTrue(response.getMatches().stream().anyMatch(m -> m.getId().equals("test:Storm")));
    assertTrue(response.getMatches().stream().noneMatch(m -> m.getId().equals("test:Growth")));
  }

  @Test void numericExponentsAreBoundedBeforeExpansion() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    candidates.add(new SemanticMatch(ValueOperator.GREATER));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Height"); select(">");
    var request = request(SemanticSearchRequest.Mode.VALUE); request.setQueryString("1e999999999");
    var response = session.handle(request, 42);
    assertFalse(response.getErrors().isEmpty()); assertEquals("test:Height >", response.getDeclaration());
  }

  @Test void eachBuildsAnExplicitCollectiveAndUndoRestoresThePendingQualifier() {
    var tree = concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    valid.put("each test:Tree", collective("each test:Tree", tree));
    call(SemanticSearchRequest.Mode.TOKEN);
    var qualifier = select("each");
    assertEquals("each", qualifier.getDeclaration()); assertNull(qualifier.getObservable());
    assertTrue(qualifier.getMatches().stream().noneMatch(m -> m.getId().equals("each") || m.getId().equals("test:Height")));
    var completed = select("test:Tree");
    assertTrue(completed.getErrors().isEmpty());
    assertTrue(completed.getObservable().getSemantics().isCollective());
    assertEquals("each", call(SemanticSearchRequest.Mode.UNDO).getDeclaration());
    assertEquals("", call(SemanticSearchRequest.Mode.UNDO).getDeclaration());
  }

  @Test void eachAppliesToTheInherentWithoutMakingTheQualityCollective() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    var tree = concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    valid.put("each test:Tree", collective("each test:Tree", tree));
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    valid.put("test:Height of each test:Tree", valid.get("test:Height"));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Height"); select("of");
    assertTrue(last.getMatches().stream().anyMatch(m -> m.getId().equals("each")));
    select("each");
    var completed = select("test:Tree");
    assertEquals("test:Height of each test:Tree", completed.getDeclaration());
    assertNotNull(completed.getObservable());
    assertFalse(completed.getObservable().getSemantics().isCollective());
  }

  @Test void eachWorksInsideAnInherentGroupAndCannotBeRepeated() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    var tree = concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    valid.put("each test:Tree", collective("each test:Tree", tree));
    valid.put("test:Height of ( each test:Tree )", valid.get("test:Height"));
    valid.put("( each test:Tree )", valid.get("each test:Tree"));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Height"); select("of");
    call(SemanticSearchRequest.Mode.OPEN_SCOPE); select("each");
    var duplicate = select("each");
    assertFalse(duplicate.getErrors().isEmpty());
    assertEquals("test:Height of ( each", duplicate.getDeclaration());
    select("test:Tree");
    assertNotNull(call(SemanticSearchRequest.Mode.CLOSE_SCOPE).getObservable());
  }

  @Test void consecutiveOpeningParenthesesAreNotProposedOrAccepted() {
    call(SemanticSearchRequest.Mode.TOKEN);
    assertTrue(call(SemanticSearchRequest.Mode.OPEN_SCOPE).getErrors().isEmpty());
    assertFalse(last.isCanOpenScope());
    var repeated = call(SemanticSearchRequest.Mode.OPEN_SCOPE);
    assertFalse(repeated.getErrors().isEmpty()); assertEquals("(", repeated.getDeclaration());
  }

  @Test void inheritedInherencyFiltersCandidatesAndIsExplainedWhileClauseIsPending() {
    var height = concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    var tree = concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.COUNTABLE, SemanticType.SUBJECT);
    var oak = concept("test:Oak", SemanticType.OBSERVABLE, SemanticType.COUNTABLE, SemanticType.SUBJECT);
    concept("test:Rock", SemanticType.OBSERVABLE, SemanticType.COUNTABLE, SemanticType.SUBJECT);
    when(reasoner.inherent(height)).thenReturn(tree);
    when(reasoner.is(oak, tree)).thenReturn(true);
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    for (String name : List.of("Tree", "Oak", "Rock")) valid.put("test:Height of test:" + name, valid.get("test:Height"));
    call(SemanticSearchRequest.Mode.TOKEN); var chosen = select("test:Height");
    assertTrue(chosen.getClauses().getFirst().isInherited());
    assertSame(tree, chosen.getClauses().getFirst().getFiller());
    var pending = select("of");
    assertSame(height, pending.getCurrentConcept());
    assertTrue(pending.getMatches().stream().anyMatch(m -> m.getId().equals("test:Oak")));
    assertFalse(pending.getMatches().stream().anyMatch(m -> m.getId().equals("test:Rock")));
    assertNotNull(select("test:Oak").getObservable());
    call(SemanticSearchRequest.Mode.UNDO);
    assertFalse(select("test:Rock").getErrors().isEmpty());
    var grouped = call(SemanticSearchRequest.Mode.OPEN_SCOPE);
    assertTrue(grouped.getMatches().stream().anyMatch(m -> m.getId().equals("test:Oak")));
    assertFalse(grouped.getMatches().stream().anyMatch(m -> m.getId().equals("test:Rock")));
  }

  @Test void predicateCanBeQualifiedButIsNotReadyWithoutAnInherent() {
    var species = concept("test:Species", SemanticType.PREDICATE, SemanticType.IDENTITY);
    var tree = concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    var qualified = concept("test:Species of test:Tree", SemanticType.PREDICATE, SemanticType.IDENTITY);
    when(reasoner.inherent(qualified)).thenReturn(tree);
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    call(SemanticSearchRequest.Mode.TOKEN);
    var bare = select("test:Species");
    assertSame(species, bare.getCurrentConcept()); assertNull(bare.getObservable());
    select("of");
    assertNotNull(select("test:Tree").getObservable());
    call(SemanticSearchRequest.Mode.UNDO);
    var height = concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    var transformation = concept("test:Species of test:Height", SemanticType.PREDICATE, SemanticType.IDENTITY);
    when(reasoner.inherent(transformation)).thenReturn(height);
    call(SemanticSearchRequest.Mode.TOKEN);
    assertNotNull(select("test:Height").getObservable());
  }

  @Test void nonInherentClauseAlsoUsesItsOntologyBound() {
    var event = concept("test:Event", SemanticType.OBSERVABLE, SemanticType.EVENT);
    var cause = concept("test:Cause", SemanticType.OBSERVABLE, SemanticType.EVENT);
    concept("test:Other", SemanticType.OBSERVABLE, SemanticType.EVENT);
    when(reasoner.directCausant(event)).thenReturn(cause);
    when(reasoner.causant(event)).thenReturn(cause);
    candidates.add(new SemanticMatch(SemanticLexicalElement.CAUSED_BY));
    valid.put("test:Event caused by test:Cause", valid.get("test:Event"));
    valid.put("test:Event caused by test:Other", valid.get("test:Event"));
    call(SemanticSearchRequest.Mode.TOKEN);
    assertFalse(select("test:Event").getClauses().getFirst().isInherited());
    var pending = select("caused by");
    assertFalse(pending.getMatches().stream().anyMatch(m -> m.getId().equals("test:Other")));
    assertNotNull(select("test:Cause").getObservable());
  }

  @Test void linkingRequiresBothEndpointsAndChecksTheirBounds() {
    var relationship = concept("test:Connection", SemanticType.OBSERVABLE, SemanticType.RELATIONSHIP, SemanticType.COUNTABLE);
    var source = concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    var target = concept("test:Rock", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    when(reasoner.relationshipSource(relationship)).thenReturn(source);
    when(reasoner.relationshipTarget(relationship)).thenReturn(target);
    candidates.add(new SemanticMatch(SemanticLexicalElement.LINKING));
    candidates.add(new SemanticMatch(SemanticLexicalElement.TO));
    valid.put("test:Connection linking test:Tree to test:Rock", valid.get("test:Connection"));
    call(SemanticSearchRequest.Mode.TOKEN);
    var head = select("test:Connection");
    assertFalse(head.getMatches().stream().anyMatch(value -> value.getId().equals("to")));
    select("linking");
    assertFalse(last.getMatches().stream().anyMatch(value -> value.getId().equals("test:Rock")));
    var pending = select("test:Tree");
    assertTrue(pending.getErrors().isEmpty(), pending.getErrors().toString());
    assertNull(pending.getObservable());
    assertTrue(pending.getMatches().stream().anyMatch(value -> value.getId().equals("to")));
    select("to");
    assertFalse(last.getMatches().stream().anyMatch(value -> value.getId().equals("test:Tree")));
    var completed = select("test:Rock");
    assertTrue(completed.getErrors().isEmpty(), completed.getErrors().toString());
    assertNotNull(completed.getObservable());
    assertNull(call(SemanticSearchRequest.Mode.UNDO).getObservable());
    assertNull(call(SemanticSearchRequest.Mode.UNDO).getObservable());
  }

  @Test void predicatePrefixesKeepTheRequiredSubstantialInScope() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    var red = concept("test:Red", SemanticType.PREDICATE, SemanticType.ATTRIBUTE);
    concept("test:Old", SemanticType.PREDICATE, SemanticType.ATTRIBUTE);
    when(reasoner.resolveConcept("(test:Red) and (test:Old)")).thenReturn(red);
    concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    // A permissive resolver can return something for this incomplete prefix: it must
    // still not consume the substantial operand or erase its candidate category.
    valid.put("test:Height of test:Red", valid.get("test:Height"));
    valid.put("test:Red test:Old", valid.get("test:Red"));
    valid.put("test:Red test:Tree", valid.get("test:Tree"));
    valid.put("test:Red test:Old test:Tree", valid.get("test:Tree"));
    valid.put("test:Height of test:Red test:Tree", valid.get("test:Height"));
    valid.put("test:Height of test:Red test:Old test:Tree", valid.get("test:Height"));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Height"); select("of");
    var prefix = select("test:Red");
    assertNull(prefix.getObservable());
    assertTrue(prefix.getMatches().stream().anyMatch(value -> value.getId().equals("test:Tree")));
    assertTrue(prefix.getMatches().stream().anyMatch(value -> value.getId().equals("test:Old")));
    select("test:Old");
    assertNotNull(select("test:Tree").getObservable());
    assertNull(call(SemanticSearchRequest.Mode.UNDO).getObservable());
    assertTrue(last.getMatches().stream().anyMatch(value -> value.getId().equals("test:Tree")));
  }

  @Test void disjointPredicatesAreExcludedBeforeAHeadIsEntered() {
    var red = concept("test:Red", SemanticType.PREDICATE, SemanticType.ATTRIBUTE);
    concept("test:Blue", SemanticType.PREDICATE, SemanticType.ATTRIBUTE);
    concept("test:Old", SemanticType.PREDICATE, SemanticType.ATTRIBUTE);
    when(reasoner.resolveConcept("(test:Red) and (test:Old)")).thenReturn(red);
    var impossible = mock(Concept.class);
    when(impossible.is(SemanticType.NOTHING)).thenReturn(true);
    when(reasoner.resolveConcept("(test:Red) and (test:Blue)")).thenReturn(impossible);
    call(SemanticSearchRequest.Mode.TOKEN);
    var prefix = select("test:Red");
    assertFalse(prefix.getMatches().stream().anyMatch(value -> value.getId().equals("test:Blue")));
    assertTrue(prefix.getMatches().stream().anyMatch(value -> value.getId().equals("test:Old")));
    assertFalse(select("test:Blue").getErrors().isEmpty());
    assertTrue(call(SemanticSearchRequest.Mode.UNDO).getMatches().stream()
        .anyMatch(value -> value.getId().equals("test:Blue")));
  }

  @Test void identitiesKeepObservableHeadsAndOnlyAllowDifferentTraitFamilies() {
    var oak = concept("test:Oak", SemanticType.PREDICATE, SemanticType.IDENTITY);
    var pine = concept("test:Pine", SemanticType.PREDICATE, SemanticType.IDENTITY);
    var nativeIdentity = concept("test:Native", SemanticType.PREDICATE, SemanticType.IDENTITY);
    concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    when(reasoner.lexicalRoot(oak)).thenReturn(oak);
    when(reasoner.lexicalRoot(pine)).thenReturn(oak);
    when(reasoner.lexicalRoot(nativeIdentity)).thenReturn(nativeIdentity);
    // Even a satisfiable intersection cannot justify two traits from one family.
    when(reasoner.resolveConcept("(test:Oak) and (test:Pine)")).thenReturn(oak);
    when(reasoner.resolveConcept("(test:Oak) and (test:Native)")).thenReturn(oak);
    valid.put("test:Oak test:Tree", valid.get("test:Tree"));
    valid.put("test:Oak test:Native test:Tree", valid.get("test:Tree"));
    call(SemanticSearchRequest.Mode.TOKEN);
    var prefix = select("test:Oak");
    assertTrue(prefix.getMatches().stream().anyMatch(m -> m.getId().equals("test:Tree")));
    assertTrue(prefix.getMatches().stream().anyMatch(m -> m.getId().equals("test:Native")));
    assertFalse(prefix.getMatches().stream().anyMatch(m -> m.getId().equals("test:Pine")));
    assertFalse(prefix.getMatches().stream().anyMatch(m -> m.getId().equals("test:Oak")));
    var chain = select("test:Native");
    assertTrue(chain.getErrors().isEmpty(), chain.getErrors().toString());
    assertTrue(chain.getMatches().stream().anyMatch(m -> m.getId().equals("test:Tree")));
    assertNotNull(select("test:Tree").getObservable());
    assertTrue(call(SemanticSearchRequest.Mode.UNDO).getMatches().stream()
        .anyMatch(m -> m.getId().equals("test:Tree")));
  }

  @Test void substantialClausesFilterUnaryOperatorsByTheirResultCategory() {
    for (var clause : List.of(SemanticLexicalElement.OF, SemanticLexicalElement.WITH,
        SemanticLexicalElement.ADJACENT_TO, SemanticLexicalElement.LINKING)) {
      var fixture = new SemanticSearchSessionTest();
      fixture.concept("test:Connection", SemanticType.OBSERVABLE, SemanticType.RELATIONSHIP, SemanticType.COUNTABLE);
      fixture.candidates.add(new SemanticMatch(clause));
      for (var operator : UnarySemanticOperator.values()) fixture.candidates.add(new SemanticMatch(operator));
      fixture.call(SemanticSearchRequest.Mode.TOKEN);
      fixture.select("test:Connection");
      fixture.select(clause.declaration[0]);
      fixture.assertSubstantialOperators();
      fixture.call(SemanticSearchRequest.Mode.OPEN_SCOPE);
      fixture.assertSubstantialOperators();
    }
  }

  @Test void linkingTargetAlsoExcludesDependentProducingOperators() {
    concept("test:Connection", SemanticType.OBSERVABLE, SemanticType.RELATIONSHIP, SemanticType.COUNTABLE);
    concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    candidates.add(new SemanticMatch(SemanticLexicalElement.LINKING));
    candidates.add(new SemanticMatch(SemanticLexicalElement.TO));
    for (var operator : UnarySemanticOperator.values()) candidates.add(new SemanticMatch(operator));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Connection"); select("linking");
    select("test:Tree"); select("to");
    assertSubstantialOperators();
  }

  @Test void dependentProducingOperatorsRemainAvailableAtRootAndInCompatibleClauses() {
    concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    candidates.add(new SemanticMatch(SemanticLexicalElement.FOR));
    candidates.add(new SemanticMatch(UnarySemanticOperator.COUNT));
    candidates.add(new SemanticMatch(UnarySemanticOperator.CHANGE));
    call(SemanticSearchRequest.Mode.TOKEN);
    assertTrue(last.getMatches().stream().anyMatch(value -> value.getId().equals("count of")));
    select("test:Tree"); select("for");
    assertTrue(last.getMatches().stream().anyMatch(value -> value.getId().equals("count of")));
    assertTrue(last.getMatches().stream().anyMatch(value -> value.getId().equals("change in")));
  }

  private void assertSubstantialOperators() {
    assertTrue(last.getErrors().isEmpty(), last.getErrors().toString());
    for (var operator : UnarySemanticOperator.values()) {
      var types = operator.apply(Set.of());
      if (types != null && (types.contains(SemanticType.QUALITY) || types.contains(SemanticType.PROCESS)))
        assertFalse(last.getMatches().stream().anyMatch(value -> value.getUnaryOperator() == operator), operator.name());
    }
    assertTrue(last.getMatches().stream().anyMatch(value -> value.getUnaryOperator() == UnarySemanticOperator.CHANGED));
    assertTrue(last.getMatches().stream().anyMatch(value -> value.getUnaryOperator() == UnarySemanticOperator.NOT));
    assertFalse(select("count of").getErrors().isEmpty());
    call(SemanticSearchRequest.Mode.TOKEN);
  }

  @Test void predicateApplicabilityFiltersHeadsIncludingInsideClauses() {
    var red = concept("test:Red", SemanticType.PREDICATE, SemanticType.ATTRIBUTE);
    var tree = concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    concept("test:Rock", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    when(reasoner.applicableObservables(red)).thenReturn(List.of(tree));
    valid.put("test:Red test:Tree", valid.get("test:Tree"));
    valid.put("test:Red test:Rock", valid.get("test:Rock"));
    valid.put("test:Height of test:Red test:Tree", valid.get("test:Height"));
    valid.put("test:Height of test:Red test:Rock", valid.get("test:Height"));
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Red");
    assertTrue(last.getMatches().stream().anyMatch(value -> value.getId().equals("test:Tree")));
    assertFalse(last.getMatches().stream().anyMatch(value -> value.getId().equals("test:Rock")));
    call(SemanticSearchRequest.Mode.UNDO); select("test:Height"); select("of"); select("test:Red");
    assertTrue(last.getMatches().stream().anyMatch(value -> value.getId().equals("test:Tree")));
    assertFalse(last.getMatches().stream().anyMatch(value -> value.getId().equals("test:Rock")));
    assertNotNull(select("test:Tree").getObservable());
  }

  @Test void dependentApplicabilityFiltersInherencyInAdditionToExistingBounds() {
    var height = concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    var tree = concept("test:Tree", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    var oak = concept("test:Oak", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    concept("test:Rock", SemanticType.OBSERVABLE, SemanticType.SUBJECT, SemanticType.COUNTABLE);
    when(reasoner.inherent(height)).thenReturn(tree);
    when(reasoner.applicableObservables(height)).thenReturn(List.of(oak));
    when(reasoner.is(oak, tree)).thenReturn(true);
    for (String name : List.of("Tree", "Oak", "Rock")) valid.put("test:Height of test:" + name, valid.get("test:Height"));
    candidates.add(new SemanticMatch(SemanticLexicalElement.OF));
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Height"); select("of");
    assertTrue(last.getMatches().stream().anyMatch(value -> value.getId().equals("test:Oak")));
    assertFalse(last.getMatches().stream().anyMatch(value -> value.getId().equals("test:Tree")));
    assertFalse(last.getMatches().stream().anyMatch(value -> value.getId().equals("test:Rock")));
    assertNotNull(select("test:Oak").getObservable());
  }

  private Observable collective(String urn, Concept base) {
    var concept = new org.integratedmodelling.common.knowledge.ConceptImpl();
    concept.setUrn(urn); concept.setType(base.getType()); concept.setCollective(true);
    var observable = new org.integratedmodelling.common.knowledge.ObservableImpl();
    observable.setUrn(urn); observable.setSemantics(concept);
    return observable;
  }

  @Test void tokenSearchDoesNotRevalidateTheAlreadyConfirmedExpression() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    call(SemanticSearchRequest.Mode.TOKEN); select("test:Height");
    candidates.clear();
    clearInvocations(reasoner);
    call(SemanticSearchRequest.Mode.TOKEN);
    verify(reasoner, never()).resolveObservable(anyString());
  }

  @Test void choosingAValidatedProposalDoesNotResolveItAgain() {
    concept("data:Normalized", SemanticType.PREDICATE, SemanticType.ATTRIBUTE);
    call(SemanticSearchRequest.Mode.TOKEN);
    candidates.clear();
    clearInvocations(reasoner);
    assertEquals("data:Normalized", select("data:Normalized").getDeclaration());
    verify(reasoner, never()).resolveObservable(anyString());
    verify(reasoner, never()).resolveConcept(anyString());
    assertEquals("", call(SemanticSearchRequest.Mode.UNDO).getDeclaration());
  }

  @Test void newerQueryStopsOlderScanWithoutDiscardingTheCompositionSession() throws Exception {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    candidates.add(new SemanticMatch(ValueOperator.GREATER));
    var started = new java.util.concurrent.CountDownLatch(1);
    var concurrent = new SemanticSearchSession(reasoner, (text, scope, limit) -> {
      if (text.equals("slow")) {
        started.countDown();
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
          scope.checkSearchCancelled();
          try { Thread.sleep(5); } catch (InterruptedException ex) { throw new IllegalStateException(ex); }
        }
        throw new IllegalStateException("Old query was not cancelled");
      }
      return candidates;
    }, versioned());
    var initial = concurrent.handle(request(SemanticSearchRequest.Mode.TOKEN), 42);
    var head = request(SemanticSearchRequest.Mode.SELECT);
    head.setSelectedMatchId("test:Height"); head.setMatchesRequestId(initial.getRequestId());
    assertEquals("test:Height", concurrent.handle(head, 42).getDeclaration());
    var worker = java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var old = request(SemanticSearchRequest.Mode.TOKEN); old.setQueryString("slow");
      var first = worker.submit(() -> concurrent.handle(old, 42));
      assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS));
      var fresh = request(SemanticSearchRequest.Mode.TOKEN); fresh.setQueryString("height");
      var latest = worker.submit(() -> concurrent.handle(fresh, 42)).get(2, java.util.concurrent.TimeUnit.SECONDS);
      var abandoned = first.get(2, java.util.concurrent.TimeUnit.SECONDS);
      assertEquals(List.of("Superseded by a newer search."), abandoned.getErrors());
      assertEquals("test:Height", abandoned.getDeclaration());
      assertEquals("test:Height", latest.getDeclaration());
      assertTrue(latest.getMatches().stream().anyMatch(match -> match.getId().equals(">")));
      var select = request(SemanticSearchRequest.Mode.SELECT);
      select.setMatchesRequestId(latest.getRequestId()); select.setSelectedMatchId(">");
      assertEquals("test:Height >", concurrent.handle(select, 42).getDeclaration());
      assertEquals("test:Height", concurrent.handle(request(SemanticSearchRequest.Mode.UNDO), 42).getDeclaration());
    } finally { worker.shutdownNow(); }
  }

  @Test void newerQueryDoesNotCancelAnInsertion() throws Exception {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    var started = new java.util.concurrent.CountDownLatch(1);
    var release = new java.util.concurrent.CountDownLatch(1);
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var concurrent = new SemanticSearchSession(reasoner, (text, scope, limit) -> {
      if (calls.incrementAndGet() == 2) {
        started.countDown();
        while (release.getCount() > 0) {
          scope.checkSearchCancelled();
          try { release.await(5, java.util.concurrent.TimeUnit.MILLISECONDS); }
          catch (InterruptedException ex) { throw new IllegalStateException(ex); }
        }
      }
      return candidates;
    }, versioned());
    var initial = concurrent.handle(request(SemanticSearchRequest.Mode.TOKEN), 42);
    var select = request(SemanticSearchRequest.Mode.SELECT);
    select.setSelectedMatchId("test:Height"); select.setMatchesRequestId(initial.getRequestId());
    var worker = java.util.concurrent.Executors.newFixedThreadPool(2);
    try {
      var insertion = worker.submit(() -> concurrent.handle(select, 42));
      assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS));
      var fresh = request(SemanticSearchRequest.Mode.TOKEN); fresh.setQueryString("slope");
      var query = worker.submit(() -> concurrent.handle(fresh, 42));
      var registeredField = SemanticSearchSession.class.getDeclaredField("latestRequestId");
      registeredField.setAccessible(true);
      var registered = (java.util.concurrent.atomic.AtomicInteger) registeredField.get(concurrent);
      long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
      while (registered.get() < fresh.getRequestId() && System.nanoTime() < deadline) Thread.sleep(5);
      assertEquals(fresh.getRequestId(), registered.get());
      assertFalse(insertion.isDone(), "A newer query cancelled the pending insertion");
      release.countDown();
      var inserted = insertion.get(2, java.util.concurrent.TimeUnit.SECONDS);
      assertEquals("test:Height", inserted.getDeclaration()); assertTrue(inserted.getErrors().isEmpty());
      assertEquals("test:Height", query.get(2, java.util.concurrent.TimeUnit.SECONDS).getDeclaration());
    } finally { release.countDown(); worker.shutdownNow(); }
  }

  @Test void suggestionFailureAfterAnEditStillReturnsCommittedStateAndAllowsUndo() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    var fail = new java.util.concurrent.atomic.AtomicBoolean(false);
    var recovering = new SemanticSearchSession(reasoner, (text, scope, limit) -> {
      if (fail.get()) throw new IllegalStateException("Index unavailable");
      return candidates;
    }, new SemanticSearchRequest());
    var first = recovering.handle(request(SemanticSearchRequest.Mode.TOKEN), 42);
    fail.set(true);
    var selection = request(SemanticSearchRequest.Mode.SELECT);
    selection.setSelectedMatchId("test:Height"); selection.setMatchesRequestId(first.getRequestId());
    var selected = recovering.handle(selection, 42);
    assertEquals("test:Height", selected.getDeclaration()); assertTrue(selected.isCanUndo());
    assertNotNull(selected.getObservable()); assertFalse(selected.getErrors().isEmpty());
    var undone = recovering.handle(request(SemanticSearchRequest.Mode.UNDO), 42);
    assertEquals("", undone.getDeclaration()); assertFalse(undone.isCanUndo());
  }

  @Test void failedConceptLookupDoesNotMakeOtherSuggestionsUnusable() {
    concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    concept("test:Missing", SemanticType.OBSERVABLE, SemanticType.SUBJECT);
    when(reasoner.resolveConcept("test:Missing")).thenThrow(new IllegalStateException("Lookup unavailable"));
    var result = call(SemanticSearchRequest.Mode.TOKEN);
    assertTrue(result.getMatches().stream().anyMatch(match -> match.getId().equals("test:Height")));
    assertFalse(result.getErrors().isEmpty());
    assertEquals("test:Height", select("test:Height").getDeclaration());
  }

  @Test void documentationFailureStillReturnsUndoableExpression() {
    var concept = concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    call(SemanticSearchRequest.Mode.TOKEN);
    when(reasoner.directGoal(concept)).thenThrow(new IllegalStateException("Documentation unavailable"));
    var selected = select("test:Height");
    assertEquals("test:Height", selected.getDeclaration()); assertTrue(selected.isCanUndo());
    assertFalse(selected.getErrors().isEmpty());
    assertEquals("", call(SemanticSearchRequest.Mode.UNDO).getDeclaration());
  }

  @Test void authorityInsertionIsOneStyledUndoableStepAndRejectsStaleState() {
    var identity = concept("internal:Taxon", SemanticType.IDENTITY, SemanticType.PREDICATE);
    identity.getMetadata().put(org.integratedmodelling.klab.api.data.Metadata.DISPLAY_LABEL, "English oak");
    valid.put("TAXA:123", valid.get("internal:Taxon"));
    var resolver = mock(SemanticSearchSession.AuthorityResolver.class);
    when(resolver.resolve("TAXA", "123")).thenReturn(new SemanticSearchSession.AuthoritySelection(
        identity, "TAXA:123", List.of("taxonomy.species:Oak")));
    var composing = new SemanticSearchSession(reasoner, (text, scope, limit) -> List.of(),
        new SemanticSearchRequest(), new SemanticClauseSupport(reasoner), resolver);
    var initial = composing.handle(request(SemanticSearchRequest.Mode.TOKEN), 42);
    var insert = request(SemanticSearchRequest.Mode.IDENTITY);
    insert.setAuthority("TAXA"); insert.setIdentityCode("123"); insert.setMatchesRequestId(initial.getRequestId());
    var inserted = composing.handle(insert, 42);
    assertTrue(inserted.getErrors().isEmpty(), inserted.getErrors().toString());
    assertEquals("TAXA:123", inserted.getDeclaration()); assertTrue(inserted.isCanUndo());
    assertEquals("TAXA:123", inserted.getCode().getFirst().getValue());
    assertEquals("English oak", inserted.getCode().getFirst().getDisplayLabel());
    assertEquals(List.of("taxonomy.species:Oak"), inserted.getCode().getFirst().getAliases());
    assertEquals(List.of("taxonomy.species:Oak"), composing.handle(request(SemanticSearchRequest.Mode.TOKEN), 42)
        .getCode().getFirst().getAliases());
    var stale = request(SemanticSearchRequest.Mode.IDENTITY);
    stale.setAuthority("TAXA"); stale.setIdentityCode("123"); stale.setMatchesRequestId(initial.getRequestId());
    assertFalse(composing.handle(stale, 42).getErrors().isEmpty());
    verify(resolver, times(1)).resolve("TAXA", "123");
    assertEquals("", composing.handle(request(SemanticSearchRequest.Mode.UNDO), 42).getDeclaration());
  }

  @Test void unsatisfiableIdentityCannotRemainAsAnIncompletePredicate() {
    var identity = concept("internal:Taxon", SemanticType.IDENTITY, SemanticType.PREDICATE);
    when(reasoner.satisfiable(identity)).thenReturn(false);
    var composing = new SemanticSearchSession(reasoner, (text, scope, limit) -> List.of(),
        new SemanticSearchRequest(), new SemanticClauseSupport(reasoner),
        (authority, code) -> new SemanticSearchSession.AuthoritySelection(identity, "TAXA:123"));
    var initial = composing.handle(request(SemanticSearchRequest.Mode.TOKEN), 42);
    var insert = request(SemanticSearchRequest.Mode.IDENTITY); insert.setAuthority("TAXA");
    insert.setIdentityCode("123"); insert.setMatchesRequestId(initial.getRequestId());
    var result = composing.handle(insert, 42);
    assertFalse(result.getErrors().isEmpty()); assertEquals("", result.getDeclaration()); assertFalse(result.isCanUndo());
  }

  @Test void unavailableAndIncompatibleAuthorityInsertionsLeaveTheExpressionUntouched() {
    var height = concept("test:Height", SemanticType.OBSERVABLE, SemanticType.QUALITY);
    var identity = concept("internal:Taxon", SemanticType.IDENTITY, SemanticType.PREDICATE);
    var resolver = mock(SemanticSearchSession.AuthorityResolver.class);
    when(resolver.resolve("TAXA", "123")).thenReturn(new SemanticSearchSession.AuthoritySelection(identity, "TAXA:123"));
    when(resolver.resolve("TAXA", "missing")).thenThrow(new IllegalArgumentException("Unavailable"));
    var composing = new SemanticSearchSession(reasoner, (text, scope, limit) -> candidates,
        new SemanticSearchRequest(), new SemanticClauseSupport(reasoner), resolver);
    var initial = composing.handle(request(SemanticSearchRequest.Mode.TOKEN), 42);
    var select = request(SemanticSearchRequest.Mode.SELECT); select.setSelectedMatchId("test:Height");
    select.setMatchesRequestId(initial.getRequestId()); var previous = composing.handle(select, 42);
    for (var code : List.of("123", "missing")) {
      var insert = request(SemanticSearchRequest.Mode.IDENTITY); insert.setAuthority("TAXA");
      insert.setIdentityCode(code); insert.setMatchesRequestId(previous.getRequestId());
      previous = composing.handle(insert, 42);
      assertEquals("test:Height", previous.getDeclaration()); assertFalse(previous.getErrors().isEmpty());
    }
    assertEquals("", composing.handle(request(SemanticSearchRequest.Mode.UNDO), 42).getDeclaration());
  }

  private Concept concept(String urn, SemanticType... types) {
    Set<SemanticType> semantics = EnumSet.copyOf(List.of(types));
    var concept = mock(Concept.class);
    when(concept.getUrn()).thenReturn(urn); when(concept.getType()).thenReturn(semantics);
    when(concept.getMetadata()).thenReturn(org.integratedmodelling.klab.api.data.Metadata.create());
    when(concept.is(any(SemanticType.class))).thenAnswer(call -> semantics.contains(call.getArgument(0)));
    when(reasoner.resolveConcept(urn)).thenReturn(concept);
    var observable = mock(Observable.class);
    when(observable.getSemantics()).thenReturn(concept); when(observable.getUrn()).thenReturn(urn);
    when(observable.is(any(SemanticType.class))).thenAnswer(call -> semantics.contains(call.getArgument(0)));
    valid.put(urn, observable);
    var match = new SemanticMatch(SemanticMatch.Type.CONCEPT, semantics);
    match.setId(urn); match.setName(urn); candidates.add(match);
    return concept;
  }
  private SemanticSearchRequest request(SemanticSearchRequest.Mode mode) {
    var request = versioned(); request.setRequestId(++sequence); request.setSearchMode(mode);
    request.setMatchesRequestId(sequence - 1);
    return request;
  }
  private SemanticSearchResponse call(SemanticSearchRequest.Mode mode) {
    return last = session.handle(request(mode), 42);
  }
  private SemanticSearchResponse select(String id) {
    var request = request(SemanticSearchRequest.Mode.SELECT);
    request.setSelectedMatchId(id); request.setMatchesRequestId(last.getRequestId());
    return last = session.handle(request, 42);
  }
}
