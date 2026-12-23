package de.waterdu.joincheck;

import org.jspecify.annotations.Nullable;

/**
 * The system properties that the join check runner gives to each process of a cell.
 *
 * @param cell the name of the cell, from {@code atlantis.joincheck.cell}
 * @param holdSeconds the time in seconds that the peer must stay connected ({@code held}), and the longest wait for
 *     the handshake, from {@code atlantis.joincheck.hold}: 10 by default, and at least 1
 * @param breakStep the step that fails on purpose, from {@code atlantis.joincheck.break}, or {@code null} for none
 * @param restarted {@code true} in the second run of a crash or reopen cell, after the runner killed the first one, from
 *     {@code atlantis.joincheck.restarted}
 */
public record JoinCheckProperties(String cell, int holdSeconds, @Nullable String breakStep, boolean restarted) {

    /**
     * The system property with the name of the cell.
     */
    public static final String CELL_PROPERTY = "atlantis.joincheck.cell";

    /**
     * The system property with the hold time in seconds.
     */
    public static final String HOLD_PROPERTY = "atlantis.joincheck.hold";

    /**
     * The system property with the step that fails on purpose.
     */
    public static final String BREAK_PROPERTY = "atlantis.joincheck.break";

    /**
     * The system property that is {@code true} in the second run of a crash or reopen cell.
     */
    public static final String RESTARTED_PROPERTY = "atlantis.joincheck.restarted";

    private static final int DEFAULT_HOLD_SECONDS = 10;

    /**
     * Reads the properties of this process.
     *
     * @return the properties, or {@code null} if {@code atlantis.joincheck.cell} is not set
     */
    public static @Nullable JoinCheckProperties read() {
        var cell = System.getProperty(CELL_PROPERTY);
        if (cell == null || cell.isBlank()) {
            return null;
        }

        var hold = Math.max(1, Integer.getInteger(HOLD_PROPERTY, DEFAULT_HOLD_SECONDS));
        var breakStep = System.getProperty(BREAK_PROPERTY);
        return new JoinCheckProperties(cell.strip(), hold, breakStep == null || breakStep.isBlank() ? null : breakStep.strip(), Boolean.getBoolean(RESTARTED_PROPERTY));
    }

    /**
     * Checks if a step fails on purpose.
     *
     * @param step the name of the step
     * @return {@code true} if {@code atlantis.joincheck.break} names the step
     */
    public boolean breaks(String step) {
        return step.equals(this.breakStep);
    }

    /**
     * @return the hold time in milliseconds
     */
    public long holdMillis() {
        return this.holdSeconds * 1000L;
    }
}
