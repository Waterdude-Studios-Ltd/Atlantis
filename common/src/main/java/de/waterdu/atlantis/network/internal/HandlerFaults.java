package de.waterdu.atlantis.network.internal;

/**
 * Limits the warn lines for the handler faults of one connection, so that a peer that makes a handler fail again and
 * again cannot flood the log. The first fault is logged with its stack, and after that at most one fault each
 * {@link #LOG_INTERVAL_MILLIS}. The faults between two logged faults are counted, and the next logged fault reports
 * their number. The connection owns one limiter, so the limiter goes away with the connection.
 */
public final class HandlerFaults {

    /**
     * The shortest time between two logged faults of one connection, in milliseconds.
     */
    public static final long LOG_INTERVAL_MILLIS = 60_000;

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
     * @return the number of faults that were to be logged
     */
    public synchronized int logged() {
        return this.logged;
    }
}
