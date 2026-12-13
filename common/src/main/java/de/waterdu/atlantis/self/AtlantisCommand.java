package de.waterdu.atlantis.self;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.Lists;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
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
import de.waterdu.atlantis.ui.api.Decorations;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.ui.api.PageRegistry;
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
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.ChatFormatting;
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
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Builds the {@code /atlantis} command, runs the version check of the mods and sends the Atlantis messages.
 */
public class AtlantisCommand {

    private static final AtomicBoolean READY = new AtomicBoolean(false);
    private static final AtomicBoolean OUTDATED = new AtomicBoolean(false);
    private static final AtomicBoolean SCHEDULED = new AtomicBoolean(false);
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

    public static final Text PREFIX = Text.Immutable.of("&0[&#@3079FF-1ABEDCAtlantis&0]&7 ");
    public static final String GRADIENT = "&#@55FFFF-00AAAA";
    public static final String BLUE = "&#73DCFF";

    /**
     * Shared component. The version check adds each mod to it about 30 seconds after the server starts. Do not modify it.
     */
    public static final MutableComponent MODLIST = AtlantisCommand.PREFIX.compile().append(ChatFormatting.GRAY + "Mods: ");
    /**
     * null until {@link #setup()} runs.
     */
    public static MutableComponent MESSAGE_A = null;
    /**
     * null until {@link #setup()} runs.
     */
    public static MutableComponent MESSAGE_B = null;
    /**
     * Shared component. The version check adds each outdated mod to it about 30 seconds after the server starts. Do not modify it.
     */
    public static final MutableComponent UPDATE = AtlantisCommand.PREFIX.compile().append(ChatFormatting.DARK_RED + "Out of date mods: ");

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
                    MessageUtils.send(AtlantisCommand.MESSAGE_B, context);
                    return 0;
                });

        root.then(Commands.literal("mods")
                .requires(CommandUtils.requires(PERMISSION + ".mods", PermissionDefault.GAMEMASTER))
                .executes(context -> {
                    MessageUtils.send(AtlantisCommand.MODLIST, context);
                    return 0;
                })
        );

        root.then(Commands.literal("reload")
                .requires(CommandUtils.requires(PERMISSION + ".reload", PermissionDefault.GAMEMASTER))
                .executes(context -> {
                    var source = context.getSource();
                    CompletableFuture.allOf(
                            Atlantis.CONFIG.config(Settings.class).read(),
                            Atlantis.CONFIG.config(Decorations.class).read()
                    ).whenCompleteAsync((done, error) -> {
                        if (error != null) {
                            MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.RED + "Failed to reload the Atlantis configuration. See the log!"), source);
                            return;
                        }

                        PermissionRegistry.runProviders();
                        MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.GREEN + "Reloaded the Atlantis configuration, decorations and permission providers."), source);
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
                            MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.GREEN + "Now logging opened page names to chat and console."), context.getSource());
                        } else {
                            MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.GRAY + "No longer logging opened page names to chat and console."), context.getSource());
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
                MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.RED + "Nothing to undo!"), context.getSource());
                return 0;
            }

            MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.GRAY + "Reverting schematic placement."), context.getSource());
            history.restore();
            MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.GREEN + "Schematic reverted!"), context.getSource());
            return 1;
        }));
        schematics.then(Commands.literal("reload").executes(context -> {
            var source = context.getSource();
            Schematics.reload().whenCompleteAsync((result, error) -> {
                if (error != null) {
                    MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.RED + "Failed to reload schematics!"), source);
                } else if (result.failed() > 0) {
                    MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.RED + "Reloaded " + ChatFormatting.WHITE + TextUtils.count(result.loaded(), "schematic", "schematics") + ChatFormatting.RED + ", but " + ChatFormatting.WHITE + result.failed() + ChatFormatting.RED + (result.failed() == 1 ? " file" : " files") + " could not be read. See the log!"), source);
                } else {
                    MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.GREEN + "Reloaded " + ChatFormatting.WHITE + TextUtils.count(result.loaded(), "schematic", "schematics") + ChatFormatting.GREEN + "."), source);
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
                                                        MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.RED + "Invalid schematic!"), context);
                                                        return -1;
                                                    }

                                                    if (!floor && !airborne) {
                                                        MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.RED + "Invalid placement strategy!"), context);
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

                                                    MessageUtils.send(AtlantisCommand.PREFIX.compile().append(
                                                                    ChatFormatting.GRAY + "Placing schematic " + ChatFormatting.WHITE + schematic.name() +
                                                                            ChatFormatting.GRAY + " at x " + ChatFormatting.WHITE + finalPos.getX() +
                                                                            ChatFormatting.GRAY + " y " + ChatFormatting.WHITE + finalPos.getY() +
                                                                            ChatFormatting.GRAY + " z " + ChatFormatting.WHITE + finalPos.getZ() +
                                                                            ChatFormatting.GRAY + " in level " + ChatFormatting.WHITE + dimension.dimension().location() +
                                                                            ChatFormatting.GRAY + " with placement strategy " + ChatFormatting.WHITE + strategy +
                                                                            ChatFormatting.GRAY + "."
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
                                                        ).whenComplete((result, err) ->
                                                                MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.GREEN + "Schematic placed!"), context.getSource())
                                                        );
                                                    } else {
                                                        Concurrency.sync(() -> {
                                                            schematic.place(dimension, finalPos, 1, settings.isSchematicIgnoreAir());
                                                            MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.GREEN + "Schematic placed!"), context.getSource());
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

                                MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.RED + "No page is registered as " + key + "."), context.getSource());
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
                            MessageUtils.send(AtlantisCommand.PREFIX.append(String.valueOf(ChatFormatting.AQUA) + ChatFormatting.BOLD + "Level Info"), context.getSource());
                            MessageUtils.send(ChatFormatting.GRAY + "Dimension Key: " + ChatFormatting.WHITE + level.dimension().location(), context.getSource());
                            MessageUtils.send(ChatFormatting.GRAY + "Chunk Generator: " + ChatFormatting.WHITE + level.getChunkSource().getGenerator().getClass().getSimpleName(), context.getSource());
                            MessageUtils.send(ChatFormatting.GRAY + "Dimension Type: " + ChatFormatting.WHITE + ServerUtils.key(Registries.DIMENSION_TYPE, level.dimensionType()), context.getSource());
                            MessageUtils.send(ChatFormatting.GRAY + "Level Seed: " + ChatFormatting.WHITE + level.getSeed(), context.getSource());
                            return 0;
                        }
                    } else {
                        MessageUtils.send(AtlantisCommand.PREFIX.append(ChatFormatting.RED + "Not in a level!"), context.getSource());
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
                                    MessageUtils.send(AtlantisCommand.PREFIX.append(ChatFormatting.RED + "There is no level " + ChatFormatting.WHITE + key.location() + ChatFormatting.RED + " that players can enter!"), context.getSource());
                                    return -1;
                                }

                                var safe = AtlantisCommand.gotoTarget(level, entity.blockPosition());
                                var target = safe == null ? LevelUtils.clampToLevel(level, entity.blockPosition()) : safe;
                                boolean sameColumn = target.getX() == entity.getBlockX() && target.getZ() == entity.getBlockZ();
                                double x = sameColumn ? entity.getX() : target.getX() + 0.5;
                                double z = sameColumn ? entity.getZ() : target.getZ() + 0.5;
                                entity.teleportTo(level, x, target.getY(), z, entity.getYRot(), entity.getXRot());
                                var message = ChatFormatting.GRAY + "Teleported to " + ChatFormatting.WHITE + level.dimension().location() + ChatFormatting.GRAY;
                                MessageUtils.send(AtlantisCommand.PREFIX.append(message + (safe == null ? ", but no safe position was found." : ".")), context.getSource());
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
     * @param owner the mod or Tine whose nodes to send, or {@code null} for all nodes
     * @return the number of nodes sent
     */
    private static int listPermissions(CommandSourceStack source, @Nullable String owner) {
        var nodes = Permissions.nodes().stream().filter(node -> owner == null || node.owners().contains(owner)).toList();
        if (nodes.isEmpty()) {
            var message = owner == null ? "No permission nodes are known!" : "No permission nodes of " + ChatFormatting.WHITE + owner + ChatFormatting.RED + " are known!";
            MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.RED + message), source);
            return 0;
        }

        var of = owner == null ? "" : " of " + ChatFormatting.WHITE + owner + ChatFormatting.GRAY;
        MessageUtils.send(AtlantisCommand.PREFIX.compile().append(ChatFormatting.GRAY + "Known permission nodes" + of + ": " + ChatFormatting.WHITE + nodes.size() + ChatFormatting.GRAY + "."), source);
        for (var node : nodes) {
            MessageUtils.send(ChatFormatting.WHITE + node.node() + ChatFormatting.GRAY + ", default " + ChatFormatting.WHITE + node.fallback() + ChatFormatting.GRAY + ", from " + ChatFormatting.WHITE + String.join(", ", node.owners()), source);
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
     * Puts the Atlantis prefix in front of a message. The replies of the commands of Atlantis use it.
     *
     * @param message the message, as any value that {@link TextUtils#asComponent(Object)} accepts
     * @return a new component with the prefix, then the message
     */
    @ApiStatus.Internal
    public static MutableComponent prefixed(Object message) {
        return AtlantisCommand.PREFIX.compile().append(TextUtils.asComponent(message));
    }

    /**
     * Registers the command and builds the messages.
     */
    public static void setup() {
        CommandRegistry.register(AtlantisCommand::makeCommand);
        AtlantisCommand.buildMessages();
    }

    /**
     * Queues the version check of the mods, which runs 30 seconds later on {@link Atlantis#THREAD_POOL}. It waits up
     * to 30 more seconds for the checks of {@link UpdateChecker}, then fills {@link #MODLIST} and {@link #UPDATE} and
     * marks the command as ready. Calls after the first do nothing.
     */
    public static void scheduleVersionCheck() {
        if (!AtlantisCommand.SCHEDULED.compareAndSet(false, true)) {
            return;
        }
        Atlantis.THREAD_POOL.schedule(() -> UpdateChecker.all()
                .completeOnTimeout(null, AtlantisCommand.VERSION_CHECK_DELAY_SECONDS, TimeUnit.SECONDS)
                .thenRunAsync(AtlantisCommand::buildModList, Atlantis.THREAD_POOL.getPool()), AtlantisCommand.VERSION_CHECK_DELAY_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Adds each mod to {@link #MODLIST}, and each outdated mod to {@link #UPDATE}, then marks the command as ready.
     */
    private static void buildModList() {
        var first = true;
        for (var mod : Mods.modLoader().mods()) {
            var check = mod.versionCheck().get();
            var component = AtlantisCommand.describe(mod, check);

            if (AtlantisCommand.isOutdated(check.status())) {
                if (AtlantisCommand.OUTDATED.get()) {
                    AtlantisCommand.UPDATE.append(ChatFormatting.DARK_RED + ", ");
                }

                AtlantisCommand.UPDATE.append(component);
                AtlantisCommand.OUTDATED.set(true);
            }

            if (!first) {
                AtlantisCommand.MODLIST.append(ChatFormatting.GRAY + ", ");
            }

            AtlantisCommand.MODLIST.append(component);
            first = false;
        }

        AtlantisLogger.info("Atlantis is ready.");
        AtlantisCommand.READY.set(true);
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
        var color = ChatFormatting.YELLOW;
        var versionColor = ChatFormatting.YELLOW;
        String result;
        switch (status) {
            case UP_TO_DATE, BETA -> {
                color = ChatFormatting.GREEN;
                versionColor = ChatFormatting.GREEN;
                latest = mod.version();
                result = status == VersionStatus.BETA ?
                        ChatFormatting.LIGHT_PURPLE + "" + ChatFormatting.BOLD + "β" + ChatFormatting.RESET + ChatFormatting.LIGHT_PURPLE + " Up to date (beta)" :
                        ChatFormatting.GREEN + "" + ChatFormatting.BOLD + "✓" + ChatFormatting.RESET + ChatFormatting.GREEN + " Up to date";
            }
            case OUTDATED, BETA_OUTDATED -> {
                color = ChatFormatting.RED;
                versionColor = ChatFormatting.RED;
                result = ChatFormatting.RED + "" + ChatFormatting.BOLD + "✗" + ChatFormatting.RESET + ChatFormatting.RED + " Outdated" + (status == VersionStatus.BETA_OUTDATED ? " (beta)" : "");
            }
            case AHEAD -> {
                color = ChatFormatting.GOLD;
                versionColor = ChatFormatting.GOLD;
                result = ChatFormatting.GOLD + "★" + ChatFormatting.RESET + ChatFormatting.GOLD + " Ahead of latest";
            }
            case PENDING -> result = ChatFormatting.YELLOW + "" + ChatFormatting.BOLD + "…" + ChatFormatting.RESET + ChatFormatting.YELLOW + " Checking for updates";
            case UNSUPPORTED -> {
                versionColor = ChatFormatting.WHITE;
                result = ChatFormatting.GRAY + "Version checking is disabled";
            }
            case NO_URL -> {
                versionColor = ChatFormatting.WHITE;
                result = ChatFormatting.GRAY + "This mod has no update URL";
            }
            default -> result = ChatFormatting.RED + "" + ChatFormatting.BOLD + "▲" + ChatFormatting.RESET + ChatFormatting.RED + " Failed to fetch info";
        }

        var hover = new StringBuilder()
                .append(ChatFormatting.GRAY).append("Name: ").append(ChatFormatting.WHITE).append(mod.displayName()).append('\n')
                .append(ChatFormatting.GRAY).append("ID: ").append(ChatFormatting.WHITE).append(mod.id()).append("\n\n")
                .append(ChatFormatting.GRAY).append("Version: ").append(versionColor).append(mod.version());
        if (status != VersionStatus.UNSUPPORTED && status != VersionStatus.NO_URL) {
            hover.append('\n').append(ChatFormatting.GRAY).append("Latest: ").append(ChatFormatting.WHITE).append(latest);
        }

        if (check.homepage() != null) {
            hover.append('\n').append(ChatFormatting.GRAY).append("Homepage: ").append(ChatFormatting.WHITE).append(check.homepage());
        }

        hover.append("\n\n").append(result);

        var outdated = AtlantisCommand.isOutdated(status);
        if (outdated && !check.changes().isEmpty()) {
            AtlantisCommand.appendChanges(hover, check.changes());
        }

        var style = Style.EMPTY.withColor(color);
        if (outdated && check.homepage() != null) {
            style = style.withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, check.homepage()));
            hover.append("\n\n").append(ChatFormatting.AQUA).append("Click to open homepage");
        } else if (mod.issueTracker() != null) {
            style = style.withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, mod.issueTracker()));
            hover.append("\n\n").append(ChatFormatting.AQUA).append("Click to open issue tracker");
        }

        style = style.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover.toString())));

        var component = Text.of(mod.displayName()).compile();
        component.setStyle(style);
        return component;
    }

    /**
     * Adds the newest changes to the hover text, each shortened to its first line.
     *
     * @param hover the hover text
     * @param changes the changelog of each version, oldest first
     */
    private static void appendChanges(StringBuilder hover, Map<String, String> changes) {
        hover.append("\n\n").append(ChatFormatting.GRAY).append("Changes:");

        var entries = new ArrayList<>(changes.entrySet());
        var skipped = Math.max(0, entries.size() - AtlantisCommand.MAX_CHANGES);

        for (var entry : entries.subList(skipped, entries.size())) {
            var text = entry.getValue().strip().lines().findFirst().orElse("");
            if (text.length() > AtlantisCommand.MAX_CHANGE_LENGTH) {
                text = text.substring(0, AtlantisCommand.MAX_CHANGE_LENGTH - 1) + "…";
            }

            hover.append('\n').append(ChatFormatting.WHITE).append(entry.getKey());

            if (!text.isEmpty()) {
                hover.append(ChatFormatting.GRAY).append(": ").append(text);
            }
        }

        if (skipped > 0) {
            hover.append('\n').append(ChatFormatting.GRAY).append("and ").append(skipped).append(" older");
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
     * Fills {@link #ATLANTIS_MODS} with Pixelmon and the mods by Water, then builds {@link #MESSAGE_A} and
     * {@link #MESSAGE_B} from their names.
     */
    private static void buildMessages() {
        var atlantisMods = new ArrayList<String>();
        for (var mod : Mods.modLoader().mods()) {
            if (mod.id().equalsIgnoreCase(AtlantisCommand.PIXELMON_ID) || AtlantisCommand.isByWater(mod)) {
                atlantisMods.add(ChatFormatting.stripFormatting(mod.displayName()));
                AtlantisCommand.ATLANTIS_MODS.add(mod.id());
            }
        }

        AtlantisCommand.MESSAGE_A = AtlantisCommand.waterJoinedMessage(atlantisMods);
        AtlantisCommand.MESSAGE_B = AtlantisCommand.aboutMessage(atlantisMods);
    }

    /**
     * @param names the names of Pixelmon and the mods by Water
     * @return the message to all players when Water joins
     */
    @VisibleForTesting
    static MutableComponent waterJoinedMessage(List<String> names) {
        var mods = AtlantisCommand.joinModNames(names);
        return Text.of(AtlantisCommand.PREFIX.get() + AtlantisCommand.BLUE + (mods.isEmpty() ? "Water" : "Water, the developer of " + mods + AtlantisCommand.BLUE + ",") + " has joined!").compile();
    }

    /**
     * @param names the names of Pixelmon and the mods by Water
     * @return the reply of {@code /atlantis}, which opens the Discord of Atlantis Development on a click
     */
    @VisibleForTesting
    static MutableComponent aboutMessage(List<String> names) {
        var mods = AtlantisCommand.joinModNames(names);
        var message = Text.of(AtlantisCommand.PREFIX.get() + AtlantisCommand.BLUE + (mods.isEmpty() ? "Powered by Atlantis" : "By Water, powered by Atlantis: " + mods) +
                AtlantisCommand.BLUE + ". " + AtlantisCommand.BLUE + "[L]Click for more information!").compile();
        message.setStyle(message.getStyle()
                .withHoverEvent(
                        new HoverEvent(
                                HoverEvent.Action.SHOW_TEXT,
                                Text.of(AtlantisCommand.BLUE + "Click to visit Atlantis Development!").compile()
                        )
                ).withClickEvent(
                        new ClickEvent(
                                ClickEvent.Action.OPEN_URL,
                                "https://www.discord.gg/Ff3bEwb"
                        )
                )
        );
        return message;
    }

    /**
     * Joins the names with commas and {@code and} before the last name. Each name has the gradient color.
     *
     * @param names the mod names
     * @return the joined names with color codes, or an empty string when there are no names
     */
    private static String joinModNames(List<String> names) {
        var joined = new StringBuilder();
        for (var i = 0; i < names.size(); i++) {
            if (i > 0) {
                joined.append(AtlantisCommand.BLUE).append(i == names.size() - 1 ? " and " : ", ");
            }

            joined.append(AtlantisCommand.GRADIENT).append(names.get(i));
        }
        return joined.toString();
    }

    /**
     * Sends the list of outdated mods to the player when the version check is done and the player has
     * {@link #UPDATES_PERMISSION}, which operators of level 2 have by default. If the player is Water and the public message is on, sends {@link #MESSAGE_A} to all
     * players.
     *
     * @param player the player that logged in
     */
    public static void login(ServerPlayer player) {
        if (AtlantisCommand.READY.get()) {
            if (AtlantisCommand.OUTDATED.get() && Permissions.check(player, AtlantisCommand.UPDATES_PERMISSION, PermissionDefault.GAMEMASTER)) {
                MessageUtils.send(AtlantisCommand.UPDATE, player);
            }
        }

        if (Settings.get().isAtlantisPublicMessage() && Atlantis.isPlayerWater(player)) {
            MessageUtils.sendToAll(AtlantisCommand.MESSAGE_A);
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
}
