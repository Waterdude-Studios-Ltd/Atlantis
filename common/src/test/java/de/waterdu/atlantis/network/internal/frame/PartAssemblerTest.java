package de.waterdu.atlantis.network.internal.frame;

import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.PacketFlow;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.config.Configurator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link PartAssembler} through {@link FrameReader}.
 */
@MinecraftBootstrapped
class PartAssemblerTest {

    private static final RegistryAccess ACCESS = RegistryAccess.EMPTY;

    /**
     * Checks that the constants are the values of the design.
     */
    @Test
    void limitsAreTheDesignValues() {
        assertThat(PartAssembler.MAX_PENDING).isEqualTo(4);
        assertThat(PartAssembler.TIMEOUT_MILLIS).isEqualTo(30_000L);
        assertThat(PartAssembler.maxParts(PacketFlow.SERVERBOUND)).isEqualTo(33);
        assertThat(PartAssembler.maxParts(PacketFlow.CLIENTBOUND)).isEqualTo(9);
    }

    /**
     * Checks that the parts of a message give the message when they come in any order.
     */
    @Test
    void partsOutOfOrderAssemble() {
        var body = FramesTest.randomBytes(70_000);
        var frames = FrameWriter.write(FrameKind.REQUEST, buffer -> buffer.writeBytes(body), ACCESS, PacketFlow.SERVERBOUND);

        assertThat(frames).hasSize(3);
        assertThat(FramesTest.reassemble(List.of(frames.get(2), frames.get(0), frames.get(1)), PacketFlow.SERVERBOUND, FrameKind.REQUEST))
            .isEqualTo(body);
    }

