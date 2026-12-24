package de.waterdu.atlantis.network.internal.decode;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.Encoder;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.StorageDataSource;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Tests the time limit of vanilla's packets with item stacks. The clock of the tests goes on by one millisecond at each
 * look, so a decode ends after a number of steps, on each machine. The mixins do not run here, so the tests give the codecs of
 * vanilla to {@link ItemPackets#decode}. {@code ItemPacketsGameTest} tests the packets in the pipeline of a player.
 */
@MinecraftBootstrapped
class ItemPacketsTest {

    private static final Duration LIMIT = Duration.ofSeconds(60);

    private static final int BOMB_DEPTH = 40;

    private static final long LOOKUP_NANOS = TimeUnit.MILLISECONDS.toNanos(10);

    private static final RegistryAccess REGISTRIES = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);

    private final AtomicLong clock = new AtomicLong();

    private final WorkRate rate = WorkRate.forItemPackets(() -> this.clock.getAndAdd(TimeUnit.MILLISECONDS.toNanos(1)), () -> TimeUnit.MILLISECONDS.toNanos(100));

    /**
     * Checks that a click with nested separators in a changed slot or on the cursor ends after the time of one packet, for
     * which vanilla would take 2<sup>40</sup> steps, and that the problem is the packet and not the packets before it.
     */
    @Test
    void aHostileClickEnds() {
        var bomb = with(Items.STONE, DataComponents.CUSTOM_NAME, separators(BOMB_DEPTH));
        var box = with(Items.SHULKER_BOX, DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(bomb)));

        this.assertEnds(click(bomb, ItemStack.EMPTY), ServerboundContainerClickPacket.STREAM_CODEC);
        this.assertEnds(click(ItemStack.EMPTY, box), ServerboundContainerClickPacket.STREAM_CODEC);
    }

    /**
     * Checks that a creative slot packet with nested separators ends after the time of one packet.
     */
    @Test
    void aHostileCreativeSlotEnds() {
        var bomb = with(Items.STONE, DataComponents.CUSTOM_NAME, separators(BOMB_DEPTH));

        this.assertEnds(new ServerboundSetCreativeModeSlotPacket(1, bomb), ServerboundSetCreativeModeSlotPacket.STREAM_CODEC);
    }

    /**
     * Checks that honest packets decode as vanilla decodes them.
     */
    @Test
    void honestPacketsStayTheSame() {
        var sword = with(Items.DIAMOND_SWORD, DataComponents.LORE, new ItemLore(Collections.nCopies(20, Component.literal("line").withStyle(style -> style.withBold(true)))));
        sword.set(DataComponents.CUSTOM_NAME, Component.translatable("chat.type.text", Component.literal("a"), 5));
        var box = with(Items.SHULKER_BOX, DataComponents.CONTAINER, ItemContainerContents.fromItems(Collections.nCopies(27, sword)));

        var bytes = encode(click(box, sword), ServerboundContainerClickPacket.STREAM_CODEC);
        var vanilla = ServerboundContainerClickPacket.STREAM_CODEC.decode(new RegistryFriendlyByteBuf(bytes.duplicate(), REGISTRIES));
        var click = this.decode(bytes, ServerboundContainerClickPacket.STREAM_CODEC);
        assertThat(bytes.isReadable()).isFalse();
        assertThat(click.getContainerId()).isEqualTo(3);
        assertThat(click.getStateId()).isEqualTo(4);
        assertThat(click.getSlotNum()).isEqualTo(5);
        assertThat(click.getButtonNum()).isEqualTo(1);
        assertThat(click.getClickType()).isEqualTo(ClickType.PICKUP);
        assertThat(ItemStack.matches(click.getChangedSlots().get(5), vanilla.getChangedSlots().get(5))).isTrue();
        assertThat(ItemStack.matches(click.getCarriedItem(), vanilla.getCarriedItem())).isTrue();

        var slot = this.decode(encode(new ServerboundSetCreativeModeSlotPacket(7, box), ServerboundSetCreativeModeSlotPacket.STREAM_CODEC), ServerboundSetCreativeModeSlotPacket.STREAM_CODEC);
        assertThat(slot.slotNum()).isEqualTo((short) 7);
        assertThat(ItemStack.matches(slot.itemStack(), vanilla.getChangedSlots().get(5))).isTrue();
    }

    /**
     * Checks that a packet can have more long numbers than a message, because a packet above the limit disconnects the player,
     * and that it cannot have more than fit into its time.
     */
    @Test
    void aLongCallMustFitIntoTheTimeOfThePacket() {
        var codec = ServerboundContainerClickPacket.STREAM_CODEC;
        var some = "{" + " 1000".repeat(DecodeWork.MAX_LONG_NUMBERS + 1);
        var many = "{" + " 1000".repeat(DecodeWork.MAX_LONG_NUMBERS * 34);

        this.decode(encode(click(with(Items.STONE, DataComponents.CUSTOM_NAME, Component.literal(some)), ItemStack.EMPTY), codec), codec);

        var refused = encode(click(with(Items.STONE, DataComponents.CUSTOM_NAME, Component.literal(many)), ItemStack.EMPTY), codec);
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> this.decode(refused, codec))
            .withMessageContaining("packet")
            .satisfies(problem -> assertThat(problem.isBeforeStart()).isFalse());
    }

    /**
     * Checks that the longest call for the text of errors and for block tags fits into the time that is left, and that a
     * larger time allows a longer call.
     */
    @Test
    void theTimeLeftLimitsTheLongCalls() {
        var now = new AtomicLong();
        var work = new DecodeWork(now::get, 0, TimeUnit.MILLISECONDS.toNanos(500), DecodeKind.ITEM_PACKET, LOOKUP_NANOS);

        work.tag(40_000_000);
        now.set(TimeUnit.MILLISECONDS.toNanos(200));
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> work.tag(1_000_000)).withMessageContaining("block tags")
            .satisfies(problem -> assertThat(problem.advice()).contains("raise network_item_packet_millis_per_second"));

        var elements = elements(500L);
        assertThat(elements).isBetween(8_000, 10_000);
        assertThat(elements(1_000L)).isGreaterThan(elements);
    }

    /**
     * Checks that the bytes of NBT that no other step shows make the decode look at the clock.
     */
    @Test
    void bytesCountAsSteps() {
        var looks = new AtomicLong();
        var work = new DecodeWork(looks::getAndIncrement, 0, Long.MAX_VALUE, DecodeKind.ITEM_PACKET, LOOKUP_NANOS);

        work.stepBytes(256);
        assertThat(looks).hasValue(1L);
        work.stepBytes(200_000);
        assertThat(looks).hasValue(2L);
    }

    /**
     * Checks that a packet can hold at most 50 player heads without a complete profile, a message 30, which is more than a full
     * box, and that the advice does not tell the owner to raise the setting.
     */
    @Test
    void onePacketHoldsAFullBoxOfLookups() {
        assertThat(this.lookups(this.rate, DecodeKind.ITEM_PACKET, 1L)).isEqualTo(50);
        assertThat(this.lookups(messages(30L, 300L), DecodeKind.MESSAGE, 1L)).isEqualTo(30);
        assertThat(this.lookups(messages(30L, 300L), DecodeKind.PACKET_IN_PARTS, 1L)).isEqualTo(30);
        assertThat(DecodeKind.ITEM_PACKET.tooManyEffects().advice()).contains("does not change this limit");
    }

    /**
     * Checks that a higher setting buys no more lookups: about 200 at once and 10 each second, for packets and messages.
     */
    @Test
    void aHigherSettingBuysNoMoreLookups() {
        for (var share : new long[] {20L, 100L, 1_000L}) {
            this.assertLookups(WorkRate.forItemPackets(() -> 0L, () -> TimeUnit.MILLISECONDS.toNanos(share)), DecodeKind.ITEM_PACKET);
        }

        this.assertLookups(messages(30L, 300L), DecodeKind.MESSAGE);
        this.assertLookups(messages(500L, 10_000L), DecodeKind.MESSAGE);
        this.assertLookups(messages(30L, 10_000L), DecodeKind.MESSAGE);
    }

    /**
     * Uses up the time of a player with lookups for a minute, and checks their number.
     *
     * @param rate the time limit of the player
     * @param kind what the decodes read
     */
    private void assertLookups(WorkRate rate, DecodeKind kind) {
        var atOnce = 0;
        for (var i = 0; i < 100; i++) {
            atOnce += this.lookups(rate, kind, 1L);
        }

        var later = 0;
        for (var second = 1L; second <= 60L; second++) {
            later += this.lookups(rate, kind, 1L + TimeUnit.SECONDS.toNanos(second));
        }

        assertThat(atOnce).isBetween(60, 250);
        assertThat(later).isLessThanOrEqualTo(650);
    }

    /**
     * Starts lookups in one decode until it ends.
     *
     * @param rate the time limit of the player
     * @param kind what the decode reads
     * @param nowNanos the time in nanoseconds
     * @return the number of lookups that started
     */
    private int lookups(WorkRate rate, DecodeKind kind, long nowNanos) {
        var count = new AtomicInteger();
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> rate.run(kind, 0, nowNanos, work -> work.readStacks(() -> {
            while (true) {
                DecodeWork.beforeProfileLookup();
                count.incrementAndGet();
            }
        })));
        return count.get();
    }

    /**
     * Makes the limit of the messages of a player.
     *
     * @param share the time for each second, in milliseconds
     * @param burst the time at once, in milliseconds
     * @return the limit
     */
    private static WorkRate messages(long share, long burst) {
        return new WorkRate(() -> 0L, () -> TimeUnit.MILLISECONDS.toNanos(burst), () -> TimeUnit.MILLISECONDS.toNanos(share), () -> TimeUnit.MILLISECONDS.toNanos(50L));
    }

    /**
     * Checks that the count of long numbers in one string does not hide those of the next string.
     */
    @Test
    void eachStringIsCheckedAgain() {
        var now = new AtomicLong();
        var work = new DecodeWork(now::get, 0, TimeUnit.MILLISECONDS.toNanos(500), DecodeKind.ITEM_PACKET, LOOKUP_NANOS);

        work.stepParse("{" + " 1000".repeat(9_000));
        now.set(TimeUnit.MILLISECONDS.toNanos(400));

        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> work.stepParse("{" + " 1000".repeat(3_000))).withMessageContaining("long numbers");
    }

    /**
     * Checks that a packet in parts has the limits of a message, and names their settings.
     */
    @Test
    void aPacketInPartsHasTheLimitsOfAMessage() {
        var work = new DecodeWork(() -> 0L, 0, 1L, DecodeKind.PACKET_IN_PARTS, LOOKUP_NANOS);

        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> work.tag((int) DecodeWork.MAX_TAG_BLOCKS + 1)).withMessageContaining("The packet");
        assertThat(DecodeKind.PACKET_IN_PARTS.tooLong().advice()).contains("network_decode_message_millis");
        assertThat(DecodeKind.PACKET_IN_PARTS.noTimeLeft(1).advice()).contains("network_decode_burst_millis");
    }

    /**
     * Counts how many short elements a list of a packet can have.
     *
     * @param millis the longest time of the packet
     * @return the number of elements
     */
    private static int elements(long millis) {
        var work = new DecodeWork(() -> 0L, 0, TimeUnit.MILLISECONDS.toNanos(millis), DecodeKind.ITEM_PACKET, LOOKUP_NANOS);
        var count = 0;
        try {
            while (true) {
                work.element(count, 0L);
                count++;
            }
        } catch (OverworkException e) {
            assertThat(e).hasMessageContaining("too many elements");
            return count;
        }
    }

    /**
     * Checks that a packet does not start when the player has too little time left, that this reads nothing and names the
     * setting, and that a packet goes again after the wait.
     */
    @Test
    void withoutTimeLeftNothingIsReadUntilTheTimeIsBack() {
        var codec = ServerboundContainerClickPacket.STREAM_CODEC;
        this.rate.run(0, 1L, work -> {
            this.clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(1_600));
            return null;
        });

        var buffer = encode(click(new ItemStack(Items.STONE), ItemStack.EMPTY), codec);
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> this.decode(buffer, codec)).satisfies(problem -> {
            assertThat(problem.isBeforeStart()).isTrue();
            assertThat(problem.advice()).contains("network_item_packet_millis_per_second");
        });
        assertThat(buffer.readerIndex()).isZero();

        var click = ItemPackets.decode(DecodeKind.ITEM_PACKET, buffer, codec, this.rate, 1L + TimeUnit.SECONDS.toNanos(2));
        assertThat(click.getChangedSlots().get(5).is(Items.STONE)).isTrue();
    }

    /**
     * Checks that the check of a stack in a packet encodes without the cache that all threads share, and that other ops use
     * the cache.
     */
    @Test
    void packetsDoNotUseTheSharedCache() {
        var bypass = new EncoderCacheBypass<>(marked("codec"), marked("cached"));
        var packet = opsOf(new DecodeWork(() -> 0L, 0, 1L, DecodeKind.ITEM_PACKET, LOOKUP_NANOS));

        assertThat(bypass.encodeStart(packet, "a").getOrThrow().getAsString()).isEqualTo("codec");
        assertThat(bypass.encodeStart(opsOf(DecodeWork.unlimited(0)), "a").getOrThrow().getAsString()).isEqualTo("cached");
        assertThat(bypass.encodeStart(NbtOps.INSTANCE, "a").getOrThrow().getAsString()).isEqualTo("cached");
    }

    /**
     * @param work the time of a decode
     * @return ops of the decode
     */
    private static DynamicOps<Tag> opsOf(DecodeWork work) {
        return UntrustedOps.limit(new RegistryFriendlyByteBuf(Unpooled.buffer(), REGISTRIES), work).registryAccess().createSerializationContext(NbtOps.INSTANCE);
    }

    /**
     * Makes a codec that encodes each value to one text.
     *
     * @param mark the text
     * @return the codec
     */
    private static Codec<String> marked(String mark) {
        return Codec.of(new Encoder<>() {

            /**
             * Gives the text.
             *
             * @param input the value
             * @param ops the ops
             * @param prefix the value to add to
             * @param <T> the type of the encoded value
             * @return the text
             */
            @Override
            public <T> DataResult<T> encode(String input, DynamicOps<T> ops, T prefix) {
                return DataResult.success(ops.createString(mark));
            }
        }, Decoder.error("no decode"));
    }

    /**
     * Checks that a packet ends after the time of one packet, with one look at the clock for each millisecond.
     *
     * @param packet the packet
     * @param codec the codec of the packet
     * @param <P> the type of the packet
     */
    private <P> void assertEnds(P packet, StreamCodec<RegistryFriendlyByteBuf, P> codec) {
        var buffer = encode(packet, codec);
        var before = this.clock.get();

        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> assertTimeoutPreemptively(LIMIT, () -> this.decode(buffer, codec)))
            .withMessageContaining("too long")
            .satisfies(problem -> assertThat(problem.isBeforeStart()).isFalse());
        assertThat(TimeUnit.NANOSECONDS.toMillis(this.clock.get() - before)).isBetween(500L, 510L);
    }

    /**
     * Decodes a packet of the player.
     *
     * @param buffer the bytes
     * @param codec the codec of the packet
     * @param <P> the type of the packet
     * @return the packet
     */
    private <P> P decode(RegistryFriendlyByteBuf buffer, StreamCodec<RegistryFriendlyByteBuf, P> codec) {
        return ItemPackets.decode(DecodeKind.ITEM_PACKET, buffer, codec, this.rate, 1L);
    }

    /**
     * Encodes a packet.
     *
     * @param packet the packet
     * @param codec the codec of the packet
     * @param <P> the type of the packet
     * @return the bytes
     */
    private static <P> RegistryFriendlyByteBuf encode(P packet, StreamCodec<RegistryFriendlyByteBuf, P> codec) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), REGISTRIES);
        codec.encode(buffer, packet);
        return buffer;
    }

    /**
     * Makes a click that changes one slot.
     *
     * @param changed the stack in the slot after the click
     * @param carried the stack on the cursor after the click
     * @return the packet
     */
    private static ServerboundContainerClickPacket click(ItemStack changed, ItemStack carried) {
        var slots = new Int2ObjectOpenHashMap<ItemStack>();
        slots.put(5, changed);
        return new ServerboundContainerClickPacket(3, 4, 5, 1, ClickType.PICKUP, carried, slots);
    }

    /**
     * Makes a stack with one component.
     *
     * @param item the item
     * @param type the component type
     * @param value the component
     * @param <T> the type of the component
     * @return the stack
     */
    private static <T> ItemStack with(Item item, DataComponentType<T> type, T value) {
        var stack = new ItemStack(item);
        stack.set(type, value);
        return stack;
    }

    /**
     * Makes NBT contents whose separators nest.
     *
     * @param depth the number of nested separators
     * @return the outermost text
     */
    private static MutableComponent separators(int depth) {
        MutableComponent text = Component.literal("x");
        for (var i = 0; i < depth; i++) {
            text = Component.nbt("a", false, Optional.of(text), new StorageDataSource(ResourceLocation.withDefaultNamespace("a")));
        }

        return text;
    }
}
