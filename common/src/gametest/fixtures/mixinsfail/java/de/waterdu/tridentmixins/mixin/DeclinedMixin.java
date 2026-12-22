package de.waterdu.tridentmixins.mixin;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * A mixin that the plugin of the config declines, although its target exists.
 */
@Mixin(MinecraftServer.class)
public abstract class DeclinedMixin {

    /**
     * @return the version of this mixin
     */
    @Unique
    private static int tridentMixins$declined() {
        return 3;
    }
}
