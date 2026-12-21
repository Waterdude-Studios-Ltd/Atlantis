package de.waterdu.atlantis.gametest.util;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.item.BlockUtils;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.item.ItemBuilder;
import de.waterdu.atlantis.util.item.ItemUtils;
import de.waterdu.atlantis.util.item.PokemonItems;
import de.waterdu.atlantis.util.java.collection.Pair;
import de.waterdu.atlantis.util.level.ConfigurableLevel;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.level.LocalPosition;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/**
 * ItemUtils, ItemBuilder, BlockUtils and ConfigurableItemStack parsing against live registries and a live world.
 */
public final class ItemUtilsGameTest {

    private static final String BATCH = "atlantis_items";
    private static final BlockPos INSIDE = new BlockPos(2, 2, 2);
    private static final BlockPos FLOOR = new BlockPos(2, 1, 2);

    /**
     * Prevents instantiation.
     */
    private ItemUtilsGameTest() {}

    /**
     * Checks that {@link ItemUtils#item} resolves item IDs, and treats air as absent unless {@code airIsNull} is
     * {@code false}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void itemLookupResolvesIdsAndTreatsAirAsAbsent(GameTestHelper helper) {
        helper.assertTrue(ItemUtils.item("minecraft:diamond") == Items.DIAMOND, "diamond not found");
        helper.assertTrue(ItemUtils.item(ResourceLocation.withDefaultNamespace("stone")) == Items.STONE, "stone not found");
        helper.assertTrue(ItemUtils.item("minecraft:air") == null, "air is not absent by default");
        helper.assertTrue(ItemUtils.item("minecraft:air", false) == Items.AIR, "air not found with airIsNull=false");
        helper.assertValueEqual(ItemUtils.id(Items.DIAMOND), "minecraft:diamond", "item id");
        helper.succeed();
    }

    /**
     * Checks that every item of {@link PokemonItems} gives its fallback on a server without a Pokémon mod, as an item,
     * a stack and a configurable stack.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void pokemonItemsGiveTheirFallbacksWithoutAPokemonMod(GameTestHelper helper) {
        for (var item : PokemonItems.all()) {
            var fallback = ItemUtils.item(item.fallback());
            helper.assertTrue(fallback != null, "fallback not registered: " + item);
            helper.assertTrue(item.isFallback(), "not the fallback: " + item);
            helper.assertTrue(item.item() == fallback, "item is not the fallback: " + item);
            helper.assertTrue(item.stack().is(fallback), "stack is not the fallback: " + item);
            helper.assertTrue(item.configurable().stack().is(fallback), "configurable stack is not the fallback: " + item);
        }

        helper.succeed();
    }

    /**
     * Checks that the block lookups of {@link BlockUtils} resolve block IDs, and treat air as absent unless
     * {@code airIsNull} is {@code false}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void blockLookupResolvesIdsAndTreatsAirAsAbsent(GameTestHelper helper) {
        helper.assertTrue(BlockUtils.getBlock("minecraft:gold_block") == Blocks.GOLD_BLOCK, "BlockUtils: gold block not found");
        helper.assertTrue(BlockUtils.getBlock("minecraft:air") == null, "BlockUtils: air is not absent by default");
        helper.assertTrue(BlockUtils.getBlock("minecraft:air", false) == Blocks.AIR, "BlockUtils: air not found with airIsNull=false");
        helper.assertValueEqual(ItemUtils.id(Blocks.STONE), "minecraft:stone", "block id");
        helper.succeed();
    }

    /**
     * Checks that the item and block lookups return nothing for unknown IDs, also when {@code airIsNull} is
     * {@code false}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void unknownIdsAreAbsentEvenWhenAirIsAllowed(GameTestHelper helper) {
        var missing = "atlantis_test:missing";
        helper.assertTrue(ItemUtils.item(missing) == null, "unknown item found");
        helper.assertTrue(ItemUtils.item(missing, false) == null, "unknown item found with airIsNull=false");
        helper.assertTrue(BlockUtils.getBlock(missing, false) == null, "BlockUtils: unknown block found with airIsNull=false");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#setDisplayName} changes the name of a stack.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void setDisplayNameRenamesTheStack(GameTestHelper helper) {
        var stack = new ItemStack(Items.PAPER);

        ItemUtils.setDisplayName(stack, "Shiny Paper");

        helper.assertValueEqual(stack.getHoverName().getString(), "Shiny Paper", "display name");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#setDisplayName} replaces a custom name that the stack already has.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void setDisplayNameReplacesAnExistingCustomName(GameTestHelper helper) {
        var stack = new ItemStack(Items.PAPER);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("Anvil Name"));

        ItemUtils.setDisplayName(stack, "New Name");

        helper.assertValueEqual(stack.getHoverName().getString(), "New Name", "display name");
        helper.succeed();
    }

    /**
     * Checks that the lore methods of {@link ItemUtils} set, add and prepend lines, with arrays and with collections.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void loreCanBeSetAddedAndPrepended(GameTestHelper helper) {
        var stack = new ItemStack(Items.PAPER);

        ItemUtils.setDisplayLore(stack, "A", "B");
        helper.assertValueEqual(lore(stack), List.of("A", "B"), "lore after set");

        ItemUtils.addDisplayLore(stack, "C");
        helper.assertValueEqual(lore(stack), List.of("A", "B", "C"), "lore after add");

        ItemUtils.prependDisplayLore(stack, "Z");
        helper.assertValueEqual(lore(stack), List.of("Z", "A", "B", "C"), "lore after prepend");

        ItemUtils.addDisplayLore(stack, List.of("D", "E"));
        ItemUtils.prependDisplayLore(stack, List.of("Y"));
        helper.assertValueEqual(lore(stack), List.of("Y", "Z", "A", "B", "C", "D", "E"), "lore after collection add and prepend");

        ItemUtils.setDisplayLore(stack, List.of("Only"));
        helper.assertValueEqual(lore(stack), List.of("Only"), "lore after collection set");
        helper.succeed();
    }

    /**
     * Checks that enchantments can be added, removed one at a time and cleared.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void enchantmentsCanBeAddedRemovedAndCleared(GameTestHelper helper) {
        var sharpness = enchantment(helper, Enchantments.SHARPNESS);
        var knockback = enchantment(helper, Enchantments.KNOCKBACK);
        var stack = new ItemStack(Items.DIAMOND_SWORD);

        ItemUtils.addEnchantment(stack, sharpness, 3);
        ItemUtils.addEnchantment(stack, knockback, 1);
        helper.assertTrue(ItemUtils.hasEnchantment(stack, sharpness), "sharpness missing");
        helper.assertTrue(ItemUtils.hasEnchantment(stack, knockback), "knockback missing");
        helper.assertValueEqual(ItemUtils.getEnchantments(stack).getLevel(sharpness), 3, "sharpness level");

        ItemUtils.removeEnchantments(stack, sharpness);
        helper.assertFalse(ItemUtils.hasEnchantment(stack, sharpness), "sharpness not removed");
        helper.assertTrue(ItemUtils.hasEnchantment(stack, knockback), "knockback removed with sharpness");

        ItemUtils.clearEnchantments(stack);
        helper.assertFalse(ItemUtils.hasEnchantment(stack, knockback), "knockback not cleared");
        helper.assertTrue(ItemUtils.getEnchantments(stack).isEmpty(), "enchantments not cleared");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#setEnchantments} replaces the Infinity enchantment that
     * {@link ItemUtils#addDummyEnchantment} adds.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void setEnchantmentsReplacesTheDummyEnchantment(GameTestHelper helper) {
        var infinity = enchantment(helper, Enchantments.INFINITY);
        var sharpness = enchantment(helper, Enchantments.SHARPNESS);
        var stack = new ItemStack(Items.BOW);

        ItemUtils.addDummyEnchantment(stack);
        helper.assertTrue(ItemUtils.hasEnchantment(stack, infinity), "dummy enchantment missing");

        var replacement = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        replacement.set(sharpness, 2);
        ItemUtils.setEnchantments(stack, replacement.toImmutable());

        helper.assertFalse(ItemUtils.hasEnchantment(stack, infinity), "dummy enchantment not replaced");
        helper.assertValueEqual(ItemUtils.getEnchantments(stack).getLevel(sharpness), 2, "sharpness level");
        helper.succeed();
    }

    /**
     * Checks that the glint override can make a stack glow, hide the glint of an enchanted stack, and be removed.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void glowCanBeAppliedHiddenAndRemoved(GameTestHelper helper) {
        var stack = new ItemStack(Items.DIAMOND_SWORD);
        helper.assertFalse(stack.hasFoil(), "plain sword glows");

        ItemUtils.applyGlow(stack);
        helper.assertTrue(stack.hasFoil(), "applyGlow did not make the stack glow");

        ItemUtils.addEnchantment(stack, enchantment(helper, Enchantments.SHARPNESS), 1);
        ItemUtils.hideGlow(stack);
        helper.assertFalse(stack.hasFoil(), "hideGlow did not hide the enchantment glint");

        ItemUtils.removeGlow(stack);
        helper.assertFalse(stack.has(DataComponents.ENCHANTMENT_GLINT_OVERRIDE), "glint override not removed");
        helper.assertTrue(stack.hasFoil(), "enchanted stack lost its natural glint");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#hideTooltips} hides the attribute modifiers and the additional tooltip but not the
     * whole tooltip, and that {@link ItemUtils#hideAllTooltips} hides the whole tooltip.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void hideTooltipsHidesAttributesAndAdditionalTooltips(GameTestHelper helper) {
        var stack = new ItemStack(Items.DIAMOND_SWORD);

        ItemUtils.hideTooltips(stack);

        var modifiers = stack.get(DataComponents.ATTRIBUTE_MODIFIERS);
        helper.assertTrue(modifiers != null && !modifiers.showInTooltip(), "attribute modifiers still shown");
        helper.assertTrue(stack.has(DataComponents.HIDE_ADDITIONAL_TOOLTIP), "additional tooltip not hidden");
        helper.assertFalse(stack.has(DataComponents.HIDE_TOOLTIP), "whole tooltip hidden");

        ItemUtils.hideAllTooltips(stack);
        helper.assertTrue(stack.has(DataComponents.HIDE_TOOLTIP), "whole tooltip not hidden");
        helper.succeed();
    }

    /**
     * Checks that custom model data can be set, read and removed, and that it reads as {@code -1} when absent.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void customModelDataCanBeSetReadAndRemoved(GameTestHelper helper) {
        var stack = new ItemStack(Items.PAPER);
        helper.assertValueEqual(ItemUtils.getCustomModelData(stack), -1, "custom model data before set");

        ItemUtils.setCustomModelData(stack, 42);
        helper.assertValueEqual(ItemUtils.getCustomModelData(stack), 42, "custom model data after set");

        ItemUtils.removeCustomModelData(stack);
        helper.assertValueEqual(ItemUtils.getCustomModelData(stack), -1, "custom model data after remove");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#tag} writes a value to the custom data of a stack.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void tagWritesCustomData(GameTestHelper helper) {
        var stack = new ItemStack(Items.PAPER);
        helper.assertFalse(ItemUtils.hasTag(stack, "atlantis_test"), "fresh stack has the tag");

        ItemUtils.tag(stack, tag -> tag.putInt("atlantis_test", 4));

        helper.assertTrue(ItemUtils.hasTag(stack, "atlantis_test"), "tag not written");
        helper.assertValueEqual(ItemUtils.tag(stack).copyTag().getInt("atlantis_test"), 4, "tag value");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#tag} stores empty custom data on a stack that has none.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void tagCreatesEmptyCustomDataWhenAbsent(GameTestHelper helper) {
        var stack = new ItemStack(Items.PAPER);
        helper.assertFalse(stack.has(DataComponents.CUSTOM_DATA), "fresh stack has custom data");

        var data = ItemUtils.tag(stack);

        helper.assertTrue(data.isEmpty(), "created custom data is not empty");
        helper.assertTrue(stack.has(DataComponents.CUSTOM_DATA), "custom data not stored on the stack");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#computeIfAbsent} sets a component only when the stack does not have it.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void computeIfAbsentOnlySetsMissingComponents(GameTestHelper helper) {
        var stack = new ItemStack(Items.PAPER);

        var first = ItemUtils.computeIfAbsent(stack, DataComponents.CUSTOM_MODEL_DATA, () -> new CustomModelData(3));
        var second = ItemUtils.computeIfAbsent(stack, DataComponents.CUSTOM_MODEL_DATA, () -> new CustomModelData(9));

        helper.assertValueEqual(first.value(), 3, "computed value");
        helper.assertValueEqual(second.value(), 3, "present value");
        helper.assertValueEqual(ItemUtils.getCustomModelData(stack), 3, "stored value");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#giveOrElse} gives the stack and does not run the fallback when the inventory has
     * room.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void giveOrElseGivesWhenThereIsRoom(GameTestHelper helper) {
        var player = player(helper);
        var refused = new AtomicReference<ItemStack>();

        var given = ItemUtils.giveOrElse(player, new ItemStack(Items.EMERALD, 3), refused::set);

        helper.assertTrue(given, "giveOrElse reported a failure");
        helper.assertTrue(refused.get() == null, "orElse ran although there was room");
        helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD), 3, "emeralds in the inventory");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#giveOrElse} passes the full stack to the fallback when the inventory is full.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void giveOrElseRunsOrElseWhenTheInventoryIsFull(GameTestHelper helper) {
        var player = player(helper);
        fill(player);

        var refused = new AtomicReference<ItemStack>();
        var given = ItemUtils.giveOrElse(player, new ItemStack(Items.EMERALD, 3), refused::set);

        helper.assertFalse(given, "giveOrElse reported success into a full inventory");
        helper.assertTrue(refused.get() != null && refused.get().is(Items.EMERALD), "orElse did not receive the stack");
        helper.assertValueEqual(refused.get().getCount(), 3, "refused count");
        helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD), 0, "emeralds in the inventory");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#giveOrDrop} fills the inventory as far as possible and drops the remainder.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void giveOrDropDropsTheRemainderOfAPartialGive(GameTestHelper helper) {
        var player = player(helper);
        fill(player);
        player.getInventory().items.set(0, new ItemStack(Items.DIAMOND, 60));
        var dropped = new AtomicReference<ItemEntity>();

        var given = ItemUtils.giveOrDrop(player, new ItemStack(Items.DIAMOND, 10), stack -> {}, dropped::set);

        helper.assertFalse(given, "giveOrDrop reported a complete give");
        helper.assertValueEqual(player.getInventory().items.getFirst().getCount(), 64, "diamonds given");
        helper.assertTrue(dropped.get() != null, "remainder was not dropped");
        helper.assertTrue(dropped.get().getItem().is(Items.DIAMOND), "dropped item is not a diamond");
        helper.assertValueEqual(dropped.get().getItem().getCount(), 6, "dropped count");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#drop} creates an item entity, passes it to the modifier and adds it to the level.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void dropSpawnsAnItemEntity(GameTestHelper helper) {
        var at = helper.absoluteVec(Vec3.atBottomCenterOf(INSIDE));
        var position = LevelPosition.of(ConfigurableLevel.of(helper.getLevel()), new LocalPosition(at.x, at.y, at.z));
        var modified = new AtomicReference<ItemEntity>();

        var entities = ItemUtils.drop(new ItemStack(Items.EMERALD, 2), position, modified::set);

        helper.assertValueEqual(entities.size(), 1, "number of item entities");
        var entity = entities.getFirst();
        helper.assertTrue(modified.get() == entity, "modifier did not receive the entity");
        helper.assertValueEqual(entity.getItem().getCount(), 2, "dropped count");
        helper.succeedWhen(() -> {
            helper.assertTrue(helper.getLevel().getEntity(entity.getUUID()) == entity, "item entity not in the level");
            helper.assertItemEntityPresent(Items.EMERALD, INSIDE, 1.0);
        });
    }

    /**
     * Checks that {@link ItemBuilder} applies every property it sets to the built stack.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void builderBuildsAFullyConfiguredStack(GameTestHelper helper) {
        var sharpness = enchantment(helper, Enchantments.SHARPNESS);
        var tag = new CompoundTag();
        tag.putBoolean("atlantis_test", true);

        var stack = ItemBuilder.builder(Items.DIAMOND)
                .count(5)
                .name("Gem")
                .lore("First")
                .addLore("Second")
                .glow()
                .enchantment(sharpness, 2)
                .customModelData(11)
                .tag(tag)
                .component(DataComponents.RARITY, Rarity.EPIC)
                .buildAsStack();

        helper.assertTrue(stack.is(Items.DIAMOND), "wrong item");
        helper.assertValueEqual(stack.getCount(), 5, "count");
        helper.assertValueEqual(stack.getHoverName().getString(), "Gem", "name");
        helper.assertValueEqual(lore(stack), List.of("First", "Second"), "lore");
        helper.assertTrue(stack.hasFoil(), "no glow");
        helper.assertValueEqual(ItemUtils.getEnchantments(stack).getLevel(sharpness), 2, "sharpness level");
        helper.assertValueEqual(ItemUtils.getCustomModelData(stack), 11, "custom model data");
        helper.assertTrue(ItemUtils.hasTag(stack, "atlantis_test"), "tag missing");
        helper.assertValueEqual(stack.get(DataComponents.RARITY), Rarity.EPIC, "rarity");
        helper.succeed();
    }

    /**
     * Checks that a builder made without a stack builds a stack of one of the item it is given.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void emptyBuilderTakesTheItem(GameTestHelper helper) {
        var stack = ItemBuilder.builder().item(Items.DIAMOND).buildAsStack();

        helper.assertTrue(stack.is(Items.DIAMOND), "builder without a stack did not take the item");
        helper.assertValueEqual(stack.getCount(), 1, "count");
        helper.succeed();
    }

    /**
     * Checks that an attribute modifier without a slot group applies in any slot, and that the stack can be encoded.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void attributeWithoutASlotAppliesInAnySlot(GameTestHelper helper) {
        var modifier = new AttributeModifier(ResourceLocation.fromNamespaceAndPath("atlantis_test", "speed"), 0.5, AttributeModifier.Operation.ADD_VALUE);
        var stack = ItemBuilder.builder(Items.DIAMOND).attribute(Attributes.MOVEMENT_SPEED, modifier).buildAsStack();

        var entry = stack.get(DataComponents.ATTRIBUTE_MODIFIERS).modifiers().getFirst();
        helper.assertValueEqual(entry.slot(), EquipmentSlotGroup.ANY, "slot group");
        helper.assertTrue(ItemStack.CODEC.encodeStart(helper.getLevel().registryAccess().createSerializationContext(NbtOps.INSTANCE), stack).isSuccess(), "the stack cannot be encoded");
        helper.succeed();
    }

    /**
     * Checks that the methods of a builder without a stack, of a builder of an unknown item and of a builder of the
     * shared empty stack do not throw, and do not change the shared empty stack.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void emptyBuilderMethodsDoNotThrow(GameTestHelper helper) {
        ItemBuilder.builder().name("name").glow().buildAsStack();
        ItemBuilder.builder("atlantis_test:not_an_item").name("name").tag(tag -> tag.putInt("value", 1)).buildAsStack();
        ItemBuilder.builder(ItemStack.EMPTY).name("name").buildAsStack();
        ItemBuilder.builder(Items.DIAMOND).stack(ItemStack.EMPTY).name("name").buildAsStack();

        helper.assertTrue(ItemStack.EMPTY.rawComponentsPatch().isEmpty(), "the shared empty stack changed: " + ItemStack.EMPTY.rawComponentsPatch());
        helper.succeed();
    }

    /**
     * Checks that removing the last value from the custom data removes the component, so the stack stacks with a plain
     * stack of its item again.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void emptiedCustomDataIsRemoved(GameTestHelper helper) {
        var stack = new ItemStack(Items.DIAMOND);
        ItemUtils.tag(stack, tag -> tag.putInt("value", 1));
        ItemUtils.tag(stack, tag -> tag.remove("value"));
        var built = ItemBuilder.builder(Items.DIAMOND).tag(new CompoundTag()).buildAsStack();

        helper.assertFalse(stack.has(DataComponents.CUSTOM_DATA), "custom data of ItemUtils.tag");
        helper.assertFalse(built.has(DataComponents.CUSTOM_DATA), "custom data of ItemBuilder.tag");
        helper.assertTrue(ItemStack.isSameItemSameComponents(stack, new ItemStack(Items.DIAMOND)), "the stack does not stack with a plain diamond");
        helper.succeed();
    }

    /**
     * Checks that item strings made from stacks keep enchantments, removed default components and names with braces.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void itemStringsRoundTripRegistryComponents(GameTestHelper helper) {
        var sharpness = helper.getLevel().registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.SHARPNESS);
        var sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.enchant(sharpness, 3);
        var apple = new ItemStack(Items.APPLE);
        apple.remove(DataComponents.FOOD);
        var named = ItemBuilder.builder(Items.DIAMOND).name("Smile :}").buildAsStack();

        var swordCopy = ConfigurableItemStack.of(sword).newStack();
        var appleCopy = ConfigurableItemStack.of(apple).newStack();
        var namedCopy = ConfigurableItemStack.of(named).newStack();

        helper.assertValueEqual(EnchantmentHelper.getItemEnchantmentLevel(sharpness, swordCopy), 3, "sharpness level of the copy");
        helper.assertFalse(appleCopy.has(DataComponents.FOOD), "the copy of the apple has food again");
        helper.assertTrue(ItemStack.isSameItemSameComponents(named, namedCopy), "the copy of the named stack differs");
        helper.succeed();
    }

    /**
     * Checks that the values of item string words keep their colons, and that lore turns {@code _} into spaces.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void itemStringValuesKeepTheirColons(GameTestHelper helper) {
        var stack = ConfigurableItemStack.of("minecraft:paper name:%player:name% lore:Price:_5").stack();

        helper.assertValueEqual(stack.get(DataComponents.ITEM_NAME).getString(), "%player:name%", "name");
        helper.assertValueEqual(stack.get(DataComponents.LORE).lines().getFirst().getString(), "Price: 5", "lore");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemBuilder#item(net.minecraft.world.level.ItemLike)} keeps the name and count that were set
     * on the empty stack of {@link ItemBuilder#builder()}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void itemKeepsWhatTheEmptyBuilderSet(GameTestHelper helper) {
        var stack = ItemBuilder.builder().name("A").count(3).item(Items.DIAMOND).buildAsStack();

        helper.assertValueEqual(stack.getCount(), 3, "count");
        helper.assertValueEqual(stack.get(DataComponents.ITEM_NAME).getString(), "A", "name");
        helper.succeed();
    }

    /**
     * Checks that item string words that start with {@code x} or {@code #} reach their processor when they are not a
     * count or a damage, and that equal item strings have equal hash codes.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void itemStringWordsReachTheirProcessors(GameTestHelper helper) {
        var stack = ConfigurableItemStack.of("minecraft:diamond x3 x_offset:5").stack();

        helper.assertValueEqual(stack.getCount(), 3, "count");
        helper.assertValueEqual(ConfigurableItemStack.of("minecraft:Diamond").hashCode(), ConfigurableItemStack.of("minecraft:diamond").hashCode(), "hash codes of equal item strings");
        helper.succeed();
    }

    /**
     * Checks that {@link ItemBuilder#giveOrDrop} gives the built stack to the player.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void builderGiveOrDropGivesTheStack(GameTestHelper helper) {
        var player = player(helper);

        var given = ItemBuilder.builder(Items.EMERALD).count(3).giveOrDrop(player);

        helper.assertTrue(given, "giveOrDrop reported a failure");
        helper.assertValueEqual(player.getInventory().countItem(Items.EMERALD), 3, "emeralds in the inventory");
        helper.succeed();
    }

    /**
     * Checks that every enchantment method works on the stored enchantments of an enchanted book.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void enchantmentMethodsWorkOnBooks(GameTestHelper helper) {
        var book = new ItemStack(Items.ENCHANTED_BOOK);
        var sharpness = helper.getLevel().registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.SHARPNESS);

        ItemUtils.addEnchantment(book, sharpness, 2);

        helper.assertTrue(ItemUtils.hasEnchantment(book, sharpness), "hasEnchantment on a book");
        helper.assertValueEqual(ItemUtils.getEnchantments(book).getLevel(sharpness), 2, "level on a book");
        ItemUtils.clearEnchantments(book);
        helper.assertFalse(ItemUtils.hasEnchantment(book, sharpness), "clearEnchantments on a book");
        helper.succeed();
    }

    /**
     * Checks that {@code onGive} of {@link ItemUtils#giveOrDrop} gets the stack as it was before the give.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void giveOrDropPassesTheGivenStackToOnGive(GameTestHelper helper) {
        var player = player(helper);
        var given = new AtomicReference<ItemStack>();

        helper.assertTrue(ItemUtils.giveOrDrop(player, new ItemStack(Items.DIAMOND, 3), given::set, entity -> {}), "giveOrDrop did not give the stack");

        helper.assertTrue(given.get() != null && given.get().is(Items.DIAMOND), "onGive did not get diamonds");
        helper.assertValueEqual(given.get().getCount(), 3, "count of the stack in onGive");
        helper.succeed();
    }

    /**
     * Checks that {@link BlockUtils#setBlock} with {@code ifAir} places a block into air.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void setBlockPlacesIntoAir(GameTestHelper helper) {
        var player = player(helper);

        var placed = BlockUtils.setBlock(player, helper.absolutePos(INSIDE), Blocks.GOLD_BLOCK.defaultBlockState(), true);

        helper.assertTrue(placed, "setBlock reported a failure");
        helper.assertBlockPresent(Blocks.GOLD_BLOCK, INSIDE);
        helper.succeed();
    }

    /**
     * Checks that {@link BlockUtils#setBlock} with {@code ifAir} does not replace a solid block.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void setBlockIfAirLeavesOccupiedPositions(GameTestHelper helper) {
        var player = player(helper);

        var placed = BlockUtils.setBlock(player, helper.absolutePos(FLOOR), Blocks.GOLD_BLOCK.defaultBlockState(), true);

        helper.assertFalse(placed, "setBlock replaced a solid block with ifAir");
        helper.assertBlockPresent(Blocks.STONE, FLOOR);
        helper.succeed();
    }

    /**
     * Checks that {@link BlockUtils#setBlock} without {@code ifAir} replaces a block.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void setBlockReplacesWithoutIfAir(GameTestHelper helper) {
        var player = player(helper);
        helper.setBlock(INSIDE, Blocks.DIRT);

        var placed = BlockUtils.setBlock(player, helper.absolutePos(INSIDE), Blocks.GOLD_BLOCK.defaultBlockState(), false);

        helper.assertTrue(placed, "setBlock reported a failure");
        helper.assertBlockPresent(Blocks.GOLD_BLOCK, INSIDE);
        helper.succeed();
    }

    /**
     * Checks that a {@link UEvent#BLOCK_PLACE} listener can stop {@link BlockUtils#setBlock}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void aBlockPlaceListenerCanStopSetBlock(GameTestHelper helper) {
        var player = player(helper);
        var pos = helper.absolutePos(INSIDE);
        Mods.modLoader().event(UEvent.BLOCK_PLACE).listen(payload -> payload.pos().equals(pos) ? InteractionResult.FAIL : InteractionResult.PASS);

        var placed = BlockUtils.setBlock(player, pos, Blocks.GOLD_BLOCK.defaultBlockState(), true);

        helper.assertFalse(placed, "setBlock ignored the cancellation");
        helper.assertBlockPresent(Blocks.AIR, INSIDE);
        helper.succeed();
    }

    /**
     * Checks that an {@link UEvent#ENTITY_DESTROY_BLOCK} listener can stop {@link BlockUtils#removeBlock}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void anEntityDestroyBlockListenerCanStopRemoveBlock(GameTestHelper helper) {
        var player = player(helper);
        helper.setBlock(INSIDE, Blocks.DIRT);
        var pos = helper.absolutePos(INSIDE);
        Mods.modLoader().event(UEvent.ENTITY_DESTROY_BLOCK).listen(payload -> payload.pos().equals(pos) ? InteractionResult.FAIL : InteractionResult.PASS);

        var removed = BlockUtils.removeBlock(player, pos);

        helper.assertFalse(removed, "removeBlock ignored the cancellation");
        helper.assertBlockPresent(Blocks.DIRT, INSIDE);
        helper.succeed();
    }

    /**
     * Checks that {@link UEvent#AFTER_BLOCK_BREAK} fires with the old state after {@link BlockUtils#removeBlock}.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void afterBlockBreakFiresAfterRemoveBlock(GameTestHelper helper) {
        var player = player(helper);
        helper.setBlock(INSIDE, Blocks.DIRT);
        var pos = helper.absolutePos(INSIDE);
        var broken = new AtomicReference<BlockState>();
        Mods.modLoader().event(UEvent.AFTER_BLOCK_BREAK).listen(payload -> {
            if (payload.pos().equals(pos)) {
                broken.set(payload.state());
            }
            return InteractionResult.PASS;
        });

        helper.assertTrue(BlockUtils.removeBlock(player, pos), "removeBlock reported a failure");

        helper.assertTrue(broken.get() != null && broken.get().is(Blocks.DIRT), "AFTER_BLOCK_BREAK did not fire with dirt");
        helper.succeed();
    }

    /**
     * Checks that the player may place and remove at a position, and that {@link BlockUtils#removeBlock} breaks dirt.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void removeBlockBreaksTheBlock(GameTestHelper helper) {
        var player = player(helper);
        helper.setBlock(INSIDE, Blocks.DIRT);
        var pos = helper.absolutePos(INSIDE);

        helper.assertTrue(BlockUtils.canPlaceBlock(player, pos), "player may not place");
        helper.assertTrue(BlockUtils.canRemoveBlock(player, pos), "player may not remove dirt");
        var removed = BlockUtils.removeBlock(player, pos);

        helper.assertTrue(removed, "removeBlock reported a failure");
        helper.assertBlockPresent(Blocks.AIR, INSIDE);
        helper.succeed();
    }

    /**
     * Checks that {@link BlockUtils#removeBlock} breaks stone, which needs a tool for drops, without a tool.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void removeBlockBreaksBlocksThatNeedAToolForDrops(GameTestHelper helper) {
        var player = player(helper);
        helper.setBlock(INSIDE, Blocks.STONE);
        var pos = helper.absolutePos(INSIDE);

        helper.assertTrue(BlockUtils.canRemoveBlock(player, pos), "player may not remove stone");
        var removed = BlockUtils.removeBlock(player, pos);

        helper.assertTrue(removed, "removeBlock reported a failure");
        helper.assertBlockPresent(Blocks.AIR, INSIDE);
        helper.succeed();
    }

    /**
     * Checks that {@link ConfigurableItemStack} parses the default count, the {@code x} and bare count shorthands and
     * the {@code count} processor.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void parsesCountShorthands(GameTestHelper helper) {
        helper.assertValueEqual(ConfigurableItemStack.of("minecraft:diamond").newStack().getCount(), 1, "default count");
        helper.assertValueEqual(ConfigurableItemStack.of("minecraft:diamond x3").newStack().getCount(), 3, "x count");
        helper.assertValueEqual(ConfigurableItemStack.of("minecraft:diamond 5").newStack().getCount(), 5, "bare count");
        helper.assertValueEqual(ConfigurableItemStack.of("minecraft:diamond count:7").newStack().getCount(), 7, "count processor");
        helper.succeed();
    }

    /**
     * Checks that {@link ConfigurableItemStack} parses damage with {@code #} and with the {@code damage} processor.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void parsesDamage(GameTestHelper helper) {
        helper.assertValueEqual(ConfigurableItemStack.of("minecraft:diamond_sword #10").newStack().getDamageValue(), 10, "# damage");
        helper.assertValueEqual(ConfigurableItemStack.of("minecraft:diamond_sword damage:4").newStack().getDamageValue(), 4, "damage processor");
        helper.succeed();
    }

    /**
     * Checks that {@link ConfigurableItemStack} applies the built-in enchantment, glow, name, model and lore
     * processors.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void parsesBuiltInProcessors(GameTestHelper helper) {
        var sharpness = enchantment(helper, Enchantments.SHARPNESS);
        var knockback = enchantment(helper, Enchantments.KNOCKBACK);

        var stack = ConfigurableItemStack.of("minecraft:diamond_sword enchantment:sharpness-3 enchantment:minecraft:knockback-2 glow name:Big_Sword model:7 lore:Line").newStack();

        helper.assertTrue(stack.is(Items.DIAMOND_SWORD), "wrong item");
        helper.assertValueEqual(ItemUtils.getEnchantments(stack).getLevel(sharpness), 3, "sharpness level");
        helper.assertValueEqual(ItemUtils.getEnchantments(stack).getLevel(knockback), 2, "knockback level");
        helper.assertValueEqual(stack.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE), Boolean.TRUE, "glint override");
        helper.assertValueEqual(stack.getHoverName().getString(), "Big Sword", "name");
        helper.assertValueEqual(ItemUtils.getCustomModelData(stack), 7, "custom model data");
        helper.assertValueEqual(lore(stack), List.of("Line"), "lore");
        helper.succeed();
    }

    /**
     * Checks that {@link ConfigurableItemStack} parses a component object after a space and directly after the ID.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void parsesFlatComponents(GameTestHelper helper) {
        var spaced = ConfigurableItemStack.of("minecraft:diamond {\"minecraft:custom_model_data\":5}").newStack();
        var attached = ConfigurableItemStack.of("minecraft:diamond{\"minecraft:custom_model_data\":6}").newStack();

        helper.assertValueEqual(ItemUtils.getCustomModelData(spaced), 5, "custom model data after a space");
        helper.assertValueEqual(ItemUtils.getCustomModelData(attached), 6, "custom model data attached to the id");
        helper.succeed();
    }

    /**
     * Checks that {@link ConfigurableItemStack} parses a count together with a component that holds a nested object.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void parsesNestedComponents(GameTestHelper helper) {
        var stack = ConfigurableItemStack.of("minecraft:diamond x2 {\"minecraft:custom_data\":{atlantis_test:1b}}").newStack();

        helper.assertTrue(stack.is(Items.DIAMOND), "wrong item");
        helper.assertValueEqual(stack.getCount(), 2, "count");
        helper.assertTrue(ItemUtils.hasTag(stack, "atlantis_test"), "nested custom data not applied");
        helper.succeed();
    }

    /**
     * Checks that a {@link ConfigurableItemStack} made from a stack creates a stack that matches the original.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void ofItemStackRoundTrips(GameTestHelper helper) {
        var original = ItemBuilder.builder(Items.DIAMOND).count(3).name("Gem").customModelData(8).buildAsStack();

        var parsed = ConfigurableItemStack.of(original).newStack();

        helper.assertTrue(ItemStack.matches(original, parsed), "round trip changed the stack: " + parsed + " " + parsed.getComponentsPatch());
        helper.succeed();
    }

    /**
     * Checks that an unknown item ID parses to an empty stack.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void unknownItemParsesToAir(GameTestHelper helper) {
        var stack = ConfigurableItemStack.of("atlantis_test:missing_item x3").newStack();

        helper.assertTrue(stack.isEmpty(), "unknown item did not parse to an empty stack");
        helper.succeed();
    }

    /**
     * Checks that a registered preprocessor and a registered processor apply when a stack is parsed, and that the
     * remaining arguments still parse.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void registeredPreprocessorAndProcessorAreApplied(GameTestHelper helper) {
        ConfigurableItemStack.Preprocessor.register("#atlantis_gametest", (full, args) ->
                Pair.of(new ItemStack(Items.EMERALD), Arrays.copyOfRange(args, 1, args.length)));
        ConfigurableItemStack.Processor.register("atlantis_gametest_rarity", (kv, stack) ->
                stack.set(DataComponents.RARITY, Rarity.valueOf(kv[1].toUpperCase(Locale.ROOT))));

        var stack = ConfigurableItemStack.of("#atlantis_gametest atlantis_gametest_rarity:epic x4").newStack();

        helper.assertTrue(stack.is(Items.EMERALD), "preprocessor result not used");
        helper.assertValueEqual(stack.get(DataComponents.RARITY), Rarity.EPIC, "processor not applied");
        helper.assertValueEqual(stack.getCount(), 4, "remaining arguments not parsed");
        helper.succeed();
    }

    /**
     * Checks that {@link ConfigurableItemStack#matches} compares items, stacks with their counts and strings without
     * case, and that {@link ConfigurableItemStack#newStack} returns a copy.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void matchesItemsStacksAndStrings(GameTestHelper helper) {
        var configurable = ConfigurableItemStack.of("minecraft:diamond x2");

        var copy = configurable.newStack();
        copy.setCount(1);

        helper.assertTrue(configurable.matches(Items.DIAMOND), "does not match its item");
        helper.assertFalse(configurable.matches(Items.EMERALD), "matches another item");
        helper.assertTrue(configurable.matches(configurable.newStack()), "does not match its own stack");
        helper.assertFalse(configurable.matches(copy), "matches a stack with another count");
        helper.assertTrue(configurable.matches("MINECRAFT:DIAMOND X2"), "does not match its string ignoring case");
        helper.assertValueEqual(configurable.stack().getCount(), 2, "newStack shares state with the parsed stack");
        helper.assertTrue(ItemUtils.matches(Items.DIAMOND, ConfigurableItemStack.of("minecraft:emerald"), configurable), "ItemUtils.matches missed");
        helper.succeed();
    }

    /**
     * Creates a mock player at the {@link #INSIDE} position, without instant build.
     *
     * @param helper the GameTest helper
     * @return the mock player
     */
    private static ServerPlayer player(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var at = helper.absoluteVec(Vec3.atBottomCenterOf(INSIDE));
        player.moveTo(at.x, at.y, at.z);
        player.getAbilities().instabuild = false;

        return player;
    }

