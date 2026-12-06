package de.waterdu.atlantis.file;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Holds tasks that wait until the configs of a mod are ready, and runs them in the order that they were added. One
 * repeating check on {@link Atlantis#THREAD_POOL} runs the waiting tasks when the configs are ready. A task that throws
 * is logged and does not stop the other tasks or later checks.
 *
 * @param <A> the type of the value that each task receives
 */
final class PendingTasks<A> {

    private final List<Consumer<A>> tasks = new ArrayList<>();
    private boolean scheduled;

    /**
     * Runs the task now if the configs are ready. If not, adds it to the waiting tasks, and starts the check if it
     * does not run yet.
     *
     * @param ready tells if the configs are ready
     * @param value gives the value for the tasks, once for each run of the waiting tasks
     * @param task the task to run
     * @param owner the name of the config or mod, for the error message
     */
    void submit(BooleanSupplier ready, Supplier<A> value, Consumer<A> task, String owner) {
        if (ready.getAsBoolean()) {
            task.accept(value.get());
            return;
        }

        synchronized (this) {
            this.tasks.add(task);

            if (this.scheduled) {
                return;
            }

            this.scheduled = true;
        }

        Atlantis.THREAD_POOL.repeatUntilComplete(() -> {
            if (!ready.getAsBoolean()) {
                return false;
            }

            List<Consumer<A>> due;
            synchronized (this) {
                due = new ArrayList<>(this.tasks);
                this.tasks.clear();
                this.scheduled = false;
            }

            var argument = value.get();
            for (var waiting : due) {
                try {
                    waiting.accept(argument);
                } catch (Throwable e) {
                    AtlantisLogger.error("A scheduled task of {} failed: {}", owner, e.toString());
                    AtlantisLogger.debugBuilder().withThrowable(e).log();
                }
            }

            return true;
        }, Settings.get().getScheduledTaskDelay());
    }

    /**
     * Removes the waiting tasks.
     */
    synchronized void clear() {
        this.tasks.clear();
    }
}
