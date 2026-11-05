package de.waterdu.atlantis.level.level;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.java.collection.Pair;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link AtlantisLevelRegistry}.
 */
@MinecraftBootstrapped
class AtlantisLevelRegistryTest {

    /**
     * @return a new key path that no other test uses
     */
    private static String unique() {
        return "test_" + UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * Builds the level {@code atlantis_test:level}.
     *
     * @return the level
     */
    private static AtlantisLevel level() {
        return AtlantisLevel.builder("atlantis_test", "level").build(false);
    }

    /**
     * Checks the keys of the built-in chunk generators and dimension types.
     */
    @Test
    void builtInKeys() {
        assertThat(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR).isEqualTo(ResourceLocation.fromNamespaceAndPath("atlantis", "superflat"));
        assertThat(AtlantisLevelRegistry.VOID_STRUCTURE_GRID_CHUNK_GENERATOR).isEqualTo(ResourceLocation.fromNamespaceAndPath("atlantis", "structure_grid"));
        assertThat(AtlantisLevelRegistry.OVERWORLD_DIMENSION_TYPE).isEqualTo(ResourceLocation.withDefaultNamespace("overworld"));
        assertThat(AtlantisLevelRegistry.UNIQUE_OVERWORLD_DIMENSION_TYPE).isEqualTo(ResourceLocation.fromNamespaceAndPath("atlantis", "unique"));
    }

    /**
     * Checks that a registration lowercases the namespace and the path of the key.
     */
    @Test
    void registrationLowercasesTheKey() {
        var path = unique();

        var key = AtlantisLevelRegistry.registerDimensionType("Atlantis_Test", path.toUpperCase(), (level, args) -> null);

        assertThat(key).isEqualTo(ResourceLocation.fromNamespaceAndPath("atlantis_test", path));
    }

    /**
     * Checks that an unknown key gives no chunk generator and no dimension type.
     *
     * @throws InvalidAtlantisLevelException if a lookup fails
     */
    @Test
    void unknownKeysGiveNull() throws InvalidAtlantisLevelException {
        var unknown = ResourceLocation.fromNamespaceAndPath("atlantis_test", unique());

        assertThat(AtlantisLevelRegistry.getChunkGenerator(unknown, level(), null)).isNull();
        assertThat(AtlantisLevelRegistry.getDimensionType(unknown, level())).isNull();
    }

    /**
     * Checks that a registered dimension type function receives the level and the arguments, and that its result
     * is returned.
     *
     * @throws InvalidAtlantisLevelException if the lookup fails
     */
    @Test
    void registeredDimensionTypeReceivesLevelAndArgs() throws InvalidAtlantisLevelException {
        var dimensionKey = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("atlantis_test", "custom"));
        var seen = new Object[2];
        var key = AtlantisLevelRegistry.registerDimensionType("atlantis_test", unique(), (level, args) -> {
            seen[0] = level;
            seen[1] = Arrays.asList(args);
            return Pair.of(dimensionKey, null);
        });
        var level = level();

        var result = AtlantisLevelRegistry.getDimensionType(key, level, "a", "b");

        assertThat(result).isNotNull();
        assertThat(result.getA()).isEqualTo(dimensionKey);
        assertThat(seen[0]).isSameAs(level);
        assertThat(seen[1]).isEqualTo(Arrays.asList("a", "b"));
    }

    /**
     * Checks that a registered chunk generator function receives the arguments, and that a {@code null} result
     * gives {@code null}.
     *
     * @throws InvalidAtlantisLevelException if the lookup fails
     */
    @Test
    void registeredChunkGeneratorReceivesArgs() throws InvalidAtlantisLevelException {
        var seen = new Object[1];
        var key = AtlantisLevelRegistry.registerChunkGenerator("atlantis_test", unique(), (level, biomes, args) -> {
            seen[0] = Arrays.asList(args);
            return null;
        });

        assertThat(AtlantisLevelRegistry.getChunkGenerator(key, level(), null, "x")).isNull();
        assertThat(seen[0]).isEqualTo(Arrays.asList("x"));
    }

    /**
     * Checks that the unique overworld dimension type is keyed by the level and has overworld-like settings.
     *
     * @throws InvalidAtlantisLevelException if the lookup fails
     */
    @Test
    void uniqueOverworldIsNamedAfterTheLevel() throws InvalidAtlantisLevelException {
        var result = AtlantisLevelRegistry.getDimensionType(AtlantisLevelRegistry.UNIQUE_OVERWORLD_DIMENSION_TYPE, level());
        assertThat(result).isNotNull();

        assertThat(result.getA()).isEqualTo(ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("atlantis_test", "level")));
        DimensionType type = result.getB();
        assertThat(type.hasSkyLight()).isTrue();
        assertThat(type.minY()).isZero();
        assertThat(type.height()).isEqualTo(256);
    }

    /**
     * Checks that an exception in a registered function is wrapped in an {@link InvalidAtlantisLevelException} with
     * the cause message.
     */
    @Test
    void failuresAreWrapped() {
        var dimensionKey = AtlantisLevelRegistry.registerDimensionType("atlantis_test", unique(), (level, args) -> {
            throw new IllegalStateException("boom");
        });
        var generatorKey = AtlantisLevelRegistry.registerChunkGenerator("atlantis_test", unique(), (level, biomes, args) -> {
            throw new IllegalStateException("bang");
        });

        assertThatThrownBy(() -> AtlantisLevelRegistry.getDimensionType(dimensionKey, level()))
                .isInstanceOf(InvalidAtlantisLevelException.class)
                .hasMessageContaining("DimensionType").hasMessageContaining(dimensionKey.toString()).hasMessageContaining("boom");
        assertThatThrownBy(() -> AtlantisLevelRegistry.getChunkGenerator(generatorKey, level(), null))
                .isInstanceOf(InvalidAtlantisLevelException.class)
                .hasMessageContaining("ChunkGenerator").hasMessageContaining("bang");
    }

    /**
     * Checks that the superflat chunk generator uses stone for a block id that is missing, not valid or not known,
     * and the block for a known id.
     */
    @Test
    void superflatFallsBackToStone() {
        assertThat(AtlantisLevelRegistry.superflatBlock()).isSameAs(Blocks.STONE);
        assertThat(AtlantisLevelRegistry.superflatBlock("Not A Block")).isSameAs(Blocks.STONE);
        assertThat(AtlantisLevelRegistry.superflatBlock("minecraft:not_a_block")).isSameAs(Blocks.STONE);
        assertThat(AtlantisLevelRegistry.superflatBlock("minecraft:dirt")).isSameAs(Blocks.DIRT);
    }

    /**
     * Checks that the overworld dimension type gives the overworld key without a value, and does not need a
     * server.
     *
     * @throws InvalidAtlantisLevelException if the lookup fails
     */
    @Test
    void overworldUsesTheExistingEntry() throws InvalidAtlantisLevelException {
        var result = AtlantisLevelRegistry.getDimensionType(AtlantisLevelRegistry.OVERWORLD_DIMENSION_TYPE, level());

        assertThat(result).isNotNull();
        assertThat(result.getA()).isEqualTo(BuiltinDimensionTypes.OVERWORLD);
        assertThat(result.getB()).isNull();
    }
}
