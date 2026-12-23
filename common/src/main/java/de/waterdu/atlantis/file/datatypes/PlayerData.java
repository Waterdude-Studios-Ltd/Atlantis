package de.waterdu.atlantis.file.datatypes;

import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.interfaces.UniquelyNamed;
import net.minecraft.server.level.ServerPlayer;

import org.jspecify.annotations.Nullable;

/**
 * Marks data that belongs to one player. The UUID of the instance is the UUID of the player.
 */
public interface PlayerData extends NamedData, UniquelyNamed {

    /**
     * Called when the player joins, after the data loads and is in memory. For new data, called before the first
     * save. It always runs on the server thread, for every storage type. With a storage that reads on another thread,
     * such as a database, it runs in a later task of the server, so for a moment after {@code LOG_IN} the data of the
     * player can be missing from memory ({@code CONFIG.loadedData} is {@code null}). Put work that needs the data of a
     * joining player here, not in a {@code LOG_IN} listener. New data that a listener puts in that moment gives way to the
     * stored data. It does not run if the player left before the data loaded.
     * After a reinit or reload of the addon, it runs for the online players only if the login events are replayed.
     */
    void onLogin(ServerPlayer player);

    /**
     * Called when the player leaves, before the listeners of {@code LOG_OUT}. The data is written after the listeners,
     * with their changes and those of this method. It does not run when the addon of the data is torn down.
     * Can run off the server thread, depending on the storage.
     */
    void onLogout(ServerPlayer player);

    /**
     * @return the player, or {@code null} if the player is not online
     */
    default @Nullable ServerPlayer entity() {
        return this.reference().entity();
    }

    /**
     * @return the reference to the player of this data
     */
    default PlayerReference reference() {
        return PlayerReference.get(this);
    }

    /**
     * Sends the message to the player. See {@link PlayerReference#send(Object)}.
     *
     * @param message the message to send
     */
    default void send(Object message) {
        this.reference().send(message);
    }

    /**
     * Gets the UUID of the player as a string. Implementations can override this to return the player name.
     *
     * @return the UUID of this instance as a string
     */
    @Override
    default String name() {
        return this.uuid().toString();
    }
}
