package de.waterdu.atlantis.mod.impl.cobblemon.mixin;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.lang.StackWalker.StackFrame;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Finds out from the running methods where a change of a held or cosmetic item comes from. The event of Cobblemon does not
 * tell it. No Fabric mapping changes these names.
 */
public final class HeldItemFrames {

    private static final Set<String> CHANGES = Set.of("swapHeldItem", "swapCosmeticItem");
    private static final String HELD_ITEMS = "de.waterdu.atlantis.mod.impl.cobblemon.event.CobblemonHeldItems";
    private static final String SWAP = "swap";

    private HeldItemFrames() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks if the running event belongs to the change that {@code CobblemonHeldItems.swap} started, and not to a change
     * that a listener makes meanwhile.
     *
     * @param frames the running methods, the innermost first
     * @return {@code true} if only one change runs in {@code CobblemonHeldItems.swap}
     */
    public static boolean isOutermostChange(Stream<StackFrame> frames) {
        return frames
                .takeWhile(frame -> !frame.getClassName().equals(HELD_ITEMS) || !frame.getMethodName().equals(SWAP))
                .filter(frame -> frame.getClassName().equals(HeldItemMethods.POKEMON) && CHANGES.contains(frame.getMethodName()))
                .count() == 1;
    }

    /**
     * Finds the mixin that has no effect on the running change. With a working mixin, its handler calls the change, and not
     * the method of Cobblemon itself. If another mod moved the change to a method of its own, this does not find it.
     *
     * @param frames the running methods, the innermost first
     * @return the simple name of the mixin class, or {@code null} if the change does not come from the code of a mixin
     */
    public static @Nullable String bypassedMixin(Stream<StackFrame> frames) {
        return frames
                .dropWhile(frame -> !frame.getClassName().equals(HeldItemMethods.POKEMON))
                .dropWhile(frame -> frame.getClassName().equals(HeldItemMethods.POKEMON))
                .findFirst()
                .flatMap(caller -> HeldItemMethods.CHANGES.entrySet().stream().filter(entry -> HeldItemFrames.isTarget(caller, entry.getValue())).findFirst())
                .map(Map.Entry::getKey)
                .orElse(null);
    }

    /**
     * Checks if a running method is the one that a mixin changes.
     *
     * @param frame the running method
     * @param change what the mixin changes
     * @return {@code true} if it is the method
     */
    private static boolean isTarget(StackFrame frame, HeldItemMethods.Change change) {
        return frame.getClassName().equals(change.target().owner()) && frame.getMethodName().equals(change.target().name());
    }
}
