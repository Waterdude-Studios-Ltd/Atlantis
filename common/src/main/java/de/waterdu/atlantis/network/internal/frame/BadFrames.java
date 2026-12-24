package de.waterdu.atlantis.network.internal.frame;

import java.util.ArrayDeque;

/**
 * Counts the bad frames of one connection. The connection owns one counter, so the counter goes away with the
 * connection and no global state keeps a player after they leave. A server disconnects the player when
 * {@link #record(long)} reports {@link #LIMIT} bad frames within {@link #WINDOW_MILLIS}. The counter keeps at most
 * {@link #LIMIT} times, and drops the times that are out of the window at each record.
 */
public final class BadFrames {

    /**
     * The number of bad frames within {@link #WINDOW_MILLIS} that disconnects a player.
     */
    public static final int LIMIT = 16;

    /**
     * The length of the window, in milliseconds.
     */
    public static final long WINDOW_MILLIS = 60_000;

    private final ArrayDeque<Long> times = new ArrayDeque<>(LIMIT);

    /**
     * Records a bad frame.
     *
     * @param nowMillis the time of the frame in milliseconds, from any fixed origin
     * @return whether the connection sent {@link #LIMIT} bad frames within the last {@link #WINDOW_MILLIS}, this one
     *     included
     */
    public synchronized boolean record(long nowMillis) {
        while (!this.times.isEmpty() && nowMillis - this.times.getFirst() >= WINDOW_MILLIS) {
            this.times.removeFirst();
        }

        if (this.times.size() >= LIMIT) {
            this.times.removeFirst();
        }

        this.times.addLast(nowMillis);
        return this.times.size() >= LIMIT;
    }

    /**
     * @return the number of bad frames that the counter keeps
     */
    public synchronized int count() {
        return this.times.size();
    }
}
