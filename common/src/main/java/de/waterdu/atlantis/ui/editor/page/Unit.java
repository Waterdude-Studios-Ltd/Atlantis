package de.waterdu.atlantis.ui.editor.page;

import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

/**
 * The unit of a number, such as {@code second} and {@code seconds}.
 *
 * @param singular the unit after 1
 * @param plural the unit after any other number
 */
@ApiStatus.Internal
public record Unit(String singular, String plural) {

    /**
     * Shows a number with the unit.
     *
     * @param value the number, or {@code null}
     * @return the number and the unit, such as {@code 1 second} or {@code 30 seconds}, or {@code None} for
     *     {@code null}
     */
    String format(@Nullable Number value) {
        if (value == null) {
            return Numbers.format(null);
        }

        return Numbers.format(value) + " " + (value.doubleValue() == 1 ? this.singular : this.plural);
    }

    /**
     * Shows a number with a unit, if there is one.
     *
     * @param unit the unit, or {@code null}
     * @param value the number, or {@code null}
     * @return the number with the unit, or the number alone
     */
    public static String format(@Nullable Unit unit, @Nullable Number value) {
        return unit == null ? Numbers.format(value) : unit.format(value);
    }
}
