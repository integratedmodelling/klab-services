package org.integratedmodelling.klab.runtime.storage;

import java.util.NoSuchElementException;
import org.integratedmodelling.common.data.QualityData;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.scope.Scope;
import org.apache.avro.Schema;
import org.apache.avro.generic.PrimitivesArrays;
import org.integratedmodelling.common.data.BaseDataImpl;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.geometry.Geometry;
import org.integratedmodelling.klab.common.data.Instance;
import org.integratedmodelling.klab.common.data.impl.ShardImpl;

/** A single invocation's dense, typed Avro array in the encoding adapter's declared traversal. */
public abstract class NumericResourceBuffer implements Storage.Scanner {
  private final ShardImpl shard = new ShardImpl();
  private final ConformantScan.Box box;
  private final Data.FillCurve curve;
  private int position;

  private NumericResourceBuffer(Geometry geometry, Data.FillCurve curve, Storage.Type type) {
    this.curve = curve;
    box = box(geometry, curve);
    shard.setGeometry(geometry);
    shard.setNativeType(type);
    shard.setShardCount(1);
    var strategy = Data.ShardingStrategy.trivial(type);
    strategy.setCurve(curve);
    shard.setShardingStrategy(strategy);
  }

  public static NumericResourceBuffer create(Geometry geometry, Data.FillCurve requested, Class<?> scannerType) {
    var curve = requested == null || requested == Data.FillCurve.UNSPECIFIED
        ? Data.FillCurve.defaultCurve(geometry) : requested;
    if (scannerType == Storage.DoubleScanner.class) return new Doubles(geometry, curve);
    if (scannerType == Storage.FloatScanner.class) return new Floats(geometry, curve);
    if (scannerType == Storage.IntScanner.class) return new Ints(geometry, curve);
    if (scannerType == Storage.LongScanner.class) return new Longs(geometry, curve);
    if (scannerType == Storage.BooleanScanner.class) return new Booleans(geometry, curve);
    if (scannerType == Storage.KeyScanner.class) return new Keys(geometry, curve);
    throw new IllegalArgumentException("Unsupported resource writer " + scannerType.getName());
  }

  private static ConformantScan.Box box(Geometry geometry, Data.FillCurve curve) {
    long count = geometry.size();
    Math.toIntExact(count); // An Avro array is indexed by int.
    var space = geometry.dimension(Geometry.Dimension.Type.SPACE);
    long[] shape = space == null || space.getShape().isEmpty()
        ? new long[] {count} : space.getShape().stream().mapToLong(Long::longValue).toArray();
    ConformantScan.curve(curve, shape.length);
    var box = new ConformantScan.Box(new long[shape.length], shape);
    if (box.size != count) throw new IllegalArgumentException("Numeric resource needs one spatial slice per invocation");
    return box;
  }

  @Override public Storage.Shard shard() { return shard; }
  @Override public long size() { return box.size; }
  @Override public long position() { return position; }
  @Override public boolean hasNext() { return position < size(); }
  @Override public void spatialCoordinates(long[] xy) { box.decode(position, curve, xy); }
  @Override public long nextLong() { throw new UnsupportedOperationException("Use add to write a numeric resource value"); }

  final int advance() {
    if (!hasNext()) throw new NoSuchElementException("Too many values for the requested resource shard");
    return position++;
  }

  public final void finish(Instance.Builder instance) {
    if (position != size()) throw new IllegalStateException("Resource wrote " + position + " of " + size() + " values");
    instance.setFillingCurve(curve.name());
    setValues(instance);
  }

  abstract void setValues(Instance.Builder instance);

  private static final class Doubles extends NumericResourceBuffer implements Storage.DoubleScanner {
    private final PrimitivesArrays.DoubleArray values;

    Doubles(Geometry geometry, Data.FillCurve curve) {
      super(geometry, curve, Storage.Type.DOUBLE);
      values = new PrimitivesArrays.DoubleArray((int) size(), ARRAY_DOUBLE);
    }

    @Override public void add(double value) { values.add(advance(), value); }
    @Override public double peek() { throw new UnsupportedOperationException("Write-only resource scanner"); }
    @Override public double get() { throw new UnsupportedOperationException("Write-only resource scanner"); }
    @Override void setValues(Instance.Builder instance) { instance.setDoubleData(values); }
  }

