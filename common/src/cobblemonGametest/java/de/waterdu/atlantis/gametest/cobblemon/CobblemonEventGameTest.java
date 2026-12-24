package de.waterdu.atlantis.gametest.cobblemon;

import com.cobblemon.mod.common.CobblemonEntities;
import com.cobblemon.mod.common.api.Priority;
import com.cobblemon.mod.common.api.events.CobblemonEvents;
import com.cobblemon.mod.common.api.events.pokemon.HeldItemEvent;
import com.cobblemon.mod.common.api.pokeball.PokeBalls;
import com.cobblemon.mod.common.api.pokeball.catching.CaptureContext;
import com.cobblemon.mod.common.api.pokemon.experience.CommandExperienceSource;
import com.cobblemon.mod.common.api.storage.party.PartyPosition;
import com.cobblemon.mod.common.client.storage.ClientParty;
import com.cobblemon.mod.common.entity.pokeball.EmptyPokeBallEntity;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.google.gson.JsonObject;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.AtlantisGameTests;
import de.waterdu.atlantis.gametest.GameTestFields;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.level.runtime.spec.RuntimeLevelSpec;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Modifier;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Tests that the Cobblemon events reach the loader-neutral events once and with the right meaning, and that listeners
 * that cancel or change them lose and duplicate nothing.
 */
public final class CobblemonEventGameTest {

    private static final int LEVEL_TIMEOUT = 100_000;

    /**
     * Prevents instantiation.
     */
    private CobblemonEventGameTest() {}

