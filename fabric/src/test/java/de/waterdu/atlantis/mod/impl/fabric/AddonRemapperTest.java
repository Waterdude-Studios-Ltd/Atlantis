package de.waterdu.atlantis.mod.impl.fabric;

import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentHost;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonSource;
import net.fabricmc.mappingio.MappingReader;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how {@link AddonRemapper} remaps addon jars, picks the paths that tiny-remapper reads and keeps its cache.
 */
class AddonRemapperTest {

    private static final String MAPPINGS = """
            tiny\t2\t0\tnamed\tintermediary
            c\tdep/Base\tdep/Base
            \tm\t()V\tgreet\tmethod_1
            """;

    /**
     * Checks that the root of a jar's zip file system becomes the jar file, and that other paths stay as they are.
     *
     * @param directory a temporary directory
     * @throws Exception if the jar cannot be made
     */
    @Test
    void theRootOfAJarBecomesTheJarFile(@TempDir Path directory) throws Exception {
        var jar = directory.resolve("mod with spaces.jar");
        try (var zip = FileSystems.newFileSystem(jar, Map.of("create", "true"))) {
            Files.createDirectories(zip.getPath("META-INF/jars"));
            Files.write(zip.getPath("META-INF/jars/library.jar"), new byte[0]);
        }

        try (var zip = FileSystems.newFileSystem(jar)) {
            var root = zip.getRootDirectories().iterator().next();
            assertThat(AddonRemapper.sourceOf(root)).isEqualTo(jar);
            assertThat(AddonRemapper.sourceOf(zip.getPath("META-INF"))).isEqualTo(zip.getPath("META-INF"));
        }

        assertThat(AddonRemapper.sourceOf(directory)).isEqualTo(directory);
    }

    /**
     * Checks that a {@code *.addon} file becomes a {@code *.jar} copy with the same bytes, and that jars and folders
     * stay as they are.
     *
     * @param directory a temporary directory
     * @throws Exception if a file cannot be made
     */
    @Test
    void anAddonFileBecomesAJarCopy(@TempDir Path directory) throws Exception {
        var addon = AddonRemapperTest.write(directory.resolve("example.addon"), Map.of("addon.json", "{}".getBytes(StandardCharsets.UTF_8)));
        var jar = AddonRemapperTest.write(directory.resolve("example.jar"), Map.of("addon.json", "{}".getBytes(StandardCharsets.UTF_8)));
        var copies = new ArrayList<Path>();

        var copy = AddonRemapper.readable(addon, copies);
        try {
            assertThat(copy.getFileName().toString()).endsWith(".jar");
            assertThat(copy).hasSameBinaryContentAs(addon);
            assertThat(AddonRemapper.readable(jar, copies)).isEqualTo(jar);
            assertThat(AddonRemapper.readable(directory, copies)).isEqualTo(directory);
            assertThat(copies).containsExactly(copy);
        } finally {
            Files.deleteIfExists(copy);
        }
    }

    /**
     * Checks that the remap reads an addon and an addon dependency that are {@code *.addon} files. The addon calls a
     * method that it inherits from a class of the dependency, so the call gets its new name only if the dependency is
     * on the class path. tiny-remapper itself skips any file whose name does not end with {@code .jar}, {@code .zip} or
     * {@code .class}.
     *
     * @param directory a temporary directory
     * @throws Exception if a file cannot be made or the remap fails
     */
    @Test
    void theRemapReadsAddonFiles(@TempDir Path directory) throws Exception {
        var dependency = AddonRemapperTest.write(directory.resolve("dependency.addon"), Map.of("dep/Base.class", AddonRemapperTest.base()));
        var addon = AddonRemapperTest.write(directory.resolve("example.addon"), Map.of(
                "addon.json", "{\"id\": \"example\"}".getBytes(StandardCharsets.UTF_8),
                "example/Main.class", AddonRemapperTest.main()
        ));
        var output = directory.resolve("output/example.jar");
        var mappings = new MemoryMappingTree();
        MappingReader.read(new StringReader(MAPPINGS), mappings);

        AddonRemapper.run(mappings, "named", "intermediary", Map.of(addon, output), List.of(dependency), false);

        try (var zip = new ZipFile(output.toFile())) {
            assertThat(zip.getEntry("addon.json")).isNotNull();

            try (var input = zip.getInputStream(zip.getEntry("example/Main.class"))) {
                assertThat(AddonRemapperTest.calls(input.readAllBytes())).containsExactly("example/Main.method_1");
            }
        }
    }

