package org.integratedmodelling.klab.services.reasoner.owl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.EnumSet;
import java.util.List;
import org.integratedmodelling.common.lang.ContextualizableImpl;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.Contextualizable.Action;
import org.integratedmodelling.klab.api.lang.kim.KimConcept;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimModelImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimNamespaceImpl;
import org.integratedmodelling.klab.api.lang.kim.impl.KimObservableImpl;
import org.integratedmodelling.klab.services.reasoner.ReasonerService;
import org.integratedmodelling.klab.services.reasoner.internal.DocumentSemanticValidator;
import org.junit.jupiter.api.Test;

class ProcessContextualizationSemanticValidationTest {

  @Test
  void processAssignmentsAcceptAffectedOrCreatedDependencies() {
    var reasoner = mock(ReasonerService.class);
    when(reasoner.serviceScope()).thenReturn(mock(org.integratedmodelling.klab.api.scope.ServiceScope.class));
    when(reasoner.owl()).thenReturn(mock(OWL.class));
    var resolvedProcess = mock(Concept.class);
    var resolvedElevation = mock(Concept.class);
    when(resolvedProcess.getNotifications()).thenReturn(List.of());
    when(resolvedElevation.getNotifications()).thenReturn(List.of());
    when(reasoner.resolveConcept("earth:Erosion")).thenReturn(resolvedProcess);
    when(reasoner.resolveConcept("geography:Elevation")).thenReturn(resolvedElevation);
    when(reasoner.declareConcept(any()))
        .thenAnswer(
            invocation -> {
              var syntax = (KimConcept) invocation.getArgument(0);
              return syntax.getName().equals("earth:Erosion")
                  ? resolvedProcess
                  : resolvedElevation;
            });
    when(reasoner.traits(any())).thenReturn(List.of());
    when(reasoner.roles(any())).thenReturn(List.of());
    when(reasoner.satisfiable(any())).thenReturn(true);
    when(resolvedElevation.is(SemanticType.QUALITY)).thenReturn(true);

    var process = observable("earth:Erosion", "erosion", SemanticType.PROCESS);
    var elevation = observable("geography:Elevation", "elevation", SemanticType.QUALITY);
    var assignment = new ContextualizableImpl();
    assignment.setAction(Action.SET);
    assignment.setTargetId("elevation");
    assignment.setTarget(elevation);
    assignment.setOffsetInDocument(70);
    assignment.setLength(24);
    var model = new KimModelImpl();
    model.getObservables().add(process);
    model.getDependencies().add(elevation);
    model.getContextualization().add(assignment);
    var document = new KimNamespaceImpl();
    document.setUrn("staging.vxii.test.process.basic");
    document.getStatements().add(model);

    when(reasoner.affectedBy(resolvedElevation, resolvedProcess)).thenReturn(true);
    var accepted = new DocumentSemanticValidator(reasoner).validate(document);
    assertTrue(accepted.isEmpty(), accepted.toString());
    verify(reasoner, never()).createdBy(resolvedElevation, resolvedProcess);

    when(reasoner.affectedBy(resolvedElevation, resolvedProcess)).thenReturn(false);
    when(reasoner.createdBy(resolvedElevation, resolvedProcess)).thenReturn(true);
    assertTrue(new DocumentSemanticValidator(reasoner).validate(document).isEmpty());
    verify(reasoner).createdBy(resolvedElevation, resolvedProcess);

    when(reasoner.createdBy(resolvedElevation, resolvedProcess)).thenReturn(false);
    var notifications = new DocumentSemanticValidator(reasoner).validate(document);
    assertEquals(1, notifications.size());
    assertTrue(notifications.getFirst().getMessage().contains("affected or created by the process"));
    assertEquals(70, notifications.getFirst().getLexicalContext().getOffsetInDocument());
  }

  @Test
  void sourceAndExecutableAdmissionDistinguishProceduresAndRates() {
    var reasoner = mock(ReasonerService.class);
    when(reasoner.owl()).thenReturn(mock(OWL.class));
    when(reasoner.serviceScope()).thenReturn(mock(org.integratedmodelling.klab.api.scope.ServiceScope.class));
    var process = observable("earth:Erosion", "erosion", SemanticType.PROCESS);
    var quality = observable("geography:Elevation", "elevation", SemanticType.QUALITY);
    var erosion = mock(Concept.class);
    var elevation = mock(Concept.class);
    when(erosion.is(SemanticType.PROCESS)).thenReturn(true);
    when(elevation.is(SemanticType.QUALITY)).thenReturn(true);
    when(elevation.is(SemanticType.QUANTIFIABLE)).thenReturn(true);
    when(reasoner.declareConcept(process.getSemantics())).thenReturn(erosion);
    when(reasoner.declareConcept(quality.getSemantics())).thenReturn(elevation);
    when(reasoner.resolveConcept("earth:Erosion")).thenReturn(erosion);
    when(reasoner.resolveConcept("geography:Elevation")).thenReturn(elevation);
    when(reasoner.satisfiable(any())).thenReturn(true);
    var action = new ContextualizableImpl();
    action.setAction(Action.DO);
    var model = new KimModelImpl();
    model.getObservables().add(process);
    model.getContextualization().add(action);
    var ns = new KimNamespaceImpl();
    ns.setUrn("models"); ns.getStatements().add(model);
    var source = new DocumentSemanticValidator(reasoner);
    var executable = new DocumentSemanticValidator(reasoner, true);
    assertEquals(List.of(), source.validate(ns));
    assertEquals(List.of(), executable.validate(ns));

    model.getObservables().set(0, quality);
    assertTrue(source.validate(ns).stream().anyMatch(n -> n.getMessage().contains("Use set to")));
    action.setAction(Action.INTEGRATE);
    action.setTargetId("elevation");
    assertTrue(source.validate(ns).stream().anyMatch(n -> n.getMessage().contains("integrate requires a process")));

    model.getObservables().addFirst(process);
    assertEquals(List.of(), source.validate(ns));
    assertEquals(List.of(), executable.validate(ns));
    when(elevation.is(SemanticType.QUANTIFIABLE)).thenReturn(false);
    assertTrue(executable.validate(ns).stream().anyMatch(n -> n.getMessage().contains("numeric quality")));
  }

  private KimObservableImpl observable(String urn, String name, SemanticType type) {
    var concept = new KimConceptImpl();
    concept.setName(urn);
    concept.setUrn(urn);
    concept.setType(EnumSet.of(type, SemanticType.OBSERVABLE));
    var observable = new KimObservableImpl();
    observable.setSemantics(concept);
    observable.setFormalName(name);
    observable.setCodeName(name);
    return observable;
  }
}
