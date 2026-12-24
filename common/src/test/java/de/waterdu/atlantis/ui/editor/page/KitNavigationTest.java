package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Navigation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorButtons;
import de.waterdu.atlantis.ui.editor.EditorFields;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.level.LocalPosition;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks that every page of the editor kit keeps its navigation on the navigation bar below the chest, and its
 * actions in the action row, so that its chest rows hold only content.
 */
class KitNavigationTest {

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
     * Checks that no kit page leaves a navigation button in its chest rows, and that each has "Go Back" in the middle
     * of the navigation bar.
     */
    @Test
    void noKitPageHasNavigationInItsChestRows() {
        var values = new Values();
        var target = Binding.target(values, () -> {});
        values.names = new ArrayList<>(IntStream.range(0, 120).mapToObj(Integer::toString).toList());
        List<EditorPage> pages = new ArrayList<>();
        pages.add(new NumberPage<>("Number", target.<Integer>field("number"), null));
        pages.add(new TextPage("Text", target.field("text"), null).clearable());
        pages.add(new ColorPage("Color", target.field("color"), null));
        pages.add(new ItemPage("Item", target.field("item"), null));
        pages.add(new LocationPage("Location", target.field("location"), null).clearable());
        pages.add(ChoicePage.of("Choice", target.field("dye"), null));
        pages.add(new ChoicePage<>("Many", target.field("text"), values.names, name -> name, null));
        pages.add(new ListPage<>("List", target.<List<String>>field("names"), name -> Button.builder().name(name).item(Items.PAPER), null).adds(() -> "new").removable());
        pages.add(SettingsPage.of("Settings", null, 2, (page, fields) -> {
            for (var i = 0; i < 40; i++) {
                fields.number("Number " + i, target.field("number"));
            }
        }));
        pages.add(SettingsPage.of("Groups", null, 1, (page, fields) -> fields.group("Group", (group, inner) -> {
            inner.toggle("On", target.field("on"));
            inner.text("Text", target.field("text"));
        })));
        for (var rows = 1; rows <= 6; rows++) {
            pages.add(new SlotPage("Slot", target.field("number"), rows, null).none(-1));
            pages.add(new SlotListPage("Slots", target.field("slots"), rows, 0, null));
        }

        var player = AddonTesting.operator();
        for (var page : pages) {
            var navigation = page.navigation();
            var buttons = AddonTesting.buttons(page, player);
            assertThat(AddonTesting.navigationInChest(page, player)).as("navigation in the chest of %s", page.getClass().getSimpleName()).isEmpty();
            assertThat(page.options(player).isInventoryHidden()).as("inventory of %s", page.getClass().getSimpleName()).isTrue();
            assertThat(buttons).as("Go Back of %s", page.getClass().getSimpleName())
                    .anyMatch(button -> button.index() == navigation.back() && button.isNavigation() && KitPagesTest.name(button).equals("Go Back"));
            assertThat(buttons).as("buttons below the chest of %s", page.getClass().getSimpleName())
                    .filteredOn(button -> !navigation.isInChest(button.index()))
                    .allMatch(button -> navigation.isOnBar(button.index()) || KitNavigationTest.isAction(navigation, button.index()));
        }
    }

