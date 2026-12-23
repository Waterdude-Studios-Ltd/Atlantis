package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.datatypes.Data;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Wraps the tasks of the storages so that their futures always complete, and takes snapshots of the data that they
 * write.
 */
final class StorageTasks {

    static final long MERGE_TIMEOUT_MILLIS = 5000;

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
     * Runs the merge of a full read into the memory. If it can replace instances, it runs on the server thread between two
     * tasks of the server, so that code that gets an instance and saves it in the same tick never meets a merge between
     * the two. It runs on this thread if no server runs, and on the thread pool if the server thread does not take it in
     * time, for example because the server thread waits for the read.
     *
     * @param replaces {@code true} if the merge can replace or remove instances
     * @param timeout how long to wait for the server thread, in milliseconds
     * @param description what the read does, for the log
     * @param task the merge
     */
    static void merge(boolean replaces, long timeout, String description, Runnable task) {
        var server = ServerUtils.server();
        if (!replaces || server == null || !server.isRunning() || server.isSameThread()) {
            task.run();
            return;
        }

        var waiting = new AtomicReference<@Nullable Runnable>(task);
        try {
            Atlantis.THREAD_POOL.schedule(() -> {
                if (StorageTasks.runOnce(waiting)) {
                    AtlantisLogger.warn("The server thread did not take a task in {} ms, so another thread changed the data in memory to {}", timeout, description);
                }
            }, timeout);
            server.execute(() -> StorageTasks.runOnce(waiting));
        } catch (RejectedExecutionException e) {
            StorageTasks.runOnce(waiting);
        }
    }

    /**
     * Runs a task if no other thread took it, and forgets it.
     *
     * @param waiting holds the task
     * @return {@code true} if this call ran the task
     */
    private static boolean runOnce(AtomicReference<@Nullable Runnable> waiting) {
        var task = waiting.getAndSet(null);
        if (task == null) {
            return false;
        }

        task.run();
        return true;
    }

    /**
     * Wraps a read so that an error that it does not catch fails the future. A read must never give a value such as
     * {@code null} for an error, because the caller takes it for "nothing is stored" and saves new data over the
     * stored data.
     *
     * @param result the future that the read completes
     * @param description what the read does, for the error message
     * @param task the read to wrap
     * @param <R> the result type
     * @return the wrapped read
     */
    static <R> Runnable guardedRead(CompletableFuture<R> result, String description, Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (Throwable e) {
                AtlantisLogger.error("Failed to {}: {}", description, e.toString());
                AtlantisLogger.debugBuilder().withThrowable(e).log();
                result.completeExceptionally(e);
            }
        };
    }

    /**
     * Throws the error again if the virtual machine cannot go on after it, such as an {@link OutOfMemoryError}. A
     * {@link StackOverflowError} is not such an error: the data that caused it is the fault. Call it after the failure
     * is recorded.
     *
     * @param error the error
     */
    static void rethrowFatal(Throwable error) {
        if (error instanceof VirtualMachineError fatal && !(error instanceof StackOverflowError)) {
            throw fatal;
        }
    }

    /**
     * Gets the message of an error of a read. The message of an {@link Error}, such as the name of a missing class,
     * says nothing without its type.
     *
     * @param error the error
     * @return the message
     */
    static String messageOf(Throwable error) {
        if (error instanceof Error) {
            return error.toString();
        }
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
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
        private final Map<String, Results> results = new ConcurrentHashMap<>();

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

        /**
         * Runs a write or a delete of the key under the lock of the key, and completes its future after the unlock, so that
         * callbacks can wait for other threads that need the lock. The futures of one key complete one at a time, in the
         * order of the changes, so a callback must not wait for a later change of the same key. While another thread
         * completes futures of the key, it also completes this one.
         *
         * @param key the key
         * @param result the future of the change
         * @param change makes the change and, before it returns, completes the future that it receives with the result. If
         *     it does not, the future of the change stays open.
         * @param <R> the result type
         */
        <R> void change(String key, CompletableFuture<R> result, Consumer<CompletableFuture<R>> change) {
            var outcome = new CompletableFuture<R>();
            var ended = this.results.computeIfAbsent(key, unused -> new Results(new ConcurrentLinkedQueue<>(), new AtomicBoolean()));
            var lock = this.lockOf(key);
            lock.lock();
            try {
                change.accept(outcome);
            } finally {
                outcome.thenAccept(value -> ended.waiting().add(() -> result.complete(value)));
                lock.unlock();
                ended.complete();
            }
        }
    }

    /**
     * The futures of one key that wait for their completion.
     *
     * @param waiting completes the futures, in the order of the changes
     * @param completing {@code true} while a thread completes them
     */
    private record Results(Queue<Runnable> waiting, AtomicBoolean completing) {

        /**
         * Completes the futures that wait, unless another thread does it now.
         */
        void complete() {
            while (!this.waiting.isEmpty() && this.completing.compareAndSet(false, true)) {
                try {
                    for (var next = this.waiting.poll(); next != null; next = this.waiting.poll()) {
                        next.run();
                    }
                } finally {
                    this.completing.set(false);
                }
            }
        }
    }

    /**
     * Puts an instance that was read in memory and records what is known about its row, in one step for a full read that
     * merges. An existing instance stays, unless it is new data that code made without a read of the row: it can never be
     * saved, so the stored data replaces it.
     *
     * @param config the config of the data
     * @param states the states of the rows
     * @param read the instance that was read
     * @param onFailureEnd runs if this ended a failure of the row
     * @param <T> the configuration type
     * @return the instance in memory, or the read instance if a put listener stopped it
     */
    static <T extends Configuration> T putRead(Config<T> config, RowStates states, T read, Runnable onFailureEnd) {
        return config.whileLocked(() -> {
            var uuid = read.uuid();
            var hidden = config.uuidDataMap().containsKey(uuid) && states.of(uuid) != RowStates.State.KNOWN;
            config.putUnsafe(read, hidden);

            var loaded = config.uuidDataMap().get(uuid);
            if (hidden && loaded == read) {
                config.markSaved(uuid);
                StorageTasks.logReplaced(config, uuid);
            }

            if (states.found(uuid, read, () -> loaded)) {
                onFailureEnd.run();
            }

            return loaded != null ? loaded : read;
        });
    }

    /**
     * Logs that stored data took the place of new data in memory.
     *
     * @param config the config of the data
     * @param uuid the UUID of the data
     */
    static void logReplaced(Config<?> config, UUID uuid) {
        AtlantisLogger.warn("Replaced the new data of {} with UUID {} by the stored data, because code made the new data without a read. The new data is not saved", config.name(), uuid);
    }

    /**
     * Logs that a save of new data was refused: as a warning the first time, and as a debug message after that.
     *
     * @param config the config of the data
     * @param uuid the UUID of the data
     * @param place the row or the file that stays
     * @param first {@code true} for the first refusal of the data
     */
    static void logRefused(Config<?> config, UUID uuid, String place, boolean first) {
        var message = "Did not save the new data of {} with UUID {} to {}, because there is stored data that this server did not read before the new data was made. The stored data stays, and is used again at the next login of the player or the next reload. Delete it first to replace it";
        if (first) {
            AtlantisLogger.warn(message, config.name(), uuid, place);
        } else {
            AtlantisLogger.debug(message, config.name(), uuid, place);
        }
    }
}
