package de.waterdu.atlantis.lang;

import de.waterdu.atlantis.file.Message;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Holds the loaded texts of each owner, a mod or a Tine, by their paths. Each owner has an immutable map that a write
 * replaces whole, so that a reader on any thread sees one complete set of texts.
 */
public final class LangRegistry {

    private static final Map<String, Map<String, Message>> TEXTS = new ConcurrentHashMap<>();

    private LangRegistry() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the loaded text of a path.
     *
     * @param owner the mod or Tine ID
     * @param path the path of the text, such as {@code gym.doesnt_exist}
     * @return the text, or {@code null} if the owner has no loaded text at the path
     */
    public static @Nullable Message message(String owner, String path) {
        var texts = TEXTS.get(owner);
        return texts == null ? null : texts.get(path);
    }

    /**
     * Sets the texts of an owner. They replace all texts that the owner had.
     *
     * @param owner the mod or Tine ID
     * @param texts the texts by path. The registry keeps an unmodifiable copy.
     */
    static void put(String owner, Map<String, Message> texts) {
        TEXTS.put(owner, Map.copyOf(texts));
    }

    /**
     * Removes the texts of an owner.
     *
     * @param owner the mod or Tine ID
     * @return the number of texts that were removed
     */
    public static int remove(String owner) {
        var texts = TEXTS.remove(owner);
        return texts == null ? 0 : texts.size();
    }

    /**
     * Counts the texts of an owner.
     *
     * @param owner the mod or Tine ID
     * @return the number of texts, or {@code 0} if the owner has none
     */
    public static int countOwnedBy(String owner) {
        var texts = TEXTS.get(owner);
        return texts == null ? 0 : texts.size();
    }

    /**
     * Removes the texts of all owners.
     */
    public static void clearForTesting() {
        TEXTS.clear();
    }
}
