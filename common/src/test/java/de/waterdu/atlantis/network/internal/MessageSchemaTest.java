package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.MessageId;
import de.waterdu.atlantis.network.TineMessage;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.text.Text;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link MessageSchema}.
 */
@MinecraftBootstrapped
class MessageSchemaTest {

    /**
     * Checks that the ID of a message is the Tine ID and the record name in snake case.
     */
    @Test
    void idIsSnakeCaseOfTheRecordName() {
        assertThat(MessageSchema.id("skills", PointsChanged.class)).isEqualTo("skills:points_changed");
        assertThat(MessageSchema.id("skills", HTTPServerReady.class)).isEqualTo("skills:http_server_ready");
        assertThat(MessageSchema.id("skills", Level2Up.class)).isEqualTo("skills:level2_up");
    }

    /**
     * Checks that {@link MessageId} replaces the name part of the ID, and that an invalid name is refused.
     */
    @Test
    void messageIdOverridesTheName() {
        assertThat(MessageSchema.id("skills", Renamed.class)).isEqualTo("skills:points/set");
        assertThatThrownBy(() -> MessageSchema.id("skills", BadName.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Not Valid");
    }

    /**
     * Checks that the text of a type names each component with its type, expands nested records, names the enum
     * constants and gives the generic arguments.
     */
    @Test
    void describeGivesTheComponentsAndTheirTypes() {
        assertThat(MessageSchema.describe(Everything.class)).isEqualTo(
            "Everything(points: int, boxed: long, name: String, id: UUID, title: Text, stack: ItemStack, "
                + "reason: Reason{LOW, HIGH}, inner: PointsChanged(points: int), "
                + "maybe: Optional<String>, names: List<String>, counts: Map<String, List<int>>)"
        );
        assertThat(MessageSchema.describe(Node.class)).isEqualTo("Node(value: int, children: List<Node>)");
    }

    /**
     * Checks that the hash does not depend on the order of the descriptions.
     */
    @Test
    void hashIgnoresDeclarationOrderOfTypes() {
        var first = MessageSchema.describe(PointsChanged.class);
        var second = MessageSchema.describe(Everything.class);

        assertThat(MessageSchema.hash(List.of(first, second))).isEqualTo(MessageSchema.hash(List.of(second, first)));
    }

    /**
     * Checks that the hash changes when a component gets another name or type, or when an enum gets a new constant.
     */
    @Test
    void hashChangesWhenAComponentChanges() {
        var original = MessageSchema.hash(List.of(MessageSchema.describe(Original.Change.class)));

        assertThat(MessageSchema.hash(List.of(MessageSchema.describe(ComponentRenamed.Change.class)))).isNotEqualTo(original);
        assertThat(MessageSchema.hash(List.of(MessageSchema.describe(TypeChanged.Change.class)))).isNotEqualTo(original);
        assertThat(MessageSchema.hash(List.of(MessageSchema.describe(ConstantAdded.Change.class)))).isNotEqualTo(original);
        assertThat(MessageSchema.hash(List.of(MessageSchema.describe(Original.Change.class)))).isEqualTo(original);
    }

    /**
     * Checks that the hash is the first eight bytes of the SHA-256 digest of the sorted descriptions, big-endian.
     */
    @Test
    void hashIsTheStartOfTheSha256Digest() {
        assertThat(MessageSchema.hash(List.of("b", "a"))).isEqualTo(0x7e18f737311b2dc3L);
    }

    /**
     * A message with one component.
     *
     * @param points the points
     */
    record PointsChanged(int points) implements TineMessage {
    }

    /**
     * A message whose name starts with an acronym.
     */
    record HTTPServerReady() implements TineMessage {
    }

    /**
     * A message whose name has a digit.
     */
    record Level2Up() implements TineMessage {
    }

    /**
     * A message with an ID of its own.
     */
    @MessageId("points/set")
    record Renamed() implements TineMessage {
    }

    /**
     * A message with an ID that is not a valid resource path.
     */
    @MessageId("Not Valid")
    record BadName() implements TineMessage {
    }

    /**
     * The reasons for a change.
     */
    enum Reason {
        LOW,
        HIGH
    }

    /**
     * A message with a component of each kind.
     *
     * @param points a primitive
     * @param boxed a box, described as its primitive
     * @param name a string
     * @param id a UUID
     * @param title a text
     * @param stack an item stack
     * @param reason an enum
     * @param inner a nested record
     * @param maybe an optional
     * @param names a list
     * @param counts a map
     */
    record Everything(int points, Long boxed, String name, UUID id, Text title, ItemStack stack, Reason reason,
                      PointsChanged inner, Optional<String> maybe, List<String> names,
                      Map<String, List<Integer>> counts) implements TineMessage {
    }

    /**
     * A record that holds itself.
     *
     * @param value the value
     * @param children the child nodes
     */
    record Node(int value, List<Node> children) implements TineMessage {
    }

    /**
     * Holds the first version of a message.
     */
    static final class Original {

        /**
         * The first version of a message.
         *
         * @param amount the amount
         * @param reason the reason
         */
        record Change(int amount, Reason reason) implements TineMessage {
        }
    }

    /**
     * Holds the message of {@link Original} with a component that has another name.
     */
    static final class ComponentRenamed {

        /**
         * The message with a component that has another name.
         *
         * @param count the amount
         * @param reason the reason
         */
        record Change(int count, Reason reason) implements TineMessage {
        }
    }

    /**
     * Holds the message of {@link Original} with a component that has another type.
     */
    static final class TypeChanged {

        /**
         * The message with a component that has another type.
         *
         * @param amount the amount
         * @param reason the reason
         */
        record Change(long amount, Reason reason) implements TineMessage {
        }
    }

    /**
     * Holds the message of {@link Original} with an enum that has one constant more.
     */
    static final class ConstantAdded {

        /**
         * The reasons for a change, with one constant more than {@link MessageSchemaTest.Reason}.
         */
        enum Reason {
            LOW,
            HIGH,
            HIGHEST
        }

        /**
         * The message with an enum that has one constant more.
         *
         * @param amount the amount
         * @param reason the reason
         */
        record Change(int amount, Reason reason) implements TineMessage {
        }
    }
}
