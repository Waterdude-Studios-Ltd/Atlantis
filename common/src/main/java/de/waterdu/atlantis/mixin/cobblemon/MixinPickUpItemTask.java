package de.waterdu.atlantis.mixin.cobblemon;

import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import de.waterdu.atlantis.mod.impl.cobblemon.event.CobblemonHeldItems;
import de.waterdu.atlantis.mod.impl.cobblemon.mixin.HeldItemMethods;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Leaves an item on the ground when a listener of any mod cancels that a Pokémon picks it up. Cobblemon would drop the
 * stack a second time. {@code CobblemonMixinPlugin} applies the mixin only if the method has the calls that it needs.
 */
@Pseudo
@Mixin(targets = "com.cobblemon.mod.common.entity.pokemon.ai.tasks.PickUpItemTask", remap = false)
public abstract class MixinPickUpItemTask {

    /**
     * Waits with the effect of the pick-up until the held item changed. The effect plays the sound, and it takes the item
     * from the stack that the clients show.
     *
     * @param entity the entity of the Pokémon
     * @param item the item entity
     * @param amount the number of items
     * @param original shows the effect
     * @param effect holds the effect for the change
     */
    @WrapOperation(method = HeldItemMethods.PICK_UP, at = {
            @At(value = "INVOKE", target = HeldItemMethods.TAKE, remap = false),
            @At(value = "INVOKE", target = HeldItemMethods.TAKE_INTERMEDIARY, remap = false)
    }, remap = false)
    private static void atlantis$delayEffect(PokemonEntity entity, Entity item, int amount, Operation<Void> original, @Share("effect") LocalRef<Runnable> effect) {
        effect.set(() -> original.call(entity, item, amount));
    }

    /**
     * Changes the held item, then shows the effect of the pick-up. A refused change has no effect, and the Pokémon drops
     * nothing.
     *
     * @param pokemon the Pokémon
     * @param stack the stack of the item entity
     * @param decrement not used by Cobblemon, because {@code defaults} selects the default value
     * @param aiCanDrop not used by Cobblemon, because {@code defaults} selects the default value
     * @param defaults the bits of the parameters that get their default value
     * @param marker the marker of Kotlin for the call with default values
     * @param original changes the held item
     * @param effect holds the effect of the pick-up
     * @return the stack that the Pokémon drops
     */
    @WrapOperation(method = HeldItemMethods.PICK_UP, at = @At(value = "INVOKE", target = HeldItemMethods.SWAP_HELD_ITEM_DEFAULT, remap = false), remap = false)
    private static ItemStack atlantis$leaveRefusedItem(Pokemon pokemon, ItemStack stack, boolean decrement, boolean aiCanDrop, int defaults, Object marker, Operation<ItemStack> original, @Share("effect") LocalRef<Runnable> effect) {
        var swap = CobblemonHeldItems.swap(pokemon, stack, () -> original.call(pokemon, stack, decrement, aiCanDrop, defaults, marker));
        if (swap.refused()) {
            return ItemStack.EMPTY;
        }

        if (effect.get() != null) {
            effect.get().run();
        }

        return swap.returned();
    }
}
