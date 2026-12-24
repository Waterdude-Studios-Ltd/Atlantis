package de.waterdu.atlantis.gametest.ui;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.ui.internal.AtlantisContainerMenuInternal;
import de.waterdu.atlantis.ui.internal.CreativeSlotGuard;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.entity.EntityTypeTest;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * A page that hides the player inventory and shows buttons in its place, on a mock player with real items. No click
 * of any type in any slot, and no way that the page ends, takes, drops, moves or copies a real item, and the client
 * gets the real items back. A creative client cannot write the buttons of a closed page into the real inventory. The
 * timeout covers the waits for the Atlantis thread pool, as in {@link AtlantisUIGameTest}.
 */
public final class HiddenInventoryGameTest {

    private static final String BATCH = "atlantis_hidden_inventory";
    private static final int TIMEOUT = 200000;
    private static final int ROWS = 3;
    private static final int INVENTORY_START = ROWS * 9;
    private static final int SLOTS = INVENTORY_START + Inventory.INVENTORY_SIZE;
    private static final int HOTBAR_START = INVENTORY_START + 27;
    private static final int MENU_HOTBAR_SLOT = 36;
    private static final String MARK = "AT-N hidden inventory";

    /**
     * Prevents instantiation.
     */
    private HiddenInventoryGameTest() {}

