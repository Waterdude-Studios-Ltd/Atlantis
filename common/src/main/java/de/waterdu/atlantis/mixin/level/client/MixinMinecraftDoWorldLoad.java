package de.waterdu.atlantis.mixin.level.client;

import de.waterdu.atlantis.client.WorldGuardScreens;
import de.waterdu.atlantis.trident.WorldGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.server.DownloadedPackSource;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stops a world that must not open after its registries loaded. Every way to open a world on a client ends in
 * {@code doWorldLoad}, also that of a mod with its own menu. Its first write is {@code level.dat}, after the head.
 */
@Mixin(Minecraft.class)
public abstract class MixinMinecraftDoWorldLoad {

    /**
     * The level of the client, or {@code null} in the menu.
     */
    @Shadow
    public @Nullable ClientLevel level;

    /**
     * @return the source of the resource packs of servers and worlds
     */
    @Shadow
    public abstract DownloadedPackSource getDownloadedPackSource();

    /**
     * Releases the world, as the game does when the player cancels before this point, and shows the reason. The button
     * goes to the title screen, or back to the game if the player is still in a level.
     *
     * @param levelStorage the open folder of the world
     * @param packRepository the packs of the world
     * @param worldStem the loaded data of the world
     * @param newWorld {@code true} for a new world
     * @param ci the callback info
     */
    @Inject(method = "doWorldLoad", at = @At("HEAD"), cancellable = true)
    private void atlantis$refuseLoadedWorld(LevelStorageSource.LevelStorageAccess levelStorage, PackRepository packRepository, WorldStem worldStem, boolean newWorld, CallbackInfo ci) {
        var minecraft = (Minecraft) (Object) this;
        if (!WorldGuardScreens.refuse(minecraft, WorldGuard.afterRegistries(), () -> minecraft.setScreen(null))) {
            return;
        }

        if (this.level == null) {
            this.getDownloadedPackSource().popAll();
        }

        worldStem.close();
        levelStorage.safeClose();
        ci.cancel();
    }
}
