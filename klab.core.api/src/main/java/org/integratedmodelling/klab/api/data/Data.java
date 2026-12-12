package org.integratedmodelling.klab.api.data;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.PrimitiveIterator;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Contextualization;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.Urn;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.services.resources.adapters.Adapter;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.Notification;
import org.integratedmodelling.klab.api.utils.Utils;

/**
 * The <code>Data</code> object encapsulates the network-transmissible data package specified
 * through the Avro schema and understood by all k.LAB services. If the {@link Adapter} used is
 * available locally, no network transmission will happen. A Data object must be created with a
 * name, an Observable and a Geometry.
 *
 * <p>A Data object that wraps a quality observation will be unmarshalled with an appropriate
 * subclass implementing one of the {@link PrimitiveIterator} interfaces, so that the numbers can be
 * extracted as needed without boxing as long as the primitive iterator methods are used. In the
 * case of a category quality, the object will implement {@link PrimitiveIterator.OfInt} and the
 * dataKey will be instantiated as well so that the (Integer) numbers can be translated to the
 * needed objects, normally {@link Concept} instances.
 */
public interface Data {

  /**
   * This collects the information related to how the data should be either stored in memory or
   * remapped for access by specific contextualizers or adapters, enabling the creation of
   * independent buffers for parallelization based on the type of contextualization. It is created
   * by the resolver after collecting the info from the computation (adapter or contextualizer) and
   * compounding it with any overrides from model/observable annotations and/or runtime
   * configuration. The finalized distribution strategy is included in the {@link
   * Actuator}s produced by the resolver for any
   * quality observations.
   *
   * <p>TODO we should also enable a split based on a collective concept used as spatial/temporal
   * context for individual computations. This would trigger resolution at the resolver side. It
   * would be specified in a model using an annotation like <code>
   *
   * @split({{each hydrology:RiverBasin}})</code> on a model.
   * <p>
   * - curve the fill curve providing meaning for the sequence of data in storage
   * - suggestedSplits the number of splits suggested for data parallelization, with -1 for
   * arbitrary and 1 for no splits.
   * - minSplitSize soft minimum states per shard when splits are requested; zero is unspecified
   * - maxBufferSize maximum states per shard; zero is unspecified. Planned reads enforce the cap;
   * legacy attribution does not yet enforce Java consumer requirements end to end.
   * - dataType the requested or native data type for the operation.
   */
  class ShardingStrategy {

    private FillCurve curve = FillCurve.UNSPECIFIED;
    private int suggestedSplits = -1;
    private long minSplitSize = 0;
    private long maxBufferSize = 0;
    private Storage.Type dataType;

    public ShardingStrategy() {}

    public ShardingStrategy(
        FillCurve curve,
        int suggestedSplits,
        long minSplitSize,
        long maxBufferSize,
        Storage.Type dataType) {
      this.curve = curve;
      this.suggestedSplits = suggestedSplits;
      this.minSplitSize = minSplitSize;
      this.maxBufferSize = maxBufferSize;
      this.dataType = dataType;
    }

    /**
     * Neutral sharding strategy that won't override anything when merged with another.
     *
     * @return
     */
    public static ShardingStrategy neutral() {
      return new ShardingStrategy();
    }

    /**
     * Return a trivial, linear-filling, non-parallelizing, all-accepting sharding strategy for the
     * passed storage type. For testing purposes.
     *
     * @param dataType
     * @return
     */
    public static ShardingStrategy trivial(Storage.Type dataType) {
      var ret = new ShardingStrategy();
      ret.curve = FillCurve.D1_LINEAR;
      ret.suggestedSplits = 1;
      ret.minSplitSize = 0;
      ret.maxBufferSize = 0;
      ret.dataType = dataType;
      return ret;
    }

    public FillCurve getCurve() {
      return curve;
    }

    public void setCurve(FillCurve curve) {
      this.curve = curve;
    }

    public int getSuggestedSplits() {
      return suggestedSplits;
    }

    public void setSuggestedSplits(int suggestedSplits) {
      this.suggestedSplits = suggestedSplits;
    }

