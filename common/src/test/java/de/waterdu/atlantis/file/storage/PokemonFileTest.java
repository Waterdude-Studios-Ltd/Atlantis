package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.auto.BasicConfiguration;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.mod.impl.util.PokemonTypeAdapter;
import de.waterdu.atlantis.mod.impl.util.StoredPokemon;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.FakePokemonDelegate;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static de.waterdu.atlantis.file.StorageTestConfigs.modDir;
import static de.waterdu.atlantis.file.StorageTestConfigs.read;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that a file with a Pokémon that the mod cannot read now keeps the Pokémon.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class PokemonFileTest {

    /**
     * A mod of this test only. The configs of a mod get their type adapters once, when the mod registers its first config,
     * so the shared test mod can have them from a test without a Pokémon mod.
     */
    private static final String MOD = "atlantis_pokemon_file_test";

    private static final String NAME = "pokemon.json";

    private FakePokemonDelegate delegate;

    /**
     * Installs a new {@link FakePokemonDelegate} before each test, so that the configs get its type adapters.
     */
    @BeforeEach
    void installDelegate() {
        this.delegate = FakePokemonDelegate.install();
    }

    /**
     * Checks that a file with a {@link UPokemon} of a missing species fails to read and is not written, and that it reads
     * again when the species is back.
     *
     * @throws IOException if the file cannot be written
     */
    @Test
    void aFileWithAnUnreadablePokemonStaysAsItIs() throws IOException {
        var config = StorageTestConfigs.registerFor(MOD, Direct.class, NAME, new Flatfile());
        var pokemon = this.delegate.spec("eevee shiny").create();
        var content = "{\"pokemon\": " + pokemon.toJson() + "}";
        Files.writeString(PokemonFileTest.file(), content);
        this.delegate.missingSpecies.add("eevee");

        try (var log = LogCapture.atlantis()) {
            assertThat(await(config.read())).isFalse();
            assertThat(log.events(Level.ERROR)).anySatisfy(event -> assertThat(event.getMessage().getFormattedMessage()).contains(NAME, pokemon.uuid().toString(), "Unknown species", PokemonTypeAdapter.REPAIR));
        }

        assertThat(await(config.write())).isFalse();
        assertThat(read(PokemonFileTest.file())).isEqualTo(content);
        assertThat(config.readFailures()).containsOnlyKeys(NAME);

        this.delegate.missingSpecies.clear();
        assertThat(await(config.read())).isTrue();
        assertThat(((Direct) config.get()).pokemon.uuid()).isEqualTo(pokemon.uuid());
    }

    /**
     * Checks that a file with a {@link StoredPokemon} of a missing species reads, and keeps the Pokémon also when it is
     * written, after an addon used the placeholder and stored it again.
     *
     * @throws IOException if the file cannot be written
     */
    @Test
    void aFileWithAStoredPokemonKeepsIt() throws IOException {
        var config = StorageTestConfigs.registerFor(MOD, Stored.class, NAME, new Flatfile());
        var pokemon = this.delegate.spec("eevee shiny").create();
        ((Stored) config.get()).pokemon = StoredPokemon.of(pokemon);
        assertThat(await(config.write())).isTrue();
        var content = read(PokemonFileTest.file());
        this.delegate.missingSpecies.add("eevee");

        assertThat(await(config.read())).isTrue();
        var stored = ((Stored) config.get()).pokemon;
        assertThat(stored.isReadable()).isFalse();
        stored.set(stored.actual());
        assertThat(await(config.write())).isTrue();

        assertThat(read(PokemonFileTest.file())).isEqualTo(content);
    }

    /**
     * Checks that a file with a {@link StoredPokemon} that is not a tag fails to read and is not written.
     *
     * @param value the JSON value of the stored Pokémon
     * @throws IOException if the file cannot be written
     */
    @ParameterizedTest
    @ValueSource(strings = {"\"{broken\"", "{\"species\": \"eevee\"}", "[1, 2]"})
    void aFileWithAStoredPokemonThatIsNoTagStaysAsItIs(String value) throws IOException {
        var config = StorageTestConfigs.registerFor(MOD, Stored.class, NAME, new Flatfile());
        var content = "{\"pokemon\": " + value + "}";
        Files.writeString(PokemonFileTest.file(), content);

        try (var log = LogCapture.atlantis()) {
            assertThat(await(config.read())).isFalse();
            assertThat(log.events(Level.ERROR)).anySatisfy(event -> assertThat(event.getMessage().getFormattedMessage()).contains(NAME, "not a valid tag", "Correct or remove"));
        }

        assertThat(await(config.write())).isFalse();
        assertThat(read(PokemonFileTest.file())).isEqualTo(content);
        assertThat(config.readFailures()).containsOnlyKeys(NAME);
    }

    /**
     * @return the path of the configuration file in the directory of the test mod
     */
    private static Path file() {
        return modDir().resolveSibling(MOD).resolve(NAME);
    }

    /**
     * Holds a Pokémon.
     */
    @BasicConfiguration(mod = MOD)
    public static class Direct implements Configuration {

        public UPokemon<?> pokemon = null;
    }

    /**
     * Holds a stored Pokémon.
     */
    @BasicConfiguration(mod = MOD)
    public static class Stored implements Configuration {

        public StoredPokemon pokemon = StoredPokemon.empty();
    }
}
