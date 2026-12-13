package de.waterdu.atlantis.gametest.ui;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.meta.PageEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.self.decoration.DecorationEditor;
import de.waterdu.atlantis.self.decoration.DecorationPalette;
import de.waterdu.atlantis.ui.api.AtlantisPage;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.Click;
import de.waterdu.atlantis.ui.api.Decorations;
import de.waterdu.atlantis.ui.api.Layout;
import de.waterdu.atlantis.ui.api.Navigation;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.ui.api.PageOptions;
import de.waterdu.atlantis.ui.internal.AtlantisContainerMenuInternal;
import de.waterdu.atlantis.ui.internal.AtlantisInventoryInternal;
import de.waterdu.atlantis.ui.test.TestPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.text.Tags;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * AtlantisUI on a mock player. Atlantis builds pages and handles clicks on its shared thread pool. Every player join
 * also uses this pool for a blocking Mojang skin lookup. A GameTest server ticks without a throttle. Thus, the wait
 * for the pool lasts many ticks. The timeout covers approximately two minutes of these ticks.
 */
public final class AtlantisUIGameTest {

    private static final String BATCH = "atlantis_ui";
    private static final int TIMEOUT = 200000;

    /**
     * Prevents instantiation.
     */
    private AtlantisUIGameTest() {}

