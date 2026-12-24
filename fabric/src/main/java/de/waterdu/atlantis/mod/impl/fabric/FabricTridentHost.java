package de.waterdu.atlantis.mod.impl.fabric;

import de.waterdu.atlantis.mod.version.UpdateChecker;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentHost;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonSource;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.CustomValue;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.api.metadata.Person;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarFile;

/**
 * Gives {@link Trident} the parts of Fabric Loader that it needs. It touches no Minecraft classes, so the
 * {@code preLaunch} entrypoint can use it.
 */
public class FabricTridentHost implements TridentHost {

    private static final String BUILTIN_MOD_TYPE = "builtin";
    private static final String ISSUES_CONTACT = "issues";
    private static final String FABRIC_API_MODULE = "fabric-api:module-lifecycle";
    private static final String UPDATES_URL = "atlantis:updates_url";
    private static final String ALIASES = "aliases";
    private static final String UNIVERSAL_JAR = "atlantis:universal_jar";
    private static final String ATLANTIS = "atlantis";
    private static final String AGENT_CLASS = "Agent-Class";
    private static final Set<Path> CLASS_PATH = ConcurrentHashMap.newKeySet();

    /**
     * @return the config directory of Fabric Loader
     */
    @Override
    public Path configDir() {
        return FabricLoader.getInstance().getConfigDir();
    }

    /**
     * Gives the mods folder of Fabric Loader, which follows the system property {@code fabric.modsFolder}. The API of
     * Fabric Loader has no method for it, so this uses the method of its legacy class, which the loader implements.
     *
     * @return the mods folder that Fabric Loader searches
     */
    @Override
    @SuppressWarnings("deprecation")
    public Path modsDirectory() {
        return FabricLoaderImpl.INSTANCE.getModsDirectory().toPath();
    }

    /**
     * Checks if Fabric Loader has loaded the mod, or if Trident has loaded an addon with the ID.
     *
     * @param modId the ID of the mod or addon
     * @return {@code true} if the mod or addon is loaded
     */
    @Override
    public boolean isModLoaded(String modId) {
        return FabricLoader.getInstance().isModLoaded(modId) || Trident.isLoaded(modId);
    }

    /**
     * Checks if the environment type of Fabric Loader is {@link EnvType#SERVER}. Fabric Loader knows it before the
     * {@code preLaunch} entrypoint.
     *
     * @return {@code true} on a dedicated server
     */
    @Override
    public boolean isDedicatedServer() {
        return FabricLoader.getInstance().getEnvironmentType() == EnvType.SERVER;
    }

    /**
     * Gets the info of the Fabric mods and the loaded addons. Built-in mods, nested mods and Fabric API modules are
     * left out, so the nested jar of the universal jar of Atlantis is left out too.
     *
     * @return the info of the mods. Each Fabric mod is registered with {@link UpdateChecker}, with the URL from
     *     its {@code atlantis:updates_url} custom value.
     */
    @Override
    public List<ModInfo> mods() {
        var mods = new ArrayList<ModInfo>();
        for (var mod : FabricLoader.getInstance().getAllMods()) {
            if (FabricTridentHost.isBuiltin(mod) || mod.getContainingMod().isPresent() || mod.getMetadata().containsCustomValue(FABRIC_API_MODULE)) {
                continue;
            }

            var metadata = mod.getMetadata();
            mods.add(new ModInfo(
                    metadata.getId(),
                    metadata.getName(),
                    metadata.getVersion().getFriendlyString(),
                    metadata.getAuthors().stream().map(Person::getName).toList(),
                    metadata.getContact().get(ISSUES_CONTACT).orElse(null),
                    UpdateChecker.track(metadata.getId(), metadata.getVersion().getFriendlyString(), FabricTridentHost.updatesUrl(metadata))
            ));
        }

        mods.addAll(Trident.mods());
        return mods;
    }

    /**
     * Gets the version of any mod that Fabric Loader knows, including built-in mods such as {@code minecraft} and
     * {@code java}, nested mods and Fabric API modules, which {@link #mods()} leaves out.
     *
     * @param modId the ID of the mod
     * @return the version of the mod, or {@code null} if no mod with the ID is loaded
     */
    @Override
    public @Nullable String modVersion(String modId) {
        return FabricLoader.getInstance().getModContainer(modId).map(container -> container.getMetadata().getVersion().getFriendlyString()).orElse(null);
    }

    /**
     * Adds the addons to the Knot class path. Knot can only add paths and the first path wins, so each jar is extracted
     * to the {@value Trident#LIVE_CLASSES} directory next to it, and that directory is added instead. Trident passes
     * jars that are already prepared and copied to the live directory of their addon. Directories, such as those of
     * the dev addon, are not added: {@link #updateClassSource} copies the snapshot of their generation to the live
     * directory of the addon, so that Knot never reads newer files than Trident checked. A path is added only once.
     *
     * @param jars the jars and directories of the addons
     * @return the class loader of Atlantis, which now also loads the addon classes
     */
    @Override
    public ClassLoader addToClassPath(List<Path> jars) {
        var launcher = FabricLauncherBase.getLauncher();
        for (var path : jars) {
            if (Files.isDirectory(path)) {
                continue;
            }

            var entry = path.resolveSibling(Trident.LIVE_CLASSES);
            AddonSource.of(List.of(path), 1).syncTo(entry);

            if (CLASS_PATH.add(entry.toAbsolutePath().normalize())) {
                launcher.addToClassPath(entry);
            }
        }
        return FabricTridentHost.class.getClassLoader();
    }

    /**
     * Remaps the jar to intermediary with {@link AddonRemapper} if the runtime uses intermediary names.
     *
     * @param jar the jar of the addon
     * @return the remapped jar, or the jar unchanged in a named runtime
     */
    @Override
    public Path prepare(Path jar) {
        return AddonRemapper.remap(jar, this.configDir());
    }

