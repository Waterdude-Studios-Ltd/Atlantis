package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.command.defaults.BukkitCommand;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Tests the command map changes of {@link BukkitCommands} with the real {@link SimpleCommandMap} of the Bukkit API,
 * and {@link Wrapper}, which has the constructor and the public node field of CraftBukkit's
 * {@code VanillaCommandWrapper}.
 */
@MinecraftBootstrapped
class BukkitCommandsTest {

    /**
     * Checks that a registered node gets its name and {@code minecraft:<name>}, and that the removal of a stale node
     * removes both labels and unregisters the wrapper.
     *
     * @throws ReflectiveOperationException if the wrapper cannot be made or read
     */
    @Test
    void aStaleNodeLosesBothLabelsAndItsWrapperIsUnregistered() throws ReflectiveOperationException {
        var map = new TestCommandMap();
        var node = BukkitCommandsTest.node("cmdfix_stale");

        var refused = BukkitCommands.register(map, BukkitCommandsTest.constructor(), mock(Commands.class), List.of(node));
        var wrapper = map.known().get("cmdfix_stale");

        assertThat(refused).isEmpty();
        assertThat(wrapper).isInstanceOf(Wrapper.class);
        assertThat(map.known().get("minecraft:cmdfix_stale")).isSameAs(wrapper);
        assertThat(wrapper.isRegistered()).isTrue();

        BukkitCommands.removeStale(map, map.known(), Wrapper.class, Wrapper.class.getField("vanillaCommand"), BukkitCommandsTest.identity(node));

        assertThat(map.known()).doesNotContainKeys("cmdfix_stale", "minecraft:cmdfix_stale");
        assertThat(wrapper.isRegistered()).isFalse();
    }

    /**
     * Checks that a name that a plugin command has is refused: the node gets only {@code minecraft:<name>}, the plugin
     * command keeps the name, and the name is returned.
     *
     * @throws ReflectiveOperationException if the wrapper cannot be made
     */
    @Test
    void aNameThatAPluginCommandHasGetsOnlyThePrefix() throws ReflectiveOperationException {
        var map = new TestCommandMap();
        var plugin = new PluginCommand("cmdfix_pay");
        map.register("essentials", plugin);
        var node = BukkitCommandsTest.node("cmdfix_pay");

        var refused = BukkitCommands.register(map, BukkitCommandsTest.constructor(), mock(Commands.class), List.of(node));

        assertThat(refused).containsExactly("cmdfix_pay");
        assertThat(map.known().get("cmdfix_pay")).isSameAs(plugin);
        assertThat(map.known().get("minecraft:cmdfix_pay")).isInstanceOfSatisfying(Wrapper.class, wrapper -> assertThat(wrapper.vanillaCommand).isSameAs(node));
    }

    /**
     * Checks that the removal keeps a wrapper whose node is not stale, and every other command.
     *
     * @throws ReflectiveOperationException if the wrapper cannot be made or read
     */
    @Test
    void aWrapperOfAnotherNodeStays() throws ReflectiveOperationException {
        var map = new TestCommandMap();
        var stale = BukkitCommandsTest.node("cmdfix_old");
        var foreign = BukkitCommandsTest.node("cmdfix_foreign");
        BukkitCommands.register(map, BukkitCommandsTest.constructor(), mock(Commands.class), List.of(stale, foreign));
        var foreignWrapper = map.known().get("cmdfix_foreign");
        var plugin = new PluginCommand("cmdfix_plugin");
        map.register("plugin", plugin);

        BukkitCommands.removeStale(map, map.known(), Wrapper.class, Wrapper.class.getField("vanillaCommand"), BukkitCommandsTest.identity(stale));

        assertThat(map.known()).doesNotContainKeys("cmdfix_old", "minecraft:cmdfix_old");
        assertThat(map.known().get("cmdfix_foreign")).isSameAs(foreignWrapper);
        assertThat(map.known().get("minecraft:cmdfix_foreign")).isSameAs(foreignWrapper);
        assertThat(foreignWrapper.isRegistered()).isTrue();
        assertThat(map.known().get("cmdfix_plugin")).isSameAs(plugin);
    }