    /**
     * Checks that an addon dependency goes on the class path of a dedicated server without the client classes that its
     * list names, that a jar without a list stays as it is, that a jar with a list that is not valid is left out, and
     * that the original jar keeps its classes.
     *
     * @param directory a temporary directory
     * @throws Exception if a file cannot be made
     */
    @Test
    void dependenciesHaveNoClientClassesOnADedicatedServer(@TempDir Path directory) throws Exception {
        var split = AddonRemapperTest.write(directory.resolve("split.addon"), Map.of(
                "dep/Base.class", AddonRemapperTest.base(),
                "dep/client/Hud.class", new byte[]{1},
                AddonSource.CLIENT_CLASSES, "dep.client.Hud\n".getBytes(StandardCharsets.UTF_8)
        ));
        var plain = AddonRemapperTest.write(directory.resolve("plain.jar"), Map.of("dep/Base.class", AddonRemapperTest.base()));
        var broken = AddonRemapperTest.write(directory.resolve("broken.jar"), Map.of(AddonSource.CLIENT_CLASSES, "not a class\n".getBytes(StandardCharsets.UTF_8)));
        var copies = new ArrayList<Path>();

        try {
            var jars = AddonRemapper.withoutClientClasses(List.of(split, plain, broken), copies);

            assertThat(jars).hasSize(2).containsAll(copies).last().isEqualTo(plain);
            assertThat(copies).hasSize(1);
            try (var zip = new ZipFile(jars.getFirst().toFile()); var original = new ZipFile(split.toFile())) {
                assertThat(zip.getEntry("dep/Base.class")).isNotNull();
                assertThat(zip.getEntry("dep/client/Hud.class")).isNull();
                assertThat(original.getEntry("dep/client/Hud.class")).isNotNull();
            }
        } finally {
            for (var copy : copies) {
                Files.deleteIfExists(copy);
            }
        }
    }

    /**
     * Checks that Trident refuses an addon with a shared class that names the client API of Atlantis also when it sees
     * only the remapped jar, as on Fabric production, and that an addon without such a class loads from its remapped
     * jar.
     *
     * @param directory a temporary directory, used as the config directory
     * @throws Exception if a file cannot be made or the remap fails
     */
    @Test
    void theClientApiIsRefusedInRemappedClasses(@TempDir Path directory) throws Exception {
        var folder = Files.createDirectories(directory.resolve(Trident.DIRECTORY));
        AddonRemapperTest.write(folder.resolve("clean.jar"), Map.of(
                "addon.json", "{\"id\": \"clean\", \"version\": \"1.0.0\"}".getBytes(StandardCharsets.UTF_8),
                "clean/Shared.class", AddonRemapperTest.fields("clean/Shared", "Ldep/Base;")
        ));
        AddonRemapperTest.write(folder.resolve("uses.jar"), Map.of(
                "addon.json", "{\"id\": \"uses\", \"version\": \"1.0.0\"}".getBytes(StandardCharsets.UTF_8),
                "uses/Shared.class", AddonRemapperTest.fields("uses/Shared", "Ldep/Base;", "Lde/waterdu/atlantis/client/ClientDelegate;")
        ));
        var mappings = new MemoryMappingTree();
        MappingReader.read(new StringReader(MAPPINGS.replace("dep/Base\tdep/Base", "dep/Base\tdep/class_1")), mappings);

        Trident.resetForTesting();
        try {
            Trident.discover(new RemappingHost(directory, mappings), List.of());

            assertThat(Trident.addons()).extracting(AddonContainer::id).containsExactly("clean");
            var bytes = Objects.requireNonNull(Objects.requireNonNull(Trident.container("clean")).source().classBytes("clean.Shared"));
            assertThat(new String(bytes, StandardCharsets.ISO_8859_1)).contains("dep/class_1").doesNotContain("dep/Base");
        } finally {
            Trident.resetForTesting();
        }
    }

