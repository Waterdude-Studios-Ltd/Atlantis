package de.waterdu.atlantis.mod.impl.fabric;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.FileExtensions;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.addon.AddonMetadata;
import de.waterdu.atlantis.trident.addon.AddonSource;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.mappingio.MappingReader;
import net.fabricmc.mappingio.adapter.MappingSourceNsSwitch;
import net.fabricmc.mappingio.format.proguard.ProGuardFileReader;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import net.fabricmc.tinyremapper.InputTag;
import net.fabricmc.tinyremapper.NonClassCopyMode;
import net.fabricmc.tinyremapper.OutputConsumerPath;
import net.fabricmc.tinyremapper.TinyRemapper;
import net.fabricmc.tinyremapper.TinyUtils;
import net.fabricmc.tinyremapper.extension.mixin.MixinExtension;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipFile;

/**
 * Remaps Mojang-named addon jars to intermediary for Fabric production. The class hierarchy for the remap holds
 * Minecraft and every mod that is not built in, remapped to named once per set of mods, plus the jars of the addons
 * that each addon depends on, directly or through other addons. It caches the remapped jars, the Mojang mappings and
 * the named class path in {@link #CACHE}. It keeps the {@value #MAX_CACHED_ADDONS} most recently used remapped addon
 * jars and the {@value #MAX_CLASS_PATHS} most recently used named class paths of the last 30 days. Bump {@link #FORMAT}
 * when the output changes.
 */
final class AddonRemapper {

    static final String CACHE = Trident.DIRECTORY + "/.cache";
    static final String MAPPINGS_PROPERTY = "atlantis.trident.mappings";

    private static final String NAMED = "named";
    private static final String OFFICIAL = "official";
    private static final String INTERMEDIARY = "intermediary";
    private static final String INTERMEDIARY_MAPPINGS = "mappings/mappings.tiny";
    private static final String VERSION_MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final int FORMAT = 4;
    private static final int MAX_CACHED_ADDONS = 32;
    private static final int MAX_CLASS_PATHS = 3;
    private static final Duration MAX_CLASS_PATH_AGE = Duration.ofDays(30);
    private static final String MOJANG_LEVEL = "net.minecraft.world.level.Level";
    private static final String INTERMEDIARY_LEVEL = "net.minecraft.class_1937";
    private static final String COMPLETE_MARKER = ".complete";

    private AddonRemapper() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Remaps the addon jars to intermediary if the runtime namespace is intermediary. In a {@code named} runtime with
     * Mojang names it returns the paths unchanged. A {@code named} runtime with other names, such as a Yarn dev
     * environment, cannot load addons, which are compiled against Mojang names.
     *
     * @param paths the jars and directories of the addons
     * @param configDir the config directory of the loader
     * @return the paths to add to the class path, in the same order
     * @throws UncheckedIOException if the remapping fails, or the runtime uses named mappings that are not Mojang's
     */
    static List<Path> remap(List<Path> paths, Path configDir) {
        var namespace = FabricLoader.getInstance().getMappingResolver().getCurrentRuntimeNamespace();
        if (NAMED.equals(namespace)) {
            if (!AddonRemapper.isMojangNamed()) {
                throw new UncheckedIOException(new IOException("The named mappings of this environment are not Mojang's, for example Yarn, so addons, which use Mojang names, cannot load"));
            }
            return paths;
        }

        if (!INTERMEDIARY.equals(namespace)) {
            TridentLogger.warn("Not remapping addons, the runtime namespace is {}", namespace);
            return paths;
        }

        try {
            return AddonRemapper.remapToIntermediary(paths, configDir);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to remap addons to intermediary", e);
        } catch (RuntimeException e) {
            throw new UncheckedIOException(new IOException("Failed to remap addons to intermediary: " + e, e));
        }
    }

    /**
     * Checks if the {@code named} namespace of the runtime has Mojang names, by mapping the intermediary name of
     * {@code Level}.
     *
     * @return {@code true} if {@code named} has Mojang names
     */
    private static boolean isMojangNamed() {
        try {
            return MOJANG_LEVEL.equals(FabricLoader.getInstance().getMappingResolver().mapClassName(INTERMEDIARY, INTERMEDIARY_LEVEL));
        } catch (RuntimeException e) {
            return true;
        }
    }

