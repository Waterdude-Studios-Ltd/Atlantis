package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.network.internal.handshake.Hello;
import de.waterdu.atlantis.test.AddonClasses;
import example.synced.JavaDeclarations;
import example.synced.JavaRefusals;
import example.synced.KotlinDeclarations;
import example.synced.KotlinHelper;
import example.synced.KotlinInlineCall;
import example.synced.KotlinSameName;
import example.synced.KotlinTwoTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.Attribute;
import org.objectweb.asm.ByteVector;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.analysis.Analyzer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import javax.tools.ToolProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link SyncedScan} on the examples in {@code addon-gradle/src/syncedExamples}. The tests of the addon plugin
 * run the build check on the same examples, so the build and the runtime accept the same declarations.
 */
class SyncedScanTest {

    private static final String SOURCE = "common/src/main/java/de/waterdu/atlantis/network/internal/SyncedScan.java";

    /**
     * Checks that the scan reads each way to declare in Java.
     */
    @Test
    void readsJavaDeclarations() {
        var result = SyncedScanTest.scan(JavaDeclarations.class);

        assertThat(result.skipped()).isEmpty();
        assertThat(result.declarations().values()).containsExactlyInAnyOrder(
                new SyncedScan.Declaration("points", true, "java.lang.Integer"),
                new SyncedScan.Declaration("season", false, "java.lang.String"),
                new SyncedScan.Declaration("constant", false, "java.lang.Integer"),
                new SyncedScan.Declaration("path/to.a-value_1", false, "java.lang.Long"),
                new SyncedScan.Declaration("nested_class", false, "java.lang.String"),
                new SyncedScan.Declaration("nested_class_player", true, "java.lang.String"),
                new SyncedScan.Declaration("local", false, "java.lang.String"),
                new SyncedScan.Declaration("assigned", false, "java.lang.String"),
                new SyncedScan.Declaration("in_java_lambda", false, "java.lang.String")
        );
    }

    /**
     * Checks that the scan reads each way to declare in Kotlin, and gives no problem for the own code of the inline
     * functions, whose names and types come from the calls.
     *
     * @throws ClassNotFoundException if the class of the top-level function is missing
     */
    @Test
    void readsKotlinDeclarations() throws ClassNotFoundException {
        var result = SyncedScanTest.scan(KotlinDeclarations.class, Class.forName("example.synced.KotlinDeclarationsKt"));

        assertThat(result.skipped()).isEmpty();
        assertThat(result.declarations().values()).containsExactlyInAnyOrder(
                new SyncedScan.Declaration("points", true, "java.lang.Integer"),
                new SyncedScan.Declaration("season", false, "java.lang.String"),
                new SyncedScan.Declaration("inlined", false, "java.lang.Integer"),
                new SyncedScan.Declaration("by_default", false, "java.lang.Integer"),
                new SyncedScan.Declaration("reified", false, "java.lang.String"),
                new SyncedScan.Declaration("reified_name", true, "java.lang.String"),
                new SyncedScan.Declaration("reified_box", false, "java.lang.Integer"),
                new SyncedScan.Declaration("reified_name_box", true, "java.lang.Integer"),
                new SyncedScan.Declaration("overloads", false, "java.lang.Integer"),
                new SyncedScan.Declaration("suspend", false, "java.lang.Integer"),
                new SyncedScan.Declaration("in_module", false, "java.lang.Integer"),
                new SyncedScan.Declaration("jvm_name", false, "java.lang.Integer"),
                new SyncedScan.Declaration("private", false, "java.lang.Integer"),
                new SyncedScan.Declaration("top_level", false, "java.lang.Integer"),
                new SyncedScan.Declaration("in_lambda", false, "java.lang.Integer"),
                new SyncedScan.Declaration("in_try", false, "java.lang.String")
        );
    }

