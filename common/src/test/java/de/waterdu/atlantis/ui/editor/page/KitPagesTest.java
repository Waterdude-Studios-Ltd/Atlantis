package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.page.Navigation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.level.LocalPosition;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Builds kit pages with {@link AddonTesting}, as the unit tests of an addon do, and checks their buttons.
 */
class KitPagesTest {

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
     * Checks that a slot page has a "None" button at the start of the action row only when it allows no slot, and that
     * the button glows while the value stands for no slot.
     */
    @Test
    void aSlotPageOffersNoneWhenAsked() {
        var values = new Values();
        Binding<Integer> slot = Binding.field(values, "slot", () -> {});

        var plain = KitPagesTest.buttons(new SlotPage("Slot", slot, 2, null));
        var withNone = KitPagesTest.buttons(new SlotPage("Slot", slot, 2, null).none(-1));

        assertThat(plain).hasSize(19);
        assertThat(withNone).hasSize(20);
        var none = KitPagesTest.at(withNone, Navigation.of(2).action(0));
        assertThat(KitPagesTest.name(none)).isEqualTo("None");
        assertThat(none.hasEffect()).isTrue();
        assertThat(SlotPage.describe(-1, 2)).isEqualTo("None");
        assertThat(SlotPage.describe(18, 2)).isEqualTo("None");
        assertThat(SlotPage.describe(null, 2)).isEqualTo("None");
        assertThat(SlotPage.describe(17, 2)).isEqualTo("Slot 17");
        assertThatThrownBy(() -> new SlotPage("Slot", slot, 2, null).none(null)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that a slot page with the bar shows the navigation bar of the menu where the menu has it, stores a column
     * as a bar slot, has the choices of the addon in the action row with "Go Back" in its middle, and that its field
     * shows the name of a choice or the bar slot.
     */
    @Test
    void aSlotPagePicksTheBarAndTheChoicesOfTheAddon() {
        var stored = new java.util.concurrent.atomic.AtomicReference<@Nullable Integer>();
        var binding = Binding.of(Integer.class, stored::get, stored::set, () -> {});
        Consumer<SlotPage> options = page -> page.bar()
                .choice("Standard Place", "The place of the kit", Items.COMPASS, null)
                .choice("Hidden", "No button", Items.BARRIER, -1);
        var page = new SlotPage("Back", binding, 2, null);
        options.accept(page);
        var navigation = Navigation.of(2);

        var buttons = KitPagesTest.buttons(page);

        assertThat(buttons).hasSize(18 + 9 + 2 + 1);
        for (var column = 0; column < Navigation.COLUMNS; column++) {
            assertThat(KitPagesTest.name(KitPagesTest.at(buttons, navigation.bar(column)))).isEqualTo("Bar Slot " + column);
        }

        assertThat(KitPagesTest.name(KitPagesTest.at(buttons, navigation.action(0)))).isEqualTo("Standard Place");
        assertThat(KitPagesTest.at(buttons, navigation.action(0)).hasEffect()).isTrue();
        assertThat(KitPagesTest.name(KitPagesTest.at(buttons, navigation.action(1)))).isEqualTo("Hidden");
        assertThat(KitPagesTest.at(buttons, navigation.action(1)).hasEffect()).isFalse();
        assertThat(KitPagesTest.name(KitPagesTest.at(buttons, navigation.action(4)))).isEqualTo("Go Back");
        assertThat(AddonTesting.navigationInChest(page, AddonTesting.operator())).isEmpty();
        assertThat(page.describe()).isEqualTo("<gray>Standard Place");

        stored.set(Navigation.barSlot(4));
        assertThat(KitPagesTest.at(KitPagesTest.buttons(page), navigation.bar(4)).hasEffect()).isTrue();
        assertThat(page.describe()).isEqualTo("<white>Bar Slot 4");
        stored.set(-1);
        assertThat(page.describe()).isEqualTo("<gray>Hidden");
        stored.set(7);
        assertThat(page.describe()).isEqualTo("<white>Slot 7");

        stored.set(Navigation.barSlot(8));
        var settings = SettingsPage.of("Layout", null, 1, (owner, fields) -> fields.slot("Back", binding, 2).configure(options));
        var field = KitPagesTest.at(KitPagesTest.buttons(settings), 0);
        assertThat(field.lore().stream().map(TextUtils::asString).toList()).anySatisfy(line -> assertThat(line).contains("Bar Slot 8"));

        assertThatThrownBy(() -> new SlotPage("Slot", Binding.field(new Values(), "slot", () -> {}), 2, null).choice("Default", "", Items.COMPASS, null)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that the validator of a slot page refuses a slot, a bar slot and a choice with its message, takes the
     * other values, and does not check the current value.
     */
    @Test
    void aSlotPageRefusesAPickThatTheValidatorRefuses() {
        var stored = new java.util.concurrent.atomic.AtomicReference<@Nullable Integer>(3);
        var binding = Binding.of(Integer.class, stored::get, stored::set, () -> {});
        var page = new SlotPage("Back", binding, 2, null).bar()
                .choice("Hidden", "No button", Items.BARRIER, -1)
                .validator(slot -> slot != null && (slot == 5 || slot == -1 || slot == Navigation.barSlot(2)) ? "Taken!" : null);

        assertThat(page.refusal(5)).isEqualTo("Taken!");
        assertThat(page.refusal(-1)).isEqualTo("Taken!");
        assertThat(page.refusal(Navigation.barSlot(2))).isEqualTo("Taken!");
        assertThat(page.refusal(6)).isNull();
        assertThat(page.refusal(Navigation.barSlot(3))).isNull();

        stored.set(5);

        assertThat(page.refusal(5)).as("the current value").isNull();
        assertThat(new SlotPage("Back", binding, 2, null).refusal(-1)).as("no validator").isNull();
    }

    /**
     * Checks that a slot page without the bar and choices keeps its slots, its "None" and its "Go Back" where they
     * were, and that "None" is replaced, not added, by a second call.
     */
    @Test
    void aSlotPageWithoutTheBarKeepsItsLayout() {
        var values = new Values();
        Binding<Integer> slot = Binding.field(values, "slot", () -> {});
        var navigation = Navigation.of(3);

        var buttons = KitPagesTest.buttons(new SlotPage("Slot", slot, 3, null).none(-2).none(-1));

        assertThat(buttons).hasSize(27 + 1 + 1);
        assertThat(KitPagesTest.name(KitPagesTest.at(buttons, navigation.action(0)))).isEqualTo("None");
        assertThat(KitPagesTest.at(buttons, navigation.action(0)).hasEffect()).isTrue();
        assertThat(KitPagesTest.name(KitPagesTest.at(buttons, navigation.back()))).isEqualTo("Go Back");
        assertThat(buttons.stream().filter(button -> navigation.isOnBar(button.index()))).hasSize(1);
    }

    /**
     * Checks that a text page asks with its own prompt, which keeps white space here, and that the validator of the
     * page runs after the validator of the prompt.
     *
     * @throws ReflectiveOperationException if the prompt cannot ask
     */
    @Test
    void aTextPageAsksWithItsPrompt() throws ReflectiveOperationException {
        var values = new Values();
        var page = new TextPage("Text", Binding.field(values, "text", () -> {}), null)
                .validator(text -> text.length() > 5 ? "too long" : null)
                .prompt(ChatPrompt.builder().message("custom").validator(text -> text.contains("x") ? "no x" : null).keepWhiteSpace().build());
        var player = UUID.randomUUID();
        List<Object> messages = new ArrayList<>();
        List<String> answers = new ArrayList<>();
        var ask = ChatPrompt.class.getDeclaredMethod("ask", UUID.class, Consumer.class, String.class, Consumer.class, Consumer.class);
        ask.setAccessible(true);

        ask.invoke(page.typingPrompt(), player, (Consumer<Object>) messages::add, null, (Consumer<String>) answers::add, (Consumer<ChatPrompt.EndReason>) reason -> {});
        ChatPrompt.answer(player, "xyz");
        ChatPrompt.answer(player, "abcdefg");
        ChatPrompt.answer(player, "\"ab \"");

        assertThat(messages).containsExactly("custom", "no x", "custom", "too long", "custom");
        assertThat(answers).containsExactly("ab ");
        assertThat(new TextPage("Text", Binding.field(values, "text", () -> {}), null).typingPrompt()).isNotNull();
    }

    /**
     * Checks that a settings page from a function has the rows that it gets, and lays out the fields of the function
     * with the page as the parent of the pages that they open.
     */
    @Test
    void aSettingsPageComesFromAFunction() {
        var values = new Values();
        var target = Binding.target(values, () -> {});
        List<Page> parents = new ArrayList<>();
        var page = SettingsPage.of("Group", null, 2, (settings, fields) -> {
            parents.add(settings);
            fields.number("Slot", target.field("slot"));
            fields.text("Text", target.field("text"));
        });

        var buttons = KitPagesTest.buttons(page);

        assertThat(page.options(AddonTesting.operator()).rows()).isEqualTo(2);
        assertThat(buttons).extracting(KitPagesTest::name).containsExactlyInAnyOrder("Slot", "Text", "Go Back");
        assertThat(parents).containsExactly(page);
        assertThat(SettingsPage.of("Group", null, 1, (settings, fields) -> {}).options(AddonTesting.operator()).rows()).isEqualTo(1);
        assertThatThrownBy(() -> SettingsPage.of("Group", null, 0, (settings, fields) -> {})).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SettingsPage.of("Group", null, 7, (settings, fields) -> {})).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that a list page adds the controls of the addon at each build, with the page, and shows the removal rule
     * for a removal of the addon.
     */
    @Test
    void aListPageAddsTheControlsOfTheAddon() {
        var values = new Values();
        List<ListPage<String>> pages = new ArrayList<>();
        var page = new ListPage<>("Names", Binding.<List<String>>field(values, "names", () -> {}), name -> Button.builder().name(name).item(Items.PAPER), null)
                .removable(name -> {})
                .controls((list, player, buttons) -> {
                    pages.add(list);
                    buttons.collect(Button.builder().name("Own").item(Items.PAPER).index(46));
                });

        var buttons = KitPagesTest.buttons(page);
        KitPagesTest.buttons(page);

        assertThat(KitPagesTest.name(KitPagesTest.at(buttons, 46))).isEqualTo("Own");
        assertThat(KitPagesTest.at(buttons, 0).lore().stream().map(line -> TextUtils.asString(line)).toList()).anyMatch(line -> line.contains("Shift click to remove"));
        assertThat(pages).containsExactly(page, page);
    }

    /**
     * Checks that a list page shows its message in slot 22 only while the list has no entries, and no message when the
     * supplier gives {@code null}.
     */
    @Test
    void aListPageShowsItsMessageWhenItIsEmpty() {
        var values = new Values();
        var gone = new boolean[] {false};
        var page = new ListPage<>("Names", Binding.<List<String>>field(values, "names", () -> {}), name -> Button.builder().name(name).item(Items.PAPER), null)
                .empty(() -> gone[0] ? null : Tags.GRAY + "No names yet");

        assertThat(KitPagesTest.buttons(page)).noneMatch(button -> button.index() == 22 && KitPagesTest.name(button).equals("No names yet"));

        values.names = new ArrayList<>();
        assertThat(KitPagesTest.name(KitPagesTest.at(KitPagesTest.buttons(page), 22))).isEqualTo("No names yet");

        gone[0] = true;
        assertThat(KitPagesTest.buttons(page)).noneMatch(button -> button.index() == 22);

        values.names = null;
        gone[0] = false;
        assertThat(KitPagesTest.name(KitPagesTest.at(KitPagesTest.buttons(page), 22))).as("a list that reads null").isEqualTo("No names yet");
    }

    /**
     * Checks that a number page has one row, with the value in the middle and each step down on its left and each
     * step up on its right, for one, two and three steps.
     */
    @Test
    void aNumberPageHasItsValueAndStepsInOneRow() {
        var values = new Values();
        values.slot = 3;
        Binding<Integer> binding = Binding.field(values, "slot", () -> {});
        var one = new NumberPage<>("Number", binding, null).steps(1).range(0, 3);
        var two = new NumberPage<>("Number", binding, null).steps(1, 5);
        var three = new NumberPage<>("Number", binding, null).unit("second", "seconds");

        assertThat(one.options(AddonTesting.operator()).rows()).isEqualTo(1);
        assertThat(KitPagesTest.chest(one)).extracting(KitPagesTest::name).containsExactly("-1", "3", "+1");
        assertThat(KitPagesTest.chest(one)).extracting(Button::index).containsExactly(3, 4, 5);
        assertThat(KitPagesTest.chest(two)).extracting(Button::index).containsExactly(2, 3, 4, 5, 6);
        assertThat(KitPagesTest.chest(three)).extracting(KitPagesTest::name).containsExactly("-100", "-10", "-1", "3 seconds", "+1", "+10", "+100");
        assertThat(KitPagesTest.chest(three)).extracting(Button::index).containsExactly(1, 2, 3, 4, 5, 6, 7);
    }

    /**
     * Checks that a text page has one row, with the value in the middle and "Clear" two slots to its right only when
     * the page is clearable, also with a prompt of the addon.
     */
    @Test
    void aTextPageHasItsValueAndClearInOneRow() {
        var values = new Values();
        values.text = "<red>Hello";
        var plain = new TextPage("Text", Binding.field(values, "text", () -> {}), null);
        var clearable = new TextPage("Text", Binding.field(values, "text", () -> {}), null).clearable().prompt(ChatPrompt.builder().message("custom").build());

        assertThat(plain.options(AddonTesting.operator()).rows()).isEqualTo(1);
        assertThat(KitPagesTest.chest(plain)).extracting(Button::index).containsExactly(4);
        assertThat(KitPagesTest.at(KitPagesTest.chest(plain), 4).lore()).hasSize(2);
        assertThat(KitPagesTest.chest(clearable)).extracting(KitPagesTest::name).containsExactly("Hello", "Clear");
        assertThat(KitPagesTest.chest(clearable)).extracting(Button::index).containsExactly(4, 6);
    }

    /**
     * Checks that a color page has two rows of eight colors around an empty middle column, with each light color tag
     * below its dark one, for color tags and for dye colors.
     */
    @Test
    void aColorPageHasTwoRowsOfEightColors() {
        var values = new Values();
        values.text = "<gold>";
        var tags = new ColorPage("Color", Binding.field(values, "text", () -> {}), null);
        var dyes = new ColorPage("Dye", Binding.field(values, "dye", () -> {}), null);
        var slots = List.of(0, 1, 2, 3, 5, 6, 7, 8, 9, 10, 11, 12, 14, 15, 16, 17);

        assertThat(tags.options(AddonTesting.operator()).rows()).isEqualTo(2);
        assertThat(KitPagesTest.chest(tags)).extracting(Button::index).containsExactlyElementsOf(slots);
        assertThat(KitPagesTest.chest(dyes)).extracting(Button::index).containsExactlyElementsOf(slots);
        assertThat(KitPagesTest.name(KitPagesTest.at(KitPagesTest.chest(tags), 1))).isEqualTo("Dark Blue");
        assertThat(KitPagesTest.name(KitPagesTest.at(KitPagesTest.chest(tags), 10))).isEqualTo("Blue");
        assertThat(KitPagesTest.chest(tags)).filteredOn(Button::hasEffect).extracting(Button::index).containsExactly(7);
        assertThat(KitPagesTest.chest(dyes)).filteredOn(Button::hasEffect).extracting(Button::index).containsExactly(16);
    }

    /**
     * Checks that a location page has one row: the two ways to set the location on the left of the value, and
     * "Teleport There" and "Clear" on its right only while the location is set.
     */
    @Test
    void aLocationPageHasItsValueAndControlsInOneRow() {
        var values = new Values();
        var set = new LocationPage("Location", Binding.field(values, "location", () -> {}), null).clearable();
        var unset = new LocationPage("Level Location", Binding.field(values, "levelLocation", () -> {}), null).clearable();

        assertThat(set.options(AddonTesting.operator()).rows()).isEqualTo(1);
        assertThat(KitPagesTest.chest(set)).extracting(KitPagesTest::name)
                .containsExactly("Set to Where You Stand", "Set to the Block Center", "Current Location", "Teleport There", "Clear");
        assertThat(KitPagesTest.chest(set)).extracting(Button::index).containsExactly(2, 3, 4, 5, 6);
        assertThat(KitPagesTest.chest(unset)).extracting(Button::index).containsExactly(2, 3, 4);
    }

    /**
     * Gets the buttons of a page in its chest rows, by index.
     *
     * @param page the page
     * @return the buttons below the first slot of the inventory section, in the order of their indexes
     */
    static List<Button> chest(EditorPage page) {
        var navigation = page.navigation();
        return KitPagesTest.buttons(page).stream()
                .filter(button -> navigation.isInChest(button.index()))
                .sorted(Comparator.comparingInt(Button::index))
                .toList();
    }

    /**
     * Builds the page for an operator.
     *
     * @param page the page
     * @return the buttons
     */
    static List<Button> buttons(Page page) {
        return AddonTesting.buttons(page, AddonTesting.operator());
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
        String text = "";
        DyeColor dye = DyeColor.RED;
        LocalPosition location = new LocalPosition(1, 2, 3);
        @Nullable LevelPosition levelLocation;
        List<String> names = new ArrayList<>(List.of("a", "b"));
    }
}
