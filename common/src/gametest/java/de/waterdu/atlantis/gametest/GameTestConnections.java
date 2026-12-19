package de.waterdu.atlantis.gametest;

import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;

/**
 * Access to the embedded channel behind a GameTest mock player's connection.
 */
public final class GameTestConnections {

    /**
     * Prevents instantiation.
     */
    private GameTestConnections() {}

    /**
     * Gets the embedded channel of the mock player's connection through reflection.
     *
     * @param player the mock player
     * @return the channel of the player's connection
     * @throws IllegalStateException if the channel cannot be read
     */
    public static EmbeddedChannel channel(ServerPlayer player) {
        return GameTestConnections.channel(((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection());
    }

    /**
     * Gets the embedded channel of a connection through reflection.
     *
     * @param connection the connection, whose channel is an {@link EmbeddedChannel}
     * @return the channel of the connection
     * @throws IllegalStateException if the channel cannot be read
     */
    public static EmbeddedChannel channel(Connection connection) {
        try {
            var field = Connection.class.getDeclaredField("channel");
            field.setAccessible(true);
            return (EmbeddedChannel) field.get(connection);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not read the channel of the connection", e);
        }
    }

    /**
     * Drains the packets written to the mock player since the last call.
     */
    public static List<Packet<?>> sent(ServerPlayer player) {
        return GameTestConnections.sent(GameTestConnections.channel(player));
    }

    /**
     * Drains the packets written to a connection over an embedded channel since the last call.
     *
     * @param connection the connection
     * @return the packets, in the order they were written
     */
    public static List<Packet<?>> sent(Connection connection) {
        return GameTestConnections.sent(GameTestConnections.channel(connection));
    }

    /**
     * Drains the packets written to an embedded channel since the last call.
     *
     * @param channel the channel
     * @return the packets, in the order they were written
     */
    private static List<Packet<?>> sent(EmbeddedChannel channel) {
        var packets = new ArrayList<Packet<?>>();
        Object message;
        while ((message = channel.readOutbound()) != null) {
            if (message instanceof Packet<?> packet) {
                packets.add(packet);
            }
        }
        return packets;
    }
}
