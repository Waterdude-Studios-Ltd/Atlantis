package de.waterdu.atlantis.gametest.network;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.network.internal.RecordCodec;
import de.waterdu.atlantis.util.text.Text;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.StorageDataSource;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.EitherHolder;
import net.minecraft.world.item.InstrumentItem;
import net.minecraft.world.item.Instruments;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.JukeboxPlayable;
import net.minecraft.world.item.JukeboxSongs;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.armortrim.TrimMaterials;
import net.minecraft.world.item.armortrim.TrimPatterns;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.entity.BannerPatterns;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

/**
 * Tests the time limit of serverbound texts and item stacks in {@link RecordCodec} with the registries of the server
 * and the codecs of the loader.
 */
public final class UntrustedWorkGameTest {

    /**
     * The nested separators of the hostile texts. Vanilla needs 2<sup>24</sup> steps for them, which takes seconds on each
     * machine, and not hours, so the test ends also when there is no limit.
     */
    private static final int BOMB_DEPTH = 24;

    /**
     * Prevents instantiation.
     */
    private UntrustedWorkGameTest() {}

    /**
     * Checks that a serverbound text with nested separators decodes without them, and that the decode of a serverbound
     * stack with such a text, also in a stack that it holds, ends because it takes too long, on each loader's codecs.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void nestedSeparatorsDoNotStopTheServer(GameTestHelper helper) {
        var access = helper.getLevel().registryAccess();
        var bomb = separators(BOMB_DEPTH);
        var text = decode(Title.class, access, new Title(Text.Compiled.of(bomb))).text();
        helper.assertValueEqual(text.get(), "", "text with nested separators");

        var named = with(new ItemStack(Items.STONE), DataComponents.CUSTOM_NAME, bomb);
        var stacks = new LinkedHashMap<String, ItemStack>();
        stacks.put("custom name", named);
        stacks.put("container", with(new ItemStack(Items.SHULKER_BOX), DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(named))));
        stacks.put("bundle", with(new ItemStack(Items.BUNDLE), DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(named))));
        stacks.forEach((name, stack) -> {
            try {
                decode(Stack.class, access, new Stack(stack));
                helper.fail("the " + name + " with nested separators was accepted");
            } catch (DecoderException e) {
                helper.assertTrue(String.valueOf(e.getMessage()).contains("too long"), "the " + name + " failed with " + e.getMessage());
            }
        });
        helper.succeed();
    }

    /**
     * Checks that a deep component that is not valid ends because it takes too long. Vanilla writes the whole tag into the
     * text of the exception, and copies the text of each level once for each level around it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void theTextOfAWrongComponentDoesNotStopTheServer(GameTestHelper helper) {
        var name = new CompoundTag();
        name.putByteArray("\u4e00", new byte[1_000_000]);
        for (var i = 0; i < 500; i++) {
            var parent = new CompoundTag();
            parent.put("a", name);
            name = parent;
        }

        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        VarInt.write(buffer, 1);
        ByteBufCodecs.holderRegistry(Registries.ITEM).encode(buffer, Items.STONE.builtInRegistryHolder());
        VarInt.write(buffer, 1);
        VarInt.write(buffer, 0);
        DataComponentType.STREAM_CODEC.encode(buffer, DataComponents.CUSTOM_NAME);
        ByteBufCodecs.TRUSTED_TAG.encode(buffer, name);

        try {
            RecordCodec.of(Stack.class).decodeAsPlayer(buffer);
            helper.fail("the wrong component was accepted");
        } catch (DecoderException e) {
            var message = String.valueOf(e.getMessage());
            helper.assertTrue(message.contains("too long"), "the wrong component failed with " + message.substring(0, Math.min(200, message.length())));
        }

        helper.succeed();
    }

    /**
     * Checks that a serverbound decode gives each item of the game, and stacks whose components use the registries of
     * the server, as vanilla decodes them.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void honestStacksStayTheSame(GameTestHelper helper) {
        var access = helper.getLevel().registryAccess();
        var stacks = new ArrayList<ItemStack>();
        BuiltInRegistries.ITEM.forEach(item -> stacks.add(new ItemStack(item)));

        var sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.enchant(access.lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SHARPNESS), 5);
        var data = new CompoundTag();
        data.putIntArray("ids", new int[] {1, 2, 3});
        with(sword, DataComponents.CUSTOM_DATA, CustomData.of(data));
        with(sword, DataComponents.CUSTOM_NAME, Component.translatable("chat.type.text", Component.literal("a"), 5).append(Component.keybind("key.jump")));
        with(sword, DataComponents.LORE, new ItemLore(List.of(Component.empty(), Component.literal("b").withStyle(style -> style.withBold(true)))));
        stacks.add(sword);
        stacks.add(with(new ItemStack(Items.IRON_CHESTPLATE), DataComponents.TRIM, new ArmorTrim(
            access.lookupOrThrow(Registries.TRIM_MATERIAL).getOrThrow(TrimMaterials.GOLD),
            access.lookupOrThrow(Registries.TRIM_PATTERN).getOrThrow(TrimPatterns.COAST)
        )));
        stacks.add(with(new ItemStack(Items.WHITE_BANNER), DataComponents.BANNER_PATTERNS, new BannerPatternLayers.Builder()
            .add(access.lookupOrThrow(Registries.BANNER_PATTERN).getOrThrow(BannerPatterns.CREEPER), DyeColor.RED)
            .build()
        ));
        stacks.add(PotionContents.createItemStack(Items.POTION, Potions.SWIFTNESS));
        stacks.add(InstrumentItem.create(Items.GOAT_HORN, BuiltInRegistries.INSTRUMENT.getHolderOrThrow(Instruments.PONDER_GOAT_HORN)));
        stacks.add(with(new ItemStack(Items.STONE), DataComponents.JUKEBOX_PLAYABLE, new JukeboxPlayable(new EitherHolder<>(JukeboxSongs.CAT), true)));
        stacks.add(with(new ItemStack(Items.SHULKER_BOX), DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(sword, ItemStack.EMPTY, sword))));
        stacks.add(with(new ItemStack(Items.BUNDLE), DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(sword, new ItemStack(Items.STONE, 3)))));

        for (var stack : stacks) {
            var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), access);
            ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, stack);
            var vanilla = ItemStack.OPTIONAL_STREAM_CODEC.decode(buffer);
            var decoded = decodeWithoutATimeLimit(access, stack);

            helper.assertTrue(ItemStack.matches(decoded, vanilla), "the stack " + vanilla.getComponentsPatch() + " came back as " + decoded.getComponentsPatch());
        }

        helper.succeed();
    }

    /**
     * Encodes a stack and decodes it as a serverbound value. The first decodes of a server are slow, so this has no time
     * limit.
     *
     * @param access the registries
     * @param stack the stack
     * @return the decoded stack
     */
    private static ItemStack decodeWithoutATimeLimit(RegistryAccess access, ItemStack stack) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), access);
        var codec = RecordCodec.of(Stack.class);
        codec.encode(buffer, new Stack(stack));
        return codec.decode(buffer, PacketFlow.SERVERBOUND).stack();
    }

    /**
     * Encodes a record and decodes it as the message of a player.
     *
     * @param type the record class
     * @param access the registries
     * @param value the record
     * @param <T> the record type
     * @return the decoded record
     */
    private static <T extends Record> T decode(Class<T> type, RegistryAccess access, T value) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), access);
        var codec = RecordCodec.of(type);
        codec.encode(buffer, value);
        return codec.decodeAsPlayer(buffer);
    }

    /**
     * Sets a component of a stack.
     *
     * @param stack the stack
     * @param type the component type
     * @param value the component
     * @param <T> the type of the component
     * @return the stack
     */
    private static <T> ItemStack with(ItemStack stack, DataComponentType<T> type, T value) {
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
     * Holds a text.
     *
     * @param text the text
     */
    public record Title(Text text) {}

    /**
     * Holds a stack.
     *
     * @param stack the stack
     */
    public record Stack(ItemStack stack) {}
}
