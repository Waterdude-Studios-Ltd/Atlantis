package de.waterdu.atlantis.mod.impl.common.event.entity;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MerchantContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import org.jetbrains.annotations.ApiStatus;

/**
 * The state of a click on the result of a trade before the listeners run. After they ran, it tells if the click still
 * fits. For internal use by the trade mixins of Atlantis.
 *
 * @param player the player who clicks
 * @param menu the open menu
 * @param carried the stack on the cursor
 * @param cursor a copy of the stack on the cursor
 * @param merchant the merchant
 * @param offer the active offer
 * @param listed {@code true} if the merchant gives the offer object in its offers. A merchant of another mod can give
 *     copies.
 */
@ApiStatus.Internal
public record VillagerTradeState(Player player, AbstractContainerMenu menu, ItemStack carried, ItemStack cursor, Merchant merchant, MerchantOffer offer, boolean listed) {

    /**
     * Records the state.
     *
     * @param player the player who clicks
     * @param merchant the merchant
     * @param offer the active offer
     * @return the state
     */
    public static VillagerTradeState of(Player player, Merchant merchant, MerchantOffer offer) {
        var menu = player.containerMenu;
        var carried = menu.getCarried();
        return new VillagerTradeState(player, menu, carried, carried.copy(), merchant, offer, VillagerTradeState.lists(merchant, offer));
    }

    /**
     * Checks that no listener changed what the click depends on.
     *
     * @param slots the container of the trade
     * @return {@code true} if the menu, the cursor and the offer are the same, and the offer is in stock and paid
     */
    public boolean fits(MerchantContainer slots) {
        if (this.player.containerMenu != this.menu || this.menu.getCarried() != this.carried || !ItemStack.matches(this.carried, this.cursor)) {
            return false;
        }

        if (this.offer.isOutOfStock() || (this.listed && !VillagerTradeState.lists(this.merchant, this.offer))) {
            return false;
        }

        return slots.getActiveOffer() == this.offer && VillagerTradeState.isPaid(slots, this.offer);
    }

    /**
     * Checks if the payment slots hold the costs of an offer, in either order.
     *
     * @param slots the container of the trade
     * @param offer the offer
     * @return {@code true} if the costs are there
     */
    public static boolean isPaid(MerchantContainer slots, MerchantOffer offer) {
        var first = slots.getItem(0);
        var second = slots.getItem(1);
        return offer.satisfiedBy(first, second) || offer.satisfiedBy(second, first);
    }

    /**
     * Sends the offers to the player again. The client makes the trade before the server answers, and counts a use of the
     * offer. The slots and the cursor go back with the answer to the click, but the uses do not. The merchants of other
     * mods do not tell their level, so only villagers and wandering traders are sent.
     *
     * @param player the player whose click was refused
     * @param merchant the merchant
     */
    public static void sendOffers(Player player, Merchant merchant) {
        if (player instanceof ServerPlayer serverPlayer && merchant instanceof AbstractVillager && merchant.getTradingPlayer() == player) {
            var level = merchant instanceof Villager villager ? villager.getVillagerData().getLevel() : 1;
            serverPlayer.sendMerchantOffers(player.containerMenu.containerId, merchant.getOffers(), level, merchant.getVillagerXp(), merchant.showProgressBar(), merchant.canRestock());
        }
    }

    /**
     * @param merchant the merchant
     * @param offer the offer
     * @return {@code true} if the offers of the merchant hold this offer object
     */
    private static boolean lists(Merchant merchant, MerchantOffer offer) {
        return merchant.getOffers().stream().anyMatch(other -> other == offer);
    }
}
