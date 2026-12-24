package de.waterdu.atlantis.trident.mixin;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the names that {@link AddonMixinReloader} gives to mixin configs.
 */
class AddonMixinReloaderTest {

    /**
     * Checks that a config name that Trident gave to Mixin stays used, also when Mixin no longer lists the config,
     * because Mixin ignores a second registration of a name.
     */
    @Test
    void aNameThatTridentGaveToMixinStaysUsed() {
        AddonMixinReloader.registered(List.of("given.mixins.json"));

        assertThat(AddonMixinReloader.isNameUsed("given.mixins.json")).isTrue();
    }

    /**
     * Checks the names of the generations of a config.
     */
    @Test
    void generationNamesKeepTheBaseName() {
        assertThat(AddonMixinReloader.generationName("example.mixins.json", 2)).isEqualTo("example.mixins.json@2");
        assertThat(AddonMixinReloader.baseName("example.mixins.json@2")).isEqualTo("example.mixins.json");
        assertThat(AddonMixinReloader.baseName("example.mixins.json")).isEqualTo("example.mixins.json");
    }
}
