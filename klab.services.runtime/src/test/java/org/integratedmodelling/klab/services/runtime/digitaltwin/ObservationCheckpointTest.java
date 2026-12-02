package org.integratedmodelling.klab.services.runtime.digitaltwin;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ObservationCheckpointTest {
  @Test void portableValuesKeepTheirTypeAndPrecision() {
    var numbers = List.of((byte) 1, (short) 2, 3, 4L, 0.125f, -0.0d,
        new BigInteger("10000000000000000000000000000"), new BigDecimal("0.00123000"));
    Map<String, Object> input = Map.of("nested", Arrays.asList(numbers, List.of("Long", "7"), null));
    assertEquals(input, ObservationCheckpoint.decode(ObservationCheckpoint.encode(input)));
    assertThrows(IllegalArgumentException.class, () -> ObservationCheckpoint.decode("{}"));
  }
}
