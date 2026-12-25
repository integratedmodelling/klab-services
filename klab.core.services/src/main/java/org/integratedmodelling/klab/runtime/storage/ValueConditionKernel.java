package org.integratedmodelling.klab.runtime.storage;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.integratedmodelling.klab.api.data.Storage;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.Observable;
import org.integratedmodelling.klab.api.knowledge.ValueExpression;
import org.integratedmodelling.klab.api.knowledge.ValueMask;
import org.integratedmodelling.klab.api.knowledge.ValueOperatorPlan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard;
import org.integratedmodelling.klab.api.services.Reasoner;

/** One read per distinct field, including when a condition also tests the output's base. */
public final class ValueConditionKernel {
  private final List<String> ports;
  private final Node[] nodes;
  private final ValueOperatorPlan plan;
  private final Reasoner reasoner;
  private final int split;
  private final int classifier;
  private ValueReduction reduction;

  @FunctionalInterface
  private interface Step {
    void apply(Cell current, Cell[] results);
  }

  private static final class Node {
    final int field;
    final Observable observable;
    final ValueOperatorKernel scalar;
    final List<Step> steps = new ArrayList<>();
    int numericSteps;

    Node(int field, Observable observable, Reasoner reasoner) {
      this.field = field;
      this.observable = observable;
      this.scalar = new ValueOperatorKernel(observable.getArtifactType(), reasoner);
    }
  }

  public ValueConditionKernel(ValueOperatorPlan plan, Observable output,
      Map<String, Observation> dependencies, Reasoner reasoner) {
    this.plan = plan;
    this.reasoner = reasoner;
    ValueOperatorGuard.requireExecutable(output);
    if (!plan.expression().equals(output.getValueExpression())
        || !plan.result().equals(StorageScan.semantics(output)))
      throw new IllegalArgumentException("Value expression differs from its declared result");
    ports = List.copyOf(plan.inputs().keySet());
    var owners = new HashMap<String, Integer>();
    nodes = new Node[plan.operands().size() + 1];
    nodes[0] = plan.selection() == null
        ? new Node(0, dependencies.get(ValueOperatorPlan.INPUT).getObservable(), reasoner)
        : new Node(-1, output, reasoner);
    owners.put("semantics", 0);
    int index = 1;
    for (var binding : plan.operands()) {
      var raw = dependencies.get(binding.port()).getObservable();
      nodes[index] = new Node(ports.indexOf(binding.port()), raw, reasoner);
      owners.put(binding.owner(), index++);
    }
    boolean usedRate = false;
    int boundary = -1;
    int groupNode = -1;
    var selector = plan.expression().selection();
    var memberTest = plan.expression().memberTest();
    for (var op : plan.expression().operations()) {
      if (op == selector || op == memberTest) continue;
      if (op.isReduction()) {
        boundary = nodes[0].steps.size();
        continue;
      }
      if (op.isGrouping()) {
        if (plan.memberGroup() == null) groupNode = owners.get(op.operandOwner());
        continue;
      }
      var node = nodes[owners.get(op.owner())];
      if (op.operand().kind() == ValueExpression.Kind.OBSERVABLE) {
        int child = owners.get(op.operandOwner());
        if (op.operator() == ValueOperator.WHERE || op.operator() == ValueOperator.WHEN) {
          node.steps.add((cell, values) -> cell.mask(values[child]));
        } else {
          var left = comparisonUnits(node.observable);
          var right = comparisonUnits(nodes[child].observable);
          boolean exchange = !left.currency().equals(right.currency());
          // The comparison supplies the relationship between the two qualities. Only
          // their numeric representations are mediated, never the source observations.
          var operand = new StorageScan.Semantics(left.observable(), right.unit(), right.range(),
              right.currency(), right.contextualDimensions(), left.meaning());
          var conversion = ValueMediation.kernel(
              ValueMediation.compile(operand, left, exchange ? plan.rate() : null));
          usedRate |= exchange;
          boolean equal = op.operator() == ValueOperator.SAMEAS;
          node.steps.add((cell, values) -> {
            var other = values[child];
            if (!other.present()) cell.known = false;
            else cell.pass &= (cell.number == conversion.apply(other.number)) == equal;
          });
        }
      } else {
        usedRate |= node.scalar.compile(op, node.observable, StorageScan.semantics(node.observable), plan.rate());
        switch (op.operator()) {
          case EXISTS -> node.steps.add((cell, values) -> cell.pass &= cell.truth);
          case IS -> node.steps.add((cell, values) -> cell.pass &= node.scalar.matches(cell.term));
          default -> {
            var step = node.scalar.step(node.numericSteps++);
            node.steps.add((cell, values) -> {
              if (cell.known && cell.pass) {
                cell.number = step.applyAsDouble(cell.number);
                cell.pass = !Double.isNaN(cell.number);
              }
            });
          }
        }
      }
    }
    split = boundary;
    classifier = groupNode;
    if (!usedRate && plan.rate() != null && selector == null) throw new IllegalArgumentException("Unused currency quote");
  }

