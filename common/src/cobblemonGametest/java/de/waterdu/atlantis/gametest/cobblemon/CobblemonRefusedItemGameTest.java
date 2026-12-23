package de.waterdu.atlantis.gametest.cobblemon;

import com.cobblemon.mod.common.CobblemonMemories;
import com.cobblemon.mod.common.api.PrioritizedList;
import com.cobblemon.mod.common.api.Priority;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.pokemon.HeldItemEvent;
import com.cobblemon.mod.common.api.reactive.Observable;
import com.cobblemon.mod.common.api.reactive.ObservableSubscription;
import com.cobblemon.mod.common.api.reactive.SimpleObservable;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.entity.pokemon.ai.tasks.PickUpItemTask;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.util.MoLangExtensionsKt;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.ExpirableValue;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Tests that a change of a held or cosmetic item that any mod cancels changes nothing, when a player offers the item and
 * when a Pokémon picks it up. Without the mixins of {@code atlantis.cobblemon.mixins.json}, these tests fail.
 */
public final class CobblemonRefusedItemGameTest {

    private static final double RANGE = 4;
    private static final int CHUNK_BATCHES = 1000;
    private static final int COLLECTIONS = 100;

    /**
     * Prevents instantiation.
     */
    private CobblemonRefusedItemGameTest() {}

    /**
     * Checks that a canceled offer leaves the same stack in the same slot, tells the player nothing and fires no event
     * after the change, for each way to refuse it, each stack, each held item and both game modes.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void aRefusedOfferChangesNothing(GameTestHelper helper) {
        var hands = List.of(ItemStack.EMPTY, new ItemStack(Items.DIAMOND), new ItemStack(Items.DIAMOND, 5), new ItemStack(Items.DIAMOND, 64), new ItemStack(Items.DIAMOND_SWORD));
        for (var mode : List.of(GameType.SURVIVAL, GameType.CREATIVE)) {
            for (var held : List.of(ItemStack.EMPTY, new ItemStack(Items.EMERALD))) {
                for (var hand : hands) {
                    if (held.isEmpty() && hand.isEmpty()) {
                        continue;
                    }

                    for (var refusal : Refusal.values()) {
                        CobblemonRefusedItemGameTest.refuseOffer(helper, mode, held, hand, refusal);
                    }
                }
            }
        }

        helper.succeed();
    }

    /**
     * Offers an item while a mod cancels the change, and checks that nothing changed.
     *
     * @param helper the helper of the running test
     * @param mode the game mode of the player
     * @param held the item of the Pokémon
     * @param hand the item in the hand of the player
     * @param refusal the listeners that refuse the change
     */
    private static void refuseOffer(GameTestHelper helper, GameType mode, ItemStack held, ItemStack hand, Refusal refusal) {
        var name = refusal + ", " + mode + ", offered " + hand + ", held " + held + ": ";
        var player = CobblemonFixture.player(helper);
        player.setGameMode(mode);
        player.getInventory().setItem(player.getInventory().selected, hand.copy());
        var pokemon = CobblemonFixture.give(player, "pikachu");
        pokemon.swapHeldItem(held.copy(), false, true);
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        refusal.listen(pokemon);
        var changes = CobblemonRefusedItemGameTest.changes(pokemon);
        var offered = player.getMainHandItem();
        var before = CobblemonRefusedItemGameTest.items(player, entity);
        GameTestConnections.sent(player);

        var accepted = entity.offerHeldItem(player, offered);

        var packets = GameTestConnections.sent(player);
        helper.assertValueEqual(CobblemonRefusedItemGameTest.items(player, entity), before, name + "items");
        helper.assertTrue(player.getMainHandItem() == offered, name + "another stack is in the hand");
        helper.assertFalse(accepted, name + "the offer was accepted");
        helper.assertValueEqual(CobblemonRefusedItemGameTest.count(packets, ClientboundSystemChatPacket.class), 0L, name + "messages");
        helper.assertValueEqual(CobblemonRefusedItemGameTest.count(packets, ClientboundSoundPacket.class), 0L, name + "sounds");
        helper.assertValueEqual(changes.get(), 0, name + "events after the change");
        entity.discard();
    }

