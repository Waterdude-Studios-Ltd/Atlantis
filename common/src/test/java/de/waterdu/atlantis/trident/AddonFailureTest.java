package de.waterdu.atlantis.trident;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.client.AtlantisClient;
import de.waterdu.atlantis.client.ClientDelegate;
import de.waterdu.atlantis.level.level.AtlantisLevelStems;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonMetadata;
import de.waterdu.atlantis.trident.addon.AddonSource;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.dimension.LevelStem;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that an addon that fails, at the start or in a runtime change, loses only itself and the addons that depend on
 * it, and that a failed change is undone. Also tests which files a change of a dev addon reads.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
public class AddonFailureTest {

    public static final List<String> CALLS = Collections.synchronizedList(new ArrayList<>());

    private static final String HOTSWAP = "atlantis.trident.hotswap.enabled";
    static final String FAIL = "atlantis.test.fail";

    private static final String MAIN = """
            package %1$s;

            import de.waterdu.atlantis.mod.Mods;
            import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
            import de.waterdu.atlantis.trident.Addon;
            import de.waterdu.atlantis.trident.AddonFailureTest;
            import net.minecraft.world.InteractionResult;

            @Addon
            public class Main {
                @Addon.Setup
                static void setup() {
                    AddonFailureTest.CALLS.add("%1$s.setup");
                    Mods.modLoader().event(UEvent.SERVER_TICK_POST).listen(payload -> InteractionResult.PASS);
                    if ("%1$s".equals(System.getProperty("atlantis.test.fail"))) {
                        throw new IllegalStateException("The setup is broken.");
                    }
                }

                @Addon.Teardown
                static void teardown() {
                    AddonFailureTest.CALLS.add("%1$s.teardown");
                }
            }
            """;

    private static final String ENTRY = """
            package %1$s;

            @de.waterdu.atlantis.util.bootstrap.Bootstrapped
            public class Entry {
                @de.waterdu.atlantis.util.bootstrap.Entrypoint
                static void entry() {
                    de.waterdu.atlantis.trident.AddonFailureTest.CALLS.add("%1$s.entry");
                }
            }
            """;

    private static final String CLIENT = """
            package a.client;

            public class Hud {
                @de.waterdu.atlantis.trident.Addon.Client
                static void client() {
                    de.waterdu.atlantis.trident.AddonFailureTest.CALLS.add("a.client");
                }
            }
            """;

    /**
     * Clears {@link #CALLS} and turns hotswap on.
     */
    @BeforeEach
    void prepare() {
        CALLS.clear();
        System.setProperty(HOTSWAP, "true");
    }

    /**
     * Clears the system properties of the tests.
     */
    @AfterEach
    void clearProperties() {
        System.clearProperty(HOTSWAP);
        System.clearProperty(FAIL);
        System.clearProperty(Trident.DEV_PROPERTY);
    }

    /**
     * Checks that discovery leaves out only the addon that the host cannot add to the class path and the addon that
     * depends on it, and removes what the host has of it.
     *
     * @param loader the test loader
     */
    @Test
    void anAddonThatCannotBeExtractedLosesOnlyItsDependents(TestModLoader loader) throws Exception {
        AddonFailureTest.addon(loader, "a", "");
        AddonFailureTest.addon(loader, "b", "");
        AddonFailureTest.addon(loader, "c", "\"b\": \"*\"");
        AddonFailureTest.addon(loader, "d", "\"c\": \"*\"");
        AddonFailureTest.addon(loader, "e", "\"a\": \"*\"");
        loader.onUpdateClassSource(container -> {
            if (container.id().equals("b")) {
                throw new IllegalStateException("cannot be extracted");
            }
        });

        TridentTest.bootstrap(loader);

        assertThat(Trident.addons()).extracting(AddonContainer::id).containsExactly("a", "e");
        assertThat(CALLS).containsExactly("a.setup", "e.setup", "a.entry", "e.entry");
        assertThat(loader.classSources()).containsExactlyInAnyOrder("a", "e");
    }

