package de.waterdu.atlantis.mixin.pixelmon;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import de.waterdu.atlantis.mod.impl.pixelmon.HeldItemChanges;
import de.waterdu.atlantis.mod.impl.pixelmon.mixin.HeldItemPackets;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Makes the exchange of held items between two Pokémon in the PC screen happen for both or for none. Pixelmon changes one
 * after the other and ignores a cancelled change, so both would hold the same item. {@code PixelmonMixinPlugin} applies
 * the mixin only if the packet has both calls.
 */
@Pseudo
@Mixin(targets = "com.pixelmonmod.pixelmon.comm.packetHandlers.pc.SwapHeldItemPacket", remap = false)
public abstract class MixinSwapHeldItemPacket {

    @Unique
    private Pokemon atlantis$first;

    /**
     * Waits for the call for the second Pokémon, then exchanges the items of both.
     *
     * @param pokemon the Pokémon of this call
     * @param stack its new held item, which the other Pokémon holds
     * @param original changes the held item
     * @param context the context of the packet
     * @return {@code true} if the held item changed or will change
     */
    @WrapOperation(method = HeldItemPackets.HANDLE, at = @At(value = "INVOKE", target = HeldItemPackets.SET_HELD_ITEM))
    private boolean atlantis$changeBothOrNone(Pokemon pokemon, ItemStack stack, Operation<Boolean> original, IPayloadContext context) {
        var first = this.atlantis$first;
        if (first == null) {
            this.atlantis$first = pokemon;
            return true;
        }

        this.atlantis$first = null;
        return HeldItemChanges.swap((ServerPlayer) context.player(), first, pokemon, original::call);
    }
}
