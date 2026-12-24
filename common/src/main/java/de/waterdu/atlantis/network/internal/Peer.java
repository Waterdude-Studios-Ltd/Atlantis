package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import net.minecraft.core.RegistryAccess;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The other side of one connection in the game, as {@link MessageRegistry} sees it: on the server the client of a
 * player, on a client the server. The type uses no client class, so common code can use it on both sides.
 */
public interface Peer {

    /**
     * @return the name of the peer for log lines, such as the name of the player
     */
    String name();

    /**
     * Checks if the messages of an addon can go to and come from the peer: the peer has the addon with the same schema
     * hash, and the same protocol version.
     *
     * @param addonId the ID of the addon
     * @return {@code true} if the messages of the addon are on for the peer
     */
    boolean isEnabled(String addonId);

    /**
     * Checks if the handshake told the peer that this side has an addon with the messages of the peer. The peer turns
     * the messages of such an addon on, and can still send them when this side has them off: its hello came too late,
     * or the addon was unloaded since the handshake. Such messages are dropped, and do not count as bad frames.
     *
     * @param addonId the ID of the addon
     * @return {@code true} if the handshake of the connection advertised the addon to the peer
     */
    boolean wasAdvertised(String addonId);

    /**
     * @return the registries that the frames of the connection use
     */
    RegistryAccess registryAccess();

    /**
     * Sends frames to the peer as one unit. It never throws for a peer without the channel.
     *
     * @param frames the data of the frames, in the order to send them
     * @return {@code true} if the frames were sent, {@code false} if the peer does not have the channel, the
     *     connection closed, or the frames would go above the rate of this client
     */
    boolean send(List<byte[]> frames);

    /**
     * Runs a task on the thread that runs the handlers of this side: the server thread on the server, the client main
     * thread on a client. Nothing runs after the server stopped.
     *
     * @param task the task
     */
    void execute(Runnable task);

    /**
     * @return {@code true} while the connection is open and, on the server, the game listener of the player accepts
     *     messages
     */
    boolean isConnected();

    /**
     * @return the frame state of the connection, or {@code null} after the connection handled its disconnection
     */
    @Nullable ConnectionFrames frames();

    /**
     * Makes the table of the requests of the connection. The table keeps only the connection and the executor of the
     * handlers, never the listener, so that it does not keep the state of an old phase.
     *
     * @return a new table
     */
    Requests newRequests();
}
