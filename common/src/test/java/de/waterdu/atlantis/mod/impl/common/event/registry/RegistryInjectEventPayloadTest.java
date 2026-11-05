package de.waterdu.atlantis.mod.impl.common.event.registry;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import org.junit.jupiter.api.Test;

import java.util.OptionalLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * Tests the registration of {@link RegistryInjectEventPayload} with a registry that is not frozen.
 */
@MinecraftBootstrapped
class RegistryInjectEventPayloadTest {

    /**
     * Creates a dimension type with the height.
     *
     * @param height the height of the dimension type
     * @return the new dimension type
     */
    private static DimensionType dimensionType(int height) {
        return new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0, false, false, 0, height, height, BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0, new DimensionType.MonsterSettings(false, false, ConstantInt.ZERO, 0));
    }

    /**
     * Checks that {@link RegistryInjectEventPayload#registerIfAbsent} uses an existing entry, registers a missing one,
     * and throws for a missing entry without a value. The values are checked after the registry freezes, because it
     * binds them then.
     */
    @Test
    void registerIfAbsentUsesTheExistingEntry() {
        var registry = new MappedRegistry<DimensionType>(Registries.DIMENSION_TYPE, Lifecycle.stable());
        var overworld = dimensionType(384);
        var existing = registry.register(BuiltinDimensionTypes.OVERWORLD, overworld, RegistrationInfo.BUILT_IN);
        var payload = new RegistryInjectEventPayload(registry, null);
        var custom = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("atlantis_test", "custom"));
        var missing = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("atlantis_test", "missing"));

        assertThat(payload.registerIfAbsent(BuiltinDimensionTypes.OVERWORLD, null)).isSameAs(existing);
        assertThat(payload.registerIfAbsent(BuiltinDimensionTypes.OVERWORLD, dimensionType(256))).isSameAs(existing);
        var created = dimensionType(256);
        assertThat(payload.registerIfAbsent(custom, created).is(custom)).isTrue();
        assertThatIllegalStateException().isThrownBy(() -> payload.registerIfAbsent(missing, null)).withMessageContaining("atlantis_test:missing");
        registry.freeze();
        assertThat(registry.get(BuiltinDimensionTypes.OVERWORLD)).isSameAs(overworld);
        assertThat(registry.get(custom)).isSameAs(created);
        assertThat(registry.size()).isEqualTo(2);
    }
}
