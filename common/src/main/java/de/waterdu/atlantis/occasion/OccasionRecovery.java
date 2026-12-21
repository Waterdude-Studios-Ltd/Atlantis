package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.collection.Pair;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.server.WorldFiles;
import net.minecraft.server.MinecraftServer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stores the recovery positions of players that were removed from an occasion while offline, or that an occasion had
 * moved when the server stopped. The positions are saved in {@code world/atlantis/occasions.json}, so that each world has
 * its own, and the players are teleported when they log in.
 */
public class OccasionRecovery {

    private static final String FILE_NAME = "occasions.json";
    private static volatile OccasionRecovery instance = new OccasionRecovery();

    private final Map<PlayerReference, Pair<Integer, LevelPosition>> recovery = new ConcurrentHashMap<>();

    /**
     * Creates an empty recovery store.
     */
    public OccasionRecovery() {
        // noop
    }

    /**
     * @return the recovery store of the world that runs, or an empty store that is not saved when no world runs
     */
    protected static OccasionRecovery get() {
        return instance;
    }

    /**
     * Reads the recovery positions of the world. Atlantis calls this when the server starts.
     *
     * @param server the server that starts
     */
    public static void load(MinecraftServer server) {
        instance = WorldFiles.read(server, FILE_NAME, OccasionRecovery.class, OccasionRecovery::new);
    }

    /**
     * Forgets the recovery positions of the world. Atlantis calls this after the server stopped.
     */
    public static void unload() {
        instance = new OccasionRecovery();
    }

    /**
     * Saves the recovery store to its file.
     */
    protected static void write() {
        var server = ServerUtils.server();
        if (server != null) {
            WorldFiles.write(server, FILE_NAME, instance);
        }
    }

    /**
     * Stores the recovery position of the player and saves the file. It replaces an earlier entry of the player.
     *
     * @param reference the player
     * @param moment the index of the moment that the player was in, or {@code -1}
     * @param recovery the position to teleport the player to
     */
    protected static void add(PlayerReference reference, int moment, LevelPosition recovery) {
        get().recovery.put(reference, Pair.of(moment, recovery));
        write();
    }

    /**
     * Stores the recovery positions of players and saves the file once. It replaces earlier entries of the players.
     *
     * @param recoveries the index of the moment and the position to teleport to, by player
     */
    protected static void addAll(Map<PlayerReference, Pair<Integer, LevelPosition>> recoveries) {
        if (recoveries.isEmpty()) {
            return;
        }

        get().recovery.putAll(recoveries);
        write();
    }

    /**
     * Teleports an online player to the recovery position. If its level is not loaded and it is a persistent runtime
     * level that is created again later, the entry is kept for the next login. Otherwise the player goes to the world
     * spawn, so that no recovery is lost silently.
     *
     * @param reference the player
     * @param moment the index of the moment that the player was in, or {@code -1}
     * @param recovery the position to teleport the player to
     */
    protected static void restore(PlayerReference reference, int moment, LevelPosition recovery) {
        if (recovery.tryTeleport(reference)) {
            return;
        }

        var key = recovery.levelKey();
        if (RuntimeLevels.isStoredPersistent(key)) {
            AtlantisLogger.info("The recovery level {} of {} is not loaded yet, the recovery is kept for the next login", key.location(), reference.name());
            OccasionRecovery.add(reference, moment, recovery);
            return;
        }

        AtlantisLogger.warn("The recovery level {} of {} is not loaded, the player goes to the world spawn", key.location(), reference.name());
        ServerUtils.spawnPoint().teleport(reference);
    }

    /**
     * Removes the entry of the player and saves the file if there was one.
     *
     * @param reference the player
     * @return the moment index and the recovery position, or {@code null} when the player has no entry or the
     *     reference is {@code null}
     */
    protected static Pair<Integer, LevelPosition> pop(PlayerReference reference) {
        if (reference == null) {
            return null;
        }

        var value = get().recovery.remove(reference);
        if (value != null) {
            write();
            return value;
        }

        return null;
    }
}
