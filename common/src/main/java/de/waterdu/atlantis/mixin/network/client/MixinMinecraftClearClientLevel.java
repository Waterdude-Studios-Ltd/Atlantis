package de.waterdu.atlantis.mixin.network.client;

import de.waterdu.atlantis.client.ClientMods;
import de.waterdu.atlantis.client.event.UClientEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fires {@link UClientEvent#LEAVE_SERVER} at a reconfiguration if {@link MixinClientPacketListenerConfigurationStart}
 * did not, because another mod overwrites {@code handleConfigurationStart}.
 * <p>
 * Pinned to Minecraft 1.21.1, vanilla and NeoForge 21.1.265 alike: only {@code handleConfigurationStart} calls
 * {@code Minecraft.clearClientLevel}, on the main thread, and that method clears the level and the player. If this
 * injector fails too, {@code ClientDelegate.onJoinServer} fires the event at the next login.
 */
@Mixin(value = Minecraft.class, priority = 10_000)
public abstract class MixinMinecraftClearClientLevel {

    /**
     * The player of the client.
     */
    @Shadow
    public @Nullable LocalPlayer player;

    /**
     * Calls the hook of the client delegate before the client clears its level and player.
     *
     * @param nextScreen the screen that opens
     * @param ci the callback info
     */
    @Inject(method = "clearClientLevel", require = 0, at = @At("HEAD"))
    private void atlantis$onClearClientLevel(Screen nextScreen, CallbackInfo ci) {
        ClientMods.client().onClearClientLevel(this.player);
    }
}
