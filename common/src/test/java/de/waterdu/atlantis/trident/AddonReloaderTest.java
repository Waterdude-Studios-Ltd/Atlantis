package de.waterdu.atlantis.trident;

import com.mojang.brigadier.CommandDispatcher;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
            import de.waterdu.atlantis.trident.AddonReloaderTest;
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
            import de.waterdu.atlantis.trident.AddonReloaderTest;

            @Addon
            public class Main {
                @Addon.Setup
                static void setup() {
                    AddonReloaderTest.CALLS.add("a.setup");
                    Synced.perPlayer("a", "points", %s.class, %s);
                }
            }
            """;

    private static final String PING = """
            package a;

            import de.waterdu.atlantis.network.AddonMessage;

            public record Ping(%s) implements AddonMessage {
            }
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

            var loaded = AddonReloader.load(jar).get(30, TimeUnit.SECONDS);
            assertThat(loaded.success()).as(String.join("\n", loaded.messages())).isTrue();
            assertThat(CALLS).containsExactly("b.teardown", "b.setup");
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
        } finally {
            System.clearProperty("atlantis.test.fail.a");
        }

        CALLS.clear();

        var fixed = AddonReloader.reinit("a", false).get(30, TimeUnit.SECONDS);

        assertThat(fixed.success()).as(String.join("\n", fixed.messages())).isTrue();
        assertThat(CALLS).containsSubsequence("a.setup", "b.setup", "b.restore:b.state");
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
        var refusal = "the messages or synced values of a changed; restart the server";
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
        var refusal = "the messages or synced values of a changed; restart the server";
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
