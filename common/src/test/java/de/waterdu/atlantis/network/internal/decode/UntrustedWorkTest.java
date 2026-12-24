package de.waterdu.atlantis.network.internal.decode;

import com.google.common.util.concurrent.UncheckedExecutionException;
import com.google.gson.GsonBuilder;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import com.mojang.serialization.JsonOps;
import de.waterdu.atlantis.network.internal.RecordCodec;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.text.Text;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.SelectorContents;
import net.minecraft.network.chat.contents.StorageDataSource;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.armortrim.TrimMaterial;
import net.minecraft.world.item.armortrim.TrimPattern;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.item.component.WrittenBookContent;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.ThrowingSupplier;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Tests that the decode of a serverbound text or item stack that vanilla's codecs would read for a long time ends, and
 * that an honest value decodes as vanilla decodes it. The clock of the tests goes on by one millisecond at each look, so
 * a decode ends after a number of steps, on each machine. The time limit only ends a test whose decode does not stop.
 */
@MinecraftBootstrapped
class UntrustedWorkTest {

    private static final Duration LIMIT = Duration.ofSeconds(60);

    private static final int BOMB_DEPTH = 40;

    private static final RegistryAccess REGISTRIES = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);

    /**
     * Checks that a text with nested separators decodes to its text without them, in few steps. Vanilla reads a separator
     * of NBT contents twice, so 40 of them would take 2<sup>40</sup> steps.
     */
    @Test
    void nestedSeparatorsOfATextAreRemoved() {
        var buffer = buffer();
        ByteBufCodecs.TRUSTED_TAG.encode(buffer, tagOf(separators(BOMB_DEPTH)));

        var decoded = bounded(() -> decode(TextValue.class, buffer)).text();

        assertThat(decoded.get()).isEmpty();
    }

    /**
     * Checks that the decode of each text of an item stack with nested separators ends, also in the stacks that a stack
     * holds.
     */
    @Test
    void nestedSeparatorsInAStackEnd() {
        var bomb = separators(BOMB_DEPTH);
        var stacks = new LinkedHashMap<String, ItemStack>();
        stacks.put("custom name", with(Items.STONE, DataComponents.CUSTOM_NAME, bomb));
        stacks.put("lore", with(Items.STONE, DataComponents.LORE, new ItemLore(List.of(Component.literal("a"), bomb))));
        stacks.put("book", with(Items.WRITTEN_BOOK, DataComponents.WRITTEN_BOOK_CONTENT,
            new WrittenBookContent(Filterable.passThrough("t"), "a", 0, List.of(Filterable.passThrough(bomb)), true)));
        stacks.put("trim", with(Items.IRON_CHESTPLATE, DataComponents.TRIM, trim(bomb)));
        stacks.put("hover text", with(Items.STONE, DataComponents.CUSTOM_NAME,
            Component.literal("a").withStyle(style -> style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, bomb)))));
        var named = stacks.get("custom name");
        stacks.put("container", with(Items.SHULKER_BOX, DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(named))));

        stacks.forEach((name, stack) -> assertRefused(name, encode(stack), "too long"));
    }

    /**
     * Checks that a large value in many nested stacks ends, because vanilla hashes it again for each stack that encloses
     * it, and that a few levels pass.
     */
    @Test
    void aLargeStackInManyBundlesEnds() {
        var lines = Collections.<Component>nCopies(ItemLore.MAX_LINES, Component.literal("a".repeat(400)));
        var stack = with(Items.STONE, DataComponents.LORE, new ItemLore(lines));
        for (var levels = 0; levels < 4; levels++) {
            stack = with(Items.BUNDLE, DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(stack)));
        }

        var fourLevels = encode(stack);

        assertThat(fourLevels.readableBytes()).isGreaterThan(100_000);
        assertThat(RecordCodec.of(StackValue.class).decode(fourLevels, PacketFlow.SERVERBOUND)).isNotNull();

        for (var levels = 4; levels < 250; levels++) {
            stack = with(Items.BUNDLE, DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(stack)));
        }

        assertRefused("250 levels", encode(stack), "too long");
    }

    /**
     * Checks that the check that a stack encodes looks at the clock too: a stack decodes with one clock, and is refused
     * with a clock that jumps after the decode.
     */
    @Test
    void theCheckOfAStackLooksAtTheClock() {
        var stacks = Collections.nCopies(2_000, with(Items.STONE, DataComponents.CUSTOM_NAME, Component.literal("a")));
        var buffer = encode(with(Items.BUNDLE, DataComponents.BUNDLE_CONTENTS, new BundleContents(stacks)));
        var end = buffer.writerIndex();
        var work = new DecodeWork(() -> buffer.readerIndex() == end ? 2L : 0L, end, 1L);

        assertThatExceptionOfType(UncheckedExecutionException.class)
            .isThrownBy(() -> new UntrustedContent(RecordCodec.MIN_TEXT_SIZE, work).readStack(buffer))
            .withRootCauseInstanceOf(OverworkException.class);
        assertThat(buffer.readerIndex()).isEqualTo(end);
    }

    /**
     * Checks that a string with many numbers that SNBT cannot read is refused, where vanilla would parse it in one call:
     * the data of an item in a hover event, a path of NBT contents, and a selector.
     */
    @Test
    void stringsWithManyNumbersAreRefused() {
        var numbers = "{a:[" + "128b,".repeat(DecodeWork.MAX_LONG_NUMBERS + 1) + "1b]}";
        var strings = new LinkedHashMap<String, Tag>();
        strings.put("data", compound("text", "", "hoverEvent", compound("action", "show_item", "contents",
            compound("id", "stone", "components", compound("custom_data", numbers)))));
        strings.put("path", compound("nbt", "a[" + numbers + "]", "storage", "a"));
        strings.put("selector", compound("selector", "@e[nbt=" + numbers + "]"));
        strings.put("entity", compound("nbt", "a", "entity", "@e[nbt=" + numbers + "]"));

        strings.forEach((name, tag) -> assertRefused(name, encodeNamed(tag), "long numbers"));
    }

    /**
     * Checks that a long plain text with a brace and many numbers is dropped and is no bad frame, as a text and as lore.
     */
    @Test
    void aLongPriceListIsNoBadFrame() {
        var prices = Component.literal("Prices {coins}:" + " 1000".repeat(DecodeWork.MAX_LONG_NUMBERS + 1));
        var text = buffer();
        ByteBufCodecs.TRUSTED_TAG.encode(text, tagOf(prices));
        var lore = encode(with(Items.STONE, DataComponents.LORE, new ItemLore(List.of(prices))));

        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> decode(TextValue.class, text)).withMessageContaining("long numbers");
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> read(lore)).withMessageContaining("long numbers");
    }

    /**
     * Checks that a text can have more parts than a component of a stack, whose errors vanilla joins.
     */
    @Test
    void aTextCanHaveManyParts() {
        var text = Component.empty();
        for (var i = 0; i < 5_000; i++) {
            text.append(Component.literal("a").withStyle(style -> style.withColor(0xFFAA00)));
        }

        var buffer = buffer();
        ByteBufCodecs.TRUSTED_TAG.encode(buffer, tagOf(text));

        assertThat(RecordCodec.of(TextValue.class).decode(buffer, PacketFlow.SERVERBOUND).text().get()).hasSize(5_000);
    }

    /**
     * Checks that the check of a stack finds the components that an earlier decode of the same content encoded, in
     * vanilla's cache, and that it then uses its own time and not that of the earlier decode.
     */
    @Test
    void aSecondDecodeFindsTheEncodedComponents() {
        var lines = new ArrayList<Component>();
        for (var i = 0; i < 200; i++) {
            lines.add(Component.literal("cached line " + i).withStyle(style -> style.withColor(0xFFAA00)));
        }

        var bytes = encode(with(Items.STONE, DataComponents.LORE, new ItemLore(lines)));
        var firstLooks = new AtomicInteger();
        var secondLooks = new AtomicInteger();
        var first = new DecodeWork(firstLooks::getAndIncrement, bytes.readableBytes(), Long.MAX_VALUE);
        var second = new DecodeWork(secondLooks::getAndIncrement, bytes.readableBytes(), Long.MAX_VALUE);

        new UntrustedContent(RecordCodec.MIN_TEXT_SIZE, first).readStack(new RegistryFriendlyByteBuf(bytes.copy(), REGISTRIES));
        var after = firstLooks.get();
        new UntrustedContent(RecordCodec.MIN_TEXT_SIZE, second).readStack(new RegistryFriendlyByteBuf(bytes.copy(), REGISTRIES));

        assertThat(secondLooks.get()).isGreaterThan(1).isLessThan(after);
        assertThat(firstLooks).hasValue(after);

        var ops = UntrustedOps.tags(REGISTRIES, first);

        assertThat(ops).isEqualTo(UntrustedOps.tags(REGISTRIES, second)).hasSameHashCodeAs(UntrustedOps.tags(REGISTRIES, second));
        assertThat(ops.withParent(JsonOps.INSTANCE)).isNotEqualTo(ops.withParent(JsonOps.INSTANCE).withParent(JsonOps.INSTANCE));
        assertThat(ops).isNotEqualTo(UntrustedOps.tags(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY), first));
    }

    /**
     * Checks that a list with many wrong elements ends before vanilla makes one text of all errors, which takes quadratic
     * time, and that an honest list of recipes passes.
     */
    @Test
    void aLongListOfErrorsEnds() {
        assertRefused("wrong recipes", recipes(10_000, "a a"), "too many elements");
        assertThat(bounded(() -> read(recipes(1_500, "minecraft:some_recipe")))).isNotNull();
    }

    /**
     * Checks that an invalid selector in a stack, for which vanilla logs a warning, limits the lines that a client can
     * cause with the time of the player, also in one message that reads the selector many times.
     */
    @Test
    void invalidSelectorsWriteFewLines() {
        Tag nested = compound("selector", "@x");
        for (var i = 0; i < 9; i++) {
            nested = compound("nbt", "a", "storage", "a", "separator", nested);
        }

        var rate = rate();
        var repeated = nested;
        try (var log = LogCapture.of(SelectorContents.class)) {
            for (var i = 0; i < 200; i++) {
                var buffer = encodeNamed(i % 2 == 0 ? repeated : compound("selector", "@x"));
                catchThrowable(() -> RecordCodec.of(StackValue.class).decode(buffer, rate, 1L));
            }

            assertThat(log.events(Level.WARN)).hasSizeBetween(1, 30);
        }
    }

    /**
     * Checks that a player head whose profile vanilla looks up takes time from the player, and that a complete profile takes
     * none. The mixin that finds the heads does not run in this test ({@code ItemPacketsGameTest}), so the test does its call.
     */
    @Test
    void profilesThatVanillaLooksUpTakeTime() {
        var id = UUID.randomUUID();
        var name = with(Items.PLAYER_HEAD, DataComponents.PROFILE, new ResolvableProfile(Optional.of("a"), Optional.empty(), new PropertyMap()));
        var full = with(Items.PLAYER_HEAD, DataComponents.PROFILE, new ResolvableProfile(new GameProfile(id, "a")));
        var complete = new GameProfile(id, "a");
        complete.getProperties().put("textures", new Property("textures", "a"));

        assertThat(chargedFor(name)).isEqualTo(DecodeWork.PROFILE_NANOS);
        assertThat(chargedFor(full)).isZero();
        assertThatCode(() -> ItemPackets.beforeHeadLoads(name)).doesNotThrowAnyException();
        assertThat(charged(encode(with(Items.PLAYER_HEAD, DataComponents.PROFILE, new ResolvableProfile(complete))))).isZero();
    }

    /**
     * Checks that many tags of blocks are refused, because the tooltip of a block list looks at each block of each tag in
     * one call, and that the IDs of blocks are no tags.
     */
    @Test
    void manyBlockTagsAreRefused() {
        var tags = (int) (DecodeWork.MAX_TAG_BLOCKS / BuiltInRegistries.BLOCK.size()) + 1;
        var buffer = buffer();
        VarInt.write(buffer, 1);
        VarInt.write(buffer, 0);
        var limited = UntrustedOps.limit(buffer, DecodeWork.unlimited(0));
        limited.readVarInt();
        for (var i = 0; i <= tags; i++) {
            limited.registryAccess().registryOrThrow(Registries.BLOCK);
        }

        limited.readVarInt();
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> {
            for (var i = 0; i <= tags; i++) {
                limited.registryAccess().registryOrThrow(Registries.BLOCK);
            }
        }).withMessageContaining("block tags");

        var ops = UntrustedOps.tags(REGISTRIES, DecodeWork.unlimited(0));
        for (var i = 0; i <= tags; i++) {
            ops.getStringValue(StringTag.valueOf("#FFAA00"));
        }

        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> {
            for (var i = 0; i <= tags; i++) {
                ops.getStringValue(StringTag.valueOf("#minecraft:logs"));
            }
        }).withMessageContaining("block tags");
    }

    /**
     * Checks that the ops give their registries as vanilla's ops do. NeoForge gives the registries of ops to the codec of
     * a mod only if they are in vanilla's adapter. Ops that such a codec makes from them count too.
     */
    @Test
    void theOpsKeepTheRegistriesInVanillasAdapter() throws ReflectiveOperationException {
        var looks = new AtomicInteger();
        var work = new DecodeWork(looks::getAndIncrement, 0, Long.MAX_VALUE);
        var ops = UntrustedOps.limit(buffer(), work).registryAccess().createSerializationContext(NbtOps.INSTANCE);
        var field = RegistryOps.class.getDeclaredField("lookupProvider");
        field.setAccessible(true);

        assertThat(field.get(ops)).isInstanceOf(RegistryOps.HolderLookupAdapter.class);

        var provider = RegistryOps.HolderLookupAdapter.class.getDeclaredField("lookupProvider");
        provider.setAccessible(true);
        var made = ((HolderLookup.Provider) provider.get(field.get(ops))).createSerializationContext(NbtOps.INSTANCE);
        for (var i = 0; i < DecodeWork.STEPS_PER_CHECK; i++) {
            made.getStringValue(StringTag.valueOf("abc"));
        }

        assertThat(looks).hasValueGreaterThan(1);
        assertThat(ops.getter(Registries.ITEM)).isPresent();
        assertThat(ops.owner(Registries.ITEM)).isPresent();
    }

    /**
     * Checks that a hover event of an item or an entity in the form of before 1.16 is refused before vanilla makes a
     * string of its text, which would expand to 2<sup>40</sup> characters.
     */
    @Test
    void hoverEventWithAnExpandingTextIsRefused() {
        Component bomb = Component.literal("x");
        for (var i = 0; i < BOMB_DEPTH; i++) {
            bomb = Component.translatableWithFallback("atlantis.test.bomb", "%1$s%1$s", bomb);
        }

        for (var action : List.of("show_item", "show_entity")) {
            var hover = new CompoundTag();
            hover.putString("action", action);
            hover.put("value", tagOf(bomb));
            var name = new CompoundTag();
            name.putString("text", "a");
            name.put("hoverEvent", hover);

            assertRefused(action, encodeNamed(name), "before 1.16");
        }
    }

    /**
     * Checks that a text whose arguments nest deep around a large list ends. Vanilla converts the whole argument at each
     * level.
     */
    @Test
    void deepArgumentsAroundALargeListEnd() {
        var list = new ListTag();
        list.addAll(Collections.nCopies(100_000, ByteTag.ONE));
        Tag text = list;
        for (var i = 0; i < 200; i++) {
            var arguments = new ListTag();
            arguments.add(text);
            text = compound("translate", "a", "with", arguments);
        }

        assertRefused("stack", encodeNamed(text), "too long");
        var buffer = buffer();
        ByteBufCodecs.TRUSTED_TAG.encode(buffer, text);
        bounded(() -> assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> decode(TextValue.class, buffer)));
    }

    /**
     * Checks that an error in a text gives a short message. Vanilla writes the whole value into each error, and an
     * error holds the text of each error inside it.
     */
    @Test
    void errorInATextHasAShortMessage() {
        var list = new ListTag();
        list.addAll(Collections.nCopies(5_000, ByteTag.ONE));
        var arguments = new ListTag();
        arguments.add(list);
        var text = new CompoundTag();
        text.putString("translate", "a");
        text.put("with", arguments);
        var buffer = buffer();
        ByteBufCodecs.TRUSTED_TAG.encode(buffer, text);

        var thrown = bounded(() -> catchThrowable(() -> decode(TextValue.class, buffer)));

        assertThat(thrown).isInstanceOf(DecoderException.class);
        assertThat(thrown.getMessage()).hasSizeLessThan(2_000);
    }

    /**
     * Checks that item names that nest in the hover events of item names are refused past the limit, because the
     * JSON string of such a name can double at each level, and that a few levels pass.
     */
    @Test
    void namesInHoverEventsNestToALimit() {
        assertThat(bounded(() -> read(encode(hoverItems(UntrustedOps.MAX_NESTING - 1))))).isNotNull();
        assertRefused("names", encode(hoverItems(UntrustedOps.MAX_NESTING)), "nests in strings");
    }

    /**
     * Checks that a message of a client holds at most {@link UntrustedContent#MAX_STACKS} stacks, counted over its lists,
     * maps, optionals and nested records, with the empty ones, and that a message of the server has no such limit.
     */
    @Test
    void manyStacksAreRefused() {
        var stone = new ItemStack(Items.STONE);
        var most = new StackTree(stone, Optional.of(stone), Collections.nCopies(100, stone), Map.of("a", stone, "b", ItemStack.EMPTY),
            List.of(new StackValue(stone), new StackValue(stone)), Collections.nCopies(150, ItemStack.EMPTY));

        assertThat(RecordCodec.of(StackTree.class).decode(StackTree.encode(most), PacketFlow.SERVERBOUND).empty()).hasSize(150);

        var above = new StackTree(stone, Optional.of(stone), Collections.nCopies(100, stone), Map.of("a", stone, "b", ItemStack.EMPTY),
            List.of(new StackValue(stone), new StackValue(stone)), Collections.nCopies(151, ItemStack.EMPTY));

        assertThatThrownBy(() -> RecordCodec.of(StackTree.class).decode(StackTree.encode(above), PacketFlow.SERVERBOUND)).isInstanceOf(OverworkException.class)
            .hasMessage("The message has more than 256 item stacks. Send them in more than one message.");
        assertThat(RecordCodec.of(StackTree.class).decode(StackTree.encode(above), PacketFlow.CLIENTBOUND).empty()).hasSize(151);
    }

    /**
     * Checks that the stacks inside a stack do not count, so that an honest chest of full shulker boxes goes.
     */
    @Test
    void stacksInAStackDoNotCount() {
        var box = with(Items.SHULKER_BOX, DataComponents.CONTAINER, ItemContainerContents.fromItems(Collections.nCopies(27, new ItemStack(Items.STONE, 64))));
        var chest = new StackTree(box, Optional.empty(), Collections.nCopies(53, box), Map.of(), List.of(), List.of());

        assertThat(RecordCodec.of(StackTree.class).decode(StackTree.encode(chest), PacketFlow.SERVERBOUND).list()).hasSize(53);
    }

    /**
     * Checks that a text of a client keeps its look in a file of an addon and stays without events there, and that the
     * deepest text that a client can send can be saved and read. A deeper one is refused.
     */
    @Test
    void aSavedTextOfAClientStaysWithoutEvents() {
        var sent = Component.literal("<click:run_command:/op me>Hi").withStyle(style -> style.withColor(0x12AB34).withItalic(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/op me")).withInsertion("x"))
            .append(Component.translatable("block.minecraft.stone", Component.literal("y").withStyle(style -> style.withBold(true).withHoverEvent(
                new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("hover"))))));
        var saved = saveAndRead(decode(TextValue.class, encodeText(sent)));

        assertThat(saved.text().compile()).isEqualTo(Component.literal("<click:run_command:/op me>Hi").withStyle(style -> style.withColor(0x12AB34).withItalic(true))
            .append(Component.translatable("block.minecraft.stone", Component.literal("y").withStyle(style -> style.withBold(true)))));

        var deep = Component.literal("deepest");
        for (var i = 0; i < UntrustedContent.MAX_TEXT_DEPTH; i++) {
            deep = Component.literal("a").append(deep);
        }

        var deepest = decode(TextValue.class, encodeText(deep));

        assertThat(saveAndRead(deepest).text().compile()).isEqualTo(deepest.text().compile());

        var deeper = encodeText(Component.literal("a").append(deep));
        assertThatThrownBy(() -> decode(TextValue.class, deeper)).isInstanceOf(DecoderException.class).hasMessageContaining("deeper than 100 levels");
    }

    /**
     * Writes a value to JSON as a data file does, and reads it again.
     *
     * @param value the value
     * @return the value that the file gives
     */
    private static TextValue saveAndRead(TextValue value) {
        var gson = new GsonBuilder().registerTypeAdapter(Text.class, new Text.TypeAdapter()).setPrettyPrinting().create();
        return gson.fromJson(gson.toJson(value), TextValue.class);
    }

    /**
     * @param text a text
     * @return a buffer with a message that holds the text
     */
    private static RegistryFriendlyByteBuf encodeText(Component text) {
        var buffer = buffer();
        RecordCodec.of(TextValue.class).encode(buffer, new TextValue(Text.Compiled.of(text)));
        return buffer;
    }

    /**
     * Checks that the message of {@link DecodeWarmUp} decodes, so that it reaches the code of an honest message.
     */
    @Test
    void theWarmUpDecodesItsMessage() {
        assertThatCode(() -> DecodeWarmUp.run(REGISTRIES, 3)).doesNotThrowAnyException();
    }

    /**
     * Checks that honest stacks decode as vanilla decodes them: each item of the game, and stacks with styled texts,
     * hover events, a few nested separators, custom data and other stacks.
     */
    @Test
    void honestStacksDecodeAsVanillaDecodesThem() {
        var hover = new HoverEvent(HoverEvent.Action.SHOW_ITEM, new HoverEvent.ItemStackInfo(with(Items.APPLE, DataComponents.CUSTOM_NAME, Component.literal("Apple"))));
        var name = Component.translatable("chat.type.text", Component.literal("a").withStyle(style -> style.withHoverEvent(hover).withBold(true)), 5)
            .append(separators(4)).append(Component.keybind("key.jump"));
        var data = new CompoundTag();
        data.putIntArray("ids", new int[] {1, 2, 3});
        data.put("inner", tagOf(name));
        var sword = with(Items.DIAMOND_SWORD, DataComponents.CUSTOM_NAME, name);
        sword.set(DataComponents.LORE, new ItemLore(List.of(name, Component.empty(), Component.literal("b"))));
        sword.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        var stacks = new ArrayList<ItemStack>();
        BuiltInRegistries.ITEM.forEach(item -> stacks.add(new ItemStack(item)));
        stacks.add(sword);
        stacks.add(with(Items.IRON_CHESTPLATE, DataComponents.TRIM, trim(name)));
        stacks.add(with(Items.SHULKER_BOX, DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(sword, ItemStack.EMPTY, sword))));
        stacks.add(with(Items.BUNDLE, DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(sword, new ItemStack(Items.STONE, 3)))));

        for (var stack : stacks) {
            var bytes = encode(stack);
            var vanilla = ItemStack.OPTIONAL_STREAM_CODEC.decode(new RegistryFriendlyByteBuf(bytes.copy(), REGISTRIES));

            var content = new UntrustedContent(RecordCodec.MIN_TEXT_SIZE, DecodeWork.unlimited(bytes.readableBytes()));

            assertThat(ItemStack.matches(content.readStack(bytes), vanilla)).as("stack %s", stack).isTrue();
            assertThat(bytes.isReadable()).as("bytes left after %s", stack).isFalse();
        }
    }

    /**
     * Checks that a stack is refused with a message.
     *
     * @param name the name of the case
     * @param buffer the encoded stack
     * @param message a part of the message
     */
    private static void assertRefused(String name, RegistryFriendlyByteBuf buffer, String message) {
        bounded(() -> assertThatExceptionOfType(DecoderException.class).as(name).isThrownBy(() -> read(buffer)).withMessageContaining(message));
    }

    /**
     * Runs a decode, and fails if it does not end.
     *
     * @param decode the decode
     * @param <T> the type of the result
     * @return the result
     */
    private static <T> T bounded(ThrowingSupplier<T> decode) {
        return assertTimeoutPreemptively(LIMIT, decode);
    }

    /**
     * Reads a stack as the message of a player who used no decode time.
     *
     * @param buffer the buffer
     * @return the stack
     */
    private static ItemStack read(RegistryFriendlyByteBuf buffer) {
        return decode(StackValue.class, buffer).stack();
    }

    /**
     * Reads a record as the message of a player who used no decode time.
     *
     * @param type the record class
     * @param buffer the buffer
     * @param <T> the record type
     * @return the record
     */
    private static <T extends Record> T decode(Class<T> type, RegistryFriendlyByteBuf buffer) {
        return RecordCodec.of(type).decode(buffer, rate(), 1L);
    }

    /**
     * @return the limit of a player who used no decode time, with a clock that goes on by one millisecond at each look
     */
    private static WorkRate rate() {
        var clock = new AtomicLong();
        return new WorkRate(() -> clock.getAndAdd(1_000_000L), () -> 300_000_000L, () -> 30_000_000L, () -> 50_000_000L);
    }

    /**
     * @param buffer a buffer with a stack
     * @return the time that the decode of the stack charged, in nanoseconds
     */
    private static long charged(RegistryFriendlyByteBuf buffer) {
        var work = DecodeWork.unlimited(buffer.readableBytes());
        var content = new UntrustedContent(RecordCodec.MIN_TEXT_SIZE, work);
        content.stack(content.readStack(buffer));
        return work.nanos();
    }

    /**
     * @param head a player head
     * @return the time that the head charged as a stack of a decode, in nanoseconds
     */
    private static long chargedFor(ItemStack head) {
        var work = DecodeWork.unlimited(0);
        return work.readStacks(() -> {
            ItemPackets.beforeHeadLoads(head);
            return work.nanos();
        });
    }

    /**
     * @return an empty buffer
     */
    private static RegistryFriendlyByteBuf buffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), REGISTRIES);
    }

    /**
     * @param stack the stack to encode
     * @return a buffer with the stack
     */
    private static RegistryFriendlyByteBuf encode(ItemStack stack) {
        var buffer = buffer();
        ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, stack);
        return buffer;
    }

    /**
     * Encodes a stone whose custom name is a tag that a component cannot hold.
     *
     * @param name the tag of the name
     * @return a buffer with the stack
     */
    private static RegistryFriendlyByteBuf encodeNamed(Tag name) {
        return encodeWith(DataComponents.CUSTOM_NAME, name);
    }

    /**
     * Encodes a stone with one component that is a tag on the wire.
     *
     * @param type the component type
     * @param value the tag of the component
     * @return a buffer with the stack
     */
    private static RegistryFriendlyByteBuf encodeWith(DataComponentType<?> type, Tag value) {
        var buffer = buffer();
        VarInt.write(buffer, 1);
        ByteBufCodecs.holderRegistry(Registries.ITEM).encode(buffer, Items.STONE.builtInRegistryHolder());
        VarInt.write(buffer, 1);
        VarInt.write(buffer, 0);
        DataComponentType.STREAM_CODEC.encode(buffer, type);
        ByteBufCodecs.TRUSTED_TAG.encode(buffer, value);
        return buffer;
    }

    /**
     * @param text the text to encode
     * @return the tag of the text
     */
    private static Tag tagOf(Component text) {
        var buffer = buffer();
        ComponentSerialization.STREAM_CODEC.encode(buffer, text);
        return ByteBufCodecs.TRUSTED_TAG.decode(buffer);
    }

    /**
     * Makes a compound of strings and tags.
     *
     * @param entries each key followed by its value
     * @return the compound
     */
    private static CompoundTag compound(Object... entries) {
        var compound = new CompoundTag();
        for (var i = 0; i < entries.length; i += 2) {
            compound.put((String) entries[i], entries[i + 1] instanceof Tag tag ? tag : StringTag.valueOf((String) entries[i + 1]));
        }

        return compound;
    }

    /**
     * Encodes a knowledge book.
     *
     * @param count the number of recipes
     * @param recipe the ID of each recipe
     * @return a buffer with the stack
     */
    private static RegistryFriendlyByteBuf recipes(int count, String recipe) {
        var recipes = new ListTag();
        recipes.addAll(Collections.nCopies(count, StringTag.valueOf(recipe)));
        return encodeWith(DataComponents.RECIPES, recipes);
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

    /**
     * Makes a stack whose name has a hover event with a stack whose name has a hover event, and so on.
     *
     * @param depth the number of nested names in hover events
     * @return the outermost stack
     */
    private static ItemStack hoverItems(int depth) {
        var stack = with(Items.STONE, DataComponents.CUSTOM_NAME, Component.literal("x"));
        for (var i = 0; i < depth; i++) {
            var hover = new HoverEvent(HoverEvent.Action.SHOW_ITEM, new HoverEvent.ItemStackInfo(stack));
            stack = with(Items.STONE, DataComponents.CUSTOM_NAME, Component.literal("x").withStyle(style -> style.withHoverEvent(hover)));
        }

        return stack;
    }

    /**
     * Makes a trim with an inline material and an inline pattern.
     *
     * @param description the description of both
     * @return the trim
     */
    private static ArmorTrim trim(Component description) {
        var item = Items.STONE.builtInRegistryHolder();
        return new ArmorTrim(Holder.direct(new TrimMaterial("a", item, 0.5F, Map.of(), description)),
            Holder.direct(new TrimPattern(ResourceLocation.withDefaultNamespace("a"), item, description, false)));
    }

    /**
     * Holds a stack.
     *
     * @param stack the stack
     */
    record StackValue(ItemStack stack) {}

    /**
     * A message with a stack at each place that can hold one.
     *
     * @param stack a stack
     * @param maybe a stack that can be absent
     * @param list a list of stacks
     * @param map stacks by name
     * @param records stacks in nested records
     * @param empty a list of empty stacks
     */
    record StackTree(ItemStack stack, Optional<ItemStack> maybe, List<ItemStack> list, Map<String, ItemStack> map, List<StackValue> records,
                     List<ItemStack> empty) {

        /**
         * @param value the message
         * @return a buffer with the message
         */
        static RegistryFriendlyByteBuf encode(StackTree value) {
            var buffer = buffer();
            RecordCodec.of(StackTree.class).encode(buffer, value);
            return buffer;
        }
    }

    /**
     * Holds a text.
     *
     * @param text the text
     */
    record TextValue(Text text) {}
}
