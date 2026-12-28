package org.integratedmodelling.klab.services.scopes;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Set;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.data.KnowledgeGraph;
import org.integratedmodelling.klab.api.digitaltwin.DigitalTwin;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.klab.runtime.ValueResultReuse;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A value operator can add a protected native input alongside the user's original elevation. */
class ValueInputLookupTest {
  private interface Owner extends DigitalTwin, ValueResultReuse {}

  private final Owner twin = mock(Owner.class);
  private final ServiceContextScope scope = mock(ServiceContextScope.class);
  @SuppressWarnings("unchecked")
  private final KnowledgeGraph.Query<Observation> query = mock(KnowledgeGraph.Query.class, RETURNS_SELF);
  private final ObservationImpl request = elevation(Observation.UNASSIGNED_ID);
  private final ObservationImpl original = elevation(17);
  private final ObservationImpl input = elevation(23);

  @BeforeAll static void configure() {
    ServiceConfiguration.injectInstantiators();
  }

  private static ObservationImpl elevation(long id) {
    var concept = new ConceptImpl();
    concept.setUrn("geography:Elevation");
    concept.setType(Set.of(SemanticType.QUALITY, SemanticType.LENGTH));
    var observable = new ObservableImpl();
    observable.setSemantics(concept);
    observable.setUrn("geography:Elevation in m");
    var result = new ObservationImpl();
    result.setId(id);
    result.setObservable(observable);
    result.setGeometry(Geometry.create("T0(1){tend=10,tstart=0,ttype=PHYSICAL}"));
    return result;
  }

  @BeforeEach void setup() {
    var graph = mock(KnowledgeGraph.class);
    when(twin.getKnowledgeGraph()).thenReturn(graph);
    when(graph.query(Observation.class, scope)).thenReturn(query);
    doCallRealMethod().when(scope).setDigitalTwin(twin);
    scope.setDigitalTwin(twin);
    doCallRealMethod().when(scope).getObservation(request);
    input.getMetadata().put(ValueOperatorPlan.PROTECTED, ValueExpression.VERSION);
    when(twin.currentValue(request, input, scope)).thenReturn(true);
  }

  @Test void plainSubmissionKeepsTheOriginalWhenProtectedInputComesFirst() {
    when(query.run(scope)).thenReturn(List.of(input, original));
    assertSame(original, scope.getObservation(request));
    verify(twin, never()).currentValue(any(), any(), any());
  }

  @Test void completeOriginalDoesNotTriggerChecksForLaterInputs() {
    when(query.run(scope)).thenReturn(List.of(original, input));
    assertSame(original, scope.getObservation(request));
    verify(twin, never()).currentValue(any(), any(), any());
  }

  @Test void protectedInputAloneNeedsACurrentReceiptOnEveryLookup() {
    when(query.run(scope)).thenReturn(List.of(input));
    when(twin.currentValue(request, input, scope)).thenReturn(true, false);
    assertSame(input, scope.getObservation(request));
    assertNull(scope.getObservation(request));
    verify(twin, times(2)).currentValue(request, input, scope);
  }

  @Test void explicitInputRequestChecksEvenTheOrdinaryCandidate() {
    request.getMetadata().put(ValueOperatorPlan.INPUT_REQUEST, "visibility");
    when(query.run(scope)).thenReturn(List.of(original, input));
    assertSame(input, scope.getObservation(request));
    verify(twin).currentValue(request, original, scope);
    verify(twin).currentValue(request, input, scope);
  }

  @Test void specificObserverStillBeatsAnAbsoluteOriginal() {
    var agent = new ConceptImpl();
    agent.setUrn("test:Observer");
    agent.setType(Set.of(SemanticType.AGENT));
    ((ObservableImpl) input.getObservable()).setObserverSemantics(agent);
    var observer = new ObservationImpl();
    var meaning = new ObservableImpl();
    meaning.setSemantics(agent);
    observer.setObservable(meaning);
    when(scope.getObserver()).thenReturn(observer);
    var reasoner = mock(Reasoner.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    when(reasoner.capabilities(scope)).thenReturn(mock(Reasoner.Capabilities.class));
    when(query.run(scope)).thenReturn(List.of(original, input));
    assertSame(input, scope.getObservation(request));
    verify(twin).currentValue(request, input, scope);
  }
}
