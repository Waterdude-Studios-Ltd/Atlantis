package de.waterdu.atlantis.level.runtime.spec;

import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.runtime.RuntimeLevelState;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link RuntimeLevelSpec}, {@link LevelSource} and {@link RuntimeLevelState}.
 */
@MinecraftBootstrapped
class RuntimeLevelSpecTest {

    /**
     * Checks the defaults of the builder.
     */
    @Test
    void defaults() {
        var spec = RuntimeLevelSpec.builder("test", "level").generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR).build();

        assertThat(spec.key().location()).isEqualTo(ResourceLocation.fromNamespaceAndPath("test", "level"));
        assertThat(spec.dimensionType()).isEqualTo(BuiltinDimensionTypes.OVERWORLD);
        assertThat(spec.storage()).isEqualTo(StorageMode.TRANSIENT);
        assertThat(spec.exit()).isNull();
        assertThat(spec.owner()).isNull();
        assertThat(spec.worldBorderSize()).isNull();
    }

    /**
     * Checks that a spec needs a source.
     */
    @Test
    void sourceIsRequired() {
        assertThatThrownBy(() -> RuntimeLevelSpec.builder("test", "level").build()).isInstanceOf(NullPointerException.class);
    }

    /**
     * Checks that the world border size must be positive.
     */
    @Test
    void worldBorderMustBePositive() {
        var builder = RuntimeLevelSpec.builder("test", "level");

        assertThatThrownBy(() -> builder.worldBorder(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.worldBorder(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
        assertThat(builder.worldBorder(64).generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR).build().worldBorderSize()).isEqualTo(64.0);
    }

    /**
     * Checks that a generator source copies its arguments and can be stored, and a generator function cannot.
     */
    @Test
    void sources() {
        var args = new ArrayList<>(List.of("minecraft:stone"));
        var generator = new LevelSource.Generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, args);
        args.add("changed");

        assertThat(generator.args()).containsExactly("minecraft:stone");
        assertThat(generator.isSerializable()).isTrue();
        assertThat(new LevelSource.GeneratorSupplier(registries -> null).isSerializable()).isFalse();
    }

    /**
     * Checks which states accept players and are loaded.
     */
    @Test
    void states() {
        assertThat(RuntimeLevelState.LIVE.acceptsPlayers()).isTrue();

        for (var state : RuntimeLevelState.values()) {
            if (state != RuntimeLevelState.LIVE) {
                assertThat(state.acceptsPlayers()).as(state.name()).isFalse();
            }
        }

        assertThat(RuntimeLevelState.DRAINING.isLoaded()).isTrue();
        assertThat(RuntimeLevelState.PREPARING.isLoaded()).isFalse();
        assertThat(RuntimeLevelState.REMOVED.isLoaded()).isFalse();
        assertThat(StorageMode.PERSISTENT.isTemporary()).isFalse();
        assertThat(StorageMode.TRANSIENT.isTemporary()).isTrue();
    }
}