    /**
     * Checks that opening a chest page builds a menu with the correct rows and buttons, and sends an open screen
     * packet with the title.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void opensAChestPageWithItsRowsTitleAndButtons(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestConnections.sent(player);
        var page = AtlantisUI.createPage(
                PageOptions.builder().rows(2).title("Hello").build(),
                Button.builder().item(Items.DIAMOND).index(3).build()
        );

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> {
                    var menu = container(helper, player);
                    helper.assertTrue(menu.getType() == MenuType.GENERIC_9x2, "menu type is " + menu.getType());
                    helper.assertValueEqual(menu.atlantisInventory().getContainerSize(), 18, "container size");
                    helper.assertTrue(menu.atlantisInventory().getItem(3).is(Items.DIAMOND), "button not in slot 3");
                    var open = GameTestConnections.sent(player).stream()
                            .filter(ClientboundOpenScreenPacket.class::isInstance)
                            .map(ClientboundOpenScreenPacket.class::cast)
                            .findFirst()
                            .orElseThrow(() -> new GameTestAssertException("no open screen packet was sent"));
                    helper.assertValueEqual(open.getTitle().getString(), "Hello", "title");
                    helper.assertTrue(open.getType() == MenuType.GENERIC_9x2, "packet menu type");
                })
                .thenSucceed();
    }

    /**
     * Checks that every form factor and every chest size from one to six rows builds a menu of the correct type and
     * slot count. The lectern has no player inventory slots, as on the client.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void everyFormFactorBuildsItsMenu(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var factors = Map.ofEntries(
                Map.entry(PageOptions.FormFactor.FURNACE, MenuType.FURNACE),
                Map.entry(PageOptions.FormFactor.ENCHANTING_TABLE, MenuType.ENCHANTMENT),
                Map.entry(PageOptions.FormFactor.VILLAGER_TRADE, MenuType.MERCHANT),
                Map.entry(PageOptions.FormFactor.ANVIL, MenuType.ANVIL),
                Map.entry(PageOptions.FormFactor.CRAFTING_TABLE, MenuType.CRAFTING),
                Map.entry(PageOptions.FormFactor.DISPENSER, MenuType.GENERIC_3x3),
                Map.entry(PageOptions.FormFactor.BREWING_STAND, MenuType.BREWING_STAND),
                Map.entry(PageOptions.FormFactor.HOPPER, MenuType.HOPPER),
                Map.entry(PageOptions.FormFactor.BEACON, MenuType.BEACON),
                Map.entry(PageOptions.FormFactor.BLAST_FURNACE, MenuType.BLAST_FURNACE),
                Map.entry(PageOptions.FormFactor.GRINDSTONE, MenuType.GRINDSTONE),
                Map.entry(PageOptions.FormFactor.LECTERN, MenuType.LECTERN),
                Map.entry(PageOptions.FormFactor.LOOM, MenuType.LOOM),
                Map.entry(PageOptions.FormFactor.SHULKER_BOX, MenuType.SHULKER_BOX),
                Map.entry(PageOptions.FormFactor.SMITHING_TABLE, MenuType.SMITHING),
                Map.entry(PageOptions.FormFactor.SMOKER, MenuType.SMOKER),
                Map.entry(PageOptions.FormFactor.CARTOGRAPHY_TABLE, MenuType.CARTOGRAPHY_TABLE),
                Map.entry(PageOptions.FormFactor.STONECUTTER, MenuType.STONECUTTER)
        );
        for (var entry : factors.entrySet()) {
            var factor = entry.getKey();
            var page = AtlantisUI.createPage(PageOptions.builder().formFactor(factor).build());
            var inventory = new AtlantisInventoryInternal(page, player, factor.slots());
            var menu = new AtlantisContainerMenuInternal(inventory, player, 1);
            helper.assertTrue(menu.getType() == entry.getValue(), "menu type of " + entry.getValue());
            helper.assertValueEqual(inventory.getContainerSize(), factor.slots(), "slots of " + entry.getValue());
            helper.assertValueEqual(menu.slots.size(), factor.slots() + (factor.hasPlayerInventory() ? 36 : 0), "menu slots of " + entry.getValue());
        }

        for (var rows = 1; rows <= 6; rows++) {
            var page = AtlantisUI.createPage(PageOptions.builder().rows(rows).build());
            var inventory = new AtlantisInventoryInternal(page, player, rows * 9);
            var menu = new AtlantisContainerMenuInternal(inventory, player, 1);
            helper.assertValueEqual(inventory.getContainerSize(), rows * 9, "slots of " + rows + " rows");
            helper.assertValueEqual(menu.slots.size(), rows * 9 + 36, "menu slots of " + rows + " rows");
        }

        helper.succeed();
    }

    /**
     * Checks that options from {@link UEvent#CONSTRUCT_PAGE} with the same number of slots are used for the page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void constructPageCanChangeTheOptions(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = AtlantisUI.createPage(PageOptions.builder().rows(3).build());
        listen(UEvent.CONSTRUCT_PAGE, player, payload -> payload.setOptions(PageOptions.builder().rows(3).draggable(true).build()));

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> helper.assertTrue(container(helper, player).atlantisInventory().options().isDraggable(), "the new options were ignored"))
                .thenSucceed();
    }

    /**
     * Checks that options from {@link UEvent#CONSTRUCT_PAGE} that change the number of slots are ignored.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void constructPageCannotChangeTheSize(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = AtlantisUI.createPage(PageOptions.builder().rows(3).build());
        listen(UEvent.CONSTRUCT_PAGE, player, payload -> payload.setOptions(PageOptions.builder().rows(6).draggable(true).build()));

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> {
                    var options = container(helper, player).atlantisInventory().options();
                    helper.assertValueEqual(options.rows(), 3, "rows");
                    helper.assertFalse(options.isDraggable(), "options with a new size were used");
                })
                .thenSucceed();
    }

    /**
     * Checks that a listener that cancels {@link UEvent#CONSTRUCT_PAGE} stops the page from opening.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void cancellingConstructPageBlocksTheOpen(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = AtlantisUI.createPage(PageOptions.builder().build());
        var fired = new AtomicBoolean();
        listen(UEvent.CONSTRUCT_PAGE, player, payload -> {
            fired.set(true);
            payload.cancel();
        });

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(fired.get(), "CONSTRUCT_PAGE did not fire"))
                .thenIdle(10)
                .thenExecute(() -> helper.assertTrue(player.containerMenu == player.inventoryMenu, "the page opened"))
                .thenSucceed();
    }

    /**
     * Checks that a button that a {@link UEvent#CONSTRUCT_PAGE} listener adds shows in the open page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void constructPageCanAddButtons(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = AtlantisUI.createPage(PageOptions.builder().build());
        listen(UEvent.CONSTRUCT_PAGE, player, payload -> payload.addButton(Button.builder().item(Items.EMERALD).index(4).build()));

        AtlantisUI.open(player, page);

        helper.succeedWhen(() -> helper.assertTrue(container(helper, player).atlantisInventory().getItem(4).is(Items.EMERALD), "added button missing"));
    }

    /**
     * Checks that a page opened with {@code waitForScreen} is queued while another screen is open, and opens when that
     * screen closes.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void waitForScreenOpensOnceTheCurrentScreenCloses(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var other = new ChestMenu(MenuType.GENERIC_9x1, 7, player.getInventory(), new SimpleContainer(9), 1);
        player.containerMenu = other;
        var page = AtlantisUI.createPage(PageOptions.builder().build());

        AtlantisUI.open(player, page, true);

        helper.startSequence()
                .thenExecute(() -> helper.assertTrue(AtlantisUI.FUTURE_OPEN.get(player.getUUID()) == page, "page not queued"))
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(player.containerMenu == other, "page opened over another screen");
                    player.containerMenu = player.inventoryMenu;
                })
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> helper.assertFalse(AtlantisUI.FUTURE_OPEN.containsKey(player.getUUID()), "page still queued"))
                .thenSucceed();
    }

    /**
     * Checks that a page that waits to open is found and dropped by kind, that a dropped page does not open when the
     * other screen closes, and that the open page is found too.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aWaitingPageCanBeDropped(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var other = new ChestMenu(MenuType.GENERIC_9x1, 7, player.getInventory(), new SimpleContainer(9), 1);
        player.containerMenu = other;
        var page = AtlantisUI.createPage(PageOptions.builder().build());
        var kept = AtlantisUI.createPage(PageOptions.builder().build());

        AtlantisUI.open(player, page, true);

        helper.startSequence()
                .thenExecute(() -> {
                    helper.assertTrue(AtlantisUI.waitingPage(player) == page, "page not waiting");
                    helper.assertTrue(AtlantisUI.isOpenOrWaiting(player, page::equals), "the waiting page is not found");
                    helper.assertTrue(AtlantisUI.openPage(player) == null, "a vanilla menu has a page");
                    helper.assertFalse(AtlantisUI.dropWaiting(player, kept::equals), "a page that the filter refuses was dropped");
                    helper.assertTrue(AtlantisUI.waitingPage(player) == page, "the page stopped waiting");
                    helper.assertTrue(AtlantisUI.dropWaiting(player, page::equals), "the page was not dropped");
                    helper.assertTrue(AtlantisUI.waitingPage(player) == null, "the page still waits");
                    helper.assertFalse(AtlantisUI.isOpenOrWaiting(player, page::equals), "the dropped page is found");
                    player.containerMenu = player.inventoryMenu;
                })
                .thenIdle(10)
                .thenExecute(() -> helper.assertTrue(AtlantisUI.openPage(player) == null, "the dropped page opened"))
                .thenExecute(() -> AtlantisUI.open(player, kept))
                .thenWaitUntil(() -> helper.assertTrue(AtlantisUI.openPage(player) == kept, "the page did not open"))
                .thenExecute(() -> helper.assertTrue(AtlantisUI.isOpenOrWaiting(player, kept::equals), "the open page is not found"))
                .thenExecute(() -> helper.assertFalse(AtlantisUI.dropWaiting(player, kept::equals), "the open page was dropped"))
                .thenSucceed();
    }

    /**
     * Checks that configured decorations show in the page and that {@link UEvent#DECORATE_PAGE} fires.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void decorationsAreAppliedAndDecoratePageFires(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        Atlantis.CONFIG.put(new Decorations(DecoratedPage.class.getName(), Map.of(5, ConfigurableItemStack.of(Items.GOLD_BLOCK))));
        AtlantisData.mapDecorations();
        var fired = new AtomicBoolean();
        listen(UEvent.DECORATE_PAGE, player, payload -> fired.set(true));

        AtlantisUI.open(player, new DecoratedPage());

        helper.succeedWhen(() -> {
            helper.assertTrue(fired.get(), "DECORATE_PAGE did not fire");
            helper.assertTrue(container(helper, player).atlantisInventory().getItem(5).is(Items.GOLD_BLOCK), "decoration missing");
        });
    }

    /**
     * Checks that a decoration does not hide a button of another group at the same index, and still fills an index
     * that no group uses.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void decorationsDoNotHideButtonsOfOtherGroups(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        Atlantis.CONFIG.put(new Decorations(GroupedDecoratedPage.class.getName(), Map.of(
                1, ConfigurableItemStack.of(Items.GOLD_BLOCK),
                2, ConfigurableItemStack.of(Items.GOLD_BLOCK)
        )));
        AtlantisData.mapDecorations();

        AtlantisUI.open(player, new GroupedDecoratedPage());

        helper.succeedWhen(() -> {
            var inventory = container(helper, player).atlantisInventory();
            helper.assertTrue(inventory.getItem(1).is(Items.DIAMOND), "decoration hid the button of group 1");
            helper.assertTrue(inventory.getItem(2).is(Items.GOLD_BLOCK), "decoration missing from the unused slot");
        });
    }

    /**
     * Checks that a decoration that a {@link UEvent#DECORATE_PAGE} listener adds stays on that open only.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anAddedDecorationStaysOnThatOpenOnly(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        Atlantis.CONFIG.put(new Decorations(DecoratedPage.class.getName(), Map.of(5, ConfigurableItemStack.of(Items.GOLD_BLOCK))));
        AtlantisData.mapDecorations();
        var added = new AtomicBoolean();
        listen(UEvent.DECORATE_PAGE, player, payload -> {
            if (added.compareAndSet(false, true)) {
                payload.addDecoration(Button.builder().index(7).item(ConfigurableItemStack.of(Items.DIAMOND), 1).build());
            }
        });

        var first = new AtomicReference<AbstractContainerMenu>();

        AtlantisUI.open(player, new DecoratedPage());

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(container(helper, player).atlantisInventory().getItem(7).is(Items.DIAMOND), "added decoration missing"))
                .thenExecute(() -> {
                    first.set(player.containerMenu);
                    AtlantisUI.open(player, new DecoratedPage());
                })
                .thenWaitUntil(() -> helper.assertTrue(player.containerMenu != first.get(), "the page did not open again"))
                .thenExecute(() -> helper.assertFalse(container(helper, player).atlantisInventory().getItem(7).is(Items.DIAMOND), "the decoration stayed for the next open"))
                .thenSucceed();
    }

    /**
     * Checks that a click on a button fires {@link UEvent#PRESS_PAGE} for that button and runs its left click action
     * once.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void clickingAButtonFiresPressPageAndRunsItsAction(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var clicks = new AtomicInteger();
        var pressed = new AtomicInteger(-1);
        var page = AtlantisUI.createPage(
                PageOptions.builder().build(),
                Button.builder().item(Items.STONE).index(2).onLeftClick(__ -> clicks.incrementAndGet()).build()
        );
        listen(UEvent.PRESS_PAGE, player, payload -> pressed.set(payload.button().index()));

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> container(helper, player).clicked(2, 0, ClickType.PICKUP, player))
                .thenWaitUntil(() -> helper.assertValueEqual(clicks.get(), 1, "left click actions"))
                .thenExecute(() -> helper.assertValueEqual(pressed.get(), 2, "PRESS_PAGE button"))
                .thenSucceed();
    }

    /**
     * Checks that the action of a button does not run when a listener cancels {@link UEvent#PRESS_PAGE}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void cancellingPressPageSuppressesTheAction(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var clicks = new AtomicInteger();
        var fired = new AtomicBoolean();
        var page = AtlantisUI.createPage(
                PageOptions.builder().build(),
                Button.builder().item(Items.STONE).index(2).onLeftClick(__ -> clicks.incrementAndGet()).build()
        );
        listen(UEvent.PRESS_PAGE, player, payload -> {
            fired.set(true);
            payload.cancel();
        });

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> container(helper, player).clicked(2, 0, ClickType.PICKUP, player))
                .thenWaitUntil(() -> helper.assertTrue(fired.get(), "PRESS_PAGE did not fire"))
                .thenIdle(10)
                .thenExecute(() -> helper.assertValueEqual(clicks.get(), 0, "actions of a cancelled press"))
                .thenSucceed();
    }

    /**
     * Checks that a second click within the double click delay runs the double click action. The test sets the delay
     * to one minute and restores it at the end.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void twoQuickClicksAreADoubleClick(GameTestHelper helper) {
        var settings = Settings.get();
        var delay = settings.getDoubleClickDelay();
        settings.setDoubleClickDelay(TimeUnit.MINUTES.toMillis(1));
        var player = GameTestPlayers.mock(helper);
        var doubles = new AtomicInteger();
        var singles = new AtomicInteger();
        var singleClickedAt = new AtomicLong();
        var page = AtlantisUI.createPage(
                PageOptions.builder().build(),
                Button.builder().item(Items.STONE).index(0)
                        .onLeftClick(__ -> {
                            singleClickedAt.set(System.currentTimeMillis());
                            singles.incrementAndGet();
                        })
                        .onLeftDoubleClick(__ -> doubles.incrementAndGet())
                        .build()
        );

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> container(helper, player).clicked(0, 0, ClickType.PICKUP, player))
                .thenWaitUntil(() -> helper.assertValueEqual(singles.get(), 1, "single clicks"))
                .thenWaitUntil(() -> helper.assertTrue(System.currentTimeMillis() - singleClickedAt.get() >= 250, "waiting for the click's lock"))
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> container(helper, player).clicked(0, 0, ClickType.PICKUP, player))
                .thenWaitUntil(() -> helper.assertValueEqual(doubles.get(), 1, "double clicks"))
                .thenExecute(() -> settings.setDoubleClickDelay(delay))
                .thenSucceed();
    }

    /**
     * Checks that a click outside the screen runs the {@code outsideScreenClick} action of the page options.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void clickingOutsideTheScreenRunsTheOption(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var outside = new AtomicInteger();
        var page = AtlantisUI.createPage(PageOptions.builder().outsideScreenClick(__ -> outside.incrementAndGet()).build());

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> container(helper, player).clicked(AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX, 0, ClickType.PICKUP, player))
                .thenWaitUntil(() -> helper.assertValueEqual(outside.get(), 1, "outside clicks"))
                .thenSucceed();
    }

    /**
     * Checks that the pagination methods of {@link AtlantisUI} move between pages, loop only when told to, and keep
     * each button group on its own page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void paginationMovesBetweenPages(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new PagedPage();

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> {
                    var inventory = container(helper, player).atlantisInventory();
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 0, "first page");
                    helper.assertTrue(inventory.getItem(0).is(PagedPage.ITEMS[0]), "page 0 shown");
                    helper.assertTrue(AtlantisUI.hasNextPage(player, 0), "has a next page");
                    helper.assertFalse(AtlantisUI.hasPrevPage(player, 0), "first page has a previous page");

                    helper.assertTrue(AtlantisUI.nextPage(player), "nextPage");
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 1, "after nextPage");
                })
                .thenWaitUntil(() -> helper.assertTrue(container(helper, player).atlantisInventory().getItem(0).is(PagedPage.ITEMS[1]), "page 1 shown"))
                .thenExecute(() -> {
                    helper.assertTrue(AtlantisUI.setPage(player, 2), "setPage");
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 2, "after setPage");
                    helper.assertFalse(AtlantisUI.nextPage(player, false), "nextPage past the end without looping");
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 2, "after a failed nextPage");
                    helper.assertTrue(AtlantisUI.nextPage(player, true), "looped nextPage");
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 0, "after a looped nextPage");

                    helper.assertTrue(AtlantisUI.prevPage(player, true), "looped prevPage");
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 2, "after a looped prevPage");
                    helper.assertTrue(AtlantisUI.changePage(player, 0, -2, false), "changePage");
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 0, "after changePage");

                    helper.assertTrue(AtlantisUI.nextPage(player, 1), "nextPage of group 1");
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 1), 1, "group 1 page");
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 0, "group 0 page after paging group 1");
                })
                .thenWaitUntil(() -> helper.assertTrue(container(helper, player).atlantisInventory().getItem(9).is(PagedPage.ITEMS[1]), "group 1 page 1 shown"))
                .thenSucceed();
    }

    /**
     * Checks that a page opens on its start page with the title of that page, that a change of page sends the new
     * title in the same menu, and that {@link AtlantisUI#setTitle(Player, Object)} sends a title that replaces the page
     * title.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void opensOnTheStartPageAndSendsThePageTitle(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestConnections.sent(player);
        var options = PageOptions.builder().rows(2).startPage(2).pageTitle(page -> "Page " + (page + 1)).build();
        var page = AtlantisUI.createPage(
                options,
                Button.builder().item(PagedPage.ITEMS[0]).index(0).page(0).build(),
                Button.builder().item(PagedPage.ITEMS[1]).index(0).page(1).build(),
                Button.builder().item(PagedPage.ITEMS[2]).index(0).page(2).build()
        );
        var titles = new ArrayList<ClientboundOpenScreenPacket>();
        var menu = new AtomicReference<AbstractContainerMenu>();

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> {
                    menu.set(player.containerMenu);
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 2, "start page");
                    helper.assertTrue(container(helper, player).atlantisInventory().getItem(0).is(PagedPage.ITEMS[2]), "start page shown");
                    helper.assertValueEqual(openScreens(player, titles).getFirst().getTitle().getString(), "Page 3", "start page title");
                    titles.clear();
                    helper.assertTrue(AtlantisUI.setPage(player, 0), "setPage");
                })
                .thenWaitUntil(() -> helper.assertValueEqual(lastTitle(player, titles), "Page 1", "title after setPage"))
                .thenExecute(() -> {
                    helper.assertTrue(player.containerMenu == menu.get(), "the page opened again");
                    helper.assertValueEqual(titles.getLast().getContainerId(), menu.get().containerId, "container ID of the title");
                    helper.assertTrue(container(helper, player).atlantisInventory().getItem(0).is(PagedPage.ITEMS[0]), "page 0 shown");
                    helper.assertTrue(AtlantisUI.setTitle(player, "Fixed"), "setTitle");
                })
                .thenWaitUntil(() -> helper.assertValueEqual(lastTitle(player, titles), "Fixed", "title after setTitle"))
                .thenExecute(() -> {
                    helper.assertFalse(container(helper, player).atlantisInventory().options().hasPageTitle(), "page title after setTitle");
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 0, "page after setTitle");
                })
                .thenSucceed();
    }

    /**
     * Checks that a start page after the last page opens the last page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aStartPageAfterTheLastPageOpensTheLastPage(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = AtlantisUI.createPage(
                PageOptions.builder().startPage(9).build(),
                Button.builder().item(PagedPage.ITEMS[0]).index(0).page(0).build(),
                Button.builder().item(PagedPage.ITEMS[1]).index(0).page(1).build()
        );

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> {
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 1, "start page");
                    helper.assertTrue(container(helper, player).atlantisInventory().getItem(0).is(PagedPage.ITEMS[1]), "last page shown");
                })
                .thenSucceed();
    }

    /**
     * Checks that {@link AtlantisUI#update(PlayerReference, Page)} keeps the current page, as the {@link Player}
     * overload does.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void updateWithAReferenceKeepsTheCurrentPage(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new PagedPage();

        var before = new AtomicReference<AbstractContainerMenu>();

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> {
                    helper.assertTrue(AtlantisUI.nextPage(player), "nextPage");
                    before.set(player.containerMenu);
                    AtlantisUI.update(PlayerReference.get(player), page);
                })
                .thenWaitUntil(() -> helper.assertTrue(player.containerMenu != before.get(), "the page did not open again"))
                .thenExecute(() -> helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 1, "page after update"))
                .thenSucceed();
    }

    /**
     * Checks that {@link AtlantisUI#refresh(PlayerReference, Page)} shows an open page again and keeps its current
     * page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void refreshShowsTheOpenPageAgain(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new PagedPage();
        var before = new AtomicReference<AbstractContainerMenu>();

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> {
                    helper.assertTrue(AtlantisUI.nextPage(player), "nextPage");
                    before.set(player.containerMenu);
                    helper.assertTrue(AtlantisUI.refresh(PlayerReference.get(player), page), "refresh of the open page");
                })
                .thenWaitUntil(() -> helper.assertTrue(player.containerMenu != before.get(), "the page did not show again"))
                .thenExecute(() -> {
                    helper.assertTrue(container(helper, player).atlantisInventory().page() == page, "the same page");
                    helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 1, "page after refresh");
                })
                .thenSucceed();
    }

    /**
     * Checks that {@link AtlantisUI#refresh(PlayerReference, Page)} never opens a page: not after the player closed
     * it, not while another page shows, and not when the player closes the page or opens another while the new
     * contents build.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void refreshOpensNoPageThatThePlayerLeft(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var first = new CountingPage();
        var second = new CountingPage();

        AtlantisUI.open(player, first);

        helper.startSequence()
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> {
                    helper.assertTrue(AtlantisUI.refresh(player, first), "refresh of the open page");
                    player.closeContainer();
                })
                .thenWaitUntil(() -> helper.assertValueEqual(first.builds.get(), 2, "builds of the first page"))
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(player.containerMenu == player.inventoryMenu, "a page opened after the close");
                    helper.assertFalse(AtlantisUI.refresh(player, first), "refresh of a closed page");
                    AtlantisUI.open(player, first);
                })
                .thenWaitUntil(() -> helper.assertValueEqual(first.builds.get(), 3, "builds of the first page"))
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> {
                    helper.assertTrue(AtlantisUI.refresh(player, first), "refresh of the open page");
                    AtlantisUI.open(player, second);
                })
                .thenWaitUntil(() -> helper.assertTrue(container(helper, player).atlantisInventory().page() == second, "the second page did not open"))
                .thenWaitUntil(() -> helper.assertValueEqual(first.builds.get(), 4, "builds of the first page"))
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(container(helper, player).atlantisInventory().page() == second, "the first page came back");
                    helper.assertFalse(AtlantisUI.refresh(player, first), "refresh of a page that another page replaced");
                })
                .thenIdle(5)
                .thenExecute(() -> helper.assertValueEqual(first.builds.get(), 4, "builds of the first page"))
                .thenSucceed();
    }

    /**
     * Checks that {@link Button#display} gives a new copy each time, does not keep the viewers as placeholder contexts,
     * and writes no Pixelmon tooltip tag when the button has no tooltip.
     *
     * @param helper the GameTest helper
     * @throws ReflectiveOperationException if the placeholder contexts cannot be read
     */
    @AtlantisGameTest(batch = BATCH)
    public static void displayGivesACopyAndKeepsNoViewers(GameTestHelper helper) throws ReflectiveOperationException {
        var button = Button.builder().item(ConfigurableItemStack.of(Items.STONE), 1).name("name").build();
        var first = PlayerReference.get(UUID.randomUUID());
        var second = PlayerReference.get(UUID.randomUUID());

        var shown = button.display(first);
        button.display(second);

        helper.assertTrue(shown != button.item(), "display gave the stack of the button");
        shown.setCount(5);
        helper.assertValueEqual(button.item().getCount(), 1, "count of the button after a change to the shown stack");
        helper.assertTrue(shown.get(DataComponents.CUSTOM_DATA) == null, "an empty tooltip wrote custom data");
        var contexts = Button.class.getDeclaredField("placeholderContexts");
        contexts.setAccessible(true);
        helper.assertTrue(((List<?>) contexts.get(button)).isEmpty(), "the viewers were kept as placeholder contexts");
        helper.succeed();
    }