    /**
     * Remaps one addon jar to intermediary if the runtime namespace is intermediary. The output is cached by the hash
     * of the jar. In other namespaces it returns the jar unchanged.
     *
     * @param jar the jar of the addon
     * @param configDir the config directory of the loader
     * @return the jar to read the classes from
     * @throws UncheckedIOException if the remapping fails
     */
    static Path remap(Path jar, Path configDir) {
        return AddonRemapper.remap(List.of(jar), configDir).getFirst();
    }

    /**
     * Remaps each jar that has no cached output yet. Directories are not remapped. On a dedicated server, the addon
     * dependencies on the class path have no client classes, as their own jars there.
     *
     * @param paths the jars and directories of the addons
     * @param configDir the config directory of the loader
     * @return the cached remapped jars, and the directories unchanged, in the same order
     * @throws IOException if a file operation or the remapping fails
     */
    private static List<Path> remapToIntermediary(List<Path> paths, Path configDir) throws IOException {
        var minecraft = AddonRemapper.minecraftVersion();
        var cache = Files.createDirectories(configDir.resolve(CACHE));
        var mods = AddonRemapper.hierarchyMods();
        var modSet = AddonRemapper.modSet(mods);
        var outputs = new LinkedHashMap<Path, Path>();
        var pending = new LinkedHashMap<Path, Path>();
        var dependencies = new LinkedHashSet<Path>();
        var copies = new ArrayList<Path>();
        try {
            for (var path : paths) {
                if (Files.isDirectory(path)) {
                    outputs.put(path, path);
                    continue;
                }

                var addonDependencies = AddonRemapper.dependencyJars(path, Trident.jars());
                if (FabricLoader.getInstance().getEnvironmentType() == EnvType.SERVER) {
                    addonDependencies = AddonRemapper.withoutClientClasses(addonDependencies, copies);
                }

                var output = cache.resolve("addons").resolve(AddonRemapper.sha256(path, minecraft, modSet, addonDependencies) + ".jar");
                outputs.put(path, output);

                if (!Files.isRegularFile(output)) {
                    pending.put(path, output);
                    dependencies.addAll(addonDependencies);
                }
            }

            if (!pending.isEmpty()) {
                TridentLogger.info("Remapping {} {} to intermediary", pending.size(), pending.size() == 1 ? "addon" : "addons");
                var mappings = AddonRemapper.mappings(cache, minecraft);
                var classpath = AddonRemapper.namedClassPath(cache, minecraft, modSet, mods, mappings);
                classpath.addAll(dependencies);
                AddonRemapper.run(mappings, NAMED, INTERMEDIARY, pending, classpath, true);
            }
        } finally {
            for (var copy : copies) {
                Files.deleteIfExists(copy);
            }
        }

        var used = new HashSet<Path>();
        for (var output : outputs.values()) {
            if (Files.isRegularFile(output)) {
                Files.setLastModifiedTime(output, FileTime.from(Instant.now()));
                used.add(output.toAbsolutePath().normalize());
            }
        }

        AddonRemapper.prune(cache.resolve("addons"), used, MAX_CACHED_ADDONS);
        return List.copyOf(outputs.values());
    }

    /**
     * Deletes the least recently used jars in the directory until it holds at most the limit. Jars that are in use
     * are never deleted. A jar that cannot be deleted is skipped.
     *
     * @param directory the cache directory
     * @param used the absolute, normalized paths of the jars that are in use
     * @param limit the number of jars to keep
     */
    private static void prune(Path directory, Set<Path> used, int limit) {
        if (!Files.isDirectory(directory)) {
            return;
        }

        List<Path> jars;
        try (var files = Files.list(directory)) {
            jars = files.filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .sorted(Comparator.comparing(AddonRemapper::lastModified).reversed())
                    .toList();
        } catch (IOException e) {
            TridentLogger.debug("Failed to list the addon cache {}: {}", directory, e.toString());
            return;
        }

        var kept = 0;
        for (var jar : jars) {
            if (used.contains(jar.toAbsolutePath().normalize()) || kept < limit) {
                kept++;
                continue;
            }

            try {
                Files.deleteIfExists(jar);
            } catch (IOException e) {
                TridentLogger.debug("Failed to delete the cached addon {}: {}", jar, e.toString());
            }
        }
    }

