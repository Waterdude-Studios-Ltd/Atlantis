package de.waterdu.atlantis.file.storage;

import com.google.common.base.Throwables;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.datatypes.Configuration;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Runs the {@link FullRead}s of one storage, one after the other. Each read collects the stored instances on
 * {@link Atlantis#THREAD_POOL}, then merges them into the memory with {@link StorageTasks#merge}. If it cannot collect
 * them, nothing in memory changes.
 */
final class FullReads {

    private final RowStates states;
    private final Object lock = new Object();
    private final List<FullRead<?>> waiting = new ArrayList<>();
    private CompletableFuture<?> last = CompletableFuture.completedFuture(null);

    /**
     * Creates the reads of a storage.
     *
     * @param states what the storage knows about its instances
     */
    FullReads(RowStates states) {
        this.states = states;
    }

    /**
     * Starts a read when the one before it ends. It takes the lock of the config, so that no other read merges between the
     * creation of this one and the moment when the others know it.
     *
     * @param config the config to read
     * @param replaces replaces the instances in memory. If not set, only those without one are loaded.
     * @param timeout how long the merge waits for the server thread, in milliseconds
     * @param source reads the stored instances
     * @param <T> the configuration type
     * @return a future of {@code true} if every stored instance was read
     */
    <T extends Configuration> CompletableFuture<Boolean> start(Config<T> config, boolean replaces, long timeout, Source<T> source) {
        return config.whileLocked(() -> {
            var read = new FullRead<>(config, replaces);
            var result = new CompletableFuture<Boolean>();
            CompletableFuture<?> previous;
            synchronized (this.lock) {
                previous = this.last;
                this.last = result;
                this.waiting.add(read);
            }

            previous.whenComplete((done, err) -> {
                synchronized (this.lock) {
                    this.waiting.remove(read);
                }

                this.states.startFullRead();
                Atlantis.THREAD_POOL.submit(() -> this.run(config, read, timeout, source, result));
            });

            return result;
        });
    }

    /**
     * Collects the stored instances and merges them.
     *
     * @param config the config to read
     * @param read receives the instances
     * @param timeout how long the merge waits for the server thread, in milliseconds
     * @param source reads the stored instances
     * @param result completes with the result of the read
     * @param <T> the configuration type
     */
    private <T extends Configuration> void run(Config<T> config, FullRead<T> read, long timeout, Source<T> source, CompletableFuture<Boolean> result) {
        try {
            source.collect(read);
        } catch (Throwable e) {
            this.fail(config, source, e, result);
            return;
        }

        StorageTasks.merge(read.canReplace(), timeout, "read " + config.name(), () -> {
            FullRead.Result<T> merged;
            try {
                merged = read.merge(this.states, () -> this.waiting(config), source::refuse);
            } catch (Throwable e) {
                this.fail(config, source, e, result);
                return;
            }

            Atlantis.THREAD_POOL.submit(StorageTasks.guarded(result, false, "finish the read of " + config.name(), () -> FullReads.finish(config, source, merged, result)));
        });
    }

    /**
     * Gets the reads that did not start yet. A storage has one config, so they have its type.
     *
     * @param config the config of the reads
     * @param <T> the configuration type
     * @return a copy of the reads
     */
    @SuppressWarnings("unchecked")
    private <T extends Configuration> List<FullRead<T>> waiting(Config<T> config) {
        synchronized (this.lock) {
            var reads = new ArrayList<FullRead<T>>();
            this.waiting.forEach(read -> reads.add((FullRead<T>) read));
            return reads;
        }
    }

    /**
     * Ends a read that failed before it changed the memory.
     *
     * @param config the config of the read
     * @param source records the failure
     * @param error the error
     * @param result completes with {@code false}
     */
    private void fail(Config<?> config, Source<?> source, Throwable error, CompletableFuture<Boolean> result) {
        var message = StorageTasks.messageOf(error);
        AtlantisLogger.error("Failed to read all data of {}, so the data in memory stays as it is: {}", config.name(), message);
        AtlantisLogger.debugBuilder().withThrowable(error).log();
        this.states.failFullRead();
        StorageTasks.guarded(result, false, "record a failed read of " + config.name(), () -> source.fail(message)).run();
        result.complete(false);
        StorageTasks.rethrowFatal(error);
    }

    /**
     * Records what a read did, reads the instances again that this server changed during it, and adds the names of the
     * loaded players to the name cache. This can take long, so it runs on the thread pool.
     *
     * @param config the config of the read
     * @param source records the failures
     * @param merged what the read did
     * @param result completes with {@code true} if every instance was read
     * @param <T> the configuration type
     */
    private static <T extends Configuration> void finish(Config<T> config, Source<T> source, FullRead.Result<T> merged, CompletableFuture<Boolean> result) {
        merged.replaced().forEach(uuid -> StorageTasks.logReplaced(config, uuid));
        var broken = source.finish(merged);
        var again = new ArrayList<CompletableFuture<T>>();
        if (!config.isPlayerData()) {
            merged.readAgain().forEach(uuid -> again.add(source.readAgain(uuid)));
        }

        config.cacheNames(merged.loaded());

        CompletableFuture.allOf(again.toArray(CompletableFuture[]::new)).whenComplete((done, err) -> {
            var failed = broken + again.stream().filter(CompletableFuture::isCompletedExceptionally).count();
            if (failed > 0) {
                AtlantisLogger.error("Read {} without {} instances that failed to read", config.name(), failed);
            } else {
                AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Successfully read {}", config.name());
            }

            result.complete(failed == 0);
        });
    }

    /**
     * Reads the stored instances for a full read. Every method runs on {@link Atlantis#THREAD_POOL}, except {@link #fail}
     * and {@link #refuse}, which can run on the server thread.
     *
     * @param <T> the configuration type
     */
    interface Source<T extends Configuration> {

        /**
         * Adds each stored instance to the read.
         *
         * @param read the read
         * @throws Exception if the stored instances cannot be read, so that the read must change nothing
         */
        void collect(FullRead<T> read) throws Exception;

        /**
         * Handles an instance whose put listener threw. The default throws again, so that the read changes nothing.
         *
         * @param data the instance
         * @param error the error of the listener
         * @return the broken row to use in place of the instance
         */
        default FullRead.BrokenRow refuse(T data, Throwable error) {
            Throwables.throwIfUnchecked(error);
            throw new IllegalStateException(error);
        }

        /**
         * Records that {@link #collect} or the merge failed.
         *
         * @param message the error
         */
        void fail(String message);

        /**
         * Records the instances that did not read, after the merge.
         *
         * @param merged what the read did
         * @return the number of these instances
         */
        int finish(FullRead.Result<T> merged);

        /**
         * Reads one instance that this server changed during the read, and puts it in memory.
         *
         * @param uuid the UUID of the instance
         * @return a future of the instance, or of {@code null} if there is none
         */
        CompletableFuture<T> readAgain(UUID uuid);
    }
}
