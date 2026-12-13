package de.waterdu.atlantis.trident;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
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
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Watches the Tine folders of {@link Trident#folders()} and the paths of the dev Tine, and changes the Tines when their
 * files change. It waits until no file changed for {@value #DEBOUNCE_MILLIS} milliseconds, because a build writes many
 * files. In the mods folder, it acts only on Tine jars ({@link Trident#isModsFolderTine(Path)}) and on the jars of
 * loaded Tines.
 * <ul>
 *     <li>A new jar in a Tine folder is loaded with {@link TineReloader#load(Path)}.</li>
 *     <li>A removed jar is only logged. Use {@code /atlantis trident unload} to remove the Tine.</li>
 *     <li>A changed jar or a change in the dev Tine runs the action of {@link Settings#getTridentWatchAction()}.</li>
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
     * Tine folders of {@link Trident#folders()} (without their subfolders) and each directory of the dev Tine with its
     * subdirectories.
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
            TridentLogger.error("Failed to start the Tine watcher", e);
            TridentWatcher.closeService();
            return false;
        }

        var watcher = new Thread(TridentWatcher::loop, THREAD_NAME);
        watcher.setDaemon(true);
        thread = watcher;
        watcher.start();
        TridentLogger.info("Watching {} and {} dev Tine path(s) for changes (action: {})", folders.stream().map(Trident::display).collect(Collectors.joining(", ")), DEV_ROOTS.size(), Settings.get().getTridentWatchAction());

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

        TridentLogger.info("Stopped watching Tines for changes");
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
                TridentLogger.debug("Failed to close the Tine watch service", e);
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
                TridentLogger.error("The Tine watcher failed to handle a change", e);
            }
        }
    }

    /**
     * Records the events of the key as pending changes, and registers new directories of the dev Tine.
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
                if (path.getFileName().toString().endsWith(".jar")) {
                    TridentWatcher.markJar(path);
                }
            } else if (DEV_DIRECTORIES.contains(directory)) {
                if (event.kind() == StandardWatchEventKinds.ENTRY_CREATE && Files.isDirectory(path)) {
                    try {
                        TridentWatcher.registerTree(path);
                    } catch (IOException e) {
                        TridentLogger.warn("Failed to watch new dev Tine directory " + path, e);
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
                TridentLogger.warn("Failed to watch the dev Tine folder " + normalized, e);
            }
        }
    }

    /**
     * Handles lost events of a directory. For a Tine folder, it marks every jar as changed. For the dev Tine, it marks
     * the dev Tine as changed.
     *
     * @param directory the directory that lost events
     */
    private static void overflow(Path directory) {
        if (!folders.contains(directory)) {
            TridentWatcher.markDev();
            return;
        }

        try (var files = Files.list(directory)) {
            files.filter(path -> path.getFileName().toString().endsWith(".jar")).forEach(TridentWatcher::markJar);
        } catch (IOException e) {
            TridentLogger.warn("Failed to list " + directory + " after lost file events", e);
        }

        for (var tine : Trident.tines()) {
            tine.paths().stream().filter(path -> directory.equals(path.toAbsolutePath().normalize().getParent())).forEach(TridentWatcher::markJar);
        }
    }

    /**
     * Records a changed jar of a Tine folder.
     *
     * @param jar the path of the jar
     */
    private static synchronized void markJar(Path jar) {
        CHANGED_JARS.add(jar.toAbsolutePath().normalize());
        lastEvent = System.currentTimeMillis();
    }

    /**
     * Records a change in the dev Tine.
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

        var changed = new LinkedHashMap<String, TineContainer>();
        var sources = new HashMap<String, String>();
        for (var jar : jars) {
            var tine = TridentWatcher.tineOfJar(jar);
            var exists = Files.isRegularFile(jar);
            if (tine.isPresent() && exists) {
                changed.put(tine.get().id(), tine.get());
                sources.put(tine.get().id(), jar.getFileName().toString());
            } else if (tine.isPresent()) {
                var replacement = Trident.findJar(tine.get().id());
                if (replacement.isPresent()) {
                    changed.put(tine.get().id(), tine.get());
                    sources.put(tine.get().id(), jar.getFileName() + " -> " + replacement.get().getFileName());
                } else {
                    TridentLogger.info("Jar {} of Tine {} was removed. Run '/atlantis trident unload {}' to remove the Tine.", jar.getFileName(), tine.get().id(), tine.get().id());
                }
            } else if (exists && TridentWatcher.isTineJar(jar)) {
                var loaded = Trident.idOfJar(jar).flatMap(Trident::container);
                if (loaded.isEmpty()) {
                    TridentWatcher.added(jar);
                } else if (TridentWatcher.folderIndex(jar) > TridentWatcher.folderIndex(loaded.get().paths().getFirst())) {
                    TridentLogger.info("Ignoring {}, because Tine {} loads from {}, whose folder comes first", Trident.describe(jar), loaded.get().id(), Trident.describe(loaded.get().paths().getFirst()));
                } else {
                    changed.put(loaded.get().id(), loaded.get());
                    sources.putIfAbsent(loaded.get().id(), "new jar " + jar.getFileName());
                }
            }
        }

        changed.forEach((id, tine) -> TridentWatcher.changed(tine, sources.get(id)));

        if (dev) {
            var tine = TridentWatcher.devTine();
            if (tine.isPresent()) {
                TridentWatcher.changed(tine.get(), "dev Tine paths");
            } else {
                TridentLogger.info("The dev Tine paths changed, but no loaded Tine loads from them");
            }
        }
    }

    /**
     * Runs the watch action for a changed Tine.
     *
     * @param tine the changed Tine
     * @param source what changed, for the log
     */
    private static void changed(TineContainer tine, String source) {
        var action = Settings.get().getTridentWatchAction();
        if (action == Settings.TridentWatchAction.NOTIFY) {
            TridentLogger.info("Tine {} changed ({}). Run '/atlantis trident hotswap {}' or '/atlantis trident reload {}' to apply it.", tine.id(), source, tine.id(), tine.id());
            return;
        }

        if (!Settings.get().isTridentHotswapEnabled()) {
            TridentLogger.info("Tine {} changed ({}), but hotswap is off. Turn on 'tridentHotswapEnabled' to apply changes at runtime.", tine.id(), source);
            return;
        }

        TridentLogger.info("Tine {} changed ({}), running {}", tine.id(), source, action.name().toLowerCase());

        if (action == Settings.TridentWatchAction.RELOAD) {
            TridentWatcher.run(tine.id(), "reload", () -> TineReloader.reload(tine.id(), false));
        } else {
            TridentWatcher.run(tine.id(), "hotswap", () -> TineReloader.hotswap(tine.id()));
        }
    }

    /**
     * Loads a new jar of a Tine folder.
     *
     * @param jar the path of the jar
     */
    private static void added(Path jar) {
        if (!Settings.get().isTridentHotswapEnabled()) {
            TridentLogger.info("New Tine jar {}, but hotswap is off. Restart the server or turn on 'tridentHotswapEnabled' to load it.", jar.getFileName());
            return;
        }

        TridentLogger.info("New Tine jar {}, loading it", jar.getFileName());
        TridentWatcher.run(jar.getFileName().toString(), "load", () -> TineReloader.load(jar));
    }

    /**
     * Runs a change after the previous change of the same key completes, and logs its result.
     *
     * @param key the Tine ID or the jar name that orders the changes
     * @param name the name of the change, for the log
     * @param change starts the change
     */
    private static void run(String key, String name, Supplier<CompletableFuture<TineReloader.Result>> change) {
        RUNNING.compute(key, (__, previous) -> {
            var start = previous == null ? CompletableFuture.completedFuture(null) : previous.handle((result, err) -> null);
            return start.thenCompose(___ -> change.get()).whenComplete((result, err) -> TridentWatcher.log(key, name, result, err));
        });
    }

    /**
     * Logs the exception of a change, or the outcome of a change that has no messages. {@link TineReloader} logs
     * the messages of a change itself.
     *
     * @param key the Tine ID or the jar name
     * @param name the name of the change
     * @param result the result, or {@code null} if the change failed with an exception
     * @param err the exception, or {@code null}
     */
    private static void log(String key, String name, TineReloader.@Nullable Result result, @Nullable Throwable err) {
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
     * Finds the loaded Tine that loads from the jar, by path, or by file name in the same folder.
     *
     * @param jar the path of the jar
     * @return the Tine, or an empty optional if no loaded Tine loads from the jar
     */
    private static Optional<TineContainer> tineOfJar(Path jar) {
        var name = jar.getFileName().toString();
        for (var tine : Trident.tines()) {
            for (var path : tine.paths()) {
                var normalized = path.toAbsolutePath().normalize();
                if (normalized.equals(jar) || (normalized.getFileName().toString().equals(name) && Objects.equals(normalized.getParent(), jar.getParent()))) {
                    return Optional.of(tine);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Checks if a changed jar can be a Tine. Every jar in the Trident folder can. In the mods folder, only a jar that
     * passes {@link Trident#isModsFolderTine(Path)} can, so that changes to mods are ignored.
     *
     * @param jar the absolute, normalized path of the jar
     * @return {@code true} if the watcher acts on the jar
     */
    private static boolean isTineJar(Path jar) {
        return TridentWatcher.folderIndex(jar) == 0 || Trident.isModsFolderTine(jar);
    }

    /**
     * @param jar the path of a jar
     * @return the index of the folder of the jar in {@link Trident#folders()}, or the number of folders if the jar is
     *     in none of them
     */
    private static int folderIndex(Path jar) {
        var current = folders;
        var index = current.indexOf(jar.toAbsolutePath().normalize().getParent());
        return index < 0 ? current.size() : index;
    }

    /**
     * Finds the loaded Tine that loads from the paths of the {@value Trident#DEV_PROPERTY} system property.
     *
     * @return the dev Tine, or an empty optional if no loaded Tine loads from those paths
     */
    private static Optional<TineContainer> devTine() {
        var dev = new HashSet<>(TridentWatcher.devPaths());
        for (var tine : Trident.tines()) {
            for (var path : tine.paths()) {
                if (dev.contains(path.toAbsolutePath().normalize())) {
                    return Optional.of(tine);
                }
            }
        }
        return Optional.empty();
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
