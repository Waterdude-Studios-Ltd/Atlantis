package de.waterdu.atlantis.util.java.math;

import de.waterdu.atlantis.util.java.RandomUtils;

import java.util.Map;

/**
 * Applies one {@link Operator} to a running value, with a number or a variable as the second value.
 */
public class Operation {

    private static final String RANDOM = "RAND";

    private Operator operator;
    private double value = 0;
    private String variable = "";
    private boolean negate;

    /**
     * Creates an operation with a positive second value.
     *
     * @param operator the operator
     * @param value a number, or the name of a variable
     */
    public Operation(Operator operator, String value) {
        this(operator, value, false);
    }

    /**
     * Creates an operation.
     *
     * @param operator the operator
     * @param value a number, or the name of a variable. {@code RAND}, in any case, is a random value from 0 to 1 if no
     *     variable has that name.
     * @param negate {@code true} to use the negative of the second value
     */
    public Operation(Operator operator, String value, boolean negate) {
        this.operator = operator;
        this.negate = negate;

        try {
            this.value = Double.parseDouble(value);
        } catch (NumberFormatException e) {
            this.variable = value;
        }
    }

    /**
     * @return the operator of this operation
     */
    public Operator operator() {
        return this.operator;
    }

    /**
     * Sets the operator of this operation.
     *
     * @param operator the new operator
     */
    public void setOperator(Operator operator) {
        this.operator = operator;
    }

    /**
     * @return the number that the operation uses when it has no variable
     */
    public double value() {
        return this.value;
    }

    /**
     * Sets the number that the operation uses when it has no variable.
     *
     * @param value the new number
     */
    public void setValue(double value) {
        this.value = value;
    }

    /**
     * @return the name of the variable that the operation uses, or an empty string if it uses a number
     */
    public String variable() {
        return this.variable;
    }

    /**
     * Sets the name of the variable that the operation uses. An empty string makes it use {@link #value()}.
     *
     * @param variable the variable name
     */
    public void setVariable(String variable) {
        this.variable = variable;
    }

    /**
     * @return {@code true} if the operation uses the negative of its second value
     */
    public boolean negate() {
        return this.negate;
    }

    /**
     * Sets if the operation uses the negative of its second value.
     *
     * @param negate {@code true} to use the negative
     */
    public void setNegate(boolean negate) {
        this.negate = negate;
    }

    /**
     * Applies the operator to the input and the value or variable of this operation.
     *
     * @param input the current value
     * @param variables the known variables, by name
     * @return the result
     * @throws IllegalArgumentException if the operation uses a variable that is not known
     */
    public double calculate(double input, Map<String, Double> variables) {
        var second = this.input(variables);
        return this.operator.calculate(input, this.negate ? -second : second);
    }

    /**
     * Gets the second value of the operation. This is the value of the variable if one is set, otherwise the number.
     * {@code RAND} that is not a known variable is a random value from 0 to 1.
     *
     * @param variables the known variables, by name
     * @return the second value
     * @throws IllegalArgumentException if the variable is not known
     */
    private double input(Map<String, Double> variables) {
        if (this.variable.isEmpty()) {
            return this.value;
        }

        var value = variables.get(this.variable);
        if (value == null) {
            if (this.variable.equalsIgnoreCase(RANDOM)) {
                return RandomUtils.getRandom().nextDouble();
            }

            throw new IllegalArgumentException("Unknown variable: " + this.variable);
        }

        return value;
    }
}
