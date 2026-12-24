package de.waterdu.atlantis.trident.reload;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Watches the addon folders of {@link Trident#folders()} and the paths of the dev addon, and changes the addons when
 * their files change. It waits until no file changed for {@value #DEBOUNCE_MILLIS} milliseconds, because a build writes
 * many files. It acts on addon files, {@code *.addon} and {@code *.jar} ({@link Trident#isAddonFile(Path, boolean)}),
 * and on the files of loaded addons. In the mods folder, a {@code *.jar} file must be an addon and not a mod.
 * <ul>
 *     <li>A new file in an addon folder is loaded with {@link AddonReloader#load(Path)}.</li>
 *     <li>A removed file is only logged. Use {@code /atlantis trident unload} to remove the addon.</li>
 *     <li>A changed file or a change in the dev addon runs the action of {@link Settings#getTridentWatchAction()}.</li>
 *     <li>A new file with the ID of a loaded addon is ignored if the file of the loaded addon comes first
 *     ({@link Trident#rank(List, Path)}). Else it changes the addon, which then loads from the new file.</li>
 * </ul>
 * Hotswap, reload and load also need {@link Settings#isTridentHotswapEnabled()}. If it is off, the watcher only logs
 * the change.
 */
public final class TridentWatcher {

    /**
     * The number of milliseconds without a file change before the watcher acts on the changes.
     */
    public static final long DEBOUNCE_MILLIS = 500;

    private static final String CACHE_DIRECTORY = ".cache";
    private static final String THREAD_NAME = "Atlantis Trident Watcher";

    private static final Map<WatchKey, Path> KEYS = new ConcurrentHashMap<>();
    private static final Map<String, CompletableFuture<?>> RUNNING = new ConcurrentHashMap<>();
    private static final Set<Path> CHANGED_JARS = new LinkedHashSet<>();
    private static final Set<Path> DEV_ROOTS = new HashSet<>();
    private static final Set<Path> DEV_DIRECTORIES = ConcurrentHashMap.newKeySet();
    private static final Set<Path> ANCHORS = ConcurrentHashMap.newKeySet();

    private static @Nullable WatchService service;
    private static @Nullable Thread thread;
    private static volatile List<Path> folders = List.of();
    private static boolean devChanged;
    private static long lastEvent;

    private TridentWatcher() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Starts the watcher if {@link Settings#isTridentWatch()} is on and the watcher does not run yet. It watches the
     * addon folders of {@link Trident#folders()} (without their subfolders) and each directory of the dev addon with
     * its subdirectories.
     *
     * @return {@code true} if the watcher runs after the call
     */
    public static synchronized boolean start() {
        if (thread != null) {
            return true;
        }

        if (!Settings.get().isTridentWatch()) {
            return false;
        }

        try {
            var watchService = FileSystems.getDefault().newWatchService();
            service = watchService;
            folders = Trident.folders();

            for (var folder : folders) {
                Files.createDirectories(folder);
                TridentWatcher.register(folder);
            }

            for (var root : TridentWatcher.devPaths()) {
                TridentWatcher.anchor(root);

                if (Files.isDirectory(root)) {
                    DEV_ROOTS.add(root);
                    TridentWatcher.registerTree(root);
                }
            }
        } catch (IOException | RuntimeException e) {
            TridentLogger.error("Failed to start the addon watcher", e);
            TridentWatcher.closeService();
            return false;
        }

        var watcher = new Thread(TridentWatcher::loop, THREAD_NAME);
        watcher.setDaemon(true);
        thread = watcher;
        watcher.start();
        TridentLogger.info("Watching {} and {} dev addon path(s) for changes (action: {})", folders.stream().map(Trident::display).collect(Collectors.joining(", ")), DEV_ROOTS.size(), Settings.get().getTridentWatchAction());

        return true;
    }

    /**
     * Stops the watcher and forgets the pending changes. It does nothing if the watcher does not run.
     */
    public static void stop() {
        Thread watcher;
        synchronized (TridentWatcher.class) {
            watcher = thread;
            if (watcher == null) {
                return;
            }

            thread = null;
            TridentWatcher.closeService();
        }

        watcher.interrupt();

        try {
            watcher.join(TimeUnit.SECONDS.toMillis(2));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        TridentLogger.info("Stopped watching addons for changes");
    }

    /**
     * @return {@code true} if the watcher runs
     */
    public static synchronized boolean isRunning() {
        return thread != null;
    }

    /**
     * Closes the watch service and clears the state of the watcher.
     */
    private static synchronized void closeService() {
        var watchService = service;
        service = null;

        if (watchService != null) {
            try {
                watchService.close();
            } catch (IOException e) {
                TridentLogger.debug("Failed to close the addon watch service", e);
            }
        }

        KEYS.clear();
        folders = List.of();
        DEV_ROOTS.clear();
        DEV_DIRECTORIES.clear();
        ANCHORS.clear();
        CHANGED_JARS.clear();
        devChanged = false;
    }

    /**
     * Takes the file events until the watch service closes. When changes are pending, it waits at most until the
     * debounce time ends, then acts on the changes.
     */
    private static void loop() {
        while (!Thread.currentThread().isInterrupted()) {
            var watchService = service;
            if (watchService == null) {
                return;
            }

            try {
                WatchKey key;
                if (TridentWatcher.hasPending()) {
                    var wait = DEBOUNCE_MILLIS - (System.currentTimeMillis() - TridentWatcher.lastEvent());
                    key = wait > 0 ? watchService.poll(wait, TimeUnit.MILLISECONDS) : null;
                    if (key == null) {
                        if (System.currentTimeMillis() - TridentWatcher.lastEvent() >= DEBOUNCE_MILLIS) {
                            TridentWatcher.flush();
                        }

                        continue;
                    }
                } else {
                    key = watchService.take();
                }

                TridentWatcher.handle(key);
            } catch (InterruptedException | ClosedWatchServiceException e) {
                return;
            } catch (RuntimeException e) {
                TridentLogger.error("The addon watcher failed to handle a change", e);
            }
        }
    }

    /**
     * Records the events of the key as pending changes, and registers new directories of the dev addon.
     *
     * @param key the signaled key
     */
    private static void handle(WatchKey key) {
        var directory = KEYS.get(key);
        for (var event : key.pollEvents()) {
            if (directory == null) {
                continue;
            }

            if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                TridentWatcher.overflow(directory);
                continue;
            }

            var path = directory.resolve((Path) event.context());
            if (ANCHORS.contains(directory) && event.kind() == StandardWatchEventKinds.ENTRY_CREATE && Files.isDirectory(path)) {
                TridentWatcher.created(path.toAbsolutePath().normalize());
            }

            if (folders.contains(directory)) {
                if (Trident.isAddonFileName(path.getFileName().toString())) {
                    TridentWatcher.markJar(path);
                }
            } else if (DEV_DIRECTORIES.contains(directory)) {
                if (event.kind() == StandardWatchEventKinds.ENTRY_CREATE && Files.isDirectory(path)) {
                    try {
                        TridentWatcher.registerTree(path);
                    } catch (IOException e) {
                        TridentLogger.warn("Failed to watch new dev addon directory " + path, e);
                    }
                }

                TridentWatcher.markDev();
            }
        }

        if (!key.reset()) {
            KEYS.remove(key);

            if (directory != null) {
                DEV_DIRECTORIES.remove(directory);
                ANCHORS.remove(directory);
            }
        }
    }

    /**
     * Watches the nearest existing folder above a dev root, so that the root is watched again when a build deletes
     * it and makes it again, and also when it does not exist yet.
     *
     * @param root the dev root
     * @throws IOException if the folder cannot be watched
     */
    private static void anchor(Path root) throws IOException {
        var anchor = root.toAbsolutePath().normalize().getParent();
        while (anchor != null && !Files.isDirectory(anchor)) {
            anchor = anchor.getParent();
        }

        if (anchor != null && ANCHORS.add(anchor)) {
            TridentWatcher.register(anchor);
        }
    }

    /**
     * Handles a folder that was made in an anchor folder. A dev root is watched again and counts as a change. A folder
     * on the way to a dev root becomes an anchor itself.
     *
     * @param folder the new folder
     */
    private static void created(Path folder) {
        for (var root : TridentWatcher.devPaths()) {
            var normalized = root.toAbsolutePath().normalize();
            try {
                if (normalized.equals(folder)) {
                    synchronized (TridentWatcher.class) {
                        DEV_ROOTS.add(root);
                    }

                    TridentWatcher.registerTree(normalized);
                    TridentWatcher.markDev();
                } else if (normalized.startsWith(folder)) {
                    TridentWatcher.anchor(normalized);

                    if (Files.isDirectory(normalized)) {
                        TridentWatcher.registerTree(normalized);
                        TridentWatcher.markDev();
                    }
                }
            } catch (IOException e) {
                TridentLogger.warn("Failed to watch the dev addon folder " + normalized, e);
            }
        }
    }

    /**
     * Handles lost events of a directory. For an addon folder, it marks every jar as changed. For the dev addon, it
     * marks the dev addon as changed.
     *
     * @param directory the directory that lost events
     */
    private static void overflow(Path directory) {
        if (!folders.contains(directory)) {
            TridentWatcher.markDev();
            return;
        }

        try (var files = Files.list(directory)) {
            files.filter(path -> Trident.isAddonFileName(path.getFileName().toString())).forEach(TridentWatcher::markJar);
        } catch (IOException e) {
            TridentLogger.warn("Failed to list " + directory + " after lost file events", e);
        }

        for (var addon : Trident.addons()) {
            addon.paths().stream().filter(path -> directory.equals(path.toAbsolutePath().normalize().getParent())).forEach(TridentWatcher::markJar);
        }
    }

    /**
     * Records a changed jar of an addon folder.
     *
     * @param jar the path of the jar
     */
    private static synchronized void markJar(Path jar) {
        CHANGED_JARS.add(jar.toAbsolutePath().normalize());
        lastEvent = System.currentTimeMillis();
    }

    /**
     * Records a change in the dev addon.
     */
    private static synchronized void markDev() {
        devChanged = true;
        lastEvent = System.currentTimeMillis();
    }

    /**
     * @return {@code true} if changes are pending
     */
    private static synchronized boolean hasPending() {
        return devChanged || !CHANGED_JARS.isEmpty();
    }

    /**
     * @return the time of the last file event in milliseconds
     */
    private static synchronized long lastEvent() {
        return lastEvent;
    }

    /**
     * Takes the pending changes and acts on them.
     */
    private static void flush() {
        List<Path> jars;
        boolean dev;
        synchronized (TridentWatcher.class) {
            jars = List.copyOf(CHANGED_JARS);
            dev = devChanged;
            CHANGED_JARS.clear();
            devChanged = false;
        }

        var changed = new LinkedHashMap<String, AddonContainer>();
        var sources = new HashMap<String, String>();
        for (var jar : jars) {
            var addon = TridentWatcher.addonOfJar(jar);
            var exists = Files.isRegularFile(jar);
            if (addon != null && exists) {
                changed.put(addon.id(), addon);
                sources.put(addon.id(), jar.getFileName().toString());
            } else if (addon != null) {
                var replacement = Trident.findJar(addon.id());
                if (replacement != null) {
                    changed.put(addon.id(), addon);
                    sources.put(addon.id(), jar.getFileName() + " -> " + replacement.getFileName());
                } else {
                    TridentLogger.info("File {} of addon {} was removed. Run '/atlantis trident unload {}' to remove the addon.", jar.getFileName(), addon.id(), addon.id());
                }
            } else if (exists && TridentWatcher.isAddonJar(jar)) {
                var id = Trident.idOfJar(jar);
                var loaded = id == null ? null : Trident.container(id);
                if (loaded == null) {
                    TridentWatcher.added(jar);
                } else if (Trident.rank(folders, jar) > Trident.rank(folders, loaded.paths().getFirst())) {
                    TridentLogger.info("Ignoring {}, because addon {} loads from {}, which comes first", Trident.describe(jar), loaded.id(), Trident.describe(loaded.paths().getFirst()));
                } else {
                    changed.put(loaded.id(), loaded);
                    sources.putIfAbsent(loaded.id(), "new file " + jar.getFileName());
                }
            }
        }

        changed.forEach((id, addon) -> TridentWatcher.changed(addon, sources.get(id)));

        if (dev) {
            var addon = TridentWatcher.devAddon();
            if (addon != null) {
                TridentWatcher.changed(addon, "dev addon paths");
            } else {
                TridentLogger.info("The dev addon paths changed, but no loaded addon loads from them");
            }
        }
    }

    /**
     * Runs the watch action for a changed addon.
     *
     * @param addon the changed addon
     * @param source what changed, for the log
     */
    private static void changed(AddonContainer addon, String source) {
        var action = Settings.get().getTridentWatchAction();
        if (action == Settings.TridentWatchAction.NOTIFY) {
            TridentLogger.info("Addon {} changed ({}). Run '/atlantis trident hotswap {}' or '/atlantis trident reload {}' to apply it.", addon.id(), source, addon.id(), addon.id());
            return;
        }

        if (!Settings.get().isTridentHotswapEnabled()) {
            TridentLogger.info("Addon {} changed ({}), but hotswap is off. Turn on 'trident_hotswap_enabled' to apply changes at runtime.", addon.id(), source);
            return;
        }

        TridentLogger.info("Addon {} changed ({}), running {}", addon.id(), source, action.name().toLowerCase());

        if (action == Settings.TridentWatchAction.RELOAD) {
            TridentWatcher.run(addon.id(), "reload", () -> AddonReloader.reload(addon.id(), false));
        } else {
            TridentWatcher.run(addon.id(), "hotswap", () -> AddonReloader.hotswap(addon.id()));
        }
    }

    /**
     * Loads a new jar of an addon folder.
     *
     * @param jar the path of the jar
     */
    private static void added(Path jar) {
        if (!Settings.get().isTridentHotswapEnabled()) {
            TridentLogger.info("New addon file {}, but hotswap is off. Restart the server or turn on 'trident_hotswap_enabled' to load it.", jar.getFileName());
            return;
        }

        TridentLogger.info("New addon file {}, loading it", jar.getFileName());
        TridentWatcher.run(jar.getFileName().toString(), "load", () -> AddonReloader.load(jar));
    }

    /**
     * Runs a change after the previous change of the same key completes, and logs its result.
     *
     * @param key the addon ID or the jar name that orders the changes
     * @param name the name of the change, for the log
     * @param change starts the change
     */
    private static void run(String key, String name, Supplier<CompletableFuture<AddonReloader.Result>> change) {
        RUNNING.compute(key, (__, previous) -> {
            var start = previous == null ? CompletableFuture.completedFuture(null) : previous.handle((result, err) -> null);
            return start.thenCompose(___ -> change.get()).whenComplete((result, err) -> TridentWatcher.log(key, name, result, err));
        });
    }

    /**
     * Logs the exception of a change, or the outcome of a change that has no messages. {@link AddonReloader} logs
     * the messages of a change itself.
     *
     * @param key the addon ID or the jar name
     * @param name the name of the change
     * @param result the result, or {@code null} if the change failed with an exception
     * @param err the exception, or {@code null}
     */
    private static void log(String key, String name, AddonReloader.@Nullable Result result, @Nullable Throwable err) {
        if (err != null) {
            TridentLogger.error("Failed to " + name + " " + key, err);
            return;
        }

        if (result != null && result.messages().isEmpty()) {
            TridentLogger.log(result.success() ? AtlantisLogger.Severity.INFO : AtlantisLogger.Severity.WARN,
                    "{}: {} {}", key, name, result.success() ? "done" : "failed");
        }
    }

    /**
     * Finds the loaded addon that loads from the jar, by path, or by file name in the same folder.
     *
     * @param jar the path of the jar
     * @return the addon, or {@code null} if no loaded addon loads from the jar
     */
    private static @Nullable AddonContainer addonOfJar(Path jar) {
        var name = jar.getFileName().toString();
        for (var addon : Trident.addons()) {
            for (var path : addon.paths()) {
                var normalized = path.toAbsolutePath().normalize();
                if (normalized.equals(jar) || (normalized.getFileName().toString().equals(name) && Objects.equals(normalized.getParent(), jar.getParent()))) {
                    return addon;
                }
            }
        }
        return null;
    }

    /**
     * Checks if a changed file can be an addon, with {@link Trident#isAddonFile(Path, boolean)}, so that changes to
     * mods in the mods folder are ignored.
     *
     * @param jar the absolute, normalized path of the file
     * @return {@code true} if the watcher acts on the file
     */
    private static boolean isAddonJar(Path jar) {
        return Trident.isAddonFile(jar, folders.indexOf(jar.toAbsolutePath().normalize().getParent()) != 0);
    }

    /**
     * Finds the loaded addon that loads from the paths of the {@value Trident#DEV_PROPERTY} system property.
     *
     * @return the dev addon, or {@code null} if no loaded addon loads from those paths
     */
    private static @Nullable AddonContainer devAddon() {
        var dev = new HashSet<>(TridentWatcher.devPaths());
        for (var addon : Trident.addons()) {
            for (var path : addon.paths()) {
                if (dev.contains(path.toAbsolutePath().normalize())) {
                    return addon;
                }
            }
        }
        return null;
    }

    /**
     * @return the normalized paths of the {@value Trident#DEV_PROPERTY} system property, or an empty list if it is
     *     not set
     */
    private static List<Path> devPaths() {
        var property = System.getProperty(Trident.DEV_PROPERTY);
        if (property == null || property.isBlank()) {
            return List.of();
        }
        return Arrays.stream(property.split(Pattern.quote(File.pathSeparator)))
                .filter(path -> !path.isBlank())
                .map(path -> Path.of(path).toAbsolutePath().normalize())
                .toList();
    }

    /**
     * Registers the directory with the watch service.
     *
     * @param directory the directory to watch
     * @throws IOException if the directory cannot be watched
     */
    private static void register(Path directory) throws IOException {
        var watchService = service;
        if (watchService == null) {
            return;
        }

        var key = directory.register(watchService, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_DELETE, StandardWatchEventKinds.ENTRY_MODIFY);
        KEYS.put(key, directory);
    }

    /**
     * Registers the directory and all its subdirectories with the watch service. It skips {@code .cache}
     * directories.
     *
     * @param root the directory to watch
     * @throws IOException if a directory cannot be read or watched
     */
    private static void registerTree(Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {

            /**
             * Registers the directory, or skips it if it is a {@code .cache} directory.
             *
             * @param directory the directory
             * @param attributes the attributes of the directory
             * @return {@link FileVisitResult#CONTINUE}, or {@link FileVisitResult#SKIP_SUBTREE} for a {@code .cache}
             *     directory
             * @throws IOException if the directory cannot be watched
             */
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) throws IOException {
                if (directory.getFileName() != null && directory.getFileName().toString().equals(CACHE_DIRECTORY)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }

                var normalized = directory.toAbsolutePath().normalize();
                TridentWatcher.register(normalized);
                DEV_DIRECTORIES.add(normalized);

                return FileVisitResult.CONTINUE;
            }
        });
    }
}
