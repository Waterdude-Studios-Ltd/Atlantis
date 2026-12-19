package de.waterdu.atlantis.gametest.ui;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.ConfirmedButtons;
import de.waterdu.atlantis.ui.api.Navigation;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.ui.api.PageOptions;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorFields;
import de.waterdu.atlantis.ui.editor.EditorHistory;
import de.waterdu.atlantis.ui.editor.ListPage;
import de.waterdu.atlantis.ui.editor.NumberPage;
import de.waterdu.atlantis.ui.editor.SettingsPage;
import de.waterdu.atlantis.ui.editor.SlotPage;
import de.waterdu.atlantis.ui.internal.AtlantisContainerMenuInternal;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.network.chat.Component;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

/**
 * The pages of the editor kit on a mock player: a step saves and shows the new value, a toggle flips and saves, a
 * slot page sets the slot, a settings page lays its fields out on pages and opens on the same page after "Go Back",
 * and a confirmed button needs two clicks. The timeout covers the waits for the Atlantis thread pool, as in {@link AtlantisUIGameTest}.
 */
public final class EditorGameTest {

    private static final String BATCH = "atlantis_editor";
    private static final int TIMEOUT = 200000;
    private static final String GATE = "atlantis.test.editor.gate";
    private static final Navigation ONE_ROW = Navigation.of(1);
    private static final Navigation SIX_ROWS = Navigation.of(6);

    /**
     * Prevents instantiation.
     */
    private EditorGameTest() {}

