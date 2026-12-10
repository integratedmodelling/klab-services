package org.integratedmodelling.klab.runtime.computation;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import org.integratedmodelling.klab.api.data.Data;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.knowledge.Artifact;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.knowledge.observation.impl.ObservationImpl;
import org.integratedmodelling.klab.api.lang.Contextualizable;
import org.integratedmodelling.klab.api.scope.ContextScope;
import org.integratedmodelling.klab.api.services.RuntimeService;
import org.integratedmodelling.klab.api.services.runtime.Actuator;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceValues;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;

/** Run one native scalar actuator on already authorized, aligned immutable input windows. */
public final class FederatedScalarComputation {
  private FederatedScalarComputation() {}

  public static byte[] execute(Actuator actuator, Contextualizable source, ContextScope scope,
                               Map<String,SourceValues.Window> windows) {
    if (actuator.getComputation().size()!=1 || source.getExpression()==null
        || source.getAction()!=null && source.getAction()!=Contextualizable.Action.SET
        || source.getTrigger()!=null && source.getTrigger()!=Contextualizable.Trigger.RESOLUTION
        || source.getTarget()!=null || source.getTargetId()!=null && !"self".equals(source.getTargetId())
        || source.getCondition()!=null || source.isNegated() || source.isVariable()
        || source.isMediation() || source.getGeometry()!=null || !source.getInteractiveParameters().isEmpty())
      throw unsupported();
    var call = actuator.getComputation().getFirst();
    var expression = source.getExpression();
    if (!RuntimeService.CoreFunctor.EXPRESSION_RESOLVER.getServiceCallName().equals(call.getUrn())
        || !expression.equals(call.getParameters().get("expression"))
        || expression.getLanguage()!=null && !"groovy".equalsIgnoreCase(expression.getLanguage()))
      throw unsupported();
    Map<String,Observation> bindings = new LinkedHashMap<>();
    var scanners = new HashMap<String,Storage.Scanner>();
    var first = windows.values().iterator().next();
    for (var child : actuator.getChildren()) {
      var name = child.getName();
      var input = windows.get(name);
      if (child.getActuatorType()!=Actuator.Type.REFERENCE || input==null || name.equals("self")
          || !input.observable().equals(child.getObservation().getObservable().getUrn())
          || !(child.getObservation() instanceof ObservationImpl projection) || !input.revision().equals(projection.getStorageRevision())
          || !input.geometry().equals(child.getObservation().getGeometry().encode())
          || !first.geometry().equals(input.geometry()) || !first.partitionGeometry().equals(input.partitionGeometry())
          || !first.curve().equals(input.curve()) || !first.slice().equals(input.slice())
          || first.timestamp()!=input.timestamp() || first.partition()!=input.partition()
          || first.offset()!=input.offset() || first.count()!=input.count())
        throw new TwinComposition.Conflict("The selected numeric windows require identical published support, slice and layout");
      bindings.put(name,executionView(child.getObservation()));
      scanners.put(name,Cells.input(input));
    }
    if (bindings.size()!=windows.size() || !ClosedScalarArithmetic.accepts(expression.getCode(),bindings,bindings::containsValue))
      throw unsupported();
    var target = executionView(actuator.getObservation());
    var builder = ScalarComputationGroovy.builder(target,scope,actuator,bindings);
    if (!builder.add(call)) throw unsupported();
    var computation = builder.build();
    var footprint = ScalarComputationGroovy.semanticInputs(builder,computation,bindings::containsValue,bindings,target);
    if (footprint.isEmpty() || !footprint.get().containsAll(bindings.values())) throw unsupported();
    var output = new Cells(new double[first.count()],true);
    scanners.put("self",output);
    if (!computation.execute(scanners,null,scope) || output.hasNext())
      throw new IllegalStateException("The selected scalar computation did not complete its window");
    var result = ByteBuffer.allocate(first.count()*Double.BYTES);
    for (double value : output.values) result.putDouble(value);
    return result.array();
  }

  private static Observation executionView(Observation observation) {
    if (observation.getObservable().getArtifactType()!=Artifact.Type.NUMBER) throw unsupported();
    var view = (ObservationImpl)Observation.forTransport(observation);
    var layout = new ObservationImpl.ContextualizationDataImpl();
    layout.setNativeShardingStrategy(new Data.ShardingStrategy(Data.FillCurve.D1_LINEAR,1,0,0,Storage.Type.DOUBLE));
    view.setContextualizationData(layout);
    return view;
  }

  private static UnsupportedOperationException unsupported() {
    return new UnsupportedOperationException("The selected actuator requires the closed numeric expression profile");
  }

  private static final class Cells implements Storage.DoubleScanner {
    private final double[] values;
    private final boolean writable;
    private int index;
    private Cells(double[] values,boolean writable) { this.values=values; this.writable=writable; }

    static Cells input(SourceValues.Window window) {
      var bytes = ByteBuffer.wrap(window.data());
      var values = new double[window.count()];
      for (int i=0;i<values.length;i++) values[i] = switch(window.type()) {
        case FLOAT -> bytes.getFloat();
        case DOUBLE -> bytes.getDouble();
        case INTEGER -> bytes.getInt();
        default -> throw unsupported();
      };
      return new Cells(values,false);
    }
    @Override public boolean hasNext() { return index<values.length; }
    @Override public long position() { return index; }
    @Override public long size() { return values.length; }
    @Override public long nextLong() { if (!hasNext()) throw new NoSuchElementException(); return index++; }
    @Override public double peek() { if (!hasNext()) throw new NoSuchElementException(); return values[index]; }
    @Override public double get() { return values[(int)nextLong()]; }
    @Override public void add(double value) {
      if (!writable) throw new UnsupportedOperationException("Read-only source window");
      values[(int)nextLong()]=value;
    }
    @Override public Storage.Shard shard() { throw unsupported(); }
  }
}
