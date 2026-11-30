package de.waterdu.atlantis.mod.impl.fabric;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.mappingio.MappingReader;
import net.fabricmc.mappingio.adapter.MappingSourceNsSwitch;
import net.fabricmc.mappingio.format.proguard.ProGuardFileReader;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import net.fabricmc.tinyremapper.InputTag;
import net.fabricmc.tinyremapper.NonClassCopyMode;
import net.fabricmc.tinyremapper.OutputConsumerPath;
import net.fabricmc.tinyremapper.TinyRemapper;
import net.fabricmc.tinyremapper.TinyUtils;
import net.fabricmc.tinyremapper.extension.mixin.MixinExtension;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Remaps Mojang-named Tine jars to intermediary for Fabric production. It caches the remapped jars, the Mojang
 * mappings and the named class path in {@link #CACHE}. It keeps the {@value #MAX_CACHED_TINES} most recently used
 * remapped Tine jars and only the named class path jars of the current versions. Bump {@link #FORMAT} when the output
 * changes.
 */
final class TineRemapper {

    static final String CACHE = Trident.DIRECTORY + "/.cache";
    static final String MAPPINGS_PROPERTY = "atlantis.trident.mappings";

    private static final String NAMED = "named";
    private static final String OFFICIAL = "official";
    private static final String INTERMEDIARY = "intermediary";
    private static final String INTERMEDIARY_MAPPINGS = "mappings/mappings.tiny";
    private static final String VERSION_MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final int FORMAT = 2;
    private static final int MAX_CACHED_TINES = 32;

    private TineRemapper() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Remaps the Tine jars to intermediary if the runtime namespace is intermediary. In other namespaces it returns
     * the paths unchanged.
     *
     * @param paths the jars and directories of the Tines
     * @param configDir the config directory of the loader
     * @return the paths to add to the class path, in the same order
     * @throws UncheckedIOException if the remapping fails
     */
    static List<Path> remap(List<Path> paths, Path configDir) {
        var namespace = FabricLoader.getInstance().getMappingResolver().getCurrentRuntimeNamespace();
        if (NAMED.equals(namespace)) {
            return paths;
        }

        if (!INTERMEDIARY.equals(namespace)) {
            TridentLogger.warn("Not remapping Tines, the runtime namespace is {}", namespace);
            return paths;
        }

        try {
            return TineRemapper.remapToIntermediary(paths, configDir);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to remap Tines to intermediary", e);
        }
    }

    /**
     * Remaps one Tine jar to intermediary if the runtime namespace is intermediary. The output is cached by the hash
     * of the jar. In other namespaces it returns the jar unchanged.
     *
     * @param jar the jar of the Tine
     * @param configDir the config directory of the loader
     * @return the jar to read the classes from
     * @throws UncheckedIOException if the remapping fails
     */
    static Path remap(Path jar, Path configDir) {
        return TineRemapper.remap(List.of(jar), configDir).getFirst();
    }

    /**
     * Remaps each jar that has no cached output yet. Directories are not remapped.
     *
     * @param paths the jars and directories of the Tines
     * @param configDir the config directory of the loader
     * @return the cached remapped jars, and the directories unchanged, in the same order
     * @throws IOException if a file operation or the remapping fails
     */
    private static List<Path> remapToIntermediary(List<Path> paths, Path configDir) throws IOException {
        var minecraft = TineRemapper.minecraftVersion();
        var cache = Files.createDirectories(configDir.resolve(CACHE));
        var outputs = new LinkedHashMap<Path, Path>();
        var pending = new LinkedHashMap<Path, Path>();
        for (var path : paths) {
            if (Files.isDirectory(path)) {
                outputs.put(path, path);
                continue;
            }
            var output = cache.resolve("tines").resolve(TineRemapper.sha256(path, minecraft) + ".jar");
            outputs.put(path, output);
            if (!Files.isRegularFile(output)) {
                pending.put(path, output);
            }
        }

        if (!pending.isEmpty()) {
            TridentLogger.info("Remapping {} Tine(s) to intermediary", pending.size());
            var mappings = TineRemapper.mappings(cache, minecraft);
            var classpath = TineRemapper.namedClassPath(cache, minecraft, mappings);
            TineRemapper.run(mappings, NAMED, INTERMEDIARY, pending, classpath, true);
        }

        var used = new HashSet<Path>();
        for (var output : outputs.values()) {
            if (Files.isRegularFile(output)) {
                Files.setLastModifiedTime(output, FileTime.from(Instant.now()));
                used.add(output.toAbsolutePath().normalize());
            }
        }
        TineRemapper.prune(cache.resolve("tines"), used, MAX_CACHED_TINES);
        return List.copyOf(outputs.values());
    }

    /**
     * Deletes the least recently used jars in the directory until it holds at most the limit. Jars that are in use
     * are never deleted. A jar that cannot be deleted is skipped.
     *
     * @param directory the cache directory
     * @param used the absolute, normalized paths of the jars that are in use
     * @param limit the number of jars to keep
     */
    private static void prune(Path directory, Set<Path> used, int limit) {
        if (!Files.isDirectory(directory)) {
            return;
        }

        List<Path> jars;
        try (var files = Files.list(directory)) {
            jars = files.filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .sorted(Comparator.comparing(TineRemapper::lastModified).reversed())
                    .toList();
        } catch (IOException e) {
            TridentLogger.debug("Failed to list the Tine cache {}: {}", directory, e.toString());
            return;
        }

        var kept = 0;
        for (var jar : jars) {
            if (used.contains(jar.toAbsolutePath().normalize()) || kept < limit) {
                kept++;
                continue;
            }
            try {
                Files.deleteIfExists(jar);
            } catch (IOException e) {
                TridentLogger.debug("Failed to delete the cached Tine {}: {}", jar, e.toString());
            }
        }
    }

    /**
     * @param path the file
     * @return the last modified time of the file, or the epoch if it cannot be read
     */
    private static FileTime lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path);
        } catch (IOException e) {
            return FileTime.fromMillis(0L);
        }
    }

    /**
     * Builds the hierarchy class path for remapping Tines. It remaps the Minecraft and Atlantis jars from
     * intermediary to named if they are not in the cache, and adds the other launcher class path entries as they are.
     *
     * @param cache the cache directory
     * @param minecraft the Minecraft version
     * @param mappings the mappings with the named and intermediary namespaces
     * @return the named Minecraft and Atlantis jars, followed by the libraries
     * @throws IOException if a file operation or the remapping fails
     */
    private static List<Path> namedClassPath(Path cache, String minecraft, MemoryMappingTree mappings) throws IOException {
        var intermediary = new LinkedHashMap<Path, Path>();
        var sources = new HashSet<Path>();
        for (var mod : List.of("minecraft", Atlantis.ID)) {
            var container = FabricLoader.getInstance().getModContainer(mod).orElseThrow();
            var version = container.getMetadata().getVersion().getFriendlyString();
            for (var path : container.getOrigin().getPaths()) {
                sources.add(path.toAbsolutePath());
                var output = cache.resolve("classpath").resolve(mod + "-" + version + "-" + TineRemapper.sha256(path, minecraft) + ".jar");
                intermediary.put(path, output);
            }
        }

        var pending = new LinkedHashMap<Path, Path>();
        intermediary.forEach((input, output) -> {
            if (!Files.isRegularFile(output)) {
                pending.put(input, output);
            }
        });

        var libraries = new ArrayList<Path>();
        for (var path : FabricLauncherBase.getLauncher().getClassPath()) {
            if (!sources.contains(path.toAbsolutePath()) && Files.exists(path)) {
                libraries.add(path);
            }
        }

        if (!pending.isEmpty()) {
            TineRemapper.run(mappings, INTERMEDIARY, NAMED, pending, libraries, false);
        }

        var current = new HashSet<Path>();
        intermediary.values().forEach(output -> current.add(output.toAbsolutePath().normalize()));
        TineRemapper.prune(cache.resolve("classpath"), current, 0);

        var classpath = new ArrayList<>(intermediary.values());
        classpath.addAll(libraries);
        return classpath;
    }

    /**
     * Remaps the jars with tiny-remapper. Each output is written to a temporary file first and then moved into place.
     *
     * @param mappings the mappings to use
     * @param from the source namespace
     * @param to the target namespace
     * @param jars the input jars, mapped to their output jars
     * @param classpath the class path that gives the class hierarchy
     * @param mixins {@code true} to also remap mixin annotations with {@link MixinExtension}
     * @throws IOException if a file operation fails
     */
    private static void run(MemoryMappingTree mappings, String from, String to, Map<Path, Path> jars, List<Path> classpath, boolean mixins) throws IOException {
        var builder = TinyRemapper.newRemapper()
                .withMappings(TinyUtils.createMappingProvider(mappings, from, to))
                .renameInvalidLocals(true)
                .rebuildSourceFilenames(true);
        if (mixins) {
            builder.extension(new MixinExtension());
        }

        var remapper = builder.build();
        try {
            remapper.readClassPath(classpath.toArray(Path[]::new));

            var tags = new LinkedHashMap<Path, InputTag>();
            for (var jar : jars.keySet()) {
                var tag = remapper.createInputTag();
                tags.put(jar, tag);
                remapper.readInputs(tag, jar);
            }

            for (var entry : jars.entrySet()) {
                var output = entry.getValue();
                Files.createDirectories(output.getParent());

                var temporary = Files.createTempFile(output.getParent(), output.getFileName().toString(), ".tmp");
                Files.delete(temporary);

                try (var consumer = new OutputConsumerPath.Builder(temporary).assumeArchive(true).build()) {
                    consumer.addNonClassFiles(entry.getKey(), NonClassCopyMode.FIX_META_INF, remapper);
                    remapper.apply(consumer, tags.get(entry.getKey()));
                }

                Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
        } finally {
            remapper.finish();
        }
    }

    /**
     * Reads the Mojang and intermediary mappings into one tree. Classes without an intermediary name get their
     * official name as the intermediary name.
     *
     * @param cache the cache directory
     * @param minecraft the Minecraft version
     * @return the mappings with the official, named and intermediary namespaces
     * @throws IOException if the mappings cannot be read, or the intermediary mappings are not on the class path
     */
    private static MemoryMappingTree mappings(Path cache, String minecraft) throws IOException {
        var tree = new MemoryMappingTree();
        try (var reader = Files.newBufferedReader(TineRemapper.mojangMappings(cache, minecraft))) {
            ProGuardFileReader.read(reader, NAMED, OFFICIAL, new MappingSourceNsSwitch(tree, OFFICIAL));
        }

        var intermediary = TineRemapper.class.getClassLoader().getResourceAsStream(INTERMEDIARY_MAPPINGS);
        if (intermediary == null) {
            throw new IOException("Intermediary mappings (" + INTERMEDIARY_MAPPINGS + ") are not on the classpath");
        }

        try (var reader = new InputStreamReader(intermediary, StandardCharsets.UTF_8)) {
            MappingReader.read(reader, tree);
        }

        var namespace = tree.getNamespaceId(INTERMEDIARY);
        for (var mapping : tree.getClasses()) {
            if (mapping.getDstName(namespace) == null) {
                mapping.setDstName(mapping.getSrcName(), namespace);
            }
        }

        return tree;
    }

    /**
     * Gets the file of the Mojang client mappings. The {@link #MAPPINGS_PROPERTY} system property overrides it. If the
     * file is not in the cache, it is downloaded and its SHA-1 is checked.
     *
     * @param cache the cache directory
     * @param minecraft the Minecraft version
     * @return the path of the mappings file
     * @throws IOException if the download fails, the version is not in the manifest or the SHA-1 does not match
     */
    private static Path mojangMappings(Path cache, String minecraft) throws IOException {
        var override = System.getProperty(MAPPINGS_PROPERTY);
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }

        var file = cache.resolve("mojmap-" + minecraft + ".txt");
        if (Files.isRegularFile(file)) {
            return file;
        }

        TridentLogger.info("Downloading Mojang mappings for Minecraft {}", minecraft);
        try (var client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
            var manifest = TineRemapper.json(client, VERSION_MANIFEST);
            String versionUrl = null;
            for (var version : manifest.getAsJsonArray("versions")) {
                var object = version.getAsJsonObject();
                if (minecraft.equals(object.get("id").getAsString())) {
                    versionUrl = object.get("url").getAsString();
                    break;
                }
            }

            if (versionUrl == null) {
                throw new IOException("Minecraft " + minecraft + " is not in Mojang's version manifest");
            }

            var download = TineRemapper.json(client, versionUrl).getAsJsonObject("downloads").getAsJsonObject("client_mappings");
            var bytes = client.send(HttpRequest.newBuilder(URI.create(download.get("url").getAsString())).build(), HttpResponse.BodyHandlers.ofByteArray()).body();
            var expected = download.get("sha1").getAsString();
            var actual = TineRemapper.hex("SHA-1", bytes);
            if (!expected.equalsIgnoreCase(actual)) {
                throw new IOException("Mojang mappings for " + minecraft + " have SHA-1 " + actual + ", expected " + expected);
            }

            var temporary = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
            Files.write(temporary, bytes);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return file;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while downloading Mojang mappings", e);
        }
    }

    /**
     * Gets a JSON object over HTTP.
     *
     * @param client the HTTP client
     * @param url the URL to get
     * @return the parsed JSON object
     * @throws IOException if the request fails or the status code is not 200
     * @throws InterruptedException if the thread is interrupted during the request
     */
    private static JsonObject json(HttpClient client, String url) throws IOException, InterruptedException {
        var response = client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("GET " + url + " returned " + response.statusCode());
        }
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    /**
     * @return the version of the loaded Minecraft
     */
    private static String minecraftVersion() {
        return FabricLoader.getInstance().getModContainer("minecraft").orElseThrow().getMetadata().getVersion().getFriendlyString();
    }

    /**
     * Gets the cache key of a jar. It is the SHA-256 of {@link #FORMAT}, the Minecraft version, the Atlantis version
     * and the jar contents.
     *
     * @param jar the jar
     * @param minecraft the Minecraft version
     * @return the hash as lowercase hex
     * @throws IOException if the jar cannot be read
     */
    private static String sha256(Path jar, String minecraft) throws IOException {
        var digest = TineRemapper.digest("SHA-256");
        digest.update((FORMAT + ":" + minecraft + ":" + Atlantis.VERSION + ":").getBytes(StandardCharsets.UTF_8));
        try (var input = new DigestInputStream(Files.newInputStream(jar), digest)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * Hashes the bytes.
     *
     * @param algorithm the name of the digest algorithm
     * @param bytes the bytes to hash
     * @return the hash as lowercase hex
     */
    private static String hex(String algorithm, byte[] bytes) {
        return HexFormat.of().formatHex(TineRemapper.digest(algorithm).digest(bytes));
    }

    /**
     * Creates a message digest.
     *
     * @param algorithm the name of the digest algorithm
     * @return the new message digest
     * @throws IllegalStateException if the algorithm is not available
     */
    private static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
