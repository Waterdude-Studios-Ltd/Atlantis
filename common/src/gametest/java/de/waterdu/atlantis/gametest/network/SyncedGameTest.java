package de.waterdu.atlantis.gametest.network;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.trident.EarlyMixinGameTest;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.network.internal.AtlantisFrame;
import de.waterdu.atlantis.network.internal.ConnectionFrames;
import de.waterdu.atlantis.network.internal.FrameKind;
import de.waterdu.atlantis.network.internal.FrameReader;
import de.waterdu.atlantis.network.internal.FrameWriter;
import de.waterdu.atlantis.network.internal.Frames;
import de.waterdu.atlantis.network.internal.Handshake;
import de.waterdu.atlantis.network.internal.RecordCodec;
import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.trident.Trident;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Tests the synced values of addons on a GameTest server, with the per-player value {@code trident_early:points} that
 * the setup method of the early fixture addon ({@value EarlyMixinGameTest#EARLY_ID}) declares, and mock players that
 * get the channel as the client of the other loader gives it.
 */
public final class SyncedGameTest {

    /**
     * The main class of the early fixture addon, whose static field {@code points} holds the synced value.
     */
    public static final String EARLY_ADDON = "de.waterdu.tridentearly.EarlyAddon";

    /**
     * Prevents instantiation.
     */
    private SyncedGameTest() {}

    /**
     * Checks that a per-player value that the server sets goes to the client of the player as one {@code SYNC} frame
     * after the tick, which decodes to the value.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void perPlayerValueReachesTheClient(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestConnections.registerChannel(player.connection, AtlantisFrame.ID);
        SyncedGameTest.enable(player);
        var points = SyncedGameTest.points();
        var frames = new ArrayList<byte[]>();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(Frames.canSend(player.connection), "the mock player does not have the channel"))
                .thenExecute(() -> {
                    frames.addAll(SyncedGameTest.syncFrames(player));
                    points.set(player, 42);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    frames.addAll(SyncedGameTest.syncFrames(player));
                    helper.assertValueEqual(frames.size(), 1, "SYNC frames");

                    var access = helper.getLevel().registryAccess();
                    var frame = FrameReader.read(frames.getFirst(), access, new ConnectionFrames(PacketFlow.CLIENTBOUND).parts());
                    helper.assertTrue(frame != null, "the frame is a part");
                    helper.assertValueEqual(frame.kind(), FrameKind.SYNC, "kind");

                    var body = frame.body();
                    helper.assertValueEqual(VarInt.read(body), 1, "values");
                    helper.assertValueEqual(body.readUtf(), EarlyMixinGameTest.EARLY_ID + ":points", "value ID");
                    helper.assertValueEqual(VarInt.read(body), body.readableBytes(), "value size");
                    helper.assertValueEqual(RecordCodec.ofValue(Integer.class).decode(body, frame.flow()), 42, "value");
                    frame.requireFullyRead();
                    helper.assertValueEqual(points.get(player), 42, "the value on the server");
                })
                .thenSucceed();
    }

    /**
     * Checks that a {@code SYNC} frame from a client is a bad frame: only the server sends synced values.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aSyncFromAClientIsABadFrame(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        SyncedGameTest.enable(player);
        var access = helper.getLevel().registryAccess();
        var sync = FrameWriter.write(FrameKind.SYNC, buffer -> VarInt.write(buffer, 0), access, PacketFlow.SERVERBOUND);

        Frames.receiveOnServer(player.connection, sync.getFirst());

        var state = Frames.frames(player.connection);
        helper.assertTrue(state != null, "the mock player has no frame state");
        helper.assertValueEqual(state.badFrames().count(), 1, "bad frames");
        helper.succeed();
    }

    /**
     * Checks that the logout of a player drops its per-player values, and that a set for a player who left keeps
     * nothing.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void logoutDropsThePlayersValues(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var points = SyncedGameTest.points();
        points.set(player, 7);

        helper.assertValueEqual(points.get(player), 7, "the value before the logout");

        GameTestPlayers.logOut(player);

        helper.assertValueEqual(points.get(player), 0, "the value after the logout");

        points.set(player, 8);

        helper.assertValueEqual(points.get(player), 0, "the value of a player who left");
        helper.succeed();
    }

    /**
     * Records a client info with the early fixture addon for a mock player, as its handshake and login would.
     *
     * @param player the mock player
     * @throws GameTestAssertException if the mock player has no frame state
     */
    private static void enable(ServerPlayer player) {
        var frames = Frames.frames(player.connection);
        if (frames == null) {
            throw new GameTestAssertException("The mock player has no frame state");
        }

        var addons = Map.of(EarlyMixinGameTest.EARLY_ID, new ClientInfo.AddonInfo("1.0.0", AddonSchemas.hash(EarlyMixinGameTest.EARLY_ID)));
        Handshake.recordForTesting(frames, player.getUUID(), new ClientInfo(Atlantis.VERSION, Network.PROTOCOL, addons));
    }

    /**
     * Gets the synced value that the setup method of the early fixture addon declared.
     *
     * @return the value
     * @throws GameTestAssertException if the value cannot be read
     */
    @SuppressWarnings("unchecked")
    private static Synced<Integer> points() {
        try {
            var value = Class.forName(EARLY_ADDON, true, Trident.classLoader()).getField("points").get(null);
            if (value == null) {
                throw new GameTestAssertException("The setup method of the early fixture addon did not declare its synced value");
            }

            return (Synced<Integer>) value;
        } catch (ReflectiveOperationException e) {
            throw new GameTestAssertException("Cannot read the synced value of the early fixture addon: " + e);
        }
    }

    /**
     * Drains the packets that went to a mock player, and gives the data of its {@code SYNC} frames.
     *
     * @param player the mock player
     * @return the data of the frames
     */
    private static List<byte[]> syncFrames(ServerPlayer player) {
        return GameTestConnections.sent(player).stream()
                .filter(packet -> packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof AtlantisFrame)
                .map(packet -> ((AtlantisFrame) ((ClientboundCustomPayloadPacket) packet).payload()).data())
                .filter(data -> data.length > 0 && data[0] == FrameKind.SYNC.id())
                .toList();
    }
}
