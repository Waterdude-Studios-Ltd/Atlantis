package de.waterdu.atlantis.gametest.pixelmon;

import com.pixelmonmod.pixelmon.Pixelmon;
import com.pixelmonmod.pixelmon.api.events.EvolveEvent;
import com.pixelmonmod.pixelmon.api.events.MegaEvolutionEvent;
import com.pixelmonmod.pixelmon.api.events.PokemonReceivedEvent;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import com.pixelmonmod.pixelmon.battles.BattleRegistry;
import com.pixelmonmod.pixelmon.config.starter.StarterList;
import com.pixelmonmod.pixelmon.entities.pixelmon.helpers.EvolutionQuery;
import com.pixelmonmod.pixelmon.enums.EnumMegaItem;
import com.pixelmonmod.pixelmon.init.registry.ItemRegistration;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.impl.pixelmon.event.ClientThread;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.pokemon.PokemonEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleSettings;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattle;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * Tests that the Pixelmon events reach the loader-neutral events once and with the right meaning.
 */
public final class PixelmonEventGameTest {

    /**
     * Prevents instantiation.
     */
    private PixelmonEventGameTest() {}

    /**
     * Checks which thread counts as the client thread, for the events that Pixelmon's editor screen also posts there. The
     * GameTest server has no client, so the server stands for the event loop of the client.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void onlyTheLoopOfTheClientIsTheClientThread(GameTestHelper helper) {
        var server = helper.getLevel().getServer();

        helper.assertTrue(ClientThread.isCurrent(true, () -> server), "the thread of the loop does not count");
        helper.assertFalse(CompletableFuture.supplyAsync(() -> ClientThread.isCurrent(true, () -> server)).join(), "another thread counts");
        helper.assertFalse(ClientThread.isCurrent(true, () -> null), "a client that did not start counts");
        helper.assertFalse(ClientThread.isCurrent(false, () -> {
            throw new IllegalStateException("A dedicated server asks for the client");
        }), "a dedicated server counts");
        helper.succeed();
    }

    /**
     * Checks that no event fires for a Pokémon that another thread makes, as the world generation does for a structure, and
     * that a Pokémon of a player still counts there.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aPokemonThatAnotherThreadMakesFiresNothing(GameTestHelper helper) {
        var owned = PixelmonFixture.give(PixelmonFixture.player(helper), "pikachu");
        var made = PixelmonFixture.pokemon("eevee");
        var events = Collections.synchronizedList(new ArrayList<UUID>());
        Predicate<PokemonEventPayload> ours = payload -> Set.of(owned.getUUID(), made.getUUID()).contains(payload.pokemon().uuid());
        PixelmonFixture.listen(UEvent.POKEMON_FRIENDSHIP_CHANGE, ours::test, payload -> events.add(payload.pokemon().uuid()));
        PixelmonFixture.listen(UEvent.POKEMON_FAINT, ours::test, payload -> events.add(payload.pokemon().uuid()));

        CompletableFuture.runAsync(() -> {
            made.setFriendship(200);
            made.setHealth(0);
        }).join();
        helper.assertTrue(events.isEmpty(), "a Pokémon that is only made fired an event");

        CompletableFuture.runAsync(() -> owned.setFriendship(200)).join();
        helper.assertValueEqual(events, List.of(owned.getUUID()), "events of the Pokémon of the player");

        helper.succeed();
    }

    /**
     * Checks that a Pokémon that is only made, read or copied on the server thread fires no friendship event, and that it does
     * not when it enters a party.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aPokemonThatIsOnlyMadeFiresNoFriendshipEvent(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var made = PixelmonFixture.pokemon("eevee");
        var events = PixelmonEventGameTest.friendships(made);

        made.setFriendship(100);
        PixelmonFixture.party(player).add(made);
        helper.assertTrue(events.isEmpty(), "a Pokémon that is only made fired an event");

        made.getOrSpawnPixelmon(player);
        PixelmonFixture.wrap(made).copy().setFriendship(50);
        Mods.pokemon().parsePokemon(PixelmonFixture.wrap(made).toCompoundTag()).setFriendship(60);
        helper.assertTrue(events.isEmpty(), "a copy of a Pokémon that is out fired an event");
        helper.succeed();
    }

    /**
     * Checks that each new value of a Pokémon in a party, in a PC and in the world fires one friendship event, and that the same
     * value fires none.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void eachRealFriendshipChangeFiresOnce(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var owned = PixelmonFixture.give(player, "pikachu");
        var stored = PixelmonFixture.pokemon("eevee");
        Mods.pokemon().pc(PlayerReference.get(player)).add(PixelmonFixture.wrap(stored));
        var wild = PixelmonFixture.pokemon("bidoof");
        var entity = PixelmonFixture.wrap(wild).spawn(helper.getLevel(), helper.absoluteVec(new Vec3(1.5, 2, 1.5)));

        for (var pokemon : List.of(owned, stored, wild)) {
            pokemon.setFriendship(10);
            var events = PixelmonEventGameTest.friendships(pokemon);

            PixelmonFixture.wrap(pokemon).setFriendship(20);
            pokemon.increaseFriendship(5);
            pokemon.setFriendship(25);

            helper.assertValueEqual(events, List.of(20, 25), "friendship events of " + pokemon.getSpecies().getName());
        }

        ((Entity) entity.dereference()).discard();
        helper.succeed();
    }

    /**
     * Checks that a change in a battle fires one friendship event, when Pixelmon writes the value of its copy to the Pokémon.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aFriendshipChangeInABattleFiresOnce(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var other = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu", "lvl:20");
        PixelmonFixture.give(other, "eevee", "lvl:20");
        pokemon.setFriendship(100);
        var events = PixelmonEventGameTest.friendships(pokemon);
        var battle = Mods.pokemon().startPlayerBattle(player, null, other, null, BattleSettings.defaults()).join();
        helper.assertTrue(battle != null, "the battle did not start");

        helper.runAfterDelay(30, () -> {
            var fighter = BattleRegistry.getBattle(player).getParticipantForEntity(player).allPokemon[0];
            helper.assertTrue(events.isEmpty(), "the start of the battle fired " + events);

            fighter.adjustFriendship(5);
            fighter.writeChangesToOriginalPokemon();
            helper.assertValueEqual(events, List.of(105), "friendship events in the battle");

            battle.end(BattleEndReason.OTHER);
            helper.assertValueEqual(events, List.of(105), "friendship events after the battle");
            helper.succeed();
        });
    }

    /**
     * Records the new values of the friendship events of a Pokémon and its copies from now on.
     *
     * @param pokemon the Pokémon
     * @return the live list of the values
     */
    private static List<Integer> friendships(Pokemon pokemon) {
        var values = new ArrayList<Integer>();
        PixelmonFixture.listen(UEvent.POKEMON_FRIENDSHIP_CHANGE, payload -> payload.pokemon().uuid().equals(pokemon.getUUID()), payload -> values.add(payload.newFriendship()));
        return values;
    }

