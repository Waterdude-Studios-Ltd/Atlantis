package de.waterdu.atlantis.client;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.trident.AddonContainer;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.ClientPart;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import de.waterdu.atlantis.util.java.ExceptionUtils;

import java.util.ArrayList;

/**
 * Starts the client side of Atlantis and of the addons. Only the client entry points of the loaders call it, so a
 * dedicated server never loads it.
 */
public final class AtlantisClient {

    private AtlantisClient() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Installs the client delegate for {@link Mods#client()}, then calls the {@link Addon.Client} method of each loaded
     * addon, in load order, as that addon for {@link AddonOwnership}. It skips an addon whose {@code client} value is
     * {@code none}, and logs a warning if that addon has the method. After the method of an addon ran, also when it
     * threw, the addon needs a restart to change ({@link AddonRegistries#CLIENT_PART}), because its client part cannot
     * run again. An addon whose client class cannot load is logged as an error, and is not in the log of the started
     * client parts. Each loader calls this last in its client entry point: Fabric in {@code onInitializeClient}, NeoForge
     * in the constructor of its client mod class, during mod construction.
     *
     * @param delegate the client delegate of the loader
     * @throws IllegalStateException if the client already started
     */
    public static void start(ClientDelegate delegate) {
        Mods.installClient(delegate);

        var started = new ArrayList<String>();
        for (var addon : Trident.addons()) {
            if (AtlantisClient.runClientEntryPoint(addon)) {
                started.add(addon.id());
            }
        }

        if (!started.isEmpty()) {
            TridentLogger.info("Started the client part of {} {}: {}", started.size(), started.size() == 1 ? "addon" : "addons", String.join(", ", started));
        }
    }

    /**
     * Calls the {@link Addon.Client} method of the addon as the addon, and marks the addon with
     * {@link AddonRegistries#CLIENT_PART}. If the client class cannot load, it logs an error and does not mark the
     * addon, because nothing of it ran.
     *
     * @param addon the addon
     * @return {@code true} if the method ran, also when it threw
     */
    private static boolean runClientEntryPoint(AddonContainer addon) {
        var entryClass = addon.clientEntryClass();
        if (entryClass == null) {
            return false;
        }

        if (addon.metadata().client() == ClientPart.NONE) {
            TridentLogger.warn("Addon {} has an @Addon.Client method in {}, but its client value is none, so it does not run. Set client to optional or required in addon.json.", addon.id(), entryClass);
            return false;
        }

        try {
            var clientClass = Class.forName(entryClass, false, Trident.classLoader());
            AddonOwnership.runAs(addon.id(), () -> Bootstrapper.invokeStatic(clientClass, Addon.Client.class));
        } catch (ClassNotFoundException | LinkageError e) {
            TridentLogger.error("Failed to load client class " + entryClass + " of addon " + addon.id() + ", so its client part does not run", e);
            return false;
        }

        AddonRegistries.markRestartRequired(addon.id(), AddonRegistries.CLIENT_PART);
        return true;
    }
}
