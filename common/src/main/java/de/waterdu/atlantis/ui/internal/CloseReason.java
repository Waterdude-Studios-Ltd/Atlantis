package de.waterdu.atlantis.ui.internal;

/**
 * Tells why an Atlantis menu closes, so that {@link AtlantisContainerMenuInternal#removed} runs the right hooks.
 */
public enum CloseReason {

    /**
     * The player closed the menu. The page can refuse with {@code onClose} or {@code DESTRUCT_PAGE}; then the same
     * inventory opens again on the next tick. Otherwise {@code afterClose} runs.
     */
    PLAYER,
    /**
     * Another Atlantis page, or the same page with new contents, replaces the menu. {@code onClose} and
     * {@code afterClose} do not run, because a page change is not a close. A draggable page gets {@code onChanged} with
     * {@code closed} set, because its inventory ends.
     */
    REPLACED,
    /**
     * Atlantis closes the menu, for example for {@link de.waterdu.atlantis.ui.api.AtlantisUI#close}, an addon teardown,
     * a logout, the end credits, or the death of a player with a draggable page. The page cannot refuse, and {@code
     * afterClose} runs once.
     */
    FORCED
}
