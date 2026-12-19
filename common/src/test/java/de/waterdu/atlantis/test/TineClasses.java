package de.waterdu.atlantis.test;

import de.waterdu.atlantis.trident.TineContainer;
import de.waterdu.atlantis.trident.TineMetadata;
import de.waterdu.atlantis.trident.TineSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Makes Tine containers whose source holds the bytes of test classes, so that a scan of the source, such as the scan
 * of the synced values of a Tine, finds what the classes do.
 */
public final class TineClasses {

    /**
     * Prevents instantiation.
     */
    private TineClasses() {}

    /**
     * Makes the container of a Tine of the first generation whose classes are test classes.
     *
     * @param id the ID of the Tine
     * @param messageTypes the message records of the Tine, which are also classes of the Tine
     * @param classes the other classes of the Tine
     * @return the container
     */
    public static TineContainer container(String id, Set<Class<?>> messageTypes, Class<?>... classes) {
        var all = new LinkedHashSet<Class<?>>(messageTypes);
        all.addAll(Arrays.asList(classes));
        var names = all.stream().map(Class::getName).collect(Collectors.toSet());
        var messages = messageTypes.stream().map(Class::getName).collect(Collectors.toSet());
        var metadata = TineMetadata.parse("{\"id\": \"" + id + "\", \"version\": \"1.0.0\"}");
        return new TineContainer(metadata, List.of(), null, TineClasses.source(id, all.toArray(Class<?>[]::new)), names, Map.of(), messages);
    }

    /**
     * Makes a source of the first generation that holds the bytes of classes.
     *
     * @param id the ID of the Tine, which names the jar of the source
     * @param classes the classes
     * @return the source
     * @throws UncheckedIOException if the bytes of a class cannot be read
     */
    public static TineSource source(String id, Class<?>... classes) {
        var entries = new HashMap<String, byte[]>();
        for (var clazz : classes) {
            var entry = clazz.getName().replace('.', '/') + ".class";
            try (var stream = clazz.getClassLoader().getResourceAsStream(entry)) {
                if (stream == null) {
                    throw new IOException("The class file " + entry + " is missing");
                }

                entries.put(entry, stream.readAllBytes());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        return TineSource.ofEntries(Path.of(id + ".jar"), entries, 1);
    }
}
