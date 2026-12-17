package de.waterdu.atlantis.gametest.trident;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.trident.TineLeakDetector;
import de.waterdu.atlantis.trident.TineReloader;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentInstrumentation;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.ui.api.PageRegistry;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.gametest.framework.GameTestHelper;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tests the runtime changes of {@link TineReloader} on the fixture Tine of {@link TridentFixture}. Each test loads
 * the fixture Tine at runtime, and unloads it at the end. Each test has its own batch, so the tests run one after
 * another. The tests that change code check the documented refusal when the Atlantis agent is not loaded.
 */
public final class TridentGameTest {

    /**
     * Prevents instantiation.
     */
    private TridentGameTest() {}

    /**
     * Checks that a reinitialize gives the fixture Tine the same number of listeners and commands again, and that
     * its command works afterwards.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_reinit", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void reinitRestoresRegistrations(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "v1").thenExecute(() -> fixture.assertRunning(1));
        fixture.change(sequence, "reinit", () -> TineReloader.reinit(TridentFixture.ID, false), result -> {
            helper.assertTrue(result.success(), "the reinit failed: " + result.messages());
            fixture.assertRunning(1);
        });

        fixture.unload(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that a reload from v1 to v2 changes the behavior of the fixture Tine when the agent can redefine
     * classes. Without the agent, it checks that the reload is refused before anything changes, and that v1 still
     * runs.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_reload", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void reloadChangesBehavior(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "v1").thenExecute(() -> fixture.assertRunning(1));
        fixture.change(sequence, "reload to v2", () -> {
            fixture.install("v2");
            return TineReloader.reload(TridentFixture.ID, false);
        }, result -> {
            if (TridentInstrumentation.capabilities().canRedefine()) {
                helper.assertTrue(result.success(), "the reload failed: " + result.messages());
                fixture.assertRunning(2);
                helper.assertValueEqual(Objects.requireNonNull(Trident.container(TridentFixture.ID)).metadata().version(), "2.0.0", "version in tine.json");
            } else {
                TridentLogger.info("Trident GameTest: no agent, expecting the reload to be refused");
                helper.assertFalse(result.success(), "the reload succeeded without the agent: " + result.messages());
                helper.assertTrue(String.join("\n", result.messages()).contains("nothing was changed"), "the refusal does not say that nothing changed: " + result.messages());
                fixture.assertRunning(1);
                helper.assertValueEqual(Objects.requireNonNull(Trident.container(TridentFixture.ID)).metadata().version(), "1.0.0", "version in tine.json");
            }
        });

        fixture.unload(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that a reload that adds a method to a loaded class is refused when the JVM does not allow schema
     * changes, and that v1 still runs with all of its registrations. With the JetBrains Runtime and enhanced class
     * redefinition, the change is allowed, so the test checks that it applies.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_schema", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void refusedSchemaChangeKeepsOldCode(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "v1").thenExecute(() -> fixture.assertRunning(1));
        fixture.change(sequence, "reload to the schema change", () -> {
            fixture.install("schema");
            return TineReloader.reload(TridentFixture.ID, false);
        }, result -> {
            if (TridentInstrumentation.capabilities().canChangeSchema()) {
                TridentLogger.info("Trident GameTest: enhanced class redefinition is on, expecting the schema change to apply");
                helper.assertTrue(result.success(), "the schema change failed: " + result.messages());
                fixture.assertRunning(3);
            } else {
                helper.assertFalse(result.success(), "the schema change was not refused: " + result.messages());
                helper.assertTrue(String.join("\n", result.messages()).contains("nothing was changed"), "the refusal does not say that nothing changed: " + result.messages());
                fixture.assertRunning(1);
                helper.assertValueEqual(Objects.requireNonNull(Trident.container(TridentFixture.ID)).metadata().version(), "1.0.0", "version in tine.json");
            }
        });

        fixture.unload(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that an unload removes the fixture Tine from Trident and from the loader's mod list, and removes its
     * listeners and its command.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_unload", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void unloadClearsModLoaded(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "v1").thenExecute(() -> {
            fixture.assertRunning(1);
            helper.assertTrue(Mods.modLoader().isModLoaded(TridentFixture.ID), "the loader does not report the loaded fixture Tine");
            helper.assertTrue(fixture.commandNode().isPresent(), "/" + TridentFixture.COMMAND + " is not registered");
        });

        fixture.unload(sequence).thenExecute(() -> {
            fixture.assertGone();
            fixture.deleteJar();
        }).thenSucceed();
    }

    /**
     * Checks that no torn down generation of the fixture Tine stays reachable after a reinitialize and an unload.
     * With the redefine strategy the classes stay loaded, so the leak detector only checks the contexts and the
     * captured objects.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_leak", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void teardownDoesNotLeak(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var sequence = fixture.unloadLeftover(helper.startSequence()).thenExecute(TineLeakDetector::clearForTesting);
        fixture.load(sequence, "v1");
        fixture.change(sequence, "reinit", () -> TineReloader.reinit(TridentFixture.ID, false), result -> helper.assertTrue(result.success(), "the reinit failed: " + result.messages()));
        fixture.unload(sequence).thenExecute(() -> helper.assertTrue(TineLeakDetector.watchedCount() > 0, "the teardowns were not watched"));
        fixture.awaitNoLeaks(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that the page registry finds the page of the fixture Tine after a load, gives the same cached keys until
     * the Tine changes, reads the keys again after a reinitialize, and drops the page after an unload.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_pages", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void pageRegistryFollowsTineChanges(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var key = Key.<Page>of(TridentFixture.ID, "page");
        var cached = new AtomicReference<List<Key<Page>>>();
        var sequence = fixture.unloadLeftover(helper.startSequence())
                .thenExecute(() -> helper.assertFalse(PageRegistry.keys().contains(key), "the page is registered before the load"));
        fixture.load(sequence, "v1").thenExecute(() -> {
            var keys = PageRegistry.keys();
            helper.assertTrue(keys.contains(key), "the page is not registered after the load");
            helper.assertTrue(PageRegistry.keys() == keys, "the keys were not cached");
            var page = PageRegistry.get(key);
            helper.assertValueEqual(page == null ? null : page.getName(), "de.waterdu.tridentfixture.TridentFixturePage", "page class");
            cached.set(keys);
        });

        fixture.change(sequence, "reinit", () -> TineReloader.reinit(TridentFixture.ID, false), result -> {
            helper.assertTrue(result.success(), "the reinit failed: " + result.messages());
            helper.assertTrue(PageRegistry.keys() != cached.get(), "the cache was not cleared by the reinit");
            helper.assertTrue(PageRegistry.keys().contains(key), "the page is not registered after the reinit");
        });

        fixture.unload(sequence).thenExecute(() -> {
            helper.assertFalse(PageRegistry.keys().contains(key), "the page is still registered after the unload");
            helper.assertTrue(PageRegistry.get(key) == null, "the page class is still found after the unload");
            fixture.deleteJar();
        }).thenSucceed();
    }
}
