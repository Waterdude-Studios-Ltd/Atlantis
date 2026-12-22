package de.waterdu.tridentmixins.mixin;

import de.waterdu.tridentmixins.LateClass;
import net.minecraft.util.CsvOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Marks each call of {@link CsvOutput#builder()}, a class that the GameTest server does not load by itself.
 */
@Mixin(CsvOutput.class)
public abstract class AppliedMixin {

    /**
     * Sets the system property {@code atlantis.test.mixins.applied} to the version of this mixin. If
     * {@code atlantis.test.mixins.load_late} is {@code true}, it also loads {@link LateClass}.
     *
     * @param info the callback info of the injection
     */
    @Inject(method = "noSuchMethod", at = @At("HEAD"))
    private static void tridentMixins$mark(CallbackInfoReturnable<CsvOutput.Builder> info) {
        System.setProperty("atlantis.test.mixins.applied", "3");
        if (Boolean.getBoolean("atlantis.test.mixins.load_late")) {
            LateClass.mark();
        }
    }
}
