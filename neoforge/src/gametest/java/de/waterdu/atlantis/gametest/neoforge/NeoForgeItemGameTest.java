package de.waterdu.atlantis.gametest.neoforge;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.AtlantisGameTests;
import de.waterdu.atlantis.util.item.ItemBuilder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Item behavior that only NeoForge has.
 */
public final class NeoForgeItemGameTest {

    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(AtlantisGameTests.NAMESPACE);
    private static final DeferredItem<StackArmorItem> STACK_ARMOR = ITEMS.registerItem("stack_armor", StackArmorItem::new);

    /**
     * Prevents instantiation.
     */
    private NeoForgeItemGameTest() {}

    /**
     * Registers the test items.
     *
     * @param modEventBus the event bus of the GameTest mod
     */
    static void register(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
    }

    /**
     * Checks that {@link ItemBuilder#attribute} keeps the default modifiers of an item that gives them only by stack.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest(batch = "atlantis_neoforge_items")
    public static void anAttributeModifierKeepsTheDefaultsOfTheStack(GameTestHelper helper) {
        var speed = new AttributeModifier(NeoForgeItemGameTest.id("speed"), 0.5, AttributeModifier.Operation.ADD_VALUE);

        var stack = ItemBuilder.builder(STACK_ARMOR.get()).count(3).attribute(Attributes.MOVEMENT_SPEED, speed).buildAsStack();

        var amounts = stack.get(DataComponents.ATTRIBUTE_MODIFIERS).modifiers().stream().map(entry -> entry.modifier().amount()).toList();
        helper.assertValueEqual(amounts.toString(), "[3.0, 0.5]", "amounts of the modifiers");
        helper.succeed();
    }

    /**
     * Makes an ID of the GameTest mod.
     *
     * @param path the path
     * @return the ID
     */
    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, path);
    }

    /**
     * Gives armor that depends on the count of the stack, through the NeoForge method only.
     */
    private static final class StackArmorItem extends Item {

        /**
         * Creates the item.
         *
         * @param properties the properties
         */
        private StackArmorItem(Properties properties) {
            super(properties);
        }

        /**
         * @param stack the stack
         * @return one armor for each item in the stack
         */
        @Override
        public ItemAttributeModifiers getDefaultAttributeModifiers(ItemStack stack) {
            var armor = new AttributeModifier(NeoForgeItemGameTest.id("armor"), stack.getCount(), AttributeModifier.Operation.ADD_VALUE);
            return ItemAttributeModifiers.builder().add(Attributes.ARMOR, armor, EquipmentSlotGroup.ANY).build();
        }
    }
}
