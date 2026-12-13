package de.waterdu.atlantis.util.server.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.trident.TineOwnership;
import de.waterdu.atlantis.util.server.CommandRegistration;
import de.waterdu.atlantis.util.server.CommandUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.MessageUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * A root command of a Tine, built as a Brigadier tree. The name and the aliases can come from a config: the command is
 * built again when a read of a config changes them, and {@link #refresh()} builds it again on demand. Each node can
 * need a permission node with {@link #requires(String, PermissionDefault)}, so that a sender who may not use the node
 * does not see it in suggestions or in the command tree. A handler that {@link #run(Handler)} wraps is a flat sequence
 * of lookups: each lookup that fails throws a {@link CommandFailure} with a lang message, which the sender gets.
 *
 * <pre>{@code
 * public final class GymsCommand extends TineCommand {
 *
 *     private static final CommandArgument<Gym> GYM = CommandArgument.named("gym", Gyms::all, Gym::name,
 *             input -> Messages.negative("gymDoesntExist", input));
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
 *                     this.reply(context, Messages.positive("gymOpened", gym.name()));
 *                 }))));
 *     }
 * }
 * }</pre>
 *
 * Call {@code new GymsCommand().register()} in the Barb.
 */
public abstract class TineCommand {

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
     * the calling Tine, and its teardown removes it. Call it once, in the Barb.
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
        future.whenComplete((value, error) -> TineCommand.onServerThread(() -> {
            try {
                if (error != null) {
                    throw TineCommand.unwrap(error);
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
     * Gives the message for a source that is not a player, on a node that only players can use. Override it to give a
     * lang message of the Tine.
     *
     * @return the message
     */
    protected Object notPlayerMessage() {
        return "<red>Only players can use this command!";
    }

    /**
     * Gives the message when a handler throws an exception that is not a {@link CommandFailure}. Override it to give a
     * lang message of the Tine.
     *
     * @return the message
     */
    protected Object failedMessage() {
        return "<red>The command failed. See the log!";
    }

    /**
     * Registers the command under each name.
     *
     * @param dispatcher the dispatcher to register the command with
     */
    private void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        for (var name : CommandRegistration.names(this.name(), this.aliases())) {
            if (name.isEmpty()) {
                continue;
            }

            var root = Commands.literal(name);
            this.build(root);
            dispatcher.register(root);
        }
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

        AtlantisLogger.error("Command /" + this.name() + " of " + TineOwnership.ownerOf(this.getClass()).orElse("a mod") + " failed", error);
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
