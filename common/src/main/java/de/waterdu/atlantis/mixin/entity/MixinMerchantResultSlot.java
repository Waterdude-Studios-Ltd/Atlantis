package de.waterdu.atlantis.mixin.entity;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.entity.VillagerTradeEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.entity.VillagerTradeXpOverride;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import net.minecraft.server.TickTask;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MerchantContainer;
import net.minecraft.world.inventory.MerchantResultSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Emits the villager trade events when a player takes the result of a trade.
 */
@Mixin(value = MerchantResultSlot.class)
public abstract class MixinMerchantResultSlot {

    /**
     * Awards the stats and the advancements for the taken stack.
     *
     * @param p_75208_1_ the taken stack
     */
    @Shadow
    protected abstract void checkTakeAchievements(ItemStack p_75208_1_);

    @Shadow
    @Final
    private MerchantContainer slots;

    @Shadow
    @Final
    private Merchant merchant;

    @Unique
    private static final int RESULT_SLOT = 2;

    /**
     * @author Water
     * @reason Atlantis event injection
     */
    @Overwrite
    public void onTake(Player player, ItemStack stack) {
        MerchantOffer merchantoffer = this.slots.getActiveOffer();
        if (merchantoffer != null) {
            ItemStack itemstack = this.slots.getItem(0);
            ItemStack itemstack1 = this.slots.getItem(1);
            ItemStack itemstackCopy = itemstack.copy();
            ItemStack itemstack1Copy = itemstack1.copy();
            var pre = Mods.modLoader().event(UEvent.VILLAGER_TRADE_PRE).emit(new VillagerTradeEventPayload.Pre(itemstack, itemstack1, stack, this.merchant, merchantoffer, player));
            if (pre.cancelled()) {
                this.atlantis$returnResult(player, stack, merchantoffer);
                return;
            }

            this.checkTakeAchievements(stack);
            VillagerTradeEventPayload.XP event = Mods.modLoader().event(UEvent.VILLAGER_TRADE_XP).emit(new VillagerTradeEventPayload.XP(itemstack, itemstack1, stack, this.merchant, merchantoffer, player, merchantoffer.getXp()));
            var xp = event.xp();
            if (merchantoffer.take(itemstack, itemstack1) || merchantoffer.take(itemstack1, itemstack)) {
                VillagerTradeXpOverride.during(xp, () -> this.merchant.notifyTrade(merchantoffer));
                player.awardStat(Stats.TRADED_WITH_VILLAGER);
                this.slots.setItem(0, itemstack);
                this.slots.setItem(1, itemstack1);
                Mods.modLoader().event(UEvent.VILLAGER_TRADE_POST).emit(new VillagerTradeEventPayload.Post(itemstackCopy, itemstack1Copy, stack, this.merchant, merchantoffer, player));
            }

            this.merchant.overrideXp(this.merchant.getVillagerXp() + xp);
        } else {
            this.checkTakeAchievements(stack);
        }
    }

    /**
     * Undoes a cancelled trade. A stack on the cursor loses its items. For a shift click, the stack is what stayed in
     * the result slot, so exactly the part that moved into the inventory is removed from the inventory. Then the
     * slots are updated on the next tick.
     *
     * @param player the player who traded
     * @param stack the taken stack, or the part of it that stayed in the result slot after a shift click
     * @param offer the active offer
     */
    @Unique
    private void atlantis$returnResult(Player player, ItemStack stack, MerchantOffer offer) {
        var result = offer.getResult();
        int moved;
        if (stack.isEmpty()) {
            moved = result.getCount();
        } else if (stack == this.slots.getItem(RESULT_SLOT)) {
            moved = result.getCount() - stack.getCount();
        } else {
            stack.setCount(0);
            this.slots.updateSellItem();
            return;
        }

        if (moved > 0) {
            player.getInventory().clearOrCountMatchingItems(it -> ItemStack.isSameItemSameComponents(it, result), moved, player.inventoryMenu.getCraftSlots());
        }

        this.slots.setItem(RESULT_SLOT, ItemStack.EMPTY);
        var server = player.getServer();
        if (server != null) {
            server.tell(new TickTask(server.getTickCount(), this.slots::updateSellItem));
        }
    }
}