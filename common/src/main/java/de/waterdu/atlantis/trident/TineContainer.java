package de.waterdu.atlantis.trident;

import de.waterdu.atlantis.mod.version.UpdateChecker;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.network.TineMessage;
import de.waterdu.atlantis.network.TineRequest;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Holds one generation of a discovered Tine: its metadata, the paths it loads from, its main class, its bytes and the
 * classes that the scan found.
 *
 * @param metadata the metadata from the {@code tine.json} of the Tine
 * @param paths the jar or directories where Trident found the Tine. Trident reads a jar only during the scan, and
 *     loads the classes from the paths of {@code source}, which for a jar are a shadow copy.
 * @param mainClass the name of the {@link Tine} class, or {@code null} if the Tine has none
 * @param source the bytes of this generation of the Tine
 * @param classNames the binary names of all classes that the scan found
 * @param classes the binary names of the classes that have each annotation that the scan looked for
 * @param messageTypes the binary names of the records of the Tine that the scan found to implement
 *     {@link TineMessage}, directly or through an interface of the Tine or {@link TineRequest}
 */
public record TineContainer(
        TineMetadata metadata,
        List<Path> paths,
        @Nullable String mainClass,
        TineSource source,
        Set<String> classNames,
        Map<Class<? extends Annotation>, List<String>> classes,
        Set<String> messageTypes
) {

    /**
     * Creates the container with immutable copies of the collections.
     *
     * @param metadata the metadata from the {@code tine.json} of the Tine
     * @param paths the jar or directories of the Tine
     * @param mainClass the name of the {@link Tine} class, or {@code null} if the Tine has none
     * @param source the bytes of this generation of the Tine
     * @param classNames the binary names of all classes that the scan found
     * @param classes the binary names of the classes that have each annotation
     * @param messageTypes the binary names of the message records of the Tine
     */
    public TineContainer {
        paths = List.copyOf(paths);
        classNames = Set.copyOf(classNames);
        var copy = new HashMap<Class<? extends Annotation>, List<String>>();
        classes.forEach((annotation, names) -> copy.put(annotation, List.copyOf(names)));
        classes = Map.copyOf(copy);
        messageTypes = Set.copyOf(messageTypes);
    }

    /**
     * Creates the container of a Tine that has no message records.
     *
     * @param metadata the metadata from the {@code tine.json} of the Tine
     * @param paths the jar or directories of the Tine
     * @param mainClass the name of the {@link Tine} class, or {@code null} if the Tine has none
     * @param source the bytes of this generation of the Tine
     * @param classNames the binary names of all classes that the scan found
     * @param classes the binary names of the classes that have each annotation
     */
    public TineContainer(TineMetadata metadata, List<Path> paths, @Nullable String mainClass, TineSource source, Set<String> classNames, Map<Class<? extends Annotation>, List<String>> classes) {
        this(metadata, paths, mainClass, source, classNames, classes, Set.of());
    }

    /**
     * Creates a container of the first generation with no bytes and no scanned classes.
     *
     * @param metadata the metadata from the {@code tine.json} of the Tine
     * @param paths the jar or directories of the Tine
     * @param mainClass the name of the {@link Tine} class, or {@code null} if the Tine has none
     */
    public TineContainer(TineMetadata metadata, List<Path> paths, @Nullable String mainClass) {
        this(metadata, paths, mainClass, TineSource.empty(1), Set.of(), Map.of());
    }

    /**
     * Gives this container with other bytes, such as the bytes of a new generation. The other values stay.
     *
     * @param source the bytes
     * @return the container with the bytes
     */
    public TineContainer withSource(TineSource source) {
        return new TineContainer(this.metadata, this.paths, this.mainClass, source, this.classNames, this.classes, this.messageTypes);
    }

    /**
     * @return the ID of the Tine
     */
    public String id() {
        return this.metadata.id();
    }

    /**
     * @return the generation number of the Tine. The first generation is 1.
     */
    public int generation() {
        return this.source.generation();
    }

    /**
     * Creates the mod info of the Tine and registers the Tine with {@link UpdateChecker}.
     *
     * @return the mod info with the ID, name, version, authors and issues URL of the Tine. The version check uses
     *     the {@code updates_url} of the Tine.
     */
    public ModInfo toModInfo() {
        return new ModInfo(
                this.metadata.id(),
                this.metadata.name(),
                this.metadata.version(),
                this.metadata.authors(),
                this.metadata.issues(),
                UpdateChecker.track(this.metadata.id(), this.metadata.version(), this.metadata.updatesUrl())
        );
    }
}
