package de.waterdu.atlantis.trident;

import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.TestModLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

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
        assertThat(TineReloader.lastResult("a")).contains(result);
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
            assertThat(Trident.container("b")).hasValueSatisfying(container -> assertThat(container.generation()).isEqualTo(2));
            assertThat(ListenerEvent.countAllOwnedBy("b")).isEqualTo(1);
        } finally {
            System.clearProperty("atlantis.trident.hotswap.enabled");
        }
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
