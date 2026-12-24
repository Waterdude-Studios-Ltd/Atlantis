package de.waterdu.robot.client.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Reads where a container screen draws its slots.
 */
@Mixin(AbstractContainerScreen.class)
public interface AbstractContainerScreenAccessor {

    /**
     * @return the left edge of the screen, in GUI units
     */
    @Accessor("leftPos")
    int robot$leftPos();

    /**
     * @return the top edge of the screen, in GUI units
     */
    @Accessor("topPos")
    int robot$topPos();
}
