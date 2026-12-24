package de.waterdu.atlantis.network.internal;

import com.google.common.util.concurrent.ExecutionError;
import com.google.gson.reflect.TypeToken;
import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.network.internal.decode.UntrustedContent;
import de.waterdu.atlantis.network.internal.frame.FrameKind;
import de.waterdu.atlantis.network.internal.frame.FrameWriter;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.text.Text;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.NbtContents;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.SelectorContents;
import net.minecraft.network.chat.contents.StorageDataSource;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.network.Filterable;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.EitherHolder;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.JukeboxPlayable;
import net.minecraft.world.item.JukeboxSong;
import net.minecraft.world.item.JukeboxSongs;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.armortrim.TrimMaterial;
import net.minecraft.world.item.armortrim.TrimPattern;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.item.enchantment.Enchantments;
import org.apache.logging.log4j.Level;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Tests {@link RecordCodec}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class RecordCodecTest {

    /**
     * The stack size of the thread that decodes values too deep for it. It is far below the stack that the deep
     * values of the tests need, so the overflow is certain also on a JVM with smaller frames.
     */
    private static final int SMALL_STACK = 128 * 1024;

    private static final String FOUR_USES = "%1$s%1$s%1$s%1$s";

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
     * Checks that a stack overflow makes a bad frame also when a cache of vanilla wraps it, as the cache of encoded
     * components does, and that another error in a cache is no bad frame.
     */
    @Test
    void aWrappedStackOverflowIsABadFrame() {
        var overflow = new ExecutionError(new ExecutionError(new StackOverflowError()));
        var other = new ExecutionError(new AssertionError());

        for (var error : List.of(overflow, other)) {
            Throwing.error = error;
            try {
                var thrown = catchThrowable(() -> RecordCodec.of(Throwing.class).decode(buffer(), PacketFlow.SERVERBOUND));

                if (error == overflow) {
                    assertThat(thrown).isInstanceOf(DecoderException.class).hasMessageContaining("nests deeper than the stack allows");
                } else {
                    assertThat(thrown).isSameAs(error);
                }
            } finally {
                Throwing.error = null;
            }
        }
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
            new Positions(new BlockPos(-33_554_432, -2048, -33_554_432), new BlockPos(33_554_431, 2047, 33_554_431)),
            new Empty()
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
     * Checks that an item stack with a name, lore and an enchantment comes back with the same components, also when
     * a client sent it.
     */
    @Test
    void roundTripsAnItemStackWithComponents() {
        var stack = new ItemStack(Items.DIAMOND_SWORD, 3);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("Blade").withStyle(ChatFormatting.RED));
        stack.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("Sharp"))));
        var sharpness = registries.registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.SHARPNESS);
        stack.enchant(sharpness, 5);

        var decoded = roundTrip(new Stacks(stack, Optional.of(stack.copy())));

        assertThat(ItemStack.matches(decoded.stack(), stack)).isTrue();
        assertThat(decoded.maybe()).hasValueSatisfying(other -> assertThat(ItemStack.matches(other, stack)).isTrue());
        assertThat(decoded.stack().getEnchantments().getLevel(sharpness)).isEqualTo(5);
        var single = stack.copyWithCount(1);
        assertThat(ItemStack.matches(roundTrip(new Stacks(single, Optional.empty()), PacketFlow.SERVERBOUND).stack(), single)).isTrue();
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
        var single = roundTrip(new Stacks(new ItemStack(Items.DIAMOND_SWORD), Optional.empty()), PacketFlow.SERVERBOUND);
        assertThat(single.stack().getCount()).isEqualTo(1);
    }

    /**
     * Checks that a serverbound text of nested translatables that each use their argument four times is refused at
     * once, because it expands to 4<sup>15</sup> visits, also when the innermost text gives no parts, and that a
     * deeper bomb is refused too.
     */
    @Test
    void serverboundTranslatableBombIsRefused() {
        for (var leaf : bombLeaves()) {
            var bomb = bomb(UntrustedContent.MAX_TRANSLATION_DEPTH - 1, leaf, FOUR_USES);

            assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertThatExceptionOfType(DecoderException.class)
                .as("bomb of %s", leaf)
                .isThrownBy(() -> decodeTexts(bomb, PacketFlow.SERVERBOUND))
                .withMessageContaining("expand")
            );
        }

        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertThatThrownBy(() -> decodeTexts(bomb(20), PacketFlow.SERVERBOUND))
            .isInstanceOf(DecoderException.class)
        );
    }

    /**
     * Checks that a serverbound text of translatable texts nested deeper than
     * {@link UntrustedContent#MAX_TRANSLATION_DEPTH} levels is refused, also when each level uses its argument once,
     * and that a text at the limit passes.
     */
    @Test
    void serverboundTranslatablesNestedPastTheLimitAreRefused() {
        var limit = UntrustedContent.MAX_TRANSLATION_DEPTH;

        assertThat(decodeTexts(chain(limit), PacketFlow.SERVERBOUND).title().get()).isEqualTo("x");
        assertThatThrownBy(() -> decodeTexts(chain(limit + 1), PacketFlow.SERVERBOUND))
            .isInstanceOf(DecoderException.class)
            .hasMessageContaining("deeper than " + limit);
        assertThatThrownBy(() -> decodeTexts(Component.literal("a").append(chain(limit + 1)), PacketFlow.SERVERBOUND))
            .isInstanceOf(DecoderException.class);
        assertThat(decodeTexts(chain(limit).append(chain(limit)), PacketFlow.SERVERBOUND).title().get()).isEqualTo("xx");
    }

    /**
     * Checks that a serverbound text that nests deeper than the stack of the decoding thread allows fails as a
     * {@link DecoderException} and not as a {@link StackOverflowError}.
     *
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    void serverboundTextDeeperThanTheStackIsADecoderException() throws InterruptedException {
        MutableComponent text = Component.literal("x");
        for (var i = 0; i < 250; i++) {
            text = Component.literal("x").append(text);
        }

        var buffer = buffer();
        ComponentSerialization.STREAM_CODEC.encode(buffer, text);
        ComponentSerialization.STREAM_CODEC.encode(buffer, Component.literal("plain"));

        assertThat(decodeOnASmallStack(Texts.class, buffer)).isInstanceOf(DecoderException.class);
    }

    /**
     * Checks that a serverbound item stack of containers nested deeper than the stack of the decoding thread allows
     * fails as a {@link DecoderException} and not as a {@link StackOverflowError}.
     *
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    void serverboundStackDeeperThanTheStackIsADecoderException() throws InterruptedException {
        var stack = new ItemStack(Items.SHULKER_BOX);
        for (var i = 0; i < 400; i++) {
            var box = new ItemStack(Items.SHULKER_BOX);
            box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(stack)));
            stack = box;
        }

        var buffer = buffer();
        VarInt.write(buffer, 1);
        ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, stack);

        assertThat(decodeOnASmallStack(StackList.class, buffer)).isInstanceOf(DecoderException.class);
    }

    /**
     * Checks that serverbound text that does not expand much comes back unchanged: a translatable text with
     * arguments, a small bomb and a long literal text.
     */
    @Test
    void serverboundTextWithinTheBudgetPasses() {
        var translatable = Component.translatable("chat.type.text", Component.literal("Steve").withStyle(ChatFormatting.RED), "hello")
            .withStyle(ChatFormatting.GRAY);
        var small = bomb(8);
        var value = new Texts(Text.Compiled.of(translatable), Text.Compiled.of(small));

        var decoded = roundTrip(value, PacketFlow.SERVERBOUND);

        assertThat(decoded.title().compile(false)).isEqualTo(translatable);
        assertThat(decoded.subtitle().compile(false)).isEqualTo(small);
        assertThat(decoded.subtitle().get()).hasSize(256);
        var lines = Component.literal("x".repeat(50_000));
        for (var i = 0; i < 3; i++) {
            lines.append("x".repeat(50_000));
        }

        var literal = Text.Compiled.of(lines);
        assertThat(roundTrip(new Texts(literal, literal), PacketFlow.SERVERBOUND).title().get()).hasSize(200_000);
    }

    /**
     * Checks that a serverbound selector content becomes its pattern without a log line, also when its pattern is
     * not valid and when it is the argument of a translatable text.
     */
    @Test
    void serverboundSelectorDecodesWithoutALogLine() {
        var selector = Component.selector("@q[", Optional.empty());
        var argument = Component.translatable("chat.type.text", Component.literal("Steve"), Component.selector("@e[", Optional.empty()));
        var value = new Texts(Text.Compiled.of(selector), Text.Compiled.of(argument));

        try (var log = LogCapture.of(SelectorContents.class)) {
            var decoded = roundTrip(value, PacketFlow.SERVERBOUND);

            assertThat(log.events(Level.WARN)).isEmpty();
            assertThat(decoded.title().compile(false).getContents()).isEqualTo(new PlainTextContents.LiteralContents("@q["));
            var arguments = ((TranslatableContents) decoded.subtitle().compile(false).getContents()).getArgs();
            assertThat(((Component) arguments[1]).getContents()).isEqualTo(new PlainTextContents.LiteralContents("@e["));
        }
    }

    /**
     * Checks that a serverbound item stack gets the text rule in its name, item name, lore, book pages and trim
     * descriptions, also in the stacks that it holds, and that a clientbound stack keeps its text.
     */
    @Test
    void serverboundStackTextLosesEventsAndResolvableContents() {
        var click = new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/op someone");
        var clickable = Component.literal("Blade").withStyle(style -> style.withClickEvent(click).withColor(ChatFormatting.RED));
        var sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.set(DataComponents.CUSTOM_NAME, clickable);
        sword.set(DataComponents.ITEM_NAME, clickable);
        sword.set(DataComponents.LORE, new ItemLore(List.of(Component.selector("@a", Optional.empty()), Component.literal("Sharp"))));
        var book = new ItemStack(Items.WRITTEN_BOOK);
        var page = Component.nbt("text", true, Optional.empty(), new StorageDataSource(ResourceLocation.fromNamespaceAndPath("skills", "data")));
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough("Title"), "Author", 0,
            List.of(Filterable.passThrough(page), new Filterable<>(clickable, Optional.of(Component.score("@s", "kills")))), false));
        var box = new ItemStack(Items.SHULKER_BOX);
        box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(ItemStack.EMPTY, sword.copy())));
        var armor = new ItemStack(Items.DIAMOND_CHESTPLATE);
        var material = new TrimMaterial("gold", BuiltInRegistries.ITEM.wrapAsHolder(Items.GOLD_INGOT), 0.6F, Map.of(), clickable);
        var pattern = new TrimPattern(ResourceLocation.withDefaultNamespace("coast"), BuiltInRegistries.ITEM.wrapAsHolder(Items.COAST_ARMOR_TRIM_SMITHING_TEMPLATE),
            clickable, false);
        armor.set(DataComponents.TRIM, new ArmorTrim(Holder.direct(material), Holder.direct(pattern), false));
        var value = new StackList(List.of(sword, book, box, armor));

        var serverbound = roundTrip(value, PacketFlow.SERVERBOUND).stacks();
        var clientbound = roundTrip(value, PacketFlow.CLIENTBOUND).stacks();

        for (var i = 0; i < value.stacks().size(); i++) {
            assertThat(ItemStack.matches(clientbound.get(i), value.stacks().get(i))).isTrue();
        }

        assertCleanSword(serverbound.getFirst());
        var content = Objects.requireNonNull(serverbound.get(1).get(DataComponents.WRITTEN_BOOK_CONTENT));
        assertThat(content.resolved()).isFalse();
        assertThat(content.pages().getFirst().raw().getContents()).isEqualTo(PlainTextContents.EMPTY);
        assertThat(eventsOf(content.pages().get(1).raw())).isEmpty();
        assertThat(content.pages().get(1).filtered()).hasValueSatisfying(filtered ->
            assertThat(filtered.getContents()).isEqualTo(PlainTextContents.EMPTY));
        var held = Objects.requireNonNull(serverbound.get(2).get(DataComponents.CONTAINER)).nonEmptyStream().toList();
        assertThat(held).hasSize(1);
        assertCleanSword(held.getFirst());
        var trim = Objects.requireNonNull(serverbound.get(3).get(DataComponents.TRIM));
        assertThat(eventsOf(trim.material().value().description())).isEmpty();
        assertThat(eventsOf(trim.pattern().value().description())).isEmpty();
        assertThat(trim.material().value().description().getString()).isEqualTo("Blade");
        assertThat(trim).isEqualTo(new ArmorTrim(trim.material(), trim.pattern(), false));
    }

    /**
     * Checks that a serverbound item stack whose name is a translatable bomb that uses each argument four times is
     * refused at once, also when the innermost text gives no parts.
     */
    @Test
    void serverboundStackWithABombIsRefused() {
        for (var leaf : bombLeaves()) {
            var stack = new ItemStack(Items.DIAMOND_SWORD);
            stack.set(DataComponents.CUSTOM_NAME, bomb(UntrustedContent.MAX_TRANSLATION_DEPTH - 1, leaf, FOUR_USES));
            var buffer = buffer();
            VarInt.write(buffer, 1);
            ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, stack);

            assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertThatExceptionOfType(DecoderException.class)
                .as("bomb of %s", leaf)
                .isThrownBy(() -> RecordCodec.of(StackList.class).decode(buffer, PacketFlow.SERVERBOUND))
                .withMessageContaining("expand")
            );
        }
    }

    /**
     * Checks that a serverbound text with an item in its hover event decodes without a log line and without the
     * hover event, also when the name and the lore of the item hold selectors that are not valid.
     */
    @Test
    void serverboundHoverItemDecodesWithoutALogLine() {
        var stack = new ItemStack(Items.DIAMOND_SWORD);
        stack.set(DataComponents.CUSTOM_NAME, Component.selector("@q[", Optional.empty()));
        stack.set(DataComponents.ITEM_NAME, Component.selector("@w[", Optional.empty()));
        stack.set(DataComponents.LORE, new ItemLore(List.of(Component.selector("@e[", Optional.empty()))));
        var hover = new HoverEvent(HoverEvent.Action.SHOW_ITEM, new HoverEvent.ItemStackInfo(stack));
        var title = Component.literal("Hover").withStyle(style -> style.withHoverEvent(hover).withColor(ChatFormatting.RED));

        try (var log = LogCapture.of(SelectorContents.class)) {
            var decoded = decodeTexts(title, PacketFlow.SERVERBOUND).title().compile(false);

            assertThat(log.events(Level.WARN)).isEmpty();
            assertThat(eventsOf(decoded)).isEmpty();
            assertThat(decoded.getString()).isEqualTo("Hover");
            assertThat(decoded.getStyle().getColor()).isEqualTo(TextColor.fromLegacyFormat(ChatFormatting.RED));
        }
    }

    /**
     * Checks that a serverbound stack with an inline jukebox song cannot decode, because the song of
     * {@link DataComponents#JUKEBOX_PLAYABLE} must have a registry key. Thus its description needs no text rule.
     */
    @Test
    void serverboundStackWithAnInlineSongIsRefused() {
        var song = new JukeboxSong(SoundEvents.NOTE_BLOCK_HARP, Component.literal("Song"), 10.0F, 1);
        var stack = new ItemStack(Items.MUSIC_DISC_CAT);
        stack.set(DataComponents.JUKEBOX_PLAYABLE, new JukeboxPlayable(new EitherHolder<>(Optional.of(Holder.direct(song)), JukeboxSongs.CAT), true));
        var buffer = buffer();
        VarInt.write(buffer, 1);
        ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, stack);

        assertThatThrownBy(() -> RecordCodec.of(StackList.class).decode(buffer, PacketFlow.SERVERBOUND)).isInstanceOf(DecoderException.class);
    }

    /**
     * Checks that each data component type of the game either gets the text rule or holds no text, so that a new
     * type with text in a new version of the game fails this test.
     */
    @Test
    void everyDataComponentTypeIsSanitizedOrHoldsNoText() {
        var withoutText = Set.<DataComponentType<?>>of(DataComponents.CUSTOM_DATA, DataComponents.MAX_STACK_SIZE,
            DataComponents.MAX_DAMAGE, DataComponents.DAMAGE, DataComponents.UNBREAKABLE, DataComponents.RARITY,
            DataComponents.ENCHANTMENTS, DataComponents.CAN_PLACE_ON, DataComponents.CAN_BREAK,
            DataComponents.ATTRIBUTE_MODIFIERS, DataComponents.CUSTOM_MODEL_DATA, DataComponents.HIDE_ADDITIONAL_TOOLTIP,
            DataComponents.HIDE_TOOLTIP, DataComponents.REPAIR_COST, DataComponents.CREATIVE_SLOT_LOCK,
            DataComponents.ENCHANTMENT_GLINT_OVERRIDE, DataComponents.INTANGIBLE_PROJECTILE, DataComponents.FIRE_RESISTANT,
            DataComponents.TOOL, DataComponents.STORED_ENCHANTMENTS, DataComponents.DYED_COLOR, DataComponents.MAP_COLOR,
            DataComponents.MAP_ID, DataComponents.MAP_DECORATIONS, DataComponents.MAP_POST_PROCESSING,
            DataComponents.POTION_CONTENTS, DataComponents.SUSPICIOUS_STEW_EFFECTS, DataComponents.WRITABLE_BOOK_CONTENT,
            DataComponents.DEBUG_STICK_STATE, DataComponents.ENTITY_DATA, DataComponents.BUCKET_ENTITY_DATA,
            DataComponents.BLOCK_ENTITY_DATA, DataComponents.INSTRUMENT, DataComponents.OMINOUS_BOTTLE_AMPLIFIER,
            DataComponents.JUKEBOX_PLAYABLE, DataComponents.RECIPES, DataComponents.LODESTONE_TRACKER,
            DataComponents.FIREWORK_EXPLOSION, DataComponents.FIREWORKS, DataComponents.PROFILE,
            DataComponents.NOTE_BLOCK_SOUND, DataComponents.BANNER_PATTERNS, DataComponents.BASE_COLOR,
            DataComponents.POT_DECORATIONS, DataComponents.BLOCK_STATE, DataComponents.BEES, DataComponents.LOCK,
            DataComponents.CONTAINER_LOOT);

        for (var type : BuiltInRegistries.DATA_COMPONENT_TYPE) {
            assertThat(UntrustedContent.TEXT_TYPES.contains(type) || withoutText.contains(type))
                .as("data component type %s", BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(type))
                .isTrue();
        }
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
     * Checks that a value of {@link RecordCodec#MAX_DEPTH} nested levels passes, and that one more level is refused at
     * the encode, and at the decode of a hand-written value.
     */
    @Test
    void valueDeeperThanTheLimitIsRefused() {
        assertThat(roundTrip(nodes(RecordCodec.MAX_DEPTH / 2), PacketFlow.SERVERBOUND)).isEqualTo(nodes(RecordCodec.MAX_DEPTH / 2));

        var message = "deeper than " + RecordCodec.MAX_DEPTH + " levels";
        assertThatThrownBy(() -> encode(nodes(RecordCodec.MAX_DEPTH / 2 + 1))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(message);

        var buffer = buffer();
        for (var i = 0; i < RecordCodec.MAX_DEPTH; i++) {
            VarInt.write(buffer, 0);
            VarInt.write(buffer, 1);
        }

        VarInt.write(buffer, 0);
        VarInt.write(buffer, 0);
        assertThatThrownBy(() -> RecordCodec.of(Node.class).decode(buffer, PacketFlow.SERVERBOUND)).isInstanceOf(DecoderException.class).hasMessageContaining(message);
    }

    /**
     * Checks that a duplicate set element counts once, and that the last value of a duplicate map key wins.
     */
    @Test
    void duplicateElementsAndKeysAreJoined() {
        var buffer = buffer();
        VarInt.write(buffer, 3);
        for (var name : List.of("a", "b", "a")) {
            buffer.writeUtf(name);
        }

        VarInt.write(buffer, 2);
        for (var value : List.of(1, 2)) {
            buffer.writeUtf("key");
            VarInt.write(buffer, value);
        }

        var decoded = RecordCodec.of(Duplicates.class).decode(buffer, PacketFlow.SERVERBOUND);

        assertThat(decoded.names()).containsExactly("a", "b");
        assertThat(decoded.numbers()).containsExactly(Map.entry("key", 2));
        assertThat(buffer.isReadable()).isFalse();
    }

    /**
     * Checks that a nested record that Atlantis cannot reach is refused when the codec is built, and not at each
     * decode, where it would count against the client. The JDK does not open the package of the record.
     *
     * @throws ClassNotFoundException if the JDK does not have the record
     */
    @Test
    void nestedRecordOutOfReachIsRefusedAtOnce() throws ClassNotFoundException {
        var closed = Class.forName("java.lang.constant.ModuleDescImpl");
        var type = TypeToken.getParameterized(List.class, closed).getType();

        assertThatThrownBy(() -> RecordCodec.ofValue(type))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("cannot reach")
            .hasMessageContaining(closed.getName());
    }

    /**
     * Checks that an exception of an accessor names the component, also when it is an
     * {@link IndexOutOfBoundsException}, which the writer of a frame reports as a value above the cap.
     */
    @Test
    void exceptionOfAnAccessorNamesTheComponent() {
        assertThatThrownBy(() -> encode(new Broken(1)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Component number of record " + Broken.class.getName())
            .hasCauseInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> FrameWriter.write(FrameKind.MESSAGE, buffer -> RecordCodec.of(Broken.class).encode(buffer, new Broken(1)), registries, PacketFlow.SERVERBOUND))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("cannot be read");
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
     * Checks that a codec that is still in use after the unload of its addon does not put a nested record class back
     * into the cache, where no teardown would remove it.
     *
     * @throws ReflectiveOperationException if the cache cannot be read
     */
    @Test
    void aLateDecodeKeepsNoNestedRecord() throws ReflectiveOperationException {
        AddonOwnership.register("nested_addon", List.of(OwnedOuter.class.getName(), OwnedInner.class.getName()));
        var codec = RecordCodec.of(OwnedOuter.class);
        AddonContext.of("nested_addon").teardown();
        AddonOwnership.unregister("nested_addon");

        var value = new OwnedOuter(new OwnedInner(1));
        var buffer = buffer();
        codec.encode(buffer, value);

        assertThat(codec.decode(buffer, PacketFlow.SERVERBOUND)).isEqualTo(value);
        var field = RecordCodec.class.getDeclaredField("CACHE");
        field.setAccessible(true);
        assertThat(((Map<?, ?>) field.get(null)).keySet().stream().map(Object::toString)).doesNotContain(OwnedOuter.class.toString(), OwnedInner.class.toString());
    }

    /**
     * Checks that the codec of a record class is built once, and that the teardown of the addon that owns the class
     * drops it from the cache.
     */
    @Test
    void codecIsCachedUntilTheOwnerTearsDown() {
        assertThat(RecordCodec.of(Inner.class)).isSameAs(RecordCodec.of(Inner.class));

        AddonOwnership.register("codec_addon", List.of(Owned.class.getName()));
        var owned = RecordCodec.of(Owned.class);
        assertThat(RecordCodec.of(Owned.class)).isSameAs(owned);

        AddonContext.of("codec_addon").teardown();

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
     * Makes a tree of records that each hold the next one in a list, which are two levels.
     *
     * @param depth the number of records
     * @return the outermost record
     */
    private static Node nodes(int depth) {
        var node = new Node(0, List.of());
        for (var i = 1; i < depth; i++) {
            node = new Node(0, List.of(node));
        }

        return node;
    }

    /**
     * Makes nested translatable texts whose fallback uses the argument twice, with a red {@code x} as the innermost
     * text.
     *
     * @param depth the number of nested translatable texts
     * @return the outermost text
     */
    private static Component bomb(int depth) {
        return bomb(depth, Component.literal("x").withStyle(ChatFormatting.RED));
    }

    /**
     * Makes nested translatable texts whose fallback uses the argument twice, so that the text expands to
     * 2<sup>depth</sup> copies of the innermost text.
     *
     * @param depth the number of nested translatable texts
     * @param leaf the innermost text
     * @return the outermost text
     */
    private static Component bomb(int depth, Component leaf) {
        return bomb(depth, leaf, "%1$s%1$s");
    }

    /**
     * Makes nested translatable texts whose fallback is the format, so that the text expands to
     * <i>n</i><sup>depth</sup> copies of the innermost text when the format uses the argument <i>n</i> times.
     *
     * @param depth the number of nested translatable texts
     * @param leaf the innermost text
     * @param format the fallback of each translatable text
     * @return the outermost text
     */
    private static Component bomb(int depth, Component leaf, String format) {
        var bomb = leaf;
        for (var i = 0; i < depth; i++) {
            bomb = Component.translatableWithFallback("atlantis.test.bomb", format, bomb);
        }

        return bomb;
    }

    /**
     * Decodes a serverbound value on a thread whose stack is {@link #SMALL_STACK} bytes.
     *
     * @param type the record class
     * @param buffer the buffer to read from
     * @param <T> the record type
     * @return what the decode threw, or {@code null} if it threw nothing
     * @throws InterruptedException if the test is interrupted
     */
    private static <T extends Record> @Nullable Throwable decodeOnASmallStack(Class<T> type, RegistryFriendlyByteBuf buffer) throws InterruptedException {
        var thrown = new AtomicReference<@Nullable Throwable>();
        var thread = new Thread(null, () -> {
            try {
                RecordCodec.of(type).decode(buffer, PacketFlow.SERVERBOUND);
            } catch (Throwable e) {
                thrown.set(e);
            }
        }, "small-stack-decode", SMALL_STACK);
        thread.start();
        thread.join();
        return thrown.get();
    }

    /**
     * Makes nested translatable texts that each use their argument once, with {@code x} as the innermost text.
     *
     * @param depth the number of nested translatable texts
     * @return the outermost text
     */
    private static MutableComponent chain(int depth) {
        MutableComponent chain = Component.literal("x");
        for (var i = 0; i < depth; i++) {
            chain = Component.translatableWithFallback("atlantis.test.chain", "%s", chain);
        }

        return chain;
    }

    /**
     * @return innermost texts for a bomb: a literal text, and texts that give no parts, which are a translatable text
     *     with an empty key, one with an empty fallback, and one with an empty key and siblings like it
     */
    private static List<Component> bombLeaves() {
        var siblings = Component.translatable("").append(Component.translatable("")).append(Component.translatable(""));
        return List.of(Component.literal("x").withStyle(ChatFormatting.RED), Component.translatable(""),
            Component.translatableWithFallback("atlantis.test.empty", ""), siblings);
    }

    /**
     * Writes a component as the title of {@link Texts}, without making a {@link Text} of it, and decodes the
     * record.
     *
     * @param title the component of the title
     * @param flow the direction of the frame
     * @return the decoded record
     */
    private static Texts decodeTexts(Component title, PacketFlow flow) {
        var buffer = buffer();
        ComponentSerialization.STREAM_CODEC.encode(buffer, title);
        ComponentSerialization.STREAM_CODEC.encode(buffer, Component.literal("plain"));
        return RecordCodec.of(Texts.class).decode(buffer, flow);
    }

    /**
     * Checks that the name, item name and lore of the sword of
     * {@link #serverboundStackTextLosesEventsAndResolvableContents()} have no events and no resolvable contents.
     *
     * @param sword the decoded sword
     */
    private static void assertCleanSword(ItemStack sword) {
        var name = Objects.requireNonNull(sword.get(DataComponents.CUSTOM_NAME));
        assertThat(name.getString()).isEqualTo("Blade");
        assertThat(name.getStyle().getColor()).isEqualTo(TextColor.fromLegacyFormat(ChatFormatting.RED));
        assertThat(eventsOf(name)).isEmpty();
        assertThat(eventsOf(Objects.requireNonNull(sword.get(DataComponents.ITEM_NAME)))).isEmpty();
        var lore = Objects.requireNonNull(sword.get(DataComponents.LORE));
        assertThat(lore.lines().getFirst().getContents()).isEqualTo(new PlainTextContents.LiteralContents("@a"));
        assertThat(lore.styledLines().getFirst().getString()).isEqualTo("@a");
        assertThat(lore.lines().get(1).getString()).isEqualTo("Sharp");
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
    private record Booleans(boolean no, boolean yes, Boolean boxed) {}

    /**
     * Holds bytes.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param boxed a boxed value
     */
    private record Bytes(byte min, byte max, Byte boxed) {}

    /**
     * Holds shorts.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param boxed a boxed value
     */
    private record Shorts(short min, short max, Short boxed) {}

    /**
     * Holds ints.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param zero zero
     * @param boxed a boxed value
     */
    private record Ints(int min, int max, int zero, Integer boxed) {}

    /**
     * Holds longs.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param boxed a boxed value
     */
    private record Longs(long min, long max, Long boxed) {}

    /**
     * Holds floats.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param negativeZero negative zero
     * @param nan not a number
     * @param boxed a boxed value
     */
    private record Floats(float min, float max, float negativeZero, float nan, Float boxed) {}

    /**
     * Holds doubles.
     *
     * @param min the lowest value
     * @param max the highest value
     * @param negativeZero negative zero
     * @param nan not a number
     * @param boxed a boxed value
     */
    private record Doubles(double min, double max, double negativeZero, double nan, Double boxed) {}

    /**
     * Holds strings.
     *
     * @param empty an empty string
     * @param unicode a string with characters outside ASCII
     * @param longest a string longer than the vanilla limit of 32,767 characters
     */
    private record Strings(String empty, String unicode, String longest) {}

    /**
     * Holds enum constants.
     *
     * @param first the first constant
     * @param last the last constant
     */
    private record Enums(Reason first, Reason last) {}

    /**
     * Holds UUIDs.
     *
     * @param min a UUID with the lowest bits
     * @param max a UUID with the highest bits
     */
    private record Uuids(UUID min, UUID max) {}

    /**
     * Holds resource locations.
     *
     * @param vanilla a location in the Minecraft namespace
     * @param custom a location in another namespace
     */
    private record Locations(ResourceLocation vanilla, ResourceLocation custom) {}

    /**
     * Holds block positions.
     *
     * @param min the lowest position
     * @param max the highest position
     */
    private record Positions(BlockPos min, BlockPos max) {}

    /**
     * A nested record.
     *
     * @param number a number
     * @param name a name
     */
    record Inner(int number, String name) {}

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
                 Map<String, List<Integer>> map, List<List<String>> nested, Map<Reason, Optional<UUID>> reasons) {}

    /**
     * A record that holds itself.
     *
     * @param value the value
     * @param children the child nodes
     */
    record Node(int value, List<Node> children) {}

    /**
     * A record without components.
     */
    record Empty() {}

    /**
     * Holds a list of records without components.
     *
     * @param empties the records
     */
    record ManyEmpties(List<Empty> empties) {}

    /**
     * Holds lists of records without components.
     *
     * @param lists the lists
     */
    record NestedEmpties(List<List<Empty>> lists) {}

    /**
     * Holds many booleans.
     *
     * @param flags the booleans
     */
    record Flags(List<Boolean> flags) {}

    /**
     * Holds a set of block positions, which have no safe hash.
     *
     * @param positions the positions
     */
    record PositionSet(Set<BlockPos> positions) {}

    /**
     * Holds a map with record keys, which have no safe hash.
     *
     * @param names the map
     */
    record RecordKeys(Map<Inner, String> names) {}

    /**
     * Holds a set of item stacks, which have identity equality.
     *
     * @param stacks the stacks
     */
    record StackSet(Optional<Set<ItemStack>> stacks) {}

    /**
     * Holds a map with text keys, which have no safe hash.
     *
     * @param texts the map
     */
    record TextKeys(List<Map<Text, Integer>> texts) {}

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
                    Map<Long, Boolean> longs, Set<Boolean> booleans, Map<Double, String> doubles) {}

    /**
     * Holds item stacks.
     *
     * @param stack a stack
     * @param maybe an optional stack
     */
    record Stacks(ItemStack stack, Optional<ItemStack> maybe) {}

    /**
     * Holds a list of item stacks.
     *
     * @param stacks the stacks
     */
    record StackList(List<ItemStack> stacks) {}

    /**
     * Holds texts.
     *
     * @param title a text with colors
     * @param subtitle a translatable text
     */
    record Texts(Text title, Text subtitle) {}

    /**
     * Holds a component of an unsupported type.
     *
     * @param value the value
     */
    record WithObject(Object value) {}

    /**
     * Holds a component of an unsupported type.
     *
     * @param when the time
     */
    record WithInstant(Instant when) {}

    /**
     * Holds a record with a component of an unsupported type.
     *
     * @param inner the record
     */
    record WithNestedInstant(List<WithInstant> inner) {}

    /**
     * Holds a list without a type argument.
     *
     * @param names the list
     */
    @SuppressWarnings("rawtypes")
    record WithRawList(List names) {}

    /**
     * Holds a set and a map.
     *
     * @param names a set
     * @param numbers a map
     */
    record Duplicates(Set<String> names, Map<String, Integer> numbers) {}

    /**
     * A record whose accessor throws.
     *
     * @param number a number that cannot be read
     */
    record Broken(int number) {

        /**
         * @return never
         */
        @Override
        public int number() {
            throw new IndexOutOfBoundsException("broken");
        }
    }

    /**
     * A record that an addon owns in {@link #aLateDecodeKeepsNoNestedRecord()}.
     *
     * @param inner a nested record of the addon
     */
    record OwnedOuter(OwnedInner inner) {}

    /**
     * A record in {@link OwnedOuter}.
     *
     * @param number a number
     */
    record OwnedInner(int number) {}

    /**
     * A record that an addon owns in {@link #codecIsCachedUntilTheOwnerTearsDown()}.
     *
     * @param number a number
     */
    record Owned(int number) {}

    /**
     * A record that can throw an error when it is made.
     */
    record Throwing() {

        private static @Nullable Error error;

        /**
         * Throws the error, if there is one.
         */
        Throwing {
            if (error != null) {
                throw error;
            }
        }
    }
}
