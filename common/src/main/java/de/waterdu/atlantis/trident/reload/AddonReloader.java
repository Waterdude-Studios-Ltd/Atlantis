package de.waterdu.atlantis.trident.reload;

import com.google.common.annotations.VisibleForTesting;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisConfigFinder;
import de.waterdu.atlantis.lang.LangFile;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerLifecycleEventPayload;
import de.waterdu.atlantis.mod.version.UpdateChecker;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.permission.PermissionRegistry;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonProblem;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentHost;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.TridentMessage;
import de.waterdu.atlantis.trident.WorldGuard;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonMetadata;
import de.waterdu.atlantis.trident.addon.ClientPart;
import de.waterdu.atlantis.trident.mixin.AddonMixinReloader;
import de.waterdu.atlantis.trident.mixin.AddonMixins;
import de.waterdu.atlantis.trident.validation.AddonClientApi;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.CommandRegistry;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Changes loaded addons at runtime: hotswap, reinitialize, reload, load and unload.
 * <ul>
 *     <li>A hotswap redefines the changed classes and mixins of an addon in place, and keeps its state.</li>
 *     <li>A reinitialize tears an addon and its dependents down, then sets them up again on the same code.</li>
 *     <li>A reload does a hotswap of a new jar between the teardown and the setup of a reinitialize.</li>
 *     <li>A load sets a new addon up, and an unload tears an addon down and removes it.</li>
 * </ul>
 * Each change reads and checks the new code off the server thread, then applies it on the server thread between
 * ticks. Changes run one after another.
 */
public final class AddonReloader {

    private static final Duration ATTACH_TIMEOUT = Duration.ofSeconds(30);
    private static final Object QUEUE_LOCK = new Object();
    private static final Map<String, State> STATES = new ConcurrentHashMap<>();
    private static final Map<String, Result> LAST_RESULTS = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, String>> CONFIG_NAMES = new ConcurrentHashMap<>();
    private static final Map<String, Unloaded> UNLOADED = new ConcurrentHashMap<>();
    private static final Set<String> USED_CONFIG_NAMES = ConcurrentHashMap.newKeySet();
    private static final Map<String, Map<String, byte[]>> STALE = new ConcurrentHashMap<>();
    private static final Map<String, Object> KEPT_STATES = new ConcurrentHashMap<>();
    private static final Map<String, List<Runnable>> KEPT_CONTENT = new ConcurrentHashMap<>();
    private static final Map<String, Throwable> START_FAILURES = Collections.synchronizedMap(new LinkedHashMap<>());
    private static final Map<String, Class<?>> OPEN_SETUPS = new ConcurrentHashMap<>();
    private static final Set<CompletableFuture<Result>> SERVER_STEPS = ConcurrentHashMap.newKeySet();

    private static volatile Phase phase = Phase.STOPPED;
    private static volatile boolean stopped;
    private static CompletableFuture<?> queue = CompletableFuture.completedFuture(null);

    private AddonReloader() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Clears the states, the results and the server phase. Use only in tests.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        STATES.clear();
        LAST_RESULTS.clear();
        CONFIG_NAMES.clear();
        UNLOADED.clear();
        USED_CONFIG_NAMES.clear();
        STALE.clear();
        KEPT_STATES.clear();
        KEPT_CONTENT.clear();
        START_FAILURES.clear();
        OPEN_SETUPS.clear();
        SERVER_STEPS.clear();
        phase = Phase.STOPPED;
        stopped = false;

