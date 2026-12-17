package de.waterdu.atlantis.mod.plugin.reflection;

import de.waterdu.atlantis.AtlantisLogger;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Method;

/**
 * Wraps a method of a plugin class and makes it accessible.
 *
 * @param <T> the return type of the method
 */
public class PluginMethod<T> {

    private final String name;
    private final Method method;

    /**
     * Creates a wrapper for the method and makes the method accessible.
     *
     * @param name the cache key of the method, also used in error messages
     * @param method the method
     */
    private PluginMethod(String name, Method method) {
        this.name = name;
        this.method = method;
        this.method.setAccessible(true);
    }

    /**
     * Wraps the method without a cache. Keep the wrapper with the class it belongs to.
     *
     * @param name the name of the method, used in error messages
     * @param method the method
     * @param <T> the return type of the method
     * @return a new wrapper of the method
     */
    public static <T> PluginMethod<T> wrap(String name, Method method) {
        return new PluginMethod<>(name, method);
    }

    /**
     * Calls the static method.
     *
     * @param parameters the arguments to pass
     * @return the return value, or {@code null} if the call fails. Logs the error.
     */
    public T invokeStatic(Object... parameters) {
        return this.invoke(null, parameters);
    }

    /**
     * @param instance the object to call the method on, or {@code null} for a static method
     * @return the return value, or {@code null} if the call fails. Logs the error.
     */
    @SuppressWarnings("unchecked")
    public @Nullable T invoke(@Nullable Object instance, Object... parameters) {
        try {
            return (T) this.method.invoke(instance, parameters);
        } catch (Exception e) {
            AtlantisLogger.error("Failed to invoke method {}: {}", this.name, e.getMessage());
            return null;
        }
    }
}

