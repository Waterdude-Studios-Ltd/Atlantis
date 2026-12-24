package de.waterdu.atlantis.trident.reload;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Compares the verdict of {@link AddonDiff} with a real redefinition on the running JVM: a change that it classes as
 * body-only must redefine, and a change that it classes as a schema change must be refused by a stock JVM. Runs with
 * the Atlantis agent through the {@code agentTest} task.
 */
@Tag("agent")
class AddonDiffAgentTest {

    private static int serial;

    /**
     * Fails if the agent is not loaded, or if the JVM allows schema changes. The {@code agentTest} task gives the
     * agent, so a missing one is a fault of Atlantis or of the build.
     */
    @BeforeEach
    void requireStockRedefinition() {
        var capabilities = TridentInstrumentation.capabilities();
        assertThat(capabilities.canRedefine()).as("the Atlantis agent can redefine classes").isTrue();
        assertThat(capabilities.enhancedRedefinition()).as("the JVM allows schema changes").isFalse();
    }

    /**
     * Checks that a changed method body is body-only and redefines.
     */
    @Test
    void aBodyChangeRedefines() {
        AddonDiffAgentTest.check(false, writer -> AddonDiffAgentTest.method(writer, 1), writer -> AddonDiffAgentTest.method(writer, 2));
    }

    /**
     * Checks that a swap of two fields is a schema change and is refused.
     */
    @Test
    void aFieldSwapIsRefused() {
        AddonDiffAgentTest.check(true, writer -> AddonDiffAgentTest.fields(writer, "a", "b"), writer -> AddonDiffAgentTest.fields(writer, "b", "a"));
    }

    /**
     * Checks that a swap of two interfaces is a schema change and is refused.
     */
    @Test
    void anInterfaceSwapIsRefused() {
        AddonDiffAgentTest.check(true, List.of("java/lang/Runnable", "java/io/Serializable"), List.of("java/io/Serializable", "java/lang/Runnable"), writer -> {}, writer -> {});
    }

    /**
     * Checks that an added method is a schema change and is refused.
     */
    @Test
    void anAddedMethodIsRefused() {
        AddonDiffAgentTest.check(true, writer -> AddonDiffAgentTest.method(writer, 1), writer -> {
            AddonDiffAgentTest.method(writer, 1);
            var added = writer.visitMethod(Opcodes.ACC_PUBLIC, "added", "()V", null, null);
            added.visitCode();
            added.visitInsn(Opcodes.RETURN);
            added.visitMaxs(0, 0);
            added.visitEnd();
        });
    }

    /**
     * Checks a change of one class against {@link AddonDiff} and the JVM.
     *
     * @param schema {@code true} if the change must be a schema change that the JVM refuses
     * @param first writes the members of the first version
     * @param second writes the members of the second version
     */
    private static void check(boolean schema, Consumer<ClassWriter> first, Consumer<ClassWriter> second) {
        AddonDiffAgentTest.check(schema, List.of(), List.of(), first, second);
    }

    /**
     * Checks a change of one class against {@link AddonDiff} and the JVM.
     *
     * @param schema {@code true} if the change must be a schema change that the JVM refuses
     * @param firstInterfaces the interfaces of the first version
     * @param secondInterfaces the interfaces of the second version
     * @param first writes the members of the first version
     * @param second writes the members of the second version
     */
    private static void check(boolean schema, List<String> firstInterfaces, List<String> secondInterfaces, Consumer<ClassWriter> first, Consumer<ClassWriter> second) {
        var name = "agenttest/Sample" + (++serial);
        var oldBytes = AddonDiffAgentTest.generate(name, firstInterfaces, first);
        var newBytes = AddonDiffAgentTest.generate(name, secondInterfaces, second);
        var binary = name.replace('/', '.');

        var change = AddonDiff.compute(Map.of(binary, oldBytes), Map.of(binary, newBytes)).changed().get(binary);
        var loaded = new SingleClassLoader(binary, oldBytes).load();
        var result = TridentInstrumentation.redefine(Map.of(loaded, newBytes));

        assertThat(change.kind()).isEqualTo(schema ? AddonDiff.ClassChange.Kind.SCHEMA : AddonDiff.ClassChange.Kind.BODY_ONLY);
        assertThat(result.success()).as(result.message()).isEqualTo(!schema);
    }

    /**
     * Generates a public class with a default constructor.
     *
     * @param name the internal name of the class
     * @param interfaces the internal names of the interfaces
     * @param members writes the other members
     * @return the bytes of the class
     */
    private static byte[] generate(String name, List<String> interfaces, Consumer<ClassWriter> members) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | (interfaces.isEmpty() ? 0 : Opcodes.ACC_ABSTRACT), name, null, "java/lang/Object", interfaces.toArray(String[]::new));
        var constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(0, 0);
        constructor.visitEnd();
        members.accept(writer);
        writer.visitEnd();

        return writer.toByteArray();
    }

    /**
     * Writes a method {@code value()I} that returns the constant.
     *
     * @param writer the class writer
     * @param constant the value to return
     */
    private static void method(ClassWriter writer, int constant) {
        var method = writer.visitMethod(Opcodes.ACC_PUBLIC, "value", "()I", null, null);
        method.visitCode();
        method.visitLdcInsn(constant);
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
    }

    /**
     * Writes two private {@code int} fields in the given order.
     *
     * @param writer the class writer
     * @param first the name of the first field
     * @param second the name of the second field
     */
    private static void fields(ClassWriter writer, String first, String second) {
        writer.visitField(Opcodes.ACC_PRIVATE, first, "I", null, null).visitEnd();
        writer.visitField(Opcodes.ACC_PRIVATE, second, "I", null, null).visitEnd();
    }

    /**
     * Defines one class from bytes.
     */
    private static final class SingleClassLoader extends ClassLoader {

        private final String name;
        private final byte[] bytes;

        /**
         * Creates the loader.
         *
         * @param name the binary name of the class
         * @param bytes the bytes of the class
         */
        private SingleClassLoader(String name, byte[] bytes) {
            super(AddonDiffAgentTest.class.getClassLoader());
            this.name = name;
            this.bytes = bytes;
        }

        /**
         * Defines the class.
         *
         * @return the class
         */
        Class<?> load() {
            return this.defineClass(this.name, this.bytes, 0, this.bytes.length);
        }
    }
}
