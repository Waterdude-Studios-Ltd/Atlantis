package de.waterdu.atlantis.mixin.level.storage;

import de.waterdu.atlantis.level.runtime.MemoryLevels;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tells {@link MemoryLevels} about chunks of in-memory runtime levels that become fully loaded, so that they are
 * pinned.
 */
@Mixin(ChunkMap.class)
public abstract class MixinChunkMap {

    @Shadow
    @Final
    ServerLevel level;

    /**
     * Queues a chunk that became fully loaded.
     *
     * @param chunkPos the position of the chunk
     * @param fullChunkStatus the new full status of the chunk
     * @param ci the callback
     */
    @Inject(method = "onFullChunkStatusChange", at = @At("HEAD"))
    private void atlantis$queueMemoryPin(ChunkPos chunkPos, FullChunkStatus fullChunkStatus, CallbackInfo ci) {
        MemoryLevels.onFullChunkStatus(this.level, chunkPos, fullChunkStatus);
    }
}
