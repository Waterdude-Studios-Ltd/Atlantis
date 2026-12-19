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
     * Another Atlantis page, or the same page with new contents, replaces the menu. No close hooks run, because a
     * page change is not a close.
     */
    REPLACED,
    /**
     * Atlantis closes the menu, for example for {@link de.waterdu.atlantis.ui.api.AtlantisUI#close}, an addon teardown
     * or a disconnect. The page cannot refuse, and {@code afterClose} runs once.
     */
    FORCED
}
