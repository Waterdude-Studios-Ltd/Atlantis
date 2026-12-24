package de.waterdu.atlantis.mixin.level.client;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.datafixers.DataFixer;
import de.waterdu.atlantis.client.WorldGuardScreens;
import de.waterdu.atlantis.trident.WorldGuard;
import it.unimi.dsi.fastutil.booleans.BooleanConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.worldselection.OptimizeWorldScreen;
import net.minecraft.server.WorldStem;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Stops the optimization of a world if {@code WorldGuard} refuses to open the world, because it writes
 * {@code level.dat} and the chunks with the registries of the game.
 */
@Mixin(OptimizeWorldScreen.class)
public abstract class MixinOptimizeWorldScreen {

    /**
     * Shows the reason in place of the screen. The caller opens the returned screen, and no screen means the title
     * screen, so the reason opens right after that, before the next frame.
     *
     * @param minecraft the client
     * @param callback goes back to the list of worlds and closes the folder of the world
     * @param dataFixer the data fixer
     * @param levelStorage the open folder of the world
     * @param eraseCache {@code true} to erase the cached data
     * @param cir the callback info, which gets {@code null} if the world must not open
     */
    @Inject(method = "create", at = @At("HEAD"), cancellable = true)
    private static void atlantis$refuseWorld(Minecraft minecraft, BooleanConsumer callback, DataFixer dataFixer, LevelStorageSource.LevelStorageAccess levelStorage, boolean eraseCache, CallbackInfoReturnable<OptimizeWorldScreen> cir) {
        if (MixinOptimizeWorldScreen.atlantis$refuse(minecraft, WorldGuard.beforeWorld(), callback)) {
            cir.setReturnValue(null);
        }
    }

    /**
     * Checks again after the registries loaded, before the first write of {@code level.dat}. It closes the loaded data
     * of the world, because the return skips the code that does it.
     *
     * @param minecraft the client
     * @param callback goes back to the list of worlds and closes the folder of the world
     * @param dataFixer the data fixer
     * @param levelStorage the open folder of the world
     * @param eraseCache {@code true} to erase the cached data
     * @param cir the callback info, which gets {@code null} if the world must not open
     * @param worldStem the loaded data of the world
     */
    @Inject(
            method = "create",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;saveDataTag(Lnet/minecraft/core/RegistryAccess;Lnet/minecraft/world/level/storage/WorldData;)V"),
            cancellable = true,
            allow = 1
    )
    private static void atlantis$refuseLoadedWorld(Minecraft minecraft, BooleanConsumer callback, DataFixer dataFixer, LevelStorageSource.LevelStorageAccess levelStorage, boolean eraseCache, CallbackInfoReturnable<OptimizeWorldScreen> cir, @Local WorldStem worldStem) {
        if (MixinOptimizeWorldScreen.atlantis$refuse(minecraft, WorldGuard.afterRegistries(), callback)) {
            worldStem.close();
            cir.setReturnValue(null);
        }
    }

    /**
     * Queues the screen with the reason if the world must not open.
     *
     * @param minecraft the client
     * @param refusal why the world must not open, or {@code null} if it can
     * @param callback goes back to the list of worlds and closes the folder of the world
     * @return {@code true} if the world must not open
     */
    @Unique
    private static boolean atlantis$refuse(Minecraft minecraft, WorldGuard.@Nullable Refusal refusal, BooleanConsumer callback) {
        var screen = WorldGuardScreens.screen(refusal, () -> callback.accept(false));
        if (screen == null) {
            return false;
        }

        minecraft.tell(() -> minecraft.setScreen(screen));
        return true;
    }
}