    /**
     * Checks that {@link Button#display} shows a lore line without an italic style as not italic, and keeps the italic
     * of a line that sets it.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void displayShowsLoreNotItalicByDefault(GameTestHelper helper) {
        var button = Button.builder().item(ConfigurableItemStack.of(Items.STONE), 1).name("name").loreLines(Tags.GRAY + "plain").loreLines(Tags.ITALIC + "slanted").build();
        var lore = button.display(PlayerReference.get(UUID.randomUUID())).get(DataComponents.LORE);

        helper.assertTrue(lore != null && lore.lines().size() == 2, "the lore has not two lines");
        helper.assertFalse(AtlantisUIGameTest.italic(lore.styledLines().get(0), "plain"), "a line without italic is italic");
        helper.assertTrue(AtlantisUIGameTest.italic(lore.styledLines().get(1), "slanted"), "a line with italic is not italic");
        helper.succeed();
    }

    /**
     * Checks that {@link Button.Builder#loreLines} adds to the lore and splits the text at each {@code \n}, and that
     * {@link Button.Builder#lore(Object)} replaces the lore.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void loreLinesAddsToTheLoreAndSplitsIt(GameTestHelper helper) {
        var added = Button.builder().item(ConfigurableItemStack.of(Items.STONE), 1).name("name").lore("first").loreLines("second\nthird").build();
        var replaced = Button.builder().item(ConfigurableItemStack.of(Items.STONE), 1).name("name").lore("first").lore("second").build();
        var addedLore = added.display(PlayerReference.get(UUID.randomUUID())).get(DataComponents.LORE);
        var replacedLore = replaced.display(PlayerReference.get(UUID.randomUUID())).get(DataComponents.LORE);

        helper.assertTrue(addedLore != null && addedLore.lines().size() == 3, "loreLines did not add two lines");
        helper.assertTrue(addedLore.lines().get(2).getString().equals("third"), "the last line is not the second part of the text");
        helper.assertTrue(replacedLore != null && replacedLore.lines().size() == 1, "lore did not replace the lore");
        helper.succeed();
    }

    /**
     * Finds the part of a line that holds the text, and checks its style as the client shows it.
     *
     * @param line the line
     * @param text the text to find
     * @return {@code true} if the part is italic
     */
    private static boolean italic(Component line, String text) {
        var italic = new AtomicBoolean();
        line.visit((style, part) -> {
            if (part.contains(text)) {
                italic.set(style.isItalic());
            }

            return Optional.empty();
        }, Style.EMPTY);
        return italic.get();
    }

