package org.integratedmodelling.klab.services.runtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.integratedmodelling.klab.api.knowledge.CollectiveSelectionView;
import org.junit.jupiter.api.Test;

/** Fixed selection workload shared with the pre-distribution baseline. Timing is diagnostic only. */
class DistributedQualityCostTest {
  @Test void selectingThirteenMembersTwiceChecksEachMemberOncePerPass() throws Exception {
    CollectiveSelectionExecutionTest.configure();
    for (int pass = 0; pass < 4; pass++) {
      var t = new CollectiveSelectionExecutionTest();
      t.setup();
      t.traits.put(t.qualified.asConcept().getUrn(), List.of(t.beech, t.mature));
      for (int m = 0; m < 13; m++)
        t.member(-30-m, "T"+m, m % 2 == 0 ? t.beech : t.oak, t.mature);
      t.complete();
      clearInvocations(t.reasoner);
      var start = System.nanoTime();
      var a = t.query();
      var b = t.query();
      var ms = (System.nanoTime() - start) / 1_000_000.0;
      var p = t.proof(a);
      assertFalse(a.isEmpty() || b.isEmpty());
      assertEquals(13, p.members().size());
      assertEquals(7, a.getChildrenCount());
      assertEquals(p.selectedIds(), t.proof(b).selectedIds());
      var calls = mockingDetails(t.reasoner).getInvocations().stream().collect(Collectors.groupingBy(
          c -> c.getMethod().getName(), TreeMap::new, Collectors.counting()));
      var bytes = a.getMetadata().get(CollectiveSelectionView.DATA_KEY)
          .toString().getBytes(StandardCharsets.UTF_8).length;
      System.out.println("FIXED pass=" + pass + " timeMs=" + ms + " calls=" + calls + " bytes=" + bytes);
      assertTrue(calls.getOrDefault("lexicalRoot", 0L) <= 12, calls::toString);
      assertTrue(calls.getOrDefault("resolveObservable", 0L) <= 6, calls::toString);
      assertTrue(calls.getOrDefault("capabilities", 0L) <= 46, calls::toString);
      assertTrue(calls.getOrDefault("is", 0L) <= 196, calls::toString);
      // 26 member reads plus six binding reads. There were 84 calls per accessor
      // when the two family checks each fetched the same attributions again.
      assertTrue(calls.getOrDefault("directTraits", 0L) <= 32, calls::toString);
      assertTrue(calls.getOrDefault("directRoles", 0L) <= 32, calls::toString);
      assertTrue(calls.getOrDefault("satisfiable", 0L) <= 52, calls::toString);
      assertTrue(bytes <= 2682, "Unexpected selection payload growth");
    }
  }
}
