package de.waterdu.atlantis.level.runtime.file;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.level.runtime.RuntimeLevelException;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Knows which files in the folder of a level belong to that level. The folder of a level can hold the folders of other
 * levels, because the folder of {@code test:a/b} is inside the folder of {@code test:a}. Thus, no folder of a level is
 * moved or deleted as a whole. Only these files belong to a level:
 * <ul>
 *     <li>the region files directly in {@code region}, {@code entities} and {@code poi};</li>
 *     <li>the files in {@code data}, without a folder that holds another level;</li>
 *     <li>{@code uid.dat} of a hybrid server, and the manifest of {@link LevelCopier}.</li>
 * </ul>
 * Every other file stays where it is. Symbolic links are never followed below the folder of the level.
 */
@ApiStatus.Internal
public final class LevelFiles {

    private static final List<String> CHUNK_FOLDERS = List.of("region", "entities", "poi");
    private static final String DATA = "data";
    private static final Set<String> LEVEL_FOLDERS = Set.of("region", "entities", "poi", DATA);
    private static final List<String> LEVEL_FILES = List.of("uid.dat", LevelCopier.MANIFEST);
    private static final Pattern CHUNK_FILE = Pattern.compile("r\\.-?\\d+\\.-?\\d+\\.mca|c\\.-?\\d+\\.-?\\d+\\.mcc");
    private static final Pattern TRASHED = Pattern.compile(".+-\\d{8}-\\d{6}(-[0-9a-f]{8})?");
    private static final Pattern OLD_STAGING = Pattern.compile(".+\\.staging-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final int OLD_STAGING_DEPTH = 4;
    private static final int NAMED_FILES = 5;
    private static final ReentrantLock TRASH_LOCK = new ReentrantLock();

    private LevelFiles() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * What a purge of the trash did.
     *
     * @param deleted the number of folders of removed levels that were deleted
     * @param kept the files and folders that stay in the trash
     */
    public record Purged(int deleted, List<Path> kept) {}

    /**
     * Lists the files that belong to a level. An entry is a file, a symbolic link, or a whole folder in {@code data}.
     *
     * @param level the folder of the level
     * @return the paths of the entries, relative to the folder, with {@code /} between their parts
     * @throws IOException if a folder cannot be listed
     */
    static List<String> entries(Path level) throws IOException {
        var entries = new ArrayList<String>();
        for (var name : CHUNK_FOLDERS) {
            LevelFiles.addEntries(entries, level, name, file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && CHUNK_FILE.matcher(LevelFiles.name(file)).matches());
        }

        LevelFiles.addEntries(entries, level, DATA, LevelFiles::isOwnData);

        for (var name : LEVEL_FILES) {
            if (Files.isRegularFile(level.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
                entries.add(name);
            }
        }

        return entries;
    }

    /**
     * Adds the entries of one folder of a level. A symbolic link in place of the folder is an entry itself.
     *
     * @param entries receives the entries
     * @param level the folder of the level
     * @param name the name of the folder in the folder of the level
     * @param own tells if a path in the folder belongs to the level
     * @throws IOException if the folder cannot be listed
     */
    private static void addEntries(List<String> entries, Path level, String name, Predicate<Path> own) throws IOException {
        var folder = level.resolve(name);
        if (Files.isSymbolicLink(folder)) {
            entries.add(name);
            return;
        }

        for (var path : LevelFiles.list(folder)) {
            if (own.test(path)) {
                entries.add(name + "/" + LevelFiles.name(path));
            }
        }
    }

    /**
     * Checks if a path in the {@code data} folder of a level belongs to the level. The names that a level uses in its
     * own folder do not, because {@code data} can be the folder of another level.
     *
     * @param path the path in the {@code data} folder
     * @return {@code true} if the path belongs to the level
     */
    private static boolean isOwnData(Path path) {
        var name = LevelFiles.name(path);
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            return !LEVEL_FILES.contains(name);
        }
        return !LEVEL_FOLDERS.contains(name) && !LevelFiles.holdsLevel(path);
    }

    /**
     * Checks if a path in a dimension folder, such as the name of an entry of an archive, belongs to the level of that
     * folder.
     *
     * @param relative the path, relative to the dimension folder, with {@code /} between its parts
     * @return {@code true} if the path belongs to the level
     */
    static boolean isOwn(String relative) {
        var parts = relative.split("/");
        if (parts.length == 1) {
            return LEVEL_FOLDERS.contains(relative) || LEVEL_FILES.contains(relative);
        }

        if (CHUNK_FOLDERS.contains(parts[0])) {
            return parts.length == 2 && CHUNK_FILE.matcher(parts[1]).matches();
        }

        return parts[0].equals(DATA) && List.of(parts).subList(1, parts.length).stream().noneMatch(LEVEL_FOLDERS::contains) && !LEVEL_FILES.contains(parts[1]);
    }

    /**
     * Checks if a folder is the folder of a level, or holds one at any depth. A loaded level always has its
     * {@code data} folder, so a level without chunks is found too. A folder that cannot be read counts as one, so that
     * it is kept.
     *
     * @param folder the folder
     * @return {@code true} if the folder can hold a level
     */
    private static boolean holdsLevel(Path folder) {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }

        try (var walk = Files.walk(folder)) {
            return walk.anyMatch(path -> !path.equals(folder) && LEVEL_FOLDERS.contains(LevelFiles.name(path)));
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.error("Cannot read " + folder + ". It is kept.", e);
            return true;
        }
    }