    /**
     * Checks that a step button of a number page writes the value, saves, and shows the new value.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aNumberStepSavesAndShowsTheValue(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var values = new Values();
        var saves = new AtomicInteger();
        Binding<Integer> amount = Binding.field(values, "amount", saves::incrementAndGet);
        AtlantisUI.open(player, new NumberPage<>("Amount", amount, null).steps(1, 5).range(0, 7));

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, 6))
                .thenWaitUntil(() -> helper.assertValueEqual(values.amount, 7, "value after +5 up to the maximum"))
                .thenWaitUntil(() -> helper.assertValueEqual(EditorGameTest.name(player, 4), "7", "shown value"))
                .thenExecute(() -> helper.assertValueEqual(saves.get(), 1, "saves"))
                .thenExecute(() -> helper.assertValueEqual(EditorGameTest.name(player, 5), "+1", "step at the maximum"))
                .thenExecute(() -> helper.assertValueEqual(EditorGameTest.name(player, 2), "-5", "step down"))
                .thenSucceed();
    }

    /**
     * Checks that a slot page sets the clicked slot, and has "Go Back" below the menu.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aSlotPageSetsTheClickedSlot(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var values = new Values();
        Binding<Integer> slot = Binding.field(values, "slot", () -> {});
        AtlantisUI.open(player, new SlotPage("Slot", slot, 2, null));

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> helper.assertValueEqual(EditorGameTest.name(player, Navigation.of(2).back()), "Go Back", "button below the menu"))
                .thenExecute(() -> EditorGameTest.click(player, 17))
                .thenWaitUntil(() -> helper.assertValueEqual(values.slot, 17, "slot"))
                .thenSucceed();
    }

    /**
     * Checks that the "None" button of a slot page sets the value for no slot, and glows then.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aSlotPageSetsNone(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var values = new Values();
        values.slot = 4;
        Binding<Integer> slot = Binding.field(values, "slot", () -> {});
        AtlantisUI.open(player, new SlotPage("Slot", slot, 2, null).none(-1));

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> helper.assertValueEqual(EditorGameTest.name(player, Navigation.of(2).action(0)), "None", "button in the action row"))
                .thenExecute(() -> EditorGameTest.click(player, Navigation.of(2).action(0)))
                .thenWaitUntil(() -> helper.assertValueEqual(values.slot, -1, "slot"))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.container(player).getSlot(Navigation.of(2).action(0)).getItem().hasFoil(), "None does not glow"))
                .thenSucceed();
    }

    /**
     * Checks that a slot page with the bar stores a click on the navigation bar of the menu as a bar slot, that a
     * choice of the addon sets its value, and that "Go Back" is in the middle of the action row.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aSlotPageSetsABarSlotAndAChoice(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var stored = new java.util.concurrent.atomic.AtomicReference<@Nullable Integer>(4);
        var binding = Binding.of(Integer.class, stored::get, stored::set, () -> {});
        var navigation = Navigation.of(2);
        AtlantisUI.open(player, new SlotPage("Slot", binding, 2, null).bar()
                .choice("Standard Place", "The place of the kit", Items.COMPASS, null)
                .choice("Hidden", "No button", Items.BARRIER, -1)
        );

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> helper.assertValueEqual(EditorGameTest.name(player, navigation.back()), "Bar Slot 4", "bar slot at the place of Go Back"))
                .thenExecute(() -> helper.assertValueEqual(EditorGameTest.name(player, navigation.action(Navigation.BACK_COLUMN)), "Go Back", "Go Back in the action row"))
                .thenExecute(() -> EditorGameTest.click(player, navigation.nextPage()))
                .thenWaitUntil(() -> helper.assertValueEqual(stored.get(), Navigation.barSlot(8), "slot"))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.container(player).getSlot(navigation.nextPage()).getItem().hasFoil(), "the bar slot does not glow"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, navigation.action(0)))
                .thenWaitUntil(() -> helper.assertTrue(stored.get() == null, "the standard place did not set null"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, navigation.action(1)))
                .thenWaitUntil(() -> helper.assertTrue(Objects.equals(stored.get(), -1), "Hidden did not set -1"))
                .thenSucceed();
    }

    /**
     * Checks that a slot page keeps the old value and tells the player when its validator refuses a click, and takes a
     * click that the validator allows.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aSlotPageRefusesAPickOfTheValidator(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var stored = new java.util.concurrent.atomic.AtomicReference<@Nullable Integer>(4);
        var binding = Binding.of(Integer.class, stored::get, stored::set, () -> {});
        AtlantisUI.open(player, new SlotPage("Slot", binding, 2, null).validator(slot -> Objects.equals(slot, 7) ? "Another button is in Slot 7!" : null));

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> GameTestConnections.sent(player))
                .thenExecute(() -> EditorGameTest.click(player, 7))
                .thenWaitUntil(() -> helper.assertTrue(GameTestConnections.sent(player).stream()
                        .anyMatch(packet -> packet instanceof ClientboundSystemChatPacket chat && chat.content().getString().contains("Another button is in Slot 7!")), "no refusal message"))
                .thenExecute(() -> helper.assertValueEqual(stored.get(), 4, "slot after the refused pick"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, 8))
                .thenWaitUntil(() -> helper.assertValueEqual(stored.get(), 8, "slot after the allowed pick"))
                .thenSucceed();
    }

    /**
     * Checks that a settings page puts its fields on two pages, that a toggle flips and saves, and that "Go Back" from
     * a field page opens the settings on the page of the field.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aSettingsPageKeepsItsPageAfterGoBack(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var values = new Values();
        var saves = new AtomicInteger();
        var settings = new Settings(values, saves);
        AtlantisUI.open(player, settings);

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> helper.assertValueEqual(EditorGameTest.name(player, SIX_ROWS.nextPage()), "Next Page", "next page button"))
                .thenExecute(() -> EditorGameTest.click(player, 0))
                .thenWaitUntil(() -> helper.assertTrue(values.enabled, "the toggle did not flip"))
                .thenExecute(() -> helper.assertValueEqual(saves.get(), 1, "saves"))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.container(player).getSlot(0).getItem().is(Items.LIME_STAINED_GLASS_PANE), "the toggle does not show Yes"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, SIX_ROWS.nextPage()))
                .thenWaitUntil(() -> helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 1, "page of the settings"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, 0))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.page(player) instanceof NumberPage<?>, "the number page did not open"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, ONE_ROW.back()))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.page(player) == settings, "the settings did not open again"))
                .thenWaitUntil(() -> helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 1, "page after Go Back"))
                .thenSucceed();
    }

    /**
     * Checks that a group opens as a settings page with the path as its title and the rows that it needs, that a
     * toggle in it flips and saves, that "Go Back" returns to the parent, and that the parent shows the new value in
     * the summary of the group. A group with one setting shows that setting in its place.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aGroupOpensItsPageAndShowsTheNewValue(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var reference = PlayerReference.get(player);
        var values = new Values();
        var saves = new AtomicInteger();
        var target = Binding.target(values, saves::incrementAndGet);
        var settings = SettingsPage.of("Gym Data", null, 2, (page, fields) -> {
            fields.group("Battle", (group, battle) -> {
                battle.toggle("Enabled", target.field("enabled"));
                battle.number("Delay", target.field("delay")).unit("tick", "ticks");
            });
            fields.group("Badge", (group, badge) -> badge.number("Amount", target.field("amount")));
        });
        AtlantisUI.open(player, settings);

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> {
                    helper.assertValueEqual(EditorGameTest.name(player, 0), "Battle", "group");
                    helper.assertValueEqual(EditorGameTest.lore(player, 0), List.of("Enabled: No", "Delay: 20 ticks"), "summary");
                    helper.assertValueEqual(EditorGameTest.name(player, 1), "Amount", "the one setting of a group");
                    EditorGameTest.click(player, 0);
                })
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.page(player) instanceof SettingsPage group && group != settings, "the group did not open"))
                .thenExecute(() -> {
                    var group = (SettingsPage) Objects.requireNonNull(EditorGameTest.page(player));
                    helper.assertValueEqual(TextUtils.plain(group.options(reference).title()), "Gym Data > Battle", "title");
                    helper.assertValueEqual(group.options(reference).rows(), 1, "rows");
                    helper.assertTrue(group.parent() == settings, "the parent is not the settings");
                })
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, 0))
                .thenWaitUntil(() -> helper.assertTrue(values.enabled, "the toggle did not flip"))
                .thenWaitUntil(() -> helper.assertValueEqual(EditorGameTest.lore(player, 0), List.of("Yes"), "toggle after the click"))
                .thenExecute(() -> helper.assertValueEqual(saves.get(), 1, "saves"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, ONE_ROW.back()))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.page(player) == settings, "Go Back did not open the settings"))
                .thenWaitUntil(() -> helper.assertValueEqual(EditorGameTest.lore(player, 0), List.of("Enabled: Yes", "Delay: 20 ticks"), "summary after the change"))
                .thenSucceed();
    }

    /**
     * Checks that a button of the addon in a settings page keeps the page of the settings, so that "Go Back" from the
     * page that it opens returns to that page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anOwnFieldButtonKeepsThePageOfTheSettings(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var values = new Values();
        var settings = new Settings(values, new AtomicInteger()).ownButton();
        AtlantisUI.open(player, settings);

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, SIX_ROWS.nextPage()))
                .thenWaitUntil(() -> helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 1, "page of the settings"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, 1))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.page(player) instanceof NumberPage<?>, "the page of the button did not open"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, ONE_ROW.back()))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.page(player) == settings, "the settings did not open again"))
                .thenWaitUntil(() -> helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 1, "page after Go Back"))
                .thenSucceed();
    }

    /**
     * Checks that a confirmed button arms on the first click, and runs its action only on a second click.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aConfirmedButtonRunsOnTheSecondClick(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var runs = new AtomicInteger();
        var armedAt = new AtomicLong();
        var button = ConfirmedButtons.confirmed(Button.builder().name("Delete").item(Items.BARRIER).index(4), click -> runs.incrementAndGet());
        AtlantisUI.open(player, AtlantisUI.createPage(PageOptions.builder().rows(1).build(), button.build()));

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, 4))
                .thenWaitUntil(() -> helper.assertValueEqual(EditorGameTest.name(player, 4), "Click again to confirm", "armed name"))
                .thenExecute(() -> {
                    helper.assertValueEqual(runs.get(), 0, "runs after one click");
                    armedAt.set(System.currentTimeMillis());
                })
                .thenWaitUntil(() -> helper.assertTrue(System.currentTimeMillis() - armedAt.get() >= 300, "waiting past the double click delay"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, 4))
                .thenWaitUntil(() -> helper.assertValueEqual(runs.get(), 1, "runs after the second click"))
                .thenWaitUntil(() -> helper.assertValueEqual(EditorGameTest.name(player, 4), "Delete", "name after the action"))
                .thenSucceed();
    }

    /**
     * Checks that confirmed buttons show the texts that an addon gives: the lore line and the armed name of a confirmed
     * button, and the lore line of a shift confirmed button, which runs only on a shift click.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void confirmedButtonsShowTheTextsOfTheAddon(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var runs = new AtomicInteger();
        var shiftRuns = new AtomicInteger();
        var confirmed = ConfirmedButtons.confirmed(Button.builder().name("Leave").item(Items.BARRIER).index(4), "Zweimal klicken", "Nochmal klicken", click -> runs.incrementAndGet());
        var shift = ConfirmedButtons.shiftConfirmed(Button.builder().name("Remove").item(Items.PAPER).index(5), "Umschalt-Klick", click -> shiftRuns.incrementAndGet());
        AtlantisUI.open(player, AtlantisUI.createPage(PageOptions.builder().rows(1).build(), confirmed.build(), shift.build()));

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> {
                    helper.assertValueEqual(EditorGameTest.lore(player, 4), List.of("Zweimal klicken"), "lore of the confirmed button");
                    helper.assertValueEqual(EditorGameTest.lore(player, 5), List.of("Umschalt-Klick"), "lore of the shift confirmed button");
                    EditorGameTest.click(player, 4);
                    EditorGameTest.click(player, 5);
                })
                .thenWaitUntil(() -> helper.assertValueEqual(EditorGameTest.name(player, 4), "Nochmal klicken", "armed name"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> {
                    helper.assertValueEqual(runs.get(), 0, "runs after one click");
                    helper.assertValueEqual(shiftRuns.get(), 0, "runs after a plain click");
                    EditorGameTest.click(player, 5, 0, ClickType.QUICK_MOVE);
                })
                .thenWaitUntil(() -> helper.assertValueEqual(shiftRuns.get(), 1, "runs after a shift click"))
                .thenSucceed();
    }

    /**
     * Checks that a list page moves an entry earlier on a right click, removes one on a shift click, and adds one at
     * the end, with a save for each change.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aListPageMovesRemovesAndAdds(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var values = new Values();
        var saves = new AtomicInteger();
        Binding<List<String>> names = Binding.field(values, "names", saves::incrementAndGet);
        var page = new ListPage<>("Names", names, name -> Button.builder().name(name).item(Items.PAPER), null)
                .reorderable()
                .removable()
                .adds(() -> "d");
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, 1, 1, ClickType.PICKUP))
                .thenWaitUntil(() -> helper.assertValueEqual(values.names, List.of("b", "a", "c"), "names after a right click"))
                .thenWaitUntil(() -> helper.assertValueEqual(EditorGameTest.name(player, 0), "b", "first entry"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, 2, 0, ClickType.QUICK_MOVE))
                .thenWaitUntil(() -> helper.assertValueEqual(values.names, List.of("b", "a"), "names after a shift click"))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.container(player).getSlot(2).getItem().isEmpty(), "the removed entry still shows"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, SIX_ROWS.action(0)))
                .thenWaitUntil(() -> helper.assertValueEqual(values.names, List.of("b", "a", "d"), "names after Add"))
                .thenExecute(() -> helper.assertValueEqual(saves.get(), 3, "saves"))
                .thenSucceed();
    }

    /**
     * Checks that a shift click on an entry of a list page runs the removal of the addon, and that a control of the
     * addon in the last row runs its click.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aListPageRunsTheRemovalAndControlsOfTheAddon(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var values = new Values();
        Binding<List<String>> names = Binding.field(values, "names", () -> {});
        List<String> removed = new ArrayList<>();
        var page = new ListPage<>("Names", names, name -> Button.builder().name(name).item(Items.PAPER), null)
                .removable(name -> {
                    removed.add(name);
                    values.names = new ArrayList<>(List.of("b", "c"));
                })
                .controls((list, viewer, buttons) -> buttons.collect(Button.builder()
                        .name("Clear")
                        .item(Items.BARRIER)
                        .index(46)
                        .sync()
                        .onClick(click -> {
                            names.set(new ArrayList<>());
                            list.refresh(click.player());
                        })
                ));
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> helper.assertValueEqual(EditorGameTest.name(player, 46), "Clear", "control"))
                .thenExecute(() -> EditorGameTest.click(player, 0, 0, ClickType.QUICK_MOVE))
                .thenWaitUntil(() -> helper.assertValueEqual(removed, List.of("a"), "removed by the addon"))
                .thenWaitUntil(() -> helper.assertValueEqual(EditorGameTest.name(player, 0), "b", "first entry after the removal"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, 46))
                .thenWaitUntil(() -> helper.assertValueEqual(values.names, List.of(), "names after the control"))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.container(player).getSlot(0).getItem().isEmpty(), "an entry still shows"))
                .thenSucceed();
    }

    /**
     * Checks that a page gate shows a barrier in place of the page, and that a field gate shows a barrier in place of
     * the field.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void gatesShowABarrierWithoutTheNode(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var values = new Values();
        Binding<Integer> amount = Binding.field(values, "amount", () -> {});
        var gated = new NumberPage<>("Amount", amount, null);
        gated.requires("atlantis.test.editor.denied", PermissionDefault.NONE);
        var settings = new Settings(values, new AtomicInteger()).gateToggle();
        AtlantisUI.open(player, gated);

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> {
                    helper.assertValueEqual(EditorGameTest.name(player, 4), "No Permission", "barrier of the page");
                    helper.assertTrue(EditorGameTest.container(player).getSlot(5).getItem().isEmpty(), "a step shows without the node");
                    helper.assertValueEqual(EditorGameTest.name(player, ONE_ROW.back()), "Go Back", "back button");
                    AtlantisUI.open(player, settings);
                })
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.page(player) == settings, "the settings did not open"))
                .thenWaitUntil(() -> helper.assertValueEqual(EditorGameTest.name(player, 0), "No Permission", "barrier of the field"))
                .thenSucceed();
    }

    /**
     * Checks that a click on a gated page is refused after the player loses the permission while the page is open: the
     * value stays, nothing is saved, the player gets the message, and the page closes, because no page above it is
     * left.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aClickIsRefusedAfterThePermissionIsTaken(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestPlayers.op(player);
        var values = new Values();
        var saves = new AtomicInteger();
        var page = new NumberPage<>("Amount", Binding.<Integer>field(values, "amount", saves::incrementAndGet), null);
        page.requires(GATE, PermissionDefault.GAMEMASTER);
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> {
                    helper.assertValueEqual(EditorGameTest.name(player, 5), "+1", "step with the permission");
                    GameTestPlayers.deop(player);
                    GameTestConnections.sent(player);
                    EditorGameTest.click(player, 5);
                })
                .thenWaitUntil(() -> EditorGameTest.assertRefusal(helper, player))
                .thenWaitUntil(() -> helper.assertTrue(AtlantisUI.currentContainer(player) == null, "the page did not close"))
                .thenExecute(() -> {
                    helper.assertValueEqual(values.amount, 3, "value after the refused step");
                    helper.assertValueEqual(saves.get(), 0, "saves");
                })
                .thenSucceed();
    }

    /**
     * Checks that the answer to the prompt of a gated page is refused if the player loses the permission while the
     * prompt waits: the value stays and nothing is saved.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aPromptAnswerIsRefusedAfterThePermissionIsTaken(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestPlayers.op(player);
        var values = new Values();
        var saves = new AtomicInteger();
        var page = new NumberPage<>("Amount", Binding.<Integer>field(values, "amount", saves::incrementAndGet), null);
        page.requires(GATE, PermissionDefault.GAMEMASTER);
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, 4))
                .thenWaitUntil(() -> helper.assertTrue(ChatPrompt.isWaiting(player.getUUID()), "the prompt does not wait"))
                .thenExecute(() -> {
                    GameTestPlayers.deop(player);
                    GameTestConnections.sent(player);
                    ChatPrompt.answer(player.getUUID(), "6");
                })
                .thenWaitUntil(() -> EditorGameTest.assertRefusal(helper, player))
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertValueEqual(values.amount, 3, "value after the refused answer");
                    helper.assertValueEqual(saves.get(), 0, "saves");
                    helper.assertTrue(AtlantisUI.currentContainer(player) == null, "a page opened after the refusal");
                })
                .thenSucceed();
    }

    /**
     * Checks that the player got the message of a refused change.
     *
     * @param helper the GameTest helper
     * @param player the player
     */
    private static void assertRefusal(GameTestHelper helper, ServerPlayer player) {
        helper.assertTrue(GameTestConnections.sent(player).stream()
                .anyMatch(packet -> packet instanceof ClientboundSystemChatPacket chat && chat.content().getString().equals("[Atlantis] You do not have permission to change this!")), "no refusal message");
    }

