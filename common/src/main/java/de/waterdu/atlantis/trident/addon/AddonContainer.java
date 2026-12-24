package de.waterdu.atlantis.trident.addon;

import de.waterdu.atlantis.mod.version.UpdateChecker;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.network.AddonMessage;
import de.waterdu.atlantis.network.AddonRequest;
import de.waterdu.atlantis.trident.Addon;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Holds one generation of a discovered addon: its metadata, the paths it loads from, its main class, its bytes and the
 * classes that the scan found.
 *
 * @param metadata the metadata from the {@code addon.json} of the addon
 * @param paths the jar or directories where Trident found the addon. Trident reads a jar only during the scan, and
 *     loads the classes from the paths of {@code source}, which for a jar are a shadow copy.
 * @param mainClass the name of the {@link Addon} class, or {@code null} if the addon has none
 * @param source the bytes of this generation of the addon
 * @param classNames the binary names of all classes that the scan found
 * @param classes the binary names of the classes that have each annotation that the scan looked for
 * @param messageTypes the binary names of the records of the addon that the scan found to implement
 *     {@link AddonMessage}, directly or through an interface of the addon or {@link AddonRequest}
 * @param clientClassNames the binary names of the client classes of the addon, from its
 *     {@value AddonSource#CLIENT_CLASSES}. Each side has the list. A client also has the classes, so they are in
 *     {@code classNames} there; a dedicated server leaves them out of every other value.
 * @param clientEntryClass the name of the client class with the {@link Addon.Client} method, or {@code null} if the
 *     addon has none. Only a client looks for it, so it is always {@code null} on a dedicated server.
 */
public record AddonContainer(
        AddonMetadata metadata,
        List<Path> paths,
        @Nullable String mainClass,
        AddonSource source,
        Set<String> classNames,
        Map<Class<? extends Annotation>, List<String>> classes,
        Set<String> messageTypes,
        Set<String> clientClassNames,
        @Nullable String clientEntryClass
) {

    /**
     * Creates the container with immutable copies of the collections.
     *
     * @param metadata the metadata from the {@code addon.json} of the addon
     * @param paths the jar or directories of the addon
     * @param mainClass the name of the {@link Addon} class, or {@code null} if the addon has none
     * @param source the bytes of this generation of the addon
     * @param classNames the binary names of all classes that the scan found
     * @param classes the binary names of the classes that have each annotation
     * @param messageTypes the binary names of the message records of the addon
     * @param clientClassNames the binary names of the client classes of the addon
     * @param clientEntryClass the name of the client class with the {@link Addon.Client} method, or {@code null}
     */
    public AddonContainer {
        paths = List.copyOf(paths);
        classNames = Set.copyOf(classNames);
        var copy = new HashMap<Class<? extends Annotation>, List<String>>();
        classes.forEach((annotation, names) -> copy.put(annotation, List.copyOf(names)));
        classes = Map.copyOf(copy);
        messageTypes = Set.copyOf(messageTypes);
        clientClassNames = Set.copyOf(clientClassNames);
    }

    /**
     * Creates the container of an addon that has no {@link Addon.Client} method.
     *
     * @param metadata the metadata from the {@code addon.json} of the addon
     * @param paths the jar or directories of the addon
     * @param mainClass the name of the {@link Addon} class, or {@code null} if the addon has none
     * @param source the bytes of this generation of the addon
     * @param classNames the binary names of all classes that the scan found
     * @param classes the binary names of the classes that have each annotation
     * @param messageTypes the binary names of the message records of the addon
     * @param clientClassNames the binary names of the client classes of the addon
     */
    public AddonContainer(AddonMetadata metadata, List<Path> paths, @Nullable String mainClass, AddonSource source, Set<String> classNames, Map<Class<? extends Annotation>, List<String>> classes, Set<String> messageTypes, Set<String> clientClassNames) {
        this(metadata, paths, mainClass, source, classNames, classes, messageTypes, clientClassNames, null);
    }

    /**
     * Creates the container of an addon that has no client classes.
     *
     * @param metadata the metadata from the {@code addon.json} of the addon
     * @param paths the jar or directories of the addon
     * @param mainClass the name of the {@link Addon} class, or {@code null} if the addon has none
     * @param source the bytes of this generation of the addon
     * @param classNames the binary names of all classes that the scan found
     * @param classes the binary names of the classes that have each annotation
     * @param messageTypes the binary names of the message records of the addon
     */
    public AddonContainer(AddonMetadata metadata, List<Path> paths, @Nullable String mainClass, AddonSource source, Set<String> classNames, Map<Class<? extends Annotation>, List<String>> classes, Set<String> messageTypes) {
        this(metadata, paths, mainClass, source, classNames, classes, messageTypes, Set.of());
    }

    /**
     * Creates the container of an addon that has no message records.
     *
     * @param metadata the metadata from the {@code addon.json} of the addon
     * @param paths the jar or directories of the addon
     * @param mainClass the name of the {@link Addon} class, or {@code null} if the addon has none
     * @param source the bytes of this generation of the addon
     * @param classNames the binary names of all classes that the scan found
     * @param classes the binary names of the classes that have each annotation
     */
    public AddonContainer(AddonMetadata metadata, List<Path> paths, @Nullable String mainClass, AddonSource source, Set<String> classNames, Map<Class<? extends Annotation>, List<String>> classes) {
        this(metadata, paths, mainClass, source, classNames, classes, Set.of());
    }

    /**
     * Creates a container of the first generation with no bytes and no scanned classes.
     *
     * @param metadata the metadata from the {@code addon.json} of the addon
     * @param paths the jar or directories of the addon
     * @param mainClass the name of the {@link Addon} class, or {@code null} if the addon has none
     */
    public AddonContainer(AddonMetadata metadata, List<Path> paths, @Nullable String mainClass) {
        this(metadata, paths, mainClass, AddonSource.empty(1), Set.of(), Map.of());
    }

    /**
     * Gives this container with other bytes, such as the bytes of a new generation. The other values stay.
     *
     * @param source the bytes
     * @return the container with the bytes
     */
    public AddonContainer withSource(AddonSource source) {
        return new AddonContainer(this.metadata, this.paths, this.mainClass, source, this.classNames, this.classes, this.messageTypes, this.clientClassNames, this.clientEntryClass);
    }

    /**
     * Gives the classes of the addon that a client and a dedicated server both have. The schema of the messages and
     * synced values of the addon uses only these, so that both sides compute the same schema hash.
     *
     * @return the binary names of {@link #classNames()} that are not in {@link #clientClassNames()}
     */
    public Set<String> sharedClassNames() {
        if (this.clientClassNames.isEmpty()) {
            return this.classNames;
        }

        var shared = new HashSet<>(this.classNames);
        shared.removeAll(this.clientClassNames);
        return Set.copyOf(shared);
    }

    /**
     * @return the ID of the addon
     */
    public String id() {
        return this.metadata.id();
    }

    /**
     * @return the generation number of the addon. The first generation is 1.
     */
    public int generation() {
        return this.source.generation();
    }

    /**
     * Creates the mod info of the addon and registers the addon with {@link UpdateChecker}.
     *
     * @return the mod info with the ID, name, version, authors and issues URL of the addon. The version check uses
     *     the {@code updates_url} of the addon.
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
