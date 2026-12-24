package de.waterdu.atlantis.mixin.level.client;

import de.waterdu.atlantis.client.WorldGuardScreens;
import de.waterdu.atlantis.level.level.AtlantisLevelStems;
import de.waterdu.atlantis.trident.WorldGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Function;

/**
 * Opens a new world in {@link AtlantisLevelStems} when {@code createFreshLevel} creates a world without the Create
 * World screen, so that the saved level stems of a world that was read before do not count for it. Shows
 * {@link WorldGuardScreens} in place of a world that must not open, before the game opens its folder.
 */
@Mixin(WorldOpenFlows.class)
public abstract class MixinWorldOpenFlows {

    /**
     * The client.
     */
    @Shadow
    @Final
    private Minecraft minecraft;

    /**
     * Stops a saved world from opening. The list of worlds and quick play both use {@code openWorld}.
     *
     * @param worldName the folder name of the world
     * @param onFail goes back to the menu
     * @param ci the callback info
     */
    @Inject(method = "openWorld", at = @At("HEAD"), cancellable = true)
    private void atlantis$refuseWorld(String worldName, Runnable onFail, CallbackInfo ci) {
        if (WorldGuardScreens.refuse(this.minecraft, WorldGuard.beforeWorld(), onFail)) {
            ci.cancel();
        }
    }

    /**
     * Stops the world if it must not open, else opens a new world before the world loads its data packs.
     *
     * @param levelName the name of the world
     * @param levelSettings the settings of the world
     * @param worldOptions the options of the world
     * @param dimensionGetter gives the dimensions of the world
     * @param lastScreen the screen to go back to
     * @param ci the callback info
     */
    @Inject(method = "createFreshLevel", at = @At("HEAD"), cancellable = true)
    private void atlantis$openNewWorld(String levelName, LevelSettings levelSettings, WorldOptions worldOptions, Function<RegistryAccess, WorldDimensions> dimensionGetter, Screen lastScreen, CallbackInfo ci) {
        if (WorldGuardScreens.refuse(this.minecraft, WorldGuard.beforeWorld(), () -> this.minecraft.setScreen(lastScreen))) {
            ci.cancel();
            return;
        }

        AtlantisLevelStems.openNewWorld();
    }
}
