package de.waterdu.atlantis.gametest.pixelmon;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.pixelmonmod.pixelmon.api.enums.ExperienceGainType;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import com.pixelmonmod.pixelmon.api.pokemon.item.pokeball.PokeBallRegistry;
import com.pixelmonmod.pixelmon.api.storage.StoragePosition;
import com.pixelmonmod.pixelmon.api.storage.StorageProxy;
import com.pixelmonmod.pixelmon.battles.BattleRegistry;
import com.pixelmonmod.pixelmon.comm.packetHandlers.clientStorage.newStorage.ClientSetPacket;
import com.pixelmonmod.pixelmon.entities.pixelmon.PixelmonEntity;
import com.pixelmonmod.pixelmon.entities.pixelmon.helpers.EvolutionQueryList;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.pixelmon.PixelmonProxy;
import de.waterdu.atlantis.mod.impl.util.StoredPokemon;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleSettings;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.mod.wrapper.pokemon.storage.UPC;
import de.waterdu.atlantis.mod.wrapper.pokemon.storage.UParty;
import de.waterdu.atlantis.util.concurrency.Concurrency;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;

import java.math.BigDecimal;
import java.util.List;

/**
 * Tests the Pokémon storages, the entities of their Pokémon, and Pokémon data that Pixelmon cannot read.
 */
public final class PixelmonStorageGameTest {

    private static final int UNKNOWN_DEX = 987654;

    /**
     * Prevents instantiation.
     */
    private PixelmonStorageGameTest() {}

