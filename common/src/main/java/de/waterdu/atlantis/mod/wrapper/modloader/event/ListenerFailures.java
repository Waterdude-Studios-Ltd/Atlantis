package de.waterdu.atlantis.mod.wrapper.modloader.event;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Counts the exceptions that one listener throws, by exception type, and decides when to log them. The first exception
 * of a type is logged. After that, the same type is logged at most once in each {@link #INTERVAL_NANOS}, together with
 * the number of exceptions that were not logged.
 */
final class ListenerFailures {

    /**
     * The minimum time between two logs of the same exception type, in nanoseconds.
     */
    static final long INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);

    /**
     * The value that {@link #record(Class, long)} returns when the failure is not to be logged.
     */
    static final long SUPPRESSED = -1;

    private final Map<Class<?>, Entry> entries = new ConcurrentHashMap<>();

    /**
     * Records one exception of the type.
     *
     * @param type the class of the exception
     * @param nowNanos the current time, from {@link System#nanoTime()}
     * @return the number of exceptions of the type that were not logged since the last log, or {@link #SUPPRESSED} if
     *     this exception is not to be logged
     */
    long record(Class<?> type, long nowNanos) {
        var entry = this.entries.computeIfAbsent(type, __ -> new Entry());
        synchronized (entry) {
            if (entry.logged && nowNanos - entry.lastLogNanos < ListenerFailures.INTERVAL_NANOS) {
                entry.suppressed++;
                return ListenerFailures.SUPPRESSED;
            }

            var suppressed = entry.suppressed;
            entry.logged = true;
            entry.lastLogNanos = nowNanos;
            entry.suppressed = 0;
            return suppressed;
        }
    }

    /**
     * Holds the log state of one exception type.
     */
    private static final class Entry {

        private boolean logged;
        private long lastLogNanos;
        private long suppressed;
    }
}