  private static StorageScan.Semantics comparisonUnits(Observable observable) {
    var field = StorageScan.semantics(observable);
    if (!field.unit().isEmpty() || !field.currency().isEmpty()) return field;
    String unit = ValueMediation.defaultUnit(observable.getSemantics());
    return unit == null ? field : new StorageScan.Semantics(field.observable(), unit, field.range(),
        field.currency(), "{}", field.meaning());
  }

  public void bind(Map<String, List<Storage.Scanner>> inputs) {
    for (Node node : nodes)
      if (node.field >= 0) node.scalar.bind(inputs.get(ports.get(node.field)));
  }

  /** Complete every partial group before any output partition can run. Rewind
   * the same pinned views so both passes observe the same storage revision. */
  public void reduce(Map<String, List<Storage.Scanner>> inputs,
      org.integratedmodelling.klab.api.geometry.Geometry geometry, List<Observation> members,
      BooleanSupplier interrupted) {
    if (split < 0) throw new IllegalStateException("Expected a numeric reduction");
    var key = classifier < 0 ? null : nodes[classifier];
    reduction = new ValueReduction(plan, geometry, reasoner, key == null ? null : key.observable,
        key == null ? null : inputs.get(ports.get(key.field)), members);
    var partitions = inputs.get(ValueOperatorPlan.INPUT);
    for (var port : ports)
      if (inputs.get(port).size() != partitions.size())
        throw new IllegalArgumentException("Unaligned reduction partitions");
    var part = new HashMap<String, Storage.Scanner>();
    for (int i = 0; i < partitions.size(); i++) {
      for (var port : ports) part.put(port, inputs.get(port).get(i));
      scan(part, null, interrupted, null, true);
      for (var source : part.values()) source.seek(0);
    }
  }

  public List<ValueOperatorPlan.Group> groups() {
    return reduction.summary();
  }

  public void release() {
    reduction = null;
  }

  /** Per-shard scratch. Do not encode a failed predicate as missing before its parent sees it. */
  private static final class Cell {
    double number;
    Concept term;
    boolean truth, known, pass, excluded;

    void read(Storage.Scanner source) {
      if (!source.hasNext()) throw new IllegalArgumentException("Short condition input");
      truth = true;
      if (source instanceof Storage.BooleanScanner bool) {
        known = bool.isValid();
        truth = bool.get();
      } else if (source instanceof Storage.KeyScanner<?> keyed) {
        term = (Concept) keyed.get();
        known = term != null;
      } else {
        number = ValueOperatorKernel.read(source);
        known = !Double.isNaN(number);
      }
    }

    void evaluate(Node node, Cell field, Cell[] results, int limit) {
      known = field.known;
      truth = field.truth;
      number = field.number;
      term = field.term;
      pass = true;
      excluded = false;
      for (int i = 0; i < limit; i++) node.steps.get(i).apply(this, results);
    }

