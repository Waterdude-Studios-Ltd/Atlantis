package de.waterdu.atlantis.mixin.pixelmon;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.pixelmonmod.pixelmon.api.pokemon.Pokemon;
import de.waterdu.atlantis.mod.impl.pixelmon.HeldItemChanges;
import de.waterdu.atlantis.mod.impl.pixelmon.mixin.HeldItemPackets;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Lets {@link HeldItemChanges} move the items when a player clicks a Pokémon in the inventory screen, so that a listener
 * that cancels the change, or does something with the player, loses and duplicates nothing. {@code PixelmonMixinPlugin}
 * applies the mixin only if the packet has all the calls that it changes.
 */
@Pseudo
@Mixin(targets = "com.pixelmonmod.pixelmon.comm.packetHandlers.SetHeldItemPacket", remap = false)
public abstract class MixinSetHeldItemPacket {

    @Unique
    private ItemStack atlantis$predicted;

    /**
     * Leaves the cursor as it is, and remembers what Pixelmon would set, which the client shows already.
     *
     * @param menu the inventory menu
     * @param stack the new stack on the cursor
     * @param original sets the stack
     */
    @WrapOperation(method = HeldItemPackets.HANDLE, at = @At(value = "INVOKE", target = HeldItemPackets.SET_CARRIED))
    private void atlantis$keepCursor(InventoryMenu menu, ItemStack stack, Operation<Void> original) {
        this.atlantis$predicted = stack.copy();
    }

    /**
     * Does not add the old held item, which the Pokémon still has.
     *
     * @param inventory the inventory
     * @param stack the old held item
     * @param original adds the item
     * @return {@code true}, so that Pixelmon does not drop the item
     */
    @WrapOperation(method = HeldItemPackets.HANDLE, at = @At(value = "INVOKE", target = HeldItemPackets.ADD))
    private boolean atlantis$keepHeldItem(Inventory inventory, ItemStack stack, Operation<Boolean> original) {
        return true;
    }

    /**
     * Changes the held item and moves the other items.
     *
     * @param pokemon the Pokémon
     * @param stack the new held item
     * @param original changes the held item
     * @param context the context of the packet
     * @return {@code true} if the held item changed
     */
    @WrapOperation(method = HeldItemPackets.HANDLE, at = @At(value = "INVOKE", target = HeldItemPackets.SET_HELD_ITEM))
    private boolean atlantis$exchange(Pokemon pokemon, ItemStack stack, Operation<Boolean> original, IPayloadContext context) {
        return HeldItemChanges.exchange((ServerPlayer) context.player(), pokemon, stack, this.atlantis$predicted, original::call);
    }
}
