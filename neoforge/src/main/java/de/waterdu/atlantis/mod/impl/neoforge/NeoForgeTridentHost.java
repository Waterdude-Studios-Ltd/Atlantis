package de.waterdu.atlantis.mod.impl.neoforge;

import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionCheck;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentHost;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.language.IModInfo;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Gives {@link Trident} the parts of NeoForge that it needs. It touches no Minecraft classes and does not use
 * {@code ModList}, so Trident can discover addons before Minecraft classes load.
 */
public class NeoForgeTridentHost implements TridentHost {

    private static final String AUTHORS = "authors";
    private static final String ISSUE_TRACKER = "issueTrackerURL";

    /**
     * @return the config directory from {@link FMLPaths#CONFIGDIR}
     */
    @Override
    public Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    /**
     * @return the mods folder from {@link FMLPaths#MODSDIR}
     */
    @Override
    public Path modsDirectory() {
        return FMLPaths.MODSDIR.get();
    }

    /**
     * Checks if the loading mod list of FML has the mod, or if Trident has loaded an addon with the ID.
     *
     * @param modId the ID of the mod or addon
     * @return {@code true} if the mod or addon is loaded
     */
    @Override
    public boolean isModLoaded(String modId) {
        return FMLLoader.getLoadingModList().getModFileById(modId) != null || Trident.isLoaded(modId);
    }

    /**
     * Checks if the distribution of FML is a dedicated server. FML sets it before mod discovery, and
     * {@link FMLLoader#getDist()} loads no Minecraft class, so the early addon discovery can ask it.
     *
     * @return {@code true} on a dedicated server, {@code false} on a client
     */
    @Override
    public boolean isDedicatedServer() {
        return FMLLoader.getDist().isDedicatedServer();
    }

    /**
     * Gets the info of the mods in the loading mod list of FML and of the loaded addons. The authors and the issue
     * tracker come from the mod config.
     *
     * @return the info of the mods. The mods of FML have no version check.
     */
    @Override
    public List<ModInfo> mods() {
        var mods = new ArrayList<ModInfo>();
        for (var mod : FMLLoader.getLoadingModList().getMods()) {
            mods.add(NeoForgeTridentHost.modInfo(mod, () -> VersionCheck.UNSUPPORTED));
        }

        mods.addAll(Trident.mods());
        return mods;
    }

    /**
     * Installs a {@link TridentClassLoader} as a child of the class loader of Atlantis.
     *
     * @param jars the jars and directories of the addons
     * @return the new class loader
     */
    @Override
    public ClassLoader addToClassPath(List<Path> jars) {
        return TridentClassLoader.install(jars, NeoForgeTridentHost.class.getClassLoader());
    }

    /**
     * Sets the source of the addon in the {@link TridentClassLoader} to its current generation. It does nothing if the
     * loader is not installed.
     *
     * @param container the addon with its new generation
     */
    @Override
    public void updateClassSource(AddonContainer container) {
        var loader = TridentClassLoader.instance();
        if (loader != null) {
            loader.update(container);
        }
    }

    /**
     * Removes the source of the addon from the {@link TridentClassLoader}. It does nothing if the loader is not
     * installed.
     *
     * @param addonId the ID of the addon
     */
    @Override
    public void removeClassSource(String addonId) {
        var loader = TridentClassLoader.instance();
        if (loader != null) {
            loader.remove(addonId);
        }
    }

    /**
     * Builds the bytes of a loaded mixin target again with {@link NeoForgeMixinTargets}.
     *
     * @param className the binary name of the target
     * @return the new bytes of the target
     */
    @Override
    public byte[] retransformTarget(String className) {
        return NeoForgeMixinTargets.retransform(className);
    }

    /**
     * Creates the info of a NeoForge mod. The authors and the issue tracker come from the mod config.
     *
     * @param mod the mod
     * @param versionCheck gets the result of the update check for the mod
     * @return the info of the mod
     */
    static ModInfo modInfo(IModInfo mod, Supplier<VersionCheck> versionCheck) {
        var authors = mod.getConfig().getConfigElement(AUTHORS).map(String::valueOf).map(List::of).orElse(List.of());
        var tracker = mod.getOwningFile().getConfig().getConfigElement(ISSUE_TRACKER).map(String::valueOf).orElse(null);

        return new ModInfo(
                mod.getModId(),
                mod.getDisplayName(),
                mod.getVersion().toString(),
                authors,
                tracker,
                versionCheck
        );
    }
}
