package de.waterdu.tridentearly.mixin;

import net.minecraft.server.Bootstrap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Marks that a mixin applied that the mixin config plugin of the early fixture addon declines, so it must never apply.
 */
@Mixin(Bootstrap.class)
public abstract class DeclinedMixin {

    /**
     * Sets the system property {@code atlantis.test.early_declined} to {@code true} when the game bootstraps.
     *
     * @param info the callback info of the injection
     */
    @Inject(method = "bootStrap", at = @At("HEAD"))
    private static void tridentEarly$markDeclined(CallbackInfo info) {
        System.setProperty("atlantis.test.early_declined", "true");
    }
}
