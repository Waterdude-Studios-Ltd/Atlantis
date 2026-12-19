package de.waterdu.atlantis.locator;

import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.ILaunchContext;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFileCandidateLocator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.jar.JarFile;

/**
 * Keeps the addon jars in the mods folder away from FML. Trident loads them, so FML must not load them, and must not
 * report them as files that are not valid mods.
 * <p>
 * FML loads this locator from the service layer, because the universal jar of Atlantis declares it and lies directly
 * in the mods folder. The locator runs before the mods folder locator of FML. It marks each addon jar as located with
 * {@link ILaunchContext#addLocated(Path)}, so the mods folder locator skips the jar with only a debug line.
 * <p>
 * This class must not use classes of Atlantis: the service layer cannot see them. Its test for an addon jar is the same
 * as the test of {@code Trident.isModsFolderAddon}.
 */
public final class AddonJarLocator implements IModFileCandidateLocator {

    /**
     * The system property that turns the search for addons in the mods folder off with {@code false}. Trident reads the
     * same property.
     */
    public static final String MODS_PROPERTY = "atlantis.trident.mods";

    private static final Logger LOGGER = LoggerFactory.getLogger(AddonJarLocator.class);
    private static final String JAR_SUFFIX = ".jar";
    private static final String ADDON_METADATA = "addon.json";
    private static final List<String> MOD_METADATA = List.of("META-INF/neoforge.mods.toml", "META-INF/mods.toml", "fabric.mod.json");
    private static final String MOD_TYPE = "FMLModType";
    private static final int PRIORITY = DEFAULT_PRIORITY + 100;

    /**
     * Marks each addon jar in the mods folder as located. It does nothing if the system property
     * {@value #MODS_PROPERTY} is {@code false}.
     *
     * @param context the launch context of FML
     * @param pipeline the discovery pipeline. This locator adds no files to it.
     */
    @Override
    public void findCandidates(ILaunchContext context, IDiscoveryPipeline pipeline) {
        if (!AddonJarLocator.isEnabled()) {
            return;
        }

        for (var jar : AddonJarLocator.jars(FMLPaths.MODSDIR.get())) {
            if (AddonJarLocator.isAddon(jar) && context.addLocated(jar)) {
                LOGGER.info("Found addon file \"{}\" [locator: {}]. Atlantis loads it.", jar.getFileName(), this);
            }
        }
    }

    /**
     * @return a priority above the mods folder locator of FML, so that this locator runs first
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
        return "Atlantis addon locator";
    }

    /**
     * Checks the system property {@value #MODS_PROPERTY}. A blank or missing value means {@code true}.
     *
     * @return {@code true} if Trident loads addons from the mods folder
     */
    static boolean isEnabled() {
        var value = System.getProperty(MODS_PROPERTY);
        return value == null || value.isBlank() || Boolean.parseBoolean(value.trim());
    }

    /**
     * Lists the jar files directly in the folder, as the mods folder locator of FML does.
     *
     * @param folder the mods folder
     * @return the jar files sorted by path, or an empty list if the folder cannot be listed. FML reports such a folder
     *     itself.
     */
    static List<Path> jars(Path folder) {
        try (var files = Files.list(folder)) {
            return files.filter(file -> Files.isRegularFile(file) && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(JAR_SUFFIX)).sorted().toList();
        } catch (IOException | UncheckedIOException e) {
            LOGGER.debug("Failed to list {} for addons: {}", folder, e.toString());
            return List.of();
        }
    }

    /**
     * Checks if a jar is an addon and not a mod: it has a {@value #ADDON_METADATA} at its root, but no
     * {@code neoforge.mods.toml}, {@code mods.toml} or {@code fabric.mod.json}, and its manifest has no
     * {@value #MOD_TYPE}. It reads only the zip directory and the manifest.
     *
     * @param jar the jar
     * @return {@code true} if the jar is an addon. A jar that cannot be read is not an addon, so FML reports it.
     */
    static boolean isAddon(Path jar) {
        try (var file = new JarFile(jar.toFile(), false)) {
            if (file.getEntry(ADDON_METADATA) == null) {
                return false;
            }

            for (var name : MOD_METADATA) {
                if (file.getEntry(name) != null) {
                    return false;
                }
            }

            var manifest = file.getManifest();
            return manifest == null || manifest.getMainAttributes().getValue(MOD_TYPE) == null;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
