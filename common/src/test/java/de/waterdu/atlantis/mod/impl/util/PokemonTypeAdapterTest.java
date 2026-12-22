package de.waterdu.atlantis.mod.impl.util;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.FakePokemonDelegate;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link PokemonTypeAdapter}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class PokemonTypeAdapterTest {

    /**
     * Checks that a Pokémon written and read through the adapter keeps its UUID, species and shininess.
     */
    @Test
    void roundTripsThroughTheDelegate() {
        var delegate = FakePokemonDelegate.install();
        Gson gson = new GsonBuilder().registerTypeHierarchyAdapter(UPokemon.class, new PokemonTypeAdapter()).create();
        var pokemon = delegate.spec("pikachu shiny").create();

        var json = gson.toJson(pokemon, UPokemon.class);
        var copy = gson.fromJson(json, UPokemon.class);

        assertThat(json).isEqualTo(pokemon.toJson().toString());
        assertThat(copy.uuid()).isEqualTo(pokemon.uuid());
        assertThat(copy.species().name()).isEqualTo("Pikachu");
        assertThat(copy.isShiny()).isTrue();
    }

    /**
     * Checks that the adapter fails for a Pokémon that the delegate cannot read, with the JSON in the message, instead of
     * giving a placeholder.
     */
    @Test
    void anUnreadablePokemonFails() {
        var delegate = FakePokemonDelegate.install();
        Gson gson = new GsonBuilder().registerTypeHierarchyAdapter(UPokemon.class, new PokemonTypeAdapter()).create();
        var json = delegate.spec("pikachu").create().toJson();
        delegate.missingSpecies.add("pikachu");

        assertThatThrownBy(() -> gson.fromJson(json, UPokemon.class)).isInstanceOf(JsonParseException.class).hasMessageContaining(json.toString());
        assertThat(delegate.pokemonFromJson(json).species().name()).isEqualTo("Missingno");
    }
}
