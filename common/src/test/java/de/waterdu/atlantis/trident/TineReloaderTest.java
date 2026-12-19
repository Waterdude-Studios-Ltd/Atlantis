package de.waterdu.atlantis.trident;

import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.network.internal.TineSchemas;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.server.MinecraftServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link TineReloader} tears Tines down and sets them up again, and refuses changes that it must not make.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
public class TineReloaderTest {

    public static final List<String> CALLS = Collections.synchronizedList(new ArrayList<>());

    private static final String MAIN = """
            package %1$s;

            import com.google.gson.JsonElement;
            import com.google.gson.JsonPrimitive;
            import de.waterdu.atlantis.mod.Mods;
            import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
            import de.waterdu.atlantis.trident.Tine;
            import de.waterdu.atlantis.trident.TineReloaderTest;
            import net.minecraft.world.InteractionResult;

            @Tine
            public class Main {
                @Tine.Barb
                static void barb() {
                    TineReloaderTest.CALLS.add("%1$s.barb");
                    if (Boolean.getBoolean("atlantis.test.fail.%1$s")) {
                        throw new IllegalStateException("broken");
                    }
                    Mods.modLoader().event(UEvent.SERVER_TICK_POST).listen(payload -> InteractionResult.PASS);
                }

                @Tine.Unbarb
                static void unbarb() {
                    TineReloaderTest.CALLS.add("%1$s.unbarb");
                }

                @Tine.Persist
                static JsonElement persist() {
                    return new JsonPrimitive("%1$s.state");
                }

                @Tine.Restore
                static void restore(JsonElement state) {
                    TineReloaderTest.CALLS.add("%1$s.restore:" + state.getAsString());
                }
            }
            """;

    private static final String SYNCED_MAIN = """
            package a;

            import de.waterdu.atlantis.network.Synced;
            import de.waterdu.atlantis.trident.Tine;
            import de.waterdu.atlantis.trident.TineReloaderTest;

            @Tine
            public class Main {
                @Tine.Barb
                static void barb() {
                    TineReloaderTest.CALLS.add("a.barb");
                    Synced.perPlayer("a", "points", %s.class, %s);
                }
            }
            """;