    /**
     * Checks that no kit page has an empty chest row on its first page, with each of its options: the value pages
     * have only the rows that their content needs, and the pages of entries fill each row.
     */
    @Test
    void noKitPageHasAnEmptyChestRow() {
        var values = new Values();
        var target = Binding.target(values, () -> {});
        values.names = new ArrayList<>(IntStream.range(0, 120).mapToObj(Integer::toString).toList());
        List<EditorPage> pages = new ArrayList<>();
        pages.add(new NumberPage<>("Number", target.<Integer>field("number"), null));
        pages.add(new NumberPage<>("Number", target.<Integer>field("number"), null).steps(1).range(3, 3).unit("%"));
        pages.add(new NumberPage<>("Number", target.<Integer>field("number"), null).steps(1, 5).min(0));
        pages.add(new TextPage("Text", target.field("text"), null));
        pages.add(new TextPage("Text", target.field("text"), null).clearable());
        pages.add(new ColorPage("Color", target.field("color"), null));
        pages.add(new ColorPage("Dye", target.field("dye"), null));
        pages.add(new LocationPage("Location", target.field("location"), null).clearable());
        pages.add(new LocationPage("Location", target.field("noLocation"), null));
        pages.add(new ItemPage("Item", target.field("item"), null));
        pages.add(ChoicePage.of("Choice", target.field("dye"), null));
        pages.add(new ChoicePage<>("Many", target.field("text"), values.names, name -> name, null));
        pages.add(new ListPage<>("List", target.<List<String>>field("names"), name -> Button.builder().name(name).item(Items.PAPER), null).adds(() -> "new"));
        pages.add(SettingsPage.of("Group", null, EditorFields.rows(10), (page, fields) -> {
            for (var i = 0; i < 10; i++) {
                fields.number("Number " + i, target.field("number"));
            }
        }));
        for (var rows = 1; rows <= 6; rows++) {
            pages.add(new SlotPage("Slot", target.field("number"), rows, null).none(-1));
            pages.add(new SlotListPage("Slots", target.field("slots"), rows, 0, null));
        }

        var player = AddonTesting.operator();
        for (var page : pages) {
            var navigation = page.navigation();
            var rows = page.options(player).rows();
            var filled = AddonTesting.buttons(page, player).stream()
                    .filter(button -> button.page() <= 0 && navigation.isInChest(button.index()))
                    .map(button -> button.index() / Navigation.COLUMNS)
                    .distinct()
                    .count();
            assertThat(filled).as("chest rows with a button of %s (%s rows)", page.title(), rows).isEqualTo(rows);
        }
    }

    /**
     * Checks that a settings page fills every chest row with settings, and puts its page buttons on the navigation bar.
     *
     * @param rows the rows of the page
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6})
    void aSettingsPageFillsEveryChestRow(int rows) {
        var values = new Values();
        var target = Binding.target(values, () -> {});
        var size = rows * 9;
        var page = SettingsPage.of("Settings", null, rows, (settings, fields) -> {
            for (var i = 0; i <= size; i++) {
                fields.number("Number " + i, target.field("number"));
            }
        });
        var navigation = Navigation.of(rows);

        var buttons = AddonTesting.buttons(page, AddonTesting.operator());

        assertThat(buttons).filteredOn(button -> button.page() == 0 && navigation.isInChest(button.index())).hasSize(size);
        assertThat(buttons).filteredOn(button -> button.page() == 1 && navigation.isInChest(button.index())).hasSize(1);
        assertThat(buttons).anyMatch(button -> button.index() == navigation.nextPage() && button.page() == 0);
        assertThat(buttons).anyMatch(button -> button.index() == navigation.previousPage() && button.page() == 1);
    }

    /**
     * Checks that a control of the addon in the action row leaves every chest row to the settings.
     */
    @Test
    void aControlOfTheAddonInTheActionRowLeavesTheChestToTheSettings() {
        var values = new Values();
        var placed = new Controlled(Binding.target(values, () -> {}), Navigation.of(6).action(8));

        var placedButtons = AddonTesting.buttons(placed, AddonTesting.operator());

        assertThat(KitPagesTest.name(KitPagesTest.at(placedButtons, Navigation.of(6).action(8)))).isEqualTo("Delete");
        assertThat(placedButtons).filteredOn(button -> button.page() == 0 && button.index() < 54).hasSize(54);
    }

    /**
     * Checks that a list page puts "Add" at the start of the action row, and its entries in every chest row.
     */
    @Test
    void aListPageHasAddInTheActionRow() {
        var values = new Values();
        values.names = new ArrayList<>(IntStream.range(0, 60).mapToObj(Integer::toString).toList());
        var page = new ListPage<>("List", Binding.<List<String>>field(values, "names", () -> {}), name -> Button.builder().name(name).item(Items.PAPER), null).adds(() -> "new");

        var buttons = AddonTesting.buttons(page, AddonTesting.operator());

        assertThat(KitPagesTest.name(KitPagesTest.at(buttons, Navigation.of(6).action(0)))).isEqualTo("Add");
        assertThat(buttons).filteredOn(button -> button.page() == 0 && button.index() < 54).hasSize(54);
    }

    /**
     * Checks that a page that shows the inventory has "Go Back" in its last chest row, and that the test finds it
     * there.
     */
    @Test
    void aPageThatShowsTheInventoryKeepsItsNavigationInTheLastRow() {
        var page = new Shown();
        var player = AddonTesting.operator();

        assertThat(page.options(player).isInventoryHidden()).isFalse();
        assertThat(page.navigation()).isEqualTo(Navigation.withInventory(3));
        assertThat(AddonTesting.navigationInChest(page, player)).extracting(Button::index).containsExactly(22);
    }

