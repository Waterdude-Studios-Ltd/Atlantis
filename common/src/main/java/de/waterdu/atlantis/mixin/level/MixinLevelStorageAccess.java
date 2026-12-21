package de.waterdu.atlantis.mixin.level;

import com.mojang.serialization.Dynamic;
import de.waterdu.atlantis.level.level.AtlantisLevelStems;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Opens the saved level stems of a world in {@link AtlantisLevelStems} when its {@code level.dat} is read. Every path
 * that bakes the saved dimensions of a world reads {@code level.dat} first: the load of a world on the client, the
 * Re-Create of a world, the dedicated server and the world tools.
 * <p>
 * Pinned to 1.21.1: the private {@code getDataTag(boolean)} serves {@code getDataTag()} and
 * {@code getDataTagFallback()}, and has one return. It is the same in the merged 1.21.1 jar and in NeoForge 21.1.100
 * and 21.1.265.
 */
@Mixin(LevelStorageSource.LevelStorageAccess.class)
public abstract class MixinLevelStorageAccess {

    /**
     * Opens the saved level stems of the world after its {@code level.dat} was read.
     *
     * @param useFallback {@code true} if the old data file was read
     * @param cir the callback info, with the data of {@code level.dat}
     */
    @Inject(method = "getDataTag(Z)Lcom/mojang/serialization/Dynamic;", at = @At("RETURN"), allow = 1)
    private void atlantis$openSavedLevelStems(boolean useFallback, CallbackInfoReturnable<Dynamic<?>> cir) {
        AtlantisLevelStems.openWorld(((LevelStorageSource.LevelStorageAccess) (Object) this).getLevelDirectory().path());
    }
}
