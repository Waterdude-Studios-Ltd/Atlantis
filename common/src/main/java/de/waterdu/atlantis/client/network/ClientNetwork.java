package de.waterdu.atlantis.client.network;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mixin.network.client.MixinClientCommonPacketListenerImpl;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.network.internal.MessageRegistry;
import de.waterdu.atlantis.network.internal.Peer;
import de.waterdu.atlantis.network.internal.Requests;
import de.waterdu.atlantis.network.internal.SyncedValues;
import de.waterdu.atlantis.network.internal.frame.BadFrameException;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameConnection;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameRate;
import de.waterdu.atlantis.network.internal.frame.FrameReader;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.network.internal.handshake.Hello;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.PacketFlow;
import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The client side of the {@code atlantis:main} channel. It reads the frames that come to the client with
 * {@link Frames}, runs their handlers on the client main thread, and sends frames to the server through the
 * {@link ClientChannel} of the loader. It answers the hello request of the server with the hello of this client, and
 * passes the messages and replies of the server to {@link MessageRegistry}, and its synced values to
 * {@link SyncedValues}.
 * Only client code uses it: a dedicated server never loads it.
 */
public final class ClientNetwork {

    private static final int EXPIRE_INTERVAL_TICKS = 20;

    private static @Nullable ClientChannel channel;
    private static FrameRate sendRate = FrameRate.forSending();
    private static volatile WeakReference<Connection> lastConnection = new WeakReference<>(null);
    private static int ticks;

