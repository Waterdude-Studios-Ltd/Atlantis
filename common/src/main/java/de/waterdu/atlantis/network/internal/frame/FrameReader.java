package de.waterdu.atlantis.network.internal.frame;

import de.waterdu.atlantis.network.internal.RecordCodec;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.PacketFlow;
import org.jspecify.annotations.Nullable;

import java.util.function.Function;

/**
 * Reads {@link AtlantisFrame} data that {@link FrameWriter} wrote, and joins parts with a {@link PartAssembler}.
 */
public final class FrameReader {

    /**
     * Prevents instantiation.
     */
    private FrameReader() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Reads a frame. The direction of the frame is the direction of the assembler.
     *
     * @param data the bytes of the frame
     * @param access the registries of the connection
     * @param parts the assembler of the connection side and direction that got the frame
     * @return the frame, or the whole message when the frame is its last part, or {@code null} while parts are missing
     * @throws BadFrameException if the frame is empty or larger than the frame cap of its direction, its kind is not
     *     known, its part header is malformed, or its part passes a cap or does not agree with the earlier parts
     */
    public static @Nullable Frame read(byte[] data, RegistryAccess access, PartAssembler parts) {
        var flow = parts.flow();
        FrameReader.requireSize(data, flow);

        var kind = FrameKind.byId(data[0]);
        if (kind == null) {
            throw new BadFrameException("A " + flow + " frame has the unknown kind " + data[0]);
        }

        if (kind != FrameKind.PART) {
            return new Frame(kind, flow, body(data, 1, data.length - 1, access));
        }

        var part = readPart(data);
        var body = parts.accept(part);
        return body == null ? null : new Frame(part.kind(), flow, body(body, 0, body.length, access));
    }

    /**
     * Checks the size of a frame against the frame cap of its direction.
     *
     * @param data the bytes of the frame
     * @param flow the direction of the frame
     * @throws BadFrameException if the frame is empty or larger than the cap
     */
    static void requireSize(byte[] data, PacketFlow flow) {
        var maxFrameSize = AtlantisFrame.maxFrameSize(flow);
        if (data.length == 0 || data.length > maxFrameSize) {
            throw new BadFrameException("A " + flow + " frame has " + data.length + " bytes, not 1 to " + maxFrameSize);
        }
    }

    /**
     * Drops the message that a dropped frame belongs to, if the frame is a part, so that the parts of the message that
     * came do not wait for a part that never comes. Call it for a frame that is not read because it is above the rate.
     * Nothing limits the number of such frames, so it reads only the sequence ID, and never throws or logs.
     *
     * @param data the bytes of the dropped frame
     * @param parts the assembler of the connection side and direction that got the frame
     */
    public static void abandon(byte[] data, PartAssembler parts) {
        if (data.length == 0 || data[0] != FrameKind.PART.id()) {
            return;
        }

        var sequence = 0;
        for (var index = 1; index < data.length && index <= FrameWriter.MAX_VAR_INT_SIZE; index++) {
            sequence |= (data[index] & 0x7F) << 7 * (index - 1);
            if (data[index] >= 0) {
                parts.abandon(sequence);
                return;
            }
        }
    }

    /**
     * Reads the header of a part frame.
     *
     * @param data the bytes of the frame, whose first byte is the ID of {@link FrameKind#PART}
     * @return the part
     * @throws BadFrameException if the header ends early, or its kind is not known or is {@link FrameKind#PART}
     */
    private static PartAssembler.Part readPart(byte[] data) {
        var buffer = Unpooled.wrappedBuffer(data, 1, data.length - 1);
        try {
            var sequence = VarInt.read(buffer);
            var kindId = buffer.readByte();
            var kind = FrameKind.byId(kindId);
            if (kind == null || kind == FrameKind.PART) {
                throw new BadFrameException("A part frame holds the kind " + kindId);
            }

            var index = VarInt.read(buffer);
            var count = VarInt.read(buffer);
            var length = VarInt.read(buffer);
            return new PartAssembler.Part(sequence, kind, index, count, length, rest(buffer));
        } catch (BadFrameException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new BadFrameException("A part frame has a malformed header: " + e.getMessage(), e);
        }
    }

    /**
     * @param buffer the buffer
     * @return the bytes that the buffer has left
     */
    private static byte[] rest(ByteBuf buffer) {
        var bytes = new byte[buffer.readableBytes()];
        buffer.readBytes(bytes);
        return bytes;
    }

    /**
     * Wraps bytes in a registry buffer, without a copy.
     *
     * @param data the bytes
     * @param offset the index of the first byte of the body
     * @param length the number of bytes of the body
     * @param access the registries of the connection
     * @return the buffer
     */
    private static RegistryFriendlyByteBuf body(byte[] data, int offset, int length, RegistryAccess access) {
        return new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(data, offset, length), access);
    }

    /**
     * A frame, or a whole message that came in parts.
     *
     * @param kind the kind, never {@link FrameKind#PART}
     * @param flow the direction of the frame, which the decode of the body must use
     * @param body the body, which the caller decodes, for example with {@link RecordCodec#decode}
     */
    public record Frame(FrameKind kind, PacketFlow flow, RegistryFriendlyByteBuf body) {

        /**
         * Reads a value from the body, such as a field of a header. A read that fails, for example because the body
         * ends early, a VarInt is too long or a value is not valid, makes the frame bad. Handlers that read fields of
         * the body themselves, and not with {@link RecordCodec#decode}, must read them with this method.
         *
         * @param reader reads the value from the body
         * @param <T> the type of the value
         * @return the value
         * @throws BadFrameException if the read fails
         */
        public <T> T read(Function<? super RegistryFriendlyByteBuf, ? extends T> reader) {
            try {
                return reader.apply(this.body);
            } catch (BadFrameException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new BadFrameException("Cannot read the body of a " + this.kind + " frame: " + e, e);
            }
        }

        /**
         * Checks that the decode read the whole body.
         *
         * @throws BadFrameException if the body has bytes that are not read
         */
        public void requireFullyRead() {
            if (this.body.isReadable()) {
                throw new BadFrameException("The " + this.kind + " frame has " + this.body.readableBytes() + " bytes that are not read");
            }
        }
    }
}