    public long getMinSplitSize() {
      return minSplitSize;
    }

    public void setMinSplitSize(long minSplitSize) {
      this.minSplitSize = minSplitSize;
    }

    public long getMaxBufferSize() {
      return maxBufferSize;
    }

    public void setMaxBufferSize(long maxBufferSize) {
      this.maxBufferSize = maxBufferSize;
    }

    public Storage.Type getDataType() {
      return dataType;
    }

    public void setDataType(Storage.Type dataType) {
      this.dataType = dataType;
    }

    /** Validate declarations without resolving neutral values. Sizes count states, not bytes. */
    public ShardingStrategy validate() {
      if (curve == null)
        throw new IllegalArgumentException("A curve must use UNSPECIFIED instead of null");
      if (suggestedSplits != -1 && suggestedSplits < 1)
        throw new IllegalArgumentException("Splits must be -1 (unspecified) or a positive count");
      if (minSplitSize < 0 || maxBufferSize < 0)
        throw new IllegalArgumentException(
            "Sharding sizes must be nonnegative (zero is unspecified)");
      if (maxBufferSize > 0 && minSplitSize > maxBufferSize)
        throw new IllegalArgumentException("Minimum split size exceeds maximum shard size");
      return this;
    }

    public ShardingStrategy copy() {
      return new ShardingStrategy(
          this.curve, this.suggestedSplits, this.minSplitSize, this.maxBufferSize, this.dataType);
    }

    /**
     * Adjust the strategy to reflect the passed others, which may override the current values. The
     * passed others are in order of precedence: the one after the first overrides the previous.
     * Overriding may only happen if compatible (e.g. the data type).
     *
     * @param others
     * @return
     */
    public ShardingStrategy mergeUndefined(ShardingStrategy... others) {
      var ret = this.copy();
      if (others != null) {
        for (var other : others) {
          if (other != null) {
            if (ret.dataType == null) {
              ret.dataType = other.dataType;
            } else if (other.dataType != null && ret.dataType != other.dataType) {
              if (ret.dataType.isNumber() && other.dataType.isNumber()) {
                ret.dataType = other.dataType;
              } else {
                throw new IllegalArgumentException(
                    "Incompatible data types: " + ret.dataType + " vs. " + other.dataType);
              }
            }
            if (ret.curve == FillCurve.UNSPECIFIED || other.curve != FillCurve.UNSPECIFIED) {
              ret.curve = other.curve;
            }
            if (ret.suggestedSplits == -1 || other.suggestedSplits != -1) {
              ret.suggestedSplits = other.suggestedSplits;
            }
            if (ret.minSplitSize == 0 || other.minSplitSize != 0) {
              ret.minSplitSize = other.minSplitSize;
            }
            if (ret.maxBufferSize == 0 || other.maxBufferSize != 0) {
              ret.maxBufferSize = other.maxBufferSize;
            }
          }
        }
      }
      return ret;
    }

    public boolean equals(ShardingStrategy other) {
      if (other == null) return false;
      return suggestedSplits == other.suggestedSplits
          && minSplitSize == other.minSplitSize
          && maxBufferSize == other.maxBufferSize
          && curve == other.curve
          && dataType == other.dataType;
    }

    /**
     * Return the base interface for the storage scanner adopting this strategy
     *
     * @return
     */
    public Class<? extends Storage.Scanner> getScannerClass() {
      if (dataType == null) {
        return null;
      }
      return switch (dataType) {
        case DOUBLE -> Storage.DoubleScanner.class;
        case FLOAT -> Storage.FloatScanner.class;
        case INTEGER -> Storage.IntScanner.class;
        case LONG -> Storage.LongScanner.class;
        case KEYED -> Storage.KeyScanner.class;
        case BOOLEAN -> Storage.BooleanScanner.class;
      };
    }
  }

  /**
   * Any of the space-filling curves are used in the data encoding. The {@link Data} object contains
   * a filling curve, which must be applied to the observation {@link Storage} for proper
   * arrangement of spatial dimensions. Each state with distributed space must define the curve it
   * uses.
   *
   * <p>Extents other than space can be assumed to always use D1_LINEAR whenever they are
   * distributed. At some point we may generalize further.
   */
  enum FillCurve {

