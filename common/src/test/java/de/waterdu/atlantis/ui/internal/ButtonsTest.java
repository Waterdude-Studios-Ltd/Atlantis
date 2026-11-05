package de.waterdu.atlantis.ui.internal;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.PageOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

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
     * Checks that {@link Buttons#persist} copies the update tasks of a button to the button in the same place.
     */
    @Test
    void persistCopiesTheUpdateTasksOfTheButtonInTheSamePlace() {
        var previous = new Buttons(PageOptions.defaults(), 27, 1, null);
        var withTask = Button.builder().index(5).updateTask((button, tick, self) -> {}).build();
        var task = withTask.updateTasks().getFirst();
        previous.setButton(5, withTask);
        var next = new Buttons(PageOptions.defaults(), 27, 1, null);
        next.setButton(5, Button.builder().index(5).build());

        next.persist(previous);

        assertThat(next.button(5).updateTasks()).containsExactly(task);
        assertThat(next.button(4).updateTasks()).isEmpty();
    }
}
