package de.waterdu.atlantis.util.bootstrap;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.file.auto.BasicConfiguration;
import de.waterdu.atlantis.file.auto.BasicData;
import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.trident.TineOwnership;
import de.waterdu.atlantis.trident.TridentHost;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.ui.api.PageKey;
import de.waterdu.atlantis.util.java.ExceptionUtils;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Finds annotated classes at startup and calls the {@link Entrypoint} methods of {@link Bootstrapped} classes.
 */
public final class Bootstrapper {

    private static final AtomicBoolean BOOTSTRAPPED = new AtomicBoolean(false);
    private static final Comparator<AnnotatedClass> BOOTSTRAPPED_ORDER = Comparator
            .comparingInt((AnnotatedClass annotated) -> Bootstrapper.rank(annotated.clazz()))
            .thenComparingInt(annotated -> ((Bootstrapped) annotated.annotation()).value().ordinal())
            .thenComparing(annotated -> annotated.clazz().getName());
    private static final List<AnnotatedClass> NO_ANNOTATED_CLASSES = List.of();

    private static final List<Class<? extends Annotation>> ANNOTATIONS = List.of(
            Bootstrapped.class,
            BasicConfiguration.class,
            BasicData.class,
            FileBackedObject.class,
            PageKey.class
    );
    private static final Set<Class<? extends Annotation>> CONFIG_ANNOTATIONS = Set.of(
            BasicConfiguration.class,
            BasicData.class,
            FileBackedObject.class
    );
    private static final Map<Class<? extends Annotation>, List<AnnotatedClass>> ANNOTATED_CLASSES = new HashMap<>();
    private static final Map<String, List<AnnotatedClass>> TINE_CLASSES = new HashMap<>();
    private static final List<Runnable> CHANGE_LISTENERS = new CopyOnWriteArrayList<>();

    private Bootstrapper() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Clears the found classes and resets Trident, so that {@link #bootstrap(ModLoaderDelegate)} can run again.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        ANNOTATED_CLASSES.clear();
        TINE_CLASSES.clear();
        BOOTSTRAPPED.set(false);
        Trident.resetForTesting();
        Bootstrapper.changed();
    }

    /**
     * Adds a listener that runs each time the found classes change: after the startup scan, and when the classes of
     * a Tine are added or removed. This happens on each Tine load, reload, reinit and unload. The listener runs on
     * the thread that made the change, outside of any lock of the Bootstrapper.
     *
     * @param listener the listener to run
     */
    public static void onChange(Runnable listener) {
        CHANGE_LISTENERS.add(listener);
    }

    /**
     * Finds no classes before {@link #bootstrap(ModLoaderDelegate)} runs.
     */
    public static void forEachAnnotatedClass(Class<? extends Annotation> annotation, Consumer<AnnotatedClass> forEach) {
        List<AnnotatedClass> annotated;
        synchronized (ANNOTATED_CLASSES) {
            annotated = List.copyOf(ANNOTATED_CLASSES.getOrDefault(annotation, NO_ANNOTATED_CLASSES));
        }

        annotated.forEach(forEach);
    }

    /**
     * Removes the found classes that the Tine owns, or that {@link #addTine(String, Map, ClassLoader)} added for it.
     *
     * @param tineId the ID of the Tine
     * @return the number of removed entries
     */
    public static int removeTine(String tineId) {
        var removed = 0;
        synchronized (ANNOTATED_CLASSES) {
            var added = TINE_CLASSES.remove(tineId);
            for (var annotated : ANNOTATED_CLASSES.values()) {
                var before = annotated.size();
                annotated.removeIf(entry -> (added != null && added.contains(entry)) || tineId.equals(TineOwnership.ownerOf(entry.clazz())));
                removed += before - annotated.size();
            }

            ANNOTATED_CLASSES.values().removeIf(List::isEmpty);
        }

        Bootstrapper.changed();
        return removed;
    }

    /**
     * Counts the found classes that the Tine owns, or that {@link #addTine(String, Map, ClassLoader)} added for it.
     *
     * @param tineId the ID of the Tine
     * @return the number of entries of the Tine
     */
    public static int countOwnedBy(String tineId) {
        synchronized (ANNOTATED_CLASSES) {
            var added = TINE_CLASSES.getOrDefault(tineId, NO_ANNOTATED_CLASSES);
            var count = 0;
            for (var annotated : ANNOTATED_CLASSES.values()) {
                for (var entry : annotated) {
                    if (added.contains(entry) || tineId.equals(TineOwnership.ownerOf(entry.clazz()))) {
                        count++;
                    }
                }
            }
            return count;
        }
    }

