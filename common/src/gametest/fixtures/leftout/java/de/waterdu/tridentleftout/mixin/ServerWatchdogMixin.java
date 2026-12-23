package de.waterdu.tridentleftout.mixin;

import net.minecraft.server.dedicated.ServerWatchdog;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds a handler to {@link ServerWatchdog}, a class that the GameTest server does not load by itself. Its config comes
 * after the configs of the addon that Mixin cannot create, and has a parent that the addon does not list, so Trident
 * adds it after them on both loaders.
 */
@Mixin(ServerWatchdog.class)
public abstract class ServerWatchdogMixin {

    /**
     * Does nothing. The GameTest looks for this handler in the target class.
     *
     * @param info the callback info of the injection
     */
    @Inject(method = "run", at = @At("HEAD"))
    private void tridentLeftOut$markGood(CallbackInfo info) {
    }
}