    /**
     * Checks that a click outside the screen keeps the page and closes it, and that {@link EditorHistory#reopen} opens
     * it again.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anOutsideClickKeepsThePageForLater(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var values = new Values();
        var page = new NumberPage<>("Amount", Binding.<Integer>field(values, "amount", () -> {}), null);
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX))
                .thenWaitUntil(() -> helper.assertTrue(EditorHistory.last(player.getUUID()) == page, "the page is not kept"))
                .thenWaitUntil(() -> helper.assertTrue(AtlantisUI.currentContainer(player) == null, "the page did not close"))
                .thenExecute(() -> helper.assertTrue(EditorHistory.reopen(PlayerReference.get(player)) == page, "nothing to reopen"))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.page(player) == page, "the kept page did not open"))
                .thenExecute(() -> helper.assertTrue(EditorHistory.last(player.getUUID()) == null, "the page is still kept"))
                .thenSucceed();
    }

    /**
     * Checks that {@link EditorHistory#reopen} opens the first page above a kept page whose permission the player
     * lost, and forgets the kept page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aKeptPageWithoutThePermissionOpensThePageAboveIt(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestPlayers.op(player);
        var values = new Values();
        var start = SettingsPage.of("Start", null, 1, (settings, fields) -> {});
        var page = new NumberPage<>("Amount", Binding.<Integer>field(values, "amount", () -> {}), start);
        page.requires(GATE, PermissionDefault.GAMEMASTER);
        EditorHistory.remember(PlayerReference.get(player), page);
        GameTestPlayers.deop(player);

        helper.startSequence()
                .thenExecute(() -> helper.assertTrue(EditorHistory.reopen(PlayerReference.get(player)) == start, "the page above did not open"))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.page(player) == start, "the page above is not shown"))
                .thenExecute(() -> helper.assertTrue(EditorHistory.last(player.getUUID()) == null, "the page is still kept"))
                .thenSucceed();
    }

    /**
     * Checks that {@code askThen} from the "Add" action of a list does not open the list again after the answer, and
     * that {@code ask} from outside the page opens it again.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aPromptReturnsToThePageOnlyWithAsk(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var reference = PlayerReference.get(player);
        var values = new Values();
        List<String> answers = new ArrayList<>();
        var prompt = ChatPrompt.builder().build();
        var page = new ListPage<>("Names", Binding.<List<String>>field(values, "names", () -> {}), name -> Button.builder().name(name).item(Items.PAPER), null);
        page.onAdd(clicker -> page.askThen(clicker, prompt, answers::add));
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, SIX_ROWS.action(0)))
                .thenWaitUntil(() -> helper.assertTrue(ChatPrompt.isWaiting(player.getUUID()), "the prompt does not wait"))
                .thenExecute(() -> helper.assertTrue(AtlantisUI.currentContainer(player) == null, "the page did not close"))
                .thenExecute(() -> ChatPrompt.answer(player.getUUID(), "first"))
                .thenWaitUntil(() -> helper.assertValueEqual(answers, List.of("first"), "answers after askThen"))
                .thenIdle(5)
                .thenExecute(() -> helper.assertTrue(AtlantisUI.currentContainer(player) == null, "askThen opened the page again"))
                .thenExecute(() -> page.ask(reference, prompt, answers::add))
                .thenWaitUntil(() -> helper.assertTrue(ChatPrompt.isWaiting(player.getUUID()), "the second prompt does not wait"))
                .thenExecute(() -> ChatPrompt.answer(player.getUUID(), "second"))
                .thenWaitUntil(() -> helper.assertValueEqual(answers, List.of("first", "second"), "answers after ask"))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.page(player) == page, "ask did not open the page again"))
                .thenSucceed();
    }

    /**
     * Checks on a list page and a number page that the chest rows hold only content, with entries in the last chest
     * row, that "Add" is in the action row and the page buttons and "Go Back" are on the navigation bar, and that they
     * work there. The number page has one row, with its value in the middle.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void kitPagesHaveTheirNavigationBelowTheChest(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var values = new Values();
        values.names = new ArrayList<>(IntStream.range(0, 60).mapToObj(Integer::toString).toList());
        var number = new NumberPage<>("Amount", Binding.<Integer>field(values, "amount", () -> {}), null);
        var list = new ListPage<>("Names", Binding.<List<String>>field(values, "names", () -> {}), name -> Button.builder().name(name).item(Items.PAPER), number)
                .adds(() -> "new");
        AtlantisUI.open(player, list);

        helper.startSequence()
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> {
                    EditorGameTest.assertNoNavigationInChest(helper, player);
                    helper.assertValueEqual(EditorGameTest.name(player, 53), "53", "entry in the last chest row");
                    helper.assertValueEqual(EditorGameTest.name(player, SIX_ROWS.action(0)), "Add", "Add");
                    helper.assertValueEqual(EditorGameTest.name(player, SIX_ROWS.back()), "Go Back", "Go Back");
                    helper.assertValueEqual(EditorGameTest.name(player, SIX_ROWS.nextPage()), "Next Page", "next page button");
                    helper.assertTrue(EditorGameTest.container(player).getSlot(SIX_ROWS.previousPage()).getItem().isEmpty(), "a previous page button on the first page");
                    EditorGameTest.click(player, SIX_ROWS.nextPage());
                })
                .thenWaitUntil(() -> helper.assertValueEqual(EditorGameTest.name(player, SIX_ROWS.previousPage()), "Previous Page", "previous page button"))
                .thenExecute(() -> helper.assertValueEqual(EditorGameTest.name(player, 0), "54", "first entry of the second page"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> EditorGameTest.click(player, SIX_ROWS.back()))
                .thenWaitUntil(() -> helper.assertTrue(EditorGameTest.page(player) == number, "Go Back did not open the parent"))
                .thenWaitUntil(() -> EditorGameTest.unlocked(player))
                .thenExecute(() -> {
                    EditorGameTest.assertNoNavigationInChest(helper, player);
                    helper.assertValueEqual(EditorGameTest.name(player, ONE_ROW.back()), "Go Back", "Go Back of the number page");
                    helper.assertValueEqual(EditorGameTest.container(player).atlantisInventory().options().rows(), 1, "rows of the number page");
                    helper.assertValueEqual(EditorGameTest.name(player, 4), "3", "value of the number page");
                    EditorGameTest.click(player, ONE_ROW.back());
                })
                .thenWaitUntil(() -> helper.assertTrue(AtlantisUI.currentContainer(player) == null, "Go Back without a parent did not close"))
                .thenSucceed();
    }

    /**
     * Fails the test if the open page has a navigation button in its chest rows, on any page of any group.
     *
     * @param helper the GameTest helper
     * @param player the player
     */
    private static void assertNoNavigationInChest(GameTestHelper helper, ServerPlayer player) {
        var inventory = EditorGameTest.container(player).atlantisInventory();
        var navigation = inventory.options().navigation();
        List<Integer> misplaced = new ArrayList<>();
        inventory.buttons().forEachButton(0, (counter, button, group, page) -> {
            if (button != null && button.isNavigation() && navigation.isInChest(button.index())) {
                misplaced.add(button.index());
            }
            return counter + 1;
        });
        helper.assertTrue(misplaced.isEmpty(), "navigation buttons in the chest rows: " + misplaced);
    }