    /**
     * Checks that the class path of an addon has the addons that its dependencies depend on, and that a dependency loop
     * ends. {@code example.Main} extends {@code middle.Middle}, which extends {@code dep.Base} of a third addon, so its
     * call gets the new name only if the third addon is on the class path.
     *
     * @param directory a temporary directory
     * @throws Exception if a file cannot be made or the remap fails
     */
    @Test
    void theDependenciesOfADependencyAreOnTheClassPath(@TempDir Path directory) throws Exception {
        var base = AddonRemapperTest.write(directory.resolve("c.jar"), Map.of(
                "addon.json", AddonRemapperTest.metadata("c", "example"),
                "dep/Base.class", AddonRemapperTest.base()
        ));
        var middle = AddonRemapperTest.write(directory.resolve("b.addon"), Map.of(
                "addon.json", AddonRemapperTest.metadata("b", "c", "b"),
                "middle/Middle.class", AddonRemapperTest.subclass("middle/Middle", "dep/Base")
        ));
        var addon = AddonRemapperTest.write(directory.resolve("a.jar"), Map.of(
                "addon.json", AddonRemapperTest.metadata("example", "b"),
                "example/Main.class", AddonRemapperTest.subclass("example/Main", "middle/Middle")
        ));
        var other = AddonRemapperTest.write(directory.resolve("other.jar"), Map.of("addon.json", AddonRemapperTest.metadata("other", "c")));

        var dependencies = AddonRemapper.dependencyJars(addon, List.of(addon, middle, base, other));

        assertThat(dependencies).containsExactly(middle, base);
        assertThat(AddonRemapper.dependencyJars(base, List.of(addon, middle, base, other))).containsExactly(addon, middle);

        var output = directory.resolve("output/a.jar");
        AddonRemapper.run(AddonRemapperTest.mappings(MAPPINGS), "named", "intermediary", Map.of(addon, output), dependencies, false);
        assertThat(AddonRemapperTest.calls(AddonRemapperTest.read(output, "example/Main.class"))).containsExactly("example/Main.method_1");
    }

    /**
     * Checks that the remap changes the names in mixin annotations, because an addon jar has no reference map: the
     * target class, the method of an injector and the target of its injection point.
     *
     * @param directory a temporary directory
     * @throws Exception if a file cannot be made or the remap fails
     */
    @Test
    void theRemapChangesMixinAnnotations(@TempDir Path directory) throws Exception {
        var game = AddonRemapperTest.write(directory.resolve("game.jar"), Map.of(
                "dep/Base.class", AddonRemapperTest.base(),
                "dep/User.class", AddonRemapperTest.subclass("dep/User", "dep/Base")
        ));
        var addon = AddonRemapperTest.write(directory.resolve("example.jar"), Map.of("example/UserMixin.class", AddonRemapperTest.mixin()));
        var output = directory.resolve("output/example.jar");
        var mappings = AddonRemapperTest.mappings("""
                tiny\t2\t0\tnamed\tintermediary
                c\tdep/Base\tnet/class_1
                \tm\t()V\tgreet\tmethod_1
                c\tdep/User\tnet/class_2
                \tm\t()V\trun\tmethod_2
                """);

        AddonRemapper.run(mappings, "named", "intermediary", Map.of(addon, output), List.of(game), true);

        var node = new ClassNode();
        new ClassReader(AddonRemapperTest.read(output, "example/UserMixin.class")).accept(node, 0);
        var mixin = node.invisibleAnnotations.getFirst();
        assertThat(mixin.values).isEqualTo(List.of("value", List.of(Type.getObjectType("net/class_2"))));

        var inject = node.methods.stream().filter(method -> method.name.equals("example$onRun")).findFirst().orElseThrow().visibleAnnotations.getFirst();
        assertThat(inject.values.get(1).toString()).contains("method_2").doesNotContain("run");
        var at = (AnnotationNode) ((List<?>) inject.values.get(3)).getFirst();
        assertThat(at.values.get(3).toString()).isEqualTo("Lnet/class_1;method_1()V");
    }

