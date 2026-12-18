package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.Atlantis;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * The payload of the {@code atlantis:main} channel. Everything that Atlantis sends on the channel is one frame: the ID
 * of a {@link FrameKind} in the first byte, then the body. {@link FrameWriter} writes frames and {@link FrameReader}
 * reads them. The payload uses only vanilla types, so both loaders and common code share it.
 *
 * @param data the bytes of the frame
 */
public record AtlantisFrame(byte[] data) implements CustomPacketPayload {

    /**
     * The largest serverbound frame, in bytes: the vanilla limit of a serverbound custom payload.
     */
    public static final int MAX_SERVERBOUND_FRAME_SIZE = 32_767;

    /**
     * The largest clientbound frame, in bytes: the vanilla limit of a clientbound custom payload.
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
     * The codec of the payload. It refuses a frame larger than {@link #MAX_CLIENTBOUND_FRAME_SIZE}; {@link FrameReader}
     * applies the smaller serverbound cap.
     */
    public static final StreamCodec<FriendlyByteBuf, AtlantisFrame> STREAM_CODEC = ByteBufCodecs.byteArray(MAX_CLIENTBOUND_FRAME_SIZE)
        .map(AtlantisFrame::new, AtlantisFrame::data)
        .cast();

    /**
     * @return {@link #TYPE}
     */
    @Override
    public Type<AtlantisFrame> type() {
        return TYPE;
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
