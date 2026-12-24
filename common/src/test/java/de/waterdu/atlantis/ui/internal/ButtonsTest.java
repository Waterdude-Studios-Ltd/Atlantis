package de.waterdu.atlantis.ui.internal;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link Buttons} without a player.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class ButtonsTest {

    /**
     * Checks that a group count of 0 still makes the base group.
     */
    @Test
    void aGroupCountOfZeroStillMakesTheBaseGroup() {
        var buttons = new Buttons(PageOptions.defaults(), 27, 0, null);

        assertThat(buttons.baseGroup()).isNotNull();
    }

    /**
     * Checks that the given number of groups is made at the start.
     */
    @Test
    void theGivenNumberOfGroupsIsMade() {
        var buttons = new Buttons(PageOptions.defaults(), 27, 3, null);

        assertThat(buttons.groupCount()).isEqualTo(3);
    }

    /**
     * Checks that {@link Buttons#persist} copies the state of the update tasks of a button to the button in the same
     * place, keeps the tasks of the new button, and does so on every page.
     */
    @Test
    void persistCopiesTaskStatesOnEveryPage() {
        var previous = new Buttons(PageOptions.defaults(), 27, 1, null);
        var old = Button.builder().index(5).page(1).updateTask((button, tick, self) -> {}).build();
        old.updateTasks().getFirst().put(0, "counted");
        previous.setButton(5, 0, 1, old);
        var next = new Buttons(PageOptions.defaults(), 27, 1, null);
        var fresh = Button.builder().index(5).page(1).updateTask((button, tick, self) -> {}).build();
        var task = fresh.updateTasks().getFirst();
        next.setButton(5, 0, 1, fresh);

        next.persist(previous);

        assertThat(fresh.updateTasks()).containsExactly(task);
        assertThat(task.<String>getOrDefault(0, "none")).isEqualTo("counted");
    }

    /**
     * Checks that {@link Buttons#persist} keeps the current page within the pages of the new buttons.
     */
    @Test
    void persistClampsTheCurrentPage() {
        var previous = new Buttons(PageOptions.defaults(), 27, 1, null);
        previous.setButton(0, 0, 5, Button.builder().index(0).page(5).build());
        previous.group(0).setCurrentPage(5);
        var next = new Buttons(PageOptions.defaults(), 27, 1, null);
        next.setButton(0, 0, 1, Button.builder().index(0).page(1).build());

        next.persist(previous);

        assertThat(next.group(0).currentPageId()).isEqualTo(1);
    }

    /**
     * Checks that {@link Buttons#applyStartPages} sets the start page of each group, clamps it to the pages of the
     * group, and skips a group that does not exist.
     */
    @Test
    void applyStartPagesClampsToThePagesOfEachGroup() {
        var buttons = new Buttons(PageOptions.defaults(), 27, 3, null);
        buttons.setButton(0, 0, 2, Button.builder().index(0).page(2).build());
        buttons.setButton(0, 1, 1, Button.builder().index(0).page(1).group(1).build());
        var options = PageOptions.builder().startPage(1).startPage(1, 4).startPage(2, -3).startPage(7, 1).build();

        buttons.applyStartPages(options);

        assertThat(buttons.group(0).currentPageId()).isEqualTo(1);
        assertThat(buttons.group(1).currentPageId()).isEqualTo(1);
        assertThat(buttons.group(2).currentPageId()).isZero();
        assertThat(buttons.groupCount()).isEqualTo(3);
    }

    /**
     * Checks that a task can end itself while it runs, that a task added after the button was placed runs, and that a
     * task runs once for each tick, also when two viewers share it.
     */
    @Test
    void updateTasksRunOncePerTickAndCanEndThemselves() {
        var runs = new java.util.concurrent.atomic.AtomicInteger();
        var button = Button.builder().index(0).updateTask(1, 0, (b, tick, self) -> self.end(b)).build();
        var first = new Buttons(PageOptions.defaults(), 27, 1, null);
        var second = new Buttons(PageOptions.defaults(), 27, 1, null);
        first.setButton(0, button);
        second.setButton(0, button);
        button.addUpdateTask(new ButtonUpdateTaskProbe(runs));

        first.invokeUpdateTasks(1);
        second.invokeUpdateTasks(1);
        first.invokeUpdateTasks(2);

        assertThat(runs).hasValue(2);
        assertThat(button.updateTasks()).hasSize(1);
    }

    /**
     * Counts its runs.
     */
    private static final class ButtonUpdateTaskProbe extends de.waterdu.atlantis.ui.api.button.ButtonUpdateTask {

        /**
         * Creates a task that runs on each tick and counts its runs.
         *
         * @param runs the counter
         */
        private ButtonUpdateTaskProbe(java.util.concurrent.atomic.AtomicInteger runs) {
            super(1, 0, (button, tick, self) -> runs.incrementAndGet());
        }
    }

    /**
     * Checks that a button of group 1 at an inventory index shows instead of the copy of the player item that group
     * 0 has there.
     */
    @Test
    void anotherGroupsButtonShowsOverTheInventoryCopy() {
        var buttons = new Buttons(PageOptions.defaults(), 27, 2, null);
        var copy = Button.builder().index(30).page(-1).lowPriority().build();
        var group1 = Button.builder().index(30).group(1).build();
        buttons.setButton(30, 0, 0, copy);
        buttons.setButton(30, 1, 0, group1);

        assertThat(buttons.button(30)).isSameAs(group1);
    }

    /**
     * Checks that a button for all pages shows on a page that is made after a button of page 0 took its place, also in
     * the player inventory section.
     */
    @Test
    void aButtonForAllPagesIsOnLaterPages() {
        for (var index : new int[]{5, 30}) {
            var buttons = new Buttons(PageOptions.defaults(), 27, 1, null);
            var everywhere = Button.builder().index(index).page(-1).build();
            var first = Button.builder().index(index).page(0).build();
            buttons.setButton(index, 0, -1, everywhere);
            buttons.setButton(index, 0, 0, first);
            buttons.setButton(0, 0, 1, Button.builder().index(0).page(1).build());

            assertThat(buttons.button(index, 0, 0)).isSameAs(first);
            assertThat(buttons.button(index, 0, 1)).isSameAs(everywhere);
        }
    }

    /**
     * Checks that two threads that set the first buttons of a new page make the page once and lose no button.
     *
     * @throws Exception if a thread fails
     */
    @Test
    void twoThreadsMakeAPageOnce() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (var round = 0; round < 3000; round++) {
                var buttons = new Buttons(PageOptions.defaults(), 27, 1, null);
                var barrier = new CyclicBarrier(2);
                var left = Button.builder().index(0).page(1).build();
                var right = Button.builder().index(1).page(1).build();
                var tasks = List.of(left, right).stream().map(button -> pool.submit(() -> {
                    barrier.await();
                    buttons.setButton(button.index(), 0, 1, button);
                    return null;
                })).toList();
                for (var task : tasks) {
                    task.get();
                }

                assertThat(buttons.group(0).pageCount()).isEqualTo(2);
                assertThat(buttons.button(0, 0, 1)).isSameAs(left);
                assertThat(buttons.button(1, 0, 1)).isSameAs(right);
            }
        }
    }
}
