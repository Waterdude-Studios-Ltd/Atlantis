package de.waterdu.atlantis.gametest.network;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.mixin.network.MixinServerConfigurationPacketListenerImplTasks;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameConnection;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameReader;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.network.internal.frame.PartAssembler;
import de.waterdu.atlantis.network.internal.handshake.Hello;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.config.JoinWorldTask;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Plays a client against a real {@link ServerConfigurationPacketListenerImpl} of the running loader, over an embedded
 * connection. The script calls the handlers of the listener with the packets that a client would send, on the server
 * thread, and records the packets that the server sends. It gets no answers from a real client, so each test sends the
 * packets of the client that it plays, in the order that client sends them.
 * <p>
 * The script of a client with Atlantis is the script of a Fabric client: it registers {@code atlantis:main} before it
 * answers the first ping. A NeoForge client on a NeoForge server negotiates with NeoForge's own query and registry
 * sync, which are internal, so no script plays it.
 */
final class ConfigurationScript implements AutoCloseable {

    /**
     * The ID of the first ping of NeoForge's configuration.
     */
    static final int NEOFORGE_PING = 0;

    /**
     * The ID of the first ping of Fabric's configuration.
     */
    static final int FABRIC_PING = 0xFAB71C;

    private final MinecraftServer server;
    private final Connection connection;
    private ServerConfigurationPacketListenerImpl listener;
    private final GameProfile profile;
    private final List<Packet<?>> sent = new ArrayList<>();
    private @Nullable ServerPlayer placed;
    private boolean closed;

    /**
     * Creates a script over a new connection in the configuration phase.
     *
     * @param server the server
     * @param connection the connection
     * @param listener the configuration listener of the connection
     * @param profile the profile of the player of the connection
     */
    private ConfigurationScript(MinecraftServer server, Connection connection, ServerConfigurationPacketListenerImpl listener, GameProfile profile) {
        this.server = server;
        this.connection = connection;
        this.listener = listener;
        this.profile = profile;
    }

    /**
     * Opens a connection in the configuration phase, as the login phase leaves it, and starts the configuration.
     *
     * @param helper the helper of the running test
     * @return the script
     */
    static ConfigurationScript start(GameTestHelper helper) {
        return ConfigurationScript.start(helper, new GameProfile(UUID.randomUUID(), "test-configuring"));
    }

    /**
     * Opens a connection in the configuration phase for a given profile, as the login phase leaves it, and starts the
     * configuration. This lets a second connection log in with the account of another one.
     *
     * @param helper the helper of the running test
     * @param profile the profile of the player of the connection
     * @return the script
     */
    static ConfigurationScript start(GameTestHelper helper, GameProfile profile) {
        var server = helper.getLevel().getServer();
        var connection = GameTestPlayers.connection();
        connection.setupOutboundProtocol(ConfigurationProtocols.CLIENTBOUND);
        var listener = new ServerConfigurationPacketListenerImpl(server, connection, CommonListenerCookie.createInitial(profile, false));
        connection.setupInboundProtocol(ConfigurationProtocols.SERVERBOUND, listener);
        var script = new ConfigurationScript(server, connection, listener, profile);
        listener.startConfiguration();
        return script;
    }

    /**
     * Follows a reconfiguration of the placed player: the script goes on with the new configuration listener of the
     * connection, answers the ping that the server waits for before it starts the configuration, and forgets the
     * packets that the server sent before.
     *
     * @throws GameTestAssertException if the connection is not in the configuration phase, or the server sent no ping
     */
    void followReconfiguration() {
        this.followAcknowledgement();
        var pings = this.barrierPings();
        if (pings.isEmpty()) {
            throw new GameTestAssertException("The server sent no ping after the acknowledgement");
        }

        this.pong(pings.getLast());
        this.sent();
        this.sent.clear();
    }

    /**
     * Follows a reconfiguration of the placed player up to the acknowledgement: the script goes on with the new
     * configuration listener of the connection, but does not answer the ping of the server.
     *
     * @throws GameTestAssertException if the connection is not in the configuration phase
     */
    void followAcknowledgement() {
        if (!(this.connection.getPacketListener() instanceof ServerConfigurationPacketListenerImpl configuration)) {
            throw new GameTestAssertException("The connection is not in the configuration phase");
        }

        this.listener = configuration;
        this.placed = null;
    }

    /**
     * @return the loader that runs
     */
    static AtlantisGameTest.Loader loader() {
        return AtlantisGameTest.Loader.running();
    }

    /**
     * Plays a client with Atlantis up to the hello request of the server: on NeoForge it registers the channel,
     * answers the first ping and the request for its known packs; on Fabric it registers the channel and answers the
     * first ping.
     */
    void joinWithTheChannel() {
        this.register(AtlantisFrame.ID);
        if (loader() == AtlantisGameTest.Loader.NEOFORGE) {
            this.pong(NEOFORGE_PING);
            this.knownPacks();
        } else {
            this.pong(FABRIC_PING);
        }
    }

    /**
     * Plays the rest of the configuration after the hello task finished: on Fabric the registry sync comes after the
     * task, so it answers the request for its known packs.
     */
    void afterTheHelloTask() {
        if (loader() == AtlantisGameTest.Loader.FABRIC) {
            this.knownPacks();
        }
    }

