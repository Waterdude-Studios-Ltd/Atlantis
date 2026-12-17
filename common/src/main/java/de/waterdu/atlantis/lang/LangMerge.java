package de.waterdu.atlantis.lang;

import de.waterdu.atlantis.file.Message;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.Placeholder;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;

/**
 * Merges the texts of an owner file with new defaults. A text that the owner did not change gets the new default, and
 * a text that the owner changed stays.
 */
public final class LangMerge {

    private LangMerge() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Merges the texts of an owner with the defaults. An owner text is not changed if it is the same as its recorded
     * default. Without a recorded default, an owner text is not changed if it is the same as the new default. A text
     * that is not changed gets the new default. Each message of the result is a copy.
     *
     * @param defaults the default of each text, in the order of the lang file
     * @param owner the texts of the owner file, or {@code null} if there is no owner file
     * @param recorded the defaults from the last write of the owner file, or {@code null} if there is no record
     * @return the merged texts and what the merge found
     */
    public static Result merge(SequencedMap<String, Message> defaults, @Nullable Map<String, Message> owner, @Nullable Map<String, Message> recorded) {
        var merged = new LinkedHashMap<String, Message>();
        var changed = new LinkedHashSet<String>();
        var extraPlaceholders = new LinkedHashMap<String, Set<String>>();
        for (var entry : defaults.entrySet()) {
            var path = entry.getKey();
            var fallback = entry.getValue();
            var text = owner == null ? null : owner.get(path);
            if (text == null || !keepsOwnerText(text, fallback, recorded == null ? null : recorded.get(path))) {
                merged.put(path, copy(fallback));
                continue;
            }

            merged.put(path, copy(text));
            changed.add(path);

            var extra = placeholders(text);
            extra.removeAll(placeholders(fallback));
            if (!extra.isEmpty()) {
                extraPlaceholders.put(path, Collections.unmodifiableSet(extra));
            }
        }

        var unknown = new ArrayList<String>();
        if (owner != null) {
            for (var path : owner.keySet()) {
                if (!defaults.containsKey(path)) {
                    unknown.add(path);
                }
            }
        }

        return new Result(
                Collections.unmodifiableSequencedMap(merged),
                Collections.unmodifiableSet(changed),
                Collections.unmodifiableList(unknown),
                Collections.unmodifiableMap(extraPlaceholders)
        );
    }

    /**
     * Checks if two messages have the same text, article and plural.
     *
     * @param a the first message
     * @param b the second message
     * @return {@code true} if the text, the article and the plural are equal
     */
    public static boolean same(Message a, Message b) {
        return a.text().equals(b.text()) && a.article().equals(b.article()) && a.plural().equals(b.plural());
    }

    /**
     * Checks if the owner changed a text. A text that is the same as the new default is never changed.
     *
     * @param text the text of the owner
     * @param fallback the new default
     * @param recorded the recorded default, or {@code null} if there is none
     * @return {@code true} if the merge keeps the text of the owner
     */
    private static boolean keepsOwnerText(Message text, Message fallback, @Nullable Message recorded) {
        if (same(text, fallback)) {
            return false;
        }
        return recorded == null || !same(text, recorded);
    }

    /**
     * Lists the placeholder names of the text, the article and the plural of a message.
     *
     * @param message the message
     * @return a new set of the names, in the order that they first occur
     */
    private static Set<String> placeholders(Message message) {
        var names = new LinkedHashSet<String>();
        names.addAll(Placeholder.names(message.text()));
        names.addAll(Placeholder.names(message.article()));
        names.addAll(Placeholder.names(message.plural()));

        return names;
    }

    /**
     * Copies a message, so that the result shares no mutable instance with the parsed files.
     *
     * @param message the message to copy
     * @return a new message with the same text, article and plural
     */
    private static Message copy(Message message) {
        return Message.empty().update(message);
    }

    /**
     * Holds the result of a merge.
     *
     * @param merged the text of each path, in the order of the defaults
     * @param changed the paths where the merge kept the text of the owner
     * @param unknown the paths of the owner file that have no default, in the order of the owner file
     * @param extraPlaceholders for each kept owner text, the placeholder names that it has and its default does not
     */
    public record Result(SequencedMap<String, Message> merged, Set<String> changed, List<String> unknown, Map<String, Set<String>> extraPlaceholders) {
    }
}