    /**
     * Checks that an item that a listener replaces is used up, and that the stack of the listener does not change.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aReplacedHeldItemUsesTheOfferedItem(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.give(player, "pikachu");
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        var replacement = new ItemStack(Items.GOLD_INGOT, 5);
        CobblemonFixture.listen(UEvent.POKEMON_HELD_ITEM_PRE, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> payload.setItem(replacement));
        player.getInventory().setItem(player.getInventory().selected, new ItemStack(Items.DIAMOND, 5));

        entity.offerHeldItem(player, player.getMainHandItem());

        helper.assertValueEqual(CobblemonEventGameTest.count(player, Items.DIAMOND), 4, "offered items that are left");
        helper.assertTrue(ItemStack.matches(pokemon.heldItem(), new ItemStack(Items.GOLD_INGOT)), "held item: " + pokemon.heldItem());
        helper.assertValueEqual(replacement.getCount(), 5, "count of the stack of the listener");
        helper.succeed();
    }

    /**
     * Checks that a player keeps exactly the offered stack when a listener cancels, for a stack with room, a full stack
     * and an item that does not stack.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelledOfferKeepsTheStack(GameTestHelper helper) {
        for (var stack : List.of(new ItemStack(Items.DIAMOND, 5), new ItemStack(Items.DIAMOND, 64), new ItemStack(Items.DIAMOND_SWORD))) {
            var player = CobblemonFixture.player(helper);
            var pokemon = CobblemonFixture.give(player, "pikachu");
            pokemon.swapHeldItem(new ItemStack(Items.EMERALD), false, false);
            var entity = CobblemonFixture.sendOut(helper, pokemon);
            CobblemonEventGameTest.forbid(pokemon.getUuid());
            player.getInventory().setItem(player.getInventory().selected, stack.copy());

            entity.offerHeldItem(player, player.getMainHandItem());

            helper.assertTrue(ItemStack.matches(player.getMainHandItem(), stack), "the hand has " + player.getMainHandItem() + ", not " + stack);
            helper.assertValueEqual(CobblemonEventGameTest.count(player, stack.getItem()), stack.getCount(), "items of the player");
            helper.assertTrue(pokemon.heldItem().is(Items.EMERALD), "held item: " + pokemon.heldItem());
            entity.discard();
        }

        helper.succeed();
    }

    /**
     * Checks that a player cannot take the held item with an empty hand when a listener cancels, and that the event after
     * the change does not fire.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelledTakeKeepsTheHeldItem(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.give(player, "pikachu");
        pokemon.swapHeldItem(new ItemStack(Items.EMERALD), false, false);
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        CobblemonEventGameTest.forbid(pokemon.getUuid());
        var changes = new AtomicInteger();
        CobblemonFixture.listen(UEvent.POKEMON_HELD_ITEM_POST, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> changes.incrementAndGet());

        entity.offerHeldItem(player, player.getMainHandItem());

        helper.assertTrue(pokemon.heldItem().is(Items.EMERALD), "held item: " + pokemon.heldItem());
        helper.assertValueEqual(CobblemonEventGameTest.count(player, Items.EMERALD), 0, "emeralds of the player");
        helper.assertValueEqual(changes.get(), 0, "events after the change");
        helper.succeed();
    }

    /**
     * Checks that the stack of an item entity stays the only one when a listener cancels that a Pokémon picks it up, and
     * that a stack that nobody else holds comes back from a cancelled swap.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelledPickUpLeavesOneItem(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.give(player, "pikachu");
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        CobblemonEventGameTest.forbid(pokemon.getUuid());
        var item = new ItemEntity(helper.getLevel(), entity.getX(), entity.getY(), entity.getZ(), new ItemStack(Items.DIAMOND, 3));
        helper.getLevel().addFreshEntity(item);

        helper.assertTrue(pokemon.swapHeldItem(item.getItem(), true, true).isEmpty(), "the Pokémon would drop the stack of the item entity again");
        helper.assertValueEqual(item.getItem().getCount(), 3, "count of the item entity");
        item.discard();

        var loose = new ItemStack(Items.DIAMOND, 2);
        helper.assertTrue(pokemon.swapHeldItem(loose, true, true) == loose, "a stack that nobody else holds is lost");
        helper.assertValueEqual(loose.getCount(), 2, "count of the stack");
        helper.succeed();
    }

    /**
     * Checks that a recall event fires for a Pokémon that is out, and not for one that leaves the party in its ball.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void onlyAPokemonThatIsOutIsRecalled(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.give(player, "pikachu");
        var recalls = new AtomicInteger();
        CobblemonFixture.listen(UEvent.POKEMON_RECALL, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> recalls.incrementAndGet());

        CobblemonFixture.party(player).remove(pokemon);
        helper.assertValueEqual(recalls.get(), 0, "recall events of a Pokémon in its ball");

        CobblemonFixture.party(player).add(pokemon);
        CobblemonFixture.sendOut(helper, pokemon);
        pokemon.recall();
        helper.assertValueEqual(recalls.get(), 1, "recall events of a Pokémon that is out");
        helper.succeed();
    }

    /**
     * Checks that a Pokémon that is read or copied fires no friendship and no faint event, and that a Pokémon in a party
     * does.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void readsAndCopiesFireNothing(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.give(player, "pikachu");
        var friendship = new AtomicInteger();
        var faints = new AtomicInteger();
        CobblemonFixture.listen(UEvent.POKEMON_FRIENDSHIP_CHANGE, payload -> payload.player() == player || payload.pokemon().ownerUUID() == null, payload -> friendship.incrementAndGet());
        CobblemonFixture.listen(UEvent.POKEMON_FAINT, payload -> payload.player() == player || payload.pokemon().ownerUUID() == null, payload -> faints.incrementAndGet());

        pokemon.setFriendship(200, true);
        helper.assertValueEqual(friendship.get(), 1, "events of a real change");
        pokemon.setFriendship(200, true);
        helper.assertValueEqual(friendship.get(), 1, "events of a change to the same value");
        pokemon.setCurrentHealth(0);
        helper.assertValueEqual(faints.get(), 1, "events of a real faint");
        var before = friendship.get();

        CobblemonFixture.wrap(pokemon).copy();
        Pokemon.Companion.loadFromJSON(player.registryAccess(), pokemon.saveToJSON(player.registryAccess(), new JsonObject()));

        helper.assertValueEqual(friendship.get(), before, "friendship events after a copy and a read");
        helper.assertValueEqual(faints.get(), 1, "faint events after a copy and a read");
        helper.succeed();
    }

    /**
     * Checks that a Pokémon without a store fires the friendship and faint events for its entity on the server side, and not
     * for an entity on the client side, whose values the server sends. The entity is in a runtime level of this test, which
     * says that it is on the client side for the time of the change, so no other test sees it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = LEVEL_TIMEOUT)
    public static void theEntityOfTheClientFiresNothing(GameTestHelper helper) {
        var spec = RuntimeLevelSpec.builder(AtlantisGameTests.NAMESPACE, "client_side_" + UUID.randomUUID()).generator(AtlantisLevelRegistry.VOID_CHUNK_GENERATOR).build();
        var created = RuntimeLevels.create(spec);
        GameTestWaits.atTheEnd(helper, () -> RuntimeLevels.remove(spec.key()));
        var pokemon = CobblemonFixture.pokemon("pikachu");
        var events = CobblemonEventGameTest.countChanges(pokemon);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(created.isDone(), "the level is not created"))
                .thenExecute(() -> {
                    var level = created.join().level();
                    level.setChunkForced(0, 0, true);
                    pokemon.sendOut(level, new Vec3(8, 64, 8), null, sent -> {
                        sent.setNoGravity(true);
                        return kotlin.Unit.INSTANCE;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(pokemon.getEntity() != null, "the Pokémon is not in the level"))
                .thenExecute(() -> {
                    events.set(0);
                    CobblemonEventGameTest.onTheClientSide(created.join().level(), () -> CobblemonEventGameTest.faint(pokemon));
                    helper.assertTrue(pokemon.getEntity() != null, "the entity is gone");
                    helper.assertValueEqual(events.get(), 0, "events of the client side");

                    pokemon.setCurrentHealth(pokemon.getMaxHealth());
                    CobblemonEventGameTest.faint(pokemon);
                    helper.assertTrue(events.get() >= 2, "events of the server side: " + events.get());
                })
                .thenSucceed();
    }

    /**
     * Checks that the copy of a Pokémon in the party that a client holds fires no friendship and no faint event, and that a
     * Pokémon in a party of the server does.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void thePartyOfTheClientFiresNothing(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.pokemon("pikachu");
        var party = new ClientParty(player.getUUID(), 6);
        party.set(new PartyPosition(0), pokemon);
        var events = CobblemonEventGameTest.countChanges(pokemon);

        CobblemonEventGameTest.faint(pokemon);
        helper.assertTrue(party.get(0) == pokemon, "the party of the client does not hold the Pokémon");
        helper.assertValueEqual(events.get(), 0, "events of the party of the client");

        pokemon.setCurrentHealth(pokemon.getMaxHealth());
        CobblemonFixture.party(player).add(pokemon);
        CobblemonEventGameTest.faint(pokemon);
        helper.assertTrue(events.get() >= 2, "events of the party of the server: " + events.get());
        helper.succeed();
    }

    /**
     * Checks that the event after a change of the held item fires once for a Pokémon of the server, and not for the copy of the
     * client, to which Cobblemon gives the new item in the same process in single player.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void theHeldItemOfTheClientFiresNothing(GameTestHelper helper) {
        var pokemon = CobblemonFixture.pokemon("pikachu");
        var events = new AtomicInteger();
        CobblemonFixture.listen(UEvent.POKEMON_HELD_ITEM_POST, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> events.incrementAndGet());

        pokemon.swapHeldItem(new ItemStack(Items.EMERALD), false, false);
        helper.assertValueEqual(events.get(), 1, "events of the server side");

        pokemon.setClient$common(true);
        pokemon.swapHeldItem(new ItemStack(Items.DIAMOND), false, false);
        helper.assertTrue(pokemon.heldItem().is(Items.DIAMOND), "the copy of the client did not change");
        helper.assertValueEqual(events.get(), 1, "events with the copy of the client");
        helper.succeed();
    }

    /**
     * Counts the friendship and faint events of a Pokémon.
     *
     * @param pokemon the Pokémon
     * @return the number of events so far
     */
    private static AtomicInteger countChanges(Pokemon pokemon) {
        var events = new AtomicInteger();
        CobblemonFixture.listen(UEvent.POKEMON_FRIENDSHIP_CHANGE, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> events.incrementAndGet());
        CobblemonFixture.listen(UEvent.POKEMON_FAINT, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> events.incrementAndGet());
        return events;
    }

