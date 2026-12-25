package org.integratedmodelling.klab.indexing;

import java.io.StringReader;
import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Pattern;
import org.eclipse.xtext.parser.IParser;
import org.integratedmodelling.klab.api.knowledge.Concept;
import org.integratedmodelling.klab.api.knowledge.SemanticType;
import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.services.UnitService;
import org.integratedmodelling.klab.configuration.ServiceConfiguration;
import org.integratedmodelling.languages.api.SemanticSyntax;
import org.integratedmodelling.languages.ObservableStandaloneSetup;
import org.integratedmodelling.languages.services.ObservableGrammarAccess;

/** Parse only a bounded operator and literal, never a free-form expression from a VALUE edit. */
final class ValueOperandSupport {
  private ValueOperandSupport() {}

  private static final Pattern NUMBER = Pattern.compile(
      "[+-]?[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");
  private static final class Grammar {
    static final com.google.inject.Injector INJECTOR = new ObservableStandaloneSetup().createInjectorAndDoEMFRegistration();
    static final ObservableGrammarAccess ACCESS = INJECTOR.getInstance(ObservableGrammarAccess.class);
  }

  private static final java.util.Map<ValueOperator, SemanticSyntax.ValueOperator> CONTRACTS =
      java.util.Arrays.stream(SemanticSyntax.ValueOperator.values()).collect(
          java.util.stream.Collectors.toUnmodifiableMap(entry -> ValueOperator.getOperator(entry.kim()),
              java.util.function.Function.identity()));

  static SemanticSyntax.ValueOperator contract(ValueOperator op) {
    return CONTRACTS.get(op);
  }

  static boolean accepts(ValueOperator op, Concept owner) {
    if ((op == ValueOperator.TOTAL || op == ValueOperator.SUMMED)
        && !org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard.additive(owner.getType())) return false;
    return switch (contract(op).owner) {
      case MEMBER -> owner.is(SemanticType.COUNTABLE);
      case NUMERIC -> owner.is(SemanticType.QUALITY) && !owner.is(SemanticType.CLASS)
          && !owner.is(SemanticType.PRESENCE);
      case QUALITY -> owner.is(SemanticType.QUALITY);
      case OBSERVABLE -> owner.is(SemanticType.OBSERVABLE);
    };
  }

  static String dimension(Concept concept) {
    if (concept.is(SemanticType.MONETARY_VALUE) || concept.is(SemanticType.MONEY)) return "CURRENCY";
    if (concept.is(SemanticType.PROBABILITY)) return "PROBABILITY";
    for (var type : SemanticType.QUALITY_TYPES)
      if (type != SemanticType.QUANTITY && concept.is(type)) return type.name();
    return "NUMBER";
  }

  static String expectedDimension(ValueOperator operator, Concept owner) {
    return contract(operator).operand == SemanticSyntax.ValueOperator.Operand.NUMBER
        ? "NUMBER" : dimension(owner);
  }

  static List<String> kinds(ValueOperator operator, Concept owner) {
    var result = new java.util.ArrayList<String>();
    switch (contract(operator).operand) {
      case NUMBER -> result.add("NUMBER");
      case THRESHOLD, COMPARISON -> {
        String dimension = dimension(owner);
        if (!dimension.equals("CURRENCY")) result.add("NUMBER");
        if (!dimension.equals("PROBABILITY")) result.add("QUANTITY");
        if (operator == ValueOperator.SAMEAS || operator == ValueOperator.NOTEQUAL) result.add("OBSERVABLE");
      }
      case CONDITION -> result.add("CONDITION");
      case GROUP -> result.add("GROUP");
      case CONCEPT -> result.add("CONCEPT");
      case NONE -> { }
    }
    return List.copyOf(result);
  }

  static String literal(String text, ValueOperator operator, Concept owner) {
    if (text == null || text.length() > 256 || operator == null)
      throw new IllegalArgumentException("Enter a single number or quantity.");
    var value = text.strip();
    var numeric = NUMBER.matcher(value);
    if (!numeric.lookingAt()) throw new IllegalArgumentException("Enter a number or quantity.");
    var amount = new BigDecimal(numeric.group());
    if (Math.abs((long) amount.scale()) > 256 || amount.precision() > 256
        || !Double.isFinite(amount.doubleValue()))
      throw new IllegalArgumentException("The numeric value is too large.");
    var suffix = value.substring(numeric.end());
    if (!suffix.isEmpty() && (!suffix.matches("[./][^\\s;()]+") || suffix.contains("/*") || suffix.contains("//")))
      throw new IllegalArgumentException("Enter one quantity without additional expressions.");
    var parsed = Grammar.INJECTOR.getInstance(IParser.class).parse(Grammar.ACCESS.getValueOperatorRule(),
        new StringReader(operator.declaration + " " + value));
    if (parsed.hasSyntaxErrors()
        || !(parsed.getRootASTElement() instanceof org.integratedmodelling.languages.observable.ValueOperator op)
        || op.getConcept() != null || op.getNumber() == null && op.getQuantity() == null)
      throw new IllegalArgumentException("Invalid numeric operand for " + operator.declaration);
    var quantity = op.getQuantity();
    if (operator == ValueOperator.OVER && amount.signum() == 0)
      throw new IllegalArgumentException("Cannot divide by zero.");
    if (contract(operator).operand != SemanticSyntax.ValueOperator.Operand.NUMBER) {
      var dimension = dimension(owner);
      if (dimension.equals("PROBABILITY") && (quantity != null || amount.signum() < 0
          || amount.compareTo(BigDecimal.ONE) > 0))
        throw new IllegalArgumentException("Enter a probability between 0 and 1 without a unit.");
      if (dimension.equals("CURRENCY")) {
        if (quantity == null || quantity.getCurrency() == null || !suffix.matches("[./][A-Z]{3}@[1-9][0-9]{3}"))
          throw new IllegalArgumentException("Enter an amount with a currency code and four-digit year, e.g. 2000000.EUR@2015.");
      } else if (quantity != null && quantity.getCurrency() != null) {
        throw new IllegalArgumentException("This quality does not take a monetary threshold.");
      } else if (quantity != null && quantity.getUnit() != null) {
        // Only a confirmed quantity needs local unit parsing. Do not fetch a hierarchy
        // or assume a unit when the declaration carries no default annotation.
        var units = ServiceConfiguration.INSTANCE.getService(UnitService.class);
        var supplied = units.getUnit(suffix.substring(1));
        var expected = units.getDefaultUnitFor(owner);
        if (expected != null && !units.isCompatible(supplied, expected))
          throw new IllegalArgumentException("Enter a quantity compatible with " + expected + ".");
      }
    }
    return value;
  }
}
