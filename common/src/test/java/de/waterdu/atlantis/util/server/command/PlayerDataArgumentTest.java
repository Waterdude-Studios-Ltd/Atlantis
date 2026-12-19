package de.waterdu.atlantis.util.server.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.ReadFailureException;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.server.CommandRegistry;
import de.waterdu.atlantis.util.text.Tags;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests what {@link CommandArgument#playerData} tells the sender when the data of a player cannot be read, when the
 * player has no data, and when the read fails in another way.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class PlayerDataArgumentTest {

    private static final UUID UNREADABLE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID MISSING = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID BROKEN = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID FOUND = UUID.fromString("00000000-0000-0000-0000-000000000004");

    /**
     * Checks that a player whose data cannot be read gets the text of Atlantis' lang file, and that the command logs
     * nothing: the storage logged the failure once.
     *
     * @throws CommandSyntaxException if the command cannot be parsed
     */
    @Test
    void unreadableDataGetsTheTextOfTheLangFileAndNoSecondLog() throws CommandSyntaxException {
        var config = PlayerDataArgumentTest.config();
        var command = new DataCommand(CommandArgument.playerData("player", config, Configuration.class, input -> Tags.RED + "No player " + input + "!"));
        var messages = new ArrayList<String>();

        try (var log = LogCapture.atlantis()) {
            PlayerDataArgumentTest.registered(command).execute(command.name() + " data " + UNREADABLE, PlayerDataArgumentTest.source(messages));

            assertThat(log.events(Level.ERROR)).isEmpty();
        }

        assertThat(messages).containsExactly("[Atlantis] The data of " + UNREADABLE + " cannot be read. See the log!");
    }

    /**
     * Checks that a message of the addon for unreadable data wins over the text of Atlantis, and gets the escaped typed
     * text.
     *
     * @throws CommandSyntaxException if the command cannot be parsed
     */
    @Test
    void unreadableDataGetsTheMessageOfTheAddon() throws CommandSyntaxException {
        var config = PlayerDataArgumentTest.config();
        var typed = new ArrayList<String>();
        var command = new DataCommand(CommandArgument.playerData("player", config, Configuration.class, input -> Tags.RED + "No player " + input + "!", input -> {
            typed.add(input);
            return Tags.RED + "Unreadable " + input + "!";
        }));
        var messages = new ArrayList<String>();

        PlayerDataArgumentTest.registered(command).execute(command.name() + " data " + UNREADABLE, PlayerDataArgumentTest.source(messages));

        assertThat(messages).containsExactly("Unreadable " + UNREADABLE + "!");
        assertThat(typed).containsExactly(UNREADABLE.toString());
    }

    /**
     * Checks that a player without data still gets the message for a missing player, a player with data gets the
     * handler, and another failure of the read still gets the message for a failed command.
     *
     * @throws CommandSyntaxException if the command cannot be parsed
     */
    @Test
    void otherResultsKeepTheirMessages() throws CommandSyntaxException {
        var config = PlayerDataArgumentTest.config();
        var command = new DataCommand(CommandArgument.playerData("player", config, Configuration.class, input -> Tags.RED + "No player " + input + "!"));
        var dispatcher = PlayerDataArgumentTest.registered(command);
        var messages = new ArrayList<String>();
        var source = PlayerDataArgumentTest.source(messages);

        dispatcher.execute(command.name() + " data " + MISSING, source);
        dispatcher.execute(command.name() + " data " + FOUND, source);
        try (var log = LogCapture.atlantis()) {
            dispatcher.execute(command.name() + " data " + BROKEN, source);

            assertThat(log.events(Level.ERROR)).hasSize(1);
        }

        assertThat(messages).containsExactly("No player " + MISSING + "!", "Found", "[Atlantis] The command failed. See the log!");
    }

    /**
     * Makes a config proxy whose reads give each result of the tests.
     *
     * @return the config proxy
     */
    private static AtlantisConfigProxy.Impl config() {
        var config = mock(AtlantisConfigProxy.Impl.class);
        when(config.get(any(), any(UUID.class))).thenAnswer(invocation -> {
            UUID uuid = invocation.getArgument(1);
            if (uuid.equals(UNREADABLE)) {
                return CompletableFuture.failedFuture(new ReadFailureException("data/" + uuid + ".json", "Unterminated object"));
            }

            if (uuid.equals(BROKEN)) {
                return CompletableFuture.failedFuture(new IllegalStateException("The storage is closed"));
            }

            return CompletableFuture.completedFuture(uuid.equals(FOUND) ? mock(Configuration.class) : null);
        });
        return config;
    }

    /**
     * Registers the command and builds a dispatcher with it.
     *
     * @param command the command
     * @return the dispatcher
     */
    private static CommandDispatcher<CommandSourceStack> registered(AddonCommand command) {
        command.register();
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        CommandRegistry.registerAll(dispatcher);
        return dispatcher;
    }

    /**
     * Makes a source for an admin that is not a player.
     *
     * @param messages gets the plain text of each message that the source gets
     * @return the source
     */
    private static CommandSourceStack source(List<String> messages) {
        var output = new CommandSource() {

            @Override
            public void sendSystemMessage(Component component) {
                messages.add(component.getString());
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };
        return new CommandSourceStack(output, Vec3.ZERO, Vec2.ZERO, null, 4, "test", Component.literal("test"), null, null);
    }

    /**
     * Is a command with {@code data <player>}, which replies when it finds the data.
     */
    private static final class DataCommand extends AddonCommand {

        private final String name = "atlantis_test_" + UUID.randomUUID().toString().substring(0, 8);
        private final CommandArgument<CompletableFuture<Configuration>> player;

        /**
         * Creates the command.
         *
         * @param player the argument of the player data
         */
        private DataCommand(CommandArgument<CompletableFuture<Configuration>> player) {
            this.player = player;
        }

        /**
         * @return a random name
         */
        @Override
        public String name() {
            return this.name;
        }

        /**
         * Adds {@code data <player>}.
         *
         * @param root the root node
         */
        @Override
        protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
            root.then(literal("data").then(argument(this.player).executes(this.run(context -> this.later(context, this.player.get(context), data -> this.reply(context, Tags.GRAY + "Found"))))));
        }

        /**
         * @return the ID of a mod without configs
         */
        @Override
        protected String modId() {
            return "atlantis_test_command";
        }
    }
}
