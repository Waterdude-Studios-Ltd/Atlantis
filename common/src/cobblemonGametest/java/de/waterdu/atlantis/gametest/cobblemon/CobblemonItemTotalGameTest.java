package de.waterdu.atlantis.gametest.cobblemon;

import com.cobblemon.mod.common.api.Priority;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.pokemon.Pokemon;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.pokemon.ItemTotals;
import de.waterdu.atlantis.gametest.pokemon.ItemTotals.Action;
import de.waterdu.atlantis.gametest.pokemon.ItemTotals.Phase;
import de.waterdu.atlantis.gametest.pokemon.ItemTotals.Result;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests the total of the items when a player gives a Pokémon an item or takes it, with each decision and each action of a
 * listener, before and after the change, and next to listeners of other mods.
 */
public final class CobblemonItemTotalGameTest {

    /**
     * Prevents instantiation.
     */
    private CobblemonItemTotalGameTest() {}

    /**
     * Checks an offer with an empty hand, a single item, a full stack and an item that does not stack.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_items")
    public static void anOfferKeepsTheTotal(GameTestHelper helper) {
        CobblemonEvents.HELD_ITEM_POST.subscribe(Priority.NORMAL, event -> {
            ItemTotals.nativePost(CobblemonFixture.wrap(event.getPokemon()));
        });
        var hands = List.of(ItemStack.EMPTY, new ItemStack(Items.DIAMOND), new ItemStack(Items.DIAMOND, 64), new ItemStack(Items.DIAMOND_SWORD));
        for (var held : List.of(ItemStack.EMPTY, new ItemStack(Items.EMERALD))) {
            for (var hand : hands) {
                if (held.isEmpty() && hand.isEmpty()) {
                    continue;
                }

                for (var result : Result.values()) {
                    for (var action : Action.values()) {
                        for (var phase : Phase.values()) {
                            if (result != Result.CANCEL || phase == Phase.PRE) {
                                CobblemonItemTotalGameTest.offer(helper, held, hand, result, action, phase);
                            }
                        }
                    }
                }
            }
        }

        ItemTotals.finish(helper);
    }

    /**
     * Offers the item in the hand to a Pokémon and checks the items.
     *
     * @param helper the helper of the running test
     * @param held the item of the Pokémon
     * @param hand the item in the hand of the player
     * @param result what the listener decides
     * @param action what the listener does besides
     * @param phase when the listener acts
     */
    private static void offer(GameTestHelper helper, ItemStack held, ItemStack hand, Result result, Action action, Phase phase) {
        var player = CobblemonFixture.player(helper);
        player.getInventory().setItem(5, new ItemStack(Items.IRON_INGOT, 7));
        player.getInventory().setItem(player.getInventory().selected, hand.copy());
        var pokemon = CobblemonFixture.give(player, "pikachu");
        pokemon.swapHeldItem(held.copy(), false, false);
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        var totals = new ItemTotals(helper, player, List.of(CobblemonFixture.wrap(pokemon)), result, action, phase, false);

        entity.offerHeldItem(player, player.getMainHandItem());

        totals.check(hand);
        totals.cleanUp();
        entity.discard();
    }