    /**
     * Checks if the hello task finished, from the packets that the server sent after it: on NeoForge the finish of the
     * configuration, on Fabric the request for the known packs.
     *
     * @return {@code true} if the hello task finished
     */
    boolean helloTaskFinished() {
        return loader() == AtlantisGameTest.Loader.NEOFORGE ? this.finished() : this.sent().stream().anyMatch(ClientboundSelectKnownPacks.class::isInstance);
    }

    /**
     * Ticks the connection, as the server does once per tick for each real connection.
     */
    void tick() {
        this.connection.tick();
    }

    /**
     * Answers a ping.
     *
     * @param id the ID of the ping
     */
    void pong(int id) {
        this.listener.handlePong(new ServerboundPongPacket(id));
    }

    /**
     * Registers a channel, as the client of the other loader does: NeoForge gets {@code MinecraftRegisterPayload},
     * Fabric gets {@code RegistrationPayload}.
     *
     * @param channel the ID of the channel
     */
    void register(ResourceLocation channel) {
        GameTestConnections.registerChannel(this.listener, channel);
    }

    /**
     * Answers the request for the known packs with no packs.
     */
    void knownPacks() {
        this.listener.handleSelectKnownPacks(new ServerboundSelectKnownPacks(List.of()));
    }

    /**
     * Sends a frame of the channel to the server.
     *
     * @param data the bytes of the frame
     */
    void frame(byte[] data) {
        this.listener.handleCustomPayload(new ServerboundCustomPayloadPacket(new AtlantisFrame(data)));
    }

    /**
     * Sends the hello of a client.
     *
     * @param info the info of the client
     */
    void hello(ClientInfo info) {
        var reply = new Hello.Reply(info);
        for (var frame : FrameWriter.write(FrameKind.HELLO, reply::write, this.server.registryAccess(), PacketFlow.SERVERBOUND)) {
            this.frame(frame);
        }
    }

    /**
     * Ends the configuration and places the player in the world, which logs it in. It does what
     * {@code handleConfigurationFinished} does for the client's finish, but without its check of the player limit:
     * the GameTest server takes one player and lets no player pass the limit. It finishes the join task, and places
     * the player as {@link GameTestPlayers#mock} does.
     *
     * @return the player
     * @throws GameTestAssertException if the join task is not the current task
     */
    ServerPlayer finishConfiguration() {
        try {
            ((MixinServerConfigurationPacketListenerImplTasks) (Object) this.listener).atlantis$finishCurrentTask(JoinWorldTask.TYPE);
        } catch (IllegalStateException e) {
            throw new GameTestAssertException("The configuration did not reach the join: " + e.getMessage());
        }

        var players = this.server.getPlayerList();
        var player = players.getPlayerForLogin(this.profile, ClientInformation.createDefault());
        players.placeNewPlayer(this.connection, player, CommonListenerCookie.createInitial(this.profile, false));
        this.placed = player;
        return player;
    }

    /**
     * @return every packet that the server sent on the connection so far
     */
    List<Packet<?>> sent() {
        this.sent.addAll(GameTestConnections.sent(this.connection));
        return List.copyOf(this.sent);
    }

    /**
     * @return the IDs of the pings that the server sent, other than the first ping of each loader
     */
    List<Integer> barrierPings() {
        return this.sent().stream()
                .filter(ClientboundPingPacket.class::isInstance)
                .map(packet -> ((ClientboundPingPacket) packet).getId())
                .filter(id -> id != NEOFORGE_PING && id != FABRIC_PING)
                .toList();
    }

    /**
     * Gives the packets that the server sent since the last call of this method, and forgets them.
     *
     * @return the packets
     */
    List<Packet<?>> takeSent() {
        var packets = this.sent();
        this.sent.clear();
        return packets;
    }

    /**
     * @return the hello requests that the server sent
     */
    List<Hello.Request> helloRequests() {
        var requests = new ArrayList<Hello.Request>();
        var parts = new PartAssembler(PacketFlow.CLIENTBOUND);
        for (var packet : this.sent()) {
            if (packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof AtlantisFrame frame) {
                var read = FrameReader.read(frame.data(), this.server.registryAccess(), parts);
                if (read != null && read.kind() == FrameKind.HELLO_REQUEST) {
                    requests.add(Hello.Request.read(read));
                }
            }
        }
        return requests;
    }

    /**
     * @return {@code true} if the server sent the finish of the configuration
     */
    boolean finished() {
        return this.sent().stream().anyMatch(ClientboundFinishConfigurationPacket.class::isInstance);
    }

    /**
     * @return {@code true} if the connection is still open
     */
    boolean connected() {
        return this.connection.isConnected();
    }

    /**
     * @return the frame state of the connection, or {@code null} after the disconnect
     */
    @Nullable ConnectionFrames frames() {
        return ((FrameConnection) this.connection).atlantis$existingFrames();
    }

    /**
     * Closes the connection without handling its disconnection, as the network thread does. The server handles it later,
     * in {@link #close()}.
     */
    void closeChannel() {
        this.connection.disconnect(Component.literal("GameTest"));
    }

    /**
     * Disconnects the client: logs the player out if it was placed, or closes the connection in the configuration
     * phase. A second close does nothing.
     */
    @Override
    public void close() {
        if (this.closed) {
            return;
        }

        this.closed = true;
        if (this.placed != null) {
            GameTestPlayers.logOut(this.placed);
            return;
        }

        this.connection.disconnect(Component.literal("GameTest"));
        this.connection.handleDisconnection();
    }
}
