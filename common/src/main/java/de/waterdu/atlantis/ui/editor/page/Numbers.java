package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.Set;

/**
 * Does the arithmetic of {@link NumberPage} for each number type: steps, bounds, typed values and display text.
 * Integer types use {@code long} arithmetic, so a {@code long} never passes through an {@code int}. Decimal types use
 * {@link BigDecimal}, so a step of {@code 0.1} gives no rounding noise.
 */
@ApiStatus.Internal
public final class Numbers {

    private static final Set<Class<?>> INTEGERS = Set.of(Byte.class, Short.class, Integer.class, Long.class);
    private static final Set<Class<?>> DECIMALS = Set.of(Float.class, Double.class);

    private Numbers() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks if a type is a number type that the number page edits.
     *
     * @param type the boxed type
     * @return {@code true} for {@code Byte}, {@code Short}, {@code Integer}, {@code Long}, {@code Float} and
     *     {@code Double}
     */
    public static boolean isNumber(Class<?> type) {
        return INTEGERS.contains(type) || DECIMALS.contains(type);
    }

    /**
     * Checks if a type is an integer type.
     *
     * @param type the boxed type
     * @return {@code true} for {@code Byte}, {@code Short}, {@code Integer} and {@code Long}
     */
    static boolean isInteger(Class<?> type) {
        return INTEGERS.contains(type);
    }

    /**
     * Gets the default steps of a type.
     *
     * @param type the boxed type
     * @return 1, 10 and 100 for integer types, or 0.1, 1 and 10 for decimal types
     */
    static double[] defaultSteps(Class<?> type) {
        return Numbers.isInteger(type) ? new double[]{1, 10, 100} : new double[]{0.1, 1, 10};
    }

    /**
     * Adds a step to a value and keeps the result in the bounds and in the range of the type.
     *
     * @param type the boxed type
     * @param value the current value, or {@code null} for zero
     * @param step the step to add. A negative step subtracts. An integer type rounds the step.
     * @param min the lowest value, or {@code null} for the lowest value of the type
     * @param max the highest value, or {@code null} for the highest value of the type
     * @return the new value, of the type
     */
    static Number step(Class<?> type, @Nullable Number value, double step, @Nullable Number min, @Nullable Number max) {
        if (Numbers.isInteger(type)) {
            var current = value == null ? 0L : value.longValue();
            var change = Math.round(step);
            long result;
            try {
                result = Math.addExact(current, change);
            } catch (ArithmeticException e) {
                result = change > 0 ? Long.MAX_VALUE : Long.MIN_VALUE;
            }

            return Numbers.clamp(type, result, min, max);
        }

        var current = value == null ? BigDecimal.ZERO : new BigDecimal(value.toString());
        return Numbers.clamp(type, current.add(BigDecimal.valueOf(step)).doubleValue(), min, max);
    }

    /**
     * Keeps a value in the bounds and in the range of the type, and converts it to the type.
     *
     * @param type the boxed type
     * @param value the value
     * @param min the lowest value, or {@code null} for the lowest value of the type
     * @param max the highest value, or {@code null} for the highest value of the type
     * @return the value in the bounds, of the type
     */
    static Number clamp(Class<?> type, Number value, @Nullable Number min, @Nullable Number max) {
        if (Numbers.isInteger(type)) {
            var result = value.longValue();
            result = Math.max(result, Numbers.lowest(type));
            result = Math.min(result, Numbers.highest(type));
            if (min != null) {
                result = Math.max(result, min.longValue());
            }

            if (max != null) {
                result = Math.min(result, max.longValue());
            }

            return Numbers.convert(type, result);
        }

        var result = value.doubleValue();
        if (type == Float.class) {
            result = Math.max(-Float.MAX_VALUE, Math.min(Float.MAX_VALUE, result));
        }

        if (min != null) {
            result = Math.max(result, min.doubleValue());
        }

        if (max != null) {
            result = Math.min(result, max.doubleValue());
        }

        return Numbers.convert(type, result);
    }

