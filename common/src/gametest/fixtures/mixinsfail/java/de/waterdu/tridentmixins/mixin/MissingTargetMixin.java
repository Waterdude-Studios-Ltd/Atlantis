package de.waterdu.tridentmixins.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * A mixin for a class of a mod that is not installed.
 */
@Mixin(targets = "com.example.absent.AbsentClass")
public abstract class MissingTargetMixin {

    /**
     * @return the version of this mixin
     */
    @Unique
    private static int tridentMixins$missing() {
        return 3;
    }
}
