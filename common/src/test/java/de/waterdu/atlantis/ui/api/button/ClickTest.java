package de.waterdu.atlantis.ui.api.button;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.world.inventory.ClickType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link Click.Button} and {@link Click.Style}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class ClickTest {

    /**
     * Checks that each mouse button number maps to the correct button, and other numbers map to
     * {@link Click.Button#UNKNOWN}.
     *
     * @param mouseButton the mouse button number
     * @param expected the expected button
     */
    @ParameterizedTest
    @CsvSource({"0, LEFT", "1, RIGHT", "2, MIDDLE", "3, UNKNOWN", "-1, UNKNOWN", "40, UNKNOWN"})
    void buttonFromMouseButton(int mouseButton, Click.Button expected) {
        assertThat(Click.Button.get(mouseButton)).isEqualTo(expected);
    }

    /**
     * Checks that each button predicate is true only for its own button.
     */
    @Test
    void buttonPredicates() {
        assertThat(Click.Button.LEFT.isLeft()).isTrue();
        assertThat(Click.Button.RIGHT.isRight()).isTrue();
        assertThat(Click.Button.MIDDLE.isMiddle()).isTrue();
        assertThat(Click.Button.UNKNOWN.isUnknown()).isTrue();
        assertThat(Click.Button.LEFT.isRight()).isFalse();
        assertThat(Click.Button.RIGHT.isMiddle()).isFalse();
        assertThat(Click.Button.MIDDLE.isUnknown()).isFalse();
        assertThat(Click.Button.UNKNOWN.isLeft()).isFalse();
    }

    /**
     * Checks that {@link Click.Button#valuesAndNull()} holds every button in order, then {@code null}.
     */
    @Test
    void buttonValuesAndNullEndsWithNull() {
        assertThat(Click.Button.valuesAndNull()).containsExactly(Click.Button.LEFT, Click.Button.RIGHT, Click.Button.MIDDLE, Click.Button.UNKNOWN, null);
    }

    /**
     * Checks that each {@link ClickType} maps to the correct click style.
     *
     * @param type the vanilla click type
     * @param expected the expected style
     */
    @ParameterizedTest
    @CsvSource({
            "PICKUP, NORMAL",
            "CLONE, NORMAL",
            "QUICK_MOVE, SHIFT",
            "QUICK_CRAFT, DRAG",
            "SWAP, UNKNOWN",
            "THROW, THROW",
            "PICKUP_ALL, UNKNOWN",
    })
    void styleFromClickType(ClickType type, Click.Style expected) {
        assertThat(Click.Style.get(type)).isEqualTo(expected);
    }

    /**
     * Checks that {@link Click.Style#valuesAndNull()} holds every style in order, then {@code null}.
     */
    @Test
    void styleValuesAndNullEndsWithNull() {
        assertThat(Click.Style.valuesAndNull()).containsExactly(Click.Style.NORMAL, Click.Style.SHIFT, Click.Style.DRAG, Click.Style.UNKNOWN, Click.Style.THROW, null);
    }

    /**
     * Checks that the mouse button of a click is read for its click type, so hotbar keys and drop keys are not mouse
     * buttons, and a left drag is a left click.
     *
     * @param dragType the button number that vanilla sends
     * @param type the vanilla click type
     * @param expected the expected mouse button
     */
    @ParameterizedTest
    @CsvSource({
            "0, PICKUP, LEFT",
            "1, PICKUP, RIGHT",
            "1, QUICK_MOVE, RIGHT",
            "2, CLONE, MIDDLE",
            "1, SWAP, UNKNOWN",
            "2, SWAP, UNKNOWN",
            "0, THROW, UNKNOWN",
            "1, THROW, UNKNOWN",
            "0, PICKUP_ALL, LEFT",
            "1, QUICK_CRAFT, LEFT",
            "5, QUICK_CRAFT, RIGHT",
    })
    void buttonFromClickType(int dragType, ClickType type, Click.Button expected) {
        assertThat(Click.Button.get(dragType, type)).isEqualTo(expected);
    }

    /**
     * Checks that a quick second click on the same slot is a double click, and on another slot is a single click. The time
     * of the first click is a minute ahead, so that a slow machine cannot put the second one after the delay.
     */
    @Test
    void onlyAQuickSecondClickOnTheSameSlotIsADoubleClick() {
        var made = Click.make(null, null, 3, 0, 0, Click.Button.LEFT, Click.Style.NORMAL, null);
        var first = new Click(made, Click.Rate.SINGLE, made.time() + 60_000);

        var sameSlot = Click.make(null, null, 3, 0, 0, Click.Button.LEFT, Click.Style.NORMAL, first);
        var otherSlot = Click.make(null, null, 4, 0, 0, Click.Button.LEFT, Click.Style.NORMAL, first);

        assertThat(sameSlot.rate()).isEqualTo(Click.Rate.DOUBLE);
        assertThat(otherSlot.rate()).isEqualTo(Click.Rate.SINGLE);
    }
}
