package de.waterdu.atlantis.trident;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.FileExtensions;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.network.TineMessage;
import de.waterdu.atlantis.network.TineRequest;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.lang.LangFile;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.permission.PermissionRegistry;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.java.version.Version;
import de.waterdu.atlantis.util.java.version.VersionRange;
import io.github.classgraph.ClassGraph;
import io.github.classgraph.ClassInfo;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.annotation.Annotation;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipFile;

/**
 * Atlantis has NeoForge and Fabric proxies. Thus, mods that depend on Atlantis do not strictly need to know about
 * either launcher.
 * For this reason, Atlantis manages the loading of these mods itself.
 * This loading system is called "Trident", and an individual mod is called a "Tine".
 * Put these files in "./config/atlantis/trident" or in the mods folder of the loader. A Tine file is a JAR, named
 * {@code *.tine} or {@code *.jar} (see {@link #isTineFileName(String)}). The loaders only look at {@code *.jar} files
 * in their mods folder, so a {@code *.tine} file there is silent on every loader. Each file describes itself with a
 * {@value TineMetadata#FILE_NAME}. In the mods folder, a {@code *.jar} file is a Tine only if it is not also a mod of
 * the loader (see {@link #isTineFile(Path, boolean)}). For the same ID, the Trident folder wins over the mods folder,
 * and in one folder a {@code *.tine} file wins over a {@code *.jar} file (see {@link #rank(List, Path)}).
 * The system property {@value #MODS_PROPERTY} set to {@code false} turns the search in the mods folder off.
 * Trident loads them before anything else. Thus, they can still register lifecycle listeners through loader proxies
 * and set up everything they need. Their {@link Bootstrapped} and config classes are discovered together with the
 * classes of Atlantis.
 * Where the mod loader allows it (Fabric), Trident loads them onto the classloader of Atlantis. Otherwise (NeoForge),
 * Trident loads them onto a shared child classloader. Atlantis and other mods can still resolve classes from that
 * classloader. Tines can access one another.
 * When the jar of a Tine is on the classpath, Trident registers the mixin configs that its
 * {@value TineMetadata#FILE_NAME} lists.
 * Fabric discovers Tines at preLaunch, so their mixins can target nearly any class. NeoForge can only discover them
 * during mod construction, after much of the game has loaded.
 * During development, Trident can load one more Tine from the paths in the {@value #DEV_PROPERTY} system property.
 * The paths are joined by {@link File#pathSeparator}. The Tine Gradle plugin sets this property on its runs.
 * Trident never reads a Tine file after its scan. It copies each file to {@value #LIVE}/&lt;session&gt;/&lt;id&gt;/ as a
 * {@code *.jar} and loads the classes from that copy, so the file in its folder can be replaced while the server runs.
 * The scan, the remapper and the class loaders only read copies named {@code *.jar}, whatever the extension of the
 * file. The set of loaded Tines can change at runtime through {@link #add}, {@link #replace} and {@link #remove}.
 */
@Bootstrapped(Bootstrapped.Priority.VERY_HIGH)
public final class Trident {

    public static final String DIRECTORY = "atlantis/trident";
    public static final String DEV_PROPERTY = "atlantis.trident.dev";
    public static final String MODS_PROPERTY = "atlantis.trident.mods";
    public static final String LIVE = DIRECTORY + "/.cache/live";
    public static final String LIVE_CLASSES = "classes";

    private static final String SESSION = ProcessHandle.current().pid() + "-" + UUID.randomUUID().toString().substring(0, 8);
    private static final String LOCK_SUFFIX = ".lock";
    private static volatile @Nullable FileLock sessionLock;

    private static final String STAGING = DIRECTORY + "/.cache/staging";
    private static final List<String> MOD_METADATA = List.of("META-INF/neoforge.mods.toml", "META-INF/mods.toml", "fabric.mod.json");
    private static final String MOD_TYPE = "FMLModType";
    private static final int SHADOW_HASH_LENGTH = 16;
    private static final Object LOCK = new Object();

    private static volatile Map<String, TineContainer> tines = Map.of();
    private static volatile ClassLoader classLoader = Trident.class.getClassLoader();
    private static volatile @Nullable Discovery discovery;
    private static volatile @Nullable TridentHost host;
    private static volatile List<Class<? extends Annotation>> annotations = List.of();

    private Trident() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Clears the loaded Tines, the class loader, the discovery result and the mixin configs kept for later, so that
     * discovery can run again.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        synchronized (LOCK) {
            tines.keySet().forEach(TineOwnership::unregister);
            tines = Map.of();
            classLoader = Trident.class.getClassLoader();
            discovery = null;
            host = null;
            annotations = List.of();
        }

