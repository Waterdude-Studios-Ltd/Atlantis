package de.waterdu.atlantis.util.server;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Reads and writes JSON files of Atlantis that belong to one world, in {@code world/atlantis/}, with the Gson of the
 * Atlantis configs.
 */
public final class WorldFiles {

    private static final String FOLDER = "atlantis";
    private static final Set<Path> UNREADABLE = ConcurrentHashMap.newKeySet();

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
     * Reads a file of the world. A file that cannot be read, or that is empty, is renamed with
     * {@link #setAside(Path, Throwable)}, so that a later write does not replace it.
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
     * Renames a file that cannot be read with the suffix {@code .broken-<time>}, so that a person can repair it, and
     * logs the error. If the rename fails, {@link #write(Path, String)} refuses to replace the file until it is read
     * or removed.
     *
     * @param file the file
     * @param error the error of the read
     */
    @ApiStatus.Internal
    public static void setAside(Path file, Throwable error) {
        var broken = file.resolveSibling(file.getFileName() + ".broken-" + System.currentTimeMillis());
        try {
            Files.move(file, broken);
            AtlantisLogger.error("Cannot read " + file + ". It is renamed to " + broken.getFileName() + ", and Atlantis starts without its content.", error);
        } catch (IOException moveError) {
            UNREADABLE.add(WorldFiles.key(file));
            AtlantisLogger.error("Cannot read " + file + ". Atlantis starts without its content, and does not save it until the file is repaired or removed.", error);
            AtlantisLogger.error("Cannot rename " + file, moveError);
        }
    }

    /**
     * Gets the form of a path that is the same for each way to name the file.
     *
     * @param file the file
     * @return the absolute path without redundant parts
     */
    private static Path key(Path file) {
        return file.toAbsolutePath().normalize();
    }

    /**
     * Writes a file of the world to a temporary file and moves it into place. A failure is logged.
     *
     * @param server the server
     * @param name the name of the file
     * @param content the content to write
     * @return {@code false} if the write failed
     */
    public static boolean write(MinecraftServer server, String name, Object content) {
        var file = WorldFiles.folder(server).resolve(name);
        try {
            return WorldFiles.write(file, Atlantis.CONFIG.internal().gson().toJson(content));
        } catch (RuntimeException e) {
            AtlantisLogger.error("Failed to write " + file, e);
            return false;
        }
    }

    /**
     * Writes text to a file through a temporary file in the same folder, and moves it into place. A failure is
     * logged, and leaves no temporary file. A file that could not be read or renamed is not replaced.
     *
     * @param file the file
     * @param text the text to write
     * @param options how to open the temporary file, none for the default. {@code WRITE} and {@code SYNC} put the text
     *     on the disk before the move, so that a power failure leaves the old or the new file. Each such write waits
     *     for the disk, so use it only for files that are written rarely.
     * @return {@code false} if the write failed or the file is not replaced
     */
    public static boolean write(Path file, String text, OpenOption... options) {
        if (UNREADABLE.contains(WorldFiles.key(file)) && Files.exists(file)) {
            AtlantisLogger.warn("Did not save {}, because the file cannot be read. Repair or remove it, then start the server again.", file);
            return false;
        }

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

            return true;
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.error("Failed to write " + file, e);
            return false;
        }
    }

    /**
     * Reads a JSON file. A file that fails to read, or that holds no value, is set aside.
     *
     * @param file the file
     * @param type the class of the content
     * @param <T> the type of the content
     * @return the content, or {@code null} if the file cannot be read
     */
    private static <T> T parse(Path file, Class<T> type) {
        try {
            var content = Atlantis.CONFIG.internal().gson().fromJson(Files.readString(file, StandardCharsets.UTF_8), type);
            if (content == null) {
                throw new IOException("The file is empty");
            }

            UNREADABLE.remove(WorldFiles.key(file));
            return content;
        } catch (IOException | RuntimeException e) {
            WorldFiles.setAside(file, e);
            return null;
        }
    }
}
