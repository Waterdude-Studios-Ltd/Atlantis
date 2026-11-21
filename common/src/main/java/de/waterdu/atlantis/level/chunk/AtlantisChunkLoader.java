package de.waterdu.atlantis.level.chunk;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.function.Consumer;

/**
 * Force-loads chunks and stores them in {@link AtlantisChunkStorage}.
 */
public final class AtlantisChunkLoader {

    private AtlantisChunkLoader() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Unloads the stored transient chunks and loads the stored permanent chunks. Atlantis calls this when the server
     * starts. Permanent chunks of levels that are not loaded stay stored. {@link #loadPermanentChunks(ResourceKey)}
     * loads them when their level is created.
     *
     * @param enqueue runs the task on the server thread
     */
    public static void setup(Consumer<Runnable> enqueue) {
        enqueue.accept(() -> {
            var chunks = AtlantisChunkStorage.getInstance();
            for (var chunk : List.copyOf(chunks.transientChunks())) {
                chunk.unload();
            }
            chunks.transientChunks().clear();
            for (var chunk : chunks.permanentChunks()) {
                if (chunk.level().get() != null) {
                    chunk.load();
                }
            }
            chunks.save();
        });
    }

    /**
     * Loads the stored permanent chunks of one level. Runtime levels call this when they are created.
     *
     * @param level the key of the level
     * @return the number of chunks that were loaded
     */
    public static int loadPermanentChunks(ResourceKey<Level> level) {
        var loaded = 0;
        for (var chunk : AtlantisChunkStorage.getInstance().permanentChunks()) {
            if (chunk.level().key().equals(level) && chunk.load()) {
                loaded++;
            }
        }
        return loaded;
    }

    /**
     * Stops force-loading the stored chunks of one level. The transient chunks of the level are removed from
     * {@link AtlantisChunkStorage}. The permanent chunks are removed only if {@code forgetPermanent} is {@code true}.
     * Runtime levels call this when they are removed.
     *
     * @param level the key of the level
     * @param forgetPermanent {@code true} to also remove the permanent chunks of the level from the storage
     * @return the number of chunks that were released
     */
    public static int releaseChunks(ResourceKey<Level> level, boolean forgetPermanent) {
        var chunks = AtlantisChunkStorage.getInstance();
        var released = 0;
        for (var chunk : List.copyOf(chunks.transientChunks())) {
            if (chunk.level().key().equals(level)) {
                chunk.unload();
                released++;
            }
        }
        for (var chunk : List.copyOf(chunks.permanentChunks())) {
            if (!chunk.level().key().equals(level)) {
                continue;
            }
            if (forgetPermanent) {
                chunk.unload();
            } else {
                var serverLevel = chunk.level().get();
                if (serverLevel != null) {
                    serverLevel.setChunkForced(chunk.x(), chunk.z(), false);
                }
            }
            released++;
        }
        return released;
    }

    /**
     * Force-loads the chunk and stores it as a transient chunk, so it unloads when the server starts again.
     *
     * @param chunk the chunk to load
     * @return the same chunk
     */
    public static AtlantisChunk load(AtlantisChunk chunk) {
        return AtlantisChunkLoader.load(chunk, false);
    }

    /**
     * Force-loads the chunk and adds it to {@link AtlantisChunkStorage}.
     *
     * @param permanent loads the chunk again after a restart. Otherwise, the chunk unloads when the server starts
     *     again.
     */
    public static AtlantisChunk load(AtlantisChunk chunk, boolean permanent) {
        chunk.load();
        AtlantisChunkStorage.getInstance().addChunk(chunk, permanent);
        return chunk;
    }

    /**
     * Stops force-loading the chunk and removes it from {@link AtlantisChunkStorage}.
     *
     * @param chunk the chunk to unload
     */
    public static void unload(AtlantisChunk chunk) {
        chunk.unload();
    }
}
