package de.waterdu.atlantis.mixin.neoforge;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.item.LootRolls;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Emits LOOT_TABLE_PRE and LOOT_TABLE_POST around the roll that NeoForge passes to its global loot modifiers, so that
 * LOOT_TABLE_POST sees the drops that the modifiers add, and canceling it removes them too. The rolls inside, also the
 * extra tables that modifiers roll, fire no events (see {@link LootRolls}).
 */
@Mixin(LootTable.class)
public abstract class MixinNeoForgeLootTable {

    /**
     * Emits LOOT_TABLE_PRE, rolls the table with the global loot modifiers, then emits LOOT_TABLE_POST with the drops.
     * Drops that a LOOT_TABLE_PRE listener adds come first. If a listener cancels LOOT_TABLE_PRE, the table does not
     * roll. If a listener cancels LOOT_TABLE_POST, the table gives no drops. A drop with more items than its maximum stack
     * size is split at the end, as the common mixin lets vanilla do for the drops of listeners on Fabric.
     *
     * @param context the loot context
     * @param original rolls the table and applies the global loot modifiers
     * @return the drops
     */
    @WrapMethod(method = "getRandomItems(Lnet/minecraft/world/level/storage/loot/LootContext;)Lit/unimi/dsi/fastutil/objects/ObjectArrayList;")
    private ObjectArrayList<ItemStack> atlantis$emitLootTableEvents(LootContext context, Operation<ObjectArrayList<ItemStack>> original) {
        if (LootRolls.isRolling()) {
            return original.call(context);
        }

        LootRolls.enter();
        try {
            var drops = new ObjectArrayList<ItemStack>();
            if (!Mods.events().emitLootTablePre(context, drops::add).cancelled()) {
                drops.addAll(original.call(context));
            }

            if (Mods.events().emitLootTablePost(context, drops).cancelled()) {
                return new ObjectArrayList<>();
            }

            var stacks = new ObjectArrayList<ItemStack>();
            drops.forEach(LootTable.createStackSplitter(context.getLevel(), stacks::add));
            return stacks;
        } finally {
            LootRolls.exit();
        }
    }
}
