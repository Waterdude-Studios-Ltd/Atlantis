package de.waterdu.atlantis.locator;

import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.locating.IDependencyLocator;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Registers the mixin configs of the addons early, through {@link EarlyMixinConfigs}, so that an addon mixin can target
 * classes that load before mod construction.
 * <p>
 * It is a dependency locator with the lowest priority, so it runs after every candidate locator and after the
 * jar-in-jar locator of FML. Thus, it sees every mod file, nested ones too, and skips an addon config whose name a mod
 * declares. A dependency locator of another mod with the same priority can run after it.
 * <p>
 * This class must not use classes of Atlantis: the service layer cannot see them.
 */
public final class EarlyMixinConfigLocator implements IDependencyLocator {

    private static final int PRIORITY = Integer.MIN_VALUE;
    private static final Logger LOGGER = LoggerFactory.getLogger(EarlyMixinConfigLocator.class);

    /**
     * Registers the mixin configs of the addons, and adds their early folder to the pipeline if an addon has a config.
     * It never fails the launch: an error, also one that stops {@link EarlyMixinConfigs} from loading, is logged, and
     * Trident adds the configs later. FML loader 4.0.45 ({@code ModDiscoverer}) catches only a
     * {@code ModLoadingException} of a dependency locator.
     *
     * @param loadedMods the mod files that FML found
     * @param pipeline the discovery pipeline
     */
    @Override
    public void scanMods(List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        try {
            EarlyMixinConfigs.register(FMLPaths.CONFIGDIR.get(), FMLPaths.MODSDIR.get(), loadedMods, pipeline);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError error) {
                throw error;
            }

            LOGGER.error("Failed to register the mixin configs of the addons early, so they apply only to classes that load later", e);
        }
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
        return "Atlantis early addon mixin configs";
    }
}
