package org.integratedmodelling.klab.services.resolver;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.knowledge.Codelist;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Model;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.ServiceCall;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.Reasoner;
import org.integratedmodelling.klab.runtime.computation.CompiledValueMapping;
import org.integratedmodelling.klab.runtime.language.MappingActions;

/**
 * Test-side assertions for a resolved CORINE accounting model. Call with the mapped producer,
 * the same pinned resolution scope, bare shared dependency observables keyed by their aliases,
 * and the independent LandPilotAudit coverage.tsv. The scope may replay a revision-pinned CODES
 * projection. The expected grid is used only for assertions, never to implement the Reasoner.
 */
final class CorineClassificationChecks {

  static void check(
      Model producer, ContextScope scope, Map<String, Observable> requests, Path coverage)
      throws Exception {
    var reasoner = scope.getService(Reasoner.class);
    var mapper = JacksonConfiguration.newObjectMapper();
    var output = producer.getObservables().getFirst();
    assertEquals("type of land:LandCover", output.getUrn());
    var outputHead = reasoner.coreObservable(output).getUrn();
    var source = producer.getComputation().getLast();
    assertNotNull(source.getMappingReference());
    var raw = new MappingActions().bind(producer, source, scope);
    assertSame(raw, ClassificationProjection.bind(raw, producer, output, scope));
    var all = compiled(raw, null, scope);
    var expected = new TreeMap<Integer, List<String>>();
    for (var line : Files.readAllLines(coverage)) {
      if (!line.startsWith("CLC-")) continue;
      var pair = line.split("\t");
      assertNull(expected.put(Integer.parseInt(pair[0].substring(4)), Arrays.stream(pair[1].split(" "))
          .map(word -> word.substring("DEP-".length(), word.indexOf('='))).toList()));
    }
    assertEquals(44, expected.size());
    assertEquals(48, requests.size());
    assertEquals(89, expected.values().stream().mapToInt(List::size).sum());
    var accepted = new ArrayList<String>();
    for (var entry : requests.entrySet()) {
      var request = entry.getValue();
      var requestClass = reasoner.describedType(request.getSemantics());
      assertTrue(requestClass.is(SemanticType.AUTHORITY_IDENTITY));
      assertEquals(reasoner.resolveConcept("land.dependencies:" + entry.getKey()).getUrn(),
          requestClass.getUrn());
      assertTrue(reasoner.resolving(reasoner.coreObservable(request)).stream()
          .anyMatch(head -> head.getUrn().equals(outputHead)));
      assertTrue(reasoner.resolves(request, output, null));
      assertTrue(ClassificationProjection.supported(request, scope).test(producer));
      var restricted = ClassificationProjection.bind(raw, producer, request, scope);
      assertFalse(raw.getParameters().containsKey(CompiledValueMapping.REQUESTED_CATEGORY));
      var transported = mapper.readValue(mapper.writeValueAsBytes(restricted), ServiceCall.class);
      String urn = transported.getParameters().get(CompiledValueMapping.REQUESTED_CATEGORY, String.class);
      assertEquals(requestClass.getUrn(), urn);
      var mapping = compiled(transported, reasoner.resolveConcept(urn), scope);
      int gridKey = 0;
      for (var code : expected.entrySet()) {
        int official = code.getKey();
        var identity = (Concept) all.lookup(new Object[] { official }, scope);
        assertNotNull(identity);
        boolean hit = code.getValue().contains(entry.getKey());
        if (hit) accepted.add(official + " -> " + entry.getKey());
        for (int rawKey : new int[] { official, ++gridKey }) {
          var got = (Concept) mapping.lookup(new Object[] { rawKey }, scope);
          assertEquals(hit ? identity.getUrn() : null, got == null ? null : got.getUrn(),
              () -> entry.getKey() + " at " + rawKey);
        }
      }
      for (Object missing : new Object[] { null, 0, -9999, Double.NaN, 1.5 })
        assertNull(mapping.lookup(new Object[] { missing }, scope));
    }
    assertEquals(89, accepted.size());
  }

  private static CompiledValueMapping compiled(
      ServiceCall call, Concept restriction, ContextScope scope) {
    MappingActions.verify(call, scope);
    var args = call.getParameters();
    return CompiledValueMapping.compile(args.get("codelist", Codelist.class),
        args.get("accordingTo", String.class), args.get("mappingInput", String.class),
        scope, restriction);
  }
}