    /**
     * Checks the same for an offered cosmetic item. Atlantis has no event for it, so only other mods can cancel it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void aRefusedCosmeticOfferChangesNothing(GameTestHelper helper) {
        var hands = List.of(ItemStack.EMPTY, new ItemStack(Items.DIAMOND), new ItemStack(Items.DIAMOND, 5), new ItemStack(Items.DIAMOND, 64), new ItemStack(Items.DIAMOND_SWORD));
        for (var mode : List.of(GameType.SURVIVAL, GameType.CREATIVE)) {
            for (var worn : List.of(ItemStack.EMPTY, new ItemStack(Items.EMERALD))) {
                for (var hand : hands) {
                    if (worn.isEmpty() && hand.isEmpty()) {
                        continue;
                    }

                    for (var canceller : List.of(Canceller.NATIVE_FIRST, Canceller.NATIVE, Canceller.NATIVE_LAST)) {
                        CobblemonRefusedItemGameTest.refuseCosmeticOffer(helper, mode, worn, hand, canceller);
                    }
                }
            }
        }

        helper.succeed();
    }

    /**
     * Offers a cosmetic item while a mod cancels the change, and checks that nothing changed.
     *
     * @param helper the helper of the running test
     * @param mode the game mode of the player
     * @param worn the cosmetic item of the Pokémon
     * @param hand the item in the hand of the player
     * @param canceller the mod that cancels
     */
    private static void refuseCosmeticOffer(GameTestHelper helper, GameType mode, ItemStack worn, ItemStack hand, Canceller canceller) {
        var name = "cosmetic, " + canceller + ", " + mode + ", offered " + hand + ", worn " + worn + ": ";
        var player = CobblemonFixture.player(helper);
        player.setGameMode(mode);
        player.getInventory().setItem(player.getInventory().selected, hand.copy());
        var pokemon = CobblemonFixture.give(player, "pikachu");
        pokemon.swapCosmeticItem(worn.copy(), false);
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        canceller.cancel(CobblemonEvents.COSMETIC_ITEM_PRE, pokemon);
        var changes = CobblemonRefusedItemGameTest.changes(CobblemonEvents.COSMETIC_ITEM_POST, pokemon);
        var offered = player.getMainHandItem();
        var before = CobblemonRefusedItemGameTest.items(player, entity);
        GameTestConnections.sent(player);

        var accepted = entity.offerCosmeticItem(player, offered);

        var packets = GameTestConnections.sent(player);
        helper.assertValueEqual(CobblemonRefusedItemGameTest.items(player, entity), before, name + "items");
        helper.assertTrue(player.getMainHandItem() == offered, name + "another stack is in the hand");
        helper.assertFalse(accepted, name + "the offer was accepted");
        helper.assertValueEqual(CobblemonRefusedItemGameTest.count(packets, ClientboundSystemChatPacket.class), 0L, name + "messages");
        helper.assertValueEqual(CobblemonRefusedItemGameTest.count(packets, ClientboundSoundPacket.class), 0L, name + "sounds");
        helper.assertValueEqual(changes.get(), 0, name + "events after the change");
        entity.discard();
    }

