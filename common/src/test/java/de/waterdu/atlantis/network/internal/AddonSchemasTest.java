package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.MessageId;
import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.network.AddonMessage;
import de.waterdu.atlantis.network.AddonRequest;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.AddonClasses;
import de.waterdu.atlantis.trident.AddonContainer;
import de.waterdu.atlantis.trident.AddonMetadata;
import de.waterdu.atlantis.trident.AddonSource;
import de.waterdu.atlantis.trident.Trident;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link AddonSchemas}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class AddonSchemasTest {

    private static final Set<String> CLASSES = Set.of(AddonSchemasTest.class.getName());

    /**
     * Removes the addons and schemas that a test made.
     */
    @AfterEach
    void clear() {
        Trident.resetForTesting();
        AddonSchemas.resetForTesting();
    }

    /**
     * Checks that the schema hash of an addon is the hash of the ID and description of each of its message types, and
     * that an addon without message types is not listed.
     */
    @Test
    void hashIsTheHashOfTheIdsAndDescriptions() {
        Trident.add(container("points", 1, Points.class, Ask.class));
        Trident.add(container("quiet", 1));

        var expected = MessageSchema.hash(List.of(
                "points:points " + MessageSchema.describe("points", Points.class),
                "points:ask " + MessageSchema.describe("points", Ask.class)
        ));

        assertThat(AddonSchemas.current()).containsExactly(Map.entry("points", expected));
        assertThat(AddonSchemas.hash("points")).isEqualTo(expected);
        assertThatThrownBy(() -> AddonSchemas.hash("quiet")).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that two message types of one addon with the same ID turn the messages of that addon off, and leave the
     * other addons on.
     */
    @Test
    void twoTypesWithOneIdTurnTheMessagesOff() {
        Trident.add(container("points", 1, Points.class));
        Trident.add(container("clash", 1, First.class, Second.class));

        assertThat(AddonSchemas.current()).containsOnlyKeys("points");
    }

    /**
     * Checks that a new generation of an addon is hashed again, and that an addon that is no longer loaded is gone.
     */
    @Test
    void aNewGenerationIsHashedAgain() {
        Trident.add(container("points", 1, Points.class));
        var first = AddonSchemas.current().get("points");

        Trident.replace(container("points", 2, Points.class, Ask.class));
        AddonSchemas.refresh();
        var second = AddonSchemas.current().get("points");

        assertThat(second).isNotNull().isNotEqualTo(first);

        Trident.remove("points");
        AddonSchemas.refresh();

        assertThat(AddonSchemas.current()).isEmpty();
    }

    /**
     * Checks that an addon whose ID or version the handshake cannot carry has its messages off, and leaves the other
     * addons on.
     */
    @Test
    void anAddonThatTheHelloCannotCarryIsOff() {
        Trident.add(container("points", 1, Points.class));
        Trident.add(container("p".repeat(Hello.MAX_ID_LENGTH + 1), 1, Points.class));
        Trident.add(container("long_version", "1.0.0-" + "a".repeat(Hello.MAX_VERSION_LENGTH), Points.class));

        assertThat(AddonSchemas.current()).containsOnlyKeys("points");
    }

    /**
     * Checks that the synced values that the scan of an addon finds are in its hash, also with no message records, and
     * that the scan gives each declaration.
     */
    @Test
    void syncedValuesAreInTheHash() {
        Trident.add(AddonClasses.container("synced", Set.of(), IntPoints.class));
        Trident.add(AddonClasses.container("mixed", Set.of(Points.class), MixedPoints.class));

        var classes = Set.of(IntPoints.class.getName());
        var expected = MessageSchema.hash(List.of(
                "synced per_player synced:points " + MessageSchema.describe(classes, Integer.class),
                "synced global synced:motd " + MessageSchema.describe(classes, String.class)
        ));
        var mixed = MessageSchema.hash(List.of(
                "mixed:points " + MessageSchema.describe(Set.of(Points.class.getName()), Points.class),
                "synced global mixed:level " + MessageSchema.describe(classes, Integer.class)
        ));

        assertThat(AddonSchemas.current()).containsOnly(Map.entry("synced", expected), Map.entry("mixed", mixed));
        assertThat(AddonSchemas.messageIds("synced")).isEmpty();
        assertThat(AddonSchemas.syncedValues("synced")).containsOnly(
                Map.entry("points", new SyncedScan.Declaration("points", true, Integer.class.getName())),
                Map.entry("motd", new SyncedScan.Declaration("motd", false, String.class.getName()))
        );
    }

    /**
     * Checks that the hash does not depend on the order of the declarations, that a primitive class gives the hash of
     * its box, and that another type gives another hash.
     */
    @Test
    void syncedHashDoesNotDependOnTheOrder() {
        var hash = AddonSchemas.hashOf(AddonClasses.container("a", Set.of(), IntPoints.class));

        assertThat(hash).isNotNull();
        assertThat(AddonSchemas.hashOf(AddonClasses.container("a", Set.of(), ReversedPoints.class))).isEqualTo(hash);
        assertThat(AddonSchemas.hashOf(AddonClasses.container("a", Set.of(), PrimitivePoints.class))).isEqualTo(hash);
        assertThat(AddonSchemas.hashOf(AddonClasses.container("a", Set.of(), LongPoints.class))).isNotNull().isNotEqualTo(hash);
    }

    /**
     * Checks that two declarations of one name with other types, or a declaration with a type that is not supported,
     * turn the addon off, and leave the other addons on.
     */
    @Test
    void aSyncedValueThatCannotBeHashedTurnsTheAddonOff() {
        Trident.add(AddonClasses.container("synced", Set.of(), IntPoints.class));
        Trident.add(AddonClasses.container("clash", Set.of(), IntPoints.class, LongPoints.class));
        Trident.add(AddonClasses.container("unsupported", Set.of(), Unsupported.class));

        assertThat(AddonSchemas.current()).containsOnlyKeys("synced");
        assertThat(AddonSchemas.syncedValues("clash")).isNull();
        assertThat(AddonSchemas.syncedValues("unsupported")).isNotNull();
    }

    /**
     * Checks that the schema of a generation that is not loaded gives its problems and logs nothing, because the
     * generation can still be refused.
     */
    @Test
    void aGenerationThatIsNotLoadedLogsNothing() {
        try (var log = LogCapture.atlantis()) {
            var generation = AddonSchemas.generation(AddonClasses.container("mixed", Set.of(), MixedPoints.class, DynamicName.class));

            assertThat(generation.hash()).isNotNull();
            assertThat(generation.problems()).hasSize(1).first().asString().contains("is not a string constant");
            assertThat(log.events(Level.WARN)).isEmpty();
        }
    }

    /**
     * Checks that the scan reads the declarations in code of the Kotlin compiler.
     */
    @Test
    void theScanReadsKotlinCode() {
        Trident.add(AddonClasses.container("kotlin", Set.of(), KotlinPoints.class));

        assertThat(AddonSchemas.syncedValues("kotlin")).containsOnly(
                Map.entry("points", new SyncedScan.Declaration("points", true, Integer.class.getName())),
                Map.entry("motd", new SyncedScan.Declaration("motd", false, String.class.getName()))
        );
    }

    /**
     * Checks that a call that the scan cannot read, such as a name that is a parameter or a type that is an array, is
     * left out of the schema with a warning that gives the rule, and leaves the messages and the other synced values
     * of the addon on.
     */
    @Test
    void aCallThatTheScanCannotReadIsSkipped() {
        var hash = MessageSchema.hash(List.of(
                "mixed:points " + MessageSchema.describe(Set.of(Points.class.getName()), Points.class),
                "synced global mixed:level " + MessageSchema.describe(Set.of(MixedPoints.class.getName()), Integer.class)
        ));

        try (var log = LogCapture.atlantis()) {
            Trident.add(AddonClasses.container("mixed", Set.of(Points.class), MixedPoints.class, DynamicName.class, ArrayValue.class));

            assertThat(AddonSchemas.current()).containsOnly(Map.entry("mixed", hash));
            assertThat(AddonSchemas.syncedValues("mixed")).containsOnlyKeys("level");

            var warnings = log.events(Level.WARN).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
            assertThat(warnings).hasSize(2);
            assertThat(warnings).anyMatch(line -> line.contains("DynamicName.declare declares a synced value whose name is not a string constant"));
            assertThat(warnings).anyMatch(line -> line.contains("an array type, which is not supported. Use a List in a record"));
            assertThat(warnings).allMatch(line -> line.contains(SyncedScan.RULE));
        }
    }

    /**
     * Checks that a call in the old form, with the ID of the addon first, gives a warning that tells to compile the addon
     * again. The class is made without the compiler, because the old form no longer exists.
     */
    @Test
    void aCallWithTheOldArgumentsIsNamed() {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "old/Main", null, "java/lang/Object", null);
        var method = writer.visitMethod(Opcodes.ACC_STATIC, "setup", "()V", null, null);
        method.visitCode();
        method.visitLdcInsn("old");
        method.visitLdcInsn("points");
        method.visitLdcInsn(Type.getType(String.class));
        method.visitLdcInsn("");
        method.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(Synced.class), "global",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/Object;)" + Type.getDescriptor(Synced.Global.class), false);
        method.visitInsn(Opcodes.POP);
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        var source = mock(AddonSource.class);
        when(source.classBytes("old.Main")).thenReturn(writer.toByteArray());

        var result = SyncedScan.scan(source, Set.of("old.Main"));

        assertThat(result.declarations()).isEmpty();
        assertThat(result.skipped()).singleElement().asString().contains("old.Main.setup", "compile the addon again");
    }

    /**
     * Checks that a name and a type that come through local variables that are each set once are read, as a constant
     * and a class literal given directly.
     */
    @Test
    void aNameAndTypeInLocalVariablesAreRead() {
        var hash = AddonSchemas.hashOf(AddonClasses.container("a", Set.of(), IntPoints.class));

        assertThat(AddonSchemas.hashOf(AddonClasses.container("a", Set.of(), LocalPoints.class))).isNotNull().isEqualTo(hash);
    }

    /**
     * Checks that the advice for an array type is true: a record with an array component cannot be described for the
     * schema hash, and a record with a list in its place can.
     */
    @Test
    void aListInARecordTakesThePlaceOfAnArray() {
        var classes = Set.of(ByteArray.class.getName(), ByteList.class.getName());

        assertThatThrownBy(() -> MessageSchema.describe(classes, ByteArray.class)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("byte[]");
        assertThat(MessageSchema.describe(classes, ByteList.class)).contains("ByteList");
    }

    /**
     * Checks that a client, which has the client classes of an addon, and a dedicated server, which does not, compute
     * the same schema hash: the message records and synced values of client classes are not in the hash.
     */
    @Test
    void clientClassesDoNotChangeTheHash() {
        var metadata = AddonMetadata.parse("{\"id\": \"synced\", \"version\": \"1.0.0\"}");
        var server = AddonClasses.container("synced", Set.of(Points.class), IntPoints.class);
        Trident.add(server);
        var serverHash = AddonSchemas.current().get("synced");

        var clientClasses = Set.of(ClientPoints.class.getName(), ClientPing.class.getName());
        var classNames = new HashSet<>(server.classNames());
        classNames.addAll(clientClasses);
        var source = AddonClasses.source("synced", Points.class, IntPoints.class, ClientPoints.class, ClientPing.class);
        var messageTypes = Set.of(Points.class.getName(), ClientPing.class.getName());
        var client = new AddonContainer(metadata, List.of(), null, source, classNames, Map.of(), messageTypes, clientClasses);
        Trident.replace(client);
        AddonSchemas.refresh();

        assertThat(serverHash).isNotNull();
        assertThat(AddonSchemas.current()).containsExactly(Map.entry("synced", serverHash));
        assertThat(AddonSchemas.messageIds("synced")).containsExactly("synced:points");
        assertThat(AddonSchemas.syncedValues("synced")).containsOnlyKeys("points", "motd");
    }

    /**
     * Makes a container of a loaded addon whose classes are this test class and its nested classes.
     *
     * @param id the ID of the addon
     * @param generation the generation of the addon
     * @param messageTypes the message records of the addon
     * @return the container
     */
    private static AddonContainer container(String id, int generation, Class<?>... messageTypes) {
        var metadata = AddonMetadata.parse("{\"id\": \"" + id + "\", \"version\": \"1.0.0\"}");
        var names = Arrays.stream(messageTypes).map(Class::getName).collect(Collectors.toSet());
        return new AddonContainer(metadata, List.of(), null, AddonSource.empty(generation), CLASSES, Map.of(), names);
    }

    /**
     * Makes a container of a loaded addon of the first generation with a version.
     *
     * @param id the ID of the addon
     * @param version the version of the addon
     * @param messageTypes the message records of the addon
     * @return the container
     */
    private static AddonContainer container(String id, String version, Class<?>... messageTypes) {
        var metadata = AddonMetadata.parse("{\"id\": \"" + id + "\", \"version\": \"" + version + "\"}");
        var names = Arrays.stream(messageTypes).map(Class::getName).collect(Collectors.toSet());
        return new AddonContainer(metadata, List.of(), null, AddonSource.empty(1), CLASSES, Map.of(), names);
    }

    /**
     * Declares the per-player value {@code points} and the global value {@code motd}.
     */
    static final class IntPoints {

        /**
         * Prevents instantiation.
         */
        private IntPoints() {}

        /**
         * Declares the values.
         */
        static void declare() {
            Synced.perPlayer("points", Integer.class, 0);
            Synced.global("motd", String.class, "");
        }
    }

    /**
     * Declares the values of {@link IntPoints} in the other order.
     */
    static final class ReversedPoints {

        /**
         * Prevents instantiation.
         */
        private ReversedPoints() {}

        /**
         * Declares the values.
         */
        static void declare() {
            Synced.global("motd", String.class, "");
            Synced.perPlayer("points", Integer.class, 0);
        }
    }

    /**
     * Declares the values of {@link IntPoints} with the primitive class of {@code int}.
     */
    static final class PrimitivePoints {

        /**
         * Prevents instantiation.
         */
        private PrimitivePoints() {}

        /**
         * Declares the values.
         */
        static void declare() {
            Synced.perPlayer("points", int.class, 0);
            Synced.global("motd", String.class, "");
        }
    }

    /**
     * Declares the value {@code points} of {@link IntPoints} with another type.
     */
    static final class LongPoints {

        /**
         * Prevents instantiation.
         */
        private LongPoints() {}

        /**
         * Declares the values.
         */
        static void declare() {
            Synced.perPlayer("points", Long.class, 0L);
            Synced.global("motd", String.class, "");
        }
    }

    /**
     * Declares a global value next to a message record.
     */
    static final class MixedPoints {

        /**
         * Prevents instantiation.
         */
        private MixedPoints() {}

        /**
         * Declares the value.
         */
        static void declare() {
            Synced.global("level", Integer.class, 1);
        }
    }

    /**
     * Declares the values of {@link IntPoints} through local variables, one of them set through another.
     */
    static final class LocalPoints {

        /**
         * Prevents instantiation.
         */
        private LocalPoints() {}

        /**
         * Declares the values.
         */
        static void declare() {
            var name = "points";
            var copy = name;
            Class<Integer> type = Integer.class;
            Synced.perPlayer(copy, type, 0);
            var motd = "motd";
            Synced.global(motd, String.class, "");
        }
    }

    /**
     * A record with an array component, which the record codec does not support.
     *
     * @param bytes the bytes
     */
    record ByteArray(byte[] bytes) {}

    /**
     * A record with a list in place of an array.
     *
     * @param bytes the bytes
     */
    record ByteList(List<Byte> bytes) {}

    /**
     * Declares a value of an array type.
     */
    static final class ArrayValue {

        /**
         * Prevents instantiation.
         */
        private ArrayValue() {}

        /**
         * Declares the value.
         */
        static void declare() {
            Synced.global("bytes", byte[].class, new byte[0]);
        }
    }

    /**
     * Declares a value whose name is not a constant.
     */
    static final class DynamicName {

        /**
         * Prevents instantiation.
         */
        private DynamicName() {}

        /**
         * Declares the value.
         *
         * @param name the name of the value
         */
        static void declare(String name) {
            Synced.perPlayer(name, Integer.class, 0);
        }
    }

    /**
     * Declares a value of a type that the record codec does not support.
     */
    static final class Unsupported {

        /**
         * Prevents instantiation.
         */
        private Unsupported() {}

        /**
         * Declares the value.
         */
        static void declare() {
            Synced.perPlayer("thread", Thread.class, Thread.currentThread());
        }
    }

    /**
     * Declares a global value in a client class.
     */
    static final class ClientPoints {

        /**
         * Prevents instantiation.
         */
        private ClientPoints() {}

        /**
         * Declares the value.
         */
        static void declare() {
            Synced.global("camera", Integer.class, 0);
        }
    }

    /**
     * A message record in a client class.
     *
     * @param value a value
     */
    record ClientPing(int value) implements AddonMessage {}

    /**
     * A message.
     *
     * @param points the points
     */
    record Points(int points) implements AddonMessage {}

    /**
     * A request.
     *
     * @param name the name to ask about
     */
    record Ask(String name) implements AddonRequest<Integer> {}

    /**
     * A message with the ID {@code clash:same}.
     *
     * @param value a value
     */
    @MessageId("same")
    record First(int value) implements AddonMessage {}

    /**
     * Another message with the ID {@code clash:same}.
     *
     * @param value a value
     */
    @MessageId("same")
    record Second(long value) implements AddonMessage {}
}
