package de.waterdu.atlantis.gametest;

import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Access to the embedded channel behind a GameTest mock player's connection.
 */
public final class GameTestConnections {

    private static final String NEOFORGE_REGISTER = "net.neoforged.neoforge.network.payload.MinecraftRegisterPayload";
    private static final String NEOFORGE_NETWORK = "net.neoforged.neoforge.network.registration.NetworkRegistry";
    private static final String FABRIC_REGISTER = "net.fabricmc.fabric.impl.networking.RegistrationPayload";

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
            return (EmbeddedChannel) GameTestFields.ofType(Connection.class, Channel.class).get(connection);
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

    /**
     * Makes a connection accept the payloads of every mod, before a player logs in over it. NeoForge refuses to send a
     * payload over a connection that did not negotiate it. Fabric has no such check, so there this does nothing.
     *
     * @param connection the connection
     * @throws GameTestAssertException if NeoForge cannot set the connection up
     */
    public static void acceptAllPayloads(Connection connection) {
        if (AtlantisGameTest.Loader.running() != AtlantisGameTest.Loader.NEOFORGE) {
            return;
        }

        try {
            Class.forName(NEOFORGE_NETWORK).getMethod("configureMockConnection", Connection.class).invoke(null, connection);
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot set the connection up: " + e);
        }
    }

    /**
     * Registers a channel for a connection, as the client of the other loader does: NeoForge gets
     * {@code MinecraftRegisterPayload}, Fabric gets {@code RegistrationPayload}. Both are internal records of their
     * loader, so they are made by reflection. The listener handles the payload on the calling thread, which must be the
     * server thread.
     *
     * @param listener the server listener of the connection, in the configuration phase or in the game
     * @param channel the ID of the channel
     * @throws GameTestAssertException if the register payload of the loader cannot be made
     */
    public static void registerChannel(ServerCommonPacketListenerImpl listener, ResourceLocation channel) {
        CustomPacketPayload payload;
        try {
            if (AtlantisGameTest.Loader.running() == AtlantisGameTest.Loader.NEOFORGE) {
                payload = (CustomPacketPayload) Class.forName(NEOFORGE_REGISTER).getConstructor(Set.class).newInstance(Set.of(channel));
            } else {
                var type = Class.forName(FABRIC_REGISTER);
                payload = (CustomPacketPayload) type.getConstructor(CustomPacketPayload.Type.class, List.class).newInstance(type.getField("REGISTER").get(null), List.of(channel));
            }
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot make the register payload of the loader: " + e);
        }

        listener.handleCustomPayload(new ServerboundCustomPayloadPacket(payload));
    }
}
