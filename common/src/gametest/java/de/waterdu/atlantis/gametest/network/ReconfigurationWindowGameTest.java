package de.waterdu.atlantis.gametest.network;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalServerChannel;
import net.minecraft.core.RegistryAccess;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.UnconfiguredPipelineHandler;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ServerboundClientInformationPacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerboundConfigurationAcknowledgedPacket;
import net.minecraft.network.protocol.handshake.ClientIntent;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.network.protocol.handshake.ServerHandshakePacketListener;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;

import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tests a reconfiguration over two real connections with their encoders and network threads, while the main thread of
 * the client is slow. The test plays that main thread, and does the steps of vanilla's
 * {@code ClientPacketListener.handleConfigurationStart} one by one.
 */
public final class ReconfigurationWindowGameTest {

    private static final int TIMEOUT = 100000;

    private static final int GAP_TICKS = 5;

    /**
     * Prevents instantiation.
     */
    private ReconfigurationWindowGameTest() {}

    /**
     * Checks that a slow client stays connected in both gaps of a reconfiguration. Before its acknowledgement, the
     * server ticks the connection, and the server thread and another thread send packets of the game. Between the
     * acknowledgement and the setup of the outbound protocol of the client, no payload may come, because the loaders
     * answer the first payloads at once on the network thread. After that, the configuration starts.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(timeoutTicks = TIMEOUT)
    public static void aSlowClientStaysConnected(GameTestHelper helper) {
        var registries = helper.getLevel().getServer().registryAccess();
        var pair = Pair.open(registries);
        var player = new AtomicReference<ServerPlayer>();
        GameTestWaits.atTheEnd(helper, pair::close);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(pair.ready.get(), "the client did not connect"))
                .thenExecute(() -> {
                    GameTestConnections.acceptAllPayloads(pair.client);
                    GameTestConnections.acceptAllPayloads(pair.server);
                    pair.client.setupOutboundProtocol(GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries)));
                    pair.server.setupOutboundProtocol(GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries)));
                    player.set(GameTestPlayers.survival(helper, pair.server));
                    pair.server.tick();
                    player.get().giveExperiencePoints(1);
                    HandshakeGameTest.reconfigure(player.get());
                })
                .thenWaitUntil(() -> pair.assertMainThreadHasWork(helper, "the start of the reconfiguration"))
                .thenExecute(() -> {
                    for (var i = 0; i < GAP_TICKS; i++) {
                        pair.server.tick();
                    }

                    player.get().connection.send(new ClientboundSetHealthPacket(1.0F, 1, 0.0F));
                    CompletableFuture.runAsync(() -> player.get().connection.send(new ClientboundSetHealthPacket(2.0F, 1, 0.0F))).join();
                })
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> {
                    helper.assertTrue(pair.client.isConnected(), "the client was disconnected before its acknowledgement");
                    pair.client.mainThread.remove().run();
                })
                .thenWaitUntil(() -> pair.assertMainThreadHasWork(helper, "the ping after the acknowledgement"))
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> {
                    helper.assertTrue(pair.client.isConnected(), "the client was disconnected after its acknowledgement");
                    helper.assertValueEqual(pair.client.payloads.get(), 0, "payloads before the outbound protocol of the client");

                    pair.client.setupOutboundProtocol(ConfigurationProtocols.SERVERBOUND);
                    pair.client.mainThread.remove().run();
                })
                .thenWaitUntil(() -> helper.assertTrue(pair.client.payloads.get() > 0, "the configuration did not start"))
                .thenWaitUntil(GameTestWaits.settled(helper))
                .thenExecute(() -> helper.assertTrue(pair.client.isConnected(), "the client was disconnected in the configuration"))
                .thenSucceed();
    }

    /**
     * A client and a server connection over a local channel, with the pipelines of a single-player connection.
     *
     * @param acceptor the channel that accepted the client
     * @param server the connection of the server
     * @param client the client
     * @param ready {@code true} after the server read the handshake packet, so that both protocols can change
     */
    private record Pair(Channel acceptor, Connection server, SlowClient client, AtomicBoolean ready) {

        /**
         * Connects a client to a server connection, and ends the handshake phase of both. The client gets the packets
         * of the game from then on.
         *
         * @param registries the registries of the server
         * @return the pair
         */
        static Pair open(RegistryAccess registries) {
            var ready = new AtomicBoolean();
            var server = new Connection(PacketFlow.SERVERBOUND);
            server.setListenerForServerboundHandshake(new Handshaking(server, ready));
            var acceptor = new ServerBootstrap()
                    .channel(LocalServerChannel.class)
                    .group(Connection.LOCAL_WORKER_GROUP.get())
                    .childHandler(new ChannelInitializer<>() {

                        /**
                         * Adds the handlers of the server connection.
                         *
                         * @param channel the channel of the server connection
                         */
                        @Override
                        protected void initChannel(Channel channel) {
                            Connection.configureInMemoryPipeline(channel.pipeline(), PacketFlow.SERVERBOUND);
                            server.configurePacketHandler(channel.pipeline());
                        }
                    })
                    .bind(new LocalAddress("atlantis-gametest-" + UUID.randomUUID()))
                    .syncUninterruptibly()
                    .channel();

            var client = SlowClient.connect(acceptor);
            client.setupInbound(GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries)));
            client.send(new ClientIntentionPacket(0, "gametest", 0, ClientIntent.LOGIN));

