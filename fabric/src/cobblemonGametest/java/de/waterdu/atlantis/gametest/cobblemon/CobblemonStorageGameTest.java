package de.waterdu.atlantis.gametest.cobblemon;

import com.cobblemon.mod.common.Cobblemon;
import com.cobblemon.mod.common.api.Priority;
import com.cobblemon.mod.common.api.moves.Move;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.util.StoredPokemon;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.gametest.framework.GameTestHelper;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests the Pokémon storages, the setters of a Pokémon, and Pokémon data that Cobblemon cannot read.
 */
public final class CobblemonStorageGameTest {

    /**
     * Prevents instantiation.
     */
    private CobblemonStorageGameTest() {}

    /**
     * Checks that a change of the custom data marks the store of a Pokémon in the PC, so that Cobblemon saves it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void editPersistentDataMarksTheStore(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        var pokemon = CobblemonFixture.pokemon("pikachu");
        var pc = Cobblemon.INSTANCE.getStorage().getPC(player);
        pc.add(pokemon);
        var marks = new AtomicInteger();
        pc.getAnyChangeObservable().subscribe(Priority.NORMAL, unit -> {
            marks.incrementAndGet();
        });

        CobblemonFixture.wrap(pokemon).editPersistentData(tag -> tag.putBoolean("sold", true));

        helper.assertTrue(marks.get() > 0, "the PC was not marked");
        helper.assertTrue(pokemon.getPersistentData().getBoolean("sold"), "the data was not written");
        helper.succeed();
    }

    /**
     * Checks that the experience stays in the range of the levels, and that a Pokémon at the maximum level can go down.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void setExperienceStaysInTheRange(GameTestHelper helper) {
        var pokemon = CobblemonFixture.pokemon("pikachu level=99");
        var wrapper = CobblemonFixture.wrap(pokemon);
        var group = pokemon.getExperienceGroup();

        wrapper.setExperience(Integer.MAX_VALUE);
        helper.assertValueEqual(pokemon.getLevel(), 100, "level at the maximum");
        helper.assertValueEqual(pokemon.getExperience(), group.getExperience(100), "experience at the maximum");

        var experience = group.getExperience(50) + 1;
        wrapper.setExperience(experience);
        helper.assertValueEqual(pokemon.getLevel(), 50, "level after the change");
        helper.assertValueEqual(pokemon.getExperience(), experience, "experience after the change");
        helper.succeed();
    }

    /**
     * Checks that a removed move leaves no gap, and that a slot that does not exist changes nothing.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aRemovedMoveLeavesNoGap(GameTestHelper helper) {
        var pokemon = CobblemonFixture.pokemon("pikachu level=50 moves=tackle,growl,thunderbolt,quickattack");
        var moves = new ArrayList<>(pokemon.getMoveSet().getMoves().stream().map(Move::getName).toList());
        helper.assertValueEqual(moves.size(), 4, "moves at the start");
        var moveset = CobblemonFixture.wrap(pokemon).moveset();

        moveset.set(1, null);
        moveset.remove(5);

        moves.remove(1);
        helper.assertValueEqual(pokemon.getMoveSet().getMoves().stream().map(Move::getName).toList(), moves, "moves");
        helper.succeed();
    }

    /**
     * Checks that a Pokémon that moves to another slot of its party leaves no second copy.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void setMovesAPokemonOfTheSameParty(GameTestHelper helper) {
        var player = CobblemonFixture.player(helper);
        CobblemonFixture.give(player, "pikachu");
        CobblemonFixture.give(player, "eevee");
        var moved = CobblemonFixture.give(player, "snorlax");
        var party = Mods.pokemon().party(PlayerReference.get(player));

        party.set(0, party.get(2));

        helper.assertTrue(CobblemonFixture.party(player).get(0) == moved, "the Pokémon is not in its new slot");
        helper.assertTrue(CobblemonFixture.party(player).get(2) == null, "the old slot still holds the Pokémon");
        helper.assertValueEqual(party.count(), 2, "Pokémon in the party");
        helper.succeed();
    }

    /**
     * Checks that a readable Pokémon reads back the same, and that the type adapter fails for each kind of data that
     * Cobblemon cannot read, so that the storage keeps the file.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void theTypeAdapterFailsForUnreadablePokemon(GameTestHelper helper) {
        var builder = new GsonBuilder();
        Mods.pokemon().registerTypeAdapters(builder);
        var gson = builder.create();
        var pokemon = CobblemonFixture.wrap(CobblemonFixture.pokemon("pikachu level=42"));
        var read = (UPokemon<?>) gson.fromJson(pokemon.toJson(), UPokemon.class);
        helper.assertValueEqual(read.toJson(), pokemon.toJson(), "JSON of the read Pokémon");

        var unknown = pokemon.toJson().getAsJsonObject();
        unknown.addProperty("Species", "cobblemon:notapokemon");
        var tooHigh = pokemon.toJson().getAsJsonObject();
        tooHigh.addProperty("Level", 5000);
        for (var json : new JsonElement[]{unknown, tooHigh, new JsonObject(), new JsonPrimitive("{}")}) {
            try {
                gson.fromJson(json, UPokemon.class);
            } catch (JsonParseException e) {
                continue;
            }
            helper.fail("The type adapter read " + json);
        }

        helper.assertValueEqual(Mods.pokemon().pokemonFromJson(unknown).species().name(), "Bulbasaur", "species of the placeholder");
        helper.succeed();
    }

    /**
     * Checks that a stored Pokémon that Cobblemon cannot read keeps its tag, also when an addon stores the placeholder
     * again.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aStoredPokemonKeepsItsTag(GameTestHelper helper) {
        var gson = new GsonBuilder().registerTypeAdapter(StoredPokemon.class, new StoredPokemon.TypeAdapter()).create();
        var tag = CobblemonFixture.wrap(CobblemonFixture.pokemon("pikachu")).toCompoundTag();
        tag.putString("Species", "cobblemon:notapokemon");
        var before = tag.copy();
        var stored = StoredPokemon.of(tag);

        stored.set(stored.actual());

        helper.assertValueEqual(gson.toJsonTree(stored).getAsString(), before.toString(), "saved tag");
        helper.succeed();
    }
}
