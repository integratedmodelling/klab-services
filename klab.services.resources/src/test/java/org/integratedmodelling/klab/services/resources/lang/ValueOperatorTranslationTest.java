package org.integratedmodelling.klab.services.resources.lang;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.integratedmodelling.common.services.client.BaseServiceClient;
import org.integratedmodelling.common.services.client.ReasonerClient;
import org.integratedmodelling.common.utils.Utils;
import org.integratedmodelling.klab.api.ServicesAPI;
import org.integratedmodelling.klab.api.knowledge.ObservableBuildStrategy;
import java.util.EnumSet;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.common.lang.Axiom;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.UnarySemanticOperator;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticMatch;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchResponse;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchRequest;
import org.integratedmodelling.klab.api.services.reasoner.objects.SemanticSearchRequest.Mode;
import org.integratedmodelling.klab.api.services.resolver.objects.ResolutionRequest;
import org.integratedmodelling.klab.indexing.SemanticSearchSession;
import org.integratedmodelling.klab.services.reasoner.internal.SemanticsBuilder;
import org.integratedmodelling.klab.services.reasoner.owl.OWL;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.lang.kim.KimConcept;
import org.integratedmodelling.klab.api.lang.kim.KimModel;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard;
import org.integratedmodelling.klab.api.lang.kim.style.KimStyle;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.language.LanguageAdapter;
import org.integratedmodelling.klab.services.reasoner.ReasonerService;
import org.integratedmodelling.klab.services.reasoner.owl.Ontology;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.runtime.language.ModelValidationGate;
import org.integratedmodelling.languages.KimStandaloneSetup;
import org.integratedmodelling.languages.NamespaceSyntaxImpl;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.kim.Model;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.languages.ObservableStandaloneSetup;
import org.integratedmodelling.languages.ObservableSyntaxImpl;
import org.integratedmodelling.languages.api.ParsedObject;
import org.integratedmodelling.languages.api.SemanticSyntax.Type;
import org.integratedmodelling.languages.observable.ObservableSequence;
import org.integratedmodelling.languages.validation.BasicObservableValidationScope;
import org.integratedmodelling.languages.validation.LanguageValidationScope.ConceptDescriptor;
import org.junit.jupiter.api.Test;

class ValueOperatorTranslationTest {
  private static final String QUERY =
      "presence of (infrastructure:Building whose economics:MarketValue > 2000000.EUR@2015)"
          + " where probability of earth:Flood > 0.7";
  private static final IParser PARSER =
      new ObservableStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
  private static final BasicObservableValidationScope SCOPE = new BasicObservableValidationScope() {
    @Override public ConceptDescriptor getConceptDescriptor(String name) {
      Type type = switch (name) {
        case "test:Value" -> Type.ATTRIBUTE;
        case "test:Class" -> Type.CLASS;
        case "infrastructure:Building", "test:Region" -> Type.SUBJECT;
        case "economics:MarketValue" -> Type.MONETARY_VALUE;
        case "earth:Flood" -> Type.EVENT;
        default -> Type.LENGTH;
      };
      return new ConceptDescriptor(name.split(":")[0], name.split(":")[1], type, name, "",
          false, false, false, false);
    }
  };

  private static KimObservable parse(String source) {
    var parsed = PARSER.parse(new StringReader(source + ";"));
    assertFalse(parsed.hasSyntaxErrors(), source);
    var root = (ObservableSequence) parsed.getRootASTElement();
    var syntax = new ObservableSyntaxImpl(root.getObservables().getFirst().getSemantics(), SCOPE) {
      @Override protected void logWarning(ParsedObject target, EObject object,
          EStructuralFeature feature, String message) {}
      @Override protected void logError(ParsedObject target, EObject object,
          EStructuralFeature feature, String message) { fail(source + " " + message); }
    };
    return LanguageAdapter.INSTANCE.adaptObservable(
        syntax, "test", "project", KlabAsset.KnowledgeClass.ONTOLOGY);
  }

  @Test void operatorVocabularyMatchesTheLanguage() {
    var seen = EnumSet.noneOf(ValueOperator.class);
    for (var entry : SemanticSyntax.ValueOperator.values()) {
      var service = ValueOperator.getOperator(entry.kim());
      assertNotNull(service, entry.kim());
      assertTrue(seen.add(service), entry.kim());
      for (String alias : entry.aliases()) assertEquals(service, ValueOperator.getOperator(alias));
      assertEquals(entry.kim(), service.declaration);
      assertEquals(entry.arity(), service.nArguments, entry.kim());
    }
    assertEquals(EnumSet.allOf(ValueOperator.class), seen);
    assertEquals(ValueOperator.IS, ValueOperator.getOperator("="));
    assertEquals(ValueOperator.IS, ValueOperator.getOperator("only"));
    assertEquals("is", ValueOperator.IS.declaration);
  }

  private static void sameTree(KimConcept expected, KimConcept actual) {
    assertEquals(expected.getName(), actual.getName());
    assertEquals(expected.getSemanticModifier(), actual.getSemanticModifier());
    assertEquals(expected.getUrn(), actual.getUrn());
    if (expected.getObservable() != null) sameTree(expected.getObservable(), actual.getObservable());
    else assertNull(actual.getObservable());
    assertEquals(expected.getValueOperators().size(), actual.getValueOperators().size());
    for (int i = 0; i < expected.getValueOperators().size(); i++) {
      var a = expected.getValueOperators().get(i);
      var b = actual.getValueOperators().get(i);
      assertEquals(a.getFirst(), b.getFirst());
      if (a.getSecond() instanceof KimObservable nested) {
        sameTree(nested.getSemantics(), assertInstanceOf(KimObservable.class, b.getSecond()).getSemantics());
      } else if (a.getSecond() instanceof KimConcept concept) {
        sameTree(concept, assertInstanceOf(KimConcept.class, b.getSecond()));
      } else if (a.getSecond() instanceof Number value) {
        // Untyped JSON integers may be widened to long.
        assertEquals(value.doubleValue(), assertInstanceOf(Number.class, b.getSecond()).doubleValue());
      } else if (a.getSecond() != null) {
        assertEquals(a.getSecond().getClass(), b.getSecond().getClass());
        assertEquals(a.getSecond().toString(), b.getSecond().toString());
      } else assertNull(b.getSecond());
    }
  }

