package de.waterdu.atlantis.mixin.entity;

import de.waterdu.atlantis.mod.impl.common.event.entity.VillagerTradeGate;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Asks the {@code VILLAGER_TRADE_PRE} listeners before a number key, the offhand key or a shift click takes the result of
 * a trade. These clicks move the result before they tell the slot.
 */
@Mixin(MerchantMenu.class)
public abstract class MixinMerchantMenu extends AbstractContainerMenu {

    @Unique
    private static final int RESULT_SLOT = 2;

    @Unique
    private static final int FIRST_INVENTORY_SLOT = 3;

    /**
     * Never runs. The mixin only extends {@link AbstractContainerMenu} to override its method.
     *
     * @param type the type of the menu
     * @param id the ID of the menu
     */
    private MixinMerchantMenu(@Nullable MenuType<?> type, int id) {
        super(type, id);
    }

    /**
     * Drops a click with a number key or the offhand key on the result if the trade is refused. While a drag is open, the
     * menu only ends the drag, so nothing is asked.
     *
     * @param slotId the clicked slot
     * @param button the button, for these keys the inventory slot that gets the result
     * @param type the click type
     * @param player the player who clicks
     */
    @Override
    public void clicked(int slotId, int button, ClickType type, Player player) {
        var isKey = type == ClickType.SWAP && (Inventory.isHotbarSlot(button) || button == Inventory.SLOT_OFFHAND);
        if (isKey && slotId == RESULT_SLOT && ((MixinAbstractContainerMenu) (Object) this).atlantis$getQuickcraftStatus() == 0) {
            if (player.getInventory().getItem(button).isEmpty() && !this.atlantis$requestTrade(player)) {
                return;
            }
        }

        super.clicked(slotId, button, type, player);
    }

    /**
     * Stops a shift click on the result if the trade is refused. Without room for a part of the result, the click takes
     * nothing, so nothing is asked.
     *
     * @param player the player who clicks
     * @param index the clicked slot
     * @param cir the callback that returns an empty stack, which ends the shift click
     */
    @Inject(method = "quickMoveStack", at = @At("HEAD"), cancellable = true)
    private void atlantis$requestQuickMove(Player player, int index, CallbackInfoReturnable<ItemStack> cir) {
        if (index == RESULT_SLOT && this.atlantis$hasRoom(this.slots.get(RESULT_SLOT).getItem()) && !this.atlantis$requestTrade(player)) {
            cir.setReturnValue(ItemStack.EMPTY);
        }
    }

    /**
     * Asks the result slot for the trade.
     *
     * @param player the player who takes the result
     * @return {@code false} if the player must not take the result
     */
    @Unique
    private boolean atlantis$requestTrade(Player player) {
        return !(this.slots.get(RESULT_SLOT) instanceof VillagerTradeGate gate) || gate.atlantis$requestTrade(player);
    }

    /**
     * Checks if a shift click can move at least one item of the result into the inventory.
     *
     * @param result the result of the trade
     * @return {@code true} if there is room
     */
    @Unique
    private boolean atlantis$hasRoom(ItemStack result) {
        for (var index = FIRST_INVENTORY_SLOT; index < this.slots.size(); index++) {
            var slot = this.slots.get(index);
            var stack = slot.getItem();
            if (stack.isEmpty() || (stack.isStackable() && ItemStack.isSameItemSameComponents(stack, result) && stack.getCount() < slot.getMaxStackSize(stack))) {
                return true;
            }
        }
        return false;
    }
}
