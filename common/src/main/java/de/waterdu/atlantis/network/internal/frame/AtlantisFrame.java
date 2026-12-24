package de.waterdu.atlantis.network.internal.frame;

import de.waterdu.atlantis.Atlantis;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * The payload of the {@code atlantis:main} channel. Everything that Atlantis sends on the channel is one frame: the ID
 * of a {@link FrameKind} in the first byte, then the body. {@link FrameWriter} writes frames and {@link FrameReader}
 * reads them. The payload uses only vanilla types, so both loaders and common code share it.
 * <p>
 * The time is not on the wire. Both loaders decode a payload on the network thread, so it is the time when the frame
 * came, also when Fabric hands the frame to the server thread later. {@link FrameRate} uses it. In single player no
 * payload is decoded, and it is the time when the client made the frame.
 *
 * @param data the bytes of the frame
 * @param receivedNanos when the frame was decoded or made, in nanoseconds from the origin of {@link System#nanoTime()}
 */
public record AtlantisFrame(byte[] data, long receivedNanos) implements CustomPacketPayload {

    /**
     * Creates a frame that this side made or got now.
     *
     * @param data the bytes of the frame
     */
    public AtlantisFrame(byte[] data) {
        this(data, System.nanoTime());
    }

    /**
     * The largest serverbound frame that a reader accepts, in bytes: the vanilla limit of a serverbound custom payload.
     * {@link FrameWriter} keeps the frame and its VarInt length in this limit.
     */
    public static final int MAX_SERVERBOUND_FRAME_SIZE = 32_767;

    /**
     * The largest clientbound frame that a reader accepts, in bytes: the vanilla limit of a clientbound custom
     * payload. {@link FrameWriter} keeps the frame and its VarInt length in this limit.
     */
    public static final int MAX_CLIENTBOUND_FRAME_SIZE = 1_048_576;

    /**
     * The largest serverbound message body after its parts are joined, in bytes.
     */
    public static final int MAX_SERVERBOUND_MESSAGE_SIZE = 1_048_576;

    /**
     * The largest clientbound message body after its parts are joined, in bytes.
     */
    public static final int MAX_CLIENTBOUND_MESSAGE_SIZE = 8_388_608;

    /**
     * The ID of the channel.
     */
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(Atlantis.ID, "main");

    /**
     * The payload type of the channel.
     */
    public static final Type<AtlantisFrame> TYPE = new Type<>(ID);

    /**
     * The payload version that NeoForge negotiates for the channel. It never changes: when two NeoForge sides have the
     * channel with different versions, NeoForge disconnects the client, also for an optional channel. The version of
     * the Atlantis protocol goes in the hello.
     */
    public static final String PAYLOAD_VERSION = "1";

    /**
     * The codec of the payload: a VarInt length, then the bytes, as {@code ByteBufCodecs.byteArray} writes them. The
     * decode never throws and never allocates more than the buffer holds: a length that is not valid, that is larger
     * than {@link #MAX_CLIENTBOUND_FRAME_SIZE} or that is larger than the bytes left skips the rest of the buffer and
     * gives an empty frame, which {@link FrameReader} counts as a bad frame. Thus the loader does not disconnect the
     * peer for it. {@link FrameReader} applies the smaller serverbound cap.
     */
    public static final StreamCodec<FriendlyByteBuf, AtlantisFrame> STREAM_CODEC = StreamCodec.of(AtlantisFrame::write, AtlantisFrame::read);

    private static final byte[] EMPTY = new byte[0];

    /**
     * @return {@link #TYPE}
     */
    @Override
    public Type<AtlantisFrame> type() {
        return TYPE;
    }

    /**
     * Writes a frame.
     *
     * @param buffer the buffer to write to
     * @param frame the frame
     * @throws EncoderException if the frame is larger than {@link #MAX_CLIENTBOUND_FRAME_SIZE}
     */
    private static void write(FriendlyByteBuf buffer, AtlantisFrame frame) {
        if (frame.data.length > MAX_CLIENTBOUND_FRAME_SIZE) {
            throw new EncoderException("A frame of " + frame.data.length + " bytes is larger than " + MAX_CLIENTBOUND_FRAME_SIZE);
        }

        VarInt.write(buffer, frame.data.length);
        buffer.writeBytes(frame.data);
    }

    /**
     * Reads a frame. It checks the length against the cap and the bytes left before it allocates.
     *
     * @param buffer the buffer to read from
     * @return the frame, or an empty frame if the length is not valid
     */
    private static AtlantisFrame read(FriendlyByteBuf buffer) {
        var length = readLength(buffer);
        if (length < 0 || length > MAX_CLIENTBOUND_FRAME_SIZE || length > buffer.readableBytes()) {
            buffer.skipBytes(buffer.readableBytes());
            return new AtlantisFrame(EMPTY);
        }

        var data = new byte[length];
        buffer.readBytes(data);
        return new AtlantisFrame(data);
    }

    /**
     * @param buffer the buffer to read from
     * @return the length of the frame, or {@code -1} if the VarInt is malformed or ends early
     */
    private static int readLength(FriendlyByteBuf buffer) {
        try {
            return VarInt.read(buffer);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /**
     * Gives the frame cap of a direction.
     *
     * @param flow the direction of the frame
     * @return {@link #MAX_SERVERBOUND_FRAME_SIZE} or {@link #MAX_CLIENTBOUND_FRAME_SIZE}
     */
    public static int maxFrameSize(PacketFlow flow) {
        return flow == PacketFlow.SERVERBOUND ? MAX_SERVERBOUND_FRAME_SIZE : MAX_CLIENTBOUND_FRAME_SIZE;
    }

    /**
     * Gives the message cap of a direction.
     *
     * @param flow the direction of the message
     * @return {@link #MAX_SERVERBOUND_MESSAGE_SIZE} or {@link #MAX_CLIENTBOUND_MESSAGE_SIZE}
     */
    public static int maxMessageSize(PacketFlow flow) {
        return flow == PacketFlow.SERVERBOUND ? MAX_SERVERBOUND_MESSAGE_SIZE : MAX_CLIENTBOUND_MESSAGE_SIZE;
    }
}
