package org.integratedmodelling.klab.services.resolver;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.integratedmodelling.common.lang.ServiceCallImpl;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Model;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.kim.KimClassification;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.runtime.computation.CompiledValueMapping;
import org.junit.jupiter.api.Test;

class ClassificationProjectionTest {
  private Observable type(String urn) {
    var concept = mock(Concept.class);
    when(concept.getUrn()).thenReturn(urn);
    var type = mock(Observable.class);
    when(type.is(SemanticType.CLASS)).thenReturn(true);
    when(type.asConcept()).thenReturn(concept);
    when(type.getSemantics()).thenReturn(concept);
    return type;
  }

  @Test
  void rootToSpecificNeedsAnExecutableLastMappingAndPrivateBinding() {
    var scope = mock(ContextScope.class);
    var reasoner = mock(Reasoner.class);
    when(scope.getService(Reasoner.class)).thenReturn(reasoner);
    var cover = type("type of land:LandCover");
    var trees = type("type of LAND:Trees");
    var identity = mock(Concept.class);
    when(identity.getUrn()).thenReturn("LAND:Trees");
    when(identity.is(SemanticType.AUTHORITY_IDENTITY)).thenReturn(true);
    when(reasoner.describedType(trees.getSemantics())).thenReturn(identity);
    var model = mock(Model.class);
    var input = mock(Contextualizable.class);
    var classification = mock(Contextualizable.class);
    when(classification.getClassification()).thenReturn(mock(KimClassification.class));
    when(model.getObservables()).thenReturn(List.of(cover));
    var candidates = ClassificationProjection.supported(trees, scope);
    when(model.getComputation()).thenReturn(List.of(input));
    assertFalse(candidates.test(model));
    when(model.getComputation()).thenReturn(List.of(input, classification));
    for (int i = 0; i < 50; i++) assertTrue(candidates.test(model));
    verify(reasoner, times(1)).describedType(trees.getSemantics());
    var cached = new ServiceCallImpl(RuntimeService.CoreFunctor.LUT_RESOLVER.getServiceCallName(),
        "mappingRevision", "r1");
    var narrowed = ClassificationProjection.bind(cached, model, trees, scope);
    assertNotSame(cached, narrowed);
    assertEquals("LAND:Trees", narrowed.getParameters().get(CompiledValueMapping.REQUESTED_CATEGORY));
    assertEquals("r1", narrowed.getParameters().get("mappingRevision"));
    assertFalse(cached.getParameters().containsKey(CompiledValueMapping.REQUESTED_CATEGORY));
    assertSame(cached, ClassificationProjection.bind(cached, model, cover, scope));
    when(model.getComputation()).thenReturn(List.of(classification, input));
    assertFalse(candidates.test(model));
    assertThrows(org.integratedmodelling.klab.api.exceptions.KlabIllegalStateException.class,
        () -> ClassificationProjection.bind(cached, model, trees, scope));
    when(model.getObservables()).thenReturn(List.of(trees));
    assertTrue(candidates.test(model));
    assertSame(cached, ClassificationProjection.bind(cached, model, trees, scope));
  }
}
