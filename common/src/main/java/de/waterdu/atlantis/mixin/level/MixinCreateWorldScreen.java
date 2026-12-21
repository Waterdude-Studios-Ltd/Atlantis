package de.waterdu.atlantis.mixin.level;

import de.waterdu.atlantis.level.level.AtlantisLevelStems;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Opens a new world in {@link AtlantisLevelStems} when the Create World screen opens for a new world, so that the
 * saved level stems of a world that was read before do not count for it. A Re-Create does not go through
 * {@code openFresh}, so it keeps the saved level stems of the world that it copies.
 */
@Mixin(CreateWorldScreen.class)
public abstract class MixinCreateWorldScreen {

    /**
     * Opens a new world before the screen loads the data packs.
     *
     * @param minecraft the client
     * @param lastScreen the screen to go back to
     * @param ci the callback info
     */
    @Inject(method = "openFresh", at = @At("HEAD"))
    private static void atlantis$openNewWorld(Minecraft minecraft, Screen lastScreen, CallbackInfo ci) {
        AtlantisLevelStems.openNewWorld();
    }
}
