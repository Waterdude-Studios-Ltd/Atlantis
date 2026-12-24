package de.waterdu.atlantis.mod.impl.neoforge;

import cpw.mods.cl.ModuleClassLoader;
import cpw.mods.modlauncher.Launcher;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonSource;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSigner;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads addon classes on NeoForge. It is a child of the class loader of Atlantis. It reads classes and resources from
 * the current {@link AddonSource} of each addon, so an addon can get a new generation, and classes that are not loaded
 * yet then resolve to the new bytes. Addons can also be added and removed at runtime.
 */
public final class TridentClassLoader extends ClassLoader {

    private static final String PATH_KEY = "path:";
    private static volatile @Nullable TridentClassLoader instance;

    static {
        ClassLoader.registerAsParallelCapable();
    }

    private final Object lock = new Object();
    private final Map<Path, ProtectionDomain> domains = new ConcurrentHashMap<>();
    private volatile Map<String, AddonSource> sources = Map.of();
    private volatile boolean fallbackInstalled;

    /**
     * Creates the loader. Use {@link #install}.
     *
     * @param parent the parent class loader
     */
    private TridentClassLoader(ClassLoader parent) {
        super("trident", parent);
    }

    /**
     * Gets the loader that {@link #install} created.
     *
     * @return the loader, or {@code null} if it is not installed
     */
    public static @Nullable TridentClassLoader instance() {
        return instance;
    }

    /**
     * Makes the classes in the jars and directories loadable. The first call creates the loader and also sets it as
     * the fallback of {@code parent}, so that other mods can resolve addon classes. This only occurs if {@code parent}
     * is a {@link ModuleClassLoader}. Later calls add the paths to the same loader.
     *
     * @param jars the jars and directories of the addons. Each jar is a source of its own until
     *     {@link #update(AddonContainer)} replaces it with the source of its addon. A directory gets no source until
     *     then, because only the source of its addon excludes the client classes in it on a dedicated server.
     * @param parent the parent class loader
     * @return the loader
     */
    public static ClassLoader install(List<Path> jars, ClassLoader parent) {
        TridentClassLoader loader;
        synchronized (TridentClassLoader.class) {
            loader = instance;
            if (loader == null) {
                loader = new TridentClassLoader(parent);

                if (parent instanceof ModuleClassLoader moduleClassLoader) {
                    moduleClassLoader.setFallbackClassLoader(new Fallback(loader, Launcher.class.getClassLoader()));
                    loader.fallbackInstalled = true;
                } else {
                    TridentLogger.warn("Atlantis was not loaded by a module classloader, other mods won't be able to resolve addon classes");
                }

                instance = loader;
            }
        }

        loader.addPaths(jars);
        return loader;
    }

    /**
     * Sets the source of an addon to its current generation. A dev addon is served from the snapshot of its generation,
     * so that classes that load later get the bytes that Trident checked, not newer files from disk. It also removes
     * the sources of the paths of the source that {@link #install} added. If the addon has no source yet, it is added
     * after the other addons.
     *
     * @param container the addon with its current generation
     */
    public void update(AddonContainer container) {
        synchronized (this.lock) {
            var updated = new LinkedHashMap<>(this.sources);
            for (var path : container.source().paths()) {
                updated.remove(PATH_KEY + path);
            }

            updated.put(container.id(), container.source().snapshot());
            this.sources = Collections.unmodifiableMap(updated);
        }
    }

    /**
     * Removes the source of an addon. Its classes that are loaded stay loaded.
     *
     * @param id the ID of the addon
     */
    public void remove(String id) {
        synchronized (this.lock) {
            var updated = new LinkedHashMap<>(this.sources);
            updated.remove(id);
            this.sources = Collections.unmodifiableMap(updated);
        }
    }

    /**
     * Adds a source for each jar that has none yet. Directories are left out: Trident gives the source of their addon
     * to {@link #update(AddonContainer)} at once, and only that source excludes the client classes of the addon on a
     * dedicated server. A jar is a shadow copy that has no client classes there.
     *
     * @param paths the jars and directories
     */
    private void addPaths(List<Path> paths) {
        synchronized (this.lock) {
            var updated = new LinkedHashMap<>(this.sources);
            for (var path : paths) {
                if (Files.isRegularFile(path) && this.sources.values().stream().noneMatch(source -> source.paths().contains(path))) {
                    updated.putIfAbsent(PATH_KEY + path, AddonSource.of(List.of(path), 1));
                }
            }

            this.sources = Collections.unmodifiableMap(updated);
        }
    }

