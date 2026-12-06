package de.waterdu.atlantis.mod.plugin.reflection;

import de.waterdu.atlantis.AtlantisLogger;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Wraps a field of a plugin class and makes it accessible.
 *
 * @param <T> the type of the field
 */
public class PluginField<T> {

    private static final Map<String, PluginField<?>> CACHE = new ConcurrentHashMap<>();

    private final String name;
    private final Field field;

    /**
     * Creates a wrapper for the field and makes the field accessible.
     *
     * @param name the cache key of the field, also used in error messages
     * @param field the field
     */
    private PluginField(String name, Field field) {
        this.name = name;
        this.field = field;
        this.field.setAccessible(true);
    }

    /**
     * Wraps the field without a cache. Keep the wrapper with the class it belongs to.
     *
     * @param name the name of the field, used in error messages
     * @param field the field
     * @param <T> the type of the field
     * @return a new wrapper of the field
     */
    public static <T> PluginField<T> wrap(String name, Field field) {
        return new PluginField<>(name, field);
    }

    /**
     * Gets the field from a global cache that is keyed by name.
     *
     * @param name the key of a global cache. Later calls with the same name return the cached field and do not call the
     *     supplier.
     * @param field gives the field on the first call
     * @param <T> the type of the field
     * @return the cached field
     * @deprecated the cache is keyed by the class name, so a reloaded plugin, or two plugins that shade a class with
     *     the same name, get the field of the wrong class. Use {@link #wrap(String, Field)}.
     */
    @Deprecated
    @SuppressWarnings("unchecked")
    public static <T> PluginField<T> of(String name, Supplier<Field> field) {
        return (PluginField<T>) CACHE.computeIfAbsent(name, it -> new PluginField<>(it, field.get()));
    }

    /**
     * Gets the value of the static field.
     *
     * @return the value, or {@code null} if the access fails. Logs the error.
     */
    public T getStatic() {
        return this.get(null);
    }

    /**
     * @param instance the object to read from, or {@code null} for a static field
     * @return the value, or {@code null} if the access fails. Logs the error.
     */
    @SuppressWarnings("unchecked")
    public @Nullable T get(@Nullable Object instance) {
        try {
            return (T) this.field.get(instance);
        } catch (Exception e) {
            AtlantisLogger.error("Failed to get field {}: {}", this.name, e.getMessage());
            return null;
        }
    }
}

