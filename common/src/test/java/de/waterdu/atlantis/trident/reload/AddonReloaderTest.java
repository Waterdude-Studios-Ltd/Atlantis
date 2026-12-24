package de.waterdu.atlantis.trident.reload;

import com.mojang.brigadier.CommandDispatcher;
import de.waterdu.atlantis.client.AtlantisClient;
import de.waterdu.atlantis.client.ClientDelegate;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisConfigFinder;
import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentTest;
import de.waterdu.atlantis.trident.addon.AddonMetadata;
import de.waterdu.atlantis.trident.addon.AddonSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link AddonReloader} tears addons down and sets them up again, and refuses changes that it must not make.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
public class AddonReloaderTest {

    public static final List<String> CALLS = Collections.synchronizedList(new ArrayList<>());

    private static final String MAIN = """
            package %1$s;

            import com.google.gson.JsonElement;
            import com.google.gson.JsonPrimitive;
            import de.waterdu.atlantis.mod.Mods;
            import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
            import de.waterdu.atlantis.trident.Addon;
            import de.waterdu.atlantis.trident.reload.AddonReloaderTest;
            import net.minecraft.world.InteractionResult;

            @Addon
            public class Main {
                @Addon.Setup
                static void setup() {
                    AddonReloaderTest.CALLS.add("%1$s.setup");
                    if (Boolean.getBoolean("atlantis.test.fail.%1$s")) {
                        throw new IllegalStateException("broken");
                    }
                    Mods.modLoader().event(UEvent.SERVER_TICK_POST).listen(payload -> InteractionResult.PASS);
                }

                @Addon.Teardown
                static void teardown() {
                    AddonReloaderTest.CALLS.add("%1$s.teardown");
                }

                @Addon.Persist
                static JsonElement persist() {
                    return new JsonPrimitive("%1$s.state");
                }

                @Addon.Restore
                static void restore(JsonElement state) {
                    AddonReloaderTest.CALLS.add("%1$s.restore:" + state.getAsString());
                }
            }
            """;

    private static final String SYNCED_MAIN = """
            package a;

            import de.waterdu.atlantis.network.Synced;
            import de.waterdu.atlantis.trident.Addon;
            import de.waterdu.atlantis.trident.reload.AddonReloaderTest;

            @Addon
            public class Main {
                @Addon.Setup
                static void setup() {
                    AddonReloaderTest.CALLS.add("a.setup");
                    Synced.perPlayer("points", %s.class, %s);
                }
            }
            """;

    private static final String PING = """
            package a;

            import de.waterdu.atlantis.network.AddonMessage;

            public record Ping(%s) implements AddonMessage {}
            """;

    private static final String COMMANDS_MAIN = """
            package c;

            import de.waterdu.atlantis.trident.Addon;
            import de.waterdu.atlantis.util.server.CommandRegistry;
            import net.minecraft.commands.Commands;

            @Addon
            public class Main {
                @Addon.Setup
                static void setup() {
                    CommandRegistry.register(dispatcher -> dispatcher.register(Commands.literal("reinit_one").executes(context -> 1)));
                    CommandRegistry.register(dispatcher -> dispatcher.register(Commands.literal("reinit_two").executes(context -> 2)));
                }
            }
            """;

    private static final String PLAYER_DATA = """
            package p;

            import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
            import de.waterdu.atlantis.file.auto.FileBackedObject;
            import de.waterdu.atlantis.trident.reload.AddonReloaderTest;
            import net.minecraft.server.level.ServerPlayer;

            @FileBackedObject(mod = "p", path = "progress")
            public class Progress extends SamplePlayerData {
                public Progress() {}

                public Progress(ServerPlayer player) {
                    super(player.getUUID());
                }

                @Override
                public void onLogin(ServerPlayer player) {
                    AddonReloaderTest.CALLS.add("p.login");
                }
            }
            """;

    private static final String CLIENT_HUD = """
            package a.client;

            import de.waterdu.atlantis.trident.Addon;
            import de.waterdu.atlantis.trident.reload.AddonReloaderTest;

            public class Hud {
                @Addon.Client
                static void client() {
                    AddonReloaderTest.CALLS.add("a.client");
                }
            }
            """;

    private static final String CLIENT_API_USE = """
            package a;

            import de.waterdu.atlantis.client.ClientMods;

            public class Hud {
                static void listen() {
                    ClientMods.client();
                }
            }
            """;

    private static final String CLIENT_API_PROBLEM = "a.Hud names de.waterdu.atlantis.client.ClientDelegate, de.waterdu.atlantis.client.ClientMods, which a dedicated server never loads; move the code to src/client";

    private static final String CLIENT_SCREEN = """
            package a.client;

            public class Screen {
                static String title() {
                    return "%s";
                }
            }
            """;

    /**
     * Clears {@link #CALLS} before each test.
     */
    @BeforeEach
    void clearCalls() {
        CALLS.clear();
    }

    /**
     * Checks that a reinitialize saves the state, calls the teardown method, removes the listeners, calls the setup
     * method again and restores the state, so the addon has the same number of listeners as before.
     *
     * @param loader the test loader
     */
    @Test
    void reinitTearsDownAndSetsUpAgain(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"))));
        TridentTest.bootstrap(loader);
        assertThat(CALLS).containsExactly("a.setup");
        assertThat(ListenerEvent.countAllOwnedBy("a")).isEqualTo(1);

        var result = AddonReloader.reinit("a", false).get(30, TimeUnit.SECONDS);

        assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
        assertThat(CALLS).containsExactly("a.setup", "a.teardown", "a.setup", "a.restore:a.state");
        assertThat(ListenerEvent.countAllOwnedBy("a")).isEqualTo(1);
        assertThat(AddonReloader.state("a")).isEqualTo(AddonReloader.State.LOADED);
        assertThat(AddonReloader.lastResult("a")).isEqualTo(result);
        assertThat(Handshake.isOff("a")).isFalse();
    }

