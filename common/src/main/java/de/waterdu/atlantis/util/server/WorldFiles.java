package de.waterdu.atlantis.util.server;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Supplier;

/**
 * Reads and writes JSON files of Atlantis that belong to one world, in {@code world/atlantis/}, with the Gson of the
 * Atlantis configs.
 */
public final class WorldFiles {

    private static final String FOLDER = "atlantis";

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
        return WorldFiles.folder(server.getWorldPath(LevelResource.ROOT));
    }

    /**
     * Gets the folder of the Atlantis files of a world folder.
     *
     * @param worldFolder the folder of the world
     * @return the folder {@code <worldFolder>/atlantis}
     */
    public static Path folder(Path worldFolder) {
        return worldFolder.resolve(FOLDER);
    }

    /**
     * Reads a file of the world.
     *
     * @param server the server
     * @param name the name of the file
     * @param type the class of the content
     * @param fallback gives the content when there is no file or it cannot be read
     * @param <T> the type of the content
     * @return the content
     */
    public static <T> T read(MinecraftServer server, String name, Class<T> type, Supplier<T> fallback) {
        var file = WorldFiles.folder(server).resolve(name);
        if (!Files.exists(file)) {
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
            WorldFiles.write(file, Atlantis.CONFIG.internal().gson().toJson(content));
        } catch (RuntimeException e) {
            AtlantisLogger.error("Failed to write " + file, e);
        }
    }

    /**
     * Writes text to a file through a temporary file in the same folder, and moves it into place. A failure is logged,
     * and leaves no temporary file.
     *
     * @param file the file
     * @param text the text to write
     * @param options how to open the temporary file, none for the default. {@code WRITE} and {@code SYNC} put the text
     *     on the disk before the move, so that a power failure leaves the old or the new file. Each such write waits
     *     for the disk, so use it only for files that are written rarely.
     */
    public static void write(Path file, String text, OpenOption... options) {
        try {
            Files.createDirectories(file.getParent());
            var temporary = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
            try {
                Files.writeString(temporary, text, StandardCharsets.UTF_8, options);

                try {
                    Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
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
