package de.waterdu.atlantis.network.internal.decode;

import com.google.common.base.Throwables;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.FrameConnection;
import de.waterdu.atlantis.network.internal.frame.ReceiveRate;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.BundlerInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.VisibleForTesting;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

/**
 * Limits the time that the packets of vanilla with item stacks of a client take on a network thread: the click in a
 * container and the change of a creative slot. Vanilla decodes them before it checks if the player can do the click, and a
 * packet of 1 KB can take seconds. Each network thread serves many players, so all of them would wait.
 * <p>
 * Vanilla's own codec reads the packet, with the ops of {@link UntrustedOps} and the time of the player for such packets
 * ({@link ReceiveRate#itemsOf}). It is not the time for the messages of addons, so clicks and messages do not take time from
 * each other. The connections of an account share it, so a new connection gets no new burst.
 * <ul>
 *     <li>If the packet itself is above a limit, the decode fails, and vanilla disconnects the player, as for a packet
 *     that it cannot read.</li>
 *     <li>If the player has too little time left because of the packets before it, the server does not read the packet, and
 *     a {@link RefusedItemPacket} takes its place. The player stays, and can click again.</li>
 * </ul>
 * NeoForge decodes a packet that its client sent in parts on the server thread. There the packet has the limits of the messages
 * to addons and uses their time ({@link ReceiveRate#workOf}). NeoForge does not disconnect for an exception there, so a packet
 * above any of these limits is refused.
 * <p>
 * The setting {@link Settings#getNetworkItemPacketMillisPerSecond()} turns the limit off with {@code 0}. The owner of a
 * single-player world has no limit. A decode without the connection of a player, such as one of another mod, has none
 * either. A packet that comes after its connection closed is not read.
 */
@NullMarked
public final class ItemPackets {

    private static final ThreadLocal<@Nullable Connection> DECODING = new ThreadLocal<>();

    private static final ThreadLocal<@Nullable AtomicInteger> CHECK = new ThreadLocal<>();

    /**
     * Prevents instantiation.
     */
    private ItemPackets() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Makes the codec of a protocol tell the codecs of the packets which connection the packet comes from. It does so only
     * for the packets of a player in the game, and gives each other protocol back as it is.
     *
     * @param protocol the protocol of the packets that the connection gets
     * @param connection the connection
     * @param <T> the type of the listener that gets the packets
     * @return the protocol
     */
    public static <T extends PacketListener> ProtocolInfo<T> limit(ProtocolInfo<T> protocol, Connection connection) {
        if (protocol.flow() != PacketFlow.SERVERBOUND || protocol.id() != ConnectionProtocol.PLAY) {
            return protocol;
        }

        var codec = protocol.codec();
        return new PlayerProtocol<>(protocol, StreamCodec.of(codec::encode, buffer -> {
            var enclosing = DECODING.get();
            DECODING.set(connection);
            try {
                return codec.decode(buffer);
            } finally {
                if (enclosing == null) {
                    DECODING.remove();
                } else {
                    DECODING.set(enclosing);
                }
            }
        }));
    }

    /**
     * Adds the limit to the codec of the click packet.
     *
     * @param vanilla the codec
     * @param <P> the type of the packet
     * @return the codec with the limit
     */
    public static <P extends Packet<?>> StreamCodec<RegistryFriendlyByteBuf, P> limitClicks(StreamCodec<RegistryFriendlyByteBuf, P> vanilla) {
        return limit(vanilla, (buffer, frames) -> {
            var pending = frames.attachment(PendingClick.class, PendingClick::new).flag;
            pending.set(true);
            return new RefusedItemPacket.Click(pending);
        });
    }

    /**
     * Adds the limit to the codec of the creative slot packet.
     *
     * @param vanilla the codec
     * @param <P> the type of the packet
     * @return the codec with the limit
     */
    public static <P extends Packet<?>> StreamCodec<RegistryFriendlyByteBuf, P> limitCreativeSlots(StreamCodec<RegistryFriendlyByteBuf, P> vanilla) {
        return limit(vanilla, (buffer, frames) -> new RefusedItemPacket.CreativeSlot(buffer.readShort()));
    }

