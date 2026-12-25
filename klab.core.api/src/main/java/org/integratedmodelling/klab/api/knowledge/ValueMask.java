package org.integratedmodelling.klab.api.knowledge;

import java.io.Serializable;
import java.util.Base64;
import java.util.BitSet;
import java.util.List;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.StorageScan;

/**
 * Known exclusions from the most recent evaluation of where/when. A missing output outside
 * these bits is unknown. A stored false is a valid result. Offsets are local to the specified
 * output partition and fill curve. All-included partitions are omitted.
 */
public record ValueMask(List<Part> parts) implements Serializable {
  public static final String METADATA_KEY = "im:value-exclusions";

  public ValueMask {
    parts = List.copyOf(parts);
  }

  public record Part(StorageScan.Partition partition, Data.FillCurve curve, StorageScan.Slice slice,
      String excluded) implements Serializable {
    public static Part of(StorageScan.View view, BitSet bits) {
      return new Part(view.partition(), view.curve(), view.slice(),
          Base64.getEncoder().encodeToString(bits.toByteArray()));
    }

    public BitSet exclusions() {
      return BitSet.valueOf(Base64.getDecoder().decode(excluded));
    }
  }
}