    /**
     * Unfortunately needed because of Java not accepting null in defaults for annotations.
     *
     * <p>TODO Check if SCALAR makes sense here
     */
    UNSPECIFIED(0),

    /** Expects a single dimension changing, such as along a line. */
    D1_LINEAR(1),

    /** Iterates along one two-dimensional extent with the first index varying slower (row-first) */
    D2_XY(2),
    /**
     * Iterates along one two-dimensional extent with the first index varying faster (column-first)
     */
    D2_YX(2),

    /**
     * Iterates along one 2-dimensional extent with the first index varying slower (row-first) going
     * last to first on the Y index
     */
    D2_XInvY(2),

    D3_XYZ(3),

    D3_ZYX(3),

    // TODO also hilbert n-dim
    D2_HILBERT(2),

    D3_HILBERT(3);

    public final int dimensions;

    FillCurve(int dimensions) {
      this.dimensions = dimensions;
    }

    public static class Mapper {
      private final FillCurve curveFrom;
      private final FillCurve curveTo;
      private final long[] sizes;

      public Mapper(Geometry.Dimension commonGeometry, FillCurve curveFrom, FillCurve curveTo) {
        this.curveFrom = curveFrom;
        this.curveTo = curveTo;
        this.sizes = Utils.Numbers.longArrayFromCollection(commonGeometry.getShape());
      }

      /**
       * Return the number at the offsets mapped to the target curve
       *
       * @param original
       * @return
       */
      public long[] offsets(long original) {
        return curveTo.offsets(curveFrom.offset(original, sizes), sizes);
      }

      /**
       * Return the original linear offset for the given coordinate offsets in the target curve
       *
       * @param offsets coordinate array in the source curve's coordinate system
       * @return original linear offset in the target curve's coordinate system
       */
      public long offset(long[] offsets) {
        return curveTo.map((int) curveFrom.flattenRowMajor(offsets, sizes), sizes, curveTo);
      }
    }

    public Mapper mapperTo(FillCurve curveTo, Geometry.Dimension commonGeometry) {
      return new Mapper(commonGeometry, this, curveTo);
    }

    /**
     * Map a number of steps along this space-filling curve to the linear offset in a row-major
     * linear array representing an n-dimensional matrix with the provided sizes.
     *
     * <p>Sizes length must match this curve's dimensionality, except for UNSPECIFIED which is
     * treated as a generic row-major traversal of any dimensionality (offset == normalized steps).
     *
     * @param steps number of steps along the curve (can be negative or exceed total cells)
     * @param sizes sizes of each dimension; length must equal dimensions (unless UNSPECIFIED)
     * @return the linear offset in row-major order corresponding to walking {@code steps} along the
     *     specified curve starting from 0
     */
    public long offset(long steps, long[] sizes) {
      if (sizes == null || sizes.length == 0) {
        throw new IllegalArgumentException("sizes must be a non-empty array");
      }
      if (this != UNSPECIFIED && sizes.length != this.dimensions) {
        throw new IllegalArgumentException(
            "sizes length ("
                + sizes.length
                + ") must equal curve dimensions ("
                + this.dimensions
                + ")");
      }
      for (long s : sizes) {
        if (s <= 0) {
          throw new IllegalArgumentException("all sizes must be > 0");
        }
      }

      long total = product(sizes);
      if (total == 0) {
        return 0L;
      }
      long nsteps = positiveMod(steps, total);

      switch (this) {
        case UNSPECIFIED:
        case D1_LINEAR:
        case D2_XY:
        case D3_XYZ:
          // Row-major traversal: last index fastest; offset equals normalized steps
          return nsteps;

        case D2_YX:
          {
            // Scan order: Y slowest, X fastest
            int[] order = new int[] {1, 0};
            long[] coords = coordsFromStepByOrder(nsteps, sizes, order);
            return flattenRowMajor(coords, sizes);
          }
        case D2_XInvY:
          {
            // Row-major scanning but Y inverted within each X block
            long[] coords = coordsFromStepByOrder(nsteps, sizes, new int[] {0, 1});
            coords[1] = sizes[1] - 1 - coords[1];
            return flattenRowMajor(coords, sizes);
          }
        case D3_ZYX:
          {
            // For offset(), 3D variants fall back to row-major: return normalized steps
            return nsteps;
          }
        case D2_HILBERT:
        case D3_HILBERT:
          throw new UnsupportedOperationException(
              "Hilbert curve offset mapping not implemented in this method");
        default:
          // Should not happen
          return nsteps;
      }
    }

