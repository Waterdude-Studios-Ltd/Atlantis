package de.waterdu.tridentfailed;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.Addon;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * The main class of the fixture addon whose setup fails when the game starts, after it registered a level and a
 * listener.
 */
@Addon
public final class FailedAddon {

    private static @Nullable Holder<DimensionType> type;

    /**
     * Prevents instantiation.
     */
    private FailedAddon() {}

    /**
     * Registers a level and a listener, then throws.
     */
    @Addon.Setup
    static void setup() {
        Mods.modLoader().event(UEvent.REGISTRY_INJECT).listen(FailedAddon::register);
        Mods.modLoader().event(UEvent.SERVER_TICK_POST).listen(payload -> InteractionResult.PASS);
        throw new IllegalStateException("This setup always fails, a GameTest checks what is left of the addon");
    }

    /**
     * Registers the dimension type and the level stem {@code trident_failed:arena}, which a world can hold.
     *
     * @param event the registry injection event
     * @return always {@link InteractionResult#PASS}
     */
    private static InteractionResult register(RegistryInjectEventPayload event) {
        var id = ResourceLocation.fromNamespaceAndPath("trident_failed", "arena");
        if (event.isForRegistry(Registries.DIMENSION_TYPE)) {
            type = event.register(ResourceKey.create(Registries.DIMENSION_TYPE, id), new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0, true, false, 0, 64, 64, BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.0F, new DimensionType.MonsterSettings(false, false, ConstantInt.ZERO, 0)));
        } else if (event.isForRegistry(Registries.LEVEL_STEM)) {
            var biome = Objects.requireNonNull(event.lookup(Registries.BIOME)).getter().getOrThrow(Biomes.THE_VOID);
            var generator = new FlatLevelSource(new FlatLevelGeneratorSettings(Optional.empty(), biome, List.of()));
            event.register(ResourceKey.create(Registries.LEVEL_STEM, id), new LevelStem(Objects.requireNonNull(type), generator));
        }

        return InteractionResult.PASS;
    }

    /**
     * Clears the dimension type, which the listener of registry injection needs, and sets the system property
     * {@code atlantis.test.failed_teardown} to {@code true}.
     */
    @Addon.Teardown
    static void teardown() {
        type = null;
        System.setProperty("atlantis.test.failed_teardown", "true");
    }
}
