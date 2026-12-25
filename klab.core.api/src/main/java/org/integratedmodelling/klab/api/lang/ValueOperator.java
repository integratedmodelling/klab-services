package org.integratedmodelling.klab.api.lang;

/**
 * All the possible value operators. Duplicated in Modifier for fixable reasons.
 * 
 * Suffix operators with no operand are total, averaged, summed and exists.
 * 
 * @author ferdinando.villa
 *
 */
public enum ValueOperator {

    BY("by", "by", false, 1),
    DOWN_TO("down to", "down_to", false, 1),
    GREATER(">", "greater_than", false, 1),
    LESS("<", "less_than", false, 1),
    GREATEREQUAL(">=", "greater_or_equal_than", false, 1),
    LESSEQUAL("<=", "less_or_equal_than", false, 1),
    IS("is", "is", false, 1),
    SAMEAS("==", "same_as", false, 1),
    WITHOUT("without", "without", false, 1),
    TOTAL("total", "total", false, 0),
    // next 2 used as modifiers to alter the aggregation strategy from a 'by' or 'where'
    SUMMED("summed", "summed", true, 0),
    AVERAGED("averaged", "averaged", true, 0),
    WHERE("where", "where", false, 1),
    WHOSE("whose", "whose", false, 1),
    WHEN("when", "when", false, 1),
    NOTEQUAL("!=", "not_equal", false, 1),
    EXISTS("exists", "exists", false, 0),
    PLUS("plus", "plus", false, 1),
    MINUS("minus", "minus", false, 1),
    TIMES("times", "times", false, 1),
    OVER("over", "over", false, 1);

    private static final java.util.Map<String, ValueOperator> SPELLINGS =
        java.util.Arrays.stream(values()).collect(java.util.stream.Collectors.toUnmodifiableMap(
            operator -> operator.declaration, java.util.function.Function.identity()));

    public final String declaration;
    public String textForm;
    public boolean isModifier;
    public int nArguments;

    ValueOperator(String declaration, String textForm, boolean modifier, int nArguments) {
        this.declaration = declaration;
        this.textForm = textForm;
        this.isModifier = modifier;
        this.nArguments = nArguments;
    }

    public static ValueOperator getOperator(String valueModifier) {
        // Legacy API aliases. Always emit the grammar spelling.
        if ("only".equals(valueModifier) || "=".equals(valueModifier)) return IS;
        return valueModifier == null ? null : SPELLINGS.get(valueModifier);
    }
}