    /**
     * Checks that the scan reads the same declarations if the jar of the addon has the Kotlin standard library in another
     * package, so that the calls of it have another owner.
     */
    @Test
    void aMovedKotlinLibraryChangesNothing() {
        var bytes = AddonClasses.source("synced", KotlinDeclarations.class).classBytes(KotlinDeclarations.class.getName());
        var moved = new String(bytes, StandardCharsets.ISO_8859_1).replace("kotlin/jvm/", "shadow/jvm/").getBytes(StandardCharsets.ISO_8859_1);

        assertThat(moved).isNotEqualTo(bytes);

        var result = SyncedScan.scan(name -> moved, List.of(KotlinDeclarations.class.getName()));

        assertThat(result).isEqualTo(SyncedScanTest.scan(KotlinDeclarations.class));
    }

    /**
     * Checks that the scan skips each declaration that it cannot read, with the place in the source.
     *
     * @param type the class of the example
     */
    @ParameterizedTest
    @ValueSource(classes = {
            JavaRefusals.NameParameter.class, JavaRefusals.TwoNames.class, JavaRefusals.DefaultName.class, JavaRefusals.InvalidName.class,
            JavaRefusals.TypeParameter.class, JavaRefusals.ArrayType.class, JavaRefusals.MethodReference.class, KotlinHelper.class, KotlinInlineCall.class,
            KotlinSameName.class
    })
    void skipsWhatItCannotRead(Class<?> type) {
        var result = SyncedScanTest.scan(type);

        assertThat(result.declarations()).isEmpty();
        assertThat(result.skipped()).singleElement().asString().matches(type.getName().replace("$", "\\$") + "\\.declare \\(\\w+\\.(java|kt):\\d+\\) declares .*");
    }

    /**
     * Checks that two types of one name make the scan fail.
     */
    @Test
    void twoTypesOfOneNameFail() {
        assertThatThrownBy(() -> SyncedScanTest.scan(JavaRefusals.TwoTypes.class)).isInstanceOf(SyncedScan.ScanException.class).hasMessageContaining("twice in different ways");
        assertThatThrownBy(() -> SyncedScanTest.scan(KotlinTwoTypes.class)).isInstanceOf(SyncedScan.ScanException.class)
                .hasMessageContaining("typed in different ways: global java.lang.Integer and global java.lang.String");
    }

    /**
     * Checks that the limits and the rule for names, which the scan repeats because the addon plugin has no Minecraft
     * classes, are those of the messages and of Minecraft.
     */
    @Test
    void theRulesForNamesAreThoseOfTheRuntime() {
        assertThat(SyncedScan.MAX_ID_LENGTH).isEqualTo(MessageRegistry.MAX_ID_LENGTH);
        assertThat(SyncedScan.MAX_NAME_LENGTH).isEqualTo(MessageRegistry.MAX_ID_LENGTH - Hello.MAX_ID_LENGTH - 1);
        assertThat(SyncedScan.isValidPath("")).isEqualTo(ResourceLocation.isValidPath(""));
        for (var character = Character.MIN_VALUE; character < Character.MAX_VALUE; character++) {
            var name = "a" + character;
            assertThat(SyncedScan.isValidPath(name)).as("character %d", (int) character).isEqualTo(ResourceLocation.isValidPath(name));
        }
    }

    /**
     * Checks that the source of the scan compiles with only the JDK, ASM and jspecify, because the addon plugin compiles
     * it without Atlantis and Minecraft.
     *
     * @param output the folder for the classes
     * @throws URISyntaxException if the place of a library is not a valid path
     */
    @Test
    void theScanNeedsOnlyAsm(@TempDir Path output) throws URISyntaxException {
        var libraries = new TreeSet<String>();
        for (var type : List.of(ClassReader.class, ClassNode.class, Analyzer.class, Nullable.class)) {
            libraries.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        }

        var folder = Path.of("").toAbsolutePath();
        while (folder != null && !Files.isRegularFile(folder.resolve(SOURCE))) {
            folder = folder.getParent();
        }

        assertThat(folder).as("the folder of the project").isNotNull();
        var errors = new ByteArrayOutputStream();
        var result = ToolProvider.getSystemJavaCompiler().run(null, null, errors, "-proc:none", "-implicit:none", "-sourcepath", output.toString(),
                "-classpath", String.join(File.pathSeparator, libraries), "-d", output.toString(), folder.resolve(SOURCE).toString());

        assertThat(result).as(errors.toString(StandardCharsets.UTF_8)).isZero();
    }