    /**
     * Checks that a cosmetic offer that nobody cancels still moves the item with the message and the sound, also if a
     * listener takes the old item itself, and that a stack that is in no inventory comes back from a canceled one.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void otherCosmeticOffersStayAsInCobblemon(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        player.getInventory().setItem(player.getInventory().selected, new ItemStack(Items.APPLE, 5));
        var pokemon = CobblemonFixture.give(player, "pikachu");
        pokemon.swapCosmeticItem(new ItemStack(Items.EMERALD), false);
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        GameTestConnections.sent(player);

        helper.assertTrue(entity.offerCosmeticItem(player, player.getMainHandItem()), "the offer was refused");

        var packets = GameTestConnections.sent(player);
        helper.assertValueEqual(player.getInventory().countItem(Items.APPLE), 4, "apples of the player");
        helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD), 1, "emeralds of the player");
        helper.assertTrue(pokemon.cosmeticItem().is(Items.APPLE), "cosmetic item: " + pokemon.cosmeticItem());
        helper.assertValueEqual(CobblemonRefusedItemGameTest.count(packets, ClientboundSystemChatPacket.class), 1L, "messages");
        helper.assertValueEqual(CobblemonRefusedItemGameTest.count(packets, ClientboundSoundPacket.class), 1L, "sounds");

        CobblemonEvents.COSMETIC_ITEM_PRE.subscribe(Priority.NORMAL, (Consumer<HeldItemEvent.Pre>) event -> {
            if (event.getPokemon() == pokemon && event.getReceiving().isEmpty()) {
                event.setReturning(ItemStack.EMPTY);
            }
        });
        helper.assertTrue(entity.offerCosmeticItem(player, ItemStack.EMPTY), "the take was refused");
        helper.assertTrue(pokemon.cosmeticItem().isEmpty(), "cosmetic item: " + pokemon.cosmeticItem());

        Canceller.NATIVE.cancel(CobblemonEvents.COSMETIC_ITEM_PRE, pokemon);
        entity.offerCosmeticItem(player, new ItemStack(Items.GOLD_INGOT, 3));

        helper.assertValueEqual(player.getInventory().countItem(Items.GOLD_INGOT), 3, "ingots of the player");
        helper.assertTrue(pokemon.cosmeticItem().isEmpty(), "cosmetic item: " + pokemon.cosmeticItem());
        entity.discard();
        helper.succeed();
    }

    /**
     * Checks that an offer that nobody cancels still moves the item, with the message and the sound.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void anAcceptedOfferStillTellsThePlayer(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        player.getInventory().setItem(player.getInventory().selected, new ItemStack(Items.APPLE, 5));
        var pokemon = CobblemonFixture.give(player, "pikachu");
        pokemon.swapHeldItem(new ItemStack(Items.EMERALD), false, true);
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        var changes = CobblemonRefusedItemGameTest.changes(pokemon);
        GameTestConnections.sent(player);

        helper.assertTrue(entity.offerHeldItem(player, player.getMainHandItem()), "the offer was refused");

        var packets = GameTestConnections.sent(player);
        helper.assertValueEqual(player.getInventory().countItem(Items.APPLE), 4, "apples of the player");
        helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD), 1, "emeralds of the player");
        helper.assertTrue(pokemon.heldItem().is(Items.APPLE), "held item: " + pokemon.heldItem());
        helper.assertValueEqual(CobblemonRefusedItemGameTest.count(packets, ClientboundSystemChatPacket.class), 1L, "messages");
        helper.assertValueEqual(CobblemonRefusedItemGameTest.count(packets, ClientboundSoundPacket.class), 1L, "sounds");
        helper.assertValueEqual(changes.get(), 1, "events after the change");
        entity.discard();
        helper.succeed();
    }

    /**
     * Checks that a listener of another mod that cancels after an Atlantis listener set another item gives the used item
     * back to the stack in the hand.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void aCancelAfterAReplacementUsesNothing(GameTestHelper helper) {
        for (var amount : new int[]{1, 5}) {
            var player = CobblemonFixture.player(helper);
            player.getInventory().setItem(player.getInventory().selected, new ItemStack(Items.DIAMOND, amount));
            var pokemon = CobblemonFixture.give(player, "pikachu");
            var entity = CobblemonFixture.sendOut(helper, pokemon);
            CobblemonFixture.listen(UEvent.POKEMON_HELD_ITEM_PRE, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> payload.setItem(new ItemStack(Items.GOLD_INGOT)));
            Canceller.NATIVE_LAST.cancel(pokemon);
            var before = CobblemonRefusedItemGameTest.items(player, entity);

            helper.assertFalse(entity.offerHeldItem(player, player.getMainHandItem()), "the offer was accepted");

            helper.assertValueEqual(CobblemonRefusedItemGameTest.items(player, entity), before, "items");
            entity.discard();
        }

        helper.succeed();
    }

    /**
     * Checks that a stack that is in no inventory comes back to the player when a mod cancels its offer, and to the caller
     * when a mod cancels a direct change.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void aStackWithoutAPlaceComesBack(GameTestHelper helper) {
        for (var canceller : Canceller.values()) {
            var player = CobblemonFixture.player(helper);
            var pokemon = CobblemonFixture.give(player, "pikachu");
            var entity = CobblemonFixture.sendOut(helper, pokemon);
            canceller.cancel(pokemon);
            var direct = new ItemStack(Items.DIAMOND, 2);

            helper.assertTrue(pokemon.swapHeldItem(direct, true, true) == direct, canceller + ": the stack of the caller did not come back");
            helper.assertValueEqual(direct.getCount(), 2, canceller + ": count of the stack of the caller");

            entity.offerHeldItem(player, new ItemStack(Items.DIAMOND, 3));

            helper.assertValueEqual(player.getInventory().countItem(Items.DIAMOND), 3, canceller + ": diamonds of the player");
            helper.assertTrue(pokemon.heldItem().isEmpty(), canceller + ": held item: " + pokemon.heldItem());
            entity.discard();
        }

        helper.succeed();
    }

    /**
     * Checks that a listener can change the held item itself and cancel the offer, and that this inner change is not taken
     * for the canceled one.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void aListenerCanChangeTheItemAndCancel(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        player.getInventory().setItem(player.getInventory().selected, new ItemStack(Items.DIAMOND, 5));
        var pokemon = CobblemonFixture.give(player, "pikachu");
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        var changes = CobblemonRefusedItemGameTest.changes(pokemon);
        CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.NORMAL, (Consumer<HeldItemEvent.Pre>) event -> {
            if (event.getPokemon() == pokemon && event.getReceiving().is(Items.DIAMOND)) {
                pokemon.swapHeldItem(new ItemStack(Items.APPLE), true, true);
                event.cancel();
            }
        });

        helper.assertFalse(entity.offerHeldItem(player, player.getMainHandItem()), "the offer was accepted");

        helper.assertValueEqual(player.getInventory().countItem(Items.DIAMOND), 5, "diamonds of the player");
        helper.assertTrue(pokemon.heldItem().is(Items.APPLE), "held item: " + pokemon.heldItem());
        helper.assertValueEqual(changes.get(), 1, "events after the change");
        entity.discard();
        helper.succeed();
    }

    /**
     * Checks that a listener before the first one of Atlantis can take the old item itself, with a change of its own, and
     * that the offer with an empty hand, which another mod then cancels, is still found as canceled.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void anInnerChangeIsNotTheOffer(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.give(player, "pikachu");
        pokemon.swapHeldItem(new ItemStack(Items.EMERALD), false, true);
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        var inner = new AtomicBoolean();
        CobblemonRefusedItemGameTest.subscribeFirst(CobblemonEvents.HELD_ITEM_PRE, event -> {
            if (event.getPokemon() == pokemon && inner.compareAndSet(false, true)) {
                pokemon.removeHeldItem();
                inner.set(false);
            }
        });
        CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.NORMAL, (Consumer<HeldItemEvent.Pre>) event -> {
            if (event.getPokemon() == pokemon && !inner.get()) {
                event.cancel();
            }
        });
        GameTestConnections.sent(player);

        helper.assertFalse(entity.offerHeldItem(player, player.getMainHandItem()), "the offer was accepted");

        helper.assertValueEqual(CobblemonRefusedItemGameTest.count(GameTestConnections.sent(player), ClientboundSystemChatPacket.class), 0L, "messages");
        helper.assertTrue(pokemon.heldItem().isEmpty(), "held item: " + pokemon.heldItem());
        helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD), 0, "emeralds of the player");
        entity.discard();
        helper.succeed();
    }

    /**
     * Checks that a listener before the first one of Atlantis can offer a stack that is in no inventory, and that this inner
     * offer is not taken for the outer one, which another mod then cancels.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void anInnerOfferOfALooseStackIsNotTheOffer(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        player.getInventory().setItem(player.getInventory().selected, new ItemStack(Items.DIAMOND, 5));
        var pokemon = CobblemonFixture.give(player, "pikachu");
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        var inner = new AtomicBoolean();
        CobblemonRefusedItemGameTest.subscribeFirst(CobblemonEvents.HELD_ITEM_PRE, event -> {
            if (event.getPokemon() == pokemon && inner.compareAndSet(false, true)) {
                entity.offerHeldItem(player, new ItemStack(Items.APPLE));
                inner.set(false);
            }
        });
        CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.LOWEST, (Consumer<HeldItemEvent.Pre>) event -> {
            if (event.getPokemon() == pokemon && !inner.get()) {
                event.cancel();
            }
        });
        var offered = player.getMainHandItem();

        helper.assertFalse(entity.offerHeldItem(player, offered), "the offer was accepted");

        helper.assertTrue(player.getMainHandItem() == offered, "another stack is in the hand");
        helper.assertValueEqual(player.getInventory().countItem(Items.DIAMOND), 5, "diamonds of the player");
        helper.assertTrue(CobblemonRefusedItemGameTest.ground(entity).isEmpty(), "items on the ground");
        helper.assertTrue(pokemon.heldItem().is(Items.APPLE), "held item: " + pokemon.heldItem());
        entity.discard();
        helper.succeed();
    }

    /**
     * Checks that the used item comes back to the player if a later listener puts another item in the slot of the last one
     * and cancels.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void aUsedItemComesBackIfItsSlotIsTaken(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        player.getInventory().setItem(player.getInventory().selected, new ItemStack(Items.DIAMOND));
        var pokemon = CobblemonFixture.give(player, "pikachu");
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        Refusal.setItem(pokemon);
        CobblemonRefusedItemGameTest.actAndCancelLast(pokemon, () -> player.getInventory().add(new ItemStack(Items.APPLE)));

        helper.assertFalse(entity.offerHeldItem(player, player.getMainHandItem()), "the offer was accepted");

        helper.assertTrue(player.getMainHandItem().is(Items.APPLE), "item in the hand: " + player.getMainHandItem());
        helper.assertValueEqual(player.getInventory().countItem(Items.APPLE), 1, "apples of the player");
        helper.assertValueEqual(player.getInventory().countItem(Items.DIAMOND), 1, "diamonds of the player");
        helper.assertTrue(pokemon.heldItem().isEmpty(), "held item: " + pokemon.heldItem());
        entity.discard();
        helper.succeed();
    }

    /**
     * Checks that the used item falls to the ground if a later listener takes the item entity and cancels. The listener took
     * the other items of the stack.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void aUsedItemIsDroppedIfItsEntityIsTaken(GameTestHelper helper) {
        for (var amount : new int[]{1, 3}) {
            var player = CobblemonFixture.player(helper);
            var pokemon = CobblemonFixture.give(player, "pikachu");
            var entity = CobblemonFixture.sendOut(helper, pokemon);
            var item = new ItemEntity(helper.getLevel(), entity.getX(), entity.getY(), entity.getZ(), new ItemStack(Items.DIAMOND, amount));
            helper.getLevel().addFreshEntity(item);
            var taken = new AtomicInteger();
            Refusal.setItem(pokemon);
            CobblemonRefusedItemGameTest.actAndCancelLast(pokemon, () -> {
                taken.set(item.getItem().getCount());
                item.discard();
            });

            helper.assertTrue(CobblemonRefusedItemGameTest.runPickUp(helper, entity, item), "the task did not run");

            var ground = CobblemonRefusedItemGameTest.ground(entity);
            helper.assertValueEqual(taken.get(), amount - 1, "diamonds that the listener took");
            helper.assertValueEqual(ground.stream().map(ItemEntity::getItem).filter(stack -> stack.is(Items.DIAMOND)).mapToInt(ItemStack::getCount).sum(), 1, "diamonds on the ground");
            helper.assertValueEqual(player.getInventory().countItem(Items.DIAMOND), 0, "diamonds of the player");
            helper.assertTrue(pokemon.heldItem().isEmpty(), "held item: " + pokemon.heldItem());
            ground.forEach(ItemEntity::discard);
            entity.discard();
        }

        helper.succeed();
    }

    /**
     * Lets a listener of another mod do something after the last listener of Atlantis and cancel the change.
     *
     * @param pokemon the Pokémon
     * @param action what the listener does
     */
    private static void actAndCancelLast(Pokemon pokemon, Runnable action) {
        CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.LOWEST, (Consumer<HeldItemEvent.Pre>) event -> {
            if (event.getPokemon() == pokemon) {
                action.run();
                event.cancel();
            }
        });
    }

    /**
     * Checks that nothing keeps an event that another mod canceled, before and after the last listener of Atlantis. The
     * Pokémon is still there, so an entry for it can stay.
     *
     * @param helper the helper of the running test
     * @throws InterruptedException if the test is interrupted while it waits for the garbage collector
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void aCanceledEventIsNotKept(GameTestHelper helper) throws InterruptedException {
        for (var canceller : List.of(Canceller.NATIVE, Canceller.NATIVE_LAST)) {
            var pokemon = CobblemonFixture.pokemon("pikachu");
            var events = new ArrayList<WeakReference<HeldItemEvent.Pre>>();
            CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.HIGHEST, (Consumer<HeldItemEvent.Pre>) event -> {
                if (event.getPokemon() == pokemon) {
                    events.add(new WeakReference<>(event));
                }
            });
            canceller.cancel(pokemon);

            pokemon.swapHeldItem(new ItemStack(Items.DIAMOND), true, true);

            helper.assertValueEqual(events.size(), 1, canceller + ": events");
            for (var attempt = 0; attempt < COLLECTIONS && events.getFirst().get() != null; attempt++) {
                System.gc();
                Thread.sleep(20);
            }

            helper.assertTrue(events.getFirst().get() == null, canceller + ": the event is still reachable");
            helper.assertTrue(pokemon.heldItem().isEmpty(), canceller + ": held item: " + pokemon.heldItem());
        }

        helper.succeed();
    }

    /**
     * Checks that a canceled pick-up leaves the item entity as it is, drops nothing and shows no effect, for each way to
     * refuse it, and that a pick-up that nobody cancels moves one item and shows the effect once.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "cobblemon_refused")
    public static void aRefusedPickUpChangesNothing(GameTestHelper helper) {
        for (var held : List.of(ItemStack.EMPTY, new ItemStack(Items.EMERALD))) {
            for (var ground : List.of(new ItemStack(Items.DIAMOND), new ItemStack(Items.DIAMOND, 5), new ItemStack(Items.DIAMOND_SWORD))) {
                for (var refusal : Refusal.values()) {
                    CobblemonRefusedItemGameTest.pickUp(helper, held, ground, refusal);
                }

                CobblemonRefusedItemGameTest.pickUp(helper, held, ground, null);
            }
        }

        helper.succeed();
    }

    /**
     * Lets a Pokémon pick up an item with the real task of Cobblemon and checks the items.
     *
     * @param helper the helper of the running test
     * @param held the item of the Pokémon
     * @param ground the item on the ground
     * @param refusal the listeners that refuse the change, or {@code null} for none
     */
    private static void pickUp(GameTestHelper helper, ItemStack held, ItemStack ground, @Nullable Refusal refusal) {
        var name = refusal + ", ground " + ground + ", held " + held + ": ";
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.give(player, "pikachu");
        pokemon.swapHeldItem(held.copy(), false, true);
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        CobblemonRefusedItemGameTest.receiveChunks(player, entity);
        var item = new ItemEntity(helper.getLevel(), entity.getX(), entity.getY(), entity.getZ(), ground.copy());
        helper.getLevel().addFreshEntity(item);
        if (refusal != null) {
            refusal.listen(pokemon);
        }

        var stack = item.getItem();
        var before = CobblemonRefusedItemGameTest.items(player, entity);
        GameTestConnections.sent(player);

        helper.assertTrue(CobblemonRefusedItemGameTest.runPickUp(helper, entity, item), name + "the task did not run");

        var effects = CobblemonRefusedItemGameTest.count(GameTestConnections.sent(player), ClientboundTakeItemEntityPacket.class);
        if (refusal != null) {
            helper.assertValueEqual(CobblemonRefusedItemGameTest.items(player, entity), before, name + "items");
            helper.assertTrue(item.isAlive() && item.getItem() == stack, name + "another stack is on the ground");
            helper.assertValueEqual(effects, 0L, name + "effects");
        } else {
            var dropped = CobblemonRefusedItemGameTest.ground(entity).stream().filter(other -> other != item).map(ItemEntity::getItem).toList();
            helper.assertValueEqual(stack.getCount(), ground.getCount() - 1, name + "count on the ground");
            helper.assertTrue(pokemon.heldItem().is(ground.getItem()), name + "held item: " + pokemon.heldItem());
            helper.assertTrue(held.isEmpty() ? dropped.isEmpty() : dropped.size() == 1 && ItemStack.matches(dropped.getFirst(), held), name + "dropped: " + dropped);
            helper.assertValueEqual(effects, 1L, name + "effects");
        }

        CobblemonRefusedItemGameTest.ground(entity).forEach(ItemEntity::discard);
        entity.discard();
    }

    /**
     * Runs the real task of Cobblemon that picks up an item.
     *
     * @param helper the helper of the running test
     * @param entity the entity of the Pokémon
     * @param item the item entity
     * @return {@code true} if the task tried to pick up the item
     */
    private static boolean runPickUp(GameTestHelper helper, PokemonEntity entity, ItemEntity item) {
        CobblemonRefusedItemGameTest.want(entity, item);
        var always = MoLangExtensionsKt.asExpression("true");
        var reach = MoLangExtensionsKt.asExpression("2.0");
        return PickUpItemTask.INSTANCE.create(always, reach).tryStart(helper.getLevel(), entity, helper.getLevel().getGameTime());
    }

    /**
     * Sends the chunk of an entity to a player, so that the player gets the packets of the entities in it.
     *
     * @param player the player
     * @param entity the entity
     */
    private static void receiveChunks(ServerPlayer player, PokemonEntity entity) {
        player.serverLevel().getChunkSource().move(player);
        var sender = player.connection.chunkSender;
        for (var batch = 0; sender.isPending(entity.chunkPosition().toLong()); batch++) {
            if (batch > CHUNK_BATCHES) {
                throw new GameTestAssertException("The player did not get the chunk of the Pokémon");
            }

            sender.sendNextChunks(player);
            sender.onChunkBatchReceivedByClient(64);
        }
    }

    /**
     * Makes a Pokémon want an item entity, as the sensor of Cobblemon does for the species that collect items.
     *
     * @param entity the entity of the Pokémon
     * @param item the item entity
     */
    @SuppressWarnings("unchecked")
    private static void want(PokemonEntity entity, ItemEntity item) {
        try {
            var brain = entity.getBrain();
            Map<MemoryModuleType<?>, Optional<? extends ExpirableValue<?>>> memories = null;
            for (var field : Brain.class.getDeclaredFields()) {
                if (field.getType() == Map.class) {
                    field.setAccessible(true);
                    var map = (Map<?, ?>) field.get(brain);
                    if (map.keySet().stream().anyMatch(MemoryModuleType.class::isInstance)) {
                        memories = (Map<MemoryModuleType<?>, Optional<? extends ExpirableValue<?>>>) map;
                    }
                }
            }

            if (memories == null) {
                throw new GameTestAssertException("The Pokémon has no memories");
            }

            memories.put(MemoryModuleType.WALK_TARGET, Optional.empty());
            memories.put(CobblemonMemories.IS_CONSUMING_ITEM, Optional.empty());
            memories.put(CobblemonMemories.TIME_TRYING_TO_REACH_WANTED_ITEM, Optional.empty());
            memories.put(MemoryModuleType.NEAREST_VISIBLE_WANTED_ITEM, Optional.of(ExpirableValue.of(item)));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not set the memories of the Pokémon", e);
        }
    }

    /**
     * Counts the changes of a held item that Cobblemon reports to all mods.
     *
     * @param pokemon the Pokémon
     * @return the number of changes from now on
     */
    private static AtomicInteger changes(Pokemon pokemon) {
        return CobblemonRefusedItemGameTest.changes(CobblemonEvents.HELD_ITEM_POST, pokemon);
    }

    /**
     * Counts the changes of a Pokémon that an event of Cobblemon reports to all mods.
     *
     * @param observable the event after a change
     * @param pokemon the Pokémon
     * @return the number of changes from now on
     */
    private static AtomicInteger changes(Observable<HeldItemEvent.Post> observable, Pokemon pokemon) {
        var changes = new AtomicInteger();
        observable.subscribe(Priority.HIGHEST, (Consumer<HeldItemEvent.Post>) event -> {
            if (event.getPokemon() == pokemon) {
                changes.incrementAndGet();
            }
        });
        return changes;
    }

    /**
     * Counts the packets of a type.
     *
     * @param packets the packets
     * @param type the type
     * @return the number of packets
     */
    private static long count(List<Packet<?>> packets, Class<? extends Packet<?>> type) {
        return packets.stream().filter(type::isInstance).count();
    }

    /**
     * Gets the item entities near a Pokémon.
     *
     * @param entity the entity of the Pokémon
     * @return the item entities
     */
    private static List<ItemEntity> ground(PokemonEntity entity) {
        return entity.level().getEntitiesOfClass(ItemEntity.class, entity.getBoundingBox().inflate(RANGE), item -> !item.isRemoved());
    }

    /**
     * Lists all items with their places: the slots and the cursor of the player, the Pokémon and the ground.
     *
     * @param player the player
     * @param entity the entity of the Pokémon
     * @return the items
     */
    private static List<String> items(ServerPlayer player, PokemonEntity entity) {
        var items = new ArrayList<String>();
        for (var slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            if (!player.getInventory().getItem(slot).isEmpty()) {
                items.add("slot " + slot + ": " + player.getInventory().getItem(slot));
            }
        }

        items.add("cursor: " + player.containerMenu.getCarried());
        items.add("Pokémon: " + entity.getPokemon().heldItem() + ", cosmetic " + entity.getPokemon().cosmeticItem());
        CobblemonRefusedItemGameTest.ground(entity).forEach(item -> items.add("ground " + item.getId() + ": " + item.getItem()));
        return items;
    }

    /**
     * Subscribes a listener before the first one of Atlantis, as a mod that loads earlier can do.
     *
     * @param observable the event of Cobblemon
     * @param listener the listener
     */
    @SuppressWarnings("unchecked")
    private static void subscribeFirst(SimpleObservable<HeldItemEvent.Pre> observable, Consumer<HeldItemEvent.Pre> listener) {
        try {
            var field = SimpleObservable.class.getDeclaredField("subscriptions");
            field.setAccessible(true);
            var subscriptions = (PrioritizedList<ObservableSubscription<HeldItemEvent.Pre>>) field.get(observable);
            var others = List.copyOf(subscriptions.getMapping().get(Priority.HIGHEST));
            others.forEach(subscription -> subscriptions.remove(Priority.HIGHEST, subscription));
            observable.subscribe(Priority.HIGHEST, listener);
            others.forEach(subscription -> subscriptions.add(Priority.HIGHEST, subscription));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not read the listeners of Cobblemon", e);
        }
    }

    /**
     * The mods that can cancel a change, in the order in which Cobblemon asks them.
     */
    private enum Canceller {

        NATIVE_FIRST,
        NATIVE,
        ATLANTIS,
        NATIVE_LAST;

        /**
         * Cancels each change of the held item of a Pokémon from now on.
         *
         * @param pokemon the Pokémon
         */
        void cancel(Pokemon pokemon) {
            if (this == ATLANTIS) {
                CobblemonFixture.listen(UEvent.POKEMON_HELD_ITEM_PRE, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> payload.cancel());
            } else {
                this.cancel(CobblemonEvents.HELD_ITEM_PRE, pokemon);
            }
        }

        /**
         * Cancels each change of an item of a Pokémon from now on, with a listener of another mod.
         *
         * @param observable the event of Cobblemon before the change
         * @param pokemon the Pokémon
         */
        void cancel(SimpleObservable<HeldItemEvent.Pre> observable, Pokemon pokemon) {
            Consumer<HeldItemEvent.Pre> listener = event -> {
                if (event.getPokemon() == pokemon) {
                    event.cancel();
                }
            };
            switch (this) {
                case NATIVE_FIRST -> CobblemonRefusedItemGameTest.subscribeFirst(observable, listener);
                case NATIVE -> observable.subscribe(Priority.NORMAL, listener);
                case NATIVE_LAST -> observable.subscribe(Priority.LOWEST, listener);
                case ATLANTIS -> throw new IllegalArgumentException("Atlantis cancels its own event");
            }
        }
    }

    /**
     * The ways to refuse a change. Each {@link Canceller} is one. In the others, a listener of Atlantis or of another mod, or
     * both, gives the Pokémon another stack first.
     */
    private enum Refusal {

        NATIVE_FIRST(Canceller.NATIVE_FIRST::cancel),
        NATIVE(Canceller.NATIVE::cancel),
        ATLANTIS(Canceller.ATLANTIS::cancel),
        NATIVE_LAST(Canceller.NATIVE_LAST::cancel),
        SET_ITEM_THEN_NATIVE(pokemon -> {
            Refusal.setItem(pokemon);
            Canceller.NATIVE_LAST.cancel(pokemon);
        }),
        SET_ITEM_THEN_REPLACED_THEN_NATIVE(pokemon -> {
            Refusal.setItem(pokemon);
            CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.LOWEST, Refusal.replace(pokemon));
            Canceller.NATIVE_LAST.cancel(pokemon);
        }),
        REPLACED_THEN_ATLANTIS(pokemon -> {
            CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.LOW, Refusal.replace(pokemon));
            Canceller.ATLANTIS.cancel(pokemon);
        }),
        REPLACED_THEN_SET_ITEM_THEN_NATIVE(pokemon -> {
            CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.LOW, Refusal.replace(pokemon));
            Refusal.setItem(pokemon);
            Canceller.NATIVE_LAST.cancel(pokemon);
        }),
        REPLACED_FIRST_THEN_ATLANTIS(pokemon -> {
            CobblemonRefusedItemGameTest.subscribeFirst(CobblemonEvents.HELD_ITEM_PRE, Refusal.replace(pokemon));
            Canceller.ATLANTIS.cancel(pokemon);
        }),
        REPLACED_FIRST_THEN_SET_ITEM_THEN_NATIVE(pokemon -> {
            CobblemonRefusedItemGameTest.subscribeFirst(CobblemonEvents.HELD_ITEM_PRE, Refusal.replace(pokemon));
            Refusal.setItem(pokemon);
            Canceller.NATIVE_LAST.cancel(pokemon);
        });

        private final Consumer<Pokemon> listeners;

        /**
         * Creates a way to refuse a change.
         *
         * @param listeners registers the listeners for a Pokémon
         */
        Refusal(Consumer<Pokemon> listeners) {
            this.listeners = listeners;
        }

        /**
         * Refuses each change of the held item of a Pokémon from now on.
         *
         * @param pokemon the Pokémon
         */
        void listen(Pokemon pokemon) {
            this.listeners.accept(pokemon);
        }

        /**
         * Makes a listener of another mod that gives the Pokémon an emerald, which is also the item that some of the tested
         * Pokémon hold. Cobblemon still takes one item, from the emerald.
         *
         * @param pokemon the Pokémon
         * @return the listener
         */
        private static Consumer<HeldItemEvent.Pre> replace(Pokemon pokemon) {
            return event -> {
                if (event.getPokemon() == pokemon) {
                    event.setReceiving(new ItemStack(Items.EMERALD));
                }
            };
        }

        /**
         * Lets an Atlantis listener give the Pokémon an ingot.
         *
         * @param pokemon the Pokémon
         */
        private static void setItem(Pokemon pokemon) {
            CobblemonFixture.listen(UEvent.POKEMON_HELD_ITEM_PRE, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> payload.setItem(new ItemStack(Items.GOLD_INGOT)));
        }
    }
}
