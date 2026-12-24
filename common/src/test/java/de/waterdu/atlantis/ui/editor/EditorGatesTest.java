package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.ui.api.button.ConfirmedButtons;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.page.ChoicePage;
import de.waterdu.atlantis.ui.editor.page.ListPage;
import de.waterdu.atlantis.ui.editor.page.LocationPage;
import de.waterdu.atlantis.ui.editor.page.NumberPage;
import de.waterdu.atlantis.ui.editor.page.SettingsPage;
import de.waterdu.atlantis.ui.editor.page.TextPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.level.LocalPosition;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that the editor kit checks its permission gates again at each change. In each test the player loses the node
 * after the page is built, and the change is refused: the value stays and nothing is saved.
 */
class EditorGatesTest {

    private static final String NODE = "atlantis.test.gates.editor";
    private static final String FIELD = "atlantis.test.gates.field";

    private final Values values = new Values();
    private final AtomicInteger saves = new AtomicInteger();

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
     * Checks that a step of a number page goes through while the player has the node, and is refused after the node
     * is taken.
     */
    @Test
    void aNumberStepIsRefusedAfterTheNodeIsTaken() {
        var admin = AddonTesting.operator();
        var page = this.gated(new NumberPage<>("Amount", this.binding("amount"), null));
        var step = EditorGatesTest.button(page, admin, "+1");

        assertThat(AddonTesting.click(page, admin, step)).isTrue();
        assertThat(this.values.amount).isEqualTo(2);

        AddonTesting.deny(admin, NODE);

        assertThat(AddonTesting.click(page, admin, step)).isFalse();
        assertThat(this.values.amount).isEqualTo(2);
        assertThat(this.saves).hasValue(1);
    }

    /**
     * Checks that a page whose parent has the gate refuses a change after the node is taken.
     */
    @Test
    void aChildPageChecksTheGateOfItsParent() {
        var admin = AddonTesting.operator();
        var parent = this.gated(SettingsPage.of("Settings", null, 1, (settings, fields) -> {}));
        var page = new NumberPage<>("Amount", this.binding("amount"), parent);
        var step = EditorGatesTest.button(page, admin, "+1");

        AddonTesting.deny(admin, NODE);

        this.assertRefused(page, admin, step);
    }

    /**
     * Checks that a pick on a choice page is refused after the node is taken.
     */
    @Test
    void aPickOnAChoicePageIsRefused() {
        var admin = AddonTesting.operator();
        var page = this.gated(ChoicePage.of("Style", this.binding("style"), null));
        var shift = EditorGatesTest.button(page, admin, "Shift");

        AddonTesting.deny(admin, NODE);

        this.assertRefused(page, admin, shift);
        assertThat(this.values.style).isEqualTo(Click.Style.NORMAL);
    }

    /**
     * Checks that "Clear" on a text page and on a location page is refused after the node is taken.
     */
    @Test
    void aClearIsRefused() {
        var admin = AddonTesting.operator();
        var text = this.gated(new TextPage("Text", this.binding("text"), null).clearable());
        var location = this.gated(new LocationPage("Place", this.binding("place"), null).clearable());
        var clearText = EditorGatesTest.button(text, admin, "Clear");
        var clearLocation = EditorGatesTest.button(location, admin, "Clear");

        AddonTesting.deny(admin, NODE);

        this.assertRefused(text, admin, clearText);
        this.assertRefused(location, admin, clearLocation);
        assertThat(this.values.text).isEqualTo("old");
        assertThat(this.values.place).isNotNull();
    }

    /**
     * Checks that a toggle of a settings page is refused after the node of the page is taken.
     */
    @Test
    void aToggleIsRefusedWithoutTheNodeOfThePage() {
        var admin = AddonTesting.operator();
        var page = this.gated(SettingsPage.of("Settings", null, 1, (settings, fields) -> fields.toggle("Flag", this.binding("flag"))));
        var toggle = EditorGatesTest.button(page, admin, "Flag");

        AddonTesting.deny(admin, NODE);

        this.assertRefused(page, admin, toggle);
        assertThat(this.values.flag).isFalse();
    }

    /**
     * Checks that a toggle with a gate of its own is refused after that node is taken, while the page stays allowed.
     */
    @Test
    void aToggleIsRefusedWithoutTheNodeOfTheField() {
        var admin = AddonTesting.operator();
        var page = SettingsPage.of("Settings", null, 1, (settings, fields) -> fields.toggle("Flag", this.binding("flag")).requires(FIELD, PermissionDefault.GAMEMASTER));
        var toggle = EditorGatesTest.button(page, admin, "Flag");

        AddonTesting.deny(admin, FIELD);

        this.assertRefused(page, admin, toggle);
        assertThat(this.values.flag).isFalse();
        assertThat(page.isAllowed(admin)).isTrue();
    }

    /**
     * Checks that the one setting of a group that shows in place of the group checks the gate of the group.
     */
    @Test
    void theSettingOfAGroupChecksTheGateOfTheGroup() {
        var admin = AddonTesting.operator();
        var page = SettingsPage.of("Settings", null, 1, (settings, fields) -> fields.group("Flags", (group, flags) -> flags.toggle("Flag", this.binding("flag"))).requires(FIELD, PermissionDefault.GAMEMASTER));
        var toggle = EditorGatesTest.button(page, admin, "Flag");

        AddonTesting.deny(admin, FIELD);

        this.assertRefused(page, admin, toggle);
        assertThat(this.values.flag).isFalse();
    }

