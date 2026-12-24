package de.waterdu.atlantis.self;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.Lists;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Placeholders;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.lang.LangFile;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.level.runtime.RuntimeLevelCommand;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.level.schematic.Schematics;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.version.UpdateChecker;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionCheck;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionStatus;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.PermissionRegistry;
import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.self.decoration.DecorationEditor;
import de.waterdu.atlantis.trident.TridentCommand;
import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.button.Decorations;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageRegistry;
import de.waterdu.atlantis.ui.test.TestPage;
import de.waterdu.atlantis.util.concurrency.Concurrency;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.level.LevelUtils;
import de.waterdu.atlantis.util.server.BrigadierUtils;
import de.waterdu.atlantis.util.server.CommandRegistry;
import de.waterdu.atlantis.util.server.CommandUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.MessageUtils;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Builds the {@code /atlantis} command, runs the version check of the mods and sends the Atlantis messages.
 */
public class AtlantisCommand {

    private static final AtomicBoolean READY = new AtomicBoolean(false);
    private static final AtomicBoolean SCHEDULED = new AtomicBoolean(false);
    private static final List<MutableComponent> OUTDATED_MODS = new CopyOnWriteArrayList<>();
    private static final long VERSION_CHECK_DELAY_SECONDS = 30;
    private static final int MAX_CHANGES = 5;
    private static final int MAX_CHANGE_LENGTH = 60;
    /**
     * The ids of Pixelmon and the mods by Water. Empty until {@link #setup()} runs.
     */
    public static final List<String> ATLANTIS_MODS = new ArrayList<>();

    public static final String ID = "atlantis";

    private static final String PIXELMON_ID = "pixelmon";

    public static final String COMMAND_NAME = "atlantis";
    public static final List<String> COMMAND_ALIAS = Lists.newArrayList();
    /**
     * The permission that allows a source to use {@code /atlantis}. Each subcommand has the permission
     * {@code atlantis.command.<subcommand>}.
     */
    public static final String PERMISSION = "atlantis.command";
    /**
     * The permission that shows the outdated mods to a player who logs in.
     */
    public static final String UPDATES_PERMISSION = "atlantis.notify.updates";

    private static final List<String> ATLANTIS_MOD_NAMES = new CopyOnWriteArrayList<>();

