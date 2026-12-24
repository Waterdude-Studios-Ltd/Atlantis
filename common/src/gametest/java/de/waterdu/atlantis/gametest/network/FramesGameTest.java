package de.waterdu.atlantis.gametest.network;

import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.network.internal.frame.BadFrameException;
import de.waterdu.atlantis.network.internal.frame.BadFrames;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameConnection;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameRate;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.network.internal.frame.Frames;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests {@link Frames}: the send and receive entry points of the {@code atlantis:main} channel on the server, its
 * handler table, its bad frame limit, and the frame state of each connection.
 */
public final class FramesGameTest {

    private static final int LARGE_BODY = 40_000;

    private static final int HANDLER_FAULTS = 100;

    private static final int FLOOD = 1000;

    private static final int LARGE_FLOOD = 8;

    private static final int STALL_SECONDS = 30;

    /**
     * Prevents instantiation.
     */
    private FramesGameTest() {}

    /**
     * Throws a throwable without declaring it, as Kotlin code and some libraries do with checked exceptions.
     *
     * @param error the throwable
     * @param <E> the type that the compiler sees
     * @throws E always
     */
    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(Throwable error) throws E {
        throw (E) error;
    }

    /**
     * Checks that a send to a player whose client does not have the channel sends nothing, returns {@code false}, and
     * does not throw.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void sendWithoutTheChannelSendsNothing(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestConnections.sent(player);

        var sent = Frames.send(player.connection, new byte[] {(byte) FrameKind.SYNC.id()});
        var frames = GameTestConnections.sent(player).stream()
                .filter(packet -> packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof AtlantisFrame)
                .toList();

        helper.assertFalse(sent, "the send reported a frame for a client without the channel");
        helper.assertTrue(frames.isEmpty(), "frames went to a client without the channel: " + frames.size());
        helper.succeed();
    }

    /**
     * Checks that the handler of a kind gets a whole message on the server thread, with the listener and the frame
     * state of the connection, also when the message comes in parts.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aHandlerGetsAWholeMessageOnTheServerThread(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var server = helper.getLevel().getServer();
        var calls = new ArrayList<String>();
        var previous = Frames.handleOnServer(FrameKind.MESSAGE, (listener, connection, frame) -> {
            var body = new byte[frame.body().readableBytes()];
            frame.body().readBytes(body);
            frame.requireFullyRead();
            calls.add(frame.kind() + " " + body.length + " " + (listener == player.connection) + " " + (connection == FramesGameTest.frames(player)) + " " + server.isSameThread());
        });

        try {
            FramesGameTest.receive(player, FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[3]), server.registryAccess(), PacketFlow.SERVERBOUND));
            var parts = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[LARGE_BODY]), server.registryAccess(), PacketFlow.SERVERBOUND);
            FramesGameTest.receive(player, parts);

            helper.assertTrue(parts.size() > 1, "the large message is not in parts");
            helper.succeedWhen(() -> helper.assertValueEqual(calls, List.of("MESSAGE 3 true true true", "MESSAGE " + LARGE_BODY + " true true true"), "handler calls"));
        } finally {
            Frames.handleOnServer(FrameKind.MESSAGE, previous);
        }
    }

    /**
     * Checks that bad frames of each sort are dropped without an error, and that the player stays connected until the
     * limit: an empty frame, an unknown kind, a malformed part header, and a kind that has no handler on the server.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void badFramesBelowTheLimitAreDropped(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var bad = FramesGameTest.badFrames();
        for (var i = 0; i < BadFrames.LIMIT - 1; i++) {
            Frames.receiveOnServer(player.connection, new AtlantisFrame(bad.get(i % bad.size())));
        }

        helper.assertTrue(FramesGameTest.connection(player).isConnected(), "the player was disconnected below the limit");
        helper.assertTrue(FramesGameTest.connection(player).getDisconnectionDetails() == null, "the player is to be disconnected below the limit");
        helper.succeed();
    }

    /**
     * Checks that the bad frame at the limit disconnects the player with the lang text.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void theBadFrameLimitDisconnects(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var connection = FramesGameTest.connection(player);
        var bad = FramesGameTest.badFrames();
        for (var i = 0; i < BadFrames.LIMIT; i++) {
            Frames.receiveOnServer(player.connection, new AtlantisFrame(bad.get(i % bad.size())));
        }

        var expected = Strings.Network.TooManyBadMessages.format().compile().getString();
        helper.succeedWhen(() -> {
            var details = connection.getDisconnectionDetails();
            helper.assertTrue(details != null, "the player was not disconnected");
            helper.assertValueEqual(details.reason().getString(), expected, "disconnect reason");
        });
    }

    /**
     * Checks that an exception of a handler that is not a frame, read or decode error is a fault of the handler: it
     * does not count toward the bad frames of the player, so the limit does not disconnect the player. Of
     * {@link #HANDLER_FAULTS} faults in a row, only the first is logged.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aHandlerFaultDoesNotCountAgainstThePlayer(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var previous = Frames.handleOnServer(FrameKind.MESSAGE, (listener, connection, frame) -> {
            throw new NullPointerException("GameTest");
        });

        try {
            for (var i = 0; i < HANDLER_FAULTS; i++) {
                Frames.receiveOnServer(player.connection, new AtlantisFrame(new byte[] {(byte) FrameKind.MESSAGE.id()}));
            }
        } finally {
            Frames.handleOnServer(FrameKind.MESSAGE, previous);
        }

        helper.assertTrue(FramesGameTest.connection(player).isConnected(), "faults of the handler disconnected the player");
        helper.assertTrue(FramesGameTest.connection(player).getDisconnectionDetails() == null, "faults of the handler are to disconnect the player");
        helper.assertValueEqual(FramesGameTest.frames(player).handlerFaults().logged(), 1, "logged faults");
        helper.succeed();
    }

    /**
     * Checks that a checked exception that a handler throws without declaring it, and an error other than a
     * {@link VirtualMachineError}, are faults of the handler: they do not count toward the bad frames of the player,
     * do not reach the server thread, and only the first is logged.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aCheckedExceptionOfAHandlerIsAFault(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var calls = new AtomicInteger();
        var previous = Frames.handleOnServer(FrameKind.SYNC, (listener, connection, frame) -> {
            if (calls.incrementAndGet() % 2 == 0) {
                throw new ServiceConfigurationError("GameTest");
            }

            FramesGameTest.sneakyThrow(new IOException("GameTest"));
        });

        try {
            for (var i = 0; i < BadFrames.LIMIT * 2; i++) {
                Frames.receiveOnServer(player.connection, new AtlantisFrame(new byte[] {(byte) FrameKind.SYNC.id()}));
            }
        } finally {
            Frames.handleOnServer(FrameKind.SYNC, previous);
        }

        helper.assertValueEqual(calls.get(), BadFrames.LIMIT * 2, "handler calls");
        helper.assertValueEqual(FramesGameTest.frames(player).badFrames().count(), 0, "bad frames");
        helper.assertValueEqual(FramesGameTest.frames(player).handlerFaults().logged(), 1, "logged faults");
        helper.assertTrue(FramesGameTest.connection(player).getDisconnectionDetails() == null, "faults of the handler are to disconnect the player");
        helper.succeed();
    }

    /**
     * Checks that {@value #FLOOD} frames that come at once, as after a stall of the server on Fabric, count as at most
     * one bad frame, and that the player stays connected.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aBurstAboveTheRateCountsOnce(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var calls = new AtomicInteger();
        var previous = Frames.handleOnServer(FrameKind.SYNC, (listener, connection, frame) -> calls.incrementAndGet());
        var start = System.nanoTime();

        try {
            for (var i = 0; i < FLOOD; i++) {
                Frames.receiveOnServer(player.connection, new AtlantisFrame(new byte[] {(byte) FrameKind.SYNC.id()}, start));
            }
        } finally {
            Frames.handleOnServer(FrameKind.SYNC, previous);
        }

        helper.assertValueEqual(calls.get(), FrameRate.RECEIVE_BURST, "frames within the rate");
        helper.assertTrue(FramesGameTest.frames(player).badFrames().count() <= 1, "bad frames: " + FramesGameTest.frames(player).badFrames().count());
        helper.assertTrue(FramesGameTest.connection(player).getDisconnectionDetails() == null, "the burst is to disconnect the player");
        helper.succeed();
    }

    /**
     * Checks that a message of the largest size reaches its handler, that more of them at once go only up to the byte
     * burst, that no message waits for a dropped part, that the dropped frames count as at most one bad frame, and that
     * the player stays connected.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void largeMessagesAboveTheByteRateAreDropped(GameTestHelper helper) {
        var now = System.nanoTime();
        var player = GameTestPlayers.mock(helper);
        var body = new byte[AtlantisFrame.MAX_SERVERBOUND_MESSAGE_SIZE];
        var calls = new AtomicInteger();
        var previous = Frames.handleOnServer(FrameKind.SYNC, (listener, connection, frame) -> calls.incrementAndGet());

        try {
            FramesGameTest.receive(player, FramesGameTest.write(helper, body), now);

            helper.assertValueEqual(calls.get(), 1, "calls after one message of the largest size");

            for (var i = 0; i < LARGE_FLOOD; i++) {
                FramesGameTest.receive(player, FramesGameTest.write(helper, body), now);
            }
        } finally {
            Frames.handleOnServer(FrameKind.SYNC, previous);
        }

        helper.assertTrue(calls.get() <= 2, "messages within the byte rate: " + calls.get());
        helper.assertValueEqual(FramesGameTest.frames(player).parts().pending(), 0, "messages that wait for a dropped part");
        helper.assertTrue(FramesGameTest.frames(player).badFrames().count() <= 1, "bad frames: " + FramesGameTest.frames(player).badFrames().count());
        helper.assertTrue(FramesGameTest.connection(player).getDisconnectionDetails() == null, "the flood is to disconnect the player");
        helper.succeed();
    }

    /**
     * Checks that frames that are larger than the serverbound frame cap, and empty frames, count as bad frames also when
     * they come above the rate, so that they disconnect the player.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void oversizeFramesCountAboveTheRate(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var oversize = new byte[AtlantisFrame.MAX_CLIENTBOUND_FRAME_SIZE];
        for (var i = 0; i < BadFrames.LIMIT - 1; i++) {
            Frames.receiveOnServer(player.connection, new AtlantisFrame(oversize));
        }

        helper.assertValueEqual(FramesGameTest.frames(player).badFrames().count(), BadFrames.LIMIT - 1, "bad frames");

        Frames.receiveOnServer(player.connection, new AtlantisFrame(new byte[0]));
        helper.succeedWhen(() -> helper.assertTrue(FramesGameTest.connection(player).getDisconnectionDetails() != null, "oversize frames did not disconnect the player"));
    }

    /**
     * Checks that the rate counts the time when a frame came on the network thread, not when the server thread got to it:
     * the messages of a client at its rate, which all wait for a server that stalled, all reach their handler.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aStallOfTheServerCostsNoMessage(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var body = new byte[FrameRate.BYTES_PER_SECOND / 2];
        var calls = new AtomicInteger();
        var start = System.nanoTime() - TimeUnit.SECONDS.toNanos(STALL_SECONDS);
        var previous = Frames.handleOnServer(FrameKind.SYNC, (listener, connection, frame) -> calls.incrementAndGet());

        try {
            for (var second = 0; second < STALL_SECONDS; second++) {
                for (var data : FramesGameTest.write(helper, body)) {
                    Frames.receiveOnServer(player.connection, new AtlantisFrame(data, start + TimeUnit.SECONDS.toNanos(second)));
                }
            }
        } finally {
            Frames.handleOnServer(FrameKind.SYNC, previous);
        }

        helper.assertValueEqual(calls.get(), STALL_SECONDS, "messages of the stall");
        helper.assertValueEqual(FramesGameTest.frames(player).badFrames().count(), 0, "bad frames");
        helper.succeed();
    }

    /**
     * Checks that a player who disconnects and joins again does not get a new burst, and that another player does.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aReconnectKeepsTheRate(GameTestHelper helper) {
        var now = System.nanoTime();
        var body = new byte[AtlantisFrame.MAX_SERVERBOUND_MESSAGE_SIZE];
        var calls = new AtomicInteger();
        var previous = Frames.handleOnServer(FrameKind.SYNC, (listener, connection, frame) -> calls.incrementAndGet());

        try {
            var first = GameTestPlayers.mock(helper);
            FramesGameTest.receive(first, FramesGameTest.write(helper, body), now);
            FramesGameTest.receive(first, FramesGameTest.write(helper, new byte[body.length - FrameRate.BYTES_PER_SECOND / 2]), now);

            helper.assertValueEqual(calls.get(), 2, "messages of the first connection");

            GameTestPlayers.logOut(first);

            var again = GameTestPlayers.mock(helper, first.getGameProfile());
            FramesGameTest.receive(again, FramesGameTest.write(helper, body), now);

            helper.assertValueEqual(calls.get(), 2, "messages after the player joined again");

            FramesGameTest.receive(GameTestPlayers.mock(helper), FramesGameTest.write(helper, body), now);

            helper.assertValueEqual(calls.get(), 3, "messages with the one of another player");
        } finally {
            Frames.handleOnServer(FrameKind.SYNC, previous);
        }

        helper.succeed();
    }

    /**
     * Checks that a handler that reads a truncated body itself, past its end, makes a bad frame of the player: Netty
     * throws {@link IndexOutOfBoundsException}. At the limit the player is disconnected, and no fault is logged.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aTruncatedBodyReadRawIsABadFrame(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var connection = FramesGameTest.connection(player);
        var state = FramesGameTest.frames(player);
        var previous = Frames.handleOnServer(FrameKind.MESSAGE, (listener, frames, frame) -> frame.body().readLong());

        try {
            for (var i = 0; i < BadFrames.LIMIT; i++) {
                Frames.receiveOnServer(player.connection, new AtlantisFrame(new byte[] {(byte) FrameKind.MESSAGE.id(), 1, 2}));
            }
        } finally {
            Frames.handleOnServer(FrameKind.MESSAGE, previous);
        }

        helper.assertValueEqual(state.handlerFaults().logged(), 0, "logged faults");
        helper.succeedWhen(() -> helper.assertTrue(connection.getDisconnectionDetails() != null, "truncated bodies did not disconnect the player"));
    }

    /**
     * Checks that the frame and decode errors of a handler count toward the bad frames of the player: a
     * {@link BadFrameException}, a {@link DecoderException} and a {@link StackOverflowError}. At the limit the player
     * is disconnected.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aBadFrameOfAHandlerCountsAgainstThePlayer(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var connection = FramesGameTest.connection(player);
        var calls = new AtomicInteger();
        var previous = Frames.handleOnServer(FrameKind.MESSAGE, (listener, state, frame) -> {
            switch (calls.getAndIncrement() % 3) {
                case 0 -> throw new BadFrameException("GameTest");
                case 1 -> throw new DecoderException("GameTest");
                default -> throw new StackOverflowError("GameTest");
            }
        });

        try {
            for (var i = 0; i < BadFrames.LIMIT; i++) {
                Frames.receiveOnServer(player.connection, new AtlantisFrame(new byte[] {(byte) FrameKind.MESSAGE.id()}));
            }
        } finally {
            Frames.handleOnServer(FrameKind.MESSAGE, previous);
        }

        helper.assertValueEqual(calls.get(), BadFrames.LIMIT, "handler calls");
        helper.succeedWhen(() -> helper.assertTrue(connection.getDisconnectionDetails() != null, "bad frames of the handler did not disconnect the player"));
    }

    /**
     * Checks that a player's connection drops its frame state when the player logs out, and closes its attachments.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void theFrameStateIsDroppedWhenAPlayerLeaves(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var connection = (FrameConnection) FramesGameTest.connection(player);
        var frames = connection.atlantis$frames();
        var closed = new AtomicBoolean();
        helper.assertTrue(frames != null, "the connection has no frame state");
        frames.attachment(Closing.class, () -> new Closing(closed));

        GameTestPlayers.logOut(player);

        helper.assertTrue(connection.atlantis$frames() == null, "the connection kept its frame state");
        helper.assertTrue(closed.get(), "the attachment was not closed");
        helper.assertTrue(frames.closed(), "the state is not closed");
        helper.succeed();
    }

    /**
     * Checks that a connection without a player, as in the configuration phase, drops its frame state when it handles
     * its disconnection. {@code LOG_OUT} does not fire for such a connection.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void theFrameStateIsDroppedWithAConnectionWithoutAPlayer(GameTestHelper helper) {
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        var frames = ((FrameConnection) connection).atlantis$frames();
        helper.assertTrue(frames != null, "the connection has no frame state");
        helper.assertValueEqual(frames.receiving(), PacketFlow.SERVERBOUND, "receiving direction");

        channel.close();
        connection.handleDisconnection();

        helper.assertTrue(((FrameConnection) connection).atlantis$frames() == null, "the connection kept its frame state");
        helper.assertTrue(frames.closed(), "the state is not closed");
        helper.succeed();
    }

    /**
     * Gives one bad frame of each sort.
     *
     * @return the data of the frames
     */
    private static List<byte[]> badFrames() {
        return List.of(
                new byte[0],
                new byte[] {99},
                new byte[] {(byte) FrameKind.PART.id(), (byte) 0x80},
                new byte[] {(byte) FrameKind.HELLO_REQUEST.id()}
        );
    }

