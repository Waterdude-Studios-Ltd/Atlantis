package de.waterdu.atlantis.util.server;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.text.Placeholder;
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.selector.EntitySelectorParser;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Holds a command line that runs as the server. It can contain entity selectors and placeholders such as
 * {@code %player%}. Fill the placeholders with {@link #prepareContext()}.
 *
 * @param value the command, without the {@code /}
 */
public record Command(String value) {

    public static final char SELECTOR_CHAR = '@';

    /**
     * The name of the player, {@code %player%}. {@link CommandContext#player(String)} fills it.
     */
    public static final Placeholder PLAYER = Placeholder.of("player");
    /**
     * The x coordinate of the position, as an integer, {@code %x%}. {@link CommandContext#position(LevelPosition)}
     * fills it.
     */
    public static final Placeholder X = Placeholder.of("x");
    /**
     * The y coordinate of the position, as an integer, {@code %y%}.
     */
    public static final Placeholder Y = Placeholder.of("y");
    /**
     * The z coordinate of the position, as an integer, {@code %z%}.
     */
    public static final Placeholder Z = Placeholder.of("z");
    /**
     * The ID of the dimension of the position, such as {@code minecraft:overworld}, {@code %dimension%}.
     */
    public static final Placeholder DIMENSION = Placeholder.of("dimension");

    /**
     * Creates a command from a string.
     *
     * @param command the command line
     * @return the command
     */
    public static Command of(String command) {
        return new Command(command);
    }

    /**
     * Creates a command from the raw string of a text.
     *
     * @param text the text that holds the command line
     * @return the command
     */
    public static Command of(Text text) {
        return new Command(text.get());
    }

    /**
     * Creates a context to fill the placeholders of this command and run it.
     *
     * @return a new context for this command
     */
    public CommandContext prepareContext() {
        return new CommandContext(this);
    }

    /**
     * Collects the placeholder values and the selector source for a command, then runs it or defers it.
     */
    public static class CommandContext {

        private final Command command;
        private CommandSourceStack source;
        private String player;
        private LevelPosition position;
        private final Map<String, String> placeholders = new HashMap<>();

        /**
         * Creates a context for the command.
         *
         * @param command the command that {@link #execute()} and {@link #defer()} use, or {@code null} for none
         */
        private CommandContext(Command command) {
            this.command = command;
        }

        /**
         * A context without a command. Use {@link #execute(Command)} or {@link #defer(Command)} with it.
         */
        public static CommandContext empty() {
            return new CommandContext(null);
        }

        /**
         * Fills {@code %player%} with the name of the player. Does nothing when the player is not found.
         */
        public CommandContext player(Object player) {
            var reference = PlayerReference.find(player);
            if (reference != null) {
                this.player = reference.name();
            }

            return this;
        }

        /**
         * Fills {@code %player%} with the name.
         *
         * @param player the name of the player
         * @return this context
         */
        public CommandContext player(String player) {
            this.player = player;
            return this;
        }

        /**
         * Uses the server as the source for the entity selectors in the command.
         *
         * @return this context
         */
        public CommandContext serverSource() {
            return this.source(null);
        }

        /**
         * Only the entity selectors in the command use this source: the server, at operator level 4, at the position,
         * rotation and level of the player, with the player as {@code @s}. The command always runs as the server.
         *
         * @param player the player to use as the source. null uses the server.
         * @return this context
         */
        public CommandContext source(ServerPlayer player) {
            var server = ServerUtils.server().createCommandSourceStack();
            this.source = player == null ? server : server.withEntity(player).withPosition(player.position()).withRotation(player.getRotationVector()).withLevel(player.serverLevel());
            return this;
        }

        /**
         * Fills the position placeholders with the position of the entity.
         *
         * @param entity the entity to get the position from
         * @return this context
         */
        public CommandContext position(Entity entity) {
            return this.position(LevelPosition.of(entity));
        }

        /**
         * Fills {@code %x%}, {@code %y%} and {@code %z%} with the coordinates truncated to integers,
         * and {@code %dimension%} with the level id.
         */
        public CommandContext position(LevelPosition position) {
            this.position = position;
            return this;
        }

        /**
         * Fills a placeholder with the name of a player. Does nothing when the player is not found.
         *
         * @param placeholder the placeholder, such as {@code %leader%}
         * @param player a UUID, name, Player, PlayerReference or PlayerData
         * @return this context
         */
        public CommandContext extraPlayer(Placeholder placeholder, Object player) {
            var reference = PlayerReference.find(player);
            if (reference != null) {
                this.placeholders.put(placeholder.name(), reference.name());
            }

            return this;
        }

        /**
         * Fills placeholders of the addon, such as {@code %gym%}. A later value replaces an earlier value of the same
         * name. {@link #player(String)} and {@link #position(LevelPosition)} win over a value of their names.
         *
         * @param values the value of each placeholder, made with {@link Placeholder#with(Object)}
         * @return this context
         */
        public CommandContext placeholders(Placeholder.Value... values) {
            for (var value : values) {
                this.placeholders.put(value.placeholder().name(), value.text());
            }
            return this;
        }

        /**
         * Runs the command of this context with {@link #execute(Command)}. If the context has no command, it does
         * nothing.
         */
        public void execute() {
            this.execute(this.command);
        }

        /**
         * Fills the placeholders, then runs the command as the server. Errors are logged.
         * If a word after a space starts with {@code @}, it is an entity selector. Then the command runs once for each
         * entity that matches, with the player name or entity UUID in place of the selector.
         */
        public void execute(Command command) {
            if (command != null) {
                this.compile(command).execute();
            }
        }

        /**
         * Prepares the command of this context with {@link #defer(Command)}.
         *
         * @return the commands to run later, or a new empty executable if the context has no command
         */
        public Executable defer() {
            return this.defer(this.command);
        }

        /**
         * {@link #execute(Command)}, but returns the commands to run later. The placeholders and selectors are resolved now.
         */
        public Executable defer(Command command) {
            if (command != null) {
                return this.compile(command);
            }
            return new Executable();
        }

        /**
         * Fills the placeholders of the command and resolves its first entity selector. Only a word that is a selector
         * in the command itself counts; text that a placeholder puts in is never a selector. If no source is set, it
         * sets the server as the source.
         *
         * @param command the command to prepare
         * @return one command for each selected entity, the filled command if it has no selector, or no command if the
         *     selector fails
         */
        private Executable compile(Command command) {
            var executable = new Executable();
            if (this.source == null) {
                this.serverSource();
            }

            var words = command.value.split(" ", -1);
            var selectorIndex = -1;
            for (var i = 1; i < words.length; i++) {
                if (words[i].startsWith(String.valueOf(SELECTOR_CHAR))) {
                    selectorIndex = i;
                    break;
                }
            }

            var values = this.values();
            for (var i = 0; i < words.length; i++) {
                words[i] = Placeholder.fill(words[i], values);
            }

            if (selectorIndex < 0) {
                executable.add(String.join(" ", words));
                return executable;
            }

            try {
                var selector = new EntitySelectorParser(new StringReader(words[selectorIndex]), true).parse();
                for (var entity : selector.findEntities(this.source)) {
                    var target = entity instanceof Player ? entity.getName().getString() : entity.getStringUUID();
                    executable.add(TextUtils.concatExcept(selectorIndex, target, " ", words));
                }
            } catch (CommandSyntaxException e) {
                AtlantisLogger.warn("Skipped the command '{}', its selector {} failed: {}", command.value, words[selectorIndex], e.getMessage());
            }

            return executable;
        }

        /**
         * Collects the text of each placeholder of this context, by name.
         *
         * @return the values of the placeholders of the addon, then of the player and the position
         */
        private Map<String, String> values() {
            var values = new HashMap<>(this.placeholders);
            if (this.player != null) {
                values.put(PLAYER.name(), this.player);
            }

            if (this.position != null) {
                values.put(X.name(), String.valueOf((int) this.position.x()));
                values.put(Y.name(), String.valueOf((int) this.position.y()));
                values.put(Z.name(), String.valueOf((int) this.position.z()));
                values.put(DIMENSION.name(), this.position.levelKey().location().toString());
            }

            return values;
        }
    }

    /**
     * Holds prepared command lines to run as the server.
     */
    public static class Executable {

        private final List<String> commands = new ArrayList<>();

        /**
         * Creates an executable without commands.
         */
        private Executable() {
            // noop
        }

        /**
         * @return the prepared command lines, in order. The list cannot be changed.
         */
        public List<String> commands() {
            return List.copyOf(this.commands);
        }

        /**
         * Adds a command line to run.
         *
         * @param command the command line
         */
        public void add(String command) {
            this.commands.add(command);
        }

        /**
         * {@link #execute()}, but stops and throws at the first command that fails.
         *
         * @throws CommandSyntaxException if a command does not parse
         */
        public void executeUnsafe() throws CommandSyntaxException {
            for (var command : this.commands) {
                ServerUtils.performCommand(command);
            }
        }

        /**
         * Runs each command as the server. Logs the commands that fail. When the handler of another command calls this,
         * the commands run after that handler returns.
         */
        public void execute() {
            for (var command : this.commands) {
                try {
                    ServerUtils.performCommand(command);
                } catch (CommandSyntaxException e) {
                    AtlantisLogger.error("Failed to execute command '{}': {}", command, e.getMessage());
                }
            }
        }
    }

    /**
     * Reads and writes a {@link Command} as a JSON string.
     */
    public static class TypeAdapter implements JsonDeserializer<Command>, JsonSerializer<Command> {

        /**
         * Creates a command from the string value of the JSON element.
         *
         * @param json the JSON element
         * @param typeOfT the type to read
         * @param context the deserialization context
         * @return the command
         */
        @Override
        public Command deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            return Command.of(json.getAsString());
        }

        /**
         * Writes the command line as a JSON string.
         *
         * @param src the command to write
         * @param typeOfSrc the type to write
         * @param context the serialization context
         * @return the JSON string
         */
        @Override
        public JsonElement serialize(Command src, Type typeOfSrc, JsonSerializationContext context) {
            return new JsonPrimitive(src.value);
        }
    }
}
