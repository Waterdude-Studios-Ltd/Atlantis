package de.waterdu.atlantis.client.event;

import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;

/**
 * Holds the data of {@link UClientEvent#JOIN_SERVER}. It fires on the client main thread when the server sends the
 * login of the game to a connection, also in single player. A reconfiguration gives the client a new connection and a
 * new player: {@link UClientEvent#LEAVE_SERVER} fires for the old connection when the configuration starts, and this
 * event fires for the new connection when the configuration ends and the server sends the login again. The server
 * fires {@code LOG_OUT} and {@code LOG_IN} at the same two points.
 *
 * @param connection the game connection
 * @param player the player of the client
 */
public record JoinServerEventPayload(ClientPacketListener connection, LocalPlayer player) implements EventPayload {

    /**
     * @return {@link UClientEvent#JOIN_SERVER}
     */
    @Override
    public Key<?> type() {
        return UClientEvent.JOIN_SERVER;
    }
}
