package de.waterdu.atlantis.network;

import com.google.common.primitives.Primitives;
import de.waterdu.atlantis.network.internal.SyncedValues;
import net.minecraft.server.level.ServerPlayer;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * A value that the server holds and that each client with the addon of the value gets by itself, for example for a HUD.
 * A {@link PerPlayer} value has one value for each player, and a {@link Global} value has one value for all players.
 *
 * <h2>Declaration</h2>
 * An addon declares its synced values in its {@code Addon.Setup} method, which runs on the server and on each client,
 * and keeps each in a static field that is not final:
 * <pre>{@code
 * public static Synced.PerPlayer<Integer> points;
 *
 * static void setup() {
 *     points = Synced.perPlayer("points", Integer.class, 0);
 * }
 * }</pre>
 * Follow these rules:
 * <ul>
 *     <li>Declare in the setup method, in a field that is not final. A reload of the addon runs the setup method again,
 *     and a handle of the old code then does nothing. A value that is declared later, such as in a holder class that
 *     loads when it is first used, can miss the values that the server sends when the player joins.</li>
 *     <li>The name is a string constant and the type is a class literal, each given directly or through a local
 *     variable of the same method that is set once. The schema hash of the addon reads them from the code of the addon
 *     before it runs, and a declaration that the hash does not have is refused with an
 *     {@link IllegalArgumentException}.</li>
 *     <li>The types are those of {@link AddonMessage} record components. A generic type, such as {@code List<String>},
 *     {@code Optional<Text>} or {@code Map<UUID, Integer>}, goes in a record: declare the record class. Arrays are not
 *     supported: use a {@code List} in a record.</li>
 *     <li>An addon declares each name once. A reload or hotswap that changes the synced values of an addon is refused,
 *     as for its messages.</li>
 * </ul>
 *
 * <h2>Server</h2>
 * The server sets a value on any thread. The changes are sent once each server tick, at its end: the last value of each
 * value and player, and only if the client does not have it yet. A client gets the values only when it has the addon
 * with the same schema hash as the server. When its channel becomes usable, it gets every value, and again after the
 * server reconfigured the player. The values of a player go when the player logs out. Do not change a value after it
 * was set: set a new value.
 *
 * <h2>Client</h2>
 * A client reads a value with {@link #local()}, which gives the default value until the first value comes from the
 * server, and listens to changes with {@link #onChange(Consumer)}. The listeners run on the client main thread, as the
 * addon that added them. When the server reconfigures the player, such as before the player enters a level with a
 * runtime dimension type, or a proxy moves the player, the client forgets every value without a call of the listeners.
 * So {@link #local()} gives the default value again until the values come after the next login, and the listeners then
 * run for each value, also for one that did not change.
 *
 * <h2>Sides</h2>
 * The name of the method tells the side, never the thread: {@link PerPlayer#get(ServerPlayer)} and {@link Global#get()}
 * always read the server, and {@link #local()} always reads this client. In single player both are there, and
 * {@link #local()} gives a change some milliseconds after {@code get}.
 *
 * <h2>Teardown</h2>
 * The teardown of an addon removes its values and their listeners. A value of the old code then does nothing. When a
 * server unloads an addon, or the addon fails to set up again, the server tells the clients at the end of the tick. They
 * forget the values of the addon without a call of the listeners, as for a reconfiguration, and {@link #local()} gives
 * the default value. When the addon is on again, every value comes again. A reload that works turns nothing off.
 *
 * @param <T> the type of the value
 */
public abstract sealed class Synced<T> permits Synced.PerPlayer, Synced.Global {

    private final String addonId;
    private final String name;
    private final Class<T> type;
    private final Class<T> boxed;
    private final T defaultValue;

    /**
     * Creates a value.
     *
     * @param addonId the ID of the addon that declares the value
     * @param name the name of the value
     * @param type the class of the value
     * @param defaultValue the value before the server sets one
     */
    private Synced(String addonId, String name, Class<T> type, T defaultValue) {
        this.addonId = Objects.requireNonNull(addonId, "addonId");
        this.name = Objects.requireNonNull(name, "name");
        this.type = Objects.requireNonNull(type, "type");
        this.boxed = Primitives.wrap(type);
        this.defaultValue = Objects.requireNonNull(defaultValue, "defaultValue");
    }

    /**
     * Declares a value of the calling addon with one value for each player. The client of a player gets the value of
     * that player.
     *
     * @param name the name of the value, a valid resource location path
     * @param type the class of the value
     * @param defaultValue the value of a player before the server sets one
     * @param <T> the type of the value
     * @return the value
     * @throws IllegalArgumentException if no addon makes the call, the name is not valid, the addon already declared
     *     the name, the type is not supported, or the schema of the addon does not have the value
     */
    public static <T> PerPlayer<T> perPlayer(String name, Class<T> type, T defaultValue) {
        var synced = new PerPlayer<>(SyncedValues.callerAddon(name), name, type, defaultValue);
        SyncedValues.declare(synced);
        return synced;
    }

    /**
     * Declares a value of the calling addon with one value for all players.
     *
     * @param name the name of the value, a valid resource location path
     * @param type the class of the value
     * @param defaultValue the value before the server sets one
     * @param <T> the type of the value
     * @return the value
     * @throws IllegalArgumentException if no addon makes the call, the name is not valid, the addon already declared
     *     the name, the type is not supported, or the schema of the addon does not have the value
     */
    public static <T> Global<T> global(String name, Class<T> type, T defaultValue) {
        var synced = new Global<>(SyncedValues.callerAddon(name), name, type, defaultValue);
        SyncedValues.declare(synced);
        return synced;
    }

    /**
     * Gives the value of this client: the value that the server sent last, for the local player if the value is per
     * player. It is the default value until the first value comes, and while the addon is off on the server.
     *
     * @return the value
     * @throws IllegalStateException on a dedicated server. There, use {@link PerPlayer#get(ServerPlayer)} or
     *     {@link Global#get()}.
     */
    public T local() {
        return this.boxed.cast(SyncedValues.local(this));
    }

    /**
     * Adds a listener that runs on the client main thread each time a new value comes from the server, as the calling
     * addon. An exception of the listener is logged, and the other listeners still run. The teardown of the addon that
     * adds it removes it, and so does the teardown of the addon of the value.
     *
     * @param listener gets the new value
     * @return the handle that removes the listener, such as when a screen closes
     */
    public Listener onChange(Consumer<T> listener) {
        Objects.requireNonNull(listener, "listener");
        return SyncedValues.onChange(this, value -> listener.accept(this.boxed.cast(value)));
    }

    /**
     * @return the ID of the addon that declared the value
     */
    public String addonId() {
        return this.addonId;
    }

    /**
     * @return the name of the value
     */
    public String name() {
        return this.name;
    }

    /**
     * @return the ID of the value, {@code <addon id>:<name>}
     */
    public String id() {
        return this.addonId + ":" + this.name;
    }

    /**
     * @return the class of the value
     */
    public Class<T> type() {
        return this.type;
    }

    /**
     * @return the class of the value, with the box of a primitive class
     */
    public Class<T> boxedType() {
        return this.boxed;
    }

    /**
     * @return the value before the server sets one
     */
    public T defaultValue() {
        return this.defaultValue;
    }

    /**
     * @return {@code true} if the value has one value for each player
     */
    public abstract boolean isPerPlayer();

    /**
     * @return the kind and the ID of the value
     */
    @Override
    public String toString() {
        return (this.isPerPlayer() ? "per-player" : "global") + " synced value " + this.id();
    }

    /**
     * A synced value with one value for each player.
     *
     * @param <T> the type of the value
     */
    public static final class PerPlayer<T> extends Synced<T> {

        /**
         * Creates a value.
         *
         * @param addonId the ID of the addon that declares the value
         * @param name the name of the value
         * @param type the class of the value
         * @param defaultValue the value of a player before the server sets one
         */
        private PerPlayer(String addonId, String name, Class<T> type, T defaultValue) {
            super(addonId, name, type, defaultValue);
        }

        /**
         * Sets the value of a player on the server. A player who left keeps nothing.
         *
         * @param player the player
         * @param value the value
         * @throws IllegalArgumentException if the value is not of the type of this value
         */
        public void set(ServerPlayer player, T value) {
            SyncedValues.set(this, player, value);
        }

        /**
         * Gives the value of a player on the server.
         *
         * @param player the player
         * @return the value, or the default value if the server did not set one
         */
        public T get(ServerPlayer player) {
            return this.boxedType().cast(SyncedValues.get(this, player));
        }

        /**
         * @return {@code true}
         */
        @Override
        public boolean isPerPlayer() {
            return true;
        }
    }

    /**
     * A synced value with one value for all players.
     *
     * @param <T> the type of the value
     */
    public static final class Global<T> extends Synced<T> {

        /**
         * Creates a value.
         *
         * @param addonId the ID of the addon that declares the value
         * @param name the name of the value
         * @param type the class of the value
         * @param defaultValue the value before the server sets one
         */
        private Global(String addonId, String name, Class<T> type, T defaultValue) {
            super(addonId, name, type, defaultValue);
        }

        /**
         * Sets the value for all players on the server.
         *
         * @param value the value
         * @throws IllegalArgumentException if the value is not of the type of this value
         */
        public void set(T value) {
            SyncedValues.set(this, value);
        }

        /**
         * Gives the value that the server holds, on any thread.
         *
         * @return the value, or the default value if the server did not set one
         * @throws IllegalStateException on a client without a server of its own, such as one that is on a dedicated
         *     server, or before a world opens. There, use {@link #local()}.
         */
        public T get() {
            return this.boxedType().cast(SyncedValues.get(this));
        }

        /**
         * @return {@code false}
         */
        @Override
        public boolean isPerPlayer() {
            return false;
        }
    }

    /**
     * A listener that {@link #onChange(Consumer)} added.
     */
    public interface Listener {

        /**
         * Removes the listener. A second call does nothing.
         */
        void remove();
    }
}
