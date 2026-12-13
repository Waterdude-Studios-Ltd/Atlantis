package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.testing.TineTesting;
import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.util.text.TextUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Builds kit pages with {@link TineTesting}, as the unit tests of a Tine do, and checks their buttons.
 */
class KitPagesTest {

    /**
     * Starts each test with the mod loader of the test kit.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        TineTesting.bootstrap();
    }

    /**
     * Removes the mod loader of the test kit.
     */
    @AfterEach
    void reset() {
        Mods.resetForTesting();
    }

    /**
     * Checks that a slot page has a "None" button next to "Go Back" only when it allows no slot, and that the button
     * glows while the value stands for no slot.
     */
    @Test
    void aSlotPageOffersNoneWhenAsked() {
        var values = new Values();
        Binding<Integer> slot = Binding.field(values, "slot", () -> {});

        var plain = KitPagesTest.buttons(new SlotPage("Slot", slot, 2, null));
        var withNone = KitPagesTest.buttons(new SlotPage("Slot", slot, 2, null).none(-1));

        assertThat(plain).hasSize(19);
        assertThat(withNone).hasSize(20);
        var none = KitPagesTest.at(withNone, 20);
        assertThat(KitPagesTest.name(none)).isEqualTo("None");
        assertThat(none.hasEffect()).isTrue();
        assertThat(SlotPage.describe(-1, 2)).isEqualTo("None");
        assertThat(SlotPage.describe(18, 2)).isEqualTo("None");
        assertThat(SlotPage.describe(null, 2)).isEqualTo("None");
        assertThat(SlotPage.describe(17, 2)).isEqualTo("Slot 17");
        assertThatThrownBy(() -> new SlotPage("Slot", slot, 2, null).none(null)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Builds the page for an operator.
     *
     * @param page the page
     * @return the buttons
     */
    static List<Button> buttons(Page page) {
        return TineTesting.buttons(page, TineTesting.operator());
    }

    /**
     * Finds the button at an index.
     *
     * @param buttons the buttons
     * @param index the index
     * @return the first button at the index
     */
    static Button at(List<Button> buttons, int index) {
        return buttons.stream().filter(button -> button.index() == index).findFirst().orElseThrow(() -> new AssertionError("No button at " + index));
    }

    /**
     * Gets the name of a button without its tags.
     *
     * @param button the button
     * @return the plain name
     */
    static String name(Button button) {
        return TextUtils.asString(button.name()).replaceAll("<[^>]+>", "");
    }

    /**
     * The values that the pages edit.
     */
    static final class Values {

        int slot = -1;
    }
}
