package de.waterdu.atlantis.file;

import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/**
 * Tracks the loads of the configs of one mod: the reads that start when the configs register, and each reload. Each
 * load completes on its own, when its reads are done.
 */
final class ConfigLoads {

    private final Executor completer;
    private CompletableFuture<Boolean> current = new CompletableFuture<>();
    private boolean started;
    private int inProgress;

    /**
     * Creates the tracker. Before the first load starts, {@link #current()} gives a future that completes with the
     * first load.
     *
     * @param completer runs the completion of each load future, for example on the server thread
     */
    ConfigLoads(Executor completer) {
        this.completer = completer;
    }

    /**
     * Starts a load.
     *
     * @param reads the reads of the load
     * @param successful checked after the reads: gives {@code false} if a read failed
     * @return a future that completes through the completer after the reads, with {@code true} if no read threw and
     *     {@code successful} gives {@code true}
     */
    synchronized CompletableFuture<Boolean> begin(Collection<? extends CompletableFuture<?>> reads, BooleanSupplier successful) {
        var waiting = this.started ? null : this.current;
        var next = new CompletableFuture<Boolean>();
        this.started = true;
        this.current = next;
        this.inProgress++;
        CompletableFuture.allOf(reads.toArray(CompletableFuture[]::new)).whenComplete((unused, error) -> {
            var success = error == null && successful.getAsBoolean();
            this.completer.execute(() -> {
                synchronized (this) {
                    this.inProgress--;
                }

                next.complete(success);

                if (waiting != null) {
                    waiting.complete(success);
                }
            });
        });
        return next;
    }

    /**
     * @return the future of the newest load. Before the first load starts, a future that completes with the first load.
     */
    synchronized CompletableFuture<Boolean> current() {
        return this.current;
    }

    /**
     * @return {@code true} before the first load starts, and while a load is in progress
     */
    synchronized boolean isLoading() {
        return !this.started || this.inProgress > 0;
    }
}