    /**
     * Checks if a folder has any file.
     *
     * @param folder the folder
     * @return {@code true} if the folder has a file at any depth, or cannot be read
     */
    private static boolean hasFiles(Path folder) {
        try (var walk = Files.walk(folder)) {
            return walk.anyMatch(path -> !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS));
        } catch (IOException | RuntimeException e) {
            return true;
        }
    }

    /**
     * Checks if a new level can use a folder: it does not exist, or holds only the folders of other levels and empty
     * folders.
     *
     * @param level the folder of the new level
     * @return {@code true} if the folder has no data of its own and no unknown file
     * @throws IOException if the folder cannot be listed
     */
    static boolean isUnused(Path level) throws IOException {
        return LevelFiles.blockers(level).isEmpty();
    }

    /**
     * Lists what keeps a new level from using a folder: the files of a level with the same key, and unknown files.
     *
     * @param level the folder of the new level
     * @return the relative paths, empty if the folder does not exist
     * @throws IOException if the folder cannot be listed
     */
    public static List<String> blockers(Path level) throws IOException {
        if (!Files.exists(level)) {
            return List.of();
        }

        if (!Files.isDirectory(level)) {
            return List.of(LevelFiles.name(level));
        }

        return LevelFiles.content(level).stream().filter(entry -> !LevelFiles.isOfOtherLevel(level, entry)).toList();
    }

    /**
     * Lists the content of the folder of a level: its files and folders, and in place of the folders that each level
     * has, what is in them.
     *
     * @param level the folder of the level
     * @return the relative paths, with {@code /} between their parts
     * @throws IOException if a folder cannot be listed
     */
    private static List<String> content(Path level) throws IOException {
        var content = new ArrayList<String>();
        for (var path : LevelFiles.list(level)) {
            var name = LevelFiles.name(path);
            if (LEVEL_FOLDERS.contains(name) && !Files.isSymbolicLink(path) && Files.isDirectory(path)) {
                LevelFiles.list(path).forEach(child -> content.add(name + "/" + LevelFiles.name(child)));
            } else {
                content.add(name);
            }
        }
        return content;
    }

    /**
     * Checks if an entry of {@link #content(Path)} belongs to another level, or is a folder without files.
     *
     * @param level the folder of the level
     * @param entry the relative path of the entry
     * @return {@code true} if the entry has nothing of the level and no unknown file
     */
    private static boolean isOfOtherLevel(Path level, String entry) {
        var path = LevelFiles.resolve(level, entry);
        var inLevelFolder = entry.contains("/");
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            return inLevelFolder && LEVEL_FILES.contains(LevelFiles.name(path));
        }
        return (inLevelFolder && LEVEL_FOLDERS.contains(LevelFiles.name(path))) || LevelFiles.holdsLevel(path) || !LevelFiles.hasFiles(path);
    }

    /**
     * Names a list of files for a message: the first {@value #NAMED_FILES}, and the number of the others.
     *
     * @param files the names or paths of the files
     * @return the text, such as {@code notes.txt, b and 3 more}
     */
    public static String describe(List<?> files) {
        var named = files.stream().limit(NAMED_FILES).map(String::valueOf).collect(Collectors.joining(", "));
        return files.size() <= NAMED_FILES ? named : named + " and " + (files.size() - NAMED_FILES) + " more";
    }

    /**
     * Moves the files of a level to a folder in the trash. If a file cannot be moved, the files that were moved go
     * back, so that the level stays whole. A move that stops half way, for example at a crash, loses nothing: each file
     * is still in at least one of the two folders.
     *
     * @param level the folder of the level
     * @param target the folder in the trash, which must not have one of the files
     * @return the relative paths of what stays in the folder of the level, because it belongs to other levels or is not
     *     known
     * @throws IOException if a file cannot be moved. The message names the files that could not go back.
     */
    public static List<String> trash(Path level, Path target) throws IOException {
        TRASH_LOCK.lock();
        try {
            return LevelFiles.trashLocked(level, target);
        } finally {
            TRASH_LOCK.unlock();
        }
    }

    /**
     * Moves the files of a level to the trash, as {@link #trash(Path, Path)} does, while no purge runs.
     *
     * @param level the folder of the level
     * @param target the folder in the trash
     * @return the relative paths of what stays in the folder of the level
     * @throws IOException if a file cannot be moved
     */
    private static List<String> trashLocked(Path level, Path target) throws IOException {
        var moved = new ArrayList<String>();
        try {
            Files.createDirectories(target);

            for (var entry : LevelFiles.entries(level)) {
                LevelFiles.move(level.resolve(entry), LevelFiles.resolve(target, entry));
                moved.add(entry);
            }
        } catch (IOException | RuntimeException e) {
            var stranded = LevelFiles.moveBack(level, target, moved);
            LevelFiles.deleteEmptyFolders(target);
            throw new IOException(stranded.isEmpty() ? "No file was moved" : "These files stay in " + target + ": " + stranded, e);
        }

        LevelFiles.deleteEmptyFolders(level);
        return LevelFiles.logKept(level);
    }

    /**
     * Moves files back to the folder of a level after a move that failed. A failure is logged.
     *
     * @param level the folder of the level
     * @param target the folder that has the files
     * @param moved the relative paths of the files that were moved, in the order of the moves
     * @return the relative paths of the files that could not go back
     */
    private static List<String> moveBack(Path level, Path target, List<String> moved) {
        var stranded = new ArrayList<String>();
        for (var entry : moved.reversed()) {
            try {
                LevelFiles.move(LevelFiles.resolve(target, entry), level.resolve(entry));
            } catch (IOException | RuntimeException e) {
                AtlantisLogger.error("Cannot move " + entry + " back to " + level, e);
                stranded.add(entry);
            }
        }
        return stranded;
    }

    /**
     * Deletes the files of a level, and its folder if nothing else is in it. A failure is logged.
     *
     * @param level the folder of the level
     */
    public static void delete(Path level) {
        if (!Files.isDirectory(level)) {
            return;
        }

        try {
            for (var entry : LevelFiles.entries(level)) {
                RuntimeLevels.deleteRecursively(level.resolve(entry));
            }
        } catch (IOException e) {
            AtlantisLogger.error("Cannot delete the files of the level in " + level, e);
        }

        LevelFiles.deleteEmptyFolders(level);
        LevelFiles.logKept(level);
    }

    /**
     * Moves a complete copy from its staging folder to the folder of its level. The folder can hold other levels, which
     * stay as they are. A folder without files that is in the way of a folder of the copy is deleted. If the copy stops half
     * way, the files in the folder make a new creation of the level fail with
     * {@link RuntimeLevelException.Reason#FOLDER_IN_USE}, so a part of a copy is never used as a level.
     *
     * @param staging the staging folder
     * @param target the folder of the level, for which {@link #isUnused(Path)} is {@code true}
     * @throws IOException if a file cannot be moved
     */
    public static void place(Path staging, Path target) throws IOException {
        Files.createDirectories(target.getParent());

        if (!LEVEL_FOLDERS.contains(LevelFiles.name(target)) && Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) && LevelFiles.list(target).isEmpty()) {
            Files.delete(target);
        }

        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            LevelFiles.move(staging, target);
            return;
        }

        for (var entry : LevelFiles.entries(staging)) {
            var to = LevelFiles.resolve(target, entry);
            if (Files.isDirectory(to, LinkOption.NOFOLLOW_LINKS) && !LevelFiles.holdsLevel(to) && !LevelFiles.hasFiles(to)) {
                RuntimeLevels.deleteRecursively(to);
            }

            LevelFiles.move(staging.resolve(entry), to);
        }

        RuntimeLevels.deleteRecursively(staging);
    }

    /**
     * Empties the trash. It deletes the folders that {@link #trash} made and the folders that became empty. An older
     * version moved the levels below the key of a removed level to the trash with it; those levels stay, and so does a
     * folder that Atlantis did not make. Each one is logged. A purge and a move to the trash never run at the same
     * time. A purge only works on files, so a move that waits for it cannot wait forever.
     *
     * @param trash the trash folder
     * @param goOn tells before each folder of a removed level if the purge goes on, so that a server that stops waits
     *     for one folder at most
     * @return what was deleted and what stays
     */
    public static Purged purge(Path trash, BooleanSupplier goOn) {
        var kept = new ArrayList<Path>();
        var deleted = 0;
        TRASH_LOCK.lock();
        try {
            if (Files.isDirectory(trash)) {
                for (var namespace : LevelFiles.list(trash)) {
                    deleted += LevelFiles.purgeFolder(namespace, goOn, kept);
                }

                LevelFiles.deleteIfEmpty(trash);
            }
        } catch (IOException e) {
            AtlantisLogger.error("Cannot list " + trash, e);
        } finally {
            TRASH_LOCK.unlock();
        }
        return new Purged(deleted, List.copyOf(kept));
    }

    /**
     * Purges a folder in the trash that is not the folder of a removed level itself: a namespace, or a part of the path
     * of a level key.
     *
     * @param folder the folder
     * @param goOn tells if the purge goes on
     * @param kept receives the files and folders that stay
     * @return the number of folders of removed levels that were deleted
     * @throws IOException if a folder cannot be listed
     */
    private static int purgeFolder(Path folder, BooleanSupplier goOn, List<Path> kept) throws IOException {
        var count = 0;
        for (var path : LevelFiles.list(folder)) {
            if (LevelFiles.isTrashed(path)) {
                if (!goOn.getAsBoolean()) {
                    return count;
                }

                count += LevelFiles.purgeLevel(path, kept) ? 1 : 0;
            } else if (LevelFiles.holdsTrashed(path)) {
                count += LevelFiles.purgeFolder(path, goOn, kept);
            } else {
                AtlantisLogger.warn("{} in the trash was not made by Atlantis, so it is kept", path);
                kept.add(path);
            }
        }

        LevelFiles.deleteIfEmpty(folder);
        return count;
    }

    /**
     * Checks if a path in the trash is the folder of a removed level.
     *
     * @param path the path
     * @return {@code true} if the path is a folder with a name that Atlantis gives
     */
    private static boolean isTrashed(Path path) {
        return Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && TRASHED.matcher(LevelFiles.name(path)).matches();
    }

    /**
     * Checks if a path in the trash is a part of the path of a level key: a folder with the folder of a removed level
     * at any depth, or an empty folder.
     *
     * @param path the path
     * @return {@code true} if the purge must look into the folder
     * @throws IOException if the folder cannot be read
     */
    private static boolean holdsTrashed(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }

        if (LevelFiles.list(path).isEmpty()) {
            return true;
        }

        try (var walk = Files.walk(path)) {
            return walk.anyMatch(LevelFiles::isTrashed);
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    /**
     * Deletes the folder of a removed level in the trash, except the folders of other levels in it.
     *
     * @param level the folder in the trash
     * @param kept receives the folders that stay
     * @return {@code true} if the folder is gone
     * @throws IOException if a folder cannot be listed
     */
    private static boolean purgeLevel(Path level, List<Path> kept) throws IOException {
        for (var entry : LevelFiles.entries(level)) {
            RuntimeLevels.deleteRecursively(level.resolve(entry));
        }

        for (var path : LevelFiles.list(level)) {
            if (LevelFiles.holdsLevel(path) && LevelFiles.hasFiles(path)) {
                AtlantisLogger.warn("{} in the trash holds the files of another level, so it is kept. Move it back to the dimensions folder while the server is stopped, or delete it yourself.", path);
                kept.add(path);
            } else {
                RuntimeLevels.deleteRecursively(path);
            }
        }

        LevelFiles.deleteIfEmpty(level);
        return !Files.exists(level, LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Deletes the staging folders that older versions made next to the folders of levels, named
     * {@code <path>.staging-<uuid>}, and that a crash left behind. A folder of a namespace, a folder of a known level
     * and the levels in a staging folder stay.
     *
     * @param dimensions the dimensions folder of the world
     * @param known tells if a level with a key is loaded, stored, configured or removed with its files kept
     */
    public static void deleteOldStaging(Path dimensions, Predicate<ResourceLocation> known) {
        if (!Files.isDirectory(dimensions)) {
            return;
        }

        try {
            for (var namespace : LevelFiles.list(dimensions)) {
                List<Path> folders;
                try (var paths = Files.walk(namespace, OLD_STAGING_DEPTH)) {
                    folders = paths.filter(path -> !path.equals(namespace) && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && OLD_STAGING.matcher(LevelFiles.name(path)).matches()).toList();
                }

                for (var folder : folders) {
                    var location = ResourceLocation.tryBuild(LevelFiles.name(namespace), namespace.relativize(folder).toString().replace('\\', '/'));
                    if (location != null && !known.test(location)) {
                        AtlantisLogger.info("Deleting the staging folder {} that an interrupted copy left behind", folder);
                        LevelFiles.delete(folder);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.error("Cannot look for old staging folders in " + dimensions, e);
        }
    }

    /**
     * Moves a file or a folder to a path that must not exist. If the target is on another disk, the files are copied
     * first and the source is deleted after that, so that a move that stops half way keeps the source.
     *
     * @param from the file or folder
     * @param to the new path
     * @throws IOException if the path exists or the files cannot be moved
     */
    private static void move(Path from, Path to) throws IOException {
        if (Files.exists(to, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(to.toString());
        }

        Files.createDirectories(to.getParent());

        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            LevelFiles.moveToOtherDisk(from, to);
        }
    }

    /**
     * Copies a file or a folder to another disk, then deletes the source. A copy that fails is deleted.
     *
     * @param from the file or folder
     * @param to the new path, which does not exist
     * @throws IOException if a file cannot be copied
     */
    private static void moveToOtherDisk(Path from, Path to) throws IOException {
        try (var walk = Files.walk(from)) {
            for (var path : walk.toList()) {
                var target = path.equals(from) ? to : LevelFiles.resolve(to, from.relativize(path).toString().replace('\\', '/'));
                Files.copy(path, target, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
            }
        } catch (IOException | RuntimeException e) {
            RuntimeLevels.deleteRecursively(to);
            throw e;
        }

        RuntimeLevels.deleteRecursively(from);
    }

    /**
     * Deletes the folders of a level that are empty, then the folder of the level if it is empty. A folder with a name
     * that each level uses in its own folder stays, because it can be the folder of the level above the key: the folder
     * of {@code test:a/data} is also the {@code data} folder of {@code test:a}, which the game makes only when it loads
     * that level.
     *
     * @param level the folder of the level
     */
    private static void deleteEmptyFolders(Path level) {
        LEVEL_FOLDERS.forEach(name -> LevelFiles.deleteIfEmpty(level.resolve(name)));

        if (!LEVEL_FOLDERS.contains(LevelFiles.name(level))) {
            LevelFiles.deleteIfEmpty(level);
        }
    }

    /**
     * Deletes a folder if it is empty. A symbolic link, and a folder that has an entry or cannot be deleted, stay.
     *
     * @param folder the folder
     */
    private static void deleteIfEmpty(Path folder) {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }

        try {
            if (LevelFiles.list(folder).isEmpty()) {
                Files.delete(folder);
            }
        } catch (IOException e) {
            AtlantisLogger.warn("Cannot delete the empty folder {}: {}", folder, e.toString());
        }
    }

    /**
     * Logs what stays in the folder of a level whose files were moved or deleted.
     *
     * @param level the folder of the level
     * @return the relative paths of what stays
     */
    private static List<String> logKept(Path level) {
        try {
            var kept = LevelFiles.content(level);
            if (!kept.isEmpty()) {
                AtlantisLogger.info("Kept in {}, because it belongs to other levels or is not known to Atlantis: {}", level, LevelFiles.describe(kept));
            }
            return kept;
        } catch (IOException e) {
            AtlantisLogger.warn("Cannot list {}: {}", level, e.toString());
            return List.of();
        }
    }

    /**
     * Logs what a copy of a level leaves out, because it belongs to other levels or is not known.
     *
     * @param source the folder or archive that is copied
     * @param leftOut the relative paths of what is left out
     */
    static void logLeftOut(Path source, List<String> leftOut) {
        if (!leftOut.isEmpty()) {
            AtlantisLogger.info("The copy of {} leaves this out, because it belongs to other levels or is not known to Atlantis: {}", source, LevelFiles.describe(leftOut));
        }
    }

    /**
     * Lists what a copy of the folder of a level leaves out in the folders that it copies.
     *
     * @param level the folder of the level
     * @param includeData {@code true} if the copy takes the {@code data} folder
     * @return the relative paths
     * @throws IOException if a folder cannot be listed
     */
    static List<String> leftOut(Path level, boolean includeData) throws IOException {
        var own = Set.copyOf(LevelFiles.entries(level));
        return LevelFiles.content(level).stream()
                .filter(entry -> entry.contains("/") && !own.contains(entry) && (includeData || !entry.startsWith(DATA + "/")))
                .toList();
    }

    /**
     * Lists the entries of a folder in the order of their names.
     *
     * @param folder the folder
     * @return the entries, or an empty list if the path is not a folder
     * @throws IOException if the folder cannot be listed
     */
    private static List<Path> list(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }

        try (var entries = Files.list(folder)) {
            return entries.sorted(Comparator.comparing(LevelFiles::name)).toList();
        }
    }

    /**
     * Resolves a relative path in a folder that can be on another file system.
     *
     * @param folder the folder
     * @param relative the relative path, with {@code /} between its parts
     * @return the path
     */
    private static Path resolve(Path folder, String relative) {
        return folder.resolve(relative.replace("/", folder.getFileSystem().getSeparator()));
    }

    /**
     * Gets the name of a file or folder.
     *
     * @param path the path
     * @return the last part of the path, without a separator
     */
    private static String name(Path path) {
        return path.getFileName().toString().replace("/", "");
    }
}
