package de.waterdu.atlantis.mod.impl.common.event.entity;

import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.ApiStatus;

/**
 * Asks the {@code VILLAGER_TRADE_PRE} and {@code VILLAGER_TRADE_XP} listeners on the server side before a click takes the result of a trade. A mixin implements it on
 * {@code MerchantResultSlot}. Nothing was moved when the listeners run, so a canceled trade has nothing to undo, also if
 * a listener closes the menu, opens another one or disconnects the player.
 */
@ApiStatus.Internal
public interface VillagerTradeGate {

    /**
     * Fires {@code VILLAGER_TRADE_PRE} and then {@code VILLAGER_TRADE_XP} for the result in the slot. On the client side, or
     * without a result or an offer, it fires nothing.
     *
     * @param player the player who takes the result
     * @return {@code false} if the player must not take the result: a listener canceled the trade, or changed the menu, the
     *     cursor, the payment or the offers so that the click no longer fits
     */
    boolean atlantis$requestTrade(Player player);
}
