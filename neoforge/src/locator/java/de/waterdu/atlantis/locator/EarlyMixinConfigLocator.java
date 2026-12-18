package de.waterdu.atlantis.locator;

import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.locating.IDependencyLocator;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;

import java.util.List;

/**
 * Registers the mixin configs of the Tines early, through {@link EarlyMixinConfigs}, so that a Tine mixin can target
 * classes that load before mod construction.
 * <p>
 * It is a dependency locator with the lowest priority, so it runs after every candidate locator and after the
 * jar-in-jar locator of FML. Thus, it sees every mod file, nested ones too, and skips a Tine config whose name a mod
 * declares. A dependency locator of another mod with the same priority can run after it.
 * <p>
 * This class must not use classes of Atlantis: the service layer cannot see them.
 */
public final class EarlyMixinConfigLocator implements IDependencyLocator {

    private static final int PRIORITY = Integer.MIN_VALUE;

    /**
     * Registers the mixin configs of the Tines, and adds their early folder to the pipeline if a Tine has a config.
     *
     * @param loadedMods the mod files that FML found
     * @param pipeline the discovery pipeline
     */
    @Override
    public void scanMods(List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        EarlyMixinConfigs.register(FMLPaths.CONFIGDIR.get(), FMLPaths.MODSDIR.get(), loadedMods, pipeline);
    }

    /**
     * @return the lowest priority, so that this locator runs after the other dependency locators
     */
    @Override
    public int getPriority() {
        return PRIORITY;
    }

    /**
     * @return the name of the locator in the log of FML
     */
    @Override
    public String toString() {
        return "Atlantis early Tine mixin configs";
    }
}
