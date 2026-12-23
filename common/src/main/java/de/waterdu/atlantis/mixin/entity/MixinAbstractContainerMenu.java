package de.waterdu.atlantis.mixin.entity;

import net.minecraft.world.inventory.AbstractContainerMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Gives access to the state of a drag in an {@link AbstractContainerMenu}.
 */
@Mixin(AbstractContainerMenu.class)
public interface MixinAbstractContainerMenu {

    /**
     * @return the step of the open drag, or {@code 0} if no drag is open
     */
    @Accessor("quickcraftStatus")
    int atlantis$getQuickcraftStatus();

    /**
     * Ends the open drag without an effect.
     */
    @Invoker("resetQuickCraft")
    void atlantis$resetQuickCraft();
}
