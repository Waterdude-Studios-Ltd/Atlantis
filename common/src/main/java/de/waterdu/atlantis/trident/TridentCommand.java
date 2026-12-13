package de.waterdu.atlantis.trident;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.self.AtlantisCommand;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.MessageUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import org.jspecify.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Builds the {@code /atlantis trident} command, which shows the Tines and changes them at runtime. It needs the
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
    private static final String HOTSWAP_OFF = "Hotswap is off. Set 'tridentHotswapEnabled' to true in atlantis.aon, or start the server with -Datlantis.trident.hotswap.enabled=true.";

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
                .then(Commands.argument("id", StringArgumentType.word()).suggests(TridentCommand.tineIds())
                        .executes(context -> TridentCommand.gated(context, "hotswap", () -> TineReloader.hotswap(TridentCommand.id(context))))));

        trident.then(Commands.literal("reinit")
                .then(Commands.argument("id", StringArgumentType.word()).suggests(TridentCommand.tineIds())
                        .executes(context -> TridentCommand.run(context, "reinit", () -> TineReloader.reinit(TridentCommand.id(context), false)))
                        .then(Commands.literal(FORCE)
                                .executes(context -> TridentCommand.run(context, "reinit", () -> TineReloader.reinit(TridentCommand.id(context), true))))));

        trident.then(Commands.literal("reload")
                .then(Commands.argument("id", StringArgumentType.word()).suggests(TridentCommand.tineIds())
                        .executes(context -> TridentCommand.gated(context, "reload", () -> TineReloader.reload(TridentCommand.id(context), false)))
                        .then(Commands.literal(FORCE)
                                .executes(context -> TridentCommand.gated(context, "reload", () -> TineReloader.reload(TridentCommand.id(context), true))))));

        trident.then(Commands.literal("load")
                .then(Commands.argument("file", StringArgumentType.greedyString()).suggests(TridentCommand.jarNames())
                        .executes(TridentCommand::load)));

        trident.then(Commands.literal("unload")
                .then(Commands.argument("id", StringArgumentType.word()).suggests(TridentCommand.tineIds())
                        .executes(context -> TridentCommand.gated(context, "unload", () -> TineReloader.unload(TridentCommand.id(context))))));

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
     * of each Tine to the source.
     *
     * @param context the command context
     * @return the number of loaded Tines
     */
    private static int status(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var capabilities = TridentInstrumentation.capabilities();
        var settings = Settings.get();
        var tines = Trident.tines();

        TridentCommand.send(source, ChatFormatting.AQUA + "" + ChatFormatting.BOLD + "Trident status");
        TridentCommand.line(source, "Agent: " + TridentCommand.flag(capabilities.agent())
                + ChatFormatting.GRAY + "  Redefine: " + TridentCommand.flag(capabilities.redefine())
                + ChatFormatting.GRAY + "  Retransform: " + TridentCommand.flag(capabilities.retransform())
                + ChatFormatting.GRAY + "  Enhanced: " + TridentCommand.flag(capabilities.enhancedRedefinition()));
        TridentCommand.line(source, "Hotswap: " + TridentCommand.flag(settings.isTridentHotswapEnabled())
                + ChatFormatting.GRAY + "  Watcher: " + TridentCommand.flag(TridentWatcher.isRunning())
                + ChatFormatting.GRAY + " (" + ChatFormatting.WHITE + settings.getTridentWatchAction().name().toLowerCase() + ChatFormatting.GRAY + ")");
        TridentCommand.line(source, "Folders: " + ChatFormatting.WHITE + Trident.folders().stream().map(Trident::display).collect(Collectors.joining(ChatFormatting.GRAY + ", " + ChatFormatting.WHITE)));

        if (tines.isEmpty()) {
            TridentCommand.line(source, "No Tines are loaded.");
            return 0;
        }

        TridentCommand.line(source, "Tines (" + ChatFormatting.WHITE + tines.size() + ChatFormatting.GRAY + "):");

        for (var tine : tines) {
            var metadata = tine.metadata();
            var restart = TineRegistries.restartRequiredReason(tine.id());
            var text = ChatFormatting.GRAY + " - " + ChatFormatting.WHITE + tine.id() + " " + metadata.version()
                    + ChatFormatting.GRAY + "  generation: " + ChatFormatting.WHITE + tine.generation()
                    + ChatFormatting.GRAY + "  reloadable: " + TridentCommand.flag(metadata.reloadable())
                    + ChatFormatting.GRAY + "  strategy: " + ChatFormatting.WHITE + metadata.reloadStrategy().name().toLowerCase()
                    + ChatFormatting.GRAY + "  restart required: " + TridentCommand.flag(restart != null)
                    + ChatFormatting.GRAY + "  state: " + ChatFormatting.WHITE + TineReloader.state(tine.id()).name().toLowerCase();
            MessageUtils.send(text, source);
            if (restart != null) {
                MessageUtils.send(ChatFormatting.GRAY + "     " + ChatFormatting.RED + restart, source);
            }

            var result = TineReloader.lastResult(tine.id());
            if (result != null) {
                MessageUtils.send(ChatFormatting.GRAY + "     last change: " + (result.success() ? ChatFormatting.GREEN : ChatFormatting.RED) + result.messages().getLast(), source);
            }
        }

        return tines.size();
    }

    /**
     * Sends the ID, version, name and paths of each loaded Tine to the source.
     *
     * @param context the command context
     * @return the number of loaded Tines
     */
    private static int list(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var tines = Trident.tines();
        if (tines.isEmpty()) {
            TridentCommand.send(source, ChatFormatting.GRAY + "No Tines are loaded.");
            return 0;
        }

        TridentCommand.send(source, ChatFormatting.GRAY + "Tines (" + ChatFormatting.WHITE + tines.size() + ChatFormatting.GRAY + "):");

        for (var tine : tines) {
            var paths = tine.paths().stream().map(path -> path.getFileName() == null ? path.toString() : Trident.describe(path)).toList();
            MessageUtils.send(ChatFormatting.GRAY + " - " + ChatFormatting.WHITE + tine.id() + " " + tine.metadata().version()
                    + ChatFormatting.GRAY + " (" + tine.metadata().name() + ") from " + ChatFormatting.WHITE + String.join(", ", paths), source);
        }

        return tines.size();
    }

    /**
     * Loads a Tine file from a Tine folder. The file must be the name of a {@code *.tine} or {@code *.jar} file directly
     * in a folder of {@link Trident#folders()}. The Trident folder is searched first. In the mods folder, the file must
     * pass {@link Trident#isTineFile(Path, boolean)}.
     *
     * @param context the command context
     * @return the change number if the load started, else {@code -1}
     */
    private static int load(CommandContext<CommandSourceStack> context) {
        var name = StringArgumentType.getString(context, "file").trim();
        var folders = Trident.folders();
        var names = folders.stream().map(Trident::display).collect(Collectors.joining(" or "));
        if (!Trident.isTineFileName(name) || Path.of(name).getNameCount() != 1) {
            TridentCommand.send(context.getSource(), ChatFormatting.RED + "The file must be the name of a .tine or .jar file in " + names + "!");
            return -1;
        }

        for (var i = 0; i < folders.size(); i++) {
            var file = folders.get(i).resolve(name).normalize();
            if (Files.isRegularFile(file) && Trident.isTineFile(file, i > 0)) {
                return TridentCommand.gated(context, "load", () -> TineReloader.load(file));
            }
        }

        TridentCommand.send(context.getSource(), ChatFormatting.RED + "No Tine file " + name + " in " + names + "!");
        return -1;
    }

    /**
     * Checks which torn down Tines are still reachable and sends the report to the source.
     *
     * @param context the command context
     * @return the number of Tines that are still reachable
     */
    private static int gc(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var report = TineLeakDetector.check();
        if (report.clean()) {
            TridentCommand.send(source, ChatFormatting.GREEN + "No torn down Tine is still reachable.");
            return 0;
        }

        TridentCommand.send(source, ChatFormatting.RED + "" + report.leakingTines().size() + " torn down Tine(s) are still reachable:");

        for (var line : report.lines()) {
            MessageUtils.send(ChatFormatting.GRAY + " - " + ChatFormatting.WHITE + line, source);
        }

        return report.leakingTines().size();
    }

    /**
     * Runs a change if {@link Settings#isTridentHotswapEnabled()} is on, or tells the source that it is off.
     *
     * @param context the command context
     * @param name the name of the change
     * @param change starts the change
     * @return the change number if the change started, else {@code -1}
     */
    private static int gated(CommandContext<CommandSourceStack> context, String name, Supplier<CompletableFuture<TineReloader.Result>> change) {
        if (!Settings.get().isTridentHotswapEnabled()) {
            TridentCommand.send(context.getSource(), ChatFormatting.RED + HOTSWAP_OFF);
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
    private static int run(CommandContext<CommandSourceStack> context, String name, Supplier<CompletableFuture<TineReloader.Result>> change) {
        var source = context.getSource();
        var server = source.getServer();
        var number = NEXT_CHANGE.getAndIncrement();
        TridentCommand.send(source, ChatFormatting.GRAY + "Running " + ChatFormatting.WHITE + name + ChatFormatting.GRAY
                + " as change " + ChatFormatting.WHITE + "#" + number + ChatFormatting.GRAY + ".");

        CompletableFuture<TineReloader.Result> future;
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
            TridentCommand.send(source, ChatFormatting.RED + "Change #" + number + " is unknown!");
            return -1;
        }

        var future = change.future();
        if (!future.isDone()) {
            TridentCommand.send(source, ChatFormatting.GRAY + "Change " + ChatFormatting.WHITE + "#" + number + ChatFormatting.GRAY
                    + " (" + ChatFormatting.WHITE + change.name() + ChatFormatting.GRAY + ") is still running.");
            return 0;
        }

        var outcome = future.handle((result, err) -> new Outcome(result, err)).join();
        var success = outcome.err() == null && outcome.result() != null && outcome.result().success();
        if (success) {
            TridentCommand.send(source, ChatFormatting.GREEN + "Change #" + number + " (" + change.name() + ") finished.");
        } else {
            TridentCommand.send(source, ChatFormatting.RED + "Change #" + number + " (" + change.name() + ") failed!");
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
    private static void report(CommandSourceStack source, String name, TineReloader.@Nullable Result result, @Nullable Throwable err) {
        if (err != null || result == null) {
            var message = err == null ? "no result" : String.valueOf(err.getMessage());
            TridentCommand.send(source, ChatFormatting.RED + "Failed to " + name + ": " + message);

            if (err != null) {
                TridentLogger.error("Failed to " + name, err);
            }

            return;
        }

        var color = result.success() ? ChatFormatting.GREEN : ChatFormatting.RED;
        if (result.messages().isEmpty()) {
            TridentCommand.send(source, color + (result.success() ? "Finished " : "Failed to ") + name + ".");
            return;
        }

        var messages = result.messages();
        TridentCommand.send(source, color + messages.getLast());

        for (var message : messages.subList(0, messages.size() - 1)) {
            MessageUtils.send(ChatFormatting.GRAY + " - " + ChatFormatting.WHITE + message, source);
        }
    }

    /**
     * @param context the command context
     * @return the {@code id} argument
     */
    private static String id(CommandContext<CommandSourceStack> context) {
        return StringArgumentType.getString(context, "id");
    }

    /**
     * @return suggests the IDs of the loaded Tines
     */
    private static SuggestionProvider<CommandSourceStack> tineIds() {
        return (context, builder) -> SharedSuggestionProvider.suggest(Trident.tines().stream().map(TineContainer::id), builder);
    }

    /**
     * @return suggests the Tine files in the Tine folders that no loaded Tine loads from
     */
    private static SuggestionProvider<CommandSourceStack> jarNames() {
        return (context, builder) -> SharedSuggestionProvider.suggest(TridentCommand.unloadedJars(), builder);
    }

    /**
     * @return the names of the Tine files of {@link Trident#jars()} that no loaded Tine loads from
     */
    private static List<String> unloadedJars() {
        var loaded = Trident.tines().stream()
                .flatMap(tine -> tine.paths().stream())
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
        return value ? ChatFormatting.GREEN + "yes" : ChatFormatting.RED + "no";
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

    /**
     * A change that {@code /atlantis trident result} can show.
     *
     * @param name the name of the change
     * @param future completes with the result of the change
     */
    private record Change(String name, CompletableFuture<TineReloader.Result> future) {
    }

    /**
     * The outcome of a completed change.
     *
     * @param result the result, or {@code null} if the change failed with an exception
     * @param err the exception, or {@code null}
     */
    private record Outcome(TineReloader.@Nullable Result result, @Nullable Throwable err) {
    }

    /**
     * Sends a gray message without the prefix to the source.
     *
     * @param source the source
     * @param message the message
     */
    private static void line(CommandSourceStack source, String message) {
        MessageUtils.send(ChatFormatting.GRAY + message, source);
    }
}