    /**
     * Checks that the friendship and faint events fire on the server thread.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void friendshipAndFaintFireOnTheServer(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        var friendship = new AtomicInteger();
        var faints = new AtomicInteger();
        PixelmonFixture.listen(UEvent.POKEMON_FRIENDSHIP_CHANGE, payload -> payload.pokemon().uuid().equals(pokemon.getUUID()), payload -> friendship.incrementAndGet());
        PixelmonFixture.listen(UEvent.POKEMON_FAINT, payload -> payload.pokemon().uuid().equals(pokemon.getUUID()), payload -> faints.incrementAndGet());

        pokemon.setFriendship(200);
        pokemon.setHealth(0);

        helper.assertTrue(friendship.get() >= 1, "no friendship event");
        helper.assertValueEqual(faints.get(), 1, "faint events");
        helper.succeed();
    }

    /**
     * Checks that one mega evolution in a battle fires {@link UEvent#POKEMON_MEGA_EVOLVE} once, with the battle, also
     * after the animation ended.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 600)
    public static void aMegaEvolutionInABattleFiresOnce(GameTestHelper helper) {
        var player = PixelmonEventGameTest.megaPlayer(helper);
        var battles = new ArrayList<Boolean>();
        PixelmonFixture.listen(UEvent.POKEMON_MEGA_EVOLVE, payload -> payload.player() == player, payload -> battles.add(payload.battle() != null));
        var battle = PixelmonEventGameTest.startBattle(helper, player);

        helper.runAfterDelay(20, () -> {
            var fighter = BattleRegistry.getBattle(player).getParticipantForEntity(player).allPokemon[0];
            helper.assertTrue(fighter.handleMegaEvolving(), "the Pokémon did not mega evolve");
        });
        helper.runAfterDelay(300, () -> {
            battle.end(BattleEndReason.OTHER);
            helper.assertValueEqual(battles, List.of(true), "mega evolve events with a battle");
            helper.succeed();
        });
    }

    /**
     * Checks that a mega evolution that another listener cancels fires no event.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void aCancelledMegaEvolutionFiresNothing(GameTestHelper helper) {
        var player = PixelmonEventGameTest.megaPlayer(helper);
        var events = new AtomicInteger();
        PixelmonFixture.listen(UEvent.POKEMON_MEGA_EVOLVE, payload -> payload.player() == player, payload -> events.incrementAndGet());
        Pixelmon.EVENT_BUS.addListener(MegaEvolutionEvent.Battle.class, event -> {
            if (event.getPlayer() == player) {
                event.setCanceled(true);
            }
        });
        var battle = PixelmonEventGameTest.startBattle(helper, player);

        helper.runAfterDelay(20, () -> {
            var fighter = BattleRegistry.getBattle(player).getParticipantForEntity(player).allPokemon[0];
            helper.assertFalse(fighter.handleMegaEvolving(), "the cancelled mega evolution happened");
            battle.end(BattleEndReason.OTHER);
            helper.assertValueEqual(events.get(), 0, "mega evolve events");
            helper.succeed();
        });
    }

    /**
     * Checks a form change outside a battle: a nectar form fires no mega evolve event, and a mega form fires one.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void onlyMegaFormsFireOutsideABattle(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var dancer = PixelmonFixture.give(player, "oricorio", "lvl:20");
        var dragon = PixelmonFixture.give(player, "charizard", "lvl:50");
        var species = new ArrayList<String>();
        PixelmonFixture.listen(UEvent.POKEMON_MEGA_EVOLVE, payload -> payload.player() == player, payload -> species.add(payload.pokemon().species().name()));

        var form = dancer.getSpecies().getForms().stream().filter(other -> other != dancer.getForm()).findFirst().orElseThrow();
        new EvolutionQuery(dancer, form);
        new EvolutionQuery(dragon, dragon.getSpecies().getForm("megax"));

        helper.runAfterDelay(250, () -> {
            helper.assertTrue(dancer.getForm() == form, "the form did not change");
            helper.assertValueEqual(species, List.of("Charizard"), "mega evolve events");
            helper.succeed();
        });
    }

    /**
     * Checks that a player can choose a starter again after a listener cancelled the first choice.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCancelledStarterCanBeChosenAgain(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var party = PixelmonFixture.party(player);
        party.starterPicked = false;
        var choices = new AtomicInteger();
        PixelmonFixture.listen(UEvent.POKEMON_STARTER_CHOSEN, payload -> payload.player() == player, payload -> {
            if (choices.incrementAndGet() == 1) {
                payload.cancel();
            }
        });
        var options = new boolean[StarterList.getOptions().size()];

        helper.assertFalse(StarterList.pick(player, 0, options), "the cancelled starter was given");
        helper.assertFalse(party.starterPicked, "the player lost the choice");
        helper.assertTrue(party.getTeam().isEmpty(), "the player has a Pokémon");
        helper.assertTrue(StarterList.pick(player, 0, options), "the second choice was refused");
        helper.assertTrue(party.starterPicked, "the second choice was not kept");
        helper.assertValueEqual(party.getTeam().size(), 1, "Pokémon of the player");
        helper.succeed();
    }

    /**
     * Checks that an evolution is not a received Pokémon, and that a gift is one.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void anEvolutionIsNotReceived(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "eevee");
        var causes = new ArrayList<String>();
        PixelmonFixture.listen(UEvent.POKEMON_RECEIVED, payload -> payload.player() == player, payload -> causes.add(payload.cause()));

        Pixelmon.EVENT_BUS.post(new PokemonReceivedEvent(player, pokemon, PokemonReceivedEvent.Constants.EVOLUTION));
        Pixelmon.EVENT_BUS.post(new PokemonReceivedEvent(player, pokemon, "Gift"));

        helper.assertValueEqual(causes, List.of("Gift"), "causes of the received events");
        helper.succeed();
    }

    /**
     * Checks that a Pokémon whose listener took it out of its storage starts no evolution, also when the event has no
     * player, and that a Pokémon in its slot does.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aRemovedPokemonStartsNoEvolution(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "charmander", "lvl:20");
        var evolution = pokemon.getForm().getEvolutions().getFirst();
        helper.assertFalse(Pixelmon.EVENT_BUS.post(new EvolveEvent.Pre(player, pokemon, evolution, "Level")).isCanceled(), "a normal evolution was cancelled");

        Mods.pokemon().party(PlayerReference.get(player)).remove(PixelmonFixture.wrap(pokemon));

        helper.assertTrue(pokemon.getOwnerPlayer() == null, "the removed Pokémon has an owner");
        helper.assertTrue(Pixelmon.EVENT_BUS.post(new EvolveEvent.Pre(null, pokemon, evolution, "Trade")).isCanceled(), "a removed Pokémon evolved without a player");
        helper.assertTrue(Pixelmon.EVENT_BUS.post(new EvolveEvent.Pre(player, pokemon, evolution, "Level")).isCanceled(), "a removed Pokémon evolved");
        helper.succeed();
    }

    /**
     * Logs in a player who can mega evolve a Charizard.
     *
     * @param helper the helper of the running test
     * @return the player
     */
    private static ServerPlayer megaPlayer(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "charizard", "lvl:50");
        pokemon.setHeldItem(new ItemStack(ItemRegistration.CHARIZARDITE_X.value()));
        PixelmonFixture.party(player).setMegaItem(EnumMegaItem.BraceletORAS, false);
        return player;
    }

    /**
     * Starts a battle between the player and another player.
     *
     * @param helper the helper of the running test
     * @param player the player
     * @return the battle
     */
    private static UBattle<?> startBattle(GameTestHelper helper, ServerPlayer player) {
        var other = PixelmonFixture.player(helper);
        PixelmonFixture.give(other, "snorlax", "lvl:50");
        var battle = Mods.pokemon().startPlayerBattle(player, null, other, null, BattleSettings.defaults()).join();
        helper.assertTrue(battle != null, "the battle did not start");
        return battle;
    }
}
