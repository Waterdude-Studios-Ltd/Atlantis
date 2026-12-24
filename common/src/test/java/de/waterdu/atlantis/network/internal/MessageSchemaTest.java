package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.network.AddonMessage;
import de.waterdu.atlantis.network.MessageId;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonMetadata;
import de.waterdu.atlantis.trident.addon.AddonSource;
import de.waterdu.atlantis.util.text.Text;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link MessageSchema}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class MessageSchemaTest {

    /**
     * The class names of the addon {@code skills}: this class, so that its nested types keep their names.
     */
    private static final Set<String> SKILLS = Set.of(MessageSchemaTest.class.getName());

    /**
     * Removes the addons that a test loaded.
     */
    @AfterEach
    void clearAddons() {
        Trident.resetForTesting();
    }

    /**
     * Checks that the ID of a message is the addon ID and the record name in snake case.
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
        assertThat(describe(Everything.class)).isEqualTo(
            "Everything(points: int, boxed: long, name: String, id: UUID, title: Text, stack: ItemStack, "
                + "reason: Reason{LOW, HIGH}, inner: PointsChanged(points: int), "
                + "maybe: Optional<String>, names: List<String>, counts: Map<String, List<int>>)"
        );
        assertThat(describe(Node.class)).isEqualTo("Node(value: int, children: List<^1>)");
    }

    /**
     * Checks that a type that is not a class of the hashed addon is described by its structure only, so that its
     * description is the same under every mapping: an enum as its constant names, and a record as its component
     * types.
     */
    @Test
    void describeOfATypeThatNoAddonOwnsHasNoNames() {
        var first = describe(UnownedTypes.First.class);

        assertThat(first).isEqualTo("(int, {DOWN, UP, NORTH, SOUTH, WEST, EAST}, (String), List<^1>)");
        assertThat(describe(UnownedTypes.Second.class)).isEqualTo(first);
        assertThat(describe(Direction.class)).isEqualTo("{DOWN, UP, NORTH, SOUTH, WEST, EAST}");
    }

    /**
     * Checks that a record of the hashed addon keeps its name and the names of its components, also when it holds a
     * type that is not a class of the addon.
     */
    @Test
    void describeOfAnAddonOwnedRecordHasItsNames() {
        assertThat(describe(Facing.class))
            .isEqualTo("Facing(direction: {DOWN, UP, NORTH, SOUTH, WEST, EAST}, label: (String))");
    }

    /**
     * Checks that an addon ID gives the class names that the scan of that addon found, so that a class that another
     * addon has too, such as a library that both addons shade, keeps its names, and that a class of another addon is
     * described by its structure only.
     */
    @Test
    void describeNamesOnlyTheClassesOfTheHashedAddon() {
        Trident.add(container("skills", Set.of(MessageSchemaTest.class.getName(), UnownedTypes.class.getName())));
        Trident.add(container("other", Set.of(UnownedTypes.class.getName())));

        assertThat(MessageSchema.describe("skills", Facing.class))
            .isEqualTo("Facing(direction: {DOWN, UP, NORTH, SOUTH, WEST, EAST}, label: Label(text: String))");
        assertThat(MessageSchema.describe("other", Facing.class))
            .isEqualTo("({DOWN, UP, NORTH, SOUTH, WEST, EAST}, Label(text: String))");
        assertThat(MessageSchema.describe("other", UnownedTypes.Label.class)).isEqualTo("Label(text: String)");
        assertThatThrownBy(() -> MessageSchema.describe("missing", Facing.class))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("missing");
    }

    /**
     * Checks that an addon ID gives only the classes that a client and a dedicated server both have: a client class of
     * the addon is described by its structure only, as {@link AddonSchemas} does.
     */
    @Test
    void describeLeavesOutTheClientClassesOfTheAddon() {
        var metadata = AddonMetadata.parse("{\"id\": \"skills\", \"version\": \"1.0.0\"}");
        var classNames = Set.of(MessageSchemaTest.class.getName(), UnownedTypes.class.getName());
        Trident.add(new AddonContainer(metadata, List.of(), null, AddonSource.empty(1), classNames, Map.of(), Set.of(), Set.of(UnownedTypes.class.getName())));

        assertThat(MessageSchema.describe("skills", Facing.class))
            .isEqualTo("Facing(direction: {DOWN, UP, NORTH, SOUTH, WEST, EAST}, label: (String))");
    }

    /**
     * Checks that the hash does not depend on the order of the descriptions.
     */
    @Test
    void hashIgnoresDeclarationOrderOfTypes() {
        var first = describe(PointsChanged.class);
        var second = describe(Everything.class);

        assertThat(MessageSchema.hash(List.of(first, second))).isEqualTo(MessageSchema.hash(List.of(second, first)));
    }

    /**
     * Checks that the hash changes when a component gets another name or type, or when an enum gets a new constant.
     */
    @Test
    void hashChangesWhenAComponentChanges() {
        var original = MessageSchema.hash(List.of(describe(Original.Change.class)));

        assertThat(MessageSchema.hash(List.of(describe(ComponentRenamed.Change.class)))).isNotEqualTo(original);
        assertThat(MessageSchema.hash(List.of(describe(TypeChanged.Change.class)))).isNotEqualTo(original);
        assertThat(MessageSchema.hash(List.of(describe(ConstantAdded.Change.class)))).isNotEqualTo(original);
        assertThat(MessageSchema.hash(List.of(describe(Original.Change.class)))).isEqualTo(original);
    }

    /**
     * Checks that a record that holds itself is named by its position on the path, so that two records with one simple
     * name do not give one description for two schemas.
     */
    @Test
    void backReferenceIsAPosition() {
        var addon = Set.of(MessageSchemaTest.class.getName());

        assertThat(MessageSchema.describe(addon, Looped.Node.class)).isEqualTo("Node(next: Node(back: List<^1>))");
        assertThat(MessageSchema.describe(addon, Crossed.Node.class)).isEqualTo("Node(next: Node(back: List<^2>))");
    }

    /**
     * Checks that the hash is the first eight bytes of the SHA-256 digest of the sorted descriptions, big-endian.
     */
    @Test
    void hashIsTheStartOfTheSha256Digest() {
        assertThat(MessageSchema.hash(List.of("b", "a"))).isEqualTo(0x7e18f737311b2dc3L);
    }

    /**
     * Describes a type with the class names of the addon {@code skills}.
     *
     * @param type the type to describe
     * @return the canonical text
     */
    private static String describe(Type type) {
        return MessageSchema.describe(SKILLS, type);
    }

    /**
     * Makes a container of a loaded addon.
     *
     * @param id the ID of the addon
     * @param classNames the class names that the scan of the addon found
     * @return the container
     */
    private static AddonContainer container(String id, Set<String> classNames) {
        var metadata = AddonMetadata.parse("{\"id\": \"" + id + "\", \"version\": \"1.0.0\"}");
        return new AddonContainer(metadata, List.of(), null, AddonSource.empty(1), classNames, Map.of());
    }

    /**
     * A message of the addon {@code skills} that holds types that are not classes of the addon.
     *
     * @param direction a Minecraft enum
     * @param label a record that is not a class of the addon
     */
    record Facing(Direction direction, UnownedTypes.Label label) implements AddonMessage {}

    /**
     * A message with one component.
     *
     * @param points the points
     */
    record PointsChanged(int points) implements AddonMessage {}

    /**
     * A message whose name starts with an acronym.
     */
    record HTTPServerReady() implements AddonMessage {}

    /**
     * A message whose name has a digit.
     */
    record Level2Up() implements AddonMessage {}

    /**
     * A message with an ID of its own.
     */
    @MessageId("points/set")
    record Renamed() implements AddonMessage {}

    /**
     * A message with an ID that is not a valid resource path.
     */
    @MessageId("Not Valid")
    record BadName() implements AddonMessage {}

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
                      Map<String, List<Integer>> counts) implements AddonMessage {}

    /**
     * A record that holds itself.
     *
     * @param value the value
     * @param children the child nodes
     */
    record Node(int value, List<Node> children) implements AddonMessage {}

    /**
     * Holds a record whose inner record has the same simple name and holds itself.
     */
    static final class Looped {

        /**
         * The outer record.
         *
         * @param next the inner record
         */
        record Node(Inner.Node next) {}

        /**
         * Holds the inner record.
         */
        static final class Inner {

            /**
             * The inner record.
             *
             * @param back records of this class
             */
            record Node(List<Node> back) {}
        }
    }

    /**
     * Holds a record whose inner record has the same simple name and holds the outer one.
     */
    static final class Crossed {

        /**
         * The outer record.
         *
         * @param next the inner record
         */
        record Node(Inner.Node next) {}

        /**
         * Holds the inner record.
         */
        static final class Inner {

            /**
             * The inner record.
             *
             * @param back records of the outer class
             */
            record Node(List<Crossed.Node> back) {}
        }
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
        record Change(int amount, Reason reason) implements AddonMessage {}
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
        record Change(int count, Reason reason) implements AddonMessage {}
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
        record Change(long amount, Reason reason) implements AddonMessage {}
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
        record Change(int amount, Reason reason) implements AddonMessage {}
    }
}

/**
 * Holds records that are not classes of the addon {@code skills}.
 */
final class UnownedTypes {

    /**
     * Prevents instantiation.
     */
    private UnownedTypes() {
    }

    /**
     * A record that is not a class of the addon {@code skills}.
     *
     * @param text the text
     */
    record Label(String text) {}

    /**
     * A record that is not a class of the addon {@code skills}.
     *
     * @param number a number
     * @param direction a direction
     * @param label a nested record
     * @param others records of the same type
     */
    record First(int number, Direction direction, Label label, List<First> others) {}

    /**
     * A record with the structure of {@link First}, but other names.
     *
     * @param count a number
     * @param facing a direction
     * @param name a nested record
     * @param children records of the same type
     */
    record Second(int count, Direction facing, Label name, List<Second> children) {}
}