    /**
     * @param path the file
     * @return the last modified time of the file, or the epoch if it cannot be read
     */
    private static FileTime lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path);
        } catch (IOException e) {
            return FileTime.fromMillis(0L);
        }
    }

    /**
     * Lists the mods whose classes an addon can extend: Minecraft and every mod that is not built in, nested mods
     * included. The root of the universal jar of Atlantis holds no classes, so Atlantis in the universal jar is left
     * out. Its nested jar, which holds the classes of Atlantis, is a nested mod and is included.
     *
     * @return the mods, sorted by ID
     */
    private static List<ModContainer> hierarchyMods() {
        var mods = new ArrayList<ModContainer>();
        for (var container : FabricLoader.getInstance().getAllMods()) {
            if (FabricTridentHost.isUniversalJar(container)) {
                continue;
            }

            if (container.getMetadata().getId().equals("minecraft") || !FabricTridentHost.isBuiltin(container)) {
                mods.add(container);
            }
        }

        mods.sort(Comparator.comparing(container -> container.getMetadata().getId()));
        return mods;
    }

    /**
     * Describes the set of mods and their versions, for the cache keys.
     *
     * @param mods the mods
     * @return the IDs and versions of the mods, joined
     */
    private static String modSet(List<ModContainer> mods) {
        var parts = new ArrayList<String>();
        for (var container : mods) {
            parts.add(container.getMetadata().getId() + "@" + container.getMetadata().getVersion().getFriendlyString());
        }
        return String.join(",", parts);
    }

    /**
     * Finds the files of the addons that the addon depends on, directly or through other addons, because a class can
     * extend a class of another addon that extends a class of a third one. Addons that depend on each other are found
     * once. The classes of the files are in Mojang names, so they go on the class path as they are.
     *
     * @param jar the jar of the addon
     * @param files the addon files, {@code *.addon} and {@code *.jar}, such as those of {@link Trident#jars()}
     * @return the files of the addon dependencies, in the order of the files. The addon itself is left out.
     */
    static List<Path> dependencyJars(Path jar, List<Path> files) {
        var addon = AddonRemapper.metadata(jar);
        if (addon == null || addon.depends().isEmpty()) {
            return List.of();
        }

        var addons = new LinkedHashMap<Path, AddonMetadata>();
        for (var file : files) {
            var metadata = AddonRemapper.metadata(file);
            if (metadata != null) {
                addons.put(file, metadata);
            }
        }

        var found = new HashSet<String>();
        var open = new ArrayDeque<>(addon.depends().keySet());
        while (!open.isEmpty()) {
            var id = open.remove();
            if (id.equals(addon.id()) || !found.add(id)) {
                continue;
            }

            addons.values().stream().filter(other -> other.id().equals(id)).forEach(other -> open.addAll(other.depends().keySet()));
        }

        return addons.entrySet().stream().filter(entry -> found.contains(entry.getValue().id())).map(Map.Entry::getKey).toList();
    }

    /**
     * Reads the {@value AddonMetadata#FILE_NAME} of an addon file.
     *
     * @param jar the file
     * @return the metadata, or {@code null} if the file has no valid {@value AddonMetadata#FILE_NAME}
     */
    private static @Nullable AddonMetadata metadata(Path jar) {
        try (var zip = new ZipFile(jar.toFile())) {
            var entry = zip.getEntry(AddonMetadata.FILE_NAME);
            if (entry == null) {
                return null;
            }

            try (var input = zip.getInputStream(entry)) {
                return AddonMetadata.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException e) {
            TridentLogger.debug("Failed to read the metadata of {}: {}", jar.getFileName(), e.toString());
            return null;
        }
    }

    /**
     * Gives the jars of addons without the client classes that their {@value AddonSource#CLIENT_CLASSES} lists. A jar
     * without the list stays as it is, and a jar with the list is copied to a temporary file. A jar whose list is not
     * valid is left out, because Trident skips its addon.
     *
     * @param jars the jars
     * @param copies the list that gets the copies, so that the caller can delete them
     * @return the jars to read, in the same order
     * @throws IOException if a jar cannot be read or a copy cannot be written
     */
    static List<Path> withoutClientClasses(List<Path> jars, List<Path> copies) throws IOException {
        var stripped = new ArrayList<Path>();
        for (var jar : jars) {
            byte[] list;
            try (var zip = new ZipFile(jar.toFile())) {
                var entry = zip.getEntry(AddonSource.CLIENT_CLASSES);
                if (entry == null) {
                    stripped.add(jar);
                    continue;
                }

                try (var input = zip.getInputStream(entry)) {
                    list = input.readAllBytes();
                }
            }

            Set<String> clientClasses;
            try {
                clientClasses = AddonSource.parseClassList(list);
            } catch (IllegalArgumentException e) {
                TridentLogger.debug("Leaving {} out of the class path, its {} is not valid: {}", jar.getFileName(), AddonSource.CLIENT_CLASSES, e.getMessage());
                continue;
            }

            var copy = Files.createTempFile("atlantis-addon-", FileExtensions.JAR);
            copies.add(copy);
            Files.copy(jar, copy, StandardCopyOption.REPLACE_EXISTING);
            AddonSource.removeClasses(copy, clientClasses);
            stripped.add(copy);
        }

        return stripped;
    }

    /**
     * Builds the hierarchy class path for remapping addons. It remaps Minecraft and every mod that is not built in from
     * intermediary to named, from the root paths of each mod, so that nested mods work too. The named jars are
     * cached once per set of mods and versions, and the least recently used sets are deleted. The other launcher class
     * path entries are added as they are.
     *
     * @param cache the cache directory
     * @param minecraft the Minecraft version
     * @param modSet the IDs and versions of the mods, from {@link #modSet(List)}
     * @param mods the mods to remap
     * @param mappings the mappings with the named and intermediary namespaces
     * @return the named jars of the mods, followed by the libraries
     * @throws IOException if a file operation or the remapping fails
     */
    private static List<Path> namedClassPath(Path cache, String minecraft, String modSet, List<ModContainer> mods, MemoryMappingTree mappings) throws IOException {
        var digest = AddonRemapper.digest("SHA-256");
        digest.update((FORMAT + ":" + minecraft + ":" + Atlantis.VERSION + ":" + modSet).getBytes(StandardCharsets.UTF_8));
        var directory = cache.resolve("classpath").resolve(HexFormat.of().formatHex(digest.digest()).substring(0, 16));

        var outputs = new LinkedHashMap<Path, Path>();
        var modPaths = new HashSet<Path>();
        for (var container : mods) {
            var roots = container.getRootPaths();
            for (var i = 0; i < roots.size(); i++) {
                outputs.put(AddonRemapper.sourceOf(roots.get(i)), directory.resolve(container.getMetadata().getId() + (i == 0 ? "" : "-" + i) + ".jar"));
            }

            if (container.getOrigin().getKind() == ModOrigin.Kind.PATH) {
                container.getOrigin().getPaths().forEach(path -> modPaths.add(path.toAbsolutePath().normalize()));
            }
        }

        var libraries = new ArrayList<Path>();
        for (var path : FabricLauncherBase.getLauncher().getClassPath()) {
            if (path.getFileSystem() == FileSystems.getDefault() && !modPaths.contains(path.toAbsolutePath().normalize()) && Files.exists(path)) {
                libraries.add(path);
            }
        }

        var marker = directory.resolve(COMPLETE_MARKER);
        if (AddonRemapper.isComplete(directory, outputs.values())) {
            Files.setLastModifiedTime(marker, FileTime.from(Instant.now()));
        } else {
            Files.deleteIfExists(marker);
            TridentLogger.info("Remapping {} mod(s) to named for the addon class hierarchy, once for this set of mods", outputs.size());
            AddonRemapper.run(mappings, INTERMEDIARY, NAMED, outputs, libraries, false);
            Files.writeString(marker, modSet);
        }

        AddonRemapper.pruneClassPaths(directory.getParent(), directory, MAX_CLASS_PATHS);

        var classpath = new ArrayList<>(outputs.values());
        classpath.addAll(libraries);
        return classpath;
    }

    /**
     * Checks if the named class path of a set of mods can be used: its marker and each of its jars exist.
     *
     * @param directory the folder of the set
     * @param jars the named jars of the set
     * @return {@code true} if nothing is missing
     */
    static boolean isComplete(Path directory, Collection<Path> jars) {
        return Files.isRegularFile(directory.resolve(COMPLETE_MARKER)) && jars.stream().allMatch(Files::isRegularFile);
    }

    /**
     * Deletes the least recently used named class paths until the folder holds at most the limit, and each one that was
     * not used for 30 days. Servers with different mods can share the folder, so more than one set stays. The marker of
     * a set goes first, so that a set that is deleted only in part is never used.
     *
     * @param folder the folder that holds a folder for each set
     * @param used the folder of the set that is in use, which always stays
     * @param limit the number of sets to keep
     */
    static void pruneClassPaths(Path folder, Path used, int limit) {
        List<Path> sets;
        try (var files = Files.list(folder)) {
            sets = files.filter(set -> !set.equals(used))
                    .sorted(Comparator.comparing(AddonRemapper::lastUsed).reversed())
                    .toList();
        } catch (IOException e) {
            TridentLogger.debug("Failed to list the named class paths in {}: {}", folder, e.toString());
            return;
        }

        var oldest = FileTime.from(Instant.now().minus(MAX_CLASS_PATH_AGE));
        for (var i = 0; i < sets.size(); i++) {
            var set = sets.get(i);
            if (i < limit - 1 && AddonRemapper.lastUsed(set).compareTo(oldest) >= 0) {
                continue;
            }

            try {
                Files.deleteIfExists(set.resolve(COMPLETE_MARKER));
                AddonRemapper.deleteQuietly(set);
            } catch (IOException e) {
                TridentLogger.debug("Failed to delete the named class path {}: {}", set, e.toString());
            }
        }
    }

    /**
     * @param set the folder of a named class path
     * @return the time of its marker, which each use sets, or the time of the folder while another process makes the
     *     set
     */
    private static FileTime lastUsed(Path set) {
        var marker = set.resolve(COMPLETE_MARKER);
        return AddonRemapper.lastModified(Files.exists(marker) ? marker : set);
    }

    /**
     * Gets the path that tiny-remapper reads for a root path of a mod. Fabric Loader gives the root of a jar as the
     * root of a zip file system. tiny-remapper walks such a root like a folder and fails on each jar in it, such as
     * the nested jars in {@code META-INF/jars}, because it cannot open a jar inside a zip file system. The jar file
     * itself has none of these problems: tiny-remapper reads only its class files.
     *
     * @param root a root path of a mod
     * @return the jar file of the zip file system if the root is the root of a jar on the default file system, else
     *     the root unchanged
     */
    static Path sourceOf(Path root) {
        if (root.getFileSystem() == FileSystems.getDefault() || !root.equals(root.getRoot())) {
            return root;
        }

        var uri = root.toUri();
        if (!"jar".equals(uri.getScheme())) {
            return root;
        }

        var location = uri.getRawSchemeSpecificPart();
        var separator = location.indexOf("!/");
        if (separator >= 0) {
            location = location.substring(0, separator);
        }

        try {
            var jar = Path.of(URI.create(location));
            return jar.getFileSystem() == FileSystems.getDefault() && Files.isRegularFile(jar) ? jar : root;
        } catch (IllegalArgumentException | FileSystemNotFoundException | SecurityException e) {
            return root;
        }
    }

    /**
     * Deletes a file or a folder and everything in it. Failures are logged at debug level.
     *
     * @param path the file or folder
     */
    private static void deleteQuietly(Path path) {
        try (var walk = Files.walk(path)) {
            for (var file : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(file);
            }
        } catch (IOException | RuntimeException e) {
            TridentLogger.debug("Failed to delete the cached remap output {}: {}", path, e.toString());
        }
    }

    /**
     * Remaps the jars with tiny-remapper. Each output is written to a temporary file first and then moved into place.
     * Each input and class path file goes through {@link #readable(Path, List)} first.
     *
     * @param mappings the mappings to use
     * @param from the source namespace
     * @param to the target namespace
     * @param jars the input jars, mapped to their output jars
     * @param classpath the class path that gives the class hierarchy
     * @param mixins {@code true} to also remap mixin annotations with {@link MixinExtension}
     * @throws IOException if a file operation fails
     */
    static void run(MemoryMappingTree mappings, String from, String to, Map<Path, Path> jars, List<Path> classpath, boolean mixins) throws IOException {
        var builder = TinyRemapper.newRemapper()
                .withMappings(TinyUtils.createMappingProvider(mappings, from, to))
                .renameInvalidLocals(true)
                .rebuildSourceFilenames(true);
        if (mixins) {
            builder.extension(new MixinExtension());
        }

        var copies = new ArrayList<Path>();
        var remapper = builder.build();
        try {
            var readableClasspath = new ArrayList<Path>();
            for (var path : classpath) {
                readableClasspath.add(AddonRemapper.readable(path, copies));
            }

            remapper.readClassPath(readableClasspath.toArray(Path[]::new));

            var inputs = new LinkedHashMap<Path, Path>();
            var tags = new LinkedHashMap<Path, InputTag>();
            for (var jar : jars.keySet()) {
                var input = AddonRemapper.readable(jar, copies);
                var tag = remapper.createInputTag();
                inputs.put(jar, input);
                tags.put(jar, tag);
                remapper.readInputs(tag, input);
            }

            for (var entry : jars.entrySet()) {
                var output = entry.getValue();
                Files.createDirectories(output.getParent());

                var temporary = Files.createTempFile(output.getParent(), output.getFileName().toString(), ".tmp");
                Files.delete(temporary);

                try (var consumer = new OutputConsumerPath.Builder(temporary).assumeArchive(true).build()) {
                    consumer.addNonClassFiles(inputs.get(entry.getKey()), NonClassCopyMode.FIX_META_INF, remapper);
                    remapper.apply(consumer, tags.get(entry.getKey()));
                }

                Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
        } finally {
            remapper.finish();

            for (var copy : copies) {
                Files.deleteIfExists(copy);
            }
        }
    }

    /**
     * Gives a path that tiny-remapper reads. tiny-remapper reads a file only if its name ends with {@code .jar},
     * {@code .zip} or {@code .class}, and skips any other file without a message. Thus, an addon file such as
     * {@code example.addon}, for example an addon dependency on the class path, is copied to a temporary {@code *.jar}.
     *
     * @param path a file or folder
     * @param copies the list that gets the copy, so that the caller can delete it
     * @return the path itself if tiny-remapper reads it, else the copy
     * @throws IOException if the copy fails
     */
    static Path readable(Path path, List<Path> copies) throws IOException {
        var name = path.getFileName() == null ? "" : path.getFileName().toString();
        if (!Files.isRegularFile(path) || name.endsWith(FileExtensions.JAR) || name.endsWith(FileExtensions.ZIP) || name.endsWith(FileExtensions.CLASS)) {
            return path;
        }

        var copy = Files.createTempFile("atlantis-addon-", FileExtensions.JAR);
        copies.add(copy);
        Files.copy(path, copy, StandardCopyOption.REPLACE_EXISTING);
        return copy;
    }

    /**
     * Reads the Mojang and intermediary mappings into one tree. Classes without an intermediary name get their
     * official name as the intermediary name.
     *
     * @param cache the cache directory
     * @param minecraft the Minecraft version
     * @return the mappings with the official, named and intermediary namespaces
     * @throws IOException if the mappings cannot be read, or the intermediary mappings are not on the class path
     */
    private static MemoryMappingTree mappings(Path cache, String minecraft) throws IOException {
        var tree = new MemoryMappingTree();
        try (var reader = Files.newBufferedReader(AddonRemapper.mojangMappings(cache, minecraft))) {
            ProGuardFileReader.read(reader, NAMED, OFFICIAL, new MappingSourceNsSwitch(tree, OFFICIAL));
        }

        var intermediary = AddonRemapper.class.getClassLoader().getResourceAsStream(INTERMEDIARY_MAPPINGS);
        if (intermediary == null) {
            throw new IOException("Intermediary mappings (" + INTERMEDIARY_MAPPINGS + ") are not on the classpath");
        }

        try (var reader = new InputStreamReader(intermediary, StandardCharsets.UTF_8)) {
            MappingReader.read(reader, tree);
        }

        AddonRemapper.fillIntermediary(tree);
        return tree;
    }

    /**
     * Gives each class without an intermediary name its official name as the intermediary name. Intermediary has no
     * entry for a class that Mojang does not obfuscate, such as {@code MinecraftServer}.
     *
     * @param tree the mappings, with the official names as the source namespace
     */
    static void fillIntermediary(MemoryMappingTree tree) {
        var namespace = tree.getNamespaceId(INTERMEDIARY);
        for (var mapping : tree.getClasses()) {
            if (mapping.getDstName(namespace) == null) {
                mapping.setDstName(mapping.getSrcName(), namespace);
            }
        }
    }

    /**
     * Gets the file of the Mojang client mappings. The {@link #MAPPINGS_PROPERTY} system property overrides it. If the
     * file is not in the cache, it is downloaded and its SHA-1 is checked.
     *
     * @param cache the cache directory
     * @param minecraft the Minecraft version
     * @return the path of the mappings file
     * @throws IOException if the download fails, the version is not in the manifest or the SHA-1 does not match
     */
    private static Path mojangMappings(Path cache, String minecraft) throws IOException {
        var override = System.getProperty(MAPPINGS_PROPERTY);
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }

        var file = cache.resolve("mojmap-" + minecraft + ".txt");
        if (Files.isRegularFile(file)) {
            return file;
        }

        TridentLogger.info("Downloading Mojang mappings for Minecraft {}", minecraft);

        try (var client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
            var manifest = AddonRemapper.json(client, VERSION_MANIFEST);
            String versionUrl = null;
            for (var version : manifest.getAsJsonArray("versions")) {
                var object = version.getAsJsonObject();
                if (minecraft.equals(object.get("id").getAsString())) {
                    versionUrl = object.get("url").getAsString();
                    break;
                }
            }

            if (versionUrl == null) {
                throw new IOException("Minecraft " + minecraft + " is not in Mojang's version manifest");
            }

            var download = AddonRemapper.json(client, versionUrl).getAsJsonObject("downloads").getAsJsonObject("client_mappings");
            var bytes = client.send(HttpRequest.newBuilder(URI.create(download.get("url").getAsString())).build(), HttpResponse.BodyHandlers.ofByteArray()).body();
            var expected = download.get("sha1").getAsString();
            var actual = AddonRemapper.hex("SHA-1", bytes);
            if (!expected.equalsIgnoreCase(actual)) {
                throw new IOException("Mojang mappings for " + minecraft + " have SHA-1 " + actual + ", expected " + expected);
            }

            var temporary = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
            Files.write(temporary, bytes);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return file;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while downloading Mojang mappings", e);
        }
    }

    /**
     * Gets a JSON object over HTTP.
     *
     * @param client the HTTP client
     * @param url the URL to get
     * @return the parsed JSON object
     * @throws IOException if the request fails or the status code is not 200
     * @throws InterruptedException if the thread is interrupted during the request
     */
    private static JsonObject json(HttpClient client, String url) throws IOException, InterruptedException {
        var response = client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("GET " + url + " returned " + response.statusCode());
        }
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    /**
     * @return the version of the loaded Minecraft
     */
    private static String minecraftVersion() {
        return FabricLoader.getInstance().getModContainer("minecraft").orElseThrow().getMetadata().getVersion().getFriendlyString();
    }

    /**
     * Gets the cache key of a remapped addon jar. It is the SHA-256 of {@link #FORMAT}, the Minecraft version, the
     * Atlantis version, the set of mods, the jar contents and the contents of the jars of its addon dependencies, so a
     * change to any of them remaps the addon again.
     *
     * @param jar the jar
     * @param minecraft the Minecraft version
     * @param modSet the IDs and versions of the mods, from {@link #modSet(List)}
     * @param dependencies the jars of the addon dependencies
     * @return the hash as lowercase hex
     * @throws IOException if a jar cannot be read
     */
    static String sha256(Path jar, String minecraft, String modSet, List<Path> dependencies) throws IOException {
        var digest = AddonRemapper.digest("SHA-256");
        digest.update((FORMAT + ":" + minecraft + ":" + Atlantis.VERSION + ":" + modSet + ":").getBytes(StandardCharsets.UTF_8));

        for (var path : AddonRemapper.prepend(jar, dependencies)) {
            try (var input = new DigestInputStream(Files.newInputStream(path), digest)) {
                input.transferTo(OutputStream.nullOutputStream());
            }
        }

        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * @param first the first element
     * @param rest the other elements
     * @return a new list with the first element followed by the others
     */
    private static List<Path> prepend(Path first, List<Path> rest) {
        var list = new ArrayList<Path>(rest.size() + 1);
        list.add(first);
        list.addAll(rest);

        return list;
    }

    /**
     * Hashes the bytes.
     *
     * @param algorithm the name of the digest algorithm
     * @param bytes the bytes to hash
     * @return the hash as lowercase hex
     */
    private static String hex(String algorithm, byte[] bytes) {
        return HexFormat.of().formatHex(AddonRemapper.digest(algorithm).digest(bytes));
    }

    /**
     * Creates a message digest.
     *
     * @param algorithm the name of the digest algorithm
     * @return the new message digest
     * @throws IllegalStateException if the algorithm is not available
     */
    private static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
