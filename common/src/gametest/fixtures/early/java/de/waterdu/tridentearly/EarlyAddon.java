package de.waterdu.tridentearly;

import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.trident.Addon;
import org.jspecify.annotations.Nullable;

/**
 * The main class of the early fixture addon. It declares a synced value, so that the network GameTests have a synced
 * value of a loaded addon.
 */
@Addon
public final class EarlyAddon {

    /**
     * The per-player value {@code trident_early:points}, which is {@code 0} by default. The setup method sets it.
     */
    public static Synced.@Nullable PerPlayer<Integer> points;

    /**
     * Prevents instantiation.
     */
    private EarlyAddon() {}

    /**
     * Declares the synced value.
     */
    @Addon.Setup
    static void setup() {
        points = Synced.perPlayer("trident_early", "points", Integer.class, 0);
    }
}
