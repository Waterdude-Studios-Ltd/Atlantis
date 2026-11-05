package de.waterdu.atlantis.mod.impl.common.event.item;

import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

/**
 * Holds the data of {@link UEvent#PLAYER_DESTROY_ITEM}, which fires after an item of a player broke during a block
 * change that Atlantis makes. It fires on both loaders.
 *
 * @param player the player whose item broke
 * @param stack a copy of the stack from before it broke
 * @param hand the hand that held the item
 */
public record PlayerDestroyItemEventPayload(ServerPlayer player, ItemStack stack, InteractionHand hand) implements EventPayload {

    /**
     * @return {@link UEvent#PLAYER_DESTROY_ITEM}
     */
    @Override
    public Key<?> type() {
        return UEvent.PLAYER_DESTROY_ITEM;
    }
}