    /**
     * Checks that a remove, a move and an add of a list page are refused after the node is taken, and an add that the
     * addon ends later too.
     */
    @Test
    void listChangesAreRefused() {
        var admin = AddonTesting.operator();
        var page = new ListPage<>("Names", this.<List<String>>binding("names"), name -> Button.builder().name(name).item(Items.PAPER), null)
                .removable()
                .reorderable()
                .adds(() -> "d");
        this.gated(page);
        var second = EditorGatesTest.button(page, admin, "b");
        var add = EditorGatesTest.button(page, admin, "Add");

        AddonTesting.deny(admin, NODE);

        assertThat(AddonTesting.click(page, admin, second, Click.Button.LEFT, Click.Style.SHIFT)).isFalse();
        assertThat(AddonTesting.click(page, admin, second, Click.Button.RIGHT, Click.Style.NORMAL)).isFalse();
        this.assertRefused(page, admin, add);
        page.add(admin, "e");
        assertThat(this.values.names).containsExactly("a", "b", "c");
        assertThat(this.saves).hasValue(0);
    }

    /**
     * Checks that the second click of a confirmed control is refused if the node is taken after the first click.
     */
    @Test
    void theSecondClickOfAConfirmedControlIsRefused() {
        var admin = AddonTesting.operator();
        var runs = new AtomicInteger();
        var page = this.gated(new ControlsPage(runs));
        var delete = EditorGatesTest.button(page, admin, "Delete");
        assertThat(AddonTesting.click(page, admin, delete)).isTrue();
        assertThat(runs).hasValue(0);

        AddonTesting.deny(admin, NODE);

        assertThat(AddonTesting.click(page, admin, delete)).isFalse();
        assertThat(runs).hasValue(0);
    }

    /**
     * Checks that "Go Back" of a page that the player may no longer use is refused too, as a navigation without a
     * message, and that a page gives back the node with {@link AddonTesting#allow}.
     */
    @Test
    void goBackIsRefusedWithoutAMessageAndTheNodeComesBack() {
        var admin = AddonTesting.operator();
        var page = this.gated(new NumberPage<>("Amount", this.binding("amount"), null));
        var back = EditorGatesTest.button(page, admin, "Go Back");
        var step = EditorGatesTest.button(page, admin, "+1");
        AddonTesting.deny(admin, NODE);

        assertThat(AddonTesting.click(page, admin, back)).isFalse();

        AddonTesting.allow(admin, NODE);
        assertThat(AddonTesting.click(page, admin, step)).isTrue();
        assertThat(this.values.amount).isEqualTo(2);
    }

    /**
     * Checks that a click is refused, and that nothing was saved.
     *
     * @param page the page
     * @param player the player who clicks
     * @param button the button
     */
    private void assertRefused(Page page, PlayerReference player, Button button) {
        assertThat(AddonTesting.click(page, player, button)).isFalse();
        assertThat(this.saves).hasValue(0);
    }

    /**
     * Gives the page the gate of the tests.
     *
     * @param page the page
     * @param <P> the page type
     * @return the page
     */
    private <P extends EditorPage> P gated(P page) {
        page.requires(NODE, PermissionDefault.GAMEMASTER);
        return page;
    }

    /**
     * Makes a binding of a field of the values, which counts its saves.
     *
     * @param name the name of the field
     * @param <T> the value type
     * @return the binding
     */
    private <T> Binding<T> binding(String name) {
        return Binding.field(this.values, name, this.saves::incrementAndGet);
    }

    /**
     * Finds the button of a page with the name, as the player sees it.
     *
     * @param page the page
     * @param player the player
     * @param name the plain name of the button
     * @return the button
     */
    private static Button button(Page page, PlayerReference player, String name) {
        return AddonTesting.buttons(page, player).stream()
                .filter(button -> TextUtils.plain(TextUtils.asString(button.name())).equals(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No button " + name));
    }

    /**
     * A settings page with a confirmed control of the addon.
     */
    private static final class ControlsPage extends SettingsPage {

        private final AtomicInteger runs;

        /**
         * Creates the page.
         *
         * @param runs counts the runs of the control
         */
        ControlsPage(AtomicInteger runs) {
            super("Controls", null);
            this.runs = runs;
        }

        @Override
        protected void addFields(PlayerReference player, EditorFields fields) {}

        @Override
        protected void addControls(PlayerReference player, de.waterdu.atlantis.ui.api.button.ButtonCollector buttons) {
            buttons.collect(ConfirmedButtons.confirmed(Button.builder().name("Delete").item(Items.BARRIER).index(this.navigation().action(8)), click -> this.runs.incrementAndGet()));
        }
    }

    /**
     * The values that the pages change.
     */
    static final class Values {

        int amount = 1;
        boolean flag;
        String text = "old";
        Click.Style style = Click.Style.NORMAL;
        LocalPosition place = new LocalPosition(1, 2, 3);
        List<String> names = new ArrayList<>(List.of("a", "b", "c"));
    }
}
