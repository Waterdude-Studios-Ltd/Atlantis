package de.waterdu.atlantis.mixin.fabric;

import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import de.waterdu.atlantis.client.ClientMods;
import de.waterdu.atlantis.client.event.UClientEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fires {@link UClientEvent#SCREEN_OPEN} on Fabric with the same rules as NeoForge's {@code ScreenEvent.Opening}: only
 * for a screen that is not {@code null}, after {@code null} became the title screen or the death screen, and before
 * the old screen closes. Fabric API has no such event.
 * <p>
 * Pinned to vanilla 1.21.1, which calls {@code removed()} on the old screen at the start of
 * {@link Minecraft#setScreen}, before it puts the title screen or the death screen in place of {@code null}. Thus this
 * mixin runs at the head, before {@code removed()}, and swaps a {@code null} argument for a {@code TitleScreen} or a
 * {@code DeathScreen} itself, with the same checks and the same screens as vanilla. It then gives vanilla the screen
 * as the argument, so vanilla does not make it again. If a listener cancels the event, {@code setScreen} returns at
 * once, and the old screen stays open.
 */
@Mixin(Minecraft.class)
public abstract class MixinFabricMinecraftSetScreen {

    @Shadow
    public @Nullable ClientLevel level;

    @Shadow
    public @Nullable LocalPlayer player;

    @Shadow
    public @Nullable Screen screen;

    @Shadow
    private boolean clientLevelTeardownInProgress;

    /**
     * Emits {@link UClientEvent#SCREEN_OPEN} for the screen that opens, and gives vanilla the screen of the listeners,
     * or cancels the call.
     *
     * @param ci the callback info
     * @param requested the screen that the caller asked for; this method replaces it
     */
    @Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
    private void atlantis$onSetScreen(CallbackInfo ci, @Local(argsOnly = true) LocalRef<Screen> requested) {
        var next = this.atlantis$screenToOpen(requested.get());
        if (next == null) {
            return;
        }

        var payload = ClientMods.client().onScreenOpening(this.screen, next);
        if (payload.cancelled()) {
            ci.cancel();
            return;
        }

        requested.set(payload.next());
    }

    /**
     * Finds the screen that vanilla opens for the requested screen: the requested screen if it is not {@code null},
     * else the title screen without a level, else the death screen for a dead player who sees it. It gives
     * {@code null} where vanilla opens no screen, and where vanilla throws because the level is being torn down.
     *
     * @param requested the screen that the caller asked for
     * @return the screen that opens, or {@code null} if no screen opens
     */
    private @Nullable Screen atlantis$screenToOpen(@Nullable Screen requested) {
        if (requested != null) {
            return requested;
        }

        if (this.clientLevelTeardownInProgress) {
            return null;
        }

        if (this.level == null) {
            return new TitleScreen();
        }

        var dead = this.player != null && this.player.isDeadOrDying() && this.player.shouldShowDeathScreen();
        return dead ? new DeathScreen(null, this.level.getLevelData().isHardcore()) : null;
    }
}
