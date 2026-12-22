package de.waterdu.atlantis.level.schematic;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * Loads schematics, places them by id and keeps the history of placements.
 */
public final class Schematics {

    private static final Map<String, Schematic> LOADED_SCHEMATICS = new ConcurrentHashMap<>();
    private static final Deque<SchematicHistory> SCHEMATIC_HISTORY = new ConcurrentLinkedDeque<>();

    private Schematics() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Starts {@link #reload()} and returns at once.
     */
    public static void loadAll() {
        Schematics.reload();
    }

    /**
     * Reads every {@code .schem} and {@code .schematic} file in the {@code atlantis/schematics} directory of the config
     * directory on the Atlantis thread pool. When all are read, the loaded schematics are replaced by them, so a
     * deleted file is no longer placeable. A file that cannot be read is logged with its name and skipped.
     *
     * @return a future of the number of schematics that loaded and that failed
     */
    public static CompletableFuture<LoadResult> reload() {
        var dir = Mods.modLoader().configDir().resolve(Atlantis.ID).resolve("schematics").toFile();
        if (dir.mkdirs()) {
            AtlantisLogger.info("Created schematics directory at {}", dir.getPath());
        }

        var listed = dir.listFiles(file -> file.isFile() && Schematics.schematicName(file) != null);
        var files = listed == null ? new File[0] : listed;
        AtlantisLogger.info("Attempting to load {} schematic{}", files.length, files.length == 1 ? "" : "s");
        return CompletableFuture.supplyAsync(() -> {
            var loaded = new HashMap<String, Schematic>();
            var failed = 0;
            for (var file : files) {
                var schematic = Schematics.read(file);
                if (schematic == null) {
                    failed++;
                } else {
                    loaded.put(schematic.name(), schematic);
                }
            }

            LOADED_SCHEMATICS.putAll(loaded);
            LOADED_SCHEMATICS.keySet().retainAll(loaded.keySet());
            return new LoadResult(loaded.size(), failed);
        }, Atlantis.THREAD_POOL.getPool());
    }

    /**
     * Loads a compressed NBT schematic on the Atlantis thread pool, so it is not available when this returns.
     * The schematic id is the file name without its extension.
     *
     * @param file the schematic file
     */
    public static void load(File file) {
        Atlantis.THREAD_POOL.submit(() -> {
            var schematic = Schematics.read(file);
            if (schematic != null) {
                LOADED_SCHEMATICS.put(schematic.name(), schematic);
            }
        });
    }

    /**
     * Reads and checks a schematic file. A failure is logged with the name of the file.
     *
     * @param file the schematic file
     * @return the schematic, or {@code null} if the file is not a schematic or cannot be read
     */
    private static @Nullable Schematic read(File file) {
        var name = Schematics.schematicName(file);
        if (name == null) {
            AtlantisLogger.warn("Skipped {}, schematics must end in .schem or .schematic", file.getName());
            return null;
        }

        try {
            var schematic = Schematic.read(name, NbtIo.readCompressed(file.toPath(), NbtAccounter.unlimitedHeap()));
            AtlantisLogger.info("Loaded schematic from file {}", file.getName());
            return schematic;
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.error("Failed to load schematic from file {}: {}", file.getName(), e.toString());
            return null;
        }
    }

    /**
     * Gets the id of a schematic file, which is its name without the extension.
     *
     * @param file the file
     * @return the id, or {@code null} if the file does not end in {@code .schem} or {@code .schematic}
     */
    private static @Nullable String schematicName(File file) {
        var name = file.getName();
        var lower = name.toLowerCase(Locale.ROOT);
        for (var extension : List.of(".schematic", ".schem")) {
            if (lower.endsWith(extension) && name.length() > extension.length()) {
                return name.substring(0, name.length() - extension.length());
            }
        }
        return null;
    }

    /**
     * Holds the result of {@link #reload()}.
     *
     * @param loaded the number of schematics that loaded
     * @param failed the number of files that could not be read
     */
    public record LoadResult(int loaded, int failed) {}

    /**
     * @return the ids of the loaded schematics
     */
    public static Set<String> ids() {
        return LOADED_SCHEMATICS.keySet();
    }

    /**
     * @return null when no schematic with this id is loaded
     */
    public static Schematic get(String id) {
        return LOADED_SCHEMATICS.get(id);
    }

    /**
     * {@link #place(String, ServerLevel, BlockPos)} at the block that contains the coordinates. Each coordinate is
     * rounded down, so {@code -0.5} is in block {@code -1}.
     *
     * @param id the id of the schematic
     * @param world the level to place the schematic in
     * @param x the x coordinate of the lowest corner
     * @param y the y coordinate of the lowest corner
     * @param z the z coordinate of the lowest corner
     * @return {@code false} when no schematic with this id is loaded
     */
    public static boolean place(String id, ServerLevel world, double x, double y, double z) {
        return Schematics.place(id, world, BlockPos.containing(x, y, z));
    }

    /**
     * {@link #place(String, ServerLevel, BlockPos, int, boolean)} at the block that contains the coordinates. Each
     * coordinate is rounded down, so {@code -0.5} is in block {@code -1}.
     *
     * @param id the id of the schematic
     * @param world the level to place the schematic in
     * @param x the x coordinate of the lowest corner
     * @param y the y coordinate of the lowest corner
     * @param z the z coordinate of the lowest corner
     * @param passes the number of times to place all blocks
     * @param ignoreAir does not place the air blocks of the schematic
     * @return {@code false} when no schematic with this id is loaded
     */
    public static boolean place(String id, ServerLevel world, double x, double y, double z, int passes, boolean ignoreAir) {
        return Schematics.place(id, world, BlockPos.containing(x, y, z), passes, ignoreAir);
    }

    /**
     * {@link #place(String, ServerLevel, BlockPos, int, boolean)} with one pass that skips air.
     *
     * @param id the id of the schematic
     * @param world the level to place the schematic in
     * @param pos the lowest corner of the schematic
     * @return {@code false} when no schematic with this id is loaded
     */
    public static boolean place(String id, ServerLevel world, BlockPos pos) {
        return Schematics.place(id, world, pos, 1, true);
    }

    /**
     * {@link Schematic#place(ServerLevel, BlockPos, int, boolean)} for the schematic with this id.
     *
     * @return {@code false} when no schematic with this id is loaded
     */
    public static boolean place(String id, ServerLevel world, BlockPos pos, int passes, boolean ignoreAir) {
        var schematic = Schematics.get(id);
        if (schematic == null) {
            return false;
        }

        schematic.place(world, pos, passes, ignoreAir);
        return true;
    }

    /**
     * Adds the history as the newest entry. Removes the oldest entries when there are more than the configured history depth.
     */
    public static void offerHistory(SchematicHistory history) {
        SCHEMATIC_HISTORY.offer(history);

        while (SCHEMATIC_HISTORY.size() > Settings.get().getSchematicHistoryDepth()) {
            SCHEMATIC_HISTORY.pop();
        }
    }

    /**
     * Removes the histories of placements in a level, so that a removed level is not kept in memory.
     *
     * @param level the key of the level
     * @return the number of removed histories
     */
    public static int forgetHistory(ResourceKey<Level> level) {
        var removed = 0;
        for (var history : SCHEMATIC_HISTORY) {
            if (history.level().dimension().equals(level) && SCHEMATIC_HISTORY.remove(history)) {
                removed++;
            }
        }
        return removed;
    }

    /**
     * Removes the newest history from the list. A history whose level is no longer a level of the running server is
     * dropped, because the server waits forever for the chunks of a closed level.
     *
     * @return the newest history of a level of the running server, or {@code null} when there is none
     */
    public static @Nullable SchematicHistory pollHistory() {
        var server = ServerUtils.server();
        SchematicHistory history;
        while ((history = SCHEMATIC_HISTORY.pollLast()) != null) {
            if (server != null && server.getLevel(history.level().dimension()) == history.level()) {
                return history;
            }
        }
        return null;
    }

    /**
     * Forgets every history, so that the levels of a stopped server are not kept in memory. Atlantis calls this after
     * the server stopped.
     */
    @ApiStatus.Internal
    public static void onServerStopped() {
        SCHEMATIC_HISTORY.clear();
    }
}
