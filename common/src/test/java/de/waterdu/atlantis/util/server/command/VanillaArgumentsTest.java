package de.waterdu.atlantis.util.server.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.server.CommandRegistry;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.gametest.framework.TestFunctionArgument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Tests that the command trees of addons reach every client: the factories of {@link CommandArgument} and the
 * argument types of Minecraft are vanilla, other types are not.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class VanillaArgumentsTest {

    /**
     * Checks that an {@link AddonCommand} with an argument of every factory sends only types that every client can
     * read. A new factory must be added to {@link FactoryCommand}.
     */
    @Test
    void everyFactoryGivesATypeThatEveryClientCanRead() {
        var command = new FactoryCommand();
        command.register();
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        CommandRegistry.registerAll(dispatcher);
        var root = dispatcher.getRoot().getChild(command.name());

        assertThat(VanillaArgumentsTest.argumentNodes(root)).hasSize(8);
        assertThat(VanillaArguments.nonVanilla(root)).isEmpty();
    }

    /**
     * Checks that argument types of Brigadier and Minecraft are vanilla.
     */
    @Test
    void theTypesOfMinecraftAreVanilla() {
        assertThat(VanillaArguments.isVanilla(EntityArgument.player())).isTrue();
        assertThat(VanillaArguments.isVanilla(BlockPosArgument.blockPos())).isTrue();
        assertThat(VanillaArguments.isVanilla(ResourceLocationArgument.id())).isTrue();
        assertThat(VanillaArguments.isVanilla(DimensionArgument.dimension())).isTrue();
    }

    /**
     * Checks that a type that no registry knows, and a type that Minecraft registers only for GameTests, are not
     * vanilla, and that {@link VanillaArguments#nonVanilla} gives the path of such a node.
     */
    @Test
    void otherTypesAreNotVanilla() {
        var tree = Commands.literal("gym")
                .then(Commands.literal("open").then(Commands.argument("gym", new AddonArgument())))
                .then(Commands.argument("test", TestFunctionArgument.testFunctionArgument()))
                .build();

        assertThat(VanillaArguments.isVanilla(new AddonArgument())).isFalse();
        assertThat(VanillaArguments.isVanilla(TestFunctionArgument.testFunctionArgument())).isFalse();
        assertThat(VanillaArguments.nonVanilla(tree)).containsExactlyInAnyOrder(
                "gym open <gym>: " + AddonArgument.class.getName(),
                "gym <test>: " + TestFunctionArgument.class.getName()
        );
    }

    /**
     * Checks that a command with a type that is not vanilla still registers. The registry only warns about it.
     */
    @Test
    void aTypeThatIsNotVanillaStillRegisters() {
        var name = "atlantis_test_" + UUID.randomUUID().toString().substring(0, 8);
        CommandRegistry.register(dispatcher -> dispatcher.register(Commands.literal(name).then(Commands.argument("gym", new AddonArgument()))));
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        CommandRegistry.registerAll(dispatcher);

        assertThat(dispatcher.getRoot().getChild(name).getChild("gym")).isNotNull();
    }

    /**
     * Collects the argument nodes below a node.
     *
     * @param node the node
     * @return the argument nodes
     */
    private static List<ArgumentCommandNode<?, ?>> argumentNodes(CommandNode<?> node) {
        var nodes = new ArrayList<ArgumentCommandNode<?, ?>>();
        for (var child : node.getChildren()) {
            if (child instanceof ArgumentCommandNode<?, ?> argument) {
                nodes.add(argument);
            }

            nodes.addAll(VanillaArgumentsTest.argumentNodes(child));
        }
        return nodes;
    }

    /**
     * Is an argument type of an addon, which no registry knows.
     */
    private static final class AddonArgument implements ArgumentType<String> {

        /**
         * Reads one word.
         *
         * @param reader the reader of the input
         * @return the word
         */
        @Override
        public String parse(StringReader reader) {
            return reader.readUnquotedString();
        }
    }

    /**
     * Is a command with an argument of every factory of {@link CommandArgument}.
     */
    private static final class FactoryCommand extends AddonCommand {

        private final String name = "atlantis_test_" + UUID.randomUUID().toString().substring(0, 8);

        /**
         * @return a random name
         */
        @Override
        public String name() {
            return this.name;
        }

        /**
         * Adds one literal for each factory, with the argument of the factory below it.
         *
         * @param root the root node of the command
         */
        @Override
        protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
            var config = mock(AtlantisConfigProxy.Impl.class);
            var arguments = List.of(
                    CommandArgument.integer("integer", 0, 10),
                    CommandArgument.bool("bool"),
                    CommandArgument.word("word"),
                    CommandArgument.text("text"),
                    CommandArgument.player("player", input -> input),
                    CommandArgument.playerData("data", config, Configuration.class, input -> input),
                    CommandArgument.named("map", () -> Map.of("One", 1), input -> input),
                    CommandArgument.named("collection", () -> List.of("One"), value -> value, input -> input)
            );

            for (var argument : arguments) {
                root.then(AddonCommand.literal(argument.name()).then(AddonCommand.argument(argument).executes(context -> 1)));
            }
        }
    }
}
