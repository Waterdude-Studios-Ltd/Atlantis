package de.waterdu.atlantis.ui.editor.page;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the steps, bounds, typed values and display text of {@link Numbers}.
 */
class NumbersTest {

    /**
     * Checks that a step keeps the type of the value and stays in the bounds.
     */
    @Test
    void aStepKeepsTheTypeAndTheBounds() {
        assertThat(Numbers.step(Integer.class, 5, 10, 1, 12)).isEqualTo(12);
        assertThat(Numbers.step(Integer.class, 5, -10, 1, 12)).isEqualTo(1);
        assertThat(Numbers.step(Integer.class, null, 1, null, null)).isEqualTo(1);
        assertThat(Numbers.step(Byte.class, (byte) 120, 100, null, null)).isEqualTo((byte) 127);
        assertThat(Numbers.step(Double.class, 0.2, 0.1, null, null)).isEqualTo(0.3);
        assertThat(Numbers.step(Float.class, 1.5F, -0.5, 0, null)).isEqualTo(1.0F);
    }

    /**
     * Checks that a {@code long} never passes through an {@code int}, and saturates at its own limits.
     */
    @Test
    void aLongStaysALong() {
        assertThat(Numbers.step(Long.class, 3_000_000_000L, 1, null, null)).isEqualTo(3_000_000_001L);
        assertThat(Numbers.step(Long.class, Long.MAX_VALUE - 1, 100, null, null)).isEqualTo(Long.MAX_VALUE);
        assertThat(Numbers.step(Integer.class, Integer.MAX_VALUE, 100, null, null)).isEqualTo(Integer.MAX_VALUE);
    }

    /**
     * Checks that typed text is read as a number of the type in the bounds, and refused otherwise.
     */
    @Test
    void typedTextIsReadInTheBounds() {
        assertThat(Numbers.parse(Integer.class, " 1_000 ", null, null)).isEqualTo(1000);
        assertThat(Numbers.parse(Long.class, "5000000000", null, null)).isEqualTo(5_000_000_000L);
        assertThat(Numbers.parse(Integer.class, "5000000000", null, null)).isNull();
        assertThat(Numbers.parse(Integer.class, "2.5", null, null)).isNull();
        assertThat(Numbers.parse(Integer.class, "abc", null, null)).isNull();
        assertThat(Numbers.parse(Integer.class, "0", 1, 6)).isNull();
        assertThat(Numbers.parse(Double.class, "0.25", 0, 1)).isEqualTo(0.25);
        assertThat(Numbers.parse(Float.class, "1e40", null, null)).isNull();
    }

    /**
     * Checks that values and steps show without trailing zeros and without an exponent.
     */
    @Test
    void valuesShowWithoutNoise() {
        assertThat(Numbers.format(null)).isEqualTo("None");
        assertThat(Numbers.format(2.50)).isEqualTo("2.5");
        assertThat(Numbers.format(1e7)).isEqualTo("10000000");
        assertThat(Numbers.format(42L)).isEqualTo("42");
        assertThat(Numbers.formatStep(Integer.class, -10)).isEqualTo("10");
        assertThat(Numbers.formatStep(Double.class, 0.1)).isEqualTo("0.1");
        assertThat(Numbers.isNumber(Short.class)).isTrue();
        assertThat(Numbers.isNumber(String.class)).isFalse();
    }
}