    /**
     * Fills every main inventory slot of the player with a full stack of stone.
     *
     * @param player the player whose inventory to fill
     */
    private static void fill(ServerPlayer player) {
        var items = player.getInventory().items;
        for (var i = 0; i < items.size(); i++) {
            items.set(i, new ItemStack(Items.STONE, 64));
        }
    }

    /**
     * Gets the holder of an enchantment from the registries of the test level.
     *
     * @param helper the GameTest helper
     * @param key the key of the enchantment
     * @return the enchantment holder
     */
    private static Holder<Enchantment> enchantment(GameTestHelper helper, ResourceKey<Enchantment> key) {
        return helper.getLevel().registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(key);
    }

    /**
     * Gets the lore lines of a stack as plain strings.
     *
     * @param stack the stack to read
     * @return the lore lines, or an empty list if the stack has no lore
     */
    private static List<String> lore(ItemStack stack) {
        var lines = new ArrayList<String>();
        var lore = stack.get(DataComponents.LORE);
        if (lore != null) {
            for (var line : lore.lines()) {
                lines.add(line.getString());
            }
        }
        return lines;
    }

    /**
     * Checks that {@link ItemUtils#giveOrDrop} neither loses nor adds items, and that the inventory and each dropped
     * entity can be saved, for each amount, kind of stack and fill of the inventory.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void giveOrDropKeepsEachAmountAndCanBeSaved(GameTestHelper helper) {
        var player = player(helper);
        for (var count : List.of(0, 1, 63, 64, 65, 99, 100, 128, 1000)) {
            for (var free = 0; free <= 2; free++) {
                checkGiveOrDrop(helper, player, new ItemStack(Items.DIAMOND, count), free, 64);
                checkGiveOrDrop(helper, player, new ItemStack(Items.ENDER_PEARL, count), free, 16);
                checkGiveOrDrop(helper, player, sized(Items.DIAMOND, count, 5), free, 5);
                checkGiveOrDrop(helper, player, sized(Items.DIAMOND, count, 99), free, 99);
                checkGiveOrDrop(helper, player, sized(Items.DIAMOND, count, 200), free, 99);
                checkGiveOrDrop(helper, player, sized(Items.DIAMOND, count, 0), free, 1);
                checkGiveOrDrop(helper, player, sized(Items.DIAMOND, count, -5), free, 1);
            }
        }

        for (var count : List.of(0, 1, 2, 99, 100, 128)) {
            for (var free = 0; free <= 2; free++) {
                checkGiveOrDrop(helper, player, new ItemStack(Items.DIAMOND_SWORD, count), free, 1);
                checkGiveOrDrop(helper, player, damaged(count), free, 1);
                var stackable = damaged(count);
                stackable.set(DataComponents.MAX_STACK_SIZE, 64);
                checkGiveOrDrop(helper, player, stackable, free, 64);
            }
        }

        player.getInventory().clearContent();
        helper.succeed();
    }

    /**
     * Checks that {@link ItemUtils#giveOrElse} runs the fallback once, with the whole rest of a stack that is larger
     * than a normal stack, also for a damaged stack.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void giveOrElsePassesTheWholeRestOnce(GameTestHelper helper) {
        var player = player(helper);
        for (var stack : List.of(new ItemStack(Items.DIAMOND, 200), damaged(200))) {
            fill(player);
            player.getInventory().items.set(3, ItemStack.EMPTY);
            var item = stack.getItem();
            var rests = new ArrayList<Integer>();

            var given = ItemUtils.giveOrElse(player, stack, rest -> rests.add(rest.getCount()));

            helper.assertFalse(given, "giveOrElse reported a complete give");
            helper.assertValueEqual(rests, List.of(200 - stack.getMaxStackSize()), "rests of " + item);
            helper.assertValueEqual(player.getInventory().countItem(item), stack.getMaxStackSize(), "count in the inventory of " + item);
        }

        helper.succeed();
    }

    /**
     * Checks that an added attribute modifier keeps the armor and toughness of armor and the damage of a sword, and
     * that a second modifier does not add them again.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void anAttributeModifierKeepsTheValuesOfTheItem(GameTestHelper helper) {
        var speed = new AttributeModifier(ResourceLocation.fromNamespaceAndPath("atlantis_test", "speed"), 0.5, AttributeModifier.Operation.ADD_VALUE);
        var luck = new AttributeModifier(ResourceLocation.fromNamespaceAndPath("atlantis_test", "luck"), 1, AttributeModifier.Operation.ADD_VALUE);
        var chestplate = ItemBuilder.builder(Items.DIAMOND_CHESTPLATE).attribute(Attributes.MOVEMENT_SPEED, speed).attribute(Attributes.LUCK, luck).buildAsStack();
        var sword = ItemBuilder.builder(Items.DIAMOND_SWORD).attribute(Attributes.MOVEMENT_SPEED, speed).buildAsStack();

        helper.assertValueEqual(modifiers(chestplate, EquipmentSlot.CHEST), List.of("minecraft:generic.armor=8.0", "minecraft:generic.armor_toughness=2.0", "minecraft:generic.movement_speed=0.5", "minecraft:generic.luck=1.0"), "modifiers of the chestplate");
        helper.assertValueEqual(modifiers(sword, EquipmentSlot.MAINHAND).size(), 3, "number of modifiers of the sword");
        helper.succeed();
    }

    /**
     * Lists the attribute modifiers that a stack gives in a slot.
     *
     * @param stack the stack
     * @param slot the slot
     * @return each modifier as {@code attribute=amount}
     */
    private static List<String> modifiers(ItemStack stack, EquipmentSlot slot) {
        var modifiers = new ArrayList<String>();
        stack.forEachModifier(slot, (attribute, modifier) -> modifiers.add(attribute.unwrapKey().orElseThrow().location() + "=" + modifier.amount()));
        return modifiers;
    }