    /**
     * Reads a typed value.
     *
     * @param type the boxed type
     * @param text the text, such as {@code 25}, {@code 1_000} or {@code 0.5}
     * @param min the lowest value, or {@code null} for the lowest value of the type
     * @param max the highest value, or {@code null} for the highest value of the type
     * @return the value, of the type, or {@code null} if the text is not a number of the type in the bounds
     */
    static @Nullable Number parse(Class<?> type, String text, @Nullable Number min, @Nullable Number max) {
        BigDecimal value;
        try {
            value = new BigDecimal(text.trim().replace("_", ""));
        } catch (NumberFormatException e) {
            return null;
        }

        if (Numbers.isInteger(type)) {
            long result;
            try {
                result = value.longValueExact();
            } catch (ArithmeticException e) {
                return null;
            }

            var inRange = result >= Numbers.lowest(type) && result <= Numbers.highest(type)
                    && (min == null || result >= min.longValue())
                    && (max == null || result <= max.longValue());
            return inRange ? Numbers.convert(type, result) : null;
        }

        var result = value.doubleValue();
        if (Double.isInfinite(result) || (type == Float.class && Math.abs(result) > Float.MAX_VALUE)) {
            return null;
        }

        var inRange = (min == null || result >= min.doubleValue()) && (max == null || result <= max.doubleValue());
        return inRange ? Numbers.convert(type, result) : null;
    }

    /**
     * Converts a value to a type, without bounds.
     *
     * @param type the boxed type
     * @param value the value
     * @return the value as an instance of the type
     * @throws IllegalArgumentException if the type is not a number type
     */
    static Number convert(Class<?> type, Number value) {
        if (type == Integer.class) {
            return value.intValue();
        } else if (type == Long.class) {
            return value.longValue();
        } else if (type == Short.class) {
            return value.shortValue();
        } else if (type == Byte.class) {
            return value.byteValue();
        } else if (type == Double.class) {
            return value.doubleValue();
        } else if (type == Float.class) {
            return value.floatValue();
        }

        throw new IllegalArgumentException(type.getName() + " is not a number type");
    }

    /**
     * Formats a value without trailing zeros and without an exponent, such as {@code 25} or {@code 0.1}.
     *
     * @param value the value, or {@code null}
     * @return the text of the value, or {@code "None"} for {@code null}
     */
    static String format(@Nullable Number value) {
        if (value == null) {
            return "None";
        }

        if (value instanceof Float || value instanceof Double) {
            var decimal = value.doubleValue();
            if (Double.isNaN(decimal) || Double.isInfinite(decimal)) {
                return String.valueOf(decimal);
            }

            return new BigDecimal(value.toString()).stripTrailingZeros().toPlainString();
        }

        return value.toString();
    }

    /**
     * Formats a step for a button, such as {@code 10} or {@code 0.5}.
     *
     * @param type the boxed type
     * @param step the step
     * @return the text of the step, without its sign
     */
    static String formatStep(Class<?> type, double step) {
        return Numbers.isInteger(type) ? String.valueOf(Math.round(Math.abs(step))) : BigDecimal.valueOf(Math.abs(step)).stripTrailingZeros().toPlainString();
    }

    /**
     * Gets the lowest value of an integer type.
     *
     * @param type the boxed integer type
     * @return the lowest value
     */
    private static long lowest(Class<?> type) {
        if (type == Integer.class) {
            return Integer.MIN_VALUE;
        } else if (type == Short.class) {
            return Short.MIN_VALUE;
        } else if (type == Byte.class) {
            return Byte.MIN_VALUE;
        }

        return Long.MIN_VALUE;
    }

    /**
     * Gets the highest value of an integer type.
     *
     * @param type the boxed integer type
     * @return the highest value
     */
    private static long highest(Class<?> type) {
        if (type == Integer.class) {
            return Integer.MAX_VALUE;
        } else if (type == Short.class) {
            return Short.MAX_VALUE;
        } else if (type == Byte.class) {
            return Byte.MAX_VALUE;
        }

        return Long.MAX_VALUE;
    }
}
