package org.integratedmodelling.klab.api.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.Map;
import org.integratedmodelling.klab.api.services.resources.PublicationCoordinates;
import org.junit.jupiter.api.Test;

class UrnParametersTest {
  @Test void classifiedResourceIncludesAllFourPublishedPaths() {
    var coordinates = new PublicationCoordinates(
        "eu.land", "im.data.global", "im-data-global-landcover.clc2000acc_v2018_20_4326");
    var key = coordinates.urn("im.resources-main");
    assertEquals("im.resources-main:eu.land:im.data.global:im-data-global-landcover.clc2000acc_v2018_20_4326", key);
    assertEquals(Urn.Type.RESOURCE, Urn.classify(key));
    assertEquals(Urn.Type.RESOURCE, Urn.classify("urn:klab:" + key + "@1.0.0#band=1"));
    assertEquals(Urn.Type.RESOURCE, Urn.classify(key + ":1.0.0"));
    assertEquals(Urn.Type.RESOURCE, Urn.classify("klab:opendata:eonet:severeStorms"));
    assertEquals(Urn.Type.KIM_OBJECT, Urn.classify("im.data.global"));
    assertEquals(Urn.Type.OBSERVABLE, Urn.classify("land:LandCover"));
  }

  @Test void retainedExplicitParametersRoundTripWithoutChangingTheCatalogKey() {
    String key = "klab:opendata:osm:points";
    var urn = Urn.of(key + "#name=A+B&empty=");
    String query = "n[name=\"Café #1 & 50% + tax\"]";
    urn.getParameters().put("query", query);
    var wired = urn.toInvocationString();
    var expected = Map.of("name", "A+B", "empty", "", "query", query);
    assertEquals(key, Urn.removeParameters(wired));
    assertEquals(expected, Urn.resolveParameters(wired).getSecond());
    assertEquals(expected, Urn.of(wired).getParameters());
    assertEquals(expected, Urn.of(urn.toString(), Map.of("query", query)).getParameters());
    urn.getParameters().put("query", "\"" + query + "\"");
    assertEquals(expected, Urn.of(urn.toInvocationString()).getParameters());
    assertEquals("a,b", Urn.of(key + "#a&b").getParameters().get(Urn.SINGLE_PARAMETER_KEY));
    assertEquals("A%2FB+C", Urn.of(key + "#name=A%2FB+C").getParameters().get("name"));
  }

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
