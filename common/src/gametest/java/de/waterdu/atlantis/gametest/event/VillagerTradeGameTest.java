package de.waterdu.atlantis.gametest.event;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestLog;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.impl.common.event.entity.VillagerTradeEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.util.config.Key;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundMerchantOffersPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Tests the {@link UEvent#VILLAGER_TRADE_PRE}, {@link UEvent#VILLAGER_TRADE_POST} and {@link UEvent#VILLAGER_TRADE_XP}
 * events.
 */
public final class VillagerTradeGameTest {

    private static final int PAYMENT_SLOT = 0;
    private static final int RESULT_SLOT = 2;
    private static final int OFFER_XP = 5;
    private static final int CURSOR = -1;
    private static final int STORED_SLOT = 20;
    private static final int STORED = 5;
    private static final String TOTAL_BATCH = "atlantis_villager_trade_total";

    /**
     * Prevents instantiation.
     */
    private VillagerTradeGameTest() {}

    /**
     * Checks that a trade fires the pre event and then the post event, gives the result, takes the payment and grants
     * the villager the offer XP.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void tradeFiresPreAndPostAndGrantsXp(GameTestHelper helper) {
        var trade = Trade.create(helper);
        var events = new ArrayList<String>();
        trade.listen(UEvent.VILLAGER_TRADE_PRE, __ -> events.add("pre"));
        trade.listen(UEvent.VILLAGER_TRADE_POST, __ -> events.add("post"));
        var xp = trade.villager.getVillagerXp();

        trade.menu.clicked(RESULT_SLOT, 0, ClickType.PICKUP, trade.player);

        helper.assertValueEqual(events, List.of("pre", "post"), "events");
        helper.assertTrue(trade.menu.getCarried().is(Items.DIAMOND), "player did not get the result");
        helper.assertTrue(trade.menu.getSlot(PAYMENT_SLOT).getItem().isEmpty(), "payment was not taken");
        helper.assertValueEqual(trade.villager.getVillagerXp(), xp + OFFER_XP, "villager xp");
        helper.succeed();
    }

    /**
     * Checks that cancelling the pre event undoes a trade made with a normal click.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void cancellingPreUndoesAClick(GameTestHelper helper) {
        var trade = Trade.create(helper);
        var post = new ArrayList<String>();
        trade.listen(UEvent.VILLAGER_TRADE_PRE, VillagerTradeEventPayload::cancel);
        trade.listen(UEvent.VILLAGER_TRADE_POST, __ -> post.add("post"));
        var xp = trade.villager.getVillagerXp();

        trade.menu.clicked(RESULT_SLOT, 0, ClickType.PICKUP, trade.player);

        trade.assertNotTraded(post, xp);
        helper.succeed();
    }

    /**
     * Checks that cancelling the pre event undoes a trade made with a shift click.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void cancellingPreUndoesAShiftClick(GameTestHelper helper) {
        var trade = Trade.create(helper);
        var post = new ArrayList<String>();
        trade.listen(UEvent.VILLAGER_TRADE_PRE, VillagerTradeEventPayload::cancel);
        trade.listen(UEvent.VILLAGER_TRADE_POST, __ -> post.add("post"));
        var xp = trade.villager.getVillagerXp();

        trade.menu.clicked(RESULT_SLOT, 0, ClickType.QUICK_MOVE, trade.player);

        helper.succeedWhen(() -> trade.assertNotTraded(post, xp));
    }

    /**
     * Checks that canceling the pre event changes no item for each kind of click on the result slot, with an empty
     * cursor, with a cursor that already holds the result item, and with another item on the cursor. Each click runs
     * twice, for a result of one item and of two items.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void cancelingPreChangesNoItemForAnyClick(GameTestHelper helper) {
        var checks = new ArrayList<Runnable>();
        for (var count = 1; count <= 2; count++) {
            for (var cursor : List.of(ItemStack.EMPTY, new ItemStack(Items.DIAMOND, 3), new ItemStack(Items.STONE, 3))) {
                for (var click : Click.values()) {
                    var trade = Trade.create(helper, count);
                    var post = new ArrayList<String>();
                    trade.listen(UEvent.VILLAGER_TRADE_PRE, VillagerTradeEventPayload::cancel);
                    trade.listen(UEvent.VILLAGER_TRADE_POST, __ -> post.add("post"));
                    trade.player.getAbilities().instabuild = false;
                    trade.player.getInventory().setItem(STORED_SLOT, new ItemStack(Items.DIAMOND, STORED));
                    trade.menu.setCarried(cursor.copy());
                    var xp = trade.villager.getVillagerXp();
                    var name = click + ", " + cursor + " on the cursor, result of " + count;

                    trade.menu.clicked(RESULT_SLOT, click.button, click.type, trade.player);
                    trade.menu.clicked(RESULT_SLOT, click.button, click.type, trade.player);

                    checks.add(() -> trade.assertNoItemChanged(name, cursor, post, xp));
                }
            }
        }

        helper.runAfterDelay(2, () -> {
            checks.forEach(Runnable::run);
            helper.succeed();
        });
    }

    /**
     * Checks that canceling the pre event keeps the cursor when code takes the result without a click, so that nothing
     * was added to the equal stack on the cursor.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void cancelingPreKeepsTheCursorWithoutAClick(GameTestHelper helper) {
        var trade = Trade.create(helper);
        trade.listen(UEvent.VILLAGER_TRADE_PRE, VillagerTradeEventPayload::cancel);
        var cursor = new ItemStack(Items.DIAMOND, 3);
        trade.menu.setCarried(cursor.copy());
        var slot = trade.menu.getSlot(RESULT_SLOT);

        var taken = slot.safeTake(1, 1, trade.player);
        helper.assertTrue(taken.isEmpty(), "safeTake gave " + taken);
        helper.assertTrue(ItemStack.matches(trade.menu.getCarried(), cursor), "cursor holds " + trade.menu.getCarried() + " after safeTake");
        slot.onTake(trade.player, new ItemStack(Items.DIAMOND));
        helper.assertTrue(ItemStack.matches(trade.menu.getCarried(), cursor), "cursor holds " + trade.menu.getCarried() + " after onTake");
        helper.succeed();
    }

    /**
     * Checks that a canceled trade changes no item of the player when the listener only cancels.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatOnlyCancelsChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.CANCEL);
    }

    /**
     * Checks that a canceled trade changes no item of the player when the listener closes the menu.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatClosesTheMenuChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.CLOSE);
    }

    /**
     * Checks that a canceled trade changes no item of the player when the listener opens another menu.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatOpensAnotherMenuChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.OPEN_MENU);
    }

    /**
     * Checks that a canceled trade changes no item of the player when the listener opens an Atlantis page.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatOpensAPageChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.OPEN_PAGE);
    }

    /**
     * Checks that a canceled trade changes no item of the player when the listener kicks the player.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatKicksThePlayerChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.KICK);
    }

    /**
     * Checks that a canceled trade changes no item of the player when the listener clicks the result again, which is canceled too.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatClicksAgainChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.CLICK_AGAIN);
    }

    /**
     * Checks that a canceled trade changes no item of the player when the listener trades in the same call, which is not canceled.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatTradesAgainChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.TRADE_AGAIN);
    }

    /**
     * Checks that the player gets nothing for free when the listener closes the menu, which gives the payment back, and
     * does not cancel the trade.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatClosesWithoutCancelingChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.CLOSE_WITHOUT_CANCEL);
    }

    /**
     * Checks the items of the player when the listener moves the payment into the inventory and cancels.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatCancelsAndTakesThePaymentChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.CANCEL_PAYMENT);
    }

    /**
     * Checks the items of the player when the listener moves the payment into the inventory, which stops the trade without a cancel.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatTakesThePaymentChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.PAYMENT);
    }

    /**
     * Checks the items of the player when the listener changes the cursor and cancels.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatCancelsAndChangesTheCursorChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.CANCEL_CURSOR);
    }

    /**
     * Checks the items of the player when the listener changes the cursor, which stops the trade without a cancel.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatChangesTheCursorChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.CURSOR);
    }

    /**
     * Checks the items of the player when the listener fills the inventory and cancels.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatCancelsAndFillsTheInventoryChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.CANCEL_INVENTORY);
    }

    /**
     * Checks the items of the player when the listener fills the inventory, which stops only a click that needs the room.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatFillsTheInventoryChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.INVENTORY);
    }

    /**
     * Checks the items of the player when the listener sets the offer out of stock, which stops the trade without a cancel.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatSellsTheOfferOutChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.OUT_OF_STOCK);
    }

    /**
     * Checks the items of the player when the listener replaces the offers of the villager, which stops the trade without a cancel.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatReplacesTheOffersChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.REPLACE_OFFERS);
    }

    /**
     * Checks the items of the player when the listener closes the menu in the XP event.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aListenerThatClosesInTheXpEventChangesNoItem(GameTestHelper helper) {
        VillagerTradeGameTest.assertTotals(helper, Reaction.XP_CLOSE);
    }

    /**
     * Checks that a canceled shift click gives nothing in a menu with its own {@code quickMoveStack}, which moves the
     * result before Atlantis can ask, and that the click ends after one event.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void cancelingPreUndoesTheShiftClickOfAnotherMenu(GameTestHelper helper) {
        for (var filling : Filling.values()) {
            for (var count = 1; count <= 2; count++) {
                var trade = Trade.create(helper, count).withMenu(OwnMoveMenu::new);
                filling.fill(trade.player.getInventory());
                trade.menu.setCarried(new ItemStack(Items.DIAMOND, 3));
                var events = new ArrayList<String>();
                trade.<VillagerTradeEventPayload>listen(UEvent.VILLAGER_TRADE_PRE, payload -> {
                    events.add("pre");
                    payload.cancel();
                });
                trade.listen(UEvent.VILLAGER_TRADE_POST, __ -> events.add("post"));
                var before = trade.owned();

                trade.menu.clicked(RESULT_SLOT, 0, ClickType.QUICK_MOVE, trade.player);

                helper.assertValueEqual(trade.owned(), before, "items after a click, " + filling + ", result of " + count);
                helper.assertValueEqual(events, filling == Filling.FULL ? List.of() : List.of("pre"), "events, " + filling + ", result of " + count);
            }
        }

        helper.succeed();
    }

    /**
     * Checks the known limit of the undo: if a menu of another mod keeps the result, a canceled trade cannot take it back,
     * and a warning names the menu. One click gives one result at most.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void anUndoThatFindsNoItemsIsLogged(GameTestHelper helper) {
        var trade = Trade.create(helper).withMenu(KeepingMenu::new);
        trade.listen(UEvent.VILLAGER_TRADE_PRE, VillagerTradeEventPayload::cancel);

        try (var log = new GameTestLog()) {
            trade.menu.clicked(RESULT_SLOT, 0, ClickType.QUICK_MOVE, trade.player);

            helper.assertValueEqual(((KeepingMenu) trade.menu).kept, 1, "results that the menu kept");
            helper.assertValueEqual(log.count(KeepingMenu.class.getName()), 1L, "warnings that name the menu");
        }

        helper.succeed();
    }

    /**
     * Checks that a number key fires no event while a drag is open, because the menu then only ends the drag.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void aNumberKeyDuringADragFiresNoEvent(GameTestHelper helper) {
        var trade = Trade.create(helper);
        var events = new ArrayList<String>();
        trade.listen(UEvent.VILLAGER_TRADE_PRE, __ -> events.add("pre"));
        trade.menu.setCarried(new ItemStack(Items.STONE));
        trade.menu.clicked(AbstractContainerMenu.SLOT_CLICKED_OUTSIDE, AbstractContainerMenu.getQuickcraftMask(AbstractContainerMenu.QUICKCRAFT_HEADER_START, AbstractContainerMenu.QUICKCRAFT_TYPE_CHARITABLE), ClickType.QUICK_CRAFT, trade.player);

        trade.menu.clicked(RESULT_SLOT, 0, ClickType.SWAP, trade.player);
        helper.assertTrue(events.isEmpty(), "the pre event fired during a drag");

        trade.menu.clicked(RESULT_SLOT, 0, ClickType.SWAP, trade.player);
        helper.assertValueEqual(events, List.of("pre"), "events after the drag ended");
        helper.succeed();
    }

    /**
     * Checks that the server puts right what a client predicted for a click that a listener cancels: the payment, the
     * result, the cursor and the uses of the offer, which the client counts for itself.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void theClientGetsTheItemsAndTheOffersBack(GameTestHelper helper) {
        var trade = Trade.create(helper);
        trade.player.initMenu(trade.menu);
        trade.listen(UEvent.VILLAGER_TRADE_PRE, VillagerTradeEventPayload::cancel);
        var changed = new Int2ObjectOpenHashMap<ItemStack>();
        changed.put(PAYMENT_SLOT, ItemStack.EMPTY);
        changed.put(RESULT_SLOT, ItemStack.EMPTY);
        GameTestConnections.sent(trade.player);

        trade.player.connection.handleContainerClick(new ServerboundContainerClickPacket(trade.menu.containerId, trade.menu.getStateId(), RESULT_SLOT, 0, ClickType.PICKUP, new ItemStack(Items.DIAMOND), changed));

        var slots = new HashMap<Integer, ItemStack>();
        var offers = new ArrayList<ClientboundMerchantOffersPacket>();
        for (var packet : GameTestConnections.sent(trade.player)) {
            if (packet instanceof ClientboundContainerSetSlotPacket slot) {
                slots.put(slot.getContainerId() == CURSOR ? CURSOR : slot.getSlot(), slot.getItem());
            } else if (packet instanceof ClientboundMerchantOffersPacket sent) {
                offers.add(sent);
            }
        }

        helper.assertTrue(slots.getOrDefault(PAYMENT_SLOT, ItemStack.EMPTY).is(Items.EMERALD), "the client did not get the payment back");
        helper.assertTrue(slots.getOrDefault(RESULT_SLOT, ItemStack.EMPTY).is(Items.DIAMOND), "the client did not get the result slot back");
        helper.assertTrue(slots.containsKey(CURSOR) && slots.get(CURSOR).isEmpty(), "the client keeps the result on the cursor");
        helper.assertValueEqual(offers.size(), 1, "packets with the offers");
        helper.assertValueEqual(offers.getFirst().getOffers().getFirst().getUses(), 0, "uses of the offer");
        helper.succeed();
    }

    /**
     * Checks that each click that takes the result fires the pre event once and the post event once, and that a click that
     * takes nothing fires neither.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = TOTAL_BATCH)
    public static void eachTradeFiresEachEventOnce(GameTestHelper helper) {
        for (var filling : Filling.values()) {
            for (var click : Click.values()) {
                var trade = Trade.create(helper);
                trade.player.getAbilities().instabuild = false;
                filling.fill(trade.player.getInventory());
                var events = new ArrayList<String>();
                trade.listen(UEvent.VILLAGER_TRADE_PRE, __ -> events.add("pre"));
                trade.listen(UEvent.VILLAGER_TRADE_POST, __ -> events.add("post"));

                trade.menu.clicked(RESULT_SLOT, click.button, click.type, trade.player);

                var takes = switch (click) {
                    case LEFT, RIGHT, DROP, DROP_ALL -> true;
                    case SHIFT_LEFT, SHIFT_RIGHT -> filling != Filling.FULL;
                    case HOTBAR_KEY, OFFHAND_KEY -> filling == Filling.ROOM;
                    case MIDDLE, DRAG, DOUBLE -> false;
                };
                helper.assertValueEqual(events, takes ? List.of("pre", "post") : List.of(), click + ", " + filling);
            }
        }

        helper.succeed();
    }

    /**
     * Clicks the result with each click, cursor, inventory and result count while a listener reacts, and checks that the
     * player owns the same items as before: on the cursor, in the inventory, in the payment slots and on the ground
     * together. Only a trade that completes changes them, by its payment and its result. A page opens some ticks later, so
     * the items of all its players are then counted again together.
     *
     * @param helper the helper of the running test
     * @param reaction what the listener does
     */
    private static void assertTotals(GameTestHelper helper, Reaction reaction) {
        var trades = new ArrayList<Trade>();
        for (var click : Click.values()) {
            for (var cursor : List.of(ItemStack.EMPTY, new ItemStack(Items.DIAMOND, 3))) {
                for (var filling : reaction.mayTrade ? List.of(Filling.ROOM) : List.of(Filling.values())) {
                    for (var count = 1; count <= (reaction == Reaction.INVENTORY ? 1 : 2); count++) {
                        var trade = Trade.create(helper, count);
                        var player = trade.player;
                        player.moveTo(helper.absoluteVec(new Vec3(1.5, 2, 1.5)));
                        player.getAbilities().instabuild = false;
                        filling.fill(player.getInventory());
                        trade.menu.setCarried(cursor.copy());
                        var post = new ArrayList<String>();
                        var depth = new AtomicInteger();
                        trade.listen(UEvent.VILLAGER_TRADE_POST, __ -> post.add("post"));
                        trade.<VillagerTradeEventPayload>listen(UEvent.VILLAGER_TRADE_PRE, payload -> {
                            if (depth.getAndIncrement() == 0) {
                                reaction.action.accept(trade, click);
                            } else if (reaction == Reaction.TRADE_AGAIN) {
                                return;
                            }

                            if (reaction.cancels) {
                                payload.cancel();
                            }
                        });
                        if (reaction == Reaction.XP_CLOSE) {
                            trade.listen(UEvent.VILLAGER_TRADE_XP, __ -> player.closeContainer());
                        }

                        var before = trade.owned();
                        var name = reaction + ", " + click + ", " + cursor + ", " + filling + ", result of " + count;

                        trade.menu.clicked(RESULT_SLOT, click.button, click.type, player);

                        var expected = Map.of(Items.EMERALD, before.get(Items.EMERALD) - post.size(), Items.DIAMOND, before.get(Items.DIAMOND) + post.size() * count);
                        helper.assertValueEqual(trade.owned(), expected, "items after " + name);
                        helper.assertTrue(reaction.mayTrade || post.isEmpty(), "VILLAGER_TRADE_POST fired: " + name);
                        trade.discardDrops();
                        if (reaction == Reaction.OPEN_PAGE && depth.get() > 0) {
                            trades.add(trade);
                        }
                    }
                }
            }
        }

        var before = Trade.count(trades.stream().flatMap(trade -> trade.held().stream()).toList());
        helper.succeedWhen(() -> {
            helper.assertTrue(trades.stream().noneMatch(trade -> trade.player.containerMenu == trade.menu), "a page did not open");
            var stacks = new ArrayList<ItemStack>();
            trades.forEach(trade -> stacks.addAll(trade.held()));
            if (!trades.isEmpty()) {
                trades.getFirst().drops().forEach(drop -> stacks.add(drop.getItem()));
            }

            helper.assertValueEqual(Trade.count(stacks), before, "items of all players after the pages opened");
        });
    }

    /**
     * Checks that the villager gets the XP that an XP event listener sets.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void xpListenerOverridesXp(GameTestHelper helper) {
        var trade = Trade.create(helper);
        trade.<VillagerTradeEventPayload.XP>listen(UEvent.VILLAGER_TRADE_XP, payload -> payload.setXP(42));
        var xp = trade.villager.getVillagerXp();

        trade.menu.clicked(RESULT_SLOT, 0, ClickType.PICKUP, trade.player);

        helper.assertValueEqual(trade.villager.getVillagerXp(), xp + 42, "villager xp");
        helper.succeed();
    }

    /**
     * Checks that cancelling the XP event grants the villager no XP, but the player still gets the result.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void cancellingXpGrantsNone(GameTestHelper helper) {
        var trade = Trade.create(helper);
        trade.listen(UEvent.VILLAGER_TRADE_XP, VillagerTradeEventPayload::cancel);
        var xp = trade.villager.getVillagerXp();

        trade.menu.clicked(RESULT_SLOT, 0, ClickType.PICKUP, trade.player);

        helper.assertTrue(trade.menu.getCarried().is(Items.DIAMOND), "player did not get the result");
        helper.assertValueEqual(trade.villager.getVillagerXp(), xp, "villager xp");
        helper.succeed();
    }

    /**
     * The clicks that a client can send for the result slot.
     */
    private enum Click {

        LEFT(ClickType.PICKUP, 0),
        RIGHT(ClickType.PICKUP, 1),
        SHIFT_LEFT(ClickType.QUICK_MOVE, 0),
        SHIFT_RIGHT(ClickType.QUICK_MOVE, 1),
        HOTBAR_KEY(ClickType.SWAP, 0),
        OFFHAND_KEY(ClickType.SWAP, 40),
        MIDDLE(ClickType.CLONE, 2),
        DROP(ClickType.THROW, 0),
        DROP_ALL(ClickType.THROW, 1),
        DRAG(ClickType.QUICK_CRAFT, 1),
        DOUBLE(ClickType.PICKUP_ALL, 0);

        private final ClickType type;
        private final int button;

        /**
         * @param type the click type
         * @param button the button of the click
         */
        Click(ClickType type, int button) {
            this.type = type;
            this.button = button;
        }
    }

    /**
     * What a listener does in the first pre event, before it cancels.
     */
    private enum Reaction {

        CANCEL(true, false, (trade, click) -> {}),
        CLOSE(true, false, (trade, click) -> trade.player.closeContainer()),
        CLOSE_WITHOUT_CANCEL(false, false, (trade, click) -> trade.player.closeContainer()),
        OPEN_MENU(true, false, (trade, click) -> trade.player.openMenu(new SimpleMenuProvider((id, inventory, player) -> ChestMenu.threeRows(id, inventory), Component.literal("chest")))),
        OPEN_PAGE(true, false, (trade, click) -> AtlantisUI.open(trade.player, new EmptyPage())),
        KICK(true, false, (trade, click) -> GameTestPlayers.logOut(trade.player)),
        CLICK_AGAIN(true, false, (trade, click) -> trade.menu.clicked(RESULT_SLOT, click.button, click.type, trade.player)),
        TRADE_AGAIN(true, true, (trade, click) -> trade.menu.clicked(RESULT_SLOT, click.button, click.type, trade.player)),
        CANCEL_PAYMENT(true, false, (trade, click) -> trade.takePayment()),
        PAYMENT(false, false, (trade, click) -> trade.takePayment()),
        CANCEL_CURSOR(true, false, (trade, click) -> trade.changeCursor()),
        CURSOR(false, false, (trade, click) -> trade.changeCursor()),
        CANCEL_INVENTORY(true, false, (trade, click) -> trade.fillInventory()),
        INVENTORY(false, true, (trade, click) -> trade.fillInventory()),
        OUT_OF_STOCK(false, false, (trade, click) -> trade.villager.getOffers().getFirst().setToOutOfStock()),
        REPLACE_OFFERS(false, false, (trade, click) -> trade.villager.setOffers(new MerchantOffers())),
        XP_CLOSE(false, false, (trade, click) -> {});

        private final boolean cancels;
        private final boolean mayTrade;
        private final BiConsumer<Trade, Click> action;

        /**
         * @param cancels {@code true} if the listener cancels the first pre event
         * @param mayTrade {@code true} if a trade can still happen
         * @param action the action, which gets the trade and the click that fired the event
         */
        Reaction(boolean cancels, boolean mayTrade, BiConsumer<Trade, Click> action) {
            this.cancels = cancels;
            this.mayTrade = mayTrade;
            this.action = action;
        }
    }

    /**
     * The content of the inventory before the click.
     */
    private enum Filling {

        ROOM,
        ONE_MORE,
        FULL;

        /**
         * Fills the inventory. {@link #ROOM} leaves most slots empty. {@link #ONE_MORE} has room for one diamond only, and
         * {@link #FULL} for nothing.
         *
         * @param inventory the inventory to fill
         */
        void fill(Inventory inventory) {
            if (this != ROOM) {
                for (var slot = 0; slot < inventory.getContainerSize(); slot++) {
                    inventory.setItem(slot, new ItemStack(Items.STONE, 64));
                }
            }

            inventory.setItem(STORED_SLOT, new ItemStack(Items.DIAMOND, this == FULL ? 64 : 63));
        }
    }

    /**
     * A merchant menu with its own copy of vanilla's shift click, as a mod can have one.
     */
    private static final class OwnMoveMenu extends MerchantMenu {

        /**
         * @param id the ID of the menu
         * @param inventory the inventory of the player
         * @param merchant the merchant
         */
        private OwnMoveMenu(int id, Inventory inventory, Merchant merchant) {
            super(id, inventory, merchant);
        }

        /**
         * Moves the result into the inventory and then tells the slot, as vanilla does.
         *
         * @param player the player who clicks
         * @param index the clicked slot, always the result slot
         * @return the result before the move, or an empty stack if nothing moved
         */
        @Override
        public ItemStack quickMoveStack(Player player, int index) {
            var slot = this.slots.get(index);
            if (!slot.hasItem()) {
                return ItemStack.EMPTY;
            }

            var stack = slot.getItem();
            var original = stack.copy();
            if (!this.moveItemStackTo(stack, RESULT_SLOT + 1, this.slots.size(), true)) {
                return ItemStack.EMPTY;
            }

            slot.onQuickCraft(stack, original);
            if (stack.isEmpty()) {
                slot.setByPlayer(ItemStack.EMPTY);
            } else {
                slot.setChanged();
            }

            slot.onTake(player, stack);
            return original;
        }
    }

    /**
     * A merchant menu whose shift click moves the result into a place of its own, not into the inventory of the player.
     */
    private static final class KeepingMenu extends MerchantMenu {

        private int kept;

        /**
         * @param id the ID of the menu
         * @param inventory the inventory of the player
         * @param merchant the merchant
         */
        private KeepingMenu(int id, Inventory inventory, Merchant merchant) {
            super(id, inventory, merchant);
        }

        /**
         * Keeps the result and then tells the slot.
         *
         * @param player the player who clicks
         * @param index the clicked slot, always the result slot
         * @return the result before the move, or an empty stack if there is none
         */
        @Override
        public ItemStack quickMoveStack(Player player, int index) {
            var slot = this.slots.get(index);
            if (!slot.hasItem()) {
                return ItemStack.EMPTY;
            }

            var stack = slot.getItem();
            var original = stack.copy();
            this.kept += stack.getCount();
            stack.setCount(0);
            slot.setByPlayer(ItemStack.EMPTY);
            slot.onTake(player, stack);
            return original;
        }
    }

    /**
     * A page without content.
     */
    private static final class EmptyPage implements Page {}

    /**
     * Makes a merchant menu.
     */
    @FunctionalInterface
    private interface MenuFactory {

        /**
         * @param id the ID of the menu
         * @param inventory the inventory of the player
         * @param merchant the merchant
         * @return the menu
         */
        MerchantMenu create(int id, Inventory inventory, Merchant merchant);
    }

    /**
     * Holds a villager with one offer and a mock player who has the merchant menu of the villager open.
     *
     * @param helper the helper of the running test
     * @param villager the villager that trades
     * @param player the player who trades with the villager
     * @param menu the merchant menu of the player
     */
    private record Trade(GameTestHelper helper, Villager villager, ServerPlayer player, MerchantMenu menu) {

        /**
         * Creates a trade of one emerald for one diamond, with {@link #create(GameTestHelper, int)}.
         *
         * @param helper the helper of the running test
         * @return the trade
         */
        static Trade create(GameTestHelper helper) {
            return Trade.create(helper, 1);
        }

        /**
         * Spawns a villager without AI that trades one emerald for diamonds, and opens its menu for a mock player.
         * The emerald is put into the payment slot.
         *
         * @param helper the helper of the running test
         * @param count the number of diamonds
         * @return the trade
         */
        static Trade create(GameTestHelper helper, int count) {
            var villager = helper.spawn(EntityType.VILLAGER, 2, 2, 2);
            villager.setNoAi(true);
            villager.setInvulnerable(true);
            var offers = new MerchantOffers();
            offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, 1), new ItemStack(Items.DIAMOND, count), 10, OFFER_XP, 0.05F));
            villager.setOffers(offers);
            var player = GameTestPlayers.mock(helper);
            villager.setTradingPlayer(player);
            var menu = new MerchantMenu(1, player.getInventory(), villager);
            player.containerMenu = menu;
            menu.getSlot(PAYMENT_SLOT).set(new ItemStack(Items.EMERALD));
            helper.assertTrue(menu.getSlot(RESULT_SLOT).getItem().is(Items.DIAMOND), "offer result not shown");

            return new Trade(helper, villager, player, menu);
        }

        /**
         * Listens for a villager trade event and gives the payloads of this villager to the listener.
         *
         * @param <P> the payload type of the event
         * @param key the key of the event
         * @param listener receives each payload of this villager
         */
        @SuppressWarnings({"unchecked", "rawtypes"})
        <P extends VillagerTradeEventPayload> void listen(Key<? extends UEvent<? extends EventPayload>> key, Consumer<P> listener) {
            Mods.modLoader().event((Key) key).listen(payload -> {
                if (payload instanceof VillagerTradeEventPayload trade && trade.merchant() == this.villager) {
                    listener.accept((P) trade);
                }
                return InteractionResult.PASS;
            });
        }

        /**
         * Checks that no trade happened: the post event did not fire, the player has no result, the payment and the
         * result slot are unchanged and the villager XP did not change.
         *
         * @param post the post events that were recorded
         * @param xp the villager XP before the trade
         */
        void assertNotTraded(List<String> post, int xp) {
            this.helper.assertTrue(post.isEmpty(), "VILLAGER_TRADE_POST fired for a cancelled trade");
            this.helper.assertTrue(this.menu.getCarried().isEmpty(), "cursor still holds the result");
            this.helper.assertFalse(this.player.getInventory().contains(new ItemStack(Items.DIAMOND)), "inventory still holds the result");
            this.helper.assertTrue(this.menu.getSlot(PAYMENT_SLOT).getItem().is(Items.EMERALD), "payment was taken");
            this.helper.assertTrue(this.menu.getSlot(RESULT_SLOT).getItem().is(Items.DIAMOND), "result slot was not restored");
            this.helper.assertValueEqual(this.villager.getVillagerXp(), xp, "villager xp");
        }

        /**
         * Checks that no trade happened and that the cursor, the inventory, the payment slot and the result slot hold
         * what they held before the click.
         *
         * @param name describes the click
         * @param cursor the stack on the cursor before the click
         * @param post the post events that were recorded
         * @param xp the villager XP before the click
         */
        void assertNoItemChanged(String name, ItemStack cursor, List<String> post, int xp) {
            var result = this.villager.getOffers().getFirst().getResult();
            this.helper.assertTrue(post.isEmpty(), "VILLAGER_TRADE_POST fired: " + name);
            this.helper.assertTrue(ItemStack.matches(this.menu.getCarried(), cursor), "cursor holds " + this.menu.getCarried() + ": " + name);
            this.helper.assertValueEqual(this.player.getInventory().countItem(Items.DIAMOND), STORED, "diamonds in the inventory: " + name);
            this.helper.assertTrue(ItemStack.matches(this.menu.getSlot(PAYMENT_SLOT).getItem(), new ItemStack(Items.EMERALD)), "payment changed: " + name);
            this.helper.assertTrue(this.menu.getSlot(PAYMENT_SLOT + 1).getItem().isEmpty(), "second payment slot changed: " + name);
            this.helper.assertTrue(ItemStack.matches(this.menu.getSlot(RESULT_SLOT).getItem(), result), "result slot holds " + this.menu.getSlot(RESULT_SLOT).getItem() + ": " + name);
            this.helper.assertValueEqual(this.villager.getVillagerXp(), xp, "villager xp: " + name);
        }

        /**
         * Opens another merchant menu for the same villager and player, with an emerald in the payment slot.
         *
         * @param factory makes the menu
         * @return the trade with the menu
         */
        Trade withMenu(MenuFactory factory) {
            var other = factory.create(1, this.player.getInventory(), this.villager);
            this.player.containerMenu = other;
            other.getSlot(PAYMENT_SLOT).set(new ItemStack(Items.EMERALD));
            return new Trade(this.helper, this.villager, this.player, other);
        }

        /**
         * Moves the payment into the inventory, or on the ground if it is full.
         */
        void takePayment() {
            var payment = this.menu.getSlot(PAYMENT_SLOT).getItem().copy();
            this.menu.getSlot(PAYMENT_SLOT).set(ItemStack.EMPTY);
            this.player.getInventory().placeItemBackInInventory(payment);
        }

        /**
         * Moves the cursor into the inventory, or one stored diamond on the cursor if it is empty.
         */
        void changeCursor() {
            var carried = this.menu.getCarried();
            if (carried.isEmpty()) {
                this.menu.setCarried(this.player.getInventory().getItem(STORED_SLOT).split(1));
                return;
            }

            this.menu.setCarried(ItemStack.EMPTY);
            this.player.getInventory().placeItemBackInInventory(carried);
        }

        /**
         * Fills each empty slot of the inventory.
         */
        void fillInventory() {
            var inventory = this.player.getInventory();
            for (var slot = 0; slot < inventory.getContainerSize(); slot++) {
                if (inventory.getItem(slot).isEmpty()) {
                    inventory.setItem(slot, new ItemStack(Items.STONE, 64));
                }
            }
        }

        /**
         * Counts the emeralds and the diamonds of the player: on the cursor of the merchant menu and of the open menu, in
         * the inventory, in the payment slots and on the ground around the player. The offered result does not count.
         *
         * @return the counts by item
         */
        Map<Item, Integer> owned() {
            var stacks = new ArrayList<>(this.held());
            this.drops().forEach(drop -> stacks.add(drop.getItem()));
            return Trade.count(stacks);
        }

        /**
         * @return the stacks on the cursor of the merchant menu and of the open menu, in the inventory and in the payment
         *     slots
         */
        List<ItemStack> held() {
            var stacks = new ArrayList<ItemStack>();
            stacks.add(this.menu.getCarried());
            if (this.player.containerMenu != this.menu) {
                stacks.add(this.player.containerMenu.getCarried());
            }

            stacks.add(this.menu.getSlot(PAYMENT_SLOT).getItem());
            stacks.add(this.menu.getSlot(PAYMENT_SLOT + 1).getItem());
            for (var slot = 0; slot < this.player.getInventory().getContainerSize(); slot++) {
                stacks.add(this.player.getInventory().getItem(slot));
            }

            return stacks;
        }

        /**
         * @param stacks the stacks to count
         * @return the counts of emeralds and diamonds
         */
        static Map<Item, Integer> count(List<ItemStack> stacks) {
            var owned = new HashMap<Item, Integer>();
            for (var item : List.of(Items.EMERALD, Items.DIAMOND)) {
                owned.put(item, stacks.stream().filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).sum());
            }
            return owned;
        }

        /**
         * @return the items on the ground around the player
         */
        List<ItemEntity> drops() {
            return this.helper.getLevel().getEntitiesOfClass(ItemEntity.class, this.player.getBoundingBox().inflate(3));
        }

        /**
         * Removes the items on the ground, so that the next trade does not count them.
         */
        void discardDrops() {
            this.drops().forEach(ItemEntity::discard);
        }
    }
}