    /**
     * Clicks a slot of the open page.
     *
     * @param player the player
     * @param slot the slot
     * @param button the mouse button: 0 for left, 1 for right
     * @param type the click type, such as {@link ClickType#QUICK_MOVE} for a shift click
     */
    private static void click(ServerPlayer player, int slot, int button, ClickType type) {
        EditorGameTest.container(player).clicked(slot, button, type, player);
    }

    /**
     * Clicks a slot of the open page with the left mouse button.
     *
     * @param player the player
     * @param slot the slot
     */
    private static void click(ServerPlayer player, int slot) {
        EditorGameTest.container(player).clicked(slot, 0, ClickType.PICKUP, player);
    }

    /**
     * Gets the name of the item in a slot of the open page.
     *
     * @param player the player
     * @param slot the slot
     * @return the plain name
     */
    private static String name(ServerPlayer player, int slot) {
        return EditorGameTest.container(player).getSlot(slot).getItem().getHoverName().getString();
    }

    /**
     * Gets the lore of the item in a slot of the open page.
     *
     * @param player the player
     * @param slot the slot
     * @return the plain lines, or an empty list if the item has no lore
     */
    private static List<String> lore(ServerPlayer player, int slot) {
        var lore = EditorGameTest.container(player).getSlot(slot).getItem().get(DataComponents.LORE);
        return lore == null ? List.of() : lore.lines().stream().map(Component::getString).toList();
    }