    /**
     * Checks that an addon whose setup throws at the start is torn down and marked as failed, with its dependent, after
     * every setup and entrypoint ran, that the error names the dependent and the command, and that a reinitialize sets
     * both up.
     *
     * @param loader the test loader
     */
    @Test
    void aSetupThatFailsAtTheStartTurnsItsDependentsOff(TestModLoader loader) throws Exception {
        AddonFailureTest.addon(loader, "a", "");
        AddonFailureTest.addon(loader, "b", "\"a\": \"*\"");
        AddonFailureTest.addon(loader, "c", "");
        System.setProperty(FAIL, "a");

        try (var log = LogCapture.atlantis()) {
            TridentTest.bootstrap(loader);

            assertThat(log.events(Level.ERROR)).extracting(event -> event.getMessage().getFormattedMessage())
                    .anyMatch(message -> message.contains("Addon a failed to set up and is off: java.lang.IllegalStateException: The setup is broken.")
                            && message.contains("off too: b.") && message.contains("/atlantis trident reinit a --force"));
        }

        assertThat(CALLS).containsExactly("a.setup", "b.setup", "c.setup", "a.entry", "b.entry", "c.entry", "b.teardown", "a.teardown");
        assertThat(AddonReloader.state("a")).isEqualTo(AddonReloader.State.FAILED);
        assertThat(AddonReloader.state("b")).isEqualTo(AddonReloader.State.FAILED);
        assertThat(AddonReloader.state("c")).isEqualTo(AddonReloader.State.LOADED);
        assertThat(ListenerEvent.countAllOwnedBy("a")).isZero();
        assertThat(ListenerEvent.countAllOwnedBy("b")).isZero();
        assertThat(Bootstrapper.countOwnedBy("b")).isZero();

        System.clearProperty(FAIL);
        CALLS.clear();
        AddonFailureTest.succeeds(AddonReloader.reinit("a", false));

        assertThat(CALLS).containsExactly("a.setup", "a.entry", "b.setup", "b.entry");
        assertThat(AddonReloader.state("b")).isEqualTo(AddonReloader.State.LOADED);
    }

    /**
     * Checks that the levels of a failed addon and of its dependent are registered at each load of the registries, also
     * after a reinitialize that fails and one that succeeds, and that a world with them stays stable without a record.
     * The levels come from the setup of the addon, from its entrypoint and from the setup of the dependent.
     *
     * @param loader the test loader
     */
    @Test
    void theLevelsOfAFailedAddonStayRegistered(TestModLoader loader) throws Exception {
        AddonFailureTest.levelAddon(loader, "a", "");
        AddonFailureTest.levelAddon(loader, "b", "\"a\": \"*\"");
        System.setProperty(FAIL, "a");
        TridentTest.bootstrap(loader);
        AtlantisLevelStems.openNewWorld();
        var all = List.of("a:setup", "a:entry", "b:setup", "b:entry");

        assertThat(AddonFailureTest.loadLevels()).containsExactlyInAnyOrderElementsOf(all);
        assertThat(AtlantisLevelStems.stability(AddonFailureTest.stem("b:setup"), Lifecycle.experimental())).isEqualTo(Lifecycle.stable());
        assertThat(CALLS).noneMatch(call -> call.endsWith(".teardown"));
        assertThat(AddonReloader.state("b")).isEqualTo(AddonReloader.State.FAILED);

        var failed = AddonReloader.reinit("a", false).get(30, TimeUnit.SECONDS);
        assertThat(failed.success()).isFalse();
        assertThat(AddonFailureTest.loadLevels()).containsExactlyInAnyOrderElementsOf(all);

        System.clearProperty(FAIL);
        AddonFailureTest.succeeds(AddonReloader.reinit("a", false));
        assertThat(AddonFailureTest.loadLevels()).containsExactlyInAnyOrderElementsOf(all);
        assertThat(ListenerEvent.of(UEvent.REGISTRY_INJECT).countOwnedBy("a")).isEqualTo(2);
    }

