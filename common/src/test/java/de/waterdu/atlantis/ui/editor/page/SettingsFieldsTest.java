package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorFields;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the form of the buttons of a settings page: the name, the value with its unit, the line of the addon, and the
 * item.
 */
class SettingsFieldsTest {

    /**
     * Starts each test with the mod loader of the test kit.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
    }

    /**
     * Removes the mod loader of the test kit.
     */
    @AfterEach
    void reset() {
        Mods.resetForTesting();
    }

    /**
     * Checks that each button has the name in yellow, then the value, then the line of the addon, and nothing else.
     */
    @Test
    void aSettingShowsItsNameValueAndLine() {
        var values = new Values();
        var buttons = SettingsFieldsTest.build((page, fields) -> {
            var target = Binding.target(values, () -> {});
            fields.number("Level Cap", target.field("level")).lore(Tags.DARK_GRAY + "0 = none");
            fields.toggle("Enabled", target.field("enabled"));
            fields.text("Name", target.field("name"));
            fields.text("Greeting", target.field("greeting"));
        });

        assertThat(TextUtils.asString(buttons.get(0).name())).isEqualTo("<yellow>Level Cap");
        assertThat(SettingsFieldsTest.lore(buttons.get(0))).containsExactly("<white>50", "<dark_gray>0 = none");
        assertThat(SettingsFieldsTest.lore(buttons.get(1))).containsExactly("<red>No");
        assertThat(buttons.get(1).item().is(Items.RED_STAINED_GLASS_PANE)).isTrue();
        assertThat(SettingsFieldsTest.lore(buttons.get(2))).containsExactly("<gray>Empty");
        assertThat(SettingsFieldsTest.lore(buttons.get(3))).containsExactly("<white>Hello");
    }

    /**
     * Checks that a number shows its unit, in the singular after 1, on the button and on the number page.
     */
    @Test
    void aNumberShowsItsUnit() {
        var values = new Values();
        var binding = Binding.<Integer>field(values, "level", () -> {});
        var buttons = SettingsFieldsTest.build((page, fields) -> {
            fields.number("Turn Time", binding).unit("second", "seconds");
            fields.number("Chance", binding).unit("%");
        });
        values.level = 1;
        var one = SettingsFieldsTest.build((page, fields) -> fields.number("Turn Time", binding).unit("second", "seconds"));
        var page = AddonTesting.buttons(new NumberPage<>("Turn Time", binding, null).unit("second", "seconds").range(1, 60), AddonTesting.operator());

        assertThat(SettingsFieldsTest.lore(buttons.get(0))).containsExactly("<white>50 seconds");
        assertThat(SettingsFieldsTest.lore(buttons.get(1))).containsExactly("<white>50 %");
        assertThat(SettingsFieldsTest.lore(one.get(0))).containsExactly("<white>1 second");
        assertThat(KitPagesTest.name(KitPagesTest.at(page, NumberPage.VALUE_INDEX))).isEqualTo("1 second");
        assertThat(SettingsFieldsTest.lore(KitPagesTest.at(page, NumberPage.VALUE_INDEX))).contains("<gray>From 1 to 60 seconds");
    }

    /**
     * Checks that a field shows the value text and the item that the addon gives.
     */
    @Test
    void aFieldShowsTheValueAndIconOfTheAddon() {
        var buttons = SettingsFieldsTest.build((page, fields) -> fields.page("Base Team", () -> null).value(Tags.WHITE + "3 Pokémon").icon(Items.BOOK));

        assertThat(SettingsFieldsTest.lore(buttons.get(0))).containsExactly("<white>3 Pokémon");
        assertThat(buttons.get(0).item().is(Items.BOOK)).isTrue();
    }

    /**
     * Checks that a text page shows the raw text only for a text with tags or color codes.
     */
    @Test
    void aTextPageShowsTheRawTextOnlyWhenItDiffers() {
        assertThat(TextPage.isFormatted("Hello")).isFalse();
        assertThat(TextPage.isFormatted("")).isFalse();
        assertThat(TextPage.isFormatted("<red>Hello")).isTrue();
        assertThat(TextPage.isFormatted("&cHello")).isTrue();
    }

    /**
     * Builds the fields of a settings page for an operator.
     *
     * @param fields adds the fields
     * @return the buttons of the fields, without "Go Back"
     */
    static List<Button> build(BiConsumer<SettingsPage, EditorFields> fields) {
        var buttons = AddonTesting.buttons(SettingsPage.of("Settings", null, 6, fields), AddonTesting.operator());
        return buttons.stream().filter(button -> button.index() < 45).toList();
    }

    /**
     * Gets the lore of a button.
     *
     * @param button the button
     * @return the lines, with their tags
     */
    static List<String> lore(Button button) {
        return button.lore().stream().map(TextUtils::asString).toList();
    }

    /**
     * The values that the fields edit.
     */
    static final class Values {

        int level = 50;
        boolean enabled;
        String name = "";
        String greeting = "Hello";
    }
}
