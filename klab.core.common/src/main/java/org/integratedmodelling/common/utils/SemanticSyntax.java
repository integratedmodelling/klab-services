package org.integratedmodelling.common.utils;

import org.integratedmodelling.klab.api.lang.ValueOperator;
import org.integratedmodelling.klab.api.lang.kim.ValueOperatorGuard;

/** Small syntax-preserving normalization shared by semantic clients and resource parsing. */
public final class SemanticSyntax {
  private SemanticSyntax() {}

  // Common clients have no Xtext dependency. Protect text-only requests to
  // pre-guard servers, skipping qualified names, authority codes and comments.
  private static final java.util.regex.Pattern TOKEN = java.util.regex.Pattern.compile(
      "\\[(?:\\\\.|[^\\\\\\]])*+\\]|/\\*.*?\\*/|//[^\\r\\n]*|"
          + "\"(?:\\\\.|[^\"\\\\])*+\"|'(?:\\\\.|[^'\\\\])*+'|"
          + "[\\w.:-]+|>=|<=|==|!=|[<>]|\\S", java.util.regex.Pattern.DOTALL);

  public static void requireSupportedDeclaration(String source) {
    scan(source, null);
  }

  /** Compare lexical order in the two declarations. The expression itself uses owner-first order. */
  public static boolean preservesOperators(String source,
      org.integratedmodelling.klab.api.knowledge.ValueExpression expression) {
    var requested = new java.util.ArrayList<ValueOperator>();
    scan(source, requested);
    if (requested.size() != expression.operations().size()) return false;
    var declared = new java.util.ArrayList<ValueOperator>();
    scan(expression.declaration(), declared);
    if (!requested.equals(declared)) return false;
    var counts = new java.util.EnumMap<ValueOperator, Integer>(ValueOperator.class);
    for (var operator : declared) counts.merge(operator, 1, Integer::sum);
    for (var operation : expression.operations())
      if (counts.merge(operation.operator(), -1, Integer::sum) < 0) return false;
    return true;
  }

  private static void scan(String source, java.util.List<ValueOperator> operators) {
    if (source == null) return;
    var matcher = TOKEN.matcher(source);
    String previous = "";
    int previousOffset = -1;
    while (matcher.find()) {
      String token = matcher.group();
      if (token.startsWith("/*") || token.startsWith("//")) continue;
      ValueOperator operator = ValueOperator.getOperator(token);
      int offset = matcher.start();
      // "caused by" and "value of X over Y" are semantic operators.
      if ("by".equals(token) && previous.equals("caused")) operator = null;
      if ("over".equals(token) || "only".equals(token) || "=".equals(token)) operator = null;
      if (previous.equals("over")
          && (Character.isDigit(token.charAt(0)) || token.startsWith("-") || token.equals("+")
              || token.startsWith("."))) {
        operator = ValueOperator.OVER;
        offset = previousOffset;
      }
      if ("to".equals(token) && previous.equals("down")) {
        operator = ValueOperator.DOWN_TO;
        offset = previousOffset;
      }
      if (operator != null) {
        if (operators == null)
          throw ValueOperatorGuard.unsupported(operator, "declaration", offset, operator.declaration.length());
        operators.add(operator);
      }
      previous = token;
      previousOffset = matcher.start();
    }
  }

  /** Remove only balanced parentheses enclosing the entire expression, respecting quoted values. */
  public static String stripOuterParentheses(String definition) {
    String result = definition.strip();
    while (enclosed(result)) result = result.substring(1, result.length() - 1).strip();
    return result;
  }

  private static boolean enclosed(String text) {
    if (text.length() < 2 || text.charAt(0) != '(' || text.charAt(text.length() - 1) != ')') return false;
    int depth = 0;
    char quote = 0;
    boolean escaped = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (quote != 0) {
        if (escaped) escaped = false;
        else if (c == 92) escaped = true;
        else if (c == quote) quote = 0;
      } else if (c == 34 || c == 39) quote = c;
      else if (c == '(') depth++;
      else if (c == ')') {
        if (--depth == 0 && i != text.length() - 1) return false;
        if (depth < 0) return false;
      }
    }
    return depth == 0 && quote == 0;
  }
}