    /**
     * Prevents instantiation.
     */
    private ClientNetwork() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Installs the channel of the loader, the receiver of the frames that come to the client into {@link Frames}, the
     * client handlers of {@link FrameKind#HELLO_REQUEST}, {@link FrameKind#MESSAGE}, {@link FrameKind#REPLY},
     * {@link FrameKind#SYNC} and {@link FrameKind#ADDONS_OFF}, and the link of this client to its server into
     * {@link MessageRegistry} and {@link SyncedValues}. The client entry point of each loader calls it once. It sets the
     * channel and the rate before it installs the rest, so each thread that comes through {@link Frames} or
     * {@link MessageRegistry} sees them.
     *
     * @param channel the channel of the loader
     */
    public static void install(ClientChannel channel) {
        ClientNetwork.channel = channel;
        ClientNetwork.sendRate = FrameRate.forSending();
        Frames.installClient(ClientNetwork::receive);
        Frames.handleOnClient(FrameKind.HELLO_REQUEST, ClientNetwork::onHelloRequest);
        Frames.handleOnClient(FrameKind.MESSAGE, ClientNetwork::onMessage);
        Frames.handleOnClient(FrameKind.REPLY, ClientNetwork::onMessage);
        Frames.handleOnClient(FrameKind.SYNC, ClientNetwork::onSync);
        Frames.handleOnClient(FrameKind.ADDONS_OFF, ClientNetwork::onAddonsOff);
        MessageRegistry.installClient(ClientNetwork::server);
        SyncedValues.installClient(ClientNetwork::gameFrames, ClientNetwork::isEnabledInGame);
    }

    /**
     * Gives the addons whose messages are on for a connection: the server has the protocol version of this client, and
     * has each addon with the schema hash that the addon has on this client, and did not turn it off since. The hello
     * request of the server sets them, and {@link FrameKind#ADDONS_OFF} changes them.
     *
     * @param listener the client listener of the connection
     * @return the IDs of the addons, or none before the hello request or after the connection closed
     */
    public static Set<String> enabledAddons(PacketListener listener) {
        return ClientNetwork.enabledAddons(ClientNetwork.frames(listener));
    }

    /**
     * Gives the addons whose messages are on for a connection, as {@link #enabledAddons(PacketListener)} does.
     *
     * @param state the frame state of the connection, or {@code null} if it has none
     * @return the IDs of the addons
     */
    static Set<String> enabledAddons(@Nullable ConnectionFrames state) {
        var addons = state == null ? null : state.attached(ServerAddons.class);
        return addons == null ? Set.of() : addons.enabled;
    }

    /**
     * Gives the addons that the last hello request of the server turned on for a connection, also those that the server
     * turned off since.
     *
     * @param state the frame state of the connection, or {@code null} if it has none
     * @return the IDs of the addons
     */
    static Set<String> advertisedAddons(@Nullable ConnectionFrames state) {
        var addons = state == null ? null : state.attached(ServerAddons.class);
        return addons == null ? Set.of() : addons.advertised;
    }

    /**
     * Records the addons that a hello request of the server turned on for a connection.
     *
     * @param state the frame state of the connection
     * @param addons the IDs of the addons that both sides have with the same schema hash
     */
    static void turnOn(ConnectionFrames state, Set<String> addons) {
        var known = state.attachment(ServerAddons.class, ServerAddons::new);
        known.advertised = Set.copyOf(addons);
        known.enabled = known.advertised;
    }

    /**
     * Records the addons that the server turned off, and turns the other addons of its last hello request on again. This
     * client forgets the synced values of each addon that goes off, without a call of their listeners.
     *
     * @param state the frame state of the connection
     * @param off the IDs of the addons that are off
     */
    static void turnOff(ConnectionFrames state, Set<String> off) {
        var known = state.attachment(ServerAddons.class, ServerAddons::new);
        var enabled = new HashSet<>(known.advertised);
        enabled.removeAll(off);

        var before = known.enabled;
        known.enabled = Set.copyOf(enabled);
        for (var addonId : before) {
            if (!enabled.contains(addonId)) {
                SyncedValues.forgetOnClient(state, addonId);
            }
        }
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
     *     during the send, the connection closed, or the frames would go above the rate of {@link FrameRate}, which
     *     the server checks too
     */
    public static boolean send(PacketListener listener, List<byte[]> frames) {
        var channel = ClientNetwork.channel;
        if (channel == null || !channel.canSend(listener)) {
            return false;
        }

        var state = ClientNetwork.frames(listener);
        if (state == null || !sendRate.tryAcquire(frames.size(), ClientNetwork.size(frames), System.nanoTime())) {
            return false;
        }

        return ClientNetwork.sendUnlimited(channel, listener, state, frames);
    }

    /**
     * Ends the game state of a connection when a configuration of the connection starts:
     * <ul>
     *     <li>It forgets the addons whose messages were on. The server decides them again with its hello request. A
     *     server that does not send one, such as a server without Atlantis behind a proxy, or one whose hello timed out,
     *     leaves none on.</li>
     *     <li>It forgets the synced values, with {@link SyncedValues#onConfigurationStart(ConnectionFrames)}. The server
     *     sends them again after the login.</li>
     *     <li>It fails the requests that wait for a reply, with {@link Requests#onConfigurationStart()}.</li>
     * </ul>
     *
     * @param connection the connection
     */
    public static void onConfigurationStart(Connection connection) {
        var state = ((FrameConnection) connection).atlantis$existingFrames();
        if (state == null) {
            return;
        }

        var addons = state.attached(ServerAddons.class);
        if (addons != null) {
            addons.advertised = Set.of();
            addons.enabled = Set.of();
            addons.helloSent = false;
        }

        SyncedValues.onConfigurationStart(state);

        var requests = state.attached(Requests.class);
        if (requests != null) {
            requests.onConfigurationStart();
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
     * Once a second, drops the message parts of the last connection that got a frame when they waited too long, and
     * fails the requests that waited too long for their reply with {@link Requests#expireAll(long)}. The client tick of
     * each loader calls it.
     */
    public static void tick() {
        if (++ticks % EXPIRE_INTERVAL_TICKS != 0) {
            return;
        }

        var connection = lastConnection.get();
        if (connection != null) {
            Frames.expire(((FrameConnection) connection).atlantis$existingFrames());
        }

        Requests.expireAll(System.nanoTime());
    }

    /**
     * @return the limits of the frames that this client sends on all its connections. The server keeps the limits of a
     *     player across connections too, so a new connection of this client does not start with full ones.
     */
    static FrameRate sendRate() {
        return sendRate;
    }

    /**
     * Sends frames to the server as one unit, without a check of the rate.
     *
     * @param channel the channel of the loader, which the server has
     * @param listener the client listener of the connection
     * @param state the frame state of the connection
     * @param frames the data of the frames, in the order to send them
     * @return {@code true} if the frames were sent, {@code false} if the server removed the channel during the send
     */
    private static boolean sendUnlimited(ClientChannel channel, PacketListener listener, ConnectionFrames state, List<byte[]> frames) {
        try {
            state.sendAll(frames, frame -> channel.send(listener, frame));
            return true;
        } catch (UnsupportedOperationException e) {
            AtlantisLogger.debug("Did not send frames to the server, which removed the channel: {}", e.toString());
            return false;
        }
    }

    /**
     * @param frames the data of frames
     * @return the number of bytes of all frames
     */
    private static long size(List<byte[]> frames) {
        var size = 0L;
        for (var frame : frames) {
            size += frame.length;
        }

        return size;
    }

    /**
     * Gives the server that this client is in the game on.
     *
     * @return the server, or {@code null} if this client is not in the game
     */
    private static @Nullable Peer server() {
        var listener = Minecraft.getInstance().getConnection();
        return listener == null ? null : new ServerPeer(listener);
    }

    /**
     * Handles a message or reply of the server, on the client main thread, with {@link MessageRegistry}.
     *
     * @param listener the client listener of the connection
     * @param connection the frame state of the connection
     * @param frame the message or reply
     * @throws BadFrameException if the frame came in the configuration phase, or is bad
     */
    private static void onMessage(PacketListener listener, ConnectionFrames connection, FrameReader.Frame frame) {
        if (!(listener instanceof ClientPacketListener game)) {
            throw new BadFrameException("The server sent a " + frame.kind() + " frame in the configuration phase");
        }

        MessageRegistry.receiveOnClient(new ServerPeer(game), connection, frame);
    }

    /**
     * Handles the synced values of the server, on the client main thread, with {@link SyncedValues}.
     *
     * @param listener the client listener of the connection
     * @param connection the frame state of the connection
     * @param frame the {@code SYNC} frame
     * @throws BadFrameException if the frame came in the configuration phase, or cannot be read
     */
    private static void onSync(PacketListener listener, ConnectionFrames connection, FrameReader.Frame frame) {
        if (!(listener instanceof ClientPacketListener game)) {
            throw new BadFrameException("The server sent a SYNC frame in the configuration phase");
        }

        SyncedValues.receiveOnClient(connection, frame, addonId -> new ServerPeer(game).isEnabled(addonId));
    }

    /**
     * Handles the addons that the server turned off or on, on the client main thread, with
     * {@link #turnOff(ConnectionFrames, Set)}.
     *
     * @param listener the client listener of the connection
     * @param connection the frame state of the connection
     * @param frame the {@code ADDONS_OFF} frame
     * @throws BadFrameException if the frame came in the configuration phase, or cannot be read
     */
    private static void onAddonsOff(PacketListener listener, ConnectionFrames connection, FrameReader.Frame frame) {
        if (!(listener instanceof ClientPacketListener)) {
            throw new BadFrameException("The server sent an ADDONS_OFF frame in the configuration phase");
        }
        ClientNetwork.turnOff(connection, Hello.readIds(frame));
    }

    /**
     * Gives the frame state of the connection that this client is in the game on, for the synced values that it got.
     *
     * @return the state, or {@code null} if this client is not in the game
     */
    private static @Nullable ConnectionFrames gameFrames() {
        var listener = Minecraft.getInstance().getConnection();
        return listener == null ? null : ClientNetwork.frames(listener);
    }

    /**
     * Checks if the messages and synced values of an addon are on for the connection that this client is in the game
     * on.
     *
     * @param addonId the ID of the addon
     * @return {@code true} if this client is in the game and the addon is on for its connection
     */
    private static boolean isEnabledInGame(String addonId) {
        var listener = Minecraft.getInstance().getConnection();
        return listener != null && new ServerPeer(listener).isEnabled(addonId);
    }

    /**
     * Handles the hello request of the server, on the client main thread: records the addons whose messages are on for
     * the connection, and replies with the hello of this client through the listener that got the request. A
     * reconfiguration sends a new request on the same connection, which replaces the addons. An addon that is off on this
     * client, for example because its setup failed, is left out, so that the server uses its fallback for clients without the
     * addon. In single player it stays in, because both sides share the addon and it can be on again later.
     * {@link #sendHello} sends the hello.
     *
     * @param listener the client listener of the connection
     * @param connection the frame state of the connection
     * @param frame the hello request
     * @throws BadFrameException if the request cannot be read
     */
    private static void onHelloRequest(PacketListener listener, ConnectionFrames connection, FrameReader.Frame frame) {
        var request = Hello.Request.read(frame);
        var local = new HashMap<>(AddonSchemas.current());
        if (ServerUtils.server() == null) {
            local.keySet().removeIf(Handshake::isOff);
        }

        var enabled = new HashSet<String>();
        if (request.protocol() == Network.PROTOCOL) {
            request.addons().forEach((id, hash) -> {
                if (hash.equals(local.get(id))) {
                    enabled.add(id);
                }
            });
        }

        ClientNetwork.turnOn(connection, enabled);
        var state = connection.attachment(ServerAddons.class, ServerAddons::new);

        var addons = new HashMap<String, ClientInfo.AddonInfo>();
        local.forEach((id, hash) -> {
            var container = Trident.container(id);
            if (container != null) {
                addons.put(id, new ClientInfo.AddonInfo(container.metadata().version(), hash));
            }
        });

        var reply = new Hello.Reply(new ClientInfo(Atlantis.VERSION, Network.PROTOCOL, addons));
        var frames = FrameWriter.write(FrameKind.HELLO, reply::write, ClientNetwork.registryAccess(listener), PacketFlow.SERVERBOUND);
        if (!ClientNetwork.sendHello(listener, connection, state, frames)) {
            AtlantisLogger.debug("Could not send the Atlantis hello to the server, which does not have the channel or asked for it again above the rate");
        }
    }

    /**
     * Sends the hello of this client. The first hello of each configuration goes out also when this client is at its
     * rate, such as after a large message just before a reconfiguration: without it, no messages would go until the next
     * join. The larger burst of the server has room for it. An honest server asks once, so each other hello keeps to the
     * rate.
     *
     * @param listener the client listener of the connection
     * @param connection the frame state of the connection
     * @param state the addons of the server, which record that the free hello of the configuration went
     * @param frames the data of the frames of the hello
     * @return {@code true} if the hello was sent
     */
    private static boolean sendHello(PacketListener listener, ConnectionFrames connection, ServerAddons state, List<byte[]> frames) {
        var channel = ClientNetwork.channel;
        if (state.helloSent || channel == null || !channel.canSend(listener)) {
            return ClientNetwork.send(listener, frames);
        }

        state.helloSent = true;
        return ClientNetwork.sendUnlimited(channel, listener, connection, frames);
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

    /**
     * The server of a client in the game.
     *
     * @param listener the game listener of the client
     */
    private record ServerPeer(ClientPacketListener listener) implements Peer {

        /**
         * @return {@code "the server"}
         */
        @Override
        public String name() {
            return "the server";
        }

        /**
         * @param addonId the ID of the addon
         * @return {@code true} if the messages of the addon are on for the connection, and the addon is still loaded on
         *     this client
         */
        @Override
        public boolean isEnabled(String addonId) {
            return ClientNetwork.enabledAddons(this.listener).contains(addonId) && AddonSchemas.current().containsKey(addonId);
        }

        /**
         * @param addonId the ID of the addon
         * @return {@code true} if the hello request of the server turned the messages of the addon on
         */
        @Override
        public boolean wasAdvertised(String addonId) {
            return ClientNetwork.advertisedAddons(ClientNetwork.frames(this.listener)).contains(addonId);
        }

        /**
         * @return the registries of the connection
         */
        @Override
        public RegistryAccess registryAccess() {
            return this.listener.registryAccess();
        }

        /**
         * @param frames the data of the frames
         * @return {@code true} if the frames were sent
         */
        @Override
        public boolean send(List<byte[]> frames) {
            return ClientNetwork.send(this.listener, frames);
        }

        /**
         * @param task the task to run on the client main thread
         */
        @Override
        public void execute(Runnable task) {
            Minecraft.getInstance().execute(task);
        }

        /**
         * @return {@code true} while the connection is connected
         */
        @Override
        public boolean isConnected() {
            return this.listener.getConnection().isConnected();
        }

        /**
         * @return the frame state of the connection
         */
        @Override
        public @Nullable ConnectionFrames frames() {
            return ClientNetwork.frames(this.listener);
        }

        /**
         * @return a table that keeps the connection and the client main thread, not the listener
         */
        @Override
        public Requests newRequests() {
            var connection = this.listener.getConnection();
            return new Requests(connection::isConnected, Minecraft.getInstance());
        }
    }

    /**
     * The addons that the last hello request turned on for a connection, those of them that are on now, and whether the
     * free hello of its configuration went, an attachment of the frame state of the connection.
     */
    private static final class ServerAddons {

        private Set<String> advertised = Set.of();
        private volatile Set<String> enabled = Set.of();
        private boolean helloSent;
    }
}