    /**
     * Checks that the level of an addon stays registered if a library at the end of a chain of three addons fails, at
     * the start and in a reinitialize. The libraries register no content, but the level needs their static state, which
     * their teardown clears, and their configs. Their teardown runs in the next reinitialize.
     *
     * @param loader the test loader
     */
    @Test
    void aLevelKeepsTheFailedLibrariesThatItNeeds(TestModLoader loader) throws Exception {
        AddonFailureTest.chain(loader);
        System.setProperty(FAIL, "lib");
        TridentTest.bootstrap(loader);
        AtlantisLevelStems.openNewWorld();

        assertThat(AddonFailureTest.loadLevels()).containsExactly("top:lib_mid");
        assertThat(AtlantisLevelStems.stability(AddonFailureTest.stem("top:lib_mid"), Lifecycle.experimental())).isEqualTo(Lifecycle.stable());
        assertThat(CALLS).containsExactly("lib.setup", "mid.setup", "top.setup");
        assertThat(Bootstrapper.countOwnedBy("lib")).isEqualTo(1);
        assertThat(List.of("lib", "mid", "top")).allSatisfy(id -> assertThat(AddonReloader.state(id)).isEqualTo(AddonReloader.State.FAILED));

        for (var i = 0; i < 2; i++) {
            CALLS.clear();
            var failed = AddonReloader.reinit("lib", false).get(30, TimeUnit.SECONDS);

            assertThat(failed.success()).isFalse();
            assertThat(CALLS).containsExactly("top.teardown", "mid.teardown", "lib.teardown", "lib.onTeardown", "lib.setup", "mid.setup", "top.setup");
            assertThat(AddonFailureTest.loadLevels()).containsExactly("top:lib_mid");
            assertThat(Bootstrapper.countOwnedBy("lib")).isEqualTo(1);
        }

        System.clearProperty(FAIL);
        AddonFailureTest.succeeds(AddonReloader.reinit("lib", false));

        assertThat(AddonFailureTest.loadLevels()).containsExactly("top:lib_mid");
        assertThat(ListenerEvent.of(UEvent.REGISTRY_INJECT).countOwnedBy("top")).isEqualTo(1);
    }

    /**
     * Checks that the content of an addon whose library fails comes from its newest setup, because the teardown ended the
     * objects that the listeners of the older setup are bound to.
     *
     * @param loader the test loader
     */
    @Test
    void theContentOfTheNewestSetupStays(TestModLoader loader) throws Exception {
        AddonFailureTest.addon(loader, "lib", "");
        TridentTest.jar(loader, "top.jar", "{\"id\": \"top\", \"version\": \"1.0.0\", \"reloadable\": true, \"depends\": {\"lib\": \"*\"}}", TridentTest.compile(Map.of("top.Main", """
                package top;

                import de.waterdu.atlantis.trident.Addon;

                @Addon
                public class Main {
                    static int setups;
                    static Manager manager;

                    @Addon.Setup
                    static void setup() {
                        manager = new Manager(++setups);
                        de.waterdu.atlantis.trident.AddonFailureTest.addLevel(manager::level);
                    }

                    @Addon.Teardown
                    static void teardown() {
                        manager.ended = true;
                    }

                    static final class Manager {
                        final int number;
                        boolean ended;

                        Manager(int number) {
                            this.number = number;
                        }

                        String level() {
                            return this.ended ? "top:ended" : "top:setup_" + this.number;
                        }
                    }
                }
                """)));
        TridentTest.bootstrap(loader);
        assertThat(AddonFailureTest.loadLevels()).containsExactly("top:setup_1");
        System.setProperty(FAIL, "lib");

        var failed = AddonReloader.reinit("lib", false).get(30, TimeUnit.SECONDS);

        assertThat(failed.success()).isFalse();
        assertThat(AddonReloader.state("top")).isEqualTo(AddonReloader.State.FAILED);
        assertThat(AddonFailureTest.loadLevels()).containsExactly("top:setup_2");
    }