    void mask(Cell condition) {
      if (condition.excluded || condition.known && !(condition.pass && condition.truth)) excluded = true;
      else if (!condition.known) known = false;
    }

    boolean present() {
      return known && pass && !excluded;
    }

    @SuppressWarnings("unchecked")
    void write(Storage.Scanner destination) {
      if (!destination.hasNext()) throw new IllegalArgumentException("Short condition output");
      if (destination instanceof Storage.BooleanScanner bool) {
        if (present()) bool.add(truth);
        else bool.addMissing();
      } else if (destination instanceof Storage.KeyScanner<?> keyed) {
        ((Storage.KeyScanner<Concept>) keyed).add(present() ? term : null);
      } else {
        ValueOperatorKernel.write(destination, present() ? number : Double.NaN);
      }
    }
  }

  /** All resolution, dictionary membership and mediation planning precede this scan. */
  public ValueMask.Part apply(Map<String, Storage.Scanner> scanners, Storage.Scanner output,
      BooleanSupplier interrupted) {
    return apply(scanners, output, interrupted, null);
  }

  public ValueMask.Part apply(Map<String, Storage.Scanner> scanners, Storage.Scanner output,
      BooleanSupplier interrupted, MemberFootprints presence) {
    return scan(scanners, output, interrupted, presence, false);
  }

  private ValueMask.Part scan(Map<String, Storage.Scanner> scanners, Storage.Scanner output,
      BooleanSupplier interrupted, MemberFootprints presence, boolean collect) {
    if (split >= 0 && reduction == null) throw new IllegalStateException("Unbound aggregate");
    if ((presence == null) != (nodes[0].field >= 0))
      throw new IllegalArgumentException("Unbound or unexpected native member evidence");
    var sources = new Storage.Scanner[ports.size()];
    var fields = new Cell[ports.size()];
    var results = new Cell[nodes.length];
    for (int i = 0; i < ports.size(); i++) {
      sources[i] = scanners.get(ports.get(i));
      fields[i] = new Cell();
    }
    for (int i = 0; i < results.length; i++) results[i] = new Cell();
    var excluded = new BitSet();
    var selected = presence == null ? null : new Cell();
    double duration = 1;
    if (collect) {
      var slice = sources[0].view().slice();
      if (slice.end() > slice.start()) duration = Math.subtractExact(slice.end(), slice.start());
    }
    while (collect ? sources[0].hasNext() : output.hasNext()) {
      long offset = sources.length == 0 ? output.position() : sources[0].position();
      if ((offset & 1023) == 0 && (interrupted.getAsBoolean() || Thread.currentThread().isInterrupted()))
        throw new CancellationException("Value scan interrupted");
      var position = split < 0 ? null : reduction.position(sources[0], collect);
      for (int i = 0; i < sources.length; i++) fields[i].read(sources[i]);
      if (presence != null) {
        Boolean value = presence.at(output.cell());
        selected.known = value != null;
        selected.truth = Boolean.TRUE.equals(value);
      }
      // Owners appear before their operands. Evaluate children first in reverse order.
      for (int i = nodes.length - 1; i >= 0; i--)
        results[i].evaluate(nodes[i], nodes[i].field < 0 ? selected : fields[nodes[i].field], results,
            i == 0 && split >= 0 ? split : nodes[i].steps.size());
      if (split >= 0) {
        var root = results[0];
        if (root.present()) {
          root.number = reduction.visit(classifier < 0 ? null : results[classifier].term,
              position, root.number, duration, collect);
          root.known = !Double.isNaN(root.number);
        }
        if (collect) continue;
        for (int i = split; i < nodes[0].steps.size(); i++) nodes[0].steps.get(i).apply(root, results);
      }
      if (results[0].excluded) excluded.set(Math.toIntExact(offset));
      results[0].write(output);
    }
    for (var source : sources)
      if (source.hasNext()) throw new IllegalArgumentException("Long condition input");
    return excluded.isEmpty() ? null : ValueMask.Part.of(sources[0].view(), excluded);
  }
}