    /**
     * Checks that {@code get} and {@code set} are methods of the nested classes of {@link Synced}. {@code SyncedServerCalls} of
     * the addon plugin finds them by these names in client code, and its tests use a stub of {@link Synced}.
     *
     * @throws NoSuchMethodException if a method is missing or has other parameters
     */
    @Test
    void theServerMethodsAreWhereTheAddonPluginLooks() throws NoSuchMethodException {
        assertThat(Synced.Global.class.getDeclaredMethod("get")).isNotNull();
        assertThat(Synced.Global.class.getDeclaredMethod("set", Object.class)).isNotNull();
        assertThat(Synced.PerPlayer.class.getDeclaredMethod("get", ServerPlayer.class)).isNotNull();
        assertThat(Synced.PerPlayer.class.getDeclaredMethod("set", ServerPlayer.class, Object.class)).isNotNull();
        assertThat(Synced.class.getName()).isEqualTo("de.waterdu.atlantis.network.Synced");
    }

    /**
     * Checks that a class with broken debug information, as an obfuscator can write it, keeps its declarations.
     */
    @Test
    void brokenDebugInformationKeepsTheDeclarations() {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "broken/Main", null, "java/lang/Object", null);
        var method = writer.visitMethod(Opcodes.ACC_STATIC, "setup", "()V", null, null);
        method.visitCode();
        method.visitLdcInsn("points");
        method.visitLdcInsn(Type.getType(String.class));
        method.visitLdcInsn("");
        method.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(Synced.class), "global",
                "(Ljava/lang/String;Ljava/lang/Class;Ljava/lang/Object;)" + Type.getDescriptor(Synced.Global.class), false);
        method.visitInsn(Opcodes.POP);
        method.visitInsn(Opcodes.RETURN);
        method.visitAttribute(new BrokenVariables());
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        var bytes = writer.toByteArray();

        assertThatThrownBy(() -> new ClassReader(bytes).accept(new ClassNode(), ClassReader.SKIP_FRAMES)).isInstanceOf(RuntimeException.class);

        var result = SyncedScan.scan(name -> bytes, List.of("broken.Main"));

        assertThat(result.skipped()).isEmpty();
        assertThat(result.declarations()).containsOnlyKeys("points");
    }

    /**
     * Scans classes.
     *
     * @param classes the classes
     * @return the result
     */
    private static SyncedScan.Result scan(Class<?>... classes) {
        return SyncedScan.scan(AddonClasses.source("synced", classes)::classBytes, Arrays.stream(classes).map(Class::getName).toList());
    }

    /**
     * A table of local variables with one variable that starts after the end of the code.
     */
    private static final class BrokenVariables extends Attribute {

        /**
         * Creates the table.
         */
        private BrokenVariables() {
            super("LocalVariableTable");
        }

        /**
         * @return {@code true}, because the table belongs to the code of a method
         */
        @Override
        public boolean isCodeAttribute() {
            return true;
        }

        /**
         * Writes one variable.
         *
         * @param classWriter the writer of the class
         * @param code the code of the method
         * @param codeLength the length of the code
         * @param maxStack the size of the stack
         * @param maxLocals the number of local variables
         * @return the table
         */
        @Override
        protected ByteVector write(ClassWriter classWriter, byte[] code, int codeLength, int maxStack, int maxLocals) {
            return new ByteVector().putShort(1).putShort(60000).putShort(1).putShort(1).putShort(1).putShort(0);
        }
    }
}
