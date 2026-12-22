package de.waterdu.atlantis.gametest.pixelmon;

import com.pixelmonmod.pixelmon.Pixelmon;
import com.pixelmonmod.pixelmon.api.events.HeldItemChangedEvent;
import com.pixelmonmod.pixelmon.comm.packetHandlers.SetHeldItemPacket;
import com.pixelmonmod.pixelmon.comm.packetHandlers.pc.SwapHeldItemPacket;
import com.pixelmonmod.pixelmon.comm.packetHandlers.pc.WithdrawHeldItemPacket;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.pokemon.ItemTotals;
import de.waterdu.atlantis.gametest.pokemon.ItemTotals.Action;
import de.waterdu.atlantis.gametest.pokemon.ItemTotals.Phase;
import de.waterdu.atlantis.gametest.pokemon.ItemTotals.Result;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

import java.util.List;
import java.util.Set;

/**
 * Tests the total of the items for each held item packet of Pixelmon, with each decision and each action of a listener,
 * before and after the change.
 */
public final class PixelmonItemTotalGameTest {

    private static final Set<Action> HAND = Set.of(Action.EMPTY_HAND, Action.SHRINK_HAND);

    private static boolean listening;

    /**
     * Prevents instantiation.
     */
    private PixelmonItemTotalGameTest() {}

