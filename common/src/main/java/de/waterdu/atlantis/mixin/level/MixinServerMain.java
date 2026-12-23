package de.waterdu.atlantis.mixin.level;

import de.waterdu.atlantis.trident.WorldGuard;
import net.minecraft.server.Main;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stops the start of a dedicated server if {@link WorldGuard} refuses to open the world.
 * <p>
 * Pinned to 1.21.1: {@code main} opens the folder of the world with its only call of {@code validateAndCreateAccess},
 * which makes the folder and its lock file. Before it, the game reads and writes only {@code eula.txt} and
 * {@code server.properties}, and both loaders have set up the mods: NeoForge loads them in {@code ServerModLoader},
 * and Fabric Loader before the read of {@code server.properties}. After the load of the data packs, {@code main} calls
 * {@code WorldStem.registries} once, before each write of the world. The GameTest servers of both loaders also run
 * {@code main} up to the first check, and leave it before the second.
 */
@Mixin(Main.class)
public abstract class MixinServerMain {

    /**
     * Ends the process with exit code 1 if the world must not open. A return from {@code main} is not enough, because a
     * thread of any mod can keep the process alive without a server.
     *
     * @param args the arguments of the server
     * @param ci the callback info
     */
    @Inject(
            method = "main",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/LevelStorageSource;validateAndCreateAccess(Ljava/lang/String;)Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;"),
            allow = 1
    )
    private static void atlantis$refuseWorld(String[] args, CallbackInfo ci) {
        if (WorldGuard.refusesServerStart(false)) {
            System.exit(1);
        }
    }

    /**
     * Checks again after the registries of the world loaded, and before {@code --forceUpgrade} or the first save of
     * {@code level.dat} writes the world.
     *
     * @param args the arguments of the server
     * @param ci the callback info
     */
    @Inject(method = "main", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/WorldStem;registries()Lnet/minecraft/core/LayeredRegistryAccess;"), allow = 1)
    private static void atlantis$refuseLoadedWorld(String[] args, CallbackInfo ci) {
        if (WorldGuard.refusesServerStart(true)) {
            System.exit(1);
        }
    }
}
