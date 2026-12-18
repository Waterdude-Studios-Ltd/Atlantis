package de.waterdu.atlantis.client.network;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mixin.network.MixinClientCommonPacketListenerImpl;
import de.waterdu.atlantis.network.internal.ConnectionFrames;
import de.waterdu.atlantis.network.internal.FrameConnection;
import de.waterdu.atlantis.network.internal.Frames;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.List;

/**
 * The client side of the {@code atlantis:main} channel. It reads the frames that come to the client with
 * {@link Frames}, runs their handlers on the client main thread, and sends frames to the server through the
 * {@link ClientChannel} of the loader. Only client code uses it: a dedicated server never loads it.
 */
public final class ClientNetwork {

    private static final int EXPIRE_INTERVAL_TICKS = 20;

    private static volatile @Nullable ClientChannel channel;
    private static volatile WeakReference<Connection> lastConnection = new WeakReference<>(null);
    private static int ticks;

    /**
     * Prevents instantiation.
     */
    private ClientNetwork() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Installs the channel of the loader, and the receiver of the frames that come to the client into
     * {@link Frames}. The client entry point of each loader calls it once.
     *
     * @param channel the channel of the loader
     */
    public static void install(ClientChannel channel) {
        ClientNetwork.channel = channel;
        Frames.installClient(ClientNetwork::receive);
    }

    /**
     * Checks if the server of a connection can get frames.
     *
     * @param listener the client listener of the connection
     * @return {@code true} if a channel is installed and the loader says that the server has it
     */
    public static boolean canSend(PacketListener listener) {
        var channel = ClientNetwork.channel;
        return channel != null && channel.canSend(listener);
    }

    /**
     * Sends frames to the server as one unit, such as all the frames of one {@code FrameWriter.write} result. It never
     * throws for a server without the channel. On NeoForge the server can remove the channel between the check and the
     * send, or between two frames of the unit, and NeoForge then refuses the send: the frames that are left are not
     * sent.
     *
     * @param listener the client listener of the connection
     * @param frames the data of the frames, in the order to send them
     * @return {@code true} if the frames were sent, {@code false} if the server does not have the channel, removed it
     *     during the send, or the connection closed
     */
    public static boolean send(PacketListener listener, List<byte[]> frames) {
        var channel = ClientNetwork.channel;
        if (channel == null || !channel.canSend(listener)) {
            return false;
        }

        var state = ClientNetwork.frames(listener);
        if (state == null) {
            return false;
        }

        try {
            state.sendAll(frames, frame -> channel.send(listener, frame));
            return true;
        } catch (UnsupportedOperationException e) {
            AtlantisLogger.debug("Did not send frames to the server, which removed the channel: {}", e.toString());
            return false;
        }
    }

    /**
     * Gives the registries that frames of a connection use. In the game these are the registries of the connection. In
     * the configuration phase the client has only the built-in registries.
     *
     * @param listener the client listener of the connection
     * @return the registries
     */
    public static RegistryAccess registryAccess(PacketListener listener) {
        if (listener instanceof ClientPacketListener game) {
            return game.registryAccess();
        }
        return RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    /**
     * Gives the frame state of the connection of a client listener.
     *
     * @param listener the client listener
     * @return the state, or {@code null} after the connection handled its disconnection
     */
    public static @Nullable ConnectionFrames frames(PacketListener listener) {
        return ((FrameConnection) ClientNetwork.connection(listener)).atlantis$frames();
    }

    /**
     * Drops the message parts of the last connection that got a frame when they waited too long, once a second. The
     * client tick of each loader calls it.
     */
    public static void tick() {
        if (++ticks % EXPIRE_INTERVAL_TICKS != 0) {
            return;
        }

        var connection = lastConnection.get();
        if (connection != null) {
            Frames.expire(((FrameConnection) connection).atlantis$existingFrames());
        }
    }

    /**
     * Gets a frame on the thread that the loader delivers it on, and passes it to {@link Frames}.
     *
     * @param listener the client listener of the connection
     * @param data the bytes of the frame
     */
    private static void receive(PacketListener listener, byte[] data) {
        var connection = ClientNetwork.connection(listener);
        var state = ((FrameConnection) connection).atlantis$frames();
        if (state == null) {
            return;
        }

        if (lastConnection.get() != connection) {
            lastConnection = new WeakReference<>(connection);
        }

        Frames.acceptOnClient(listener, state, ClientNetwork.registryAccess(listener), data, Minecraft.getInstance());
    }

    /**
     * @param listener a client listener
     * @return the connection of the listener
     */
    private static Connection connection(PacketListener listener) {
        return ((MixinClientCommonPacketListenerImpl) listener).atlantis$getConnection();
    }
}
