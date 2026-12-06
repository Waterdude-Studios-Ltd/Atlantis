package de.waterdu.atlantis.util.java.collection;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.AbstractCollection;
import java.util.AbstractSet;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Maps keys to values of the same type. Each entry is kept as a {@link UnaryPair}, in insertion order.
 *
 * @param <T> the type of the keys and the values
 */
public class UnaryMap<T> implements Map<T, T> {

    private final Map<T, UnaryPair<T>> map;

    /**
     * Creates an empty map.
     */
    private UnaryMap() {
        this.map = new LinkedHashMap<>();
    }

    /**
     * Creates an empty map with the initial capacity.
     *
     * @param initialCapacity the initial capacity of the backing map
     */
    private UnaryMap(int initialCapacity) {
        this.map = new LinkedHashMap<>(initialCapacity);
    }

    /**
     * Creates an empty map.
     *
     * @param <T> the type of the keys and the values
     * @return the new map
     */
    public static <T> UnaryMap<T> create() {
        return new UnaryMap<>();
    }

    /**
     * Creates an empty map with the initial capacity.
     *
     * @param initialCapacity the initial capacity of the backing map
     * @param <T> the type of the keys and the values
     * @return the new map
     */
    public static <T> UnaryMap<T> create(int initialCapacity) {
        return new UnaryMap<>(initialCapacity);
    }

    /**
     * Parses text such as {@code a:1 b:2}, with a space between pairs and {@code :} between key and value.
     *
     * @param string the text to parse
     * @return the new map
     */
    public static UnaryMap<String> createFromString(String string) {
        return UnaryMap.createFromString(string, " ", ":");
    }

    /**
     * Parses text such as {@code a:1 b:2}. The delimiters are regular expressions. A key without a value maps to an
     * empty string. The value is everything after the first key-value delimiter, so a value can contain the delimiter.
     *
     * @param string the text to parse
     * @param pairDelimiter the regular expression between pairs
     * @param kvDelimiter the regular expression between a key and its value
     * @return the new map
     */
    public static UnaryMap<String> createFromString(String string, String pairDelimiter, String kvDelimiter) {
        var split = string.split(pairDelimiter);
        var map = UnaryMap.<String>create(split.length);
        for (var pair : split) {
            if (pair.isBlank()) {
                continue;
            }

            var kv = pair.split(kvDelimiter, 2);
            map.put(kv[0], kv.length == 1 ? "" : kv[1]);
        }
        return map;
    }

    /**
     * @return the number of entries
     */
    @Override
    public int size() {
        return this.map.size();
    }

    /**
     * @return {@code true} if the map has no entries
     */
    @Override
    public boolean isEmpty() {
        return this.map.isEmpty();
    }

    /**
     * Checks if the map has an entry for the key.
     *
     * @param o the key
     * @return {@code true} if the key is in the map
     */
    @Override
    public boolean containsKey(Object o) {
        return this.map.containsKey(o);
    }