    /**
     * Adds the annotated classes of a new generation of the Tine to the found classes. Then it calls the
     * {@link Entrypoint} methods of only the new {@link Bootstrapped} classes, in {@link Bootstrapped} order, as the
     * Tine. It does not register the configs. Give {@link TineBootstrap#configClasses()} to the config finder for
     * that.
     *
     * @param tineId the ID of the Tine
     * @param classNames the binary names of the annotated classes of the new generation, by annotation
     * @param classLoader the class loader that loads the classes
     * @return the added classes and the failures of the entrypoints
     */
    public static TineBootstrap addTine(String tineId, Map<Class<? extends Annotation>, ? extends Collection<String>> classNames, ClassLoader classLoader) {
        var added = new LinkedHashMap<Class<? extends Annotation>, List<AnnotatedClass>>();
        var failures = new ArrayList<Throwable>();
        for (var entry : classNames.entrySet()) {
            var annotation = entry.getKey();
            for (var className : entry.getValue()) {
                Class<?> clazz;
                try {
                    clazz = Class.forName(className, false, classLoader);
                } catch (ClassNotFoundException | LinkageError e) {
                    AtlantisLogger.error("Failed to load annotated class " + className + " of Tine " + tineId, e);
                    failures.add(e);
                    continue;
                }

                var instance = clazz.getAnnotation(annotation);
                if (instance != null) {
                    added.computeIfAbsent(annotation, k -> new ArrayList<>()).add(new AnnotatedClass(clazz, instance));
                }
            }
        }

        synchronized (ANNOTATED_CLASSES) {
            var owned = TINE_CLASSES.computeIfAbsent(tineId, k -> new ArrayList<>());
            added.forEach((annotation, annotated) -> {
                ANNOTATED_CLASSES.computeIfAbsent(annotation, k -> new ArrayList<>()).addAll(annotated);
                owned.addAll(annotated);
            });

            var bootstrapped = ANNOTATED_CLASSES.get(Bootstrapped.class);
            if (bootstrapped != null) {
                bootstrapped.sort(Bootstrapper.BOOTSTRAPPED_ORDER);
            }
        }

        Bootstrapper.changed();

        var entrypoints = new ArrayList<>(added.getOrDefault(Bootstrapped.class, NO_ANNOTATED_CLASSES));
        entrypoints.sort(Bootstrapper.BOOTSTRAPPED_ORDER);
        TineOwnership.runAs(tineId, () -> {
            for (var annotated : entrypoints) {
                Bootstrapper.invokeStatic(annotated.clazz(), Entrypoint.class, failures);
            }
        });

        return new TineBootstrap(added, failures);
    }

    /**
     * Scans for annotated classes and calls every {@link Entrypoint} method, in the order of {@link #rank(Class)},
     * then {@link Bootstrapped#value()}, then the class name. The classes of each Tine are recorded for the Tine, so
     * that {@link #removeTine(String)} finds them after a hotswap removed their names. A Tine class that cannot be
     * loaded is logged as an error. Only the first call has an effect.
     */
    public static void bootstrap(ModLoaderDelegate loader) {
        if (BOOTSTRAPPED.getAndSet(true)) {
            return;
        }

        var discovery = Bootstrapper.discoverTines(loader);
        Trident.reportDeferredMixinConfigs();

        var classLoader = discovery.classLoader();
        var scanned = new HashMap<>(loader.scanAnnotatedClasses(ANNOTATIONS));

        var tineClasses = new HashSet<String>();
        discovery.classes().values().forEach(tineClasses::addAll);
        discovery.classes().forEach((annotation, names) -> scanned.merge(annotation, names, (first, second) -> {
            var merged = new ArrayList<>(first);
            merged.addAll(second);
            return merged;
        }));

        for (var entry : scanned.entrySet()) {
            var annotation = entry.getKey();
            for (var className : entry.getValue()) {
                Class<?> clazz;
                try {
                    clazz = Class.forName(className, false, classLoader);
                } catch (ClassNotFoundException | LinkageError e) {
                    if (tineClasses.contains(className)) {
                        AtlantisLogger.error("Skipping annotated class {} of a Tine, it cannot be loaded: {}", className, e.toString());
                    } else {
                        AtlantisLogger.debug("Skipping annotated class {}: {}", className, e.toString());
                    }

                    continue;
                }

                var instance = clazz.getAnnotation(annotation);
                if (instance != null) {
                    var annotated = new AnnotatedClass(clazz, instance);
                    ANNOTATED_CLASSES.computeIfAbsent(annotation, k -> new ArrayList<>()).add(annotated);

                    if (tineClasses.contains(className)) {
                        var owner = TineOwnership.ownerOf(clazz);
                        if (owner != null) {
                            TINE_CLASSES.computeIfAbsent(owner, k -> new ArrayList<>()).add(annotated);
                        }
                    }
                }
            }
        }

        var bootstrapped = ANNOTATED_CLASSES.get(Bootstrapped.class);
        if (bootstrapped != null) {
            bootstrapped.sort(Bootstrapper.BOOTSTRAPPED_ORDER);
        }

        Bootstrapper.changed();

        Bootstrapper.forEachAnnotatedClass(Bootstrapped.class, annotated -> Bootstrapper.invokeStatic(annotated.clazz(), Entrypoint.class));
    }

