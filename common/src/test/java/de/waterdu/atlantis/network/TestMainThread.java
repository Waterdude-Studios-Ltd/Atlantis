package de.waterdu.atlantis.network;

import net.minecraft.util.thread.ReentrantBlockableEventLoop;

/**
 * A main thread like that of the client: a task that a task gives it runs after the tasks that already wait. The thread
 * that creates it is the main thread, and it runs the tasks only in {@link #runTasks()}.
 */
public final class TestMainThread extends ReentrantBlockableEventLoop<Runnable> {

    private final Thread thread = Thread.currentThread();

    /**
     * Makes the current thread the main thread.
     */
    public TestMainThread() {
        super("Test main thread");
    }

    /**
     * Runs the tasks that wait, and those that they add.
     */
    public void runTasks() {
        this.runAllTasks();
    }

    /**
     * @param task a task
     * @return the task
     */
    @Override
    protected Runnable wrapRunnable(Runnable task) {
        return task;
    }

    /**
     * @param task a task that waits
     * @return {@code true}
     */
    @Override
    protected boolean shouldRun(Runnable task) {
        return true;
    }

    /**
     * @return the thread that created this main thread
     */
    @Override
    protected Thread getRunningThread() {
        return this.thread;
    }
}
