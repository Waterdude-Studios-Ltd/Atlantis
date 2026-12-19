package de.waterdu.atlantis.mod.impl.fabric;

import net.fabricmc.mappingio.MappingReader;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how {@link AddonRemapper} picks the paths that tiny-remapper reads.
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
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "example/Main", null, "dep/Base", null);
        AddonRemapperTest.constructor(writer, "dep/Base");

        var run = writer.visitMethod(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
        run.visitCode();
        run.visitVarInsn(Opcodes.ALOAD, 0);
        run.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "example/Main", "greet", "()V", false);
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
