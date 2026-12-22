package de.waterdu.tridentmixins.mixin;

import net.minecraft.util.CsvOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * A mixin that the config lists only for clients, so a dedicated server does not apply it.
 */
@Mixin(CsvOutput.class)
public abstract class OtherSideMixin {

    /**
     * @return the version of this mixin
     */
    @Unique
    private static int tridentMixins$client() {
        return 1;
    }
}
