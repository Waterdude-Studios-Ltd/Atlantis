package de.waterdu.atlantis.network.internal.frame;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.protocol.PacketFlow;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Writes {@link AtlantisFrame} data. A body that fits in one frame becomes one frame: the ID of its kind, then the
 * body. A larger body is split into {@link FrameKind#PART} frames, each of which holds this header and then the next
 * bytes of the body:
 * <ol>
 *     <li>the ID of {@link FrameKind#PART} (one byte);</li>
 *     <li>the sequence ID of the message (VarInt), which is the same in each part of one message;</li>
 *     <li>the ID of the kind of the message (one byte), never {@link FrameKind#PART};</li>
 *     <li>the index of the part (VarInt), from {@code 0};</li>
 *     <li>the number of parts (VarInt), at least {@code 2};</li>
 *     <li>the length of the whole body (VarInt).</li>
 * </ol>
 * The payload codec writes the length of a frame (VarInt) before its data, so the writer keeps each frame small enough
 * that the data and its length fit in the frame cap of {@link AtlantisFrame}, the vanilla payload limit of the
 * direction.
 */
public final class FrameWriter {

    /**
     * The largest VarInt, in bytes.
     */
    public static final int MAX_VAR_INT_SIZE = 5;

    /**
     * The largest part header, in bytes: two single bytes and four VarInts.
     */
    static final int MAX_PART_HEADER_SIZE = 1 + 1 + 4 * MAX_VAR_INT_SIZE;

    private static final int INITIAL_BODY_CAPACITY = 256;

    private static final AtomicInteger SEQUENCES = new AtomicInteger();

    /**
     * Prevents instantiation.
     */
    private FrameWriter() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Writes a body as frames.
     *
     * @param kind the kind of the frames, not {@link FrameKind#PART}
     * @param body writes the body to the buffer that it gets
     * @param access the registries of the connection
     * @param flow the direction of the frames, which sets the frame cap and the message cap
     * @return the data of each frame, in the order to send them: one frame, or the parts of the body
     * @throws IllegalArgumentException if the kind is {@link FrameKind#PART}, or the body is larger than the message
     *     cap of the direction
     */
    public static List<byte[]> write(FrameKind kind, Consumer<RegistryFriendlyByteBuf> body, RegistryAccess access, PacketFlow flow) {
        if (kind == FrameKind.PART) {
            throw new IllegalArgumentException("A body cannot be written as a part frame");
        }

        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(INITIAL_BODY_CAPACITY, AtlantisFrame.maxMessageSize(flow)), access);
        try {
            writeBody(kind, body, buffer, flow);
            return frames(kind, buffer, flow);
        } finally {
            buffer.release();
        }
    }

    /**
     * Writes a body to a buffer whose maximum capacity is the message cap.
     *
     * @param kind the kind of the body
     * @param body writes the body
     * @param buffer the buffer to write to
     * @param flow the direction of the body
     * @throws IllegalArgumentException if the body does not fit in the buffer
     */
    private static void writeBody(FrameKind kind, Consumer<RegistryFriendlyByteBuf> body, RegistryFriendlyByteBuf buffer, PacketFlow flow) {
        try {
            body.accept(buffer);
        } catch (IndexOutOfBoundsException e) {
            throw new IllegalArgumentException("The " + kind + " body is larger than the " + flow + " message cap of " + buffer.maxCapacity() + " bytes", e);
        }
    }

    /**
     * Splits a written body into frames.
     *
     * @param kind the kind of the body
     * @param buffer the written body
     * @param flow the direction of the frames
     * @return the data of each frame
     */
    private static List<byte[]> frames(FrameKind kind, ByteBuf buffer, PacketFlow flow) {
        var length = buffer.readableBytes();
        var maxFrameSize = FrameWriter.maxFrameData(flow);
        if (1 + length <= maxFrameSize) {
            var data = new byte[1 + length];
            data[0] = (byte) kind.id();
            buffer.readBytes(data, 1, length);
            return List.of(data);
        }

        var chunkSize = maxFrameSize - MAX_PART_HEADER_SIZE;
        var count = Math.ceilDiv(length, chunkSize);
        var sequence = SEQUENCES.getAndIncrement() & Integer.MAX_VALUE;
        var frames = new ArrayList<byte[]>(count);
        for (var index = 0; index < count; index++) {
            var size = Math.min(chunkSize, buffer.readableBytes());
            var headerSize = 2 + VarInt.getByteSize(sequence) + VarInt.getByteSize(index) + VarInt.getByteSize(count) + VarInt.getByteSize(length);
            var data = new byte[headerSize + size];
            var part = Unpooled.wrappedBuffer(data).writerIndex(0);
            part.writeByte(FrameKind.PART.id());
            VarInt.write(part, sequence);
            part.writeByte(kind.id());
            VarInt.write(part, index);
            VarInt.write(part, count);
            VarInt.write(part, length);
            part.writeBytes(buffer, size);
            frames.add(data);
        }

        return List.copyOf(frames);
    }

    /**
     * Gives the largest frame that the writer makes in a direction: the frame cap less the size of the VarInt length
     * that the payload codec writes before the data.
     *
     * @param flow the direction of the frames
     * @return the most bytes of data in one frame
     */
    static int maxFrameData(PacketFlow flow) {
        var cap = AtlantisFrame.maxFrameSize(flow);
        return cap - VarInt.getByteSize(cap);
    }
}