    private AtlantisCommand() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Registers the {@code /atlantis} command with its {@code mods}, {@code reload}, {@code permissions},
     * {@code logpages}, {@code schematics}, {@code decorate}, {@code testpage}, {@code levelinfo}, {@code goto},
     * {@code trident}, {@code level} and {@code prompt} subcommands. Everyone may use {@code /atlantis} by default. The
     * other subcommands need operator level 2 by default, except {@code trident} and {@code level}, which need level 4,
     * and {@code prompt}, which every player may use.
     *
     * @param dispatcher the dispatcher to register the command with
     */
    public static void makeCommand(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = Commands.literal(COMMAND_NAME)
                .requires(CommandUtils.requires(PERMISSION, PermissionDefault.ALL))
                .executes(context -> {
                    MessageUtils.send(AtlantisCommand.aboutMessage(AtlantisCommand.ATLANTIS_MOD_NAMES), context);
                    return 0;
                });

        root.then(Commands.literal("mods")
                .requires(CommandUtils.requires(PERMISSION + ".mods", PermissionDefault.GAMEMASTER))
                .executes(context -> {
                    MessageUtils.send(AtlantisCommand.modList(Mods.modLoader().mods()), context);
                    return 0;
                })
        );

        root.then(Commands.literal("reload")
                .requires(CommandUtils.requires(PERMISSION + ".reload", PermissionDefault.GAMEMASTER))
                .executes(context -> {
                    var source = context.getSource();
                    var langFailed = !LangRegistry.reload(Atlantis.ID) && LangRegistry.isLoaded(Atlantis.ID);
                    var settings = Atlantis.CONFIG.config(Settings.class);
                    var decorations = Atlantis.CONFIG.config(Decorations.class);
                    CompletableFuture.allOf(settings.read(), decorations.read()).whenCompleteAsync((done, error) -> {
                        PermissionRegistry.runProviders();

                        if (error != null) {
                            MessageUtils.send(AtlantisCommand.prefixed(Tags.RED + "Failed to reload the Atlantis configuration" + (langFailed ? " and lang file" : "") + ". See the log!"), source);
                            return;
                        }

                        var failed = new TreeSet<String>(settings.readFailures().keySet());
                        failed.addAll(decorations.readFailures().keySet());
                        if (langFailed) {
                            failed.add(LangFile.OWNER_FILE);
                        }

                        MessageUtils.send(AtlantisCommand.prefixed(AtlantisCommand.reloadedMessage(failed)), source);
                    }, source.getServer());
                    return 0;
                })
        );

        root.then(Commands.literal("permissions")
                .requires(CommandUtils.requires(PERMISSION + ".permissions", PermissionDefault.GAMEMASTER))
                .executes(context -> AtlantisCommand.listPermissions(context.getSource(), null))
                .then(Commands.argument("owner", StringArgumentType.word())
                        .suggests((context, builder) -> SharedSuggestionProvider.suggest(Permissions.nodes().stream().flatMap(node -> node.owners().stream()).distinct(), builder))
                        .executes(context -> AtlantisCommand.listPermissions(context.getSource(), StringArgumentType.getString(context, "owner")))
                )
        );

        root.then(Commands.literal("logpages")
                .requires(CommandUtils.requiresPlayer(PERMISSION + ".logpages", PermissionDefault.GAMEMASTER))
                .executes(context -> {
                    if (context.getSource().isPlayer()) {
                        var player = context.getSource().getPlayer();
                        if (Atlantis.listeners().toggleClasspathTracking(player)) {
                            MessageUtils.send(AtlantisCommand.prefixed(Tags.GREEN + "Now logging opened page names to chat and console."), context.getSource());
                        } else {
                            MessageUtils.send(AtlantisCommand.prefixed(Tags.GRAY + "No longer logging opened page names to chat and console."), context.getSource());
                        }
                        return 0;
                    }
                    return -1;
                })
        );

        var schematics = Commands.literal("schematics")
                .requires(CommandUtils.requires(PERMISSION + ".schematics", PermissionDefault.GAMEMASTER));

        schematics.then(Commands.literal("undo").executes(context -> {
            var history = Schematics.pollHistory();
            if (history == null) {
                MessageUtils.send(AtlantisCommand.prefixed(Tags.RED + "Nothing to undo!"), context.getSource());
                return 0;
            }

            MessageUtils.send(AtlantisCommand.prefixed(Tags.GRAY + "Reverting schematic placement."), context.getSource());
            history.restore();
            MessageUtils.send(AtlantisCommand.prefixed(Tags.GREEN + "Schematic reverted!"), context.getSource());
            return 1;
        }));
        schematics.then(Commands.literal("reload").executes(context -> {
            var source = context.getSource();
            Schematics.reload().whenCompleteAsync((result, error) -> {
                if (error != null) {
                    MessageUtils.send(AtlantisCommand.prefixed(Tags.RED + "Failed to reload schematics!"), source);
                } else if (result.failed() > 0) {
                    MessageUtils.send(AtlantisCommand.prefixed(Tags.RED + "Reloaded " + Tags.WHITE + TextUtils.count(result.loaded(), "schematic", "schematics") + Tags.RED + ", but " + Tags.WHITE + result.failed() + Tags.RED + (result.failed() == 1 ? " file" : " files") + " could not be read. See the log!"), source);
                } else {
                    MessageUtils.send(AtlantisCommand.prefixed(Tags.GREEN + "Reloaded " + Tags.WHITE + TextUtils.count(result.loaded(), "schematic", "schematics") + Tags.GREEN + "."), source);
                }
            }, source.getServer());
            return 1;
        }));
        schematics.then(Commands.literal("place")
                .then(Commands.argument("schematic", StringArgumentType.string()).suggests(BrigadierUtils.suggest(Schematics.ids(), SuggestionsBuilder::suggest))
                        .then(Commands.argument("location", BlockPosArgument.blockPos())
                                .then(Commands.argument("strategy", StringArgumentType.string()).suggests(BrigadierUtils.suggest("floor", "airborne"))
                                        .then(Commands.argument("dimension", DimensionArgument.dimension())
                                                .executes(context -> {
                                                    var schematic = Schematics.get(StringArgumentType.getString(context, "schematic"));
                                                    var location = BlockPosArgument.getBlockPos(context, "location");
                                                    var strategy = StringArgumentType.getString(context, "strategy");
                                                    var floor = strategy.equalsIgnoreCase("floor");
                                                    var airborne = strategy.equalsIgnoreCase("airborne");
                                                    var dimension = DimensionArgument.getDimension(context, "dimension");

                                                    if (schematic == null) {
                                                        MessageUtils.send(AtlantisCommand.prefixed(Tags.RED + "Invalid schematic!"), context);
                                                        return -1;
                                                    }

                                                    if (!floor && !airborne) {
                                                        MessageUtils.send(AtlantisCommand.prefixed(Tags.RED + "Invalid placement strategy!"), context);
                                                        return -1;
                                                    }

                                                    if (floor) {
                                                        while (location.getY() > dimension.getMinBuildHeight() && dimension.getBlockState(location).isAir()) {
                                                            location = location.below();
                                                        }

                                                        location = location.above();
                                                    }

                                                    var settings = Settings.get();
                                                    var finalPos = new BlockPos(location);

                                                    MessageUtils.send(AtlantisCommand.prefixed(
                                                                    Tags.GRAY + "Placing schematic " + Tags.WHITE + TextUtils.escape(schematic.name()) +
                                                                            Tags.GRAY + " at x " + Tags.WHITE + finalPos.getX() +
                                                                            Tags.GRAY + " y " + Tags.WHITE + finalPos.getY() +
                                                                            Tags.GRAY + " z " + Tags.WHITE + finalPos.getZ() +
                                                                            Tags.GRAY + " in level " + Tags.WHITE + dimension.dimension().location() +
                                                                            Tags.GRAY + " with placement strategy " + Tags.WHITE + TextUtils.escape(strategy) +
                                                                            Tags.GRAY + "."
                                                            ),
                                                            context.getSource()
                                                    );

                                                    if (settings.isSchematicAsync()) {
                                                        schematic.placeAsync(
                                                                dimension,
                                                                finalPos,
                                                                settings.isSchematicIgnoreAir(),
                                                                settings.getSchematicBlocksPerStep(),
                                                                settings.getSchematicTicksPerStep()
                                                        ).whenComplete((result, err) -> AtlantisCommand.reportPlacement(context.getSource(), schematic.name(), err));
                                                    } else {
                                                        Concurrency.sync(() -> {
                                                            schematic.place(dimension, finalPos, 1, settings.isSchematicIgnoreAir());
                                                            MessageUtils.send(AtlantisCommand.prefixed(Tags.GREEN + "Schematic placed!"), context.getSource());
                                                        });
                                                    }

                                                    return 0;
                                                })
                                        )
                                )
                        )
                )
        );

        root.then(schematics);

        root.then(Commands.literal("decorate")
                .requires(CommandUtils.requiresPlayer(PERMISSION + ".decorate", PermissionDefault.GAMEMASTER))
                .then(Commands.argument("page", ResourceLocationArgument.id())
                        .suggests((context, builder) -> SharedSuggestionProvider.suggestResource(PageRegistry.keys().stream().map(Key::key), builder))
                        .executes(context -> {
                            if (context.getSource().isPlayer()) {
                                var player = context.getSource().getPlayer();
                                var key = new Key<Page>(ResourceLocationArgument.getId(context, "page"));
                                var page = PageRegistry.get(key);
                                if (page != null) {
                                    new DecorationEditor(page).open(player);
                                    return 0;
                                }

                                MessageUtils.send(AtlantisCommand.prefixed(Tags.RED + "No page is registered as " + key + "."), context.getSource());
                            }
                            return -1;
                        })
                )
        );

        root.then(Commands.literal("testpage")
                .requires(CommandUtils.requiresPlayer(PERMISSION + ".testpage", PermissionDefault.GAMEMASTER))
                .executes(context -> {
                    if (context.getSource().isPlayer()) {
                        var player = context.getSource().getPlayer();
                        new TestPage().open(player);
                        return 0;
                    }
                    return -1;
                }));

        root.then(Commands.literal("levelinfo")
                .requires(CommandUtils.requiresPlayer(PERMISSION + ".levelinfo", PermissionDefault.GAMEMASTER))
                .executes(context -> {
                    if (context.getSource().getEntity() instanceof Entity entity) {
                        if (entity.level() instanceof ServerLevel level) {
                            MessageUtils.send(AtlantisCommand.prefixed(Tags.AQUA + Tags.BOLD + "Level Info"), context.getSource());
                            MessageUtils.send(Tags.GRAY + "Dimension Key: " + Tags.WHITE + level.dimension().location(), context.getSource());
                            MessageUtils.send(Tags.GRAY + "Chunk Generator: " + Tags.WHITE + level.getChunkSource().getGenerator().getClass().getSimpleName(), context.getSource());
                            MessageUtils.send(Tags.GRAY + "Dimension Type: " + Tags.WHITE + ServerUtils.key(Registries.DIMENSION_TYPE, level.dimensionType()), context.getSource());
                            MessageUtils.send(Tags.GRAY + "Level Seed: " + Tags.WHITE + level.getSeed(), context.getSource());
                            return 0;
                        }
                    } else {
                        MessageUtils.send(AtlantisCommand.prefixed(Tags.RED + "Not in a level!"), context.getSource());
                    }
                    return -1;
                }));

        root.then(Commands.literal("goto")
                .requires(CommandUtils.requiresPlayer(PERMISSION + ".goto", PermissionDefault.GAMEMASTER))
                .then(Commands.argument("dimension", ResourceLocationArgument.id())
                        .suggests((context, builder) -> SharedSuggestionProvider.suggestResource(context.getSource().getServer().levelKeys().stream().map(ResourceKey::location), builder))
                        .executes(context -> {
                            if (context.getSource().isPlayer()) {
                                var entity = context.getSource().getPlayer();
                                var key = ResourceKey.create(Registries.DIMENSION, ResourceLocationArgument.getId(context, "dimension"));
                                var level = context.getSource().getServer().getLevel(key);
                                if (level == null || !RuntimeLevels.acceptsPlayers(key)) {
                                    MessageUtils.send(AtlantisCommand.prefixed(Tags.RED + "There is no level " + Tags.WHITE + key.location() + Tags.RED + " that players can enter!"), context.getSource());
                                    return -1;
                                }

                                var safe = AtlantisCommand.gotoTarget(level, entity.blockPosition());
                                var target = safe == null ? LevelUtils.clampToLevel(level, entity.blockPosition()) : safe;
                                boolean sameColumn = target.getX() == entity.getBlockX() && target.getZ() == entity.getBlockZ();
                                double x = sameColumn ? entity.getX() : target.getX() + 0.5;
                                double z = sameColumn ? entity.getZ() : target.getZ() + 0.5;
                                entity.teleportTo(level, x, target.getY(), z, entity.getYRot(), entity.getXRot());
                                var message = Tags.GRAY + "Teleported to " + Tags.WHITE + level.dimension().location() + Tags.GRAY;
                                MessageUtils.send(AtlantisCommand.prefixed(message + (safe == null ? ", but no safe position was found." : ".")), context.getSource());
                                return 0;
                            }
                            return -1;
                        })
                ));

        root.then(TridentCommand.build());
        root.then(RuntimeLevelCommand.build());
        root.then(ChatPrompt.command());

        dispatcher.register(root);
    }