    /**
     * Checks which restart reasons count as registry content.
     */
    @Test
    void aFailedUndoIsNoContent() {
        AddonRegistries.markRestartRequired("undone", AddonRegistries.UNDO_FAILED);
        AddonRegistries.markRestartRequired("undone", AddonRegistries.CLIENT_PART);
        AddonRegistries.markRestartRequired("generator", "registered the chunk generator a:b");

        assertThat(AddonRegistries.hasContent("undone")).isFalse();
        assertThat(AddonRegistries.hasContent("generator")).isTrue();
        assertThat(AddonRegistries.restartRequiredReason("undone")).contains(AddonRegistries.UNDO_FAILED);
    }

    /**
     * Checks that a reinitialize that fails after a good start keeps what the level needs, as the start does.
     *
     * @param loader the test loader
     */
    @Test
    void aFailedReinitKeepsWhatALevelNeeds(TestModLoader loader) throws Exception {
        AddonFailureTest.chain(loader);
        TridentTest.bootstrap(loader);
        System.setProperty(FAIL, "lib");

        var failed = AddonReloader.reinit("lib", false).get(30, TimeUnit.SECONDS);

        assertThat(failed.success()).isFalse();
        assertThat(AddonReloader.state("top")).isEqualTo(AddonReloader.State.FAILED);
        assertThat(AddonFailureTest.loadLevels()).containsExactly("top:lib_mid");
    }

    /**
     * Checks that the error for an addon with registry content advises only the restart and says that the levels stay,
     * and that the error for an addon without content does not name levels.
     *
     * @param loader the test loader
     */
    @Test
    void theErrorAdvisesOnlyWhatWorks(TestModLoader loader) throws Exception {
        AddonFailureTest.chain(loader);
        System.setProperty(FAIL, "lib");
        try (var log = LogCapture.atlantis()) {
            TridentTest.bootstrap(loader);

            assertThat(AddonFailureTest.errors(log)).anyMatch(message -> message.contains("off too: mid, top.") && message.contains("levels and registry entries") && message.endsWith("Fix the cause, then restart."));
            assertThat(AddonFailureTest.errors(log)).noneMatch(message -> message.contains("reinit"));
        }
    }

    /**
     * Checks that an exception whose text cannot be made, and an undo action that throws, end neither the bootstrap nor
     * a reinitialize.
     *
     * @param loader the test loader
     */
    @Test
    void anUnexpectedExceptionDoesNotEndTheStart(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "a.jar", "{\"id\": \"a\", \"version\": \"1.0.0\", \"reloadable\": true}", TridentTest.compile(Map.of("a.Main", """
                package a;

                @de.waterdu.atlantis.trident.Addon
                public class Main {
                    @de.waterdu.atlantis.trident.Addon.Setup
                    static void setup() {
                        de.waterdu.atlantis.trident.AddonContext.of("a").recordContent(() -> { throw new IllegalStateException("undo"); });
                        if ("a".equals(System.getProperty("atlantis.test.fail"))) {
                            throw new de.waterdu.atlantis.trident.AddonFailureTest.TextlessException();
                        }
                    }
                }
                """)));
        AddonFailureTest.addon(loader, "b", "");
        System.setProperty(FAIL, "a");

        TridentTest.bootstrap(loader);

        assertThat(AddonReloader.state("a")).isEqualTo(AddonReloader.State.FAILED);
        assertThat(AddonReloader.state("b")).isEqualTo(AddonReloader.State.LOADED);