  private static final class Floats extends NumericResourceBuffer implements Storage.FloatScanner {
    private final PrimitivesArrays.FloatArray values;

    Floats(Geometry geometry, Data.FillCurve curve) {
      super(geometry, curve, Storage.Type.FLOAT);
      values = new PrimitivesArrays.FloatArray((int) size(), ARRAY_FLOAT);
    }

    @Override public void add(float value) { values.add(advance(), value); }
    @Override public float peek() { throw new UnsupportedOperationException("Write-only resource scanner"); }
    @Override public float get() { throw new UnsupportedOperationException("Write-only resource scanner"); }
    @Override void setValues(Instance.Builder instance) { instance.setFloatData(values); }
  }

  private static final class Ints extends NumericResourceBuffer implements Storage.IntScanner {
    private final PrimitivesArrays.IntArray values;

    Ints(Geometry geometry, Data.FillCurve curve) {
      super(geometry, curve, Storage.Type.INTEGER);
      values = new PrimitivesArrays.IntArray((int) size(), ARRAY_INTEGER);
    }

    @Override public void add(int value) { values.add(advance(), value); }
    @Override public int peek() { throw new UnsupportedOperationException("Write-only resource scanner"); }
    @Override public int get() { throw new UnsupportedOperationException("Write-only resource scanner"); }
    @Override void setValues(Instance.Builder instance) { instance.setIntData(values); }
  }

  private static final class Longs extends NumericResourceBuffer implements Storage.LongScanner {
    private final PrimitivesArrays.LongArray values;

    Longs(Geometry geometry, Data.FillCurve curve) {
      super(geometry, curve, Storage.Type.LONG);
      values = new PrimitivesArrays.LongArray((int) size(), ARRAY_LONG);
    }

    @Override public void add(long value) { values.add(advance(), value); }
    @Override public long peek() { throw new UnsupportedOperationException("Write-only resource scanner"); }
    @Override public long get() { throw new UnsupportedOperationException("Write-only resource scanner"); }
    @Override void setValues(Instance.Builder instance) { instance.setLongData(values); }
  }

  private abstract static class Tagged extends NumericResourceBuffer {
    final PrimitivesArrays.IntArray values;
    final java.util.Map<CharSequence,CharSequence> key = new java.util.LinkedHashMap<>();

    Tagged(Geometry geometry, Data.FillCurve curve, Storage.Type type, String tag) {
      super(geometry, curve, type);
      values = new PrimitivesArrays.IntArray((int) size(), ARRAY_INTEGER);
      key.put(QualityData.TYPE,tag);
    }

    @Override void setValues(Instance.Builder instance) {
      instance.setIntData(values);
      instance.setDataKey(key);
    }
  }

  private static final class Booleans extends Tagged implements Storage.BooleanScanner {
    Booleans(Geometry geometry, Data.FillCurve curve) {
      super(geometry, curve, Storage.Type.BOOLEAN, QualityData.BOOLEAN);
    }
    @Override public void add(boolean value) { values.add(advance(), value ? 1 : 0); }
    @Override public void addMissing() { values.add(advance(), 2); }
    @Override public boolean peek() { throw new UnsupportedOperationException("Write-only scanner"); }
    @Override public boolean get() { throw new UnsupportedOperationException("Write-only scanner"); }
  }

  private static final class Keys extends Tagged implements Storage.KeyScanner<Concept> {
    private final java.util.Map<String,Integer> codes = new java.util.HashMap<>();

    Keys(Geometry geometry, Data.FillCurve curve) {
      super(geometry, curve, Storage.Type.KEYED, QualityData.CONCEPT);
    }

    @Override public void add(Concept value) {
      int code = 0;
      if (value != null) {
        String urn = value.getUrn();
        Integer known = codes.get(urn);
        if (known == null) {
          if (codes.size() >= QualityData.MAX_TERMS)
            throw new IllegalArgumentException("Remote category limit exceeded");
          known = codes.size()+1;
          key.put(Integer.toString(known),QualityData.checkUrn(urn));
          codes.put(urn,known);
        }
        code = known;
      }
      values.add(advance(),code);
    }
    @Override public Concept peek() { throw new UnsupportedOperationException("Write-only scanner"); }
    @Override public Concept get() { throw new UnsupportedOperationException("Write-only scanner"); }
    @Override public org.integratedmodelling.klab.api.data.mediation.classification.DataKey key() {
      throw new UnsupportedOperationException("Transport codes are private to the response");
    }
  }