    /**
     * Sends the known permission nodes with their defaults and owners.
     *
     * @param source the source to send the nodes to
     * @param owner the mod or addon whose nodes to send, or {@code null} for all nodes
     * @return the number of nodes sent
     */
    private static int listPermissions(CommandSourceStack source, @Nullable String owner) {
        var nodes = Permissions.nodes().stream().filter(node -> owner == null || node.owners().contains(owner)).toList();
        if (nodes.isEmpty()) {
            var message = owner == null ? "No permission nodes are known!" : "No permission nodes of " + Tags.WHITE + TextUtils.escape(owner) + Tags.RED + " are known!";
            MessageUtils.send(AtlantisCommand.prefixed(Tags.RED + message), source);
            return 0;
        }

        var of = owner == null ? "" : " of " + Tags.WHITE + TextUtils.escape(owner) + Tags.GRAY;
        MessageUtils.send(AtlantisCommand.prefixed(Tags.GRAY + "Known permission nodes" + of + ": " + Tags.WHITE + nodes.size() + Tags.GRAY + "."), source);
        for (var node : nodes) {
            MessageUtils.send(Tags.WHITE + TextUtils.escape(node.node()) + Tags.GRAY + ", default " + Tags.WHITE + node.fallback() + Tags.GRAY + ", from " + Tags.WHITE + TextUtils.escape(String.join(", ", node.owners())), source);
        }

        return nodes.size();
    }

