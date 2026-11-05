package de.waterdu.atlantis.mixin.item;

import net.minecraft.world.level.storage.loot.LootContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Set;

/**
 * Gives access to the elements that a loot context is in the middle of, such as the loot tables that roll.
 */
@Mixin(LootContext.class)
public interface MixinLootContext {

    /**
     * @return the elements that the context visits now. The set is empty when no loot table rolls.
     */
    @Accessor("visitedElements")
    Set<LootContext.VisitedEntry<?>> atlantis$getVisitedElements();
}