        TineMixins.clearDeferred();
    }

    /**
     * Checks if a Tine with the ID is loaded.
     *
     * @param id the ID of the Tine
     * @return {@code true} if the Tine is loaded
     */
    public static boolean isLoaded(String id) {
        return tines.containsKey(id);
    }

    /**
     * @return the loaded Tines in load order. This is empty before {@link #discover(TridentHost, Collection)}.
     */
    public static Collection<TineContainer> tines() {
        return tines.values();
    }

    /**
     * @return the mod info of the loaded Tines in load order
     */
    public static List<ModInfo> mods() {
        return tines.values().stream().map(TineContainer::toModInfo).toList();
    }

    /**
     * The class loader that loads Tine classes. Before discovery, or if no Tines load, this is the class loader of
     * Atlantis.
     */
    public static ClassLoader classLoader() {
        return classLoader;
    }

    /**
     * Finds the loaded Tine with the ID.
     *
     * @param id the ID of the Tine
     * @return the container of the current generation of the Tine, or {@code null} if it is not loaded
     */
    public static @Nullable TineContainer container(String id) {
        return tines.get(id);
    }

    /**
     * @return the host that Trident used for discovery, or {@code null} before discovery
     */
    public static @Nullable TridentHost host() {
        return host;
    }

    /**
     * Gets the context of a Tine, which records its registrations so that they can be undone on teardown.
     *
     * @param id the ID of the Tine
     * @return the context of the Tine. It is created if it does not exist.
     */
    public static TineContext context(String id) {
        return TineContext.of(id);
    }

    /**
     * Finds the directory that holds the shadow copies and the extracted classes of a Tine. Each server process has its
     * own session folder, so that servers that share a config folder do not change each other's files.
     *
     * @param configDir the config directory of the mod loader
     * @param id the ID of the Tine
     * @return the directory {@value #LIVE}/&lt;session&gt;/&lt;id&gt; in the config directory
     */
    public static Path liveDirectory(Path configDir, String id) {
        return configDir.resolve(LIVE).resolve(SESSION).resolve(id);
    }

    /**
     * Prepares the live session folder of this process: it locks the session for the life of the process, deletes
     * the earlier files of this session, and deletes the session folders of other processes that no longer hold their
     * lock.
     *
     * @param configDir the config directory of the mod loader
     */
    private static void openLiveSession(Path configDir) {
        var live = configDir.resolve(LIVE);
        try {
            Files.createDirectories(live);

            if (sessionLock == null) {
                var channel = FileChannel.open(live.resolve(SESSION + LOCK_SUFFIX), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                sessionLock = channel.tryLock();
            }

            Trident.deleteRecursively(live.resolve(SESSION));

            try (var entries = Files.list(live)) {
                for (var folder : entries.filter(Files::isDirectory).toList()) {
                    var name = folder.getFileName().toString();
                    if (!name.equals(SESSION) && !Trident.isSessionInUse(live.resolve(name + LOCK_SUFFIX))) {
                        Trident.deleteRecursively(folder);
                        Files.deleteIfExists(live.resolve(name + LOCK_SUFFIX));
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            TridentLogger.warn("Failed to prepare the live Tine folder {}: {}", live, e.toString());
        }
    }

    /**
     * Checks if another process holds the lock of a live session.
     *
     * @param lockFile the lock file of the session
     * @return {@code true} if the lock is held, so the session folder is in use
     */
    private static boolean isSessionInUse(Path lockFile) {
        if (!Files.exists(lockFile)) {
            return false;
        }

        try (var channel = FileChannel.open(lockFile, StandardOpenOption.WRITE)) {
            var lock = channel.tryLock();
            if (lock == null) {
                return true;
            }

            lock.release();
            return false;
        } catch (OverlappingFileLockException | IOException e) {
            return true;
        }
    }

    /**
     * Finds, validates and orders the Tines, adds them to the class path and registers their mixin configs. Only the
     * first call does this. Later calls return the first result and ignore their arguments. If the first call ran
     * while Mixin selected configs, as on NeoForge, a later call adds the mixin configs that Mixin could not take then.
     *
     * @param host the host that gives the config directory, the loaded mods and the class path
     * @param annotations the annotations to look for on the Tine classes
     * @return the class loader and the names of the Tine classes that have each annotation
     */
    public static synchronized Discovery discover(TridentHost host, Collection<Class<? extends Annotation>> annotations) {
        if (discovery == null) {
            Trident.host = host;
            Trident.annotations = List.copyOf(annotations);
            discovery = Trident.find(host, annotations);
        }

        TineMixins.registerDeferred();
        return discovery;
    }

    /**
     * Logs an error that names each Tine mixin config that the discovery kept for later and that was never given to
     * Mixin. The bootstrap calls this after its discovery.
     */
    public static void reportDeferredMixinConfigs() {
        TineMixins.reportDeferred();
    }

    /**
     * Records that the first discovery failed, so that Tines are off for this launch. Later calls of
     * {@link #discover(TridentHost, Collection)} return no Tines and do not discover again. It drops the Tines that the
     * failed discovery recorded and the mixin configs that it kept for later, and logs one error.
     *
     * @param host the host of the failed discovery
     * @param annotations the annotations to look for on the Tine classes
     * @param error the error of the discovery
     */
    public static synchronized void discoveryFailed(TridentHost host, Collection<Class<? extends Annotation>> annotations, Throwable error) {
        synchronized (LOCK) {
            tines.keySet().forEach(TineOwnership::unregister);
            tines = Map.of();
        }

        Trident.host = host;
        Trident.annotations = List.copyOf(annotations);
        discovery = new Discovery(classLoader, Map.of());
        TineMixins.clearDeferred();
        TridentLogger.error("Tines are off for this launch, because the early Tine discovery failed", error);
    }

    /**
     * Reads and scans one Tine jar or dev Tine directory, but does not load it. A jar is copied to the live directory
     * of its Tine and prepared with {@link TridentHost#prepare} first. If a Tine with the same ID is loaded, the result
     * is its next generation, and it keeps the current generation as its previous one.
     *
     * @param paths the jar, or the directories of a dev Tine
     * @return the container of the Tine, or {@code null} if the paths are not a valid Tine. The cause is logged.
     * @throws IllegalStateException if Trident has not discovered Tines yet
     */
    public static @Nullable TineContainer scanTine(List<Path> paths) {
        var host = Trident.requireHost();
        var container = Trident.scan(host, paths, annotations);
        if (container == null) {
            return null;
        }

        var current = tines.get(container.id());
        if (current == null) {
            return container;
        }

        return container.withSource(container.source().withGeneration(current.generation() + 1, current.source()));
    }

    /**
     * Checks that a new generation of a loaded Tine can replace the current one: its ID is loaded, it supports this
     * Atlantis version, its dependencies are met by the other loaded Tines and mods, it does not depend on its own
     * dependents, and the loaded Tines that depend on it accept its new version.
     *
     * @param metadata the metadata of the new generation
     * @return the problems, or an empty list if the replacement is valid
     * @throws IllegalStateException if Trident has not discovered Tines yet
     */
    public static List<String> validateReplacement(TineMetadata metadata) {
        var host = Trident.requireHost();
        var id = metadata.id();
        var problems = new ArrayList<String>();
        var current = tines;
        if (!current.containsKey(id)) {
            problems.add("Tine " + id + " is not loaded");
            return problems;
        }

        if (!metadata.atlantisRange().test(Atlantis.VERSION)) {
            problems.add("it requires Atlantis " + metadata.atlantis() + " but " + Atlantis.VERSION + " is installed");
        }

        var others = new LinkedHashMap<String, TineMetadata>();
        current.forEach((other, container) -> {
            if (!other.equals(id)) {
                others.put(other, container.metadata());
            }
        });

        var problem = Trident.findUnmetDependency(host, metadata, others, Trident.versions(host));
        if (problem != null) {
            problems.add(problem);
        }

        var dependents = Trident.dependentsOf(id);
        for (var dependency : metadata.depends().keySet()) {
            if (dependents.contains(dependency)) {
                problems.add("it depends on " + dependency + " which depends on it");
            }
        }

        for (var dependent : dependents) {
            var range = current.get(dependent).metadata().depends().get(id);
            if (range != null && !VersionRange.parse(range).test(metadata.version())) {
                problems.add("Tine " + dependent + " depends on " + id + " " + range + " but the new version is " + metadata.version());
            }
        }

        return problems;
    }

    /**
     * Checks that a Tine that is not loaded can be added at runtime: no Tine or mod has its ID, it supports this
     * Atlantis version, and its dependencies are met by the loaded Tines and mods.
     *
     * @param metadata the metadata of the Tine
     * @return the problems, or an empty list if the Tine can be added
     * @throws IllegalStateException if Trident has not discovered Tines yet
     */
    public static List<String> validateAddition(TineMetadata metadata) {
        var host = Trident.requireHost();
        var id = metadata.id();
        var problems = new ArrayList<String>();
        var current = tines;
        if (current.containsKey(id)) {
            problems.add("Tine " + id + " is already loaded");
            return problems;
        }

        if (host.isModLoaded(id)) {
            problems.add("a mod with the ID " + id + " is already loaded");
        }

        if (!metadata.atlantisRange().test(Atlantis.VERSION)) {
            problems.add("it requires Atlantis " + metadata.atlantis() + " but " + Atlantis.VERSION + " is installed");
        }

        var others = new LinkedHashMap<String, TineMetadata>();
        current.forEach((other, container) -> others.put(other, container.metadata()));
        var problem = Trident.findUnmetDependency(host, metadata, others, Trident.versions(host));
        if (problem != null) {
            problems.add(problem);
        }

        return problems;
    }

    /**
     * Finds the loaded Tines that depend on a Tine, directly or through other Tines.
     *
     * @param id the ID of the Tine
     * @return the IDs of the dependents in load order, so each dependent comes after its dependencies. The Tine itself
     *     is left out.
     */
    public static List<String> dependentsOf(String id) {
        var found = new LinkedHashSet<String>();
        var reached = new HashSet<String>();
        reached.add(id);

        for (var container : tines.values()) {
            if (container.id().equals(id)) {
                continue;
            }

            for (var dependency : container.metadata().depends().keySet()) {
                if (reached.contains(dependency)) {
                    found.add(container.id());
                    reached.add(container.id());
                    break;
                }
            }
        }

        return List.copyOf(found);
    }

    /**
     * Adds a Tine to the loaded Tines and registers its classes with {@link TineOwnership}. Its dependencies are
     * loaded already, so it comes after them in load order. This does not change the class path or run the Tine.
     *
     * @param container the Tine to add
     * @throws IllegalStateException if a Tine with the same ID is loaded
     */
    public static void add(TineContainer container) {
        synchronized (LOCK) {
            if (tines.containsKey(container.id())) {
                throw new IllegalStateException("Tine " + container.id() + " is already loaded");
            }

            var updated = new ArrayList<>(tines.values());
            updated.add(container);
            tines = Trident.order(updated);
            TineOwnership.register(container.id(), container.classNames());
        }
    }

    /**
     * Replaces the current generation of a loaded Tine and registers the classes of the new generation with
     * {@link TineOwnership}. The Tine keeps its place in load order, unless a new dependency makes it move after that
     * dependency. This does not change the class source or run the Tine.
     *
     * @param container the new generation of the Tine
     * @throws IllegalStateException if no Tine with the same ID is loaded
     */
    public static void replace(TineContainer container) {
        synchronized (LOCK) {
            if (!tines.containsKey(container.id())) {
                throw new IllegalStateException("Tine " + container.id() + " is not loaded");
            }

            var updated = new ArrayList<TineContainer>();
            for (var current : tines.values()) {
                updated.add(current.id().equals(container.id()) ? container : current);
            }

            tines = Trident.order(updated);
            TineOwnership.register(container.id(), container.classNames());
        }
    }

    /**
     * Removes a Tine from the loaded Tines and removes its classes from {@link TineOwnership}. Its classes stay
     * defined. This does not tear the Tine down.
     *
     * @param id the ID of the Tine
     * @return the removed container, or {@code null} if the Tine was not loaded
     */
    public static @Nullable TineContainer remove(String id) {
        synchronized (LOCK) {
            var current = tines.get(id);
            if (current == null) {
                return null;
            }

            var updated = new LinkedHashMap<>(tines);
            updated.remove(id);
            tines = Collections.unmodifiableMap(updated);
            TineOwnership.unregister(id);
            return current;
        }
    }

    /**
     * Makes the classes of a Tine that was not loaded at discovery loadable. It adds the paths of its source to the
     * class path with {@link TridentHost#addToClassPath}, then calls {@link TridentHost#updateClassSource}.
     *
     * @param container the Tine
     * @return the class loader that loads the Tine classes
     * @throws IllegalStateException if Trident has not discovered Tines yet
     */
    public static ClassLoader addToClassPath(TineContainer container) {
        var host = Trident.requireHost();
        synchronized (LOCK) {
            classLoader = host.addToClassPath(container.source().paths());
            host.updateClassSource(container);
            return classLoader;
        }
    }

    /**
     * Reads the Tine jars and the dev Tine, orders them, adds them to the class path and registers their mixin
     * configs. If no Tine loads or the class path change fails, the result has no classes.
     *
     * @param loader the host that gives the config directory, the loaded mods and the class path
     * @param annotations the annotations to look for on the Tine classes
     * @return the class loader and the names of the Tine classes that have each annotation
     */
    private static Discovery find(TridentHost loader, Collection<Class<? extends Annotation>> annotations) {
        var folders = Trident.folders(loader);
        TridentLogger.info("Starting Tine discovery in {}", folders.stream().map(Trident::display).collect(Collectors.joining(" and ")));

        Trident.openLiveSession(loader.configDir());
        var sources = new ArrayList<List<Path>>();
        Trident.select(Trident.filesByRank(folders), true).forEach(file -> sources.add(List.of(file)));
        var devTine = Trident.devTine();
        if (devTine != null) {
            sources.add(devTine);
        }

        var candidates = Trident.read(loader, sources, annotations);
        var ordered = Trident.resolve(loader, candidates);
        if (ordered.isEmpty()) {
            TridentLogger.info("No Tines found");
            return new Discovery(classLoader, Map.of());
        }

        try {
            classLoader = loader.addToClassPath(ordered.stream().flatMap(container -> container.source().paths().stream()).toList());
            ordered.forEach(loader::updateClassSource);
        } catch (RuntimeException e) {
            TridentLogger.error("Failed to add Tines to the classpath", e);
            return new Discovery(classLoader, Map.of());
        }

        var containers = new LinkedHashMap<String, TineContainer>();
        var classes = new HashMap<Class<? extends Annotation>, List<String>>();
        for (var container : ordered) {
            containers.put(container.id(), container);
            container.classes().forEach((annotation, names) -> classes.computeIfAbsent(annotation, __ -> new ArrayList<>()).addAll(names));
        }

        synchronized (LOCK) {
            tines = Collections.unmodifiableMap(containers);
            containers.values().forEach(container -> TineOwnership.register(container.id(), container.classNames()));
        }

        TineMixins.register(containers.values());

        TridentLogger.info("Loaded {} Tine(s): {}", containers.size(), containers.values().stream()
                .map(container -> container.id() + " " + container.metadata().version())
                .collect(Collectors.joining(", ")));

        return new Discovery(classLoader, classes);
    }

    /**
     * Calls the {@link Tine.Barb} method of the main class of each loaded Tine, in load order, as that Tine for
     * {@link TineOwnership}. Before the barb of a Tine, it loads the permission manifest and the lang file of the
     * Tine. It logs an error if a main class cannot be loaded.
     */
    @Entrypoint
    public static void load() {
        TridentLogger.info("Loading {} Tine(s)", tines.size());

        for (var tine : tines.values()) {
            var manifest = tine.source().read(PermissionRegistry.MANIFEST);
            if (manifest != null) {
                PermissionRegistry.load(tine.id(), manifest, classLoader);
            }

            var lang = tine.source().snapshot().read(LangFile.PATH);
            if (lang != null) {
                LangRegistry.load(tine.id(), lang);
            }

            var mainClass = tine.mainClass();
            if (mainClass == null) {
                continue;
            }

            TineOwnership.runAs(tine.id(), () -> {
                try {
                    Bootstrapper.invokeStatic(Class.forName(mainClass, false, classLoader), Tine.Barb.class);
                } catch (ClassNotFoundException | LinkageError e) {
                    TridentLogger.error("Failed to load main class " + mainClass + " of Tine " + tine.id(), e);
                }
            });
        }
    }

    /**
     * Reads the bundled resources of a Tine whose names start with the prefix, from its current generation. This works
     * the same on both loaders. Walking the resources of a Tine as a {@link Path}, for example from
     * {@code getResource("data/")}, is not supported: Fabric serves them from an extracted folder, and NeoForge from
     * memory, where folders have no URL.
     *
     * @param id the ID of the Tine
     * @param prefix the start of the resource names, such as {@code data/example/}
     * @return the bytes of each resource, by name, or an empty map if the Tine is not loaded
     */
    public static Map<String, byte[]> resources(String id, String prefix) {
        var container = Trident.container(id);
        return container == null ? Map.of() : container.source().snapshot().entriesUnder(prefix);
    }

    /**
     * Finds the Tine file whose {@code tine.json} has the ID, for example after the file of a loaded Tine was replaced
     * by a file with another name. It looks at the files in the order of {@link #rank(List, Path)}, and stops at the
     * first rank that has a file with the ID. This is the file that discovery loads for the ID.
     *
     * @param id the ID of the Tine
     * @return the file, or {@code null} if no file has the ID, or if the first rank with the ID has more than one such
     *     file
     */
    public static @Nullable Path findJar(String id) {
        for (var rank : Trident.filesByRank(Trident.folders(Trident.requireHost()))) {
            var found = new ArrayList<Path>();
            for (var file : rank) {
                if (id.equals(Trident.idOfJar(file))) {
                    found.add(file);
                }
            }

            if (!found.isEmpty()) {
                return found.size() == 1 ? found.getFirst() : null;
            }
        }

        return null;
    }

    /**
     * Lists the folders where Trident finds Tine files, in the order in which they win: the Trident folder
     * {@code <configDir>/}{@value #DIRECTORY}, then the mods folder of the loader, unless {@link #isModsFolderEnabled()}
     * is {@code false} or the loader has none.
     *
     * @return the absolute, normalized folders
     * @throws IllegalStateException if Trident has not discovered Tines yet
     */
    public static List<Path> folders() {
        return Trident.folders(Trident.requireHost());
    }

    /**
     * Lists the Tine files of every folder of {@link #folders()}, {@code *.tine} and {@code *.jar}. A file is left out
     * if a file of a lower {@link #rank(List, Path)} has the same ID. Files with the same ID and the same rank all stay,
     * so that discovery can report them.
     *
     * @return the files in the order of their rank, each rank sorted by path
     * @throws IllegalStateException if Trident has not discovered Tines yet
     */
    public static List<Path> jars() {
        return Trident.select(Trident.filesByRank(Trident.folders(Trident.requireHost())), false);
    }

    /**
     * Checks if a file name is the name of a Tine file: it ends with {@value FileExtensions#TINE} or
     * {@value FileExtensions#JAR}. Both are JAR files. The loaders only look at {@code *.jar} files in their mods
     * folder, so they ignore a {@code *.tine} file. Every part of Trident that finds Tine files by name uses this test.
     *
     * @param name the file name
     * @return {@code true} if the name ends with {@code .tine} or {@code .jar}
     */
    public static boolean isTineFileName(String name) {
        return name.endsWith(FileExtensions.TINE) || name.endsWith(FileExtensions.JAR);
    }

    /**
     * Checks if a file in a Tine folder counts as a Tine file. In the Trident folder, every file with a name of
     * {@link #isTineFileName(String)} counts. In the mods folder, every {@code *.tine} file counts, because the loaders
     * ignore it, and a {@code *.jar} file counts only if it passes {@link #isModsFolderTine(Path)}. A file that counts
     * but has no {@value TineMetadata#FILE_NAME} is reported and skipped by the scan.
     *
     * @param file the file
     * @param modsFolder {@code true} if the file is in the mods folder of the loader
     * @return {@code true} if Trident takes the file as a Tine file
     */
    public static boolean isTineFile(Path file, boolean modsFolder) {
        var name = file.getFileName() == null ? "" : file.getFileName().toString();
        if (!Trident.isTineFileName(name)) {
            return false;
        }

        return !modsFolder || name.endsWith(FileExtensions.TINE) || Trident.isModsFolderTine(file);
    }

    /**
     * Gives the rank of a Tine file. For the same Tine ID, the file of the lowest rank wins, and Trident skips the
     * others with a warning that names both files. The folder counts first, in the order of {@link #folders()}, then the
     * extension: in one folder, a {@code *.tine} file comes before a {@code *.jar} file. Two files with the same ID and
     * the same rank are both skipped with an error.
     *
     * @param folders the absolute, normalized folders, in the order in which they win
     * @param file the file
     * @return twice the index of the folder of the file, plus one for a file that is not a {@code *.tine} file, or twice
     *     the number of folders if the file is in none of them
     */
    public static int rank(List<Path> folders, Path file) {
        var index = folders.indexOf(file.toAbsolutePath().normalize().getParent());
        if (index < 0) {
            return folders.size() * 2;
        }

        return index * 2 + (Trident.hasTineExtension(file) ? 0 : 1);
    }

    /**
     * Checks the system property {@value #MODS_PROPERTY}. A missing or blank value means {@code true}. The FML
     * locator of the universal jar reads the same property.
     *
     * @return {@code true} if Trident finds Tines in the mods folder of the loader
     */
    public static boolean isModsFolderEnabled() {
        var value = System.getProperty(MODS_PROPERTY);
        return value == null || value.isBlank() || Boolean.parseBoolean(value.trim());
    }

    /**
     * Checks if a file in the mods folder is a Tine and not a mod of the loader: it has a
     * {@value TineMetadata#FILE_NAME} at its root. A {@code *.jar} file must also have no {@code neoforge.mods.toml},
     * {@code mods.toml} or {@code fabric.mod.json}, and its manifest must have no {@value #MOD_TYPE}. A {@code *.tine}
     * file needs no such check, because the loaders ignore it. It reads only the zip directory, and the manifest of a
     * jar that has a {@value TineMetadata#FILE_NAME}, so it skips other mods quickly. For {@code *.jar} files, the FML
     * locator of the universal jar uses the same test.
     *
     * @param jar the file
     * @return {@code true} if the file is a Tine. A file that cannot be read is not a Tine; the loader reports a
     *     {@code *.jar} file.
     */
    public static boolean isModsFolderTine(Path jar) {
        try (var file = new JarFile(jar.toFile(), false)) {
            if (file.getEntry(TineMetadata.FILE_NAME) == null) {
                return false;
            }

            if (Trident.hasTineExtension(jar)) {
                return true;
            }

            for (var name : MOD_METADATA) {
                if (file.getEntry(name) != null) {
                    return false;
                }
            }

            var manifest = file.getManifest();
            return manifest == null || manifest.getMainAttributes().getValue(MOD_TYPE) == null;
        } catch (IOException | RuntimeException e) {
            TridentLogger.debug("Failed to read {} in the mods folder: {}", jar.getFileName(), e.toString());
            return false;
        }
    }

    /**
     * Names a Tine file by its folder and file name for the log, such as {@code mods/example-1.0.0.tine}.
     *
     * @param jar the file
     * @return the name of the folder and the file
     */
    static String describe(Path jar) {
        var folder = jar.toAbsolutePath().normalize().getParent();
        return folder == null || folder.getFileName() == null ? jar.getFileName().toString() : folder.getFileName() + "/" + jar.getFileName();
    }

    /**
     * Gives a folder relative to the working folder if it is inside it, for the log.
     *
     * @param folder the folder
     * @return the relative path, or the absolute path if the folder is outside the working folder
     */
    static String display(Path folder) {
        var working = Path.of("").toAbsolutePath().normalize();
        var absolute = folder.toAbsolutePath().normalize();
        return absolute.startsWith(working) && !absolute.equals(working) ? working.relativize(absolute).toString() : absolute.toString();
    }

    /**
     * Lists the folders where Trident finds Tine jars for the host.
     *
     * @param host the host that gives the config directory and the mods folder
     * @return the absolute, normalized folders, the Trident folder first
     */
    private static List<Path> folders(TridentHost host) {
        var trident = host.configDir().resolve(DIRECTORY).toAbsolutePath().normalize();
        var mods = Trident.isModsFolderEnabled() ? host.modsDirectory() : null;
        if (mods == null || mods.toAbsolutePath().normalize().equals(trident)) {
            return List.of(trident);
        }
        return List.of(trident, mods.toAbsolutePath().normalize());
    }

    /**
     * Lists the Tine files of each folder, grouped by {@link #rank(List, Path)}: for each folder, its {@code *.tine}
     * files, then its {@code *.jar} files. Only files that pass {@link #isTineFile(Path, boolean)} count. The first
     * folder is the Trident folder.
     *
     * @param folders the folders from {@link #folders(TridentHost)}
     * @return the files of each rank, in the order of the ranks
     */
    private static List<List<Path>> filesByRank(List<Path> folders) {
        var result = new ArrayList<List<Path>>();
        for (var i = 0; i < folders.size(); i++) {
            var modsFolder = i > 0;
            var files = Trident.files(folders.get(i)).stream().filter(file -> Trident.isTineFile(file, modsFolder)).toList();
            result.add(files.stream().filter(Trident::hasTineExtension).toList());
            result.add(files.stream().filter(file -> !Trident.hasTineExtension(file)).toList());
        }
        return result;
    }

    /**
     * Leaves out each file whose ID a file of a lower rank has. Files whose ID cannot be read stay, so that the scan
     * reports them.
     *
     * @param ranks the files of each rank, in the order in which the ranks win
     * @param log {@code true} to log a warning that names both files for each file that is left out
     * @return the files that stay, in their order
     */
    private static List<Path> select(List<List<Path>> ranks, boolean log) {
        var selected = new ArrayList<Path>();
        var winners = new HashMap<String, Path>();
        var compare = ranks.stream().filter(rank -> !rank.isEmpty()).count() > 1;
        for (var rank : ranks) {
            var found = new HashMap<String, Path>();
            for (var file : rank) {
                var id = compare ? Trident.idOfJar(file) : null;
                var winner = id == null ? null : winners.get(id);
                if (winner != null) {
                    if (log) {
                        TridentLogger.warn("Skipping {}, because {} has Tine {} too, and {}", Trident.describe(file), Trident.describe(winner), id, Trident.whyFirst(winner, file));
                    }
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
     * Tells why a Tine file wins over another file with the same ID, for the log.
     *
     * @param winner the file that wins
     * @param loser the file that is skipped
     * @return the reason, without a period
     */
    private static String whyFirst(Path winner, Path loser) {
        var sameFolder = Objects.equals(winner.toAbsolutePath().normalize().getParent(), loser.toAbsolutePath().normalize().getParent());
        return sameFolder ? "a .tine file comes before a .jar file in one folder" : "the Trident folder comes first";
    }

    /**
     * @param file the file
     * @return {@code true} if the name of the file ends with {@value FileExtensions#TINE}
     */
    static boolean hasTineExtension(Path file) {
        return file.getFileName() != null && file.getFileName().toString().endsWith(FileExtensions.TINE);
    }

    /**
     * Reads the ID from the {@code tine.json} of a jar, without scanning or loading it.
     *
     * @param jar the jar
     * @return the ID, or {@code null} if the jar has no valid {@code tine.json}
     */
    public static @Nullable String idOfJar(Path jar) {
        try (var zip = new ZipFile(jar.toFile())) {
            var entry = zip.getEntry(TineMetadata.FILE_NAME);
            if (entry == null) {
                return null;
            }

            try (var input = zip.getInputStream(entry)) {
                return TineMetadata.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8)).id();
            }
        } catch (IOException | RuntimeException e) {
            TridentLogger.debug("Failed to read the ID of {}: {}", jar.getFileName(), e.toString());
            return null;
        }
    }

    /**
     * Lists the files in the directory whose names pass {@link #isTineFileName(String)}, sorted by path. It creates the
     * directory if it does not exist.
     *
     * @param directory the directory to list
     * @return the files, or an empty list if the directory cannot be read
     */
    private static List<Path> files(Path directory) {
        try {
            Files.createDirectories(directory);

            try (var files = Files.list(directory)) {
                return files.filter(path -> Files.isRegularFile(path) && Trident.isTineFileName(path.getFileName().toString())).sorted().toList();
            }
        } catch (IOException e) {
            TridentLogger.error("Failed to list Tines in " + directory, e);
            return List.of();
        }
    }

    /**
     * Gets the paths of the dev Tine from the {@value #DEV_PROPERTY} system property. Paths that do not exist are
     * left out.
     *
     * @return the paths, or {@code null} if the property is not set or no path exists
     */
    private static @Nullable List<Path> devTine() {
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
     * Converts the paths to URLs.
     *
     * @param jars the paths of the jars and directories
     * @return the URLs in the same order
     * @throws UncheckedIOException if a path cannot be converted to a URL
     */
    public static URL[] jarsToURLs(List<Path> jars) {
        var urls = new URL[jars.size()];
        for (var i = 0; i < urls.length; i++) {
            try {
                urls[i] = jars.get(i).toUri().toURL();
            } catch (MalformedURLException e) {
                throw new UncheckedIOException(e);
            }
        }
        return urls;
    }

    /**
     * Scans each source and keeps the valid Tines. It skips a Tine if a mod with its ID is loaded, if it does not
     * support this Atlantis version, or if more than one source declares its ID.
     *
     * @param loader the host that tells which mods are loaded
     * @param sources the paths of each Tine. The first path names the Tine in the log.
     * @param annotations the annotations to look for on the Tine classes
     * @return the candidates by Tine ID, in source order
     */
    private static Map<String, TineContainer> read(TridentHost loader, List<List<Path>> sources, Collection<Class<? extends Annotation>> annotations) {
        var candidates = new LinkedHashMap<String, TineContainer>();
        var files = new HashMap<String, List<String>>();

        for (var paths : sources) {
            var jar = paths.getFirst();
            var candidate = Trident.scan(loader, paths, annotations);
            if (candidate == null) {
                continue;
            }

            var metadata = candidate.metadata();
            if (loader.isModLoaded(metadata.id())) {
                TridentLogger.error("Skipping Tine {} ({}), a mod with that ID is already loaded", metadata.id(), jar.getFileName());
            } else if (!metadata.atlantisRange().test(Atlantis.VERSION)) {
                TridentLogger.error("Skipping Tine {} ({}), it requires Atlantis {} but {} is installed", metadata.id(), jar.getFileName(), metadata.atlantis(), Atlantis.VERSION);
            } else {
                candidates.putIfAbsent(metadata.id(), candidate);
                files.computeIfAbsent(metadata.id(), __ -> new ArrayList<>()).add(Trident.describe(jar));
            }
        }

        files.forEach((id, names) -> {
            if (names.size() > 1) {
                candidates.remove(id);
                TridentLogger.error("Skipping Tine {}, more than one file declares that ID: {}", id, String.join(", ", names));
            }
        });

        return candidates;
    }

    /**
     * Reads a Tine and scans it. A jar is copied to a staging file, prepared with {@link TridentHost#prepare}, scanned,
     * and then moved to the live directory of its Tine, named by its hash. Its source is read into memory from there.
     * Directories are scanned and read where they are.
     *
     * @param host the host that gives the config directory and prepares jars
     * @param paths the jar, or the directories of a dev Tine
     * @param annotations the annotations to look for
     * @return the container of the first generation of the Tine, or {@code null} if the paths are not a valid Tine
     */
    private static @Nullable TineContainer scan(TridentHost host, List<Path> paths, Collection<Class<? extends Annotation>> annotations) {
        var first = paths.getFirst();
        if (paths.size() != 1 || !Files.isRegularFile(first)) {
            var scan = Trident.scanPaths(paths, first, annotations);
            if (scan == null) {
                return null;
            }

            try {
                return scan.toContainer(paths, TineSource.of(paths, 1));
            } catch (RuntimeException e) {
                TridentLogger.error("Skipping " + first.getFileName() + ", it could not be read", e);
                return null;
            }
        }

        Path staged = null;
        try {
            var staging = Files.createDirectories(host.configDir().resolve(STAGING));
            staged = Files.createTempFile(staging, "tine", ".jar");
            Files.copy(first, staged, StandardCopyOption.REPLACE_EXISTING);
            var prepared = host.prepare(staged);
            if (!prepared.equals(staged)) {
                Files.copy(prepared, staged, StandardCopyOption.REPLACE_EXISTING);
            }

            var scan = Trident.scanPaths(List.of(staged), first, annotations);
            if (scan == null) {
                return null;
            }

            var directory = Files.createDirectories(Trident.liveDirectory(host.configDir(), scan.metadata().id()));
            var shadow = directory.resolve(TineDiff.hash(Files.readAllBytes(staged)).substring(0, SHADOW_HASH_LENGTH) + ".jar");
            if (!Files.isRegularFile(shadow)) {
                Files.move(staged, shadow, StandardCopyOption.REPLACE_EXISTING);
            }

            return scan.toContainer(paths, TineSource.of(List.of(shadow), 1));
        } catch (IOException | RuntimeException e) {
            TridentLogger.error("Skipping " + first.getFileName() + ", it could not be read", e);
            return null;
        } finally {
            if (staged != null) {
                try {
                    Files.deleteIfExists(staged);
                } catch (IOException e) {
                    TridentLogger.warn("Failed to delete {}", staged);
                }
            }
        }
    }

    /**
     * Scans the paths of a Tine with ClassGraph. It reads the {@value TineMetadata#FILE_NAME}, the {@link Tine}
     * class, the names of all classes, the classes that have each annotation, and the records that implement
     * {@link TineMessage}. A record that implements it only through an interface of another Tine is not found.
     *
     * @param paths the paths to scan
     * @param origin the path that names the Tine in the log
     * @param annotations the annotations to look for
     * @return the scan result, or {@code null} if the paths have no {@value TineMetadata#FILE_NAME}, more than one
     *     {@link Tine} class, or cannot be read
     */
    private static @Nullable Scan scanPaths(List<Path> paths, Path origin, Collection<Class<? extends Annotation>> annotations) {
        try (var scan = new ClassGraph().overrideClasspath(paths).enableClassInfo().enableAnnotationInfo().ignoreClassVisibility().scan()) {
            var resources = scan.getResourcesWithPath(TineMetadata.FILE_NAME);
            if (resources.isEmpty()) {
                TridentLogger.warn("Skipping {}, it has no {}", origin.getFileName(), TineMetadata.FILE_NAME);
                return null;
            }

            var metadata = TineMetadata.parse(resources.getFirst().getContentAsString());
            var mainClasses = scan.getClassesWithAnnotation(Tine.class.getName()).getNames();
            if (mainClasses.size() > 1) {
                TridentLogger.error("Skipping Tine {} ({}), it has more than one @Tine class: {}", metadata.id(), origin.getFileName(), mainClasses);
                return null;
            }

            var classes = new HashMap<Class<? extends Annotation>, List<String>>();
            for (var annotation : annotations) {
                classes.put(annotation, scan.getClassesWithAnnotation(annotation.getName()).getNames());
            }

            var messageTypes = new HashSet<String>();
            for (var type : List.of(TineMessage.class, TineRequest.class)) {
                messageTypes.addAll(scan.getClassesImplementing(type.getName()).filter(ClassInfo::isRecord).getNames());
            }

            return new Scan(metadata, mainClasses.isEmpty() ? null : mainClasses.getFirst(), Set.copyOf(scan.getAllClasses().getNames()), classes, messageTypes);
        } catch (IOException | RuntimeException e) {
            TridentLogger.error("Skipping " + origin.getFileName() + ", it could not be read", e);
            return null;
        }
    }

    /**
     * Removes candidates with unmet dependencies until all remaining dependencies are met, then orders the rest. Dependencies come
     * first, then lower {@link TineMetadata#order()}, then the ID. It skips candidates in a dependency cycle.
     *
     * @param loader the host that gives the loaded mods
     * @param candidates the candidates by Tine ID
     * @return the candidates in load order
     */
    private static List<TineContainer> resolve(TridentHost loader, Map<String, TineContainer> candidates) {
        if (candidates.isEmpty()) {
            return List.of();
        }

        var versions = Trident.versions(loader);
        var remaining = new LinkedHashMap<>(candidates);
        var changed = true;
        while (changed) {
            changed = false;

            for (var iterator = remaining.values().iterator(); iterator.hasNext(); ) {
                var metadata = iterator.next().metadata();
                var others = new HashMap<String, TineMetadata>();
                remaining.forEach((id, candidate) -> others.put(id, candidate.metadata()));
                var problem = Trident.findUnmetDependency(loader, metadata, others, versions);
                if (problem != null) {
                    TridentLogger.error("Skipping Tine {}, {}", metadata.id(), problem);
                    iterator.remove();
                    changed = true;
                }
            }
        }

        var waitingOn = new HashMap<String, Integer>();
        var dependents = new HashMap<String, List<String>>();
        var ready = new PriorityQueue<>(Comparator
                .comparingInt((TineContainer candidate) -> candidate.metadata().order())
                .thenComparing(TineContainer::id));
        for (var candidate : remaining.values()) {
            var id = candidate.id();
            var count = 0;
            for (var dependency : candidate.metadata().depends().keySet()) {
                if (remaining.containsKey(dependency)) {
                    dependents.computeIfAbsent(dependency, __ -> new ArrayList<>()).add(id);
                    count++;
                }
            }

            waitingOn.put(id, count);

            if (count == 0) {
                ready.add(candidate);
            }
        }

        var ordered = new ArrayList<TineContainer>();
        while (!ready.isEmpty()) {
            var candidate = ready.poll();
            ordered.add(candidate);

            for (var dependent : dependents.getOrDefault(candidate.id(), List.of())) {
                if (waitingOn.merge(dependent, -1, Integer::sum) == 0) {
                    ready.add(remaining.get(dependent));
                }
            }
        }

        if (ordered.size() < remaining.size()) {
            for (var id : remaining.keySet()) {
                if (waitingOn.get(id) > 0) {
                    TridentLogger.error("Skipping Tine {}, it is part of or depends on a dependency cycle", id);
                }
            }
        }

        return ordered;
    }

    /**
     * Finds the first dependency of the Tine that is not installed or has a version outside its range. A loader mod
     * with no known version meets a dependency only if the range accepts any version.
     *
     * @param loader the host that tells which mods are loaded
     * @param metadata the metadata of the Tine
     * @param tines the metadata of the other Tines by Tine ID
     * @param versions the versions of the loaded mods by mod ID
     * @return a description of the problem, or {@code null} if all dependencies are met
     */
    private static @Nullable String findUnmetDependency(TridentHost loader, TineMetadata metadata, Map<String, TineMetadata> tines, Map<String, String> versions) {
        for (var dependency : metadata.depends().entrySet()) {
            var id = dependency.getKey();
            var range = VersionRange.parse(dependency.getValue());
            var tine = tines.get(id);
            var version = tine != null ? tine.version() : versions.containsKey(id) ? versions.get(id) : loader.modVersion(id);
            if (version == null) {
                if (range.isAny() && loader.isModLoaded(id)) {
                    continue;
                }
                return "it depends on " + id + " " + dependency.getValue() + " which is not installed";
            }

            if (!range.test(version) && !Trident.testWithoutPrefix(range, version)) {
                return "it depends on " + id + " " + dependency.getValue() + " but " + version + " is installed";
            }
        }
        return null;
    }

    /**
     * Tests the version of a loader mod without a version prefix, such as the Minecraft version in
     * {@code 1.21.1-3.2.0}, which many NeoForge mods put first.
     *
     * @param range the version range
     * @param version the version of the mod
     * @return {@code true} if the version has a prefix and the rest of it is in the range
     */
    static boolean testWithoutPrefix(VersionRange range, String version) {
        var dash = version.indexOf('-');
        if (dash <= 0 || version.substring(0, dash).indexOf('.') < 0 || Version.parse(version.substring(0, dash)) == null) {
            return false;
        }
        return range.test(version.substring(dash + 1));
    }

    /**
     * Holds the result of Tine discovery.
     *
     * @param classLoader the class loader that loads the Tine classes
     * @param classes the names of the Tine classes that have each annotation
     */
    public record Discovery(ClassLoader classLoader, Map<Class<? extends Annotation>, List<String>> classes) {}

    /**
     * Gets the versions of the loaded mods.
     *
     * @param loader the host that gives the loaded mods
     * @return the version of each mod by mod ID
     */
    private static Map<String, String> versions(TridentHost loader) {
        var versions = new HashMap<String, String>();
        for (var mod : loader.mods()) {
            versions.put(mod.id(), mod.version());
        }
        return versions;
    }

    /**
     * Orders Tines so that each one comes after its loaded dependencies. Otherwise the Tines keep their order. Tines
     * in a dependency cycle keep their order at the end.
     *
     * @param containers the Tines in their current order
     * @return the Tines by ID, in the new order
     */
    private static Map<String, TineContainer> order(List<TineContainer> containers) {
        var index = new HashMap<String, Integer>();
        for (var i = 0; i < containers.size(); i++) {
            index.put(containers.get(i).id(), i);
        }

        var waitingOn = new HashMap<String, Integer>();
        var dependents = new HashMap<String, List<TineContainer>>();
        var ready = new PriorityQueue<TineContainer>(Comparator.comparingInt(container -> index.get(container.id())));
        for (var container : containers) {
            var count = 0;
            for (var dependency : container.metadata().depends().keySet()) {
                if (index.containsKey(dependency) && !dependency.equals(container.id())) {
                    dependents.computeIfAbsent(dependency, __ -> new ArrayList<>()).add(container);
                    count++;
                }
            }

            waitingOn.put(container.id(), count);

            if (count == 0) {
                ready.add(container);
            }
        }

        var ordered = new LinkedHashMap<String, TineContainer>();
        while (!ready.isEmpty()) {
            var container = ready.poll();
            ordered.put(container.id(), container);

            for (var dependent : dependents.getOrDefault(container.id(), List.of())) {
                if (waitingOn.merge(dependent.id(), -1, Integer::sum) == 0) {
                    ready.add(dependent);
                }
            }
        }

        for (var container : containers) {
            ordered.putIfAbsent(container.id(), container);
        }

        return Collections.unmodifiableMap(ordered);
    }

    /**
     * @return the host that Trident used for discovery
     * @throws IllegalStateException if Trident has not discovered Tines yet
     */
    static TridentHost requireHost() {
        var current = host;
        if (current == null) {
            throw new IllegalStateException("Trident has not discovered Tines yet");
        }
        return current;
    }

    /**
     * Deletes a directory and everything in it. It logs a warning if a file cannot be deleted.
     *
     * @param directory the directory to delete
     */
    private static void deleteRecursively(Path directory) {
        if (!Files.exists(directory)) {
            return;
        }

        try (var files = Files.walk(directory)) {
            for (var path : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            TridentLogger.warn("Failed to delete {}: {}", directory, e.toString());
        }
    }

    /**
     * Holds the result of the ClassGraph scan of a Tine.
     *
     * @param metadata the metadata of the Tine
     * @param mainClass the name of the {@link Tine} class, or {@code null} if the Tine has none
     * @param classNames the binary names of all classes of the Tine
     * @param classes the binary names of the classes that have each annotation
     * @param messageTypes the binary names of the records of the Tine that implement {@link TineMessage}
     */
    private record Scan(TineMetadata metadata, @Nullable String mainClass, Set<String> classNames, Map<Class<? extends Annotation>, List<String>> classes, Set<String> messageTypes) {

        /**
         * Creates the container of the first generation of the Tine.
         *
         * @param paths the jar or directories where Trident found the Tine
         * @param source the bytes of the Tine
         * @return the container
         */
        TineContainer toContainer(List<Path> paths, TineSource source) {
            return new TineContainer(this.metadata, paths, this.mainClass, source, this.classNames, this.classes, this.messageTypes);
        }
    }
}
