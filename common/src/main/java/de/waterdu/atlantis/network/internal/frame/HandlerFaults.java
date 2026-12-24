package de.waterdu.atlantis.network.internal.frame;

import java.util.regex.Pattern;

/**
 * Limits the warn lines for the handler faults of one connection, so that a peer that makes a handler fail again and
 * again cannot flood the log. The first fault is logged with its stack, and after that at most one fault each
 * {@link #LOG_INTERVAL_MILLIS}. The faults between two logged faults are counted, and the next logged fault reports
 * their number. Each of them is logged at the debug level, without its stack, in one line of at most
 * {@link #MAX_DEBUG_LENGTH} characters for the error. The connection owns one limiter, so the limiter goes away with
 * the connection.
 */
public final class HandlerFaults {

    /**
     * The shortest time between two logged faults of one connection, in milliseconds.
     */
    public static final long LOG_INTERVAL_MILLIS = 60_000;

    /**
     * The longest text of an error in the debug line of a fault that is not logged at the warn level.
     */
    public static final int MAX_DEBUG_LENGTH = 256;

    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");

    private boolean anyLogged;
    private long lastLoggedMillis;
    private int skipped;
    private int logged;

    /**
     * Records a fault of a handler, and tells if it is to be logged.
     *
     * @param nowMillis the time of the fault in milliseconds, from any fixed origin
     * @return {@code -1} if the fault is not to be logged; otherwise the number of faults that were not logged since
     *     the last logged fault
     */
    public synchronized int record(long nowMillis) {
        if (this.anyLogged && nowMillis - this.lastLoggedMillis < LOG_INTERVAL_MILLIS) {
            if (this.skipped < Integer.MAX_VALUE) {
                this.skipped++;
            }

            return -1;
        }

        this.anyLogged = true;
        this.lastLoggedMillis = nowMillis;
        this.logged++;

        var skipped = this.skipped;
        this.skipped = 0;
        return skipped;
    }

    /**
     * Gives the text of an error for the debug line of a fault that is not logged at the warn level: its class and
     * message, without its stack, cut to {@link #MAX_DEBUG_LENGTH} characters. The message can hold text of a peer, so each
     * control character and line break becomes {@code ?}.
     *
     * @param error the error
     * @return the text
     */
    public static String describe(Throwable error) {
        return HandlerFaults.line(error.toString());
    }

    /**
     * Makes a text that can hold text of a peer safe for one line of the log.
     *
     * @param text the text
     * @return the text, cut to {@link #MAX_DEBUG_LENGTH} characters, with {@code ?} for each control character and line
     *     break
     */
    static String line(String text) {
        var cut = text.length() > MAX_DEBUG_LENGTH ? text.substring(0, MAX_DEBUG_LENGTH) : text;
        return CONTROL.matcher(cut).replaceAll("?");
    }

    /**
     * @return the number of faults that were to be logged
     */
    public synchronized int logged() {
        return this.logged;
    }
}
