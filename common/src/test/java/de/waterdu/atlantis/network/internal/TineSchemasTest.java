package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.MessageId;
import de.waterdu.atlantis.network.TineMessage;
import de.waterdu.atlantis.network.TineRequest;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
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
