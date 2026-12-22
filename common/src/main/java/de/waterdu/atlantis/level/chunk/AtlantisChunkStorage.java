package de.waterdu.atlantis.level.chunk;

import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.server.WorldFiles;
import net.minecraft.server.MinecraftServer;

import java.util.HashSet;
import java.util.Set;

/**
 * Stores the permanent and transient chunks of Atlantis in {@code world/atlantis/chunks.json}, so that each world has
 * its own. A {@code chunks.json} of an older version in the config folder moves to the first world that starts.
 */
public final class AtlantisChunkStorage {

    private static final String FILE_NAME = "chunks.json";
    private static volatile AtlantisChunkStorage instance = new AtlantisChunkStorage();

    private Set<AtlantisChunk> permanentChunks = new HashSet<>();
    private Set<AtlantisChunk> transientChunks = new HashSet<>();
    private boolean vanillaForcingCleared;

    /**
     * @return the permanent chunks
     */
    public Set<AtlantisChunk> permanentChunks() {
        return this.permanentChunks;
    }

    /**
     * Sets the permanent chunks and saves the file.
     *
     * @param permanentChunks the new permanent chunks
     */
    public void setPermanentChunks(Set<AtlantisChunk> permanentChunks) {
        this.permanentChunks = permanentChunks;
        this.save();
    }

    /**
     * @return the transient chunks
     */
    public Set<AtlantisChunk> transientChunks() {
        return this.transientChunks;
    }

    /**
     * Sets the transient chunks and saves the file.
     *
     * @param transientChunks the new transient chunks
     */
    public void setTransientChunks(Set<AtlantisChunk> transientChunks) {
        this.transientChunks = transientChunks;
        this.save();
    }

    /**
     * Adds a chunk to the permanent or transient chunks and saves the file. A chunk is in one of the two only: a
     * permanent load of a transient chunk makes it permanent, and a transient load of a permanent chunk keeps it
     * permanent.
     *
     * @param chunk the chunk to add
     * @param permanent {@code true} to add the chunk to the permanent chunks, {@code false} for the transient chunks
     */
    public void addChunk(AtlantisChunk chunk, boolean permanent) {
        if (permanent) {
            this.transientChunks.remove(chunk);
            this.permanentChunks.add(chunk);
        } else if (!this.permanentChunks.contains(chunk)) {
            this.transientChunks.add(chunk);
        }

        this.save();
    }

    /**
     * @return the chunks of the world that runs, or an empty store that is not saved when no world runs
     */
    public static AtlantisChunkStorage getInstance() {
        return instance;
    }

    /**
     * Reads the chunks of the world. A chunk that an older version stored as permanent and as transient stays
     * permanent. Atlantis calls this when the server starts.
     *
     * @param server the server that starts
     */
    public static void load(MinecraftServer server) {
        var loaded = WorldFiles.read(server, FILE_NAME, AtlantisChunkStorage.class, AtlantisChunkStorage::new);
        if (loaded.permanentChunks == null) {
            loaded.permanentChunks = new HashSet<>();
        }

        if (loaded.transientChunks == null) {
            loaded.transientChunks = new HashSet<>();
        }

        loaded.transientChunks.removeAll(loaded.permanentChunks);
        instance = loaded;
    }

    /**
     * Forgets the chunks of the world. Atlantis calls this after the server stopped.
     */
    public static void unload() {
        instance = new AtlantisChunkStorage();
    }

    /**
     * Writes the chunks to the file of the world. Does nothing when no server runs.
     */
    public void save() {
        var server = ServerUtils.server();
        if (server != null && this == instance) {
            WorldFiles.write(server, FILE_NAME, this);
        }
    }

    /**
     * Checks if the chunks were forced with the vanilla flag by an older version, which must be cleared once.
     *
     * @return {@code true} if the vanilla flags of the stored chunks were cleared
     */
    boolean vanillaForcingCleared() {
        return this.vanillaForcingCleared;
    }

    /**
     * Records that the vanilla flags of the stored chunks were cleared.
     */
    void markVanillaForcingCleared() {
        this.vanillaForcingCleared = true;
    }
}
