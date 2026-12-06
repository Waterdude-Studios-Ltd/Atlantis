package de.waterdu.atlantis.util.server;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Supplier;

/**
 * Reads and writes JSON files of Atlantis that belong to one world, in {@code world/atlantis/}, with the Gson of the
 * Atlantis configs. Files that older versions kept in the config folder, which every world shared, are moved to the
 * first world that starts.
 */
public final class WorldFiles {

    private static final String FOLDER = "atlantis";
    private static final String MIGRATED_SUFFIX = ".migrated";

    private WorldFiles() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the folder of the Atlantis files of the world.
     *
     * @param server the server
     * @return the folder {@code world/atlantis}
     */
    public static Path folder(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve(FOLDER);
    }

    /**
     * Reads a file of the world. If the world has no such file but the config folder has one from an older version,
     * the old file is read, written to the world, and renamed with the suffix {@code .migrated}.
     *
     * @param server the server
     * @param name the name of the file, which is also its name in the config folder of older versions
     * @param type the class of the content
     * @param fallback gives the content when there is no file or it cannot be read
     * @param <T> the type of the content
     * @return the content
     */
    public static <T> T read(MinecraftServer server, String name, Class<T> type, Supplier<T> fallback) {
        var file = WorldFiles.folder(server).resolve(name);
        if (!Files.exists(file)) {
            var legacy = Mods.modLoader().configDir().resolve(Atlantis.ID).resolve(name);
            if (Files.isRegularFile(legacy)) {
                var migrated = WorldFiles.parse(legacy, type);
                if (migrated != null) {
                    WorldFiles.write(server, name, migrated);

                    try {
                        Files.move(legacy, legacy.resolveSibling(name + MIGRATED_SUFFIX), StandardCopyOption.REPLACE_EXISTING);
                        AtlantisLogger.info("Moved {} from the config folder to {}", name, file);
                    } catch (IOException e) {
                        AtlantisLogger.error("Failed to rename the old " + legacy, e);
                    }

                    return migrated;
                }
            }
            return fallback.get();
        }

        var content = WorldFiles.parse(file, type);
        return content != null ? content : fallback.get();
    }

    /**
     * Writes a file of the world to a temporary file and moves it into place. A failure is logged.
     *
     * @param server the server
     * @param name the name of the file
     * @param content the content to write
     */
    public static void write(MinecraftServer server, String name, Object content) {
        var file = WorldFiles.folder(server).resolve(name);
        try {
            Files.createDirectories(file.getParent());
            var temporary = Files.createTempFile(file.getParent(), name, ".tmp");
            Files.writeString(temporary, Atlantis.CONFIG.internal().gson().toJson(content), StandardCharsets.UTF_8);

            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.error("Failed to write " + file, e);
        }
    }

    /**
     * Reads a JSON file. A failure is logged.
     *
     * @param file the file
     * @param type the class of the content
     * @param <T> the type of the content
     * @return the content, or {@code null} if the file cannot be read
     */
    private static <T> T parse(Path file, Class<T> type) {
        try {
            return Atlantis.CONFIG.internal().gson().fromJson(Files.readString(file, StandardCharsets.UTF_8), type);
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.error("Failed to read " + file, e);
            return null;
        }
    }
}
