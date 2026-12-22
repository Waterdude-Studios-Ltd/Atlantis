package de.waterdu.atlantis.mixin.entity;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.entity.VillagerTradeEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.entity.VillagerTradeGate;
import de.waterdu.atlantis.mod.impl.common.event.entity.VillagerTradeState;
import de.waterdu.atlantis.mod.impl.common.event.entity.VillagerTradeXpOverride;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import net.minecraft.server.TickTask;
import net.minecraft.stats.Stats;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MerchantContainer;
import net.minecraft.world.inventory.MerchantResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.Optional;

/**
 * Emits the villager trade events when a player takes the result of a trade. The events fire only on the server side, the
 * pre event and the XP event before anything is taken. {@link MixinMerchantMenu} asks for the clicks that take the result
 * without {@code tryRemove}. The class is not public, because it repeats a vanilla signature with {@link Optional}, which
 * the API of Atlantis does not use.
 */
@Mixin(value = MerchantResultSlot.class)
abstract class MixinMerchantResultSlot extends Slot implements VillagerTradeGate {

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

    @Unique
    private @Nullable ItemStack atlantis$approved;

    @Unique
    private int atlantis$approvedXp;

    /**
     * Never runs. The mixin only extends {@link Slot} to override its method.
     *
     * @param container the container of the slot
     * @param slot the index in the container
     * @param x the x position on the screen
     * @param y the y position on the screen
     */
    private MixinMerchantResultSlot(Container container, int slot, int x, int y) {
        super(container, slot, x, y);
    }

    /**
     * Asks the listeners before a click or {@code safeTake} removes the result. The container splits the result into a new
     * stack, so this approves the stack that {@link #onTake} gets.
     *
     * @param count the count to take
     * @param decrement the highest count that the caller can hold. The result is taken only as a whole.
     * @param player the player who takes the result
     * @return the result, or nothing if it cannot be taken
     */
    @Override
    public Optional<ItemStack> tryRemove(int count, int decrement, Player player) {
        var asks = count > 0 && decrement >= this.getItem().getCount() && this.mayPickup(player);
        if (asks && !this.atlantis$requestTrade(player)) {
            return Optional.empty();
        }

        var taken = super.tryRemove(count, decrement, player);
        if (this.atlantis$approved != null) {
            this.atlantis$approved = asks ? taken.orElse(null) : null;
        }

        return taken;
    }

    /**
     * Fires the pre event and the XP event, and checks after each that the click still fits. A refused click puts the
     * result slot right and sends the offers to the player again.
     *
     * @param player the player who takes the result
     * @return {@code false} if the player must not take the result. Always {@code true} on the client side, where the click
     *     is only a prediction.
     */
    @Override
    public boolean atlantis$requestTrade(Player player) {
        var offer = this.slots.getActiveOffer();
        if (player.level().isClientSide() || offer == null || !this.hasItem()) {
            return true;
        }

        var state = VillagerTradeState.of(player, this.merchant, offer);
        var pre = Mods.modLoader().event(UEvent.VILLAGER_TRADE_PRE).emit(new VillagerTradeEventPayload.Pre(this.slots.getItem(0), this.slots.getItem(1), this.getItem(), this.merchant, offer, player));
        if (pre.cancelled() || !state.fits(this.slots)) {
            this.atlantis$refresh(state);
            return false;
        }

        var xp = this.atlantis$emitXp(player, this.getItem(), offer);
        if (!state.fits(this.slots) || !this.hasItem()) {
            this.atlantis$refresh(state);
            return false;
        }

        this.atlantis$approved = this.getItem();
        this.atlantis$approvedXp = xp;
        return true;
    }

    /**
     * Shows the result of the current offers and payment again after a refused click, if the menu is still open.
     *
     * @param state the state of the click
     */
    @Unique
    private void atlantis$refresh(VillagerTradeState state) {
        if (state.player().containerMenu == state.menu()) {
            this.slots.updateSellItem();
            VillagerTradeState.sendOffers(state.player(), this.merchant);
        }
    }

    /**
     * Fires the XP event.
     *
     * @param player the player who trades
     * @param stack the result
     * @param offer the active offer
     * @return the XP that the merchant gains
     */
    @Unique
    private int atlantis$emitXp(Player player, ItemStack stack, MerchantOffer offer) {
        return Mods.modLoader().event(UEvent.VILLAGER_TRADE_XP).emit(new VillagerTradeEventPayload.XP(this.slots.getItem(0), this.slots.getItem(1), stack, this.merchant, offer, player, offer.getXp())).xp();
    }

