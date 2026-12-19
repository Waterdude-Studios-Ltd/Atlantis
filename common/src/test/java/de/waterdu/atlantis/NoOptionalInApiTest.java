package de.waterdu.atlantis;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks that no public or protected signature of a public class in {@code de.waterdu.atlantis} mentions
 * {@link java.util.Optional}: a value that can be absent is {@code @Nullable}. The test reads the compiled classes of
 * {@code atlantis-common}, which is the API that addons compile against, with ASM. It reads the generic signature as
 * well as the descriptor, so a {@code Map<String, Optional<T>>} also counts.
 */
class NoOptionalInApiTest {

    private static final String OPTIONAL = "Ljava/util/Optional";
    private static final String PACKAGE = "de/waterdu/atlantis/";

    /**
     * Checks every class of the package.
     *
     * @throws IOException if a class file cannot be read
     * @throws URISyntaxException if the location of the classes is not a valid URI
     */
    @Test
    void noPublicOrProtectedSignatureMentionsOptional() throws IOException, URISyntaxException {
        var location = Path.of(Atlantis.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var found = new ArrayList<String>();
        var classes = 0;

        if (Files.isDirectory(location)) {
            classes = NoOptionalInApiTest.scan(location, found);
        } else {
            try (var jar = FileSystems.newFileSystem(location, Map.of())) {
                classes = NoOptionalInApiTest.scan(jar.getPath("/"), found);
            }
        }

        assertThat(classes).as("classes read from %s", location).isGreaterThan(500);
        assertThat(found).as("public or protected signatures that mention Optional").isEmpty();
    }

    /**
     * Reads each class file under {@code de/waterdu/atlantis} of a root.
     *
     * @param root the root of the classes
     * @param found receives a line for each signature that mentions {@code Optional}
     * @return the number of classes read
     * @throws IOException if a class file cannot be read
     */
    private static int scan(Path root, List<String> found) throws IOException {
        var directory = root.resolve(PACKAGE);
        List<Path> files;
        try (Stream<Path> walk = Files.walk(directory)) {
            files = walk.filter(file -> file.toString().endsWith(".class")).toList();
        }

        for (var file : files) {
            new ClassReader(Files.readAllBytes(file)).accept(new Checker(found), ClassReader.SKIP_CODE);
        }
        return files.size();
    }

    /**
     * @param access the access flags of a member or a class
     * @return {@code true} if code outside the package can see it
     */
    private static boolean isVisible(int access) {
        return (access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0 && (access & Opcodes.ACC_SYNTHETIC) == 0;
    }

    /**
     * @param descriptor the descriptor of a member
     * @param signature the generic signature of a member, or {@code null}
     * @return {@code true} if either mentions {@code Optional}
     */
    private static boolean mentionsOptional(String descriptor, String signature) {
        return descriptor.contains(OPTIONAL) || (signature != null && signature.contains(OPTIONAL));
    }

    /**
     * Collects the visible members of a visible class that mention {@code Optional}.
     */
    private static final class Checker extends ClassVisitor {

        private final List<String> found;
        private String name = "";
        private boolean visible;

        /**
         * Creates the checker.
         *
         * @param found receives a line for each signature that mentions {@code Optional}
         */
        private Checker(List<String> found) {
            super(Opcodes.ASM9);
            this.found = found;
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            this.name = name;
            this.visible = NoOptionalInApiTest.isVisible(access);
        }

        @Override
        public void visitInnerClass(String name, String outerName, String innerName, int access) {
            if (name.equals(this.name)) {
                this.visible = NoOptionalInApiTest.isVisible(access) && innerName != null;
            }
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            if (this.visible && NoOptionalInApiTest.isVisible(access) && NoOptionalInApiTest.mentionsOptional(descriptor, signature)) {
                this.found.add(this.name.replace('/', '.') + "#" + name + " : " + (signature != null ? signature : descriptor));
            }
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
            var bridge = (access & Opcodes.ACC_BRIDGE) != 0;
            if (this.visible && !bridge && NoOptionalInApiTest.isVisible(access) && NoOptionalInApiTest.mentionsOptional(descriptor, signature)) {
                this.found.add(this.name.replace('/', '.') + "#" + name + " " + (signature != null ? signature : descriptor));
            }
            return null;
        }
    }
}