  @Test void urnFormattedSourceAndJsonPreserveOrderedOccurrencesAndOwners() throws Exception {
    var mapper = JacksonConfiguration.newObjectMapper();
    for (String source : List.of(QUERY, "probability of earth:Flood > 0.7",
        "(test:Height of test:Region) > 5.m", "(test:Height by test:Region) averaged",
        "infrastructure:Building whose test:Height > 1 where test:Height > 2",
        "(infrastructure:Building whose test:Height > 1) where test:Height > 2",
        "test:Height > 1 > 1", "test:Height plus 1 times 2 minus 3 over 4",
        "test:Height is test:Value", "test:Height == test:Height", "test:Height != test:Height",
        "test:Height != 2.m", "test:Height >= 1", "test:Height < 1", "test:Height <= 1",
        "test:Height summed", "test:Height total", "test:Height exists", "test:Height when earth:Flood",
        "test:Height down to test:Class", "infrastructure:Building without test:Height")) {
      var observable = parse(source);
      assertTrue(observable.getValueOperators().isEmpty(), source);
      var semantics = observable.getSemantics();
      assertFalse(semantics.getValueOperators().isEmpty(), source);
      var json = mapper.writerFor(KimObservable.class).writeValueAsBytes(observable);
      var copy = mapper.readValue(json, KimObservable.class);
      sameTree(semantics, copy.getSemantics());
      var projected = ValueExpression.project(observable);
      assertNotNull(projected.expression(), source);
      assertFalse(ValueOperatorGuard.hasOperators(projected.base()), source);
      assertEquals(projected.expression(), ValueExpression.project(copy).expression(), source);
      assertEquals(projected.expression(), ValueExpression.project(parse(observable.getUrn())).expression(), source);
      sameTree(semantics, parse(observable.getUrn()).getSemantics());
      sameTree(semantics, parse(copy.format(new KimStyle.PlainCodeAppender())).getSemantics());
    }
  }

  @Test void formatterKeepsMediationAndFormalNameSeparateFromTheThreshold() {
    var source = parse("test:Height > 5.km in m named h");
    var copy = parse(source.format(new KimStyle.PlainCodeAppender()));
    assertEquals(source.getUrn(), copy.getUrn());
    assertEquals("h", copy.getFormalName());
    sameTree(source.getSemantics(), copy.getSemantics());
  }

  @Test void nestedConditionsRetainMonetaryAndProbabilityTypesAndDistinctNames() {
    var observable = parse(QUERY);
    assertEquals(java.util.Set.of("infrastructure", "economics", "earth"), observable.namespaces());
    var presence = observable.getSemantics();
    assertEquals(ValueOperator.WHERE, presence.getValueOperators().getFirst().getFirst());
    var probability = (KimObservable) presence.getValueOperators().getFirst().getSecond();
    assertTrue(probability.getSemantics().getType().contains(SemanticType.PROBABILITY));
    assertEquals(0.7, probability.getSemantics().getValueOperators().getFirst().getSecond());
    // The parenthesis around Building may introduce an empty grouping node.
    var building = presence.getObservable();
    while (building.getValueOperators().isEmpty() && building.getObservable() != null) {
      assertNull(building.getSemanticModifier());
      building = building.getObservable();
    }
    assertEquals("infrastructure:Building whose economics:MarketValue > 2000000.EUR@2015",
        building.getUrn());
    assertEquals(ValueOperator.WHOSE, building.getValueOperators().getFirst().getFirst());
    var price = (KimObservable) building.getValueOperators().getFirst().getSecond();
    assertTrue(price.getSemantics().getType().contains(SemanticType.MONETARY_VALUE));
    var amount = assertInstanceOf(org.integratedmodelling.klab.api.lang.Quantity.class,
        price.getSemantics().getValueOperators().getFirst().getSecond());
    assertEquals(2000000, amount.getValue().intValue());
    assertEquals("EUR@2015", amount.getCurrency());
    assertEquals("2000000.EUR@2015", amount.toString());
    var later = parse(QUERY.replace("@2015", "@2020"));
    assertNotEquals(observable.getReferenceName(), later.getReferenceName());
    assertNotEquals(observable.getCodeName(), later.getCodeName());
    assertNotEquals(parse("test:Height > 5.m").getReferenceName(),
        parse("test:Height > 5.km").getReferenceName());
  }

  /** Real declaration and OWL layer with deterministic language and service boundaries. */
  private static final class Fixture {
    final org.integratedmodelling.klab.api.scope.ServiceScope scope =
        mock(org.integratedmodelling.klab.api.scope.ServiceScope.class);
    final ReasonerService reasoner = mock(ReasonerService.class);
    final ResourcesService resources = mock(ResourcesService.class);
    final OWL owl = new OWL(scope);
    final Ontology ontology;

