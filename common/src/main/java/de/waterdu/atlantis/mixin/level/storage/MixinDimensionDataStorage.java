package de.waterdu.atlantis.mixin.level.storage;

import de.waterdu.atlantis.level.runtime.MemoryLevels;
import net.minecraft.world.level.storage.DimensionDataStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips saving the saved data of in-memory runtime levels.
 */
@Mixin(DimensionDataStorage.class)
public abstract class MixinDimensionDataStorage {

    /**
     * Skips the save if this storage belongs to an in-memory level.
     *
     * @param ci the callback that cancels the save
     */
    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void atlantis$skipMemorySave(CallbackInfo ci) {
        if (MemoryLevels.blocksData((DimensionDataStorage) (Object) this)) {
            ci.cancel();
        }
    }
}
