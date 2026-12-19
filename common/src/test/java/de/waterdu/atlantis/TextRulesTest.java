package de.waterdu.atlantis;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks that the code of Atlantis styles text with tags, as style guide §7 tells addons: no class of
 * {@code de.waterdu.atlantis} uses {@code ChatFormatting}, and no string in the code holds a legacy code such as
 * {@code &c}, {@code &#ff0000} or {@code §c}. The text compiler and its helpers are the exception, because they read
 * the legacy codes of owners' files: {@code TextUtils}, {@code Text}, {@code Colors} and the {@code adventure} package.
 * The test reads the compiled classes of {@code atlantis-common} with ASM, so a string that the compiler joins, such as
 * {@code "&c" + name}, counts too.
 */
class TextRulesTest {

    private static final String PACKAGE = "de/waterdu/atlantis/";
    private static final String CHAT_FORMATTING = "net/minecraft/ChatFormatting";
    private static final List<String> COMPILER = List.of(
            PACKAGE + "util/text/TextUtils",
            PACKAGE + "util/text/Text",
            PACKAGE + "util/text/Colors",
            PACKAGE + "util/text/adventure/"
    );
    private static final Pattern LEGACY_CODE = Pattern.compile("§|&[0-9a-fk-orA-FK-OR#]");

    /**
     * Checks every class of the package.
     *
     * @throws IOException if a class file cannot be read
     * @throws URISyntaxException if the location of the classes is not a valid URI
     */
    @Test
    void theCodeStylesTextWithTags() throws IOException, URISyntaxException {
        var location = Path.of(Atlantis.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var found = new ArrayList<String>();
        int classes;

        if (Files.isDirectory(location)) {
            classes = TextRulesTest.scan(location, found);
        } else {
            try (var jar = FileSystems.newFileSystem(location, Map.of())) {
                classes = TextRulesTest.scan(jar.getPath("/"), found);
            }
        }

        assertThat(classes).as("classes read from %s", location).isGreaterThan(500);
        assertThat(found).as("uses of ChatFormatting and legacy codes outside the text compiler").isEmpty();
    }

    /**
     * Checks that the pattern finds the legacy codes, and not text that only looks like one.
     */
    @Test
    void thePatternFindsLegacyCodes() {
        assertThat(List.of("&cRed", "&#ff0000Red", "&lBold", "§7Gray", "&RReset")).allMatch(text -> LEGACY_CODE.matcher(text).find());
        assertThat(List.of("<red>Red", "Tom & Jerry", "&&", "a&z", "%player%")).noneMatch(text -> LEGACY_CODE.matcher(text).find());
    }

    /**
     * Reads each class file under {@code de/waterdu/atlantis} of a root, except the text compiler.
     *
     * @param root the root of the classes
     * @param found receives a line for each use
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
            var bytes = Files.readAllBytes(file);
            var reader = new ClassReader(bytes);
            if (TextRulesTest.isCompiler(reader.getClassName())) {
                continue;
            }

            if (new String(bytes, StandardCharsets.ISO_8859_1).contains(CHAT_FORMATTING)) {
                found.add(reader.getClassName().replace('/', '.') + " uses ChatFormatting");
            }

            reader.accept(new Checker(reader.getClassName(), found), 0);
        }

        return files.size();
    }

    /**
     * @param name the internal name of a class
     * @return {@code true} if the class belongs to the text compiler, which reads legacy codes
     */
    private static boolean isCompiler(String name) {
        for (var prefix : COMPILER) {
            if (name.equals(prefix) || name.startsWith(prefix.endsWith("/") ? prefix : prefix + "$")) {
                return true;
            }
        }

        return false;
    }

    /**
     * Adds a line if a string constant holds a legacy code.
     *
     * @param owner the internal name of the class
     * @param value a constant of the class
     * @param found receives a line for each use
     */
    private static void check(String owner, Object value, List<String> found) {
        if (value instanceof String text && LEGACY_CODE.matcher(text).find()) {
            found.add(owner.replace('/', '.') + " has the legacy code in \"" + text + "\"");
        }
    }

    /**
     * Checks the string constants of the fields and the code of a class, and the recipes of joined strings.
     */
    private static final class Checker extends ClassVisitor {

        private final String owner;
        private final List<String> found;

        /**
         * Creates the checker.
         *
         * @param owner the internal name of the class
         * @param found receives a line for each use
         */
        private Checker(String owner, List<String> found) {
            super(Opcodes.ASM9);
            this.owner = owner;
            this.found = found;
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            TextRulesTest.check(this.owner, value, this.found);
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public void visitLdcInsn(Object value) {
                    TextRulesTest.check(Checker.this.owner, value, Checker.this.found);
                }

                @Override
                public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... arguments) {
                    for (var argument : arguments) {
                        TextRulesTest.check(Checker.this.owner, argument, Checker.this.found);
                    }
                }
            };
        }
    }
}