    /**
     * Checks that a class without an intermediary name keeps its official name, and that a class with one is not
     * changed.
     *
     * @throws IOException if the mappings cannot be read
     */
    @Test
    void aClassWithoutAnIntermediaryNameKeepsItsOfficialName() throws IOException {
        var tree = AddonRemapperTest.mappings("""
                tiny\t2\t0\tofficial\tnamed\tintermediary
                c\ta\tgame/Level\tnet/class_1
                c\tgame/Server\tgame/Server\t
                """);

        AddonRemapper.fillIntermediary(tree);

        var namespace = tree.getNamespaceId("intermediary");
        assertThat(Objects.requireNonNull(tree.getClass("a")).getDstName(namespace)).isEqualTo("net/class_1");
        assertThat(Objects.requireNonNull(tree.getClass("game/Server")).getDstName(namespace)).isEqualTo("game/Server");
    }

    /**
     * Checks that a cached jar is used again only for the same addon, dependencies, mods and game version.
     *
     * @param directory a temporary directory
     * @throws Exception if a file cannot be made
     */
    @Test
    void theCacheKeyCoversEachInput(@TempDir Path directory) throws Exception {
        var addon = AddonRemapperTest.write(directory.resolve("a.jar"), Map.of("addon.json", AddonRemapperTest.metadata("a")));
        var copy = Files.copy(addon, directory.resolve("copy.jar"));
        var changed = AddonRemapperTest.write(directory.resolve("changed.jar"), Map.of("addon.json", AddonRemapperTest.metadata("a", "b")));
        var dependency = AddonRemapperTest.write(directory.resolve("b.jar"), Map.of("addon.json", AddonRemapperTest.metadata("b")));

        var key = AddonRemapper.sha256(addon, "1.21.1", "mod@1", List.of(dependency));

        assertThat(AddonRemapper.sha256(copy, "1.21.1", "mod@1", List.of(dependency))).isEqualTo(key);
        assertThat(List.of(
                AddonRemapper.sha256(changed, "1.21.1", "mod@1", List.of(dependency)),
                AddonRemapper.sha256(addon, "1.21.2", "mod@1", List.of(dependency)),
                AddonRemapper.sha256(addon, "1.21.1", "mod@2", List.of(dependency)),
                AddonRemapper.sha256(addon, "1.21.1", "mod@1", List.of()),
                AddonRemapper.sha256(addon, "1.21.1", "mod@1", List.of(changed))
        )).doesNotContain(key).doesNotHaveDuplicates();
    }

    /**
     * Checks that a named class path that misses a jar is not used, and that only the oldest class paths are deleted.
     *
     * @param directory a temporary directory
     * @throws Exception if a file cannot be made
     */
    @Test
    void oldClassPathsAreDeletedAndPartsAreNotUsed(@TempDir Path directory) throws Exception {
        var sets = new ArrayList<Path>();
        for (var i = 0; i < 4; i++) {
            var set = Files.createDirectories(directory.resolve("set" + i));
            Files.write(set.resolve("minecraft.jar"), new byte[] {1});
            Files.setLastModifiedTime(Files.writeString(set.resolve(".complete"), "mods"), FileTime.from(Instant.now().minus(Duration.ofDays(i == 0 ? 20 : 10 - i))));
            sets.add(set);
        }

        assertThat(AddonRemapper.isComplete(sets.getFirst(), List.of(sets.getFirst().resolve("minecraft.jar")))).isTrue();
        assertThat(AddonRemapper.isComplete(sets.getFirst(), List.of(sets.getFirst().resolve("minecraft.jar"), sets.getFirst().resolve("mod.jar")))).isFalse();

        AddonRemapper.pruneClassPaths(directory, sets.getFirst(), 3);

        assertThat(sets.getFirst()).exists();
        assertThat(sets.get(1)).doesNotExist();
        assertThat(sets.get(2)).exists();
        assertThat(sets.get(3)).exists();
    }

    /**
     * Checks that a named class path that was not used for 30 days is deleted, also below the limit, and that the one
     * in use stays.
     *
     * @param directory a temporary directory
     * @throws Exception if a file cannot be made
     */
    @Test
    void anUnusedClassPathIsDeletedAfter30Days(@TempDir Path directory) throws Exception {
        var used = AddonRemapperTest.classPath(directory.resolve("used"), 40);
        var recent = AddonRemapperTest.classPath(directory.resolve("recent"), 29);
        var unused = AddonRemapperTest.classPath(directory.resolve("unused"), 31);

        AddonRemapper.pruneClassPaths(directory, used, 3);

        assertThat(used).exists();
        assertThat(recent).exists();
        assertThat(unused).doesNotExist();
    }

