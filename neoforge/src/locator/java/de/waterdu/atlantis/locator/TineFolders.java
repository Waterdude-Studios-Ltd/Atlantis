package de.waterdu.atlantis.locator;

import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Finds the Tine files in the same folders and in the same order as Trident: the Trident folder
 * {@code <config>/}{@value #DIRECTORY}, the mods folder unless {@value TineJarLocator#MODS_PROPERTY} is {@code false},
 * and the dev Tine of {@value #DEV_PROPERTY}.
 * <p>
 * The service layer cannot see the classes of Atlantis, so this class repeats the rules of {@code Trident.folders},
 * {@code Trident.filesByRank}, {@code Trident.select} and {@code Trident.devTine}. A test compares the two.
 */
final class TineFolders {

    /**
     * The Trident folder in the config folder. It is the same as {@code Trident.DIRECTORY}.
     */
    static final String DIRECTORY = "atlantis/trident";

    /**
     * The system property that names the paths of the dev Tine, joined by {@link File#pathSeparator}.
     */
    static final String DEV_PROPERTY = "atlantis.trident.dev";

    private static final String TINE_EXTENSION = ".tine";
    private static final String JAR_EXTENSION = ".jar";

    /**
     * Cannot be called. This class has only static methods.
     */
    private TineFolders() {
        throw new UnsupportedOperationException("Cannot instantiate " + TineFolders.class.getName());
    }

    /**
     * Lists the Tine files and the dev Tine, in the order in which Trident reads them.
     *
     * @param configDir the config folder of the game
     * @param modsDir the mods folder of the game
     * @return the paths of each Tine: one file each from {@link #files(Path, Path)}, then the paths of the dev Tine
     */
    static List<List<Path>> sources(Path configDir, Path modsDir) {
        var sources = new ArrayList<List<Path>>();
        for (var file : TineFolders.files(configDir, modsDir)) {
            sources.add(List.of(file));
        }

        var dev = TineFolders.devTine();
        if (dev != null) {
            sources.add(dev);
        }

        return sources;
    }

    /**
     * Lists the Tine files of each folder in the order of their rank: for each folder, its {@code *.tine} files, then
     * its {@code *.jar} files, each group sorted by path. A file is left out if a file of a lower rank has the same ID.
     * Files with the same ID and the same rank all stay. Files whose ID cannot be read stay.
     *
     * @param configDir the config folder of the game
     * @param modsDir the mods folder of the game
     * @return the files
     */
    static List<Path> files(Path configDir, Path modsDir) {
        var ranks = TineFolders.filesByRank(TineFolders.folders(configDir, modsDir));
        var compare = ranks.stream().filter(rank -> !rank.isEmpty()).count() > 1;
        var selected = new ArrayList<Path>();
        var winners = new HashMap<String, Path>();
        for (var rank : ranks) {
            var found = new HashMap<String, Path>();
            for (var file : rank) {
                var id = compare ? EarlyMixinConfigs.idOf(file) : null;
                if (id != null && winners.containsKey(id)) {
                    continue;
                }

                selected.add(file);

                if (id != null) {
                    found.putIfAbsent(id, file);
                }
            }

            winners.putAll(found);
        }
        return selected;
    }

    /**
     * Lists the folders where Trident finds Tine files, in the order in which they win.
     *
     * @param configDir the config folder of the game
     * @param modsDir the mods folder of the game
     * @return the absolute, normalized folders: the Trident folder, then the mods folder unless it is turned off or is
     *     the Trident folder
     */
    static List<Path> folders(Path configDir, Path modsDir) {
        var trident = configDir.resolve(DIRECTORY).toAbsolutePath().normalize();
        var mods = modsDir.toAbsolutePath().normalize();
        if (!TineJarLocator.isEnabled() || mods.equals(trident)) {
            return List.of(trident);
        }
        return List.of(trident, mods);
    }

    /**
     * Gets the paths of the dev Tine from the {@value #DEV_PROPERTY} system property. Paths that do not exist are left
     * out.
     *
     * @return the paths, or {@code null} if the property is not set or no path exists
     */
    static @Nullable List<Path> devTine() {
        var property = System.getProperty(DEV_PROPERTY);
        if (property == null || property.isBlank()) {
            return null;
        }

        var paths = Arrays.stream(property.split(Pattern.quote(File.pathSeparator)))
                .filter(path -> !path.isBlank())
                .map(Path::of)
                .filter(Files::exists)
                .toList();
        return paths.isEmpty() ? null : paths;
    }

    /**
     * Groups the Tine files of each folder by rank: for each folder, its {@code *.tine} files, then its {@code *.jar}
     * files. The first folder is the Trident folder.
     *
     * @param folders the folders from {@link #folders(Path, Path)}
     * @return the files of each rank, in the order of the ranks
     */
    private static List<List<Path>> filesByRank(List<Path> folders) {
        var result = new ArrayList<List<Path>>();
        for (var i = 0; i < folders.size(); i++) {
            var modsFolder = i > 0;
            var files = TineFolders.list(folders.get(i)).stream().filter(file -> TineFolders.isTineFile(file, modsFolder)).toList();
            result.add(files.stream().filter(TineFolders::hasTineExtension).toList());
            result.add(files.stream().filter(file -> !TineFolders.hasTineExtension(file)).toList());
        }
        return result;
    }

    /**
     * Checks if a file counts as a Tine file. In the Trident folder, every {@code *.tine} and {@code *.jar} file
     * counts. In the mods folder, every {@code *.tine} file counts, and a {@code *.jar} file counts only if
     * {@link TineJarLocator#isTine(Path)} accepts it.
     *
     * @param file the file
     * @param modsFolder {@code true} if the file is in the mods folder
     * @return {@code true} if Trident takes the file as a Tine file
     */
    private static boolean isTineFile(Path file, boolean modsFolder) {
        if (!modsFolder || TineFolders.hasTineExtension(file)) {
            return true;
        }

        return TineJarLocator.isTine(file);
    }

    /**
     * Lists the files in a folder whose names end with {@value #TINE_EXTENSION} or {@value #JAR_EXTENSION}, sorted by
     * path.
     *
     * @param folder the folder
     * @return the files, or an empty list if the folder does not exist or cannot be read
     */
    private static List<Path> list(Path folder) {
        if (!Files.isDirectory(folder)) {
            return List.of();
        }

        try (var files = Files.list(folder)) {
            return files.filter(path -> Files.isRegularFile(path) && TineFolders.isTineFileName(path.getFileName().toString())).sorted().toList();
        } catch (IOException | UncheckedIOException e) {
            return List.of();
        }
    }

    /**
     * @param name the file name
     * @return {@code true} if the name ends with {@value #TINE_EXTENSION} or {@value #JAR_EXTENSION}
     */
    private static boolean isTineFileName(String name) {
        return name.endsWith(TINE_EXTENSION) || name.endsWith(JAR_EXTENSION);
    }

    /**
     * @param file the file
     * @return {@code true} if the name of the file ends with {@value #TINE_EXTENSION}
     */
    private static boolean hasTineExtension(Path file) {
        return file.getFileName() != null && file.getFileName().toString().endsWith(TINE_EXTENSION);
    }
}