    private static final String PING = """
            package a;

            import de.waterdu.atlantis.network.TineMessage;

            public record Ping(%s) implements TineMessage {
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
     * Checks that a reinitialize saves the state, calls the unbarb, removes the listeners, calls the barb again and
     * restores the state, so the Tine has the same number of listeners as before.
     *
     * @param loader the test loader
     */
    @Test
    void reinitTearsDownAndSetsUpAgain(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"))));
        TridentTest.bootstrap(loader);
        assertThat(CALLS).containsExactly("a.barb");
        assertThat(ListenerEvent.countAllOwnedBy("a")).isEqualTo(1);

        var result = TineReloader.reinit("a", false).get(30, TimeUnit.SECONDS);

        assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
        assertThat(CALLS).containsExactly("a.barb", "a.unbarb", "a.barb", "a.restore:a.state");
        assertThat(ListenerEvent.countAllOwnedBy("a")).isEqualTo(1);
        assertThat(TineReloader.state("a")).isEqualTo(TineReloader.State.LOADED);
        assertThat(TineReloader.lastResult("a")).isEqualTo(result);
    }

    /**
     * Checks that a reinitialize also tears down the dependents first and sets them up after the Tine.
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

        var result = TineReloader.reinit("a", false).get(30, TimeUnit.SECONDS);

        assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
        assertThat(CALLS).containsExactly("b.unbarb", "a.unbarb", "a.barb", "a.restore:a.state", "b.barb", "b.restore:b.state");
    }

    /**
     * Checks that a Tine that is not {@code reloadable} is only reinitialized with {@code force}.
     *
     * @param loader the test loader
     */
    @Test
    void refusesTinesThatAreNotReloadable(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"))));
        TridentTest.bootstrap(loader);

        var refused = TineReloader.reinit("a", false).get(30, TimeUnit.SECONDS);
        assertThat(refused.success()).isFalse();
        assertThat(refused.messages().getLast()).contains("not reloadable");
        assertThat(CALLS).containsExactly("a.barb");

        var forced = TineReloader.reinit("a", true).get(30, TimeUnit.SECONDS);
        assertThat(forced.success()).as(String.join("\n", forced.messages())).isTrue();
    }

    /**
     * Checks that changes to unknown Tines and code changes while hotswap is off are refused.
     *
     * @param loader the test loader
     */
    @Test
    void refusesUnknownTinesAndHotswapWhenOff(TestModLoader loader) throws Exception {
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """, TridentTest.compile(Map.of("a.Main", MAIN.formatted("a"))));
        TridentTest.bootstrap(loader);

        assertThat(TineReloader.reinit("x", false).get(30, TimeUnit.SECONDS).messages().getLast()).contains("not loaded");
        assertThat(TineReloader.hotswap("a").get(30, TimeUnit.SECONDS).messages().getLast()).contains("Hotswap is off");
        assertThat(TineReloader.reload("a", false).get(30, TimeUnit.SECONDS).messages().getLast()).contains("Hotswap is off");
        assertThat(TineReloader.unload("a").get(30, TimeUnit.SECONDS).messages().getLast()).contains("Hotswap is off");
        assertThat(CALLS).containsExactly("a.barb");
    }

    /**
     * Checks that an unload tears the Tine down and removes it, that it is refused while a dependent is loaded, and
     * that the Tine can be loaded again.
     *
     * @param loader the test loader
     */
    @Test
    void unloadsTines(TestModLoader loader) throws Exception {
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
            var refused = TineReloader.unload("a").get(30, TimeUnit.SECONDS);
            assertThat(refused.success()).isFalse();
            assertThat(refused.messages().getLast()).contains("depend on it");

            var result = TineReloader.unload("b").get(30, TimeUnit.SECONDS);
            assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
            assertThat(CALLS).containsExactly("b.unbarb");
            assertThat(Trident.isLoaded("b")).isFalse();
            assertThat(ListenerEvent.countAllOwnedBy("b")).isZero();
            assertThat(TineReloader.state("b")).isEqualTo(TineReloader.State.UNLOADED);

            var loaded = TineReloader.load(jar).get(30, TimeUnit.SECONDS);
            assertThat(loaded.success()).as(String.join("\n", loaded.messages())).isTrue();
            assertThat(CALLS).containsExactly("b.unbarb", "b.barb");
            assertThat(Trident.container("b")).isNotNull().satisfies(container -> assertThat(container.generation()).isEqualTo(2));
            assertThat(ListenerEvent.countAllOwnedBy("b")).isEqualTo(1);
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a Tine whose dependency failed to set up stays torn down, and that it keeps its persisted state for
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
            var failed = TineReloader.reinit("a", false).get(30, TimeUnit.SECONDS);
            assertThat(failed.success()).isFalse();
            assertThat(TineReloader.state("b")).isEqualTo(TineReloader.State.FAILED);
            assertThat(CALLS).doesNotContain("b.barb");
        } finally {
            System.clearProperty("atlantis.test.fail.a");
        }

        CALLS.clear();

        var fixed = TineReloader.reinit("a", false).get(30, TimeUnit.SECONDS);

        assertThat(fixed.success()).as(String.join("\n", fixed.messages())).isTrue();
        assertThat(CALLS).containsSubsequence("a.barb", "b.barb", "b.restore:b.state");
    }

    /**
     * Checks that a hotswap finds the jar of a Tine after it was replaced by a jar with another file name.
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
            var result = TineReloader.hotswap("a").get(30, TimeUnit.SECONDS);

            assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a hotswap moves a Tine to a {@code *.tine} file that comes first, here next to its {@code *.jar} file
     * in the same folder, as discovery would.
     *
     * @param loader the test loader
     */
    @Test
    void aHotswapMovesToATineFileThatComesFirst(TestModLoader loader) throws Exception {
        var classes = TridentTest.compile(Map.of("a.Main", MAIN.formatted("a")));
        var json = """
                {"id": "a", "version": "1.0.0", "reloadable": true}
                """;
        var jar = TridentTest.jar(loader, "a.jar", json, classes);
        TridentTest.bootstrap(loader);
        var tine = TridentTest.jar(loader, "a.tine", json, classes);

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            assertThat(Trident.container("a")).isNotNull().satisfies(container -> assertThat(container.paths()).containsExactly(jar));

            var result = TineReloader.hotswap("a").get(30, TimeUnit.SECONDS);

            assertThat(result.success()).as(String.join("\n", result.messages())).isTrue();
            assertThat(Trident.container("a")).isNotNull().satisfies(container -> assertThat(container.paths()).containsExactly(tine));
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a hotswap, a reload and a load after an unload are refused before anything changes when they would
     * change the schema hash of the messages of the Tine, and that the same changes go through when the messages stay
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
        var hash = TineSchemas.current().get("a");
        var refusal = "the messages or synced values of a changed; restart the server";
        TridentTest.jar(loader, "a.jar", json, changed);

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var hotswap = TineReloader.hotswap("a").get(30, TimeUnit.SECONDS);
            var reload = TineReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(hash).isNotNull();
            assertThat(hotswap.success()).isFalse();
            assertThat(hotswap.messages().getLast()).isEqualTo("Cannot hotswap Tine a: " + refusal);
            assertThat(reload.success()).isFalse();
            assertThat(reload.messages().getLast()).isEqualTo("Cannot reload Tine a: " + refusal);
            assertThat(CALLS).containsExactly("a.barb");
            assertThat(TineSchemas.current().get("a")).isEqualTo(hash);

            TridentTest.jar(loader, "a.jar", json, same);
            var unchanged = TineReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(unchanged.success()).as(String.join("\n", unchanged.messages())).isTrue();
            assertThat(TineSchemas.current().get("a")).isEqualTo(hash);

            var unload = TineReloader.unload("a").get(30, TimeUnit.SECONDS);
            var jar = TridentTest.jar(loader, "a.jar", json, changed);
            var load = TineReloader.load(jar).get(30, TimeUnit.SECONDS);

            assertThat(unload.success()).as(String.join("\n", unload.messages())).isTrue();
            assertThat(load.success()).isFalse();
            assertThat(load.messages().getLast()).isEqualTo("Cannot load Tine a: " + refusal);
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
    }

    /**
     * Checks that a hotswap, reload or load that changes the synced values of a Tine is refused before anything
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
        var hash = TineSchemas.current().get("a");
        var refusal = "the messages or synced values of a changed; restart the server";
        TridentTest.jar(loader, "a.jar", json, changed);

        System.setProperty("atlantis.trident.hotswap.enabled", "true");
        try {
            var hotswap = TineReloader.hotswap("a").get(30, TimeUnit.SECONDS);
            var reload = TineReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(hash).isNotNull();
            assertThat(TineSchemas.syncedValues("a")).containsOnlyKeys("points");
            assertThat(hotswap.success()).isFalse();
            assertThat(hotswap.messages().getLast()).isEqualTo("Cannot hotswap Tine a: " + refusal);
            assertThat(reload.success()).isFalse();
            assertThat(reload.messages().getLast()).isEqualTo("Cannot reload Tine a: " + refusal);
            assertThat(CALLS).containsExactly("a.barb");

            TridentTest.jar(loader, "a.jar", json, same);
            var unchanged = TineReloader.reload("a", false).get(30, TimeUnit.SECONDS);

            assertThat(unchanged.success()).as(String.join("\n", unchanged.messages())).isTrue();
            assertThat(CALLS).containsExactly("a.barb", "a.barb");
            assertThat(TineSchemas.current().get("a")).isEqualTo(hash);
            assertThat(TineRegistries.ownedRegistrations("a")).containsEntry(TineRegistries.SYNCED, 1);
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

        var pending = TineReloader.reinit("a", false);
        Thread.sleep(200);
        assertThat(pending).isNotDone();

        TineReloader.onServerStopped();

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
