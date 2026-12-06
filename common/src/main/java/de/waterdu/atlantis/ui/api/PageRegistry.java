package de.waterdu.atlantis.ui.api;

import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.ResourceLocationException;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Gives access to the {@link Page} classes that have a {@link PageKey}, by their keys. The Bootstrapper finds these
 * classes at the init of each mod and Tine, and removes the classes of a Tine when the Tine is torn down. This
 * registry caches the classes that the Bootstrapper found, and clears the cache each time they change, which
 * includes each Tine load, reload, reinit and unload. If two classes have the same key, the first class that the
 * Bootstrapper found is used.
 */
public final class PageRegistry {

    private static @Nullable Snapshot snapshot;

    static {
        Bootstrapper.onChange(PageRegistry::invalidate);
    }

    private PageRegistry() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the page class that has the key.
     *
     * @param key the key of the page
     * @return the page class, or an empty optional if no page class has the key
     */
    public static Optional<Class<? extends Page>> get(Key<Page> key) {
        return Optional.ofNullable(PageRegistry.snapshot().pages().get(key));
    }

    /**
     * Gets the keys of the found page classes.
     *
     * @return the keys, sorted by their resource locations
     */
    public static List<Key<Page>> keys() {
        return PageRegistry.snapshot().keys();
    }

    /**
     * Reads the key from the {@link PageKey} of the class. It does not check that the Bootstrapper found the class.
     *
     * @param clazz the page class
     * @return the key, or {@code null} if the class has no valid {@link PageKey}
     */
    public static @Nullable Key<Page> keyOf(Class<?> clazz) {
        var annotation = clazz.getAnnotation(PageKey.class);
        if (annotation == null) {
            return null;
        }

        try {
            return Key.of(annotation.value());
        } catch (ResourceLocationException e) {
            return null;
        }
    }

    /**
     * Clears the cache, so that the next access reads the classes from the Bootstrapper again.
     */
    private static synchronized void invalidate() {
        PageRegistry.snapshot = null;
    }

    /**
     * Gets the cached page classes, and reads them from the Bootstrapper if the cache is clear.
     *
     * @return the cached page classes
     */
    private static synchronized Snapshot snapshot() {
        var current = PageRegistry.snapshot;
        if (current == null) {
            current = PageRegistry.read();
            PageRegistry.snapshot = current;
        }
        return current;
    }

    /**
     * Reads the found page classes from the Bootstrapper.
     *
     * @return the page classes, by key, in the order that the Bootstrapper found them, and their sorted keys
     */
    @SuppressWarnings("unchecked")
    private static Snapshot read() {
        var pages = new LinkedHashMap<Key<Page>, Class<? extends Page>>();
        Bootstrapper.forEachAnnotatedClass(PageKey.class, annotated -> {
            if (Page.class.isAssignableFrom(annotated.clazz())) {
                var key = PageRegistry.keyOf(annotated.clazz());
                if (key != null) {
                    pages.putIfAbsent(key, (Class<? extends Page>) annotated.clazz());
                }
            }
        });

        var keys = pages.keySet().stream().sorted(Comparator.comparing(Key::key)).toList();
        return new Snapshot(Collections.unmodifiableMap(pages), keys);
    }

    /**
     * Holds the page classes that the Bootstrapper found at one time.
     *
     * @param pages the page classes, by key
     * @param keys the keys, sorted by their resource locations
     */
    private record Snapshot(Map<Key<Page>, Class<? extends Page>> pages, List<Key<Page>> keys) {}
}