    /**
     * Writes a serverbound message as frames.
     *
     * @param helper the helper of the running test
     * @param body the body of the message
     * @return the data of the frames
     */
    private static List<byte[]> write(GameTestHelper helper, byte[] body) {
        return FrameWriter.write(FrameKind.SYNC, buffer -> buffer.writeBytes(body), helper.getLevel().registryAccess(), PacketFlow.SERVERBOUND);
    }

    /**
     * Passes frames to the server as the loaders do.
     *
     * @param player the player who sends the frames
     * @param frames the data of the frames
     */
    private static void receive(ServerPlayer player, List<byte[]> frames) {
        FramesGameTest.receive(player, frames, System.nanoTime());
    }

    /**
     * Passes frames to the server that all came at one time, so that a slow machine gives the player no more of the rate.
     *
     * @param player the player who sends the frames
     * @param frames the data of the frames
     * @param arrivedAt the time when the frames came, from {@link System#nanoTime()}
     */
    private static void receive(ServerPlayer player, List<byte[]> frames, long arrivedAt) {
        for (var frame : frames) {
            Frames.receiveOnServer(player.connection, new AtlantisFrame(frame, arrivedAt));
        }
    }

    /**
     * @param player the mock player
     * @return the connection of the player
     */
    private static Connection connection(ServerPlayer player) {
        return ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
    }

    /**
     * @param player the mock player
     * @return the frame state of the player's connection
     */
    private static ConnectionFrames frames(ServerPlayer player) {
        return ((FrameConnection) FramesGameTest.connection(player)).atlantis$frames();
    }

    /**
     * An attachment that records that it was closed.
     *
     * @param closed set to {@code true} when the attachment is closed
     */
    private record Closing(AtomicBoolean closed) implements AutoCloseable {

        /**
         * Records the close.
         */
        @Override
        public void close() {
            this.closed.set(true);
        }
    }
}