  private static final Schema ARRAY_DOUBLE = Schema.createArray(Schema.create(Schema.Type.DOUBLE));
  private static final Schema ARRAY_FLOAT = Schema.createArray(Schema.create(Schema.Type.FLOAT));
  private static final Schema ARRAY_INTEGER = Schema.createArray(Schema.create(Schema.Type.INT));
  private static final Schema ARRAY_LONG = Schema.createArray(Schema.create(Schema.Type.LONG));

  public static void copyTo(Data data, Storage.Scanner destination) {
    copyTo(data,destination,null,null);
  }

  public static void copyTo(Data data, Storage.Scanner destination, Observable observable, Scope scope) {
    if (!(data instanceof BaseDataImpl encoded) || !data.hasStates() || data.empty()) {
      throw new IllegalArgumentException("Missing numeric resource payload");
    }
    var geometry = destination.shard().getGeometry();
    if (!geometry.encode().equals(data.geometry().encode())) {
      throw new IllegalArgumentException("Resource payload geometry does not match the requested shard");
    }
    var record = encoded.asInstance();
    String name = String.valueOf(record.getFillingCurve());
    var curve = record.getFillingCurve() == null || "DN_LINEAR".equals(name)
        ? Data.FillCurve.defaultCurve(geometry) : Data.FillCurve.valueOf(name);
    var box = box(geometry, curve);
    if (box.size != data.size() || destination.size() != box.size) {
      throw new IllegalArgumentException("Resource payload length does not match the requested shard");
    }

    java.util.function.IntConsumer write;
    if (encoded instanceof QualityData quality) {
      if (observable != null && observable.getArtifactType() != quality.type())
        throw new IllegalArgumentException("Remote quality does not match the model output");
      var codes = record.getIntData();
      if (quality.type() == Artifact.Type.BOOLEAN && destination instanceof Storage.BooleanScanner booleans) {
        write = i -> {
          int code = codes.get(i);
          if (code == 2) booleans.addMissing(); else booleans.add(code == 1);
        };
      } else if (quality.type() == Artifact.Type.CONCEPT && destination instanceof Storage.KeyScanner<?> keys) {
        var add = ResourceConcepts.writer(keys,java.util.List.copyOf(quality.dataKey().values()),observable,scope);
        write = i -> add.accept(codes.get(i));
      } else throw new IllegalArgumentException("Incompatible typed quality destination");
    } else write = switch (destination) {
      case Storage.DoubleScanner s -> {
        var values = numbers(record);
        yield i -> s.add(floating(values.get(i)));
      }
      case Storage.FloatScanner s -> {
        var values = numbers(record);
        yield i -> s.add((float) floating(values.get(i)));
      }
      case Storage.IntScanner s when record.getIntData() != null -> i -> s.add(record.getIntData().get(i));
      case Storage.LongScanner s when record.getLongData() != null -> i -> s.add(record.getLongData().get(i));
      case Storage.LongScanner s when record.getIntData() != null -> i -> {
        int value = record.getIntData().get(i);
        s.add(value == Integer.MIN_VALUE ? Long.MIN_VALUE : value);
      };
      default -> throw new IllegalArgumentException("Incompatible numeric resource payload and destination scanner");
    };
    var targetCurve = destination.shard().getShardingStrategy().getCurve();
    var xy = new long[box.shape.length];
    while (destination.hasNext()) {
      long index;
      if (targetCurve == curve) {
        index = destination.position();
      } else {
        destination.spatialCoordinates(xy);
        index = box.encode(xy, curve);
      }
      write.accept(Math.toIntExact(index));
    }
  }

  private static java.util.List<? extends Number> numbers(Instance record) {
    if (record.getDoubleData() != null) return record.getDoubleData();
    if (record.getFloatData() != null) return record.getFloatData();
    if (record.getIntData() != null) return record.getIntData();
    return record.getLongData();
  }

  private static double floating(Number value) {
    if (value instanceof Integer i && i == Integer.MIN_VALUE
        || value instanceof Long l && l == Long.MIN_VALUE) return Double.NaN;
    return value.doubleValue();
  }
}