    /**
     * Checks that a close by the player leaves the real items.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aCloseByThePlayerKeepsTheItems(GameTestHelper helper) {
        HiddenInventoryGameTest.endsWithTheItems(helper, ServerPlayer::doCloseContainer, false);
    }

    /**
     * Checks that a forced close, as at an addon teardown, leaves the real items.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aForcedCloseKeepsTheItems(GameTestHelper helper) {
        HiddenInventoryGameTest.endsWithTheItems(helper, AtlantisUI::close, false);
    }

    /**
     * Checks that another page that replaces the page leaves the real items.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anotherPageKeepsTheItems(GameTestHelper helper) {
        HiddenInventoryGameTest.endsWithTheItems(helper, player -> AtlantisUI.open(player, HiddenInventoryGameTest.page()), true);
    }

    /**
     * Checks that an update of the page leaves the real items.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anUpdateKeepsTheItems(GameTestHelper helper) {
        HiddenInventoryGameTest.endsWithTheItems(helper, player -> AtlantisUI.update(player, HiddenInventoryGameTest.open(player)), true);
    }

    /**
     * Checks that a refresh of the page leaves the real items.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aRefreshKeepsTheItems(GameTestHelper helper) {
        HiddenInventoryGameTest.endsWithTheItems(helper, player -> AtlantisUI.refresh(player, HiddenInventoryGameTest.open(player)), true);
    }

    /**
     * Checks that a logout with the page open, as at a server stop, leaves the real items and starts no guard.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aLogoutKeepsTheItems(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var items = HiddenInventoryGameTest.fill(player);
        AtlantisUI.open(player, HiddenInventoryGameTest.page());

        helper.startSequence()
                .thenWaitUntil(() -> HiddenInventoryGameTest.unlocked(player))
                .thenExecute(() -> {
                    HiddenInventoryGameTest.clickEverything(player);
                    HiddenInventoryGameTest.assertItems(helper, player, items, "after the clicks");
                    GameTestPlayers.logOut(player);
                })
                .thenWaitUntil(() -> helper.assertTrue(player.hasDisconnected(), "the player did not log out"))
                .thenExecute(() -> {
                    HiddenInventoryGameTest.assertItems(helper, player, items, "after the logout");
                    helper.assertFalse(CreativeSlotGuard.isGuarded(player.getUUID()), "a guard waits for a player who left");
                })
                .thenSucceed();
    }

    /**
     * Checks that a button in the hidden inventory section runs its click.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void aButtonInTheHiddenInventoryRuns(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var clicked = new AtomicReference<String>();
        var page = AtlantisUI.createPage(
                PageOptions.builder().rows(ROWS).hideInventory().build(),
                Button.builder().name("Back").item(Items.ARROW).index(HOTBAR_START + 4).onClick(click -> clicked.set("back")).build()
        );
        AtlantisUI.open(player, page);

        helper.startSequence()
                .thenWaitUntil(() -> HiddenInventoryGameTest.unlocked(player))
                .thenExecute(() -> {
                    var menu = HiddenInventoryGameTest.container(player);
                    helper.assertTrue(menu.getSlot(HOTBAR_START + 4).getItem().is(Items.ARROW), "the button does not show in the hotbar row");
                    helper.assertTrue(menu.getSlot(HOTBAR_START).getItem().isEmpty(), "a real item shows in the hidden inventory");
                    menu.clicked(HOTBAR_START + 4, 0, ClickType.PICKUP, player);
                })
                .thenWaitUntil(() -> helper.assertTrue("back".equals(clicked.get()), "the button did not run"))
                .thenSucceed();
    }

    /**
     * Checks that a creative client cannot set its inventory slots between the close of a page and the answer to the
     * ping after the real items: the real items stay, and a refused packet sends the real items again with a new ping.
     * After the answer, creative slot packets work again.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void creativeSlotsWaitForTheRealItems(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        player.setGameMode(GameType.CREATIVE);
        var items = HiddenInventoryGameTest.fill(player);
        AtlantisUI.open(player, HiddenInventoryGameTest.page());
        var ping = new AtomicReference<Integer>();
        var display = new AtomicReference<ItemStack>();

        helper.startSequence()
                .thenWaitUntil(() -> HiddenInventoryGameTest.unlocked(player))
                .thenExecute(() -> {
                    display.set(HiddenInventoryGameTest.container(player).getSlot(HOTBAR_START + 4).getItem().copy());
                    GameTestConnections.sent(player);
                    player.doCloseContainer();
                })
                .thenIdle(1)
                .thenExecute(() -> {
                    var sent = GameTestConnections.sent(player);
                    helper.assertTrue(HiddenInventoryGameTest.realItemsSent(player, sent), "the real items were not sent");
                    ping.set(HiddenInventoryGameTest.ping(sent));
                    helper.assertTrue(CreativeSlotGuard.isGuarded(player.getUUID()), "no guard after the close");

                    player.connection.handleSetCreativeModeSlot(new ServerboundSetCreativeModeSlotPacket(MENU_HOTBAR_SLOT, ItemStack.EMPTY));
                    player.connection.handleSetCreativeModeSlot(new ServerboundSetCreativeModeSlotPacket(MENU_HOTBAR_SLOT + 4, display.get()));
                    HiddenInventoryGameTest.assertItems(helper, player, items, "after creative slot packets before the answer");

                    player.connection.handlePong(new ServerboundPongPacket(ping.get() + 1));
                    helper.assertTrue(CreativeSlotGuard.isGuarded(player.getUUID()), "another pong ended the guard");
                    player.connection.handlePong(new ServerboundPongPacket(ping.get()));
                })
                .thenIdle(1)
                .thenExecute(() -> {
                    var sent = GameTestConnections.sent(player);
                    helper.assertTrue(HiddenInventoryGameTest.realItemsSent(player, sent), "the refused packets did not send the real items again");
                    var next = HiddenInventoryGameTest.ping(sent);
                    helper.assertFalse(next == ping.get(), "the new guard uses the old ping");
                    ping.set(next);
                })
                .thenExecute(() -> {
                    helper.assertTrue(CreativeSlotGuard.isGuarded(player.getUUID()), "the guard ended after it refused a packet");
                    player.connection.handlePong(new ServerboundPongPacket(ping.get()));
                })
                .thenWaitUntil(() -> helper.assertFalse(CreativeSlotGuard.isGuarded(player.getUUID()), "the guard did not end"))
                .thenExecute(() -> {
                    player.connection.handleSetCreativeModeSlot(new ServerboundSetCreativeModeSlotPacket(MENU_HOTBAR_SLOT, ItemStack.EMPTY));
                    helper.assertTrue(player.getInventory().getItem(0).isEmpty(), "a creative slot packet after the guard was refused");
                })
                .thenSucceed();
    }

    /**
     * Checks that a guard whose ping gets no answer ends after its timeout.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH, timeoutTicks = TIMEOUT)
    public static void anUnansweredGuardEnds(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        player.setGameMode(GameType.CREATIVE);
        HiddenInventoryGameTest.fill(player);
        AtlantisUI.open(player, HiddenInventoryGameTest.page());

        helper.startSequence()
                .thenWaitUntil(() -> HiddenInventoryGameTest.unlocked(player))
                .thenExecute(player::doCloseContainer)
                .thenIdle(700)
                .thenExecute(() -> {
                    player.connection.handleSetCreativeModeSlot(new ServerboundSetCreativeModeSlotPacket(MENU_HOTBAR_SLOT, ItemStack.EMPTY));
                    helper.assertTrue(player.getInventory().getItem(0).isEmpty(), "the guard did not end after its timeout");
                    helper.assertFalse(CreativeSlotGuard.isGuarded(player.getUUID()), "the guard is still there");
                })
                .thenSucceed();
    }

    /**
     * Opens the page, clicks every slot with every click type, ends the page in a way, and checks the items each time.
     *
     * @param helper the GameTest helper
     * @param ending ends the page
     * @param replaced {@code true} if the ending opens a page in place of the page, which the test then closes
     */
    private static void endsWithTheItems(GameTestHelper helper, Consumer<ServerPlayer> ending, boolean replaced) {
        var player = GameTestPlayers.mock(helper);
        var items = HiddenInventoryGameTest.fill(player);
        AtlantisUI.open(player, HiddenInventoryGameTest.page());
        var first = new AtomicReference<AtlantisContainerMenuInternal>();
        List<Packet<?>> sent = new ArrayList<>();

        helper.startSequence()
                .thenWaitUntil(() -> HiddenInventoryGameTest.unlocked(player))
                .thenExecute(() -> {
                    first.set(HiddenInventoryGameTest.container(player));
                    HiddenInventoryGameTest.clickEverything(player);
                    HiddenInventoryGameTest.assertItems(helper, player, items, "after the clicks");
                    GameTestConnections.sent(player);
                    ending.accept(player);
                })
                .thenWaitUntil(() -> {
                    var open = AtlantisUI.currentContainer(player);
                    helper.assertTrue(replaced ? open != null && open != first.get() : open == null, "the page did not end");
                })
                .thenIdle(1)
                .thenExecute(() -> {
                    sent.addAll(GameTestConnections.sent(player));
                    HiddenInventoryGameTest.assertItems(helper, player, items, "after the end of the page");
                    helper.assertTrue(HiddenInventoryGameTest.realItemsSent(player, sent), "the client did not get the real items back");
                    if (replaced) {
                        HiddenInventoryGameTest.clickEverything(player);
                        AtlantisUI.close(player);
                    }
                })
                .thenWaitUntil(() -> helper.assertTrue(AtlantisUI.currentContainer(player) == null, "the page did not close"))
                .thenExecute(() -> HiddenInventoryGameTest.assertItems(helper, player, items, "at the end"))
                .thenSucceed();
    }

