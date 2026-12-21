package de.waterdu.atlantis.mixin.level;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.level.level.AtlantisLevelStems;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Keeps the world-gen lifecycle of a world stable when it holds level stems that were registered through
 * REGISTRY_INJECT, such as static Atlantis levels. Vanilla gives each level stem other than the three vanilla ones an
 * experimental lifecycle in {@code checkStability}, and gives the baked registry an experimental lifecycle unless it
 * holds exactly three level stems. The client then shows the experimental settings warning when it opens or creates
 * the world. {@link AtlantisLevelStems} holds the keys. Level stems of other mods and data packs keep the vanilla
 * lifecycle.
 * <p>
 * Pinned to 1.21.1: {@code checkStability} has one return, and {@code bake} calls {@code List.size()} once, for the
 * count check. With {@code allow = 1}, the start fails if a later version adds another match. The bytecode of both
 * methods is the same in the merged 1.21.1 jar and in NeoForge 21.1.100 and 21.1.265, which do not patch them.
 */
@Mixin(WorldDimensions.class)
public abstract class MixinWorldDimensions {

    /**
     * Makes the lifecycle of a recorded level stem stable.
     *
     * @param lifecycle the lifecycle that vanilla gives the level stem
     * @param key the key of the level stem
     * @return the stable lifecycle for a recorded level stem, else the lifecycle of vanilla
     */
    @ModifyReturnValue(method = "checkStability", at = @At("RETURN"), allow = 1)
    private static Lifecycle atlantis$keepAtlantisStemsStable(Lifecycle lifecycle, @Local(argsOnly = true) ResourceKey<LevelStem> key) {
        return AtlantisLevelStems.stability(key, lifecycle);
    }

    /**
     * Leaves the recorded level stems out of the count that {@code bake} compares with the number of vanilla level
     * stems.
     *
     * @param count the number of level stems in the baked dimensions
     * @param stemRegistry the level stem registry that {@code bake} merges with the saved dimensions
     * @return the count without the recorded level stems
     */
    @ModifyExpressionValue(method = "bake", at = @At(value = "INVOKE", target = "Ljava/util/List;size()I"), allow = 1)
    private int atlantis$leaveOutAtlantisStems(int count, @Local(argsOnly = true) Registry<LevelStem> stemRegistry) {
        return AtlantisLevelStems.vanillaCount(count, stemRegistry.registryKeySet(), ((WorldDimensions) (Object) this).dimensions().keySet());
    }
}
