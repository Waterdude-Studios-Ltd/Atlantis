package de.waterdu.atlantis.network.internal;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.trident.TineContext;
import de.waterdu.atlantis.trident.TineOwnership;
import de.waterdu.atlantis.util.text.Text;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.NbtContents;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.SelectorContents;
import net.minecraft.network.chat.contents.StorageDataSource;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.Enchantments;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link RecordCodec}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class RecordCodecTest {

    private static RegistryAccess registries;

    /**
     * Builds the registries of the buffers: the built-in registries, and the vanilla enchantments, which are not
     * built in.
     */
    @BeforeAll
    static void buildRegistries() {
        var lookup = VanillaRegistries.createLookup();
        var enchantments = new MappedRegistry<>(Registries.ENCHANTMENT, Lifecycle.stable());
        lookup.lookupOrThrow(Registries.ENCHANTMENT).listElements()
            .forEach(holder -> enchantments.register(holder.key(), holder.value(), RegistrationInfo.BUILT_IN));
        enchantments.freeze();

        var all = new ArrayList<Registry<?>>();
        RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY).registries().forEach(entry -> all.add(entry.value()));
        all.add(enchantments);
        registries = new RegistryAccess.ImmutableRegistryAccess(all).freeze();
    }

    /**
     * Checks that a record of each supported type comes back equal, with the values at their limits.
     */
    @Test
    void roundTripsEveryType() {
        var values = List.<Record>of(
            new Booleans(false, true, Boolean.TRUE),
            new Bytes(Byte.MIN_VALUE, Byte.MAX_VALUE, (byte) -1),
            new Shorts(Short.MIN_VALUE, Short.MAX_VALUE, (short) -1),
            new Ints(Integer.MIN_VALUE, Integer.MAX_VALUE, 0, -1),
            new Longs(Long.MIN_VALUE, Long.MAX_VALUE, -1L),
            new Floats(-Float.MAX_VALUE, Float.MAX_VALUE, -0.0F, Float.NaN, Float.MIN_VALUE),
            new Doubles(-Double.MAX_VALUE, Double.MAX_VALUE, -0.0, Double.NaN, Double.NEGATIVE_INFINITY),
            new Strings("", "Grüße, 世界 🌊", "x".repeat(100_000)),
            new Enums(Reason.LOW, Reason.HIGH),
            new Uuids(new UUID(Long.MIN_VALUE, Long.MIN_VALUE), new UUID(Long.MAX_VALUE, -1L)),
            new Locations(ResourceLocation.withDefaultNamespace("stone"), ResourceLocation.fromNamespaceAndPath("skills", "a/b.c-d_e")),
            new Positions(new BlockPos(-33_554_432, -2048, -33_554_432), new BlockPos(33_554_431, 2047, 33_554_431))
        );

        for (var value : values) {
            assertThat(roundTrip(value)).isEqualTo(value);
            assertThat(roundTrip(value, PacketFlow.SERVERBOUND)).isEqualTo(value);
        }
    }

    /**
     * Checks that nested records, optionals and collections come back equal, and that sets and maps keep their order.
     */
    @Test
    void roundTripsNestedRecordsAndCollections() {
        var set = new LinkedHashSet<>(List.of("c", "a", "b"));
        var map = new LinkedHashMap<String, List<Integer>>();
        map.put("z", List.of(3, 2, 1));
        map.put("a", List.of());
        var reasons = new LinkedHashMap<Reason, Optional<UUID>>();
        reasons.put(Reason.HIGH, Optional.of(new UUID(1, 2)));
        reasons.put(Reason.LOW, Optional.empty());
        var outer = new Outer(new Inner(1, "one"), Optional.of(new Inner(2, "two")), Optional.empty(),
            List.of(new Inner(3, "three"), new Inner(4, "four")), set, map, List.of(List.of("a"), List.of()), reasons);
        var tree = new Node(1, List.of(new Node(2, List.of()), new Node(3, List.of(new Node(4, List.of())))));

        var decoded = roundTrip(outer);

        assertThat(decoded).isEqualTo(outer);
        assertThat(new ArrayList<>(decoded.set())).containsExactly("c", "a", "b");
        assertThat(new ArrayList<>(decoded.map().keySet())).containsExactly("z", "a");
        assertThat(new ArrayList<>(decoded.reasons().keySet())).containsExactly(Reason.HIGH, Reason.LOW);
        assertThat(roundTrip(tree)).isEqualTo(tree);
        assertThat(roundTrip(outer, PacketFlow.SERVERBOUND)).isEqualTo(outer);
    }

    /**
     * Checks that an item stack with a name, lore and an enchantment comes back with the same components.
     */
    @Test
    void roundTripsAnItemStackWithComponents() {
        var stack = new ItemStack(Items.DIAMOND_SWORD, 3);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("Blade").withStyle(ChatFormatting.RED));
        stack.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("Sharp"))));
        stack.enchant(registries.registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.SHARPNESS), 5);

        var decoded = roundTrip(new Stacks(stack, Optional.of(stack.copy())));

        assertThat(ItemStack.matches(decoded.stack(), stack)).isTrue();
        assertThat(decoded.maybe()).hasValueSatisfying(other -> assertThat(ItemStack.matches(other, stack)).isTrue());
        assertThat(decoded.stack().getEnchantments().getLevel(registries.registryOrThrow(Registries.ENCHANTMENT)
            .getHolderOrThrow(Enchantments.SHARPNESS))).isEqualTo(5);
    }

    /**
     * Checks that a text travels as its compiled component, and that the decoded text compiles to an equal component.
     */
    @Test
    void roundTripsText() {
        var colored = Text.of("<red>Hello <bold>world</bold></red> &aagain");
        var translatable = Text.of("item.minecraft.diamond").translatable();

        var decoded = roundTrip(new Texts(colored, translatable));

        assertThat(decoded.title().compile()).isEqualTo(colored.compile());
        assertThat(decoded.title().compile(false)).isEqualTo(colored.compile(false));
        assertThat(decoded.title().get()).isEqualTo(colored.compile().getString());
        assertThat(decoded.subtitle().compile()).isEqualTo(translatable.compile());
        assertThat(roundTrip(decoded).title().compile()).isEqualTo(colored.compile());
    }

    /**
     * Checks that a serverbound text loses its click events, hover events and insertions, also in siblings and in the
     * arguments of a translatable text, and keeps its other style. A clientbound text keeps all of them.
     */
    @Test
    void serverboundTextLosesItsEvents() {
        var click = new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/op someone");
        var hover = new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("hover"));
        var argument = Component.literal("argument").withStyle(style -> style.withClickEvent(click).withColor(ChatFormatting.BLUE));
        var component = Component.literal("Hello")
            .withStyle(style -> style.withColor(ChatFormatting.RED).withBold(true).withClickEvent(click).withHoverEvent(hover).withInsertion("insert"))
            .append(Component.literal(" sibling").withStyle(style -> style.withClickEvent(click).withItalic(true)))
            .append(Component.translatable("chat.type.text", argument));
        var value = new Texts(Text.Compiled.of(component), Text.Compiled.of(Component.literal("plain")));

        var serverbound = roundTrip(value, PacketFlow.SERVERBOUND).title().compile();
        var clientbound = roundTrip(value, PacketFlow.CLIENTBOUND).title().compile();

        assertThat(clientbound).isEqualTo(component);
        assertThat(serverbound.getString()).isEqualTo(component.getString());
        assertThat(serverbound.getStyle().getColor()).isEqualTo(TextColor.fromLegacyFormat(ChatFormatting.RED));
        assertThat(serverbound.getStyle().isBold()).isTrue();
        assertThat(serverbound.getSiblings().getFirst().getStyle().isItalic()).isTrue();
        var arguments = ((TranslatableContents) serverbound.getSiblings().get(1).getContents()).getArgs();
        assertThat(((Component) arguments[0]).getStyle().getColor()).isEqualTo(TextColor.fromLegacyFormat(ChatFormatting.BLUE));
        assertThat(eventsOf(serverbound)).isEmpty();
        assertThat(eventsOf(clientbound)).isNotEmpty();
    }

    /**
     * Checks that serverbound selector, score and NBT contents become literal text with the text that a client shows
     * for them without resolving them, without their separators and events, and that clientbound text keeps them.
     */
    @Test
    void serverboundTextFlattensResolvableContents() {
        var click = new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/op someone");
        var separator = Component.literal(", ").withStyle(style -> style.withClickEvent(click));
        var selector = Component.selector("@a", Optional.of(separator))
            .withStyle(style -> style.withColor(ChatFormatting.RED).withClickEvent(click));
        var nbt = Component.nbt("text", true, Optional.of(separator), new StorageDataSource(ResourceLocation.fromNamespaceAndPath("skills", "data")))
            .withStyle(style -> style.withColor(ChatFormatting.GREEN).withInsertion("insert"));
        var score = Component.score("@s", "kills").withStyle(style -> style.withBold(true).withClickEvent(click));
        var expected = List.of("@a", "", "");
        var components = List.of(selector, nbt, score);

        for (var i = 0; i < components.size(); i++) {
            var component = components.get(i);
            var value = new Texts(Text.Compiled.of(component), Text.Compiled.of(Component.literal("plain").append(component)));

            var serverbound = roundTrip(value, PacketFlow.SERVERBOUND);
            var clientbound = roundTrip(value, PacketFlow.CLIENTBOUND);

            var title = serverbound.title().compile(false);
            assertThat(title.getContents()).isInstanceOf(PlainTextContents.class);
            assertThat(title.getString()).isEqualTo(expected.get(i));
            assertThat(title.getStyle().getColor()).isEqualTo(component.getStyle().getColor());
            assertThat(title.getStyle().isBold()).isEqualTo(component.getStyle().isBold());
            assertThat(eventsOf(title)).isEmpty();
            var sibling = serverbound.subtitle().compile().getSiblings().getFirst();
            assertThat(sibling.getContents()).isInstanceOf(PlainTextContents.class);
            assertThat(eventsOf(serverbound.subtitle().compile())).isEmpty();
            assertThat(clientbound.title().compile(false)).isEqualTo(component);
            assertThat(eventsOf(clientbound.title().compile(false))).isNotEmpty();
        }
    }

    /**
     * Checks that a serverbound item stack is validated, so that a count above the maximum stack size is refused, and
     * that a clientbound stack is not.
     */
    @Test
    void serverboundItemStackIsValidated() {
        var value = new Stacks(new ItemStack(Items.DIAMOND_SWORD, 5), Optional.empty());

        assertThat(roundTrip(value, PacketFlow.CLIENTBOUND).stack().getCount()).isEqualTo(5);
        assertThatThrownBy(() -> roundTrip(value, PacketFlow.SERVERBOUND)).isInstanceOf(DecoderException.class);
        assertThat(roundTrip(new Stacks(new ItemStack(Items.DIAMOND_SWORD), Optional.empty()), PacketFlow.SERVERBOUND)
            .stack().getCount()).isEqualTo(1);
    }

    /**
     * Checks that a set element or map key of a type without a safe hash is refused, with a message that names the
     * record, the component and the allowed types.
     */
    @Test
    void refusesUnsafeSetElementsAndMapKeys() {
        for (var type : List.of(PositionSet.class, RecordKeys.class, StackSet.class, TextKeys.class)) {
            assertThatThrownBy(() -> RecordCodec.requireSupported(type))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(type.getName())
                .hasMessageContaining("keys")
                .hasMessageContaining("ResourceLocation");
        }

        var safe = new SafeKeys(Set.of(ResourceLocation.withDefaultNamespace("stone")), Map.of(new UUID(1, 1), 1),
            Set.of(Reason.LOW), Map.of(5L, true), Set.of(false), Map.of(1.5, "x"));
        assertThat(roundTrip(safe, PacketFlow.SERVERBOUND)).isEqualTo(safe);
    }

    /**
     * Checks that one budget of elements covers the whole decode, so that nested collections of records without
     * components cannot make millions of objects from a small frame.
     */
    @Test
    void nestedEmptyCollectionsHitTheElementBudget() {
        var buffer = buffer();
        VarInt.write(buffer, 10_000);
        for (var i = 0; i < 10_000; i++) {
            VarInt.write(buffer, 65_536);
        }

        assertThatThrownBy(() -> RecordCodec.of(NestedEmpties.class).decode(buffer, PacketFlow.SERVERBOUND))
            .isInstanceOf(DecoderException.class)
            .hasMessageContaining("budget");
    }

    /**
     * Checks that the element budget lets a large message of one-byte elements through.
     */
    @Test
    void elementBudgetAllowsLargeMessages() {
        var flags = new ArrayList<Boolean>();
        for (var i = 0; i < 2_000_000; i++) {
            flags.add(i % 3 == 0);
        }

        var value = new Flags(flags);
        assertThat(roundTrip(value)).isEqualTo(value);
    }

    /**
     * Checks that an empty optional and an empty stack come back empty.
     */
    @Test
    void emptyOptionalAndEmptyStack() {
        var decoded = roundTrip(new Stacks(ItemStack.EMPTY, Optional.empty()));

        assertThat(decoded.stack().isEmpty()).isTrue();
        assertThat(decoded.maybe()).isEmpty();
    }

    /**
     * Checks that a {@code null} component, element or map value is refused with a message that names
     * {@link Optional}.
     */
    @Test
    void refusesNull() {
        assertThatThrownBy(() -> encode(new Ints(0, 0, 0, null)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Optional")
            .hasMessageContaining("boxed")
            .hasMessageContaining(Ints.class.getName());
        assertThatThrownBy(() -> encode(new Strings(null, "", "")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Optional");

        var names = new ArrayList<String>();
        names.add(null);
        assertThatThrownBy(() -> encode(new Outer(new Inner(1, "one"), Optional.empty(), Optional.empty(), List.of(),
            Set.of(), Map.of(), List.of(names), Map.of())))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Optional")
            .hasMessageContaining("nested");
    }

    /**
     * Checks that a record with an unsupported component type is refused with a message that names the record, the
     * component and the type.
     */
    @Test
    void refusesAnUnsupportedType() {
        assertThatThrownBy(() -> RecordCodec.of(WithObject.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(WithObject.class.getName())
            .hasMessageContaining("value")
            .hasMessageContaining("java.lang.Object");
        assertThatThrownBy(() -> RecordCodec.of(WithInstant.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(WithInstant.class.getName())
            .hasMessageContaining("when")
            .hasMessageContaining("java.time.Instant");
        assertThatThrownBy(() -> RecordCodec.of(WithNestedInstant.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(WithInstant.class.getName())
            .hasMessageContaining("when");
        assertThatThrownBy(() -> RecordCodec.requireSupported(WithRawList.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("names");
        assertThatThrownBy(() -> RecordCodec.ofValue(Object.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("java.lang.Object");
    }

    /**
     * Checks that each prefix of an encoded record fails to decode.
     */
    @Test
    void decodeOfTruncatedBytesThrows() {
        var codec = RecordCodec.of(Outer.class);
        var buffer = buffer();
        codec.encode(buffer, new Outer(new Inner(1, "one"), Optional.of(new Inner(2, "two")), Optional.empty(),
            List.of(new Inner(3, "three")), Set.of("a"), Map.of("k", List.of(1)), List.of(List.of("x")),
            Map.of(Reason.LOW, Optional.of(new UUID(3, 4)))));
        var bytes = new byte[buffer.readableBytes()];
        buffer.readBytes(bytes);

        for (var length = 0; length < bytes.length; length++) {
            var truncated = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes, 0, length), registries);

            assertThatThrownBy(() -> codec.decode(truncated, PacketFlow.SERVERBOUND)).isInstanceOf(DecoderException.class);
        }
    }

    /**
     * Checks that an enum ordinal out of range is refused.
     */
    @Test
    void refusesAnUnknownEnumOrdinal() {
        var buffer = buffer();
        VarInt.write(buffer, 0);
        VarInt.write(buffer, 2);

        assertThatThrownBy(() -> RecordCodec.of(Enums.class).decode(buffer, PacketFlow.CLIENTBOUND)).isInstanceOf(DecoderException.class);
    }

    /**
     * Checks that a collection length that the bytes cannot hold, or a negative one, is refused before anything is
     * read.
     */
    @Test
    void refusesAnImpossibleCollectionLength() {
        var huge = buffer();
        VarInt.write(huge, Integer.MAX_VALUE);
        var negative = buffer();
        VarInt.write(negative, -1);
        var empties = buffer();
        VarInt.write(empties, Integer.MAX_VALUE);

        assertThatThrownBy(() -> RecordCodec.of(Node.class).decode(withInt(huge), PacketFlow.SERVERBOUND)).isInstanceOf(DecoderException.class);
        assertThatThrownBy(() -> RecordCodec.of(Node.class).decode(withInt(negative), PacketFlow.SERVERBOUND)).isInstanceOf(DecoderException.class);
        assertThatThrownBy(() -> RecordCodec.of(ManyEmpties.class).decode(empties, PacketFlow.SERVERBOUND)).isInstanceOf(DecoderException.class);
    }

    /**
     * Checks that {@link RecordCodec#ofValue(java.lang.reflect.Type)} encodes a single value, such as a reply.
     */
    @Test
    void ofValueRoundTripsASingleValue() {
        var integer = RecordCodec.ofValue(Integer.class);
        var buffer = buffer();
        integer.encode(buffer, 42);
        assertThat(integer.decode(buffer, PacketFlow.CLIENTBOUND)).isEqualTo(42);

        var listType = Outer.class.getRecordComponents()[3].getGenericType();
        @SuppressWarnings("unchecked")
        var list = (RecordCodec<Object>) RecordCodec.ofValue(listType);
        var other = buffer();
        list.encode(other, List.of(new Inner(5, "five")));
        assertThat(list.decode(other, PacketFlow.CLIENTBOUND)).isEqualTo(List.of(new Inner(5, "five")));
    }

    /**
     * Checks that the codec of a record class is built once, and that the teardown of the Tine that owns the class
     * drops it from the cache.
     */
    @Test
    void codecIsCachedUntilTheOwnerTearsDown() {
        assertThat(RecordCodec.of(Inner.class)).isSameAs(RecordCodec.of(Inner.class));

        TineOwnership.register("codec_tine", List.of(Owned.class.getName()));
        var owned = RecordCodec.of(Owned.class);
        assertThat(RecordCodec.of(Owned.class)).isSameAs(owned);

        TineContext.of("codec_tine").teardown();

        assertThat(RecordCodec.of(Owned.class)).isNotSameAs(owned);
    }

    /**
     * Encodes the record and decodes it again as a clientbound frame.
     *
     * @param value the record to encode
     * @param <T> the record type
     * @return the decoded record
     */
    private static <T extends Record> T roundTrip(T value) {
        return roundTrip(value, PacketFlow.CLIENTBOUND);
    }

    /**
     * Encodes the record and decodes it again as a frame of the direction.
     *
     * @param value the record to encode
     * @param flow the direction of the frame
     * @param <T> the record type
     * @return the decoded record
     */
    @SuppressWarnings("unchecked")
    private static <T extends Record> T roundTrip(T value, PacketFlow flow) {
        var codec = RecordCodec.of((Class<T>) value.getClass());
        var buffer = buffer();
        codec.encode(buffer, value);
        var decoded = codec.decode(buffer, flow);

        assertThat(buffer.readableBytes()).isZero();
        return decoded;
    }

    /**
     * Collects the click events, hover events and insertions of a component, its siblings, the component arguments
     * of its translatable contents and the separators of its selector and NBT contents.
     *
     * @param component the component to search
     * @return the events and insertions that were found
     */
    private static List<Object> eventsOf(Component component) {
        var found = new ArrayList<Object>();
        var style = component.getStyle();
        Stream.of(style.getClickEvent(), style.getHoverEvent(), style.getInsertion()).filter(Objects::nonNull).forEach(found::add);
        if (component.getContents() instanceof TranslatableContents translatable) {
            for (var argument : translatable.getArgs()) {
                if (argument instanceof Component nested) {
                    found.addAll(eventsOf(nested));
                }
            }
        }

        if (component.getContents() instanceof SelectorContents selector) {
            selector.getSeparator().ifPresent(separator -> found.addAll(eventsOf(separator)));
        }

        if (component.getContents() instanceof NbtContents nbt) {
            nbt.getSeparator().ifPresent(separator -> found.addAll(eventsOf(separator)));
        }

        for (var sibling : component.getSiblings()) {
            found.addAll(eventsOf(sibling));
        }

        return found;
    }

    /**
     * Encodes the record into a new buffer.
     *
     * @param value the record to encode
     * @param <T> the record type
     */
    @SuppressWarnings("unchecked")
    private static <T extends Record> void encode(T value) {
        RecordCodec.of((Class<T>) value.getClass()).encode(buffer(), value);
    }

    /**
     * Puts an int before the bytes of the buffer, as the first component of {@link Node}.
     *
     * @param rest the bytes that follow
     * @return a new buffer
     */
    private static RegistryFriendlyByteBuf withInt(RegistryFriendlyByteBuf rest) {
        var buffer = buffer();
        VarInt.write(buffer, 7);
        buffer.writeBytes(rest);
        return buffer;
    }

    /**
     * @return a new, empty buffer with the test registries
     */
    private static RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
    }

    /**
     * The reasons for a change.
     */
    enum Reason {
        LOW,
        HIGH
    }

    /**
     * Holds booleans.
     *
     * @param no a false value
     * @param yes a true value
     * @param boxed a boxed value
     */
    private record Booleans(boolean no, boolean yes, Boolean boxed) {
    }

    /**
     * Holds bytes.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param boxed a boxed value
     */
    private record Bytes(byte min, byte max, Byte boxed) {
    }

    /**
     * Holds shorts.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param boxed a boxed value
     */
    private record Shorts(short min, short max, Short boxed) {
    }

    /**
     * Holds ints.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param zero zero
     * @param boxed a boxed value
     */
    private record Ints(int min, int max, int zero, Integer boxed) {
    }

    /**
     * Holds longs.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param boxed a boxed value
     */
    private record Longs(long min, long max, Long boxed) {
    }

    /**
     * Holds floats.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param negativeZero negative zero
     * @param nan not a number
     * @param boxed a boxed value
     */
    private record Floats(float min, float max, float negativeZero, float nan, Float boxed) {
    }

    /**
     * Holds doubles.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param negativeZero negative zero
     * @param nan not a number
     * @param boxed a boxed value
     */
    private record Doubles(double min, double max, double negativeZero, double nan, Double boxed) {
    }

    /**
     * Holds strings.
     *
     * @param empty an empty string
     * @param unicode a string with characters outside ASCII
     * @param longest a string longer than the vanilla limit of 32,767 characters
     */
    private record Strings(String empty, String unicode, String longest) {
    }

    /**
     * Holds enum constants.
     *
     * @param first the first constant
     * @param last the last constant
     */
    private record Enums(Reason first, Reason last) {
    }

    /**
     * Holds UUIDs.
     *
     * @param min a UUID with the lowest bits
     * @param max a UUID with the highest bits
     */
    private record Uuids(UUID min, UUID max) {
    }

    /**
     * Holds resource locations.
     *
     * @param vanilla a location in the Minecraft namespace
     * @param custom a location in another namespace
     */
    private record Locations(ResourceLocation vanilla, ResourceLocation custom) {
    }

    /**
     * Holds block positions.
     *
     * @param min the lowest position
     * @param max the highest position
     */
    private record Positions(BlockPos min, BlockPos max) {
    }

    /**
     * A nested record.
     *
     * @param number a number
     * @param name a name
     */
    record Inner(int number, String name) {
    }

    /**
     * Holds nested records, optionals and collections.
     *
     * @param inner a nested record
     * @param some an optional with a value
     * @param none an empty optional
     * @param list a list of records
     * @param set a set
     * @param map a map of lists
     * @param nested a list of lists
     * @param reasons a map with enum keys and optional values
     */
    record Outer(Inner inner, Optional<Inner> some, Optional<Inner> none, List<Inner> list, Set<String> set,
                 Map<String, List<Integer>> map, List<List<String>> nested, Map<Reason, Optional<UUID>> reasons) {
    }

    /**
     * A record that holds itself.
     *
     * @param value the value
     * @param children the child nodes
     */
    record Node(int value, List<Node> children) {
    }

    /**
     * A record without components.
     */
    record Empty() {
    }

    /**
     * Holds a list of records without components.
     *
     * @param empties the records
     */
    record ManyEmpties(List<Empty> empties) {
    }

    /**
     * Holds lists of records without components.
     *
     * @param lists the lists
     */
    record NestedEmpties(List<List<Empty>> lists) {
    }

    /**
     * Holds many booleans.
     *
     * @param flags the booleans
     */
    record Flags(List<Boolean> flags) {
    }

    /**
     * Holds a set of block positions, which have no safe hash.
     *
     * @param positions the positions
     */
    record PositionSet(Set<BlockPos> positions) {
    }

    /**
     * Holds a map with record keys, which have no safe hash.
     *
     * @param names the map
     */
    record RecordKeys(Map<Inner, String> names) {
    }

    /**
     * Holds a set of item stacks, which have identity equality.
     *
     * @param stacks the stacks
     */
    record StackSet(Optional<Set<ItemStack>> stacks) {
    }

    /**
     * Holds a map with text keys, which have no safe hash.
     *
     * @param texts the map
     */
    record TextKeys(List<Map<Text, Integer>> texts) {
    }

    /**
     * Holds sets and maps of each allowed key type.
     *
     * @param locations resource locations
     * @param uuids UUIDs
     * @param reasons enum constants
     * @param longs boxed numbers
     * @param booleans booleans
     * @param doubles doubles
     */
    record SafeKeys(Set<ResourceLocation> locations, Map<UUID, Integer> uuids, Set<Reason> reasons,
                    Map<Long, Boolean> longs, Set<Boolean> booleans, Map<Double, String> doubles) {
    }

    /**
     * Holds item stacks.
     *
     * @param stack a stack
     * @param maybe an optional stack
     */
    record Stacks(ItemStack stack, Optional<ItemStack> maybe) {
    }

    /**
     * Holds texts.
     *
     * @param title a text with colors
     * @param subtitle a translatable text
     */
    record Texts(Text title, Text subtitle) {
    }

    /**
     * Holds a component of an unsupported type.
     *
     * @param value the value
     */
    record WithObject(Object value) {
    }

    /**
     * Holds a component of an unsupported type.
     *
     * @param when the time
     */
    record WithInstant(Instant when) {
    }

    /**
     * Holds a record with a component of an unsupported type.
     *
     * @param inner the record
     */
    record WithNestedInstant(List<WithInstant> inner) {
    }

    /**
     * Holds a list without a type argument.
     *
     * @param names the list
     */
    @SuppressWarnings("rawtypes")
    record WithRawList(List names) {
    }

    /**
     * A record that a Tine owns in {@link #codecIsCachedUntilTheOwnerTearsDown()}.
     *
     * @param number a number
     */
    record Owned(int number) {
    }
}
