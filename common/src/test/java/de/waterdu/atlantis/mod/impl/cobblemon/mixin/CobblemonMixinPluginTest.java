package de.waterdu.atlantis.mod.impl.cobblemon.mixin;

import com.google.gson.JsonParser;
import de.waterdu.atlantis.mod.impl.cobblemon.mixin.CobblemonMixinPlugin.ClassSource;
import de.waterdu.atlantis.mod.impl.cobblemon.mixin.CobblemonMixinPlugin.State;
import de.waterdu.atlantis.test.LogCapture;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.function.Consumer;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests {@link CobblemonMixinPlugin}, also with the code of the Cobblemon jars that Atlantis builds against.
 */
class CobblemonMixinPluginTest {

    private static final String PACKAGE = "de.waterdu.atlantis.mixin.cobblemon.";
    private static final Map<String, String> TARGETS = Map.of(
            "MixinPokemonEntity", "com.cobblemon.mod.common.entity.pokemon.PokemonEntity",
            "MixinPickUpItemTask", "com.cobblemon.mod.common.entity.pokemon.ai.tasks.PickUpItemTask"
    );

    /**
     * Checks that each mixin of the config has a table with its target.
     *
     * @throws IOException if the config cannot be read
     */
    @Test
    void theTableHasEachMixinOfTheConfig() throws IOException {
        try (var stream = CobblemonMixinPluginTest.class.getResourceAsStream("/atlantis.cobblemon.mixins.json")) {
            assertNotNull(stream, "atlantis.cobblemon.mixins.json");
            var config = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            var mixins = new HashSet<String>();
            config.getAsJsonArray("mixins").forEach(mixin -> mixins.add(mixin.getAsString()));

            assertEquals(HeldItemMethods.CHANGES.keySet(), mixins);
            assertEquals(TARGETS.keySet(), mixins);
            TARGETS.forEach((mixin, target) -> assertEquals(target, HeldItemMethods.CHANGES.get(mixin).target().owner()));
            assertEquals(PACKAGE, config.get("package").getAsString() + ".");
            assertEquals(CobblemonMixinPlugin.class.getName(), config.get("plugin").getAsString());
        }
    }

    /**
     * Checks that a game without Cobblemon applies no mixin and logs nothing.
     */
    @Test
    void withoutCobblemonNothingChanged() {
        var states = CobblemonMixinPlugin.checkAll(CobblemonMixinPluginTest::missing);
        try (var log = LogCapture.atlantis()) {
            TARGETS.forEach((mixin, target) -> {
                assertEquals(State.ABSENT, states.get(mixin));
                assertFalse(CobblemonMixinPlugin.accept(target, mixin, states.get(mixin)));
            });

            assertTrue(log.events(Level.WARN).isEmpty(), () -> log.events(Level.WARN).toString());
        }
    }

    /**
     * Checks that a Cobblemon without the class of a mixin changed, and that this logs one warning for each mixin.
     */
    @Test
    void aMissingTargetIsAChange() {
        var states = CobblemonMixinPlugin.checkAll(name -> name.equals(CobblemonMixinPlugin.COBBLEMON) ? new ClassNode() : CobblemonMixinPluginTest.missing(name));
        try (var log = LogCapture.atlantis()) {
            for (var attempt = 0; attempt < 2; attempt++) {
                TARGETS.forEach((mixin, target) -> {
                    assertEquals(State.CHANGED, states.get(mixin));
                    assertFalse(CobblemonMixinPlugin.accept(target, mixin, states.get(mixin)));
                });
            }

            var messages = log.events(Level.WARN).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
            assertEquals(TARGETS.size(), messages.size(), messages::toString);
            TARGETS.values().forEach(target -> assertEquals(1, messages.stream().filter(message -> message.contains("(" + target + ")")).count(), target));
        }
    }

    /**
     * Checks that a class that cannot be read counts as a change, because Cobblemon can be there.
     */
    @Test
    void aFailedReadIsAChange() {
        HeldItemMethods.CHANGES.values().forEach(change -> {
            assertEquals(State.CHANGED, CobblemonMixinPlugin.check(change, name -> {
                throw new IllegalStateException(name);
            }));
            assertEquals(State.CHANGED, CobblemonMixinPlugin.check(change, name -> {
                throw new IOException(name);
            }));
            assertEquals(State.CHANGED, CobblemonMixinPlugin.check(change, name -> {
                if (name.equals(CobblemonMixinPlugin.COBBLEMON)) {
                    throw new IllegalStateException(name);
                }

                return CobblemonMixinPluginTest.missing(name);
            }));
        });
    }

    /**
     * Stands for a class that does not exist.
     *
     * @param name the name of the class
     * @return nothing
     * @throws ClassNotFoundException always
     */
    private static ClassNode missing(String name) throws ClassNotFoundException {
        throw new ClassNotFoundException(name);
    }

