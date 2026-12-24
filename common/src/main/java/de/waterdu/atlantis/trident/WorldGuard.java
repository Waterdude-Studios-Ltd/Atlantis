package de.waterdu.atlantis.trident;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/**
 * Refuses to open a world while content of an installed addon can be missing, if
 * {@link Settings#isTridentRequireAllAddons()} is on. Without the content, the game drops its levels, blocks and items
 * from the world. It checks two times: {@link #beforeWorld()} before the game opens the folder of the world, and
 * {@link #afterRegistries()} after the registries of the world loaded, before the game writes anything of it. The
 * checks are in {@code MixinServerMain} on a dedicated server, and in the client mixins of the world screens.
 * <p>
 * {@link #problems()} holds the one rule for which addons count:
 * <ul>
 *     <li>An addon that the discovery skipped, for any reason, and an addon that failed at the start: its setup or one
 *     of its entrypoints threw, one of its annotated classes did not load, or an addon that it depends on failed. The
 *     content that it did not register is not known, so it counts. A file that lost against another file with the same
 *     ID does not count, because the other file gives the content.</li>
 *     <li>An addon whose listener of registry injection threw while the registries of this world loaded.</li>
 *     <li>An addon that a load at runtime added and whose setup failed, for the same reason.</li>
 *     <li>Such an addon no longer counts for the next world if a later change set it up and it has no registry content,
 *     because then nothing is missing. With registry content it counts until the game restarts, because only a start
 *     registers all content.</li>
 *     <li>An addon that was set up and then failed in a reinitialize or a reload counts for the next world only if
 *     registry content needs it. The content stays registered, but the teardown can have cleared the state that it
 *     needs. Without such content, nothing is missing.</li>
 *     <li>An addon that the owner turned off does not count: a file that is not in an addon folder, also one that the
 *     owner deleted after the start skipped it, the mods folder with {@value Trident#MODS_PROPERTY} set to
 *     {@code false}, or an unload.</li>
 * </ul>
 * The owner decides with the setting. If {@code atlantis.aon} cannot be read, the setting is off, as by default: the
 * world opens, and one error says that the check did not run and why. The system property needs no file.
 * <p>
 * The running world is never closed, because the check runs only when a world opens. The class loads no Minecraft class
 * when it records a problem, because the discovery can run before the game loads.
 */
public final class WorldGuard {

    /**
     * The key of the setting in {@code atlantis.aon}.
     */
    public static final String SETTING = "trident_require_all_addons";

    /**
     * The system property that overrides the setting.
     */
    public static final String PROPERTY = "atlantis.trident.requireAllAddons";

    private static final long SETTINGS_TIMEOUT_MILLIS = 10_000L;
    private static final List<AddonProblem> RECORDED = new CopyOnWriteArrayList<>();
    private static final Map<String, List<AddonProblem>> REGISTRY_PROBLEMS = new ConcurrentHashMap<>();
    private static volatile long settingsTimeoutMillis = SETTINGS_TIMEOUT_MILLIS;
    private static volatile boolean reported;

