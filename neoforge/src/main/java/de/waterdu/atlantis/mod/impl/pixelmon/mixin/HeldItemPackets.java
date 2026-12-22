package de.waterdu.atlantis.mod.impl.pixelmon.mixin;

import de.waterdu.atlantis.util.java.ExceptionUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Names the code of Pixelmon's held item packets that the mixins in {@code de.waterdu.atlantis.mixin.pixelmon} change.
 * Checked in the bytecode of Pixelmon 9.4.2. It names no class of Pixelmon or Minecraft, because
 * {@link PixelmonMixinPlugin} uses it before these classes load.
 */
public final class HeldItemPackets {

    public static final String HANDLE = "handlePacket(Lnet/neoforged/neoforge/network/handling/IPayloadContext;)V";
    public static final String SET_CARRIED = "Lnet/minecraft/world/inventory/InventoryMenu;setCarried(Lnet/minecraft/world/item/ItemStack;)V";
    public static final String ADD = "Lnet/minecraft/world/entity/player/Inventory;add(Lnet/minecraft/world/item/ItemStack;)Z";
    public static final String DROP = "Lnet/minecraft/server/level/ServerPlayer;drop(Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/entity/item/ItemEntity;";
    public static final String SET_HELD_ITEM = "Lcom/pixelmonmod/pixelmon/api/pokemon/Pokemon;setHeldItem(Lnet/minecraft/world/item/ItemStack;)Z";

    /**
     * The names of the methods that move an item. A packet that calls another one of them than in {@link #CALLS} changed.
     */
    static final Set<String> MOVES = Set.of(
            "setCarried", "add", "drop", "setHeldItem", "setItem", "setItemInHand", "setItemSlot", "placeItemBackInInventory",
            "removeItem", "removeItemNoUpdate"
    );

    /**
     * The calls that move items in the packet of each mixin, in the order of the code.
     */
    static final Map<String, List<String>> CALLS = Map.of(
            "MixinSetHeldItemPacket", List.of(SET_CARRIED, ADD, DROP, SET_HELD_ITEM),
            "MixinSwapHeldItemPacket", List.of(SET_HELD_ITEM, SET_HELD_ITEM),
            "MixinWithdrawHeldItemPacket", List.of(ADD, SET_HELD_ITEM)
    );

    private HeldItemPackets() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }
}
