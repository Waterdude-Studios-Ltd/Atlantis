package de.waterdu.atlantis.trident.validation;

import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonMetadata;
import de.waterdu.atlantis.trident.addon.AddonSource;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Attribute;
import org.objectweb.asm.ByteVector;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link AddonClientApi} finds the types of the client package of Atlantis in class files.
 */
class AddonClientApiTest {

    private static final String DELEGATE = "de/waterdu/atlantis/client/ClientDelegate";

    /**
     * Checks that a type is found in a method body, a descriptor, a generic signature and an annotation, also a type
     * of a subpackage and a nested type.
     */
    @Test
    void eachUseOfAClientTypeIsFound() {
        var body = AddonClientApiTest.type("a/Body", writer -> {
            var method = writer.visitMethod(Opcodes.ACC_STATIC, "run", "()V", null, null);
            method.visitCode();
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "de/waterdu/atlantis/client/keybind/KeyBindings", "register", "()V", false);
            method.visitInsn(Opcodes.RETURN);
            method.visitMaxs(0, 0);
            method.visitEnd();
        });
        var descriptor = AddonClientApiTest.type("a/Descriptor", writer -> writer.visitField(0, "event", "Lde/waterdu/atlantis/client/event/UClientEvent$Key;", null, null));
        var signature = AddonClientApiTest.type("a/Signature", writer -> writer.visitField(0, "list", "Ljava/util/List;", "Ljava/util/List<L" + DELEGATE + ";>;", null));
        var annotation = AddonClientApiTest.type("a/Annotated", writer -> writer.visitAnnotation("L" + DELEGATE + ";", false).visitEnd());

        assertThat(AddonClientApi.clientTypes(body)).containsExactly("de.waterdu.atlantis.client.keybind.KeyBindings");
        assertThat(AddonClientApi.clientTypes(descriptor)).containsExactly("de.waterdu.atlantis.client.event.UClientEvent$Key");
        assertThat(AddonClientApi.clientTypes(signature)).containsExactly("de.waterdu.atlantis.client.ClientDelegate");
        assertThat(AddonClientApi.clientTypes(annotation)).containsExactly("de.waterdu.atlantis.client.ClientDelegate");
    }

    /**
     * Checks that other names are no use of the client package: a package that only starts with the same letters, the
     * {@code @Addon.Client} annotation, a dotted name in a string, and a name outside the constant pool.
     */
    @Test
    void otherNamesAreNotAUse() {
        var bytes = AddonClientApiTest.type("a/Main", writer -> {
            writer.visitField(0, "other", "Lde/waterdu/atlantis/clients/Thing;", null, null);
            writer.visitAnnotation("Lde/waterdu/atlantis/trident/Addon$Client;", true).visitEnd();
            writer.visitField(Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "text", "Ljava/lang/String;", null, "de.waterdu.atlantis.client.ClientMods");
            writer.visitAttribute(new RawAttribute(DELEGATE));
        });

        assertThat(new String(bytes, StandardCharsets.ISO_8859_1)).contains(DELEGATE);
        assertThat(AddonClientApi.clientTypes(bytes)).isEmpty();
    }

    /**
     * Checks that a class that names the package but that ASM cannot read counts as a use, and that an unreadable class
     * without the name does not.
     */
    @Test
    void anUnreadableClassThatNamesThePackageIsAUse() {
        assertThat(AddonClientApi.clientTypes(("broken " + DELEGATE).getBytes(StandardCharsets.UTF_8))).containsExactly("de.waterdu.atlantis.client");
        assertThat(AddonClientApi.clientTypes("broken".getBytes(StandardCharsets.UTF_8))).isEmpty();
    }

    /**
     * Checks that the check reads the classes of the source, also one that the scan did not find, that it leaves out
     * the client classes, nested ones too, and that the problem shows only the first classes.
     */
    @Test
    void theProblemNamesTheClassesOfTheSource() {
        var entries = new HashMap<String, byte[]>();
        for (var name : new String[]{"a/client/Hud", "a/client/Hud$1", "a/C1", "a/C2", "a/C3", "a/C4", "a/C5", "a/C6", "a/C7"}) {
            entries.put(name + ".class", AddonClientApiTest.type(name, writer -> writer.visitField(0, "delegate", "L" + DELEGATE + ";", null, null)));
        }

        var metadata = AddonMetadata.parse("{\"id\": \"a\", \"version\": \"1.0.0\"}");
        var source = AddonSource.ofEntries(Path.of("a.jar"), entries, 1);
        var all = new AddonContainer(metadata, source.paths(), null, source, Set.of(), Map.of(), Set.of(), Set.of("a.client.Hud", "a.client.Hud$1"));
        var clean = new AddonContainer(metadata, source.paths(), null, source, Set.of(), Map.of(), Set.of(), source.classNames());

        assertThat(String.valueOf(AddonClientApi.problem(all, true, true))).startsWith("a.C1 names de.waterdu.atlantis.client.ClientDelegate; a.C2 names")
                .contains("a.C5 names de.waterdu.atlantis.client.ClientDelegate (and 2 more), which")
                .doesNotContain("a.C6", "a.client.Hud")
                .endsWith("; move the code to src/client");
        assertThat(AddonClientApi.problem(clean, true, true)).isNull();
    }

    /**
     * Makes a class.
     *
     * @param name the internal name of the class
     * @param content adds the members of the class
     * @return the class file
     */
    private static byte[] type(String name, Consumer<ClassWriter> content) {
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        content.accept(writer);
        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * An attribute whose content is a text, as the debug attributes of other compilers have. The text is not in the
     * constant pool.
     */
    private static final class RawAttribute extends Attribute {

        private final String text;

        /**
         * Creates the attribute.
         *
         * @param text the content
         */
        private RawAttribute(String text) {
            super("SourceDebugExtensionTest");
            this.text = text;
        }

        /**
         * Gives the bytes of the text.
         *
         * @param classWriter the class
         * @param code not used
         * @param codeLength not used
         * @param maxStack not used
         * @param maxLocals not used
         * @return the bytes
         */
        @Override
        protected ByteVector write(ClassWriter classWriter, byte[] code, int codeLength, int maxStack, int maxLocals) {
            var bytes = this.text.getBytes(StandardCharsets.UTF_8);
            return new ByteVector().putByteArray(bytes, 0, bytes.length);
        }
    }
}
