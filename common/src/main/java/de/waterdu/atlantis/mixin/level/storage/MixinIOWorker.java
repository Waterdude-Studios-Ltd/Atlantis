package de.waterdu.atlantis.mixin.level.storage;

import de.waterdu.atlantis.level.runtime.MemoryLevels;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StreamTagVisitor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Drops the chunk, entity and POI IO of in-memory runtime levels, so that they write no region files. For in-memory
 * levels that are not copies, reads return nothing too, because a read creates the region file.
 */
@Mixin(IOWorker.class)
public abstract class MixinIOWorker {

    /**
     * Drops a write of an in-memory level.
     *
     * @param chunkPos the position of the chunk
     * @param chunkData the data to write
     * @param cir the callback that returns a completed future when the write is dropped
     */
    @Inject(method = "store", at = @At("HEAD"), cancellable = true)
    private void atlantis$dropMemoryWrite(ChunkPos chunkPos, CompoundTag chunkData, CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        if (MemoryLevels.blocksWrites(((IOWorker) (Object) this).storageInfo())) {
            cir.setReturnValue(CompletableFuture.completedFuture(null));
        }
    }

    /**
     * Returns nothing for a read of an in-memory level that is not a copy.
     *
     * @param chunkPos the position of the chunk
     * @param cir the callback that returns an empty result when the read is dropped
     */
    @Inject(method = "loadAsync", at = @At("HEAD"), cancellable = true)
    private void atlantis$dropMemoryRead(ChunkPos chunkPos, CallbackInfoReturnable<CompletableFuture<Optional<CompoundTag>>> cir) {
        if (MemoryLevels.blocksReads(((IOWorker) (Object) this).storageInfo())) {
            cir.setReturnValue(CompletableFuture.completedFuture(Optional.empty()));
        }
    }

    /**
     * Visits nothing for a scan of an in-memory level that is not a copy.
     *
     * @param chunkPos the position of the chunk
     * @param visitor the visitor of the chunk data
     * @param cir the callback that returns a completed future when the scan is dropped
     */
    @Inject(method = "scanChunk", at = @At("HEAD"), cancellable = true)
    private void atlantis$dropMemoryScan(ChunkPos chunkPos, StreamTagVisitor visitor, CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        if (MemoryLevels.blocksReads(((IOWorker) (Object) this).storageInfo())) {
            cir.setReturnValue(CompletableFuture.completedFuture(null));
        }
    }

    /**
     * Reports no old chunks around a position of an in-memory level that is not a copy.
     *
     * @param chunkPos the position of the chunk
     * @param radius the radius to check
     * @param cir the callback that returns {@code false} when the check is dropped
     */
    @Inject(method = "isOldChunkAround", at = @At("HEAD"), cancellable = true)
    private void atlantis$noOldMemoryChunks(ChunkPos chunkPos, int radius, CallbackInfoReturnable<Boolean> cir) {
        if (MemoryLevels.blocksReads(((IOWorker) (Object) this).storageInfo())) {
            cir.setReturnValue(false);
        }
    }
}