    /**
     * Takes the time for the lookup of the profile of a player head from the player whose packet or message holds the head.
     * Call it before vanilla starts the lookup.
     *
     * @param stack the player head
     */
    public static void beforeHeadLoads(ItemStack stack) {
        var profile = stack.get(DataComponents.PROFILE);
        if (profile != null && !profile.isResolved()) {
            DecodeWork.beforeProfileLookup();
        }
    }

    /**
     * Counts the time to write a tag as text, if this thread reads the stacks of a packet or message of a player. Call it after
     * the text of each nested tag.
     *
     * @param text the text of the tag
     * @throws OverworkException if the decode takes too long
     */
    public static void afterTagText(String text) {
        DecodeWork.afterTagText(text);
    }

    /**
     * Checks once that the packets of the game protocol reach the limit, and logs a warning if they do not, because another mod
     * replaced their codecs. The server start calls it.
     *
     * @param access the registries of the server
     */
    public static void checkCodecs(RegistryAccess access) {
        if (Settings.get().getNetworkItemPacketMillisPerSecond() == 0) {
            return;
        }

        var codec = GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(access)).codec();
        var packets = List.<Packet<? super ServerGamePacketListener>>of(
            new ServerboundContainerClickPacket(0, 0, 0, 0, ClickType.PICKUP, ItemStack.EMPTY, Int2ObjectMaps.emptyMap()),
            new ServerboundSetCreativeModeSlotPacket(0, ItemStack.EMPTY)
        );
        for (var packet : packets) {
            if (!reachesTheLimit(codec, packet)) {
                AtlantisLogger.warn("Another mod replaced the codec of the packet {}, so network_item_packet_millis_per_second does not limit it.", packet.type());
            }
        }
    }

    /**
     * Checks if the decode of a packet goes through a codec with the limit.
     *
     * @param codec the codec of the protocol
     * @param packet the packet
     * @return {@code true} if it does
     */
    @VisibleForTesting
    public static boolean reachesTheLimit(StreamCodec<ByteBuf, Packet<? super ServerGamePacketListener>> codec, Packet<? super ServerGamePacketListener> packet) {
        var count = new AtomicInteger();
        var buffer = Unpooled.buffer();
        CHECK.set(count);
        try {
            codec.encode(buffer, packet);
            codec.decode(buffer);
        } catch (RuntimeException e) {
            AtlantisLogger.debug("The packet {} did not decode in the check of its codec: {}", packet.type(), e.toString());
        } finally {
            CHECK.remove();
            buffer.release();
        }

        return count.get() > 0;
    }

    /**
     * Counts a decode of {@link #checkCodecs(RegistryAccess)} that reached the limit.
     */
    private static void countCheck() {
        var count = CHECK.get();
        if (count != null) {
            count.incrementAndGet();
        }
    }

    /**
     * Adds the limit to a codec.
     *
     * @param vanilla the codec
     * @param refusal makes the packet that takes the place of a refused one. It gets the buffer of the packet and the
     *     state of the connection.
     * @param <P> the type of the packet
     * @return the codec with the limit
     */
    @SuppressWarnings("unchecked")
    private static <P extends Packet<?>> StreamCodec<RegistryFriendlyByteBuf, P> limit(StreamCodec<RegistryFriendlyByteBuf, P> vanilla,
        BiFunction<RegistryFriendlyByteBuf, ConnectionFrames, RefusedItemPacket> refusal) {
        return StreamCodec.of(vanilla::encode, buffer -> {
            var connection = DECODING.get();
            if (connection == null) {
                countCheck();
                return vanilla.decode(buffer);
            }

            if (Settings.get().getNetworkItemPacketMillisPerSecond() == 0) {
                return vanilla.decode(buffer);
            }

            if (!(connection.getPacketListener() instanceof ServerGamePacketListenerImpl game)
                || game.player.server.isSingleplayerOwner(game.player.getGameProfile())) {
                return vanilla.decode(buffer);
            }

            var frames = ((FrameConnection) connection).atlantis$frames();
            if (frames == null) {
                buffer.readerIndex(buffer.writerIndex());
                return (P) new RefusedItemPacket.Click(new AtomicBoolean());
            }

            var inParts = game.player.server.isSameThread();
            var rate = inParts ? ReceiveRate.workOf(frames, game.player.getUUID()) : ReceiveRate.itemsOf(frames, game.player.getUUID());
            var start = buffer.readerIndex();
            try {
                return decode(inParts ? DecodeKind.PACKET_IN_PARTS : DecodeKind.ITEM_PACKET, buffer, vanilla, rate, System.nanoTime());
            } catch (RuntimeException e) {
                if (!(Throwables.getRootCause(e) instanceof OverworkException problem)) {
                    throw e;
                }

                var disconnects = !inParts && !problem.isBeforeStart();
                log(game.player, rate, problem, disconnects);
                if (disconnects) {
                    throw e;
                }

                buffer.readerIndex(start);
                var refused = refusal.apply(buffer, frames);
                buffer.readerIndex(buffer.writerIndex());
                return (P) refused;
            }
        });
    }

    /**
     * Decodes a value of vanilla in the time that the player has.
     *
     * @param kind what the decode reads
     * @param buffer the buffer
     * @param vanilla the codec of vanilla
     * @param rate the time limit of the player
     * @param nowNanos the time in nanoseconds, from the origin of the other calls with the limit
     * @param <P> the type of the value
     * @return the value
     * @throws OverworkException if the player has too little time left, or the decode takes too long
     */
    static <P> P decode(DecodeKind kind, RegistryFriendlyByteBuf buffer, StreamCodec<RegistryFriendlyByteBuf, P> vanilla, WorkRate rate, long nowNanos) {
        return rate.run(kind, buffer.readableBytes(), nowNanos, work -> {
            try {
                return work.readStacks(() -> vanilla.decode(UntrustedOps.limit(buffer, work)));
            } finally {
                work.finish();
            }
        });
    }

    /**
     * Takes time for item packets from a player, as if the player had sent some.
     *
     * @param player the player
     * @param nanos the time in nanoseconds. A player can have a debt of at most one burst.
     */
    @VisibleForTesting
    public static void takeTime(ServerPlayer player, long nanos) {
        var connection = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
        var frames = Objects.requireNonNull(((FrameConnection) connection).atlantis$frames(), "The player left");
        ReceiveRate.itemsOf(frames, player.getUUID()).take(System.nanoTime(), nanos);
    }

    /**
     * Logs a packet that was refused or that disconnects its player: one warn line for each player and minute, and otherwise
     * at the debug level.
     *
     * @param player the player
     * @param rate the time limit of the player
     * @param problem why the packet was refused
     * @param disconnects {@code true} if the packet disconnects the player
     */
    private static void log(ServerPlayer player, WorkRate rate, OverworkException problem, boolean disconnects) {
        var name = player.getGameProfile().getName();
        var action = disconnects ? "Disconnected " + name + " for an inventory click" : "Refused an inventory click of " + name;
        var before = rate.recordDrop(System.nanoTime());
        if (before < 0) {
            AtlantisLogger.debug("{}: {}", action, problem.getMessage());
            return;
        }

        AtlantisLogger.warn("{}: {} {} Clicks refused since the last such line: {}.", action, problem.getMessage(), problem.advice(), before);
    }

    /**
     * A protocol with another codec.
     *
     * @param protocol the protocol
     * @param codec the codec of its packets
     * @param <T> the type of the listener that gets the packets
     */
    private record PlayerProtocol<T extends PacketListener>(ProtocolInfo<T> protocol, StreamCodec<ByteBuf, Packet<? super T>> codec) implements ProtocolInfo<T> {

        /**
         * @return the phase of the connection
         */
        @Override
        public ConnectionProtocol id() {
            return this.protocol.id();
        }

        /**
         * @return the direction of the packets
         */
        @Override
        public PacketFlow flow() {
            return this.protocol.flow();
        }

        /**
         * @return how the protocol bundles packets, or {@code null} if it does not
         */
        @Override
        public @Nullable BundlerInfo bundlerInfo() {
            return this.protocol.bundlerInfo();
        }
    }

    /**
     * Holds if a refused click of a connection waits for the server thread.
     */
    private static final class PendingClick {

        private final AtomicBoolean flag = new AtomicBoolean();
    }
}
