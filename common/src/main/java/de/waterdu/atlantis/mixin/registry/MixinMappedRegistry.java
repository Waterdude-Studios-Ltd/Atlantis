package de.waterdu.atlantis.mixin.registry;

import net.minecraft.core.MappedRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Reads and sets the frozen flag of a registry, so that runtime dimension types can be added to the frozen dimension
 * type registry. Vanilla has no {@code unfreeze()}; NeoForge has one, but common code compiles against vanilla.
 */
@Mixin(MappedRegistry.class)
public interface MixinMappedRegistry {

    /**
     * Checks if the registry is frozen.
     *
     * @return {@code true} if the registry is frozen
     */
    @Accessor("frozen")
    boolean atlantis$isFrozen();

    /**
     * Sets the frozen flag of the registry. Call {@link MappedRegistry#freeze()} to freeze it again, because that also
     * binds the values.
     *
     * @param frozen the new value of the flag
     */
    @Accessor("frozen")
    void atlantis$setFrozen(boolean frozen);
}
