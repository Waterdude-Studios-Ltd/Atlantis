package de.waterdu.atlantis.network.internal;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Counts the bad frames that each player sends. A server disconnects a player who sends {@link #LIMIT} bad frames
 * within {@link #WINDOW_MILLIS}. It keeps at most {@link #LIMIT} times for each player, and forgets a player at
 * logout.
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

    private final Map<UUID, Window> windows = new ConcurrentHashMap<>();

    /**
     * Records a bad frame.
     *
     * @param player the UUID of the player who sent the frame
     * @param nowMillis the time of the frame in milliseconds, from any fixed origin
     * @return whether the player sent {@link #LIMIT} bad frames within the last {@link #WINDOW_MILLIS}, this one
     *     included
     */
    public boolean record(UUID player, long nowMillis) {
        return this.windows.computeIfAbsent(player, uuid -> new Window()).record(nowMillis);
    }

    /**
     * Forgets a player, for example at logout.
     *
     * @param player the UUID of the player
     */
    public void forget(UUID player) {
        this.windows.remove(player);
    }

    /**
     * @param player the UUID of the player
     * @return the number of bad frames of the player that the counter keeps
     */
    int count(UUID player) {
        var window = this.windows.get(player);
        return window == null ? 0 : window.size();
    }

    /**
     * @return the number of players that the counter keeps
     */
    int tracked() {
        return this.windows.size();
    }

    /**
     * The times of the recent bad frames of one player, oldest first.
     */
    private static final class Window {

        private final ArrayDeque<Long> times = new ArrayDeque<>(LIMIT);

        /**
         * Records a bad frame, and forgets the times that are out of the window or past the limit.
         *
         * @param nowMillis the time of the frame
         * @return whether the window holds {@link #LIMIT} bad frames
         */
        synchronized boolean record(long nowMillis) {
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
         * @return the number of times that the window holds
         */
        synchronized int size() {
            return this.times.size();
        }
    }
}
