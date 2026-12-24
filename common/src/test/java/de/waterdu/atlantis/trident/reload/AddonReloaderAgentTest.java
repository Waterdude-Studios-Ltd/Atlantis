package de.waterdu.atlantis.trident.reload;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentTest;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link AddonReloader#hotswap(String)} with real class redefinition. Runs with the Atlantis agent through the
 * {@code agentTest} task.
 */
@Tag("agent")
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class AddonReloaderAgentTest {

    private static final String HOTSWAP = "atlantis.trident.hotswap.enabled";
    private static final String JSON = "{\"id\": \"a\", \"version\": \"1.0.0\"}";
    private static final String CODE = "package a; public class %s { public static int version() { return %d; } }";

    /**
     * Fails if the agent cannot redefine classes, and turns hotswap on.
     */
    @BeforeEach
    void prepare() {
        assertThat(TridentInstrumentation.capabilities().canRedefine()).as("the Atlantis agent can redefine classes").isTrue();
        System.setProperty(HOTSWAP, "true");
    }

    /**
     * Turns hotswap off and removes the listener of the redefinitions.
     */
    @AfterEach
    void clear() {
        System.clearProperty(HOTSWAP);
        TridentRedefinitionListener.setCallback(null);
        TridentRedefinitionListener.uninstall();
    }

    /**
     * Checks that a hotswap gives a loaded class its new body, and that the redefinition counts as Trident's own.
     *
     * @param loader the test loader
     */
    @Test
    void aHotswapRedefinesALoadedClass(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "a.jar", JSON, AddonReloaderAgentTest.classes(1));
        TridentTest.bootstrap(loader);
        assertThat(AddonReloaderAgentTest.version("a.One")).isEqualTo(1);
        var external = new HashMap<String, Boolean>();
        TridentRedefinitionListener.install();
        TridentRedefinitionListener.setCallback(redefinition -> external.put(redefinition.className(), redefinition.external()));

        TridentTest.jar(loader, "a.jar", JSON, AddonReloaderAgentTest.classes(2));
        var result = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);

        assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
        assertThat(AddonReloaderAgentTest.version("a.One")).isEqualTo(2);
        assertThat(external).containsExactly(Map.entry("a.One", false));
        assertThat(loader.classSourceUpdates()).extracting(AddonContainer::generation).containsExactly(1, 2);
    }

    /**
     * Checks that a hotswap that the JVM refuses in the apply step changes nothing: the classes keep their old bodies,
     * the class source goes back to the old generation, and a later hotswap works.
     *
     * @param loader the test loader
     */
    @Test
    void aRefusedRedefinitionIsRolledBack(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "a.jar", JSON, AddonReloaderAgentTest.classes(1));
        TridentTest.bootstrap(loader);
        assertThat(AddonReloaderAgentTest.version("a.One")).isEqualTo(1);
        assertThat(AddonReloaderAgentTest.version("a.Two")).isEqualTo(1);
        var current = Trident.container("a");

        var broken = AddonReloaderAgentTest.classes(2);
        broken.put("a/Two.class", AddonReloaderAgentTest.withInvalidBody(broken.get("a/Two.class")));
        TridentTest.jar(loader, "a.jar", JSON, broken);
        var refused = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);

        assertThat(refused.success()).isFalse();
        assertThat(refused.messages().getLast()).contains("VerifyError");
        assertThat(AddonReloaderAgentTest.version("a.One")).isEqualTo(1);
        assertThat(AddonReloaderAgentTest.version("a.Two")).isEqualTo(1);
        assertThat(Trident.container("a")).isSameAs(current);
        assertThat(loader.classSourceUpdates().getLast()).isSameAs(current);
        assertThat(AddonRegistries.restartRequiredReason("a")).isNull();

        TridentTest.jar(loader, "a.jar", JSON, AddonReloaderAgentTest.classes(3));
        var result = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);

        assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
        assertThat(List.of(AddonReloaderAgentTest.version("a.One"), AddonReloaderAgentTest.version("a.Two"))).containsExactly(3, 3);
    }

    /**
     * Compiles the classes {@code a.One} and {@code a.Two}.
     *
     * @param version the value that their {@code version()} returns
     * @return the bytes of each class file, by entry name
     */
    private static Map<String, byte[]> classes(int version) throws Exception {
        return new HashMap<>(TridentTest.compile(Map.of("a.One", CODE.formatted("One", version), "a.Two", CODE.formatted("Two", version))));
    }

    /**
     * Calls {@code version()} of a class of the addon.
     *
     * @param className the binary name of the class
     * @return the version
     */
    private static int version(String className) throws Exception {
        return (int) Class.forName(className, true, Trident.classLoader()).getMethod("version").invoke(null);
    }

    /**
     * Makes {@code version()} return {@code null} as an {@code int}, which the verifier of the JVM refuses.
     *
     * @param bytes the bytes of the class
     * @return the bytes with the same members and an invalid body
     */
    private static byte[] withInvalidBody(byte[] bytes) {
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        var method = node.methods.stream().filter(candidate -> candidate.name.equals("version")).findFirst().orElseThrow();
        method.instructions.clear();
        method.localVariables = null;
        method.instructions.add(new InsnNode(Opcodes.ACONST_NULL));
        method.instructions.add(new InsnNode(Opcodes.IRETURN));
        method.maxStack = 1;

        var writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }
}
