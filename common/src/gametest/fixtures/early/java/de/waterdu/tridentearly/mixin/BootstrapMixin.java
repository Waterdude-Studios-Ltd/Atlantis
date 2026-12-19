package de.waterdu.tridentearly.mixin;

import net.minecraft.server.Bootstrap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Marks that the mixin of the early fixture addon applied to {@link Bootstrap}, a class that loads before mods are
 * constructed.
 */
@Mixin(Bootstrap.class)
public abstract class BootstrapMixin {

    /**
     * Sets the system property {@code atlantis.test.early_mixin} to {@code true} when the game bootstraps.
     *
     * @param info the callback info of the injection
     */
    @Inject(method = "bootStrap", at = @At("HEAD"))
    private static void tridentEarly$markApplied(CallbackInfo info) {
        System.setProperty("atlantis.test.early_mixin", "true");
    }
}
