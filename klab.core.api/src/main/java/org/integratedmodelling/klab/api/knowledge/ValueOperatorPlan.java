package org.integratedmodelling.klab.api.knowledge;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.integratedmodelling.klab.api.data.StorageScan;
import org.integratedmodelling.klab.api.knowledge.observation.Observation;
import org.integratedmodelling.klab.api.services.CurrencyService;
import org.integratedmodelling.klab.api.services.runtime.objects.MemberQualityRequest;

/** Read-only quality fields and a distinct result. Operator paths refer to the original expression. */
public record ValueOperatorPlan(
    ValueExpression expression,
    StorageScan.Semantics input,
    StorageScan.Semantics result,
    CurrencyService.Rate rate,
    List<Binding> operands,
    MemberQualityRequest selection,
    MemberQualityRequest memberGroup) implements Serializable {

  public ValueOperatorPlan(ValueExpression expression, StorageScan.Semantics input,
      StorageScan.Semantics result, CurrencyService.Rate rate, List<Binding> operands,
      MemberQualityRequest selection) {
    this(expression, input, result, rate, operands, selection, null);
  }

  public ValueOperatorPlan(ValueExpression expression, StorageScan.Semantics input,
      StorageScan.Semantics result, CurrencyService.Rate rate, List<Binding> operands) {
    this(expression, input, result, rate, operands, null);
  }

  /** Multiple tests on one field refer to the same port. Each test keeps its own owner. */
  public record Binding(String owner, String port, StorageScan.Semantics input, Artifact.Type type)
      implements Serializable {
    public Binding {
      Objects.requireNonNull(owner);
      Objects.requireNonNull(input);
      Objects.requireNonNull(type);
      if (!INPUT.equals(port) && (port == null || !port.matches("value_operand_[0-9]+")))
        throw new IllegalArgumentException("Invalid value operand port");
    }
  }

  public ValueOperatorPlan(ValueExpression expression, StorageScan.Semantics input,
      StorageScan.Semantics result, CurrencyService.Rate rate) {
    this(expression, input, result, rate, List.of());
  }

  public static final String DATA_KEY = "klab.value.operations";
  public static final String INPUT = "value_input";
  /** A mandatory check, never a proof. Only the owning Runtime can issue a committed receipt. */
  public static final String PROTECTED = "im:value-source-version";
  /** Internal registration requests use this to require a checked native input. */
  public static final String INPUT_REQUEST = "klab.value.input-request";
  /** Group values before the final projection and any following map operations. */
  public static final String GROUPS_KEY = "im:value-groups";
  public record Group(String key, long contributors, Double value) implements Serializable {}

  public static final String MEMBERS_KEY = "im:value-member-evidence";
  /** Null selection records unknown evidence. Native members and their qualities remain intact. */
  public record Evidence(long member, long quality, Boolean selected) implements Serializable {}

  /** Serialized CurrencyService.Rate on the request. Separate from a consumer's read mediation. */
  public static final String RATE_KEY = "im:value-operator-currency-rate";

  public ValueOperatorPlan {
    Objects.requireNonNull(expression);
    if (input.observable().equals(result.observable())
        || !result.observable().startsWith(expression.declaration())
        || !input.unit().equals(result.unit()) || !input.currency().equals(result.currency())
        || !input.range().equals(result.range())
        || !input.contextualDimensions().equals(result.contextualDimensions()))
      throw new IllegalArgumentException("Invalid value operator input or result");
    operands = operands == null ? List.of() : List.copyOf(operands);
    var selector = expression.selection();
    if ((selection == null) != (selector == null))
      throw new IllegalArgumentException("Unbound or unexpected member selection");
    if (selection != null) {
      selection.validate();
      var test = expression.memberTest();
      if (test == null || selection.members().isBlank()
          || !selector.operand().source().startsWith(selection.quality().split(" in ", 2)[0] + " "))
        throw new IllegalArgumentException("Member quality differs from the declared test");
    }
    var group = expression.grouping();
    if (memberGroup != null) {
      memberGroup.validate();
      if (selection != null || group == null || expression.reduction() == null
          || !memberGroup.quality().equals(input.observable())
          || !memberGroup.members().equals("each " + group.operand().source()))
        throw new IllegalArgumentException("Invalid member grouping domain");
    }
    int index = 0;
    var ports = new LinkedHashMap<String, StorageScan.Semantics>();
    ports.put(INPUT, input);
    for (var operation : expression.operations()) {
      if (operation == selector || memberGroup != null && operation == group
          || operation.operand().kind() != ValueExpression.Kind.OBSERVABLE) continue;
      if (index >= operands.size()) throw new IllegalArgumentException("Missing " + operation.operandOwner());
      var binding = operands.get(index++);
      String term = binding.input().meaning().split("\\|", 2)[0];
      String source = operation.operand().source();
      if (!(source.equals(term) || source.startsWith(term + " "))
          || !binding.owner().equals(operation.operandOwner())
          || binding.input().equals(result)
          || !binding.input().equals(ports.computeIfAbsent(binding.port(), k -> binding.input())))
        throw new IllegalArgumentException("Inconsistent binding for " + operation.operandOwner());
      org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard.requireOperand(
          expression, operation, binding.type());
    }
    if (index != operands.size()) throw new IllegalArgumentException("Unexpected value operand");
  }

  public Map<String, StorageScan.Semantics> inputs() {
    var ports = new LinkedHashMap<String, StorageScan.Semantics>();
    if (selection == null) ports.put(INPUT, input);
    for (var binding : operands) ports.put(binding.port(), binding.input());
    return java.util.Collections.unmodifiableMap(ports);
  }

  /** A client or unbound planner cannot prove that a derived answer's inputs are current. */
  public static boolean reusable(Observation request, Observation candidate) {
    var requested = request.getObservable();
    return (requested == null || requested.getValueExpression() == null)
        && compatible(requested, candidate.getObservable())
        && (candidate.getMetadata() == null || !candidate.getMetadata().containsKey(PROTECTED));
  }

  /** Ordinary ports still use semantic matching. Derived providers must promise the exact result. */
  public static boolean compatible(Observable requested, Observable candidate) {
    if (requested == null || candidate == null) return requested == candidate;
    var expression = requested.getValueExpression();
    return Objects.equals(expression, candidate.getValueExpression())
        && (expression == null || requested.getUrn().equals(candidate.getUrn()));
  }
}