    /**
     * Checks that Pixelmon's economy refuses negative withdrawals and deposits, and that it books positive amounts. Pixelmon
     * itself refuses only an amount whose {@link BigDecimal#intValue()} is negative, so it would book a part of a dollar and
     * a very large amount the other way round.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 2000)
    public static void aNegativeAmountMovesNoMoney(GameTestHelper helper) {
        var player = PlayerReference.get(PixelmonFixture.player(helper));
        var economy = new PixelmonProxy();
        var amount = BigDecimal.valueOf(100);
        var deposit = economy.deposit(player, amount);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(deposit.isDone(), "the deposit did not end"))
                .thenExecute(() -> {
                    helper.assertTrue(deposit.join().successful(), "the deposit failed");
                    var before = economy.balance(player).join();

                    for (var negative : List.of("-100", "-0.5", "-3000000000")) {
                        helper.assertFalse(economy.withdraw(player, new BigDecimal(negative)).join().successful(), "a withdrawal of " + negative + " worked");
                        helper.assertFalse(economy.deposit(player, new BigDecimal(negative)).join().successful(), "a deposit of " + negative + " worked");
                        helper.assertTrue(economy.balance(player).join().compareTo(before) == 0, "the balance changed with " + negative);
                    }
                })
                .thenSucceed();
    }

    /**
     * Checks that a removed Pokémon is recalled and has no owner at once.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void removeRecallsAndClearsTheOwner(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        PixelmonStorageGameTest.sendOut(helper, player, pokemon);

        helper.assertTrue(party(player).remove(PixelmonFixture.wrap(pokemon)), "the Pokémon was not removed");

        helper.assertFalse(PixelmonStorageGameTest.isOut(helper, pokemon), "the entity is still in the world");
        helper.assertTrue(pokemon.getOwnerPlayer() == null, "the Pokémon has an owner");
        helper.assertTrue(PixelmonFixture.party(player).get(0) == null, "the slot is not empty");
        helper.succeed();
    }

    /**
     * Checks that a replaced Pokémon is recalled and has no owner, that the new one has the player as its owner, and that
     * the same Pokémon in the same slot stays out.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void setRecallsTheReplacedPokemon(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var old = PixelmonFixture.give(player, "pikachu");
        var next = PixelmonFixture.pokemon("eevee");
        PixelmonStorageGameTest.sendOut(helper, player, old);

        party(player).set(0, party(player).get(0));
        helper.assertTrue(PixelmonStorageGameTest.isOut(helper, old), "the same Pokémon was recalled");

        party(player).set(0, PixelmonFixture.wrap(next));
        helper.assertFalse(PixelmonStorageGameTest.isOut(helper, old), "the entity of the old Pokémon is still in the world");
        helper.assertTrue(old.getOwnerPlayer() == null, "the old Pokémon has an owner");
        helper.assertTrue(next.getOwnerPlayer() == player, "the new Pokémon has no owner");
        helper.succeed();
    }

    /**
     * Checks that a Pokémon that moves to another slot of its party leaves no second copy.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void setMovesAPokemonOfTheSameParty(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        PixelmonFixture.give(player, "pikachu");
        PixelmonFixture.give(player, "eevee");
        var moved = PixelmonFixture.give(player, "snorlax");

        party(player).set(0, party(player).get(2));

        helper.assertTrue(PixelmonFixture.party(player).get(0) == moved, "the Pokémon is not in its new slot");
        helper.assertTrue(PixelmonFixture.party(player).get(2) == null, "the old slot still holds the Pokémon");
        helper.assertValueEqual(party(player).count(), 2, "Pokémon in the party");
        helper.succeed();
    }

    /**
     * Checks that a Pokémon that is added to the PC before it leaves the party is recalled and keeps its owner.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aMoveToThePcKeepsTheOwner(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        PixelmonStorageGameTest.sendOut(helper, player, pokemon);

        pc(player).add(PixelmonFixture.wrap(pokemon));
        party(player).remove(PixelmonFixture.wrap(pokemon));

        helper.assertFalse(PixelmonStorageGameTest.isOut(helper, pokemon), "the entity is still in the world");
        helper.assertTrue(pokemon.getOwnerPlayer() == player, "the Pokémon lost its owner");
        helper.assertValueEqual(pc(player).count(), 1, "Pokémon in the PC");
        helper.assertValueEqual(party(player).count(), 0, "Pokémon in the party");
        helper.succeed();
    }

    /**
     * Checks that a Pokémon of the PC is found and removed after its box changed places with another box.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void removeFindsAPokemonInASwappedBox(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pc = StorageProxy.getPCForPlayerNow(player.getUUID());
        var first = PixelmonFixture.pokemon("pikachu");
        var second = PixelmonFixture.pokemon("eevee");
        pc.set(new StoragePosition(0, 0), first);
        pc.set(new StoragePosition(1, 0), second);
        pc.swapBoxes(0, 1);

        pc(player).remove(PixelmonFixture.wrap(first));

        helper.assertTrue(pc.get(new StoragePosition(1, 0)) == null, "the Pokémon is still in the PC");
        helper.assertTrue(pc.get(new StoragePosition(0, 0)) == second, "the wrong Pokémon was removed");
        helper.assertTrue(first.getOwnerPlayer() == null, "the removed Pokémon has an owner");
        helper.succeed();
    }

    /**
     * Checks that a removal from another thread recalls the Pokémon and clears its owner on the server thread.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aRemovalFromAnotherThreadIsFinishedOnTheServerThread(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        PixelmonStorageGameTest.sendOut(helper, player, pokemon);
        var party = party(player);
        Concurrency.async(() -> party.remove(PixelmonFixture.wrap(pokemon)));

        helper.succeedWhen(() -> {
            helper.assertTrue(PixelmonFixture.party(player).get(0) == null, "the slot is not empty");
            helper.assertFalse(PixelmonStorageGameTest.isOut(helper, pokemon), "the entity is still in the world");
            helper.assertTrue(pokemon.getOwnerPlayer() == null, "the Pokémon has an owner");
        });
    }

    /**
     * Checks that a Pokémon that is removed and spawned in one tick is wild.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aRemovedPokemonSpawnsAsAWildOne(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu");
        var wrapper = PixelmonFixture.wrap(pokemon);
        PixelmonStorageGameTest.sendOut(helper, player, pokemon);
        party(player).remove(wrapper);

        var entity = wrapper.spawn(helper.getLevel(), PixelmonStorageGameTest.inside(helper));

        helper.runAfterDelay(10, () -> {
            helper.assertTrue(entity != null && PixelmonStorageGameTest.isOut(helper, pokemon), "there is no entity");
            helper.assertTrue(((PixelmonEntity) entity.dereference()).getOwnerUUID() == null, "the entity has an owner");
            ((Entity) entity.dereference()).discard();
            helper.succeed();
        });
    }

    /**
     * Checks that a removal in the middle of an evolution, while the animation runs, ends the evolution and clears the
     * owner in the next tick, without a crash or a Shedinja.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 600)
    public static void aRemovalEndsTheEvolution(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        player.getInventory().add(PokeBallRegistry.POKE_BALL.getValueUnsafe().getBallItem());
        var pokemon = PixelmonFixture.give(player, "nincada", "lvl:20");
        PixelmonStorageGameTest.sendOut(helper, player, pokemon);
        helper.assertTrue(pokemon.getForm().getEvolutions().getFirst().doEvolution(pokemon, "Level"), "the evolution did not start");
        EvolutionQueryList.acceptQuery(player, pokemon.getUUID());

        helper.runAfterDelay(10, () -> {
            helper.assertTrue(PixelmonStorageGameTest.isEvolving(pokemon), "the evolution does not run");
            party(player).remove(PixelmonFixture.wrap(pokemon));
            helper.assertFalse(PixelmonStorageGameTest.isEvolving(pokemon), "the evolution still runs");
        });
        helper.runAfterDelay(250, () -> {
            helper.assertTrue(pokemon.getOwnerPlayer() == null, "the Pokémon has an owner");
            helper.assertFalse(PixelmonStorageGameTest.isOut(helper, pokemon), "the entity is still in the world");
            helper.assertValueEqual(party(player).count(), 0, "Pokémon in the party");
            helper.succeed();
        });
    }

    /**
     * Checks that a Pokémon that stays in its party evolves as before, and that a move to another slot does not stop it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 600)
    public static void aPokemonThatStaysEvolves(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "charmander", "lvl:20");
        PixelmonStorageGameTest.sendOut(helper, player, pokemon);
        helper.assertTrue(pokemon.getForm().getEvolutions().getFirst().doEvolution(pokemon, "Level"), "the evolution did not start");
        EvolutionQueryList.acceptQuery(player, pokemon.getUUID());
        party(player).set(4, party(player).get(0));

        helper.runAfterDelay(300, () -> {
            helper.assertValueEqual(pokemon.getSpecies().getName(), "Charmeleon", "species");
            helper.assertTrue(PixelmonFixture.party(player).get(4) == pokemon, "the Pokémon is not in its slot");
            helper.assertValueEqual(party(player).count(), 1, "Pokémon in the party");
            helper.succeed();
        });
    }

    /**
     * Checks that no evolution starts when a listener of {@link UEvent#POKEMON_EVOLVE_PRE} removes the Pokémon, or replaces it
     * with a copy that has the same UUID.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void aRemovalBeforeTheEvolutionStopsIt(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var removed = PixelmonFixture.give(player, "charmander", "lvl:20");
        var replaced = PixelmonFixture.give(player, "squirtle", "lvl:20");
        var copy = PixelmonFixture.pokemon("squirtle", "lvl:20");
        copy.setUUID(replaced.getUUID());
        PixelmonFixture.listen(UEvent.POKEMON_EVOLVE_PRE, payload -> payload.player() == player, payload -> {
            if (payload.pokemon().dereference() == removed) {
                party(player).remove(payload.pokemon());
            } else {
                party(player).set(1, PixelmonFixture.wrap(copy));
            }
        });

        for (var pokemon : List.of(removed, replaced)) {
            helper.assertFalse(pokemon.getForm().getEvolutions().getFirst().doEvolution(pokemon, "Level"), "the evolution of a removed Pokémon started");
            helper.assertFalse(PixelmonStorageGameTest.isEvolving(pokemon), "there is an evolution query");
            helper.assertTrue(pokemon.getOwnerPlayer() == null, "the removed Pokémon has an owner");
        }

        helper.runAfterDelay(100, () -> {
            helper.assertTrue(PixelmonFixture.party(player).get(1) == copy, "the copy is not in its slot");
            helper.assertValueEqual(party(player).count(), 1, "Pokémon in the party");
            helper.succeed();
        });
    }

    /**
     * Checks that a Pokémon that reached its evolution level in a battle, and that a listener of
     * {@link UEvent#POKEMON_BATTLE_END} removes, starts no evolution and leaves no entity.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void aRemovalAtTheEndOfABattleStopsTheEvolution(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var other = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "charmander", "lvl:15");
        PixelmonFixture.give(other, "eevee", "lvl:20");
        PixelmonFixture.listen(UEvent.POKEMON_BATTLE_END, payload -> payload.battle().contains(player), payload -> party(player).remove(PixelmonFixture.wrap(pokemon)));
        var battle = Mods.pokemon().startPlayerBattle(player, null, other, null, BattleSettings.defaults()).join();
        helper.assertTrue(battle != null, "the battle did not start");

        helper.runAfterDelay(30, () -> {
            var fighter = BattleRegistry.getBattle(player).getParticipantForEntity(player).allPokemon[0];
            fighter.getPokemonLevelContainer().awardEXP(fighter.bc, fighter, 5000, ExperienceGainType.BATTLE);
            helper.assertTrue(fighter.getPokemonLevel() >= 16, "the Pokémon did not reach its evolution level");
            battle.end(BattleEndReason.OTHER);
            helper.assertFalse(PixelmonStorageGameTest.isEvolving(pokemon), "an evolution started");
        });
        helper.runAfterDelay(60, () -> {
            helper.assertTrue(pokemon.getOwnerPlayer() == null, "the Pokémon has an owner");
            helper.assertFalse(PixelmonStorageGameTest.isOut(helper, pokemon), "the entity is still in the world");
            helper.succeed();
        });
    }

    /**
     * Checks that a Pokémon that is removed in the middle of a battle loses its entity and owner, and that the battle ends
     * without a copy in the party.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = 400)
    public static void aRemovalInABattleLeavesNoCopy(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var other = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.give(player, "pikachu", "lvl:20");
        PixelmonFixture.give(other, "eevee", "lvl:20");
        var battle = Mods.pokemon().startPlayerBattle(player, null, other, null, BattleSettings.defaults()).join();
        helper.assertTrue(battle != null, "the battle did not start");

        helper.runAfterDelay(30, () -> {
            var fighter = BattleRegistry.getBattle(player).getParticipantForEntity(player).allPokemon[0];
            party(player).remove(PixelmonFixture.wrap(pokemon));
            helper.assertTrue(pokemon.getOwnerPlayer() == null, "the Pokémon has an owner");
            battle.end(BattleEndReason.OTHER);
            helper.assertFalse(PixelmonStorageGameTest.isOut(helper, fighter), "the entity of the battle is still in the world");
        });
        helper.runAfterDelay(60, () -> {
            helper.assertValueEqual(party(player).count(), 0, "Pokémon in the party");
            helper.assertFalse(PixelmonStorageGameTest.isOut(helper, pokemon), "the entity is still in the world");
            helper.succeed();
        });
    }

    /**
     * Checks that a spawn that the level refuses gives {@code null}, and that a second spawn gives the same entity.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void spawnGivesNullIfRefusedAndTheSameEntityIfOut(GameTestHelper helper) {
        var refused = PixelmonFixture.pokemon("pikachu");
        NeoForge.EVENT_BUS.addListener(EntityJoinLevelEvent.class, event -> {
            if (event.getEntity() instanceof PixelmonEntity entity && entity.getPokemon().getUUID().equals(refused.getUUID())) {
                event.setCanceled(true);
            }
        });
        helper.assertTrue(PixelmonFixture.wrap(refused).spawn(helper.getLevel(), PixelmonStorageGameTest.inside(helper)) == null, "a refused spawn gave an entity");

        var pokemon = PixelmonFixture.wrap(PixelmonFixture.pokemon("eevee"));
        var entity = pokemon.spawn(helper.getLevel(), PixelmonStorageGameTest.inside(helper));
        helper.assertTrue(entity != null, "there is no entity");
        helper.assertTrue(pokemon.spawn(helper.getLevel(), PixelmonStorageGameTest.inside(helper)).dereference() == entity.dereference(), "a second entity spawned");
        ((Entity) entity.dereference()).discard();
        helper.succeed();
    }

    /**
     * Checks that each change of the PP reaches the client of the owner.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void movesTellTheClient(GameTestHelper helper) {
        var player = PixelmonFixture.player(helper);
        var pokemon = PixelmonFixture.wrap(PixelmonFixture.give(player, "pikachu", "lvl:30"));
        var move = pokemon.moveset().get(0);
        PixelmonFixture.sent(player, Object.class);

        move.setPP(1);
        helper.assertValueEqual(pokemon.dereference().getMoveset().get(0).getPP(), 1, "PP");
        PixelmonStorageGameTest.assertUpdated(helper, player, "setPP");
        move.setPPUps(3);
        PixelmonStorageGameTest.assertUpdated(helper, player, "setPPUps");
        pokemon.moveset().restorePP();
        PixelmonStorageGameTest.assertUpdated(helper, player, "restorePP");
        pokemon.moveset().clear();
        PixelmonStorageGameTest.assertUpdated(helper, player, "clear");
        helper.succeed();
    }

    /**
     * Checks that a readable Pokémon reads back the same, and that the type adapter fails for each kind of data that
     * Pixelmon cannot read, so that the storage keeps the file. The error names the UUID of the Pokémon.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void theTypeAdapterFailsForUnreadablePokemon(GameTestHelper helper) {
        var builder = new GsonBuilder();
        Mods.pokemon().registerTypeAdapters(builder);
        var gson = builder.create();
        var pokemon = PixelmonFixture.wrap(PixelmonFixture.pokemon("pikachu", "lvl:42"));
        var read = (UPokemon<?>) gson.fromJson(pokemon.toJson(), UPokemon.class);
        helper.assertValueEqual(read.toCompoundTag(), pokemon.toCompoundTag(), "tag of the read Pokémon");

        var unknown = PixelmonStorageGameTest.unknown(pokemon);
        for (var json : new JsonElement[]{new JsonPrimitive(unknown.toString()), new JsonPrimitive("{broken"), new JsonObject()}) {
            try {
                gson.fromJson(json, UPokemon.class);
            } catch (JsonParseException e) {
                continue;
            }
            helper.fail("The type adapter read " + json);
        }

        try {
            Mods.pokemon().parsePokemon(unknown);
            helper.fail("Pixelmon read an unknown species");
        } catch (IllegalArgumentException e) {
            helper.assertTrue(e.getMessage().contains(pokemon.uuid().toString()), "the error does not name the Pokémon: " + e.getMessage());
        }

        helper.assertValueEqual(Mods.pokemon().pokemonFromTag(unknown).species().name(), "MissingNo", "species of the placeholder");
        helper.succeed();
    }

    /**
     * Checks that a stored Pokémon that Pixelmon cannot read keeps its tag, also when an addon stores the placeholder
     * again, and that a read never changes the tag.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aStoredPokemonKeepsItsTag(GameTestHelper helper) {
        var gson = new GsonBuilder().registerTypeAdapter(StoredPokemon.class, new StoredPokemon.TypeAdapter()).create();
        var tag = PixelmonStorageGameTest.unknown(PixelmonFixture.wrap(PixelmonFixture.pokemon("pikachu")));
        var before = tag.copy();
        var stored = StoredPokemon.of(tag);
        stored.set(stored.actual());
        helper.assertValueEqual(gson.toJsonTree(stored).getAsString(), before.toString(), "saved tag");

        var named = PixelmonFixture.wrap(PixelmonFixture.pokemon("pikachu")).toCompoundTag();
        named.remove("FormattedNickname");
        named.putString("Nickname", "Sparky");
        var expected = named.copy();
        var old = StoredPokemon.of(named);
        helper.assertValueEqual(old.actual().nickname(), "Sparky", "nickname");
        helper.assertValueEqual(gson.toJsonTree(old).getAsString(), expected.toString(), "saved tag of an old Pokémon");
        helper.succeed();
    }

    /**
     * Makes the tag of a Pokémon whose species does not exist.
     *
     * @param pokemon the Pokémon to take the other data from
     * @return the tag
     */
    private static CompoundTag unknown(UPokemon<?> pokemon) {
        var tag = pokemon.toCompoundTag();
        tag.putInt("ndex", UNKNOWN_DEX);
        return tag;
    }

