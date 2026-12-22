package de.waterdu.tridentmixins.mixin;

import net.minecraft.util.CsvOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Marks each call of {@link CsvOutput#builder()} too. The plugin of the config adds this mixin.
 */
@Mixin(CsvOutput.class)
public abstract class PluginMixin {

    /**
     * Sets the system property {@code atlantis.test.mixins.plugin} to the version of this mixin.
     *
     * @param info the callback info of the injection
     */
    @Inject(method = "builder", at = @At("HEAD"))
    private static void tridentMixins$markPlugin(CallbackInfoReturnable<CsvOutput.Builder> info) {
        System.setProperty("atlantis.test.mixins.plugin", "2");
    }
}
