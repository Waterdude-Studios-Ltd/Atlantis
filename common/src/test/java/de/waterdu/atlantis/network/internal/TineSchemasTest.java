package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.MessageId;
import de.waterdu.atlantis.network.Synced;
import de.waterdu.atlantis.network.TineMessage;
import de.waterdu.atlantis.network.TineRequest;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TineClasses;
import de.waterdu.atlantis.trident.TineContainer;
import de.waterdu.atlantis.trident.TineMetadata;
import de.waterdu.atlantis.trident.TineSource;
import de.waterdu.atlantis.trident.Trident;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link TineSchemas}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class TineSchemasTest {

    private static final Set<String> CLASSES = Set.of(TineSchemasTest.class.getName());

    /**
     * Removes the Tines and schemas that a test made.
     */
    @AfterEach
    void clear() {
        Trident.resetForTesting();
        TineSchemas.resetForTesting();
    }

    /**
     * Checks that the schema hash of a Tine is the hash of the ID and description of each of its message types, and
     * that a Tine without message types is not listed.
     */
    @Test
    void hashIsTheHashOfTheIdsAndDescriptions() {
        Trident.add(container("points", 1, Points.class, Ask.class));
        Trident.add(container("quiet", 1));

        var expected = MessageSchema.hash(List.of(
                "points:points " + MessageSchema.describe("points", Points.class),
                "points:ask " + MessageSchema.describe("points", Ask.class)
        ));

        assertThat(TineSchemas.current()).containsExactly(Map.entry("points", expected));
        assertThat(TineSchemas.hash("points")).isEqualTo(expected);
        assertThatThrownBy(() -> TineSchemas.hash("quiet")).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that two message types of one Tine with the same ID turn the messages of that Tine off, and leave the
     * other Tines on.
     */
    @Test
    void twoTypesWithOneIdTurnTheMessagesOff() {
        Trident.add(container("points", 1, Points.class));
        Trident.add(container("clash", 1, First.class, Second.class));

        assertThat(TineSchemas.current()).containsOnlyKeys("points");
    }

    /**
     * Checks that a new generation of a Tine is hashed again, and that a Tine that is no longer loaded is gone.
     */
    @Test
    void aNewGenerationIsHashedAgain() {
        Trident.add(container("points", 1, Points.class));
        var first = TineSchemas.current().get("points");

        Trident.replace(container("points", 2, Points.class, Ask.class));
        TineSchemas.refresh();
        var second = TineSchemas.current().get("points");

        assertThat(second).isNotNull().isNotEqualTo(first);

        Trident.remove("points");
        TineSchemas.refresh();

        assertThat(TineSchemas.current()).isEmpty();
    }

    /**
     * Checks that a Tine whose ID or version the handshake cannot carry has its messages off, and leaves the other
     * Tines on.
     */
    @Test
    void aTineThatTheHelloCannotCarryIsOff() {
        Trident.add(container("points", 1, Points.class));
        Trident.add(container("p".repeat(Hello.MAX_ID_LENGTH + 1), 1, Points.class));
        Trident.add(container("long_version", "1.0.0-" + "a".repeat(Hello.MAX_VERSION_LENGTH), Points.class));

        assertThat(TineSchemas.current()).containsOnlyKeys("points");
    }

    /**
     * Checks that the synced values that the scan of a Tine finds are in its hash, also with no message records, and
     * that the scan gives each declaration.
     */
    @Test
    void syncedValuesAreInTheHash() {
        Trident.add(TineClasses.container("synced", Set.of(), IntPoints.class));
        Trident.add(TineClasses.container("mixed", Set.of(Points.class), MixedPoints.class));

        var classes = Set.of(IntPoints.class.getName());
        var expected = MessageSchema.hash(List.of(
                "synced per_player synced:points " + MessageSchema.describe(classes, Integer.class),
                "synced global synced:motd " + MessageSchema.describe(classes, String.class)
        ));
        var mixed = MessageSchema.hash(List.of(
                "mixed:points " + MessageSchema.describe(Set.of(Points.class.getName()), Points.class),
                "synced global mixed:level " + MessageSchema.describe(classes, Integer.class)
        ));

        assertThat(TineSchemas.current()).containsOnly(Map.entry("synced", expected), Map.entry("mixed", mixed));
        assertThat(TineSchemas.messageIds("synced")).isEmpty();
        assertThat(TineSchemas.syncedValues("synced")).containsOnly(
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
        var hash = TineSchemas.hashOf(TineClasses.container("a", Set.of(), IntPoints.class));

        assertThat(hash).isNotNull();
        assertThat(TineSchemas.hashOf(TineClasses.container("a", Set.of(), ReversedPoints.class))).isEqualTo(hash);
        assertThat(TineSchemas.hashOf(TineClasses.container("a", Set.of(), PrimitivePoints.class))).isEqualTo(hash);
        assertThat(TineSchemas.hashOf(TineClasses.container("a", Set.of(), LongPoints.class))).isNotNull().isNotEqualTo(hash);
    }

    /**
     * Checks that a declaration whose name is not a constant, two declarations of one name with other types, or a
     * declaration with a type that is not supported turn the Tine off, and leave the other Tines on.
     */
    @Test
    void aSyncedValueThatTheScanCannotReadTurnsTheTineOff() {
        Trident.add(TineClasses.container("synced", Set.of(), IntPoints.class));
        Trident.add(TineClasses.container("dynamic", Set.of(), DynamicName.class));
        Trident.add(TineClasses.container("clash", Set.of(), IntPoints.class, LongPoints.class));
        Trident.add(TineClasses.container("unsupported", Set.of(), Unsupported.class));

        assertThat(TineSchemas.current()).containsOnlyKeys("synced");
        assertThat(TineSchemas.syncedValues("dynamic")).isNull();
        assertThat(TineSchemas.syncedValues("unsupported")).isNotNull();
    }

    /**
     * Makes a container of a loaded Tine whose classes are this test class and its nested classes.
     *
     * @param id the ID of the Tine
     * @param generation the generation of the Tine
     * @param messageTypes the message records of the Tine
     * @return the container
     */
    private static TineContainer container(String id, int generation, Class<?>... messageTypes) {
        var metadata = TineMetadata.parse("{\"id\": \"" + id + "\", \"version\": \"1.0.0\"}");
        var names = Arrays.stream(messageTypes).map(Class::getName).collect(Collectors.toSet());
        return new TineContainer(metadata, List.of(), null, TineSource.empty(generation), CLASSES, Map.of(), names);
    }

    /**
     * Makes a container of a loaded Tine of the first generation with a version.
     *
     * @param id the ID of the Tine
     * @param version the version of the Tine
     * @param messageTypes the message records of the Tine
     * @return the container
     */
    private static TineContainer container(String id, String version, Class<?>... messageTypes) {
        var metadata = TineMetadata.parse("{\"id\": \"" + id + "\", \"version\": \"" + version + "\"}");
        var names = Arrays.stream(messageTypes).map(Class::getName).collect(Collectors.toSet());
        return new TineContainer(metadata, List.of(), null, TineSource.empty(1), CLASSES, Map.of(), names);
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
            Synced.perPlayer("synced", "points", Integer.class, 0);
            Synced.global("synced", "motd", String.class, "");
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
            Synced.global("synced", "motd", String.class, "");
            Synced.perPlayer("synced", "points", Integer.class, 0);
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
            Synced.perPlayer("synced", "points", int.class, 0);
            Synced.global("synced", "motd", String.class, "");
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
            Synced.perPlayer("synced", "points", Long.class, 0L);
            Synced.global("synced", "motd", String.class, "");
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
            Synced.global("mixed", "level", Integer.class, 1);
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
            Synced.perPlayer("dynamic", name, Integer.class, 0);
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
            Synced.perPlayer("unsupported", "thread", Thread.class, Thread.currentThread());
        }
    }

    /**
     * A message.
     *
     * @param points the points
     */
    record Points(int points) implements TineMessage {
    }

    /**
     * A request.
     *
     * @param name the name to ask about
     */
    record Ask(String name) implements TineRequest<Integer> {
    }

    /**
     * A message with the ID {@code clash:same}.
     *
     * @param value a value
     */
    @MessageId("same")
    record First(int value) implements TineMessage {
    }

    /**
     * Another message with the ID {@code clash:same}.
     *
     * @param value a value
     */
    @MessageId("same")
    record Second(long value) implements TineMessage {
    }
}
