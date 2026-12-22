package de.waterdu.atlantis.trident;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The thread pool that {@link AddonContext#executor(String, int)} gives to an addon. It starts its threads with the
 * first task. {@link #stop(long)} ends the tasks and the threads, and the next task starts new threads, so that an
 * addon that is set up once has a working pool in each world of a single player session. After {@link #shutdown()} it
 * takes no more tasks.
 * <p>
 * It holds no reference to the {@link AddonContext}, so a static field that still holds the pool after an unload does
 * not keep the context alive.
 */
final class AddonExecutor extends AbstractExecutorService {

    private final String name;
    private final int threads;
    private @Nullable ExecutorService service;
    private boolean closed;

    /**
     * Creates the pool without threads.
     *
     * @param name the prefix of the thread names
     * @param threads the number of threads, at least 1
     */
    AddonExecutor(String name, int threads) {
        this.name = name;
        this.threads = Math.max(1, threads);
    }

    /**
     * Runs the task on a thread of the pool. A task that a stop ended cannot add more tasks, so that a task that
     * queues itself again does not continue in the next world.
     *
     * @param task the task
     * @throws RejectedExecutionException if the pool is shut down, or a task that a stop ended makes the call
     */
    @Override
    public synchronized void execute(Runnable task) {
        if (this.closed) {
            throw new RejectedExecutionException("The thread pool " + this.name + " is shut down");
        }

        if (Thread.currentThread() instanceof Worker worker && worker.isStopped(this)) {
            throw new RejectedExecutionException("The thread pool " + this.name + " was stopped while this task ran");
        }

        if (this.service == null || this.service.isShutdown()) {
            this.service = this.start();
        }

        this.service.execute(task);
    }

    /**
     * Ends the tasks: the tasks that the pool has get some time to finish, then their threads are interrupted. The next
     * task starts new threads, unless the pool is shut down.
     *
     * @param timeoutMillis the milliseconds that the tasks get
     * @return {@code true} if the tasks finished in time, or there were none
     */
    boolean stop(long timeoutMillis) {
        ExecutorService stopping;
        synchronized (this) {
            stopping = this.service;
            if (stopping == null) {
                return true;
            }

            stopping.shutdown();
        }

        try {
            if (stopping.awaitTermination(timeoutMillis, TimeUnit.MILLISECONDS)) {
                return true;
            }

            stopping.shutdownNow();
            return false;
        } catch (InterruptedException e) {
            stopping.shutdownNow();
            Thread.currentThread().interrupt();
            return true;
        }
    }

    /**
     * Takes no more tasks. The tasks that the pool has still run.
     */
    @Override
    public synchronized void shutdown() {
        this.closed = true;
        if (this.service != null) {
            this.service.shutdown();
        }
    }

    /**
     * Takes no more tasks, and interrupts the running tasks.
     *
     * @return the tasks that did not start
     */
    @Override
    public synchronized List<Runnable> shutdownNow() {
        this.closed = true;
        return this.service == null ? List.of() : this.service.shutdownNow();
    }

    /**
     * @return {@code true} after {@link #shutdown()}, or after the teardown of the addon. A stop of the server does not
     *     shut the pool down.
     */
    @Override
    public synchronized boolean isShutdown() {
        return this.closed;
    }

    /**
     * @return {@code true} if the pool is shut down and its tasks finished
     */
    @Override
    public synchronized boolean isTerminated() {
        return this.closed && (this.service == null || this.service.isTerminated());
    }

    /**
     * Waits until the tasks finished after a shutdown.
     *
     * @param timeout how long to wait
     * @param unit the unit of the timeout
     * @return {@code true} if the pool is terminated
     * @throws InterruptedException if the thread is interrupted while it waits
     */
    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        ExecutorService current;
        synchronized (this) {
            current = this.service;
        }

        if (current != null) {
            current.awaitTermination(timeout, unit);
        }

        return this.isTerminated();
    }

    /**
     * Starts a pool of daemon threads named {@code <name>-<n>}.
     *
     * @return the pool
     */
    private ExecutorService start() {
        var count = new AtomicInteger();
        var started = new ExecutorService[1];
        started[0] = Executors.newFixedThreadPool(this.threads, task -> new Worker(this, started[0], task, this.name + "-" + count.incrementAndGet()));
        return started[0];
    }

    /**
     * A thread of a pool. It knows the pool that started it.
     */
    private static final class Worker extends Thread {

        private final AddonExecutor owner;
        private final ExecutorService service;

        /**
         * Creates a daemon thread.
         *
         * @param owner the pool of the addon
         * @param service the pool that started the thread
         * @param task the task of the thread
         * @param name the name of the thread
         */
        private Worker(AddonExecutor owner, ExecutorService service, Runnable task, String name) {
            super(task, name);
            this.owner = owner;
            this.service = service;
            this.setDaemon(true);
        }

        /**
         * @param executor a pool of an addon
         * @return {@code true} if this thread belongs to that pool and was stopped
         */
        private boolean isStopped(AddonExecutor executor) {
            return this.owner == executor && this.service.isShutdown();
        }
    }
}