    /**
     * Checks if an entry has the value. It goes through all entries.
     *
     * @param o the value
     * @return {@code true} if an entry has an equal value
     */
    @Override
    public boolean containsValue(Object o) {
        for (var pair : this.map.values()) {
            if (Objects.equals(pair.b, o)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Gets the value for the key.
     *
     * @param o the key
     * @return the value, or {@code null} if the key is not in the map
     */
    @Override
    public T get(Object o) {
        var pair = this.pair(o);
        return pair == null ? null : pair.b;
    }

    /**
     * Gets the pair of key and value for the key.
     *
     * @param o the key
     * @return the pair, or {@code null} if the key is not in the map
     */
    public UnaryPair<T> pair(Object o) {
        return this.map.get(o);
    }

    /**
     * Puts the key and value in the map as a new pair. It replaces the entry for the key, if there is one.
     *
     * @param t the key
     * @param t2 the value
     * @return the previous value, or {@code null} if the key was not in the map
     */
    @Override
    public @Nullable T put(T t, T t2) {
        var result = this.map.put(t, Pair.unary(t, t2));
        if (result == null) {
            return null;
        }
        return result.b;
    }

    /**
     * Puts the first value of the pair as the key and the second value as the value. The map stores a new pair, not
     * this one.
     *
     * @param pair the key and the value
     * @return the previous value, or {@code null} if the key was not in the map
     */
    public @Nullable T put(UnaryPair<T> pair) {
        return this.put(pair.a, pair.b);
    }

    /**
     * Removes the entry for the key.
     *
     * @param o the key
     * @return the removed value, or {@code null} if the key was not in the map
     */
    @Override
    public T remove(Object o) {
        var result = this.map.remove(o);
        if (result == null) {
            return null;
        }
        return result.b;
    }

    /**
     * Puts all entries of the other map in this map, each as a new pair.
     *
     * @param map the entries to put
     */
    @Override
    public void putAll(@NonNull Map<? extends T, ? extends T> map) {
        map.forEach((k, v) -> {
            this.map.put(k, Pair.unary(k, v));
        });
    }

    /**
     * Removes all entries.
     */
    @Override
    public void clear() {
        this.map.clear();
    }

    /**
     * @return the keys, as a live view of the backing map
     */
    @Override
    public @NonNull Set<T> keySet() {
        return this.map.keySet();
    }

    /**
     * Gets the values, in insertion order, as a live view of the backing map. Removals from the view remove the entry
     * from the map.
     *
     * @return a view of the values
     */
    @Override
    public @NonNull Collection<T> values() {
        return new AbstractCollection<>() {
            /**
             * @return an iterator over the values
             */
            @Override
            public @NonNull Iterator<T> iterator() {
                var pairs = UnaryMap.this.map.values().iterator();
                return new Iterator<>() {
                    /**
                     * @return {@code true} if there is a next element
                     */
                    @Override
                    public boolean hasNext() {
                        return pairs.hasNext();
                    }

                    /**
                     * @return the next value
                     */
                    @Override
                    public T next() {
                        return pairs.next().b;
                    }

                    /**
                     * Removes the last element from the map.
                     */
                    @Override
                    public void remove() {
                        pairs.remove();
                    }
                };
            }

            /**
             * @return the number of entries of the map
             */
            @Override
            public int size() {
                return UnaryMap.this.map.size();
            }

            /**
             * Removes all entries from the map.
             */
            @Override
            public void clear() {
                UnaryMap.this.map.clear();
            }
        };
    }

    /**
     * @return the pairs of key and value, as a live view of the backing map
     */
    public @NonNull Collection<UnaryPair<T>> pairs() {
        return this.map.values();
    }

    /**
     * Gets the entries, in insertion order, as a live view of the backing map. Removals from the view remove the
     * entry from the map, and {@link Entry#setValue(Object)} changes the value of the pair.
     *
     * @return a view of the entries
     */
    @Override
    public @NonNull Set<Entry<T, T>> entrySet() {
        return new AbstractSet<>() {
            /**
             * @return an iterator over the entries
             */
            @Override
            public @NonNull Iterator<Entry<T, T>> iterator() {
                var entries = UnaryMap.this.map.entrySet().iterator();
                return new Iterator<>() {
                    /**
                     * @return {@code true} if there is a next element
                     */
                    @Override
                    public boolean hasNext() {
                        return entries.hasNext();
                    }

                    /**
                     * @return the next entry
                     */
                    @Override
                    public Entry<T, T> next() {
                        return new PairEntry<>(entries.next().getValue());
                    }

                    /**
                     * Removes the last element from the map.
                     */
                    @Override
                    public void remove() {
                        entries.remove();
                    }
                };
            }

            /**
             * @return the number of entries of the map
             */
            @Override
            public int size() {
                return UnaryMap.this.map.size();
            }

            /**
             * Removes all entries from the map.
             */
            @Override
            public void clear() {
                UnaryMap.this.map.clear();
            }
        };
    }

    /**
     * Shows a pair of the map as a {@link Entry}. {@link #setValue(Object)} changes the pair.
     *
     * @param pair the pair of key and value
     * @param <T> the type of the key and the value
     */
    private record PairEntry<T>(UnaryPair<T> pair) implements Entry<T, T> {

        /**
         * @return the key of the pair
         */
        @Override
        public T getKey() {
            return this.pair.a;
        }

        /**
         * @return the value of the pair
         */
        @Override
        public T getValue() {
            return this.pair.b;
        }

        /**
         * Changes the value of the pair.
         *
         * @param value the new value
         * @return the previous value
         */
        @Override
        public T setValue(T value) {
            var old = this.pair.b;
            this.pair.setB(value);
            return old;
        }

        /**
         * Checks if the object is an {@link Entry} with an equal key and value.
         *
         * @param o the object to compare with
         * @return {@code true} if the key and the value are equal
         */
        @Override
        public boolean equals(Object o) {
            return o instanceof Entry<?, ?> entry && Objects.equals(this.getKey(), entry.getKey()) && Objects.equals(this.getValue(), entry.getValue());
        }

        /**
         * @return the hash code that the {@link Entry} contract defines
         */
        @Override
        public int hashCode() {
            return Objects.hashCode(this.getKey()) ^ Objects.hashCode(this.getValue());
        }

        /**
         * @return the key and the value, separated by {@code =}
         */
        @Override
        public String toString() {
            return this.getKey() + "=" + this.getValue();
        }
    }

    /**
     * Checks if the object is a {@link Map} with equal entries.
     *
     * @param o the object to compare with
     * @return {@code true} if the entry sets are equal
     */
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (o instanceof Map<?, ?> other) {
            return this.entrySet().equals(other.entrySet());
        }

        return false;
    }

    /**
     * @return the hash code of the entry set
     */
    @Override
    public int hashCode() {
        return this.entrySet().hashCode();
    }
}
