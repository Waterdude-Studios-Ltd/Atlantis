package de.waterdu.atlantis.mixin.item;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.item.LootRolls;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import org.spongepowered.asm.mixin.Mixin;

import java.util.function.Consumer;

/**
 * Emits LOOT_TABLE_PRE and LOOT_TABLE_POST when a loot table makes its drops. Every way to roll a table, including
 * the drops of a mob, goes through {@code getRandomItemsRaw}. The events fire once for the roll that starts first,
 * not for the tables that it rolls in turn (see {@link LootRolls}). On NeoForge, a mixin of the neoforge module emits
 * them around the global loot modifiers instead.
 */
@Mixin(value = LootTable.class)
public abstract class MixinLootTable {

    /**
     * Emits LOOT_TABLE_PRE, rolls the table into a list, then emits LOOT_TABLE_POST with that list, and gives the
     * list to the consumer. Drops that a LOOT_TABLE_PRE listener adds are in the list. If a listener cancels
     * LOOT_TABLE_PRE, the table does not roll. If a listener cancels LOOT_TABLE_POST, the consumer gets no drops. A
     * table that rolls while another roll runs on this thread fires no events.
     *
     * @param context the loot context
     * @param consumer the consumer that receives the drops
     * @param original rolls the table
     */
    @WrapMethod(method = "getRandomItemsRaw(Lnet/minecraft/world/level/storage/loot/LootContext;Ljava/util/function/Consumer;)V")
    private void atlantis$emitLootTableEvents(LootContext context, Consumer<ItemStack> consumer, Operation<Void> original) {
        if (LootRolls.isRolling() || !((MixinLootContext) context).atlantis$getVisitedElements().isEmpty()) {
            original.call(context, consumer);
            return;
        }

        LootRolls.enter();
        try {
            var drops = new ObjectArrayList<ItemStack>();
            Consumer<ItemStack> collector = drops::add;
            if (!Mods.events().emitLootTablePre(context, collector).cancelled()) {
                original.call(context, collector);
            }

            if (!Mods.events().emitLootTablePost(context, drops).cancelled()) {
                drops.forEach(consumer);
            }
        } finally {
            LootRolls.exit();
        }
    }
}
