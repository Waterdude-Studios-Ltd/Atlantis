package de.waterdu.atlantis.mod;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;

import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks that a dedicated server can never load a class of {@code de.waterdu.atlantis.client} through common code.
 * Only the classes of that package and the client mixins of {@code atlantis.mixins.json} may name a type of it, in a
 * descriptor, a signature, an annotation or a method body. The test reads the compiled main classes of common.
 */
class ClientPackageIsolationTest {

    private static final String CLIENT_PACKAGE = "de/waterdu/atlantis/client/";
    private static final String MIXIN_CONFIG = "atlantis.mixins.json";
    private static final int UTF8_TAG = 1;

    /**
     * Checks that no class outside the client package and the client mixins names a type of the client package.
     *
     * @throws IOException if a class file cannot be read
     * @throws URISyntaxException if the location of the main classes is not a valid path
     */
    @Test
    void onlyClientCodeNamesTheClientPackage() throws IOException, URISyntaxException {
        var root = ClientPackageIsolationTest.mainClasses();
        var allowed = ClientPackageIsolationTest.clientMixins();
        var offenders = new TreeSet<String>();

        try (var files = Files.walk(root)) {
            for (var file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                var name = root.relativize(file).toString().replace(file.getFileSystem().getSeparator(), "/").replace(".class", "");
                if (name.startsWith(CLIENT_PACKAGE) || allowed.contains(ClientPackageIsolationTest.outerName(name))) {
                    continue;
                }

                for (var reference : ClientPackageIsolationTest.references(Files.readAllBytes(file))) {
                    offenders.add(name + " -> " + reference);
                }
            }
        }

        assertThat(offenders).as("classes that a dedicated server can load name a client type").isEmpty();
    }

    /**
     * Finds the folder of the compiled main classes of common.
     *
     * @return the folder
     * @throws URISyntaxException if the location is not a valid path
     */
    private static Path mainClasses() throws URISyntaxException {
        var location = Objects.requireNonNull(Mods.class.getResource("Mods.class"), "Mods.class is not on the class path");
        assertThat(location.getProtocol()).as("the main classes of common are a folder").isEqualTo("file");

        var file = Path.of(location.toURI());
        return file.getParent().getParent().getParent().getParent().getParent();
    }

    /**
     * Reads the client mixins of {@value #MIXIN_CONFIG}.
     *
     * @return the internal names of the client mixins
     * @throws IOException if the config cannot be read
     */
    private static Set<String> clientMixins() throws IOException {
        try (var stream = Objects.requireNonNull(ClientPackageIsolationTest.class.getClassLoader().getResourceAsStream(MIXIN_CONFIG), MIXIN_CONFIG + " is not on the class path")) {
            var config = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            var prefix = config.get("package").getAsString().replace('.', '/') + "/";
            var names = new HashSet<String>();
            config.getAsJsonArray("client").forEach(entry -> names.add(prefix + entry.getAsString().replace('.', '/')));

            return names;
        }
    }

    /**
     * Gives the name of the top-level class of a class.
     *
     * @param name the internal name of the class
     * @return the internal name without the part from the first {@code $}
     */
    private static String outerName(String name) {
        var nested = name.indexOf('$');
        return nested < 0 ? name : name.substring(0, nested);
    }

    /**
     * Collects the texts of the constant pool of a class that name a type of the client package. Each type that a
     * class names, in a descriptor, a signature, an annotation or an instruction, is in such a text.
     *
     * @param bytes the class file
     * @return the texts
     */
    private static Set<String> references(byte[] bytes) {
        var reader = new ClassReader(bytes);
        var names = new HashSet<String>();
        for (var index = 1; index < reader.getItemCount(); index++) {
            var offset = reader.getItem(index);
            if (offset <= 0 || bytes[offset - 1] != UTF8_TAG) {
                continue;
            }

            var text = new String(bytes, offset + 2, reader.readUnsignedShort(offset), StandardCharsets.ISO_8859_1);
            if (text.contains(CLIENT_PACKAGE)) {
                names.add(text);
            }
        }

        return names;
    }
}