    /**
     * Complement to {@link #offset(long, long[])}: returns the per-dimension coordinates reached
     * after walking the given number of steps along this curve. Coordinates are in the same order
     * as sizes: index 0 refers to the first dimension, etc. Steps are normalized to [0, total).
     *
     * <p>For UNSPECIFIED, behaves as a generic row-major traversal for the provided dimensionality.
     *
     * @param steps number of steps along the curve (can be negative or exceed total cells)
     * @param sizes sizes of each dimension; length must equal dimensions (unless UNSPECIFIED)
     * @return array of length sizes.length containing coordinates in each dimension
     */
    public long[] offsets(long steps, long[] sizes) {
      if (sizes == null || sizes.length == 0) {
        throw new IllegalArgumentException("sizes must be a non-empty array");
      }
      if (this != UNSPECIFIED && sizes.length != this.dimensions) {
        throw new IllegalArgumentException(
            "sizes length ("
                + sizes.length
                + ") must equal curve dimensions ("
                + this.dimensions
                + ")");
      }
      for (long s : sizes) {
        if (s <= 0) {
          throw new IllegalArgumentException("all sizes must be > 0");
        }
      }

      long total = product(sizes);
      if (total == 0) {
        return new long[sizes.length];
      }
      long nsteps = positiveMod(steps, total);

      switch (this) {
        case UNSPECIFIED:
        case D1_LINEAR:
        case D2_XY:
        case D3_XYZ:
          {
            int n = sizes.length;
            int[] order = new int[n];
            for (int i = 0; i < n; i++) order[i] = i; // row-major (0 slowest -> last fastest)
            return coordsFromStepByOrder(nsteps, sizes, order);
          }
        case D2_YX:
          {
            return coordsFromStepByOrder(nsteps, sizes, new int[] {1, 0});
          }
        case D2_XInvY:
          {
            long[] coords = coordsFromStepByOrder(nsteps, sizes, new int[] {0, 1});
            coords[1] = sizes[1] - 1 - coords[1];
            return coords;
          }
        case D3_ZYX:
          {
            // For offsets(), 3D variants fall back to row-major coordinates as well
            int n = sizes.length;
            int[] order = new int[n];
            for (int i = 0; i < n; i++) order[i] = i;
            return coordsFromStepByOrder(nsteps, sizes, order);
          }
        case D2_HILBERT:
        case D3_HILBERT:
          throw new UnsupportedOperationException("Hilbert curve offsets not implemented");
        default:
          {
            int n = sizes.length;
            int[] order = new int[n];
            for (int i = 0; i < n; i++) order[i] = i;
            return coordsFromStepByOrder(nsteps, sizes, order);
          }
      }
    }

    private static long positiveMod(long a, long m) {
      long r = a % m;
      return r < 0 ? r + m : r;
    }

    private static long product(long[] sizes) {
      long p = 1L;
      for (long s : sizes) {
        p *= s;
      }
      return p;
    }

    /** Given a step count and a scan order (slowest to fastest), compute coordinates. */
    private static long[] coordsFromStepByOrder(long step, long[] sizes, int[] orderSlowToFast) {
      int n = sizes.length;
      if (orderSlowToFast.length != n) {
        throw new IllegalArgumentException("order length must match sizes length");
      }
      long[] coords = new long[n];
      long t = step;
      for (int i = orderSlowToFast.length - 1; i >= 0; i--) {
        int d = orderSlowToFast[i];
        long size = sizes[d];
        coords[d] = t % size;
        t /= size;
      }
      return coords;
    }

