package org.integratedmodelling.klab.runtime.language;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.klab.api.knowledge.KlabAsset;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.kim.KimConcept;
import org.integratedmodelling.klab.api.lang.kim.KimConceptStatement;
import org.integratedmodelling.klab.api.lang.kim.impl.*;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.junit.jupiter.api.Test;

class KimVisitorsTest {

  @Test
  void onlyDiagnosticsNeedTheSuppressionPathAndErrorsStillReachTheCaller() {
    var visitor = new KimObservableVisitor();
    var context = org.mockito.Mockito.mock(KimObservableVisitor.Context.class);
    visitor.addNotifications(List.of(), context);
    org.mockito.Mockito.verifyNoInteractions(context);

    var document = new KimNamespaceImpl();
    document.getAnnotations().add(org.integratedmodelling.klab.api.lang.Annotation.of("suppress"));
    org.mockito.Mockito.when(context.getPath()).thenReturn(List.of(document));
    var error = Notification.error("retain this error");
    visitor.addNotifications(List.of(Notification.warning("suppress this warning"), error), context);
    assertEquals(List.of(error), visitor.getNotifications());
  }

  @Test
  void authorityRequirementsValidateIdentityAndProviderAtTheClause() {
    var ontology = new KimOntologyImpl();
    ontology.setUrn("test");
    var statement = new KimConceptStatementImpl();
    statement.setUrn("Entity");
    statement.setType(EnumSet.of(SemanticType.SUBJECT));
    statement.setAuthorityRequired("TEST");
    statement.getDeclarationClauses().add(new KimConceptStatement.DeclarationClause(
        "requiresClause", "requires authority TEST {}", 42, 26));
    ontology.getStatements().add(statement);
    var visitor = new KimOntologyVisitor();
    visitor.visit(ontology);
    var errors = visitor.getNotifications().stream()
        .filter(n -> n.getLevel() == Notification.Level.Error).toList();
    assertEquals(2, errors.size());
    assertTrue(errors.stream().allMatch(n -> n.getLexicalContext().getOffsetInDocument() == 42));

    statement.setType(EnumSet.of(SemanticType.IDENTITY));
    statement.getAuthorityParameters().put("urn", "example.authority");
    assertTrue(KimWorldviewValidator.authorityErrors(statement).isEmpty());
    statement.getAuthorityParameters().put("urn", 42);
    assertEquals(1, KimWorldviewValidator.authorityErrors(statement).size());
    statement.getAuthorityParameters().put("urn", " ");
    assertEquals(1, KimWorldviewValidator.authorityErrors(statement).size());
    statement.setAuthorityRequired("test");
    assertEquals(2, KimWorldviewValidator.authorityErrors(statement).size());
  }

  @Test
  void defaultKimValidatorAppliesObservableRulesToConcepts() {
    var invalid = concept("demo:Quality");
    invalid.setType(EnumSet.of(SemanticType.QUALITY));
    invalid.setCollective(true);

    var visitor = new KimObservableVisitor();
    visitor.visit(invalid);

    assertEquals(1, visitor.getNotifications().size());
    assertTrue(visitor.getNotifications().getFirst().getMessage().contains("each"));
  }

  @Test
  void observableTraversalDelegatesConceptsToResolverAndValidatorOnce() {
    var leaf = concept("demo:Leaf");
    var root = new KimConceptImpl();
    root.setObservable(leaf);
    root.setTraits(List.of(leaf));
    root.setParent(root); // malformed cycles must not recurse forever
    var observable = new KimObservableImpl();
    observable.setSemantics(root);
    observable.setModelReference("demo.model");

    var validated = new AtomicInteger();
    var visitor =
        new KimObservableVisitor(
            new KimObservableVisitor.LenientValidator() {
              @Override
              public List<Notification> validateConcept(
                  KimConcept concept, KimObservableVisitor.Context context) {
                validated.incrementAndGet();
                return List.of(Notification.info("validated"));
              }
            },
            (urn, knowledgeClass, context) -> "resolved:" + urn);

    visitor.visit(observable);

    assertEquals(List.of(root, leaf), visitor.getConcepts());
    assertEquals(2, validated.get());
    assertEquals(2, visitor.getNotifications().size());
    assertTrue(
        visitor.getReferences().stream()
            .anyMatch(
                ref ->
                    ref.urn().equals("demo:Leaf")
                        && ref.knowledgeClass() == KlabAsset.KnowledgeClass.CONCEPT
                        && ref.resolved().equals("resolved:demo:Leaf")));
    assertTrue(
        visitor.getReferences().stream()
            .anyMatch(
                ref ->
                    ref.urn().equals("demo.model")
                        && ref.knowledgeClass() == KlabAsset.KnowledgeClass.MODEL));
  }

