package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Makes the changed copies of a list for {@link ListPage}. An entry is found by identity, not by equality, so that a
 * page acts on the entry that the player clicked, and a page that shows an entry that is gone changes nothing.
 */
final class ListEdits {

    private ListEdits() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Finds an entry by identity.
     *
     * @param list the list
     * @param entry the entry
     * @return the index of the first element that is the entry, or {@code -1}
     */
    static int indexOf(List<?> list, @Nullable Object entry) {
        for (var i = 0; i < list.size(); i++) {
            if (list.get(i) == entry) {
                return i;
            }
        }

        return -1;
    }

    /**
     * Adds an entry at the end.
     *
     * @param list the list
     * @param entry the new entry
     * @param <T> the type of the entries
     * @return a new list with the entry at the end
     */
    static <T> List<T> added(List<? extends T> list, T entry) {
        var changed = new ArrayList<T>(list);
        changed.add(entry);
        return changed;
    }

    /**
     * Removes an entry.
     *
     * @param list the list
     * @param entry the entry
     * @param <T> the type of the entries
     * @return a new list without the entry, or {@code null} if the list does not hold it
     */
    static <T> @Nullable List<T> removed(List<? extends T> list, @Nullable Object entry) {
        var index = ListEdits.indexOf(list, entry);
        if (index < 0) {
            return null;
        }

        var changed = new ArrayList<T>(list);
        changed.remove(index);
        return changed;
    }

    /**
     * Moves an entry one place.
     *
     * @param list the list
     * @param entry the entry
     * @param offset {@code -1} to move it earlier, {@code 1} to move it later
     * @param <T> the type of the entries
     * @return a new list with the entry moved, or {@code null} if the list does not hold it or it is already at that
     *     end
     */
    static <T> @Nullable List<T> moved(List<? extends T> list, @Nullable Object entry, int offset) {
        var index = ListEdits.indexOf(list, entry);
        var target = index + offset;
        if (index < 0 || target < 0 || target >= list.size()) {
            return null;
        }

        var changed = new ArrayList<T>(list);
        changed.add(target, changed.remove(index));
        return changed;
    }
}