        System.clearProperty(FAIL);
        AddonFailureTest.succeeds(AddonReloader.reinit("a", false));
    }

    /**
     * Checks that the client part of an addon whose setup failed does not run on a client.
     *
     * @param loader the test loader
     */
    @Test
    void theClientPartOfAFailedAddonDoesNotRun(TestModLoader loader) throws Exception {
        loader.dedicatedServer(false);
        var classes = new HashMap<>(TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.client.Hud", CLIENT)));
        classes.put(AddonSource.CLIENT_CLASSES, "a.client.Hud\n".getBytes(StandardCharsets.UTF_8));
        TridentTest.jar(loader, "a.jar", "{\"id\": \"a\", \"version\": \"1.0.0\", \"client\": \"optional\"}", classes);
        System.setProperty(FAIL, "a");
        TridentTest.bootstrap(loader);

        AtlantisClient.start(new ClientDelegate() {});

        assertThat(CALLS).containsExactly("a.setup", "a.teardown");
        assertThat(AddonRegistries.isRestartRequired("a", AddonRegistries.CLIENT_PART)).isFalse();
    }

    /**
     * Checks that an addon whose main class cannot load is a failed setup, at the start and in a load.
     *
     * @param loader the test loader
     */
    @Test
    void aMainClassThatCannotLoadIsAFailure(TestModLoader loader) throws Exception {
        var classes = new HashMap<>(TridentTest.compile(Map.of(
                "a.Main", "package a; @de.waterdu.atlantis.trident.Addon public class Main extends Base { @de.waterdu.atlantis.trident.Addon.Setup static void setup() {} }",
                "a.Base", "package a; public class Base {}"
        )));
        classes.remove("a/Base.class");
        var jar = TridentTest.jar(loader, "a.jar", "{\"id\": \"a\", \"version\": \"1.0.0\"}", classes);

        try (var log = LogCapture.atlantis()) {
            TridentTest.bootstrap(loader);

            assertThat(log.events(Level.ERROR)).filteredOn(event -> event.getThrown() instanceof LinkageError).hasSize(1);
        }

        assertThat(AddonReloader.state("a")).isEqualTo(AddonReloader.State.FAILED);

        AddonFailureTest.succeeds(AddonReloader.unload("a"));
        var loaded = AddonReloader.load(jar).get(30, TimeUnit.SECONDS);

        assertThat(loaded.success()).isFalse();
        assertThat(loaded.messages().getLast()).isEqualTo("Loaded addon a, but it failed to set up!");
        assertThat(AddonReloader.state("a")).isEqualTo(AddonReloader.State.FAILED);
    }

    /**
     * Checks that the message of a failed setup has one end mark, also when the exception text ends with a period.
     *
     * @param loader the test loader
     */
    @Test
    void aFailureMessageHasOneEndMark(TestModLoader loader) throws Exception {
        AddonFailureTest.addon(loader, "a", "");
        TridentTest.bootstrap(loader);
        System.setProperty(FAIL, "a");

        var result = AddonReloader.reinit("a", false).get(30, TimeUnit.SECONDS);

        assertThat(result.messages()).contains("Addon a failed to set up and was torn down: java.lang.IllegalStateException: The setup is broken!");
        assertThat(result.messages()).noneMatch(message -> message.contains(".!"));
    }

    /**
     * Checks that an {@link Error} in the apply step of a reload sets the addon up again on the old generation.
     *
     * @param loader the test loader
     */
    @Test
    void anErrorInAReloadSetsTheOldCodeUpAgain(TestModLoader loader) throws Exception {
        AddonFailureTest.addon(loader, "a", "");
        TridentTest.bootstrap(loader);
        var current = Trident.container("a");
        loader.onUpdateClassSource(container -> {
            if (container.generation() > 1) {
                throw new InternalError("the JVM failed");
            }
        });

        var result = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

        assertThat(result.success()).isFalse();
        assertThat(AddonReloader.state("a")).isEqualTo(AddonReloader.State.LOADED);
        assertThat(Trident.container("a")).isSameAs(current);
        assertThat(CALLS).containsExactly("a.setup", "a.entry", "a.teardown", "a.setup", "a.entry");
        assertThat(loader.classSourceUpdates().getLast()).isSameAs(current);
    }

    /**
     * Checks that an {@link Error} in the apply step of a load leaves nothing of the addon, and that a second load
     * works.
     *
     * @param loader the test loader
     */
    @Test
    void anErrorInALoadLeavesNothingOfTheAddon(TestModLoader loader) throws Exception {
        TridentTest.bootstrap(loader);
        var jar = AddonFailureTest.addon(loader, "a", "");
        loader.onUpdateClassSource(container -> {
            throw new InternalError("the JVM failed");
        });

        var result = AddonReloader.load(jar).get(30, TimeUnit.SECONDS);

        assertThat(result.success()).isFalse();
        assertThat(Trident.isLoaded("a")).isFalse();
        assertThat(AddonReloader.state("a")).isEqualTo(AddonReloader.State.UNLOADED);
        assertThat(loader.classSources()).isEmpty();

        loader.onUpdateClassSource(container -> {});
        AddonFailureTest.succeeds(AddonReloader.load(jar));
        assertThat(CALLS).containsExactly("a.setup", "a.entry");
    }

    /**
     * Checks that a hotswap of a dev addon reads an output folder that a build made after the start, and that a load
     * after an unload reads it too.
     *
     * @param loader the test loader
     */
    @Test
    void aDevFolderThatIsMadeLaterIsRead(TestModLoader loader) throws Exception {
        var classes = Files.createDirectories(loader.configDir().resolve("dev/classes"));
        var kotlin = loader.configDir().resolve("dev/kotlin");
        var resources = loader.configDir().resolve("dev/resources");
        Files.writeString(classes.resolve(AddonMetadata.FILE_NAME), "{\"id\": \"dev\", \"version\": \"1.0.0\"}");
        System.setProperty(Trident.DEV_PROPERTY, String.join(File.pathSeparator, classes.toString(), kotlin.toString(), resources.toString()));
        TridentTest.bootstrap(loader);

        Files.createDirectories(kotlin.resolve("dev"));
        Files.write(kotlin.resolve("dev/Late.class"), TridentTest.compile(Map.of("dev.Late", "package dev; public class Late {}")).get("dev/Late.class"));
        AddonFailureTest.succeeds(AddonReloader.hotswap("dev"));

        assertThat(Trident.container("dev")).satisfies(container -> assertThat(container.classNames()).containsExactly("dev.Late"));

        AddonFailureTest.succeeds(AddonReloader.unload("dev"));
        Files.createDirectories(resources);
        Files.writeString(resources.resolve("late.txt"), "late");
        AddonFailureTest.succeeds(AddonReloader.loadDev("dev"));

        assertThat(Trident.resources("dev", "late.txt")).containsKey("late.txt");
    }

    /**
     * Checks that a hotswap of a dev addon that is one jar reads that jar, and not a file in the addon folder with the
     * same ID.
     *
     * @param loader the test loader
     */
    @Test
    void aDevJarStaysTheSourceOfTheDevAddon(TestModLoader loader) throws Exception {
        var jar = Files.move(TridentTest.jar(loader, "dev.jar", "{\"id\": \"dev\", \"version\": \"1.0.0\"}", Map.of()), loader.configDir().resolve("dev-build.jar"));
        System.setProperty(Trident.DEV_PROPERTY, jar.toString());
        TridentTest.bootstrap(loader);
        TridentTest.jar(loader, "dev.jar", "{\"id\": \"dev\", \"version\": \"2.0.0\"}", Map.of());

        AddonFailureTest.succeeds(AddonReloader.hotswap("dev"));

        assertThat(Trident.container("dev")).satisfies(container -> {
            assertThat(container.metadata().version()).isEqualTo("1.0.0");
            assertThat(container.paths()).containsExactly(jar);
        });
    }

    /**
     * Checks that the start deletes an old lock file that has no session folder, and keeps a new one, whose process may
     * not have locked it yet.
     *
     * @param loader the test loader
     */
    @Test
    void aLeftoverLockFileIsDeleted(TestModLoader loader) throws Exception {
        var live = Files.createDirectories(loader.configDir().resolve(Trident.LIVE));
        var old = Files.createFile(live.resolve("1-old.lock"));
        Files.setLastModifiedTime(old, FileTime.fromMillis(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1)));
        var fresh = Files.createFile(live.resolve("2-new.lock"));

        TridentTest.bootstrap(loader);

        assertThat(old).doesNotExist();
        assertThat(fresh).exists();
    }

    /**
     * Checks that the start deletes the folder and the lock file of each ended session without a warning. The file system
     * decides if a lock file comes before or after its folder in the list, so the test makes many sessions in both orders.
     *
     * @param loader the test loader
     */
    @Test
    void endedSessionsAreDeletedWithoutAWarning(TestModLoader loader) throws Exception {
        var live = Files.createDirectories(loader.configDir().resolve(Trident.LIVE));
        var ended = new ArrayList<Path>();
        for (var i = 0; i < 40; i++) {
            var folder = live.resolve(i + "-ended");
            var lock = live.resolve(i + "-ended.lock");
            if (i % 2 == 0) {
                Files.createDirectories(folder.resolve("example"));
                Files.createFile(lock);
            } else {
                Files.createFile(lock);
                Files.createDirectories(folder.resolve("example"));
            }

            Files.setLastModifiedTime(lock, FileTime.fromMillis(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1)));
            ended.add(folder);
            ended.add(lock);
        }

        try (var log = LogCapture.atlantis()) {
            TridentTest.bootstrap(loader);

            assertThat(log.events(Level.WARN).stream().map(event -> event.getMessage().getFormattedMessage())).isEmpty();
        }

        assertThat(ended).allSatisfy(path -> assertThat(path).doesNotExist());
    }

    /**
     * Writes an addon with a main class and an entrypoint class into the Trident folder.
     *
     * @param loader the test loader
     * @param id the ID of the addon, which is also its package
     * @param depends the entries of its {@code depends} object
     * @return the jar
     */
    static Path addon(TestModLoader loader, String id, String depends) throws Exception {
        var classes = TridentTest.compile(Map.of(id + ".Main", MAIN.formatted(id), id + ".Entry", ENTRY.formatted(id)));
        return TridentTest.jar(loader, id + ".jar", "{\"id\": \"" + id + "\", \"version\": \"1.0.0\", \"reloadable\": true, \"depends\": {" + depends + "}}", classes);
    }

    /**
     * Writes an addon whose setup and entrypoint each register a level.
     *
     * @param loader the test loader
     * @param id the ID of the addon, which is also its package
     * @param depends the entries of its {@code depends} object
     */
    static void levelAddon(TestModLoader loader, String id, String depends) throws Exception {
        var main = MAIN.formatted(id).replace("InteractionResult.PASS);\n", "InteractionResult.PASS);\n                    AddonFailureTest.addLevel(\"" + id + ":setup\");\n");
        var entry = ENTRY.formatted(id).replace(".entry\");", ".entry\"); de.waterdu.atlantis.trident.AddonFailureTest.addLevel(\"" + id + ":entry\");");
        TridentTest.jar(loader, id + ".jar", "{\"id\": \"" + id + "\", \"version\": \"1.0.0\", \"reloadable\": true, \"depends\": {" + depends + "}}", TridentTest.compile(Map.of(id + ".Main", main, id + ".Entry", entry)));
    }

    /**
     * Writes a chain of three addons: {@code top} depends on {@code mid}, which depends on {@code lib}. Only
     * {@code top} registers a level. Its name comes from the static state of the other two, which their teardown
     * clears. {@code lib} has a config.
     *
     * @param loader the test loader
     */
    private static void chain(TestModLoader loader) throws Exception {
        var library = """
                package %1$s;

                import de.waterdu.atlantis.trident.Addon;
                import de.waterdu.atlantis.trident.AddonContext;
                import de.waterdu.atlantis.trident.AddonFailureTest;

                @Addon
                public class Main {
                    static String name;

                    @Addon.Setup
                    static void setup() {
                        AddonFailureTest.CALLS.add("%1$s.setup");
                        name = "%1$s";
                        %3$s
                        if ("%1$s".equals(System.getProperty("atlantis.test.fail"))) {
                            throw new IllegalStateException("The setup is broken.");
                        }
                    }

                    @Addon.Teardown
                    static void teardown() {
                        AddonFailureTest.CALLS.add("%1$s.teardown");
                        name = null;
                    }

                    public static String name() {
                        return %2$s;
                    }
                }
                """;
        var classes = TridentTest.compile(Map.of(
                "lib.Main", library.formatted("lib", "java.util.Objects.requireNonNull(name)", "AddonContext.of(\"lib\").onTeardown(() -> { AddonFailureTest.CALLS.add(\"lib.onTeardown\"); });"),
                "lib.Settings", "package lib; @de.waterdu.atlantis.file.auto.BasicConfiguration(mod = \"lib\") public class Settings implements de.waterdu.atlantis.file.datatypes.Configuration {}",
                "mid.Main", library.formatted("mid", "lib.Main.name() + \"_\" + java.util.Objects.requireNonNull(name)", ""),
                "top.Main", """
                        package top;

                        import de.waterdu.atlantis.trident.Addon;
                        import de.waterdu.atlantis.trident.AddonFailureTest;

                        @Addon
                        public class Main {
                            @Addon.Setup
                            static void setup() {
                                AddonFailureTest.CALLS.add("top.setup");
                                AddonFailureTest.addLevel(() -> "top:" + mid.Main.name());
                            }

                            @Addon.Teardown
                            static void teardown() {
                                AddonFailureTest.CALLS.add("top.teardown");
                            }
                        }
                        """
        ));
        var dependencies = Map.of("lib", "", "mid", "\"lib\": \"*\"", "top", "\"mid\": \"*\"");
        for (var id : dependencies.keySet()) {
            var own = new HashMap<>(classes);
            own.keySet().removeIf(name -> !name.startsWith(id + "/"));
            TridentTest.jar(loader, id + ".jar", "{\"id\": \"" + id + "\", \"version\": \"1.0.0\", \"reloadable\": true, \"depends\": {" + dependencies.get(id) + "}}", own);
        }
    }

    /**
     * @param log the captured log
     * @return the texts of the errors
     */
    private static List<String> errors(LogCapture log) {
        return log.events(Level.ERROR).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
    }

    /**
     * Listens for registry injection to register a level stem, for the addon that makes the call.
     *
     * @param id the ID of the level stem
     */
    public static void addLevel(String id) {
        AddonFailureTest.addLevel(() -> id);
    }

    /**
     * Listens for registry injection to register a level stem, for the addon that makes the call.
     *
     * @param id gives the ID of the level stem at each load of the registries
     */
    public static void addLevel(Supplier<String> id) {
        ListenerEvent.of(UEvent.REGISTRY_INJECT).listen(event -> {
            event.register(AddonFailureTest.stem(id.get()), new LevelStem(null, null));
            return InteractionResult.PASS;
        });
    }

    /**
     * @param id the ID of a level stem
     * @return the key of the level stem
     */
    private static ResourceKey<LevelStem> stem(String id) {
        return ResourceKey.create(Registries.LEVEL_STEM, ResourceLocation.parse(id));
    }

    /**
     * Loads the level stem registry, as the start of a world does.
     *
     * @return the IDs of the level stems that listeners registered
     */
    private static List<String> loadLevels() {
        var payload = new RegistryInjectEventPayload(new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable()), null);
        ListenerEvent.of(UEvent.REGISTRY_INJECT).emit(payload);
        AtlantisLevelStems.recordLoad(payload);
        return payload.registeredKeys().stream().map(key -> key.location().toString()).toList();
    }

    /**
     * Waits for a change and checks that it succeeds.
     *
     * @param change the change
     */
    static void succeeds(CompletableFuture<AddonReloader.Result> change) throws Exception {
        var result = change.get(30, TimeUnit.SECONDS);
        assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
    }

    /**
     * An exception that has no text: its {@link #toString()} fails.
     */
    public static final class TextlessException extends RuntimeException {

        /**
         * @return nothing
         * @throws IllegalStateException always
         */
        @Override
        public String toString() {
            throw new IllegalStateException("no text");
        }
    }
}