            return new Pair(acceptor, server, client, ready);
        }

        /**
         * Waits for work of the main thread of the client. It does not wait on a closed connection, so that the check
         * after it fails.
         *
         * @param helper the helper of the running test
         * @param work the name of the work
         */
        void assertMainThreadHasWork(GameTestHelper helper, String work) {
            helper.assertTrue(!this.client.isConnected() || !this.client.mainThread.isEmpty(), work + " did not come");
        }

        /**
         * Closes both connections and handles the disconnection of the server, as its tick does.
         */
        void close() {
            this.client.disconnect(Component.literal("GameTest"));
            this.server.disconnect(Component.literal("GameTest"));
            this.server.handleDisconnection();
            this.acceptor.close();
        }
    }

    /**
     * Reads the handshake packet, which only ends the first protocol of both connections here.
     *
     * @param connection the connection of the server
     * @param ready becomes {@code true} when the packet is read
     */
    private record Handshaking(Connection connection, AtomicBoolean ready) implements ServerHandshakePacketListener {

        /**
         * Records that the packet is read.
         *
         * @param packet the packet
         */
        @Override
        public void handleIntention(ClientIntentionPacket packet) {
            this.ready.set(true);
        }

        /**
         * Does nothing.
         *
         * @param details the reason
         */
        @Override
        public void onDisconnect(DisconnectionDetails details) {}

        /**
         * @return {@code true} if the connection is open
         */
        @Override
        public boolean isAcceptingMessages() {
            return this.connection.isConnected();
        }
    }

    /**
     * The connection of a client. It answers a payload of the configuration on the network thread, as the clients of
     * both loaders do for the first ones, and queues the start of a reconfiguration and the pongs for the main thread,
     * as each client does. It ignores every other packet. It has no packet listener, because NeoForge's listener
     * interfaces of the client need classes that a dedicated server does not have.
     */
    private static final class SlowClient extends Connection {

        private final Queue<Runnable> mainThread = new ConcurrentLinkedQueue<>();
        private final AtomicInteger payloads = new AtomicInteger();
        private volatile Channel channel;
        private volatile boolean configuring;

        /**
         * Creates a client that is not connected yet.
         */
        private SlowClient() {
            super(PacketFlow.CLIENTBOUND);
        }

        /**
         * Connects a client to a local server channel, as {@link Connection#connectToLocalServer} does.
         *
         * @param acceptor the server channel
         * @return the connected client
         */
        static SlowClient connect(Channel acceptor) {
            var client = new SlowClient();
            client.channel = new Bootstrap()
                    .group(Connection.LOCAL_WORKER_GROUP.get())
                    .channel(LocalChannel.class)
                    .handler(new ChannelInitializer<>() {

                        /**
                         * Adds the handlers of the client connection.
                         *
                         * @param channel the channel of the client connection
                         */
                        @Override
                        protected void initChannel(Channel channel) {
                            Connection.configureInMemoryPipeline(channel.pipeline(), PacketFlow.CLIENTBOUND);
                            client.configurePacketHandler(channel.pipeline());
                        }
                    })
                    .connect(acceptor.localAddress())
                    .syncUninterruptibly()
                    .channel();
            return client;
        }

        /**
         * Sets up the protocol of the packets that come from the server.
         *
         * @param protocol the protocol
         */
        void setupInbound(ProtocolInfo<?> protocol) {
            this.channel.writeAndFlush(UnconfiguredPipelineHandler.setupInboundProtocol(protocol)).syncUninterruptibly();
        }

        /**
         * Handles a packet on the network thread.
         *
         * @param context the context of the channel
         * @param packet the packet
         */
        @Override
        protected void channelRead0(ChannelHandlerContext context, Packet<?> packet) {
            if (packet instanceof ClientboundStartConfigurationPacket) {
                this.mainThread.add(this::acknowledge);
            } else if (packet instanceof ClientboundPingPacket ping) {
                this.mainThread.add(() -> this.send(new ServerboundPongPacket(ping.getId())));
            } else if (packet instanceof ClientboundCustomPayloadPacket && this.configuring) {
                this.payloads.incrementAndGet();
                this.send(new ServerboundClientInformationPacket(ClientInformation.createDefault()));
            }
        }

        /**
         * Acknowledges the reconfiguration, up to the point where vanilla sets up the outbound protocol.
         */
        private void acknowledge() {
            this.configuring = true;
            this.setupInbound(ConfigurationProtocols.CLIENTBOUND);
            this.send(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
        }
    }
}
