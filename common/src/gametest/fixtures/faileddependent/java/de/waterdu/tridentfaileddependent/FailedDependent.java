package de.waterdu.tridentfaileddependent;

import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.tridentfailedlibrary.FailedLibrary;
import de.waterdu.tridentfailedmiddle.FailedMiddle;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.flat.FlatLayerInfo;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The main class of the fixture addon that registers a level and a chunk generator, which need the addon that it
 * depends on and the library below that one.
 */
@Addon
public final class FailedDependent {

    private static final String ID = "trident_failed_dependent";

    /**
     * Prevents instantiation.
     */
    private FailedDependent() {}

    /**
     * Registers the level and the chunk generator.
     */
    @Addon.Setup
    static void setup() {
        Mods.modLoader().event(UEvent.REGISTRY_INJECT).listen(FailedDependent::register);
        AtlantisLevelRegistry.registerChunkGenerator(ID, "layers", (level, biomes, args) -> FailedDependent.generator(biomes.getter(), FailedLibrary.layers()));
    }

    /**
     * Registers the level stem, with the name that the other addons give.
     *
     * @param event the registry injection event
     * @return always {@link InteractionResult#PASS}
     */
    private static InteractionResult register(RegistryInjectEventPayload event) {
        if (event.isForRegistry(Registries.LEVEL_STEM)) {
            var id = ResourceLocation.fromNamespaceAndPath(ID, FailedMiddle.levelName());
            var type = Objects.requireNonNull(event.get(Registries.DIMENSION_TYPE, BuiltinDimensionTypes.OVERWORLD));
            var biomes = Objects.requireNonNull(event.lookup(Registries.BIOME)).getter();
            event.register(ResourceKey.create(Registries.LEVEL_STEM, id), new LevelStem(type, FailedDependent.generator(biomes, 1)));
        }

        return InteractionResult.PASS;
    }

    /**
     * Creates a chunk generator with stone layers.
     *
     * @param biomes the biomes
     * @param layers the number of layers
     * @return the chunk generator
     */
    private static FlatLevelSource generator(HolderGetter<Biome> biomes, int layers) {
        var biome = biomes.getOrThrow(Biomes.THE_VOID);
        return new FlatLevelSource(new FlatLevelGeneratorSettings(Optional.empty(), biome, List.of()).withBiomeAndLayers(List.of(new FlatLayerInfo(layers, Blocks.STONE)), Optional.empty(), biome));
    }
}
