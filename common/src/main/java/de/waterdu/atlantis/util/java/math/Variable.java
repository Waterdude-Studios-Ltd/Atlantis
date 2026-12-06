package de.waterdu.atlantis.util.java.math;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Holds the parsed expression of one {@link Formula} line, as a list of operations or as a comparison.
 */
public class Variable {

    private static final String OPERATOR_SYMBOLS = "+-*/^%";

    private double startingValue = 0.0;
    private List<Operation> operators = new ArrayList<>();
    private Comparator comparator = null;

    /**
     * Parses an expression. A function such as {@code SQRT(x)} or a comparison such as {@code a>b?c:d} takes the
     * whole expression. Otherwise the expression is a chain of operands and operators, read from left to right. An
     * operand is a number, such as {@code 2}, {@code 1.5} or {@code 1e-3}, or a name of letters, digits, {@code _} and
     * {@code .} that starts with a letter or {@code _}. {@code RAND} as a whole name is a random value from 0 to 1. A
     * {@code +} or {@code -} before an operand, after an operator, is its sign, so {@code 5*-2} is -10. An operator at
     * the start applies to the starting value.
     *
     * @param formula the expression, without spaces
     * @throws IllegalArgumentException if the chain has a character that is not an operand or an operator
     */
    public Variable(String formula) {
        if (formula.contains("(")) {
            var name = formula.substring(0, formula.indexOf("("));
            var operator = Operator.get(name);
            var argument = formula.substring(formula.indexOf("(")).replace("(", "").replace(")", "");
            this.operators.add(new Operation(operator, argument));
        } else if (formula.contains("?")) {
            var comparator = Comparators.find(formula);
            var split = formula.split("\\?");
            var splitLHS = split[0].split(comparator.getRepresentation());
            var splitRHS = split[1].split(":");
            this.comparator = new Comparator(comparator, splitLHS[0], splitLHS[1], splitRHS[0], splitRHS[1]);
        } else if (!formula.isEmpty()) {
            this.parseChain(formula);
        }
    }

    /**
     * Reads a chain of operands and operators into operations.
     *
     * @param formula the chain, without spaces
     * @throws IllegalArgumentException if the chain has a character that is not an operand or an operator
     */
    private void parseChain(String formula) {
        var index = 0;
        var operator = Operator.ADD;
        if (OPERATOR_SYMBOLS.indexOf(formula.charAt(0)) >= 0) {
            operator = Operator.get(String.valueOf(formula.charAt(0)));
            index++;
        }

        while (true) {
            var negate = false;
            while (index < formula.length() && (formula.charAt(index) == '-' || formula.charAt(index) == '+')) {
                negate ^= formula.charAt(index) == '-';
                index++;
            }

            var end = Variable.operandEnd(formula, index);
            if (end == index) {
                throw new IllegalArgumentException("Expected a number or a name at position " + index + " of " + formula);
            }

            this.operators.add(new Operation(operator, formula.substring(index, end), negate));
            index = end;
            if (index >= formula.length()) {
                return;
            }

            var symbol = formula.charAt(index);
            if (OPERATOR_SYMBOLS.indexOf(symbol) < 0) {
                throw new IllegalArgumentException("Unexpected character '" + symbol + "' at position " + index + " of " + formula);
            }

            operator = Operator.get(String.valueOf(symbol));
            index++;
        }
    }

    /**
     * Finds the end of the operand that starts at the index.
     *
     * @param formula the chain
     * @param start the index of the first character of the operand
     * @return the index after the operand, or {@code start} if no operand starts there
     */
    private static int operandEnd(String formula, int start) {
        if (start >= formula.length()) {
            return start;
        }

        var first = formula.charAt(start);
        var index = start;
        if (Character.isDigit(first) || first == '.') {
            while (index < formula.length() && (Character.isDigit(formula.charAt(index)) || formula.charAt(index) == '.')) {
                index++;
            }

            if (index < formula.length() && (formula.charAt(index) == 'e' || formula.charAt(index) == 'E')) {
                var exponent = index + 1;
                if (exponent < formula.length() && (formula.charAt(exponent) == '-' || formula.charAt(exponent) == '+')) {
                    exponent++;
                }

                if (exponent < formula.length() && Character.isDigit(formula.charAt(exponent))) {
                    index = exponent;
                    while (index < formula.length() && Character.isDigit(formula.charAt(index))) {
                        index++;
                    }
                }
            }

            return index;
        }

        if (Character.isLetter(first) || first == '_') {
            while (index < formula.length() && (Character.isLetterOrDigit(formula.charAt(index)) || formula.charAt(index) == '_' || formula.charAt(index) == '.')) {
                index++;
            }
        }

        return index;
    }

    /**
     * @return the value that the operations of {@link #calculate} start at
     */
    public double startingValue() {
        return this.startingValue;
    }

    /**
     * Sets the value that the operations of {@link #calculate} start at. The default is 0.
     *
     * @param startingValue the new starting value
     */
    public void setStartingValue(double startingValue) {
        this.startingValue = startingValue;
    }

    /**
     * @return the operations that apply in order
     */
    public List<Operation> operators() {
        return this.operators;
    }

    /**
     * Sets the operations that apply in order.
     *
     * @param operators the new operations
     */
    public void setOperators(List<Operation> operators) {
        this.operators = operators;
    }

    /**
     * @return the comparison of the expression, or {@code null} if it has none
     */
    public Comparator comparator() {
        return this.comparator;
    }

    /**
     * Sets the comparison. If it is not {@code null}, it replaces the operations in {@link #calculate}.
     *
     * @param comparator the new comparison, or {@code null}
     */
    public void setComparator(Comparator comparator) {
        this.comparator = comparator;
    }

    /**
     * Calculates the value of the expression. If there is a comparison, it gives the result. Otherwise the
     * operations apply in order to a value that starts at {@link #startingValue()}.
     *
     * @param variables the known variables, by name
     * @return the value
     */
    public double calculate(Map<String, Double> variables) {
        if (this.comparator != null) {
            return this.comparator.evaluate(variables);
        }

        var value = this.startingValue;
        for (var operator : this.operators) {
            value = operator.calculate(value, variables);
        }

        return value;
    }
}
