package de.waterdu.atlantis.network;

import net.minecraft.server.level.ServerPlayer;

import java.util.function.Consumer;

/**
 * A stub of Atlantis' class, so that the examples in {@code src/syncedExamples} compile. The tests of {@code common}
 * compile the same examples against the real class.
 *
 * @param <T> the type of the value
 */
public abstract sealed class Synced<T> permits Synced.PerPlayer, Synced.Global {

    /**
     * Declares nothing.
     *
     * @param name the name of the value
     * @param type the class of the value
     * @param defaultValue the default value
     * @param <T> the type of the value
     * @return a value
     */
    public static <T> PerPlayer<T> perPlayer(String name, Class<T> type, T defaultValue) {
        return new PerPlayer<>();
    }

    /**
     * Declares nothing.
     *
     * @param name the name of the value
     * @param type the class of the value
     * @param defaultValue the default value
     * @param <T> the type of the value
     * @return a value
     */
    public static <T> Global<T> global(String name, Class<T> type, T defaultValue) {
        return new Global<>();
    }

    /**
     * @return nothing
     */
    public T local() {
        throw new UnsupportedOperationException();
    }

    /**
     * Adds nothing.
     *
     * @param listener a listener
     * @return a listener
     */
    public Listener onChange(Consumer<T> listener) {
        return () -> {};
    }

    /**
     * A value for each player.
     *
     * @param <T> the type of the value
     */
    public static final class PerPlayer<T> extends Synced<T> {

        /**
         * Sets nothing.
         *
         * @param player the player
         * @param value the value
         */
        public void set(ServerPlayer player, T value) {}

        /**
         * @param player the player
         * @return nothing
         */
        public T get(ServerPlayer player) {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * A value for all players.
     *
     * @param <T> the type of the value
     */
    public static final class Global<T> extends Synced<T> {

        /**
         * Sets nothing.
         *
         * @param value the value
         */
        public void set(T value) {}

        /**
         * @return nothing
         */
        public T get() {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * A listener.
     */
    public interface Listener {

        /**
         * Removes nothing.
         */
        void remove();
    }
}