    /**
     * Prevents instantiation.
     */
    private WorldGuard() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Removes the recorded problems.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        RECORDED.clear();
        REGISTRY_PROBLEMS.clear();
        reported = false;
        settingsTimeoutMillis = SETTINGS_TIMEOUT_MILLIS;
    }

    /**
     * Sets how long a check waits for the read of the settings, until {@link #resetForTesting()}.
     *
     * @param millis the time in milliseconds
     */
    @VisibleForTesting
    static void setSettingsTimeoutForTesting(long millis) {
        settingsTimeoutMillis = millis;
    }

    /**
     * Records that content of an addon can be missing. The first problem of an addon stays, because the later ones
     * follow from it.
     *
     * @param problem the problem
     */
    @ApiStatus.Internal
    public static synchronized void record(AddonProblem problem) {
        var id = problem.id();
        if (id == null || RECORDED.stream().noneMatch(recorded -> id.equals(recorded.id()))) {
            RECORDED.add(problem);
        }
    }

    /**
     * Records a problem in place of the earlier ones of the same addon, because it is their cause: a setup that failed
     * can also make the entrypoints of the addon fail.
     *
     * @param problem the problem of an addon whose ID is known
     */
    @ApiStatus.Internal
    public static synchronized void replace(AddonProblem problem) {
        RECORDED.removeIf(recorded -> Objects.equals(recorded.id(), problem.id()));
        RECORDED.add(problem);
    }

    /**
     * Records that a class of an addon failed at the start. Does nothing if no addon owns the class.
     *
     * @param className the binary name of the class
     * @param error the failure
     */
    public static void recordFailedClass(String className, Throwable error) {
        var owner = AddonOwnership.ownerOf(className);
        if (owner != null) {
            WorldGuard.record(AddonProblem.of(owner, TridentMessage.of("its class {} failed: {}", className, WorldGuard.data(error))));
        }
    }

    /**
     * Forgets the problems of an addon, because another file with its ID loaded or the owner unloaded it.
     *
     * @param id the ID of the addon
     */
    @ApiStatus.Internal
    public static synchronized void forget(String id) {
        RECORDED.removeIf(problem -> id.equals(problem.id()));
    }

    /**
     * Forgets the problems of an addon that a runtime change set up, and those of the file that it loaded from, unless
     * it has registry content.
     *
     * @param id the ID of the addon
     */
    @ApiStatus.Internal
    public static void recovered(String id) {
        if (AddonReloader.hasContent(id)) {
            return;
        }

        WorldGuard.forget(id);
        var container = Trident.container(id);
        if (container != null) {
            var paths = container.paths().stream().map(WorldGuard::normalize).toList();
            RECORDED.removeIf(problem -> problem.file() != null && paths.contains(WorldGuard.normalize(problem.file())));
        }
    }

    /**
     * Gets the form of a path that is the same for each way to name the file.
     *
     * @param path the path
     * @return the absolute path without redundant parts
     */
    private static Path normalize(Path path) {
        return path.toAbsolutePath().normalize();
    }

    /**
     * Finds the addons whose content can be missing in a world that opens now, by the rule of this class. It does not
     * read the setting. An addon whose file the owner deleted since the start is left out.
     *
     * @return the problems, at most one for each addon ID
     */
    public static List<AddonProblem> problems() {
        var problems = new ArrayList<>(RECORDED);
        problems.removeIf(AddonProblem::isGone);

        for (var addon : Trident.addons()) {
            var id = addon.id();
            var recorded = problems.stream().anyMatch(problem -> id.equals(problem.id()));
            if (!recorded && AddonReloader.state(id) == AddonReloader.State.FAILED && AddonReloader.isNeededByContent(id)) {
                problems.add(AddonProblem.of(id, TridentMessage.text("it failed to set up again while the game ran, and registered levels or other entries need it")));
            }
        }

        return List.copyOf(problems);
    }

    /**
     * Replaces the failures of the last load of a registry. Each load of a world loads its registries again, so an old
     * failure says nothing about the next world.
     *
     * @param registry the name of the registry, such as {@code minecraft:dimension}
     * @param failures what a listener of each addon threw, by addon ID
     */
    public static void recordRegistryLoad(String registry, Map<String, Throwable> failures) {
        if (failures.isEmpty()) {
            REGISTRY_PROBLEMS.remove(registry);
            return;
        }

        var problems = new ArrayList<AddonProblem>();
        new TreeMap<>(failures).forEach((id, error) -> problems.add(AddonProblem.of(id, TridentMessage.of("its listener for the registry {} failed: {}", registry, WorldGuard.data(error)))));
        REGISTRY_PROBLEMS.put(registry, List.copyOf(problems));
    }

    /**
     * Checks if a world must not open, before the game opens its folder. The registries of the world load later, so
     * this check leaves their failures out; {@link #afterRegistries()} is the check for them.
     *
     * @return why the world must not open, or {@code null} if it can
     */
    public static @Nullable Refusal beforeWorld() {
        reported = false;
        return WorldGuard.check(WorldGuard.problems());
    }

    /**
     * Checks if a new world must not open whose registries loaded before the player creates it, as on the Create World
     * screen. In place of {@link #beforeWorld()}, it starts the checks of that world, and it counts the same addons as
     * {@link #afterRegistries()}.
     *
     * @return why the world must not open, or {@code null} if it can
     */
    public static @Nullable Refusal beforeNewWorld() {
        reported = false;
        return WorldGuard.afterRegistries();
    }

    /**
     * Checks if a world must not open, after its registries loaded and before the game writes anything of it. It also
     * counts each addon whose listener of registry injection threw in the load. It is the only check for a mod that
     * opens a world in its own way.
     *
     * @return why the world must not open, or {@code null} if it can
     */
    public static @Nullable Refusal afterRegistries() {
        var problems = new ArrayList<>(WorldGuard.problems());
        for (var failed : new TreeMap<>(REGISTRY_PROBLEMS).values()) {
            for (var problem : failed) {
                if (problems.stream().noneMatch(other -> Objects.equals(other.id(), problem.id()))) {
                    problems.add(problem);
                }
            }
        }

        return WorldGuard.check(problems);
    }

    /**
     * Decides with the setting. Without a problem, it reads no setting.
     *
     * @param problems the addons whose content can be missing
     * @return why the world must not open, or {@code null} if it can
     */
    private static @Nullable Refusal check(List<AddonProblem> problems) {
        if (problems.isEmpty()) {
            return null;
        }

        if (WorldGuard.isSetByProperty()) {
            return Settings.get().isTridentRequireAllAddons() ? new Refusal(problems) : null;
        }

        var config = AtlantisConfig.find(Atlantis.ID, Settings.class);
        if (config == null) {
            WorldGuard.reportUnread(problems, "the settings of Atlantis are not registered");
            return null;
        }

        try {
            config.lastRead().get(settingsTimeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            WorldGuard.reportUnread(problems, "it was not read in " + TimeUnit.MILLISECONDS.toSeconds(settingsTimeoutMillis) + " seconds");
            return null;
        } catch (ExecutionException e) {
            WorldGuard.reportUnread(problems, String.valueOf(e.getCause()));
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            WorldGuard.reportUnread(problems, "the thread was interrupted");
            return null;
        }

        var failures = config.readFailures();
        if (failures.isEmpty()) {
            return Settings.get().isTridentRequireAllAddons() ? new Refusal(problems) : null;
        }

        WorldGuard.reportUnread(problems, failures.values().iterator().next());
        return null;
    }

    /**
     * Logs that the world opens although addons are not complete, because the setting is not known. It logs once for
     * each world.
     *
     * @param problems the addons whose content can be missing
     * @param reason why the setting is not known
     */
    private static void reportUnread(List<AddonProblem> problems, String reason) {
        if (reported) {
            return;
        }

        reported = true;
        TridentLogger.error("The check for incomplete addons did not run, so the world opens, because atlantis.aon could not be read: {}. These addons are not complete: {}. The system property '{}' works without the file.",
                TridentMessage.text(reason).withoutEndMark(), problems.stream().map(AddonProblem::name).collect(Collectors.joining(", ")), PROPERTY);
    }

    /**
     * Checks if a dedicated server must not start, and logs why. {@code MixinServerMain} calls it before the game opens
     * the folder of the world, and again after the registries of the world loaded.
     *
     * @param registriesLoaded {@code true} for the second check
     * @return {@code true} if the server must not start
     */
    public static boolean refusesServerStart(boolean registriesLoaded) {
        var refusal = registriesLoaded ? WorldGuard.afterRegistries() : WorldGuard.beforeWorld();
        if (refusal == null) {
            return false;
        }

        TridentLogger.error(WorldGuard.serverMessage(refusal));
        return true;
    }

    /**
     * Writes the error of a dedicated server that does not start.
     *
     * @param refusal why the server does not start
     * @return the error, with one line for each addon
     */
    @VisibleForTesting
    static String serverMessage(Refusal refusal) {
        var message = new StringBuilder("The server does not start, because these addons are not complete and the world can lose their levels, blocks and items:");
        refusal.problems().forEach(problem -> message.append("\n - ").append(problem.describe()));
        message.append("\nNothing of the world was written. Fix these addons, then start the server again. To start without them, ");
        message.append(WorldGuard.isSetByProperty()
                ? "remove the system property '" + PROPERTY + "'."
                : "set '" + SETTING + "' to false in config/atlantis/atlantis.aon.");

        return message.toString();
    }

    /**
     * Checks if the system property decides, so that a change of the file has no effect.
     *
     * @return {@code true} if {@value #PROPERTY} has a value
     */
    public static boolean isSetByProperty() {
        var value = System.getProperty(PROPERTY);
        return value != null && !value.isBlank();
    }

    /**
     * Gives the text of a failure as data, without its end mark. An addon can make an exception whose text cannot be
     * made; its class name stands for it, so that the start goes on.
     *
     * @param error the failure
     * @return the text
     */
    @ApiStatus.Internal
    public static TridentMessage data(Throwable error) {
        String text;
        try {
            text = error.toString();
        } catch (RuntimeException e) {
            text = error.getClass().getName();
        }

        return TridentMessage.of("{}", text).withoutEndMark();
    }

    /**
     * Tells why a world must not open.
     *
     * @param problems the addons whose content can be missing, at least one
     */
    public record Refusal(List<AddonProblem> problems) {

        /**
         * Creates the refusal with an immutable copy of the problems.
         *
         * @param problems the addons whose content can be missing
         */
        public Refusal {
            problems = List.copyOf(problems);
        }
    }
}