    /**
     * Checks that a {@link VirtualMachineError} from a CraftBukkit call reaches the caller as itself, not wrapped in an
     * exception that the registry catches.
     */
    @Test
    void aVirtualMachineErrorIsNotWrapped() {
        var map = new TestCommandMap();
        var node = BukkitCommandsTest.node("cmdfix_error");

        assertThatThrownBy(() -> BukkitCommands.register(map, FailingWrapper.class.getConstructor(Commands.class, CommandNode.class), mock(Commands.class), List.of(node)))
                .isInstanceOf(OutOfMemoryError.class);
    }

    /**
     * Creates a top-level literal node.
     *
     * @param name the name of the node
     * @return the node
     */
    private static CommandNode<CommandSourceStack> node(String name) {
        return LiteralArgumentBuilder.<CommandSourceStack>literal(name).executes(context -> 1).build();
    }

    /**
     * Gives a predicate that accepts only the given node objects.
     *
     * @param nodes the stale nodes
     * @return the predicate
     */
    @SafeVarargs
    private static Predicate<CommandNode<CommandSourceStack>> identity(CommandNode<CommandSourceStack>... nodes) {
        Set<CommandNode<CommandSourceStack>> set = Collections.newSetFromMap(new IdentityHashMap<>());
        set.addAll(List.of(nodes));
        return set::contains;
    }

    /**
     * @return the constructor of {@link Wrapper}
     * @throws NoSuchMethodException if it does not exist
     */
    private static Constructor<Wrapper> constructor() throws NoSuchMethodException {
        return Wrapper.class.getConstructor(Commands.class, CommandNode.class);
    }

    /**
     * The real {@link SimpleCommandMap}, with its known commands visible to the test.
     */
    private static final class TestCommandMap extends SimpleCommandMap {

        /**
         * Creates the map with a mock server.
         */
        private TestCommandMap() {
            super(mock(Server.class));
        }

        /**
         * @return the known commands, by label
         */
        private Map<String, Command> known() {
            return this.knownCommands;
        }
    }

    /**
     * Has the shape of CraftBukkit's {@code VanillaCommandWrapper}: a {@link BukkitCommand} named after its node, with
     * the constructor {@code (Commands, CommandNode)} and the public field {@code vanillaCommand}.
     */
    public static final class Wrapper extends BukkitCommand {

        public final CommandNode<CommandSourceStack> vanillaCommand;

        /**
         * Creates the wrapper.
         *
         * @param commands the commands of the source dispatcher
         * @param node the wrapped node
         */
        public Wrapper(Commands commands, CommandNode<CommandSourceStack> node) {
            super(node.getName(), "A Mojang provided command.", node.getUsageText(), List.of());
            this.vanillaCommand = node;
        }

        /**
         * Does nothing.
         *
         * @param sender the sender
         * @param label the label
         * @param args the arguments
         * @return always {@code true}
         */
        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            return true;
        }
    }

    /**
     * A wrapper whose constructor throws a {@link VirtualMachineError}.
     */
    public static final class FailingWrapper extends BukkitCommand {

        /**
         * Throws.
         *
         * @param commands the commands of the source dispatcher
         * @param node the wrapped node
         */
        public FailingWrapper(Commands commands, CommandNode<CommandSourceStack> node) {
            super(node.getName());
            throw new OutOfMemoryError("A test error.");
        }

        /**
         * Does nothing.
         *
         * @param sender the sender
         * @param label the label
         * @param args the arguments
         * @return always {@code true}
         */
        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            return true;
        }
    }

    /**
     * A plugin command, which is not a {@link BukkitCommand}, so it gets its name before a wrapper does.
     */
    private static final class PluginCommand extends Command {

        /**
         * Creates the command.
         *
         * @param name the name of the command
         */
        private PluginCommand(String name) {
            super(name);
        }

        /**
         * Does nothing.
         *
         * @param sender the sender
         * @param label the label
         * @param args the arguments
         * @return always {@code true}
         */
        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            return true;
        }
    }
}