    /**
     * Checks the packet of the inventory screen with an empty, a single, a full and a not stackable cursor, and with the
     * item that the Pokémon holds.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "pixelmon_items_set")
    public static void aClickKeepsTheTotal(GameTestHelper helper) {
        var cursors = List.of(
                ItemStack.EMPTY, new ItemStack(Items.DIAMOND), new ItemStack(Items.DIAMOND, 64), new ItemStack(Items.DIAMOND_SWORD),
                new ItemStack(Items.EMERALD), new ItemStack(Items.EMERALD, 64)
        );
        for (var held : List.of(ItemStack.EMPTY, new ItemStack(Items.EMERALD))) {
            for (var cursor : cursors) {
                PixelmonItemTotalGameTest.each((result, action, phase) -> {
                    var player = PixelmonItemTotalGameTest.player(helper);
                    var pokemon = PixelmonFixture.give(player, "pikachu");
                    pokemon.setHeldItem(held.copy());
                    player.inventoryMenu.setCarried(cursor.copy());
                    var totals = new ItemTotals(helper, player, List.of(PixelmonFixture.wrap(pokemon)), result, action, phase, false);

                    PixelmonFixture.receive(player, new SetHeldItemPacket(pokemon.getPosition(), pokemon.getUUID()));

                    totals.check(ItemStack.isSameItem(cursor, held) ? ItemStack.EMPTY : cursor);
                    totals.cleanUp();
                });
            }
        }

        ItemTotals.finish(helper);
    }

    /**
     * Checks the packet that exchanges the items of two Pokémon, with a listener for the first and for the second one.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "pixelmon_items_swap")
    public static void anExchangeKeepsTheTotal(GameTestHelper helper) {
        for (var second : new boolean[]{false, true}) {
            for (var other : List.of(ItemStack.EMPTY, new ItemStack(Items.DIAMOND))) {
                PixelmonItemTotalGameTest.each((result, action, phase) -> {
                    var player = PixelmonItemTotalGameTest.player(helper);
                    var first = PixelmonFixture.give(player, "pikachu");
                    var last = PixelmonFixture.give(player, "eevee");
                    first.setHeldItem(new ItemStack(Items.EMERALD));
                    last.setHeldItem(other.copy());
                    var totals = new ItemTotals(helper, player, List.of(PixelmonFixture.wrap(first), PixelmonFixture.wrap(last)), result, action, phase, second);

                    PixelmonFixture.receive(player, new SwapHeldItemPacket(first.getPosition(), first.getUUID(), last.getPosition(), last.getUUID()));

                    totals.check(second ? new ItemStack(Items.EMERALD) : other);
                    totals.cleanUp();
                });
            }
        }

        ItemTotals.finish(helper);
    }

    /**
     * Checks the packet that moves the held item to the inventory.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "pixelmon_items_withdraw")
    public static void aWithdrawalKeepsTheTotal(GameTestHelper helper) {
        PixelmonItemTotalGameTest.each((result, action, phase) -> {
            var player = PixelmonItemTotalGameTest.player(helper);
            var pokemon = PixelmonFixture.give(player, "pikachu");
            pokemon.setHeldItem(new ItemStack(Items.EMERALD));
            var totals = new ItemTotals(helper, player, List.of(PixelmonFixture.wrap(pokemon)), result, action, phase, false);

            PixelmonFixture.receive(player, new WithdrawHeldItemPacket(pokemon.getPosition(), pokemon.getUUID()));

            totals.check(ItemStack.EMPTY);
            totals.cleanUp();
        });
        ItemTotals.finish(helper);
    }

    /**
     * Checks that a click in creative mode, where the client makes and removes items, never changes the cursor and the
     * inventory on the server.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "pixelmon_items_creative")
    public static void aCreativeClickLeavesThePlayerAlone(GameTestHelper helper) {
        for (var result : Result.values()) {
            for (var item : List.of(Items.AIR, Items.DIAMOND)) {
                var player = PixelmonItemTotalGameTest.player(helper);
                player.setGameMode(GameType.CREATIVE);
                player.inventoryMenu.setCarried(new ItemStack(Items.COAL, 5));
                var pokemon = PixelmonFixture.give(player, "pikachu");
                pokemon.setHeldItem(new ItemStack(Items.EMERALD));
                var totals = new ItemTotals(helper, player, List.of(PixelmonFixture.wrap(pokemon)), result, Action.NOTHING, Phase.PRE, false);
                var packet = new SetHeldItemPacket(pokemon.getPosition(), pokemon.getUUID());
                packet.setItem(item);

                PixelmonFixture.receive(player, packet);

                var expected = switch (result) {
                    case NONE -> item;
                    case CANCEL -> Items.EMERALD;
                    case REPLACE -> ItemTotals.REPLACEMENT;
                };
                helper.assertTrue(pokemon.getHeldItem().is(expected) || expected == Items.AIR && pokemon.getHeldItem().isEmpty(), result + ": held item " + pokemon.getHeldItem());
                helper.assertTrue(ItemStack.matches(player.inventoryMenu.getCarried(), new ItemStack(Items.COAL, 5)), result + ": cursor " + player.inventoryMenu.getCarried());
                helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD) + player.getInventory().countItem(Items.DIAMOND), 0, result + ": items in the inventory");
                totals.cleanUp();
            }
        }

        helper.succeed();
    }

    /**
     * Logs in a player with some items in the inventory.
     *
     * @param helper the helper of the running test
     * @return the player
     */
    private static ServerPlayer player(GameTestHelper helper) {
        if (!listening) {
            listening = true;
            Pixelmon.EVENT_BUS.addListener(HeldItemChangedEvent.Post.class, event -> ItemTotals.nativePost(PixelmonFixture.wrap(event.getPokemon())));
        }

        var player = PixelmonFixture.player(helper);
        player.getInventory().setItem(5, new ItemStack(Items.IRON_INGOT, 7));
        return player;
    }

    /**
     * Runs a scenario for each decision, action and phase that a listener of Pixelmon's packets can have.
     *
     * @param scenario the scenario
     */
    private static void each(Scenario scenario) {
        for (var result : Result.values()) {
            for (var action : Action.values()) {
                for (var phase : Phase.values()) {
                    if (!HAND.contains(action) && (result != Result.CANCEL || phase == Phase.PRE)) {
                        scenario.run(result, action, phase);
                    }
                }
            }
        }
    }

    /**
     * One change of a held item.
     */
    @FunctionalInterface
    private interface Scenario {

        /**
         * Runs the change and checks it.
         *
         * @param result what the listener decides
         * @param action what the listener does besides
         * @param phase when the listener acts
         */
        void run(Result result, Action action, Phase phase);
    }
}