    /**
     * Checks that a reinitialize also tears down the dependents first and sets them up after the addon.
     *
     * @param loader the test loader
     */
    @Test
    void reinitIncludesDependents(TestModLoader loader) throws Exception {
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "b.Main", MAIN.formatted("b")));
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """, only(classes, "a/"));
        TridentTest.jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0", "reloadable": true, "depends": {"a": "*"}}
                """, only(classes, "b/"));
        TridentTest.bootstrap(loader);
        CALLS.clear();

        var result = AddonReloader.reinit("a", false).get(30, TimeUnit.SECONDS);

        assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
        assertThat(CALLS).containsExactly("b.teardown", "a.teardown", "a.setup", "a.restore:a.state", "b.setup", "b.restore:b.state");
    }

    /**
     * Checks that an addon that is not {@code reloadable} is only reinitialized with {@code force}.
     *
     * @param loader the test loader
     */
    @Test
    void refusesAddonsThatAreNotReloadable(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"))));
        TridentTest.bootstrap(loader);

        var refused = AddonReloader.reinit("a", false).get(30, TimeUnit.SECONDS);
        assertThat(refused.success()).isFalse();
        assertThat(refused.messages().getLast()).contains("not reloadable");
        assertThat(CALLS).containsExactly("a.setup");

        var forced = AddonReloader.reinit("a", true).get(30, TimeUnit.SECONDS);
        assertThat(forced.success()).as(String.join("\n", forced.messages())).isTrue();
    }

    /**
     * Checks that changes to unknown addons and code changes while hotswap is off are refused.
     *
     * @param loader the test loader
     */
    @Test
    void refusesUnknownAddonsAndHotswapWhenOff(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"))));
        TridentTest.bootstrap(loader);

        assertThat(AddonReloader.reinit("x", false).get(30, TimeUnit.SECONDS).messages().getLast()).contains("not loaded");
        assertThat(AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS).messages().getLast()).contains("Hotswap is off");
        assertThat(AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS).messages().getLast()).contains("Hotswap is off");
        assertThat(AddonReloader.unload("a").get(30, TimeUnit.SECONDS).messages().getLast()).contains("Hotswap is off");
        assertThat(CALLS).containsExactly("a.setup");
    }

    /**
     * Checks that an unload tears the addon down and removes it, that it is refused while a dependent is loaded, and
     * that the addon can be loaded again.
     *
     * @param loader the test loader
     */
    @Test
    void unloadsAddons(TestModLoader loader) throws Exception {
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "b.Main", MAIN.formatted("b")));
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, only(classes, "a/"));
        var jar = TridentTest.jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0", "depends": {"a": "*"}}
                """, only(classes, "b/"));
        TridentTest.bootstrap(loader);
        CALLS.clear();

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var refused = AddonReloader.unload("a").get(30, TimeUnit.SECONDS);
            assertThat(refused.success()).isFalse();
            assertThat(refused.messages().getLast()).contains("depend on it");

            var result = AddonReloader.unload("b").get(30, TimeUnit.SECONDS);
            assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
            assertThat(CALLS).containsExactly("b.teardown");
            assertThat(Trident.isLoaded("b")).isFalse();
            assertThat(ListenerEvent.countAllOwnedBy("b")).isZero();
            assertThat(AddonReloader.state("b")).isEqualTo(AddonReloader.State.UNLOADED);
            assertThat(Handshake.isOff("b")).isTrue();

            var loaded = AddonReloader.load(jar).get(30, TimeUnit.SECONDS);
            assertThat(loaded.success()).as(String.join("\n", loaded.messages())).isTrue();
            assertThat(CALLS).containsExactly("b.teardown", "b.setup");
            assertThat(Handshake.isOff("b")).isFalse();
            assertThat(Trident.container("b")).isNotNull().satisfies(container -> assertThat(container.generation()).isEqualTo(2));
            assertThat(ListenerEvent.countAllOwnedBy("b")).isEqualTo(1);
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a reinit of an addon with two commands sends the command tree to the players once: the apply step
     * is one command batch.
     *
     * @param loader the test loader
     */
    @Test
    void aReinitSendsTheCommandTreeOnce(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "c.jar", """
                {"id": "c", "version": "1.0.0", "reloadable": true}
                """, TridentTest.compile(Map.of("c.Main", COMMANDS_MAIN)));
        TridentTest.bootstrap(loader);
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        var server = Mockito.mock(MinecraftServer.class);
        var commands = Mockito.mock(Commands.class);
        var players = Mockito.mock(PlayerList.class);
        var player = Mockito.mock(ServerPlayer.class);
        Mockito.when(commands.getDispatcher()).thenReturn(dispatcher);
        Mockito.when(players.getPlayers()).thenReturn(List.of(player));
        Mockito.when(server.getCommands()).thenReturn(commands);
        Mockito.when(server.getPlayerList()).thenReturn(players);
        Mockito.when(server.isSameThread()).thenReturn(true);
        Mockito.doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(server).tell(Mockito.any());
        loader.server(server);

        var result = AddonReloader.reinit("c", false).get(30, TimeUnit.SECONDS);

        assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
        assertThat(dispatcher.getRoot().getChild("reinit_one")).isNotNull();
        assertThat(dispatcher.getRoot().getChild("reinit_two")).isNotNull();
        Mockito.verify(commands, Mockito.times(1)).sendCommands(player);
    }

    /**
     * Checks that a player who is online during a reinit has their player data after it: the changes that nothing
     * saved are written at the teardown, and the new generation reads them. The login callback runs once if the login
     * events are replayed, and not at all if they are not.
     *
     * @param replay {@code true} if the addon has its login events replayed
     * @param loader the test loader
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aReinitReadsTheDataOfTheOnlinePlayers(boolean replay, TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "p.jar", """
                {"id": "p", "version": "1.0.0", "reloadable": true, "reloadReplaysLogins": %s}
                """.formatted(replay), TridentTest.compile(Map.of("p.Main", MAIN.formatted("p"), "p.Progress", PLAYER_DATA)));
        TridentTest.bootstrap(loader);
        var uuid = UUID.randomUUID();
        var server = Mockito.mock(MinecraftServer.class);
        var players = Mockito.mock(PlayerList.class);
        var player = Mockito.mock(ServerPlayer.class);
        var commands = Mockito.mock(Commands.class);
        Mockito.when(commands.getDispatcher()).thenReturn(new CommandDispatcher<>());
        Mockito.when(server.getCommands()).thenReturn(commands);
        Mockito.when(player.getUUID()).thenReturn(uuid);
        Mockito.when(players.getPlayers()).thenReturn(List.of(player));
        Mockito.when(server.getPlayerList()).thenReturn(players);
        Mockito.when(server.isSameThread()).thenReturn(true);
        Mockito.when(server.isRunning()).thenReturn(true);
        Mockito.doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(server).tell(Mockito.any());
        loader.server(server);
        AddonReloader.onServerStarting();
        AtlantisConfigFinder.find();
        AtlantisConfigFinder.init(true);
        AtlantisConfig.onPlayerJoin(player);
        var type = Class.forName("p.Progress", false, Trident.classLoader()).asSubclass(SamplePlayerData.class);
        var before = AtlantisConfigProxy.of("p").loadedData(type, uuid);
        before.value = 5;
        CALLS.clear();

        var result = AddonReloader.reinit("p", false).get(30, TimeUnit.SECONDS);

        assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
        var after = AtlantisConfigProxy.of("p").loadedData(type, uuid);
        assertThat(after).isNotNull().isNotSameAs(before);
        assertThat(after.value).isEqualTo(5);
        assertThat(CALLS).filteredOn("p.login"::equals).hasSize(replay ? 1 : 0);
    }

    /**
     * Checks that a dev addon that was unloaded loads again by its ID, from its dev directories, and that a load by
     * the ID of an addon that is not an unloaded dev addon is refused.
     *
     * @param loader the test loader
     */
    @Test
    void loadsAnUnloadedDevAddonByItsId(TestModLoader loader) throws Exception {
        var root = loader.configDir().resolve("dev-addon");
        var classes = Files.createDirectories(root.resolve("classes"));
        var resources = Files.createDirectories(root.resolve("resources"));
        for (var entry : TridentTest.compile(Map.of("dev.Main", MAIN.formatted("dev"))).entrySet()) {
            var file = classes.resolve(entry.getKey());
            Files.createDirectories(file.getParent());
            Files.write(file, entry.getValue());
        }

        Files.writeString(resources.resolve(AddonMetadata.FILE_NAME), """
                {"id": "dev", "version": "1.0.0"}
                """);
        System.setProperty(Trident.DEV_PROPERTY, classes + File.pathSeparator + resources);
        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            TridentTest.bootstrap(loader);
            CALLS.clear();

            var loaded = AddonReloader.loadDev("dev").get(30, TimeUnit.SECONDS);
            assertThat(loaded.success()).isFalse();
            assertThat(loaded.messages().getLast()).contains("not an unloaded dev addon");

            var unloaded = AddonReloader.unload("dev").get(30, TimeUnit.SECONDS);
            assertThat(unloaded.success()).as(String.join("\n", unloaded.messages())).isTrue();
            assertThat(AddonReloader.unloadedDevAddons()).containsExactly("dev");

            var unknown = AddonReloader.loadDev("other").get(30, TimeUnit.SECONDS);
            assertThat(unknown.success()).isFalse();
            assertThat(unknown.messages().getLast()).contains("not an unloaded dev addon");

            var again = AddonReloader.loadDev("dev").get(30, TimeUnit.SECONDS);
            assertThat(again.success()).as(String.join("\n", again.messages())).isTrue();
            assertThat(CALLS).containsExactly("dev.teardown", "dev.setup");
            assertThat(Trident.container("dev")).isNotNull().satisfies(container -> {
                assertThat(container.generation()).isEqualTo(2);
                assertThat(container.paths()).containsExactly(classes, resources);
            });
            assertThat(AddonReloader.unloadedDevAddons()).isEmpty();
        } finally {
            System.clearProperty(Trident.DEV_PROPERTY);
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that an addon whose dependency failed to set up stays torn down, and that it keeps its persisted state for
     * the setup after the dependency works again.
     *
     * @param loader the test loader
     */
    @Test
    void aFailedDependencyBlocksItsDependentAndKeepsItsState(TestModLoader loader) throws Exception {
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "b.Main", MAIN.formatted("b")));
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """, only(classes, "a/"));
        TridentTest.jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0", "reloadable": true, "depends": {"a": "*"}}
                """, only(classes, "b/"));
        TridentTest.bootstrap(loader);
        CALLS.clear();

        System.setProperty("atlantis.test.fail.a", "true");
        try {
            var failed = AddonReloader.reinit("a", false).get(30, TimeUnit.SECONDS);
            assertThat(failed.success()).isFalse();
            assertThat(AddonReloader.state("b")).isEqualTo(AddonReloader.State.FAILED);
            assertThat(CALLS).doesNotContain("b.setup");
            assertThat(Handshake.isOff("a")).isTrue();
            assertThat(Handshake.isOff("b")).isTrue();
        } finally {
            System.clearProperty("atlantis.test.fail.a");
        }

        CALLS.clear();

        var fixed = AddonReloader.reinit("a", false).get(30, TimeUnit.SECONDS);

        assertThat(fixed.success()).as(String.join("\n", fixed.messages())).isTrue();
        assertThat(CALLS).containsSubsequence("a.setup", "b.setup", "b.restore:b.state");
        assertThat(Handshake.isOff("a") || Handshake.isOff("b")).isFalse();
    }

    /**
     * Checks that a hotswap finds the jar of an addon after it was replaced by a jar with another file name.
     *
     * @param loader the test loader
     */
    @Test
    void aHotswapFindsARenamedJar(TestModLoader loader) throws Exception {
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a")));
        var json = """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """;
        var old = TridentTest.jar(loader, "a-1.0.jar", json, classes);
        TridentTest.bootstrap(loader);
        Files.move(old, old.resolveSibling("a-1.1.jar"));

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var result = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);

            assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a hotswap moves an addon to a {@code *.addon} file that comes first, here next to its {@code *.jar}
     * file in the same folder, as discovery would.
     *
     * @param loader the test loader
     */
    @Test
    void aHotswapMovesToAnAddonFileThatComesFirst(TestModLoader loader) throws Exception {
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a")));
        var json = """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """;
        var jar = TridentTest.jar(loader, "a.jar", json, classes);
        TridentTest.bootstrap(loader);
        var addon = TridentTest.jar(loader, "a.addon", json, classes);

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            assertThat(Trident.container("a")).isNotNull().satisfies(container -> assertThat(container.paths()).containsExactly(jar));

            var result = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);

            assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
            assertThat(Trident.container("a")).isNotNull().satisfies(container -> assertThat(container.paths()).containsExactly(addon));
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a hotswap, a reload and a load after an unload are refused before anything changes when they would
     * change the schema hash of the messages of the addon, and that the same changes go through when the messages stay
     * the same.
     *
     * @param loader the test loader
     */
    @Test
    void reloadThatChangesTheSchemaIsRefused(TestModLoader loader) throws Exception {
        var json = """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """;
        var same = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.Ping", PING.formatted("int number")));
        var changed = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.Ping", PING.formatted("long number")));
        TridentTest.jar(loader, "a.jar", json, same);
        TridentTest.bootstrap(loader);
        var hash = AddonSchemas.current().get("a");
        var refusal = "the messages or synced values of a changed; restart the server!";
        TridentTest.jar(loader, "a.jar", json, changed);

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var hotswap = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);
            var reload = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(hash).isNotNull();
            assertThat(hotswap.success()).isFalse();
            assertThat(hotswap.messages().getLast()).isEqualTo("Cannot hotswap addon a: " + refusal);
            assertThat(reload.success()).isFalse();
            assertThat(reload.messages().getLast()).isEqualTo("Cannot reload addon a: " + refusal);
            assertThat(CALLS).containsExactly("a.setup");
            assertThat(AddonSchemas.current().get("a")).isEqualTo(hash);

            TridentTest.jar(loader, "a.jar", json, same);
            var unchanged = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(unchanged.success()).as(String.join("\n", unchanged.messages())).isTrue();
            assertThat(AddonSchemas.current().get("a")).isEqualTo(hash);

            var unload = AddonReloader.unload("a").get(30, TimeUnit.SECONDS);
            var jar = TridentTest.jar(loader, "a.jar", json, changed);
            var load = AddonReloader.load(jar).get(30, TimeUnit.SECONDS);

            assertThat(unload.success()).as(String.join("\n", unload.messages())).isTrue();
            assertThat(load.success()).isFalse();
            assertThat(load.messages().getLast()).isEqualTo("Cannot load addon a: " + refusal);

            TridentTest.jar(loader, "a.jar", json, same);
            var again = AddonReloader.load(jar).get(30, TimeUnit.SECONDS);

            assertThat(again.success()).as(String.join("\n", again.messages())).isTrue();
            assertThat(AddonSchemas.current().get("a")).isEqualTo(hash);
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a reload to a generation whose messages are off names the reason in the refusal, and does not log that
     * the messages of the running addon are off.
     *
     * @param loader the test loader
     */
    @Test
    void reloadToMessagesThatAreOffGivesTheReason(TestModLoader loader) throws Exception {
        var json = """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """;
        TridentTest.jar(loader, "a.jar", json, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.Ping", PING.formatted("int number"))));
        TridentTest.bootstrap(loader);
        var hash = AddonSchemas.current().get("a");
        TridentTest.jar(loader, "a.jar", json, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.Ping", PING.formatted("Object number"))));

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try (var log = LogCapture.atlantis()) {
            var reload = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(reload.success()).isFalse();
            assertThat(reload.messages().getLast()).startsWith("Cannot reload addon a: The messages and synced values of addon a are off, because ").endsWith("!");
            assertThat(log.events(Level.ERROR)).isEmpty();
            assertThat(AddonSchemas.current().get("a")).isEqualTo(hash);
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a hotswap, reload or load that changes the synced values of an addon is refused before anything
     * changes, and that a reload that keeps them declares them again after the teardown removed them.
     *
     * @param loader the test loader
     */
    @Test
    void reloadThatChangesSyncedValuesIsRefused(TestModLoader loader) throws Exception {
        var json = """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """;
        var same = TridentTest.compile(Map.of("a.Main", SYNCED_MAIN.formatted("Integer", "0")));
        var changed = TridentTest.compile(Map.of("a.Main", SYNCED_MAIN.formatted("Long", "0L")));
        TridentTest.jar(loader, "a.jar", json, same);
        TridentTest.bootstrap(loader);
        var hash = AddonSchemas.current().get("a");
        var refusal = "the messages or synced values of a changed; restart the server!";
        TridentTest.jar(loader, "a.jar", json, changed);

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var hotswap = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);
            var reload = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(hash).isNotNull();
            assertThat(AddonSchemas.syncedValues("a")).containsOnlyKeys("points");
            assertThat(hotswap.success()).isFalse();
            assertThat(hotswap.messages().getLast()).isEqualTo("Cannot hotswap addon a: " + refusal);
            assertThat(reload.success()).isFalse();
            assertThat(reload.messages().getLast()).isEqualTo("Cannot reload addon a: " + refusal);
            assertThat(CALLS).containsExactly("a.setup");

            TridentTest.jar(loader, "a.jar", json, same);
            var unchanged = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(unchanged.success()).as(String.join("\n", unchanged.messages())).isTrue();
            assertThat(CALLS).containsExactly("a.setup", "a.setup");
            assertThat(AddonSchemas.current().get("a")).isEqualTo(hash);
            assertThat(AddonRegistries.ownedRegistrations("a")).containsEntry(AddonRegistries.SYNCED, 1);
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a change whose server-thread step never runs fails when the server stops, so that later changes do
     * not wait on it.
     *
     * @param loader the test loader
     */
    @Test
    void aStepThatNeverRunsFailsWhenTheServerStops(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"))));
        TridentTest.bootstrap(loader);
        loader.server(Mockito.mock(MinecraftServer.class));

        var pending = AddonReloader.reinit("a", false);
        Thread.sleep(200);
        assertThat(pending).isNotDone();

        AddonReloader.onServerStopped();

        var result = pending.get(30, TimeUnit.SECONDS);
        assertThat(result.success()).isFalse();
        assertThat(result.messages().getLast()).contains("server stopped");
    }

    /**
     * Checks that a change that gets to its server-thread step only after the server stopped fails at once, while the loader
     * still has the server, so that the changes in the next world do not wait on it.
     *
     * @param loader the test loader
     */
    @Test
    void aStepAfterTheStopOfTheServerFails(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"))));
        TridentTest.bootstrap(loader);
        loader.server(Mockito.mock(MinecraftServer.class));
        AddonReloader.onServerStopped();

        var result = AddonReloader.reinit("a", false).get(30, TimeUnit.SECONDS);

        assertThat(result.success()).isFalse();
        assertThat(result.messages().getLast()).contains("server stopped");
    }

    /**
     * Checks that on a client, an addon whose {@code @Addon.Client} method ran refuses a reinitialize, a reload, a
     * hotswap and an unload, with a message that names its client part, and that nothing runs again.
     *
     * @param loader the test loader
     */
    @Test
    void aClientPartNeedsARestartOnAClient(TestModLoader loader) throws Exception {
        loader.dedicatedServer(false);
        var json = """
                {"id": "a", "version": "1.0.0", "reloadable": true, "client": "optional"}
                """;
        var entries = AddonReloaderTest.withClientClasses(TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.client.Hud", CLIENT_HUD)), "a.client.Hud");
        TridentTest.jar(loader, "a.jar", json, entries);
        TridentTest.bootstrap(loader);
        AtlantisClient.start(new ClientDelegate() {});
        assertThat(CALLS).containsExactly("a.setup", "a.client");

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var reinit = AddonReloader.reinit("a", true).get(30, TimeUnit.SECONDS);
            var reload = AddonReloader.reload("a", true).get(30, TimeUnit.SECONDS);
            var hotswap = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);
            var unload = AddonReloader.unload("a").get(30, TimeUnit.SECONDS);

            assertThat(List.of(reinit, reload, hotswap, unload)).allSatisfy(result -> {
                assertThat(result.success()).isFalse();
                assertThat(result.messages().getLast()).contains("client part");
            });
            assertThat(reinit.messages().getLast()).isEqualTo("Cannot reinitialize addon a: the client part of a ran on this client, so a change needs a restart of the game!");
            assertThat(CALLS).containsExactly("a.setup", "a.client");
            assertThat(Trident.isLoaded("a")).isTrue();
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that on a client, an addon whose {@code client} is {@code none} still reinitializes, hotswaps and
     * reloads after the client started (the user's decision for single player).
     *
     * @param loader the test loader
     */
    @Test
    void aServerOnlyAddonStillReloadsOnAClient(TestModLoader loader) throws Exception {
        loader.dedicatedServer(false);
        var json = """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """;
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a")));
        TridentTest.jar(loader, "a.jar", json, classes);
        TridentTest.bootstrap(loader);
        AtlantisClient.start(new ClientDelegate() {});

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var reinit = AddonReloader.reinit("a", false).get(30, TimeUnit.SECONDS);
            var hotswap = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);
            var reload = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(List.of(reinit, hotswap, reload)).allSatisfy(result -> assertThat(result.success()).as(String.join("\n", result.messages())).isTrue());
            assertThat(AddonRegistries.restartRequiredReason("a")).isNull();
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that an addon whose {@code client} is {@code required} needs a restart to change from the start, also on a
     * dedicated server.
     *
     * @param loader the test loader
     */
    @Test
    void aRequiredAddonIsAlwaysRestartRequired(TestModLoader loader) throws Exception {
        var json = """
                {"id": "a", "version": "1.0.0", "reloadable": true, "client": "required"}
                """;
        TridentTest.jar(loader, "a.jar", json, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"))));
        TridentTest.bootstrap(loader);

        assertThat(AddonRegistries.restartRequiredReason("a")).isEqualTo(AddonRegistries.REQUIRED_ON_CLIENTS);

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var reload = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(reload.success()).isFalse();
            assertThat(reload.messages().getLast()).isEqualTo("Addon a needs a restart to change: " + AddonRegistries.REQUIRED_ON_CLIENTS + "!");
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a hotswap and a reload that change a client class are refused before anything changes, also when
     * the addon has no {@code @Addon.Client} method, and that a change that leaves the client classes as they are
     * goes through.
     *
     * @param loader the test loader
     */
    @Test
    void aChangeOfAClientClassIsRefused(TestModLoader loader) throws Exception {
        loader.dedicatedServer(false);
        var json = """
                {"id": "a", "version": "1.0.0", "reloadable": true, "client": "optional"}
                """;
        var before = AddonReloaderTest.withClientClasses(TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.client.Screen", CLIENT_SCREEN.formatted("old"))), "a.client.Screen");
        var after = AddonReloaderTest.withClientClasses(TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.client.Screen", CLIENT_SCREEN.formatted("new"))), "a.client.Screen");
        TridentTest.jar(loader, "a.jar", json, before);
        TridentTest.bootstrap(loader);
        AtlantisClient.start(new ClientDelegate() {});
        TridentTest.jar(loader, "a.jar", json, after);

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var hotswap = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);
            var reload = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(List.of(hotswap, reload)).allSatisfy(result -> {
                assertThat(result.success()).isFalse();
                assertThat(result.messages().getLast()).isEqualTo("Cannot change addon a: it changes the client classes a.client.Screen, which need a restart of the game!");
            });
            assertThat(loader.classSourceUpdates()).as("generations that the class loader got").containsExactly(Trident.container("a"));
            assertThat(CALLS).containsExactly("a.setup");

            TridentTest.jar(loader, "a.jar", json, before);
            var unchanged = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);

            assertThat(unchanged.success()).as(String.join("\n", unchanged.messages())).isTrue();
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that on a client, a load at runtime of an addon with an {@code @Addon.Client} method is refused, because
     * the client part runs only when the game starts.
     *
     * @param loader the test loader
     */
    @Test
    void aClientPartCannotLoadAtRuntimeOnAClient(TestModLoader loader) throws Exception {
        loader.dedicatedServer(false);
        TridentTest.bootstrap(loader);
        AtlantisClient.start(new ClientDelegate() {});
        var entries = AddonReloaderTest.withClientClasses(TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.client.Hud", CLIENT_HUD)), "a.client.Hud");
        var jar = TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, entries);

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var load = AddonReloader.load(jar).get(30, TimeUnit.SECONDS);

            assertThat(load.success()).isFalse();
            assertThat(load.messages().getLast()).isEqualTo("Cannot load addon a: it has a client part, which runs only when the game starts, so a load needs a restart of the game!");
            assertThat(Trident.isLoaded("a")).isFalse();
            assertThat(CALLS).isEmpty();
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that on a client, a reinitialize and a reload of a server-only addon are refused when the client part of a
     * dependent ran, because the teardown of the dependent would drop its client listeners, and that the message names
     * the dependent.
     *
     * @param loader the test loader
     */
    @Test
    void aDependentsClientPartBlocksAReinitialize(TestModLoader loader) throws Exception {
        loader.dedicatedServer(false);
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "b.Main", MAIN.formatted("b"), "b.client.Hud", CLIENT_HUD.replace("package a.client;", "package b.client;").replace("\"a.client\"", "\"b.client\"")));
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """, only(classes, "a/"));
        TridentTest.jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0", "reloadable": true, "client": "optional", "depends": {"a": "*"}}
                """, AddonReloaderTest.withClientClasses(only(classes, "b/"), "b.client.Hud"));
        TridentTest.bootstrap(loader);
        AtlantisClient.start(new ClientDelegate() {});

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var reinit = AddonReloader.reinit("a", false).get(30, TimeUnit.SECONDS);
            var reload = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(reinit.success()).isFalse();
            assertThat(reinit.messages().getLast()).isEqualTo("Cannot reinitialize addon a: the client part of b ran on this client, so a change needs a restart of the game!");
            assertThat(reload.success()).isFalse();
            assertThat(reload.messages().getLast()).isEqualTo("Cannot reload addon a: the client part of b ran on this client, so a change needs a restart of the game!");
            assertThat(CALLS).containsExactly("a.setup", "b.setup", "b.client");
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a hotswap and a reload whose new generation has another {@code client} value are refused, because the
     * client part of an addon changes only with a restart.
     *
     * @param loader the test loader
     */
    @Test
    void aChangeOfTheClientValueNeedsARestart(TestModLoader loader) throws Exception {
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a")));
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """, classes);
        TridentTest.bootstrap(loader);
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "reloadable": true, "client": "optional"}
                """, classes);

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var hotswap = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);
            var reload = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            var refusal = "its client value changes from none to optional, which needs a restart!";
            assertThat(hotswap.success()).isFalse();
            assertThat(hotswap.messages().getLast()).isEqualTo("Cannot hotswap addon a: " + refusal);
            assertThat(reload.success()).isFalse();
            assertThat(reload.messages().getLast()).isEqualTo("Cannot reload addon a: " + refusal);
            assertThat(CALLS).containsExactly("a.setup");
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a load after an unload is refused if the new file has another {@code client} value, as a reload is,
     * and that the addon loads again with the old value.
     *
     * @param loader the test loader
     */
    @Test
    void aLoadAfterAnUnloadKeepsTheClientValue(TestModLoader loader) throws Exception {
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a")));
        var json = """
                {"id": "a", "version": "1.0.0"}
                """;
        TridentTest.jar(loader, "a.jar", json, classes);
        TridentTest.bootstrap(loader);

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var unloaded = AddonReloader.unload("a").get(30, TimeUnit.SECONDS);
            assertThat(unloaded.success()).as(String.join("\n", unloaded.messages())).isTrue();

            var changed = TridentTest.jar(loader, "a.jar", """
                    {"id": "a", "version": "1.0.0", "client": "optional"}
                    """, classes);
            var refused = AddonReloader.load(changed).get(30, TimeUnit.SECONDS);
            assertThat(refused.success()).isFalse();
            assertThat(refused.messages().getLast()).isEqualTo("Cannot load addon a: its client value changes from none to optional, which needs a restart!");
            assertThat(Trident.isLoaded("a")).isFalse();

            var loaded = AddonReloader.load(TridentTest.jar(loader, "a.jar", json, classes)).get(30, TimeUnit.SECONDS);
            assertThat(loaded.success()).as(String.join("\n", loaded.messages())).isTrue();
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a dev addon that the discovery skipped, here because of a missing dependency, loads by its ID after
     * its author fixed it, and that the refusal before the fix names the problem.
     *
     * @param loader the test loader
     */
    @Test
    void aSkippedDevAddonLoadsAfterItsFix(TestModLoader loader) throws Exception {
        var root = Files.createDirectories(loader.configDir().resolve("dev-addon"));
        Files.writeString(root.resolve(AddonMetadata.FILE_NAME), """
                {"id": "dev", "version": "1.0.0", "depends": {"missing": "*"}}
                """);
        Files.createDirectories(root.resolve("dev"));
        Files.write(root.resolve("dev/Main.class"), TridentTest.compile(Map.of("dev.Main", MAIN.formatted("dev"))).get("dev/Main.class"));
        System.setProperty(Trident.DEV_PROPERTY, root.toString());
        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            TridentTest.bootstrap(loader);
            assertThat(Trident.isLoaded("dev")).isFalse();
            assertThat(AddonReloader.unloadedDevAddons()).containsExactly("dev");

            var refused = AddonReloader.loadDev("dev").get(30, TimeUnit.SECONDS);
            assertThat(refused.messages()).containsExactly("Cannot load addon dev: it depends on missing * which is not installed!");

            Files.writeString(root.resolve(AddonMetadata.FILE_NAME), """
                    {"id": "dev", "version": "1.0.1"}
                    """);
            var loaded = AddonReloader.loadDev("dev").get(30, TimeUnit.SECONDS);

            assertThat(loaded.success()).as(String.join("\n", loaded.messages())).isTrue();
            assertThat(CALLS).containsExactly("dev.setup");
            assertThat(AddonReloader.unloadedDevAddons()).isEmpty();

            Files.writeString(root.resolve(AddonMetadata.FILE_NAME), """
                    {"id": "other", "version": "1.0.1"}
                    """);
            var twice = AddonReloader.loadDev("other").get(30, TimeUnit.SECONDS);
            assertThat(twice.messages()).containsExactly("Addon other is not an unloaded dev addon!");
        } finally {
            System.clearProperty(Trident.DEV_PROPERTY);
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a dev addon that is one jar, as in a production run, loads by its ID after the discovery skipped it,
     * and again after an unload.
     *
     * @param loader the test loader
     */
    @Test
    void aSkippedDevJarLoadsAfterItsFix(TestModLoader loader) throws Exception {
        var classes = TridentTest.compile(Map.of("dev.Main", MAIN.formatted("dev")));
        var folder = TridentTest.jar(loader, "dev.jar", """
                {"id": "dev", "version": "1.0.0", "atlantis": "<1.0.0"}
                """, classes);
        var jar = Files.move(folder, loader.configDir().resolve("dev-build.jar"));
        System.setProperty(Trident.DEV_PROPERTY, jar.toString());
        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            TridentTest.bootstrap(loader);
            assertThat(Trident.isLoaded("dev")).isFalse();
            Files.move(TridentTest.jar(loader, "dev.jar", """
                    {"id": "dev", "version": "1.0.0"}
                    """, classes), jar, StandardCopyOption.REPLACE_EXISTING);

            var loaded = AddonReloader.loadDev("dev").get(30, TimeUnit.SECONDS);
            assertThat(loaded.success()).as(String.join("\n", loaded.messages())).isTrue();

            var unloaded = AddonReloader.unload("dev").get(30, TimeUnit.SECONDS);
            assertThat(unloaded.success()).as(String.join("\n", unloaded.messages())).isTrue();

            var again = AddonReloader.loadDev("dev").get(30, TimeUnit.SECONDS);
            assertThat(again.success()).as(String.join("\n", again.messages())).isTrue();
        } finally {
            System.clearProperty(Trident.DEV_PROPERTY);
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a hotswap and a reload to a generation with a shared class that names the client API of Atlantis are
     * refused before anything changes, on a dedicated server and on a client: the old generation stays live, and a
     * later hotswap without the class works.
     *
     * @param dedicatedServer the side
     * @param loader the test loader
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aChangeToASharedClassThatNamesTheClientApiIsRefused(boolean dedicatedServer, TestModLoader loader) throws Exception {
        loader.dedicatedServer(dedicatedServer);
        var json = """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """;
        var before = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a")));
        TridentTest.jar(loader, "a.jar", json, before);
        TridentTest.bootstrap(loader);
        var live = Trident.container("a");
        TridentTest.jar(loader, "a.jar", json, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.Hud", CLIENT_API_USE)));

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var hotswap = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);
            var reload = AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(hotswap.success()).isFalse();
            assertThat(hotswap.messages()).containsExactly("Cannot hotswap addon a: " + CLIENT_API_PROBLEM + "!");
            assertThat(reload.success()).isFalse();
            assertThat(reload.messages()).containsExactly("Cannot reload addon a: " + CLIENT_API_PROBLEM + "!");
            assertThat(Trident.container("a")).isSameAs(live);
            assertThat(AddonReloader.state("a")).isEqualTo(AddonReloader.State.LOADED);
            assertThat(loader.classSourceUpdates()).as("generations that the class loader got").containsExactly(live);
            assertThat(CALLS).containsExactly("a.setup");

            TridentTest.jar(loader, "a.jar", json, before);
            var clean = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);

            assertThat(clean.success()).as(String.join("\n", clean.messages())).isTrue();
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a load of a jar with a shared class that names the client API of Atlantis is refused, and that the
     * addon does not load.
     *
     * @param loader the test loader
     */
    @Test
    void aLoadOfASharedClassThatNamesTheClientApiIsRefused(TestModLoader loader) throws Exception {
        TridentTest.bootstrap(loader);
        var jar = TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.Hud", CLIENT_API_USE)));

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var load = AddonReloader.load(jar).get(30, TimeUnit.SECONDS);

            assertThat(load.success()).isFalse();
            assertThat(load.messages()).containsExactly("Cannot load addon a: " + CLIENT_API_PROBLEM + "!");
            assertThat(Trident.isLoaded("a")).isFalse();
            assertThat(CALLS).isEmpty();
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks a dev addon whose compile adds a shared class that names the client API of Atlantis: a hotswap, which the
     * watcher also runs, is refused, and so is a load after an unload.
     *
     * @param loader the test loader
     */
    @Test
    void aDevAddonWithASharedClassThatNamesTheClientApiIsRefused(TestModLoader loader) throws Exception {
        var root = Files.createDirectories(loader.configDir().resolve("dev-addon"));
        Files.writeString(root.resolve(AddonMetadata.FILE_NAME), """
                {"id": "a", "version": "1.0.0"}
                """);
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.Hud", CLIENT_API_USE));
        Files.createDirectories(root.resolve("a"));
        Files.write(root.resolve("a/Main.class"), classes.get("a/Main.class"));
        System.setProperty(Trident.DEV_PROPERTY, root.toString());
        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            TridentTest.bootstrap(loader);
            var live = Trident.container("a");
            Files.write(root.resolve("a/Hud.class"), classes.get("a/Hud.class"));

            var hotswap = AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS);
            assertThat(hotswap.messages()).containsExactly("Cannot hotswap addon a: " + CLIENT_API_PROBLEM + "!");
            assertThat(Trident.container("a")).isSameAs(live);

            var unloaded = AddonReloader.unload("a").get(30, TimeUnit.SECONDS);
            assertThat(unloaded.success()).as(String.join("\n", unloaded.messages())).isTrue();

            var load = AddonReloader.loadDev("a").get(30, TimeUnit.SECONDS);
            assertThat(load.success()).isFalse();
            assertThat(load.messages()).containsExactly("Cannot load addon a: " + CLIENT_API_PROBLEM + "!");
            assertThat(Trident.isLoaded("a")).isFalse();
        } finally {
            System.clearProperty(Trident.DEV_PROPERTY);
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks a dev addon on a client whose compile adds a client class that its {@value AddonSource#CLIENT_CLASSES}
     * does not list yet: the refusal of a hotswap, a reload and a load tells how to update the list and that the game
     * must restart. With the updated list, each change is still refused until a restart.
     *
     * @param loader the test loader
     */
    @Test
    void anOldClientClassListNeedsAnUpdateAndARestart(TestModLoader loader) throws Exception {
        loader.dedicatedServer(false);
        var root = Files.createDirectories(loader.configDir().resolve("dev-addon"));
        Files.writeString(root.resolve(AddonMetadata.FILE_NAME), """
                {"id": "a", "version": "1.0.0", "reloadable": true, "client": "optional"}
                """);
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"), "a.Hud", CLIENT_API_USE));
        Files.createDirectories(root.resolve("a"));
        Files.write(root.resolve("a/Main.class"), classes.get("a/Main.class"));
        var list = root.resolve(AddonSource.CLIENT_CLASSES);
        Files.createDirectories(list.getParent());
        var problem = CLIENT_API_PROBLEM + ". If it is there already, run ./gradlew generateClientClasses to update META-INF/atlantis/client-classes.txt, then restart the game!";
        var restart = "Cannot change addon a: it changes the client classes a.Hud, which need a restart of the game!";
        System.setProperty(Trident.DEV_PROPERTY, root.toString());
        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            TridentTest.bootstrap(loader);
            var live = Trident.container("a");
            Files.write(root.resolve("a/Hud.class"), classes.get("a/Hud.class"));

            assertThat(AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS).messages()).containsExactly("Cannot hotswap addon a: " + problem);
            assertThat(AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS).messages()).containsExactly("Cannot reload addon a: " + problem);

            Files.writeString(list, "a.Hud\n");
            assertThat(AddonReloader.hotswap("a").get(30, TimeUnit.SECONDS).messages()).containsExactly(restart);
            assertThat(AddonReloader.reload("a", false).get(30, TimeUnit.SECONDS).messages()).containsExactly(restart);
            assertThat(Trident.container("a")).isSameAs(live);
            assertThat(CALLS).containsExactly("a.setup");

            var unloaded = AddonReloader.unload("a").get(30, TimeUnit.SECONDS);
            assertThat(unloaded.success()).as(String.join("\n", unloaded.messages())).isTrue();

            Files.delete(list);
            assertThat(AddonReloader.loadDev("a").get(30, TimeUnit.SECONDS).messages()).containsExactly("Cannot load addon a: " + problem);

            Files.writeString(list, "a.Hud\n");
            assertThat(AddonReloader.loadDev("a").get(30, TimeUnit.SECONDS).messages()).containsExactly(restart);
            assertThat(Trident.isLoaded("a")).isFalse();
        } finally {
            System.clearProperty(Trident.DEV_PROPERTY);
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Adds a {@value AddonSource#CLIENT_CLASSES} that lists the client classes to the entries of an addon.
     *
     * @param entries a map from each entry name to its bytes
     * @param clientClasses the binary names of the client classes
     * @return a new map with the entries and the list
     */
    private static Map<String, byte[]> withClientClasses(Map<String, byte[]> entries, String... clientClasses) {
        var copy = new HashMap<>(entries);
        copy.put(AddonSource.CLIENT_CLASSES, (String.join("\n", clientClasses) + "\n").getBytes(StandardCharsets.UTF_8));
        return copy;
    }

    /**
     * Gets the class files whose path starts with the prefix.
     *
     * @param classes a map from each class file path to its bytes
     * @param prefix the path prefix, such as {@code a/}
     * @return a new map with only the matching class files
     */
    private static Map<String, byte[]> only(Map<String, byte[]> classes, String prefix) {
        var filtered = new HashMap<String, byte[]>();
        classes.forEach((path, bytes) -> {
            if (path.startsWith(prefix)) {
                filtered.put(path, bytes);
            }
        });
        return filtered;
    }
}