    /**
     * Checks that a class path whose deletion stops in between, here at a folder that cannot be changed, has no marker,
     * so that a later start does not use it.
     *
     * @param directory a temporary directory
     * @throws Exception if a file cannot be made
     */
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void aDeletionThatStopsLeavesNoMarker(@TempDir Path directory) throws Exception {
        var used = AddonRemapperTest.classPath(directory.resolve("used"), 0);
        var set = AddonRemapperTest.classPath(directory.resolve("set"), 31);
        var locked = Files.createDirectory(set.resolve("z-locked"));
        Files.createFile(locked.resolve("mod.jar"));
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-x------"));

        try {
            AddonRemapper.pruneClassPaths(directory, used, 3);

            assertThat(set.resolve(".complete")).doesNotExist();
            assertThat(AddonRemapper.isComplete(set, List.of())).isFalse();
        } finally {
            if (Files.exists(locked)) {
                Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"));
            }
        }
    }

    /**
     * Makes a named class path with one jar.
     *
     * @param set the folder to make
     * @param days the days since its last use
     * @return the folder
     * @throws IOException if a file cannot be made
     */
    private static Path classPath(Path set, int days) throws IOException {
        Files.createDirectories(set);
        Files.write(set.resolve("minecraft.jar"), new byte[] {1});
        Files.setLastModifiedTime(Files.writeString(set.resolve(".complete"), "mods"), FileTime.from(Instant.now().minus(Duration.ofDays(days))));
        return set;
    }