    /**
     * Checks the code of a real Cobblemon jar. The build gives its path in a system property. The checks are skipped if the
     * build cannot get the jar.
     */
    abstract static class RealJar {

        private final String property;
        private final String shrink;

        /**
         * Creates the checks for a jar.
         *
         * @param property the system property with the path of the jar
         * @param shrink the name of {@code ItemStack.shrink} in the jar
         */
        RealJar(String property, String shrink) {
            this.property = property;
            this.shrink = shrink;
        }

        /**
         * Checks that both mixins fit, that each class is read once, and that an applied mixin that another mod bypasses
         * logs one warning.
         */
        @Test
        void theExpectedCallsAreThere() {
            var classes = this.classes();
            var reads = new ArrayList<String>();
            var states = CobblemonMixinPlugin.checkAll(name -> {
                reads.add(name);
                return classes.read(name);
            });
            assertEquals(new HashSet<>(reads).size(), reads.size(), reads::toString);

            TARGETS.forEach((mixin, target) -> {
                assertEquals(State.EXPECTED, states.get(mixin), mixin);
                assertTrue(CobblemonMixinPlugin.accept(target, mixin, states.get(mixin)), mixin);

                try (var log = LogCapture.atlantis()) {
                    CobblemonMixinPlugin.warnBypassed(mixin);
                    CobblemonMixinPlugin.warnBypassed(mixin);

                    assertEquals(1, log.events(Level.WARN).size(), mixin);
                    assertTrue(log.events(Level.WARN).getFirst().getMessage().getFormattedMessage().contains("(" + target + ")"), mixin);
                }
            });
        }

        /**
         * Checks that a renamed method, a missing call, a call with other parameters and a new call that moves an item each
         * keep the mixin off, in each method that the mixin relies on.
         */
        @Test
        void otherCodeKeepsTheMixinOff() {
            this.assertChanged(method -> method.name += "$1");
            this.assertChanged(method -> method.instructions.set(RealJar.firstCall(method), new InsnNode(Opcodes.NOP)));
            this.assertChanged(method -> RealJar.firstCall(method).desc = "()V");
            this.assertChanged(method -> method.instructions.insert(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "net/minecraft/Any", this.shrink, "(I)V")));
        }

        /**
         * Changes each method that a mixin relies on, one at a time, and checks that the mixin stays off.
         *
         * @param edit changes the method
         */
        private void assertChanged(Consumer<MethodNode> edit) {
            var classes = this.classes();
            HeldItemMethods.CHANGES.forEach((mixin, change) -> change.methods().forEach(expected -> {
                assertEquals(State.CHANGED, CobblemonMixinPlugin.check(change, name -> {
                    var type = classes.read(name);
                    type.methods.stream().filter(method -> expected.signature().equals(HeldItemMethods.toMojang(method.name + method.desc))).forEach(edit);
                    return type;
                }), () -> mixin + ": " + expected.name());
            }));
        }

        /**
         * Finds the first call that the check watches.
         *
         * @param method the method
         * @return the call
         */
        private static MethodInsnNode firstCall(MethodNode method) {
            for (var instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call && HeldItemMethods.WATCHED.contains(HeldItemMethods.toMojang(call.name))) {
                    return call;
                }
            }

            throw new AssertionError("no watched call in " + method.name);
        }

        /**
         * Reads classes from the jar, or skips the test if the build gave none.
         *
         * @return the classes of the jar
         */
        private ClassSource classes() {
            var path = System.getProperty(this.property);
            Assumptions.assumeTrue(path != null, () -> "Skipped: " + this.property + " is not set");
            return name -> {
                try (var zip = new ZipFile(Path.of(path).toFile())) {
                    var entry = zip.getEntry(name.replace('.', '/') + ".class");
                    if (entry == null) {
                        throw new ClassNotFoundException(name);
                    }

                    var node = new ClassNode();
                    try (var stream = zip.getInputStream(entry)) {
                        new ClassReader(stream).accept(node, 0);
                    }

                    return node;
                }
            };
        }
    }

    /**
     * The jar for NeoForge, with Mojang names.
     */
    @Nested
    class NeoForgeJar extends RealJar {

        /**
         * Creates the checks.
         */
        NeoForgeJar() {
            super("atlantis.test.cobblemonJar", "shrink");
        }
    }

    /**
     * The jar for Fabric, with intermediary names. Only the task {@code cobblemonCodeTest} runs it, because no other task
     * of common needs this large jar.
     */
    @Nested
    @Tag("cobblemon")
    class FabricJar extends RealJar {

        /**
         * Creates the checks.
         */
        FabricJar() {
            super("atlantis.test.cobblemonFabricJar", "method_7934");
        }
    }
}
