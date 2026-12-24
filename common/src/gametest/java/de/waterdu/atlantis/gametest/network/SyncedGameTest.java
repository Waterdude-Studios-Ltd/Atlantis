package de.waterdu.atlantis.gametest.network;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.gametest.GameTestWaits;
import de.waterdu.atlantis.gametest.trident.EarlyMixinGameTest;
import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.network.internal.RecordCodec;
import de.waterdu.atlantis.network.internal.SyncedValues;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameReader;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.network.internal.handshake.Hello;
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
import java.util.Set;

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

    private static final String CHANGED_ADDON = "trident_changed";

    /**
     * Prevents instantiation.
     */
    private SyncedGameTest() {}

    /**
     * Checks that the client of a player gets the default value when its channel becomes usable, and that a
     * per-player value that the server sets then goes to it as one {@code SYNC} frame after the tick, which decodes to
     * the value.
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
                .thenIdle(2)
                .thenExecute(() -> {
                    var joined = SyncedGameTest.syncFrames(player);
                    helper.assertValueEqual(joined.size(), 1, "SYNC frames of the full state");
                    helper.assertValueEqual(SyncedGameTest.points(helper, joined.getFirst()), 0, "the value of the full state");
                    points.set(player, 42);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    frames.addAll(SyncedGameTest.syncFrames(player));
                    helper.assertValueEqual(frames.size(), 1, "SYNC frames");
                    helper.assertValueEqual(SyncedGameTest.points(helper, frames.getFirst()), 42, "value");
                    helper.assertValueEqual(points.get(player), 42, "the value on the server");
                })
                .thenSucceed();
    }

    /**
     * Checks that a client whose hello request did not advertise the early fixture addon, as when the server loaded the
     * addon after the join, gets no message and no synced value of the addon, also when its hello listed the addon with
     * the hash of this server, until a new handshake advertises the addon and the player logs in again.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void anAddonThatWasNotAdvertisedSendsNothingUntilTheRejoin(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestConnections.registerChannel(player.connection, AtlantisFrame.ID);
        var frames = Frames.frames(player.connection);
        if (frames == null) {
            throw new GameTestAssertException("The mock player has no frame state");
        }

        var info = SyncedGameTest.info();
        Handshake.recordForTesting(frames, player.getUUID(), info, Set.of());
        var points = SyncedGameTest.points();

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(Frames.canSend(player.connection), "the mock player does not have the channel"))
                .thenExecute(() -> {
                    helper.assertTrue(player.client().hasAddon(EarlyMixinGameTest.EARLY_ID), "the hello of the client does not list the addon");
                    helper.assertFalse(Network.toClient(player, MessagesGameTest.ping(5, "late")), "a message went to a client that was not advertised the addon");
                    points.set(player, 9);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertValueEqual(SyncedGameTest.syncFrames(player).size(), 0, "SYNC frames to a client that was not advertised the addon");
                    Handshake.recordForTesting(frames, player.getUUID(), info);
                    SyncedValues.onPlayerLogin(player);
                    helper.assertTrue(Network.toClient(player, MessagesGameTest.ping(6, "rejoined")), "the message after the rejoin was not sent");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    var synced = SyncedGameTest.syncFrames(player);
                    helper.assertValueEqual(synced.size(), 1, "SYNC frames after the rejoin");
                    helper.assertValueEqual(SyncedGameTest.points(helper, synced.getFirst()), 9, "the value after the rejoin");
                })
                .thenSucceed();
    }

    /**
     * Checks that a client gets one {@code ADDONS_OFF} frame after an addon of its hello request went off on the server, one
     * without the addon after it is on again, and none for an addon that went off and on between two ticks, as in a reload.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aClientLearnsThatAnAddonIsOff(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestConnections.registerChannel(player.connection, AtlantisFrame.ID);
        var frames = Frames.frames(player.connection);
        if (frames == null) {
            throw new GameTestAssertException("The mock player has no frame state");
        }

        Handshake.recordForTesting(frames, player.getUUID(), SyncedGameTest.info(), Set.of(EarlyMixinGameTest.EARLY_ID, CHANGED_ADDON));
        GameTestWaits.atTheEnd(helper, () -> Handshake.turnOn(CHANGED_ADDON));

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(Frames.canSend(player.connection), "the mock player does not have the channel"))
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertValueEqual(SyncedGameTest.addonsOff(helper, player), List.of(), "frames before a change");
                    Handshake.turnOff(CHANGED_ADDON);
                    Handshake.turnOn(CHANGED_ADDON);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertValueEqual(SyncedGameTest.addonsOff(helper, player), List.of(), "frames after a reload");
                    Handshake.turnOff(CHANGED_ADDON);
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertValueEqual(SyncedGameTest.addonsOff(helper, player), List.of(Set.of(CHANGED_ADDON)), "frames after the addon went off");
                    Handshake.turnOn(CHANGED_ADDON);
                })
                .thenIdle(2)
                .thenExecute(() -> helper.assertValueEqual(SyncedGameTest.addonsOff(helper, player), List.of(Set.of()), "frames after the addon is on again"))
                .thenSucceed();
    }

    /**
     * Checks that {@code local()} throws on a dedicated server, which has no client.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aDedicatedServerHasNoLocalValue(GameTestHelper helper) {
        try {
            SyncedGameTest.points().local();
        } catch (IllegalStateException e) {
            helper.succeed();
            return;
        }

        helper.fail("local() gave a value on a dedicated server");
    }

    /**
     * Drains the packets that went to a mock player, and reads its {@code ADDONS_OFF} frames.
     *
     * @param helper the helper of the running test
     * @param player the mock player
     * @return the addons of each frame
     */
    private static List<Set<String>> addonsOff(GameTestHelper helper, ServerPlayer player) {
        return SyncedGameTest.frames(player, FrameKind.ADDONS_OFF).stream()
                .map(data -> FrameReader.read(data, helper.getLevel().registryAccess(), new ConnectionFrames(PacketFlow.CLIENTBOUND).parts()))
                .map(Hello::readIds)
                .toList();
    }

    /**
     * Reads a {@code SYNC} frame that holds only the value {@code trident_early:points}.
     *
     * @param helper the helper of the running test
     * @param data the data of the frame
     * @return the value
     */
    private static int points(GameTestHelper helper, byte[] data) {
        var frame = FrameReader.read(data, helper.getLevel().registryAccess(), new ConnectionFrames(PacketFlow.CLIENTBOUND).parts());
        helper.assertTrue(frame != null, "the frame is a part");
        helper.assertValueEqual(frame.kind(), FrameKind.SYNC, "kind");

        var body = frame.body();
        helper.assertValueEqual(VarInt.read(body), 1, "values");
        helper.assertValueEqual(body.readUtf(), EarlyMixinGameTest.EARLY_ID + ":points", "value ID");
        helper.assertValueEqual(VarInt.read(body), body.readableBytes(), "value size");
        int value = RecordCodec.ofValue(Integer.class).decode(body, frame.flow());
        frame.requireFullyRead();
        return value;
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

        Frames.receiveOnServer(player.connection, new AtlantisFrame(sync.getFirst()));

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

        Handshake.recordForTesting(frames, player.getUUID(), SyncedGameTest.info());
    }

    /**
     * @return the info of a client that has the early fixture addon with the schema hash of this server
     */
    private static ClientInfo info() {
        var addons = Map.of(EarlyMixinGameTest.EARLY_ID, new ClientInfo.AddonInfo("1.0.0", AddonSchemas.hash(EarlyMixinGameTest.EARLY_ID)));
        return new ClientInfo(Atlantis.VERSION, Network.PROTOCOL, addons);
    }

    /**
     * Gets the synced value that the setup method of the early fixture addon declared.
     *
     * @return the value
     * @throws GameTestAssertException if the value cannot be read
     */
    @SuppressWarnings("unchecked")
    private static Synced.PerPlayer<Integer> points() {
        try {
            var value = Class.forName(EARLY_ADDON, true, Trident.classLoader()).getField("points").get(null);
            if (value == null) {
                throw new GameTestAssertException("The setup method of the early fixture addon did not declare its synced value");
            }

            return (Synced.PerPlayer<Integer>) value;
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
        return SyncedGameTest.frames(player, FrameKind.SYNC);
    }

    /**
     * Drains the packets that went to a mock player, and gives the data of its frames of a kind.
     *
     * @param player the mock player
     * @param kind the kind
     * @return the data of the frames
     */
    private static List<byte[]> frames(ServerPlayer player, FrameKind kind) {
        return GameTestConnections.sent(player).stream()
                .filter(packet -> packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof AtlantisFrame)
                .map(packet -> ((AtlantisFrame) ((ClientboundCustomPayloadPacket) packet).payload()).data())
                .filter(data -> data.length > 0 && data[0] == kind.id())
                .toList();
    }
}
