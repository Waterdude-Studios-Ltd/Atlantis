package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.meta.ConfigEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerLifecycleEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.PlayerList;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link CommandRegistration}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class CommandRegistrationTest {

    /**
     * Checks that the names start with the trimmed main name, and skip blank and repeated aliases.
     */
    @Test
    void namesSkipBlankAndRepeatedAliases() {
        assertThat(CommandRegistration.names(" gyms ", List.of("gym", " ", "gyms", " gym "))).containsExactly("gyms", "gym");
    }

    /**
     * Checks that the names are in lower case, so that a player types them as for any command, and that an alias that
     * differs from another name only in case is a repeat.
     */
    @Test
    void namesAreInLowerCase() {
        assertThat(CommandRegistration.names("AquaGyms", List.of("AG", "ag", "Gyms"))).containsExactly("aquagyms", "ag", "gyms");
    }

    /**
     * Checks that {@link CommandRegistration#free} keeps the names that the dispatcher does not have, in order, and
     * skips the empty name and the names of other commands.
     */
    @Test
    void freeSkipsTheNamesOfOtherCommands() {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal("gym").executes(context -> 1));

        assertThat(CommandRegistration.free(dispatcher, List.of("aquagyms", "gym", "ag"), "aquagyms")).containsExactly("aquagyms", "ag");
        assertThat(CommandRegistration.free(dispatcher, List.of("gym", "ag"), null)).containsExactly("ag");
        assertThat(CommandRegistration.free(dispatcher, List.of("", "gym"), null)).isEmpty();
    }

    /**
     * Checks that the command is built with the names of the config after the server starts, and built again with
     * new names after a read of a config changes them.
     *
     * @param loader the test mod loader that gets the mock server
     */
    @Test
    void aReadThatChangesTheNamesBuildsTheCommandAgain(TestModLoader loader) {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        var server = CommandRegistrationTest.server(dispatcher);
        loader.server(server);
        var first = "atlantis_test_" + UUID.randomUUID().toString().substring(0, 8);
        var second = first + "_new";
        var name = new AtomicReference<>("fallback_" + first);
        var registration = CommandRegistration.register(
            () -> List.of(name.get()),
            target -> target.register(LiteralArgumentBuilder.<CommandSourceStack>literal(name.get()).executes(context -> 1))
        );

        name.set(first);
        Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));

        assertThat(dispatcher.getRoot().getChild(first)).isNotNull();
        assertThat(registration.isStale()).isFalse();

        name.set(second);
        assertThat(registration.isStale()).isTrue();
        Mods.modLoader().event(UEvent.READ_CONFIG).emit(new ConfigEventPayload.Read(null, null));

        assertThat(dispatcher.getRoot().getChild(first)).isNull();
        assertThat(dispatcher.getRoot().getChild(second)).isNotNull();
        assertThat(registration.isStale()).isFalse();
    }

    /**
     * Checks that a build after other commands were added replaces the nodes of the last build: the name is free for
     * the new build, the old node is gone, and the command runs the new action. Brigadier gives a node a hash code from
     * its children, so the registry must find the nodes of a dispatcher by the identity of its root.
     *
     * @param loader the test mod loader that gets the mock server
     * @throws CommandSyntaxException if the command cannot run
     */
    @Test
    void aBuildAfterOtherCommandsReplacesTheOldNodes(TestModLoader loader) throws CommandSyntaxException {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        var server = CommandRegistrationTest.server(dispatcher);
        loader.server(server);
        var command = new AddonStyleCommand(CommandRegistrationTest.freshName());
        AddonOwnership.runAs("addon_rebuild", () -> CommandRegistration.register(() -> List.of(command.name), command::register));
        Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));
        var first = dispatcher.getRoot().getChild(command.name);
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal(CommandRegistrationTest.freshName()).executes(context -> 0));

        command.generation.set(2);
        try (var log = LogCapture.atlantis()) {
            Mods.modLoader().event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(server));

            assertThat(log.events(Level.WARN)).noneMatch(event -> event.getMessage().getFormattedMessage().contains("does not use the name"));
        }

        assertThat(command.taken).isEmpty();
        assertThat(dispatcher.getRoot().getChild(command.name)).isNotNull().isNotSameAs(first);
        assertThat(dispatcher.execute(command.name, null)).isEqualTo(2);
    }

    /**
     * Checks that the teardown of an addon removes the nodes of its command also after other commands were added.
     *
     * @param loader the test mod loader that gets the mock server
     */
    @Test
    void aTeardownAfterOtherCommandsRemovesTheNodes(TestModLoader loader) {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        loader.server(CommandRegistrationTest.server(dispatcher));
        var command = new AddonStyleCommand(CommandRegistrationTest.freshName());
        AddonOwnership.runAs("addon_teardown", () -> CommandRegistry.register(command::register));
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal(CommandRegistrationTest.freshName()).executes(context -> 0));

        AddonContext.of("addon_teardown").teardown();

        assertThat(dispatcher.getRoot().getChild(command.name)).isNull();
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
     * Creates a mock server whose commands use the dispatcher, with no players, that runs tasks at once.
     *
     * @param dispatcher the dispatcher of the server
     * @return the mock server
     */
    private static MinecraftServer server(CommandDispatcher<CommandSourceStack> dispatcher) {
        var server = mock(MinecraftServer.class);
        var commands = mock(Commands.class);
        var players = mock(PlayerList.class);
        when(commands.getDispatcher()).thenReturn(dispatcher);
        when(players.getPlayers()).thenReturn(List.of());
        when(server.getCommands()).thenReturn(commands);
        when(server.getPlayerList()).thenReturn(players);
        when(server.isSameThread()).thenReturn(true);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(server).execute(any());
        return server;
    }

    /**
     * A command that registers as an {@code AddonCommand} does: it takes only the free names, and runs the generation
     * of its build.
     */
    private static final class AddonStyleCommand {

        private final String name;
        private final AtomicInteger generation = new AtomicInteger(1);
        private final List<String> taken = new CopyOnWriteArrayList<>();

        /**
         * Creates the command.
         *
         * @param name the name of the command
         */
        private AddonStyleCommand(String name) {
            this.name = name;
        }

        /**
         * Adds the command to the dispatcher with each free name, and records a name that another command has.
         *
         * @param dispatcher the dispatcher
         */
        private void register(CommandDispatcher<CommandSourceStack> dispatcher) {
            var free = CommandRegistration.free(dispatcher, List.of(this.name), "addon");
            if (!free.contains(this.name)) {
                this.taken.add(this.name);
            }

            var value = this.generation.get();
            for (var name : free) {
                dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal(name).executes(context -> value));
            }
        }
    }
}
