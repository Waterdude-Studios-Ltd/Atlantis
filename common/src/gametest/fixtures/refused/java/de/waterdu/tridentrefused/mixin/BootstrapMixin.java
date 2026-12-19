package de.waterdu.tridentrefused.mixin;

import net.minecraft.server.Bootstrap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Marks that the mixin of the refused fixture addon applied to {@link Bootstrap}. Trident refuses the addon, so this
 * mixin must never apply.
 */
@Mixin(Bootstrap.class)
public abstract class BootstrapMixin {

    /**
     * Sets the system property {@code atlantis.test.refused_mixin} to {@code true} when the game bootstraps.
     *
     * @param info the callback info of the injection
     */
    @Inject(method = "bootStrap", at = @At("HEAD"))
    private static void tridentRefused$markApplied(CallbackInfo info) {
        System.setProperty("atlantis.test.refused_mixin", "true");
    }
}
