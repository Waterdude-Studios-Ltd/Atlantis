package de.waterdu.tridentearly;

import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.trident.Tine;
import org.jspecify.annotations.Nullable;

/**
 * The main class of the early fixture Tine. It declares a synced value, so that the network GameTests have a synced
 * value of a loaded Tine.
 */
@Tine
public final class EarlyTine {

    /**
     * The per-player value {@code trident_early:points}, which is {@code 0} by default. The barb sets it.
     */
    public static @Nullable Synced<Integer> points;

    /**
     * Prevents instantiation.
     */
    private EarlyTine() {}

    /**
     * Declares the synced value.
     */
    @Tine.Barb
    static void barb() {
        points = Synced.perPlayer("trident_early", "points", Integer.class, 0);
    }
}
