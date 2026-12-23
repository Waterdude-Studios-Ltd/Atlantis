package de.waterdu.atlantis.occasion.guide;

import java.util.UUID;

/**
 * The fees of {@link MyAddon}.
 */
final class Fees {

    /**
     * Prevents instantiation.
     */
    private Fees() {}

    /**
     * Takes a fee.
     *
     * @param player the UUID of the player
     */
    static void take(UUID player) {
        // noop
    }

    /**
     * Gives a fee back.
     *
     * @param player the UUID of the player, who can be offline
     */
    static void giveBack(UUID player) {
        // noop
    }
}
