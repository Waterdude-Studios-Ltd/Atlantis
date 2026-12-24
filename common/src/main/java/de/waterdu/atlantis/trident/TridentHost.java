package de.waterdu.atlantis.trident;

import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonSource;

import org.jspecify.annotations.Nullable;

import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;

/**
 * Gives {@link Trident} the parts of the mod loader that it needs to discover and load addons.
 */
public interface TridentHost {

    /**
     * @return the config directory of the mod loader
     */
    Path configDir();

    /**
     * Gives the folder where the mod loader finds mod jars. Trident also finds addon jars there. By default, this
     * returns {@code null}, and Trident finds addons only in its own folder.
     *
     * @return the mods folder of the mod loader, or {@code null} if the loader has none
     */
    default @Nullable Path modsDirectory() {
        return null;
    }

    /**
     * Checks if a mod with the ID is loaded.
     *
     * @param modId the ID of the mod
     * @return {@code true} if the mod is loaded
     */
    boolean isModLoaded(String modId);

    /**
     * @return the info of the loaded mods
     */
    List<ModInfo> mods();

    /**
     * Checks if the game runs as a dedicated server. Trident asks this at discovery, before any Minecraft class
     * loads, so an implementation must load no Minecraft class. On a dedicated server, Trident leaves out the client
     * classes of each addon.
     *
     * @return {@code true} on a dedicated server, {@code false} on a client, also when it runs a single player world
     */
    boolean isDedicatedServer();

    /**
     * Gets the version of any loaded mod, also of mods that {@link #mods()} leaves out, such as built-in mods, nested
     * mods and the modules of an API. By default, this reads {@link #mods()}.
     *
     * @param modId the ID of the mod
     * @return the version of the mod, or {@code null} if no mod with the ID is loaded
     */
    default @Nullable String modVersion(String modId) {
        for (var mod : this.mods()) {
            if (mod.id().equals(modId)) {
                return mod.version();
            }
        }
        return null;
    }

    /**
     * Makes the classes in the jars loadable. Trident gives only the shadow jar of each addon jar. The paths of a dev
     * addon, directories or jars, come only through {@link #updateClassSource}, whose source leaves out the client
     * classes on a dedicated server. Trident calls this once for each addon, each one after its dependencies, so that
     * one addon that fails does not stop the others. The class loader that it returns must also load the addons of the
     * earlier calls. By default, this creates a new class loader whose parent is {@link Trident#classLoader()}, the
     * class loader of the last call.
     *
     * @param jars the shadow jars of the addons
     * @return the class loader to load the addon classes with
     */
    default ClassLoader addToClassPath(List<Path> jars) {
        return new URLClassLoader("trident", Trident.jarsToURLs(jars), Trident.classLoader());
    }

    /**
     * Prepares an addon jar before Trident reads its classes, for example by remapping it to the names of the runtime.
     * By default, this returns the jar unchanged.
     *
     * @param jar the jar of the addon
     * @return the jar to read the classes from
     */
    default Path prepare(Path jar) {
        return jar;
    }

    /**
     * Makes classes of the addon that are not loaded yet resolve to the bytes of its current generation. Trident also
     * calls it for each addon right after {@link #addToClassPath}, and it is the only way that the classes of a dev
     * addon reach the host. By default, this does nothing, so only classes of the first generation of an addon jar can
     * load, and the classes of a dev addon cannot.
     *
     * @param container the addon with its new generation
     */
    default void updateClassSource(AddonContainer container) {
        // noop
    }

    /**
     * Stops class lookups from the source of an unloaded addon. Classes that are loaded already stay loaded. By
     * default, this does nothing.
     *
     * @param addonId the ID of the addon
     */
    default void removeClassSource(String addonId) {
        // noop
    }

    /**
     * Makes a resource of an addon loadable under a new name, such as a mixin config under its generation name
     * {@code example.mixins.json@3}. By default, this does nothing, because the class loader of Trident serves the
     * generation names from the {@link AddonSource} of the addon.
     *
     * @param addonId the ID of the addon
     * @param name the new name of the resource
     * @param bytes the content of the resource
     */
    default void publishResource(String addonId, String name, byte[] bytes) {
        // noop
    }

    /**
     * Builds the bytes of a loaded mixin target again with the pipeline of the loader: from the original bytes,
     * through the other transformers of the loader, then through Mixin with the current mixins.
     *
     * @param className the binary name of the target
     * @return the new bytes of the target
     * @throws UnsupportedOperationException if the loader cannot build the bytes again
     */
    default byte[] retransformTarget(String className) {
        throw new UnsupportedOperationException("This loader cannot transform " + className + " again");
    }

    /**
     * Finds the jar in the mods folder that holds Atlantis, for a dynamic attach of the agent and for the
     * {@code -javaagent} hint. A loader that extracts nested jars to a cache, such as Fabric Loader, gives the jar
     * that the server owner installed, not the extracted copy. By default, this returns {@code null}, and Trident uses
     * the jar of Atlantis' classes.
     *
     * @return the installed jar of Atlantis, or {@code null} if the loader cannot tell
     */
    default @Nullable Path agentJar() {
        return null;
    }
}
