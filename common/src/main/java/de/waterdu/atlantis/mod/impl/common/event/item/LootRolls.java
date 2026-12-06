package de.waterdu.atlantis.mod.impl.common.event.item;

import de.waterdu.atlantis.util.java.ExceptionUtils;

/**
 * Counts the loot tables that roll on the current thread, so that LOOT_TABLE_PRE and LOOT_TABLE_POST fire only once,
 * for the outermost roll. Tables that a roll rolls in turn, also through a NeoForge global loot modifier, fire no
 * events.
 */
public final class LootRolls {

    private static final ThreadLocal<int[]> DEPTH = ThreadLocal.withInitial(() -> new int[1]);

    private LootRolls() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * @return {@code true} if a loot table rolls on this thread now
     */
    public static boolean isRolling() {
        return DEPTH.get()[0] > 0;
    }

    /**
     * Records that a loot table starts to roll on this thread. Call {@link #exit()} in a {@code finally} block.
     */
    public static void enter() {
        DEPTH.get()[0]++;
    }

    /**
     * Records that a loot table ended its roll on this thread.
     */
    public static void exit() {
        DEPTH.get()[0]--;
    }
}
