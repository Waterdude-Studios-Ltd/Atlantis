package de.waterdu.atlantis.ui.api.button;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link ConfirmedButtons} without a server.
 */
class ConfirmedButtonsTest {

    private final List<String> runs = new ArrayList<>();
    private PlayerReference player;
    private Button first;
    private Button second;

    /**
     * Starts each test with the mod loader of the test kit and two buttons that look the same.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
        this.player = AddonTesting.player();
        this.first = this.shiftButton("first");
        this.second = this.shiftButton("second");
    }

    /**
     * Removes the mod loader of the test kit.
     */
    @AfterEach
    void reset() {
        Mods.resetForTesting();
    }

    /**
     * Checks that a shift double click runs the action once: the first press runs it, and the second press and the shift
     * clicks of the release, on the same button and on another one, do not.
     */
    @Test
    void aShiftDoubleClickRunsOnce() {
        this.click(this.first, 0, Click.Rate.SINGLE);
        this.click(this.first, 200, Click.Rate.DOUBLE);
        this.click(this.first, 280, Click.Rate.SINGLE);
        this.click(this.second, 280, Click.Rate.SINGLE);

        assertThat(this.runs).containsExactly("first");
    }

    /**
     * Checks that the clicks of the release do not run another button if the lock dropped the second press.
     */
    @Test
    void theReleaseRunsNoOtherButton() {
        this.click(this.first, 0, Click.Rate.SINGLE);
        this.click(this.second, 200, Click.Rate.SINGLE);

        assertThat(this.runs).containsExactly("first");
    }

    /**
     * Checks that a shift click after a pause runs, and that another player does not wait for the pause.
     */
    @Test
    void aShiftClickAfterAPauseRuns() {
        this.click(this.first, 0, Click.Rate.SINGLE);
        this.click(this.second, 400, Click.Rate.SINGLE);
        this.player = AddonTesting.player();
        this.click(this.first, 410, Click.Rate.SINGLE);

        assertThat(this.runs).containsExactly("first", "second", "first");
    }

    /**
     * Checks that a click of another player long after does not forget the shift click of a player, and that
     * {@link AtlantisUI#onPlayerLogout} does.
     */
    @Test
    void onlyALogoutForgetsAShiftClick() {
        var leaving = this.player;
        this.click(this.first, 0, Click.Rate.SINGLE);
        this.player = AddonTesting.player();
        this.click(this.first, 100_000, Click.Rate.SINGLE);
        this.player = leaving;
        this.click(this.second, 200, Click.Rate.SINGLE);

        assertThat(this.runs).containsExactly("first", "first");

        var entity = mock(ServerPlayer.class);
        when(entity.getUUID()).thenReturn(leaving.uuid());
        AtlantisUI.onPlayerLogout(entity);
        this.click(this.second, 200, Click.Rate.SINGLE);

        assertThat(this.runs).containsExactly("first", "first", "second");
    }

    /**
     * Checks that two clicks of the test kit confirm a button, and that two shift clicks run a shift button twice.
     */
    @Test
    void clicksOfTheTestKitArePausesApart() {
        var button = ConfirmedButtons.confirmed(Button.builder().name("Delete").item(Items.BARRIER).index(0), "twice", "again", click -> this.runs.add("confirmed")).build();
        var page = new Page() {};
        AddonTesting.click(page, this.player, button);

        assertThat(this.runs).isEmpty();

        AddonTesting.click(page, this.player, button);
        AddonTesting.click(page, this.player, this.first, Click.Button.LEFT, Click.Style.SHIFT);
        AddonTesting.click(page, this.player, this.first, Click.Button.LEFT, Click.Style.SHIFT);

        assertThat(this.runs).containsExactly("confirmed", "first", "first");
    }

    /**
     * Makes a button that needs a shift click.
     *
     * @param name what the action records
     * @return the button
     */
    private Button shiftButton(String name) {
        return ConfirmedButtons.shiftConfirmed(Button.builder().name("Remove").item(Items.PAPER).index(0), "shift", click -> this.runs.add(name)).build();
    }

    /**
     * Gives a shift click to a button.
     *
     * @param button the button
     * @param time the time, in milliseconds
     * @param rate the rate
     */
    private void click(Button button, long time, Click.Rate rate) {
        var click = new Click(this.player, null, 0, 0, 0, Click.Button.LEFT, Click.Style.SHIFT, rate, time);
        button.onClickTasks().forEach(task -> task.perform(null, click));
    }
}