    /**
     * Gets the open page.
     *
     * @param player the player
     * @return the page, or {@code null} if no Atlantis page is open
     */
    private static @Nullable Page page(ServerPlayer player) {
        var container = AtlantisUI.currentContainer(player);
        return container == null ? null : container.atlantisInventory().page();
    }

    /**
     * Checks that a page is open and takes clicks.
     *
     * @param player the player
     */
    private static void unlocked(ServerPlayer player) {
        EditorGameTest.container(player);
        if (AtlantisUI.LOCKED.contains(player.getUUID())) {
            throw new GameTestAssertException("player is locked");
        }
    }

    /**
     * Gets the open container.
     *
     * @param player the player
     * @return the container
     */
    private static AtlantisContainerMenuInternal container(ServerPlayer player) {
        var container = AtlantisUI.currentContainer(player);
        if (container == null) {
            throw new GameTestAssertException("no page is open");
        }
        return container;
    }

    /**
     * The values that the pages edit.
     */
    private static final class Values {

        private int amount = 3;
        private int slot;
        private boolean enabled;
        private long delay = 20;
        private List<String> names = new ArrayList<>(List.of("a", "b", "c"));
    }

    /**
     * A settings page with a toggle, 53 gaps, and a number that the gaps push to slot 0 of the second page.
     */
    private static final class Settings extends SettingsPage {

