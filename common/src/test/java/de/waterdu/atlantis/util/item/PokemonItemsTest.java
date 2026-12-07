package de.waterdu.atlantis.util.item;

import de.waterdu.atlantis.mod.Mods;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link PokemonItems}.
 */
class PokemonItemsTest {

    /**
     * Deactivates the Pokémon mods after each test.
     */
    @AfterEach
    void reset() {
        Mods.resetForTesting();
    }

    /**
     * Checks that the vanilla item counts when no Pokémon mod is installed.
     */
    @Test
    void withoutAPokemonModTheVanillaItemCounts() {
        assertThat(PokemonItems.namespace()).isEqualTo("minecraft");
        assertThat(PokemonItems.id("pixelmon:rare_candy", "cobblemon:rare_candy", "minecraft:sugar")).isEqualTo("minecraft:sugar");
    }

    /**
     * Checks that the item of Cobblemon counts with Cobblemon, and the vanilla item when Cobblemon has none.
     */
    @Test
    void withCobblemonTheCobblemonItemCounts() {
        Mods.activateForTesting(Mods.COBBLEMON);

        assertThat(PokemonItems.isCobblemon()).isTrue();
        assertThat(PokemonItems.namespace()).isEqualTo("cobblemon");
        assertThat(PokemonItems.id("pixelmon:rare_candy", "cobblemon:rare_candy", "minecraft:sugar")).isEqualTo("cobblemon:rare_candy");
        assertThat(PokemonItems.id("pixelmon:z_ring", null, "minecraft:gold_ingot")).isEqualTo("minecraft:gold_ingot");
    }

    /**
     * Checks that Pixelmon counts when both mods are installed.
     */
    @Test
    void withBothModsPixelmonCounts() {
        Mods.activateForTesting(Mods.PIXELMON, Mods.COBBLEMON);

        assertThat(PokemonItems.isPixelmon()).isTrue();
        assertThat(PokemonItems.isCobblemon()).isFalse();
        assertThat(PokemonItems.id("pixelmon:rare_candy", "cobblemon:rare_candy", "minecraft:sugar")).isEqualTo("pixelmon:rare_candy");
    }
}
