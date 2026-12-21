package de.waterdu.atlantis.level.level;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.java.collection.Pair;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.OptionalLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks that Atlantis registers each dimension type with an instance of its own. A registry maps its values to keys
 * and IDs by identity, so one instance under two keys gives the last key and ID for both. Newer NeoForge versions, such
 * as 21.1.265, refuse it.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class DimensionTypeInstancesTest {

    private static final DimensionType SHARED = new DimensionType(OptionalLong.of(6000L), true, false, false, true, 1.0, true, false, -64, 384, 384, BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.5F, new DimensionType.MonsterSettings(false, false, UniformInt.of(0, 7), 0));

    private final MappedRegistry<DimensionType> registry = new MappedRegistry<>(Registries.DIMENSION_TYPE, Lifecycle.stable());

    /**
     * Removes the dimension types that a test declared.
     */
    @AfterEach
    void clear() {
        DimensionTypeDeclarations.clearForTesting();
    }

    /**
     * Creates the key of a dimension type of these tests.
     *
     * @param path the path of the key
     * @return the key
     */
    private static ResourceKey<DimensionType> key(String path) {
        return ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("atlantis_test", path));
    }

    /**
     * Builds a level with the dimension type function and listens for the registry injection.
     *
     * @param path the path of the level key
     * @param dimensionType the key of the dimension type function
     * @return the level
     */
    private static AtlantisLevel listeningLevel(String path, ResourceLocation dimensionType) {
        var level = AtlantisLevel.builder("atlantis_test", path).dimensionType(dimensionType).build(false);
        level.register();
        return level;
    }

    /**
     * Emits the registry injection for the dimension type registry, then freezes the registry.
     */
    private void inject() {
        Mods.modLoader().event(UEvent.REGISTRY_INJECT).emit(new RegistryInjectEventPayload(this.registry, null));
        this.registry.freeze();
    }

    /**
     * Checks that the registry gives the same key, ID and holder for the entry, by key and by value.
     *
     * @param key the key of the entry
     * @param id the expected ID of the entry
     */
    private void assertAgrees(ResourceKey<DimensionType> key, int id) {
        var holder = this.registry.getHolderOrThrow(key);
        var value = holder.value();

        assertThat(this.registry.getKey(value)).isEqualTo(key.location());
        assertThat(this.registry.getResourceKey(value)).contains(key);
        assertThat(this.registry.getId(value)).isEqualTo(id);
        assertThat(this.registry.getHolder(id)).contains(holder);
        assertThat(this.registry.wrapAsHolder(value)).isSameAs(holder);
    }

    /**
     * Checks that two levels with the unique dimension type get two equal instances, and that the registry finds the
     * key, ID and holder of each. The registry stays stable.
     */
    @Test
    void uniqueLevelsHaveTheirOwnInstances() {
        var first = listeningLevel("first", AtlantisLevelRegistry.UNIQUE_OVERWORLD_DIMENSION_TYPE);
        var second = listeningLevel("second", AtlantisLevelRegistry.UNIQUE_OVERWORLD_DIMENSION_TYPE);

        this.inject();

        assertThat(first.dimensionType().value()).isNotSameAs(second.dimensionType().value()).isEqualTo(second.dimensionType().value());
        assertThat(first.dimensionType()).isSameAs(this.registry.getHolderOrThrow(key("first")));
        assertThat(second.dimensionType()).isSameAs(this.registry.getHolderOrThrow(key("second")));
        this.assertAgrees(key("first"), 0);
        this.assertAgrees(key("second"), 1);
        assertThat(this.registry.registryLifecycle()).isEqualTo(Lifecycle.stable());
    }

    /**
     * Checks that two levels whose dimension type function gives one shared instance get two instances of the same
     * type. The first level keeps the instance of the function.
     */
    @Test
    void levelsWithASharedInstanceGetCopies() {
        var function = AtlantisLevelRegistry.registerDimensionType("atlantis_test", "shared", (level, args) -> Pair.of(ResourceKey.create(Registries.DIMENSION_TYPE, level.levelKey().location()), SHARED));
        listeningLevel("first", function);
        listeningLevel("second", function);

        this.inject();

        assertThat(this.registry.get(key("first"))).isSameAs(SHARED);
        assertThat(DimensionTypeDeclarations.sameType(this.registry.getOrThrow(key("second")), SHARED)).isTrue();
        this.assertAgrees(key("first"), 0);
        this.assertAgrees(key("second"), 1);
    }

    /**
     * Checks that declarations of one instance get instances of their own of the same type, in the order of their
     * declaration. The first declaration keeps the declared instance.
     */
    @Test
    void declarationsWithASharedInstanceGetCopies() {
        var paths = List.of("first", "second", "third", "fourth", "fifth", "sixth");
        paths.forEach(path -> AtlantisLevelRegistry.declareDimensionType("atlantis_test", path, SHARED));
        Mods.modLoader().event(UEvent.REGISTRY_INJECT).listen(DimensionTypeDeclarations::onRegistryInject);

        this.inject();

        assertThat(DimensionTypeDeclarations.declared().keySet()).containsExactlyElementsOf(paths.stream().map(path -> key(path).location()).toList());
        assertThat(this.registry.get(key("first"))).isSameAs(SHARED);
        for (var id = 0; id < paths.size(); id++) {
            var key = key(paths.get(id));
            assertThat(DimensionTypeDeclarations.sameType(this.registry.getOrThrow(key), SHARED)).isTrue();
            this.assertAgrees(key, id);
        }
    }
}
