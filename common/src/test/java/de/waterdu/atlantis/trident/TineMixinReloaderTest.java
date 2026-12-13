package de.waterdu.atlantis.trident;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the names that {@link TineMixinReloader} gives to mixin configs.
 */
class TineMixinReloaderTest {

    /**
     * Checks that a config name that Trident gave to Mixin stays used, also when Mixin no longer lists the config,
     * because Mixin ignores a second registration of a name.
     */
    @Test
    void aNameThatTridentGaveToMixinStaysUsed() {
        TineMixinReloader.registered(List.of("given.mixins.json"));

        assertThat(TineMixinReloader.isNameUsed("given.mixins.json")).isTrue();
    }

    /**
     * Checks the names of the generations of a config.
     */
    @Test
    void generationNamesKeepTheBaseName() {
        assertThat(TineMixinReloader.generationName("example.mixins.json", 2)).isEqualTo("example.mixins.json@2");
        assertThat(TineMixinReloader.baseName("example.mixins.json@2")).isEqualTo("example.mixins.json");
        assertThat(TineMixinReloader.baseName("example.mixins.json")).isEqualTo("example.mixins.json");
    }
}