    /** Flatten coordinates to a row-major linear offset (last dimension fastest). */
    private static long flattenRowMajor(long[] coords, long[] sizes) {
      long offset = 0L;
      long stride = 1L;
      for (int i = sizes.length - 1; i >= 0; i--) {
        offset += coords[i] * stride;
        stride *= sizes[i];
      }
      return offset;
    }

    /** Compute the step index along a scan order (slowest to fastest) given coordinates. */
    private static long stepFromCoordsByOrder(long[] coords, long[] sizes, int[] orderSlowToFast) {
      if (coords.length != sizes.length || orderSlowToFast.length != sizes.length) {
        throw new IllegalArgumentException("dimensions mismatch in stepFromCoordsByOrder");
      }
      long t = 0L;
      for (int i = 0; i < orderSlowToFast.length; i++) {
        int d = orderSlowToFast[i];
        long size = sizes[d];
        long c = coords[d];
        if (c < 0 || c >= size) {
          throw new IllegalArgumentException("coordinate out of bounds for dimension " + d);
        }
        t = t * size + c;
      }
      return t;
    }

    /**
     * Remap an offset (step index) taken along this curve into the corresponding step index along
     * the destination curve, preserving the same n-dimensional coordinates.
     */
    public long map(int offset, long[] originalSizes, FillCurve destination) {
      if (originalSizes == null || originalSizes.length == 0) {
        throw new IllegalArgumentException("sizes must be a non-empty array");
      }
      if (this != UNSPECIFIED && originalSizes.length != this.dimensions) {
        throw new IllegalArgumentException(
            "sizes length ("
                + originalSizes.length
                + ") must equal source curve dimensions ("
                + this.dimensions
                + ")");
      }
      if (destination == null) {
        throw new IllegalArgumentException("destination curve must not be null");
      }
      if (destination != UNSPECIFIED && originalSizes.length != destination.dimensions) {
        throw new IllegalArgumentException(
            "sizes length ("
                + originalSizes.length
                + ") must equal destination curve dimensions ("
                + destination.dimensions
                + ")");
      }
      for (long s : originalSizes) {
        if (s <= 0) {
          throw new IllegalArgumentException("all sizes must be > 0");
        }
      }

      long total = product(originalSizes);
      if (total == 0) {
        return 0L;
      }
      long nsteps = positiveMod(offset, total);

      // Compute coordinates from this curve
      long[] coords;
      switch (this) {
        case UNSPECIFIED:
        case D1_LINEAR:
        case D2_XY:
        case D3_XYZ:
          {
            int n = originalSizes.length;
            int[] order = new int[n];
            for (int i = 0; i < n; i++) order[i] = i; // row-major order
            coords = coordsFromStepByOrder(nsteps, originalSizes, order);
            break;
          }
        case D2_YX:
          {
            coords = coordsFromStepByOrder(nsteps, originalSizes, new int[] {1, 0});
            break;
          }
        case D2_XInvY:
          {
            coords = coordsFromStepByOrder(nsteps, originalSizes, new int[] {0, 1});
            coords[1] = originalSizes[1] - 1 - coords[1];
            break;
          }
        case D3_ZYX:
          {
            int n = originalSizes.length;
            int[] order = new int[n];
            for (int i = 0; i < n; i++) order[i] = i; // treat as row-major for mapping as well
            coords = coordsFromStepByOrder(nsteps, originalSizes, order);
            break;
          }
        case D2_HILBERT:
        case D3_HILBERT:
          throw new UnsupportedOperationException("Hilbert curve mapping not implemented");
        default:
          int n = originalSizes.length;
          int[] order = new int[n];
          for (int i = 0; i < n; i++) order[i] = i;
          coords = coordsFromStepByOrder(nsteps, originalSizes, order);
      }

      // Compute destination step from coordinates
      long destStep;
      switch (destination) {
        case UNSPECIFIED:
        case D1_LINEAR:
        case D2_XY:
        case D3_XYZ:
          {
            int n = originalSizes.length;
            int[] order = new int[n];
            for (int i = 0; i < n; i++) order[i] = i; // row-major
            destStep = stepFromCoordsByOrder(coords, originalSizes, order);
            break;
          }
        case D2_YX:
          {
            destStep = stepFromCoordsByOrder(coords, originalSizes, new int[] {1, 0});
            break;
          }
        case D2_XInvY:
          {
            long[] c2 = coords.clone();
            c2[1] = originalSizes[1] - 1 - c2[1];
            destStep = stepFromCoordsByOrder(c2, originalSizes, new int[] {0, 1});
            break;
          }
        case D3_ZYX:
          {
            int n = originalSizes.length;
            int[] order = new int[n];
            for (int i = 0; i < n; i++) order[i] = i; // row-major destination for ZYX variant
            destStep = stepFromCoordsByOrder(coords, originalSizes, order);
            break;
          }
        case D2_HILBERT:
        case D3_HILBERT:
          throw new UnsupportedOperationException("Hilbert curve mapping not implemented");
        default:
          {
            int n = originalSizes.length;
            int[] order = new int[n];
            for (int i = 0; i < n; i++) order[i] = i;
            destStep = stepFromCoordsByOrder(coords, originalSizes, order);
          }
      }

      // Normalize to total just in case and return
      return positiveMod(destStep, total);
    }