    Fixture() throws Exception {
      var manager = OWL.class.getDeclaredField("manager");
      manager.setAccessible(true);
      manager.set(owl, org.semanticweb.owlapi.apibinding.OWLManager.createOWLOntologyManager());
      owl.requireOntology("klab").define(List.of(Axiom.ObjectPropertyAssertion("describesObservable"),
          Axiom.AnnotationPropertyAssertion("referenceName"), Axiom.AnnotationPropertyAssertion("conceptDefinition"),
          Axiom.AnnotationPropertyAssertion("baseDeclaration"), Axiom.AnnotationPropertyAssertion("displayLabel")));
      owl.requireOntology("odo").define(List.of(
          Axiom.ClassAssertion("Presence", EnumSet.of(SemanticType.QUALITY, SemanticType.PRESENCE)),
          Axiom.ClassAssertion("Probability", EnumSet.of(SemanticType.QUALITY, SemanticType.PROBABILITY))));
      ontology = owl.requireOntology("infrastructure");
      for (String id : List.of("infrastructure:Building", "economics:MarketValue", "earth:Flood",
          "test:Height", "test:Class", "test:Value")) {
        var parts = id.split(":");
        var ns = owl.requireOntology(parts[0]);
        ns.define(List.of(Axiom.ClassAssertion(parts[1], parse(id).getSemantics().getType())));
        ((ConceptImpl) ns.getConcept(parts[1])).setReferenceName(id.replace(':', '_'));
      }
      var field = ReasonerService.class.getDeclaredField("owl");
      field.setAccessible(true);
      field.set(reasoner, owl);
      var merged = OWL.class.getDeclaredField("mergedReasonerOntology");
      merged.setAccessible(true);
      merged.set(owl, ontology);
      when(scope.getService(ResourcesService.class)).thenReturn(resources);
      when(reasoner.serviceScope()).thenReturn(scope);
      when(resources.declareObservable(anyString())).thenAnswer(call -> parse(call.getArgument(0)));
      when(reasoner.owl()).thenReturn(owl);
      when(reasoner.satisfiable(any())).thenReturn(true);
      when(reasoner.resolveConcept(anyString())).thenAnswer(call -> owl.getConcept(call.getArgument(0)));
      when(resources.declareConcept(anyString())).thenAnswer(call -> parse(call.getArgument(0)).getSemantics());
      doCallRealMethod().when(reasoner).projectExpressionStatus(any(), any());
      doCallRealMethod().when(reasoner).declare(any(KimObservable.class), any(Ontology.class), eq(scope));
      doCallRealMethod().when(reasoner).declareObservable(any(KimObservable.class));
      doCallRealMethod().when(reasoner).resolveObservableInternal(anyString());
      when(reasoner.resolveObservable(anyString())).thenAnswer(call ->
          reasoner.resolveObservableInternal(call.getArgument(0)));
    }

    Observable declare(KimObservable source) {
      return reasoner.declareObservable(source);
    }
  }

  @Test void declarationRequestBuilderAndReloadKeepBothTests() throws Exception {
    var fixture = new Fixture();
    var mapper = JacksonConfiguration.newObjectMapper();
    var source = parse(QUERY);
    var plain = fixture.declare(parse("presence of infrastructure:Building"));
    var observable = fixture.declare(source);
    assertEquals(plain.asConcept().getUrn(), observable.asConcept().getUrn());
    assertNull(plain.getValueExpression());
    assertEquals(QUERY, observable.getUrn());
    assertNotEquals(plain, observable);
    var expression = observable.getValueExpression();
    assertEquals(org.integratedmodelling.klab.api.knowledge.ValueExpression.VERSION, expression.version());
    assertEquals(4, expression.operations().size());
    assertEquals("semantics", expression.operations().getFirst().owner());
    assertEquals(ValueOperator.WHERE, expression.operations().getFirst().operator());
    var monetary = expression.operations().stream().filter(op ->
        op.operand().kind() == ValueExpression.Kind.QUANTITY).findFirst().orElseThrow();
    assertEquals("EUR@2015", monetary.operand().currency());
    assertEquals("2000000", monetary.operand().number());
    assertTrue(monetary.owner().contains(".observable"));
    assertTrue(expression.operations().stream().anyMatch(op ->
        "0.7".equals(op.operand().number()) && op.owner().startsWith("semantics.valueOperators[0]")));
    assertThrows(UnsupportedOperationException.class, () -> expression.operations().clear());
    assertNotEquals(observable.getReferenceName(),
        fixture.declare(parse(QUERY.replace("@2015", "@2020"))).getReferenceName());
    assertEquals(expression, new ObservableImpl((ObservableImpl) observable).getValueExpression());
    var observer = new ConceptImpl();
    observer.setUrn("test:Surveyor");
    observer.setReferenceName("surveyor");
    observer.setType(EnumSet.of(SemanticType.AGENT));
    var observed = ObservableImpl.withObserverSemantics(observable, observer);
    assertEquals(expression, observed.getValueExpression());
    assertEquals(QUERY + " observed as test:Surveyor", observed.getUrn());
    assertEquals(QUERY, observable.getUrn());
    assertEquals(expression, fixture.reasoner.resolveObservableInternal(observable.getUrn()).getValueExpression());
    assertEquals(expression, SemanticsBuilder.create(observable, fixture.reasoner, fixture.scope)
        .buildObservable().getValueExpression());
    assertNull(SemanticsBuilder.create(observable, fixture.reasoner, fixture.scope)
        .withoutValueOperators().buildObservable().getValueExpression());
    var building = fixture.declare(parse(
        "presence of (infrastructure:Building whose economics:MarketValue > 2000000.EUR@2015)"));
    assertEquals(expression, SemanticsBuilder.create(building, fixture.reasoner, fixture.scope)
        .withValueOperator(ValueOperator.WHERE, parse("probability of earth:Flood > 0.7"))
        .buildObservable().getValueExpression());
    var observation = new ObservationImpl();
    observation.setObservable(observable);
    var request = new ResolutionRequest();
    request.setObservation(Observation.forTransport(observation));
    var restored = mapper.readValue(mapper.writeValueAsBytes(request), ResolutionRequest.class)
        .getObservation().getObservable();
    assertEquals(QUERY, restored.getUrn());
    assertEquals(expression, restored.getValueExpression());
    assertEquals(QUERY, source.getSemantics().getUrn());
    ValueOperatorGuard.requireExecutable(restored);
    ValueOperatorGuard.requireExecutable(building);
    assertEquals(ValueOperator.WHOSE, expression.selection().operator());
    assertEquals(monetary, expression.memberTest());
    assertEquals("semantics.observable.observable", expression.selection().owner());
  }