    /**
     * Only the first call discovers Tines. Later calls return the same result.
     */
    public static Trident.Discovery discoverTines(TridentHost host) {
        return Trident.discover(host, ANNOTATIONS);
    }

    /**
     * Makes a failed early discovery final for this launch: later calls of {@link #discoverTines(TridentHost)} return
     * no Tines and do not discover again. NeoForge calls this when the discovery that Mixin's first config select
     * starts throws.
     *
     * @param host the host of the failed discovery
     * @param error the error of the discovery
     */
    public static void discoveryFailed(TridentHost host, Throwable error) {
        Trident.discoveryFailed(host, ANNOTATIONS, error);
    }

    /**
     * Gives {@link Mods} the first place and {@link Trident}, which runs the barbs of the Tines, the second, so that
     * every other entrypoint can use the mod loader and the Tines. All other classes share the third place.
     *
     * @param clazz the bootstrapped class
     * @return the rank of the class, lower runs first
     */
    private static int rank(Class<?> clazz) {
        if (clazz == Mods.class) {
            return 0;
        }
        return clazz == Trident.class ? 1 : 2;
    }

    /**
     * Runs the change listeners. It logs what a listener throws and continues with the next listener.
     */
    private static void changed() {
        for (var listener : CHANGE_LISTENERS) {
            try {
                listener.run();
            } catch (RuntimeException e) {
                AtlantisLogger.error("A Bootstrapper change listener failed", e);
            }
        }
    }

    /**
     * Calls every static method of the class that has the annotation and takes no parameters. It logs and skips other
     * annotated methods. It logs exceptions and continues with the next method.
     */
    public static void invokeStatic(Class<?> clazz, Class<? extends Annotation> annotation) {
        Bootstrapper.invokeStatic(clazz, annotation, new ArrayList<>());
    }

    /**
     * Calls every static method of the class that has the annotation and takes no parameters. It logs and skips other
     * annotated methods. It logs exceptions, adds them to the failures, and continues with the next method.
     *
     * @param clazz the class
     * @param annotation the annotation of the methods to call
     * @param failures receives the exceptions that the methods throw
     */
    public static void invokeStatic(Class<?> clazz, Class<? extends Annotation> annotation, List<Throwable> failures) {
        for (var method : clazz.getDeclaredMethods()) {
            if (!method.isAnnotationPresent(annotation)) {
                continue;
            }

            if (!Modifier.isStatic(method.getModifiers()) || method.getParameterCount() != 0) {
                AtlantisLogger.warn("Skipping @{} method {}#{}, it must be static and take no parameters", annotation.getSimpleName(), clazz.getName(), method.getName());
                continue;
            }

            try {
                method.setAccessible(true);
                method.invoke(null);
            } catch (InvocationTargetException e) {
                AtlantisLogger.error("Failed to invoke @" + annotation.getSimpleName() + " method " + clazz.getName() + "#" + method.getName(), e.getCause());
                failures.add(e.getCause());
                continue;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                AtlantisLogger.error("Failed to invoke @" + annotation.getSimpleName() + " method " + clazz.getName() + "#" + method.getName(), e);
                failures.add(e);
                continue;
            }

            AtlantisLogger.debug("Invoked @{} method {}#{}", annotation.getSimpleName(), clazz.getName(), method.getName());
        }
    }

    /**
     * Holds what {@link #addTine(String, Map, ClassLoader)} added for a new generation of a Tine.
     *
     * @param classes the added annotated classes, by annotation
     * @param failures the exceptions of classes that did not load and of entrypoints that failed
     */
    public record TineBootstrap(Map<Class<? extends Annotation>, List<AnnotatedClass>> classes, List<Throwable> failures) {

        /**
         * @return the added classes that have a config annotation, without duplicates
         */
        public List<Class<?>> configClasses() {
            var configs = new ArrayList<Class<?>>();
            this.classes.forEach((annotation, annotated) -> {
                if (CONFIG_ANNOTATIONS.contains(annotation)) {
                    for (var entry : annotated) {
                        if (!configs.contains(entry.clazz())) {
                            configs.add(entry.clazz());
                        }
                    }
                }
            });
            return configs;
        }

        /**
         * @return {@code true} if no class failed to load and no entrypoint failed
         */
        public boolean successful() {
            return this.failures.isEmpty();
        }
    }
}
