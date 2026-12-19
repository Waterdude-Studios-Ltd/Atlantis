package de.waterdu.atlantis.gametest.network;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.trident.EarlyMixinGameTest;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.TineMessage;
import de.waterdu.atlantis.network.internal.AtlantisFrame;
import de.waterdu.atlantis.network.internal.BadFrames;
import de.waterdu.atlantis.network.internal.ConnectionFrames;
import de.waterdu.atlantis.network.internal.FrameKind;
import de.waterdu.atlantis.network.internal.FrameReader;
import de.waterdu.atlantis.network.internal.FrameWriter;
import de.waterdu.atlantis.network.internal.Frames;
import de.waterdu.atlantis.network.internal.Handshake;
import de.waterdu.atlantis.network.internal.MessageRegistry;
import de.waterdu.atlantis.network.internal.TineSchemas;
import de.waterdu.atlantis.trident.TineOwnership;
import de.waterdu.atlantis.trident.Trident;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tests the record messages of {@link Network} on a GameTest server, with the message record {@value #PING} of the
 * early fixture Tine ({@value EarlyMixinGameTest#EARLY_ID}) and mock players that get the channel as the client of
 * the other loader gives it.
 */
public final class MessagesGameTest {

    /**
     * The message record of the early fixture Tine: {@code EarlyPing(int number, String text)}.
     */
    public static final String PING = "de.waterdu.tridentearly.network.EarlyPing";

    private static final String NEOFORGE_FAKE_PLAYERS = "net.neoforged.neoforge.common.util.FakePlayerFactory";
    private static final String FABRIC_FAKE_PLAYER = "net.fabricmc.fabric.api.entity.FakePlayer";

    /**
     * Prevents instantiation.
     */
    private MessagesGameTest() {}

    /**
     * Checks that a message to a player whose client does not have the Tine of the message sends nothing, also when
     * the client has the channel, and that a message to a client with the Tine but without the channel sends nothing.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void toClientWithoutTheTineSendsNothing(GameTestHelper helper) {
        var withChannel = GameTestPlayers.mock(helper);
        var withTine = GameTestPlayers.mock(helper);
        GameTestConnections.registerChannel(withChannel.connection, AtlantisFrame.ID);
        MessagesGameTest.enable(withChannel, Map.of());
        MessagesGameTest.enable(withTine, MessagesGameTest.earlyTine());

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(Frames.canSend(withChannel.connection), "the mock player does not have the channel"))
                .thenExecute(() -> {
                    GameTestConnections.sent(withChannel);
                    GameTestConnections.sent(withTine);

                    helper.assertFalse(Network.toClient(withChannel, MessagesGameTest.ping(1, "one")), "a message went to a client without the Tine");
                    helper.assertFalse(Network.toClient(withTine, MessagesGameTest.ping(2, "two")), "a message went to a client without the channel");
                    helper.assertValueEqual(MessagesGameTest.frames(withChannel).size(), 0, "frames to the client without the Tine");
                    helper.assertValueEqual(MessagesGameTest.frames(withTine).size(), 0, "frames to the client without the channel");
                })
                .thenSucceed();
    }

    /**
     * Checks that a message to a fake player of the loader, whose connection has no Netty channel, sends nothing and
     * does not throw, also when the Tine is on for its UUID.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void toClientOfAPlayerWithoutAChannelSendsNothing(GameTestHelper helper) {
        var fake = MessagesGameTest.fakePlayer(helper);
        MessagesGameTest.enable(fake, MessagesGameTest.earlyTine());

        helper.assertFalse(Frames.canSend(fake.connection), "a connection without a channel can get frames");
        helper.assertFalse(Network.toClient(fake, MessagesGameTest.ping(4, "fake")), "a message went to a fake player");
        helper.succeed();
    }

    /**
     * Checks that a message to a player whose client has the channel and the Tine goes as one frame, which decodes to
     * the record.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void toClientSendsAFrame(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestConnections.registerChannel(player.connection, AtlantisFrame.ID);
        MessagesGameTest.enable(player, MessagesGameTest.earlyTine());
        var ping = MessagesGameTest.ping(7, "hello");

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(Frames.canSend(player.connection), "the mock player does not have the channel"))
                .thenExecute(() -> {
                    GameTestConnections.sent(player);

                    helper.assertTrue(Network.toClient(player, ping), "the message was not sent");

                    var frames = MessagesGameTest.frames(player);
                    helper.assertValueEqual(frames.size(), 1, "frames");

                    var access = helper.getLevel().registryAccess();
                    var frame = FrameReader.read(frames.getFirst(), access, new ConnectionFrames(PacketFlow.CLIENTBOUND).parts());
                    helper.assertTrue(frame != null, "the frame is a part");
                    helper.assertValueEqual(frame.kind(), FrameKind.MESSAGE, "kind");
                    helper.assertValueEqual(frame.body().readUtf(), EarlyMixinGameTest.EARLY_ID + ":early_ping", "message ID");

                    var decoded = MessageRegistry.type(ping.getClass()).codec().decode(frame.body(), frame.flow());
                    frame.requireFullyRead();
                    helper.assertValueEqual(decoded, ping, "message");
                })
                .thenSucceed();
    }

    /**
     * Checks that the server handler of a message runs on the server thread, as its Tine, with the player and the
     * message, when the frame comes on another thread, as NeoForge delivers it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    @SuppressWarnings("unchecked")
    public static void serverHandlerRunsOnTheServerThread(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var server = helper.getLevel().getServer();
        MessagesGameTest.enable(player, MessagesGameTest.earlyTine());
        var ping = MessagesGameTest.ping(3, "thread");
        var type = (Class<TineMessage>) ping.getClass();
        var calls = new CopyOnWriteArrayList<String>();
        TineOwnership.runAs(EarlyMixinGameTest.EARLY_ID, () -> Network.onServer(type, (sender, message) ->
                calls.add(server.isSameThread() + " " + TineOwnership.callerTine() + " " + (sender == player) + " " + message.equals(ping))));
        var frames = MessageRegistry.write(FrameKind.MESSAGE, 0, MessageRegistry.type(type), ping, server.registryAccess(), PacketFlow.SERVERBOUND);
        var network = new Thread(() -> frames.forEach(data -> Frames.receiveOnServer(player.connection, data)), "Atlantis GameTest network");
        network.start();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertValueEqual(List.copyOf(calls), List.of("true " + EarlyMixinGameTest.EARLY_ID + " true true"), "handler calls"))
                .thenExecute(() -> MessageRegistry.removeServerHandler(type))
                .thenSucceed();
    }

    /**
     * Checks that {@value BadFrames#LIMIT} bad message frames disconnect the player with the lang text: messages with
     * an ID that the Tine does not have, and messages of a Tine that is not on for the player.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void sixteenBadFramesDisconnect(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var connection = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
        var access = helper.getLevel().registryAccess();
        MessagesGameTest.enable(player, MessagesGameTest.earlyTine());
        var unknown = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeUtf(EarlyMixinGameTest.EARLY_ID + ":nope"), access, PacketFlow.SERVERBOUND);
        var otherTine = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeUtf("not_loaded:ping"), access, PacketFlow.SERVERBOUND);

        for (var i = 0; i < BadFrames.LIMIT - 1; i++) {
            Frames.receiveOnServer(player.connection, (i % 2 == 0 ? unknown : otherTine).getFirst());
        }

        helper.assertTrue(connection.getDisconnectionDetails() == null, "the player is to be disconnected below the limit");

        Frames.receiveOnServer(player.connection, unknown.getFirst());

        var expected = Strings.Network.TooManyBadMessages.format().compile().getString();
        helper.succeedWhen(() -> {
            var details = connection.getDisconnectionDetails();
            helper.assertTrue(details != null, "the player was not disconnected");
            helper.assertValueEqual(details.reason().getString(), expected, "disconnect reason");
        });
    }

    /**
     * Records a client info for a mock player, as its handshake and login would.
     *
     * @param player the mock player
     * @param tines the Tines of the client
     */
    private static void enable(ServerPlayer player, Map<String, ClientInfo.TineInfo> tines) {
        var frames = Frames.frames(player.connection);
        if (frames == null) {
            throw new GameTestAssertException("The mock player has no frame state");
        }

        Handshake.recordForTesting(frames, player.getUUID(), new ClientInfo(Atlantis.VERSION, Network.PROTOCOL, tines));
    }

    /**
     * Gets the fake player of the running loader: {@code FakePlayerFactory.getMinecraft} on NeoForge, and
     * {@code FakePlayer.get} on Fabric. Its connection has no Netty channel.
     *
     * @param helper the helper of the running test
     * @return the fake player
     * @throws GameTestAssertException if the fake player cannot be made
     */
    private static ServerPlayer fakePlayer(GameTestHelper helper) {
        try {
            var factory = AtlantisGameTest.Loader.running() == AtlantisGameTest.Loader.NEOFORGE ? NEOFORGE_FAKE_PLAYERS : FABRIC_FAKE_PLAYER;
            var method = AtlantisGameTest.Loader.running() == AtlantisGameTest.Loader.NEOFORGE ? "getMinecraft" : "get";
            return (ServerPlayer) Class.forName(factory).getMethod(method, ServerLevel.class).invoke(null, helper.getLevel());
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot make the fake player of the loader: " + e);
        }
    }

    /**
     * @return the Tines of a client that has the early fixture Tine with the schema hash of this server
     */
    private static Map<String, ClientInfo.TineInfo> earlyTine() {
        return Map.of(EarlyMixinGameTest.EARLY_ID, new ClientInfo.TineInfo("1.0.0", TineSchemas.hash(EarlyMixinGameTest.EARLY_ID)));
    }

    /**
     * Makes a message of the early fixture Tine.
     *
     * @param number the number of the message
     * @param text the text of the message
     * @return the message
     * @throws GameTestAssertException if the record cannot be made
     */
    private static TineMessage ping(int number, String text) {
        try {
            var type = Class.forName(PING, true, Trident.classLoader());
            return (TineMessage) type.getDeclaredConstructor(int.class, String.class).newInstance(number, text);
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot make the message of the early fixture Tine: " + e);
        }
    }

    /**
     * Drains the {@code atlantis:main} frames that went to a mock player.
     *
     * @param player the mock player
     * @return the data of the frames
     */
    private static List<byte[]> frames(ServerPlayer player) {
        return GameTestConnections.sent(player).stream()
                .filter(packet -> packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof AtlantisFrame)
                .map(packet -> ((AtlantisFrame) ((ClientboundCustomPayloadPacket) packet).payload()).data())
                .toList();
    }
}