    /**
     * Makes an {@code addon.json}.
     *
     * @param id the ID of the addon
     * @param depends the IDs of the addons that it depends on
     * @return the bytes of the file
     */
    private static byte[] metadata(String id, String... depends) {
        var dependencies = Arrays.stream(depends).map(dependency -> "\"" + dependency + "\": \"*\"").collect(Collectors.joining(", "));
        return ("{\"id\": \"" + id + "\", \"version\": \"1.0.0\", \"depends\": {" + dependencies + "}}").getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Reads mappings.
     *
     * @param text the mappings in the Tiny v2 format
     * @return the mappings
     * @throws IOException if the text cannot be read
     */
    private static MemoryMappingTree mappings(String text) throws IOException {
        var mappings = new MemoryMappingTree();
        MappingReader.read(new StringReader(text), mappings);
        return mappings;
    }

    /**
     * Reads an entry of a jar.
     *
     * @param jar the jar
     * @param name the name of the entry
     * @return the bytes of the entry
     * @throws IOException if the jar cannot be read
     */
    private static byte[] read(Path jar, String name) throws IOException {
        try (var zip = new ZipFile(jar.toFile()); var input = zip.getInputStream(zip.getEntry(name))) {
            return input.readAllBytes();
        }
    }

    /**
     * @return the mixin {@code example.UserMixin} of {@code dep.User}. It injects into {@code run()} before the call of
     *     {@code greet()}.
     */
    private static byte[] mixin() {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "example/UserMixin", null, "java/lang/Object", null);
        var mixin = writer.visitAnnotation("Lorg/spongepowered/asm/mixin/Mixin;", false);
        var targets = mixin.visitArray("value");
        targets.visit(null, Type.getObjectType("dep/User"));
        targets.visitEnd();
        mixin.visitEnd();
        AddonRemapperTest.constructor(writer, "java/lang/Object");

        var handler = writer.visitMethod(Opcodes.ACC_PRIVATE, "example$onRun", "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V", null, null);
        var inject = handler.visitAnnotation("Lorg/spongepowered/asm/mixin/injection/Inject;", true);
        var methods = inject.visitArray("method");
        methods.visit(null, "run");
        methods.visitEnd();
        var points = inject.visitArray("at");
        var point = points.visitAnnotation(null, "Lorg/spongepowered/asm/mixin/injection/At;");
        point.visit("value", "INVOKE");
        point.visit("target", "Ldep/Base;greet()V");
        point.visitEnd();
        points.visitEnd();
        inject.visitEnd();
        handler.visitCode();
        handler.visitInsn(Opcodes.RETURN);
        handler.visitMaxs(0, 0);
        handler.visitEnd();

        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * Makes a class with one field for each descriptor.
     *
     * @param name the internal name of the class
     * @param descriptors the descriptors of the fields
     * @return the class file
     */
    private static byte[] fields(String name, String... descriptors) {
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        for (var i = 0; i < descriptors.length; i++) {
            writer.visitField(0, "field" + i, descriptors[i], null, null).visitEnd();
        }

        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * A dedicated server that prepares each addon jar with {@link AddonRemapper#run}, as Fabric production does.
     *
     * @param configDir the config directory
     * @param mappings the mappings from {@code named} to {@code intermediary}
     */
    private record RemappingHost(Path configDir, MemoryMappingTree mappings) implements TridentHost {

        /**
         * @param modId the ID of a mod
         * @return {@code false}, because no mod is loaded
         */
        @Override
        public boolean isModLoaded(String modId) {
            return false;
        }

        /**
         * @return no mods
         */
        @Override
        public List<ModInfo> mods() {
            return List.of();
        }

        /**
         * @return {@code true}
         */
        @Override
        public boolean isDedicatedServer() {
            return true;
        }

        /**
         * Remaps the jar.
         *
         * @param jar the jar of the addon
         * @return the remapped jar
         */
        @Override
        public Path prepare(Path jar) {
            var output = this.configDir.resolve("remapped").resolve(jar.getFileName());
            try {
                AddonRemapper.run(this.mappings, "named", "intermediary", Map.of(jar, output), List.of(), true);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return output;
        }
    }

    /**
     * Writes a zip file with the entries.
     *
     * @param file the file to write
     * @param entries the bytes of each entry by name
     * @return the file
     * @throws IOException if the file cannot be written
     */
    private static Path write(Path file, Map<String, byte[]> entries) throws IOException {
        try (var output = new JarOutputStream(Files.newOutputStream(file))) {
            for (var entry : entries.entrySet()) {
                output.putNextEntry(new JarEntry(entry.getKey()));
                output.write(entry.getValue());
                output.closeEntry();
            }
        }

        return file;
    }

    /**
     * @return the class {@code dep.Base} with the method {@code greet()}
     */
    private static byte[] base() {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "dep/Base", null, "java/lang/Object", null);
        AddonRemapperTest.constructor(writer, "java/lang/Object");

        var greet = writer.visitMethod(Opcodes.ACC_PUBLIC, "greet", "()V", null, null);
        greet.visitCode();
        greet.visitInsn(Opcodes.RETURN);
        greet.visitMaxs(0, 0);
        greet.visitEnd();

        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * @return the class {@code example.Main}, which extends {@code dep.Base} and calls {@code greet()} on itself
     */
    private static byte[] main() {
        return AddonRemapperTest.subclass("example/Main", "dep/Base");
    }

    /**
     * Makes a class whose method {@code run()} calls {@code greet()} on itself.
     *
     * @param name the internal name of the class
     * @param superclass the internal name of the superclass
     * @return the class file
     */
    private static byte[] subclass(String name, String superclass) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, superclass, null);
        AddonRemapperTest.constructor(writer, superclass);

        var run = writer.visitMethod(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
        run.visitCode();
        run.visitVarInsn(Opcodes.ALOAD, 0);
        run.visitMethodInsn(Opcodes.INVOKEVIRTUAL, name, "greet", "()V", false);
        run.visitInsn(Opcodes.RETURN);
        run.visitMaxs(0, 0);
        run.visitEnd();

        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * Adds a public constructor without parameters that calls the constructor of the superclass.
     *
     * @param writer the class to add the constructor to
     * @param superclass the internal name of the superclass
     */
    private static void constructor(ClassWriter writer, String superclass) {
        var constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, superclass, "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(0, 0);
        constructor.visitEnd();
    }

    /**
     * Lists the methods that the method {@code run} of a class calls.
     *
     * @param bytes the bytes of the class
     * @return each call as {@code owner.name}
     */
    private static List<String> calls(byte[] bytes) {
        var calls = new ArrayList<String>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {

            /**
             * @return a visitor that records the calls of {@code run}, or {@code null} for other methods
             */
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if (!name.equals("run")) {
                    return null;
                }

                return new MethodVisitor(Opcodes.ASM9) {

                    /**
                     * Records the call.
                     */
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String methodDescriptor, boolean isInterface) {
                        calls.add(owner + "." + method);
                    }
                };
            }
        }, 0);
        return calls;
    }
}
