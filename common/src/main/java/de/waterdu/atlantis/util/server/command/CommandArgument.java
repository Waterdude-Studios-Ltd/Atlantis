package de.waterdu.atlantis.util.server.command;

import com.google.common.annotations.VisibleForTesting;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import de.waterdu.atlantis.Placeholders;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.ReadFailureException;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import de.waterdu.atlantis.util.java.UUIDUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.Util;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Describes one argument of a Brigadier command: its name, its Brigadier type, its suggestions and how its value is
 * read. Keep each argument in a constant, add it to the tree with {@link #node()}, and read it in the handler with
 * {@link #get(CommandContext)}. Atlantis cannot add argument types that the client does not know, so the arguments use
 * the types of Brigadier and read the value on the server. That way clients of every loader, and vanilla clients, can
 * read the command tree (see {@link VanillaArguments}). A value that is not valid throws a {@link CommandFailure}
 * with the message of the addon. The typed text in that message is escaped with {@link TextUtils#escape(String)}.
 *
 * <pre>{@code
 * static final CommandArgument<Gym> GYM = CommandArgument.named("gym", Gyms::all, Gym::name,
 *         input -> Strings.Gym.DoesntExist.warning(Placeholders.GYM.with(input)));
 *
 * root.then(AddonCommand.literal("open").then(GYM.node().executes(this.run(context -> GYM.get(context).open()))));
 * }</pre>
 *
 * @param <T> the type of the value
 */
public final class CommandArgument<T> {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern NOT_A_WORD = Pattern.compile("[^0-9a-z_.+-]");

    private final String name;
    private final ArgumentType<?> type;
    private final @Nullable SuggestionProvider<CommandSourceStack> suggestions;
    private final Resolver<T> resolver;

    /**
     * Creates an argument. Prefer the factories, which use only types that every client can read. Give a type of
     * Brigadier or Minecraft here, such as {@code StringArgumentType.word()} or {@code BlockPosArgument.blockPos()}. A
     * type of another mod, or of the addon itself, reaches only clients with that mod: a vanilla client or a client of
     * another loader cannot join a Fabric server, and does not get the command from a NeoForge server. A type that no
     * registry knows stops the server from sending the command tree, so no player can join.
     * {@link VanillaArguments#isVanilla} tells if a type is safe, and {@code CommandRegistry} logs a warning for each
     * node with a type that is not.
     *
     * @param name the name of the argument, unique among the arguments of one command path
     * @param type the Brigadier type, which must be a type of Brigadier or Minecraft
     * @param suggestions gives the suggestions, or {@code null} for the suggestions of the type
     * @param resolver reads the value from the context
     */
    public CommandArgument(String name, ArgumentType<?> type, @Nullable SuggestionProvider<CommandSourceStack> suggestions, Resolver<T> resolver) {
        this.name = name;
        this.type = type;
        this.suggestions = suggestions;
        this.resolver = resolver;
    }

    /**
     * Makes an argument of a whole number between the bounds. The client checks the bounds.
     *
     * @param name the name of the argument
     * @param min the smallest value
     * @param max the largest value
     * @return the argument
     */
    public static CommandArgument<Integer> integer(String name, int min, int max) {
        return new CommandArgument<>(name, IntegerArgumentType.integer(min, max), null, IntegerArgumentType::getInteger);
    }

    /**
     * Makes an argument of {@code true} or {@code false}.
     *
     * @param name the name of the argument
     * @return the argument
     */
    public static CommandArgument<Boolean> bool(String name) {
        return new CommandArgument<>(name, BoolArgumentType.bool(), null, BoolArgumentType::getBool);
    }

    /**
     * Makes an argument of one word: letters, digits and {@code _ - . +}.
     *
     * @param name the name of the argument
     * @return the argument
     */
    public static CommandArgument<String> word(String name) {
        return new CommandArgument<>(name, StringArgumentType.word(), null, StringArgumentType::getString);
    }

    /**
     * Makes an argument of the rest of the input, with spaces. It must be the last argument. Escape the text with
     * {@link TextUtils#escape(String)} before you show it.
     *
     * @param name the name of the argument
     * @return the argument
     */
    public static CommandArgument<String> text(String name) {
        return new CommandArgument<>(name, StringArgumentType.greedyString(), null, StringArgumentType::getString);
    }

    /**
     * Makes an argument of an online player, by name. It suggests the names of the online players.
     *
     * @param name the name of the argument
     * @param notFound gives the message when no online player has the typed name. It gets the escaped typed name.
     * @return the argument
     */
    public static CommandArgument<ServerPlayer> player(String name, Function<String, ?> notFound) {
        return new CommandArgument<>(name, StringArgumentType.word(), CommandArgument::suggestPlayers, (context, argument) -> {
            var input = StringArgumentType.getString(context, argument);
            var player = CommandArgument.onlinePlayer(input);
            if (player == null) {
                throw CommandFailure.of(notFound.apply(TextUtils.escape(input)));
            }

            return player;
        });
    }

    /**
     * Makes an argument of the player data of a player who can be offline, by name or by UUID, with or without dashes.
     * It suggests the names of the online players. The value is a future, because the data can need a read from
     * storage: continue with {@link AddonCommand#later}, which runs on the server thread. The future fails with a
     * {@link CommandFailure} if no player has the name, or the player has no data. If the stored data of the player
     * cannot be read ({@link ReadFailureException}), the future fails with a {@link CommandFailure} with the text
     * {@code command.player_data_unreadable} of Atlantis' lang file, and the command logs nothing more, because the
     * storage logged the failure.
     *
     * @param name the name of the argument
     * @param config the config proxy of the addon
     * @param type the player data class
     * @param notFound gives the message when there is no such player or data. It gets the escaped typed text.
     * @param <D> the player data type
     * @return the argument
     */
    public static <D extends Configuration> CommandArgument<CompletableFuture<D>> playerData(String name, AtlantisConfigProxy.Impl config, Class<D> type, Function<String, ?> notFound) {
        return CommandArgument.playerData(name, config, type, notFound, input -> Strings.Command.PlayerDataUnreadable.warning(Placeholders.PLAYER.with(input)));
    }

    /**
     * Makes an argument of the player data of a player who can be offline, as
     * {@link #playerData(String, AtlantisConfigProxy.Impl, Class, Function)} does, with a message of the addon for a
     * player whose stored data cannot be read.
     *
     * <pre>{@code
     * static final CommandArgument<CompletableFuture<Player>> PLAYER = CommandArgument.playerData("player", CONFIG, Player.class,
     *         input -> Strings.Command.PlayerDoesntExist.warning(Placeholders.PLAYER.with(input)),
     *         input -> Strings.Command.PlayerDataUnreadable.warning(Placeholders.PLAYER.with(input)));
     * }</pre>
     *
     * @param name the name of the argument
     * @param config the config proxy of the addon
     * @param type the player data class
     * @param notFound gives the message when there is no such player or data. It gets the escaped typed text.
     * @param unreadable gives the message when the stored data of the player cannot be read. It gets the escaped
     *     typed text.
     * @param <D> the player data type
     * @return the argument
     */
    public static <D extends Configuration> CommandArgument<CompletableFuture<D>> playerData(String name, AtlantisConfigProxy.Impl config, Class<D> type, Function<String, ?> notFound, Function<String, ?> unreadable) {
        return new CommandArgument<>(name, StringArgumentType.word(), CommandArgument::suggestPlayers, (context, argument) -> {
            var input = StringArgumentType.getString(context, argument);
            var uuid = CommandArgument.uuid(input);
            var future = uuid == null ? CompletableFuture.<D>completedFuture(null) : config.get(type, uuid);
            return future.handle((data, error) -> {
                if (error != null) {
                    throw CommandArgument.readError(error, () -> unreadable.apply(TextUtils.escape(input)));
                }

                if (data == null) {
                    throw new CompletionException(CommandFailure.of(notFound.apply(TextUtils.escape(input))));
                }

                return data;
            });
        });
    }

    /**
     * Makes an argument of one of a list of named values. The names are matched as plain text, without color codes
     * and formatting tags, without case, and with {@code _} for spaces. Other characters that a word cannot hold are
     * left out. The argument suggests the names in that form.
     *
     * @param name the name of the argument
     * @param values gives the values by their names. It runs for each suggestion and each read, so it must only read
     *     values in memory.
     * @param notFound gives the message when no value has the typed name. It gets the escaped typed text.
     * @param <T> the type of the values
     * @return the argument
     */
    public static <T> CommandArgument<T> named(String name, Supplier<? extends Map<String, ? extends T>> values, Function<String, ?> notFound) {
        return new CommandArgument<>(
            name,
            StringArgumentType.word(),
            (context, builder) -> SharedSuggestionProvider.suggest(CommandArgument.byKey(values.get()).keySet(), builder),
            (context, argument) -> {
                var input = StringArgumentType.getString(context, argument);
                var value = CommandArgument.byKey(values.get()).get(CommandArgument.key(input));
                if (value == null) {
                    throw CommandFailure.of(notFound.apply(TextUtils.escape(input)));
                }

                return value;
            }
        );
    }

    /**
     * Makes an argument of one of a collection of values, each named by a function. See
     * {@link #named(String, Supplier, Function)}.
     *
     * @param name the name of the argument
     * @param values gives the values
     * @param nameOf gives the name of a value, which can hold formatting tags
     * @param notFound gives the message when no value has the typed name. It gets the escaped typed text.
     * @param <T> the type of the values
     * @return the argument
     */
    public static <T> CommandArgument<T> named(String name, Supplier<? extends Collection<? extends T>> values, Function<? super T, String> nameOf, Function<String, ?> notFound) {
        return CommandArgument.named(name, () -> {
            var map = new LinkedHashMap<String, T>();
            for (var value : values.get()) {
                map.putIfAbsent(nameOf.apply(value), value);
            }
            return map;
        }, notFound);
    }

    /**
     * Gives the form of a name that the named arguments match and suggest: plain text in lower case, with {@code _}
     * for each run of spaces, and only the characters that a Brigadier word can hold.
     *
     * @param name the name, which can hold color codes and formatting tags
     * @return the key of the name
     */
    public static String key(String name) {
        var plain = TextUtils.plain(name).trim().toLowerCase(Locale.ROOT);
        return NOT_A_WORD.matcher(WHITESPACE.matcher(plain).replaceAll("_")).replaceAll("");
    }

    /**
     * @return the name of the argument
     */
    public String name() {
        return this.name;
    }

    /**
     * Makes the Brigadier node of the argument, with its suggestions. Add children and {@code executes} to it.
     *
     * @return a new builder of the node
     */
    public RequiredArgumentBuilder<CommandSourceStack, ?> node() {
        var builder = Commands.argument(this.name, this.type);
        return this.suggestions == null ? builder : builder.suggests(this.suggestions);
    }

    /**
     * Reads the value of the argument.
     *
     * @param context the context of the command
     * @return the value
     * @throws CommandSyntaxException if the value is not valid, usually a {@link CommandFailure} with the message of
     *     the addon
     */
    public T get(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        return this.resolver.resolve(context, this.name);
    }

    /**
     * Gives the text that the sender typed for the argument, escaped with {@link TextUtils#escape(String)}, so that
     * it can go into a message.
     *
     * @param context the context of the command
     * @return the escaped text
     */
    public String typed(CommandContext<CommandSourceStack> context) {
        for (var node : context.getNodes()) {
            if (node.getNode().getName().equals(this.name)) {
                return TextUtils.escape(node.getRange().get(context.getInput()));
            }
        }
        return "";
    }

    /**
     * Maps the values by the keys of their names. The first value of a key wins.
     *
     * @param values the values by their names
     * @param <T> the type of the values
     * @return the values by key
     */
    private static <T> Map<String, T> byKey(Map<String, ? extends T> values) {
        var map = new LinkedHashMap<String, T>();
        for (var entry : values.entrySet()) {
            var key = CommandArgument.key(entry.getKey());
            if (!key.isEmpty()) {
                map.putIfAbsent(key, entry.getValue());
            }
        }
        return map;
    }

    /**
     * Gives the error that a read of player data fails with: a {@link CommandFailure} with the message if the stored
     * data cannot be read, else the error of the read.
     *
     * @param error the error of the read
     * @param unreadable gives the message for stored data that cannot be read
     * @return the error, as the future of the argument fails with it
     */
    private static CompletionException readError(Throwable error, Supplier<?> unreadable) {
        var cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }

        if (cause instanceof ReadFailureException) {
            return new CompletionException(CommandFailure.of(unreadable.get()));
        }

        return error instanceof CompletionException completion ? completion : new CompletionException(error);
    }

    /**
     * Suggests the names of the online players.
     *
     * @param context the context of the command
     * @param builder the builder of the suggestions
     * @return the future of the suggestions
     */
    private static CompletableFuture<Suggestions> suggestPlayers(CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
        return SharedSuggestionProvider.suggest(ServerUtils.playerNames(), builder);
    }

    /**
     * Finds an online player by name, without case.
     *
     * @param name the name
     * @return the player, or {@code null} if no online player has the name
     */
    private static @Nullable ServerPlayer onlinePlayer(String name) {
        var players = ServerUtils.playerList();
        return players == null ? null : players.getPlayerByName(name);
    }

    /**
     * Finds the UUID of a player from a UUID with or without dashes, the name of an online player, or a name that
     * {@link UUIDNameCache} knows.
     *
     * @param input the typed text
     * @return the UUID, or {@code null} if no player is known by the text
     */
    @VisibleForTesting
    static @Nullable UUID uuid(String input) {
        try {
            return UUIDUtils.fromString(input);
        } catch (IllegalArgumentException ignored) {}

        var online = CommandArgument.onlinePlayer(input);
        if (online != null) {
            return online.getUUID();
        }

        var cached = UUIDNameCache.get(input);
        return cached.equals(Util.NIL_UUID) ? null : cached;
    }

    /**
     * Reads the value of an argument from the context.
     *
     * @param <T> the type of the value
     */
    @FunctionalInterface
    public interface Resolver<T> {

        /**
         * Reads the value.
         *
         * @param context the context of the command
         * @param name the name of the argument
         * @return the value
         * @throws CommandSyntaxException if the value is not valid
         */
        T resolve(CommandContext<CommandSourceStack> context, String name) throws CommandSyntaxException;
    }
}
