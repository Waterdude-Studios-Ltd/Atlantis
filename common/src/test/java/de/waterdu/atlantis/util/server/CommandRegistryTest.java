package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link CommandRegistry}.
 */
class CommandRegistryTest {

    /**
     * Removes the addon contexts and owners that a test made.
     */
    @AfterEach
    void clearAddonState() {
        AddonContext.clearForTesting();
        AddonOwnership.clearForTesting();
    }

    /**
     * Creates a random command name, so that each test gets its own commands.
     *
     * @return a new command name
     */
    private static String freshName() {
        return "atlantis_test_" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * Checks that {@link CommandRegistry#removeNodes} removes the top-level nodes from the dispatcher, so that they
     * can no longer run and can be registered again.
     */
    @Test
    void removeNodesRemovesTopLevelCommands() {
        var removed = freshName();
        var kept = freshName();
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal(removed).executes(context -> 1));
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal(kept).executes(context -> 1));

        assertThat(CommandRegistry.removeNodes(dispatcher, List.of(removed))).isEqualTo(1);

        assertThat(dispatcher.getRoot().getChild(removed)).isNull();
        assertThat(dispatcher.getRoot().getChild(kept)).isNotNull();
        assertThatThrownBy(() -> dispatcher.execute(removed, null)).isInstanceOf(CommandSyntaxException.class);
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal(removed).executes(context -> 2));
        assertThat(dispatcher.getRoot().getChild(removed)).isNotNull();
    }

    /**
     * Checks that a registrant of an addon records the top-level nodes that it adds, and that
     * {@link CommandRegistry#unregisterAll(String)} removes the registrant, so that new dispatchers do not get its
     * commands.
     */
    @Test
    void unregisterAllRemovesRegistrantsOfTheAddon() {
        var name = freshName();
        AddonOwnership.runAs("addon_a", () -> CommandRegistry.register(dispatcher -> dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal(name).executes(context -> 1))));
        var first = new CommandDispatcher<CommandSourceStack>();
        CommandRegistry.registerAll(first);

        assertThat(CommandRegistry.countOwnedBy("addon_a")).isEqualTo(1);
        assertThat(CommandRegistry.nodesOwnedBy("addon_a")).containsExactly(name);
        assertThat(CommandRegistry.unregisterAll("addon_a")).isEqualTo(1);
        assertThat(CommandRegistry.countOwnedBy("addon_a")).isZero();
        assertThat(CommandRegistry.removeNodes(first, List.of(name))).isEqualTo(1);

        var second = new CommandDispatcher<CommandSourceStack>();
        CommandRegistry.registerAll(second);
        assertThat(second.getRoot().getChild(name)).isNull();
    }

    /**
     * Checks that the teardown of the {@link AddonContext} of an addon removes its registrants.
     */
    @Test
    void teardownRemovesRegistrantsOfTheAddon() {
        var name = freshName();
        AddonOwnership.runAs("addon_b", () -> CommandRegistry.register(dispatcher -> dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal(name).executes(context -> 1))));

        assertThat(AddonContext.of("addon_b").teardown()).isZero();

        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        CommandRegistry.registerAll(dispatcher);
        assertThat(dispatcher.getRoot().getChild(name)).isNull();
        assertThat(CommandRegistry.countOwnedBy("addon_b")).isZero();
    }

    /**
     * Checks that {@link CommandRegistry#registerAll} adds a registered command to each dispatcher it is given.
     *
     * @throws CommandSyntaxException if the command cannot be run
     */
    @Test
    void replaysRegistrantsIntoEveryDispatcher() throws CommandSyntaxException {
        var name = "atlantis_test_" + UUID.randomUUID().toString().substring(0, 8);
        var executions = new AtomicInteger();
        CommandRegistry.register(dispatcher -> dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal(name).executes(context -> executions.incrementAndGet())));
        var first = new CommandDispatcher<CommandSourceStack>();
        var second = new CommandDispatcher<CommandSourceStack>();

        CommandRegistry.registerAll(first);
        CommandRegistry.registerAll(second);

        assertThat(first.getRoot().getChild(name)).isNotNull();
        assertThat(second.getRoot().getChild(name)).isNotNull();
        assertThat(first.execute(name, null)).isEqualTo(1);
        assertThat(second.execute(name, null)).isEqualTo(2);
    }

    /**
     * Checks that {@link CommandRegistry#registerAll} runs the registrants in the order they were registered.
     */
    @Test
    void registrantsRunInRegistrationOrder() {
        var order = new StringBuilder();
        CommandRegistry.register(dispatcher -> order.append("a"));
        CommandRegistry.register(dispatcher -> order.append("b"));

        CommandRegistry.registerAll(new CommandDispatcher<>());

        assertThat(order.toString()).endsWith("ab");
    }

    /**
     * Checks that a registrant of an addon that adds a subcommand under an existing command records that subcommand,
     * and not the existing command.
     */
    @Test
    void subcommandsUnderExistingCommandsAreRecorded() {
        var parent = freshName();
        var child = freshName();
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal(parent).executes(context -> 1));
        AddonOwnership.runAs("addon_c", () -> CommandRegistry.register(d -> d.register(LiteralArgumentBuilder.<CommandSourceStack>literal(parent).then(LiteralArgumentBuilder.<CommandSourceStack>literal(child).executes(context -> 2)))));

        CommandRegistry.registerAll(dispatcher);

        assertThat(CommandRegistry.nodesOwnedBy("addon_c")).containsExactly(parent + " " + child);
        CommandRegistry.unregisterAll("addon_c");
    }
}