    /**
     * Checks that the click tasks of a {@link Button#sync()} button run on the server thread.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void syncButtonsRunOnTheServerThread(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var onServerThread = new AtomicReference<Boolean>();
        var page = AtlantisUI.createPage(
                PageOptions.builder().build(),
                Button.builder().item(Items.STONE).index(2).sync().onLeftClick(__ -> onServerThread.set(helper.getLevel().getServer().isSameThread())).build()
        );

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> container(helper, player).clicked(2, 0, ClickType.PICKUP, player))
                .thenWaitUntil(() -> helper.assertTrue(onServerThread.get() != null, "the click task did not run"))
                .thenExecute(() -> helper.assertTrue(onServerThread.get(), "the click task did not run on the server thread"))
                .thenSucceed();
    }

    /**
     * Checks that the page navigation tasks run for double clicks too, so a quick second click is not lost.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void navigationButtonsAcceptDoubleClicks(GameTestHelper helper) {
        var first = Click.make(null, null, 3, 0, 0, Click.Button.LEFT, Click.Style.NORMAL, null);
        var quick = Click.make(null, null, 3, 0, 0, Click.Button.LEFT, Click.Style.NORMAL, first);

        helper.assertValueEqual(quick.rate(), Click.Rate.DOUBLE, "rate of the second click");

        for (var button : List.of(Button.builder().nextPage().build(), Button.builder().prevPage().build(), Button.builder().closePage().build())) {
            helper.assertTrue(button.onClickTasks().stream().anyMatch(task -> task.testGuard(quick)), "a navigation button ignored a double click");
        }

        helper.succeed();
    }

    /**
     * Checks that a button from a {@link Layout} is on the page of its data.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void layoutButtonsAreOnThePageOfTheirData(GameTestHelper helper) {
        var layout = Layout.of(3, "title", Layout.Data.of(4, 2, Layout.ActionKey.NONE, "minecraft:stone", "name"));

        helper.assertValueEqual(layout.buttonAt(0).build().page(), 2, "button page");
        helper.succeed();
    }

    /**
     * Checks that the update task of a button runs repeatedly on a page with a refresh rate of one.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void updateTasksRunAtTheRefreshRate(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var runs = new AtomicInteger();
        var page = AtlantisUI.createPage(
                PageOptions.builder().refreshRate(1).build(),
                Button.builder().item(Items.CLOCK).index(0).updateTask((button, tick, task) -> runs.incrementAndGet()).build()
        );

        AtlantisUI.open(player, page);

        helper.succeedWhen(() -> helper.assertTrue(runs.get() >= 5, "update task ran " + runs.get() + " times"));
    }

    /**
     * Checks that closing a page fires {@link UEvent#DESTRUCT_PAGE} and returns the player to their inventory menu.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void closingFiresDestructPage(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var destructed = new AtomicBoolean();
        var page = AtlantisUI.createPage(PageOptions.builder().build());
        listen(UEvent.DESTRUCT_PAGE, player, payload -> destructed.set(true));

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> AtlantisUI.close(player))
                .thenWaitUntil(() -> {
                    helper.assertTrue(destructed.get(), "DESTRUCT_PAGE did not fire");
                    helper.assertTrue(player.containerMenu == player.inventoryMenu, "page still open");
                })
                .thenSucceed();
    }

    /**
     * Checks that the page opens again when a listener cancels {@link UEvent#DESTRUCT_PAGE}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void cancellingDestructPageReopensThePage(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var destructs = new AtomicInteger();
        var page = AtlantisUI.createPage(PageOptions.builder().build());
        listen(UEvent.DESTRUCT_PAGE, player, payload -> {
            if (destructs.incrementAndGet() == 1) {
                payload.cancel();
            }
        });

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(player::closeContainer)
                .thenWaitUntil(() -> helper.assertValueEqual(destructs.get(), 1, "destructs"))
                .thenWaitUntil(() -> helper.assertTrue(container(helper, player).atlantisInventory().page() == page, "page was not reopened"))
                .thenSucceed();
    }

    /**
     * Checks that a page that does not allow exit is queued and opens again when the player closes it.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void allowExitFalseReopensThePage(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = AtlantisPage.builder().allowExit(false).build();

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(player::closeContainer)
                .thenExecute(() -> helper.assertTrue(AtlantisUI.FUTURE_OPEN.get(player.getUUID()) == page, "page was not queued to reopen"))
                .thenWaitUntil(() -> helper.assertTrue(container(helper, player).atlantisInventory().page() == page, "page was not reopened"))
                .thenSucceed();
    }

    /**
     * Checks that a shift click moves an item from the hotbar into a draggable page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void draggablePagesHoldRealItems(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        player.getInventory().setItem(0, Items.APPLE.getDefaultInstance());
        var page = AtlantisUI.createPage(PageOptions.builder().rows(1).draggable(true).build());

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> {
                    var menu = container(helper, player);
                    helper.assertTrue(menu.atlantisInventory().isDraggable(), "page not draggable");
                    menu.quickMoveStack(player, 9 + 27);
                    helper.assertTrue(menu.atlantisInventory().getItem(0).is(Items.APPLE), "item was not moved into the page");
                    helper.assertTrue(player.getInventory().getItem(0).isEmpty(), "item still in the hotbar");
                })
                .thenSucceed();
    }

    /**
     * Checks that a new Atlantis page gets a new container ID, so that a click for the old page cannot run on the new
     * one.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void eachPageGetsANewContainerId(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var first = new AtomicReference<AtlantisContainerMenuInternal>();

        AtlantisUI.open(player, AtlantisUI.createPage(PageOptions.builder().build()));

        helper.startSequence()
                .thenWaitUntil(() -> first.set(container(helper, player)))
                .thenExecute(() -> AtlantisUI.open(player, AtlantisUI.createPage(PageOptions.builder().build())))
                .thenWaitUntil(() -> helper.assertTrue(container(helper, player) != first.get(), "the second page did not open"))
                .thenExecute(() -> helper.assertFalse(container(helper, player).containerId == first.get().containerId, "both pages have container ID " + first.get().containerId))
                .thenSucceed();
    }

    /**
     * Checks that two clicks in the same tick run a button once, and that a click while the player is locked uses no
     * press.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void clicksInOneTickAndLockedClicksDoNotRunTwice(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var clicks = new AtomicInteger();
        var single = new AtomicInteger();
        var page = AtlantisUI.createPage(
                PageOptions.builder().build(),
                Button.builder().item(Items.STONE).index(0).onClick(__ -> clicks.incrementAndGet()).build(),
                Button.builder().item(Items.DIRT).index(1).singlePress().onClick(__ -> single.incrementAndGet()).build()
        );

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> {
                    var menu = container(helper, player);
                    menu.clicked(0, 0, ClickType.PICKUP, player);
                    menu.clicked(0, 1, ClickType.PICKUP, player);
                    menu.clicked(1, 0, ClickType.PICKUP, player);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertValueEqual(clicks.get(), 1, "clicks of the button");
                    helper.assertValueEqual(single.get(), 0, "clicks of the single-press button while locked");
                })
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> container(helper, player).clicked(1, 0, ClickType.PICKUP, player))
                .thenWaitUntil(() -> helper.assertValueEqual(single.get(), 1, "clicks of the single-press button"))
                .thenSucceed();
    }

    /**
     * Checks that a page that opens over a vanilla menu closes that menu through the vanilla close path, so the item
     * on the cursor goes back to the player.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void openingAPageClosesTheVanillaMenu(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var other = new ChestMenu(MenuType.GENERIC_9x1, 7, player.getInventory(), new SimpleContainer(9), 1);
        other.setCarried(new net.minecraft.world.item.ItemStack(Items.EMERALD, 5));
        player.containerMenu = other;

        AtlantisUI.open(player, AtlantisUI.createPage(PageOptions.builder().build()));

        helper.startSequence()
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> {
                    helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD), 5, "emeralds returned from the cursor");
                    helper.assertTrue(other.getCarried().isEmpty(), "the old menu still has the cursor item");
                })
                .thenSucceed();
    }

    /**
     * Checks that a draggable page shows its buttons without putting them in its slots, and that they cannot be
     * taken.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void draggableButtonsCannotBeTaken(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = AtlantisUI.createPage(PageOptions.builder().rows(1).draggable(true).build(), Button.builder().item(Items.DIAMOND).index(0).build());

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(container(helper, player).getSlot(0).getItem().is(Items.DIAMOND), "the button is not shown"))
                .thenExecute(() -> {
                    var menu = container(helper, player);
                    menu.clicked(0, 0, ClickType.PICKUP, player);
                    helper.assertTrue(menu.getCarried().isEmpty(), "the button was picked up");
                    helper.assertTrue(menu.quickMoveStack(player, 0).isEmpty(), "the button was moved");
                    helper.assertTrue(menu.atlantisInventory().getItem(0).isEmpty(), "the button is a real item in the page");
                    helper.assertValueEqual(player.getInventory().countItem(Items.DIAMOND), 0, "diamonds in the inventory");
                })
                .thenSucceed();
    }

    /**
     * Checks that a close leaves a vanilla menu open, and that a close with {@code waitForScreen} and no page closes the
     * Atlantis page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void closesOnlyCloseAtlantisPages(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var other = new ChestMenu(MenuType.GENERIC_9x1, 7, player.getInventory(), new SimpleContainer(9), 1);
        player.containerMenu = other;

        AtlantisUI.close(player);
        helper.assertTrue(player.containerMenu == other, "the vanilla menu was closed");
        player.containerMenu = player.inventoryMenu;
        AtlantisUI.open(player, AtlantisUI.createPage(PageOptions.builder().build()));

        helper.startSequence()
                .thenWaitUntil(() -> container(helper, player))
                .thenExecute(() -> AtlantisUI.open(player, null, true))
                .thenWaitUntil(() -> helper.assertTrue(player.containerMenu == player.inventoryMenu, "the page is still open"))
                .thenSucceed();
    }

    /**
     * Checks that a page that refuses to close opens again on the same pagination page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aRefusedCloseKeepsThePagination(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var page = new Page() {
            @Override
            public void addButtons(PlayerReference player, ButtonCollector collector) {
                for (var index = 0; index < 3; index++) {
                    collector.collect(Button.builder().item(PagedPage.ITEMS[index]).index(0).page(index).build());
                }
            }

            @Override
            public boolean onClose(PlayerReference player) {
                return false;
            }
        };
        var first = new AtomicReference<AtlantisContainerMenuInternal>();

        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> {
                    first.set(container(helper, player));
                    AtlantisUI.nextPage(player);
                    player.closeContainer();
                })
                .thenWaitUntil(() -> helper.assertTrue(AtlantisUI.currentContainer(player) != null && container(helper, player) != first.get(), "the page did not open again"))
                .thenExecute(() -> helper.assertValueEqual(AtlantisUI.currentPage(player, 0), 1, "pagination page after the refused close"))
                .thenSucceed();
    }

    /**
     * Checks that {@link TestPage}, {@link DecorationEditor} and {@link DecorationPalette} open.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void builtInPagesOpen(GameTestHelper helper) {
        var testPagePlayer = GameTestPlayers.mock(helper);
        var editorPlayer = GameTestPlayers.mock(helper);
        var palettePlayer = GameTestPlayers.mock(helper);

        AtlantisUI.open(testPagePlayer, new TestPage());
        AtlantisUI.open(editorPlayer, new DecorationEditor(EditedPage.class));
        AtlantisUI.open(palettePlayer, new DecorationPalette(new DecorationEditor(EditedPage.class)));

        helper.succeedWhen(() -> {
            helper.assertTrue(container(helper, testPagePlayer).atlantisInventory().page() instanceof TestPage, "TestPage");
            helper.assertTrue(container(helper, editorPlayer).atlantisInventory().page() instanceof DecorationEditor, "DecorationEditor");
            helper.assertTrue(container(helper, palettePlayer).atlantisInventory().page() instanceof DecorationPalette, "DecorationPalette");
        });
    }

    /**
     * Checks that the decoration palette keeps its page buttons and "Go Back" on the navigation bar and "Clear" in the
     * action row, below the chest, and that "Go Back" opens the editor.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void thePaletteKeepsItsNavigationBelowTheChest(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var navigation = Navigation.of(6);
        AtlantisUI.open(player, new DecorationPalette(new DecorationEditor(EditedPage.class)));

        helper.startSequence()
                .thenWaitUntil(() -> unlocked(helper, player))
                .thenExecute(() -> {
                    var menu = container(helper, player);
                    var misplaced = new ArrayList<Integer>();
                    menu.atlantisInventory().buttons().forEachButton(0, (counter, button, group, page) -> {
                        if (button != null && button.isNavigation() && navigation.isInChest(button.index())) {
                            misplaced.add(button.index());
                        }
                        return counter + 1;
                    });
                    helper.assertTrue(misplaced.isEmpty(), "navigation in the chest rows: " + misplaced);
                    helper.assertValueEqual(menu.getSlot(navigation.nextPage()).getItem().getHoverName().getString(), "Next Page", "next page button");
                    helper.assertValueEqual(menu.getSlot(navigation.back()).getItem().getHoverName().getString(), "Go Back", "Go Back");
                    helper.assertValueEqual(menu.getSlot(navigation.action(0)).getItem().getHoverName().getString(), "Clear", "Clear");
                    helper.assertFalse(menu.getSlot(53).getItem().isEmpty(), "the last chest slot has no item");
                    menu.clicked(navigation.back(), 0, ClickType.PICKUP, player);
                })
                .thenWaitUntil(() -> helper.assertTrue(container(helper, player).atlantisInventory().page() instanceof DecorationEditor, "Go Back did not open the editor"))
                .thenSucceed();
    }

    /**
     * Gets the Atlantis menu that the player has open.
     *
     * @param helper the GameTest helper
     * @param player the player to check
     * @return the open Atlantis menu
     * @throws GameTestAssertException if no page is open
     */
    private static AtlantisContainerMenuInternal container(GameTestHelper helper, ServerPlayer player) {
        var container = AtlantisUI.currentContainer(player);
        if (container == null) {
            throw new GameTestAssertException("no page is open");
        }
        return container;
    }

