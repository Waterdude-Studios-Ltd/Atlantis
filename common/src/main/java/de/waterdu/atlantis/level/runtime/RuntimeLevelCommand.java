package de.waterdu.atlantis.level.runtime;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.self.AtlantisCommand;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.MessageUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * Builds the {@code /atlantis level} command, which lists, creates, removes and visits runtime levels. It needs the
 * permission {@value #PERMISSION} or operator level {@value #PERMISSION_LEVEL}.
 */
public final class RuntimeLevelCommand {

    /**
     * The permission that allows a source to use {@code /atlantis level}.
     */
    public static final String PERMISSION = "atlantis.level.manage";

    /**
     * The operator level that allows a source to use {@code /atlantis level} without {@value #PERMISSION}.
     */
    public static final int PERMISSION_LEVEL = 4;

    private static final String DELETE_FILES = "--delete-files";
    private static final String CONFIRM = "--confirm";
    private static final double MEMORY_BORDER = 512.0;

    private RuntimeLevelCommand() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Builds the {@code level} node of {@code /atlantis}.
     *
     * @return the command node
     */
    public static LiteralArgumentBuilder<CommandSourceStack> build() {
        var level = Commands.literal("level")
                .requires(RuntimeLevelCommand::canManage)
                .executes(RuntimeLevelCommand::list);

        level.then(Commands.literal("list").executes(RuntimeLevelCommand::list));

        var storage = Commands.argument("storage", StringArgumentType.word()).suggests((context, builder) -> SharedSuggestionProvider.suggest(new String[] {"transient", "persistent", "memory"}, builder))
                .executes(context -> RuntimeLevelCommand.create(context, ""))
                .then(Commands.argument("args", StringArgumentType.greedyString())
                        .executes(context -> RuntimeLevelCommand.create(context, StringArgumentType.getString(context, "args"))));
        level.then(Commands.literal("create")
                .then(Commands.argument("key", ResourceLocationArgument.id())
                        .then(Commands.literal("copy")
                                .then(Commands.argument("source", ResourceLocationArgument.id()).suggests(RuntimeLevelCommand.copyableLevels())
                                        .then(Commands.argument("dimensionType", ResourceLocationArgument.id()).suggests(RuntimeLevelCommand.dimensionTypes())
                                                .then(RuntimeLevelCommand.storageArgument(RuntimeLevelCommand::createCopy)))))
                        .then(Commands.literal("archive")
                                .then(Commands.argument("file", StringArgumentType.string()).suggests(RuntimeLevelCommand.archives())
                                        .then(Commands.argument("dimensionType", ResourceLocationArgument.id()).suggests(RuntimeLevelCommand.dimensionTypes())
                                                .then(RuntimeLevelCommand.storageArgument(context -> RuntimeLevelCommand.createArchive(context, null))
                                                        .then(Commands.argument("dimension", ResourceLocationArgument.id())
                                                                .executes(context -> RuntimeLevelCommand.createArchive(context, ResourceLocationArgument.getId(context, "dimension").toString())))))))
                        .then(Commands.argument("generator", ResourceLocationArgument.id()).suggests(RuntimeLevelCommand.generators())
                                .then(Commands.argument("dimensionType", ResourceLocationArgument.id()).suggests(RuntimeLevelCommand.dimensionTypes())
                                        .then(storage)))));

        level.then(Commands.literal("remove")
                .then(Commands.argument("level", ResourceLocationArgument.id()).suggests(RuntimeLevelCommand.runtimeLevels())
                        .executes(context -> RuntimeLevelCommand.remove(context, RemoveOptions.defaults()))
                        .then(Commands.literal(DELETE_FILES)
                                .executes(context -> RuntimeLevelCommand.askToConfirm(context, "remove " + ResourceLocationArgument.getId(context, "level") + " " + DELETE_FILES))
                                .then(Commands.literal(CONFIRM)
                                        .executes(context -> RuntimeLevelCommand.remove(context, RemoveOptions.deletingFiles()))))));

        level.then(Commands.literal("purge")
                .executes(context -> RuntimeLevelCommand.askToConfirm(context, "purge"))
                .then(Commands.literal(CONFIRM).executes(RuntimeLevelCommand::purge)));

        level.then(Commands.literal("tp")
                .then(Commands.argument("level", ResourceLocationArgument.id()).suggests(RuntimeLevelCommand.runtimeLevels())
                        .executes(context -> RuntimeLevelCommand.teleport(context, context.getSource().getPlayerOrException()))
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(context -> RuntimeLevelCommand.teleport(context, EntityArgument.getPlayer(context, "player"))))));

        level.then(Commands.literal("info")
                .then(Commands.argument("level", ResourceLocationArgument.id()).suggests(RuntimeLevelCommand.runtimeLevels())
                        .executes(RuntimeLevelCommand::info)));

        level.then(Commands.literal("evacuate")
                .then(Commands.argument("level", ResourceLocationArgument.id()).suggests(RuntimeLevelCommand.runtimeLevels())
                        .executes(RuntimeLevelCommand::evacuate)));

        level.then(Commands.literal("gc").executes(RuntimeLevelCommand::gc));

        return level;
    }

    /**
     * Checks if the source may use {@code /atlantis level}.
     *
     * @param source the source to check
     * @return {@code true} if the source has operator level {@value #PERMISSION_LEVEL} or the permission
     *     {@value #PERMISSION}
     */
    public static boolean canManage(CommandSourceStack source) {
        return source.hasPermission(PERMISSION_LEVEL) || Permissions.hasPermission(source, PERMISSION);
    }

    /**
     * Suggests the keys of the registered chunk generators.
     *
     * @return the suggestion provider
     */
    private static SuggestionProvider<CommandSourceStack> generators() {
        return (context, builder) -> SharedSuggestionProvider.suggestResource(AtlantisLevelRegistry.chunkGeneratorKeys(), builder);
    }

    /**
     * Suggests the keys of the dimension types in the registry.
     *
     * @return the suggestion provider
     */
    private static SuggestionProvider<CommandSourceStack> dimensionTypes() {
        return (context, builder) -> SharedSuggestionProvider.suggestResource(context.getSource().getServer().registryAccess().registryOrThrow(Registries.DIMENSION_TYPE).keySet(), builder);
    }

    /**
     * Suggests the keys of the runtime levels.
     *
     * @return the suggestion provider
     */
    private static SuggestionProvider<CommandSourceStack> runtimeLevels() {
        return (context, builder) -> SharedSuggestionProvider.suggestResource(RuntimeLevels.all().stream().map(runtime -> runtime.key().location()), builder);
    }

    /**
     * Gets the level key from the {@code level} argument.
     *
     * @param context the command context
     * @param name the name of the argument
     * @return the level key
     */
    private static ResourceKey<Level> levelKey(CommandContext<CommandSourceStack> context, String name) {
        return ResourceKey.create(Registries.DIMENSION, ResourceLocationArgument.getId(context, name));
    }

    /**
     * Lists the runtime levels with their storage mode, state, owner, players and loaded chunks.
     *
     * @param context the command context
     * @return the number of runtime levels
     */
    private static int list(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var all = RuntimeLevels.all();
        RuntimeLevelCommand.send(source, ChatFormatting.AQUA + "Runtime levels: " + ChatFormatting.WHITE + all.size());

        for (var runtime : all) {
            var level = runtime.level();
            var details = level == null ? "" : ChatFormatting.GRAY + ", " + TextUtils.count(level.players().size(), "player", "players") + ", " + TextUtils.count(level.getChunkSource().getLoadedChunksCount(), "chunk", "chunks");
            MessageUtils.send(ChatFormatting.GRAY + " - " + ChatFormatting.WHITE + runtime.key().location() + ChatFormatting.GRAY + " (" + runtime.spec().storage().name().toLowerCase() + ", " + runtime.state().name().toLowerCase() + ", owner " + runtime.owner() + ")" + details, source);
        }

        return all.size();
    }

    /**
     * Creates a runtime level from a registered chunk generator.
     *
     * @param context the command context
     * @param args the arguments for the chunk generator function, separated by spaces
     * @return 1 if the creation started, 0 if the storage mode is not valid
     */
    private static int create(CommandContext<CommandSourceStack> context, String args) {
        var generatorArgs = args.isBlank() ? new String[0] : Arrays.stream(args.trim().split("\\s+")).toArray(String[]::new);
        return RuntimeLevelCommand.submit(context, builder -> builder.generator(ResourceLocationArgument.getId(context, "generator"), generatorArgs));
    }

    /**
     * Creates a runtime level that copies a level that is not loaded.
     *
     * @param context the command context
     * @return 1 if the creation started, 0 otherwise
     */
    private static int createCopy(CommandContext<CommandSourceStack> context) {
        var source = RuntimeLevelCommand.levelKey(context, "source");
        return RuntimeLevelCommand.submit(context, builder -> builder.copyOf(source));
    }

    /**
     * Creates a runtime level that copies a dimension from an archive in {@link RuntimeLevels#archiveFolder()}.
     *
     * @param context the command context
     * @param dimension the dimension to copy from a world save, or {@code null} for the overworld
     * @return 1 if the creation started, 0 otherwise
     */
    private static int createArchive(CommandContext<CommandSourceStack> context, @Nullable String dimension) {
        var name = StringArgumentType.getString(context, "file");
        if (name.contains("/") || name.contains("\\") || name.contains("..") || !name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            RuntimeLevelCommand.send(context.getSource(), ChatFormatting.RED + "The archive must be the name of a " + ChatFormatting.WHITE + ".zip" + ChatFormatting.RED + " file in " + ChatFormatting.WHITE + RuntimeLevelCommand.archiveFolderName() + ChatFormatting.RED + "!");
            return 0;
        }

        var archive = RuntimeLevels.archiveFolder().resolve(name);
        return RuntimeLevelCommand.submit(context, builder -> builder.copyOfArchive(archive, dimension, CopyOptions.defaults()));
    }

    /**
     * Builds a spec from the {@code key}, {@code dimensionType} and {@code storage} arguments and a source, then
     * starts the creation and reports its result.
     *
     * @param context the command context
     * @param source sets the source of the chunks on the builder
     * @return 1 if the creation started, 0 if the storage mode is not valid
     */
    private static int submit(CommandContext<CommandSourceStack> context, Consumer<RuntimeLevelSpec.Builder> source) {
        var sender = context.getSource();
        var key = ResourceLocationArgument.getId(context, "key");
        var storageName = StringArgumentType.getString(context, "storage");
        StorageMode storage;
        switch (storageName) {
            case "transient" -> storage = StorageMode.TRANSIENT;
            case "persistent" -> storage = StorageMode.PERSISTENT;
            case "memory" -> storage = StorageMode.MEMORY;
            default -> {
                RuntimeLevelCommand.send(sender, ChatFormatting.RED + "The storage mode must be transient, persistent or memory, not " + ChatFormatting.WHITE + storageName + ChatFormatting.RED + "!");
                return 0;
            }
        }

        var builder = RuntimeLevelSpec.builder(key.getNamespace(), key.getPath())
                .dimensionType(ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocationArgument.getId(context, "dimensionType")))
                .storage(storage)
                .owner(sender.getTextName());
        if (storage == StorageMode.MEMORY) {
            builder.worldBorder(MEMORY_BORDER);
        }

        source.accept(builder);
        var spec = builder.build();
        RuntimeLevelCommand.send(sender, ChatFormatting.GRAY + "Creating " + ChatFormatting.WHITE + key + ChatFormatting.GRAY + "...");
        RuntimeLevels.create(spec).whenComplete((runtime, error) -> {
            if (error != null) {
                RuntimeLevelCommand.send(sender, ChatFormatting.RED + "Could not create " + ChatFormatting.WHITE + key + ChatFormatting.RED + ": " + ChatFormatting.GRAY + RuntimeLevelCommand.message(error));
            } else {
                RuntimeLevelCommand.send(sender, ChatFormatting.GREEN + "Created " + ChatFormatting.WHITE + key + ChatFormatting.GRAY + " (" + storageName + ")" + ChatFormatting.GREEN + ".");
            }
        });

        return 1;
    }

    /**
     * Gets the archive folder relative to the server folder, for messages.
     *
     * @return the archive folder
     */
    private static String archiveFolderName() {
        return Path.of("").toAbsolutePath().relativize(RuntimeLevels.archiveFolder().toAbsolutePath()).toString();
    }

    /**
     * Suggests the levels that are not loaded and can be copied.
     *
     * @return the suggestion provider
     */
    private static SuggestionProvider<CommandSourceStack> copyableLevels() {
        return (context, builder) -> SharedSuggestionProvider.suggestResource(RuntimeLevels.copyableLevels(context.getSource().getServer()).stream().map(ResourceKey::location), builder);
    }

    /**
     * Suggests the {@code .zip} files in {@link RuntimeLevels#archiveFolder()}.
     *
     * @return the suggestion provider
     */
    private static SuggestionProvider<CommandSourceStack> archives() {
        return (context, builder) -> {
            var folder = RuntimeLevels.archiveFolder();
            if (Files.isDirectory(folder)) {
                try (var files = Files.list(folder)) {
                    files.map(path -> path.getFileName().toString()).filter(name -> name.toLowerCase(Locale.ROOT).endsWith(".zip")).forEach(name -> builder.suggest(StringArgumentType.escapeIfRequired(name)));
                } catch (IOException e) {
                    return builder.buildFuture();
                }
            }
            return builder.buildFuture();
        };
    }

    /**
     * Creates the {@code storage} argument, which runs the given command.
     *
     * @param command the command to run
     * @return the argument builder
     */
    private static RequiredArgumentBuilder<CommandSourceStack, String> storageArgument(Command<CommandSourceStack> command) {
        return Commands.argument("storage", StringArgumentType.word())
                .suggests((context, builder) -> SharedSuggestionProvider.suggest(new String[] {"transient", "persistent", "memory"}, builder))
                .executes(command);
    }

    /**
     * Removes a runtime level.
     *
     * @param context the command context
     * @param options the options of the removal
     * @return always 1
     */
    private static int remove(CommandContext<CommandSourceStack> context, RemoveOptions options) {
        var source = context.getSource();
        var key = RuntimeLevelCommand.levelKey(context, "level");
        RuntimeLevelCommand.send(source, ChatFormatting.GRAY + "Removing " + ChatFormatting.WHITE + key.location() + ChatFormatting.GRAY + "...");
        var runtime = RuntimeLevels.get(key).orElse(null);
        RuntimeLevels.remove(key, options).whenCompleteAsync((ignored, error) -> {
            if (error != null) {
                RuntimeLevelCommand.send(source, ChatFormatting.RED + "Could not remove " + ChatFormatting.WHITE + key.location() + ChatFormatting.RED + ": " + ChatFormatting.GRAY + RuntimeLevelCommand.message(error));
            } else if (runtime == null || runtime.spec().storage() != StorageMode.PERSISTENT) {
                RuntimeLevelCommand.send(source, ChatFormatting.GREEN + "Removed " + ChatFormatting.WHITE + key.location() + ChatFormatting.GREEN + ".");
            } else if (!options.deleteFiles()) {
                RuntimeLevelCommand.send(source, ChatFormatting.GREEN + "Removed " + ChatFormatting.WHITE + key.location() + ChatFormatting.GREEN + ". Its files are kept.");
            } else if (runtime.trashedTo() != null) {
                RuntimeLevelCommand.send(source, ChatFormatting.GREEN + "Removed " + ChatFormatting.WHITE + key.location() + ChatFormatting.GREEN + ". Its files are in the trash until " + ChatFormatting.WHITE + "/atlantis level purge" + ChatFormatting.GREEN + ".");
            } else {
                RuntimeLevelCommand.send(source, ChatFormatting.RED + "Removed " + ChatFormatting.WHITE + key.location() + ChatFormatting.RED + ", but its files could not be moved to the trash! They stay in " + ChatFormatting.WHITE + runtime.directory() + ChatFormatting.RED + "!");
            }
        }, source.getServer());

        return 1;
    }

    /**
     * Tells the source to repeat a destructive command with {@value #CONFIRM}.
     *
     * @param context the command context
     * @param command the command without {@code /atlantis level} and without {@value #CONFIRM}
     * @return always 0
     */
    private static int askToConfirm(CommandContext<CommandSourceStack> context, String command) {
        RuntimeLevelCommand.send(context.getSource(), ChatFormatting.YELLOW + "This deletes files. Run " + ChatFormatting.WHITE + "/atlantis level " + command + " " + CONFIRM + ChatFormatting.YELLOW + " to continue.");
        return 0;
    }

    /**
     * Deletes the folders of removed persistent levels that are in the trash.
     *
     * @param context the command context
     * @return always 1
     */
    private static int purge(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        RuntimeLevels.purgeTrash().whenCompleteAsync((count, error) -> {
            if (error != null) {
                RuntimeLevelCommand.send(source, ChatFormatting.RED + "Could not empty the trash: " + ChatFormatting.GRAY + RuntimeLevelCommand.message(error));
            } else {
                RuntimeLevelCommand.send(source, ChatFormatting.GREEN + "Deleted " + ChatFormatting.WHITE + count + ChatFormatting.GREEN + (count == 1 ? " folder" : " folders") + " from the trash.");
            }
        }, source.getServer());
        return 1;
    }

    /**
     * Teleports a player to the top block at 0, 0 of a live runtime level.
     *
     * @param context the command context
     * @param player the player to teleport
     * @return 1 if the player was teleported, 0 otherwise
     */
    private static int teleport(CommandContext<CommandSourceStack> context, ServerPlayer player) {
        var source = context.getSource();

        var key = RuntimeLevelCommand.levelKey(context, "level");
        var runtime = RuntimeLevels.get(key).orElse(null);
        var level = runtime == null ? null : runtime.level();
        if (level == null || !runtime.state().acceptsPlayers()) {
            RuntimeLevelCommand.send(source, ChatFormatting.RED + "There is no live runtime level " + ChatFormatting.WHITE + key.location() + ChatFormatting.RED + "!");
            return 0;
        }

        var y = Math.max(level.getHeight(Heightmap.Types.MOTION_BLOCKING, 0, 0), level.getMinBuildHeight() + 1);
        player.teleportTo(level, 0.5, y, 0.5, player.getYRot(), player.getXRot());
        RuntimeLevelCommand.send(source, ChatFormatting.GRAY + "Teleported " + ChatFormatting.WHITE + player.getScoreboardName() + ChatFormatting.GRAY + " to " + ChatFormatting.WHITE + key.location() + ChatFormatting.GRAY + ".");

        return 1;
    }

    /**
     * Shows everything about a runtime level.
     *
     * @param context the command context
     * @return 1 if the level exists, 0 otherwise
     */
    private static int info(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var key = RuntimeLevelCommand.levelKey(context, "level");
        var runtime = RuntimeLevels.get(key).orElse(null);
        if (runtime == null) {
            RuntimeLevelCommand.send(source, ChatFormatting.RED + "There is no runtime level " + ChatFormatting.WHITE + key.location() + ChatFormatting.RED + "!");
            return 0;
        }

        var spec = runtime.spec();
        RuntimeLevelCommand.send(source, ChatFormatting.AQUA + "" + ChatFormatting.BOLD + "Runtime Level: " + ChatFormatting.WHITE + key.location());
        RuntimeLevelCommand.line(source, "State", runtime.state().name().toLowerCase(Locale.ROOT));
        RuntimeLevelCommand.line(source, "Storage", spec.storage().name().toLowerCase(Locale.ROOT));
        RuntimeLevelCommand.line(source, "Owner", runtime.owner() + (runtime.tineOwner() == null ? "" : spec.tiedToOwner() ? " (Tine, tied)" : " (Tine, not tied)"));
        RuntimeLevelCommand.line(source, "Source", RuntimeLevelCommand.describe(spec.source()));
        RuntimeLevelCommand.line(source, "Dimension type", spec.dimensionType().location().toString());
        RuntimeLevelCommand.line(source, "World border", spec.worldBorderSize() == null ? "follows the overworld" : spec.worldBorderSize() + " blocks");
        RuntimeLevelCommand.line(source, "Created", runtime.created().toString());
        RuntimeLevelCommand.line(source, "Expires", runtime.expiresAt() == null ? "never" : runtime.expiresAt().toString());
        RuntimeLevelCommand.line(source, "Folder", String.valueOf(runtime.directory()));
        var level = runtime.level();
        if (level != null) {
            RuntimeLevelCommand.line(source, "Players", String.valueOf(level.players().size()));
            RuntimeLevelCommand.line(source, "Loaded chunks", String.valueOf(level.getChunkSource().getLoadedChunksCount()));
            var bukkitWorld = HybridLevels.bukkitWorldName(level);
            if (bukkitWorld != null) {
                RuntimeLevelCommand.line(source, "Bukkit world", bukkitWorld);
            }

            if (spec.storage() == StorageMode.MEMORY) {
                RuntimeLevelCommand.line(source, "Chunks in memory", MemoryLevels.pinnedChunks(key) + " of " + (spec.chunkCap() == null ? "the default cap" : spec.chunkCap()));
            }
        }

        return 1;
    }

    /**
     * Sends one line of {@code info}.
     *
     * @param source the source
     * @param name the name of the value
     * @param value the value
     */
    private static void line(CommandSourceStack source, String name, String value) {
        MessageUtils.send(ChatFormatting.GRAY + " - " + name + ": " + ChatFormatting.WHITE + value, source);
    }

    /**
     * Describes the source of the chunks of a level.
     *
     * @param source the source
     * @return the description
     */
    private static String describe(LevelSource source) {
        if (source instanceof LevelSource.Generator generator) {
            return "generator " + generator.key() + (generator.args().isEmpty() ? "" : " " + String.join(" ", generator.args()));
        } else if (source instanceof LevelSource.GeneratorSupplier) {
            return "generator function";
        } else if (source instanceof LevelSource.CopyLevel copy) {
            return "copy of " + copy.source().location();
        } else if (source instanceof LevelSource.CopyArchive archive) {
            return "copy of the archive " + archive.archive().getFileName() + (archive.dimension() == null ? "" : " (" + archive.dimension() + ")");
        }
        return source.getClass().getSimpleName();
    }

    /**
     * Moves every player out of a runtime level without removing it.
     *
     * @param context the command context
     * @return always 1
     */
    private static int evacuate(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var key = RuntimeLevelCommand.levelKey(context, "level");
        RuntimeLevels.evacuate(key).whenComplete((moved, error) -> {
            if (error != null) {
                RuntimeLevelCommand.send(source, ChatFormatting.RED + "Could not evacuate " + ChatFormatting.WHITE + key.location() + ChatFormatting.RED + ": " + ChatFormatting.GRAY + RuntimeLevelCommand.message(error));
            } else {
                RuntimeLevelCommand.send(source, ChatFormatting.GREEN + "Moved " + ChatFormatting.WHITE + TextUtils.count(moved, "player", "players") + ChatFormatting.GREEN + " out of " + ChatFormatting.WHITE + key.location() + ChatFormatting.GREEN + ".");
            }
        });
        return 1;
    }

    /**
     * Runs the garbage collector and lists the removed levels that are still in memory.
     *
     * @param context the command context
     * @return the number of removed levels that are still in memory
     */
    private static int gc(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var reachable = RuntimeLevels.reachableRemovedLevels();
        if (reachable.isEmpty()) {
            RuntimeLevelCommand.send(source, ChatFormatting.GRAY + "Nothing to clean up.");
        } else {
            RuntimeLevelCommand.send(source, ChatFormatting.YELLOW + "Removed levels still in memory: " + ChatFormatting.WHITE + String.join(ChatFormatting.YELLOW + ", " + ChatFormatting.WHITE, reachable) + ChatFormatting.YELLOW + ".");
        }
        return reachable.size();
    }

    /**
     * Gets the message of a failure, without the wrapping exception of a future. The message ends with an
     * exclamation mark.
     *
     * @param error the failure
     * @return the message
     */
    private static String message(Throwable error) {
        var cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        var text = String.valueOf(cause.getMessage()).strip();
        while (text.endsWith(".") || text.endsWith("!")) {
            text = text.substring(0, text.length() - 1);
        }

        if (cause instanceof RuntimeLevelException exception) {
            text += " (" + exception.reason() + ")";
        }

        return text + "!";
    }

    /**
     * Sends a message with the Atlantis prefix to the source.
     *
     * @param source the source
     * @param message the message
     */
    private static void send(CommandSourceStack source, String message) {
        MessageUtils.send(AtlantisCommand.PREFIX.compile().append(message), source);
    }
}
