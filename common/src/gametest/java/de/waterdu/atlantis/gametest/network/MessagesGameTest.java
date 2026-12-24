package de.waterdu.atlantis.gametest.network;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.gametest.trident.EarlyMixinGameTest;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.network.AddonMessage;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.network.internal.MessageRegistry;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.network.internal.frame.BadFrames;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameReader;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.trident.AddonOwnership;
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
 * early fixture addon ({@value EarlyMixinGameTest#EARLY_ID}) and mock players that get the channel as the client of
 * the other loader gives it.
 */
public final class MessagesGameTest {

    /**
     * The message record of the early fixture addon: {@code EarlyPing(int number, String text)}.
     */
    public static final String PING = "de.waterdu.tridentearly.network.EarlyPing";

    private static final String NEOFORGE_FAKE_PLAYERS = "net.neoforged.neoforge.common.util.FakePlayerFactory";
    private static final String FABRIC_FAKE_PLAYER = "net.fabricmc.fabric.api.entity.FakePlayer";

    /**
     * Prevents instantiation.
     */
    private MessagesGameTest() {}

    /**
     * Checks that a message to a player whose client does not have the addon of the message sends nothing, also when
     * the client has the channel, and that a message to a client with the addon but without the channel sends nothing.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void toClientWithoutTheAddonSendsNothing(GameTestHelper helper) {
        var withChannel = GameTestPlayers.mock(helper);
        var withAddon = GameTestPlayers.mock(helper);
        GameTestConnections.registerChannel(withChannel.connection, AtlantisFrame.ID);
        MessagesGameTest.enable(withChannel, Map.of());
        MessagesGameTest.enable(withAddon, MessagesGameTest.earlyAddon());

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(Frames.canSend(withChannel.connection), "the mock player does not have the channel"))
                .thenExecute(() -> {
                    GameTestConnections.sent(withChannel);
                    GameTestConnections.sent(withAddon);

                    helper.assertFalse(Network.toClient(withChannel, MessagesGameTest.ping(1, "one")), "a message went to a client without the addon");
                    helper.assertFalse(Network.toClient(withAddon, MessagesGameTest.ping(2, "two")), "a message went to a client without the channel");
                    helper.assertValueEqual(MessagesGameTest.frames(withChannel).size(), 0, "frames to the client without the addon");
                    helper.assertValueEqual(MessagesGameTest.frames(withAddon).size(), 0, "frames to the client without the channel");
                })
                .thenSucceed();
    }

    /**
     * Checks that a message to a fake player of the loader, whose connection has no Netty channel, sends nothing and
     * does not throw, also when the addon is on for its UUID.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void toClientOfAPlayerWithoutAChannelSendsNothing(GameTestHelper helper) {
        var fake = MessagesGameTest.fakePlayer(helper);
        MessagesGameTest.enable(fake, MessagesGameTest.earlyAddon());

        helper.assertFalse(Frames.canSend(fake.connection), "a connection without a channel can get frames");
        helper.assertFalse(Network.toClient(fake, MessagesGameTest.ping(4, "fake")), "a message went to a fake player");
        helper.succeed();
    }

    /**
     * Checks that a message to a player whose client has the channel and the addon goes as one frame, which decodes to
     * the record.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void toClientSendsAFrame(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestConnections.registerChannel(player.connection, AtlantisFrame.ID);
        MessagesGameTest.enable(player, MessagesGameTest.earlyAddon());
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
     * Checks that a message to all clients goes to the player whose client has the channel and the addon and not to the
     * player whose client does not have the addon, and that the result is the number of players that it went to. Other
     * tests can have players with the addon at the same time.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void toClientsGoesToEachPlayerWithTheAddon(GameTestHelper helper) {
        var with = GameTestPlayers.mock(helper);
        var without = GameTestPlayers.mock(helper);
        for (var player : List.of(with, without)) {
            GameTestConnections.registerChannel(player.connection, AtlantisFrame.ID);
        }

        MessagesGameTest.enable(with, MessagesGameTest.earlyAddon());
        MessagesGameTest.enable(without, Map.of());

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(Frames.canSend(with.connection) && Frames.canSend(without.connection), "a mock player does not have the channel"))
                .thenExecute(() -> {
                    GameTestConnections.sent(with);
                    GameTestConnections.sent(without);
                    var expected = helper.getLevel().getServer().getPlayerList().getPlayers().stream()
                            .filter(player -> Handshake.isEnabled(player.getUUID(), EarlyMixinGameTest.EARLY_ID) && Frames.canSend(player.connection))
                            .count();

                    helper.assertValueEqual((long) Network.toClients(MessagesGameTest.ping(8, "all")), expected, "players that the message went to");
                    helper.assertValueEqual(MessagesGameTest.frames(with).size(), 1, "frames to the client with the addon");
                    helper.assertValueEqual(MessagesGameTest.frames(without).size(), 0, "frames to the client without the addon");
                })
                .thenSucceed();
    }

    /**
     * Checks that the server handler of a message runs on the server thread, as its addon, with the player and the
     * message, when the frame comes on another thread, as NeoForge delivers it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    @SuppressWarnings("unchecked")
    public static void serverHandlerRunsOnTheServerThread(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var server = helper.getLevel().getServer();
        MessagesGameTest.enable(player, MessagesGameTest.earlyAddon());
        var ping = MessagesGameTest.ping(3, "thread");
        var type = (Class<AddonMessage>) ping.getClass();
        var calls = new CopyOnWriteArrayList<String>();
        GameTestWaits.atTheEnd(helper, () -> MessageRegistry.removeServerHandler(type));
        AddonOwnership.runAs(EarlyMixinGameTest.EARLY_ID, () -> Network.onServer(type, (sender, message) ->
                calls.add(server.isSameThread() + " " + AddonOwnership.callerAddon() + " " + (sender == player) + " " + message.equals(ping))));
        var frames = MessageRegistry.write(FrameKind.MESSAGE, 0, MessageRegistry.type(type), ping, server.registryAccess(), PacketFlow.SERVERBOUND);
        var network = new Thread(() -> frames.forEach(data -> Frames.receiveOnServer(player.connection, new AtlantisFrame(data))), "Atlantis GameTest network");
        network.start();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertValueEqual(List.copyOf(calls), List.of("true " + EarlyMixinGameTest.EARLY_ID + " true true"), "handler calls"))
                .thenSucceed();
    }

    /**
     * Checks that {@value BadFrames#LIMIT} bad message frames disconnect the player with the lang text: messages with
     * an ID that the addon does not have, and messages of an addon that is not on for the player.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void sixteenBadFramesDisconnect(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var connection = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
        var access = helper.getLevel().registryAccess();
        MessagesGameTest.enable(player, MessagesGameTest.earlyAddon());
        var unknown = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeUtf(EarlyMixinGameTest.EARLY_ID + ":nope"), access, PacketFlow.SERVERBOUND);
        var otherAddon = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeUtf("not_loaded:ping"), access, PacketFlow.SERVERBOUND);

        for (var i = 0; i < BadFrames.LIMIT - 1; i++) {
            Frames.receiveOnServer(player.connection, new AtlantisFrame((i % 2 == 0 ? unknown : otherAddon).getFirst()));
        }

        helper.assertTrue(connection.getDisconnectionDetails() == null, "the player is to be disconnected below the limit");

        Frames.receiveOnServer(player.connection, new AtlantisFrame(unknown.getFirst()));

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
     * @param addons the addons of the client
     */
    private static void enable(ServerPlayer player, Map<String, ClientInfo.AddonInfo> addons) {
        var frames = Frames.frames(player.connection);
        if (frames == null) {
            throw new GameTestAssertException("The mock player has no frame state");
        }

        Handshake.recordForTesting(frames, player.getUUID(), new ClientInfo(Atlantis.VERSION, Network.PROTOCOL, addons));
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
     * @return the addons of a client that has the early fixture addon with the schema hash of this server
     */
    static Map<String, ClientInfo.AddonInfo> earlyAddon() {
        return Map.of(EarlyMixinGameTest.EARLY_ID, new ClientInfo.AddonInfo("1.0.0", AddonSchemas.hash(EarlyMixinGameTest.EARLY_ID)));
    }

    /**
     * Makes a message of the early fixture addon.
     *
     * @param number the number of the message
     * @param text the text of the message
     * @return the message
     * @throws GameTestAssertException if the record cannot be made
     */
    static AddonMessage ping(int number, String text) {
        try {
            var type = Class.forName(PING, true, Trident.classLoader());
            return (AddonMessage) type.getDeclaredConstructor(int.class, String.class).newInstance(number, text);
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot make the message of the early fixture addon: " + e);
        }
    }

    /**
     * Drains the {@code atlantis:main} frames that went to a mock player, and gives those that are not {@code SYNC}
     * frames. A client with the early fixture addon gets the synced values of the addon when its channel becomes
     * usable.
     *
     * @param player the mock player
     * @return the data of the frames
     */
    private static List<byte[]> frames(ServerPlayer player) {
        return GameTestConnections.sent(player).stream()
                .filter(packet -> packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof AtlantisFrame)
                .map(packet -> ((AtlantisFrame) ((ClientboundCustomPayloadPacket) packet).payload()).data())
                .filter(data -> data.length == 0 || data[0] != FrameKind.SYNC.id())
                .toList();
    }
}
