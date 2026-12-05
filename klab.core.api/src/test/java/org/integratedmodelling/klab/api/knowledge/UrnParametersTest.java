package org.integratedmodelling.klab.api.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import org.junit.jupiter.api.Test;

class UrnParametersTest {
  @Test void catalogKeyRetainsNamespaceAndVersionAcrossInvocations() {
    String key = "resources.local:staging:pythonparity:control:1.0.0";
    assertEquals(key, Urn.removeParameters(key));
    var parameters = new LinkedHashMap<String, String>();
    parameters.put("band", "1");
    parameters.put("interpolation", "nearest");
    String invocation = Urn.applyParameters(key + "#band=0", parameters);
    assertEquals(key + "#band=1&interpolation=nearest", invocation);
    assertEquals(key, Urn.removeParameters(invocation));
    assertEquals(parameters, Urn.of(invocation).getParameters());
  }
}