  @Test void incompatibleOrStrippedBuildingWireDataMustBeRedeclaredFromSource() throws Exception {
    var fixture = new Fixture();
    var mapper = JacksonConfiguration.newObjectMapper();
    var original = fixture.declare(parse(QUERY));
    var payload = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(
        mapper.writerFor(Observable.class).writeValueAsBytes(original));
    var wire = (com.fasterxml.jackson.databind.node.ObjectNode) payload.path("valueExpression");
    wire.put("version", 1);
    var old = assertThrows(Exception.class, () -> mapper.treeToValue(payload, Observable.class));
    assertTrue(old.getMessage().contains("VALUE_OPERATOR_VERSION"), old::getMessage);
    wire.put("version", 999);
    assertThrows(Exception.class, () -> mapper.treeToValue(payload, Observable.class));
    payload.remove("valueExpression");
    var stripped = mapper.treeToValue(payload, Observable.class);
    var error = assertThrows(KlabValidationException.class, () -> ValueOperatorGuard.requireExecutable(stripped));
    assertTrue(error.getMessage().contains("VALUE_OPERATOR_LOST"));
    var plain = fixture.declare(parse("presence of infrastructure:Building"));
    assertDoesNotThrow(() -> ValueOperatorGuard.requireExecutable(plain));
    var reloaded = new Fixture().declare(parse(QUERY));
    assertEquals(original.getValueExpression(), reloaded.getValueExpression());
    ValueOperatorGuard.requireExecutable(reloaded);
  }

  @Test void onlyOneExplicitMemberTestUnderPresenceIsExecutable() throws Exception {
    var fixture = new Fixture();
    var negative = fixture.declare(parse(QUERY.replace("whose", "without")));
    ValueOperatorGuard.requireExecutable(negative);
    assertEquals(ValueOperator.WITHOUT, negative.getValueExpression().selection().operator());
    assertEquals("EUR@2015", negative.getValueExpression().memberTest().operand().currency());
    assertNotEquals(fixture.declare(parse(QUERY)), negative);
    for (String invalid : List.of(
        "infrastructure:Building whose economics:MarketValue > 2000000.EUR@2015",
        "presence of (infrastructure:Building without economics:MarketValue)",
        "presence of (infrastructure:Building whose economics:MarketValue times 2 > 2000000.EUR@2015)")) {
      var syntax = parse(invalid);
      assertThrows(KlabValidationException.class, () -> ValueOperatorGuard.requireExecutable(syntax), invalid);
    }
  }

  @Test void matchingDistinguishesThresholdsAndPlainBases() throws Exception {
    var fixture = new Fixture();
    var matcher = new org.integratedmodelling.klab.services.reasoner.SyntacticMatcher(fixture.reasoner);
    var height = fixture.declare(parse("test:Height > 5.m"));
    when(fixture.reasoner.is(height.asConcept(), height.asConcept())).thenReturn(true);
    assertTrue(matcher.match(height, fixture.declare(parse("test:Height > 5.m"))));
    assertFalse(matcher.match(height, fixture.declare(parse("test:Height > 5.km"))));
    assertFalse(matcher.match(height, height.asConcept()));
    assertFalse(matcher.match(height.asConcept(), height));
    assertFalse(matcher.match(fixture.declare(parse(QUERY)),
        fixture.declare(parse(QUERY.replace("@2015", "@2020")))));
    var strategy = new ObservableBuildStrategy(height, null);
    assertThrows(KlabValidationException.class, () -> ValueOperatorGuard.requireExecutable(strategy));
    strategy.withoutValueOperators();
    assertDoesNotThrow(() -> ValueOperatorGuard.requireExecutable(strategy));
  }

  @Test void legacyRootListsAreNormalizedOnceAndConflictsAreRejected() throws Exception {
    var fixture = new Fixture();
    var legacy = parse("test:Height");
    var normal = parse("test:Height times 2");
    legacy.getValueOperators().addAll(normal.getSemantics().getValueOperators());
    normal.getValueOperators().addAll(legacy.getValueOperators());
    assertEquals(fixture.declare(normal).getValueExpression(), fixture.declare(legacy).getValueExpression());
    assertTrue(legacy.getSemantics().getValueOperators().isEmpty());
    normal.getValueOperators().addAll(legacy.getValueOperators());
    assertThrows(KlabValidationException.class, () -> fixture.declare(normal));
  }

  private static final class Composer {
    final SemanticSearchSession session;
    ReasonerClient remote;
    SemanticSearchResponse state;
    int id;
    Composer(Fixture fixture) {
      this(fixture, List.of("infrastructure:Building", "economics:MarketValue", "earth:Flood"),
          List.of(ValueOperator.WHOSE, ValueOperator.WHERE, ValueOperator.GREATER));
    }

    Composer(Fixture fixture, List<String> names, List<ValueOperator> operators) {
      var candidates = new java.util.ArrayList<SemanticMatch>();
      for (String id : names) {
        var match = new SemanticMatch(SemanticMatch.Type.CONCEPT, fixture.reasoner.resolveConcept(id).getType());
        match.setId(id);
        match.setName(id);
        candidates.add(match);
      }
      candidates.add(new SemanticMatch(UnarySemanticOperator.PRESENCE));
      candidates.add(new SemanticMatch(UnarySemanticOperator.PROBABILITY));
      for (var op : operators)
        candidates.add(new SemanticMatch(op));
      var init = new SemanticSearchRequest();
      init.setValueExpressionVersion(1);
      session = new SemanticSearchSession(fixture.reasoner, (text, scope, limit) -> candidates, init);
      edit(Mode.TOKEN, null);
    }