  @Test
  void namespaceTraversalCoversImportsModelsAndSharedSemantics() {
    var leaf = concept("demo:Quality");
    var observable = new KimObservableImpl();
    observable.setSemantics(leaf);
    var model = new KimModelImpl();
    model.setObservables(List.of(observable));
    var namespace = new KimNamespaceImpl();
    namespace.setImports(Map.of("imported.namespace", List.of()));
    namespace.setStatements(List.of(model));

    var models = new AtomicInteger();
    var visitor =
        new KimNamespaceVisitor(
            new KimNamespaceVisitor.LenientValidator() {
              @Override
              public List<Notification> validateModel(
                  org.integratedmodelling.klab.api.lang.kim.KimModel model,
                  KimObservableVisitor.Context context) {
                models.incrementAndGet();
                return List.of();
              }
            },
            null);

    visitor.visit(namespace);

    assertEquals(1, models.get());
    assertEquals(List.of(observable), visitor.getObservables());
    assertEquals(List.of(leaf), visitor.getConcepts());
    assertTrue(
        visitor.getReferences().stream()
            .anyMatch(
                ref ->
                    ref.urn().equals("imported.namespace")
                        && ref.knowledgeClass() == KlabAsset.KnowledgeClass.NAMESPACE));
  }

  @Test
  void ontologyTraversalCoversImportsDomainAndNestedConceptStatements() {
    var domain = concept("demo:Domain");
    var declared = concept("demo:Declared");
    var child = new KimConceptStatementImpl();
    child.setObservablesCreated(List.of(declared));
    var parent = new KimConceptStatementImpl();
    parent.setChildren(List.of(child));
    var ontology = new KimOntologyImpl();
    ontology.setDomain(domain);
    ontology.setImportedOntologies(List.of("base.ontology"));
    ontology.setStatements(List.of(parent));

    var visitor = new KimOntologyVisitor();
    visitor.visit(ontology);

    assertEquals(List.of(domain, declared), visitor.getConcepts());
    assertEquals(
        2,
        visitor.getStatements().stream()
            .filter(org.integratedmodelling.klab.api.lang.kim.KimConceptStatement.class::isInstance)
            .count());
    assertTrue(
        visitor.getReferences().stream()
            .anyMatch(
                ref ->
                    ref.urn().equals("base.ontology")
                        && ref.knowledgeClass() == KlabAsset.KnowledgeClass.ONTOLOGY));
  }

  @Test
  void uncompiledClauseWarningsUseTheClauseOccurrence() {
    var ontology = new KimOntologyImpl();
    ontology.setUrn("test");
    ontology.setProjectName("project");
    var statement = new KimConceptStatementImpl();
    statement.setUrn("Entity");
    statement.setOffsetInDocument(10);
    statement.setLength(100);
    statement
        .getDeclarationClauses()
        .add(
            new KimConceptStatement.DeclarationClause(
                "deniabilityClause", "deniable as test:Negative", 42, 25));
    statement
        .getDeclarationClauses()
        .add(
            new KimConceptStatement.DeclarationClause(
                "impliesClause", "implies test:Value within test:Context", 74, 38));
    ontology.getStatements().add(statement);
    var visitor = new KimOntologyVisitor();

    visitor.visit(ontology);

    var warnings =
        visitor.getNotifications().stream()
            .filter(n -> n.getMessage().contains("scoped/denial semantics"))
            .toList();
    assertEquals(1, warnings.size());
    assertEquals(
        List.of(74),
        warnings.stream().map(n -> n.getLexicalContext().getOffsetInDocument()).toList());
    assertEquals(
        List.of(38),
        warnings.stream().map(n -> n.getLexicalContext().getLength()).toList());
  }

  @Test
  void strategyTraversalCoversSelectionAndNestedPlanObservables() {
    var filterConcept = concept("demo:Filter");
    var operationConcept = concept("demo:Operation");
    var match = new org.integratedmodelling.klab.api.lang.kim.impl.KimObservationPlanImpl.MatchAlternativeImpl();
    var filterObservable = new KimObservableImpl();
    filterObservable.setSemantics(filterConcept);
    match.setObservable(filterObservable);
    var selection = new org.integratedmodelling.klab.api.lang.kim.impl.KimObservationPlanImpl.StrategySelectionImpl();
    selection.getAlternatives().add(match);
    var target = new org.integratedmodelling.klab.api.lang.kim.impl.KimObservationPlanImpl.StrategyTargetImpl();
    var operationObservable = new KimObservableImpl();
    operationObservable.setSemantics(operationConcept);
    target.setObservable(operationObservable);
    var producer = new org.integratedmodelling.klab.api.lang.kim.impl.KimObservationPlanImpl.GraphProducerImpl();
    producer.setTarget(target);
    var plan = new org.integratedmodelling.klab.api.lang.kim.impl.KimObservationPlanImpl.PlanBodyImpl();
    plan.getSteps().add(producer);
    var strategy = new KimObservationStrategyImpl();
    strategy.setSelection(selection);
    strategy.setPlan(plan);
    var document = new KimObservationStrategiesImpl();
    document.setStatements(List.of(strategy));
    var visitor = new KimObservationStrategyDocumentVisitor();
    visitor.visit(document);
    assertEquals(List.of(filterConcept, operationConcept), visitor.getConcepts());
    assertTrue(visitor.getServiceCalls().isEmpty(), "Plan calls remain unevaluated typed expressions");
  }

  private static KimConceptImpl concept(String name) {
    var ret = new KimConceptImpl();
    ret.setName(name);
    return ret;
  }
}
