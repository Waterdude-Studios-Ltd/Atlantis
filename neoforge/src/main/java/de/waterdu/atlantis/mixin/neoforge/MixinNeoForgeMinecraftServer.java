package de.waterdu.atlantis.mixin.neoforge;

import de.waterdu.atlantis.mod.Mods;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Runs the stopping hook of Atlantis at the start of {@link MinecraftServer#stopServer()}. NeoForge fires its stopping
 * event only after a normal end of the tick loop. After a crash or a failed start, this call saves the queued data.
 * After a normal stop, the hook already ran, and this call does nothing.
 */
@Mixin(MinecraftServer.class)
public abstract class MixinNeoForgeMinecraftServer {

    /**
     * Runs the stopping hook before the server stops.
     *
     * @param ci the callback info
     */
    @Inject(method = "stopServer", at = @At("HEAD"))
    private void atlantis$onStopServer(CallbackInfo ci) {
        Mods.modLoader().onServerStopping();
    }
}