    /**
     * Finds where {@code /atlantis goto} puts a player: a safe position in the column of the player, else a safe
     * position in the column of the spawn of the level.
     *
     * @param level the target level
     * @param from the block position of the player
     * @return the position of the feet of the player, or {@code null} if neither column has a safe position
     */
    private static @Nullable BlockPos gotoTarget(ServerLevel level, BlockPos from) {
        var safe = LevelUtils.safeStandingPosition(level, from);
        return safe != null ? safe : LevelUtils.safeStandingPosition(level, level.getSharedSpawnPos());
    }

    /**
     * Gives the reply of {@code /atlantis reload} after the configs were read.
     *
     * @param failed the files that failed to read, relative to the config directory of Atlantis
     * @return the message, without the prefix
     */
    private static String reloadedMessage(Collection<String> failed) {
        if (failed.isEmpty()) {
            return Tags.GREEN + "Reloaded the Atlantis configuration, lang file, decorations and permission providers.";
        }

        var files = failed.stream().map(file -> "config/" + Atlantis.ID + "/" + file).toList();
        return Tags.RED + "Reloaded the permission providers and the other files, but " + Tags.WHITE + TextUtils.count(files.size(), "file", "files")
                + Tags.RED + " could not be read: " + Tags.WHITE + TextUtils.escape(String.join(", ", files)) + Tags.RED + ". See the log!";
    }