    /**
     * Makes a page of three rows that hides the inventory and has buttons in the chest, in the first inventory row
     * and in the hotbar row.
     *
     * @return the page
     */
    private static Page page() {
        return AtlantisUI.createPage(
                PageOptions.builder().rows(ROWS).hideInventory().build(),
                Button.builder().name("Content").item(Items.PAPER).index(4).build(),
                Button.builder().name("Add").item(Items.LIME_STAINED_GLASS_PANE).index(INVENTORY_START).build(),
                Button.builder().name("Previous Page").item(Items.ARROW).index(HOTBAR_START).build(),
                Button.builder().name("Go Back").item(Items.BLUE_STAINED_GLASS_PANE).index(HOTBAR_START + 4).build(),
                Button.builder().name("Next Page").item(Items.ARROW).index(HOTBAR_START + 8).build()
        );
    }

    /**
     * Gets the page that the player has open.
     *
     * @param player the player
     * @return the page
     */
    private static Page open(ServerPlayer player) {
        return HiddenInventoryGameTest.container(player).atlantisInventory().page();
    }

    /**
     * Gives the player marked items in the hotbar, in the main inventory, under a button of the hotbar row and in the
     * offhand.
     *
     * @param player the player
     * @return copies of every slot of the inventory
     */
    private static List<ItemStack> fill(ServerPlayer player) {
        var inventory = player.getInventory();
        inventory.setItem(0, HiddenInventoryGameTest.marked(Items.DIAMOND, 5));
        inventory.setItem(4, HiddenInventoryGameTest.marked(Items.GOLDEN_APPLE, 2));
        inventory.setItem(9, HiddenInventoryGameTest.marked(Items.APPLE, 1));
        inventory.setItem(35, HiddenInventoryGameTest.marked(Items.STICK, 3));
        inventory.setItem(Inventory.SLOT_OFFHAND, HiddenInventoryGameTest.marked(Items.EMERALD, 2));
        return HiddenInventoryGameTest.copy(player);
    }