    /**
     * Changes the friendship of a Pokémon, and then lets it faint.
     *
     * @param pokemon the Pokémon, which has health
     */
    private static void faint(Pokemon pokemon) {
        pokemon.setFriendship(pokemon.getFriendship() == 200 ? 100 : 200, true);
        pokemon.setCurrentHealth(0);
    }

    /**
     * Runs an action while a level says that it is on the client side.
     *
     * @param level the level, which no other test uses
     * @param action the action
     */
    private static void onTheClientSide(Level level, Runnable action) {
        try {
            var field = GameTestFields.find(Level.class, candidate -> candidate.getType() == boolean.class && candidate.getModifiers() == (Modifier.PUBLIC | Modifier.FINAL));
            field.setBoolean(level, true);
            try {
                action.run();
            } finally {
                field.setBoolean(level, false);
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * Checks that a listener of another mod can take the offered item itself and give the Pokémon a stack of its own.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aListenerCanTakeTheOfferedItemItself(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.give(player, "pikachu");
        var entity = CobblemonFixture.sendOut(helper, pokemon);
        CobblemonEvents.HELD_ITEM_PRE.subscribe(Priority.NORMAL, (Consumer<HeldItemEvent.Pre>) event -> {
            if (event.getPokemon() == pokemon) {
                event.getReceiving().shrink(1);
                event.setReceiving(new ItemStack(Items.GOLD_INGOT));
                event.setDecrement(false);
            }
        });
        player.getInventory().setItem(player.getInventory().selected, new ItemStack(Items.DIAMOND));

        entity.offerHeldItem(player, player.getMainHandItem());

        helper.assertValueEqual(CobblemonEventGameTest.count(player, Items.DIAMOND), 0, "offered items that are left");
        helper.assertTrue(pokemon.heldItem().is(Items.GOLD_INGOT), "held item: " + pokemon.heldItem());
        helper.succeed();
    }

    /**
     * Checks that a cancelled level up keeps the level and the experience, up to one point below the next level, and that
     * the Pokémon levels up normally later.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelledLevelUpKeepsTheExperience(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.give(player, "pikachu level=20");
        var group = pokemon.getExperienceGroup();
        var last = group.getExperience(21) - 1;
        var cancel = new boolean[]{true};
        CobblemonFixture.listen(UEvent.POKEMON_LEVEL_UP, payload -> cancel[0] && payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> payload.cancel());
        pokemon.setExperienceAndUpdateLevel(last - 10);

        for (var gain : new int[]{50, 100_000, 1}) {
            pokemon.addExperience(new CommandExperienceSource(player.createCommandSourceStack()), gain);
            helper.assertValueEqual(pokemon.getLevel(), 20, "level after " + gain + " experience");
            helper.assertValueEqual(pokemon.getExperience(), last, "experience after " + gain + " experience");
        }

        cancel[0] = false;
        pokemon.addExperience(new CommandExperienceSource(player.createCommandSourceStack()), 1);
        helper.assertValueEqual(pokemon.getLevel(), 21, "level without the listener");
        helper.assertValueEqual(pokemon.getExperience(), last + 1, "experience without the listener");
        helper.succeed();
    }

    /**
     * Checks that a listener that lowers the new level gives that level with the experience just below the next one.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aLoweredLevelUpKeepsTheExperience(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.give(player, "pikachu level=20");
        CobblemonFixture.listen(UEvent.POKEMON_LEVEL_UP, payload -> payload.pokemon().uuid().equals(pokemon.getUuid()), payload -> payload.setNewLevel(22));

        pokemon.addExperience(new CommandExperienceSource(player.createCommandSourceStack()), 100_000);

        helper.assertValueEqual(pokemon.getLevel(), 22, "level");
        helper.assertValueEqual(pokemon.getExperience(), pokemon.getExperienceGroup().getExperience(23) - 1, "experience");
        helper.succeed();
    }

    /**
     * Checks that a failed capture fires when the Pokémon breaks free, not when the ball calculates the result.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void aFailedCaptureFiresAtTheBreakOut(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var throwing = new Throw(helper, player, false);
        var atBreakOut = new boolean[1];
        CobblemonFixture.listen(UEvent.POKEMON_CAPTURE_FAIL, payload -> payload.player() == player, payload -> atBreakOut[0] = throwing.ball.getCaptureState() == EmptyPokeBallEntity.CaptureState.BROKEN_FREE);

        helper.succeedWhen(() -> {
            helper.assertTrue(throwing.calculated.get() == 1, "the ball did not calculate the capture");
            helper.assertValueEqual(throwing.fails.get(), 1, "fail events");
            helper.assertTrue(atBreakOut[0], "the event fired before the break out");
            helper.assertValueEqual(throwing.successes.get(), 0, "success events");
        });
    }

    /**
     * Checks that a listener that turns a failed capture into a success gives one success event and no fail event.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 600)
    public static void aChangedCaptureFiresOneResult(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var throwing = new Throw(helper, player, true);

        helper.runAfterDelay(400, () -> {
            helper.assertValueEqual(throwing.successes.get(), 1, "success events");
            helper.assertValueEqual(throwing.fails.get(), 0, "fail events");
            helper.succeed();
        });
    }

    /**
     * Checks that a capture that ends because the Pokémon is gone fires one fail event.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void aCaptureOfALostPokemonFails(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var throwing = new Throw(helper, player, false);
        helper.runAfterDelay(20, () -> throwing.target.discard());

        helper.runAfterDelay(60, () -> {
            helper.assertValueEqual(throwing.fails.get(), 1, "fail events");
            helper.assertValueEqual(throwing.successes.get(), 0, "success events");
            helper.succeed();
        });
    }

    /**
     * Checks that a listener that cancels the hit of the ball gets no fail event for a capture that never started.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void aCancelledHitFiresNoFail(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var starts = new AtomicInteger();
        CobblemonFixture.listen(UEvent.POKEMON_CAPTURE_START, payload -> payload.player() == player, payload -> {
            starts.incrementAndGet();
            payload.cancel();
        });
        var throwing = new Throw(helper, player, false);

        helper.runAfterDelay(60, () -> {
            helper.assertValueEqual(starts.get(), 1, "start events");
            helper.assertValueEqual(throwing.fails.get(), 0, "fail events");
            helper.succeed();
        });
    }

    /**
     * Cancels each change of the held item of a Pokémon.
     *
     * @param pokemon the UUID of the Pokémon
     */
    private static void forbid(UUID pokemon) {
        CobblemonFixture.listen(UEvent.POKEMON_HELD_ITEM_PRE, payload -> payload.pokemon().uuid().equals(pokemon), payload -> payload.cancel());
    }

    /**
     * Counts the items of a type in the main inventory and the hotbar.
     *
     * @param player the player
     * @param item the item
     * @return the number of items
     */
    private static int count(ServerPlayer player, Item item) {
        return player.getInventory().items.stream().filter(stack -> stack.is(item)).mapToInt(ItemStack::getCount).sum();
    }

    /**
     * A Poké Ball that a player throws at a wild Pokémon, and the events of its capture.
     */
    private static final class Throw {

        private final PokemonEntity target;
        private final EmptyPokeBallEntity ball;
        private final AtomicInteger calculated = new AtomicInteger();
        private final AtomicInteger fails = new AtomicInteger();
        private final AtomicInteger successes = new AtomicInteger();

        /**
         * Spawns the Pokémon and throws the ball at it.
         *
         * @param helper the helper of the running test
         * @param player the player who throws
         * @param caught {@code true} if a late listener makes the capture a success, {@code false} for a failure
         */
        private Throw(GameTestHelper helper, ServerPlayer player, boolean caught) {
            CobblemonFixture.listen(UEvent.POKEMON_CAPTURE_FAIL, payload -> payload.player() == player, payload -> this.fails.incrementAndGet());
            CobblemonFixture.listen(UEvent.POKEMON_CAPTURE_SUCCESS, payload -> payload.player() == player, payload -> this.successes.incrementAndGet());
            CobblemonEvents.POKE_BALL_CAPTURE_CALCULATED.subscribe(Priority.HIGHEST, event -> {
                if (event.getThrower() == player) {
                    event.setCaptureResult(new CaptureContext(1, false, false));
                }
            });
            CobblemonEvents.POKE_BALL_CAPTURE_CALCULATED.subscribe(Priority.LOWEST, event -> {
                if (event.getThrower() == player) {
                    this.calculated.incrementAndGet();
                    event.setCaptureResult(new CaptureContext(caught ? 4 : 1, caught, false));
                }
            });

            var position = helper.absoluteVec(new Vec3(3, 2, 3));
            this.target = new PokemonEntity(helper.getLevel(), CobblemonFixture.pokemon("pikachu level=5"), CobblemonEntities.POKEMON);
            this.target.setPos(position);
            this.target.setNoAi(true);
            helper.getLevel().addFreshEntity(this.target);
            this.ball = new EmptyPokeBallEntity(PokeBalls.INSTANCE.getPOKE_BALL(), helper.getLevel(), player, CobblemonEntities.EMPTY_POKEBALL);
            this.ball.setPos(position.add(0, this.target.getBbHeight() + 0.5, 0));
            this.ball.setDeltaMovement(0, -0.6, 0);
            helper.getLevel().addFreshEntity(this.ball);
        }
    }
}