    /**
     * Checks that the server sent an update of a Pokémon to the player since the last check.
     *
     * @param helper the helper of the running test
     * @param player the player
     * @param change the change that must send the update
     */
    private static void assertUpdated(GameTestHelper helper, ServerPlayer player, String change) {
        helper.assertFalse(PixelmonFixture.sent(player, ClientSetPacket.class).isEmpty(), change + " sent no update");
    }

    /**
     * Sends a Pokémon out next to its owner.
     *
     * @param helper the helper of the running test
     * @param player the owner
     * @param pokemon the Pokémon
     */
    private static void sendOut(GameTestHelper helper, ServerPlayer player, Pokemon pokemon) {
        pokemon.getOrSpawnPixelmon(player);
        helper.assertTrue(PixelmonStorageGameTest.isOut(helper, pokemon), "the Pokémon was not sent out");
    }

    /**
     * Checks if an entity in the level has the UUID of the Pokémon.
     *
     * @param helper the helper of the running test
     * @param pokemon the Pokémon
     * @return {@code true} if there is an entity
     */
    private static boolean isOut(GameTestHelper helper, Pokemon pokemon) {
        for (var entity : helper.getLevel().getAllEntities()) {
            if (entity instanceof PixelmonEntity pixelmon && !entity.isRemoved() && pixelmon.getPokemon().getUUID().equals(pokemon.getUUID())) {
                return true;
            }
        }

        return false;
    }

    /**
     * Checks if an evolution of the Pokémon runs.
     *
     * @param pokemon the Pokémon
     * @return {@code true} if there is an evolution query
     */
    private static boolean isEvolving(Pokemon pokemon) {
        return EvolutionQueryList.queryList.stream().anyMatch(query -> query.pokemonUUID.equals(pokemon.getUUID()));
    }

    /**
     * Gets a position inside the test structure.
     *
     * @param helper the helper of the running test
     * @return the position
     */
    private static Vec3 inside(GameTestHelper helper) {
        return helper.absoluteVec(new Vec3(2, 2, 2));
    }

    /**
     * Gets the wrapped party of a player.
     *
     * @param player the player
     * @return the party
     */
    private static UParty<?, ?> party(ServerPlayer player) {
        return Mods.pokemon().party(PlayerReference.get(player));
    }

    /**
     * Gets the wrapped PC of a player.
     *
     * @param player the player
     * @return the PC
     */
    private static UPC<?, ?> pc(ServerPlayer player) {
        return Mods.pokemon().pc(PlayerReference.get(player));
    }
}