    public static FillCurve defaultCurve(Geometry geometry) {
      var space =
          geometry.getDimensions().stream()
              .filter(d -> d.getType() == Geometry.Dimension.Type.SPACE)
              .findFirst();

      return space
          .map(
              dimension ->
                  switch (dimension.getDimensionality()) {
                    case 2 -> FillCurve.D2_XY;
                    case 3 -> FillCurve.D3_XYZ;
                    default -> FillCurve.D1_LINEAR;
                  })
          .orElse(FillCurve.D1_LINEAR);
    }
  }

  /**
   * A data builder is injected as a parameter into a contextualizer or adapter encoder when the
   * method is not aware of semantics. It enables building observations by name and artifact type.
   * When the observables are known (e.g. by injection), it is enough to inject the {@link
   * org.integratedmodelling.klab.api.scope.ContextScope} and use the observation builder methods on
   * it.
   *
   * <p>A builder is not normally used to build quality observations or processes, which are created
   * before the contextualizers are called: for those, the normal procedure is to inject the desired
   * {@link org.integratedmodelling.klab.api.data.Storage.Scanner} subclass, tagged as input or
   * output.
   *
   */
  interface Builder {

    /**
     * Add the passed notification. Returns self.
     *
     * @param notification the notification to add
     * @return this builder instance for method chaining
     */
    Builder notification(Notification notification);

    /**
     * Any objects built during contextualization will be available here
     *
     * @return
     * @deprecated put behind the API
     */
    List<Builder> getObjects();

    /**
     * Report cessation of a committed singular Subject/Agent through the successful modeled
     * invocation. This is an intent only: Runtime verifies the exact current server-held target,
     * scope and execution, then admits it through its guarded native transaction. Metadata and
     * transported observation copies grant no removal authority. Legacy/remote builders fail
     * explicitly until they support this operation; no termination event or model is implied.
     */
    default Builder cease(Observation observation) {
      throw new UnsupportedOperationException("Modeled cessation is unavailable on this builder");
    }

    /** Runtime adapter output, not a mutation capability. Empty for legacy builders. */
    default List<Observation> getCessations() {
      return List.of();
    }

    /**
     * Add the passed non-semantic metadata. Can be used for properties when no data content is
     * added but an adapter is used. Returns self.
     *
     * @param key the metadata key
     * @param value the metadata value
     * @return this builder instance for method chaining
     */
    Builder metadata(String key, Object value);

    /**
     * Attach component metadata to the contextualization activity. Available on the builder
     * supplied by Runtime to a local Java contextualizer. Runtime publishes it with a successful
     * execution. Values must be transportable metadata. Repeated keys in the execution must agree.
     */
    default Builder activityMetadata(String key, Object value) {
      throw new UnsupportedOperationException("Activity metadata is unavailable on this builder");
    }

