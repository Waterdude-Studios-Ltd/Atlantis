package de.waterdu.atlantis.gametest.level;

import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads and changes the package-private store of the runtime levels of the running world, so that a test can put a level
 * into it as an earlier run of the server left it.
 */
public final class StoredLevels {

    /**
     * Prevents instantiation.
     */
    private StoredLevels() {}

    /**
     * Gets the store.
     *
     * @return the store
     */
    private static Object store() {
        try {
            var field = RuntimeLevels.class.getDeclaredField("store");
            field.setAccessible(true);
            return field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read the store", e);
        }
    }

    /**
     * Stores the definition of a level with the dimension type of the overworld, which Atlantis owns.
     *
     * @param key the key of the level
     * @param generator the key of the chunk generator
     * @param expiresAt the time when the level expires, in milliseconds since the epoch, or {@code null} for never
     * @param tied {@code true} for a level that its owner creates, so that Atlantis does not create it again
     */
    public static void put(ResourceKey<Level> key, String generator, @Nullable Long expiresAt, boolean tied) {
        try {
            var store = StoredLevels.store();
            var definition = Class.forName(store.getClass().getName() + "$Definition");
            var constructor = definition.getDeclaredConstructor(String.class, List.class, String.class, Double.class, String.class, Long.class, boolean.class, boolean.class, boolean.class);
            constructor.setAccessible(true);
            var stored = constructor.newInstance(generator, List.of(), "minecraft:overworld", null, "atlantis", expiresAt, expiresAt != null, !tied, tied);
            var put = store.getClass().getDeclaredMethod("putDefinition", String.class, definition);
            put.setAccessible(true);
            put.invoke(store, key.location().toString(), stored);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot store a definition", e);
        }
    }

    /**
     * Removes the definition of a level.
     *
     * @param key the key of the level
     */
    public static void remove(ResourceKey<Level> key) {
        StoredLevels.call("removeDefinition", key);
    }

    /**
     * Calls a method of the store that takes the key of a level.
     *
     * @param method the name of the method
     * @param key the key of the level
     */
    static void call(String method, ResourceKey<Level> key) {
        try {
            var store = StoredLevels.store();
            var declared = store.getClass().getDeclaredMethod(method, String.class);
            declared.setAccessible(true);
            declared.invoke(store, key.location().toString());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot call " + method, e);
        }
    }

    /**
     * Gets the keys of the removed levels.
     *
     * @return the keys
     */
    static Set<?> removedKeys() {
        try {
            var store = StoredLevels.store();
            var method = store.getClass().getDeclaredMethod("removed");
            method.setAccessible(true);
            return ((Map<?, ?>) method.invoke(store)).keySet();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read the removed levels", e);
        }
    }
}
