package de.waterdu.atlantis.locator;

import cpw.mods.jarhandling.JarContentsBuilder;
import cpw.mods.niofs.union.UnionFileSystem;
import net.neoforged.fml.loading.moddiscovery.locators.JarInJarDependencyLocator;
import net.neoforged.jarjar.metadata.ContainedJarMetadata;
import net.neoforged.jarjar.metadata.MetadataIOHandler;
import net.neoforged.neoforgespi.locating.IDiscoveryPipeline;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Loads the NeoForge jar of Atlantis from the universal jar.
 * <p>
 * The universal jar declares the services of this package, so FML puts it in the service layer and its mods folder
 * locator skips it. Thus, the jar-in-jar locator of FML never sees the universal jar. This locator reads the universal
 * jar as a mod file without the classes of this package, and adds the jars that its {@code META-INF/jarjar} lists, with
 * the universal jar as their parent. It runs before the jar-in-jar locator of FML, which then loads the libraries that
 * the NeoForge jar holds, together with those of the other mods.
 * <p>
 * The universal jar itself is not added to a layer again: the JVM refuses two modules with the same name in the
 * service layer and in a later layer. If another mod file already holds the mod {@value #ATLANTIS}, such as a NeoForge
 * jar of Atlantis in the mods folder, that jar wins, as with jar-in-jar.
 * <p>
 * Pinned to FML 4.0 (NeoForge 21.1): it extends {@link JarInJarDependencyLocator} to use its
 * {@code loadModFileFrom}, which opens a nested jar as FML does.
 */
public final class UniversalJarLocator extends JarInJarDependencyLocator {

    private static final Logger LOGGER = LoggerFactory.getLogger(UniversalJarLocator.class);
    private static final String ATLANTIS = "atlantis";
    private static final String LOCATOR_FOLDER = "de/waterdu/atlantis/locator/";
    private static final String SERVICES_FOLDER = "META-INF/services/";
    private static final String JAR_JAR_METADATA = "META-INF/jarjar/metadata.json";
    private static final int PRIORITY = DEFAULT_PRIORITY + 100;

    /**
     * Adds the nested jars of the universal jar to the mod files, unless another mod file holds Atlantis.
     *
     * @param loadedMods the mod files that the locators found
     * @param pipeline the discovery pipeline
     */
    @Override
    public void scanMods(List<IModFile> loadedMods, IDiscoveryPipeline pipeline) {
        var jar = UniversalJarLocator.universalJar();
        if (jar == null) {
            LOGGER.error("Failed to find the universal jar of Atlantis, so Atlantis does not load");
            return;
        }

        var other = UniversalJarLocator.fileWithAtlantis(loadedMods);
        if (other != null) {
            LOGGER.info("Skipping the NeoForge jar in {}, because {} holds Atlantis", jar.getFileName(), other.getFileName());
            return;
        }

        var contents = new JarContentsBuilder().paths(jar).pathFilter((entry, base) -> UniversalJarLocator.isModEntry(entry)).build();
        var universal = pipeline.readModFile(contents, ModFileDiscoveryAttributes.DEFAULT.withDependencyLocator(this));
        if (universal == null) {
            return;
        }

        for (var nested : UniversalJarLocator.nestedJars(universal)) {
            this.loadModFileFrom(universal, Path.of(nested.path()), pipeline).ifPresent(pipeline::addModFile);
        }
    }

    /**
     * @return a priority above the jar-in-jar locator of FML, so that this locator runs first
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
        return "Atlantis universal jar";
    }

    /**
     * Checks if an entry of the universal jar belongs in its mod file. The classes and the service files of this
     * package do not, because they are in the service layer.
     *
     * @param entry the path of the entry, without a leading slash. Folders end with a slash.
     * @return {@code true} if the mod file keeps the entry
     */
    static boolean isModEntry(String entry) {
        return !entry.startsWith(LOCATOR_FOLDER) && !(entry.startsWith(SERVICES_FOLDER) && !entry.equals(SERVICES_FOLDER));
    }

    /**
     * Finds the universal jar from the code source of this class. In the service layer, the code source is a path of
     * a union file system, whose primary path is the jar.
     *
     * @return the universal jar, or {@code null} if the code source is not a file
     */
    private static @Nullable Path universalJar() {
        try {
            var path = Path.of(UniversalJarLocator.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return path.getFileSystem() instanceof UnionFileSystem union ? union.getPrimaryPath() : path;
        } catch (URISyntaxException | RuntimeException e) {
            LOGGER.debug("Failed to read the code source of {}: {}", UniversalJarLocator.class.getName(), e.toString());
            return null;
        }
    }

    /**
     * @param loadedMods the mod files that the locators found
     * @return the mod file that holds the mod {@value #ATLANTIS}, or {@code null} if none does
     */
    private static @Nullable IModFile fileWithAtlantis(List<IModFile> loadedMods) {
        for (var file : loadedMods) {
            for (var mod : file.getModInfos()) {
                if (ATLANTIS.equals(mod.getModId())) {
                    return file;
                }
            }
        }
        return null;
    }

    /**
     * Reads the nested jars that {@value #JAR_JAR_METADATA} of the universal jar lists.
     *
     * @param universal the mod file of the universal jar
     * @return the nested jars, or an empty list if the file cannot be read
     */
    private static List<ContainedJarMetadata> nestedJars(IModFile universal) {
        try (var input = Files.newInputStream(universal.findResource(JAR_JAR_METADATA))) {
            var metadata = MetadataIOHandler.fromStream(input);
            if (metadata.isEmpty()) {
                LOGGER.error("Failed to read {} of {}", JAR_JAR_METADATA, universal.getFileName());
                return List.of();
            }

            return metadata.get().jars();
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Failed to read {} of {}", JAR_JAR_METADATA, universal.getFileName(), e);
            return List.of();
        }
    }
}
