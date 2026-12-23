package de.waterdu.atlantis.mixin.bukkit;

import de.waterdu.atlantis.level.runtime.HybridLevels;
import org.bukkit.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps plugins on a hybrid server from unloading runtime levels with {@code Bukkit.unloadWorld}, which would close
 * the storage of the level (for a persistent runtime level, the storage of the whole server) and bypass Atlantis. The
 * target only exists on CraftBukkit-based hybrids, so {@code BukkitMixinPlugin} leaves the mixin out everywhere else.
 */
@Pseudo
@Mixin(targets = "org.bukkit.craftbukkit.v1_21_R1.CraftServer", remap = false)
public abstract class MixinCraftServer {

    /**
     * Refuses to unload a runtime level.
     *
     * @param world the world to unload
     * @param save {@code true} to save the world first
     * @param cir the callback that returns {@code false} when the unload is refused
     */
    @Inject(method = "unloadWorld(Lorg/bukkit/World;Z)Z", at = @At("HEAD"), cancellable = true, remap = false)
    private void atlantis$refuseRuntimeLevelUnload(World world, boolean save, CallbackInfoReturnable<Boolean> cir) {
        if (world != null && HybridLevels.refusesBukkitUnload(world)) {
            cir.setReturnValue(false);
        }
    }
}