    /**
     * Loads a class. When this loader is the fallback of the module class loader, it asks the module class loader
     * without taking its own lock. The module class loader asks the fallback for addon classes, which takes the lock of
     * this loader, so every thread takes the locks in the same order and two threads that load the same addon class
     * cannot deadlock.
     *
     * @param name the binary name of the class
     * @param resolve {@code true} to link the class
     * @return the loaded class
     * @throws ClassNotFoundException if no loader has the class
     */
    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (this.fallbackInstalled) {
            return this.getParent().loadClass(name);
        }
        return super.loadClass(name, resolve);
    }

    /**
     * Defines a class from the first source that has it.
     *
     * @param name the binary name of the class
     * @return the defined class
     * @throws ClassNotFoundException if no source has the class
     */
    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        var entry = AddonSource.entryName(name);
        for (var source : this.sources.values()) {
            var bytes = source.read(entry);
            if (bytes != null) {
                var origin = Objects.requireNonNull(source.origin(entry));
                return this.defineClass(name, bytes, 0, bytes.length, this.domain(origin));
            }
        }

        throw new ClassNotFoundException(name);
    }

    /**
     * Finds a resource in the first source that has it.
     *
     * @param name the name of the resource
     * @return the URL of the resource, or {@code null} if no source has it
     */
    @Override
    protected @Nullable URL findResource(String name) {
        for (var source : this.sources.values()) {
            var url = source.url(name);
            if (url != null) {
                return url;
            }
        }
        return null;
    }

    /**
     * Finds a resource in every source that has it.
     *
     * @param name the name of the resource
     * @return the URLs of the resource in source order
     */
    @Override
    protected Enumeration<URL> findResources(String name) {
        var urls = new ArrayList<URL>();
        for (var source : this.sources.values()) {
            urls.addAll(source.urls(name));
        }
        return Collections.enumeration(urls);
    }

    /**
     * Gets the protection domain for classes from a jar or directory. It is created once per path.
     *
     * @param origin the jar or directory
     * @return the protection domain, whose code source is the URL of the path
     */
    private ProtectionDomain domain(Path origin) {
        return this.domains.computeIfAbsent(origin, path -> {
            URL url;
            try {
                url = path.toUri().toURL();
            } catch (MalformedURLException e) {
                url = null;
            }
            return new ProtectionDomain(new CodeSource(url, (CodeSigner[]) null), null, this, null);
        });
    }

    /**
     * Finds a class in the addon sources only, without asking the parent.
     *
     * @param name the binary name of the class
     * @return the loaded class
     * @throws ClassNotFoundException if no addon source has the class
     */
    private Class<?> findOwnClass(String name) throws ClassNotFoundException {
        synchronized (this.getClassLoadingLock(name)) {
            var loaded = this.findLoadedClass(name);
            return loaded != null ? loaded : this.findClass(name);
        }
    }

    /**
     * Serves as the fallback of a {@link ModuleClassLoader}. It looks in the addon sources first, then asks the
     * previous fallback.
     */
    private static final class Fallback extends ClassLoader {

        static {
            ClassLoader.registerAsParallelCapable();
        }

        private final TridentClassLoader trident;
        private final ClassLoader previous;

        /**
         * Creates the fallback.
         *
         * @param trident the loader of the addon classes
         * @param previous the loader to ask when the addon sources do not have a class or resource
         */
        private Fallback(TridentClassLoader trident, ClassLoader previous) {
            super("trident-fallback", null);
            this.trident = trident;
            this.previous = previous;
        }

        /**
         * Loads the class from the addon sources, or from the previous loader if they do not have it.
         *
         * @param name the binary name of the class
         * @param resolve not used
         * @return the loaded class
         * @throws ClassNotFoundException if the previous loader also does not find the class
         */
        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            try {
                return this.trident.findOwnClass(name);
            } catch (ClassNotFoundException e) {
                return this.previous.loadClass(name);
            }
        }

        /**
         * Finds the resource in the addon sources, or in the previous loader if they do not have it.
         *
         * @param name the name of the resource
         * @return the URL of the resource, or {@code null} if no loader has it
         */
        @Override
        public URL getResource(String name) {
            var resource = this.trident.findResource(name);
            return resource != null ? resource : this.previous.getResource(name);
        }

        /**
         * Finds the resources in the addon sources. Only if they have none, it asks the previous loader.
         *
         * @param name the name of the resources
         * @return the URLs of the resources
         * @throws IOException if an I/O error occurs
         */
        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            var resources = this.trident.findResources(name);
            return resources.hasMoreElements() ? resources : this.previous.getResources(name);
        }
    }
}