    /**
     * Checks that a message of the largest size that lost a part above the rate gives up its bytes at once, that its
     * later parts are ignored, and that the next message of the largest size then passes without a bad frame.
     */
    @Test
    void anAbandonedMessageDoesNotBlockTheNext() {
        var body = FramesTest.randomBytes(1_048_576);
        var lost = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(body), ACCESS, PacketFlow.SERVERBOUND);
        var next = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(body), ACCESS, PacketFlow.SERVERBOUND);
        var parts = new PartAssembler(PacketFlow.SERVERBOUND);
        for (var index = 0; index < lost.size(); index++) {
            if (index == 20) {
                FrameReader.abandon(lost.get(index), parts);
            } else {
                assertThat(FrameReader.read(lost.get(index), ACCESS, parts)).isNull();
            }
        }

        assertThat(parts.pending()).isZero();
        assertThat(parts.held()).isZero();

        FrameReader.Frame whole = null;
        for (var data : next) {
            whole = FrameReader.read(data, ACCESS, parts);
        }

        assertThat(whole).isNotNull();
        assertThat(whole.body().readableBytes()).isEqualTo(body.length);
    }

    /**
     * Checks that a dropped part with a malformed header logs nothing, because nothing limits the number of dropped
     * frames.
     */
    @Test
    void anAbandonedPartLogsNothing() {
        var parts = new PartAssembler(PacketFlow.SERVERBOUND);
        var level = LogManager.getLogger("Atlantis").getLevel();
        Configurator.setLevel("Atlantis", Level.DEBUG);
        try (var log = LogCapture.atlantis()) {
            FrameReader.abandon(new byte[] {(byte) FrameKind.PART.id(), (byte) 0x80}, parts);

            assertThat(log.events(Level.DEBUG)).isEmpty();
        } finally {
            Configurator.setLevel("Atlantis", level);
        }
    }

    /**
     * Checks that a dropped frame that is not a part, or whose part header is malformed, changes no message that waits.
     */
    @Test
    void anAbandonedFrameThatIsNotAPartChangesNothing() {
        var frames = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[40_000]), ACCESS, PacketFlow.SERVERBOUND);
        var parts = new PartAssembler(PacketFlow.SERVERBOUND);

        assertThat(FrameReader.read(frames.getFirst(), ACCESS, parts)).isNull();

        for (var data : List.of(new byte[0], new byte[] {(byte) FrameKind.MESSAGE.id(), 0}, new byte[] {(byte) FrameKind.PART.id(), (byte) 0x80},
                new byte[] {(byte) FrameKind.PART.id(), -1, -1, -1, -1, -1, 1})) {
            FrameReader.abandon(data, parts);
        }

        assertThat(FrameReader.read(frames.getLast(), ACCESS, parts)).isNotNull();
    }

    /**
     * Checks that the parts of two messages that come mixed give both messages, each with its own body.
     */
    @Test
    void mixedMessagesAssemble() {
        var first = FramesTest.randomBytes(50_000);
        var second = FramesTest.randomBytes(60_000);
        var firstFrames = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(first), ACCESS, PacketFlow.SERVERBOUND);
        var secondFrames = FrameWriter.write(FrameKind.SYNC, buffer -> buffer.writeBytes(second), ACCESS, PacketFlow.SERVERBOUND);
        var parts = new PartAssembler(PacketFlow.SERVERBOUND);

        assertThat(FrameReader.read(firstFrames.get(0), ACCESS, parts)).isNull();
        assertThat(FrameReader.read(secondFrames.get(0), ACCESS, parts)).isNull();
        assertThat(parts.pending()).isEqualTo(2);

        var secondFrame = FrameReader.read(secondFrames.get(1), ACCESS, parts);
        var firstFrame = FrameReader.read(firstFrames.get(1), ACCESS, parts);

        assertThat(firstFrame).isNotNull();
        assertThat(secondFrame).isNotNull();
        assertThat(firstFrame.kind()).isEqualTo(FrameKind.MESSAGE);
        assertThat(secondFrame.kind()).isEqualTo(FrameKind.SYNC);
        assertThat(firstFrame.body().readableBytes()).isEqualTo(50_000);
        assertThat(secondFrame.body().readableBytes()).isEqualTo(60_000);
        assertThat(parts.pending()).isZero();
    }

    /**
     * Checks that a message whose parts do not all come within 30 seconds is dropped.
     */
    @Test
    void stalePartsAreDropped() {
        var clock = new AtomicLong(1_000);
        var parts = new PartAssembler(PacketFlow.SERVERBOUND, clock::get);
        var body = FramesTest.randomBytes(40_000);
        var inTime = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(body), ACCESS, PacketFlow.SERVERBOUND);
        var late = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(body), ACCESS, PacketFlow.SERVERBOUND);

        assertThat(FrameReader.read(inTime.get(0), ACCESS, parts)).isNull();
        clock.addAndGet(29_999);
        assertThat(FrameReader.read(inTime.get(1), ACCESS, parts)).isNotNull();

        assertThat(FrameReader.read(late.get(0), ACCESS, parts)).isNull();
        clock.addAndGet(30_000);
        assertThat(FrameReader.read(late.get(1), ACCESS, parts)).isNull();
        assertThat(parts.pending()).isEqualTo(1);

        clock.addAndGet(30_000);
        FrameReader.read(inTime.get(0), ACCESS, parts);

        assertThat(parts.pending()).isEqualTo(1);
    }

    /**
     * Checks that parts that pass a cap, or that do not agree with each other, are bad, and that the message they
     * belong to is dropped.
     */
    @Test
    void partsPastTheCapAreBad() {
        var message = FrameKind.MESSAGE;

        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 2, 1_048_577, 10));
        assertBad(PacketFlow.CLIENTBOUND, part(1, message, 0, 9, 8_388_609, 10));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 34, 1_000, 10));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 1, 10, 10));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 2, 2, 20, 10));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, -1, 2, 20, 10));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 2, 20, 0));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 2, 0, 1));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 2, 5, 10));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 2, 20, 10), part(1, message, 1, 2, 20, 11));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 2, 20, 10), part(1, message, 1, 2, 20, 9));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 3, 30, 10), part(1, message, 0, 3, 30, 10));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 3, 30, 10), part(1, FrameKind.SYNC, 1, 3, 30, 10));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 3, 30, 10), part(1, message, 1, 4, 30, 10));
        assertBad(PacketFlow.SERVERBOUND, part(1, message, 0, 3, 30, 10), part(1, message, 1, 3, 31, 10));
    }

    /**
     * Checks that a peer cannot start more than {@link PartAssembler#MAX_PENDING} messages at once, and that a
     * finished message makes room for another.
     */
    @Test
    void pendingMessagesAreCapped() {
        var parts = new PartAssembler(PacketFlow.SERVERBOUND);
        for (var sequence = 0; sequence < PartAssembler.MAX_PENDING; sequence++) {
            assertThat(FrameReader.read(part(sequence, FrameKind.MESSAGE, 0, 2, 20, 10), ACCESS, parts)).isNull();
        }

        assertThatThrownBy(() -> FrameReader.read(part(99, FrameKind.MESSAGE, 0, 2, 20, 10), ACCESS, parts))
            .isInstanceOf(BadFrameException.class);
        assertThat(parts.pending()).isEqualTo(PartAssembler.MAX_PENDING);
        assertThat(FrameReader.read(part(0, FrameKind.MESSAGE, 1, 2, 20, 10), ACCESS, parts)).isNotNull();
        assertThat(FrameReader.read(part(99, FrameKind.MESSAGE, 0, 2, 20, 10), ACCESS, parts)).isNull();
    }

    /**
     * Checks that nearly complete messages cannot hold more part bytes than the serverbound message cap together:
     * the part that would pass it is bad and drops its message, and finished or dropped messages free their bytes.
     */
    @Test
    void heldBytesStayInTheBudget() {
        var parts = new PartAssembler(PacketFlow.SERVERBOUND);
        var chunk = AtlantisFrame.MAX_SERVERBOUND_FRAME_SIZE - FrameWriter.MAX_PART_HEADER_SIZE;
        var count = PartAssembler.maxParts(PacketFlow.SERVERBOUND);
        for (var index = 0; index < count - 1; index++) {
            assertThat(FrameReader.read(part(0, FrameKind.MESSAGE, index, count, 1_048_576, chunk), ACCESS, parts)).isNull();
        }

        var budget = AtlantisFrame.MAX_SERVERBOUND_MESSAGE_SIZE;
        var left = budget - (count - 1) * chunk;

        assertThat(parts.held()).isEqualTo((long) (count - 1) * chunk);
        assertThatThrownBy(() -> FrameReader.read(part(1, FrameKind.MESSAGE, 0, count, 1_048_576, chunk), ACCESS, parts))
            .isInstanceOf(BadFrameException.class);
        assertThat(parts.pending()).isEqualTo(1);
        assertThat(FrameReader.read(part(2, FrameKind.MESSAGE, 0, 2, 2 * left, left), ACCESS, parts)).isNull();
        assertThat(parts.held()).isEqualTo(budget);
        assertThatThrownBy(() -> FrameReader.read(part(3, FrameKind.MESSAGE, 0, 2, 20, 1), ACCESS, parts))
            .isInstanceOf(BadFrameException.class);
        assertThatThrownBy(() -> FrameReader.read(part(2, FrameKind.MESSAGE, 1, 2, 2 * left, left), ACCESS, parts))
            .isInstanceOf(BadFrameException.class);
        assertThat(parts.pending()).isEqualTo(1);
        assertThat(parts.held()).isEqualTo((long) (count - 1) * chunk);
        assertThat(FrameReader.read(part(0, FrameKind.MESSAGE, count - 1, count, 1_048_576, left), ACCESS, parts)).isNotNull();
        assertThat(parts.pending()).isZero();
        assertThat(parts.held()).isZero();
    }

    /**
     * Checks that {@link PartAssembler#expire()} drops a stale message and frees its bytes without a new part, and
     * keeps a message that is not stale.
     */
    @Test
    void expireDropsStaleMessages() {
        var clock = new AtomicLong();
        var parts = new PartAssembler(PacketFlow.SERVERBOUND, clock::get);

        assertThat(FrameReader.read(part(1, FrameKind.MESSAGE, 0, 2, 20, 10), ACCESS, parts)).isNull();
        clock.addAndGet(10_000);
        assertThat(FrameReader.read(part(2, FrameKind.MESSAGE, 0, 2, 20, 10), ACCESS, parts)).isNull();
        clock.addAndGet(19_999);

        assertThat(parts.expire()).isZero();

        clock.addAndGet(1);

        assertThat(parts.expire()).isEqualTo(1);
        assertThat(parts.pending()).isEqualTo(1);
        assertThat(parts.held()).isEqualTo(10);

        clock.addAndGet(10_000);

        assertThat(parts.expire()).isEqualTo(1);
        assertThat(parts.pending()).isZero();
        assertThat(parts.held()).isZero();
    }

    /**
     * Checks that each split message gets its own sequence ID.
     */
    @Test
    void sequencesDiffer() {
        var first = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[40_000]), ACCESS, PacketFlow.SERVERBOUND);
        var second = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[40_000]), ACCESS, PacketFlow.SERVERBOUND);

        assertThat(sequence(first.get(0))).isEqualTo(sequence(first.get(1)));
        assertThat(sequence(first.get(0))).isNotEqualTo(sequence(second.get(0)));
    }

    /**
     * Reads the frames in order with a new assembler, and checks that the last one is bad and that no message stays.
     *
     * @param flow the direction of the frames
     * @param frames the frames, of which all but the last are good
     */
    private static void assertBad(PacketFlow flow, byte[]... frames) {
        var parts = new PartAssembler(flow);
        for (var i = 0; i < frames.length - 1; i++) {
            assertThat(FrameReader.read(frames[i], ACCESS, parts)).isNull();
        }

        assertThatThrownBy(() -> FrameReader.read(frames[frames.length - 1], ACCESS, parts)).isInstanceOf(BadFrameException.class);
        assertThat(parts.pending()).isZero();
        assertThat(parts.held()).isZero();
    }

    /**
     * Writes a part frame by hand.
     *
     * @param sequence the sequence ID
     * @param kind the kind of the message
     * @param index the index of the part
     * @param count the number of parts
     * @param length the length of the message body
     * @param size the number of body bytes in this part
     * @return the frame
     */
    private static byte[] part(int sequence, FrameKind kind, int index, int count, int length, int size) {
        var buffer = Unpooled.buffer();
        buffer.writeByte(FrameKind.PART.id());
        VarInt.write(buffer, sequence);
        buffer.writeByte(kind.id());
        VarInt.write(buffer, index);
        VarInt.write(buffer, count);
        VarInt.write(buffer, length);
        buffer.writeBytes(new byte[size]);

        var bytes = new byte[buffer.readableBytes()];
        buffer.readBytes(bytes);
        return bytes;
    }

    /**
     * @param frame a part frame
     * @return the sequence ID of the part
     */
    private static int sequence(byte[] frame) {
        var buffer = Unpooled.wrappedBuffer(frame);
        buffer.readByte();
        return VarInt.read(buffer);
    }
}