    SemanticSearchResponse send(Mode mode, String input, int revision) {
      var request = new SemanticSearchRequest();
      request.setRequestId(++id);
      request.setMatchesRequestId(revision);
      request.setSearchMode(mode);
      request.setValueExpressionVersion(1);
      request.setQueryString(input);
      request.setSelectedMatchId(input);
      return state = remote == null ? session.handle(request, 5) : remote.semanticSearch(request);
    }

    void edit(Mode mode, String input) {
      if (mode == Mode.SELECT)
        assertTrue(state.getMatches().stream().anyMatch(m -> m.getId().equals(input)),
            () -> "Expected " + input + " after " + state.getDeclaration() + " among "
                + state.getMatches().stream().map(SemanticMatch::getId).toList());
      send(mode, input, id);
      assertTrue(state.getErrors().isEmpty(), () -> input + " " + state.getErrors());
    }

    void select(String token) { edit(Mode.SELECT, token); }

    void reject(String value) {
      String prefix = state.getDeclaration();
      assertFalse(send(Mode.VALUE, value, id).getErrors().isEmpty(), value);
      assertEquals(prefix, state.getDeclaration());
      assertTrue(state.isAcceptsValue());
      assertNull(state.getObservable());
    }
  }

  @Test void scalarCompositionIsExecutableAndMatchesOrderedSource() throws Exception {
    var fixture = new Fixture();
    var composer = new Composer(fixture, List.of("test:Height"),
        List.of(ValueOperator.TIMES, ValueOperator.MINUS, ValueOperator.GREATEREQUAL));
    composer.select("test:Height");
    composer.select("times");
    composer.edit(Mode.VALUE, "2");
    composer.select("minus");
    composer.edit(Mode.VALUE, "3");
    composer.select(">=");
    composer.edit(Mode.VALUE, "5.m");
    var expected = fixture.declare(parse("test:Height times 2 minus 3 >= 5.m"));
    assertTrue(composer.state.isComplete());
    assertTrue(composer.state.isExecutable());
    assertEquals(expected.getValueExpression(), composer.state.getObservable().getValueExpression());
    var base = org.integratedmodelling.common.knowledge.ObservableImpl.valueInput(expected);
    assertEquals("test:Height", base.getUrn());
    assertEquals(fixture.declare(parse("test:Height")).getReferenceName(), base.getReferenceName());
    assertNull(base.getValueExpression());
    var observation = mock(org.integratedmodelling.klab.api.knowledge.observation.Observation.class);
    when(observation.getObservable()).thenReturn(expected);
    var strategies = new org.integratedmodelling.klab.services.reasoner.ObservationReasoner(
        fixture.reasoner, fixture::declare).computeMatchingStrategies(observation,
            mock(org.integratedmodelling.klab.api.scope.ContextScope.class), true);
    assertEquals(1, strategies.size());
    assertEquals(expected, strategies.getFirst().getOperations().getFirst().getObservable());
  }

  @Test void groupedFloodProbabilityIsExecutableThroughCompositionAndTransport() throws Exception {
    var fixture = new Fixture();
    var composer = new Composer(fixture, List.of("earth:Flood", "infrastructure:Building"),
        List.of(ValueOperator.BY, ValueOperator.AVERAGED, ValueOperator.SUMMED));
    composer.edit(Mode.OPEN_SCOPE, null);
    composer.select("probability of");
    composer.select("earth:Flood");
    assertFalse(composer.state.getMatches().stream().anyMatch(m -> m.getId().equals("summed")));
    composer.select("by");
    composer.select("infrastructure:Building");
    assertFalse(composer.state.isExecutable());
    composer.edit(Mode.CLOSE_SCOPE, null);
    composer.select("averaged");
    assertTrue(composer.state.isExecutable());
    var expected = fixture.declare(parse("(probability of earth:Flood by infrastructure:Building) averaged"));
    var mapper = JacksonConfiguration.newObjectMapper();
    var copy = mapper.readValue(mapper.writeValueAsBytes(composer.state), SemanticSearchResponse.class);
    assertEquals(expected.getValueExpression(), copy.getObservable().getValueExpression());
    assertEquals(ValueOperator.AVERAGED, copy.getObservable().getValueExpression().reduction().operator());
    assertEquals("infrastructure:Building", expected.getValueExpression().grouping().operand().source());
  }

  @Test void groupingNeedsOneExplicitNumericReductionAndPreservesFilterOrder() throws Exception {
    var fixture = new Fixture();
    for (String source : List.of("(test:Height by test:Class) summed",
        "test:Height averaged down to test:Class", "economics:MarketValue total",
        "(test:Height where probability of earth:Flood > 0.7) averaged",
        "test:Height averaged where probability of earth:Flood > 0.7")) {
      var declared = fixture.declare(parse(source));
      ValueOperatorGuard.requireExecutable(declared);
      var original = declared.getValueExpression();
      assertEquals(original, fixture.declare(parse(original.declaration())).getValueExpression());
      if (source.contains("where")) assertEquals(source.startsWith("(") ? 1 : 0, original.reduction().ordinal());
    }
    for (String invalid : List.of("test:Height by test:Class", "probability of earth:Flood summed",
        "probability of earth:Flood total", "(test:Height by test:Class) averaged by test:Class")) {
      var declared = fixture.declare(parse(invalid));
      assertFalse(ValueOperatorGuard.executable(declared), invalid);
    }
  }

