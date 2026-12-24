package de.waterdu.atlantis.trident;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.mod.Mods;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Holds the registrations of one generation of a loaded addon as undo actions, and runs them in reverse order when the
 * addon is torn down. Registries record an undo action for each registration that an addon makes, with
 * {@link #recordForCaller(Runnable)}. Addons can add their own actions with {@link #onTeardown(Runnable)}, and can
 * use {@link #scheduler()}, {@link #serverExecutor()}, {@link #executor(String, int)} and
 * {@link #thread(String, Runnable)} for work that must stop on teardown.
 */
public final class AddonContext {

    private static final long THREAD_JOIN_MILLIS = 5000L;
    private static final Map<String, AddonContext> CONTEXTS = new ConcurrentHashMap<>();

    private final String addonId;
    private final List<Runnable> undo = new ArrayList<>();
    private final List<Runnable> contentUndo = new ArrayList<>();
    private final Set<Runnable> ownActions = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    private final List<Future<?>> futures = new ArrayList<>();
    private final List<Thread> threads = new ArrayList<>();
    private final Set<AddonExecutor> executors = Collections.newSetFromMap(new WeakHashMap<>());
    private final Scheduler scheduler = new Scheduler();
    private volatile boolean live = true;

    /**
     * Creates a live context with no undo actions.
     *
     * @param addonId the ID of the addon
     */
    private AddonContext(String addonId) {
        this.addonId = addonId;
    }

    /**
     * Gets the live context of the addon, and creates it if it does not exist.
     *
     * @param addonId the ID of the addon
     * @return the live context of the addon
     */
    public static AddonContext of(String addonId) {
        return CONTEXTS.computeIfAbsent(addonId, AddonContext::new);
    }

    /**
     * @param addonId the ID of the addon
     * @return the live context of the addon, or {@code null} if the addon has none
     */
    public static @Nullable AddonContext find(String addonId) {
        return CONTEXTS.get(addonId);
    }

    /**
     * Removes the live context of the addon, so that the next {@link #of(String)} creates a new one. It does not tear
     * the context down.
     *
     * @param addonId the ID of the addon
     * @return the removed context, or {@code null} if the addon had none
     */
    public static @Nullable AddonContext detach(String addonId) {
        return CONTEXTS.remove(addonId);
    }

    /**
     * Removes all contexts without tearing them down. Use only in tests.
     */
    @VisibleForTesting
    public static void clearForTesting() {
        CONTEXTS.clear();
    }

    /**
     * Records the undo action in the context of the calling addon. It does nothing if no addon makes the call.
     *
     * @param undo the action that undoes the registration
     * @return the ID of the calling addon, or {@code null} if no addon makes the call
     */
    public static @Nullable String recordForCaller(Runnable undo) {
        var owner = AddonOwnership.callerAddon();
        if (owner != null) {
            AddonContext.of(owner).record(undo);
        }

        return owner;
    }

    /**
     * Records the undo action in the context of the addon that owns the class. It does nothing if no addon owns the
     * class. Use it for caches keyed by a class, so that a teardown removes the classes of the addon.
     *
     * @param clazz the class whose owner gets the undo action
     * @param undo the action that undoes the registration
     * @return the ID of the owning addon, or {@code null} if no addon owns the class
     */
    public static @Nullable String recordForOwnerOf(Class<?> clazz, Runnable undo) {
        var owner = AddonOwnership.ownerOf(clazz);
        if (owner != null) {
            AddonContext.of(owner).record(undo);
        }

        return owner;
    }

    /**
     * @return the ID of the addon
     */
    public String addonId() {
        return this.addonId;
    }

    /**
     * @return {@code true} until the context is torn down
     */
    public boolean isLive() {
        return this.live;
    }

    /**
     * @return the number of recorded undo actions
     */
    public synchronized int size() {
        return this.undo.size() + this.contentUndo.size();
    }

    /**
     * Records the undo action of a registration. If the context is already torn down, it runs the action at once.
     *
     * @param undo the action that undoes the registration
     */
    public void record(Runnable undo) {
        synchronized (this) {
            if (this.live) {
                this.undo.add(undo);
                return;
            }
        }

        this.runSafely(undo);
    }

    /**
     * Forgets an undo action whose registration has ended, so that the context does not keep it until the teardown. The
     * action is compared by identity.
     *
     * @param undo the action that was recorded
     * @return {@code true} if the context had the action
     */
    public synchronized boolean forget(Runnable undo) {
        return this.undo.removeIf(action -> action == undo);
    }

    /**
     * Records the undo action of a registration that adds content to the registries of the game, such as a listener of
     * registry injection. A world can hold that content, so a setup that fails does not undo it (see
     * {@link #takeContent()}).
     *
     * @param undo the action that undoes the registration
     */
    public void recordContent(Runnable undo) {
        synchronized (this) {
            if (this.live) {
                this.contentUndo.add(undo);
                return;
            }
        }

        this.runSafely(undo);
    }

    /**
     * @return {@code true} if a registration of {@link #recordContent(Runnable)} is not undone
     */
    public synchronized boolean hasContent() {
        return !this.contentUndo.isEmpty();
    }

    /**
     * Undoes the registrations of {@link #recordContent(Runnable)}, in reverse order.
     */
    @ApiStatus.Internal
    public void undoContent() {
        this.undo(this.takeContent());
    }

    /**
     * Runs undo actions in reverse order. It logs and skips actions that throw.
     *
     * @param actions the actions, in the order of recording
     */
    @ApiStatus.Internal
    public void undo(List<Runnable> actions) {
        actions.reversed().forEach(this::runSafely);
    }

    /**
     * Tears the context down for an addon that is off, but keeps what {@code AddonReloader.turnOff} says: the content,
     * and, if content needs the addon, the actions of {@link #onTeardown(Runnable)}. A new context of the addon gets
     * them, so that the next teardown finds them.
     *
     * @param needed {@code true} if content needs the addon
     */
    @ApiStatus.Internal
    public void turnOff(boolean needed) {
        var content = this.takeContent();
        var own = new ArrayList<Runnable>();
        if (needed) {
            synchronized (this) {
                this.undo.stream().filter(this.ownActions::contains).forEach(own::add);
                this.undo.removeIf(this.ownActions::contains);
            }
        }

        this.teardown();

        if (!content.isEmpty() || !own.isEmpty()) {
            var next = AddonContext.of(this.addonId);
            own.forEach(next::onTeardown);
            content.forEach(next::recordContent);
        }
    }

    /**
     * Takes the undo actions of {@link #recordContent(Runnable)}, so that a teardown does not run them.
     *
     * @return the undo actions, in the order of recording
     */
    @ApiStatus.Internal
    public synchronized List<Runnable> takeContent() {
        var content = List.copyOf(this.contentUndo);
        this.contentUndo.clear();
        return content;
    }

    /**
     * Records an action to run on teardown.
     *
     * @param action the action
     */
    public void onTeardown(Runnable action) {
        this.ownActions.add(action);
        this.record(action);
    }

    /**
     * @return a scheduler over {@link Atlantis#THREAD_POOL} whose tasks are cancelled on teardown
     */
    public Scheduler scheduler() {
        return this.scheduler;
    }

    /**
     * @return an executor that runs tasks on the server thread. It drops a task if the context is torn down before
     *     the task runs.
     */
    public Executor serverExecutor() {
        return task -> {
            var server = Mods.modLoader().server();
            if (server == null || !this.live) {
                return;
            }

            server.execute(() -> {
                if (this.live) {
                    task.run();
                }
            });
        };
    }

    /**
     * Creates a thread pool that the addon owns. Its threads are daemon threads named {@code <name>-<n>}, which start
     * with the first task. When a server stopped (after {@code SERVER_STOPPED}), the tasks of the pool get up to five
     * seconds to finish, and then are interrupted. The pool itself stays usable: in single player, the next task, also
     * one in the next world, starts new threads. Only a task that the stop ended cannot add more tasks. On teardown the
     * tasks end in the same way, and then the pool takes no more tasks. Create it in the {@code @Addon.Setup}, not in a
     * static initializer, so that each setup of the addon gets a new pool.
     *
     * @param name the prefix of the thread names
     * @param threads the number of threads, at least 1
     * @return the thread pool
     * @throws IllegalStateException if the context is torn down
     */
    public ExecutorService executor(String name, int threads) {
        var executor = new AddonExecutor(name, threads);
        synchronized (this) {
            if (!this.live) {
                throw new IllegalStateException("Addon " + this.addonId + " is torn down");
            }

            this.executors.add(executor);
        }

        return executor;
    }

    /**
     * Ends the tasks of the thread pools of every addon. The other teardown actions do not run. On a client the pools
     * stay usable for the next world. On a dedicated server, whose process ends now, they take no more tasks. Atlantis
     * calls it when the server stopped.
     */
    public static void stopExecutors() {
        var close = Mods.modLoader().isDedicatedServer();
        for (var context : CONTEXTS.values()) {
            List<AddonExecutor> executors;
            synchronized (context) {
                executors = new ArrayList<>(context.executors);
            }

            if (close) {
                executors.forEach(AddonExecutor::shutdown);
            }

            executors.forEach(context::stop);
        }
    }

    /**
     * Ends the tasks of the thread pool: they get {@link #THREAD_JOIN_MILLIS} to finish, and then are interrupted.
     *
     * @param executor the thread pool
     */
    private void stop(AddonExecutor executor) {
        if (!executor.stop(THREAD_JOIN_MILLIS)) {
            TridentLogger.warn("A thread pool of addon {} did not finish its tasks after {} ms, so it is interrupted", this.addonId, THREAD_JOIN_MILLIS);
        }
    }

    /**
     * Creates and starts a daemon thread that is interrupted and joined on teardown.
     *
     * @param name the name of the thread
     * @param task the task of the thread
     * @return the started thread
     */
    public Thread thread(String name, Runnable task) {
        var thread = new Thread(task, name);
        thread.setDaemon(true);

        synchronized (this) {
            if (!this.live) {
                throw new IllegalStateException("Addon " + this.addonId + " is torn down");
            }

            this.threads.add(thread);
        }

        thread.start();
        return thread;
    }

    /**
     * Tears the context down. It cancels the scheduled tasks, interrupts and joins the threads, then runs the undo
     * actions in reverse order. It logs and skips actions that throw. Only the first call has an effect.
     *
     * @return the number of undo actions that failed
     */
    public int teardown() {
        List<Runnable> actions;
        List<Future<?>> pending;
        List<Thread> running;
        List<AddonExecutor> pools;
        synchronized (this) {
            if (!this.live) {
                return 0;
            }

            this.live = false;
            actions = new ArrayList<>(this.undo);
            actions.addAll(this.contentUndo);
            pending = new ArrayList<>(this.futures);
            running = new ArrayList<>(this.threads);
            pools = new ArrayList<>(this.executors);
            this.undo.clear();
            this.contentUndo.clear();
            this.futures.clear();
            this.threads.clear();
            this.executors.clear();
        }

        pending.forEach(future -> future.cancel(true));
        pools.forEach(AddonExecutor::shutdown);
        pools.forEach(this::stop);
        running.forEach(Thread::interrupt);

        for (var thread : running) {
            try {
                thread.join(THREAD_JOIN_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }

            if (thread.isAlive()) {
                TridentLogger.warn("Thread {} of addon {} did not stop after {} ms", thread.getName(), this.addonId, THREAD_JOIN_MILLIS);
            }
        }

        var failures = 0;
        for (var i = actions.size() - 1; i >= 0; i--) {
            if (!this.runSafely(actions.get(i))) {
                failures++;
            }
        }

        return failures;
    }

    /**
     * Runs the action and logs what it throws.
     *
     * @param action the action
     * @return {@code true} if the action did not throw
     */
    private boolean runSafely(Runnable action) {
        try {
            action.run();
            return true;
        } catch (RuntimeException | LinkageError e) {
            TridentLogger.error("A teardown action of addon " + this.addonId + " failed", e);
            return false;
        }
    }

    /**
     * Tracks the future so that teardown cancels it.
     *
     * @param future the future
     * @param <F> the type of the future
     * @return the same future
     */
    private <F extends Future<?>> F track(F future) {
        synchronized (this) {
            if (this.live) {
                this.futures.removeIf(Future::isDone);
                this.futures.add(future);
                return future;
            }
        }

        future.cancel(true);
        return future;
    }

    /**
     * Schedules tasks on {@link Atlantis#THREAD_POOL} and cancels them when the context is torn down.
     */
    public final class Scheduler {

        /**
         * Creates the scheduler of the outer context.
         */
        private Scheduler() {}

        /**
         * Runs the task as soon as possible.
         *
         * @param task the task
         * @return the future of the task
         */
        public ScheduledFuture<?> submit(Runnable task) {
            return AddonContext.this.track(Atlantis.THREAD_POOL.submit(task));
        }

        /**
         * Runs the task after the delay.
         *
         * @param task the task
         * @param delay the delay
         * @param unit the unit of the delay
         * @return the future of the task
         */
        public ScheduledFuture<?> schedule(Runnable task, long delay, TimeUnit unit) {
            return AddonContext.this.track(Atlantis.THREAD_POOL.schedule(task, delay, unit));
        }

        /**
         * Runs the task after the delay, then again after each period.
         *
         * @param task the task
         * @param delay the delay before the first run
         * @param period the time between runs
         * @param unit the unit of the delay and the period
         * @return the future of the task
         */
        public ScheduledFuture<?> scheduleAtFixedRate(Runnable task, long delay, long period, TimeUnit unit) {
            return AddonContext.this.track(Atlantis.THREAD_POOL.scheduleAtFixedRate(task, delay, period, unit));
        }
    }
}