    /**
     * Checks that a page for players puts page buttons with the name and the item of the addon on the navigation bar: a
     * next page button on each page but the last, and a previous page button on each page but the first.
     */
    @Test
    void pageButtonsOfTheAddonGoOnTheBar() {
        var navigation = Navigation.of(3);
        var buttons = AddonTesting.buttons(new Players(navigation, 60), AddonTesting.player());

        var next = buttons.stream().filter(button -> button.index() == navigation.nextPage()).toList();
        var previous = buttons.stream().filter(button -> button.index() == navigation.previousPage()).toList();

        assertThat(next).extracting(Button::page).containsExactly(0, 1);
        assertThat(previous).extracting(Button::page).containsExactly(1, 2);
        assertThat(next).allSatisfy(button -> {
            assertThat(KitPagesTest.name(button)).isEqualTo("Weiter");
            assertThat(button.item().getItem()).isEqualTo(Items.SPECTRAL_ARROW);
            assertThat(button.isNavigation()).isTrue();
        });
        assertThat(previous).allSatisfy(button -> {
            assertThat(KitPagesTest.name(button)).isEqualTo("Zurück");
            assertThat(button.isNavigation()).isTrue();
        });
        assertThat(AddonTesting.navigationInChest(new Players(navigation, 60), AddonTesting.player())).isEmpty();
    }

    /**
     * Checks if an index is in the action row.
     *
     * @param navigation the places of the page
     * @param index the index
     * @return {@code true} for a column of the action row
     */
    private static boolean isAction(Navigation navigation, int index) {
        return IntStream.range(0, Navigation.COLUMNS).anyMatch(column -> navigation.action(column) == index);
    }

    /**
     * A settings page with 54 settings and a "Delete" control at an index.
     */
    private static final class Controlled extends SettingsPage {

        private final Binding.Target target;
        private final int index;

        /**
         * Creates the page.
         *
         * @param target the values
         * @param index the index of the control
         */
        private Controlled(Binding.Target target, int index) {
            super("Controlled", null);
            this.target = target;
            this.index = index;
        }

        @Override
        protected void addFields(PlayerReference player, EditorFields fields) {
            for (var i = 0; i < 54; i++) {
                fields.number("Number " + i, this.target.field("number"));
            }
        }

        @Override
        protected void addControls(PlayerReference player, ButtonCollector buttons) {
            buttons.collect(Button.builder().name("Delete").item(Items.BARRIER).index(this.index));
        }
    }

    /**
     * A page where the player uses the items of their inventory.
     */
    private static final class Shown extends EditorPage {

        /**
         * Creates the page.
         */
        private Shown() {
            super("Shown", null);
        }

        @Override
        protected boolean showsInventory() {
            return true;
        }

        @Override
        protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
            buttons.collect(Button.builder().name("Content").item(Items.PAPER).index(0));
        }
    }

    /**
     * A list of players on a page for players, with page buttons whose names come from the lang text of an addon.
     */
    private static final class Players implements Page {

        private final Navigation navigation;
        private final List<String> names;

        /**
         * Creates the page.
         *
         * @param navigation the places of the page
         * @param count the number of players in the list
         */
        private Players(Navigation navigation, int count) {
            this.navigation = navigation;
            this.names = IntStream.range(0, count).mapToObj(Integer::toString).toList();
        }

        @Override
        public PageOptions options(PlayerReference player) {
            return PageOptions.builder().title("Players").rows(3).inventoryNavigation().build();
        }

        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {
            var slots = EditorButtons.slots(this.navigation.contentSlots());
            var pages = EditorButtons.paged(buttons, this.names, slots, (name, slot) -> Button.builder().name(name).item(Items.PLAYER_HEAD).index(slot));
            EditorButtons.pageButtons(buttons, pages, this.navigation,
                    () -> Button.builder().name("Zurück").item(Items.SPECTRAL_ARROW),
                    () -> Button.builder().name("Weiter").item(Items.SPECTRAL_ARROW)
            );
        }
    }

    /**
     * The values that the pages edit.
     */
    static final class Values {

        int number = 3;
        boolean on;
        String text = "";
        String color = "<red>";
        DyeColor dye = DyeColor.RED;
        ConfigurableItemStack item = ConfigurableItemStack.of("minecraft:stone");
        LocalPosition location = new LocalPosition(1, 2, 3);
        @Nullable LocalPosition noLocation;
        List<Integer> slots = new ArrayList<>(List.of(0));
        List<String> names = new ArrayList<>();
    }
}
