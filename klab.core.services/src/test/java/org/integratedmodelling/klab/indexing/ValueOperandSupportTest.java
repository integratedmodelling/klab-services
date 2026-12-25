package org.integratedmodelling.klab.indexing;

import static org.junit.jupiter.api.Assertions.*;

import java.util.EnumSet;
import org.integratedmodelling.common.knowledge.ConceptImpl;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.junit.jupiter.api.Test;

class ValueOperandSupportTest {
  @Test void confirmedPhysicalQuantityUsesTheLocalUnitOfItsOwner() {
    var height = new ConceptImpl();
    height.setUrn("test:Height");
    height.setType(EnumSet.of(SemanticType.OBSERVABLE, SemanticType.QUALITY, SemanticType.LENGTH));
    height.getMetadata().put("odo:unit", "m");
    assertEquals("LENGTH", ValueOperandSupport.expectedDimension(ValueOperator.GREATER, height));
    assertEquals("NUMBER", ValueOperandSupport.expectedDimension(ValueOperator.TIMES, height));
    assertEquals("5.km", ValueOperandSupport.literal("5.km", ValueOperator.GREATER, height));
    assertThrows(IllegalArgumentException.class,
        () -> ValueOperandSupport.literal("5.s", ValueOperator.GREATER, height));
    assertThrows(IllegalArgumentException.class,
        () -> ValueOperandSupport.literal("5.EUR@2015", ValueOperator.GREATER, height));
    assertThrows(IllegalArgumentException.class,
        () -> ValueOperandSupport.literal("0", ValueOperator.OVER, height));
  }
}