    /**
     * Puts the Atlantis prefix, the text {@code prefixes.prefix} of the lang file, in front of a message. The admin
     * commands of Atlantis use it.
     *
     * @param message the message, as any value that {@link TextUtils#asComponent(Object)} accepts
     * @return a new component with the prefix, then the message. It has no prefix while the lang file of Atlantis is
     *     not loaded.
     */
    @ApiStatus.Internal
    public static MutableComponent prefixed(Object message) {
        var prefix = LangRegistry.message(Atlantis.ID, LangFile.PREFIX);
        var component = prefix != null ? TextUtils.asComponent(prefix.get(false, false)) : Component.empty();
        return component.append(TextUtils.asComponent(message));
    }

    /**
     * Registers the command and finds the mods by Water.
     */
    public static void setup() {
        CommandRegistry.register(AtlantisCommand::makeCommand);
        AtlantisCommand.findAtlantisMods();
    }

    /**
     * Queues the version check of the mods, which runs 30 seconds later on {@link Atlantis#THREAD_POOL}. It waits up
     * to 30 more seconds for the checks of {@link UpdateChecker}, then fills the list of outdated mods and marks the
     * command as ready. Calls after the first do nothing.
     */
    public static void scheduleVersionCheck() {
        if (!AtlantisCommand.SCHEDULED.compareAndSet(false, true)) {
            return;
        }
        Atlantis.THREAD_POOL.schedule(() -> UpdateChecker.all()
                .completeOnTimeout(null, AtlantisCommand.VERSION_CHECK_DELAY_SECONDS, TimeUnit.SECONDS)
                .thenRunAsync(AtlantisCommand::findOutdatedMods, Atlantis.THREAD_POOL.getPool()), AtlantisCommand.VERSION_CHECK_DELAY_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Adds each outdated mod to the list of outdated mods, then marks the command as ready.
     */
    private static void findOutdatedMods() {
        for (var mod : Mods.modLoader().mods()) {
            var check = mod.versionCheck().get();
            if (AtlantisCommand.isOutdated(check.status())) {
                AtlantisCommand.OUTDATED_MODS.add(AtlantisCommand.describe(mod, check));
            }
        }

        AtlantisLogger.info("Atlantis is ready.");
        AtlantisCommand.READY.set(true);
    }

    /**
     * Builds the reply of {@code /atlantis mods}. It has each mod from the start, with what its version check found so far,
     * and says so while a check still runs.
     *
     * @param mods the mods
     * @return the message
     */
    @VisibleForTesting
    static MutableComponent modList(List<ModInfo> mods) {
        var names = new ArrayList<MutableComponent>();
        var pending = false;
        for (var mod : mods) {
            var check = mod.versionCheck().get();
            pending |= check.status() == VersionStatus.PENDING;
            names.add(AtlantisCommand.describe(mod, check));
        }

        return AtlantisCommand.listMods(Tags.GRAY + (pending ? "Mods (checking for updates): " : "Mods: "), Tags.GRAY, names);
    }

    /**
     * Builds a list of mods with the prefix in front.
     *
     * @param heading the text before the names, with its tags
     * @param separator the tag of the comma between the names
     * @param mods the names of the mods, as {@link #describe(ModInfo, VersionCheck)} makes them
     * @return the message
     */
    @VisibleForTesting
    static MutableComponent listMods(String heading, String separator, List<MutableComponent> mods) {
        var message = AtlantisCommand.prefixed(heading);
        for (var i = 0; i < mods.size(); i++) {
            if (i > 0) {
                message.append(TextUtils.asComponent(separator + ", "));
            }

            message.append(mods.get(i));
        }

        return message;
    }

    /**
     * Builds the name of the mod, colored by the result of its version check. Its hover text shows the versions,
     * the homepage and, for an outdated mod, the changes. A click opens the homepage of an outdated mod, otherwise
     * the issue tracker.
     *
     * @param mod the mod
     * @param check the result of the version check of the mod
     * @return the component with the name of the mod
     */
    @VisibleForTesting
    static MutableComponent describe(ModInfo mod, VersionCheck check) {
        var status = check.status();
        var latest = check.target() == null ? "?" : check.target();
        var color = Tags.YELLOW;
        var versionColor = Tags.YELLOW;
        String result;
        switch (status) {
            case UP_TO_DATE, BETA -> {
                color = Tags.GREEN;
                versionColor = Tags.GREEN;
                latest = mod.version();
                result = status == VersionStatus.BETA ?
                        Tags.LIGHT_PURPLE + Tags.BOLD + "β" + Tags.close(Tags.BOLD) + " Up to date (beta)" :
                        Tags.GREEN + Tags.BOLD + "✓" + Tags.close(Tags.BOLD) + " Up to date";
            }
            case OUTDATED, BETA_OUTDATED -> {
                color = Tags.RED;
                versionColor = Tags.RED;
                result = Tags.RED + Tags.BOLD + "✗" + Tags.close(Tags.BOLD) + " Outdated" + (status == VersionStatus.BETA_OUTDATED ? " (beta)" : "");
            }
            case AHEAD -> {
                color = Tags.GOLD;
                versionColor = Tags.GOLD;
                result = Tags.GOLD + "★ Ahead of latest";
            }
            case PENDING -> result = Tags.YELLOW + Tags.BOLD + "…" + Tags.close(Tags.BOLD) + " Checking for updates";
            case UNSUPPORTED -> {
                versionColor = Tags.WHITE;
                result = Tags.GRAY + "Version checking is disabled";
            }
            case NO_URL -> {
                versionColor = Tags.WHITE;
                result = Tags.GRAY + "This mod has no update URL";
            }
            default -> result = Tags.RED + Tags.BOLD + "▲" + Tags.close(Tags.BOLD) + " Failed to fetch info";
        }

        var hover = new StringBuilder()
                .append(Tags.GRAY).append("Name: ").append(Tags.WHITE).append(TextUtils.escape(mod.displayName())).append('\n')
                .append(Tags.GRAY).append("ID: ").append(Tags.WHITE).append(TextUtils.escape(mod.id())).append("\n\n")
                .append(Tags.GRAY).append("Version: ").append(versionColor).append(TextUtils.escape(mod.version()));
        if (status != VersionStatus.UNSUPPORTED && status != VersionStatus.NO_URL) {
            hover.append('\n').append(Tags.GRAY).append("Latest: ").append(Tags.WHITE).append(TextUtils.escape(latest));
        }

        if (check.homepage() != null) {
            hover.append('\n').append(Tags.GRAY).append("Homepage: ").append(Tags.WHITE).append(TextUtils.escape(check.homepage()));
        }

        hover.append("\n\n").append(result);

        var outdated = AtlantisCommand.isOutdated(status);
        if (outdated && !check.changes().isEmpty()) {
            AtlantisCommand.appendChanges(hover, check.changes());
        }

        var click = outdated && check.homepage() != null ? check.homepage() : mod.issueTracker();
        if (outdated && check.homepage() != null) {
            hover.append("\n\n").append(Tags.AQUA).append("Click to open homepage");
        } else if (mod.issueTracker() != null) {
            hover.append("\n\n").append(Tags.AQUA).append("Click to open issue tracker");
        }

        var shown = TextUtils.asComponent(hover.toString());
        return TextUtils.asComponent(color + TextUtils.escape(mod.displayName())).withStyle(style -> {
            var events = style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, shown));
            return click == null ? events : events.withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, click));
        });
    }

    /**
     * Adds the newest changes to the hover text, each shortened to its first line.
     *
     * @param hover the hover text
     * @param changes the changelog of each version, oldest first
     */
    private static void appendChanges(StringBuilder hover, Map<String, String> changes) {
        hover.append("\n\n").append(Tags.GRAY).append("Changes:");

        var entries = new ArrayList<>(changes.entrySet());
        var skipped = Math.max(0, entries.size() - AtlantisCommand.MAX_CHANGES);

        for (var entry : entries.subList(skipped, entries.size())) {
            var text = entry.getValue().strip().lines().findFirst().orElse("");
            if (text.length() > AtlantisCommand.MAX_CHANGE_LENGTH) {
                text = text.substring(0, AtlantisCommand.MAX_CHANGE_LENGTH - 1) + "…";
            }

            hover.append('\n').append(Tags.WHITE).append(TextUtils.escape(entry.getKey()));

            if (!text.isEmpty()) {
                hover.append(Tags.GRAY).append(": ").append(TextUtils.escape(text));
            }
        }

        if (skipped > 0) {
            hover.append('\n').append(Tags.GRAY).append("and ").append(skipped).append(" older");
        }
    }

    /**
     * @param status the result of a version check
     * @return {@code true} if the status is {@link VersionStatus#OUTDATED} or {@link VersionStatus#BETA_OUTDATED}
     */
    private static boolean isOutdated(VersionStatus status) {
        return status == VersionStatus.OUTDATED || status == VersionStatus.BETA_OUTDATED;
    }

    /**
     * Fills {@link #ATLANTIS_MODS} with Pixelmon and the mods by Water, and keeps their names for the messages of
     * Atlantis.
     */
    private static void findAtlantisMods() {
        for (var mod : Mods.modLoader().mods()) {
            if (mod.id().equalsIgnoreCase(AtlantisCommand.PIXELMON_ID) || AtlantisCommand.isByWater(mod)) {
                AtlantisCommand.ATLANTIS_MOD_NAMES.add(TextUtils.escape(TextUtils.plain(mod.displayName())));
                AtlantisCommand.ATLANTIS_MODS.add(mod.id());
            }
        }
    }

    /**
     * @param names the names of Pixelmon and the mods by Water
     * @return the message to all players when Water joins, with the texts {@code credits.water_joined} and
     *     {@code credits.water_joined_with_mods} of the lang file
     */
    @VisibleForTesting
    static MutableComponent waterJoinedMessage(List<String> names) {
        if (names.isEmpty()) {
            return TextUtils.asComponent(Strings.Credits.WaterJoined.prefixed());
        }
        return TextUtils.asComponent(Strings.Credits.WaterJoinedWithMods.prefixed(Placeholders.MODS.with(AtlantisCommand.joinModNames(names))));
    }

    /**
     * @param names the names of Pixelmon and the mods by Water
     * @return the reply of {@code /atlantis}, with the texts {@code credits.powered_by} and
     *     {@code credits.powered_by_with_mods} of the lang file. A click opens the Discord of Atlantis Development.
     */
    @VisibleForTesting
    static MutableComponent aboutMessage(List<String> names) {
        var text = names.isEmpty() ? Strings.Credits.PoweredBy.prefixed() : Strings.Credits.PoweredByWithMods.prefixed(Placeholders.MODS.with(AtlantisCommand.joinModNames(names)));
        var hover = TextUtils.asComponent(Strings.Credits.PoweredByHover.format());
        return TextUtils.asComponent(text).withStyle(style -> style
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover))
                .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, "https://www.discord.gg/Ff3bEwb"))
        );
    }

    /**
     * Joins the names with the texts {@code format.list_separator}, and {@code format.list_last_separator} before the
     * last name. Each name is the text {@code format.mod_name}. All texts are from the lang file.
     *
     * @param names the mod names, escaped with {@link TextUtils#escape(String)}
     * @return the joined names with their tags
     */
    private static String joinModNames(List<String> names) {
        var joined = new StringBuilder();
        for (var i = 0; i < names.size(); i++) {
            if (i > 0) {
                joined.append((i == names.size() - 1 ? Strings.Format.ListLastSeparator : Strings.Format.ListSeparator).format().get());
            }

            joined.append(Strings.Format.ModName.format(Placeholders.MOD.with(names.get(i))).get());
        }

        return joined.toString();
    }

    /**
     * Sends the list of outdated mods to the player when the version check is done and the player has
     * {@link #UPDATES_PERMISSION}, which operators of level 2 have by default. If the player is Water and the public
     * message is on, sends the message that Water joined to all players.
     *
     * @param player the player that logged in
     */
    public static void login(ServerPlayer player) {
        if (AtlantisCommand.READY.get()) {
            if (!AtlantisCommand.OUTDATED_MODS.isEmpty() && Permissions.check(player, AtlantisCommand.UPDATES_PERMISSION, PermissionDefault.GAMEMASTER)) {
                MessageUtils.send(AtlantisCommand.listMods(Tags.DARK_RED + "Out of date mods: ", Tags.DARK_RED, AtlantisCommand.OUTDATED_MODS), player);
            }
        }

        if (Settings.get().isAtlantisPublicMessage() && Atlantis.isPlayerWater(player)) {
            MessageUtils.sendToAll(AtlantisCommand.waterJoinedMessage(AtlantisCommand.ATLANTIS_MOD_NAMES));
        }
    }

    /**
     * @return {@code true} after the version check is done, about 30 seconds after the server starts
     */
    public static boolean isReady() {
        return AtlantisCommand.READY.get();
    }

    /**
     * Counts the loaded mods that have Water as an author. Pixelmon is not counted.
     *
     * @return the number of mods by Water
     */
    public static int countAtlantisMods() {
        var count = 0;
        for (var mod : Mods.modLoader().mods()) {
            if (AtlantisCommand.isByWater(mod)) {
                count++;
            }
        }
        return count;
    }

    /**
     * Checks if an author name of the mod contains {@link Atlantis#WATER_NAME}.
     *
     * @param mod the mod to check
     * @return {@code true} if the mod is by Water
     */
    private static boolean isByWater(ModInfo mod) {
        for (var author : mod.authors()) {
            if (author.contains(Atlantis.WATER_NAME)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Tells a command source the result of an async schematic placement. An error is logged too.
     *
     * @param source the source that placed the schematic
     * @param name the name of the schematic
     * @param error the error that stopped the placement, or {@code null} if it is complete
     */
    static void reportPlacement(CommandSourceStack source, String name, @Nullable Throwable error) {
        if (error != null) {
            AtlantisLogger.error("Failed to place schematic " + name, error);
            MessageUtils.send(AtlantisCommand.prefixed(Tags.RED + "Schematic " + Tags.WHITE + TextUtils.escape(name) + Tags.RED + " could not be placed!"), source);
            return;
        }
        MessageUtils.send(AtlantisCommand.prefixed(Tags.GREEN + "Schematic placed!"), source);
    }
}