    /**
     * Makes a marked stack, so that the test finds it if it drops.
     *
     * @param item the item
     * @param count the count
     * @return the stack
     */
    private static ItemStack marked(net.minecraft.world.item.Item item, int count) {
        var stack = new ItemStack(item, count);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(MARK));
        return stack;
    }

    /**
     * Copies every slot of the inventory of the player.
     *
     * @param player the player
     * @return the copies
     */
    private static List<ItemStack> copy(ServerPlayer player) {
        var inventory = player.getInventory();
        List<ItemStack> items = new ArrayList<>();
        for (var slot = 0; slot < inventory.getContainerSize(); slot++) {
            items.add(inventory.getItem(slot).copy());
        }

        return items;
    }

    /**
     * Clicks every slot of the page and of its inventory section with each click type, as a client can, and outside
     * the screen.
     *
     * @param player the player
     */
    private static void clickEverything(ServerPlayer player) {
        var menu = HiddenInventoryGameTest.container(player);
        for (var slot = 0; slot < SLOTS; slot++) {
            menu.clicked(slot, 0, ClickType.PICKUP, player);
            menu.clicked(slot, 1, ClickType.PICKUP, player);
            menu.clicked(slot, 0, ClickType.QUICK_MOVE, player);
            menu.clicked(slot, 1, ClickType.QUICK_MOVE, player);
            for (var key = 0; key < 9; key++) {
                menu.clicked(slot, key, ClickType.SWAP, player);
            }

            menu.clicked(slot, Inventory.SLOT_OFFHAND, ClickType.SWAP, player);
            menu.clicked(slot, 2, ClickType.CLONE, player);
            menu.clicked(slot, 0, ClickType.THROW, player);
            menu.clicked(slot, 1, ClickType.THROW, player);
            menu.clicked(slot, 0, ClickType.PICKUP_ALL, player);
            menu.clicked(AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX, AbstractContainerMenu.getQuickcraftMask(0, 0), ClickType.QUICK_CRAFT, player);
            menu.clicked(slot, AbstractContainerMenu.getQuickcraftMask(1, 0), ClickType.QUICK_CRAFT, player);
            menu.clicked(AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX, AbstractContainerMenu.getQuickcraftMask(2, 0), ClickType.QUICK_CRAFT, player);
        }

        menu.clicked(AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX, 0, ClickType.PICKUP, player);
        menu.clicked(AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX, 1, ClickType.PICKUP, player);
        menu.clicked(AtlantisContainerMenuInternal.OUTSIDE_SCREEN_INDEX, 0, ClickType.THROW, player);
    }

    /**
     * Fails the test if a slot of the inventory differs from the copies, if the menu has an item on the cursor, or if
     * a marked item lies in the level.
     *
     * @param helper the GameTest helper
     * @param player the player
     * @param items the copies of the inventory
     * @param when when the check runs, for the message
     */
    private static void assertItems(GameTestHelper helper, ServerPlayer player, List<ItemStack> items, String when) {
        var inventory = player.getInventory();
        for (var slot = 0; slot < items.size(); slot++) {
            if (!ItemStack.matches(items.get(slot), inventory.getItem(slot))) {
                throw new GameTestAssertException("slot " + slot + " " + when + ": " + inventory.getItem(slot) + ", not " + items.get(slot));
            }
        }

        helper.assertTrue(player.containerMenu.getCarried().isEmpty(), "an item is on the cursor " + when);
        var dropped = player.serverLevel().getEntities(EntityTypeTest.forClass(ItemEntity.class), entity -> {
            var name = entity.getItem().get(DataComponents.CUSTOM_NAME);
            return name != null && MARK.equals(name.getString());
        });
        helper.assertTrue(dropped.isEmpty(), dropped.size() + " items dropped " + when);
    }

    /**
     * Checks that the packets give the client the real items of the inventory menu.
     *
     * @param player the player
     * @param sent the packets sent to the player
     * @return {@code true} if the last contents of container 0 match the real items
     */
    private static boolean realItemsSent(ServerPlayer player, List<Packet<?>> sent) {
        ClientboundContainerSetContentPacket last = null;
        for (var packet : sent) {
            if (packet instanceof ClientboundContainerSetContentPacket content && content.getContainerId() == 0) {
                last = content;
            }
        }

        if (last == null) {
            return false;
        }

        var real = player.inventoryMenu.getItems();
        for (var slot = 0; slot < real.size(); slot++) {
            if (!ItemStack.matches(real.get(slot), last.getItems().get(slot))) {
                return false;
            }
        }

        return true;
    }

    /**
     * Gets the ID of the last ping in the packets.
     *
     * @param sent the packets sent to the player
     * @return the ID
     * @throws GameTestAssertException if no ping was sent
     */
    private static int ping(List<Packet<?>> sent) {
        @Nullable Integer id = null;
        for (var packet : sent) {
            if (packet instanceof ClientboundPingPacket ping) {
                id = ping.getId();
            }
        }

        if (id == null) {
            throw new GameTestAssertException("no ping was sent");
        }

        return id;
    }

    /**
     * Fails the test if no page is open or the player is locked.
     *
     * @param player the player
     */
    private static void unlocked(ServerPlayer player) {
        HiddenInventoryGameTest.container(player);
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
}
