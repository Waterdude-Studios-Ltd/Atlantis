package de.waterdu.atlantis.mixin.pixelmon;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import de.waterdu.atlantis.mod.impl.pixelmon.HeldItemChanges;
import de.waterdu.atlantis.mod.impl.pixelmon.mixin.HeldItemPackets;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Keeps the held item of a Pokémon when a listener cancels that the player withdraws it to the inventory in the PC
 * screen. Pixelmon moves the item first and ignores a cancelled change. {@code PixelmonMixinPlugin} applies the mixin
 * only if the packet has both calls.
 */
@Pseudo
@Mixin(targets = "com.pixelmonmod.pixelmon.comm.packetHandlers.pc.WithdrawHeldItemPacket", remap = false)
public abstract class MixinWithdrawHeldItemPacket {

    /**
     * Does not add the held item yet, which the Pokémon still has.
     *
     * @param inventory the inventory
     * @param stack the held item
     * @param original adds the item
     * @return {@code true} if the inventory has room, so that Pixelmon takes the item from the Pokémon
     */
    @WrapOperation(method = HeldItemPackets.HANDLE, at = @At(value = "INVOKE", target = HeldItemPackets.ADD))
    private boolean atlantis$checkRoom(Inventory inventory, ItemStack stack, Operation<Boolean> original) {
        return HeldItemChanges.fits(inventory, stack);
    }

    /**
     * Takes the held item from the Pokémon and gives it to the player.
     *
     * @param pokemon the Pokémon
     * @param stack the new held item, which is {@code null}
     * @param original changes the held item
     * @param context the context of the packet
     * @return {@code true} if the held item changed
     */
    @WrapOperation(method = HeldItemPackets.HANDLE, at = @At(value = "INVOKE", target = HeldItemPackets.SET_HELD_ITEM))
    private boolean atlantis$withdraw(Pokemon pokemon, ItemStack stack, Operation<Boolean> original, IPayloadContext context) {
        return HeldItemChanges.withdraw((ServerPlayer) context.player(), pokemon, original::call);
    }
}