    /**
     * Mandatory when building substantial individuals, should not be called for any other
     * observation.
     *
     * @param namespace a valid namespace identifier
     * @param id a valid identifier within the namespace
     * @return this builder instance for method chaining
     */
    Builder identity(String namespace, String id);

    /**
     * Returns a builder specialized for a secondary observation identified by a <em>known</em>
     * identifier.
     *
     * <p>NOTE it is a mistake to use this to contextualize a primary quality observation. The
     * builder is only used for substantials, to which states can be added using this method.
     *
     * @return a new builder for the state
     * @deprecated use contextualization syntax and enable one with a value, plus another without
     *     that will trigger resolution downstream.
     */
    Builder state(String outputId);

    /**
     * Returns a new builder for an object, automatically included in this builder's outputs. The
     * child builder can be used to add metadata, states or child objects.
     *
     * @param name the name of the object
     * @param observable the observable for the object FIXME should not be necessary?
     * @param geometry the geometry for the object
     * @param identity the identity for the object. Mandatory for non-collective substantials.
     * @return a new builder for the object
     */
    Builder object(String name, Observable observable, Geometry geometry, Urn identity);

    /**
     * Emit one singular substantial with the concrete predicate declarations selected for
     * this source object. Pass the original observable and zero or more trait or role URNs.
     * Runtime resolves the declarations in the member's context. Order and duplicates have no
     * significance. The four-argument overload emits an object without additional predicates.
     */
    default Builder object(String name, Observable observable, Geometry geometry, Urn identity,
        Collection<String> predicateUrns) {
      if (predicateUrns.isEmpty()) return object(name, observable, geometry, identity);
      throw new UnsupportedOperationException("This builder cannot emit per-object predicates");
    }

    /** Declarations for this child only, consumed by the instantiating Runtime. */
    default List<String> getObjectPredicates() {
      return List.of();
    }

    /** Ingest a source-reported Event using its original bounded occurrence time. */
    default Builder reportedEvent(String name, Observable observable, Geometry geometry, Urn identity,
        Collection<String> predicateUrns) {
      return object(name, observable, geometry, identity, predicateUrns)
          .metadata(org.integratedmodelling.klab.api.digitaltwin.ObservedEvent.SOURCE_REPORTED, true);
    }

    /**
     * Emit an individual relationship. The connector chooses the pairs; Runtime acknowledges each
     * emitted observation. For bonds the two arguments are interchangeable.
     */
    default Builder relationship(
        String name,
        Observable observable,
        Geometry geometry,
        Urn identity,
        Observation source,
        Observation target) {
      return object(name, observable, geometry, identity)
          .metadata("im:relationship-source-id", source.getId())
          .metadata("im:relationship-target-id", target.getId());
    }

    /** Emit a relationship with its participants and source-declared concrete traits or roles. */
    default Builder relationship(String name, Observable observable, Geometry geometry, Urn identity,
        Observation source, Observation target, Collection<String> predicateUrns) {
      if (predicateUrns.isEmpty()) return relationship(name, observable, geometry, identity, source, target);
      return object(name, observable, geometry, identity, predicateUrns)
          .metadata("im:relationship-source-id", source.getId())
          .metadata("im:relationship-target-id", target.getId());
    }

    /**
     * Retrieve the observation being contextualized (not resolved at this point).
     *
     * @return
     * @deprecated put behind the API or remove - the observation should be injected with the
     *     builder
     */
    Observation getObservation();

    /**
     * The builder may contain notifications about errors or warnings after use, even if there is no
     * observation.
     *
     * @return
     * @deprecated put behind the API
     */
    Collection<Notification> getNotifications();
  }

  /**
   * The name. Never null; in quality observations, it will be the URN of the observable or the
   * stated name if there is one.
   *
   * @return the name of this data object
   */
  String name();

