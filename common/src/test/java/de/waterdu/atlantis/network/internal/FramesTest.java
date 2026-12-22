package de.waterdu.atlantis.network.internal;

import com.sun.management.ThreadMXBean;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.EncoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.PacketFlow;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link AtlantisFrame}, {@link FrameWriter} and {@link FrameReader}.
 */
@MinecraftBootstrapped
class FramesTest {

    private static final RegistryAccess ACCESS = RegistryAccess.EMPTY;

    /**
     * Checks that a frame of each kind, in each direction, comes back with its kind, its direction and its body.
     */
    @Test
    void roundTripsEachKind() {
        for (var flow : PacketFlow.values()) {
            for (var kind : FrameKind.values()) {
                if (kind == FrameKind.PART) {
                    continue;
                }

                var frames = FrameWriter.write(kind, buffer -> buffer.writeUtf("body of " + kind), ACCESS, flow);

                assertThat(frames).hasSize(1);
                assertThat(frames.getFirst()[0]).isEqualTo((byte) kind.id());

                var frame = FrameReader.read(frames.getFirst(), ACCESS, new PartAssembler(flow));

                assertThat(frame).isNotNull();
                assertThat(frame.kind()).isEqualTo(kind);
                assertThat(frame.flow()).isEqualTo(flow);
                assertThat(frame.body().readUtf()).isEqualTo("body of " + kind);
                frame.requireFullyRead();
            }
        }
    }

    /**
     * Checks that the kind IDs are the wire format: one byte each, in this order.
     */
    @Test
    void kindIdsAreFixed() {
        assertThat(Arrays.stream(FrameKind.values()).mapToInt(FrameKind::id)).containsExactly(0, 1, 2, 3, 4, 5, 6);
        assertThat(FrameKind.byId(6)).isEqualTo(FrameKind.PART);
        assertThat(FrameKind.byId(7)).isNull();
        assertThat(FrameKind.byId(-1)).isNull();
    }

    /**
     * Checks that the writer refuses to write a part frame itself.
     */
    @Test
    void writerRefusesThePartKind() {
        assertThatThrownBy(() -> FrameWriter.write(FrameKind.PART, buffer -> buffer.writeByte(1), ACCESS, PacketFlow.SERVERBOUND))
            .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that a serverbound body of 40,000 bytes becomes two parts of at most 32,767 bytes each, which come back
     * as the same body.
     */
    @Test
    void splitsAboveTheServerboundCap() {
        var body = randomBytes(40_000);
        var frames = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(body), ACCESS, PacketFlow.SERVERBOUND);

        assertThat(frames).hasSize(2);
        assertThat(frames).allSatisfy(data -> {
            assertThat(data.length).isLessThanOrEqualTo(32_767);
            assertThat(data[0]).isEqualTo((byte) FrameKind.PART.id());
        });
        assertThat(reassemble(frames, PacketFlow.SERVERBOUND, FrameKind.MESSAGE)).isEqualTo(body);
    }

    /**
     * Checks that a clientbound body above 1 MiB is split into parts of at most 1,048,576 bytes each, which come back
     * as the same body.
     */
    @Test
    void splitsAboveTheClientboundCap() {
        var body = randomBytes(3_000_000);
        var frames = FrameWriter.write(FrameKind.SYNC, buffer -> buffer.writeBytes(body), ACCESS, PacketFlow.CLIENTBOUND);

        assertThat(frames).hasSize(3);
        assertThat(frames).allSatisfy(data -> assertThat(data.length).isLessThanOrEqualTo(1_048_576));
        assertThat(reassemble(frames, PacketFlow.CLIENTBOUND, FrameKind.SYNC)).isEqualTo(body);
    }