  @Test void groupingCategoriesAndObservableComparisonsHaveDifferentOperandScopes() throws Exception {
    var fixture = new Fixture();
    for (var operator : List.of(ValueOperator.IS, ValueOperator.BY, ValueOperator.SAMEAS)) {
      var composer = new Composer(fixture, List.of("test:Height", "test:Value", "infrastructure:Building"),
          List.of(operator));
      composer.select("test:Height");
      composer.select(operator.declaration);
      String operand = operator == ValueOperator.IS ? "test:Value"
          : operator == ValueOperator.BY ? "infrastructure:Building" : "test:Height";
      assertEquals(operator == ValueOperator.SAMEAS, composer.state.isAcceptsValue());
      assertTrue(composer.state.getExpectation().kinds().contains(
          operator == ValueOperator.IS ? "CONCEPT" : operator == ValueOperator.BY ? "GROUP" : "OBSERVABLE"));
      if (operator != ValueOperator.SAMEAS)
        assertFalse(composer.state.getMatches().stream().anyMatch(m -> m.getId().equals("test:Height")));
      composer.select(operand);
      assertTrue(composer.state.isComplete());
      var expected = fixture.declare(parse("test:Height " + operator.declaration + " " + operand));
      assertEquals(expected.getValueExpression(), composer.state.getObservable().getValueExpression());
    }
  }

  @Test void buildingPresenceWithFloodConditionCanBeComposedAndDeclaredForExecution() throws Exception {
    var fixture = new Fixture();
    String flood = "probability of earth:Flood > 0.7";
    String source = "presence of infrastructure:Building where " + flood;
    var declared = fixture.declare(parse(source));
    var expression = declared.getValueExpression();
    assertEquals(source, declared.getUrn());
    assertEquals(2, expression.operations().size());
    var where = expression.operations().getFirst();
    assertEquals(ValueOperator.WHERE, where.operator());
    assertEquals(where.operandOwner(), expression.operations().getLast().owner());
    assertTrue(expression.matchesOperand(where, fixture.declare(parse(flood))));
    assertFalse(expression.matchesOperand(where, fixture.declare(parse(flood.replace("0.7", "0.8")))));
    ValueOperatorGuard.requireExecutable(declared);

    var composer = new Composer(fixture);
    for (String token : List.of("presence of", "infrastructure:Building", "where",
        "probability of", "earth:Flood", ">")) composer.select(token);
    composer.edit(Mode.VALUE, "0.7");
    assertTrue(composer.state.isComplete());
    assertTrue(composer.state.isExecutable());
    var mapper = JacksonConfiguration.newObjectMapper();
    var restored = mapper.readValue(mapper.writeValueAsBytes(composer.state), SemanticSearchResponse.class);
    assertTrue(restored.isExecutable());
    assertEquals(expression, restored.getObservable().getValueExpression());
    assertEquals(declared, fixture.declare(parse(restored.getDeclaration())));
  }

  @Test void composeCorrectUndoAndReopenBothOperands() throws Exception {
    var fixture = new Fixture();
    var composer = new Composer(fixture);
    composer.select("presence of");
    composer.edit(Mode.OPEN_SCOPE, null);
    composer.select("infrastructure:Building");
    composer.select("whose");
    assertEquals("infrastructure:Building", composer.state.getExpectation().bearer());
    composer.select("economics:MarketValue");
    assertFalse(composer.state.isCanCloseScope());
    composer.select(">");
    assertEquals("CURRENCY", composer.state.getExpectation().dimension());
    composer.reject("2000000.EUR@15");
    composer.reject("2000000.m");
    composer.reject("2000000.EUR@2015 where earth:Flood");
    composer.edit(Mode.VALUE, "2000000.EUR@2016");
    assertTrue(composer.state.isCanCloseScope());
    composer.edit(Mode.CLOSE_SCOPE, null);
    assertTrue(composer.state.isComplete());
    assertTrue(composer.state.isExecutable());
    composer.edit(Mode.UNDO, null);
    composer.edit(Mode.UNDO, null);
    assertEquals("CURRENCY", composer.state.getExpectation().dimension());
    composer.edit(Mode.VALUE, "2000000.EUR@2015");
    composer.edit(Mode.CLOSE_SCOPE, null);
    composer.select("where");
    assertNull(composer.state.getExpectation().bearer());
    assertTrue(composer.state.getExpectation().owner().startsWith("presence of"));
    composer.select("probability of");
    composer.select("earth:Flood");
    composer.select(">");
    assertEquals("PROBABILITY", composer.state.getExpectation().dimension());
    composer.reject("1.2");
    composer.reject("0.7.m");
    assertFalse(composer.send(Mode.VALUE, "0.7", composer.id - 1).getErrors().isEmpty());
    composer.edit(Mode.VALUE, "0.7");
    composer.edit(Mode.UNDO, null);
    composer.edit(Mode.TOKEN, "");
    assertTrue(composer.state.isAcceptsValue());
    composer.edit(Mode.VALUE, "0.7");
    var result = composer.state;
    assertTrue(result.isComplete());
    assertTrue(result.isExecutable());
    assertEquals(0, result.getParenthesisDepth());
    assertEquals(QUERY, result.getObservable().getUrn());
    var expected = fixture.declare(parse(QUERY));
    assertEquals(expected.getValueExpression(), result.getObservable().getValueExpression());
    assertEquals(expected, fixture.declare(parse(result.getDeclaration())));
    var mapper = JacksonConfiguration.newObjectMapper();
    var restored = mapper.readValue(mapper.writeValueAsBytes(result), SemanticSearchResponse.class);
    assertEquals(expected.getValueExpression(), restored.getObservable().getValueExpression());
    assertTrue(restored.isExecutable());
  }

