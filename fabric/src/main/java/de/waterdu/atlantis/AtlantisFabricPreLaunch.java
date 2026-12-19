package de.waterdu.atlantis;

import de.waterdu.atlantis.mod.impl.fabric.FabricTridentHost;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

/**
 * Discovers addons at the {@code preLaunch} entrypoint, before Minecraft classes load, so that addon mixins can target
 * nearly any class.
 */
public class AtlantisFabricPreLaunch implements PreLaunchEntrypoint {

    /**
     * Runs {@link Bootstrapper#discoverAddons} with a new {@link FabricTridentHost}.
     */
    @Override
    public void onPreLaunch() {
        Bootstrapper.discoverAddons(new FabricTridentHost());
    }
}