    /**
     * Adds the open screen packets sent to the player since the last call to the list.
     *
     * @param player the player
     * @param received the open screen packets received so far
     * @return the list
     */
    private static List<ClientboundOpenScreenPacket> openScreens(ServerPlayer player, List<ClientboundOpenScreenPacket> received) {
        GameTestConnections.sent(player).stream()
                .filter(ClientboundOpenScreenPacket.class::isInstance)
                .map(ClientboundOpenScreenPacket.class::cast)
                .forEach(received::add);
        return received;
    }

    /**
     * Gets the title of the last open screen packet sent to the player.
     *
     * @param player the player
     * @param received the open screen packets received so far
     * @return the title, or an empty string if no open screen packet was sent
     */
    private static String lastTitle(ServerPlayer player, List<ClientboundOpenScreenPacket> received) {
        var screens = openScreens(player, received);
        return screens.isEmpty() ? "" : screens.getLast().getTitle().getString();
    }

    /**
     * Fails the test if no page is open or if {@link AtlantisUI#LOCKED} contains the player.
     *
     * @param helper the GameTest helper
     * @param player the player to check
     */
    private static void unlocked(GameTestHelper helper, ServerPlayer player) {
        container(helper, player);
        helper.assertFalse(AtlantisUI.LOCKED.contains(player.getUUID()), "player is locked");
    }