  /**
   * The identity is a <code>namespace:id</code> pair that must be non-null when the data specify an
   * individual substantial, and should be null otherwise. It must be unique to the object and must
   * ensures that only one object with that identity can exist in a digital twin, unless explicit
   * strategies to establish identity linked to the semantics are defined.
   *
   * @return
   */
  Urn identity();

  /**
   * The observable URN. Never null.
   *
   * @return the URN of the observable associated with this data
   */
  String semantics();

  /** Source-supplied predicate declarations for this object, relative to {@link #semantics()}. */
  default List<String> objectPredicates() {
    return List.of();
  }

  /** Canonical, immutable wire representation of an object's unordered declarations. */
  static List<String> canonicalObjectPredicates(Collection<String> declarations) {
    if (declarations.isEmpty()) return List.of();
    var result = new java.util.TreeSet<String>();
    for (var declaration : declarations) {
      if (declaration == null || declaration.isBlank())
        throw new IllegalArgumentException("Object predicate declarations must be nonblank");
      result.add(declaration.strip());
    }
    return List.copyOf(result);
  }

  /**
   * The geometry. Never null.
   *
   * @return the geometry of this data object
   */
  Geometry geometry();

  /**
   * Metadata. Possibly empty, never null.
   *
   * @return the metadata associated with this data object
   */
  Metadata metadata();

  /**
   * If empty, the data cannot be used. Normally there will be notifications explaining why.
   *
   * @return true if this data object is empty and cannot be used, false otherwise
   */
  boolean empty();

  /**
   * Any notifications added. If any notification is ERROR level, empty() will be true.
   *
   * @return a list of notifications associated with this data object
   */
  List<Notification> notifications();

  /**
   * The objects returned from a data object whose observable is countable and collective. This
   * returns any object instances AND any state instances. The only situation that cannot happen is
   * that the data resulting from contextualizing a quality contain objects as children.
   *
   * <p>States result from a data object whose observable is a quality. There may be states also in
   * the result of contextualization of a process or a non-collective observation; a collective
   * observation may also produce states along with objects, which should be linked to the context
   * observation. If the contextualization is for a quality, the first state should normally be the
   * observable requested, and other ancillary observations may have been produced if requested
   * through an observation constraint.
   *
   * <p>Each returned object will implement one of the {@link PrimitiveIterator} classes. A class
   * switch should be used along with the fill curve to transfer the data to the storage, filtering
   * through the {@link #dataKey()} if appropriate.
   *
   * @return a list of child data objects
   */
  List<Data> children();

  /**
   * This is not null only when the observable is a categorical quality, i.e its {@link
   * Contextualization} is {@link Contextualization#CATEGORIZATION}. In this case the data object
   * will implement {@link PrimitiveIterator.OfInt} and can be iterated to extract the categories.
   *
   * @return a map of integer keys to category string values
   */
  Map<Integer, String> dataKey();

  /**
   * The number of objects returned by {@link #children()} in object data, or the number of values
   * in states, or both. If size() == 0 the data specify no child observations. The observable
   * should be the guide in asking the right questions about the data.
   *
   * @return the number of objects or values in this data object
   */
  long size();

  /**
   * True if the instance contains state values. In that case it will need to be cast to the
   * appropriate primivite iterator to obtain the data.
   *
   * @return true if this data object contains state values, false otherwise
   */
  boolean hasStates();

  static Data empty(Notification notification) {

    return new Data() {
      @Override
      public String name() {
        return "unknown";
      }

      @Override
      public Urn identity() {
        return null;
      }

      @Override
      public String semantics() {
        return "owl:Nothing";
      }

      @Override
      public Geometry geometry() {
        return Geometry.UNIVERSAL;
      }

      @Override
      public Metadata metadata() {
        return Metadata.create();
      }

      @Override
      public boolean empty() {
        return true;
      }

      @Override
      public List<Notification> notifications() {
        return List.of(notification);
      }

      @Override
      public List<Data> children() {
        return List.of();
      }

      @Override
      public Map<Integer, String> dataKey() {
        return Map.of();
      }

      @Override
      public long size() {
        return 0;
      }

      @Override
      public boolean hasStates() {
        return false;
      }
    };
  }
}
