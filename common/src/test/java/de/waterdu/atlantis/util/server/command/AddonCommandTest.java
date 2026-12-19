package de.waterdu.atlantis.util.server.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.MockServers;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.util.server.CommandRegistry;
import de.waterdu.atlantis.util.text.Tags;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.HelpCommand;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests the permission filter, the names and the failures of {@link AddonCommand}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class AddonCommandTest {

    /**
     * Checks that a node that needs a permission is hidden from a source without it, and visible to a source with it.
     * The usage of Brigadier filters the nodes as the command tree that the client gets does.
     */
    @Test
    void aNodeThatNeedsAPermissionIsHiddenFromSourcesWithoutIt() {
        var command = new TestCommand(new ArrayList<>());
        var dispatcher = AddonCommandTest.registered(command);
        var player = AddonCommandTest.source(0, new ArrayList<>());
        var admin = AddonCommandTest.source(2, new ArrayList<>());
        var root = dispatcher.getRoot().getChild(command.name());

        assertThat(root.getChild("open").canUse(player)).isFalse();
        assertThat(root.getChild("open").canUse(admin)).isTrue();
        assertThat(dispatcher.getSmartUsage(root, player).values()).containsExactlyInAnyOrder("info", "self", "about", "help");
        assertThat(dispatcher.getSmartUsage(root, admin).values()).containsExactlyInAnyOrder("info", "open", "self", "about", "help", "reload");
        assertThat(command.permissions()).containsEntry("atlantis_test.command.open", PermissionDefault.GAMEMASTER);
    }

    /**
     * Checks that the command is registered under its name and each alias.
     */
    @Test
    void theCommandIsRegisteredUnderEachName() {
        var command = new TestCommand(new ArrayList<>());
        var dispatcher = AddonCommandTest.registered(command);

        assertThat(dispatcher.getRoot().getChild(command.name())).isNotNull();
        assertThat(dispatcher.getRoot().getChild(command.name() + "_alias")).isNotNull();
    }

    /**
     * Checks that a {@link CommandFailure} sends its message to the source and gives {@code 0}, and that a node that
     * only players can use sends the message for other sources.
     *
     * @throws CommandSyntaxException if the command cannot be parsed
     */
    @Test
    void aFailureRepliesWithItsMessage() throws CommandSyntaxException {
        var command = new TestCommand(new ArrayList<>());
        var dispatcher = AddonCommandTest.registered(command);
        var messages = new ArrayList<String>();
        var admin = AddonCommandTest.source(2, messages);

        assertThat(dispatcher.execute(command.name() + " open", admin)).isZero();
        assertThat(dispatcher.execute(command.name() + " info", admin)).isEqualTo(1);
        assertThat(dispatcher.execute(command.name() + " self", admin)).isZero();

        assertThat(messages).containsExactly("Closed", "Info", "[Atlantis] Only players can use this command!");
        assertThatThrownBy(() -> dispatcher.execute(command.name() + " open", AddonCommandTest.source(0, messages))).isInstanceOf(CommandSyntaxException.class);
    }

    /**
     * Checks that {@code help} lists only the sub-commands that the sender may use, and that {@code reload} and
     * {@code about} reply.
     *
     * @throws CommandSyntaxException if the command cannot be parsed
     */
    @Test
    void theCommonSubCommandsReply() throws CommandSyntaxException {
        var command = new TestCommand(new ArrayList<>());
        var dispatcher = AddonCommandTest.registered(command);
        var playerMessages = new ArrayList<String>();
        var adminMessages = new ArrayList<String>();
        var name = command.name();

        dispatcher.execute(name + " help", AddonCommandTest.source(0, playerMessages));
        dispatcher.execute(name + " help", AddonCommandTest.source(2, adminMessages));
        dispatcher.execute(name + " reload", AddonCommandTest.source(2, adminMessages));
        dispatcher.execute(name + " about", AddonCommandTest.source(2, adminMessages));

        assertThat(playerMessages).containsExactlyInAnyOrder("Commands of /" + name + ":", "/" + name + " info", "/" + name + " self", "/" + name + " about", "/" + name + " help");
        assertThat(adminMessages).contains("/" + name + " open", "/" + name + " reload", "Reloaded atlantis_test_command.", "atlantis_test_command version unknown.");
    }

    /**
     * Checks that {@link AddonCommand#resend(ServerPlayer)} sends the command tree to a player who is online, on the
     * server thread, and not to a player who left.
     *
     * @param loader the test loader
     */
    @Test
    void resendSendsTheTreeToPlayersWhoAreOnline(TestModLoader loader) {
        var server = MockServers.executingInline();
        var commands = mock(Commands.class);
        when(server.getCommands()).thenReturn(commands);
        loader.server(server);
        var online = mock(ServerPlayer.class);
        var left = mock(ServerPlayer.class);
        when(left.hasDisconnected()).thenReturn(true);

        AddonCommand.resend(online);
        AddonCommand.resend(left);
        AddonCommand.resend(null);

        verify(commands).sendCommands(online);
        verify(commands, never()).sendCommands(left);
        verify(server, times(2)).execute(any());
    }

    /**
     * Checks that {@code help} sends the header and the lines that a command gives, with the escaped label and usage.
     *
     * @throws CommandSyntaxException if the command cannot be parsed
     */
    @Test
    void theHelpUsesTheHeaderAndLinesOfTheCommand() throws CommandSyntaxException {
        var command = new TestCommand(new ArrayList<>()) {

            @Override
            protected Object helpHeader(String label) {
                return "Header of " + label;
            }

            @Override
            protected Object helpLine(String label, String usage, @Nullable Object description) {
                return "Line " + usage + (description == null ? "" : " = " + description);
            }

            @Override
            protected @Nullable Object helpDescription(String literal) {
                return literal.equals("info") ? "shows info" : null;
            }
        };
        var dispatcher = AddonCommandTest.registered(command);
        var messages = new ArrayList<String>();

        dispatcher.execute(command.name() + " help", AddonCommandTest.source(0, messages));

        assertThat(messages).containsExactlyInAnyOrder("Header of " + command.name(), "Line info = shows info", "Line self", "Line about", "Line help");
    }

    /**
     * Checks that the default help of a command whose root runs a command shows each sub-command as the sender types
     * it: without the brackets that Brigadier puts around a sub-command of an executable root, and without a back
     * slash.
     *
     * @throws CommandSyntaxException if the command fails
     */
    @Test
    void theHelpOfARootThatRunsShowsTheSubCommandsWithoutBrackets() throws CommandSyntaxException {
        var command = new TestCommand(new ArrayList<>()) {

            @Override
            protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
                super.build(root);
                root.executes(context -> 1);
            }
        };
        var dispatcher = AddonCommandTest.registered(command);
        var messages = new ArrayList<String>();

        dispatcher.execute(command.name() + " help", AddonCommandTest.source(0, messages));

        assertThat(messages).contains("/" + command.name() + " help", "/" + command.name() + " info");
        assertThat(messages).noneMatch(line -> line.contains("[") || line.contains("\\"));
        assertThat(AddonCommand.usage("[help]", true)).isEqualTo("help");
        assertThat(AddonCommand.usage("[leader add <gym>]", true)).isEqualTo("leader add <gym>");
        assertThat(AddonCommand.usage("leader [<page>]", false)).isEqualTo("leader [<page>]");
    }

    /**
     * Checks that an alias that a vanilla command has is skipped: the vanilla command keeps its node and its children,
     * and the command keeps its other names.
     */
    @Test
    void aNameOfAVanillaCommandIsSkipped() {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        HelpCommand.register(dispatcher);
        var vanilla = dispatcher.getRoot().getChild("help");
        var vanillaChildren = List.copyOf(vanilla.getChildren());
        var vanillaCommand = vanilla.getCommand();
        var command = new TestCommand(new ArrayList<>()) {

            @Override
            public List<String> aliases() {
                return List.of(" HELP ", this.name() + "_alias");
            }
        };

        command.register();
        CommandRegistry.registerAll(dispatcher);

        assertThat(dispatcher.getRoot().getChild("help")).isSameAs(vanilla);
        assertThat(vanilla.getChildren()).containsExactlyElementsOf(vanillaChildren);
        assertThat(vanilla.getCommand()).isSameAs(vanillaCommand);
        assertThat(dispatcher.getRoot().getChild(command.name())).isNotNull();
        assertThat(dispatcher.getRoot().getChild(command.name() + "_alias")).isNotNull();
    }

    /**
     * Checks that the main name of a second addon command, which a first command already has, is skipped: the first
     * command keeps its node without the sub-commands of the second, and the second command keeps its alias.
     */
    @Test
    void aNameOfAnotherAddonCommandIsSkipped() {
        var first = new TestCommand(new ArrayList<>());
        var shared = first.name();
        var second = new TestCommand(new ArrayList<>()) {

            @Override
            public String name() {
                return shared;
            }

            @Override
            public List<String> aliases() {
                return List.of(shared + "_second");
            }

            @Override
            protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
                super.build(root);
                root.then(literal("only_second").executes(context -> 1));
            }
        };

        first.register();
        second.register();
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        CommandRegistry.registerAll(dispatcher);

        assertThat(dispatcher.getRoot().getChild(shared).getChild("only_second")).isNull();
        assertThat(dispatcher.getRoot().getChild(shared + "_second").getChild("only_second")).isNotNull();
    }

    /**
     * Checks that a refresh with the same names builds the command again under them (its own names are no clash),
     * and that a refresh after a rename moves the command to the new name.
     *
     * @param loader the test loader
     */
    @Test
    void aRefreshKeepsItsOwnNamesAndFollowsARename(TestModLoader loader) {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        var server = MockServers.executingInline();
        var commands = mock(Commands.class);
        var players = mock(PlayerList.class);
        when(commands.getDispatcher()).thenReturn(dispatcher);
        when(players.getPlayers()).thenReturn(List.of());
        when(server.getCommands()).thenReturn(commands);
        when(server.getPlayerList()).thenReturn(players);
        loader.server(server);
        var name = new AtomicReference<>("atlantis_test_" + UUID.randomUUID().toString().substring(0, 8));
        var command = new TestCommand(new ArrayList<>()) {

            @Override
            public String name() {
                return name.get();
            }

            @Override
            public List<String> aliases() {
                return List.of();
            }
        };

        command.register();
        CommandRegistry.registerAll(dispatcher);
        var first = name.get();
        var before = dispatcher.getRoot().getChild(first);
        command.refresh();

        assertThat(dispatcher.getRoot().getChild(first)).isNotNull().isNotSameAs(before);

        name.set(first + "_renamed");
        command.refresh();

        assertThat(dispatcher.getRoot().getChild(first)).isNull();
        assertThat(dispatcher.getRoot().getChild(first + "_renamed")).isNotNull();
    }

    /**
     * Checks that a group builds its sub-commands with the helpers of the root command: its node is hidden from a
     * sender without the permission, the node is in the permissions of the root, and the message for the console is
     * the one of the root.
     *
     * @throws CommandSyntaxException if the command cannot be parsed
     */
    @Test
    void aGroupUsesTheHelpersOfTheRoot() throws CommandSyntaxException {
        var command = new GroupedCommand();
        var dispatcher = AddonCommandTest.registered(command);
        var messages = new ArrayList<String>();
        var admin = AddonCommandTest.source(2, messages);
        var root = dispatcher.getRoot().getChild(command.name());

        assertThat(root.getChild("admin").canUse(AddonCommandTest.source(0, new ArrayList<>()))).isFalse();
        assertThat(root.getChild("admin").canUse(admin)).isTrue();
        assertThat(command.permissions()).containsEntry("atlantis_test.group.admin", PermissionDefault.GAMEMASTER);
        assertThat(dispatcher.execute(command.name() + " admin", admin)).isEqualTo(1);
        assertThat(dispatcher.execute(command.name() + " who", admin)).isZero();
        assertThat(messages).containsExactly("Admin", "Players only");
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
     * Makes a source that is not a player.
     *
     * @param level the permission level of the source
     * @param messages gets the plain text of each message that the source gets
     * @return the source
     */
    private static CommandSourceStack source(int level, List<String> messages) {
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
        return new CommandSourceStack(output, Vec3.ZERO, Vec2.ZERO, null, level, "test", Component.literal("test"), null, null);
    }

    /**
     * Is a command whose sub-commands come from a group.
     */
    private static final class GroupedCommand extends AddonCommand {

        private final String name = "atlantis_test_" + UUID.randomUUID().toString().substring(0, 8);

        /**
         * @return a random name
         */
        @Override
        public String name() {
            return this.name;
        }

        /**
         * Adds the sub-commands of {@link AdminGroup}.
         *
         * @param root the root node
         */
        @Override
        protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
            this.addGroups(root, new AdminGroup(this));
        }

        /**
         * @return a message that only this root gives
         */
        @Override
        protected Object notPlayerMessage() {
            return Tags.RED + "Players only";
        }

        /**
         * @return the ID of a mod without configs
         */
        @Override
        protected String modId() {
            return "atlantis_test_command";
        }
    }

    /**
     * Is a group with {@code admin}, which needs a permission, and {@code who}, which only players can use.
     */
    private static final class AdminGroup extends AddonCommand.Group<GroupedCommand> {

        /**
         * Creates the group.
         *
         * @param command the root command
         */
        private AdminGroup(GroupedCommand command) {
            super(command);
        }

        /**
         * Adds {@code admin} and {@code who}.
         *
         * @param root the root node
         */
        @Override
        protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
            root.then(literal("admin")
                    .requires(this.requires("atlantis_test.group.admin", PermissionDefault.GAMEMASTER))
                    .executes(this.run(context -> this.reply(context, Tags.GRAY + "Admin"))));
            root.then(literal("who").executes(this.runAsPlayer((context, player) -> this.reply(context, player.getScoreboardName()))));
        }
    }

    /**
     * Is a command with a node for admins, a node for everyone and a node for players.
     */
    private static class TestCommand extends AddonCommand {

        private final String name = "atlantis_test_" + UUID.randomUUID().toString().substring(0, 8);
        private final List<String> log;

        /**
         * Creates the command.
         *
         * @param log gets an entry for each run
         */
        private TestCommand(List<String> log) {
            this.log = log;
        }

        /**
         * @return a random name
         */
        @Override
        public String name() {
            return this.name;
        }

        /**
         * @return one alias
         */
        @Override
        public List<String> aliases() {
            return List.of(this.name + "_alias");
        }

        /**
         * Adds {@code open}, which needs a permission and always fails, {@code info}, and {@code self}, which only
         * players can use.
         *
         * @param root the root node
         */
        @Override
        protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
            root.then(literal("open")
                    .requires(this.requires("atlantis_test.command.open", PermissionDefault.GAMEMASTER))
                    .executes(this.run(context -> {
                        throw CommandFailure.of(Tags.RED + "Closed");
                    })));
            root.then(literal("info").executes(this.run(context -> this.reply(context, Tags.GRAY + "Info"))));
            root.then(literal("self").executes(this.runAsPlayer((context, player) -> this.log.add(player.getScoreboardName()))));
            root.then(this.reloadCommand("atlantis_test.command.reload", PermissionDefault.GAMEMASTER));
            root.then(this.aboutCommand("about"));
            root.then(this.helpCommand());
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
