package de.waterdu.atlantis.mod.wrapper.pokemon;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the keys that the species lookups of both Pokémon mods compare.
 */
class SpeciesNamesTest {

    /**
     * Checks names with a dot, a hyphen, a gender sign, a space, an apostrophe and accents against the identifiers of
     * Cobblemon and the names of Pixelmon.
     */
    @Test
    void eachSpellingOfANameGivesTheKeyOfTheIdentifier() {
        assertThat(SpeciesNames.key("Mr. Mime")).isEqualTo("mrmime");
        assertThat(SpeciesNames.key("Ho-Oh")).isEqualTo("hooh");
        assertThat(SpeciesNames.key("Nidoran♀")).isEqualTo("nidoranf");
        assertThat(SpeciesNames.key("Nidoran♂")).isEqualTo("nidoranm");
        assertThat(SpeciesNames.key("Tapu Koko")).isEqualTo("tapukoko");
        assertThat(SpeciesNames.key("Farfetch'd")).isEqualTo("farfetchd");
        assertThat(SpeciesNames.key("Sirfetch’d")).isEqualTo("sirfetchd");
        assertThat(SpeciesNames.key("Flabébé")).isEqualTo("flabebe");
        assertThat(SpeciesNames.key("Type: Null")).isEqualTo("typenull");
        assertThat(SpeciesNames.key(" PORYGON-Z ")).isEqualTo("porygonz");
        assertThat(SpeciesNames.key("mr_mime")).isEqualTo("mrmime");
    }

    /**
     * Checks that a typed name matches any of the names of a species, and that a name without letters or digits
     * matches nothing.
     */
    @Test
    void aTypedNameMatchesAnyNameOfTheSpecies() {
        assertThat(SpeciesNames.matches("mr mime", "mrmime", "Mr. Mime")).isTrue();
        assertThat(SpeciesNames.matches("Nidoran♀", "nidoranf")).isTrue();
        assertThat(SpeciesNames.matches("Nidoran♀", "nidoranm")).isFalse();
        assertThat(SpeciesNames.matches("Ho-Oh", "hooh")).isTrue();
        assertThat(SpeciesNames.matches("Farfetch'd", null, "Farfetch’d")).isTrue();
        assertThat(SpeciesNames.matches("...", "")).isFalse();
        assertThat(SpeciesNames.matches("Pikachu", "raichu")).isFalse();
    }
}