  @Test void httpDeclarationBuilderAndComposerAgreeWithLocalDeclaration() throws Exception {
    var fixture = new Fixture();
    var expected = fixture.declare(parse(QUERY)).getValueExpression();
    var mapper = JacksonConfiguration.newObjectMapper();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
    var substitute = new java.util.concurrent.atomic.AtomicReference<Observable>();
    var composer = new Composer(fixture);
    doCallRealMethod().when(fixture.reasoner).buildObservable(any(), eq(fixture.scope));
    server.createContext("/", exchange -> {
      try (exchange) {
        try {
          var body = exchange.getRequestBody().readAllBytes();
          var path = exchange.getRequestURI().getPath();
          byte[] response;
          if (path.equals(ServicesAPI.REASONER.SEMANTIC_SEARCH)) {
            var edit = mapper.readValue(body, SemanticSearchRequest.class);
            assertEquals(1, edit.getValueExpressionVersion());
            response = mapper.writeValueAsBytes(composer.session.handle(edit, 5));
          } else {
            var result = switch (path) {
              case ServicesAPI.REASONER.RESOLVE_OBSERVABLE ->
                  fixture.reasoner.resolveObservableInternal(new String(body, StandardCharsets.UTF_8));
              case ServicesAPI.REASONER.DECLARE_OBSERVABLE ->
                  fixture.declare(mapper.readValue(body, KimObservable.class));
              case ServicesAPI.REASONER.BUILD_OBSERVABLE -> fixture.reasoner.buildObservable(
                  mapper.readValue(body, ObservableBuildStrategy.class), fixture.scope);
              default -> throw new AssertionError(path);
            };
            if (substitute.get() != null) result = substitute.get();
            response = mapper.writerFor(Observable.class).writeValueAsBytes(result);
          }
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, response.length);
          exchange.getResponseBody().write(response);
        } catch (Throwable ex) {
          failure.compareAndSet(null, ex);
          exchange.sendResponseHeaders(500, -1);
        }
      }
    });
    server.start();
    try (var http = Utils.Http.getClient("http://127.0.0.1:" + server.getAddress().getPort(), null)) {
      var client = mock(ReasonerClient.class, CALLS_REAL_METHODS);
      var field = BaseServiceClient.class.getDeclaredField("client");
      field.setAccessible(true);
      field.set(client, http);
      assertEquals(expected, client.resolveObservableInternal(QUERY).getValueExpression());
      assertEquals(expected, client.declareObservable(parse(QUERY)).getValueExpression());
      var building = fixture.declare(parse(QUERY.substring(0, QUERY.indexOf(" where "))));
      var builder = new ObservableBuildStrategy(building, null);
      builder.withValueOperator(ValueOperator.WHERE, parse("probability of earth:Flood > 0.7"));
      assertEquals(expected, client.buildObservable(builder, null).getValueExpression());
      composer.remote = client;
      composer.edit(Mode.TOKEN, "");
      composer.select("presence of");
      composer.edit(Mode.OPEN_SCOPE, null);
      composer.select("infrastructure:Building");
      composer.select("whose");
      composer.select("economics:MarketValue");
      composer.select(">");
      assertEquals("CURRENCY", composer.state.getExpectation().dimension());
      composer.edit(Mode.VALUE, "2000000.EUR@2015");
      composer.edit(Mode.CLOSE_SCOPE, null);
      composer.select("where");
      composer.select("probability of");
      composer.select("earth:Flood");
      composer.select(">");
      assertEquals("PROBABILITY", composer.state.getExpectation().dimension());
      composer.edit(Mode.VALUE, "0.7");
      assertEquals(expected, composer.state.getObservable().getValueExpression());
      assertTrue(composer.state.isExecutable());
      substitute.set(building);
      assertThrows(KlabValidationException.class, () -> client.resolveObservableInternal(QUERY));
      assertThrows(KlabValidationException.class, () -> client.declareObservable(parse(QUERY)));
      substitute.set(fixture.declare(parse("presence of infrastructure:Building")));
      assertThrows(KlabValidationException.class, () -> client.resolveObservableInternal(QUERY));
      assertThrows(KlabValidationException.class, () -> client.declareObservable(parse(QUERY)));
      assertThrows(KlabValidationException.class, () -> client.buildObservable(builder, null));
    } finally {
      server.stop(0);
      if (failure.get() != null) throw new AssertionError(failure.get());
    }
  }

  private static KimModel model(IParser kim, String declaration) {
    var parsed = kim.parse(new StringReader("private namespace test.kim version 1.0;\n" + declaration));
    assertFalse(parsed.hasSyntaxErrors(), declaration);
    var root = (Model) parsed.getRootASTElement();
    new ResourceImpl(URI.createURI("memory:/operators.kim")).getContents().add(root);
    var namespace = LanguageAdapter.INSTANCE.adaptNamespace(new NamespaceSyntaxImpl(root, SCOPE) {
      @Override protected void logWarning(ParsedObject target, EObject object,
          EStructuralFeature feature, String message) {}
      @Override protected void logError(ParsedObject target, EObject object,
          EStructuralFeature feature, String message) { fail(declaration + " " + message); }
    }, "project", List.of(), 1L);
    return (KimModel) namespace.getStatements().getFirst();
  }

  @Test void constantBuildingAndFloodModelsKeepTheirInitializationSteps() throws Exception {
    ServiceConfiguration.injectInstantiators();
    var kim = new KimStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
    var mapper = JacksonConfiguration.newObjectMapper();
    for (Object value : List.of(true, false, 0.71)) {
      String observable = value instanceof Boolean
          ? "presence of infrastructure:Building" : "probability of earth:Flood";
      var supplier = model(kim, value instanceof Boolean
          ? "private model " + observable + " set to [" + value + "];"
          : "private model " + value + " as " + observable + ";");
      var copy = mapper.readValue(mapper.writerFor(KimModel.class).writeValueAsBytes(supplier), KimModel.class);
      assertEquals(1, copy.getContextualization().size(), observable);
      var step = copy.getContextualization().getFirst();
      if (value instanceof Boolean) assertEquals(value.toString(), step.getExpression().getCode().trim());
      else assertEquals(value, step.getLiteral(), observable);
    }
  }

  @Test void modelOutputsAndRequiredInputsPreserveTheExecutableMemberCondition() throws Exception {
    ServiceConfiguration.injectInstantiators();
    var kim = new KimStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
    var mapper = JacksonConfiguration.newObjectMapper();
    var fixture = new Fixture();
    var input = model(kim, "model test:Height observing " + QUERY + " named risk;");
    var output = model(kim, "model " + QUERY + " observing test:Height;");
    for (var model : List.of(input, output)) {
      var json = mapper.writerFor(KimModel.class).writeValueAsBytes(model);
      var copy = mapper.readValue(json, KimModel.class);
      var port = model == input ? copy.getDependencies().getFirst() : copy.getObservables().getFirst();
      if (model == input) assertEquals("risk", port.getFormalName());
      sameTree(parse(QUERY).getSemantics(), port.getSemantics());
      assertEquals(fixture.declare(parse(QUERY)).getValueExpression(), fixture.declare(port).getValueExpression());
      ValueOperatorGuard.requireExecutable(copy);
      assertEquals("EUR@2015", fixture.declare(port).getValueExpression().memberTest().operand().currency());
    }
    assertNotEquals(output.getUrn(), model(kim,
        "model " + QUERY.replace("@2015", "@2020") + " observing test:Height;").getUrn());
    assertNotEquals(model(kim, "model test:Height > 5.m observing test:Height;").getUrn(),
        model(kim, "model test:Height > 5.km observing test:Height;").getUrn());
  }

  @Test void groupedFloodProbabilityIsPortableAsAModelOutputAndNamedInput() throws Exception {
    ServiceConfiguration.injectInstantiators();
    var kim = new KimStandaloneSetup().createInjectorAndDoEMFRegistration().getInstance(IParser.class);
    var mapper = JacksonConfiguration.newObjectMapper();
    var fixture = new Fixture();
    String group = "(probability of earth:Flood by infrastructure:Building) averaged";
    var expected = fixture.declare(parse(group)).getValueExpression();
    for (boolean named : List.of(true, false)) {
      var source = model(kim, named ? "model test:Height observing " + group + " named risk;"
          : "model " + group + " observing test:Height;");
      var copy = mapper.readValue(mapper.writerFor(KimModel.class).writeValueAsBytes(source), KimModel.class);
      ValueOperatorGuard.requireExecutable(copy);
      var port = named ? copy.getDependencies().getFirst() : copy.getObservables().getFirst();
      if (named) assertEquals("risk", port.getFormalName());
      assertEquals(expected, fixture.declare(port).getValueExpression());
    }
  }

  @Test void categoryReferencesAndNestedObservablesReceiveSeparateVisibilityChecks() {
    var category = parse("test:Height is test:Value");
    var condition = parse("test:Height where economics:MarketValue > 2000000.EUR@2015");
    assertEquals(ValueExpression.Kind.CONCEPT,
        ValueExpression.project(category).expression().operations().getFirst().operand().kind());
    assertEquals(ValueExpression.Kind.OBSERVABLE,
        ValueExpression.project(condition).expression().operations().getFirst().operand().kind());
    var model = new org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl();
    model.getObservables().add(parse("test:Height"));
    model.getDependencies().addAll(List.of(category, condition));
    var namespace = new org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl();
    namespace.setUrn("test");
    namespace.getStatements().add(model);
    var reasoner = mock(ReasonerService.class);
    when(reasoner.owl()).thenReturn(mock(OWL.class));
    var diagnostics = new org.integratedmodelling.klab.services.reasoner.internal.DocumentSemanticValidator(
        reasoner, false).validate(namespace);
    for (String reference : List.of("test:Value", "economics:MarketValue")) {
      assertTrue(diagnostics.stream().anyMatch(d -> d.getMessage().contains("Unresolved concept: " + reference)),
          () -> reference + " " + diagnostics);
    }
    verify(reasoner).resolveConcept("test:Value");
    verify(reasoner).declareConcept(argThat((KimConcept syntax) -> syntax != null
        && "economics:MarketValue".equals(syntax.getUrn()) && !ValueOperatorGuard.hasOperators(syntax)));
    verify(reasoner, never()).declareObservable(any(KimObservable.class));
  }

  @Test void allHostParsersUseTheSameComparisonAndConditionGrammar() {
    for (org.eclipse.xtext.ISetup setup : List.of(new KimStandaloneSetup(),
        new org.integratedmodelling.languages.WorldviewStandaloneSetup(),
        new org.integratedmodelling.languages.ObservationStandaloneSetup(),
        new org.integratedmodelling.languages.KActorsStandaloneSetup())) {
      var injector = setup.createInjectorAndDoEMFRegistration();
      var parser = injector.getInstance(IParser.class);
      var grammar = injector.getInstance(org.eclipse.xtext.IGrammarAccess.class).getGrammar();
      var rule = org.eclipse.xtext.GrammarUtil.allParserRules(grammar).stream()
          .filter(r -> "ObservableSemantics".equals(r.getName())).findFirst().orElseThrow();
      for (String source : List.of(QUERY, "test:Height plus 1", "test:Height != 5.m")) {
        assertFalse(parser.parse(rule, new StringReader(source)).hasSyntaxErrors(),
            grammar.getName() + " " + source);
      }
      assertTrue(parser.parse(rule, new StringReader("test:Height !=")).hasSyntaxErrors(), grammar.getName());
    }
  }
}
