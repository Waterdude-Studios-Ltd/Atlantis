package de.waterdu.atlantis.gametest.ui;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.self.decoration.DecorationEditor;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.ui.api.button.ConfirmedButtons;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.ui.internal.AtlantisContainerMenuInternal;
import de.waterdu.atlantis.util.entity.PlayerReference;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * Clicks on a page: a click runs only on the open page, two clicks cannot pass the same lock, and the clicks that the
 * vanilla client sends for a double click confirm nothing. The timeout covers the waits for the Atlantis thread pool, as
 * in {@link AtlantisUIGameTest}.
 */
public final class PageClickGameTest {

    private static final String BATCH = "atlantis_page_click";
    private static final int TIMEOUT = 200000;

    /**
     * Prevents instantiation.
     */
    private PageClickGameTest() {}

    /**
     * Checks that a display update that started before a click does not let a second click through. The tasks of the
     * server run in the order: first click, send of the update, second click.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anOlderUpdateDoesNotReleaseTheLock(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var runs = new AtomicInteger();
        var page = AtlantisUI.createPage(
                PageOptions.builder().rows(1).refreshRate(1000).build(),
                Button.builder().item(Items.EMERALD).index(0).sync().onClick(click -> {
                    runs.incrementAndGet();
                    click.closePage();
                }).build()
        );
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenIdle(20)
                .thenExecute(() -> {
                    var menu = PageClickGameTest.container(player);
                    var server = player.server;
                    server.tell(new TickTask(server.getTickCount(), () -> menu.clicked(0, 0, ClickType.PICKUP, player)));
                    menu.atlantisInventory().onUpdate(player, menu);
                    PageClickGameTest.pause(200);
                    server.tell(new TickTask(server.getTickCount(), () -> menu.clicked(0, 1, ClickType.PICKUP, player)));
                })
                .thenWaitUntil(() -> helper.assertTrue(player.containerMenu == player.inventoryMenu, "the page is still open"))
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> helper.assertValueEqual(runs.get(), 1, "runs of the button"))
                .thenSucceed();
    }

    /**
     * Checks that a click whose page closed before the handler runs does nothing.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aClickOnAClosedPageDoesNothing(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var runs = new AtomicInteger();
        var page = AtlantisUI.createPage(
                PageOptions.builder().rows(1).build(),
                Button.builder().item(Items.EMERALD).index(0).sync().onClick(click -> runs.incrementAndGet()).build()
        );
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    PageClickGameTest.click(player, 0, ClickType.PICKUP);
                    player.doCloseContainer();
                })
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> helper.assertValueEqual(runs.get(), 0, "runs of the button"))
                .thenSucceed();
    }

    /**
     * Checks that a second click does not run while an async handler of the first one runs, also after a refresh of the
     * page, and that the page takes clicks again when the handler ended.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aRunningHandlerKeepsTheLock(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var runs = new AtomicInteger();
        var hold = new CountDownLatch(1);
        GameTestWaits.atTheEnd(helper, hold::countDown);
        var page = AtlantisUI.createPage(
                PageOptions.builder().rows(1).build(),
                Button.builder().item(Items.EMERALD).index(0).async().onClick(click -> {
                    runs.incrementAndGet();
                    try {
                        hold.await(10, TimeUnit.MINUTES);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }).build()
        );
        var menu = new AtomicReference<AtlantisContainerMenuInternal>();
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    menu.set(PageClickGameTest.container(player));
                    PageClickGameTest.click(player, 0, ClickType.PICKUP);
                })
                .thenWaitUntil(() -> helper.assertValueEqual(runs.get(), 1, "runs of the first click"))
                .thenExecute(() -> AtlantisUI.refresh(player, page))
                .thenWaitUntil(() -> helper.assertTrue(PageClickGameTest.container(player) != menu.get(), "the page did not refresh"))
                .thenIdle(20)
                .thenExecute(() -> PageClickGameTest.click(player, 0, ClickType.PICKUP))
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> {
                    helper.assertValueEqual(runs.get(), 1, "runs while the first handler runs");
                    hold.countDown();
                })
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.click(player, 0, ClickType.PICKUP))
                .thenWaitUntil(() -> helper.assertValueEqual(runs.get(), 2, "runs after the first handler ended"))
                .thenSucceed();
    }

    /**
     * Checks that no lock stays for a player whose click closed the page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aClickThatClosesThePageLeavesNoLock(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        AtlantisUI.open(player, AtlantisUI.createPage(
                PageOptions.builder().rows(1).build(),
                Button.builder().item(Items.BARRIER).index(0).sync().onClick(Click::closePage).build()
        ));

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.click(player, 0, ClickType.PICKUP))
                .thenWaitUntil(() -> helper.assertTrue(AtlantisUI.openPage(player) == null, "the page is still open"))
                .thenIdle(5)
                .thenExecute(() -> helper.assertFalse(AtlantisUI.LOCKED.contains(player.getUUID()), "the lock stayed"))
                .thenSucceed();
    }

    /**
     * Checks that a teardown removes the lock of a page of the addon that the player closed while its handler runs.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aTeardownLeavesNoLock(GameTestHelper helper) {
        var addon = "atlantis_page_lock_test";
        var player = GameTestPlayers.mock(helper);
        var started = new CountDownLatch(1);
        var hold = new CountDownLatch(1);
        GameTestWaits.atTheEnd(helper, hold::countDown);
        var page = AtlantisUI.createPage(
                PageOptions.builder().rows(1).build(),
                Button.builder().item(Items.EMERALD).index(0).async().onClick(click -> {
                    started.countDown();
                    try {
                        hold.await(10, TimeUnit.MINUTES);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }).build()
        );
        AddonOwnership.runAs(addon, () -> {
            AtlantisUI.open(player, page);
        });

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.click(player, 0, ClickType.PICKUP))
                .thenWaitUntil(() -> helper.assertValueEqual(started.getCount(), 0L, "handlers that did not start"))
                .thenExecute(() -> {
                    player.doCloseContainer();
                    AtlantisUI.closeOwnedBy(addon);
                    var locked = AtlantisUI.LOCKED.contains(player.getUUID());
                    hold.countDown();
                    helper.assertFalse(locked, "the lock stayed after the teardown");
                })
                .thenSucceed();
    }

    /**
     * Checks that a handler that throws, on the server thread and on the pool, releases the lock.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void eachClickReleasesItsLock(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var runs = new AtomicInteger();
        var page = AtlantisUI.createPage(
                PageOptions.builder().rows(1).build(),
                Button.builder().item(Items.EMERALD).index(0).sync().onClick(click -> {
                    throw new IllegalStateException("The test button fails");
                }).build(),
                Button.builder().item(Items.EMERALD).index(1).async().onClick(click -> {
                    throw new IllegalStateException("The test button fails");
                }).build(),
                Button.builder().item(Items.EMERALD).index(2).onClick(click -> runs.incrementAndGet()).build()
        );
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.click(player, 0, ClickType.PICKUP))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.click(player, 1, ClickType.PICKUP))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.click(player, 2, ClickType.PICKUP))
                .thenWaitUntil(() -> helper.assertValueEqual(runs.get(), 1, "runs of the last button"))
                .thenSucceed();
    }

    /**
     * Checks that the clicks that the vanilla client sends for a double click, and a quick third click, do not confirm a
     * confirmed button, and that a click after a pause does.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aDoubleClickDoesNotConfirm(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var clock = TestClock.of(player);
        var runs = new AtomicInteger();
        var button = ConfirmedButtons.confirmed(Button.builder().name("Delete").item(Items.BARRIER).index(4), click -> runs.incrementAndGet());
        AtlantisUI.open(player, AtlantisUI.createPage(PageOptions.builder().rows(1).build(), button.build()));

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.click(player, 4, ClickType.PICKUP))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    clock.advance(150);
                    PageClickGameTest.click(player, 4, ClickType.PICKUP);
                })
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    clock.advance(80);
                    PageClickGameTest.click(player, 4, ClickType.PICKUP_ALL);
                })
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    helper.assertValueEqual(runs.get(), 0, "runs after a double click");
                    clock.advance(100);
                    PageClickGameTest.click(player, 4, ClickType.PICKUP);
                })
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    helper.assertValueEqual(runs.get(), 0, "runs after three quick clicks");
                    clock.advance(400);
                    PageClickGameTest.click(player, 4, ClickType.PICKUP);
                })
                .thenWaitUntil(() -> helper.assertValueEqual(runs.get(), 1, "runs after the pause"))
                .thenSucceed();
    }

    /**
     * Checks that a double click whose second press the client does not send, as with a high ping, does not confirm.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aDoubleClickWithALateSecondPressDoesNotConfirm(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var clock = TestClock.of(player);
        var runs = new AtomicInteger();
        var button = ConfirmedButtons.confirmed(Button.builder().name("Delete").item(Items.BARRIER).index(4), click -> runs.incrementAndGet());
        AtlantisUI.open(player, AtlantisUI.createPage(PageOptions.builder().rows(1).build(), button.build()));

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.click(player, 4, ClickType.PICKUP))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    clock.advance(400);
                    PageClickGameTest.click(player, 4, ClickType.PICKUP_ALL);
                })
                .thenIdle(5)
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> helper.assertValueEqual(runs.get(), 0, "runs after the double click"))
                .thenSucceed();
    }

    /**
     * Checks that two players who see the same buttons do not share the confirmation, the shown name or the presses, and
     * that a button with one press works again when the page opens again.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void viewersDoNotShareTheStateOfAButton(GameTestHelper helper) {
        var first = GameTestPlayers.mock(helper);
        var second = GameTestPlayers.mock(helper);
        var confirms = new AtomicInteger();
        var presses = new AtomicInteger();
        TestClock.of(first);
        TestClock.of(second);
        var page = AtlantisUI.createPage(
                PageOptions.builder().rows(1).build(),
                ConfirmedButtons.confirmed(Button.builder().name("Delete").item(Items.BARRIER).index(4), click -> confirms.incrementAndGet()).build(),
                Button.builder().item(Items.EMERALD).index(0).singlePress().onClick(click -> presses.incrementAndGet()).build()
        );
        AtlantisUI.open(first, page);
        AtlantisUI.open(second, page);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(first))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(second))
                .thenExecute(() -> PageClickGameTest.click(first, 4, ClickType.PICKUP))
                .thenWaitUntil(() -> helper.assertValueEqual(PageClickGameTest.name(first, 4), "Click again to confirm", "name for the first player"))
                .thenExecute(() -> {
                    helper.assertValueEqual(PageClickGameTest.name(second, 4), "Delete", "name for the second player");
                    PageClickGameTest.click(second, 4, ClickType.PICKUP);
                })
                .thenWaitUntil(() -> helper.assertValueEqual(PageClickGameTest.name(second, 4), "Click again to confirm", "name after the click of the second player"))
                .thenExecute(() -> helper.assertValueEqual(confirms.get(), 0, "confirmations"))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(first))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(second))
                .thenExecute(() -> {
                    PageClickGameTest.click(first, 0, ClickType.PICKUP);
                    PageClickGameTest.click(second, 0, ClickType.PICKUP);
                })
                .thenWaitUntil(() -> helper.assertValueEqual(presses.get(), 2, "presses of two players"))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(first))
                .thenExecute(() -> PageClickGameTest.click(first, 0, ClickType.PICKUP))
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> {
                    helper.assertValueEqual(presses.get(), 2, "presses after a second press");
                    first.doCloseContainer();
                    AtlantisUI.open(first, page);
                })
                .thenWaitUntil(() -> PageClickGameTest.unlocked(first))
                .thenExecute(() -> PageClickGameTest.click(first, 0, ClickType.PICKUP))
                .thenWaitUntil(() -> helper.assertValueEqual(presses.get(), 3, "presses after the page opened again"))
                .thenSucceed();
    }

    /**
     * Checks that a click that the lock drops is not the first click of a double click.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aLockedClickStartsNoDoubleClick(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var singles = new AtomicInteger();
        var doubles = new AtomicInteger();
        TestClock.of(player);
        var page = AtlantisUI.createPage(
                PageOptions.builder().rows(1).build(),
                Button.builder().item(Items.STONE).index(0).build(),
                Button.builder().item(Items.DIRT).index(1).onLeftClick(click -> singles.incrementAndGet()).onLeftDoubleClick(click -> doubles.incrementAndGet()).build()
        );
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    PageClickGameTest.click(player, 0, ClickType.PICKUP);
                    PageClickGameTest.click(player, 1, ClickType.PICKUP);
                })
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.click(player, 1, ClickType.PICKUP))
                .thenWaitUntil(() -> helper.assertValueEqual(singles.get() + doubles.get(), 1, "clicks"))
                .thenExecute(() -> helper.assertValueEqual(singles.get(), 1, "single clicks"))
                .thenSucceed();
    }

    /**
     * Checks that the client gets the real offhand item after it presses the offhand key on a button of a draggable page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aRefusedOffhandSwapSendsTheOffhand(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        player.getInventory().setItem(Inventory.SLOT_OFFHAND, new ItemStack(Items.SHIELD));
        AtlantisUI.open(player, AtlantisUI.createPage(PageOptions.builder().rows(1).draggable(true).build(), Button.builder().item(Items.DIAMOND).index(0).build()));

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenWaitUntil(() -> helper.assertTrue(PageClickGameTest.container(player).getSlot(0).getItem().is(Items.DIAMOND), "the button is not shown"))
                .thenExecute(() -> {
                    GameTestConnections.sent(player);
                    PageClickGameTest.container(player).clicked(0, Inventory.SLOT_OFFHAND, ClickType.SWAP, player);
                    helper.assertTrue(player.getOffhandItem().is(Items.SHIELD), "the offhand changed");
                })
                .thenIdle(1)
                .thenExecute(() -> helper.assertTrue(GameTestConnections.sent(player).stream().anyMatch(packet -> packet instanceof ClientboundContainerSetSlotPacket slot
                        && slot.getContainerId() == InventoryMenu.CONTAINER_ID
                        && slot.getSlot() == InventoryMenu.SHIELD_SLOT
                        && slot.getItem().is(Items.SHIELD)
                ), "the offhand was not sent"))
                .thenSucceed();
    }

    /**
     * Checks that a click outside the screen runs the action of the options that a {@link UEvent#CONSTRUCT_PAGE}
     * listener gave.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void theOutsideClickUsesTheOptionsOfTheListener(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var reference = PlayerReference.get(player);
        var ran = new AtomicReference<String>();
        var page = AtlantisUI.createPage(PageOptions.builder().rows(1).outsideScreenClick(click -> ran.set("page")).build());
        var owner = "atlantis_outside_click_test";
        AddonOwnership.runAs(owner, () -> Mods.modLoader().event(UEvent.CONSTRUCT_PAGE).listen(payload -> {
            if (payload.player() == reference) {
                payload.setOptions(PageOptions.builder().rows(1).outsideScreenClick(click -> ran.set("listener")).build());
            }
            return InteractionResult.PASS;
        }));
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    ListenerEvent.unlistenAll(owner);
                    PageClickGameTest.click(player, AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX, ClickType.PICKUP);
                })
                .thenWaitUntil(() -> helper.assertTrue(ran.get() != null, "no action ran"))
                .thenExecute(() -> helper.assertValueEqual(ran.get(), "listener", "action"))
                .thenSucceed();
    }

    /**
     * Checks that a click outside the screen runs the outside-screen action once, as the vanilla client sends it with an
     * empty cursor: a throw at the slot outside the screen.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anOutsideClickOfTheClientRunsTheAction(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var clicks = new ConcurrentLinkedQueue<Click>();
        AtlantisUI.open(player, AtlantisUI.createPage(PageOptions.builder().rows(1).outsideScreenClick(clicks::add).build()));

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.container(player).clicked(AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX, 1, ClickType.THROW, player))
                .thenIdle(20)
                .thenWaitUntil(() -> helper.assertValueEqual(clicks.size(), 1, "outside clicks"))
                .thenExecute(() -> {
                    helper.assertTrue(clicks.peek().button().isRight(), "the button is " + clicks.peek().button());
                    helper.assertTrue(clicks.peek().style().isNormal(), "the style is " + clicks.peek().style());
                })
                .thenSucceed();
    }

    /**
     * Checks the handlers that run for each row of clicks that the vanilla client sends: single, double and triple clicks
     * with both mouse buttons, and quick clicks with a low and a high ping. Each press runs a handler once. A press is a
     * pickup that fills the cursor, or with a high ping a pickup that empties it, or only a pick all, which is always a
     * double click.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void eachPressRunsItsHandlersOnce(GameTestHelper helper) {
        List<Row> rows = List.of(
                new Row("left", 0, List.of(Packet.PRESS), 1, 1, 0),
                new Row("double left", 0, List.of(Packet.PRESS, Packet.PRESS, Packet.ALL), 2, 1, 1),
                new Row("triple left", 0, List.of(Packet.PRESS, Packet.PRESS, Packet.ALL, Packet.PRESS), 3, 2, 1),
                new Row("six left", 0, List.of(Packet.PRESS, Packet.PRESS, Packet.ALL, Packet.PRESS, Packet.PRESS, Packet.ALL, Packet.PRESS, Packet.PRESS, Packet.ALL), 6, 3, 3),
                new Row("right", 1, List.of(Packet.PRESS), 1, 1, 0),
                new Row("double right", 1, List.of(Packet.PRESS, Packet.PRESS), 2, 1, 1),
                new Row("triple right", 1, List.of(Packet.PRESS, Packet.PRESS, Packet.PRESS), 3, 2, 1),
                new Row("double left, high ping", 0, List.of(Packet.PRESS, Packet.ALL), 2, 1, 1),
                new Row("four left, high ping", 0, List.of(Packet.PRESS, Packet.ALL, Packet.PRESS, Packet.ALL), 4, 2, 2),
                new Row("eight left, high ping", 0, List.of(Packet.PRESS, Packet.ALL, Packet.PUT_BACK, Packet.PRESS, Packet.ALL, Packet.PUT_BACK, Packet.PRESS, Packet.ALL), 8, 3, 5)
        );
        var player = GameTestPlayers.mock(helper);
        var clock = TestClock.of(player);
        var sequence = helper.startSequence();
        for (var row : rows) {
            var runs = new ConcurrentHashMap<String, Integer>();
            var side = row.mouse() == 0 ? Click.Button.LEFT : Click.Button.RIGHT;
            var button = Button.builder().name("Buy").item(Items.EMERALD).index(4).sync()
                    .onClick(click -> runs.merge("any", 1, Integer::sum))
                    .onClick().mouseButton(side).singleClick().action(click -> runs.merge("single", 1, Integer::sum))
                    .onClick().mouseButton(side).doubleClick().action(click -> runs.merge("double", 1, Integer::sum))
                    .onClick().mouseButton(side).normal().singleClick().action(click -> runs.merge("normal single", 1, Integer::sum))
                    .onClick().mouseButton(side).normal().doubleClick().action(click -> runs.merge("normal double", 1, Integer::sum));
            var page = AtlantisUI.createPage(PageOptions.builder().rows(1).build(), button.build());
            sequence.thenExecute(() -> AtlantisUI.open(player, page))
                    .thenWaitUntil(() -> helper.assertTrue(AtlantisUI.openPage(player) == page, "the page is not open"));
            for (var packet : row.packets()) {
                sequence.thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                        .thenExecute(() -> {
                            clock.advance(100);
                            PageClickGameTest.send(player, 4, row.mouse(), packet);
                        });
            }

            sequence.thenIdle(5)
                    .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                    .thenExecute(() -> {
                        helper.assertValueEqual(runs.getOrDefault("any", 0), row.any(), "runs without a guard: " + row.name());
                        helper.assertValueEqual(runs.getOrDefault("single", 0), row.singles(), "single clicks: " + row.name());
                        helper.assertValueEqual(runs.getOrDefault("normal single", 0), row.singles(), "normal single clicks: " + row.name());
                        helper.assertValueEqual(runs.getOrDefault("double", 0), row.doubles(), "double clicks: " + row.name());
                        helper.assertValueEqual(runs.getOrDefault("normal double", 0), row.doubles(), "normal double clicks: " + row.name());
                    });
        }

        sequence.thenSucceed();
    }

    /**
     * Checks that a second click on another button with a high ping, which the client sends at the release with an empty
     * cursor, runs the other button once.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aQuickClickOnAnotherButtonRunsIt(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        TestClock.of(player);
        var runs = new ConcurrentLinkedQueue<Integer>();
        AtlantisUI.open(player, AtlantisUI.createPage(
                PageOptions.builder().rows(1).build(),
                Button.builder().item(Items.EMERALD).index(4).onClick(click -> runs.add(click.index())).build(),
                Button.builder().item(Items.DIAMOND).index(5).onClick(click -> runs.add(click.index())).build()
        ));

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.send(player, 4, 0, Packet.PRESS))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.send(player, 5, 0, Packet.PUT_BACK))
                .thenWaitUntil(() -> helper.assertTrue(List.copyOf(runs).equals(List.of(4, 5)), "runs: " + runs))
                .thenSucceed();
    }

    /**
     * Checks that a shift double click runs a shift confirmed button once, and that the shift clicks of its release, on
     * the same button and on one that looks the same, run nothing.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aShiftDoubleClickRunsAShiftConfirmedButtonOnce(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        TestClock.of(player);
        var runs = new ConcurrentLinkedQueue<Integer>();
        AtlantisUI.open(player, AtlantisUI.createPage(
                PageOptions.builder().rows(1).build(),
                ConfirmedButtons.shiftConfirmed(Button.builder().name("Remove").item(Items.PAPER).index(3), click -> runs.add(click.index())).build(),
                ConfirmedButtons.shiftConfirmed(Button.builder().name("Remove").item(Items.PAPER).index(4), click -> runs.add(click.index())).build()
        ));

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.send(player, 4, 0, Packet.SHIFT))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    PageClickGameTest.send(player, 3, 0, Packet.SHIFT);
                    PageClickGameTest.send(player, 4, 0, Packet.SHIFT);
                })
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> helper.assertTrue(List.copyOf(runs).equals(List.of(4)), "runs: " + runs))
                .thenSucceed();
    }

    /**
     * Checks that the second click of a double click does not run {@code onLeftClick} again on a page that shows itself again
     * after each click, and that a click after a pause runs it.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aDoubleClickBuysOnceOnAPageThatUpdatesItself(GameTestHelper helper) {
        PageClickGameTest.doubleClicks(helper, new ShopPage(new AtomicInteger(), new AtomicInteger(), page -> page));
    }

    /**
     * Checks the same for a page that an update shows as a new object.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aDoubleClickBuysOnceOnAPageThatIsMadeAgain(GameTestHelper helper) {
        PageClickGameTest.doubleClicks(helper, new ShopPage(new AtomicInteger(), new AtomicInteger(), ShopPage::copy));
    }

    /**
     * Double-clicks the button of a shop, and then clicks it once after a pause.
     *
     * @param helper the GameTest helper
     * @param shop the page
     */
    private static void doubleClicks(GameTestHelper helper, ShopPage shop) {
        var player = GameTestPlayers.mock(helper);
        var clock = TestClock.of(player);
        var menu = new AtomicReference<AtlantisContainerMenuInternal>();
        AtlantisUI.open(player, shop);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    menu.set(PageClickGameTest.container(player));
                    PageClickGameTest.click(player, ShopPage.BUY, ClickType.PICKUP);
                })
                .thenWaitUntil(() -> PageClickGameTest.updated(helper, player, menu.get()))
                .thenExecute(() -> {
                    var kept = PageClickGameTest.container(player);
                    helper.assertTrue(kept.lastClick() != null && kept.lastClick().buttons() == kept.atlantisInventory().buttons(), "the last click has the buttons of the old menu, or is gone");
                    clock.advance(100);
                    PageClickGameTest.click(player, ShopPage.BUY, ClickType.PICKUP);
                })
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    helper.assertValueEqual(shop.bought().get(), 1, "items bought with a double click");
                    clock.advance(400);
                    PageClickGameTest.click(player, ShopPage.BUY, ClickType.PICKUP);
                })
                .thenWaitUntil(() -> helper.assertValueEqual(shop.bought().get(), 2, "items bought after the pause"))
                .thenSucceed();
    }

    /**
     * Checks that a button with {@code onClick} counts each quick click on a page that shows itself again after each one.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void eachQuickClickCountsOnAPageThatUpdatesItself(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var clock = TestClock.of(player);
        var menu = new AtomicReference<AtlantisContainerMenuInternal>();
        var shop = new ShopPage(new AtomicInteger(), new AtomicInteger(), page -> page);
        AtlantisUI.open(player, shop);

        var sequence = helper.startSequence().thenWaitUntil(() -> PageClickGameTest.unlocked(player));
        for (var click = 1; click <= 4; click++) {
            var expected = click;
            sequence
                    .thenExecute(() -> {
                        clock.advance(100);
                        menu.set(PageClickGameTest.container(player));
                        PageClickGameTest.click(player, ShopPage.COUNT, ClickType.PICKUP);
                    })
                    .thenWaitUntil(() -> PageClickGameTest.updated(helper, player, menu.get()))
                    .thenExecute(() -> helper.assertValueEqual(shop.counted().get(), expected, "counted clicks"));
        }
        sequence.thenSucceed();
    }

    /**
     * Checks that a page starts without a last click when it takes the place of another page, and when it was closed and
     * opens again. A quick click there is a single click.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aPageThatOpensStartsWithoutALastClick(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        TestClock.of(player);
        var menu = new AtomicReference<AtlantisContainerMenuInternal>();
        var shop = new ShopPage(new AtomicInteger(), new AtomicInteger(), page -> page);
        var other = new ShopPage(new AtomicInteger(), new AtomicInteger(), page -> page);
        AtlantisUI.open(player, shop);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    menu.set(PageClickGameTest.container(player));
                    PageClickGameTest.click(player, ShopPage.BUY, ClickType.PICKUP);
                })
                .thenWaitUntil(() -> PageClickGameTest.updated(helper, player, menu.get()))
                .thenExecute(() -> AtlantisUI.open(player, other))
                .thenWaitUntil(() -> helper.assertTrue(AtlantisUI.openPage(player) == other, "the other page did not open"))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.click(player, ShopPage.BUY, ClickType.PICKUP))
                .thenWaitUntil(() -> helper.assertValueEqual(other.bought().get(), 1, "items bought on the other page"))
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    player.doCloseContainer();
                    AtlantisUI.open(player, other);
                })
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.click(player, ShopPage.BUY, ClickType.PICKUP))
                .thenWaitUntil(() -> helper.assertValueEqual(other.bought().get(), 2, "items bought after the page opened again"))
                .thenSucceed();
    }

    /**
     * Fails the test if the page did not show itself again, or if it takes no click yet.
     *
     * @param helper the GameTest helper
     * @param player the player
     * @param before the menu before the update
     */
    private static void updated(GameTestHelper helper, ServerPlayer player, AtlantisContainerMenuInternal before) {
        helper.assertTrue(PageClickGameTest.container(player) != before, "the page did not update");
        PageClickGameTest.unlocked(player);
    }

    /**
     * Checks that a right click outside the screen of the decoration editor does not open the palette.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anOutsideClickOpensNoPalette(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestPlayers.op(player);
        var editor = new DecorationEditor(GuardedPage.class);
        AtlantisUI.open(player, editor);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> PageClickGameTest.container(player).clicked(AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX, 1, ClickType.THROW, player))
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> helper.assertTrue(AtlantisUI.openPage(player) == editor, "another page opened"))
                .thenSucceed();
    }

    /**
     * Sends a click packet of the client for a slot of the open page.
     *
     * @param player the player
     * @param slot the slot
     * @param mouse the mouse button: 0 for left, 1 for right
     * @param packet what the client sends
     */
    private static void send(ServerPlayer player, int slot, int mouse, Packet packet) {
        var menu = PageClickGameTest.container(player);
        var type = switch (packet) {
            case PRESS, PUT_BACK -> ClickType.PICKUP;
            case ALL -> ClickType.PICKUP_ALL;
            case SHIFT -> ClickType.QUICK_MOVE;
        };
        var cursor = packet == Packet.PRESS || packet == Packet.ALL ? menu.getSlot(slot).getItem().copy() : ItemStack.EMPTY;
        player.connection.handleContainerClick(new ServerboundContainerClickPacket(menu.containerId, menu.getStateId(), slot, mouse, type, cursor, new Int2ObjectOpenHashMap<>()));
    }

    /**
     * Checks that an update of an editor page from another editor page of the same class, such as a list from its picker,
     * shows the start page and not the page number of the other page.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anUpdateFromAnotherEditorShowsTheStartPage(GameTestHelper helper) {
        PageClickGameTest.updates(helper, new PagedEditor(), new PagedEditor(), 0);
    }

    /**
     * Checks that an update with the same editor page keeps the page number.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anUpdateOfAnEditorKeepsThePageNumber(GameTestHelper helper) {
        var editor = new PagedEditor();
        PageClickGameTest.updates(helper, editor, editor, 2);
    }

    /**
     * Checks that an update with a page of {@link AtlantisUI#createPage} that a click made again keeps the page number.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anUpdateWithANewPageKeepsThePageNumber(GameTestHelper helper) {
        PageClickGameTest.updates(helper, PageClickGameTest.paged(), PageClickGameTest.paged(), 2);
    }

    /**
     * Opens a page, goes to its third page, updates to another page, and checks the page number.
     *
     * @param helper the GameTest helper
     * @param first the page to open
     * @param second the page to update to
     * @param expected the expected page number
     */
    private static void updates(GameTestHelper helper, Page first, Page second, int expected) {
        var player = GameTestPlayers.mock(helper);
        var menu = new AtomicReference<AtlantisContainerMenuInternal>();
        AtlantisUI.open(player, first);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    menu.set(PageClickGameTest.container(player));
                    helper.assertTrue(AtlantisUI.setPage(player, 2), "setPage");
                    AtlantisUI.update(player, second);
                })
                .thenWaitUntil(() -> helper.assertTrue(PageClickGameTest.container(player) != menu.get() && AtlantisUI.openPage(player) == second, "the second page did not open"))
                .thenExecute(() -> helper.assertValueEqual(AtlantisUI.currentPage(player, 0), expected, "page number"))
                .thenSucceed();
    }

    /**
     * Checks that the updates of a decoration editor do not open it again after the admin closed it, and that they change
     * the title while it is open.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void theDecorationEditorStaysClosed(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var editor = new DecorationEditor(EditedPage.class);
        AtlantisUI.open(player, editor);

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenWaitUntil(() -> helper.assertTrue(PageClickGameTest.container(player).atlantisInventory().name().getString().startsWith("Brush"), "the title does not change"))
                .thenExecute(() -> {
                    var buttons = PageClickGameTest.container(player).atlantisInventory().buttons();
                    player.doCloseContainer();
                    for (var update = 0; update < 100; update++) {
                        editor.onUpdate(update, PlayerReference.get(player), buttons);
                    }
                })
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> helper.assertTrue(AtlantisUI.openPage(player) == null, "the editor opened again"))
                .thenSucceed();
    }

    /**
     * Checks that a click on the decoration editor changes nothing after the admin lost the permission.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void theDecorationEditorChecksThePermission(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestPlayers.op(player);
        AtlantisUI.open(player, new DecorationEditor(GuardedPage.class));

        helper.startSequence()
                .thenWaitUntil(() -> PageClickGameTest.unlocked(player))
                .thenExecute(() -> {
                    GameTestPlayers.deop(player);
                    PageClickGameTest.container(player).clicked(3, 1, ClickType.PICKUP, player);
                })
                .thenWaitUntil(() -> helper.assertTrue(player.containerMenu == player.inventoryMenu, "the editor is still open"))
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> helper.assertTrue(AtlantisUI.openPage(player) == null, "the palette opened"))
                .thenSucceed();
    }

    /**
     * Makes a page with three pages.
     *
     * @return the page
     */
    private static Page paged() {
        return AtlantisUI.createPage(
                PageOptions.builder().rows(1).build(),
                Button.builder().item(Items.STONE).index(0).page(0).build(),
                Button.builder().item(Items.STONE).index(0).page(1).build(),
                Button.builder().item(Items.STONE).index(0).page(2).build()
        );
    }

    /**
     * Blocks the thread.
     *
     * @param millis the time in milliseconds
     */
    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Clicks a slot of the open page with the left mouse button.
     *
     * @param player the player
     * @param slot the slot
     * @param type the click type
     */
    private static void click(ServerPlayer player, int slot, ClickType type) {
        PageClickGameTest.container(player).clicked(slot, 0, type, player);
    }

    /**
     * Gets the name of the item in a slot of the open page.
     *
     * @param player the player
     * @param slot the slot
     * @return the plain name
     */
    private static String name(ServerPlayer player, int slot) {
        return PageClickGameTest.container(player).getSlot(slot).getItem().getHoverName().getString();
    }

    /**
     * Fails the test if no page is open or the player is locked.
     *
     * @param player the player
     */
    private static void unlocked(ServerPlayer player) {
        PageClickGameTest.container(player);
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
     * A page that shows itself again after each click, as a shop does. One button buys with {@code onLeftClick}, and one
     * counts with {@code onClick}.
     *
     * @param bought the number of items that the first button bought
     * @param counted the number of clicks that the second button counted
     * @param next gives the page to show after a click
     */
    private record ShopPage(AtomicInteger bought, AtomicInteger counted, UnaryOperator<ShopPage> next) implements Page {

        private static final int BUY = 0;
        private static final int COUNT = 1;

        /**
         * Makes the page again as a new object.
         *
         * @return the new page, with the same numbers
         */
        private ShopPage copy() {
            return new ShopPage(this.bought, this.counted, this.next);
        }

        /**
         * Adds the two buttons.
         *
         * @param player the viewer
         * @param collector gets the buttons
         */
        @Override
        public void addButtons(PlayerReference player, ButtonCollector collector) {
            collector.collect(Button.builder().item(Items.EMERALD).index(BUY).sync().onLeftClick(click -> this.click(this.bought, click)));
            collector.collect(Button.builder().item(Items.DIAMOND).index(COUNT).sync().onClick(click -> this.click(this.counted, click)));
        }

        /**
         * Counts a click and shows the page again.
         *
         * @param number the number
         * @param click the click
         */
        private void click(AtomicInteger number, Click click) {
            number.incrementAndGet();
            AtlantisUI.update(click.player(), this.next.apply(this));
        }
    }

    /**
     * A page that the editor test decorates.
     */
    public static final class EditedPage implements Page {

        /**
         * Adds the buttons of the page.
         *
         * @param player the player who sees the page
         * @param buttons the collector that receives the buttons
         */
        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {}
    }

    /**
     * A page that the permission test decorates.
     */
    public static final class GuardedPage implements Page {

        /**
         * Adds the buttons of the page.
         *
         * @param player the player who sees the page
         * @param buttons the collector that receives the buttons
         */
        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {}
    }

    /**
     * An editor page with three pages.
     */
    private static final class PagedEditor extends EditorPage {

        /**
         * Creates the page without a parent.
         */
        private PagedEditor() {
            super("Paged", null);
        }

        /**
         * Adds a button on each page.
         *
         * @param player the player who sees the page
         * @param buttons the collector that receives the buttons
         */
        @Override
        protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
            for (var page = 0; page < 3; page++) {
                buttons.collect(Button.builder().item(Items.STONE).index(0).page(page));
            }
        }
    }

    /**
     * What the client sends for a click on a slot.
     */
    private enum Packet {
        /**
         * A pickup at the press, which fills the cursor.
         */
        PRESS,
        /**
         * A pickup at the release, which puts the item of the cursor back.
         */
        PUT_BACK,
        /**
         * A pick all at the release of a double click.
         */
        ALL,
        /**
         * A shift click.
         */
        SHIFT
    }

    /**
     * A row of packets, and the handlers that must run.
     *
     * @param name the name for the messages
     * @param mouse the mouse button: 0 for left, 1 for right
     * @param packets the packets
     * @param any the runs of a handler without a guard, which is the number of presses
     * @param singles the runs of a handler for single clicks
     * @param doubles the runs of a handler for double clicks
     */
    private record Row(String name, int mouse, List<Packet> packets, int any, int singles, int doubles) {}
}
