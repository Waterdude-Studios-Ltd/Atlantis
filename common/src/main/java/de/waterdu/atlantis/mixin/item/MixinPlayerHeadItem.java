package de.waterdu.atlantis.mixin.item;

import de.waterdu.atlantis.network.internal.decode.ItemPackets;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PlayerHeadItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Counts the player heads that a client sends without a complete profile, before vanilla looks each profile up at Mojang.
 */
@Mixin(PlayerHeadItem.class)
public abstract class MixinPlayerHeadItem {

    /**
     * Takes the time for the lookup from the player. If the player sent too many heads, this throws, and the lookup does not
     * start.
     *
     * @param stack the player head
     * @param ci the callback info
     */
    @Inject(method = "verifyComponentsAfterLoad", at = @At("HEAD"))
    private void atlantis$countLookup(ItemStack stack, CallbackInfo ci) {
        ItemPackets.beforeHeadLoads(stack);
    }
}