    /**
     * Gives a stack to a player whose inventory has some free slots, and checks the items and their saves.
     *
     * @param helper the GameTest helper
     * @param player the player
     * @param stack the stack to give
     * @param free the number of free slots
     * @param size the number of items that one saved stack can hold
     */
    private static void checkGiveOrDrop(GameTestHelper helper, ServerPlayer player, ItemStack stack, int free, int size) {
        fill(player);
        var items = player.getInventory().items;
        for (var slot = 0; slot < free; slot++) {
            items.set(slot, ItemStack.EMPTY);
        }

        var count = stack.getCount();
        var name = stack + " with " + free + " free slots and stacks of " + stack.get(DataComponents.MAX_STACK_SIZE);
        var given = new ArrayList<ItemStack>();
        var dropped = new ArrayList<ItemEntity>();
        var complete = ItemUtils.giveOrDrop(player, stack, given::add, dropped::add);

        var kept = 0;
        for (var item : items) {
            if (!item.is(Items.STONE) && !item.isEmpty()) {
                kept += item.getCount();
                item.save(helper.getLevel().registryAccess());
                helper.assertTrue(item.getCount() <= size, "slot with " + item.getCount() + " items: " + name);
            }
        }

        var onGround = 0;
        for (var entity : dropped) {
            var item = entity.getItem();
            onGround += item.getCount();
            entity.saveWithoutId(new CompoundTag());
            helper.assertTrue(item.getCount() >= 1 && item.getCount() <= size, "entity with " + item.getCount() + " items: " + name);
            entity.discard();
        }

        helper.assertValueEqual(kept, Math.min(count, free * size), "items in the inventory: " + name);
        helper.assertValueEqual(kept + onGround, count, "all items: " + name);
        helper.assertValueEqual(complete, dropped.isEmpty(), "result: " + name);
        helper.assertValueEqual(given.size(), complete ? 1 : 0, "onGive calls: " + name);
        helper.assertTrue(stack.isEmpty(), "items left in the given stack: " + name);
    }

