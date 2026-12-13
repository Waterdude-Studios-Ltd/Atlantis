package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.meta.ConfigEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerLifecycleEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.PlayerList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.UUID;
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
}
