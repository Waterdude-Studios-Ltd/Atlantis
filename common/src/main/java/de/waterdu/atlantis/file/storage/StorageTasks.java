package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.datatypes.Data;
import de.waterdu.atlantis.util.java.ExceptionUtils;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Wraps the tasks of the storages so that their futures always complete, and takes snapshots of the data that they
 * write.
 */
final class StorageTasks {

    private StorageTasks() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Wraps the task so that an error that the task does not catch completes the future with the fallback. If the
     * task already completed the future, the fallback has no effect.
     *
     * @param result the future that the task completes
     * @param fallback the result if the task throws
     * @param description what the task does, for the error message
     * @param task the task to wrap
     * @param <R> the result type
     * @return the wrapped task
     */
    static <R> Runnable guarded(CompletableFuture<R> result, R fallback, String description, Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (Throwable e) {
                AtlantisLogger.error("Failed to {}: {}", description, e.toString());
                AtlantisLogger.debugBuilder().withThrowable(e).log();
                result.complete(fallback);
            }
        };
    }

    /**
     * Serializes data on the calling thread, so that the storage writes a snapshot. The snapshot cannot change when
     * other code changes the data during the write.
     *
     * @param serializer creates the snapshot
     * @param description what is serialized, for the error message
     * @param <S> the snapshot type
     * @return the snapshot, or {@code null} if the serializer throws
     */
    static <S> S snapshot(Supplier<S> serializer, String description) {
        try {
            return serializer.get();
        } catch (Throwable e) {
            AtlantisLogger.error("Failed to serialize {}: {}", description, e.toString());
            AtlantisLogger.debugBuilder().withThrowable(e).log();
            return null;
        }
    }

    /**
     * Orders the writes of each key, such as a file or a database row. A write takes a ticket with {@link #ticket()}
     * just before it takes its snapshot. A write whose ticket is older than the last write or delete of its key is
     * skipped, so a slow write of an old snapshot cannot replace a newer one or bring back deleted data. The caller
     * holds the lock of the key around {@link #isStale} and {@link #record}.
     */
    static final class Sequencer {

        private static final AtomicLong TICKETS = new AtomicLong();

        private final Map<String, Long> latest = new ConcurrentHashMap<>();
        private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

        /**
         * Takes the next ticket. Tickets taken later are higher.
         *
         * @return the ticket
         */
        static long ticket() {
            return TICKETS.incrementAndGet();
        }

        /**
         * Gets the lock of the key. Storages that have no lock of their own for the key use this one.
         *
         * @param key the key
         * @return the lock of the key
         */
        ReentrantLock lockOf(String key) {
            return this.locks.computeIfAbsent(key, unused -> new ReentrantLock());
        }

        /**
         * Checks if a newer write or a delete of the key has already happened.
         *
         * @param key the key
         * @param ticket the ticket of the write
         * @return {@code true} if the write must be skipped
         */
        boolean isStale(String key, long ticket) {
            var last = this.latest.get(key);
            return last != null && ticket < last;
        }

        /**
         * Records a successful write or a delete of the key.
         *
         * @param key the key
         * @param ticket the ticket of the write or delete
         */
        void record(String key, long ticket) {
            this.latest.merge(key, ticket, Math::max);
        }
    }

    /**
     * Puts the read instance in memory, unless an instance with the same UUID is already there.
     *
     * @param config the config of the data
     * @param read the instance that was read
     * @param <T> the configuration type
     * @return the instance in memory, which is the existing instance if there is one
     */
    static <T extends Configuration> T putAndGetLoaded(Config<T> config, T read) {
        config.putUnsafe(read, false);
        var loaded = config.uuidDataMap().get(((Data) read).uuid());
        return loaded != null ? loaded : read;
    }
}
