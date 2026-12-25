package org.integratedmodelling.klab.services.reasoner;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.EnumSet;
import java.util.List;
import org.integratedmodelling.common.lang.Axiom;
import org.integratedmodelling.klab.api.collections.Pair;
import org.integratedmodelling.klab.api.exceptions.KlabValidationException;
import org.integratedmodelling.klab.api.knowledge.ObservableBuildStrategy;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.lang.kim.KimObservable;
import org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.services.reasoner.internal.DocumentSemanticValidator;
import org.integratedmodelling.klab.api.scope.Scope;
import org.integratedmodelling.klab.api.services.ResourcesService;
import org.integratedmodelling.klab.services.reasoner.internal.SemanticsBuilder;
import org.integratedmodelling.klab.services.reasoner.owl.OWL;
import org.integratedmodelling.klab.services.reasoner.owl.Ontology;
import org.junit.jupiter.api.Test;
import org.semanticweb.owlapi.apibinding.OWLManager;

class ValueOperatorDeclarationTest {
  private static KimObservableImpl height() {
    var concept = new KimConceptImpl();
    concept.setName("test:Height");
    concept.setType(EnumSet.of(SemanticType.OBSERVABLE, SemanticType.QUALITY,
        SemanticType.QUANTIFIABLE, SemanticType.LENGTH));
    concept.setNamespace("test");
    concept.finalizeDefinition();
    var syntax = new KimObservableImpl();
    syntax.setSemantics(concept);
    syntax.setUrn(concept.getUrn());
    return syntax;
  }

  @Test void warmedBaseCannotReplaceEitherThreshold() throws Exception {
    var scope = mock(Scope.class);
    var resources = mock(ResourcesService.class);
    var reasoner = mock(ReasonerService.class);
    var owl = new OWL(scope);
    var manager = OWL.class.getDeclaredField("manager");
    manager.setAccessible(true);
    manager.set(owl, OWLManager.createOWLOntologyManager());
    var ontology = owl.requireOntology("test");
    var plain = height();
    ontology.define(List.of(Axiom.ClassAssertion("Height", plain.getSemantics().getType())));
    var field = ReasonerService.class.getDeclaredField("owl");
    field.setAccessible(true);
    field.set(reasoner, owl);
    when(scope.getService(ResourcesService.class)).thenReturn(resources);
    when(reasoner.owl()).thenReturn(owl);
    when(reasoner.resolveConcept(anyString())).thenAnswer(call -> owl.getConcept(call.getArgument(0)));
    when(resources.declareConcept("test:Height")).thenReturn(plain.getSemantics());
    doCallRealMethod().when(reasoner).projectExpressionStatus(any(), any());
    doCallRealMethod().when(reasoner).declare(any(KimObservable.class), any(Ontology.class), eq(scope));
    assertEquals("test:Height", reasoner.declare(plain, ontology, scope).getUrn());
    clearInvocations(resources);
    for (int threshold : List.of(5, 6)) {
      var filtered = height();
      filtered.getSemantics().getValueOperators().add(Pair.of(ValueOperator.GREATER, threshold));
      var result = reasoner.declare(filtered, ontology, scope);
      assertEquals("test:Height > " + threshold, result.getUrn());
      assertEquals("test:Height", result.asConcept().getUrn());
      assertEquals(1, result.getValueExpression().operations().size());
      assertDoesNotThrow(() -> ValueOperatorGuard.requireExecutable(result));
    }
    verify(resources, times(2)).declareConcept("test:Height");
    assertEquals("test:Height", reasoner.declare(plain, ontology, scope).getUrn());
  }

  @Test void legacyAndNestedOperatorsAreRejectedBeforeCompilation() {
    var legacy = height();
    legacy.getValueOperators().add(Pair.of(ValueOperator.TIMES, 2));
    assertThrows(KlabValidationException.class, () -> ValueOperatorGuard.requireExecutable(legacy));
    var nested = height();
    var child = height().getSemantics();
    child.getValueOperators().add(Pair.of(ValueOperator.WHOSE, height()));
    ((KimConceptImpl) nested.getSemantics()).setObservable(child);
    var failure = assertThrows(KlabValidationException.class,
        () -> ValueOperatorGuard.requireExecutable(nested));
    assertTrue(failure.getMessage().contains("observable.semantics.observable.valueOperators[0]"));
    assertTrue(failure.getMessage().contains("whose"));
  }

  @Test void modelValidationReportsTheRequiredPortAndSourceLocation() {
    var reasoner = mock(ReasonerService.class);
    when(reasoner.owl()).thenReturn(mock(OWL.class));
    var input = height();
    input.getSemantics().getValueOperators().add(Pair.of(ValueOperator.AVERAGED, null));
    // Two reductions on the same numeric owner are ambiguous.
    input.getSemantics().getValueOperators().add(Pair.of(ValueOperator.SUMMED, null));
    var model = new KimModelImpl();
    model.setOffsetInDocument(12);
    model.setLength(52);
    model.getObservables().add(height());
    model.getDependencies().add(input);
    var namespace = new KimNamespaceImpl();
    namespace.setUrn("models");
    namespace.getStatements().add(model);
    for (boolean executable : List.of(false, true)) {
      var diagnostics = new DocumentSemanticValidator(reasoner, executable).validate(namespace);
      var error = diagnostics.stream()
          .filter(n -> n.getMessage().contains("VALUE_OPERATOR_UNSUPPORTED")).findFirst().orElseThrow();
      assertTrue(error.getMessage().contains("dependencies[0]"));
      assertEquals(12, error.getLexicalContext().getOffsetInDocument());
      assertEquals("models", error.getLexicalContext().getDocumentUrn());
    }
  }

  @Test void buildersFailAtBuildAndExplicitRemovalClearsPendingOperations() {
    var reasoner = mock(ReasonerService.class);
    var scope = mock(Scope.class);
    var plain = height();
    var builder = SemanticsBuilder.create(plain.getSemantics(), reasoner, scope);
    builder.withValueOperator(ValueOperator.AVERAGED, null);
    assertThrows(KlabValidationException.class, builder::buildConcept);
    assertTrue(plain.getSemantics().getValueOperators().isEmpty());

    var plan = new ObservableBuildStrategy();
    plan.withValueOperator(ValueOperator.TIMES, 2);
    assertThrows(KlabValidationException.class, () -> ValueOperatorGuard.requireExecutable(plan));
    plan.withoutValueOperators();
    assertDoesNotThrow(() -> ValueOperatorGuard.requireExecutable(plan));
    plan.withValueOperator(ValueOperator.SUMMED, null);
    assertThrows(KlabValidationException.class, () -> ValueOperatorGuard.requireExecutable(plan));
  }
}
