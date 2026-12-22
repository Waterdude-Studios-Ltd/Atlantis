package de.waterdu.atlantis.mod.impl.util;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.FakePokemonDelegate;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link PokemonSpecificationSerializer}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class PokemonSpecificationSerializerTest {

    private FakePokemonDelegate delegate;

    /**
     * Installs a new {@link FakePokemonDelegate} before each test.
     */
    @BeforeEach
    void installDelegate() {
        this.delegate = FakePokemonDelegate.install();
    }

    /**
     * Checks that each requirement becomes a JSON boolean, number or string, as its value type requires.
     */
    @Test
    void serializesEachRequirementByType() {
        var json = PokemonSpecificationSerializer.serialize("pikachu shiny !egg lvl:5 iv:0.5 ability:static");

        assertThat(json).isEqualTo(JsonParser.parseString("""
                {"species": "pikachu", "shiny": true, "egg": false, "lvl": 5, "iv": 0.5, "ability": "static"}
                """));
    }

    /**
     * Checks that a whole number does not get a decimal point when it is serialized and deserialized.
     */
    @Test
    void wholeNumbersStayWhole() {
        var json = PokemonSpecificationSerializer.serialize("pikachu lvl:5");

        assertThat(json.get("lvl").toString()).isEqualTo("5");
        assertThat(PokemonSpecificationSerializer.deserialize(json).originalSpec()).isEqualTo("pikachu lvl:5");
    }

    /**
     * Checks that the serializer writes the species as its ID from the Pokémon delegate, which has no spaces, so the
     * spec reads back as one part.
     */
    @Test
    void speciesIsWrittenAsItsId() {
        assertThat(PokemonSpecificationSerializer.serialize("PIKACHU").get("species").getAsString()).isEqualTo("pikachu");
    }

    /**
     * Checks that an empty spec gives an empty object, and that a value with the delimiter keeps the rest of it.
     */
    @Test
    void emptySpecsStayEmptyAndValuesKeepTheirDelimiters() {
        assertThat(PokemonSpecificationSerializer.serialize(" ").size()).isZero();
        assertThat(PokemonSpecificationSerializer.serialize("pikachu helditem:minecraft:apple").get("helditem").getAsString()).isEqualTo("minecraft:apple");
    }

    /**
     * Checks that deserialization puts the requirements in the spec in the order of the JSON properties.
     */
    @Test
    void deserializeBuildsASpecInJsonOrder() {
        var json = JsonParser.parseString("""
                {"species": "Eevee", "shiny": true, "lvl": 30, "iv": 0.25, "nature": "timid"}
                """).getAsJsonObject();

        assertThat(PokemonSpecificationSerializer.deserialize(json).originalSpec()).isEqualTo("Eevee shiny:true lvl:30 iv:0.25 nature:timid");
    }

    /**
     * Checks that the string, {@link ConfigurablePokemon} and spec overloads of {@code serialize} give the same JSON.
     */
    @Test
    void serializeOverloadsAgree() {
        var expected = PokemonSpecificationSerializer.serialize("eevee shiny");

        assertThat(PokemonSpecificationSerializer.serialize(ConfigurablePokemon.of("eevee shiny"))).isEqualTo(expected);
        assertThat(PokemonSpecificationSerializer.serialize(this.delegate.spec("eevee shiny"))).isEqualTo(expected);
    }

    /**
     * Checks that an empty JSON object deserializes to a spec with an empty string.
     */
    @Test
    void emptyObjectDeserializesToAnEmptySpec() {
        assertThat(PokemonSpecificationSerializer.deserialize(new JsonObject()).originalSpec()).isEmpty();
    }

    /**
     * Checks that a spec with a value in quotes is the same after it was written and read, with two words, a word that
     * occurs twice, the delimiter in the value, and several spaces.
     *
     * @param spec the spec
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "pikachu nickname=\"Big Pika\" level=50",
            "pikachu nickname=\"The Big Big One\" shiny=true level=50",
            "pikachu nickname=\"a=b c=d\" level=50",
            "pikachu nickname=\"Two  spaces\" level=50",
            "pikachu nickname=\"Pika\" level=50",
            "pikachu level=50 nickname=\"Big Pika\""
    })
    void quotedValuesRoundTrip(String spec) {
        this.delegate.delimiter = "=";

        var first = PokemonSpecificationSerializer.deserialize(PokemonSpecificationSerializer.serialize(spec)).originalSpec();
        var second = PokemonSpecificationSerializer.deserialize(PokemonSpecificationSerializer.serialize(first)).originalSpec();

        assertThat(first).isEqualTo(spec);
        assertThat(second).isEqualTo(spec);
    }

    /**
     * Checks that a quote that is never closed does not join the rest of the spec.
     */
    @Test
    void anOpenQuoteIsANormalCharacter() {
        this.delegate.delimiter = "=";

        assertThat(PokemonSpecificationSerializer.serialize("pikachu nickname=\"Big level=50").get("level").getAsInt()).isEqualTo(50);
    }

    /**
     * Checks that a value that an older version cut at its spaces is joined again, and that other flags stay flags.
     */
    @Test
    void cutQuotedValuesAreJoined() {
        this.delegate.delimiter = "=";
        var cut = JsonParser.parseString("""
                {"species": "pikachu", "nickname": "\\"The", "Big": true, "One\\"": true, "level": 50, "shiny": true}
                """).getAsJsonObject();
        var open = JsonParser.parseString("""
                {"species": "pikachu", "nickname": "\\"The", "shiny": true, "level": 50}
                """).getAsJsonObject();

        assertThat(PokemonSpecificationSerializer.deserialize(cut).originalSpec()).isEqualTo("pikachu nickname=\"The Big One\" level=50 shiny=true");
        assertThat(PokemonSpecificationSerializer.deserialize(open).originalSpec()).isEqualTo("pikachu nickname=\"The shiny=true level=50");
    }
}