    /**
     * Rewrites the {@value Trident#LIVE_CLASSES} directory of the addon with the bytes of its current generation, so
     * Knot loads the new bytes for classes that are not loaded yet. Files of removed entries are deleted. A dev addon
     * is written from the snapshot of its generation, and its directory is added to Knot the first time.
     *
     * @param container the addon with its new generation
     */
    @Override
    public void updateClassSource(AddonContainer container) {
        var directory = Trident.liveDirectory(this.configDir(), container.id()).resolve(Trident.LIVE_CLASSES);
        container.source().snapshot().syncTo(directory);

        if (CLASS_PATH.add(directory.toAbsolutePath().normalize())) {
            FabricLauncherBase.getLauncher().addToClassPath(directory);
        }
    }

    /**
     * Empties the {@value Trident#LIVE_CLASSES} directory of the addon, so that Knot no longer finds its classes that
     * are not loaded. The directory stays on the Knot class path, because Knot cannot remove a path.
     *
     * @param addonId the ID of the addon
     */
    @Override
    public void removeClassSource(String addonId) {
        AddonSource.empty(1).syncTo(Trident.liveDirectory(this.configDir(), addonId).resolve(Trident.LIVE_CLASSES));
    }

    /**
     * Writes the resource to the {@value #ALIASES} directory of the addon, and adds that directory to Knot the first
     * time. Each update of the {@value Trident#LIVE_CLASSES} directory deletes the files that are not entries of the
     * source, so a generation name cannot go there.
     *
     * @param addonId the ID of the addon
     * @param name the new name of the resource
     * @param bytes the content of the resource
     */
    @Override
    public void publishResource(String addonId, String name, byte[] bytes) {
        var directory = Trident.liveDirectory(this.configDir(), addonId).resolve(ALIASES);
        try {
            AddonSource.writeAtomically(AddonSource.resolveContained(directory, name), bytes);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write resource " + name + " of addon " + addonId, e);
        }

        if (CLASS_PATH.add(directory.toAbsolutePath().normalize())) {
            FabricLauncherBase.getLauncher().addToClassPath(directory);
        }
    }

    /**
     * Builds the bytes of a loaded mixin target again with {@link FabricMixinTargets}.
     *
     * @param className the binary name of the target
     * @return the new bytes of the target
     */
    @Override
    public byte[] retransformTarget(String className) {
        return FabricMixinTargets.retransform(className);
    }

    /**
     * Finds the jar in the mods folder that holds Atlantis: the outermost jar that holds the mod {@code atlantis},
     * which is the universal jar or the Fabric jar of Atlantis. In the universal jar, the classes of Atlantis are in
     * a nested jar, which Fabric Loader extracts to {@code .fabric/processedMods}, so their code source is not the jar
     * that the server owner installed.
     *
     * @return the installed jar of Atlantis if its manifest names an agent class, else {@code null}
     */
    @Override
    public @Nullable Path agentJar() {
        var mod = FabricLoader.getInstance().getModContainer(ATLANTIS).orElse(null);
        while (mod != null && mod.getContainingMod().isPresent()) {
            mod = mod.getContainingMod().get();
        }

        if (mod == null || mod.getOrigin().getKind() != ModOrigin.Kind.PATH) {
            return null;
        }

        for (var path : mod.getOrigin().getPaths()) {
            if (FabricTridentHost.isAgentJar(path)) {
                return path;
            }
        }

        return null;
    }

    /**
     * @param path a path of a mod
     * @return {@code true} if the path is a jar whose manifest names an agent class
     */
    private static boolean isAgentJar(Path path) {
        if (!Files.isRegularFile(path)) {
            return false;
        }

        try (var jar = new JarFile(path.toFile())) {
            var manifest = jar.getManifest();
            return manifest != null && manifest.getMainAttributes().getValue(AGENT_CLASS) != null;
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    /**
     * @param metadata the metadata of the mod
     * @return the {@code atlantis:updates_url} custom value of the mod, or {@code null} if it is not a string
     */
    private static @Nullable String updatesUrl(ModMetadata metadata) {
        var value = metadata.getCustomValue(UPDATES_URL);
        return value != null && value.getType() == CustomValue.CvType.STRING ? value.getAsString() : null;
    }

    /**
     * Checks if the mod has the {@code builtin} type, such as Minecraft and Java.
     *
     * @param mod the mod container
     * @return {@code true} if the mod is built in
     */
    static boolean isBuiltin(ModContainer mod) {
        return BUILTIN_MOD_TYPE.equals(mod.getMetadata().getType());
    }

    /**
     * Checks if the mod is Atlantis in the universal jar. Its {@code fabric.mod.json} has the custom value
     * {@value #UNIVERSAL_JAR}. The root of the universal jar holds no classes: the classes of Atlantis are in its
     * nested Fabric jar, which is a library entry (see {@link #isInUniversalJar(ModContainer)}).
     *
     * @param mod the mod container
     * @return {@code true} if the mod is Atlantis in the universal jar
     */
    static boolean isUniversalJar(ModContainer mod) {
        return mod.getMetadata().containsCustomValue(UNIVERSAL_JAR);
    }

    /**
     * Checks if the mod is the nested Fabric jar of the universal jar, which holds the classes of Atlantis. Its
     * {@code fabric.mod.json} is a library entry of the kind that Loom makes, so mod lists hide it.
     *
     * @param mod the mod container
     * @return {@code true} if the universal jar contains the mod
     */
    static boolean isInUniversalJar(ModContainer mod) {
        return mod.getContainingMod().filter(FabricTridentHost::isUniversalJar).isPresent();
    }
}