        synchronized (QUEUE_LOCK) {
            queue = CompletableFuture.completedFuture(null);
        }
    }

    /**
     * Records that the server is starting, so that an addon that is set up later gets {@link UEvent#SERVER_STARTING}.
     */
    public static void onServerStarting() {
        phase = Phase.STARTING;
        stopped = false;
    }

    /**
     * Records that the server has started. If hotswap is on, it attaches the agent when the settings allow it and the
     * agent is not loaded, installs the {@link TridentRedefinitionListener}, and starts the {@link TridentWatcher}.
     */
    public static void onServerStarted() {
        phase = Phase.STARTED;
        var settings = Settings.get();
        if (settings.isTridentHotswapEnabled()) {
            if (TridentInstrumentation.get() == null && settings.isTridentHotswapAttach()) {
                var host = Trident.host();
                var jar = host == null ? null : host.agentJar();
                var result = jar != null ? TridentInstrumentation.attach(jar, ATTACH_TIMEOUT) : TridentInstrumentation.attach(ATTACH_TIMEOUT);
                if (result.success()) {
                    TridentLogger.info(result.message());
                } else {
                    TridentLogger.warn("Failed to attach the Atlantis agent: {}", result.message());
                }
            }

            if (TridentRedefinitionListener.install()) {
                TridentRedefinitionListener.setCallback(AddonReloader::onExternalRedefinition);
            }
        }

        TridentWatcher.start();
    }

    /**
     * Records that the server is stopping, and stops the {@link TridentWatcher}.
     */
    public static void onServerStopping() {
        phase = Phase.STOPPED;
        TridentWatcher.stop();
    }

    /**
     * Fails the changes whose server-thread step can no longer run, because the server stopped, so that the queue
     * does not wait on them.
     */
    public static void onServerStopped() {
        phase = Phase.STOPPED;
        stopped = true;

        for (var step : List.copyOf(SERVER_STEPS)) {
            step.completeExceptionally(new Refused("The server stopped before the change was applied!"));
        }

        SERVER_STEPS.clear();
    }

    /**
     * @param id the ID of the addon
     * @return the state of the addon. A loaded addon that no change has touched is {@link State#LOADED}.
     */
    public static State state(String id) {
        return STATES.getOrDefault(id, Trident.isLoaded(id) ? State.LOADED : State.UNLOADED);
    }

    /**
     * @param id the ID of the addon
     * @return the result of the last runtime change of the addon, or {@code null} if there was none
     */
    public static @Nullable Result lastResult(String id) {
        return LAST_RESULTS.get(id);
    }

    /**
     * Redefines the changed classes and mixins of the addon from its source, and keeps its state. It refuses the
     * change before anything changes if the JVM does not allow one of the changes.
     *
     * @param id the ID of the addon
     * @return the result
     */
    public static CompletableFuture<Result> hotswap(String id) {
        return AddonReloader.enqueue(id, () -> {
            var current = AddonReloader.requireLoaded(id);
            AddonReloader.requireHotswapEnabled();
            AddonReloader.requireNoClientPart("hotswap", id, List.of(id));
            var next = AddonReloader.scanNext(current);
            AddonReloader.requireNoClientApi("hotswap", next);
            var problems = Trident.replacementProblems(next.metadata());
            if (!problems.isEmpty()) {
                throw new Refused("Cannot hotswap addon {}: {}!", id, TridentMessage.join("; ", problems));
            }

            AddonReloader.requireSameTexts("hotswap", current, next);
            AddonReloader.requireSameSchema("hotswap", current, next);
            var change = AddonReloader.prepare(current, next);
            return () -> {
                var log = new Log();
                var transaction = new Transaction(id);
                try {
                    AddonReloader.applyCode(current, next, change, log, transaction);
                } catch (Throwable e) {
                    transaction.rollback(log);
                    throw e;
                }

                AddonReloader.replace(current, next);
                return change.isEmpty()
                        ? log.success("No class of addon {} changed.", id)
                        : log.success("Hotswapped addon {}: {}.", id, change.summary());
            };
        });
    }

    /**
     * Tears the addon and its dependents down and sets them up again on the same code.
     *
     * @param id the ID of the addon
     * @param force {@code true} to also reinitialize addons that are not {@code reloadable}
     * @return the result
     */
    public static CompletableFuture<Result> reinit(String id, boolean force) {
        return AddonReloader.enqueue(id, () -> {
            AddonReloader.requireLoaded(id);
            AddonReloader.requireNoClientPart("reinitialize", id, AddonReloader.withDependents(id));
            var ids = AddonReloader.affected(id, force);
            return () -> {
                var log = new Log();
                var states = AddonReloader.teardownAll(ids, log);
                var failed = AddonReloader.initAll(ids, states, log);
                CommandRegistry.resendCommands();
                return failed.isEmpty()
                        ? log.success("Reinitialized {}.", TridentMessage.join(", ", ids))
                        : log.failure("Failed to reinitialize {}!", TridentMessage.join(", ", failed));
            };
        });
    }

    /**
     * Reads the new jar of the addon, checks the changes, tears the addon and its dependents down, redefines the
     * changed classes and mixins, and sets them up again.
     *
     * @param id the ID of the addon
     * @param force {@code true} to also reload addons that are not {@code reloadable}
     * @return the result
     */
    public static CompletableFuture<Result> reload(String id, boolean force) {
        return AddonReloader.enqueue(id, () -> {
            var current = AddonReloader.requireLoaded(id);
            AddonReloader.requireHotswapEnabled();
            AddonReloader.requireNoClientPart("reload", id, AddonReloader.withDependents(id));
            AddonReloader.requireNoRestart(id);
            var ids = AddonReloader.affected(id, force);
            var next = AddonReloader.scanNext(current);
            AddonReloader.requireNoClientApi("reload", next);
            var problems = Trident.replacementProblems(next.metadata());
            if (!problems.isEmpty()) {
                throw new Refused("Cannot reload addon {}: {}!", id, TridentMessage.join("; ", problems));
            }

            AddonReloader.requireSameTexts("reload", current, next);
            AddonReloader.requireSameSchema("reload", current, next);
            var change = AddonReloader.prepare(current, next);
            return () -> {
                var log = new Log();
                var states = AddonReloader.teardownAll(ids, log);
                var transaction = new Transaction(id);
                try {
                    AddonReloader.applyCode(current, next, change, log, transaction);
                } catch (Throwable e) {
                    transaction.rollback(log);
                    log.add("Reload failed, set up again on the old code: {}!", AddonReloader.reason(e));
                    AddonReloader.initAll(ids, states, log);
                    CommandRegistry.resendCommands();
                    throw e;
                }

                AddonReloader.replace(current, next);
                var failed = AddonReloader.initAll(ids, states, log);
                CommandRegistry.resendCommands();
                var summary = TridentMessage.of("Reloaded addon {} {} -> {}: {}", id, current.metadata().version(), next.metadata().version(), change.summary());
                return failed.isEmpty() ? log.success("{}.", summary) : log.failure("{}, but {} failed to set up!", summary, TridentMessage.join(", ", failed));
            };
        });
    }

    /**
     * Loads a new addon from the jar and sets it up.
     *
     * @param jar the jar of the addon
     * @return the result
     */
    public static CompletableFuture<Result> load(Path jar) {
        return AddonReloader.enqueue(jar.getFileName().toString(), () -> {
            AddonReloader.requireHotswapEnabled();
            var scanned = Trident.scanAddon(List.of(jar));
            if (scanned == null) {
                throw new Refused("{} is not a valid addon. See the log!", jar.getFileName());
            }

            return AddonReloader.prepareLoad(scanned);
        });
    }

    /**
     * Loads the dev addon from the paths of {@value Trident#DEV_PROPERTY}, after an unload or if the discovery skipped
     * it, for example because of a mistake that its author fixed since then. It has the same checks as a load of a jar.
     *
     * @param id the ID of the dev addon
     * @return the result
     */
    public static CompletableFuture<Result> loadDev(String id) {
        return AddonReloader.enqueue(id, () -> {
            AddonReloader.requireHotswapEnabled();
            var unloaded = UNLOADED.get(id);
            var paths = unloaded != null && AddonReloader.isDevAddon(unloaded.container()) ? AddonReloader.devPaths(unloaded.container())
                    : id.equals(AddonReloader.skippedDevAddon()) ? Trident.devAddon()
                    : null;
            if (paths == null) {
                throw new Refused("Addon {} is not an unloaded dev addon!", id);
            }

            var scanned = Trident.scanAddon(paths);
            if (scanned == null) {
                throw new Refused("Dev addon {} is not a valid addon. See the log!", id);
            }

            if (!scanned.id().equals(id)) {
                throw new Refused("The dev directories of addon {} now declare the ID {}!", id, scanned.id());
            }

            return AddonReloader.prepareLoad(scanned);
        });
    }

    /**
     * @return the IDs of the dev addons that were unloaded or that the discovery skipped, and that can load with
     *     {@link #loadDev(String)}, sorted
     */
    public static List<String> unloadedDevAddons() {
        var ids = new ArrayList<String>();
        UNLOADED.forEach((id, unloaded) -> {
            if (AddonReloader.isDevAddon(unloaded.container())) {
                ids.add(id);
            }
        });

        var skipped = AddonReloader.skippedDevAddon();
        if (skipped != null) {
            ids.add(skipped);
        }

        ids.sort(String::compareTo);
        return ids;
    }

    /**
     * Finds the dev addon that the discovery skipped. There is one dev addon at most, so there is none here if it is
     * loaded or was unloaded, also under another ID.
     *
     * @return the ID that the paths of the dev addon declare now, or {@code null} if there is no skipped dev addon
     */
    private static @Nullable String skippedDevAddon() {
        if (Trident.addons().stream().anyMatch(AddonReloader::isDevAddon) || UNLOADED.values().stream().anyMatch(unloaded -> AddonReloader.isDevAddon(unloaded.container()))) {
            return null;
        }
        return Trident.devAddonId();
    }

    /**
     * Checks if an addon loads from the paths of {@value Trident#DEV_PROPERTY}. Only a dev addon loads from
     * directories; in a production run, the dev addon is one jar.
     *
     * @param container the addon
     * @return {@code true} if the addon is the dev addon
     */
    private static boolean isDevAddon(AddonContainer container) {
        return container.source().isLive() || Trident.isDevAddon(container.paths());
    }

    /**
     * Gets the paths that the dev addon has now. A path that did not exist when the addon was read last, such as the
     * output folder of the first Kotlin class, is part of them as soon as a build makes it.
     *
     * @param container the last generation of the dev addon
     * @return the paths of {@value Trident#DEV_PROPERTY} that exist, or the paths of the generation if none exists
     */
    private static List<Path> devPaths(AddonContainer container) {
        var paths = Trident.devAddon();
        return paths == null ? container.paths() : paths;
    }

    /**
     * Checks a scanned addon for a load and gives the step that adds and sets it up. If the addon was unloaded, the
     * load is its next generation, and its {@code client} value must stay, as in a reload. On a client, an addon with
     * an {@link Addon.Client} method that would run cannot load, because Atlantis runs client parts only when the game
     * starts.
     * <p>
     * If the step fails, the addon stays unloaded. If mixins of its last generation stay applied, their class source
     * stays too, as after the unload.
     *
     * @param scanned the scanned addon
     * @return the step that loads the addon
     * @throws Refused if the addon cannot load
     */
    private static Supplier<Result> prepareLoad(AddonContainer scanned) {
        AddonReloader.requireNoClientApi("load", scanned);

        if (!Trident.requireHost().isDedicatedServer() && scanned.metadata().client() != ClientPart.NONE && scanned.clientEntryClass() != null) {
            throw new Refused("Cannot load addon {}: it has a client part, which runs only when the game starts, so a load needs a restart of the game!", scanned.id());
        }

        var unloaded = UNLOADED.get(scanned.id());
        var problems = new ArrayList<>(Trident.additionProblems(scanned.metadata()));
        var clientChange = unloaded == null ? null : Trident.clientChange(unloaded.container().metadata(), scanned.metadata());
        if (clientChange != null) {
            problems.add(clientChange);
        }

        if (!problems.isEmpty()) {
            throw new Refused("Cannot load addon {}: {}!", scanned.id(), TridentMessage.join("; ", problems));
        }

        var container = unloaded == null ? scanned : AddonReloader.rebase(scanned, unloaded.container());
        if (unloaded != null) {
            AddonReloader.requireSameTexts("load", unloaded.container(), container);
            AddonReloader.requireSameSchema("load", unloaded.container(), container);
        }

        var change = unloaded == null ? null : AddonReloader.prepare(unloaded.container(), container, unloaded.configs());
        return () -> {
            var log = new Log();
            var transaction = new Transaction(container.id());
            var host = Trident.requireHost();
            transaction.onUndo(() -> {
                if (unloaded == null || unloaded.configs().isEmpty()) {
                    host.removeClassSource(container.id());
                } else {
                    host.updateClassSource(unloaded.container());
                }
            });

            try {
                Trident.addToClassPath(container);
                Trident.add(container);
                transaction.onUndo(() -> Trident.remove(container.id()));

                if (unloaded == null) {
                    AddonReloader.addMixinConfigs(container, log, transaction);
                } else {
                    AddonReloader.applyCode(unloaded.container(), container, change, log, transaction);
                }
            } catch (Throwable e) {
                transaction.rollback(log);
                if (unloaded == null) {
                    CONFIG_NAMES.remove(container.id());
                }

                throw e;
            }

            UNLOADED.remove(container.id());
            var failed = !AddonReloader.init(container, null, log);
            if (failed) {
                WorldGuard.record(AddonProblem.of(container.id(), TridentMessage.text("its setup failed when it was loaded")));
            }

            CommandRegistry.resendCommands();
            LAST_RESULTS.put(container.id(), failed ? Result.failure("Failed to set up!") : Result.success("Loaded."));
            return failed
                    ? log.failure("Loaded addon {}, but it failed to set up!", container.id())
                    : log.success("Loaded addon {} {}.", container.id(), container.metadata().version());
        };
    }

    /**
     * Tears the addon down and removes it. Its classes stay defined but unused. If mixin configs of the addon stay
     * applied to loaded targets, its class source stays, so that their handlers can still load addon classes.
     *
     * @param id the ID of the addon
     * @return the result
     */
    public static CompletableFuture<Result> unload(String id) {
        return AddonReloader.enqueue(id, () -> {
            var current = AddonReloader.requireLoaded(id);
            AddonReloader.requireHotswapEnabled();
            AddonReloader.requireNoRestart(id);
            var dependents = Trident.dependentsOf(id);
            if (!dependents.isEmpty()) {
                throw new Refused("Cannot unload addon {}, these addons depend on it: {}!", id, TridentMessage.join(", ", dependents));
            }

            return () -> {
                var log = new Log();
                AddonReloader.teardown(current, log);
                var configs = AddonReloader.removeMixinConfigs(current, log);
                AddonContext.of(id).undo(Objects.requireNonNullElse(KEPT_CONTENT.remove(id), List.of()));
                AddonContext.detach(id);
                Trident.remove(id);

                if (configs.isEmpty()) {
                    var host = Trident.host();
                    if (host != null) {
                        host.removeClassSource(id);
                    }
                } else {
                    log.add("The classes of addon {} stay loadable for its mixins that stay applied.", id);
                }

                UNLOADED.put(id, new Unloaded(current, configs));
                UpdateChecker.forget(id);
                WorldGuard.forget(id);
                STATES.put(id, State.UNLOADED);
                CommandRegistry.resendCommands();
                return log.success("Unloaded addon {}.", id);
            };
        });
    }

    /**
     * Queues a change. The preparation runs off the server thread, after the changes before it. The step that it
     * returns runs on the server thread between ticks.
     *
     * @param key the ID of the addon or the name of the jar, for the last result
     * @param preparation reads and checks the change, and returns the step that applies it
     * @return the result
     */
    private static CompletableFuture<Result> enqueue(String key, Supplier<Supplier<Result>> preparation) {
        synchronized (QUEUE_LOCK) {
            var future = queue.handle((ignored, error) -> null)
                    .thenApplyAsync(ignored -> preparation.get(), Atlantis.THREAD_POOL.getPool())
                    .thenCompose(AddonReloader::onServerThread)
                    .exceptionally(AddonReloader::toResult)
                    .thenApply(result -> {
                        LAST_RESULTS.put(key, result);

                        if (!result.messages().isEmpty()) {
                            var message = result.messages().getLast();
                            if (result.success()) {
                                TridentLogger.info(message);
                            } else {
                                TridentLogger.warn(message);
                            }
                        }

                        return result;
                    });
            queue = future;
            return future;
        }
    }

    /**
     * Runs the step on the server thread between ticks, or at once if no server runs. If the server stops before the
     * step runs, {@link #onServerStopped()} fails it. The step is a {@link CommandRegistry#batch}, so the players get
     * its command changes once, before the change completes. After the step, also when it fails, the schema hashes of
     * the messages of the addons are brought up to date with {@link AddonSchemas#refresh()}, on the thread that
     * changed the addons. If the server stopped, the step fails at once, because the server
     * thread no longer runs it.
     *
     * @param step the step
     * @return the result of the step
     */
    private static CompletableFuture<Result> onServerThread(Supplier<Result> step) {
        Supplier<Result> refreshing = () -> {
            try {
                return CommandRegistry.batch(step);
            } finally {
                AddonSchemas.refresh();
            }
        };

        MinecraftServer server = Mods.modLoader().server();
        if (server == null) {
            return CompletableFuture.completedFuture(refreshing.get());
        }

        var future = new CompletableFuture<Result>();
        SERVER_STEPS.add(future);
        future.whenComplete((result, error) -> SERVER_STEPS.remove(future));
        if (stopped) {
            future.completeExceptionally(new Refused("The server stopped before the change was applied!"));
            return future;
        }

        server.tell(new TickTask(server.getTickCount(), () -> {
            if (future.isDone()) {
                return;
            }

            try {
                future.complete(refreshing.get());
            } catch (Throwable e) {
                future.completeExceptionally(e);
            }
        }));

        return future;
    }

    /**
     * Turns an exception of a change into a failed result.
     *
     * @param error the exception
     * @return the failed result
     */
    private static Result toResult(Throwable error) {
        var cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        if (cause instanceof Refused refused) {
            return new Result(false, List.of(refused.reason()));
        }

        TridentLogger.error("A runtime addon change failed", cause);
        return new Result(false, List.of(TridentMessage.of("Failed: {}!", AddonReloader.data(cause))));
    }

    /**
     * Gives the message of an exception for another message, without its end mark, and with the data of a refusal still
     * marked.
     *
     * @param error the exception
     * @return the message
     */
    private static TridentMessage reason(Throwable error) {
        return error instanceof Refused refused ? refused.reason().withoutEndMark() : AddonReloader.data(error.getMessage());
    }

    /**
     * Marks a value, such as an exception or its message, as data for another message, without its end mark.
     *
     * @param value the value
     * @return the message
     */
    private static TridentMessage data(@Nullable Object value) {
        return TridentMessage.of("{}", String.valueOf(value)).withoutEndMark();
    }

    /**
     * @param id the ID of the addon
     * @return the current generation of the addon
     * @throws Refused if the addon is not loaded
     */
    private static AddonContainer requireLoaded(String id) {
        var container = Trident.container(id);
        if (container == null) {
            throw new Refused("Addon {} is not loaded!", id);
        }
        return container;
    }

    /**
     * @throws Refused if hotswap is off in the settings
     */
    private static void requireHotswapEnabled() {
        if (!Settings.get().isTridentHotswapEnabled()) {
            throw new Refused("Hotswap is off. Turn on {} in {} or start with {}!", "trident_hotswap_enabled", "atlantis.aon", "-Datlantis.trident.hotswap.enabled=true");
        }
    }

    /**
     * @param id the ID of the addon
     * @throws Refused if the addon made a registration that cannot be undone
     */
    private static void requireNoRestart(String id) {
        var reason = AddonRegistries.restartRequiredReason(id);
        if (reason != null) {
            throw new Refused("Addon {} needs a restart to change: {}!", id, TridentMessage.text(reason));
        }
    }

    /**
     * Checks that the client part of no addon that the change touches ran on this client.
     *
     * @param action the name of the change in the refusal, such as {@code reload}
     * @param id the ID of the addon of the change
     * @param ids the IDs of the addons that the change touches
     * @throws Refused if the {@link Addon.Client} method of one of the addons ran
     *     ({@link AddonRegistries#CLIENT_PART}), because it cannot run again
     */
    private static void requireNoClientPart(String action, String id, List<String> ids) {
        var withClientPart = ids.stream().filter(other -> AddonRegistries.isRestartRequired(other, AddonRegistries.CLIENT_PART)).toList();
        if (!withClientPart.isEmpty()) {
            var subject = withClientPart.size() == 1 ? "the client part of " : "the client parts of ";
            throw new Refused("Cannot " + action + " addon {}: " + subject + "{} ran on this client, so a change needs a restart of the game!", id, TridentMessage.join(", ", withClientPart));
        }
    }

    /**
     * @param id the ID of the addon
     * @return the ID of the addon, then the IDs of its dependents in load order
     */
    private static List<String> withDependents(String id) {
        var ids = new ArrayList<String>();
        ids.add(id);
        ids.addAll(Trident.dependentsOf(id));
        return ids;
    }

    /**
     * Finds the addon and its dependents, and checks that they all allow a reinitialize.
     *
     * @param id the ID of the addon
     * @param force {@code true} to allow addons that are not {@code reloadable}
     * @return the IDs in load order
     * @throws Refused if an addon is not {@code reloadable} and {@code force} is {@code false}
     */
    private static List<String> affected(String id, boolean force) {
        var ids = AddonReloader.withDependents(id);
        if (!force) {
            var refused = ids.stream().filter(other -> !AddonReloader.requireLoaded(other).metadata().reloadable()).toList();
            if (!refused.isEmpty()) {
                throw new Refused("These addons are not reloadable (set {} in {}, or use {}): {}!", "\"reloadable\": true", AddonMetadata.FILE_NAME, "--force", TridentMessage.join(", ", refused));
            }
        }

        return ids;
    }

    /**
     * Reads the next generation of the addon. An addon from a file reads the file that {@link Trident#findJar(String)}
     * finds in the addon folders for the ID of the addon, which is the file that discovery would load now: a file with
     * a new name after an update, or a file that comes first, such as a {@code *.addon} file next to the {@code *.jar}
     * file of the addon. If it finds none, it reads the paths of the current generation. A dev addon always reads the
     * paths of {@value Trident#DEV_PROPERTY}, also when it is a jar and an addon folder has a file with its ID.
     *
     * @param current the current generation
     * @return the next generation
     * @throws Refused if the paths are not a valid addon or declare another ID
     */
    private static AddonContainer scanNext(AddonContainer current) {
        List<Path> paths;
        if (AddonReloader.isDevAddon(current)) {
            paths = AddonReloader.devPaths(current);
        } else {
            var jar = Trident.findJar(current.id());
            paths = jar == null ? current.paths() : List.of(jar);
        }

        var next = Trident.scanAddon(paths);
        if (next == null) {
            throw new Refused("Addon {} could not be read. See the log!", current.id());
        }

        if (!next.id().equals(current.id())) {
            throw new Refused("The jar of addon {} now declares the ID {}!", current.id(), next.id());
        }

        return next;
    }

    /**
     * Checks that no shared class of a scanned generation names the client package of Atlantis, which a dedicated
     * server never loads.
     *
     * @param action the name of the change in the refusal, such as {@code hotswap}
     * @param scanned the scanned generation
     * @throws Refused if a shared class names the package. The message names the classes and the types.
     */
    private static void requireNoClientApi(String action, AddonContainer scanned) {
        var problem = AddonClientApi.problem(scanned, Trident.requireHost().isDedicatedServer(), true);
        if (problem != null) {
            throw new Refused("Cannot " + action + " addon {}: {}!", scanned.id(), problem);
        }
    }

    /**
     * Checks that the lang file of the next generation has the same text paths as the lang file of the current
     * generation. An added or removed text adds or removes a constant of the generated lang class, so it needs a
     * restart. A current lang file that cannot be read counts as no file.
     *
     * @param action the name of the change in the refusal, such as {@code hotswap}
     * @param current the current generation
     * @param next the next generation
     * @throws Refused if the next lang file cannot be read, or adds or removes a text
     */
    private static void requireSameTexts(String action, AddonContainer current, AddonContainer next) {
        var nextBytes = next.source().snapshot().read(LangFile.PATH);
        LangFile nextFile;
        try {
            nextFile = nextBytes == null ? null : LangFile.parse(new String(nextBytes, StandardCharsets.UTF_8));
        } catch (LangFile.ParseException e) {
            throw new Refused("Cannot " + action + " addon {}: {} cannot be read: {}!", next.id(), LangFile.PATH, AddonReloader.data(e.getMessage()));
        }

        var changed = LangFile.addedOrRemoved(AddonReloader.langFile(current), nextFile);
        if (!changed.isEmpty()) {
            throw new Refused("Cannot " + action + " addon {}: {} adds or removes texts ({}). Restart the server to apply it!", next.id(), LangFile.PATH, TridentMessage.join(", ", changed));
        }
    }

    /**
     * Checks that the next generation has the schema hash of the current generation. The clients of the players
     * that are online told the server their hash in the handshake, so a new hash would turn the messages of the addon
     * off for each of them until they join again. Thus a change of the messages or synced values needs a restart.
     *
     * @param action the name of the change in the refusal, such as {@code hotswap}
     * @param current the current generation
     * @param next the next generation
     * @throws Refused if the schema hash of the next generation is not the hash of the current generation
     */
    private static void requireSameSchema(String action, AddonContainer current, AddonContainer next) {
        var schema = AddonSchemas.generation(next);
        if (Objects.equals(AddonSchemas.hashOf(current), schema.hash())) {
            return;
        }

        if (schema.hash() == null && !schema.problems().isEmpty()) {
            throw new Refused("Cannot " + action + " addon {}: {}!", next.id(), String.join("; ", schema.problems()));
        }

        throw new Refused("Cannot " + action + " addon {}: the messages or synced values of {} changed; restart the server!", next.id(), next.id());
    }

    /**
     * Reads the lang file of a generation.
     *
     * @param container the generation
     * @return the lang file, or {@code null} if the generation has none or it cannot be read
     */
    private static @Nullable LangFile langFile(AddonContainer container) {
        var bytes = container.source().snapshot().read(LangFile.PATH);
        if (bytes == null) {
            return null;
        }

        try {
            return LangFile.parse(new String(bytes, StandardCharsets.UTF_8));
        } catch (LangFile.ParseException e) {
            return null;
        }
    }

    /**
     * Compares the generations and checks that the JVM allows every change.
     *
     * @param current the current generation
     * @param next the next generation
     * @return the change to apply
     * @throws Refused if the JVM does not allow a change
     */
    private static CodeChange prepare(AddonContainer current, AddonContainer next) {
        return AddonReloader.prepare(current, next, AddonReloader.registeredConfigs(current));
    }

    /**
     * Finds the mixin configs of an addon that are registered with Mixin. A config that Mixin could not create when the
     * game started is not, until a change adds it.
     *
     * @param container the current generation of the addon
     * @return the resource names of the configs
     */
    private static List<String> registeredConfigs(AddonContainer container) {
        var names = CONFIG_NAMES.getOrDefault(container.id(), Map.of());
        return container.metadata().mixins().stream().filter(config -> names.containsKey(config) || !AddonMixins.isLeftOut(config)).toList();
    }

    /**
     * Compares the generations and checks that the JVM allows every change. On a client, it refuses a change of a
     * client class.
     *
     * @param current the current generation
     * @param next the next generation
     * @param registered the configs of the current generation that are registered with Mixin
     * @return the change to apply
     * @throws Refused if the JVM does not allow a change, or the change touches a client class on a client
     */
    private static CodeChange prepare(AddonContainer current, AddonContainer next, List<String> registered) {
        var oldBytes = new HashMap<String, byte[]>(STALE.getOrDefault(current.id(), Map.of()));
        oldBytes.putAll(current.source().snapshot().classBytes());
        var diff = AddonDiff.compute(oldBytes, next.source().snapshot().classBytes());
        var clientClasses = AddonReloader.changedClientClasses(current, next, diff);
        if (!clientClasses.isEmpty()) {
            throw new Refused("Cannot change addon {}: it changes the client classes {}, which need a restart of the game!", current.id(), TridentMessage.join(", ", clientClasses));
        }

        var configs = AddonReloader.changedConfigs(current, next, diff, registered);
        var plan = AddonReloader.plan(diff, configs);

        var refusals = new ArrayList<TridentMessage>();
        plan.refused().forEach(refusal -> refusals.add(TridentMessage.of("{}: {}", refusal.name(), refusal.details())));

        var replaced = configs.replaced();
        if ((!replaced.isEmpty() || !configs.removed().isEmpty()) && !TridentInstrumentation.capabilities().canChangeSchema()) {
            var names = new LinkedHashSet<>(replaced);
            names.addAll(configs.removed());
            refusals.add(TridentMessage.of("mixin config {}: structure changes need the JetBrains Runtime with -XX:+AllowEnhancedClassRedefinition", TridentMessage.join(", ", names)));
        }

        if (!refusals.isEmpty()) {
            throw new Refused("Cannot change addon {}, nothing was changed. Restart the server, or fix these: {}!", current.id(), TridentMessage.join("; ", refusals));
        }

        return new CodeChange(diff, plan, configs, Map.copyOf(oldBytes));
    }

    /**
     * Finds the client classes that a change touches on a client: the added, removed and changed classes that either
     * generation lists as client classes, and the classes that only one of the lists has. A client part runs once, so
     * a change of it needs a restart. A dedicated server has no client class, so it finds none there.
     *
     * @param current the current generation
     * @param next the next generation
     * @param diff the differences of the classes
     * @return the binary names of the touched client classes, sorted
     */
    private static Set<String> changedClientClasses(AddonContainer current, AddonContainer next, AddonDiff diff) {
        if (Trident.requireHost().isDedicatedServer()) {
            return Set.of();
        }

        var clientClasses = new HashSet<>(current.clientClassNames());
        clientClasses.addAll(next.clientClassNames());
        var changed = new TreeSet<String>();
        for (var names : List.of(diff.added(), diff.removed(), diff.changed().keySet(), diff.mixins().keySet())) {
            names.stream().filter(clientClasses::contains).forEach(changed::add);
        }

        for (var name : clientClasses) {
            if (current.clientClassNames().contains(name) != next.clientClassNames().contains(name)) {
                changed.add(name);
            }
        }

        return changed;
    }

    /**
     * Finds the mixin configs that must be replaced, added or removed, and the mixin classes whose bodies Mixin can
     * reload. The config of a mixin class is the one that lists it, or the one that applies it if its plugin added it.
     * <p>
     * A changed body needs no step if the mixin applies to nothing here, such as a mixin of the other side or one that
     * the plugin of its config declined. If Mixin did not apply the class for another reason, such as an error in the
     * old class, only a new generation of the config can apply it.
     *
     * @param current the current generation
     * @param next the next generation
     * @param diff the differences of the classes
     * @param registered the configs of the current generation that are registered with Mixin
     * @return the config changes
     */
    private static ConfigChanges changedConfigs(AddonContainer current, AddonContainer next, AddonDiff diff, List<String> registered) {
        var oldConfigs = current.metadata().mixins().stream().filter(registered::contains).toList();
        var newConfigs = next.metadata().mixins();
        var replaced = new LinkedHashSet<String>();
        var bodies = new LinkedHashMap<String, byte[]>();
        var unlisted = new ArrayList<String>();
        var idle = new LinkedHashSet<String>();

        for (var change : diff.mixins().values()) {
            var applied = change.kind() == AddonDiff.MixinChange.Kind.ADDED ? null : AddonMixinReloader.configOf(change.name());
            var config = AddonReloader.configOfMixin(current, change.name());
            if (config == null) {
                config = AddonReloader.configOfMixin(next, change.name());
            }

            if (config == null && applied != null) {
                config = AddonMixinReloader.baseName(applied);
            }

            if (config == null) {
                unlisted.add(change.name());
                continue;
            }

            if (!newConfigs.contains(config)) {
                continue;
            }

            if (change.kind() != AddonDiff.MixinChange.Kind.BODY_ONLY || !oldConfigs.contains(config)) {
                replaced.add(config);
                continue;
            }

            if (applied == null && AddonMixinReloader.appliesToNothing(change.name())) {
                idle.add(change.name());
                continue;
            }

            var bytes = applied == null ? null : next.source().snapshot().classBytes(change.name());
            if (bytes == null) {
                replaced.add(config);
            } else {
                bodies.put(change.name(), bytes);
            }
        }

        for (var config : newConfigs) {
            if (oldConfigs.contains(config) && !Arrays.equals(current.source().snapshot().read(config), next.source().snapshot().read(config))) {
                replaced.add(config);
            }
        }

        replaced.retainAll(oldConfigs);

        for (var config : replaced) {
            bodies.keySet().removeIf(mixin -> config.equals(AddonMixinReloader.baseName(Objects.requireNonNullElse(AddonMixinReloader.configOf(mixin), ""))));
        }

        var added = newConfigs.stream().filter(config -> !oldConfigs.contains(config)).toList();
        var removed = oldConfigs.stream().filter(config -> !newConfigs.contains(config)).toList();
        return new ConfigChanges(List.copyOf(replaced), added, removed, bodies, unlisted, idle);
    }

    /**
     * Finds the config of the addon that lists the mixin class. It reads the {@code package} and the mixin lists of
     * each config of the generation.
     *
     * @param container the generation
     * @param mixin the binary name of the mixin class
     * @return the resource name of the config, or {@code null} if no config lists the class
     */
    private static @Nullable String configOfMixin(AddonContainer container, String mixin) {
        for (var config : container.metadata().mixins()) {
            var bytes = container.source().snapshot().read(config);
            if (bytes == null) {
                continue;
            }

            try {
                var json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
                var pkg = json.has("package") ? json.get("package").getAsString() : "";
                for (var key : List.of("mixins", "server", "client")) {
                    if (!json.has(key)) {
                        continue;
                    }

                    for (var element : json.getAsJsonArray(key)) {
                        if ((pkg.isEmpty() ? element.getAsString() : pkg + "." + element.getAsString()).equals(mixin)) {
                            return config;
                        }
                    }
                }
            } catch (RuntimeException e) {
                TridentLogger.warn("Failed to read mixin config {} of addon {}: {}", config, container.id(), e.toString());
            }
        }
        return null;
    }

    /**
     * Gives the class source the next generation, redefines the changed loaded classes, then applies the mixin changes.
     * A class that has mixins applied, such as an addon class that another addon targets on Fabric, is built again with
     * {@link TridentHost#retransformTarget}, so that it keeps its mixins. Each step records how to undo it in the
     * transaction, and the caller rolls the transaction back if a step fails. After the class source changes, the
     * loaded classes are read and checked again, so that a class that loaded since the preparation is redefined, or the
     * change is refused.
     *
     * @param current the current generation
     * @param next the next generation
     * @param change the change to apply
     * @param log the log of the change
     * @param transaction collects the undo steps
     */
    private static void applyCode(AddonContainer current, AddonContainer next, CodeChange change, Log log, Transaction transaction) {
        var host = Trident.host();
        if (host == null) {
            throw new IllegalStateException("Trident has not discovered addons");
        }

        Function<String, byte[]> retransform = host::retransformTarget;
        var names = CONFIG_NAMES.computeIfAbsent(next.id(), __ -> new ConcurrentHashMap<>());
        var savedNames = Map.copyOf(names);
        transaction.onUndo(() -> {
            names.clear();
            names.putAll(savedNames);
        });

        transaction.onUndo(() -> host.updateClassSource(current));
        host.updateClassSource(next);

        var plan = AddonReloader.replan(current.id(), change);
        var classes = AddonReloader.loadedClasses(plan.redefine());
        if (!classes.isEmpty()) {
            var definitions = new LinkedHashMap<Class<?>, byte[]>();
            var undo = new LinkedHashMap<Class<?>, byte[]>();
            var mixinTargets = new LinkedHashMap<String, Class<?>>();
            classes.forEach((name, clazz) -> {
                if (AddonMixinReloader.hasAppliedMixins(name)) {
                    mixinTargets.put(name, clazz);
                    definitions.put(clazz, retransform.apply(name));
                } else {
                    definitions.put(clazz, Objects.requireNonNull(next.source().snapshot().classBytes(name)));
                    var old = change.oldBytes().get(name);
                    if (old != null) {
                        undo.put(clazz, old);
                    }
                }
            });

            var result = TridentInstrumentation.redefine(definitions);
            if (!result.success()) {
                throw new IllegalStateException(result.message(), result.error());
            }

            transaction.onUndo(() -> {
                var restore = new LinkedHashMap<>(undo);
                if (!mixinTargets.isEmpty()) {
                    host.updateClassSource(current);
                    mixinTargets.forEach((name, clazz) -> restore.put(clazz, retransform.apply(name)));
                }

                var restored = TridentInstrumentation.redefine(restore);
                if (!restored.success()) {
                    throw new IllegalStateException("Failed to restore the classes of addon " + current.id() + ": " + restored.message(), restored.error());
                }
            });

            log.add("Redefined {}.", TridentMessage.count(definitions.size(), "class", "classes"));
        }

        var configs = change.configs();
        if (!configs.bodies().isEmpty()) {
            var mixins = AddonMixinReloader.reloadBodies(configs.bodies(), retransform);
            mixins.apply();
            transaction.onUndo(() -> mixins.revert(retransform));
            log.add("Reloaded {}, retransformed {}.", TridentMessage.count(configs.bodies().size(), "mixin", "mixins"), AddonReloader.targets(mixins.targets()));
        }

        for (var config : configs.replaced()) {
            var live = names.getOrDefault(config, config);
            var name = AddonReloader.nextConfigName(config);
            AddonReloader.publishConfig(host, next, config, name);
            var replaced = AddonMixinReloader.replaceConfig(next.id(), live, name, retransform);
            replaced.apply();
            transaction.onUndo(() -> replaced.revert(retransform));
            names.put(config, name);
            log.add("Replaced mixin config {} with {}, retransformed {}.", live, name, AddonReloader.targets(replaced.targets()));
        }

        for (var config : configs.added()) {
            var name = AddonReloader.nextConfigName(config);
            AddonReloader.publishConfig(host, next, config, name);
            var added = AddonMixinReloader.addConfig(next.id(), name, retransform);
            added.apply();
            transaction.onUndo(() -> added.revert(retransform));
            names.put(config, name);
            log.add("Added mixin config {}, retransformed {}.", name, AddonReloader.targets(added.targets()));
        }

        for (var config : configs.removed()) {
            var live = names.getOrDefault(config, config);
            var removed = AddonMixinReloader.removeConfig(live, retransform);
            removed.apply();
            transaction.onUndo(() -> removed.revert(retransform));
            names.remove(config);
            log.add("Removed mixin config {}.", live);
        }

        AddonReloader.updateStale(current, next, plan, change);

        if (!configs.unlisted().isEmpty()) {
            log.add("No mixin config applies {}, so the change of {} has no effect.", TridentMessage.join(", ", configs.unlisted()), configs.unlisted().size() == 1 ? TridentMessage.text("this mixin") : TridentMessage.text("these mixins"));
        }

        if (!plan.stale().isEmpty()) {
            log.add("{} loaded but unused.", TridentMessage.count(plan.stale().size(), "removed class stays", "removed classes stay"));
        }
    }

    /**
     * Plans the changes for the classes that are loaded now. A changed mixin that applies to nothing needs nothing from
     * the JVM, so it is left out.
     *
     * @param diff the differences of the classes
     * @param configs the mixin config changes
     * @return the plan
     */
    private static AddonDiff.Plan plan(AddonDiff diff, ConfigChanges configs) {
        var loaded = AddonReloader.loadedClassNames();
        Predicate<String> isLoaded = loaded == null ? name -> true : loaded::contains;
        return AddonDiff.plan(diff.withoutMixins(configs.idle()), TridentInstrumentation.capabilities(), isLoaded);
    }

    /**
     * Checks the classes again after the class source serves the next generation. A class that loaded since the
     * preparation is now redefined, or the change is refused if the JVM does not allow its change.
     *
     * @param id the ID of the addon
     * @param change the prepared change
     * @return the plan for the classes that are loaded now
     * @throws Refused if the JVM does not allow the change of a class that loaded since the preparation
     */
    private static AddonDiff.Plan replan(String id, CodeChange change) {
        var plan = AddonReloader.plan(change.diff(), change.configs());
        if (!plan.allowed()) {
            var refusals = new ArrayList<TridentMessage>();
            plan.refused().forEach(refusal -> refusals.add(TridentMessage.of("{}: {}", refusal.name(), refusal.details())));
            throw new Refused("Cannot change addon {}, a class loaded while the change was prepared: {}!", id, TridentMessage.join("; ", refusals));
        }
        return plan;
    }

    /**
     * Describes the targets of a mixin change for the log of the change.
     *
     * @param targets the targets, with their new bytes
     * @return the number of targets with its noun
     */
    private static TridentMessage targets(Map<Class<?>, byte[]> targets) {
        return TridentMessage.count(targets.size(), "target", "targets");
    }

    /**
     * Records the bytes of the removed classes that stay loaded, so that a later generation that has them again
     * redefines them, and forgets the classes that the next generation has again.
     *
     * @param current the current generation
     * @param next the next generation
     * @param plan the plan of the applied change
     * @param change the applied change
     */
    private static void updateStale(AddonContainer current, AddonContainer next, AddonDiff.Plan plan, CodeChange change) {
        var stale = STALE.computeIfAbsent(current.id(), __ -> new ConcurrentHashMap<>());
        for (var name : plan.stale()) {
            var bytes = change.oldBytes().get(name);
            if (bytes != null) {
                stale.put(name, bytes);
            }
        }

        stale.keySet().removeIf(name -> next.source().snapshot().classBytes(name) != null);
    }

    /**
     * Gives a mixin config a name that Mixin has never registered. The first name is the resource name of the config.
     * Later names have a serial number, such as {@code example.mixins.json@2}. A name is never given twice, because
     * Mixin keeps every name it registered, also of a change that failed.
     *
     * @param config the resource name of the config
     * @return the name to register the config under
     */
    private static String nextConfigName(String config) {
        var base = AddonMixinReloader.baseName(config);
        var candidate = base;
        var serial = 1;
        while (USED_CONFIG_NAMES.contains(candidate) || AddonMixinReloader.isNameUsed(candidate)) {
            serial++;
            candidate = AddonMixinReloader.generationName(base, serial);
        }

        USED_CONFIG_NAMES.add(candidate);
        return candidate;
    }

    /**
     * Makes the mixin config of the generation loadable under its generation name.
     *
     * @param host the host of Trident
     * @param container the generation
     * @param config the resource name of the config
     * @param name the generation name of the config
     */
    private static void publishConfig(TridentHost host, AddonContainer container, String config, String name) {
        var bytes = container.source().snapshot().read(config);
        if (bytes == null) {
            throw new IllegalStateException("Addon " + container.id() + " has no mixin config " + config);
        }

        host.publishResource(container.id(), name, bytes);
    }

    /**
     * Replaces the current generation of the addon with the next one in Trident. If the addon is set up, as in a
     * hotswap, it also reads the permission manifest and the lang file of the next generation. Otherwise the setup of
     * the addon reads them.
     *
     * @param current the current generation
     * @param next the next generation
     */
    private static void replace(AddonContainer current, AddonContainer next) {
        Trident.replace(next);
        var setUp = AddonReloader.state(next.id()) == State.LOADED;
        var manifest = setUp ? next.source().snapshot().read(PermissionRegistry.MANIFEST) : null;
        if (manifest != null) {
            PermissionRegistry.load(next.id(), manifest, Trident.classLoader());
        }

        var lang = setUp ? next.source().snapshot().read(LangFile.PATH) : null;
        if (lang != null) {
            LangRegistry.load(next.id(), lang);
        }

        if (current.generation() != next.generation()) {
            TridentLogger.debug("Addon {} is now generation {}", next.id(), next.generation());
        }
    }

    /**
     * Adds the mixin configs of an addon that loads at runtime. Each added config records its removal in the
     * transaction, so that a failure of a later config removes the earlier ones.
     *
     * @param container the addon
     * @param log the log of the change
     * @param transaction collects the undo steps
     */
    private static void addMixinConfigs(AddonContainer container, Log log, Transaction transaction) {
        if (container.metadata().mixins().isEmpty()) {
            return;
        }

        var host = Trident.requireHost();
        Function<String, byte[]> retransform = host::retransformTarget;
        var names = CONFIG_NAMES.computeIfAbsent(container.id(), __ -> new ConcurrentHashMap<>());
        for (var config : container.metadata().mixins()) {
            var name = AddonReloader.nextConfigName(config);
            if (!name.equals(config)) {
                AddonReloader.publishConfig(host, container, config, name);
            }

            var added = AddonMixinReloader.addConfig(container.id(), name, retransform);
            added.apply();
            transaction.onUndo(() -> added.revert(retransform));
            names.put(config, name);
            log.add("Added mixin config {}, retransformed {}.", name, AddonReloader.targets(added.targets()));
        }
    }

    /**
     * Removes the mixin configs of an addon that unloads. If the JVM cannot remove them from loaded targets, the mixins
     * stay applied to those targets.
     *
     * @param container the addon
     * @param log the log of the change
     * @return the configs that stay registered with Mixin
     */
    private static List<String> removeMixinConfigs(AddonContainer container, Log log) {
        var host = Trident.requireHost();
        var names = CONFIG_NAMES.computeIfAbsent(container.id(), __ -> new ConcurrentHashMap<>());
        var kept = new ArrayList<String>();
        for (var config : AddonReloader.registeredConfigs(container)) {
            var live = names.getOrDefault(config, config);
            try {
                var removed = AddonMixinReloader.removeConfig(live, host::retransformTarget);
                removed.apply();
                names.remove(config);
                log.add("Removed mixin config {}.", live);
            } catch (RuntimeException e) {
                kept.add(config);
                log.add("Mixin config {} stays applied to loaded targets until a restart.", live);
                TridentLogger.debug("Mixin config {} could not be removed: {}", live, e.getMessage());
            }
        }
        return kept;
    }

    /**
     * Makes an addon that was unloaded and is loaded again the next generation of its last generation, so that its
     * classes that stay loaded are redefined and its mixin configs get new names.
     *
     * @param scanned the addon as it was scanned
     * @param last the last generation before the unload
     * @return the next generation
     */
    private static AddonContainer rebase(AddonContainer scanned, AddonContainer last) {
        return scanned.withSource(scanned.source().withGeneration(last.generation() + 1, last.source()));
    }

    /**
     * Tears the addons down in reverse order.
     *
     * @param ids the IDs of the addons in load order
     * @param log the log of the change
     * @return the state that each addon saved with {@link Addon.Persist}, by ID
     */
    private static Map<String, Object> teardownAll(List<String> ids, Log log) {
        var states = new HashMap<String, Object>();
        for (var i = ids.size() - 1; i >= 0; i--) {
            var container = AddonReloader.requireLoaded(ids.get(i));
            var state = AddonReloader.teardown(container, log);
            if (state != null) {
                states.put(container.id(), state);
            }
        }
        return states;
    }

    /**
     * Sets the addons up in order. An addon whose dependency failed stays torn down and keeps its state, see
     * {@link #init}.
     *
     * @param ids the IDs of the addons in load order
     * @param states the state that each addon saved, by ID
     * @param log the log of the change
     * @return the IDs of the addons that failed or stayed torn down
     */
    private static List<String> initAll(List<String> ids, Map<String, Object> states, Log log) {
        var failed = new ArrayList<String>();
        for (var id : ids) {
            var container = AddonReloader.requireLoaded(id);
            if (!AddonReloader.init(container, states.get(id), log)) {
                failed.add(id);
            }
        }
        return failed;
    }

    /**
     * Tears the addon down: saves its state, closes its pages, calls its {@link Addon.Teardown}, undoes its
     * registrations, removes its configs and bootstrap entries, and watches it for leaks. It saves the state and calls
     * {@link Addon.Teardown} only if the addon is set up. If {@link #turnOff} left the teardown of the addon out, it
     * runs now. The content that the addon registered stays until the next setup, see {@link #settleContent}, or until
     * an unload.
     *
     * @param container the addon
     * @param log the log of the change
     * @return the state that the addon saved with {@link Addon.Persist}, or {@code null}
     */
    private static @Nullable Object teardown(AddonContainer container, Log log) {
        var id = container.id();
        var setUp = AddonReloader.state(id) == State.LOADED;
        var open = OPEN_SETUPS.remove(id);
        var main = setUp ? AddonReloader.mainClass(container) : open;
        Object state = null;
        if (setUp && main != null) {
            state = AddonOwnership.runAs(id, () -> AddonReloader.persist(main));
        }

        var pages = AddonRegistries.closeUIs(id);
        if (main != null) {
            var failures = new ArrayList<Throwable>();
            AddonOwnership.runAs(id, () -> Bootstrapper.invokeStatic(main, Addon.Teardown.class, failures));
            failures.forEach(failure -> log.teardownFailed(id, failure));
        }

        var context = AddonContext.detach(id);
        if (context != null && context.hasContent()) {
            KEPT_CONTENT.put(id, context.takeContent());
        }

        var recorded = context == null ? 0 : context.size();
        var failedUndo = context == null ? 0 : context.teardown();
        var removed = AddonRegistries.teardownRegistries(id);
        if (context != null) {
            AddonLeakDetector.watch(id, context, List.of());
        }

        STATES.put(id, State.TORN_DOWN);

        var total = recorded - failedUndo + removed.values().stream().mapToInt(Integer::intValue).sum();
        var undone = failedUndo > 0 ? TridentMessage.of(", {} failed", TridentMessage.count(failedUndo, "undo action", "undo actions")) : TridentMessage.text("");
        log.add("Tore down addon {} ({} closed, {} removed{}).", id, TridentMessage.count(pages, "page", "pages"), TridentMessage.count(total, "registration", "registrations"), undone);
        return state;
    }

    /**
     * Sets the addon up: calls its {@link Addon.Setup} and entrypoints, registers its configs, reads the player data of
     * the online players, replays the lifecycle events that it missed and restores its state. If a step fails, it calls
     * {@link Addon.Teardown} if the setup method ran, and undoes the registrations of the addon. A main class that
     * cannot be loaded is a failure too. An addon whose addon dependencies are not set up stays torn down.
     * {@link #turnOff} tells what an addon that fails or stays torn down keeps. Its state is kept for its next setup.
     *
     * @param container the addon
     * @param persisted the state that the addon saved with {@link Addon.Persist}, or {@code null} to use a state that
     *     was kept from an earlier setup that did not run
     * @param log the log of the change
     * @return {@code true} if the addon is set up
     */
    private static boolean init(AddonContainer container, @Nullable Object persisted, Log log) {
        var id = container.id();
        var state = persisted != null ? persisted : KEPT_STATES.remove(id);
        var blocked = AddonReloader.blockingDependencies(container);
        if (!blocked.isEmpty()) {
            if (state != null) {
                KEPT_STATES.put(id, state);
            }

            Class<?> ran = null;
            if (AddonReloader.isNeededByContent(id)) {
                ran = AddonReloader.setUpForContent(container);
            }

            AddonReloader.turnOff(container, ran, failure -> log.teardownFailed(id, failure));
            log.add("Addon {} stays torn down, these addons it depends on are not set up: {}!", id, TridentMessage.join(", ", blocked));
            return false;
        }

        var failures = new ArrayList<Throwable>();
        var setupRan = new boolean[1];
        Class<?> main = null;
        try {
            main = AddonReloader.loadMainClass(container);
            AddonReloader.runSetup(container, main, state, true, setupRan, failures);
        } catch (ClassNotFoundException | RuntimeException | LinkageError e) {
            TridentLogger.error("Failed to set up addon " + id, e);
            failures.add(e);
        }

        if (failures.isEmpty()) {
            AddonReloader.settleContent(id, true);
            STATES.put(id, State.LOADED);
            WorldGuard.recovered(id);
            log.add("Set up addon {}.", id);
            return true;
        }

        AddonReloader.turnOff(container, setupRan[0] ? main : null, failure -> log.teardownFailed(id, failure));

        if (state != null) {
            KEPT_STATES.put(id, state);
        }

        log.add("Addon {} failed to set up and was torn down: {}!", id, AddonReloader.data(failures.getFirst()));

        return false;
    }

    /**
     * Runs the steps of {@link #init} that can fail: turns the messages of the addon on again, loads the permission
     * manifest and the lang file, calls {@link Addon.Setup} and the entrypoints, registers the configs, reads the
     * player data of the online players, replays the lifecycle events and restores the state.
     *
     * @param container the addon
     * @param main the main class, or {@code null} if the addon has none
     * @param state the state to restore, or {@code null}
     * @param replay {@code true} to read the player data of the online players and to replay the lifecycle events
     * @param setupRan gets {@code true} in its first element before {@link Addon.Setup} runs
     * @param failures receives what the methods of the addon throw
     */
    private static void runSetup(AddonContainer container, @Nullable Class<?> main, @Nullable Object state, boolean replay, boolean[] setupRan, List<Throwable> failures) {
        var id = container.id();
        Handshake.turnOn(id);
        AddonOwnership.runAs(id, () -> {
            AddonReloader.loadResources(container);

            if (main != null) {
                setupRan[0] = true;
                Bootstrapper.invokeStatic(main, Addon.Setup.class, failures);
            }

            var bootstrap = Bootstrapper.addAddon(id, container.classes(), Trident.classLoader());
            failures.addAll(bootstrap.failures());
            AtlantisConfigFinder.registerAddon(id, bootstrap.configClasses());
            AtlantisConfig.gatherAddonTypeAdapters(id);

            var server = Mods.modLoader().server();
            if (phase != Phase.STOPPED && server != null) {
                AtlantisConfigFinder.loadAddon(id);
                PermissionRegistry.runProviders(id);
            }

            if (replay && phase != Phase.STOPPED && server != null) {
                ListenerEvent.of(UEvent.SERVER_STARTING).emitTo(id, new ServerLifecycleEventPayload.Starting(server));

                if (phase == Phase.STARTED) {
                    ListenerEvent.of(UEvent.SERVER_STARTED).emitTo(id, new ServerLifecycleEventPayload.Started(server));
                }

                var replaysLogins = container.metadata().reloadReplaysLogins() && Settings.get().isTridentReloadReplayLogins();
                AtlantisConfigFinder.joinOnlinePlayers(id, replaysLogins);

                if (replaysLogins) {
                    for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
                        ListenerEvent.of(UEvent.LOG_IN).emitTo(id, new PlayerEventPayload.LogIn(player));
                    }
                }
            }

            if (main != null && state != null) {
                AddonReloader.restore(main, state);
            }
        });
    }

    /**
     * Runs the setup of an addon only for the content that needs it, before {@link #turnOff} turns the addon off: a
     * dependency of the addon is not set up, so the addon cannot run, but its teardown cleared what the content needs.
     * It does what the start does for such an addon, so it replays no lifecycle events. A failure is logged. Without a
     * failure, the new content replaces the old one, whose state the teardown ended.
     *
     * @param container the addon
     * @return the main class if its {@link Addon.Setup} ran, else {@code null}
     */
    private static @Nullable Class<?> setUpForContent(AddonContainer container) {
        var id = container.id();
        var failures = new ArrayList<Throwable>();
        var setupRan = new boolean[1];
        Class<?> main = null;
        try {
            main = AddonReloader.loadMainClass(container);
            AddonReloader.runSetup(container, main, null, false, setupRan, failures);
        } catch (ClassNotFoundException | RuntimeException | LinkageError e) {
            failures.add(e);
        }

        if (failures.isEmpty()) {
            AddonReloader.settleContent(id, true);
        }

        failures.forEach(failure -> TridentLogger.warn("Failed to set up addon {} for its registry content: {}", id, AddonReloader.data(failure).plain()));
        return setupRan[0] ? main : null;
    }

    /**
     * Sets an addon up when the game starts: loads its permission manifest and its lang file, and calls its
     * {@link Addon.Setup}. The bootstrap calls its entrypoints and registers its configs later. A failure is recorded
     * for {@link #turnFailedAddonsOff()}.
     *
     * @param container the addon
     */
    @ApiStatus.Internal
    public static void setUpAtStart(AddonContainer container) {
        var id = container.id();
        var failures = new ArrayList<Throwable>();
        try {
            AddonReloader.loadResources(container);
            var main = AddonReloader.loadMainClass(container);
            if (main != null) {
                OPEN_SETUPS.put(id, main);
                AddonOwnership.runAs(id, () -> Bootstrapper.invokeStatic(main, Addon.Setup.class, failures));
            }
        } catch (ClassNotFoundException | RuntimeException | LinkageError e) {
            TridentLogger.error("Failed to set up addon " + id, e);
            failures.add(e);
        }

        if (!failures.isEmpty()) {
            START_FAILURES.put(id, failures.getFirst());
        }
    }

    /**
     * Turns the addons whose setup failed at the start off with {@link #turnOff}, and the addons that depend on them,
     * dependents first. The bootstrap calls this after every setup and entrypoint ran. Thus, each addon has registered
     * its content as if no addon had failed. An unexpected exception is logged, so that the game still starts.
     * {@link WorldGuard} gets a problem for each addon that is off.
     */
    public static void turnFailedAddonsOff() {
        var failed = new LinkedHashSet<>(START_FAILURES.keySet());
        START_FAILURES.keySet().forEach(id -> failed.addAll(Trident.dependentsOf(id)));
        var setups = Map.copyOf(OPEN_SETUPS);
        OPEN_SETUPS.clear();

        var ordered = Trident.addons().stream().filter(container -> failed.contains(container.id())).toList();
        for (var container : ordered.reversed()) {
            var id = container.id();
            AddonReloader.guarded(id, () -> AddonReloader.turnOff(container, setups.get(id), failure -> TridentLogger.error("@Addon.Teardown of addon {} failed: {}", id, failure.toString())));
            STATES.put(id, State.FAILED);
        }

        for (var container : ordered) {
            var cause = START_FAILURES.get(container.id());
            WorldGuard.replace(AddonReloader.startProblem(container.id(), cause));

            if (cause != null) {
                AddonReloader.guarded(container.id(), () -> AddonReloader.reportStartFailure(container, cause));
            }
        }

        START_FAILURES.clear();
    }

    /**
     * Makes the problem of an addon that is off after the start.
     *
     * @param id the ID of the addon
     * @param cause what its setup threw, or {@code null} if an addon that it depends on failed
     * @return the problem
     */
    private static AddonProblem startProblem(String id, @Nullable Throwable cause) {
        if (cause != null) {
            return AddonProblem.of(id, TridentMessage.of("its setup failed: {}", WorldGuard.data(cause)));
        }

        var failed = List.copyOf(START_FAILURES.keySet()).stream().filter(other -> Trident.dependentsOf(other).contains(id)).toList();
        return AddonProblem.of(id, TridentMessage.of("it depends on {}, whose setup failed", TridentMessage.join(", ", failed)));
    }

    /**
     * Runs a step that turns an addon off, and logs what it throws.
     *
     * @param id the ID of the addon
     * @param step the step
     */
    private static void guarded(String id, Runnable step) {
        try {
            step.run();
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError error) {
                throw error;
            }

            TridentLogger.error("Failed to turn addon " + id + " off completely", e);
        }
    }

    /**
     * Logs that an addon failed to set up at the start, with the addons that are off because of it and what to do. It
     * names the reinitialize only if that can replace a restart: no addon that is off has registry content, which only
     * a start registers completely, or a client part that must run on this client.
     *
     * @param container the addon
     * @param cause the failure
     */
    private static void reportStartFailure(AddonContainer container, Throwable cause) {
        var id = container.id();
        var dependents = Trident.dependentsOf(id);
        var others = dependents.isEmpty() ? "" : " These addons depend on it and are off too: " + String.join(", ", dependents) + ".";
        var off = AddonReloader.withDependents(id);
        var content = off.stream().anyMatch(AddonReloader::hasContent);
        var kept = content ? " The levels and registry entries that these addons registered stay, so that no world loses them." : "";
        var clientPart = off.stream().map(Trident::container).anyMatch(other -> other != null && other.clientEntryClass() != null);
        var advice = content || clientPart ? "Fix the cause, then restart." : "Fix the cause, then restart, or run /atlantis trident reinit " + id + " --force";
        TridentLogger.error("Addon {} failed to set up and is off: {}.{}{} {}", id, AddonReloader.data(cause).plain(), others, kept, advice);
    }

    /**
     * Loads the permission manifest and the lang file of the addon from its current generation.
     *
     * @param container the addon
     */
    private static void loadResources(AddonContainer container) {
        var manifest = container.source().snapshot().read(PermissionRegistry.MANIFEST);
        if (manifest != null) {
            PermissionRegistry.load(container.id(), manifest, Trident.classLoader());
        }

        var lang = container.source().snapshot().read(LangFile.PATH);
        if (lang != null) {
            LangRegistry.load(container.id(), lang);
        }
    }

    /**
     * Finds the addons that stop an addon from its setup.
     *
     * @param container the addon
     * @return the IDs of the loaded addons that it depends on and that are not set up
     */
    private static List<String> blockingDependencies(AddonContainer container) {
        return container.metadata().depends().keySet().stream()
                .filter(dependency -> Trident.container(dependency) != null && AddonReloader.state(dependency) != State.LOADED)
                .toList();
    }

    /**
     * Turns an addon off that failed to set up, or that depends on an addon that did, and marks it as
     * {@link State#FAILED}. The start, a reinitialize or reload that fails, and the dependents of an addon that failed
     * all use this method, so this is the one rule for what an addon that is off keeps:
     * <ul>
     *     <li><b>Content</b> is what an addon adds to the registries of the game: its listeners of registry injection
     *     and of the NeoForge mod bus, its chunk generators and its dimension types. A world can hold it. Without it,
     *     the game drops levels, items and other data when it reads the world, and shows its warning about experimental
     *     settings. Content always stays. {@link #settleContent} decides between the content of two setups.</li>
     *     <li><b>What content needs</b> stays too. Content can use the static state and the configs of its own addon
     *     and of each addon that this one depends on, directly or through others. For all of these addons ({@link
     *     #isNeededByContent}), the {@link Addon.Teardown} method and the actions of {@link AddonContext#onTeardown}
     *     wait until the next teardown of the addon, and the configs, type adapters and bootstrap entries stay.</li>
     *     <li><b>Everything else</b> goes: the other listeners, the commands, pages, tasks, threads and pools of the
     *     {@link AddonContext}, the permission nodes, texts, messages and synced values. An addon that no content needs
     *     is torn down completely.</li>
     * </ul>
     *
     * @param container the addon
     * @param main the main class if its {@link Addon.Setup} ran and its {@link Addon.Teardown} did not, else
     *     {@code null}
     * @param onFailure gets what {@link Addon.Teardown} throws
     */
    private static void turnOff(AddonContainer container, @Nullable Class<?> main, Consumer<Throwable> onFailure) {
        var id = container.id();
        var needed = AddonReloader.isNeededByContent(id);
        if (main != null && needed) {
            OPEN_SETUPS.put(id, main);
        } else if (main != null) {
            var failures = new ArrayList<Throwable>();
            AddonOwnership.runAs(id, () -> Bootstrapper.invokeStatic(main, Addon.Teardown.class, failures));
            failures.forEach(onFailure);
        }

        AddonReloader.settleContent(id, false);
        var context = AddonContext.detach(id);
        if (context != null) {
            context.turnOff(needed);
        }

        AddonRegistries.teardownRegistries(id, needed);
        STATES.put(id, State.FAILED);
    }

    /**
     * Checks if registry content can need the state and the configs of an addon: the addon registered content, or an
     * addon that depends on it, directly or through others, did.
     *
     * @param id the ID of the addon
     * @return {@code true} if {@link #turnOff} must keep them
     */
    @ApiStatus.Internal
    public static boolean isNeededByContent(String id) {
        return AddonReloader.withDependents(id).stream().anyMatch(AddonReloader::hasContent);
    }

    /**
     * Checks if an addon registered content, in this setup or in the one before it.
     *
     * @param id the ID of the addon
     * @return {@code true} if it did
     */
    @ApiStatus.Internal
    public static boolean hasContent(String id) {
        var context = AddonContext.find(id);
        return AddonRegistries.hasContent(id) || KEPT_CONTENT.containsKey(id) || (context != null && context.hasContent());
    }

    /**
     * Decides which content of an addon stays after a setup: that of the setup, or that of the setup before it, which
     * the teardown kept. The new content replaces the old one if the setup succeeded and registered content. Otherwise
     * the old content stays, because the next world of a single player session needs it.
     *
     * @param id the ID of the addon
     * @param succeeded {@code true} if the setup succeeded
     */
    private static void settleContent(String id, boolean succeeded) {
        var old = KEPT_CONTENT.remove(id);
        if (old == null) {
            return;
        }

        var context = AddonContext.of(id);
        if (succeeded && context.hasContent()) {
            context.undo(old);
            return;
        }

        context.undoContent();
        old.forEach(context::recordContent);
    }

    /**
     * Loads the main class of the addon without initializing it. A class that cannot be loaded is logged.
     *
     * @param container the addon
     * @return the main class, or {@code null} if the addon has none or it cannot be loaded
     */
    private static @Nullable Class<?> mainClass(AddonContainer container) {
        try {
            return AddonReloader.loadMainClass(container);
        } catch (ClassNotFoundException | LinkageError e) {
            TridentLogger.error("Failed to load main class " + container.mainClass() + " of addon " + container.id(), e);
            return null;
        }
    }

    /**
     * Loads the main class of the addon without initializing it.
     *
     * @param container the addon
     * @return the main class, or {@code null} if the addon has none
     * @throws ClassNotFoundException if the class does not exist
     */
    private static @Nullable Class<?> loadMainClass(AddonContainer container) throws ClassNotFoundException {
        var name = container.mainClass();
        return name == null ? null : Class.forName(name, false, Trident.classLoader());
    }

    /**
     * Calls the {@link Addon.Persist} method of the main class.
     *
     * @param main the main class
     * @return the saved state, or {@code null} if there is no such method or it fails
     */
    private static @Nullable Object persist(Class<?> main) {
        var method = AddonReloader.findAnnotated(main, Addon.Persist.class);
        if (method == null || method.getParameterCount() != 0) {
            return null;
        }

        try {
            return method.invoke(null);
        } catch (InvocationTargetException e) {
            TridentLogger.error("@Addon.Persist method of " + main.getName() + " failed", e.getCause());
        } catch (ReflectiveOperationException | RuntimeException e) {
            TridentLogger.error("Failed to call @Addon.Persist method of " + main.getName(), e);
        }

        return null;
    }

    /**
     * Calls the {@link Addon.Restore} method of the main class with the saved state, if the state has the type of its
     * parameter.
     *
     * @param main the main class
     * @param state the saved state
     */
    private static void restore(Class<?> main, Object state) {
        var method = AddonReloader.findAnnotated(main, Addon.Restore.class);
        if (method == null || method.getParameterCount() != 1) {
            return;
        }

        if (!method.getParameterTypes()[0].isInstance(state)) {
            TridentLogger.warn("Skipping @Addon.Restore of {}, it takes {} but the state is {}", main.getName(), method.getParameterTypes()[0].getName(), state.getClass().getName());
            return;
        }

        try {
            method.invoke(null, state);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("@Addon.Restore method of " + main.getName() + " failed", e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to call @Addon.Restore method of " + main.getName(), e);
        }
    }

    /**
     * Finds the static method of the class that has the annotation.
     *
     * @param clazz the class
     * @param annotation the annotation
     * @return the accessible method, or {@code null} if there is none
     */
    private static @Nullable Method findAnnotated(Class<?> clazz, Class<? extends Annotation> annotation) {
        for (var method : clazz.getDeclaredMethods()) {
            if (method.isAnnotationPresent(annotation) && Modifier.isStatic(method.getModifiers())) {
                method.setAccessible(true);
                return method;
            }
        }
        return null;
    }

    /**
     * @return the binary names of all loaded classes, or {@code null} if the agent is not loaded and Trident cannot
     *     tell
     */
    private static @Nullable Set<String> loadedClassNames() {
        var instrumentation = TridentInstrumentation.get();
        if (instrumentation == null) {
            return null;
        }

        var names = new HashSet<String>();
        for (var clazz : instrumentation.getAllLoadedClasses()) {
            names.add(clazz.getName());
        }
        return names;
    }

    /**
     * Finds the loaded classes with the names that the class loader of Trident sees.
     *
     * @param names the binary names
     * @return the loaded classes, by name
     */
    private static Map<String, Class<?>> loadedClasses(Set<String> names) {
        if (names.isEmpty()) {
            return Map.of();
        }

        var instrumentation = TridentInstrumentation.get();
        if (instrumentation == null) {
            throw new IllegalStateException("The Atlantis agent is not loaded");
        }

        var found = new LinkedHashMap<String, Class<?>>();
        for (var clazz : instrumentation.getAllLoadedClasses()) {
            if (names.contains(clazz.getName()) && AddonReloader.isAddonLoader(clazz.getClassLoader())) {
                found.putIfAbsent(clazz.getName(), clazz);
            }
        }

        return found;
    }

    /**
     * @param loader the class loader of a class
     * @return {@code true} if the class loader is the one that loads addon classes, or one of its ancestors
     */
    private static boolean isAddonLoader(@Nullable ClassLoader loader) {
        for (var current = Trident.classLoader(); current != null; current = current.getParent()) {
            if (Objects.equals(current, loader)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Logs a redefinition of an addon class that Trident did not make, such as an IDE HotSwap.
     *
     * @param redefinition the redefinition
     */
    private static void onExternalRedefinition(TridentRedefinitionListener.Redefinition redefinition) {
        if (redefinition.external()) {
            TridentLogger.info("Class {} of addon {} was redefined from outside Trident", redefinition.className(), redefinition.owner());
        }
    }

    /**
     * Tells how far the server has started.
     */
    private enum Phase {

        /**
         * No server runs, or it is stopping.
         */
        STOPPED,

        /**
         * The server is starting.
         */
        STARTING,

        /**
         * The server has started.
         */
        STARTED
    }

    /**
     * Tells the state of an addon after runtime changes.
     */
    public enum State {

        /**
         * The addon is set up.
         */
        LOADED,

        /**
         * The addon is torn down and waits to be set up again.
         */
        TORN_DOWN,

        /**
         * The addon failed to set up, or an addon that it depends on failed. It stays torn down.
         */
        FAILED,

        /**
         * The addon is not loaded.
         */
        UNLOADED
    }

    /**
     * Holds the result of a runtime change.
     *
     * @param success {@code true} if the change was applied
     * @param details the messages that describe the steps or the problems, with their data marked. The last one is the
     *     outcome.
     */
    public record Result(boolean success, List<TridentMessage> details) {

        /**
         * Creates the result with an immutable copy of the messages.
         *
         * @param success {@code true} if the change was applied
         * @param details the messages
         */
        public Result {
            details = List.copyOf(details);
        }

        /**
         * @return the texts of the messages
         */
        public List<String> messages() {
            return this.details.stream().map(TridentMessage::plain).toList();
        }

        /**
         * @param message the message, without data
         * @return a successful result with the message
         */
        public static Result success(String message) {
            return new Result(true, List.of(TridentMessage.text(message)));
        }

        /**
         * @param message the message, without data
         * @return a failed result with the message
         */
        public static Result failure(String message) {
            return new Result(false, List.of(TridentMessage.text(message)));
        }
    }

    /**
     * Holds the last generation of an addon that was unloaded.
     *
     * @param container the last generation
     * @param configs the mixin configs of the addon that stay registered with Mixin
     */
    private record Unloaded(AddonContainer container, List<String> configs) {}

    /**
     * Holds the checked changes of a hotswap or a reload.
     *
     * @param diff the differences of the classes
     * @param plan the classes to redefine and the mixins to apply again
     * @param configs the mixin config changes
     * @param oldBytes the bytes of the classes before the change, including removed classes that stay loaded, by
     *     binary name
     */
    private record CodeChange(AddonDiff diff, AddonDiff.Plan plan, ConfigChanges configs, Map<String, byte[]> oldBytes) {

        /**
         * @return {@code true} if no class, mixin or config changed
         */
        boolean isEmpty() {
            return this.diff.isEmpty() && this.configs.isEmpty();
        }

        /**
         * @return a short description of the changes
         */
        TridentMessage summary() {
            var addedMixins = this.countMixins(AddonDiff.MixinChange.Kind.ADDED);
            var removedMixins = this.countMixins(AddonDiff.MixinChange.Kind.REMOVED);
            var changedMixins = this.diff.mixins().size() - addedMixins - removedMixins;
            return TridentMessage.of("{} changed, {} added, {}, {} changed, {} added, {}",
                    this.diff.changed().size(), this.diff.added().size(), TridentMessage.count(this.diff.removed().size(), "removed class", "removed classes"),
                    changedMixins, addedMixins, TridentMessage.count(removedMixins, "removed mixin", "removed mixins"));
        }

        /**
         * @param kind the kind of mixin change
         * @return the number of mixin classes with that kind of change
         */
        private int countMixins(AddonDiff.MixinChange.Kind kind) {
            return (int) this.diff.mixins().values().stream().filter(change -> change.kind() == kind).count();
        }
    }

    /**
     * Holds the mixin config changes of a hotswap or a reload.
     *
     * @param replaced the configs that are replaced with a new generation
     * @param added the new configs
     * @param removed the removed configs
     * @param bodies the new bytes of the mixin classes whose bodies Mixin reloads, by binary name
     * @param unlisted the changed mixin classes that no config lists or applies, which change nothing
     * @param idle the mixin classes with a changed body that apply to nothing here
     */
    private record ConfigChanges(List<String> replaced, List<String> added, List<String> removed, Map<String, byte[]> bodies, List<String> unlisted, Set<String> idle) {

        /**
         * @return {@code true} if no config or mixin changed
         */
        boolean isEmpty() {
            return this.replaced.isEmpty() && this.added.isEmpty() && this.removed.isEmpty() && this.bodies.isEmpty();
        }
    }

    /**
     * Collects the messages of a change.
     */
    private static final class Log {

        private final List<TridentMessage> messages = new ArrayList<>();

        /**
         * Creates an empty log.
         */
        private Log() {}

        /**
         * Adds a message that an {@link Addon.Teardown} method failed.
         *
         * @param id the ID of the addon
         * @param failure what the method threw
         */
        void teardownFailed(String id, Throwable failure) {
            this.add("@Addon.Teardown of {} failed: {}!", id, AddonReloader.data(failure));
        }

        /**
         * Adds a message.
         *
         * @param template the template of {@link TridentMessage#of}
         * @param values the values of the template
         */
        void add(String template, Object... values) {
            var message = TridentMessage.of(template, values);
            this.messages.add(message);
            TridentLogger.info(message.plain());
        }

        /**
         * @param template the template of the last message
         * @param values the values of the template
         * @return a successful result with the messages
         */
        Result success(String template, Object... values) {
            this.messages.add(TridentMessage.of(template, values));
            return new Result(true, this.messages);
        }

        /**
         * @param template the template of the last message
         * @param values the values of the template
         * @return a failed result with the messages
         */
        Result failure(String template, Object... values) {
            this.messages.add(TridentMessage.of(template, values));
            return new Result(false, this.messages);
        }
    }

    /**
     * Collects the undo steps of a change, and runs them in reverse order if the change fails. If an undo step fails,
     * the addon is marked as needing a restart.
     */
    private static final class Transaction {

        private final String addonId;
        private final ArrayDeque<Runnable> undo = new ArrayDeque<>();

        /**
         * Creates an empty transaction.
         *
         * @param addonId the ID of the addon that the change is for
         */
        private Transaction(String addonId) {
            this.addonId = addonId;
        }

        /**
         * Records how to undo a step that ran, or is about to run.
         *
         * @param step the undo step
         */
        void onUndo(Runnable step) {
            this.undo.push(step);
        }

        /**
         * Runs the undo steps in reverse order. A step that fails is logged, and the others still run.
         *
         * @param log the log of the change
         */
        void rollback(Log log) {
            var failed = 0;
            while (!this.undo.isEmpty()) {
                try {
                    this.undo.pop().run();
                } catch (Throwable e) {
                    failed++;
                    TridentLogger.error("Failed to undo a step of the change of addon " + this.addonId, e);
                }
            }

            if (failed > 0) {
                AddonRegistries.markRestartRequired(this.addonId, AddonRegistries.UNDO_FAILED);
                log.add("Could not undo {} of the failed change, addon {} needs a restart!", TridentMessage.count(failed, "step", "steps"), this.addonId);
            }
        }
    }

    /**
     * Refuses a change before anything changes.
     */
    private static final class Refused extends RuntimeException {

        private final transient TridentMessage reason;

        /**
         * Creates the exception.
         *
         * @param template the template of the reason
         * @param values the values of the template
         */
        private Refused(String template, Object... values) {
            this(TridentMessage.of(template, values));
        }

        /**
         * Creates the exception with a message.
         *
         * @param reason the reason
         */
        private Refused(TridentMessage reason) {
            super(reason.plain(), null, false, false);
            this.reason = reason;
        }

        /**
         * @return the reason, with its data marked
         */
        TridentMessage reason() {
            return this.reason;
        }
    }
}