    /**
     * Listens for a page event and passes only the payloads of the player to the listener. The listener always
     * returns {@link InteractionResult#PASS}, so it does not cancel the event.
     *
     * @param key the key of the page event
     * @param player the player whose payloads to pass on
     * @param listener receives each payload of the player
     * @param <P> the payload type
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <P extends PageEventPayload> void listen(de.waterdu.atlantis.util.config.Key<? extends UEvent<P>> key, ServerPlayer player, Consumer<P> listener) {
        var reference = PlayerReference.get(player);
        Mods.modLoader().event((de.waterdu.atlantis.util.config.Key) key).listen(payload -> {
            if (((PageEventPayload) payload).player() == reference) {
                listener.accept((P) payload);
            }
            return InteractionResult.PASS;
        });
    }

    /**
     * An empty page that the decoration test configures decorations for.
     */
    public static final class DecoratedPage implements Page {}

    /**
     * A page with one button at index 1 in group 1, so that group 0 has no button at that index.
     */
    public static final class GroupedDecoratedPage implements Page {

        /**
         * Adds a diamond button at index 1 in group 1.
         *
         * @param player the player who views the page
         * @param buttons the collector that receives the buttons
         */
        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {
            buttons.collect(Button.builder().item(ConfigurableItemStack.of(Items.DIAMOND)).index(1).group(1).build());
        }
    }

