package de.waterdu.atlantis.trident;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.FileExtensions;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.network.AddonMessage;
import de.waterdu.atlantis.network.AddonRequest;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonMetadata;
import de.waterdu.atlantis.trident.addon.AddonSource;
import de.waterdu.atlantis.trident.addon.ClientPart;
import de.waterdu.atlantis.trident.mixin.AddonMixins;
import de.waterdu.atlantis.trident.reload.AddonDiff;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.trident.validation.AddonClientApi;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.java.version.Version;
import de.waterdu.atlantis.util.java.version.VersionRange;
import io.github.classgraph.ClassGraph;
import io.github.classgraph.ClassInfo;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;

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
import java.nio.file.NoSuchFileException;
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
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipFile;

/**
 * Atlantis has NeoForge and Fabric proxies. Thus, mods that depend on Atlantis do not strictly need to know about
 * either launcher.
 * For this reason, Atlantis manages the loading of these mods itself.
 * This loading system is called "Trident", and an individual mod is called a "addon".
 * Put these files in "./config/atlantis/trident" or in the mods folder of the loader. An addon file is a JAR, named
 * {@code *.addon} or {@code *.jar} (see {@link #isAddonFileName(String)}). The loaders only look at {@code *.jar} files
 * in their mods folder, so a {@code *.addon} file there is silent on every loader. Each file describes itself with a
 * {@value AddonMetadata#FILE_NAME}. In the mods folder, a {@code *.jar} file is an addon only if it is not also a mod
 * of the loader (see {@link #isAddonFile(Path, boolean)}). For the same ID, the Trident folder wins over the mods
 * folder, and in one folder a {@code *.addon} file wins over a {@code *.jar} file (see {@link #rank(List, Path)}). The
 * system property {@value #MODS_PROPERTY} set to {@code false} turns the search in the mods folder off. Trident loads
 * them before anything else. Thus, they can still register lifecycle listeners through loader proxies and set up
 * everything they need. Their {@link Bootstrapped} and config classes are discovered together with the classes of
 * Atlantis. Where the mod loader allows it (Fabric), Trident loads them onto the classloader of Atlantis. Otherwise
 * (NeoForge), Trident loads them onto a shared child classloader. Atlantis and other mods can still resolve classes
 * from that classloader. Addons can access one another. When the jar of an addon is on the classpath, Trident registers
 * the mixin configs that its {@value AddonMetadata#FILE_NAME} lists. Fabric discovers addons at preLaunch, so their
 * mixins can target nearly any class. NeoForge can only discover them during mod construction, after much of the game
 * has loaded. During development, Trident can load one more addon from the paths in the {@value #DEV_PROPERTY} system
 * property. The paths are joined by {@link File#pathSeparator}. The addon Gradle plugin sets this property on its runs.
 * Trident never reads an addon file after its scan. It copies each file to {@value #LIVE}/&lt;session&gt;/&lt;id&gt;/
 * as a
 * {@code *.jar} and loads the classes from that copy, so the file in its folder can be replaced while the server runs.
 * The scan, the remapper and the class loaders only read copies named {@code *.jar}, whatever the extension of the
 * file. The set of loaded addons can change at runtime through {@link #add}, {@link #replace} and {@link #remove}.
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
    private static final long NEW_LOCK_MILLIS = 60_000L;
    private static volatile @Nullable FileLock sessionLock;

    private static final String STAGING = DIRECTORY + "/.cache/staging";
    private static final List<String> MOD_METADATA = List.of("META-INF/neoforge.mods.toml", "META-INF/mods.toml", "fabric.mod.json");
    private static final String MOD_TYPE = "FMLModType";
    private static final int SHADOW_HASH_LENGTH = 16;
    private static final String CLIENT_DESCRIPTOR = Type.getDescriptor(Addon.Client.class);
    private static final Object LOCK = new Object();
    private static final Consumer<AddonProblem> UNRECORDED = problem -> {};

    private static volatile Map<String, AddonContainer> addons = Map.of();
    private static volatile ClassLoader classLoader = Trident.class.getClassLoader();
    private static volatile @Nullable Discovery discovery;
    private static volatile @Nullable TridentHost host;
    private static volatile List<Class<? extends Annotation>> annotations = List.of();

    private Trident() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Clears the loaded addons, the class loader, the discovery result and the mixin configs kept for later, so that
     * discovery can run again.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        synchronized (LOCK) {
            addons.keySet().forEach(AddonOwnership::unregister);
            addons = Map.of();
            classLoader = Trident.class.getClassLoader();
            discovery = null;
            host = null;
            annotations = List.of();
        }

        AddonMixins.clearDeferred();
        WorldGuard.resetForTesting();
    }

    /**
     * Checks if an addon with the ID is loaded.
     *
     * @param id the ID of the addon
     * @return {@code true} if the addon is loaded
     */
    public static boolean isLoaded(String id) {
        return addons.containsKey(id);
    }

    /**
     * @return the loaded addons in load order. This is empty before {@link #discover(TridentHost, Collection)}.
     */
    public static Collection<AddonContainer> addons() {
        return addons.values();
    }

    /**
     * @return the mod info of the loaded addons in load order
     */
    public static List<ModInfo> mods() {
        return addons.values().stream().map(AddonContainer::toModInfo).toList();
    }

    /**
     * The class loader that loads addon classes. Before discovery, or if no addons load, this is the class loader of
     * Atlantis.
     */
    public static ClassLoader classLoader() {
        return classLoader;
    }

    /**
     * Finds the loaded addon with the ID.
     *
     * @param id the ID of the addon
     * @return the container of the current generation of the addon, or {@code null} if it is not loaded
     */
    public static @Nullable AddonContainer container(String id) {
        return addons.get(id);
    }

    /**
     * @return the host that Trident used for discovery, or {@code null} before discovery
     */
    public static @Nullable TridentHost host() {
        return host;
    }

    /**
     * Gets the context of an addon, which records its registrations so that they can be undone on teardown.
     *
     * @param id the ID of the addon
     * @return the context of the addon. It is created if it does not exist.
     */
    public static AddonContext context(String id) {
        return AddonContext.of(id);
    }

    /**
     * Finds the directory that holds the shadow copies and the extracted classes of an addon. Each server process has
     * its own session folder, so that servers that share a config folder do not change each other's files.
     *
     * @param configDir the config directory of the mod loader
     * @param id the ID of the addon
     * @return the directory {@value #LIVE}/&lt;session&gt;/&lt;id&gt; in the config directory
     */
    public static Path liveDirectory(Path configDir, String id) {
        return configDir.resolve(LIVE).resolve(SESSION).resolve(id);
    }

    /**
     * Prepares the live session folder of this process: it locks the session for the life of the process, deletes
     * the earlier files of this session, and deletes the session folders and the lock files of other processes that no
     * longer hold their lock.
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

            List<Path> entries;
            try (var files = Files.list(live)) {
                entries = files.toList();
            }

            for (var entry : entries) {
                var name = entry.getFileName().toString();
                if (Files.isDirectory(entry)) {
                    if (!name.equals(SESSION) && !Trident.isSessionInUse(live.resolve(name + LOCK_SUFFIX))) {
                        Trident.deleteRecursively(entry);
                        Files.deleteIfExists(live.resolve(name + LOCK_SUFFIX));
                    }
                } else if (name.endsWith(LOCK_SUFFIX) && Trident.isLeftoverLock(entry)) {
                    Files.deleteIfExists(entry);
                }
            }
        } catch (IOException | RuntimeException e) {
            TridentLogger.warn("Failed to prepare the live addon folder {}: {}", live, e.toString());
        }
    }

    /**
     * Checks if a lock file is left over from a process that made no session folder, as a process without an addon jar.
     * A process makes its lock file before it locks it, so a new file counts as in use. A lock file that is gone, because
     * it was deleted with its session folder or by another process that starts, is not left over.
     *
     * @param lockFile the lock file
     * @return {@code true} if the session has no folder, the file exists and is not new, and no process holds the lock
     * @throws IOException if the time of the file cannot be read
     */
    private static boolean isLeftoverLock(Path lockFile) throws IOException {
        var name = lockFile.getFileName().toString();
        var session = name.substring(0, name.length() - LOCK_SUFFIX.length());
        if (session.equals(SESSION) || Files.exists(lockFile.resolveSibling(session))) {
            return false;
        }

        try {
            var age = System.currentTimeMillis() - Files.getLastModifiedTime(lockFile).toMillis();
            return age > NEW_LOCK_MILLIS && !Trident.isSessionInUse(lockFile);
        } catch (NoSuchFileException e) {
            return false;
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
     * Finds, validates and orders the addons, adds them to the class path and registers their mixin configs. Only the
     * first call does this. Later calls return the first result and ignore their arguments. If the first call ran
     * while Mixin selected configs, as on NeoForge, a later call adds the mixin configs that Mixin could not take then.
     *
     * @param host the host that gives the config directory, the loaded mods and the class path
     * @param annotations the annotations to look for on the addon classes
     * @return the class loader and the names of the addon classes that have each annotation
     */
    public static synchronized Discovery discover(TridentHost host, Collection<Class<? extends Annotation>> annotations) {
        if (discovery == null) {
            Trident.host = host;
            Trident.annotations = List.copyOf(annotations);
            discovery = Trident.find(host, annotations);
        }

        AddonMixins.registerDeferred();
        return discovery;
    }

    /**
     * Logs an error that names each addon mixin config that the discovery kept for later and that was never given to
     * Mixin. The bootstrap calls this after its discovery.
     */
    public static void reportDeferredMixinConfigs() {
        AddonMixins.reportDeferred();
    }

    /**
     * Records that the first discovery failed, so that addons are off for this launch. Later calls of
     * {@link #discover(TridentHost, Collection)} return no addons and do not discover again. It drops the addons that
     * the failed discovery recorded and the mixin configs that it kept for later, logs one error, and tells
     * {@link WorldGuard}.
     *
     * @param host the host of the failed discovery
     * @param annotations the annotations to look for on the addon classes
     * @param error the error of the discovery
     */
    public static synchronized void discoveryFailed(TridentHost host, Collection<Class<? extends Annotation>> annotations, Throwable error) {
        synchronized (LOCK) {
            addons.keySet().forEach(AddonOwnership::unregister);
            addons = Map.of();
        }

        Trident.host = host;
        Trident.annotations = List.copyOf(annotations);
        discovery = new Discovery(classLoader, Map.of());
        AddonMixins.clearDeferred();
        WorldGuard.record(AddonProblem.ofName("every addon", TridentMessage.of("the early addon discovery failed: {}", WorldGuard.data(error))));
        TridentLogger.error("Addons are off for this launch, because the early addon discovery failed", error);
    }

    /**
     * Reads and scans one addon jar or dev addon directory, but does not load it. A jar is copied to the live directory
     * of its addon and prepared with {@link TridentHost#prepare} first. If an addon with the same ID is loaded, the
     * result is its next generation, and it keeps the current generation as its previous one.
     *
     * @param paths the jar, or the directories of a dev addon
     * @return the container of the addon, or {@code null} if the paths are not a valid addon. The cause is logged.
     * @throws IllegalStateException if Trident has not discovered addons yet
     */
    public static @Nullable AddonContainer scanAddon(List<Path> paths) {
        var host = Trident.requireHost();
        var container = Trident.scan(host, paths, annotations, UNRECORDED);
        if (container == null) {
            return null;
        }

        var current = addons.get(container.id());
        if (current == null) {
            return container;
        }

        return container.withSource(container.source().withGeneration(current.generation() + 1, current.source()));
    }

    /**
     * Checks that a new generation of a loaded addon can replace the current one: its ID is loaded, it supports this
     * Atlantis version, its {@code client} value is the running one, its dependencies are met by the other loaded
     * addons and mods, it does not depend on its own dependents, and the loaded addons that depend on it accept its new
     * version.
     *
     * @param metadata the metadata of the new generation
     * @return the problems, or an empty list if the replacement is valid
     * @throws IllegalStateException if Trident has not discovered addons yet
     */
    public static List<String> validateReplacement(AddonMetadata metadata) {
        return Trident.replacementProblems(metadata).stream().map(TridentMessage::plain).toList();
    }

    /**
     * Finds the problems of {@link #validateReplacement(AddonMetadata)}, with their data marked.
     *
     * @param metadata the metadata of the new generation
     * @return the problems, or an empty list if the replacement is valid
     * @throws IllegalStateException if Trident has not discovered addons yet
     */
    @ApiStatus.Internal
    public static List<TridentMessage> replacementProblems(AddonMetadata metadata) {
        var host = Trident.requireHost();
        var id = metadata.id();
        var problems = new ArrayList<TridentMessage>();
        var current = addons;
        if (!current.containsKey(id)) {
            problems.add(TridentMessage.of("Addon {} is not loaded", id));
            return problems;
        }

        if (!metadata.atlantisRange().test(Atlantis.VERSION)) {
            problems.add(TridentMessage.of("it requires Atlantis {} but {} is installed", metadata.atlantis(), Atlantis.VERSION));
        }

        var clientChange = Trident.clientChange(current.get(id).metadata(), metadata);
        if (clientChange != null) {
            problems.add(clientChange);
        }

        var others = new LinkedHashMap<String, AddonMetadata>();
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
                problems.add(TridentMessage.of("it depends on {} which depends on it", dependency));
            }
        }

        for (var dependent : dependents) {
            var range = current.get(dependent).metadata().depends().get(id);
            if (range != null && !VersionRange.parse(range).test(metadata.version())) {
                problems.add(TridentMessage.of("Addon {} depends on {} {} but the new version is {}", dependent, id, range, metadata.version()));
            }
        }

        return problems;
    }

    /**
     * Checks that a new generation of an addon keeps the {@code client} value, which only a restart can change.
     *
     * @param current the metadata of the last generation
     * @param next the metadata of the new generation
     * @return the problem, or {@code null} if the value stays
     */
    @ApiStatus.Internal
    public static @Nullable TridentMessage clientChange(AddonMetadata current, AddonMetadata next) {
        if (next.client() == current.client()) {
            return null;
        }
        return TridentMessage.of("its client value changes from {} to {}, which needs a restart", current.client().value(), next.client().value());
    }

    /**
     * Checks that an addon that is not loaded can be added at runtime: no addon or mod has its ID, it supports this
     * Atlantis version, and its dependencies are met by the loaded addons and mods.
     *
     * @param metadata the metadata of the addon
     * @return the problems, or an empty list if the addon can be added
     * @throws IllegalStateException if Trident has not discovered addons yet
     */
    public static List<String> validateAddition(AddonMetadata metadata) {
        return Trident.additionProblems(metadata).stream().map(TridentMessage::plain).toList();
    }

    /**
     * Finds the problems of {@link #validateAddition(AddonMetadata)}, with their data marked.
     *
     * @param metadata the metadata of the addon
     * @return the problems, or an empty list if the addon can be added
     * @throws IllegalStateException if Trident has not discovered addons yet
     */
    @ApiStatus.Internal
    public static List<TridentMessage> additionProblems(AddonMetadata metadata) {
        var host = Trident.requireHost();
        var id = metadata.id();
        var problems = new ArrayList<TridentMessage>();
        var current = addons;
        if (current.containsKey(id)) {
            problems.add(TridentMessage.of("Addon {} is already loaded", id));
            return problems;
        }

        if (host.isModLoaded(id)) {
            problems.add(TridentMessage.of("a mod with the ID {} is already loaded", id));
        }

        if (!metadata.atlantisRange().test(Atlantis.VERSION)) {
            problems.add(TridentMessage.of("it requires Atlantis {} but {} is installed", metadata.atlantis(), Atlantis.VERSION));
        }

        var others = new LinkedHashMap<String, AddonMetadata>();
        current.forEach((other, container) -> others.put(other, container.metadata()));
        var problem = Trident.findUnmetDependency(host, metadata, others, Trident.versions(host));
        if (problem != null) {
            problems.add(problem);
        }

        return problems;
    }

    /**
     * Finds the loaded addons that depend on an addon, directly or through other addons.
     *
     * @param id the ID of the addon
     * @return the IDs of the dependents in load order, so each dependent comes after its dependencies. The addon itself
     *     is left out.
     */
    public static List<String> dependentsOf(String id) {
        var found = new LinkedHashSet<String>();
        var reached = new HashSet<String>();
        reached.add(id);

        for (var container : addons.values()) {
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
     * Adds an addon to the loaded addons and registers its classes with {@link AddonOwnership}. Its dependencies are
     * loaded already, so it comes after them in load order. This does not change the class path or run the addon. An
     * addon whose {@code client} value is {@code required} needs a restart to change from now on.
     *
     * @param container the addon to add
     * @throws IllegalStateException if an addon with the same ID is loaded
     */
    public static void add(AddonContainer container) {
        synchronized (LOCK) {
            if (addons.containsKey(container.id())) {
                throw new IllegalStateException("Addon " + container.id() + " is already loaded");
            }

            var updated = new ArrayList<>(addons.values());
            updated.add(container);
            addons = Trident.order(updated);
            AddonOwnership.register(container.id(), container.classNames());
            Trident.markRequiredOnClients(container);
        }
    }

    /**
     * Replaces the current generation of a loaded addon and registers the classes of the new generation with
     * {@link AddonOwnership}. The addon keeps its place in load order, unless a new dependency makes it move after that
     * dependency. This does not change the class source or run the addon.
     *
     * @param container the new generation of the addon
     * @throws IllegalStateException if no addon with the same ID is loaded
     */
    public static void replace(AddonContainer container) {
        synchronized (LOCK) {
            if (!addons.containsKey(container.id())) {
                throw new IllegalStateException("Addon " + container.id() + " is not loaded");
            }

            var updated = new ArrayList<AddonContainer>();
            for (var current : addons.values()) {
                updated.add(current.id().equals(container.id()) ? container : current);
            }

            addons = Trident.order(updated);
            AddonOwnership.register(container.id(), container.classNames());
        }
    }

    /**
     * Removes an addon from the loaded addons and removes its classes from {@link AddonOwnership}. Its classes stay
     * defined. This does not tear the addon down.
     *
     * @param id the ID of the addon
     * @return the removed container, or {@code null} if the addon was not loaded
     */
    public static @Nullable AddonContainer remove(String id) {
        synchronized (LOCK) {
            var current = addons.get(id);
            if (current == null) {
                return null;
            }

            var updated = new LinkedHashMap<>(addons);
            updated.remove(id);
            addons = Collections.unmodifiableMap(updated);
            AddonOwnership.unregister(id);
            return current;
        }
    }

    /**
     * Makes the classes of an addon that was not loaded at discovery loadable. It adds the shadow jar of an addon jar
     * to the class path with {@link TridentHost#addToClassPath}, then calls {@link TridentHost#updateClassSource}. The
     * paths of a dev addon reach the host only through {@link TridentHost#updateClassSource} (see
     * {@link #classPathJars(Collection)}).
     *
     * @param container the addon
     * @return the class loader that loads the addon classes
     * @throws IllegalStateException if Trident has not discovered addons yet
     */
    public static ClassLoader addToClassPath(AddonContainer container) {
        var host = Trident.requireHost();
        synchronized (LOCK) {
            classLoader = host.addToClassPath(Trident.classPathJars(List.of(container)));
            host.updateClassSource(container);
            return classLoader;
        }
    }

    /**
     * Gives the paths that Trident adds to the class path of the host: the shadow jar of each addon jar. The paths of
     * a dev addon, directories or jars, are left out. They reach the host only through
     * {@link TridentHost#updateClassSource}, whose source leaves out the client classes on a dedicated server, also
     * those in a jar among the paths.
     *
     * @param containers the addons
     * @return the shadow jars, in the order of the addons
     */
    private static List<Path> classPathJars(Collection<AddonContainer> containers) {
        var jars = new ArrayList<Path>();
        for (var container : containers) {
            var paths = container.source().paths();
            if (paths.size() == 1 && Files.isRegularFile(paths.getFirst())) {
                jars.add(paths.getFirst());
            }
        }

        return jars;
    }

    /**
     * Marks an addon whose {@code client} value is {@code required} with
     * {@link AddonRegistries#REQUIRED_ON_CLIENTS}, so that it needs a restart to change.
     *
     * @param container the addon
     */
    private static void markRequiredOnClients(AddonContainer container) {
        if (container.metadata().client() == ClientPart.REQUIRED) {
            AddonRegistries.markRestartRequired(container.id(), AddonRegistries.REQUIRED_ON_CLIENTS);
        }
    }

    /**
     * Reads the addon jars and the dev addon, orders them, adds them to the class path and registers their mixin
     * configs. If no addon loads, the result has no classes. {@link WorldGuard} gets a problem for each addon that is
     * skipped, unless another file loads its ID.
     *
     * @param loader the host that gives the config directory, the loaded mods and the class path
     * @param annotations the annotations to look for on the addon classes
     * @return the class loader and the names of the addon classes that have each annotation
     */
    private static Discovery find(TridentHost loader, Collection<Class<? extends Annotation>> annotations) {
        var folders = Trident.folders(loader);
        TridentLogger.info("Starting addon discovery in {}", folders.stream().map(Trident::display).collect(Collectors.joining(" and ")));

        Trident.openLiveSession(loader.configDir());
        var sources = new ArrayList<List<Path>>();
        Trident.select(Trident.filesByRank(folders, WorldGuard::record), true).forEach(file -> sources.add(List.of(file)));
        var devAddon = Trident.devAddon();
        if (devAddon != null) {
            sources.add(devAddon);
        }

        var candidates = Trident.read(loader, sources, annotations);
        var ordered = Trident.resolve(loader, candidates);
        if (ordered.isEmpty()) {
            TridentLogger.info("No addons found");
            return new Discovery(classLoader, Map.of());
        }

        var containers = new LinkedHashMap<String, AddonContainer>();
        var classes = new HashMap<Class<? extends Annotation>, List<String>>();
        for (var container : Trident.addAllToClassPath(loader, ordered)) {
            containers.put(container.id(), container);
            container.classes().forEach((annotation, names) -> classes.computeIfAbsent(annotation, __ -> new ArrayList<>()).addAll(names));
        }

        if (containers.isEmpty()) {
            return new Discovery(classLoader, Map.of());
        }

        synchronized (LOCK) {
            addons = Collections.unmodifiableMap(containers);
            for (var container : containers.values()) {
                AddonOwnership.register(container.id(), container.classNames());
                Trident.markRequiredOnClients(container);
            }
        }

        containers.keySet().forEach(WorldGuard::forget);
        AddonMixins.register(containers.values());

        TridentLogger.info("Loaded {} {}: {}", containers.size(), containers.size() == 1 ? "addon" : "addons", containers.values().stream()
                .map(container -> container.id() + " " + container.metadata().version())
                .collect(Collectors.joining(", ")));

        return new Discovery(classLoader, classes);
    }

    /**
     * Adds the addons to the class path of the host one after another. An addon that fails, for example because it
     * cannot be extracted, is logged and left out, with the addons that depend on it. The other addons still load.
     *
     * @param host the host
     * @param ordered the addons, each one after its dependencies
     * @return the addons whose classes can load, in the same order
     */
    private static List<AddonContainer> addAllToClassPath(TridentHost host, List<AddonContainer> ordered) {
        var added = new ArrayList<AddonContainer>();
        var failed = new HashSet<String>();
        for (var container : ordered) {
            var id = container.id();
            var missing = container.metadata().depends().keySet().stream().filter(failed::contains).toList();
            if (!missing.isEmpty()) {
                failed.add(id);
                TridentLogger.error("Skipping addon {}, it depends on {}, which could not be added to the class path", id, String.join(", ", missing));
                WorldGuard.record(AddonProblem.of(id, TridentMessage.of("it depends on {}, which could not be added to the class path", TridentMessage.join(", ", missing))));
                continue;
            }

            var previous = classLoader;
            try {
                classLoader = host.addToClassPath(Trident.classPathJars(List.of(container)));
                host.updateClassSource(container);
                added.add(container);
            } catch (RuntimeException e) {
                failed.add(id);
                classLoader = previous;
                TridentLogger.error("Skipping addon " + id + ", it could not be added to the class path", e);
                WorldGuard.record(AddonProblem.of(id, TridentMessage.of("it could not be added to the class path: {}", WorldGuard.data(e))));
                Trident.removeClassSource(host, id);
            }
        }

        return added;
    }

    /**
     * Removes what the host has of an addon that could not be added to the class path. A failure is logged.
     *
     * @param host the host
     * @param id the ID of the addon
     */
    private static void removeClassSource(TridentHost host, String id) {
        try {
            host.removeClassSource(id);
        } catch (RuntimeException e) {
            TridentLogger.warn("Failed to remove the classes of addon {}: {}", id, e.toString());
        }
    }

    /**
     * Calls the {@link Addon.Setup} method of the main class of each loaded addon, in load order, as that addon for
     * {@link AddonOwnership}. Before the setup method of an addon, it loads the permission manifest and the lang file
     * of the addon. {@link AddonReloader#turnFailedAddonsOff()} turns an addon that fails off after the bootstrap.
     */
    @Entrypoint
    public static void load() {
        TridentLogger.info("Loading {} {}", addons.size(), addons.size() == 1 ? "addon" : "addons");

        addons.values().forEach(AddonReloader::setUpAtStart);
    }

    /**
     * Reads the bundled resources of an addon whose names start with the prefix, from its current generation. This
     * works the same on both loaders. Walking the resources of an addon as a {@link Path}, for example from
     * {@code getResource("data/")}, is not supported: Fabric serves them from an extracted folder, and NeoForge from
     * memory, where folders have no URL.
     *
     * @param id the ID of the addon
     * @param prefix the start of the resource names, such as {@code data/example/}
     * @return the bytes of each resource, by name, or an empty map if the addon is not loaded
     */
    public static Map<String, byte[]> resources(String id, String prefix) {
        var container = Trident.container(id);
        return container == null ? Map.of() : container.source().snapshot().entriesUnder(prefix);
    }

    /**
     * Finds the addon file whose {@code addon.json} has the ID, for example after the file of a loaded addon was
     * replaced by a file with another name. It looks at the files in the order of {@link #rank(List, Path)}, and stops
     * at the first rank that has a file with the ID. This is the file that discovery loads for the ID.
     *
     * @param id the ID of the addon
     * @return the file, or {@code null} if no file has the ID, or if the first rank with the ID has more than one such
     *     file
     */
    public static @Nullable Path findJar(String id) {
        for (var rank : Trident.filesByRank(Trident.folders(Trident.requireHost()), UNRECORDED)) {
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
     * Lists the folders where Trident finds addon files, in the order in which they win: the Trident folder
     * {@code <configDir>/}{@value #DIRECTORY}, then the mods folder of the loader, unless
     * {@link #isModsFolderEnabled()} is {@code false} or the loader has none.
     *
     * @return the absolute, normalized folders
     * @throws IllegalStateException if Trident has not discovered addons yet
     */
    public static List<Path> folders() {
        return Trident.folders(Trident.requireHost());
    }

    /**
     * Lists the addon files of every folder of {@link #folders()}, {@code *.addon} and {@code *.jar}. A file is left
     * out if a file of a lower {@link #rank(List, Path)} has the same ID. Files with the same ID and the same rank all
     * stay, so that discovery can report them.
     *
     * @return the files in the order of their rank, each rank sorted by path
     * @throws IllegalStateException if Trident has not discovered addons yet
     */
    public static List<Path> jars() {
        return Trident.select(Trident.filesByRank(Trident.folders(Trident.requireHost()), UNRECORDED), false);
    }

    /**
     * Checks if a file name is the name of an addon file: it ends with {@value FileExtensions#ADDON} or
     * {@value FileExtensions#JAR}. Both are JAR files. The loaders only look at {@code *.jar} files in their mods
     * folder, so they ignore a {@code *.addon} file. Every part of Trident that finds addon files by name uses this
     * test.
     *
     * @param name the file name
     * @return {@code true} if the name ends with {@code .addon} or {@code .jar}
     */
    public static boolean isAddonFileName(String name) {
        return name.endsWith(FileExtensions.ADDON) || name.endsWith(FileExtensions.JAR);
    }

    /**
     * Checks if a file in an addon folder counts as an addon file. In the Trident folder, every file with a name of
     * {@link #isAddonFileName(String)} counts. In the mods folder, every {@code *.addon} file counts, because the
     * loaders ignore it, and a {@code *.jar} file counts only if it passes {@link #isModsFolderAddon(Path)}. A file
     * that counts but has no {@value AddonMetadata#FILE_NAME} is reported and skipped by the scan.
     *
     * @param file the file
     * @param modsFolder {@code true} if the file is in the mods folder of the loader
     * @return {@code true} if Trident takes the file as an addon file
     */
    public static boolean isAddonFile(Path file, boolean modsFolder) {
        var name = file.getFileName() == null ? "" : file.getFileName().toString();
        if (!Trident.isAddonFileName(name)) {
            return false;
        }

        return !modsFolder || name.endsWith(FileExtensions.ADDON) || Trident.isModsFolderAddon(file);
    }

    /**
     * Gives the rank of an addon file. For the same addon ID, the file of the lowest rank wins, and Trident skips the
     * others with a warning that names both files. The folder counts first, in the order of {@link #folders()}, then
     * the extension: in one folder, a {@code *.addon} file comes before a {@code *.jar} file. Two files with the same
     * ID and the same rank are both skipped with an error.
     *
     * @param folders the absolute, normalized folders, in the order in which they win
     * @param file the file
     * @return twice the index of the folder of the file, plus one for a file that is not a {@code *.addon} file, or
     *     twice the number of folders if the file is in none of them
     */
    public static int rank(List<Path> folders, Path file) {
        var index = folders.indexOf(file.toAbsolutePath().normalize().getParent());
        if (index < 0) {
            return folders.size() * 2;
        }

        return index * 2 + (Trident.hasAddonExtension(file) ? 0 : 1);
    }

    /**
     * Checks the system property {@value #MODS_PROPERTY}. A missing or blank value means {@code true}. The FML
     * locator of the universal jar reads the same property.
     *
     * @return {@code true} if Trident finds addons in the mods folder of the loader
     */
    public static boolean isModsFolderEnabled() {
        var value = System.getProperty(MODS_PROPERTY);
        return value == null || value.isBlank() || Boolean.parseBoolean(value.trim());
    }

    /**
     * Checks if a file in the mods folder is an addon and not a mod of the loader: it has a
     * {@value AddonMetadata#FILE_NAME} at its root. A {@code *.jar} file must also have no {@code neoforge.mods.toml},
     * {@code mods.toml} or {@code fabric.mod.json}, and its manifest must have no {@value #MOD_TYPE}. A {@code *.addon}
     * file needs no such check, because the loaders ignore it. It reads only the zip directory, and the manifest of a
     * jar that has a {@value AddonMetadata#FILE_NAME}, so it skips other mods quickly. For {@code *.jar} files, the FML
     * locator of the universal jar uses the same test.
     *
     * @param jar the file
     * @return {@code true} if the file is an addon. A file that cannot be read is not an addon; the loader reports a
     *     {@code *.jar} file.
     */
    public static boolean isModsFolderAddon(Path jar) {
        try (var file = new JarFile(jar.toFile(), false)) {
            if (file.getEntry(AddonMetadata.FILE_NAME) == null) {
                return false;
            }

            if (Trident.hasAddonExtension(jar)) {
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
     * Names an addon file by its folder and file name for the log, such as {@code mods/example-1.0.0.addon}.
     *
     * @param jar the file
     * @return the name of the folder and the file
     */
    @ApiStatus.Internal
    public static String describe(Path jar) {
        var folder = jar.toAbsolutePath().normalize().getParent();
        return folder == null || folder.getFileName() == null ? jar.getFileName().toString() : folder.getFileName() + "/" + jar.getFileName();
    }

    /**
     * Gives a folder relative to the working folder if it is inside it, for the log.
     *
     * @param folder the folder
     * @return the relative path, or the absolute path if the folder is outside the working folder
     */
    @ApiStatus.Internal
    public static String display(Path folder) {
        var working = Path.of("").toAbsolutePath().normalize();
        var absolute = folder.toAbsolutePath().normalize();
        return absolute.startsWith(working) && !absolute.equals(working) ? working.relativize(absolute).toString() : absolute.toString();
    }

    /**
     * Lists the folders where Trident finds addon jars for the host.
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
     * Lists the addon files of each folder, grouped by {@link #rank(List, Path)}: for each folder, its {@code *.addon}
     * files, then its {@code *.jar} files. Only files that pass {@link #isAddonFile(Path, boolean)} count. The first
     * folder is the Trident folder.
     *
     * @param folders the folders from {@link #folders(TridentHost)}
     * @param problems gets a problem for each folder that cannot be read
     * @return the files of each rank, in the order of the ranks
     */
    private static List<List<Path>> filesByRank(List<Path> folders, Consumer<AddonProblem> problems) {
        var result = new ArrayList<List<Path>>();
        for (var i = 0; i < folders.size(); i++) {
            var modsFolder = i > 0;
            var files = Trident.files(folders.get(i), problems).stream().filter(file -> Trident.isAddonFile(file, modsFolder)).toList();
            result.add(files.stream().filter(Trident::hasAddonExtension).toList());
            result.add(files.stream().filter(file -> !Trident.hasAddonExtension(file)).toList());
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
                        TridentLogger.warn("Skipping {}, because {} has addon {} too, and {}", Trident.describe(file), Trident.describe(winner), id, Trident.whyFirst(winner, file));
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
     * Tells why an addon file wins over another file with the same ID, for the log.
     *
     * @param winner the file that wins
     * @param loser the file that is skipped
     * @return the reason, without a period
     */
    private static String whyFirst(Path winner, Path loser) {
        var sameFolder = Objects.equals(winner.toAbsolutePath().normalize().getParent(), loser.toAbsolutePath().normalize().getParent());
        return sameFolder ? "a .addon file comes before a .jar file in one folder" : "the Trident folder comes first";
    }

    /**
     * @param file the file
     * @return {@code true} if the name of the file ends with {@value FileExtensions#ADDON}
     */
    static boolean hasAddonExtension(Path file) {
        return file.getFileName() != null && file.getFileName().toString().endsWith(FileExtensions.ADDON);
    }

    /**
     * Reads the ID from the {@code addon.json} of a jar, without scanning or loading it.
     *
     * @param jar the jar
     * @return the ID, or {@code null} if the jar has no valid {@code addon.json}
     */
    public static @Nullable String idOfJar(Path jar) {
        try (var zip = new ZipFile(jar.toFile())) {
            var entry = zip.getEntry(AddonMetadata.FILE_NAME);
            if (entry == null) {
                return null;
            }

            try (var input = zip.getInputStream(entry)) {
                return AddonMetadata.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8)).id();
            }
        } catch (IOException | RuntimeException e) {
            TridentLogger.debug("Failed to read the ID of {}: {}", jar.getFileName(), e.toString());
            return null;
        }
    }

    /**
     * Lists the files in the directory whose names pass {@link #isAddonFileName(String)}, sorted by path. It creates
     * the directory if it does not exist.
     *
     * @param directory the directory to list
     * @param problems gets a problem if the directory cannot be read
     * @return the files, or an empty list if the directory cannot be read
     */
    private static List<Path> files(Path directory, Consumer<AddonProblem> problems) {
        try {
            Files.createDirectories(directory);

            try (var files = Files.list(directory)) {
                return files.filter(path -> Files.isRegularFile(path) && Trident.isAddonFileName(path.getFileName().toString())).sorted().toList();
            }
        } catch (IOException e) {
            TridentLogger.error("Failed to list addons in " + directory, e);
            problems.accept(AddonProblem.ofName(Trident.display(directory), TridentMessage.of("the folder could not be read: {}", WorldGuard.data(e))));
            return List.of();
        }
    }

    /**
     * Gets the paths of the dev addon from the {@value #DEV_PROPERTY} system property. Paths that do not exist are
     * left out.
     *
     * @return the paths, or {@code null} if the property is not set or no path exists
     */
    @ApiStatus.Internal
    public static @Nullable List<Path> devAddon() {
        var property = System.getProperty(DEV_PROPERTY);
        if (property == null || property.isBlank()) {
            return null;
        }

        var paths = Trident.declaredDevPaths(property).stream().filter(Files::exists).toList();
        return paths.isEmpty() ? null : paths;
    }

    /**
     * Checks if an addon was read from the paths of the {@value #DEV_PROPERTY} system property, also if a path was made
     * or deleted since then.
     *
     * @param paths the paths of the addon
     * @return {@code true} if the property names each of the paths
     */
    @ApiStatus.Internal
    public static boolean isDevAddon(List<Path> paths) {
        var property = System.getProperty(DEV_PROPERTY);
        return property != null && !paths.isEmpty() && Trident.declaredDevPaths(property).containsAll(paths);
    }

    /**
     * Splits the value of the {@value #DEV_PROPERTY} system property.
     *
     * @param property the value
     * @return the paths, also those that do not exist
     */
    private static List<Path> declaredDevPaths(String property) {
        return Arrays.stream(property.split(Pattern.quote(File.pathSeparator)))
                .filter(path -> !path.isBlank())
                .map(Path::of)
                .toList();
    }

    /**
     * Reads the ID from the {@code addon.json} of the paths of {@link #devAddon()}, without scanning or loading them.
     * The first path that has the file wins, as in a scan.
     *
     * @return the ID, or {@code null} if there is no dev addon or it has no valid {@code addon.json}
     */
    @ApiStatus.Internal
    public static @Nullable String devAddonId() {
        var paths = Trident.devAddon();
        if (paths == null) {
            return null;
        }

        for (var path : paths) {
            if (Files.isRegularFile(path)) {
                var id = Trident.idOfJar(path);
                if (id != null) {
                    return id;
                }

                continue;
            }

            var file = path.resolve(AddonMetadata.FILE_NAME);
            if (Files.isRegularFile(file)) {
                try {
                    return AddonMetadata.parse(Files.readString(file)).id();
                } catch (IOException | RuntimeException e) {
                    TridentLogger.debug("Failed to read the ID of {}: {}", file, e.toString());
                    return null;
                }
            }
        }

        return null;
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
     * Scans each source and keeps the valid addons. It skips an addon if a mod with its ID is loaded, if it does not
     * support this Atlantis version, if one of its shared classes names the client package of Atlantis (see
     * {@link AddonClientApi}), or if more than one source declares its ID.
     *
     * @param loader the host that tells which mods are loaded
     * @param sources the paths of each addon. The first path names the addon in the log.
     * @param annotations the annotations to look for on the addon classes
     * @return the candidates by addon ID, in source order
     */
    private static Map<String, AddonContainer> read(TridentHost loader, List<List<Path>> sources, Collection<Class<? extends Annotation>> annotations) {
        var candidates = new LinkedHashMap<String, AddonContainer>();
        var files = new HashMap<String, List<Path>>();

        for (var paths : sources) {
            var jar = paths.getFirst();
            var candidate = Trident.scan(loader, paths, annotations, WorldGuard::record);
            if (candidate == null) {
                continue;
            }

            var metadata = candidate.metadata();
            var clientApi = AddonClientApi.problem(candidate, loader.isDedicatedServer(), false);
            if (loader.isModLoaded(metadata.id())) {
                TridentLogger.error("Skipping addon {} ({}), a mod with that ID is already loaded", metadata.id(), jar.getFileName());
                WorldGuard.record(AddonProblem.of(metadata.id(), TridentMessage.text("a mod with that ID is already loaded")).at(jar));
            } else if (!metadata.atlantisRange().test(Atlantis.VERSION)) {
                TridentLogger.error("Skipping addon {} ({}), it requires Atlantis {} but {} is installed", metadata.id(), jar.getFileName(), metadata.atlantis(), Atlantis.VERSION);
                WorldGuard.record(AddonProblem.of(metadata.id(), TridentMessage.of("it requires Atlantis {} but {} is installed", metadata.atlantis(), Atlantis.VERSION)).at(jar));
            } else if (clientApi != null) {
                TridentLogger.error("Skipping addon {} ({}), {}", metadata.id(), jar.getFileName(), clientApi);
                WorldGuard.record(AddonProblem.of(metadata.id(), TridentMessage.of("{}", clientApi).withoutEndMark()).at(jar));
            } else {
                candidates.putIfAbsent(metadata.id(), candidate);
                files.computeIfAbsent(metadata.id(), __ -> new ArrayList<>()).add(jar);
            }
        }

        files.forEach((id, jars) -> {
            if (jars.size() > 1) {
                var names = jars.stream().map(Trident::describe).toList();
                candidates.remove(id);
                TridentLogger.error("Skipping addon {}, more than one file declares that ID: {}", id, String.join(", ", names));
                WorldGuard.record(AddonProblem.of(id, TridentMessage.of("more than one file declares that ID: {}", TridentMessage.join(", ", names))).at(jars.getLast()));
            }
        });

        return candidates;
    }

    /**
     * Reads an addon and scans it. A jar is copied to a staging file, prepared with {@link TridentHost#prepare},
     * scanned, and then moved to the live directory of its addon, named by its hash. Its source is read into memory
     * from there. Directories are scanned and read where they are.
     * <p>
     * The classes that the {@value AddonSource#CLIENT_CLASSES} of the addon lists are its client classes. On a
     * dedicated server ({@link TridentHost#isDedicatedServer()}), a jar is written again without them before
     * {@link TridentHost#prepare} sees it, so the shadow copy never has them; for directories, the scan and the source
     * exclude them. This applies whatever the {@code client} value of the addon is. On each side the container records
     * their names. A client also finds the {@link Addon.Client} method in them.
     *
     * @param host the host that gives the config directory and the side, and prepares jars
     * @param paths the jar, or the directories of a dev addon
     * @param annotations the annotations to look for
     * @param problems gets the problem if the paths are not a valid addon
     * @return the container of the first generation of the addon, or {@code null} if the paths are not a valid addon
     */
    private static @Nullable AddonContainer scan(TridentHost host, List<Path> paths, Collection<Class<? extends Annotation>> annotations, Consumer<AddonProblem> problems) {
        var first = paths.getFirst();
        if (paths.size() != 1 || !Files.isRegularFile(first)) {
            try {
                var clientClasses = Trident.readClientClasses(paths, first, problems);
                if (clientClasses == null) {
                    return null;
                }

                var excluded = host.isDedicatedServer() ? clientClasses : Set.<String>of();
                var scan = Trident.scanPaths(paths, first, annotations, excluded, problems);
                return scan == null ? null : Trident.toContainer(host, scan, paths, AddonSource.of(paths, 1, excluded), clientClasses, first, problems);
            } catch (IOException | RuntimeException e) {
                TridentLogger.error("Skipping " + first.getFileName() + ", it could not be read", e);
                problems.accept(Trident.unreadable(first, e));
                return null;
            }
        }

        Path staged = null;
        try {
            var staging = Files.createDirectories(host.configDir().resolve(STAGING));
            staged = Files.createTempFile(staging, "addon", ".jar");
            Files.copy(first, staged, StandardCopyOption.REPLACE_EXISTING);
            var clientClasses = Trident.readClientClasses(List.of(staged), first, problems);
            if (clientClasses == null) {
                return null;
            }

            if (host.isDedicatedServer() && !clientClasses.isEmpty()) {
                AddonSource.removeClasses(staged, clientClasses);
            }

            var prepared = host.prepare(staged);
            if (!prepared.equals(staged)) {
                Files.copy(prepared, staged, StandardCopyOption.REPLACE_EXISTING);
            }

            var scan = Trident.scanPaths(List.of(staged), first, annotations, Set.of(), problems);
            if (scan == null) {
                return null;
            }

            var directory = Files.createDirectories(Trident.liveDirectory(host.configDir(), scan.metadata().id()));
            var shadow = directory.resolve(AddonDiff.hash(Files.readAllBytes(staged)).substring(0, SHADOW_HASH_LENGTH) + ".jar");
            if (!Files.isRegularFile(shadow)) {
                Files.move(staged, shadow, StandardCopyOption.REPLACE_EXISTING);
            }

            return Trident.toContainer(host, scan, paths, AddonSource.of(List.of(shadow), 1), clientClasses, first, problems);
        } catch (IOException | RuntimeException e) {
            TridentLogger.error("Skipping " + first.getFileName() + ", it could not be read", e);
            problems.accept(Trident.unreadable(first, e));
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
     * Makes the problem of an addon that could not be read.
     *
     * @param origin the path that names the addon
     * @param error the failure
     * @return the problem
     */
    private static AddonProblem unreadable(Path origin, Exception error) {
        return AddonProblem.ofFile(origin, TridentMessage.of("it could not be read: {}", WorldGuard.data(error)));
    }

    /**
     * Reads the {@value AddonSource#CLIENT_CLASSES} of an addon. The first jar or directory that has it wins, as in
     * {@link AddonSource}. A list with a line that is not a binary class name is logged as an error, and the addon is
     * skipped.
     *
     * @param paths the jars and directories of the addon
     * @param origin the path that names the addon in the log
     * @param problems gets the problem if the list is not valid
     * @return the binary names of the client classes, none if the addon has no list, or {@code null} if the list is
     *     not valid
     * @throws IOException if a list or a jar cannot be read
     */
    private static @Nullable Set<String> readClientClasses(List<Path> paths, Path origin, Consumer<AddonProblem> problems) throws IOException {
        var list = Trident.readClientClassList(paths);
        if (list == null) {
            return Set.of();
        }

        try {
            return AddonSource.parseClassList(list);
        } catch (IllegalArgumentException e) {
            TridentLogger.error("Skipping {}, its {} is not valid: {}", origin.getFileName(), AddonSource.CLIENT_CLASSES, e.getMessage());
            problems.accept(AddonProblem.ofFile(origin, TridentMessage.of("its {} is not valid: {}", AddonSource.CLIENT_CLASSES, TridentMessage.of("{}", e.getMessage()).withoutEndMark())));
            return null;
        }
    }

    /**
     * Reads the bytes of the {@value AddonSource#CLIENT_CLASSES} of an addon. The first jar or directory that has it
     * wins.
     *
     * @param paths the jars and directories of the addon
     * @return the bytes of the list, or {@code null} if the addon has no list
     * @throws IOException if a list or a jar cannot be read
     */
    private static byte @Nullable [] readClientClassList(List<Path> paths) throws IOException {
        for (var path : paths) {
            if (Files.isDirectory(path)) {
                var list = path.resolve(AddonSource.CLIENT_CLASSES);
                if (Files.isRegularFile(list)) {
                    return Files.readAllBytes(list);
                }

                continue;
            }

            try (var zip = new ZipFile(path.toFile())) {
                var entry = zip.getEntry(AddonSource.CLIENT_CLASSES);
                if (entry != null) {
                    try (var input = zip.getInputStream(entry)) {
                        return input.readAllBytes();
                    }
                }
            }
        }

        return null;
    }

    /**
     * Creates the container of the first generation of an addon from its scan. On a client, it also finds the
     * {@link Addon.Client} method of the addon, and reads only the client classes for it. An addon with more than one
     * such method is logged as an error and skipped.
     *
     * @param host the host that gives the side
     * @param scan the scan of the addon
     * @param paths the jar or directories where Trident found the addon
     * @param source the bytes of the addon
     * @param clientClasses the binary names of the client classes of the addon
     * @param origin the path that names the addon in the log
     * @param problems gets the problem if the addon has more than one {@link Addon.Client} method
     * @return the container, or {@code null} if the addon has more than one {@link Addon.Client} method
     */
    private static @Nullable AddonContainer toContainer(TridentHost host, Scan scan, List<Path> paths, AddonSource source, Set<String> clientClasses, Path origin, Consumer<AddonProblem> problems) {
        if (host.isDedicatedServer() || clientClasses.isEmpty()) {
            return scan.toContainer(paths, source, clientClasses, null);
        }

        var methods = Trident.clientMethods(scan.metadata().id(), source, clientClasses);
        if (methods.size() > 1) {
            TridentLogger.error("Skipping addon {} ({}), it has more than one @Addon.Client method: {}", scan.metadata().id(), origin.getFileName(),
                    methods.stream().map(ClientMethod::toString).collect(Collectors.joining(", ")));
            problems.accept(AddonProblem.of(scan.metadata().id(), TridentMessage.of("it has more than one @Addon.Client method: {}", TridentMessage.join(", ", methods))).at(origin));
            return null;
        }

        return scan.toContainer(paths, source, clientClasses, methods.isEmpty() ? null : methods.getFirst().className());
    }

    /**
     * Finds the static {@link Addon.Client} methods in the client classes of an addon with ASM. It reads no other
     * class. A method that is not static does not count. Kotlin also puts the annotation on the instance method of a
     * companion object, whatever its name, next to the static method that {@code @JvmStatic} adds to the outer class;
     * for any other method that is not static, such as one of a jar that was built without Atlantis' checks, it logs a
     * warning.
     *
     * @param addonId the ID of the addon, for the log
     * @param source the bytes of the addon
     * @param clientClasses the binary names of the client classes
     * @return the static methods, sorted by class name
     */
    private static List<ClientMethod> clientMethods(String addonId, AddonSource source, Set<String> clientClasses) {
        var staticMethods = new ArrayList<ClientMethod>();
        var instanceMethods = new LinkedHashMap<ClientMethod, ClientMethod>();
        for (var className : new TreeSet<>(clientClasses)) {
            var bytes = source.classBytes(className);
            if (bytes == null) {
                continue;
            }

            var node = new ClassNode();
            new ClassReader(bytes).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            for (var method : node.methods) {
                if (method.visibleAnnotations == null || method.visibleAnnotations.stream().noneMatch(annotation -> annotation.desc.equals(CLIENT_DESCRIPTOR))) {
                    continue;
                }

                var found = new ClientMethod(className, method.name, method.desc);
                if ((method.access & Opcodes.ACC_STATIC) != 0) {
                    staticMethods.add(found);
                } else {
                    instanceMethods.put(found, new ClientMethod(Trident.outerClass(node), method.name, method.desc));
                }
            }
        }

        instanceMethods.forEach((method, staticTwin) -> {
            if (!staticMethods.contains(staticTwin)) {
                TridentLogger.warn("Addon {} has the @Addon.Client method {}, which is not static, so it does not run. In Kotlin, add @JvmStatic to it.", addonId, method);
            }
        });

        return staticMethods;
    }

    /**
     * Gives the outer class of a nested class, from its class file.
     *
     * @param node the class
     * @return the binary name of the outer class, or an empty string if the class is not a member of another class
     */
    private static String outerClass(ClassNode node) {
        for (var inner : node.innerClasses) {
            if (inner.name.equals(node.name) && inner.outerName != null) {
                return inner.outerName.replace('/', '.');
            }
        }

        return "";
    }

    /**
     * Scans the paths of an addon with ClassGraph. It reads the {@value AddonMetadata#FILE_NAME}, the {@link Addon}
     * class, the names of all classes, the classes that have each annotation, and the records that implement
     * {@link AddonMessage}. A record that implements it only through an interface of another addon is not found.
     *
     * @param paths the paths to scan
     * @param origin the path that names the addon in the log
     * @param annotations the annotations to look for
     * @param excludedClasses the binary names of the classes that the scan does not read, such as the client classes
     *     on a dedicated server
     * @param problems gets the problem if there is no scan result
     * @return the scan result, or {@code null} if the paths have no {@value AddonMetadata#FILE_NAME}, more than one
     *     {@link Addon} class, or cannot be read
     */
    private static @Nullable Scan scanPaths(List<Path> paths, Path origin, Collection<Class<? extends Annotation>> annotations, Set<String> excludedClasses, Consumer<AddonProblem> problems) {
        var classGraph = new ClassGraph().overrideClasspath(paths).enableClassInfo().enableAnnotationInfo().ignoreClassVisibility();
        if (!excludedClasses.isEmpty()) {
            classGraph.rejectClasses(excludedClasses.toArray(String[]::new));
        }

        try (var scan = classGraph.scan()) {
            var resources = scan.getResourcesWithPath(AddonMetadata.FILE_NAME);
            if (resources.isEmpty()) {
                TridentLogger.warn("Skipping {}, it has no {}", origin.getFileName(), AddonMetadata.FILE_NAME);
                problems.accept(AddonProblem.ofFile(origin, TridentMessage.of("it has no {}", AddonMetadata.FILE_NAME)));
                return null;
            }

            var metadata = AddonMetadata.parse(resources.getFirst().getContentAsString());
            var mainClasses = scan.getClassesWithAnnotation(Addon.class.getName()).getNames();
            if (mainClasses.size() > 1) {
                TridentLogger.error("Skipping addon {} ({}), it has more than one @Addon class: {}", metadata.id(), origin.getFileName(), mainClasses);
                problems.accept(AddonProblem.of(metadata.id(), TridentMessage.of("it has more than one @Addon class: {}", TridentMessage.join(", ", mainClasses))).at(origin));
                return null;
            }

            var classes = new HashMap<Class<? extends Annotation>, List<String>>();
            for (var annotation : annotations) {
                classes.put(annotation, scan.getClassesWithAnnotation(annotation.getName()).getNames());
            }

            var messageTypes = new HashSet<String>();
            for (var type : List.of(AddonMessage.class, AddonRequest.class)) {
                messageTypes.addAll(scan.getClassesImplementing(type.getName()).filter(ClassInfo::isRecord).getNames());
            }

            return new Scan(metadata, mainClasses.isEmpty() ? null : mainClasses.getFirst(), Set.copyOf(scan.getAllClasses().getNames()), classes, messageTypes);
        } catch (IOException | RuntimeException e) {
            TridentLogger.error("Skipping " + origin.getFileName() + ", it could not be read", e);
            problems.accept(Trident.unreadable(origin, e));
            return null;
        }
    }

    /**
     * Removes candidates with unmet dependencies until all remaining dependencies are met, then orders the rest.
     * Dependencies come first, then lower {@link AddonMetadata#order()}, then the ID. It skips candidates in a
     * dependency cycle.
     *
     * @param loader the host that gives the loaded mods
     * @param candidates the candidates by addon ID
     * @return the candidates in load order
     */
    private static List<AddonContainer> resolve(TridentHost loader, Map<String, AddonContainer> candidates) {
        if (candidates.isEmpty()) {
            return List.of();
        }

        var versions = Trident.versions(loader);
        var remaining = new LinkedHashMap<>(candidates);
        var changed = true;
        while (changed) {
            changed = false;

            for (var iterator = remaining.values().iterator(); iterator.hasNext(); ) {
                var unmet = iterator.next();
                var metadata = unmet.metadata();
                var others = new HashMap<String, AddonMetadata>();
                remaining.forEach((id, candidate) -> others.put(id, candidate.metadata()));
                var problem = Trident.findUnmetDependency(loader, metadata, others, versions);
                if (problem != null) {
                    TridentLogger.error("Skipping addon {}, {}", metadata.id(), problem);
                    WorldGuard.record(AddonProblem.of(metadata.id(), problem).at(unmet.paths().getFirst()));
                    iterator.remove();
                    changed = true;
                }
            }
        }

        var waitingOn = new HashMap<String, Integer>();
        var dependents = new HashMap<String, List<String>>();
        var ready = new PriorityQueue<>(Comparator
                .comparingInt((AddonContainer candidate) -> candidate.metadata().order())
                .thenComparing(AddonContainer::id));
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

        var ordered = new ArrayList<AddonContainer>();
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
                    TridentLogger.error("Skipping addon {}, it is part of or depends on a dependency cycle", id);
                    WorldGuard.record(AddonProblem.of(id, TridentMessage.text("it is part of or depends on a dependency cycle")).at(remaining.get(id).paths().getFirst()));
                }
            }
        }

        return ordered;
    }

    /**
     * Finds the first dependency of the addon that is not installed or has a version outside its range. A loader mod
     * with no known version meets a dependency only if the range accepts any version.
     *
     * @param loader the host that tells which mods are loaded
     * @param metadata the metadata of the addon
     * @param addons the metadata of the other addons by addon ID
     * @param versions the versions of the loaded mods by mod ID
     * @return a description of the problem, or {@code null} if all dependencies are met
     */
    private static @Nullable TridentMessage findUnmetDependency(TridentHost loader, AddonMetadata metadata, Map<String, AddonMetadata> addons, Map<String, String> versions) {
        for (var dependency : metadata.depends().entrySet()) {
            var id = dependency.getKey();
            var range = VersionRange.parse(dependency.getValue());
            var addon = addons.get(id);
            var version = addon != null ? addon.version() : versions.containsKey(id) ? versions.get(id) : loader.modVersion(id);
            if (version == null) {
                if (range.isAny() && loader.isModLoaded(id)) {
                    continue;
                }
                return TridentMessage.of("it depends on {} {} which is not installed", id, dependency.getValue());
            }

            if (!range.test(version) && !Trident.testWithoutPrefix(range, version)) {
                return TridentMessage.of("it depends on {} {} but {} is installed", id, dependency.getValue(), version);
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
     * Holds the result of addon discovery.
     *
     * @param classLoader the class loader that loads the addon classes
     * @param classes the names of the addon classes that have each annotation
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
     * Orders addons so that each one comes after its loaded dependencies. Otherwise the addons keep their order. Addons
     * in a dependency cycle keep their order at the end.
     *
     * @param containers the addons in their current order
     * @return the addons by ID, in the new order
     */
    private static Map<String, AddonContainer> order(List<AddonContainer> containers) {
        var index = new HashMap<String, Integer>();
        for (var i = 0; i < containers.size(); i++) {
            index.put(containers.get(i).id(), i);
        }

        var waitingOn = new HashMap<String, Integer>();
        var dependents = new HashMap<String, List<AddonContainer>>();
        var ready = new PriorityQueue<AddonContainer>(Comparator.comparingInt(container -> index.get(container.id())));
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

        var ordered = new LinkedHashMap<String, AddonContainer>();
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
     * @throws IllegalStateException if Trident has not discovered addons yet
     */
    @ApiStatus.Internal
    public static TridentHost requireHost() {
        var current = host;
        if (current == null) {
            throw new IllegalStateException("Trident has not discovered addons yet");
        }
        return current;
    }

    /**
     * Deletes a directory and everything in it. It logs a warning if a file cannot be deleted. If a file is gone
     * already, another process that starts deletes the same directory, so this method leaves the rest to it.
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
        } catch (IOException | UncheckedIOException e) {
            if (!(e instanceof NoSuchFileException) && !(e.getCause() instanceof NoSuchFileException)) {
                TridentLogger.warn("Failed to delete {}: {}", directory, e.toString());
            }
        }
    }

    /**
     * Holds the result of the ClassGraph scan of an addon.
     *
     * @param metadata the metadata of the addon
     * @param mainClass the name of the {@link Addon} class, or {@code null} if the addon has none
     * @param classNames the binary names of all classes of the addon
     * @param classes the binary names of the classes that have each annotation
     * @param messageTypes the binary names of the records of the addon that implement {@link AddonMessage}
     */
    private record Scan(AddonMetadata metadata, @Nullable String mainClass, Set<String> classNames, Map<Class<? extends Annotation>, List<String>> classes, Set<String> messageTypes) {

        /**
         * Creates the container of the first generation of the addon.
         *
         * @param paths the jar or directories where Trident found the addon
         * @param source the bytes of the addon
         * @param clientClassNames the binary names of the client classes of the addon
         * @param clientEntryClass the name of the client class with the {@link Addon.Client} method, or {@code null}
         * @return the container
         */
        AddonContainer toContainer(List<Path> paths, AddonSource source, Set<String> clientClassNames, @Nullable String clientEntryClass) {
            return new AddonContainer(this.metadata, paths, this.mainClass, source, this.classNames, this.classes, this.messageTypes, clientClassNames, clientEntryClass);
        }
    }

    /**
     * Names an {@link Addon.Client} method that the scan of the client classes found.
     *
     * @param className the binary name of the class of the method
     * @param name the name of the method
     * @param descriptor the descriptor of the method, such as {@code ()V}
     */
    private record ClientMethod(String className, String name, String descriptor) {

        /**
         * @return the class name, a dot and the method name
         */
        @Override
        public String toString() {
            return this.className + "." + this.name;
        }
    }
}