    /**
     * Checks that a body that fills the frame exactly, with the three bytes of its VarInt length, is not split, and one
     * byte more is.
     */
    @Test
    void splitsOnlyPastTheFrameCap() {
        var fits = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[32_763]), ACCESS, PacketFlow.SERVERBOUND);
        var over = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[32_764]), ACCESS, PacketFlow.SERVERBOUND);

        assertThat(fits).hasSize(1);
        assertThat(fits.getFirst()).hasSize(32_764);
        assertThat(over).hasSize(2);
    }

    /**
     * Checks that each frame that the writer makes, as the payload codec encodes it with its VarInt length, is at most
     * the vanilla payload limit of its direction: 32,767 bytes serverbound and 1,048,576 bytes clientbound. Proxies of
     * the BungeeCord family check these limits on the whole payload.
     */
    @Test
    void encodedFramesFitTheVanillaPayloadLimits() {
        for (var flow : PacketFlow.values()) {
            var limit = flow == PacketFlow.SERVERBOUND ? 32_767 : 1_048_576;
            for (var size : List.of(limit - 5, limit - 4, limit - 3, limit - 2, limit - 1, limit, 3 * limit)) {
                var frames = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[size]), ACCESS, flow);
                for (var data : frames) {
                    var buffer = new FriendlyByteBuf(Unpooled.buffer());
                    AtlantisFrame.STREAM_CODEC.encode(buffer, new AtlantisFrame(data));

                    assertThat(buffer.readableBytes()).as("%s payload of a body of %d bytes", flow, size).isLessThanOrEqualTo(limit);
                }
            }
        }
    }

    /**
     * Checks that a body at the message cap of each direction is written and read back, and one byte more is refused.
     */
    @Test
    void refusesAMessageAboveTheCap() {
        var serverbound = randomBytes(1_048_576);

        assertThat(reassemble(FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(serverbound), ACCESS, PacketFlow.SERVERBOUND),
            PacketFlow.SERVERBOUND, FrameKind.MESSAGE)).isEqualTo(serverbound);
        assertThatThrownBy(() -> FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[1_048_577]), ACCESS, PacketFlow.SERVERBOUND))
            .isInstanceOf(IllegalArgumentException.class);

        var clientbound = randomBytes(8_388_608);

        assertThat(reassemble(FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(clientbound), ACCESS, PacketFlow.CLIENTBOUND),
            PacketFlow.CLIENTBOUND, FrameKind.MESSAGE)).isEqualTo(clientbound);
        assertThatThrownBy(() -> FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(new byte[8_388_609]), ACCESS, PacketFlow.CLIENTBOUND))
            .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that an empty frame and a frame with an unknown kind are bad.
     */
    @Test
    void unknownKindIsBad() {
        var parts = new PartAssembler(PacketFlow.SERVERBOUND);

        assertThatThrownBy(() -> FrameReader.read(new byte[0], ACCESS, parts)).isInstanceOf(BadFrameException.class);
        assertThatThrownBy(() -> FrameReader.read(new byte[] {7, 1, 2}, ACCESS, parts)).isInstanceOf(BadFrameException.class);
        assertThatThrownBy(() -> FrameReader.read(new byte[] {(byte) 0xFF}, ACCESS, parts)).isInstanceOf(BadFrameException.class);
    }

    /**
     * Checks that a frame larger than the frame cap of its direction is bad.
     */
    @Test
    void oversizeFrameIsBad() {
        var serverbound = new byte[32_768];
        serverbound[0] = (byte) FrameKind.MESSAGE.id();
        var clientbound = new byte[1_048_577];
        clientbound[0] = (byte) FrameKind.MESSAGE.id();

        assertThatThrownBy(() -> FrameReader.read(serverbound, ACCESS, new PartAssembler(PacketFlow.SERVERBOUND)))
            .isInstanceOf(BadFrameException.class);
        assertThat(FrameReader.read(serverbound, ACCESS, new PartAssembler(PacketFlow.CLIENTBOUND))).isNotNull();
        assertThatThrownBy(() -> FrameReader.read(clientbound, ACCESS, new PartAssembler(PacketFlow.CLIENTBOUND)))
            .isInstanceOf(BadFrameException.class);
    }

    /**
     * Checks that a part frame whose header ends early, or holds an unknown kind or a nested part, is bad.
     */
    @Test
    void truncatedPartHeaderIsBad() {
        var parts = new PartAssembler(PacketFlow.SERVERBOUND);
        var part = (byte) FrameKind.PART.id();

        assertThatThrownBy(() -> FrameReader.read(new byte[] {part}, ACCESS, parts)).isInstanceOf(BadFrameException.class);
        assertThatThrownBy(() -> FrameReader.read(new byte[] {part, (byte) 0x80}, ACCESS, parts)).isInstanceOf(BadFrameException.class);
        assertThatThrownBy(() -> FrameReader.read(new byte[] {part, 1}, ACCESS, parts)).isInstanceOf(BadFrameException.class);
        assertThatThrownBy(() -> FrameReader.read(new byte[] {part, 1, 2, 0, 2}, ACCESS, parts)).isInstanceOf(BadFrameException.class);
        assertThatThrownBy(() -> FrameReader.read(new byte[] {part, 1, 2, 0, 2, (byte) 0x80}, ACCESS, parts))
            .isInstanceOf(BadFrameException.class);
        assertThatThrownBy(() -> FrameReader.read(new byte[] {part, 1, 9, 0, 2, 4, 1, 2}, ACCESS, parts))
            .isInstanceOf(BadFrameException.class);
        assertThatThrownBy(() -> FrameReader.read(new byte[] {part, 1, part, 0, 2, 4, 1, 2}, ACCESS, parts))
            .isInstanceOf(BadFrameException.class);
        assertThat(parts.pending()).isZero();
    }

    /**
     * Checks that a body that the caller does not read to the end is bad.
     */
    @Test
    void unreadBodyIsBad() {
        var frames = FrameWriter.write(FrameKind.REPLY, buffer -> buffer.writeVarInt(5).writeVarInt(6), ACCESS, PacketFlow.CLIENTBOUND);
        var frame = FrameReader.read(frames.getFirst(), ACCESS, new PartAssembler(PacketFlow.CLIENTBOUND));

        assertThat(frame).isNotNull();
        assertThat(frame.body().readVarInt()).isEqualTo(5);
        assertThatThrownBy(frame::requireFullyRead).isInstanceOf(BadFrameException.class);
        assertThat(frame.body().readVarInt()).isEqualTo(6);
        frame.requireFullyRead();
    }

    /**
     * Checks that a read of the body through the frame gives the value, and that a read past the end of the body or of
     * a VarInt that is too long makes the frame bad.
     */
    @Test
    void readOfABadBodyIsABadFrame() {
        var frames = FrameWriter.write(FrameKind.REQUEST, buffer -> buffer.writeVarInt(7), ACCESS, PacketFlow.SERVERBOUND);
        var frame = FrameReader.read(frames.getFirst(), ACCESS, new PartAssembler(PacketFlow.SERVERBOUND));

        assertThat(frame).isNotNull();
        assertThat(frame.read(FriendlyByteBuf::readVarInt)).isEqualTo(7);
        assertThatThrownBy(() -> frame.read(FriendlyByteBuf::readVarInt)).isInstanceOf(BadFrameException.class);

        var tooLong = new byte[] {(byte) FrameKind.REQUEST.id(), (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 1};
        var badVarInt = FrameReader.read(tooLong, ACCESS, new PartAssembler(PacketFlow.SERVERBOUND));

        assertThat(badVarInt).isNotNull();
        assertThatThrownBy(() -> badVarInt.read(FriendlyByteBuf::readVarInt)).isInstanceOf(BadFrameException.class);
    }

    /**
     * Checks that the log line of a disconnect names the problem of the last bad frame, in one line.
     */
    @Test
    void theDisconnectLineNamesTheProblem() {
        var line = Frames.disconnectLine("Water", new BadFrameException("Water sent the unknown MESSAGE a:b\nfake"));

        assertThat(line).isEqualTo("Disconnected Water: 16 bad frames within 60 seconds. The last one: Water sent the unknown MESSAGE a:b?fake");
    }

    /**
     * Checks that the frame body is a registry buffer over the registries that the reader got.
     */
    @Test
    void bodyHasTheRegistries() {
        var frames = FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeByte(1), ACCESS, PacketFlow.SERVERBOUND);
        var frame = FrameReader.read(frames.getFirst(), ACCESS, new PartAssembler(PacketFlow.SERVERBOUND));

        assertThat(frame).isNotNull();
        assertThat(frame.body()).isInstanceOf(RegistryFriendlyByteBuf.class);
        assertThat(frame.body().registryAccess()).isSameAs(ACCESS);
    }

    /**
     * Checks that the payload is {@code atlantis:main} and that its codec keeps the bytes, up to 1 MiB.
     */
    @Test
    void payloadRoundTrips() {
        var data = randomBytes(1_048_576);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        AtlantisFrame.STREAM_CODEC.encode(buffer, new AtlantisFrame(data));
        var decoded = AtlantisFrame.STREAM_CODEC.decode(buffer);

        assertThat(AtlantisFrame.TYPE.id().toString()).isEqualTo("atlantis:main");
        assertThat(new AtlantisFrame(data).type()).isSameAs(AtlantisFrame.TYPE);
        assertThat(decoded.data()).isEqualTo(data);
        assertThat(buffer.isReadable()).isFalse();
        assertThatThrownBy(() -> AtlantisFrame.STREAM_CODEC.encode(new FriendlyByteBuf(Unpooled.buffer()), new AtlantisFrame(new byte[1_048_577])))
            .isInstanceOf(EncoderException.class);
    }

    /**
     * Checks that the payload codec reads a length that is negative, above the cap, above the bytes left or malformed
     * as an empty frame, without an exception and without an allocation of the declared length, and skips the rest of
     * the buffer. An empty frame is a bad frame.
     */
    @Test
    void payloadWithABadLengthIsEmpty() {
        var negative = new FriendlyByteBuf(Unpooled.buffer());
        negative.writeVarInt(-5);
        negative.writeBytes(new byte[10]);
        var aboveTheCap = new FriendlyByteBuf(Unpooled.buffer());
        aboveTheCap.writeVarInt(1_048_577);
        aboveTheCap.writeBytes(new byte[1_048_577]);
        var aboveTheBytesLeft = new FriendlyByteBuf(Unpooled.buffer());
        aboveTheBytesLeft.writeVarInt(1_000_000);
        aboveTheBytesLeft.writeBytes(new byte[3]);
        var malformed = new FriendlyByteBuf(Unpooled.wrappedBuffer(new byte[] {(byte) 0x80, (byte) 0x80}));
        var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        for (var buffer : List.of(negative, aboveTheCap, aboveTheBytesLeft, malformed)) {
            var before = threads.getCurrentThreadAllocatedBytes();
            var frame = AtlantisFrame.STREAM_CODEC.decode(buffer);
            var allocated = threads.getCurrentThreadAllocatedBytes() - before;

            assertThat(allocated).isLessThan(65_536);
            assertThat(frame.data()).isEmpty();
            assertThat(buffer.isReadable()).isFalse();
            assertThatThrownBy(() -> FrameReader.read(frame.data(), ACCESS, new PartAssembler(PacketFlow.SERVERBOUND)))
                .isInstanceOf(BadFrameException.class);
        }
    }

    /**
     * Reads the frames in order with one assembler, and checks that only the last one gives a frame.
     *
     * @param frames the frames of one message
     * @param flow the direction of the frames
     * @param kind the expected kind of the message
     * @return the body of the message
     */
    static byte[] reassemble(List<byte[]> frames, PacketFlow flow, FrameKind kind) {
        var parts = new PartAssembler(flow);
        var results = new ArrayList<FrameReader.Frame>();
        for (var data : frames) {
            var frame = FrameReader.read(data, ACCESS, parts);
            if (frame != null) {
                results.add(frame);
            }
        }

        assertThat(results).hasSize(1);
        assertThat(parts.pending()).isZero();

        var frame = results.getFirst();

        assertThat(frame.kind()).isEqualTo(kind);
        assertThat(frame.flow()).isEqualTo(flow);

        var body = new byte[frame.body().readableBytes()];
        frame.body().readBytes(body);
        frame.requireFullyRead();
        return body;
    }

    /**
     * @param size the number of bytes
     * @return random bytes from a fixed seed
     */
    static byte[] randomBytes(int size) {
        var bytes = new byte[size];
        new Random(size).nextBytes(bytes);
        return bytes;
    }
}