    /**
     * An empty page that the built-in page test opens in the decoration editor.
     */
    public static final class EditedPage implements Page {}

    /**
     * A page with two button groups. Group 0 has three pages and group 1 has two pages.
     */
    /**
     * A page with one row and one button that counts its builds.
     */
    private static final class CountingPage implements Page {

        private final AtomicInteger builds = new AtomicInteger();

        @Override
        public PageOptions options(PlayerReference player) {
            return PageOptions.builder().rows(1).build();
        }

        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {
            this.builds.incrementAndGet();
            buttons.collect(Button.builder().item(Items.STONE).index(0));
        }
    }

    private static final class PagedPage implements Page {

        static final net.minecraft.world.item.Item[] ITEMS = {Items.RED_WOOL, Items.GREEN_WOOL, Items.BLUE_WOOL};

        /**
         * Gets the options of a page with two rows.
         *
         * @param player the player who views the page
         * @return the page options
         */
        @Override
        public PageOptions options(PlayerReference player) {
            return PageOptions.builder().rows(2).build();
        }

        /**
         * Adds one wool button per page at index 0 in group 0, and at index 9 in group 1.
         *
         * @param player the player who views the page
         * @param collector collects the buttons
         */
        @Override
        public void addButtons(PlayerReference player, ButtonCollector collector) {
            for (var page = 0; page < 3; page++) {
                collector.collect(Button.builder().item(ITEMS[page]).index(0).page(page).group(0).build());
            }

            for (var page = 0; page < 2; page++) {
                collector.collect(Button.builder().item(ITEMS[page]).index(9).page(page).group(1).build());
            }
        }
    }
}
