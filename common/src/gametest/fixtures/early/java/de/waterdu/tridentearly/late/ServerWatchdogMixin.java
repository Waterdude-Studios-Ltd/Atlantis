package de.waterdu.tridentearly.late;

import net.minecraft.server.dedicated.ServerWatchdog;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds a handler to {@link ServerWatchdog}, a class that the GameTest server does not load by itself. Its config has
 * a parent that the addon does not list, so the addon locator leaves it to Trident, which adds it after the game loads.
 */
@Mixin(ServerWatchdog.class)
public abstract class ServerWatchdogMixin {

    /**
     * Does nothing. The GameTest looks for this handler in the target class.
     *
     * @param info the callback info of the injection
     */
    @Inject(method = "run", at = @At("HEAD"))
    private void tridentEarly$markLate(CallbackInfo info) {
    }
}
