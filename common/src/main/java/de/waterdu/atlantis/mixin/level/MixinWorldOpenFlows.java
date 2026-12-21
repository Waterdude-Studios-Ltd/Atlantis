package de.waterdu.atlantis.mixin.level;

import de.waterdu.atlantis.level.level.AtlantisLevelStems;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Function;

/**
 * Opens a new world in {@link AtlantisLevelStems} when {@code createFreshLevel} creates a world without the Create
 * World screen, so that the saved level stems of a world that was read before do not count for it.
 */
@Mixin(WorldOpenFlows.class)
public abstract class MixinWorldOpenFlows {

    /**
     * Opens a new world before the world loads its data packs.
     *
     * @param levelName the name of the world
     * @param levelSettings the settings of the world
     * @param worldOptions the options of the world
     * @param dimensionGetter gives the dimensions of the world
     * @param lastScreen the screen to go back to
     * @param ci the callback info
     */
    @Inject(method = "createFreshLevel", at = @At("HEAD"))
    private void atlantis$openNewWorld(String levelName, LevelSettings levelSettings, WorldOptions worldOptions, Function<RegistryAccess, WorldDimensions> dimensionGetter, Screen lastScreen, CallbackInfo ci) {
        AtlantisLevelStems.openNewWorld();
    }
}
