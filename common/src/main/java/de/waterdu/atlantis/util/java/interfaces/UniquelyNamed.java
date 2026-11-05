package de.waterdu.atlantis.util.java.interfaces;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Has a unique name per class, given by {@link #toString()}. Instances are cached by their class and name.
 */
public interface UniquelyNamed {

    Map<Class<?>, Map<String, Object>> CACHE = new ConcurrentHashMap<>();

    /**
     * Gets the cached instance with the name. If there is none, creates one with {@code ifNotPresent} and caches it.
     * The instance is cached by the type and also by its runtime class, so that {@link #isUnique()} knows it. Throws
     * {@link IllegalArgumentException} if the name of the new instance does not match.
     *
     * @param type the type to cache the instance by
     * @param name the name of the instance
     * @param ifNotPresent creates the instance if none is cached
     * @param <T> the type of the instance
     * @return the cached instance
     */
    @SuppressWarnings("unchecked")
    static <T extends UniquelyNamed> T get(Class<T> type, String name, Supplier<T> ifNotPresent) {
        var cached = CACHE.computeIfAbsent(type, ___ -> new ConcurrentHashMap<>()).computeIfAbsent(name, n -> {
            var value = ifNotPresent.get();
            if (!value.nameMatches(n)) {
                throw new IllegalArgumentException("Supplied object has invalid name " + value + ", expected " + n);
            }
            return value;
        });
        if (cached.getClass() != type) {
            CACHE.computeIfAbsent(cached.getClass(), ___ -> new ConcurrentHashMap<>()).putIfAbsent(name, cached);
        }
        return (T) cached;
    }

    /**
     * Caches this instance by its runtime class and its name. It replaces a cached instance with the same name.
     */
    default void cache() {
        CACHE.computeIfAbsent(this.getClass(), ___ -> new ConcurrentHashMap<>()).put(this.toString(), this);
    }

    /**
     * @return {@code true} if no other instance with the same class and name is cached
     */
    default boolean isUnique() {
        var names = CACHE.get(this.getClass());
        var value = names == null ? null : names.get(this.toString());
        return value == null || this == value;
    }

    /**
     * Checks if the name of this instance is the name. The check is case-sensitive.
     *
     * @param name the name to compare with
     * @return {@code true} if {@link #toString()} is equal to the name
     */
    default boolean nameMatches(String name) {
        return this.toString().equals(name);
    }

    /**
     * @return the unique name of this instance
     */
    String toString();
}
