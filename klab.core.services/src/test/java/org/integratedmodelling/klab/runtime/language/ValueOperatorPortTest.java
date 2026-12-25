package org.integratedmodelling.klab.runtime.language;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.common.knowledge.ObservableImpl;
import org.integratedmodelling.klab.api.knowledge.Model;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.lang.ServiceInfo;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.services.runtime.Dataflow;
import org.integratedmodelling.klab.runtime.ObserverResolution;
import org.integratedmodelling.klab.utilities.Utils;
import org.junit.jupiter.api.Test;

class ValueOperatorPortTest {
  private final ConceptImpl quality = new ConceptImpl();

  ValueOperatorPortTest() {
    quality.setName("Height");
    quality.setUrn("test:Height");
    quality.getType().add(SemanticType.QUALITY);
  }

  private ObservableImpl port(String name, String threshold) {
    var output = ObservableImpl.promote(quality, null);
    output.setStatedName(name);
    if (threshold != null)
      output.applyValueExpression(new ValueExpression(ValueExpression.VERSION, "test:Height > " + threshold,
          List.of(new ValueExpression.Operation("semantics", 0, ValueOperator.GREATER,
              new ValueExpression.Operand(ValueExpression.Kind.NUMBER, threshold, threshold, null, null),
              -1, 0))));
    return output;
  }

  @Test void namedDependencyMatchingAndReuseRetainTheSelectedThreshold() {
    var required = port("high", "5");
    assertTrue(DependencyContract.matches(required, port("anotherName", "5")));
    for (var candidate : List.of(port("high", "6"), port("high", null))) {
      assertFalse(DependencyContract.matches(required, candidate));
      assertFalse(DependencyContract.matches(candidate, required));
      assertTrue(ObserverResolution.preference(candidate, required, null) < 0);
    }
  }

  @Test void admittedPrimaryAndSecondaryOutputsStayDistinctAcrossTransport() {
    var model = mock(Model.class);
    when(model.getUrn()).thenReturn("test:thresholds");
    when(model.getNamespace()).thenReturn("test");
    var primary = port("primary", "5");
    var secondary = port("higher", "7");
    when(model.getObservables()).thenReturn(List.of(primary, secondary));
    when(model.getComputation()).thenReturn(List.of(mock(Contextualizable.class)));
    var prototype = mock(ServiceInfo.class);
    var self = mock(ServiceInfo.Argument.class);
    var other = mock(ServiceInfo.Argument.class);
    when(self.getName()).thenReturn(Dataflow.SELF_ID);
    when(other.getName()).thenReturn("higher");
    when(prototype.listOutputs()).thenReturn(List.of(self, other));
    var plan = InitializationOutputs.fromModel(model, primary, prototype);
    var wire = Utils.Json.parseObject(Utils.Json.asString(plan), InitializationOutputs.class);
    assertEquals(secondary.getValueExpression(), wire.ports().get("higher").getValueExpression());
    var snapshot = ModelValidationGate.snapshot(model);
    assertTrue(ModelValidationGate.declaresValueOutput(snapshot, primary));
    assertTrue(ModelValidationGate.declaresValueOutput(snapshot, secondary));
    assertFalse(ModelValidationGate.declaresValueOutput(snapshot, port("higher", "8")));
    assertTrue(ModelValidationGate.declaresInitializationOutputs(snapshot, primary, wire.ports().values()));
    assertFalse(ModelValidationGate.declaresInitializationOutputs(snapshot, port("primary", null),
        wire.ports().values()));
    assertFalse(ModelValidationGate.declaresInitializationOutputs(snapshot, primary,
        List.of(port("higher", "8"))));
    assertThrows(IllegalArgumentException.class,
        () -> InitializationOutputs.fromModel(model, secondary, prototype));
    when(model.getObservables()).thenReturn(List.of(primary, port("higher", null)));
    assertNotEquals(snapshot.executableHash(), ModelValidationGate.executableHash(model));
  }
}
