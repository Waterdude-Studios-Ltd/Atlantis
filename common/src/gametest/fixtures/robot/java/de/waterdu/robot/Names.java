package de.waterdu.robot;

import com.google.gson.JsonObject;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Finds items by the name that a player reads, and writes stacks with these names.
 */
public final class Names {

    /**
     * The text for no item.
     */
    public static final String NOTHING = "nothing";

    private Names() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the name of an item in American English.
     *
     * @param stack the item
     * @return the name, without a custom name
     */
    public static String of(ItemStack stack) {
        return stack.isEmpty() ? NOTHING : stack.getItem().getName(stack).getString();
    }

    /**
     * Writes a stack with its count.
     *
     * @param stack the stack
     * @return the count and the name, or {@value #NOTHING}
     */
    public static String withCount(ItemStack stack) {
        return stack.isEmpty() ? NOTHING : stack.getCount() + " " + Names.of(stack);
    }

    /**
     * Counts the items of an inventory.
     *
     * @param inventory the inventory
     * @return the count for each name
     */
    public static JsonObject count(Inventory inventory) {
        var items = new JsonObject();
        for (var slot = 0; slot < inventory.getContainerSize(); slot++) {
            var stack = inventory.getItem(slot);
            if (!stack.isEmpty()) {
                var name = Names.of(stack);
                items.addProperty(name, stack.getCount() + (items.has(name) ? items.get(name).getAsInt() : 0));
            }
        }
        return items;
    }

    /**
     * Finds the item with a name. A name that no item has is tried again without its last letter, if that is an "s", so that
     * a step can say "2 Fire Stones".
     *
     * @param name the name
     * @return the item
     * @throws IllegalArgumentException if no item has the name, or more than one
     */
    static Item find(String name) {
        var found = Names.named(name);
        if (found == Items.AIR && name.endsWith("s")) {
            found = Names.named(name.substring(0, name.length() - 1));
        }

        if (found == Items.AIR) {
            throw new IllegalArgumentException("No item has the name '" + name + "'");
        }
        return found;
    }

    /**
     * Finds the item with exactly this name.
     *
     * @param name the name
     * @return the item, or air if there is none
     * @throws IllegalArgumentException if more than one item has the name
     */
    private static Item named(String name) {
        var found = BuiltInRegistries.ITEM.stream().filter(item -> item != Items.AIR && item.getName(new ItemStack(item)).getString().equals(name)).toList();
        if (found.size() > 1) {
            throw new IllegalArgumentException("More than one item has the name '" + name + "': " + found.stream().map(BuiltInRegistries.ITEM::getKey).toList());
        }
        return found.isEmpty() ? Items.AIR : found.getFirst();
    }
}