    /**
     * Makes the trade, as vanilla does. On the server side it fires the post event, and the merchant gains the XP of the XP
     * event. The other events fire here only if other code calls this for a stack that {@link #atlantis$requestTrade} did
     * not see, such as a menu of another mod with its own shift click. A refused trade is then undone.
     *
     * @param player the player who trades
     * @param stack the taken stack, or the part of it that did not fit into the inventory after a shift click
     * @author Water
     * @reason Atlantis event injection
     */
    @Overwrite
    public void onTake(Player player, ItemStack stack) {
        var approved = stack == this.atlantis$approved;
        this.atlantis$approved = null;
        var offer = this.slots.getActiveOffer();
        if (offer == null) {
            this.checkTakeAchievements(stack);
            return;
        }

        var server = !player.level().isClientSide();
        var xp = approved ? this.atlantis$approvedXp : offer.getXp();
        if (server && !approved) {
            var paid = VillagerTradeState.isPaid(this.slots, offer);
            var pre = Mods.modLoader().event(UEvent.VILLAGER_TRADE_PRE).emit(new VillagerTradeEventPayload.Pre(this.slots.getItem(0), this.slots.getItem(1), stack, this.merchant, offer, player));
            var refused = pre.cancelled() || (paid && !VillagerTradeState.isPaid(this.slots, offer));
            if (!refused) {
                xp = this.atlantis$emitXp(player, stack, offer);
                refused = paid && !VillagerTradeState.isPaid(this.slots, offer);
            }

            if (refused) {
                this.atlantis$undo(player, stack, offer);
                return;
            }
        }

        var first = this.slots.getItem(0);
        var second = this.slots.getItem(1);
        var firstCopy = first.copy();
        var secondCopy = second.copy();
        this.checkTakeAchievements(stack);
        if (offer.take(first, second) || offer.take(second, first)) {
            VillagerTradeXpOverride.during(xp, () -> this.merchant.notifyTrade(offer));
            player.awardStat(Stats.TRADED_WITH_VILLAGER);
            this.slots.setItem(0, first);
            this.slots.setItem(1, second);
            if (server) {
                Mods.modLoader().event(UEvent.VILLAGER_TRADE_POST).emit(new VillagerTradeEventPayload.Post(firstCopy, secondCopy, stack, this.merchant, offer, player));
            }
        }

        this.merchant.overrideXp(this.merchant.getVillagerXp() + xp);
    }

    /**
     * Takes back a result that other code moved before it asked. What is missing in the stack was moved into the inventory,
     * so that count is removed there. The result slot stays empty until the next tick, which ends the loop of a shift
     * click.
     * <p>
     * Atlantis cannot know where a menu of another mod puts items. If the menu moved the result into slots of its own, equal
     * items of the player are removed in its place, or the player keeps the result and a warning is logged. If other code
     * gives a stack that is smaller than the result but moved nothing, the difference is removed too.
     *
     * @param player the player who trades
     * @param stack the part of the result that was not moved
     * @param offer the active offer
     */
    @Unique
    private void atlantis$undo(Player player, ItemStack stack, MerchantOffer offer) {
        var result = offer.getResult();
        var isRest = stack.isEmpty() || ItemStack.isSameItemSameComponents(stack, result);
        var moved = isRest ? result.getCount() - stack.getCount() : 0;
        if (moved > 0) {
            var removed = player.getInventory().clearOrCountMatchingItems(it -> ItemStack.isSameItemSameComponents(it, result), moved, player.inventoryMenu.getCraftSlots());
            if (removed < moved) {
                AtlantisLogger.warn("A canceled trade of {} could not be undone completely: the menu {} moved {} of {}, and only {} came back", player.getScoreboardName(), player.containerMenu.getClass().getName(), moved, result.getItem(), removed);
            }
        }

        if (!stack.isEmpty()) {
            stack.setCount(0);
        }

        this.slots.setItem(RESULT_SLOT, ItemStack.EMPTY);
        VillagerTradeState.sendOffers(player, this.merchant);
        var server = player.getServer();
        if (server != null) {
            server.tell(new TickTask(server.getTickCount(), this.slots::updateSellItem));
        }
    }
}
