package de.waterdu.atlantis.network;

import com.google.common.primitives.Primitives;
import de.waterdu.atlantis.network.internal.SyncedValues;
import net.minecraft.server.level.ServerPlayer;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * A value that the server holds and that each client with the addon of the value gets by itself, for example for a HUD.
 * A per-player value has one value for each player, and a global value has one value for all players.
 *
 * <h2>Declaration</h2>
 * An addon declares its synced values in its main code, for example in its {@code Addon.Setup} method, which runs on
 * the server and on each client:
 * <pre>{@code
 * public static Synced<Integer> points;
 *
 * static void setup() {
 *     points = Synced.perPlayer("example", "points", Integer.class, 0);
 * }
 * }</pre>
 * The name must be a string constant and the type a class literal, because the schema hash of the addon reads them from
 * the code of the addon before it runs. The types are those of {@link AddonMessage} record components. An addon
 * declares each name once. A reload or hotswap that changes the synced values of an addon is refused, as for its
 * messages.
 *
 * <h2>Server</h2>
 * The server sets a value with {@link #set(ServerPlayer, Object)} or {@link #set(Object)}, on any thread. The changes
 * are sent once each server tick, at its end: the last value of each value and player, and only if the client does not
 * have it yet. A client gets the values only when it has the addon with the same schema hash as the server. When its
 * channel becomes usable, it gets every value that differs from what it has. The values of a player go when the player
 * logs out. Do not change a value after it was set: set a new value.
 *
 * <h2>Client</h2>
 * A client reads a value with {@link #get()}, which gives the default value until the first value comes from the
 * server, and listens to changes with {@link #onChange(Consumer)}. The listeners run on the client main thread, as the
 * addon that added them.
 *
 * <h2>Teardown</h2>
 * The teardown of an addon removes its values and their listeners. A value of the old code then does nothing.
 *
 * @param <T> the type of the value
 */
public final class Synced<T> {

    private final String addonId;
    private final String name;
    private final Class<T> type;
    private final Class<T> boxed;
    private final T defaultValue;
    private final boolean perPlayer;

    /**
     * Creates a value.
     *
     * @param addonId the ID of the addon that declares the value
     * @param name the name of the value
     * @param type the class of the value
     * @param defaultValue the value before the server sets one
     * @param perPlayer {@code true} for one value for each player
     */
    private Synced(String addonId, String name, Class<T> type, T defaultValue, boolean perPlayer) {
        this.addonId = Objects.requireNonNull(addonId, "addonId");
        this.name = Objects.requireNonNull(name, "name");
        this.type = Objects.requireNonNull(type, "type");
        this.boxed = Primitives.wrap(type);
        this.defaultValue = Objects.requireNonNull(defaultValue, "defaultValue");
        this.perPlayer = perPlayer;
    }

    /**
     * Declares a value with one value for each player. The client of a player gets the value of that player.
     *
     * @param addonId the ID of the addon that declares the value, which must be the calling addon
     * @param name the name of the value, a string constant that is a valid resource location path
     * @param type the class of the value, a class literal
     * @param defaultValue the value of a player before the server sets one
     * @param <T> the type of the value
     * @return the value
     * @throws IllegalArgumentException if another addon or no addon makes the call, the name is not valid, the addon
     *     already declared the name, the type is not supported, or the schema of the addon does not have the value
     */
    public static <T> Synced<T> perPlayer(String addonId, String name, Class<T> type, T defaultValue) {
        var synced = new Synced<>(addonId, name, type, defaultValue, true);
        SyncedValues.declare(synced);
        return synced;
    }

    /**
     * Declares a value with one value for all players.
     *
     * @param addonId the ID of the addon that declares the value, which must be the calling addon
     * @param name the name of the value, a string constant that is a valid resource location path
     * @param type the class of the value, a class literal
     * @param defaultValue the value before the server sets one
     * @param <T> the type of the value
     * @return the value
     * @throws IllegalArgumentException if another addon or no addon makes the call, the name is not valid, the addon
     *     already declared the name, the type is not supported, or the schema of the addon does not have the value
     */
    public static <T> Synced<T> global(String addonId, String name, Class<T> type, T defaultValue) {
        var synced = new Synced<>(addonId, name, type, defaultValue, false);
        SyncedValues.declare(synced);
        return synced;
    }

    /**
     * Sets the value of a player on the server. A player who left keeps nothing.
     *
     * @param player the player
     * @param value the value
     * @throws IllegalStateException if the value is global
     * @throws IllegalArgumentException if the value is not of the type of this value
     */
    public void set(ServerPlayer player, T value) {
        SyncedValues.set(this, player, value);
    }

    /**
     * Sets the value for all players on the server.
     *
     * @param value the value
     * @throws IllegalStateException if the value is per player
     * @throws IllegalArgumentException if the value is not of the type of this value
     */
    public void set(T value) {
        SyncedValues.set(this, value);
    }

    /**
     * Gives the value of a player on the server. For a global value it gives the value for all players.
     *
     * @param player the player
     * @return the value, or the default value if the server did not set one
     */
    public T get(ServerPlayer player) {
        return this.boxed.cast(SyncedValues.get(this, player));
    }

    /**
     * Gives the value. On a client, it is the value that the server sent last, for the local player if the value is
     * per player, or the default value until the first value comes. On the server thread, and on a dedicated server,
     * it is the global value that the server holds.
     *
     * @return the value
     * @throws IllegalStateException if the server asks for a value that is per player: use {@link #get(ServerPlayer)}
     */
    public T get() {
        return this.boxed.cast(SyncedValues.get(this));
    }

    /**
     * Adds a listener that runs on the client main thread each time a new value comes from the server, as the calling
     * addon. An exception of the listener is logged, and the other listeners still run. The teardown of the addon that
     * adds it removes it, and so does the teardown of the addon of the value.
     *
     * @param listener gets the new value
     */
    public void onChange(Consumer<T> listener) {
        Objects.requireNonNull(listener, "listener");
        SyncedValues.onChange(this, value -> listener.accept(this.boxed.cast(value)));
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
    public boolean isPerPlayer() {
        return this.perPlayer;
    }

    /**
     * @return the kind and the ID of the value
     */
    @Override
    public String toString() {
        return (this.perPlayer ? "per-player" : "global") + " synced value " + this.id();
    }
}