    /**
     * Makes a stack with its own maximum stack size.
     *
     * @param item the item
     * @param count the count
     * @param size the maximum stack size
     * @return the stack
     */
    private static ItemStack sized(Item item, int count, int size) {
        var stack = new ItemStack(item, count);
        stack.set(DataComponents.MAX_STACK_SIZE, size);
        return stack;
    }

    /**
     * Makes a stack of damaged pickaxes.
     *
     * @param count the count
     * @return the stack
     */
    private static ItemStack damaged(int count) {
        var stack = new ItemStack(Items.DIAMOND_PICKAXE, count);
        stack.set(DataComponents.DAMAGE, 5);
        return stack;
    }

    /**
     * Checks that {@link ItemUtils#drop} spawns one entity for each stack, runs the modifier for each, and does not
     * change the given stack, and that an empty stack drops nothing.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = BATCH)
    public static void dropSpawnsOneEntityForEachStack(GameTestHelper helper) {
        var at = helper.absoluteVec(Vec3.atBottomCenterOf(INSIDE));
        var position = LevelPosition.of(ConfigurableLevel.of(helper.getLevel()), new LocalPosition(at.x, at.y, at.z));
        var modified = new ArrayList<ItemEntity>();
        var diamonds = new ItemStack(Items.DIAMOND, 150);

        var entities = ItemUtils.drop(diamonds, position, modified::add);
        var swords = ConfigurableItemStack.of("minecraft:diamond_sword count:3").drop(position, entity -> {});

        helper.assertValueEqual(entities.stream().map(entity -> entity.getItem().getCount()).toList(), List.of(64, 64, 22), "counts of the diamonds");
        helper.assertValueEqual(modified, entities, "entities that the modifier got");
        helper.assertValueEqual(diamonds.getCount(), 150, "count of the given stack");
        helper.assertValueEqual(swords.size(), 3, "number of swords");
        helper.assertTrue(ItemUtils.drop(ItemStack.EMPTY, position, entity -> {}).isEmpty(), "an empty stack dropped");
        entities.forEach(ItemEntity::discard);
        swords.forEach(ItemEntity::discard);
        helper.succeed();
    }
}
