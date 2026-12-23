package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.collection.Pair;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.server.WorldFiles;
import net.minecraft.server.MinecraftServer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stores the recovery positions of players that were removed from an occasion while offline. The positions are saved in
 * {@code world/atlantis/occasions.json}, so that each world has its own, and the players are teleported when they log in.
 * The recovery of a member is in the {@link OccasionMark} of the player data.
 * <p>
 * Each entry has a number, {@value #REMOVED} for every new entry. An entry with {@code 0} or more is from the stop of a
 * server with an earlier build: it counts as a mark without an occasion.
 */
public class OccasionRecovery {

    private static final String FILE_NAME = "occasions.json";
    private static final int REMOVED = -1;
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
     * @param recovery the position to teleport the player to
     */
    protected static void add(PlayerReference reference, LevelPosition recovery) {
        get().recovery.put(reference, Pair.of(REMOVED, recovery));
        write();
    }

    /**
     * Teleports an online player to the recovery position, or to the world spawn if they cannot go there at once: the level
     * is not loaded, or its dimension type was added after the player joined, so that the teleport would reconfigure the
     * player. Thus, nobody stays in the arena, and the recovery ends here.
     * <p>
     * Nothing is stored. If the server crashes before the next save of the player, the player data still has the arena and
     * the mark, so the next login recovers the player again.
     *
     * @param reference the player
     * @param recovery the position to teleport the player to
     */
    protected static void restore(PlayerReference reference, LevelPosition recovery) {
        var reconfigures = OccasionRecovery.needsReconfiguration(reference, recovery);
        if (!reconfigures && recovery.tryTeleport(reference)) {
            return;
        }

        var reason = reconfigures ? "has a dimension type that the client does not have yet" : "is not loaded";
        AtlantisLogger.warn("The recovery level {} of {} {}, the player goes to the world spawn", recovery.levelKey().location(), reference.name(), reason);
        ServerUtils.spawnPoint().teleport(reference);
    }

    /**
     * Checks if a teleport to the recovery position reconfigures the player, because the dimension type of the level was
     * added after the player joined.
     *
     * @param reference the player
     * @param recovery the recovery position
     * @return {@code true} if the client of the online player does not have the dimension type of the loaded level
     */
    private static boolean needsReconfiguration(PlayerReference reference, LevelPosition recovery) {
        var player = reference.entity();
        var level = recovery.level();
        return player != null && level != null && !RuntimeDimensionTypes.knows(player, level.dimensionTypeRegistration());
    }

    /**
     * Removes the entry of the player and saves the file if there was one.
     *
     * @param reference the player
     * @return the number and the recovery position of the entry, or {@code null} when the player has no entry or the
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
