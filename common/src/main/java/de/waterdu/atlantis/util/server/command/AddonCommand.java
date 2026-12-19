package de.waterdu.atlantis.util.server.command;

import com.google.common.annotations.VisibleForTesting;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Placeholders;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.server.CommandRegistration;
import de.waterdu.atlantis.util.server.CommandUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.MessageUtils;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * A root command of an addon, built as a Brigadier tree. The name and the aliases can come from a config: the command
 * is built again when a read of a config changes them, and {@link #refresh()} builds it again on demand. Each node can
 * need a permission node with {@link #requires(String, PermissionDefault)}, so that a sender who may not use the node
 * does not see it in suggestions or in the command tree. A handler that {@link #run(Handler)} wraps is a flat sequence
 * of lookups: each lookup that fails throws a {@link CommandFailure} with a lang message, which the sender gets.
 *
 * <pre>{@code
 * public final class GymsCommand extends AddonCommand {
 *
 *     private static final CommandArgument<Gym> GYM = CommandArgument.named("gym", Gyms::all, Gym::name,
 *             input -> Strings.Gym.DoesntExist.warning(Placeholders.GYM.with(input)));
 *
 *     public String name() {
 *         return AquaGyms.CONFIG.orElse(Settings.class, new Settings()).command();
 *     }
 *
 *     protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
 *         root.then(this.reloadCommand("aquagyms.admin.reload", PermissionDefault.GAMEMASTER));
 *         root.then(literal("open")
 *                 .requires(this.requires("aquagyms.admin.open", PermissionDefault.GAMEMASTER))
 *                 .then(GYM.node().executes(this.run(context -> {
 *                     var gym = GYM.get(context);
 *                     gym.open();
 *                     this.reply(context, Strings.Gym.Opened.success(Placeholders.GYM.with(gym.name())));
 *                 }))));
 *     }
 * }
 * }</pre>
 *
 * Call {@code new GymsCommand().register()} in the setup method.
 */
public abstract class AddonCommand {

    private final Map<String, PermissionDefault> permissions = new ConcurrentHashMap<>();
    private @Nullable CommandRegistration registration;

    /**
     * Gives the main name of the command, without the {@code /}. Commands register before the configs load, so read
     * a name from a config with {@code CONFIG.orElse(Settings.class, new Settings())}, never with {@code CONFIG.get}.
     *
     * @return the main name
     */
    public abstract String name();

    /**
     * Gives the other names of the command. Read them from a config as {@link #name()} does.
     *
     * @return the aliases. The default has none.
     */
    public List<String> aliases() {
        return List.of();
    }

    /**
     * Adds the sub-commands to the root node of one name of the command. It runs for each name and for each build of
     * the command, so it must not change state.
     *
     * @param root the root node, a literal of the name
     */
    protected abstract void build(LiteralArgumentBuilder<CommandSourceStack> root);

    /**
     * Registers the command under its name and aliases, through {@link CommandRegistration}. The command belongs to
     * the calling addon, and its teardown removes it. Call it once, in the setup method.
     */
    public final void register() {
        this.registration = CommandRegistration.register(() -> CommandRegistration.names(this.name(), this.aliases()), this::register);
    }

    /**
     * Builds the command again with its current name and aliases, on the server thread. A read of a config that
     * changes them calls it automatically. Call it when code changes them without a read, for example an editor page.
     */
    public final void refresh() {
        if (this.registration != null) {
            this.registration.refresh();
        }
    }

    /**
     * Gives the permission nodes that the command checks through {@link #requires(String, PermissionDefault)}, with
     * their defaults. Atlantis declares these nodes when the command is built, so they need no
     * {@code @DynamicPermissions} method. A method that lists them can return this map.
     *
     * @return a copy of the nodes and their defaults
     */
    public final Map<String, PermissionDefault> permissions() {
        return new LinkedHashMap<>(this.permissions);
    }

    /**
     * Sends the command tree to the player again, so that the client shows the sub-commands that the player may use
     * now. A requirement that depends on data of the addon, such as a role, needs this when the data changes. It runs
     * on the server thread, and does nothing if the player left or no server runs.
     *
     * @param player the player, or {@code null} for none
     */
    public static void resend(@Nullable ServerPlayer player) {
        if (player == null) {
            return;
        }

        AddonCommand.onServerThread(() -> {
            var server = ServerUtils.server();
            if (server != null && !player.hasDisconnected()) {
                server.getCommands().sendCommands(player);
            }
        });
    }

    /**
     * Makes a literal node.
     *
     * @param name the literal
     * @return the builder of the node
     */
    public static LiteralArgumentBuilder<CommandSourceStack> literal(String name) {
        return Commands.literal(name);
    }

    /**
     * Makes the node of an argument. It is the same as {@link CommandArgument#node()}.
     *
     * @param argument the argument
     * @return the builder of the node
     */
    public static RequiredArgumentBuilder<CommandSourceStack, ?> argument(CommandArgument<?> argument) {
        return argument.node();
    }

    /**
     * Adds the sub-commands of each group to the root node. Call it in {@link #build(LiteralArgumentBuilder)} to build
     * a large command from one class for each group.
     *
     * @param root the root node
     * @param groups the groups, in the order of their sub-commands
     */
    protected final void addGroups(LiteralArgumentBuilder<CommandSourceStack> root, Group<?>... groups) {
        for (var group : groups) {
            group.build(root);
        }
    }

    /**
     * Makes a requirement that checks the permission node, and declares the node with its default. Give it to
     * {@code requires} of a node. A sender without the node does not see the node or the nodes below it. Combine it
     * with other tests through {@link Predicate#or}, for example to let leaders use a node of admins.
     *
     * @param node the permission node
     * @param fallback the default when no permission mod sets the node
     * @return the requirement
     */
    protected final Predicate<CommandSourceStack> requires(String node, PermissionDefault fallback) {
        if (this.permissions.putIfAbsent(node, fallback) == null) {
            Permissions.declare(node, fallback);
        }
        return CommandUtils.requires(node, fallback);
    }

    /**
     * Wraps a handler as a Brigadier command. A {@link CommandFailure} sends its message to the source. Another
     * exception is logged, and the source gets {@link #failedMessage()}.
     *
     * @param handler the handler
     * @return the command, which gives {@code 1} on success and {@code 0} on failure
     */
    protected final Command<CommandSourceStack> run(Handler handler) {
        return context -> {
            try {
                handler.run(context);
                return Command.SINGLE_SUCCESS;
            } catch (Exception e) {
                this.fail(context.getSource(), e);
                return 0;
            }
        };
    }

    /**
     * Wraps a handler that only players can use. Other sources, such as the console, get {@link #notPlayerMessage()}.
     *
     * @param handler the handler, which gets the player
     * @return the command
     */
    protected final Command<CommandSourceStack> runAsPlayer(PlayerHandler handler) {
        return this.run(context -> handler.run(context, this.player(context)));
    }

    /**
     * Gets the player that runs the command.
     *
     * @param context the context of the command
     * @return the player
     * @throws CommandFailure with {@link #notPlayerMessage()} if the source is not a player
     */
    protected final ServerPlayer player(CommandContext<CommandSourceStack> context) throws CommandFailure {
        if (context.getSource().getEntity() instanceof ServerPlayer player) {
            return player;
        }
        throw CommandFailure.of(this.notPlayerMessage());
    }

    /**
     * Continues a command on the server thread when the future completes, for example after
     * {@link CommandArgument#playerData}. A {@link CommandFailure}, thrown by the handler or as the cause of a failed
     * future, sends its message to the source. Another exception is logged, and the source gets
     * {@link #failedMessage()}.
     *
     * @param context the context of the command
     * @param future the future to wait for
     * @param handler gets the value of the future
     * @param <T> the type of the value
     */
    protected final <T> void later(CommandContext<CommandSourceStack> context, CompletableFuture<T> future, ResultHandler<T> handler) {
        var source = context.getSource();
        future.whenComplete((value, error) -> AddonCommand.onServerThread(() -> {
            try {
                if (error != null) {
                    throw AddonCommand.unwrap(error);
                }

                handler.accept(value);
            } catch (Throwable e) {
                this.fail(source, e);
            }
        }));
    }

    /**
     * Sends a message to the source of the command.
     *
     * @param context the context of the command
     * @param message the message: a {@code Text}, a {@code Component} or a {@code String} with formatting tags
     */
    protected final void reply(CommandContext<CommandSourceStack> context, Object message) {
        MessageUtils.send(message, context.getSource());
    }

    /**
     * Gives the ID of the mod or addon that owns the command. The common sub-commands use it to reload its configs and
     * to find its name, version and authors.
     *
     * @return the ID. The default is the ID of the addon that holds the class of the command.
     * @throws IllegalStateException if no addon holds the class. Override the method in a command of a mod.
     */
    protected String modId() {
        var owner = AddonOwnership.ownerOf(this.getClass());
        if (owner == null) {
            throw new IllegalStateException(this.getClass().getName() + " is not in an addon. Override modId().");
        }
        return owner;
    }

    /**
     * Makes the {@code reload} sub-command. It runs {@link #reload()}, which reads the lang file and every config of the
     * mod again, then sends {@link #reloadedMessage(boolean, Map)}.
     *
     * @param node the permission node of the sub-command
     * @param fallback the default of the node
     * @return the node, to add to the root with {@code then}
     */
    protected final LiteralArgumentBuilder<CommandSourceStack> reloadCommand(String node, PermissionDefault fallback) {
        return literal("reload")
                .requires(this.requires(node, fallback))
                .executes(this.run(context -> this.later(context, this.reload(), success -> this.reply(context, this.reloadedMessage(success, AtlantisConfig.readFailures(this.modId()))))));
    }

    /**
     * Reloads the mod for the {@code reload} sub-command. Override it to do more, for example to close pages that
     * hold old data before the read, or to check the data after it.
     *
     * @return a future of {@code true} if the reload was successful. The default is
     *     {@link AtlantisConfig#reload(String, java.util.Collection)} of every config of the mod, which also reads the
     *     lang file of the mod. An override that reloads named classes must also call
     *     {@link de.waterdu.atlantis.lang.LangRegistry#reload(String)} and use its result.
     */
    protected CompletableFuture<Boolean> reload() {
        return AtlantisConfig.reload(this.modId(), List.of());
    }

    /**
     * Gives the reply of the {@code reload} sub-command. Override it to give a lang message of the addon.
     *
     * @param success {@code true} if the reload was successful
     * @param failures the files that failed to read, relative to the config directory of the mod, with the error of
     *     each
     * @return the message
     */
    protected Object reloadedMessage(boolean success, Map<String, String> failures) {
        var name = TextUtils.escape(this.displayName());
        if (success) {
            return Tags.GREEN + "Reloaded " + Tags.WHITE + name + Tags.GREEN + ".";
        }

        if (failures.isEmpty()) {
            return Tags.RED + "Failed to reload " + Tags.WHITE + name + Tags.RED + ". See the log!";
        }

        return Tags.RED + "Reloaded " + Tags.WHITE + name + Tags.RED + ", but " + Tags.WHITE + TextUtils.count(failures.size(), "file", "files")
                + Tags.RED + " could not be read: " + Tags.WHITE + TextUtils.escape(String.join(", ", failures.keySet())) + Tags.RED + ". See the log!";
    }

    /**
     * Makes a sub-command that shows the name, the version and the authors of the mod, from its {@code addon.json} or
     * its mod metadata. Everyone can use it.
     *
     * @param literal the name of the sub-command, such as {@code about} or {@code version}
     * @return the node, to add to the root with {@code then}
     */
    protected final LiteralArgumentBuilder<CommandSourceStack> aboutCommand(String literal) {
        return literal(literal).executes(this.run(context -> {
            for (var message : this.aboutMessages()) {
                this.reply(context, message);
            }
        }));
    }

    /**
     * Gives the reply of the {@code about} sub-command. Override it to add lines, such as a link, or to give lang
     * messages of the addon.
     *
     * @return the messages, one for each line. The defaults are the texts {@code command.about_version}
     *     and {@code command.about_authors} of the lang file of Atlantis.
     */
    protected List<Object> aboutMessages() {
        var info = this.modInfo();
        var version = info == null ? Strings.Format.UnknownVersion.format().get() : TextUtils.escape(info.version());
        var messages = new ArrayList<Object>();
        messages.add(Strings.Command.AboutVersion.format(Placeholders.MOD.with(TextUtils.escape(this.displayName())), Placeholders.VERSION.with(version)));
        if (info != null && !info.authors().isEmpty()) {
            messages.add(Strings.Command.AboutAuthors.format(Placeholders.AUTHORS.with(TextUtils.escape(String.join(", ", info.authors())))));
        }

        return messages;
    }

    /**
     * Makes the {@code help} sub-command. It lists each sub-command that the sender may use, with its arguments, from
     * the command tree. Everyone can use it. It sends {@link #helpHeader(String)}, then
     * {@link #helpLine(String, String, Object)} for each sub-command.
     *
     * @return the node, to add to the root with {@code then}
     */
    protected final LiteralArgumentBuilder<CommandSourceStack> helpCommand() {
        return literal("help").executes(this.run(context -> {
            var root = context.getNodes().getFirst().getNode();
            var label = TextUtils.escape(root.getName());
            this.reply(context, this.helpHeader(label));
            var usages = new CommandDispatcher<CommandSourceStack>().getSmartUsage(root, context.getSource());
            for (var entry : usages.entrySet()) {
                var usage = AddonCommand.usage(entry.getValue(), root.getCommand() != null);
                this.reply(context, this.helpLine(label, TextUtils.escape(usage), this.helpDescription(entry.getKey().getName())));
            }
        }));
    }

    /**
     * Gives the usage of a sub-command for the help. When the root itself runs a command, Brigadier marks each
     * sub-command as optional with brackets around it, as {@code [help]}. In a list of sub-commands, each one is what
     * the sender types, so the help shows {@code help}.
     *
     * @param usage the usage that Brigadier gives for the sub-command
     * @param rootRuns {@code true} if the root runs a command
     * @return the usage without the brackets around it
     */
    @VisibleForTesting
    static String usage(String usage, boolean rootRuns) {
        if (rootRuns && usage.length() >= 2 && usage.startsWith("[") && usage.endsWith("]")) {
            return usage.substring(1, usage.length() - 1);
        }

        return usage;
    }

    /**
     * Gives the first line of the {@code help} sub-command. Override it to give a lang message of the addon.
     *
     * @param label the name of the command that the sender typed, escaped with {@link TextUtils#escape(String)}
     * @return the message. The default is the text {@code command.help_header} of the lang file of Atlantis, such as
     *     {@code Commands of /<label>:}.
     */
    protected Object helpHeader(String label) {
        return Strings.Command.HelpHeader.format(Placeholders.COMMAND.with("/" + label));
    }

    /**
     * Gives the line of one sub-command in the list of the {@code help} sub-command. Override it to give a lang message
     * of the addon.
     *
     * @param label the name of the command that the sender typed, escaped with {@link TextUtils#escape(String)}
     * @param usage the sub-command with its arguments, such as {@code leader add <gym> <player>}, escaped
     * @param description the description from {@link #helpDescription(String)}, or {@code null} if it has none
     * @return the message. The default is the text {@code command.help_line} of the lang file of Atlantis, such
     *     as {@code /<label> <usage>}, or {@code command.help_line_with_description} when there is a description.
     */
    protected Object helpLine(String label, String usage, @Nullable Object description) {
        var command = Placeholders.COMMAND.with("/" + label);
        if (description == null) {
            return Strings.Command.HelpLine.format(command, Placeholders.USAGE.with(usage));
        }
        return Strings.Command.HelpLineWithDescription.format(command, Placeholders.USAGE.with(usage), Placeholders.DESCRIPTION.with(TextUtils.asText(description)));
    }

    /**
     * Gives the description of a sub-command in the list of the {@code help} sub-command. Override it to give lang
     * messages of the addon.
     *
     * @param literal the name of the sub-command
     * @return the description, or {@code null} for none. The default has none.
     */
    protected @Nullable Object helpDescription(String literal) {
        return null;
    }

    /**
     * Gives the message for a source that is not a player, on a node that only players can use. Override it to give a
     * lang message of the addon.
     *
     * @return the message. The default is the text {@code command.not_a_player} of the lang file of Atlantis.
     */
    protected Object notPlayerMessage() {
        return Strings.Command.NotAPlayer.warning();
    }

    /**
     * Gives the message when a handler throws an exception that is not a {@link CommandFailure}. Override it to give a
     * lang message of the addon.
     *
     * @return the message. The default is the text {@code command.failed} of the lang file of Atlantis.
     */
    protected Object failedMessage() {
        return Strings.Command.Failed.warning();
    }

    /**
     * Registers the command under each name that no other command has (see {@link CommandRegistration#free}).
     *
     * @param dispatcher the dispatcher to register the command with
     */
    private void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var owner = AddonOwnership.ownerOf(this.getClass());
        for (var name : CommandRegistration.free(dispatcher, CommandRegistration.names(this.name(), this.aliases()), owner)) {
            var root = Commands.literal(name);
            this.build(root);
            dispatcher.register(root);
        }
    }

    /**
     * @return the metadata of the mod, or {@code null} if the loader does not know the mod
     */
    private @Nullable ModInfo modInfo() {
        var id = this.modId();
        for (var mod : Mods.modLoader().mods()) {
            if (mod.id().equals(id)) {
                return mod;
            }
        }
        return null;
    }

    /**
     * @return the display name of the mod, or its ID if the loader does not know the mod
     */
    private String displayName() {
        var info = this.modInfo();
        return info == null ? this.modId() : info.displayName();
    }

    /**
     * Sends the message of a failure to the source, or logs an unexpected exception and sends
     * {@link #failedMessage()}.
     *
     * @param source the source of the command
     * @param error the exception
     */
    private void fail(CommandSourceStack source, Throwable error) {
        if (error instanceof CommandFailure failure) {
            MessageUtils.send(failure.message(), source);
            return;
        }

        if (error instanceof CommandSyntaxException syntax) {
            source.sendFailure(ComponentUtils.fromMessage(syntax.getRawMessage()));
            return;
        }

        var owner = AddonOwnership.ownerOf(this.getClass());
        if (owner == null) {
            AtlantisLogger.error("Command /" + this.name() + " failed", error);
        } else {
            TridentLogger.logFor(owner, AtlantisLogger.Severity.ERROR, "Command /" + this.name() + " failed", error);
        }

        MessageUtils.send(this.failedMessage(), source);
    }

    /**
     * Gets the cause of a failed future.
     *
     * @param error the exception of the future
     * @return the cause, without the {@link CompletionException} around it
     */
    private static Throwable unwrap(Throwable error) {
        var cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    /**
     * Runs the task on the server thread, or at once if no server runs.
     *
     * @param task the task
     */
    private static void onServerThread(Runnable task) {
        var server = ServerUtils.server();
        if (server == null) {
            task.run();
            return;
        }

        server.execute(task);
    }

    /**
     * A group of sub-commands of a root command, in a class of its own. A group has the helpers of its root command,
     * so a large command needs no bridge methods. The helpers act as those of the root: the permission nodes go to
     * {@link AddonCommand#permissions()}, and the messages come from the overrides of the root.
     *
     * <pre>{@code
     * final class LeaderCommands extends AddonCommand.Group<GymsCommand> {
     *
     *     LeaderCommands(GymsCommand command) {
     *         super(command);
     *     }
     *
     *     protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
     *         root.then(literal("leader")
     *                 .requires(this.requires("aquagyms.admin.leader", PermissionDefault.GAMEMASTER))
     *                 .executes(this.runAsPlayer((context, player) -> new LeadersUI().open(player))));
     *     }
     * }
     * }</pre>
     *
     * In {@code GymsCommand.build}: {@code this.addGroups(root, new LeaderCommands(this), new BadgeCommands(this));}.
     *
     * @param <C> the type of the root command
     */
    public abstract static class Group<C extends AddonCommand> {

        private final C command;

        /**
         * Creates the group.
         *
         * @param command the root command
         */
        protected Group(C command) {
            this.command = command;
        }

        /**
         * Adds the sub-commands of the group to the root node. It runs for each name and for each build of the
         * command, so it must not change state.
         *
         * @param root the root node, a literal of the name
         */
        protected abstract void build(LiteralArgumentBuilder<CommandSourceStack> root);

        /**
         * @return the root command
         */
        protected final C command() {
            return this.command;
        }

        /**
         * Makes a literal node, as {@link AddonCommand#literal(String)} does.
         *
         * @param name the literal
         * @return the builder of the node
         */
        public static LiteralArgumentBuilder<CommandSourceStack> literal(String name) {
            return AddonCommand.literal(name);
        }

        /**
         * Makes the node of an argument, as {@link AddonCommand#argument(CommandArgument)} does.
         *
         * @param argument the argument
         * @return the builder of the node
         */
        public static RequiredArgumentBuilder<CommandSourceStack, ?> argument(CommandArgument<?> argument) {
            return AddonCommand.argument(argument);
        }

        /**
         * Makes a requirement with {@link AddonCommand#requires(String, PermissionDefault)} of the root command.
         *
         * @param node the permission node
         * @param fallback the default when no permission mod sets the node
         * @return the requirement
         */
        protected final Predicate<CommandSourceStack> requires(String node, PermissionDefault fallback) {
            return this.command.requires(node, fallback);
        }

        /**
         * Wraps a handler with {@link AddonCommand#run(Handler)} of the root command.
         *
         * @param handler the handler
         * @return the command
         */
        protected final Command<CommandSourceStack> run(Handler handler) {
            return this.command.run(handler);
        }

        /**
         * Wraps a handler that only players can use, with {@link AddonCommand#runAsPlayer(PlayerHandler)} of the root
         * command.
         *
         * @param handler the handler, which gets the player
         * @return the command
         */
        protected final Command<CommandSourceStack> runAsPlayer(PlayerHandler handler) {
            return this.command.runAsPlayer(handler);
        }

        /**
         * Gets the player that runs the command, with {@link AddonCommand#player(CommandContext)} of the root command.
         *
         * @param context the context of the command
         * @return the player
         * @throws CommandFailure with the message for sources that are not players
         */
        protected final ServerPlayer player(CommandContext<CommandSourceStack> context) throws CommandFailure {
            return this.command.player(context);
        }

        /**
         * Continues a command on the server thread, with
         * {@link AddonCommand#later(CommandContext, CompletableFuture, ResultHandler)} of the root command.
         *
         * @param context the context of the command
         * @param future the future to wait for
         * @param handler gets the value of the future
         * @param <T> the type of the value
         */
        protected final <T> void later(CommandContext<CommandSourceStack> context, CompletableFuture<T> future, ResultHandler<T> handler) {
            this.command.later(context, future, handler);
        }

        /**
         * Sends a message to the source of the command.
         *
         * @param context the context of the command
         * @param message the message: a {@code Text}, a {@code Component} or a {@code String} with formatting tags
         */
        protected final void reply(CommandContext<CommandSourceStack> context, Object message) {
            this.command.reply(context, message);
        }
    }

    /**
     * Runs a command.
     */
    @FunctionalInterface
    public interface Handler {

        /**
         * Runs the command.
         *
         * @param context the context of the command
         * @throws CommandSyntaxException to stop the command, usually a {@link CommandFailure}
         */
        void run(CommandContext<CommandSourceStack> context) throws CommandSyntaxException;
    }

    /**
     * Runs a command that only players can use.
     */
    @FunctionalInterface
    public interface PlayerHandler {

        /**
         * Runs the command.
         *
         * @param context the context of the command
         * @param player the player that runs the command
         * @throws CommandSyntaxException to stop the command, usually a {@link CommandFailure}
         */
        void run(CommandContext<CommandSourceStack> context, ServerPlayer player) throws CommandSyntaxException;
    }

    /**
     * Continues a command with a value.
     *
     * @param <T> the type of the value
     */
    @FunctionalInterface
    public interface ResultHandler<T> {

        /**
         * Continues the command.
         *
         * @param value the value
         * @throws CommandSyntaxException to stop the command, usually a {@link CommandFailure}
         */
        void accept(T value) throws CommandSyntaxException;
    }
}
