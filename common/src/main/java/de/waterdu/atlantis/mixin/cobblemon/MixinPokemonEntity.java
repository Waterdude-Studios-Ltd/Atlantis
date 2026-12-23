package de.waterdu.atlantis.mixin.cobblemon;

import com.cobblemon.mod.common.pokemon.Pokemon;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Cancellable;
import de.waterdu.atlantis.mod.impl.cobblemon.event.CobblemonHeldItems;
import de.waterdu.atlantis.mod.impl.cobblemon.mixin.HeldItemMethods;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ends the offer of a held or cosmetic item when a listener of any mod cancels the change. Cobblemon would give the
 * offered stack to the player again, although it is still in the hand, and tell the player that the Pokémon got the item.
 * {@code CobblemonMixinPlugin} applies the mixin only if the method has the calls that it needs.
 */
@Pseudo
@Mixin(targets = "com.cobblemon.mod.common.entity.pokemon.PokemonEntity", remap = false)
public abstract class MixinPokemonEntity {

    /**
     * Changes the held item, and returns from the offer if the change was refused. The offer then gives {@code false}, as
     * for an item that the Pokémon cannot hold. Checked in Cobblemon 1.8.3: only the handler of the interaction wheel
     * offers items, and it ignores the result.
     *
     * @param pokemon the Pokémon
     * @param stack the offered stack
     * @param decrement {@code true} if Cobblemon takes an item from the stack
     * @param aiCanDrop {@code true} if the Pokémon can drop the item by itself
     * @param original changes the held item
     * @param result the result of the offer
     * @return the stack for the player
     */
    @WrapOperation(method = HeldItemMethods.OFFER_ITEM, at = @At(value = "INVOKE", target = HeldItemMethods.SWAP_HELD_ITEM, remap = false), remap = false)
    private ItemStack atlantis$endRefusedOffer(Pokemon pokemon, ItemStack stack, boolean decrement, boolean aiCanDrop, Operation<ItemStack> original, @Cancellable CallbackInfoReturnable<Boolean> result) {
        var swap = CobblemonHeldItems.swap(pokemon, stack, () -> original.call(pokemon, stack, decrement, aiCanDrop));
        if (swap.refused()) {
            result.setReturnValue(false);
        }

        return swap.returned();
    }

    /**
     * Changes the cosmetic item, and returns from the offer if the change was refused, as for a held item.
     *
     * @param pokemon the Pokémon
     * @param stack the offered stack
     * @param decrement {@code true} if Cobblemon takes an item from the stack
     * @param original changes the cosmetic item
     * @param result the result of the offer
     * @return the stack for the player
     */
    @WrapOperation(method = HeldItemMethods.OFFER_ITEM, at = @At(value = "INVOKE", target = HeldItemMethods.SWAP_COSMETIC_ITEM, remap = false), remap = false)
    private ItemStack atlantis$endRefusedCosmeticOffer(Pokemon pokemon, ItemStack stack, boolean decrement, Operation<ItemStack> original, @Cancellable CallbackInfoReturnable<Boolean> result) {
        var swap = CobblemonHeldItems.swap(pokemon, stack, () -> original.call(pokemon, stack, decrement));
        if (swap.refused()) {
            result.setReturnValue(false);
        }

        return swap.returned();
    }
}
