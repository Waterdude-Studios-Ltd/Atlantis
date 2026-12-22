package de.waterdu.atlantis.gametest;

import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Waits for the tests that check that something does not happen, and clears up when a test ends. A GameTest server ticks as fast as it can, so some ticks
 * can be over before a task on the thread pool of Atlantis starts.
 */
public final class GameTestWaits {

    private static final long SETTLE_NANOS = TimeUnit.MILLISECONDS.toNanos(300);

    /**
     * Prevents instantiation.
     */
    private GameTestWaits() {}

    /**
     * Makes a condition for {@code thenWaitUntil} that gives the thread pool time to do what it must not do. A slow machine
     * can only make the wait too short to see a fault, never fail a correct run.
     *
     * @param helper the helper of the running test
     * @return the condition, which holds 300 milliseconds after its first check
     */
    public static Runnable settled(GameTestHelper helper) {
        var start = new AtomicReference<Long>();
        return () -> {
            start.compareAndSet(null, System.nanoTime());
            helper.assertTrue(System.nanoTime() - start.get() >= SETTLE_NANOS, "waiting for the thread pool");
        };
    }

    /**
     * Runs an action when the test ends, also when it fails or its time runs out. Use it for what must not stay for the
     * next tests, such as a latch that holds a thread of the pool.
     *
     * @param helper the helper of the running test
     * @param action the action, which can run after the test did the same itself
     */
    public static void atTheEnd(GameTestHelper helper, Runnable action) {
        try {
            var field = GameTestHelper.class.getDeclaredField("testInfo");
            field.setAccessible(true);
            ((GameTestInfo) field.get(helper)).addListener(new EndListener(action));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot listen to the end of the test", e);
        }
    }

    /**
     * Runs an action at the end of a test.
     *
     * @param action the action
     */
    private record EndListener(Runnable action) implements GameTestListener {

        /**
         * Does nothing.
         *
         * @param test the test
         */
        @Override
        public void testStructureLoaded(GameTestInfo test) {}

        /**
         * Runs the action.
         *
         * @param test the test that passed
         * @param runner the runner of the test
         */
        @Override
        public void testPassed(GameTestInfo test, GameTestRunner runner) {
            this.action.run();
        }

        /**
         * Runs the action.
         *
         * @param test the test that failed
         * @param runner the runner of the test
         */
        @Override
        public void testFailed(GameTestInfo test, GameTestRunner runner) {
            this.action.run();
        }

        /**
         * Does nothing.
         *
         * @param test the test that ended
         * @param rerun the next run of the test
         * @param runner the runner of the test
         */
        @Override
        public void testAddedForRerun(GameTestInfo test, GameTestInfo rerun, GameTestRunner runner) {}
    }
}