    /**
     * Checks that an offer in creative mode never uses the item in the hand up.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCreativeOfferKeepsTheHand(GameTestHelper helper) {
        for (var cancel : new boolean[]{false, true}) {
            var player = CobblemonFixture.player(helper);
            player.setGameMode(GameType.CREATIVE);
            player.getInventory().setItem(player.getInventory().selected, new ItemStack(Items.DIAMOND, 5));
            var pokemon = CobblemonFixture.give(player, "pikachu");
            var entity = CobblemonFixture.sendOut(helper, pokemon);
            CobblemonFixture.listen(UEvent.POKEMON_HELD_ITEM_PRE, payload -> cancel && payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> payload.cancel());

            entity.offerHeldItem(player, player.getMainHandItem());

            helper.assertValueEqual(player.getInventory().countItem(Items.DIAMOND), 5, "diamonds of the player");
            helper.assertTrue(pokemon.heldItem().is(cancel ? Items.AIR : Items.DIAMOND), "held item: " + pokemon.heldItem());
            entity.discard();
        }

        helper.succeed();
    }

    /**
     * Checks that a pick-up from the ground keeps the total: with a replacement, one item of the entity is used up, and if a
     * listener takes the entity, the Pokémon gets nothing.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aPickUpKeepsTheTotal(GameTestHelper helper) {
        for (var gone : new boolean[]{false, true}) {
            var player = CobblemonFixture.player(helper);
            var pokemon = CobblemonFixture.give(player, "pikachu");
            var entity = CobblemonFixture.sendOut(helper, pokemon);
            var item = new ItemEntity(helper.getLevel(), entity.getX(), entity.getY(), entity.getZ(), new ItemStack(Items.DIAMOND, 3));
            helper.getLevel().addFreshEntity(item);
            CobblemonFixture.listen(UEvent.POKEMON_HELD_ITEM_PRE, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> {
                if (gone) {
                    item.discard();
                } else {
                    payload.setItem(new ItemStack(Items.GOLD_INGOT));
                }
            });

            var returned = pokemon.swapHeldItem(item.getItem(), true, true);

            helper.assertTrue(returned.isEmpty(), "the Pokémon would drop " + returned);
            helper.assertValueEqual(item.getItem().getCount(), gone ? 3 : 2, "count of the item entity");
            helper.assertTrue(gone ? pokemon.heldItem().isEmpty() : pokemon.heldItem().is(Items.GOLD_INGOT), "held item: " + pokemon.heldItem());
            item.discard();
            entity.discard();
        }

        helper.succeed();
    }

    /**
     * Checks that nothing moves if another mod cancelled the event, although an Atlantis listener sets an item, and that the
     * Atlantis listeners do not hear of it, as on Pixelmon.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void nothingMovesIfAnotherModCancelled(GameTestHelper helper) {
        var pokemon = CobblemonFixture.pokemon("pikachu");
        var events = new AtomicInteger();
        CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.NORMAL, event -> {
            if (event.getPokemon() == pokemon) {
                event.cancel();
            }
        });
        CobblemonFixture.listen(UEvent.POKEMON_HELD_ITEM_PRE, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> {
            events.incrementAndGet();
            payload.setItem(new ItemStack(Items.GOLD_INGOT));
        });
        var offered = new ItemStack(Items.DIAMOND, 5);

        helper.assertTrue(pokemon.swapHeldItem(offered, true, true) == offered, "the offered stack did not come back");
        helper.assertValueEqual(offered.getCount(), 5, "count of the offered stack");
        helper.assertTrue(pokemon.heldItem().isEmpty(), "held item: " + pokemon.heldItem());
        helper.assertValueEqual(events.get(), 0, "Atlantis events");
        helper.succeed();
    }

    /**
     * Checks that another mod that sets the received item at a low priority does not make a cancel lose the held item.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelComesAfterTheChangesOfOtherMods(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.give(player, "pikachu");
        pokemon.swapHeldItem(new ItemStack(Items.EMERALD), false, false);
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        CobblemonItemTotalGameTest.replaceAtLowPriority(pokemon);
        CobblemonFixture.listen(UEvent.POKEMON_HELD_ITEM_PRE, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> payload.cancel());
        player.getInventory().setItem(player.getInventory().selected, new ItemStack(Items.DIAMOND, 5));

        entity.offerHeldItem(player, player.getMainHandItem());

        helper.assertTrue(pokemon.heldItem().is(Items.EMERALD), "held item: " + pokemon.heldItem());
        helper.assertValueEqual(player.getInventory().countItem(Items.DIAMOND), 5, "diamonds of the player");
        entity.discard();
        helper.succeed();
    }

    /**
     * Lets a listener of another mod set the received item.
     *
     * @param pokemon the Pokémon
     */
    private static void replaceAtLowPriority(Pokemon pokemon) {
        CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.LOW, event -> {
            if (event.getPokemon() == pokemon) {
                event.setReceiving(new ItemStack(Items.APPLE));
            }
        });
    }
}
