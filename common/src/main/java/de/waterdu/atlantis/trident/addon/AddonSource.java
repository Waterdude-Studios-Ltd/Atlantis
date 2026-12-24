package de.waterdu.atlantis.trident.addon;

import de.waterdu.atlantis.trident.reload.AddonDiff;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Holds the bytes of one generation of an addon, by entry name, such as {@code a/Main.class} or {@code addon.json}.
 * Each root of a source is a jar or a directory. A jar is read fully into memory when the source is created, so its
 * file can change later. A directory is read from disk on each lookup, so a dev addon always gives its newest bytes.
 * When more than one root has an entry, the first root wins.
 * A source can exclude classes, such as the client classes of an addon on a dedicated server. An excluded class is
 * absent from every read: {@link #read}, {@link #url}, {@link #urls}, {@link #origin}, {@link #entries},
 * {@link #classNames}, {@link #classBytes}, {@link #syncTo} and the {@link #snapshot()}, also when its file is in a
 * directory root.
 * A source also keeps the previous generation of the addon, so that a reload can compare the generations or restore
 * the previous one.
 */
public final class AddonSource {

    public static final String SCHEME = "trident";

    /**
     * The entry that lists the client classes of an addon: the binary name of each class, one on each line. The addon
     * plugin writes it from the {@code client} source set.
     */
    public static final String CLIENT_CLASSES = "META-INF/atlantis/client-classes.txt";

    private static final String CLASS_SUFFIX = ".class";
    private static final String META_INF = "META-INF/";
    private static final String MODULE_INFO = "module-info.class";
    private static final String BYTE_ORDER_MARK = "\uFEFF";
    private static final Pattern GENERATION_NAME = Pattern.compile("(.+)@\\d+");

    private final List<Root> roots;
    private final int generation;
    private final @Nullable AddonSource previous;
    private final Set<String> excluded;

    /**
     * Creates the source.
     *
     * @param roots the roots in lookup order
     * @param generation the generation number of the addon
     * @param previous the previous generation, or {@code null} if there is none
     * @param excluded the entry names of the excluded classes
     */
    private AddonSource(List<Root> roots, int generation, @Nullable AddonSource previous, Set<String> excluded) {
        this.roots = List.copyOf(roots);
        this.generation = generation;
        this.previous = previous;
        this.excluded = Set.copyOf(excluded);
    }

    /**
     * Creates a source with no entries.
     *
     * @param generation the generation number of the addon
     * @return the empty source
     */
    public static AddonSource empty(int generation) {
        return new AddonSource(List.of(), generation, null, Set.of());
    }

    /**
     * Creates a source from the paths of an addon. Jars are read into memory. Directories are read on each lookup, and
     * also once now for {@link #snapshot()}.
     *
     * @param paths the jars and directories of the addon
     * @param generation the generation number of the addon
     * @return the source
     * @throws UncheckedIOException if a jar cannot be read, or a path is neither a file nor a directory
     */
    public static AddonSource of(List<Path> paths, int generation) {
        return AddonSource.of(paths, generation, Set.of());
    }

    /**
     * Creates a source from the paths of an addon that excludes classes. Jars are read into memory. Directories are
     * read on each lookup, and also once now for {@link #snapshot()}.
     *
     * @param paths the jars and directories of the addon
     * @param generation the generation number of the addon
     * @param excludedClasses the binary names of the classes that the source leaves out
     * @return the source
     * @throws UncheckedIOException if a jar cannot be read, or a path is neither a file nor a directory
     */
    public static AddonSource of(List<Path> paths, int generation, Collection<String> excludedClasses) {
        var roots = new ArrayList<Root>();
        for (var path : paths) {
            if (Files.isDirectory(path)) {
                roots.add(new Root(path, null, Collections.unmodifiableMap(AddonSource.readDirectory(path))));
            } else if (Files.isRegularFile(path)) {
                roots.add(new Root(path, AddonSource.readJar(path), null));
            } else {
                throw new UncheckedIOException(new IOException(path + " is neither a jar nor a directory"));
            }
        }

        var excluded = new HashSet<String>();
        excludedClasses.forEach(className -> excluded.add(AddonSource.entryName(className)));
        return new AddonSource(roots, generation, null, excluded);
    }

    /**
     * Creates a source from entries in memory. It is mainly for tests.
     *
     * @param origin the path that the entries came from. It is the code source of the classes.
     * @param entries the bytes by entry name
     * @param generation the generation number of the addon
     * @return the source
     */
    public static AddonSource ofEntries(Path origin, Map<String, byte[]> entries, int generation) {
        return new AddonSource(List.of(new Root(origin, Collections.unmodifiableMap(new TreeMap<>(entries)), null)), generation, null, Set.of());
    }

    /**
     * @return the generation number of the addon. The first generation is 1.
     */
    public int generation() {
        return this.generation;
    }

    /**
     * @return the previous generation, or {@code null} if there is none. The previous generation keeps no generation
     *     before itself.
     */
    public @Nullable AddonSource previous() {
        return this.previous;
    }

    /**
     * @return the jars and directories of the source, in lookup order
     */
    public List<Path> paths() {
        return this.roots.stream().map(Root::path).toList();
    }

    /**
     * @return {@code true} if at least one root is a directory, which is read from disk on each lookup
     */
    public boolean isLive() {
        return this.roots.stream().anyMatch(root -> root.entries() == null);
    }

    /**
     * Creates a copy of the source with another generation number and previous generation. The copy shares the roots.
     *
     * @param generation the generation number of the copy
     * @param previous the previous generation, or {@code null} for none. Its own previous generation is dropped, and
     *     if it is live, its {@link #snapshot()} is kept.
     * @return the copy
     */
    public AddonSource withGeneration(int generation, @Nullable AddonSource previous) {
        return new AddonSource(this.roots, generation, previous == null ? null : previous.snapshot().detached(), this.excluded);
    }

    /**
     * Gets the entries as they were when the source was created. A directory is read into memory when its source is
     * created, so the snapshot of a live source holds the bytes of the generation as it became current, even if the
     * directory changed after that. A source with no directory gives itself.
     *
     * @return a source with the same generation, previous generation and excluded classes whose entries never change
     */
    public AddonSource snapshot() {
        if (!this.isLive()) {
            return this;
        }

        var roots = new ArrayList<Root>();
        for (var root : this.roots) {
            roots.add(root.entries() != null ? root : new Root(root.path(), root.baseline(), null));
        }

        return new AddonSource(roots, this.generation, this.previous, this.excluded);
    }

    /**
     * Reads an entry.
     *
     * @param entry the name of the entry, with {@code /} as separator
     * @return the bytes of the entry, or {@code null} if no root has it
     * @throws UncheckedIOException if a file in a directory cannot be read
     */
    public byte @Nullable [] read(String entry) {
        var name = AddonSource.baseName(AddonSource.normalize(entry));
        var root = this.root(name);
        return root == null ? null : root.read(name);
    }

    /**
     * Gets a URL for an entry. Entries in memory get a URL with the {@value #SCHEME} scheme that serves their bytes.
     * Entries in a directory get the URL of their file.
     *
     * @param entry the name of the entry, with {@code /} as separator
     * @return the URL, or {@code null} if no root has the entry
     */
    public @Nullable URL url(String entry) {
        var name = AddonSource.baseName(AddonSource.normalize(entry));
        var root = this.root(name);
        return root == null ? null : root.url(name, this.generation);
    }

    /**
     * Reads every entry whose name starts with the prefix, such as every file under {@code data/example/}.
     *
     * @param prefix the start of the entry names, with {@code /} as separator
     * @return the bytes of each entry, by entry name, sorted by name
     */
    public Map<String, byte[]> entriesUnder(String prefix) {
        var normalized = AddonSource.normalize(prefix);
        var result = new TreeMap<String, byte[]>();
        for (var name : this.entries()) {
            var bytes = name.startsWith(normalized) ? this.read(name) : null;
            if (bytes != null) {
                result.put(name, bytes);
            }
        }
        return result;
    }

    /**
     * Gets the URLs of an entry in every root that has it.
     *
     * @param entry the name of the entry, with {@code /} as separator
     * @return the URLs in lookup order
     */
    public List<URL> urls(String entry) {
        var name = AddonSource.baseName(AddonSource.normalize(entry));
        var urls = new ArrayList<URL>();
        if (this.excluded.contains(name)) {
            return urls;
        }

        for (var root : this.roots) {
            if (root.has(name)) {
                urls.add(root.url(name, this.generation));
            }
        }
        return urls;
    }

    /**
     * Finds the jar or directory that has an entry.
     *
     * @param entry the name of the entry, with {@code /} as separator
     * @return the path of the first root that has the entry, or {@code null} if no root has it
     */
    public @Nullable Path origin(String entry) {
        var root = this.root(AddonSource.normalize(entry));
        return root == null ? null : root.path();
    }

    /**
     * @return the names of all entries, sorted. Directory entries and excluded classes are left out.
     * @throws UncheckedIOException if a directory cannot be read
     */
    public Set<String> entries() {
        var entries = new TreeSet<String>();
        for (var root : this.roots) {
            entries.addAll(root.names());
        }

        entries.removeAll(this.excluded);
        return entries;
    }

    /**
     * @return the binary names of the classes in the source, sorted. Entries under {@code META-INF/} and
     *     {@code module-info.class} are left out.
     */
    public Set<String> classNames() {
        var names = new TreeSet<String>();
        for (var entry : this.entries()) {
            var name = AddonSource.className(entry);
            if (name != null) {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * Reads the bytes of a class.
     *
     * @param className the binary name of the class
     * @return the bytes, or {@code null} if the source does not have the class
     */
    public byte @Nullable [] classBytes(String className) {
        return this.read(AddonSource.entryName(className));
    }

    /**
     * @return the bytes of each class by binary name, sorted by name
     * @throws UncheckedIOException if a file in a directory cannot be read
     */
    public Map<String, byte[]> classBytes() {
        var classes = new LinkedHashMap<String, byte[]>();
        for (var name : this.classNames()) {
            var bytes = this.classBytes(name);
            if (bytes != null) {
                classes.put(name, bytes);
            }
        }
        return classes;
    }

    /**
     * @return the SHA-256 of each class as lowercase hex, by binary name, sorted by name
     * @throws UncheckedIOException if a file in a directory cannot be read
     */
    public Map<String, String> classHashes() {
        var hashes = new LinkedHashMap<String, String>();
        this.classBytes().forEach((name, bytes) -> hashes.put(name, AddonDiff.hash(bytes)));
        return hashes;
    }

    /**
     * Makes the directory hold exactly the entries of the source. It writes only the files whose bytes changed, and
     * deletes the files that the source does not have. Each file is written to a temporary file and then moved into
     * place, so that a class loader never reads a partial file.
     *
     * @param directory the directory to write to. It is created if it does not exist.
     * @throws UncheckedIOException if a file operation fails
     */
    public void syncTo(Path directory) {
        try {
            Files.createDirectories(directory);
            var entries = this.entries();
            AddonSource.requireDistinctFileNames(directory, entries);
            var existing = AddonSource.listFiles(directory);
            for (var name : existing) {
                if (!entries.contains(name)) {
                    Files.delete(AddonSource.resolveContained(directory, name));
                }
            }

            for (var name : entries) {
                var bytes = Objects.requireNonNull(this.read(name));
                var file = AddonSource.resolveContained(directory, name);
                if (existing.contains(name) && Files.size(file) == bytes.length && Arrays.equals(Files.readAllBytes(file), bytes)) {
                    continue;
                }

                AddonSource.writeAtomically(file, bytes);
            }

            AddonSource.deleteEmptyDirectories(directory);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write the addon to " + directory, e);
        }
    }

    /**
     * Checks that entries whose names differ only in case can be separate files in the directory. On a file system
     * that ignores case, such as NTFS or the default APFS, they would overwrite each other.
     *
     * @param directory the directory to write to
     * @param entries the names of the entries
     * @throws IOException if the file system ignores case and two entries differ only in case
     */
    private static void requireDistinctFileNames(Path directory, Set<String> entries) throws IOException {
        var seen = new HashMap<String, String>();
        var collisions = new ArrayList<String>();
        for (var name : entries) {
            var other = seen.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
            if (other != null) {
                collisions.add(other + " and " + name);
            }
        }

        if (collisions.isEmpty() || !AddonSource.ignoresCase(directory)) {
            return;
        }

        throw new IOException("The file system of " + directory + " ignores case, so these entries cannot be extracted: " + String.join(", ", collisions)
                + ". Use a case-sensitive file system, or NeoForge, which reads addons from memory.");
    }

    /**
     * Checks if the file system of the directory ignores case, by writing a probe file and looking it up in another
     * case.
     *
     * @param directory the directory
     * @return {@code true} if the file system ignores case
     * @throws IOException if the probe file cannot be written
     */
    private static boolean ignoresCase(Path directory) throws IOException {
        var probe = Files.createTempFile(directory, "CaseProbe", ".tmp");
        try {
            var name = probe.getFileName().toString();
            return Files.exists(probe.resolveSibling(name.toLowerCase(Locale.ROOT))) && Files.exists(probe.resolveSibling(name.toUpperCase(Locale.ROOT)));
        } finally {
            Files.deleteIfExists(probe);
        }
    }

    /**
     * Resolves an entry name in a directory. The name must not be absolute and must not have an empty, {@code .} or
     * {@code ..} part, so that the file stays inside the directory.
     *
     * @param directory the directory
     * @param name the name of the entry
     * @return the file of the entry
     * @throws IOException if the name would leave the directory
     */
    public static Path resolveContained(Path directory, String name) throws IOException {
        if (!AddonSource.isSafeEntry(name)) {
            throw new IOException("The entry name " + name + " would leave " + directory);
        }

        var root = directory.toAbsolutePath().normalize();
        var file = root.resolve(name).normalize();
        if (!file.startsWith(root) || file.equals(root)) {
            throw new IOException("The entry name " + name + " would leave " + directory);
        }

        return file;
    }

    /**
     * Writes the bytes to a temporary file next to the file, then moves it over the file in one step.
     *
     * @param file the file to write
     * @param bytes the bytes to write
     * @throws IOException if the file cannot be written
     */
    public static void writeAtomically(Path file, byte[] bytes) throws IOException {
        Files.createDirectories(file.getParent());
        var temporary = Files.createTempFile(file.getParent(), file.getFileName().toString() + ".", ".tmp");
        try {
            Files.write(temporary, bytes);

            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Checks that an entry name is a relative path whose parts are not empty, {@code .} or {@code ..}, and that has no
     * backslash or colon.
     *
     * @param name the name of the entry
     * @return {@code true} if the name can be a path inside a directory
     */
    static boolean isSafeEntry(String name) {
        if (name.isEmpty() || name.startsWith("/") || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0) {
            return false;
        }

        for (var part : name.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                return false;
            }
        }

        return true;
    }

    /**
     * Converts a class entry name to a binary class name.
     *
     * @param entry the name of the entry, such as {@code a/Main.class}
     * @return the binary name, such as {@code a.Main}, or {@code null} if the entry is not a class of the addon
     */
    public static @Nullable String className(String entry) {
        if (!entry.endsWith(CLASS_SUFFIX) || entry.startsWith(META_INF) || entry.equals(MODULE_INFO)) {
            return null;
        }
        return entry.substring(0, entry.length() - CLASS_SUFFIX.length()).replace('/', '.');
    }

    /**
     * Converts a binary class name to its entry name.
     *
     * @param className the binary name, such as {@code a.Main}
     * @return the name of the entry, such as {@code a/Main.class}
     */
    public static String entryName(String className) {
        return className.replace('.', '/') + CLASS_SUFFIX;
    }

    /**
     * Reads a list of class names, such as {@value #CLIENT_CLASSES}: one binary name on each line. A UTF-8 byte order
     * mark at the start is removed, blank lines are left out, and each name is trimmed. Each name must be a binary
     * class name: parts separated by single dots, each made of Java identifier characters or {@code -} (for
     * {@code package-info}). A glob such as {@code a.client.*} is not a name.
     *
     * @param bytes the content of the list, as UTF-8
     * @return the class names
     * @throws IllegalArgumentException if a line is not a binary class name. The message names the line.
     */
    public static Set<String> parseClassList(byte[] bytes) {
        var text = new String(bytes, StandardCharsets.UTF_8);
        if (text.startsWith(BYTE_ORDER_MARK)) {
            text = text.substring(BYTE_ORDER_MARK.length());
        }

        var names = new LinkedHashSet<String>();
        var lines = text.lines().toList();
        for (var index = 0; index < lines.size(); index++) {
            var line = lines.get(index).strip();
            if (line.isEmpty()) {
                continue;
            }

            if (!AddonSource.isBinaryClassName(line)) {
                throw new IllegalArgumentException("Line " + (index + 1) + " is not a binary class name: \"" + line + "\"");
            }

            names.add(line);
        }

        return Collections.unmodifiableSet(names);
    }

    /**
     * Checks if a text is a binary class name, as {@link #parseClassList(byte[])} defines it.
     *
     * @param name the text
     * @return {@code true} if each part between the dots is not empty and has only Java identifier characters or
     *     {@code -}
     */
    private static boolean isBinaryClassName(String name) {
        for (var part : name.split("\\.", -1)) {
            if (part.isEmpty() || !part.codePoints().allMatch(character -> character == '-' || Character.isJavaIdentifierPart(character))) {
                return false;
            }
        }

        return true;
    }

    /**
     * Writes a jar again without the entries of the classes. The other entries keep their order. Of two entries with
     * the same name, only the first stays, as {@link #of(List, int)} reads them. The new jar replaces the jar in one
     * step where the file system allows it.
     *
     * @param jar the jar to write again
     * @param classNames the binary names of the classes to remove
     * @throws IOException if the jar cannot be read or written
     */
    public static void removeClasses(Path jar, Collection<String> classNames) throws IOException {
        var removed = new HashSet<String>();
        classNames.forEach(className -> removed.add(AddonSource.entryName(className)));
        var written = new HashSet<String>();
        var temporary = Files.createTempFile(jar.toAbsolutePath().getParent(), jar.getFileName().toString() + ".", ".tmp");
        try {
            try (var input = new ZipInputStream(Files.newInputStream(jar)); var output = new ZipOutputStream(Files.newOutputStream(temporary))) {
                for (var entry = input.getNextEntry(); entry != null; entry = input.getNextEntry()) {
                    var name = entry.getName();
                    if (removed.contains(AddonSource.normalize(name)) || !written.add(name)) {
                        continue;
                    }

                    var copy = new ZipEntry(name);
                    copy.setTime(entry.getTime());
                    output.putNextEntry(copy);
                    input.transferTo(output);
                    output.closeEntry();
                }
            }

            try {
                Files.move(temporary, jar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, jar, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * @return a copy of the source without its previous generation
     */
    private AddonSource detached() {
        return this.previous == null ? this : new AddonSource(this.roots, this.generation, null, this.excluded);
    }

    /**
     * Finds the first root that has an entry.
     *
     * @param entry the normalized name of the entry
     * @return the root, or {@code null} if no root has the entry or the entry is an excluded class
     */
    private @Nullable Root root(String entry) {
        if (this.excluded.contains(entry)) {
            return null;
        }

        for (var root : this.roots) {
            if (root.has(entry)) {
                return root;
            }
        }
        return null;
    }

    /**
     * Removes the generation suffix of a generation name, such as {@code example.mixins.json@3}.
     *
     * @param entry the name of the entry
     * @return the name without the suffix, or the same name if it has none
     */
    private static String baseName(String entry) {
        var matcher = GENERATION_NAME.matcher(entry);
        return matcher.matches() ? matcher.group(1) : entry;
    }

    /**
     * Removes a leading {@code /} from an entry name.
     *
     * @param entry the name of the entry
     * @return the name without a leading {@code /}
     */
    private static String normalize(String entry) {
        return entry.startsWith("/") ? entry.substring(1) : entry;
    }

    /**
     * Reads every file entry of a jar into memory.
     *
     * @param jar the jar
     * @return the bytes by entry name
     * @throws UncheckedIOException if the jar cannot be read, or an entry name is absolute or has an empty, {@code .}
     *     or {@code ..} part
     */
    private static Map<String, byte[]> readJar(Path jar) {
        var entries = new TreeMap<String, byte[]>();
        try (var input = new ZipInputStream(Files.newInputStream(jar))) {
            for (var entry = input.getNextEntry(); entry != null; entry = input.getNextEntry()) {
                if (!entry.isDirectory()) {
                    var name = AddonSource.normalize(entry.getName());
                    if (!AddonSource.isSafeEntry(name)) {
                        throw new IOException("The entry name " + entry.getName() + " is not a relative path inside the jar");
                    }

                    entries.putIfAbsent(name, input.readAllBytes());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + jar, e);
        }
        return Collections.unmodifiableMap(entries);
    }

    /**
     * Reads every file in a directory into memory.
     *
     * @param directory the directory
     * @return the bytes by entry name
     * @throws UncheckedIOException if the directory cannot be read
     */
    private static Map<String, byte[]> readDirectory(Path directory) {
        var entries = new TreeMap<String, byte[]>();
        try {
            for (var name : AddonSource.listFiles(directory)) {
                entries.put(name, Files.readAllBytes(directory.resolve(name)));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + directory, e);
        }
        return entries;
    }

    /**
     * Lists the files in a directory and its subdirectories.
     *
     * @param directory the directory
     * @return the paths of the files relative to the directory, with {@code /} as separator
     * @throws IOException if the directory cannot be read
     */
    private static Set<String> listFiles(Path directory) throws IOException {
        var names = new TreeSet<String>();
        if (!Files.isDirectory(directory)) {
            return names;
        }

        try (var files = Files.walk(directory)) {
            files.filter(Files::isRegularFile).forEach(file -> names.add(AddonSource.relativeName(directory, file)));
        }

        return names;
    }

    /**
     * Deletes the empty subdirectories of a directory.
     *
     * @param directory the directory
     * @throws IOException if a directory cannot be listed or deleted
     */
    private static void deleteEmptyDirectories(Path directory) throws IOException {
        List<Path> directories;
        try (var files = Files.walk(directory)) {
            directories = files.filter(path -> Files.isDirectory(path) && !path.equals(directory)).sorted(Comparator.reverseOrder()).toList();
        }

        for (var path : directories) {
            try (var children = Files.list(path)) {
                if (children.findAny().isEmpty()) {
                    Files.delete(path);
                }
            }
        }
    }

    /**
     * @param directory the root directory
     * @param file a file in the directory
     * @return the path of the file relative to the directory, with {@code /} as separator
     */
    private static String relativeName(Path directory, Path file) {
        var relative = directory.relativize(file);
        var parts = new ArrayList<String>();
        for (var part : relative) {
            parts.add(part.toString());
        }
        return String.join("/", parts);
    }

    /**
     * Holds one jar or directory of a source.
     *
     * @param path the jar or directory
     * @param entries the bytes by entry name if the root is held in memory, or {@code null} if it is a directory that
     *     is read on each lookup
     * @param baseline the bytes by entry name of a directory when the root was created, or {@code null} if the root
     *     is held in memory
     */
    private record Root(Path path, @Nullable Map<String, byte[]> entries, @Nullable Map<String, byte[]> baseline) {

        /**
         * @param entry the normalized name of the entry
         * @return {@code true} if the root has the entry as a file
         */
        boolean has(String entry) {
            if (this.entries != null) {
                return this.entries.containsKey(entry);
            }
            return !entry.isEmpty() && Files.isRegularFile(this.path.resolve(entry));
        }

        /**
         * @param entry the normalized name of an entry that the root has
         * @return the bytes of the entry
         * @throws UncheckedIOException if the file cannot be read
         */
        byte[] read(String entry) {
            if (this.entries != null) {
                return this.entries.get(entry).clone();
            }

            try {
                return Files.readAllBytes(this.path.resolve(entry));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        /**
         * @return the names of the files of the root
         * @throws UncheckedIOException if the directory cannot be read
         */
        Set<String> names() {
            if (this.entries != null) {
                return this.entries.keySet();
            }

            try {
                return AddonSource.listFiles(this.path);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        /**
         * @param entry the normalized name of an entry that the root has
         * @param generation the generation number, which makes the URLs of different generations differ
         * @return the URL of the entry
         * @throws UncheckedIOException if the URL cannot be created
         */
        URL url(String entry, int generation) {
            try {
                if (this.entries == null) {
                    return this.path.resolve(entry).toUri().toURL();
                }

                var bytes = this.entries.get(entry);
                var uri = new URI(SCHEME, null, "/" + generation + "/" + entry, null);
                return URL.of(uri, new BytesHandler(bytes));
            } catch (MalformedURLException | URISyntaxException e) {
                throw new UncheckedIOException(new IOException("Failed to create a URL for " + entry, e));
            }
        }
    }

    /**
     * Serves the bytes of one entry in memory for a {@value #SCHEME} URL.
     */
    private static final class BytesHandler extends URLStreamHandler {

        private final byte[] bytes;

        /**
         * Creates the handler.
         *
         * @param bytes the bytes of the entry
         */
        private BytesHandler(byte[] bytes) {
            this.bytes = bytes;
        }

        /**
         * @param url the URL of the entry
         * @return a connection that gives the bytes of the entry
         */
        @Override
        protected URLConnection openConnection(URL url) {
            return new URLConnection(url) {

                /**
                 * Does nothing, the bytes are in memory.
                 */
                @Override
                public void connect() {
                    this.connected = true;
                }

                /**
                 * @return a new stream over the bytes of the entry
                 */
                @Override
                public InputStream getInputStream() {
                    return new ByteArrayInputStream(BytesHandler.this.bytes);
                }

                /**
                 * @return the number of bytes of the entry
                 */
                @Override
                public long getContentLengthLong() {
                    return BytesHandler.this.bytes.length;
                }
            };
        }
    }
}
