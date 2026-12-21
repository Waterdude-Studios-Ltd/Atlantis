package de.waterdu.atlantis.mod.impl.common.event.registry;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import org.junit.jupiter.api.Test;

import java.util.Optional;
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

    /**
     * Checks that {@link RegistryInjectEventPayload#contains} only sees registered entries and creates nothing, while
     * the registration lookup that {@link RegistryInjectEventPayload#get} uses for a loading registry creates an empty
     * entry, which fails the freeze unless something registers a value for it. {@link
     * RegistryInjectEventPayload#registerIfAbsent} registers a value for such an empty entry. This is the trap that
     * kept declared dimension types from being registered.
     */
    @Test
    void containsDoesNotCreateEntriesButTheRegistrationLookupDoes() {
        var registry = new MappedRegistry<DimensionType>(Registries.DIMENSION_TYPE, Lifecycle.stable());
        var info = new RegistryOps.RegistryInfo<>(registry.asLookup(), registry.createRegistrationLookup(), registry.registryLifecycle());
        RegistryOps.RegistryInfoLookup lookup = new RegistryOps.RegistryInfoLookup() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Optional<RegistryOps.RegistryInfo<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
                return key.equals(Registries.DIMENSION_TYPE) ? Optional.of((RegistryOps.RegistryInfo<T>) info) : Optional.empty();
            }
        };
        var payload = new RegistryInjectEventPayload(registry, lookup);
        var declared = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("atlantis_test", "declared"));
        var probed = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("atlantis_test", "probed"));

        assertThat(payload.contains(declared)).isFalse();
        assertThat(registry.containsKey(declared)).isFalse();
        payload.register(declared, dimensionType(256));
        assertThat(payload.contains(declared)).isTrue();

        assertThat(payload.get(Registries.DIMENSION_TYPE, probed)).isNotNull();
        assertThat(payload.contains(probed)).isFalse();
        var withoutRegistration = new MappedRegistry<DimensionType>(Registries.DIMENSION_TYPE, Lifecycle.stable());
        withoutRegistration.createRegistrationLookup().getOrThrow(probed);
        assertThatIllegalStateException().isThrownBy(withoutRegistration::freeze).withMessageContaining("Unbound values").withMessageContaining("atlantis_test:probed");

        var probedValue = dimensionType(128);
        assertThat(payload.registerIfAbsent(probed, probedValue).is(probed)).isTrue();
        assertThat(payload.contains(probed)).isTrue();
        registry.freeze();
        assertThat(registry.get(probed)).isSameAs(probedValue);
    }

    /**
     * Checks that {@link RegistryInjectEventPayload#registeredKeys} holds each key that was registered through the
     * payload, and not an existing entry that {@link RegistryInjectEventPayload#registerIfAbsent} only gives back.
     */
    @Test
    void registeredKeysHoldOnlyWhatThePayloadRegistered() {
        var registry = new MappedRegistry<DimensionType>(Registries.DIMENSION_TYPE, Lifecycle.stable());
        registry.register(BuiltinDimensionTypes.OVERWORLD, dimensionType(384), RegistrationInfo.BUILT_IN);
        var payload = new RegistryInjectEventPayload(registry, null);
        var custom = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("atlantis_test", "custom"));

        assertThat(payload.registeredKeys()).isEmpty();
        payload.registerIfAbsent(BuiltinDimensionTypes.OVERWORLD, dimensionType(256));
        payload.register(custom, dimensionType(256));

        assertThat(payload.registeredKeys()).containsExactly(custom);
    }
}
