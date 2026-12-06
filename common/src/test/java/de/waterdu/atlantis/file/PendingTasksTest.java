package de.waterdu.atlantis.file;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static de.waterdu.atlantis.file.ConfigTestSupport.awaitUntil;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link PendingTasks}, which runs the tasks of a config or mod when its configs are ready.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class PendingTasksTest {

    /**
     * Checks that a task runs at once when the configs are ready.
     */
    @Test
    void aTaskRunsAtOnceWhenReady() {
        var tasks = new PendingTasks<String>();
        var received = new CopyOnWriteArrayList<String>();

        tasks.submit(() -> true, () -> "value", received::add, "test");

        assertThat(received).containsExactly("value");
    }

    /**
     * Checks that waiting tasks run in order when the configs become ready, and that a task that throws does not stop
     * the tasks after it.
     */
    @Test
    void aThrowingTaskDoesNotStopTheOthers() {
        var tasks = new PendingTasks<String>();
        var ready = new AtomicBoolean();
        var received = new CopyOnWriteArrayList<String>();

        tasks.submit(ready::get, () -> "value", value -> received.add("first"), "test");
        tasks.submit(ready::get, () -> "value", value -> {
            throw new IllegalStateException("broken");
        }, "test");
        tasks.submit(ready::get, () -> "value", value -> received.add("third"), "test");
        ready.set(true);

        awaitUntil("the waiting tasks run", () -> received.size() == 2);
        assertThat(received).containsExactly("first", "third");
    }

    /**
     * Checks that tasks that wait after an earlier batch ran start a new check and also run.
     */
    @Test
    void tasksAddedAfterARunStillRun() {
        var tasks = new PendingTasks<String>();
        var ready = new AtomicBoolean();
        var received = new CopyOnWriteArrayList<String>();
        tasks.submit(ready::get, () -> "value", value -> received.add("first"), "test");
        ready.set(true);
        awaitUntil("the first task runs", () -> received.size() == 1);

        ready.set(false);
        tasks.submit(ready::get, () -> "value", value -> received.add("second"), "test");
        ready.set(true);

        awaitUntil("the second task runs", () -> received.size() == 2);
        assertThat(received).isEqualTo(List.of("first", "second"));
    }
}
