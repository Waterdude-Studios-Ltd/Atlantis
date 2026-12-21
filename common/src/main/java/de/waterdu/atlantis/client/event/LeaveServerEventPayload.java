package de.waterdu.atlantis.client.event;

import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Holds the data of {@link UClientEvent#LEAVE_SERVER}. It fires on the client main thread when the client leaves the
 * server, and when the server sends the client back into configuration, as at a reconfiguration. It fires before the
 * client removes its level and player, so {@code Minecraft.getInstance().level} and {@code player} are still the old
 * ones. It fires only for a connection for which {@link UClientEvent#JOIN_SERVER} fired, and once for each such
 * connection. After a reconfiguration, {@link UClientEvent#JOIN_SERVER} fires for the new connection.
 * <p>
 * Where the loader does not give the connection or the player, the event takes the value of the join. Thus both are
 * set in practice, but they stay nullable.
 *
 * @param connection the game connection that the client leaves, or {@code null} if neither the loader nor the join
 *     gives it
 * @param player the player of the client, or {@code null} if neither the loader nor the join gives it
 */
public record LeaveServerEventPayload(@Nullable ClientPacketListener connection, @Nullable LocalPlayer player) implements EventPayload {

    /**
     * @return {@link UClientEvent#LEAVE_SERVER}
     */
    @Override
    public Key<?> type() {
        return UClientEvent.LEAVE_SERVER;
    }
}
