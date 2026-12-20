package org.integratedmodelling.klab.runtime.libraries;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument;
import org.integratedmodelling.klab.api.lang.dataflow.DataflowDocument.*;
import org.integratedmodelling.klab.runtime.language.DataflowSource;

/** The public name of a numeric constant is shared by all calls that reference it. */
final class DataflowInputs {
  private DataflowInputs() {}

  record Input(String name, String type, NumberValue literal) {
    NumberValue substitute(Object supplied) {
      try {
        if (!(supplied instanceof Number || supplied instanceof String)) throw new NumberFormatException();
        var value = new BigDecimal(supplied.toString().strip());
        // Check before staging any observations. Preserve the Java type used by the recorded call.
        switch (type) {
          case "byte" -> value.byteValueExact();
          case "short" -> value.shortValueExact();
          case "integer" -> value.intValueExact();
          case "long" -> value.longValueExact();
          case "bigdecimal" -> {}
          case "float" -> {
            if (!Float.isFinite(value.floatValue())) throw new ArithmeticException();
          }
          default -> {
            if (!Double.isFinite(value.doubleValue())) throw new ArithmeticException();
          }
        }
        return new NumberValue(value);
      } catch (NumberFormatException | ArithmeticException invalid) {
        throw new IllegalArgumentException("Expected a finite " + type + " for dataflow input " + name, invalid);
      }
    }
  }

  static List<Input> discover(DataflowDocument document) {
    var declarations = document.allDeclarations();
    var used = new HashSet<String>();
    var references = new HashSet<String>();
    for (var declaration : declarations) {
      used.add(declaration.name());
      if (declaration instanceof ObservationStep step)
        for (var call : step.computation())
          for (var argument : call.arguments())
            if (argument.value() instanceof PortReference ref) references.add(ref.node());
    }
    var inputs = new ArrayList<Input>();
    for (var declaration : declarations) {
      if (declaration instanceof ValueDefinition constant && references.contains(constant.name())
          && constant.value() instanceof NumberValue number) {
        var name = constant.name();
        if (name.equals(DataflowAdapter.SOURCE) || name.equals(DataflowAdapter.OUTPUT))
          name = unique(used, "input_" + name);
        inputs.add(new Input(name, constant.type(), number));
      } else if (declaration instanceof ObservationStep step) {
        for (var call : step.computation())
          for (var argument : call.arguments())
            if (argument.value() instanceof NumberValue number)
              inputs.add(new Input(unique(used, step.name() + "_" + argument.name()), "double", number));
      }
    }
    return inputs;
  }

  private static String unique(java.util.Set<String> used, String base) {
    String name = DataflowSource.localName(base);
    String candidate = name;
    for (int i = 2; !used.add(candidate); i++) candidate = name + "_" + i;
    return candidate;
  }

  /** Substitute only in this invocation's parsed tree. Equal literals at different sites are independent. */
  static DataflowDocument bind(DataflowDocument document, Function<String, Object> lookup) {
    var changes = new IdentityHashMap<Value, NumberValue>();
    for (var input : discover(document)) {
      var supplied = lookup.apply(input.name());
      if (supplied != null) changes.put(input.literal(), input.substitute(supplied));
    }
    if (changes.isEmpty()) return document;
    var declarations = new ArrayList<Declaration>();
    for (var declaration : document.declarations()) {
      if (declaration instanceof ValueDefinition d && changes.containsKey(d.value())) {
        declarations.add(new ValueDefinition(d.name(), d.type(), changes.get(d.value())));
      } else if (declaration instanceof ObservationStep step) {
        declarations.add(bindStep(step, changes));
      } else declarations.add(declaration);
    }
    return new DataflowDocument(document.name(), document.version(), document.mode(),
        document.requirements(), declarations);
  }

  private static ObservationStep bindStep(ObservationStep step, Map<Value, NumberValue> changes) {
    var calls = new ArrayList<Apply>();
    for (var call : step.computation()) {
      var args = call.arguments().stream().map(arg -> changes.containsKey(arg.value())
          ? new Argument(arg.name(), changes.get(arg.value())) : arg).toList();
      calls.add(new Apply(call.implementation(), call.version(), args, call.output()));
    }
    return new ObservationStep(step.name(), step.observable(), step.within(),
        step.strategy(), step.geometry(), calls, step.metadata(),
        step.children().stream().map(child -> bindStep(child, changes)).toList());
  }
}
