package de.waterdu.atlantis.trident;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.FileExtensions;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.self.AtlantisCommand;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.reload.AddonLeakDetector;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.trident.reload.TridentInstrumentation;
import de.waterdu.atlantis.trident.reload.TridentWatcher;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.MessageUtils;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Builds the {@code /atlantis trident} command, which shows the addons and changes them at runtime. It needs the
 * permission {@value #PERMISSION}, which operators of level 4 have by default.
 */
public final class TridentCommand {

    /**
     * The permission that allows a source to use {@code /atlantis trident}.
     */
    public static final String PERMISSION = "atlantis.trident.manage";

    /**
     * The number of changes whose results {@code /atlantis trident result} keeps.
     */
    public static final int KEPT_CHANGES = 64;

    private static final String FORCE = "--force";
    private static final AtomicInteger NEXT_CHANGE = new AtomicInteger(1);
    private static final Map<Integer, Change> CHANGES = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Change> eldest) {
            return this.size() > KEPT_CHANGES;
        }
    });
    private static final TridentMessage HOTSWAP_OFF = TridentMessage.of("Hotswap is off. Set {} to {} in {}, or start the server with {}!",
            "trident_hotswap_enabled", "true", "atlantis.aon", "-Datlantis.trident.hotswap.enabled=true");

    private TridentCommand() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Builds the {@code trident} literal with its {@code status}, {@code list}, {@code hotswap}, {@code reinit},
     * {@code reload}, {@code load}, {@code unload}, {@code result} and {@code gc} subcommands. Hotswap, reload, load
     * and unload need {@link Settings#isTridentHotswapEnabled()}. Reinitialize is always allowed. Each change gets a
     * number, and {@code result <number>} shows its outcome, so that a source that cannot get later messages, such as
     * RCON, can read it.
     *
     * @return the literal to add to {@code /atlantis}
     */
    public static LiteralArgumentBuilder<CommandSourceStack> build() {
        var trident = Commands.literal("trident")
                .requires(TridentCommand::canManage)
                .executes(TridentCommand::status);

        trident.then(Commands.literal("status").executes(TridentCommand::status));
        trident.then(Commands.literal("list").executes(TridentCommand::list));

        trident.then(Commands.literal("hotswap")
                .then(Commands.argument("id", StringArgumentType.word()).suggests(TridentCommand.addonIds())
                        .executes(context -> TridentCommand.gated(context, "hotswap", () -> AddonReloader.hotswap(TridentCommand.id(context))))));

        trident.then(Commands.literal("reinit")
                .then(Commands.argument("id", StringArgumentType.word()).suggests(TridentCommand.addonIds())
                        .executes(context -> TridentCommand.run(context, "reinit", () -> AddonReloader.reinit(TridentCommand.id(context), false)))
                        .then(Commands.literal(FORCE)
                                .executes(context -> TridentCommand.run(context, "reinit", () -> AddonReloader.reinit(TridentCommand.id(context), true))))));

        trident.then(Commands.literal("reload")
                .then(Commands.argument("id", StringArgumentType.word()).suggests(TridentCommand.addonIds())
                        .executes(context -> TridentCommand.gated(context, "reload", () -> AddonReloader.reload(TridentCommand.id(context), false)))
                        .then(Commands.literal(FORCE)
                                .executes(context -> TridentCommand.gated(context, "reload", () -> AddonReloader.reload(TridentCommand.id(context), true))))));

        trident.then(Commands.literal("load")
                .then(Commands.argument("addon", StringArgumentType.greedyString()).suggests(TridentCommand.loadable())
                        .executes(TridentCommand::load)));

        trident.then(Commands.literal("unload")
                .then(Commands.argument("id", StringArgumentType.word()).suggests(TridentCommand.addonIds())
                        .executes(context -> TridentCommand.gated(context, "unload", () -> AddonReloader.unload(TridentCommand.id(context))))));

        trident.then(Commands.literal("result")
                .then(Commands.argument("change", IntegerArgumentType.integer(1))
                        .executes(TridentCommand::result)));

        trident.then(Commands.literal("gc").executes(TridentCommand::gc));

        return trident;
    }

    /**
     * Checks if the source may use {@code /atlantis trident}.
     *
     * @param source the source to check
     * @return {@code true} if the source has the permission {@value #PERMISSION}. Without a permission mod, operators
     *     of level 4 have it.
     */
    public static boolean canManage(CommandSourceStack source) {
        return Permissions.check(source, PERMISSION, PermissionDefault.OWNER);
    }

    /**
     * Sends the agent, the capabilities of the JVM, the settings and the generation, reload options and restart state
     * of each addon to the source.
     *
     * @param context the command context
     * @return the number of loaded addons
     */
    private static int status(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var capabilities = TridentInstrumentation.capabilities();
        var settings = Settings.get();
        var addons = Trident.addons();

        TridentCommand.send(source, Tags.AQUA + Tags.BOLD + "Trident status");
        TridentCommand.line(source, "Agent: " + TridentCommand.flag(capabilities.agent())
                + Tags.GRAY + "  Redefine: " + TridentCommand.flag(capabilities.redefine())
                + Tags.GRAY + "  Retransform: " + TridentCommand.flag(capabilities.retransform())
                + Tags.GRAY + "  Enhanced: " + TridentCommand.flag(capabilities.enhancedRedefinition()));
        TridentCommand.line(source, "Hotswap: " + TridentCommand.flag(settings.isTridentHotswapEnabled())
                + Tags.GRAY + "  Watcher: " + TridentCommand.flag(TridentWatcher.isRunning())
                + Tags.GRAY + " (" + Tags.WHITE + settings.getTridentWatchAction().name().toLowerCase() + Tags.GRAY + ")");
        TridentCommand.line(source, "Folders: " + Tags.WHITE + Trident.folders().stream().map(Trident::display).map(TextUtils::escape).collect(Collectors.joining(Tags.GRAY + ", " + Tags.WHITE)));

        if (addons.isEmpty()) {
            TridentCommand.line(source, "No addons are loaded.");
            return 0;
        }

        TridentCommand.line(source, "Addons (" + Tags.WHITE + addons.size() + Tags.GRAY + "):");

        for (var addon : addons) {
            var metadata = addon.metadata();
            var restart = AddonRegistries.restartRequiredReason(addon.id());
            var text = Tags.GRAY + " - " + Tags.WHITE + TextUtils.escape(addon.id() + " " + metadata.version())
                    + Tags.GRAY + "  generation: " + Tags.WHITE + addon.generation()
                    + Tags.GRAY + "  reloadable: " + TridentCommand.flag(metadata.reloadable())
                    + Tags.GRAY + "  strategy: " + Tags.WHITE + metadata.reloadStrategy().name().toLowerCase()
                    + Tags.GRAY + "  restart required: " + TridentCommand.flag(restart != null)
                    + Tags.GRAY + "  state: " + Tags.WHITE + AddonReloader.state(addon.id()).name().toLowerCase();
            MessageUtils.send(text, source);
            if (restart != null) {
                MessageUtils.send(Tags.GRAY + "     " + Tags.RED + TextUtils.escape(restart), source);
            }

            var result = AddonReloader.lastResult(addon.id());
            if (result != null) {
                MessageUtils.send(Tags.GRAY + "     last change: " + TridentCommand.styled(result.details().getLast(), result.success() ? Tags.GREEN : Tags.RED), source);
            }
        }

        return addons.size();
    }

    /**
     * Sends the ID, version, name and paths of each loaded addon to the source.
     *
     * @param context the command context
     * @return the number of loaded addons
     */
    private static int list(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var addons = Trident.addons();
        if (addons.isEmpty()) {
            TridentCommand.send(source, Tags.GRAY + "No addons are loaded.");
            return 0;
        }

        TridentCommand.send(source, Tags.GRAY + "Addons (" + Tags.WHITE + addons.size() + Tags.GRAY + "):");

        for (var addon : addons) {
            var paths = addon.paths().stream().map(path -> path.getFileName() == null ? path.toString() : Trident.describe(path)).toList();
            MessageUtils.send(Tags.GRAY + " - " + Tags.WHITE + TextUtils.escape(addon.id() + " " + addon.metadata().version())
                    + Tags.GRAY + " (" + TextUtils.escape(addon.metadata().name()) + ") from " + Tags.WHITE + TextUtils.escape(String.join(", ", paths)), source);
        }

        return addons.size();
    }

    /**
     * Loads an addon file from an addon folder, or a dev addon that was unloaded. The argument is the ID of an
     * unloaded dev addon (see {@link AddonReloader#unloadedDevAddons()}), or the name of a {@code *.addon} or
     * {@code *.jar} file directly in a folder of {@link Trident#folders()}. The Trident folder is searched first. In
     * the mods folder, the file must pass {@link Trident#isAddonFile(Path, boolean)}.
     *
     * @param context the command context
     * @return the change number if the load started, else {@code -1}
     */
    private static int load(CommandContext<CommandSourceStack> context) {
        var name = StringArgumentType.getString(context, "addon").trim();
        if (AddonReloader.unloadedDevAddons().contains(name)) {
            return TridentCommand.gated(context, "load", () -> AddonReloader.loadDev(name));
        }

        var folders = Trident.folders();
        var names = TridentMessage.join(" or ", folders.stream().map(Trident::display).toList());
        if (!Trident.isAddonFileName(name) || Path.of(name).getNameCount() != 1) {
            TridentCommand.send(context.getSource(), TridentCommand.styled(TridentMessage.of("Give the ID of an unloaded dev addon, or the name of a {} or {} file in {}!", FileExtensions.ADDON, FileExtensions.JAR, names), Tags.RED));
            return -1;
        }

        for (var i = 0; i < folders.size(); i++) {
            var file = folders.get(i).resolve(name).normalize();
            if (Files.isRegularFile(file) && Trident.isAddonFile(file, i > 0)) {
                return TridentCommand.gated(context, "load", () -> AddonReloader.load(file));
            }
        }

        TridentCommand.send(context.getSource(), TridentCommand.styled(TridentMessage.of("No addon file {} in {}!", name, names), Tags.RED));
        return -1;
    }

    /**
     * Checks which torn down addons are still reachable and sends the report to the source.
     *
     * @param context the command context
     * @return the number of addons that are still reachable
     */
    private static int gc(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var report = AddonLeakDetector.check();
        if (report.clean()) {
            TridentCommand.send(source, Tags.GREEN + "No torn down addon is still reachable.");
            return 0;
        }

        var leaking = report.leakingAddons().size();
        TridentCommand.send(source, Tags.RED + leaking + (leaking == 1 ? " torn down addon is" : " torn down addons are") + " still reachable:");

        for (var line : report.lines()) {
            MessageUtils.send(Tags.GRAY + " - " + Tags.WHITE + TextUtils.escape(line), source);
        }

        return report.leakingAddons().size();
    }

    /**
     * Runs a change if {@link Settings#isTridentHotswapEnabled()} is on, or tells the source that it is off.
     *
     * @param context the command context
     * @param name the name of the change
     * @param change starts the change
     * @return the change number if the change started, else {@code -1}
     */
    private static int gated(CommandContext<CommandSourceStack> context, String name, Supplier<CompletableFuture<AddonReloader.Result>> change) {
        if (!Settings.get().isTridentHotswapEnabled()) {
            TridentCommand.send(context.getSource(), TridentCommand.styled(HOTSWAP_OFF, Tags.RED));
            return -1;
        }
        return TridentCommand.run(context, name, change);
    }

    /**
     * Starts a change with a new change number, and sends its messages to the source on the server thread when it
     * completes. The number is in the first message, and {@code /atlantis trident result <number>} shows the outcome
     * later.
     *
     * @param context the command context
     * @param name the name of the change
     * @param change starts the change
     * @return the change number
     */
    private static int run(CommandContext<CommandSourceStack> context, String name, Supplier<CompletableFuture<AddonReloader.Result>> change) {
        var source = context.getSource();
        var server = source.getServer();
        var number = NEXT_CHANGE.getAndIncrement();
        TridentCommand.send(source, Tags.GRAY + "Running " + Tags.WHITE + name + Tags.GRAY
                + " as change " + Tags.WHITE + "#" + number + Tags.GRAY + ".");

        CompletableFuture<AddonReloader.Result> future;
        try {
            future = change.get();
        } catch (RuntimeException e) {
            future = CompletableFuture.failedFuture(e);
        }

        CHANGES.put(number, new Change(name, future));
        future.whenComplete((result, err) -> server.execute(() -> TridentCommand.report(source, name, result, err)));

        return number;
    }

    /**
     * Sends the state of a change to the source: that it is still running, or its outcome as {@link #report} sends it,
     * after a line that tells if it finished or failed.
     *
     * @param context the command context
     * @return {@code 1} if the change finished, {@code 0} if it is still running, else {@code -1}
     */
    private static int result(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var number = IntegerArgumentType.getInteger(context, "change");
        var change = CHANGES.get(number);
        if (change == null) {
            TridentCommand.send(source, TridentCommand.styled(TridentMessage.of("Change {} is unknown!", "#" + number), Tags.RED));
            return -1;
        }

        var future = change.future();
        if (!future.isDone()) {
            TridentCommand.send(source, Tags.GRAY + "Change " + Tags.WHITE + "#" + number + Tags.GRAY
                    + " (" + Tags.WHITE + change.name() + Tags.GRAY + ") is still running.");
            return 0;
        }

        var outcome = future.handle((result, err) -> new Outcome(result, err)).join();
        var success = outcome.err() == null && outcome.result() != null && outcome.result().success();
        if (success) {
            TridentCommand.send(source, TridentCommand.styled(TridentMessage.of("Change {} ({}) finished.", "#" + number, change.name()), Tags.GREEN));
        } else {
            TridentCommand.send(source, TridentCommand.styled(TridentMessage.of("Change {} ({}) failed!", "#" + number, change.name()), Tags.RED));
        }

        TridentCommand.report(source, change.name(), outcome.result(), outcome.err());
        return success ? 1 : -1;
    }

    /**
     * Sends the result of a change to the source. The last message, which is the outcome, is the colored headline,
     * and the steps before it follow as bullets.
     *
     * @param source the source that started the change
     * @param name the name of the change
     * @param result the result, or {@code null} if the change failed with an exception
     * @param err the exception, or {@code null}
     */
    private static void report(CommandSourceStack source, String name, AddonReloader.@Nullable Result result, @Nullable Throwable err) {
        if (err != null || result == null) {
            var message = err == null ? TridentMessage.of("no result") : TridentMessage.of("{}", String.valueOf(err.getMessage()));
            TridentCommand.send(source, TridentCommand.styled(TridentMessage.of("Failed to " + name + ": {}!", message.withoutEndMark()), Tags.RED));

            if (err != null) {
                TridentLogger.error("Failed to " + name, err);
            }

            return;
        }

        var lines = TridentCommand.lines(name, result);
        TridentCommand.send(source, lines.getFirst());
        lines.subList(1, lines.size()).forEach(line -> MessageUtils.send(line, source));
    }

    /**
     * Writes the lines of the result of a change. The headline is green or red, the steps are gray, and the data in
     * each of them is white.
     *
     * @param name the name of the change
     * @param result the result
     * @return the headline, without the prefix, and then one line for each step
     */
    static List<String> lines(String name, AddonReloader.Result result) {
        var color = result.success() ? Tags.GREEN : Tags.RED;
        var details = result.details();
        if (details.isEmpty()) {
            return List.of(color + (result.success() ? "Finished " + name + "." : "Failed to " + name + "!"));
        }

        var lines = new ArrayList<String>();
        lines.add(TridentCommand.styled(details.getLast(), color));

        for (var detail : details.subList(0, details.size() - 1)) {
            lines.add(TridentCommand.styled(TridentMessage.of(" - {}", detail), Tags.GRAY));
        }

        return lines;
    }

    /**
     * Writes a message as text with tags, with its data in white.
     *
     * @param message the message
     * @param color the tag of the color of the other text
     * @return the text, with everything that is not a tag of this method escaped
     */
    static String styled(TridentMessage message, String color) {
        var text = new StringBuilder();
        for (var part : message.parts()) {
            if (!part.text().isEmpty()) {
                text.append(part.data() ? Tags.WHITE : color).append(TextUtils.escape(part.text()));
            }
        }

        return text.toString();
    }

    /**
     * @param context the command context
     * @return the {@code id} argument
     */
    private static String id(CommandContext<CommandSourceStack> context) {
        return StringArgumentType.getString(context, "id");
    }

    /**
     * @return suggests the IDs of the loaded addons
     */
    private static SuggestionProvider<CommandSourceStack> addonIds() {
        return (context, builder) -> SharedSuggestionProvider.suggest(Trident.addons().stream().map(AddonContainer::id), builder);
    }

    /**
     * @return suggests the IDs of the unloaded dev addons, and the addon files in the addon folders that no loaded
     *     addon loads from
     */
    private static SuggestionProvider<CommandSourceStack> loadable() {
        return (context, builder) -> {
            var names = new ArrayList<>(AddonReloader.unloadedDevAddons());
            names.addAll(TridentCommand.unloadedJars());
            return SharedSuggestionProvider.suggest(names, builder);
        };
    }

    /**
     * @return the names of the addon files of {@link Trident#jars()} that no loaded addon loads from
     */
    private static List<String> unloadedJars() {
        var loaded = Trident.addons().stream()
                .flatMap(addon -> addon.paths().stream())
                .map(path -> path.toAbsolutePath().normalize())
                .collect(Collectors.toSet());
        return Trident.jars().stream()
                .filter(jar -> !loaded.contains(jar.toAbsolutePath().normalize()))
                .map(jar -> jar.getFileName().toString())
                .distinct()
                .sorted()
                .toList();
    }

    /**
     * @param value the value to show
     * @return the value as a green "yes" or a red "no"
     */
    private static String flag(boolean value) {
        return value ? Tags.GREEN + "yes" : Tags.RED + "no";
    }

    /**
     * Sends a message with the Atlantis prefix to the source.
     *
     * @param source the source
     * @param message the message
     */
    private static void send(CommandSourceStack source, String message) {
        MessageUtils.send(AtlantisCommand.prefixed(message), source);
    }

    /**
     * A change that {@code /atlantis trident result} can show.
     *
     * @param name the name of the change
     * @param future completes with the result of the change
     */
    private record Change(String name, CompletableFuture<AddonReloader.Result> future) {}

    /**
     * The outcome of a completed change.
     *
     * @param result the result, or {@code null} if the change failed with an exception
     * @param err the exception, or {@code null}
     */
    private record Outcome(AddonReloader.@Nullable Result result, @Nullable Throwable err) {}

    /**
     * Sends a gray message without the prefix to the source.
     *
     * @param source the source
     * @param message the message
     */
    private static void line(CommandSourceStack source, String message) {
        MessageUtils.send(Tags.GRAY + message, source);
    }
}
