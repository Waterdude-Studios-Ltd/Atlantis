package de.waterdu.atlantis.ui.internal;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.NonNull;

/**
 * Shows a button of an Atlantis page. Players can only take or place items if the page is draggable and the slot
 * shows no button.
 */
public class AtlantisSlotInternal extends Slot {

    private final AtlantisInventoryInternal inventory;

    /**
     * Creates a slot in the page inventory.
     *
     * @param inventory the page inventory
     * @param slot the index of the slot in the inventory
     * @param x the x position of the slot on the screen
     * @param y the y position of the slot on the screen
     */
    public AtlantisSlotInternal(AtlantisInventoryInternal inventory, int slot, int x, int y) {
        super(inventory, slot, x, y);
        this.inventory = inventory;
    }

    /**
     * Checks if the player can pick up the item in this slot.
     *
     * @param player the player
     * @return {@code true} only if the page is draggable and the slot shows no button
     */
    @Override
    public boolean mayPickup(@NonNull Player player) {
        return this.inventory.isDraggable() && this.inventory.display(this.getContainerSlot()) == null;
    }

    /**
     * Checks if an item can go in the slot.
     *
     * @param stack the item
     * @return {@code true} if the page is draggable and the slot shows no button
     */
    @Override
    public boolean mayPlace(@NonNull ItemStack stack) {
        return this.inventory.isDraggable() && this.inventory.display(this.getContainerSlot()) == null;
    }

    /**
     * Gets the item in the slot. On a draggable page, a slot that shows a button gives the display of the button,
     * and the real item there stays hidden.
     *
     * @return the item
     */
    @Override
    public @NonNull ItemStack getItem() {
        if (this.inventory.isDraggable()) {
            var display = this.inventory.display(this.getContainerSlot());
            if (display != null) {
                return display;
            }
        }
        return super.getItem();
    }

    /**
     * Runs the vanilla take logic only if the page is draggable.
     *
     * @param player the player that takes the item
     * @param stack the item stack that the player takes
     */
    @Override
    public void onTake(@NonNull Player player, @NonNull ItemStack stack) {
        if (this.inventory.isDraggable()) {
            super.onTake(player, stack);
        }
    }
}
