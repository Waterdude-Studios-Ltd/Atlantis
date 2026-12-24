package de.waterdu.atlantis.trident;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisConfigFinder;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.ConfigTestSupport;
import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.Flatfile;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.InteractionResult;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link WorldGuard}: which addons stop a world from opening, for the first world after the start and for the
 * next one, and that only the setting turns the refusal on.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class WorldGuardTest {

    private static final String HOTSWAP = "atlantis.trident.hotswap.enabled";
    private static final String METADATA = "{\"id\": \"%s\", \"version\": \"1.0.0\", \"reloadable\": true%s}";

    /**
     * Turns hotswap on, which a load and an unload need, and clears the calls of the test addons.
     */
    @BeforeEach
    void prepare() {
        System.setProperty(HOTSWAP, "true");
        AddonFailureTest.CALLS.clear();
    }

    /**
     * Clears the system properties of the tests.
     */
    @AfterEach
    void clearProperties() {
        System.clearProperty(HOTSWAP);
        System.clearProperty(AddonFailureTest.FAIL);
        System.clearProperty(WorldGuard.PROPERTY);
    }

    /**
     * Checks that addons that load do not count, and that a file that lost against another file with the same ID does
     * not count either: neither one of a later folder, nor one that needs another version of Atlantis.
     *
     * @param loader the test loader
     */
    @Test
    void addonsThatLoadDoNotCount(TestModLoader loader) throws Exception {
        AddonFailureTest.addon(loader, "a", "");
        TridentTest.jar(loader.modsDirectory(), "a-old.jar", METADATA.formatted("a", ""), Map.of());
        TridentTest.jar(loader, "a-next.jar", METADATA.formatted("a", ", \"atlantis\": \">=999.0.0\""), Map.of());
        System.setProperty(WorldGuard.PROPERTY, "true");

        TridentTest.bootstrap(loader);

        assertThat(Trident.isLoaded("a")).isTrue();
        assertThat(WorldGuard.problems()).isEmpty();
        assertThat(WorldGuard.refusesServerStart(false)).isFalse();
    }

    /**
     * Checks that every addon that the discovery skips counts, with its reason.
     *
     * @param loader the test loader
     */
    @Test
    void skippedAddonsCount(TestModLoader loader) throws Exception {
        loader.dedicatedServer(true);
        TridentTest.jar(loader, "plain.jar", null, Map.of());
        TridentTest.jar(loader, "json.jar", "{", Map.of());
        TridentTest.jar(loader, "version.jar", METADATA.formatted("version", ", \"atlantis\": \">=999.0.0\""), Map.of());
        TridentTest.jar(loader, "twice1.jar", METADATA.formatted("twice", ""), Map.of());
        TridentTest.jar(loader, "twice2.jar", METADATA.formatted("twice", ""), Map.of());
        TridentTest.jar(loader, "clash.jar", METADATA.formatted("atlantis", ""), Map.of());
        TridentTest.jar(loader, "missing.jar", METADATA.formatted("missing", ", \"depends\": {\"nothing\": \"*\"}"), Map.of());
        TridentTest.jar(loader, "needs.jar", METADATA.formatted("needs", ", \"depends\": {\"missing\": \"*\"}"), Map.of());
        TridentTest.jar(loader, "ring1.jar", METADATA.formatted("ring1", ", \"depends\": {\"ring2\": \"*\"}"), Map.of());
        TridentTest.jar(loader, "ring2.jar", METADATA.formatted("ring2", ", \"depends\": {\"ring1\": \"*\"}"), Map.of());
        TridentTest.jar(loader, "client.jar", METADATA.formatted("client", ""), TridentTest.compile(Map.of("c.Main", "package c; class Main { Object client = de.waterdu.atlantis.client.ClientMods.client(); }")));
        AddonFailureTest.addon(loader, "fine", "");

        TridentTest.bootstrap(loader);

        var reasons = WorldGuardTest.reasons();
        assertThat(reasons).containsOnlyKeys("trident/plain.jar", "trident/json.jar", "version", "twice", "atlantis", "missing", "needs", "ring1", "ring2", "client");
        assertThat(reasons.get("trident/plain.jar")).isEqualTo("it has no addon.json");
        assertThat(reasons.get("trident/json.jar")).startsWith("it could not be read: ");
        assertThat(reasons.get("version")).isEqualTo("it requires Atlantis >=999.0.0 but " + Atlantis.VERSION + " is installed");
        assertThat(reasons.get("twice")).isEqualTo("more than one file declares that ID: trident/twice1.jar, trident/twice2.jar");
        assertThat(reasons.get("atlantis")).isEqualTo("a mod with that ID is already loaded");
        assertThat(reasons.get("missing")).isEqualTo("it depends on nothing * which is not installed");
        assertThat(reasons.get("needs")).isEqualTo("it depends on missing * which is not installed");
        assertThat(reasons.get("ring1")).isEqualTo("it is part of or depends on a dependency cycle");
        assertThat(reasons.get("client")).contains("c.Main");
    }

    /**
     * Checks that an addon that the host cannot add to the class path counts, with its dependent.
     *
     * @param loader the test loader
     */
    @Test
    void addonsThatCannotBeExtractedCount(TestModLoader loader) throws Exception {
        AddonFailureTest.addon(loader, "a", "");
        AddonFailureTest.addon(loader, "b", "\"a\": \"*\"");
        loader.onUpdateClassSource(container -> {
            throw new IllegalStateException("cannot be extracted");
        });

        TridentTest.bootstrap(loader);

        assertThat(WorldGuardTest.reasons()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "a", "it could not be added to the class path: java.lang.IllegalStateException: cannot be extracted",
                "b", "it depends on a, which could not be added to the class path"
        ));
    }

    /**
     * Checks that a failed early discovery counts, because it turns every addon off.
     *
     * @param loader the test loader
     */
    @Test
    void aFailedDiscoveryCounts(TestModLoader loader) {
        Bootstrapper.discoveryFailed(loader, new IllegalStateException("early discovery failed"));

        TridentTest.bootstrap(loader);

        assertThat(WorldGuardTest.reasons()).containsOnlyKeys("every addon");
    }

    /**
     * Checks that an addon whose setup fails at the start counts with its dependent, that only the setting makes the
     * server refuse, that the error names both and the way to turn the check off, and that nothing counts for the next
     * world after a reinitialize that sets both up.
     *
     * @param loader the test loader
     */
    @Test
    void aFailedSetupCountsUntilItIsFixed(TestModLoader loader) throws Exception {
        AddonFailureTest.addon(loader, "a", "");
        AddonFailureTest.addon(loader, "b", "\"a\": \"*\"");
        System.setProperty(AddonFailureTest.FAIL, "a");
        TridentTest.bootstrap(loader);

        assertThat(WorldGuardTest.reasons()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "a", "its setup failed: java.lang.IllegalStateException: The setup is broken",
                "b", "it depends on a, whose setup failed"
        ));
        assertThat(WorldGuard.refusesServerStart(false)).isFalse();

        System.setProperty(WorldGuard.PROPERTY, "true");
        try (var log = LogCapture.atlantis()) {
            assertThat(WorldGuard.refusesServerStart(false)).isTrue();
            assertThat(log.events(Level.ERROR)).singleElement().satisfies(event -> assertThat(event.getMessage().getFormattedMessage())
                    .contains("\n - a: its setup failed", "\n - b: it depends on a", "Nothing of the world was written", "remove the system property 'atlantis.trident.requireAllAddons'"));
        }

        System.clearProperty(AddonFailureTest.FAIL);
        AddonFailureTest.succeeds(AddonReloader.reinit("a", false));

        assertThat(WorldGuard.problems()).isEmpty();
        assertThat(WorldGuard.beforeWorld()).isNull();
    }

    /**
     * Checks that an addon whose entrypoint throws at the start counts, although it stays on, until a reinitialize.
     *
     * @param loader the test loader
     */
    @Test
    void aFailedEntrypointCounts(TestModLoader loader) throws Exception {
        var entry = """
                package a;

                @de.waterdu.atlantis.util.bootstrap.Bootstrapped
                public class Entry {
                    @de.waterdu.atlantis.util.bootstrap.Entrypoint
                    static void entry() {
                        if ("entry".equals(System.getProperty("atlantis.test.fail"))) {
                            throw new IllegalStateException("The entrypoint is broken.");
                        }
                    }
                }
                """;
        TridentTest.jar(loader, "a.jar", METADATA.formatted("a", ""), TridentTest.compile(Map.of("a.Entry", entry)));
        System.setProperty(AddonFailureTest.FAIL, "entry");

        TridentTest.bootstrap(loader);

        assertThat(AddonReloader.state("a")).isEqualTo(AddonReloader.State.LOADED);
        assertThat(WorldGuardTest.reasons()).containsExactlyEntriesOf(Map.of("a", "its class a.Entry failed: java.lang.IllegalStateException: The entrypoint is broken"));

        System.clearProperty(AddonFailureTest.FAIL);
        AddonFailureTest.succeeds(AddonReloader.reinit("a", false));

        assertThat(WorldGuard.problems()).isEmpty();
    }

    /**
     * Checks that the reason is the failed setup if an entrypoint fails too, because the setup did not finish.
     *
     * @param loader the test loader
     */
    @Test
    void theFailedSetupIsTheReason(TestModLoader loader) throws Exception {
        var main = """
                package a;

                @de.waterdu.atlantis.trident.Addon
                @de.waterdu.atlantis.util.bootstrap.Bootstrapped
                public class Main {
                    @de.waterdu.atlantis.trident.Addon.Setup
                    static void setup() {
                        throw new IllegalStateException("setup");
                    }

                    @de.waterdu.atlantis.util.bootstrap.Entrypoint
                    static void entry() {
                        throw new IllegalStateException("entry");
                    }
                }
                """;
        TridentTest.jar(loader, "a.jar", METADATA.formatted("a", ""), TridentTest.compile(Map.of("a.Main", main)));

        TridentTest.bootstrap(loader);

        assertThat(WorldGuardTest.reasons()).containsExactlyEntriesOf(Map.of("a", "its setup failed: java.lang.IllegalStateException: setup"));
    }

    /**
     * Checks that an addon with a level that failed at the start still counts after a reinitialize that succeeds,
     * because only a start registers all content.
     *
     * @param loader the test loader
     */
    @Test
    void aFailedStartWithContentCountsUntilARestart(TestModLoader loader) throws Exception {
        AddonFailureTest.levelAddon(loader, "a", "");
        System.setProperty(AddonFailureTest.FAIL, "a");
        TridentTest.bootstrap(loader);
        System.clearProperty(AddonFailureTest.FAIL);

        AddonFailureTest.succeeds(AddonReloader.reinit("a", false));

        assertThat(WorldGuardTest.reasons()).containsOnlyKeys("a");
    }

    /**
     * Checks that an addon that fails in a reinitialize counts for the next world only if a level needs it.
     *
     * @param loader the test loader
     */
    @Test
    void aFailedReinitCountsOnlyWithContent(TestModLoader loader) throws Exception {
        AddonFailureTest.addon(loader, "plain", "");
        AddonFailureTest.levelAddon(loader, "level", "");
        TridentTest.bootstrap(loader);
        assertThat(WorldGuard.problems()).isEmpty();

        System.setProperty(AddonFailureTest.FAIL, "plain");
        assertThat(AddonReloader.reinit("plain", false).get(30, TimeUnit.SECONDS).success()).isFalse();
        assertThat(WorldGuard.problems()).isEmpty();

        System.setProperty(AddonFailureTest.FAIL, "level");
        assertThat(AddonReloader.reinit("level", false).get(30, TimeUnit.SECONDS).success()).isFalse();
        assertThat(WorldGuardTest.reasons()).containsOnlyKeys("level");

        System.clearProperty(AddonFailureTest.FAIL);
        AddonFailureTest.succeeds(AddonReloader.reinit("level", false));
        assertThat(WorldGuard.problems()).isEmpty();
    }

    /**
     * Checks that an addon whose setup fails when it is loaded at runtime counts for the next world, and that an unload
     * by the owner ends that.
     *
     * @param loader the test loader
     */
    @Test
    void aFailedLoadCountsUntilAnUnload(TestModLoader loader) throws Exception {
        TridentTest.bootstrap(loader);
        var jar = AddonFailureTest.addon(loader, "a", "");
        System.setProperty(AddonFailureTest.FAIL, "a");

        assertThat(AddonReloader.load(jar).get(30, TimeUnit.SECONDS).success()).isFalse();
        assertThat(WorldGuardTest.reasons()).containsOnlyKeys("a");

        AddonFailureTest.succeeds(AddonReloader.unload("a"));
        assertThat(WorldGuard.problems()).isEmpty();
    }

    /**
     * Checks that a file that could not be read no longer counts after a load of the repaired file, or after the owner
     * deletes it, and that a skipped addon whose ID is known counts until no file has its ID.
     *
     * @param loader the test loader
     */
    @Test
    void aRepairedOrDeletedFileNoLongerCounts(TestModLoader loader) throws Exception {
        var deleted = TridentTest.jar(loader, "deleted.jar", null, Map.of());
        TridentTest.jar(loader, "repaired.jar", "{", Map.of());
        var old = TridentTest.jar(loader, "old-1.jar", METADATA.formatted("old", ", \"atlantis\": \">=999.0.0\""), Map.of());
        TridentTest.bootstrap(loader);
        assertThat(WorldGuardTest.reasons()).containsOnlyKeys("trident/deleted.jar", "trident/repaired.jar", "old");

        Files.delete(deleted);
        var repaired = TridentTest.jar(loader, "repaired.jar", METADATA.formatted("repaired", ""), Map.of());
        AddonFailureTest.succeeds(AddonReloader.load(repaired));
        assertThat(WorldGuardTest.reasons()).containsOnlyKeys("old");

        var next = TridentTest.jar(loader, "old-2.jar", METADATA.formatted("old", ""), Map.of());
        Files.delete(old);
        assertThat(WorldGuardTest.reasons()).containsOnlyKeys("old");

        Files.delete(next);
        assertThat(WorldGuard.problems()).isEmpty();
    }

    /**
     * Checks that two files with the same ID count as long as one of them is there, because the start loaded neither.
     *
     * @param loader the test loader
     */
    @Test
    void twoFilesWithOneIdCountUntilBothAreGone(TestModLoader loader) throws Exception {
        var first = TridentTest.jar(loader, "first1.jar", METADATA.formatted("first", ""), Map.of());
        var second = TridentTest.jar(loader, "first2.jar", METADATA.formatted("first", ""), Map.of());
        var third = TridentTest.jar(loader, "last1.jar", METADATA.formatted("last", ""), Map.of());
        var fourth = TridentTest.jar(loader, "last2.jar", METADATA.formatted("last", ""), Map.of());
        TridentTest.bootstrap(loader);
        assertThat(WorldGuardTest.reasons()).containsOnlyKeys("first", "last");

        Files.delete(first);
        Files.delete(fourth);
        assertThat(WorldGuardTest.reasons()).containsOnlyKeys("first", "last");

        Files.delete(second);
        assertThat(WorldGuardTest.reasons()).containsOnlyKeys("last");

        Files.delete(third);
        assertThat(WorldGuard.problems()).isEmpty();
    }

    /**
     * Checks that a skipped addon still counts if the owner replaces its file with two files that have its ID.
     *
     * @param loader the test loader
     */
    @Test
    void aSkippedFileReplacedByTwoStillCounts(TestModLoader loader) throws Exception {
        var skipped = TridentTest.jar(loader, "a.jar", METADATA.formatted("a", ", \"atlantis\": \">=999.0.0\""), Map.of());
        TridentTest.bootstrap(loader);

        Files.delete(skipped);
        TridentTest.jar(loader, "a1.jar", METADATA.formatted("a", ""), Map.of());
        TridentTest.jar(loader, "a2.jar", METADATA.formatted("a", ""), Map.of());

        assertThat(WorldGuardTest.reasons()).containsOnlyKeys("a");
    }

    /**
     * Checks that an addon whose listener of registry injection throws counts after the load of the registries, but not
     * before the next world opens, and that the next load of the registry decides again.
     *
     * @param loader the test loader
     */
    @Test
    void aFailedRegistryListenerCountsForItsLoad(TestModLoader loader) {
        System.setProperty(WorldGuard.PROPERTY, "true");
        var fails = new AtomicBoolean(true);
        AddonOwnership.runAs("a", () -> ListenerEvent.of(UEvent.REGISTRY_INJECT).listen(payload -> {
            if (fails.get()) {
                throw new IllegalStateException("no level");
            }

            return InteractionResult.PASS;
        }));

        WorldGuardTest.loadLevelStems();

        assertThat(WorldGuard.beforeWorld()).isNull();
        assertThat(WorldGuard.afterRegistries()).isNotNull().satisfies(refusal -> assertThat(refusal.problems()).singleElement()
                .extracting(AddonProblem::describe).isEqualTo("a: its listener for the registry minecraft:dimension failed: java.lang.IllegalStateException: no level"));

        fails.set(false);
        WorldGuardTest.loadLevelStems();

        assertThat(WorldGuard.afterRegistries()).isNull();
    }

    /**
     * Checks that the setting in {@code atlantis.aon} turns the refusal on, that the error names the key as the file
     * has it, and that the system property overrides the file.
     *
     * @param loader the test loader
     */
    @Test
    void theFileTurnsTheRefusalOn(TestModLoader loader) throws Exception {
        WorldGuardTest.start(loader, "{\n" + WorldGuard.SETTING + ": true\n}\n");

        var refusal = WorldGuard.beforeWorld();

        assertThat(refusal).isNotNull();
        assertThat(refusal.problems()).extracting(AddonProblem::name).containsExactly("trident/plain.jar");
        assertThat(WorldGuard.serverMessage(refusal)).endsWith("set 'trident_require_all_addons' to false in config/atlantis/atlantis.aon.");

        System.setProperty(WorldGuard.PROPERTY, "false");
        assertThat(WorldGuard.beforeWorld()).isNull();
    }

    /**
     * Checks that a read of another config of Atlantis that never ends holds no world back, with the setting off and
     * on.
     *
     * @param loader the test loader
     */
    @Test
    @Timeout(20)
    void onlyTheReadOfTheSettingsCounts(TestModLoader loader) throws Exception {
        loader.annotated(FileBackedObject.class, NeverRead.class);
        WorldGuardTest.start(loader, "{\n" + WorldGuard.SETTING + ": true\n}\n");
        var started = System.nanoTime();

        try (var log = LogCapture.atlantis()) {
            assertThat(WorldGuard.beforeWorld()).isNotNull();
            Settings.get().setTridentRequireAllAddons(false);
            assertThat(WorldGuard.beforeWorld()).isNull();
            assertThat(WorldGuardTest.unread(log)).isEmpty();
        }

        assertThat(AtlantisConfig.reads(Atlantis.ID)).isNotDone();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(8));
    }

    /**
     * Checks that a settings file that is not read in time opens the world with one error for each world, and that the
     * system property decides without the file.
     *
     * @param loader the test loader
     */
    @Test
    @Timeout(20)
    void aReadThatDoesNotEndOpensTheWorld(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "plain.jar", null, Map.of());
        TridentTest.bootstrap(loader);
        ConfigTestSupport.registerFor(Atlantis.ID, Settings.class, "atlantis.aon", new NeverStorage()).read(true);
        WorldGuard.setSettingsTimeoutForTesting(50L);

        try (var log = LogCapture.atlantis()) {
            assertThat(WorldGuard.beforeWorld()).isNull();
            assertThat(WorldGuard.afterRegistries()).isNull();
            assertThat(WorldGuardTest.unread(log)).singleElement().asString().contains("was not read in", "trident/plain.jar");
            assertThat(WorldGuard.beforeWorld()).isNull();
            assertThat(WorldGuardTest.unread(log)).hasSize(2);
            assertThat(WorldGuard.beforeNewWorld()).isNull();
            assertThat(WorldGuard.afterRegistries()).isNull();
            assertThat(WorldGuardTest.unread(log)).hasSize(3);
        }

        WorldGuard.setSettingsTimeoutForTesting(TimeUnit.MINUTES.toMillis(5));
        System.setProperty(WorldGuard.PROPERTY, "true");
        assertThat(WorldGuard.beforeWorld()).isNotNull();
        System.setProperty(WorldGuard.PROPERTY, "false");
        assertThat(WorldGuard.beforeWorld()).isNull();
    }

    /**
     * Checks that the world opens with one error if the settings of Atlantis are not registered, because its start
     * failed.
     *
     * @param loader the test loader
     */
    @Test
    void settingsThatAreNotRegisteredOpenTheWorld(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "plain.jar", null, Map.of());
        TridentTest.bootstrap(loader);

        try (var log = LogCapture.atlantis()) {
            assertThat(WorldGuard.beforeWorld()).isNull();
            assertThat(WorldGuard.afterRegistries()).isNull();
            assertThat(WorldGuardTest.unread(log)).singleElement().asString().contains("are not registered", "trident/plain.jar");
        }
    }

    /**
     * Checks that a settings file with a mistake opens the world with one error, also if its text turns the setting on,
     * and that the error names the addon, the reason and the system property.
     *
     * @param loader the test loader
     */
    @Test
    void aBrokenFileOpensTheWorld(TestModLoader loader) throws Exception {
        WorldGuardTest.start(loader, "{\nthreads: [\n" + WorldGuard.SETTING + ": true\n}\n");
        var settings = AtlantisConfig.find(Atlantis.ID, Settings.class);
        settings.lastRead().get(30, TimeUnit.SECONDS);

        try (var log = LogCapture.atlantis()) {
            assertThat(WorldGuard.refusesServerStart(false)).isFalse();
            assertThat(WorldGuard.refusesServerStart(true)).isFalse();
            assertThat(WorldGuardTest.unread(log)).singleElement().asString().contains("did not run", settings.readFailures().get("atlantis.aon"), "trident/plain.jar", WorldGuard.PROPERTY);
        }
    }

    /**
     * Checks that a settings file whose bytes cannot be read opens the world with one error.
     *
     * @param loader the test loader
     */
    @Test
    void aFileWithoutReadableBytesOpensTheWorld(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "plain.jar", null, Map.of());
        Files.createDirectories(AtlantisConfig.dirOf(Atlantis.ID).toPath().resolve("atlantis.aon"));
        WorldGuardTest.register(loader);

        try (var log = LogCapture.atlantis()) {
            assertThat(WorldGuard.beforeWorld()).isNull();
            assertThat(WorldGuardTest.unread(log)).hasSize(1);
        }
    }

    /**
     * Adds an addon that counts, writes {@code atlantis.aon} and starts Atlantis as a game start does.
     *
     * @param loader the test loader
     * @param settings the text of the file
     */
    private static void start(TestModLoader loader, String settings) throws Exception {
        TridentTest.jar(loader, "plain.jar", null, Map.of());
        var file = AtlantisConfig.dirOf(Atlantis.ID).toPath().resolve("atlantis.aon");
        Files.createDirectories(file.getParent());
        Files.writeString(file, settings);
        WorldGuardTest.register(loader);
    }

    /**
     * Discovers the addons, registers the configs of Atlantis and starts to read them.
     *
     * @param loader the test loader
     */
    private static void register(TestModLoader loader) {
        loader.annotated(FileBackedObject.class, Settings.class);
        TridentTest.bootstrap(loader);
        AtlantisConfigFinder.find();
        AtlantisConfigFinder.init(false);
    }

    /**
     * Gets the errors that say that the check did not run.
     *
     * @param log the captured log
     * @return the messages
     */
    private static List<String> unread(LogCapture log) {
        return log.events(Level.ERROR).stream().map(event -> event.getMessage().getFormattedMessage()).filter(message -> message.contains("The check for incomplete addons did not run")).toList();
    }

    /**
     * Simulates one load of the level stem registry, as {@code MixinRegistryDataLoader} does it.
     */
    private static void loadLevelStems() {
        var payload = new RegistryInjectEventPayload(new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable()), null);
        ListenerEvent.of(UEvent.REGISTRY_INJECT).emit(payload);
        WorldGuard.recordRegistryLoad(payload.registryName(), payload.failures());
    }

    /**
     * Gets the reasons of the problems.
     *
     * @return the reason of each addon, by its name
     */
    private static Map<String, String> reasons() {
        return WorldGuard.problems().stream().collect(Collectors.toMap(AddonProblem::name, problem -> problem.reason().plain()));
    }

    /**
     * A storage whose full read never ends, such as one of a database that does not answer.
     */
    public static final class NeverStorage extends Flatfile {

        /**
         * @param config the config to read
         * @param skipNulls not used
         * @param <T> the configuration type
         * @return a future that never completes
         */
        @Override
        public <T extends Configuration> CompletableFuture<Boolean> read(Config<T> config, boolean skipNulls) {
            return new CompletableFuture<>();
        }
    }

    /**
     * A config of Atlantis whose read never ends.
     */
    @FileBackedObject(mod = Atlantis.ID, path = "never.json", storage = NeverStorage.class)
    public static final class NeverRead implements Configuration {}
}