        private final Values values;
        private final AtomicInteger saves;
        private boolean gated;
        private boolean ownButton;

        /**
         * Creates the page.
         *
         * @param values the values
         * @param saves counts the saves
         */
        private Settings(Values values, AtomicInteger saves) {
            super("Settings", null);
            this.values = values;
            this.saves = saves;
        }

        /**
         * Adds a button of the addon after the number, which opens a number page with the settings as its parent.
         *
         * @return this page
         */
        private Settings ownButton() {
            this.ownButton = true;
            return this;
        }

        /**
         * Gates the toggle with a node that no player has.
         *
         * @return this page
         */
        private Settings gateToggle() {
            this.gated = true;
            return this;
        }

        @Override
        protected void addFields(PlayerReference player, EditorFields fields) {
            var target = Binding.target(this.values, this.saves::incrementAndGet);
            var toggle = fields.toggle("Enabled", target.field("enabled"));
            if (this.gated) {
                toggle.requires("atlantis.test.editor.denied", PermissionDefault.NONE);
            }

            for (var i = 0; i < 53; i++) {
                fields.gap();
            }

            fields.number("Delay", target.field("delay")).min(0);
            if (this.ownButton) {
                fields.button(Button.builder()
                        .name("Own")
                        .item(Items.PAPER)
                        .sync()
                        .onClick(click -> AtlantisUI.open(click.player(), new NumberPage<>("Amount", target.<Integer>field("amount"), this)))
                );
            }
        }
    }
}
