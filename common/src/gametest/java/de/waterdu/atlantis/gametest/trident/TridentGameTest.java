package de.waterdu.atlantis.gametest.trident;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.lang.LangFile;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.addon.AddonSource;
import de.waterdu.atlantis.trident.reload.AddonLeakDetector;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.trident.reload.TridentInstrumentation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageRegistry;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.gametest.framework.GameTestHelper;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tests the runtime changes of {@link AddonReloader} on the fixture addon of {@link TridentFixture}. Each test loads
 * the fixture addon at runtime, and unloads it at the end. Each test has its own batch, so the tests run one after
 * another. The tests that change code check the documented refusal when the Atlantis agent is not loaded.
 */
public final class TridentGameTest {

    private static final String CLIENT_API_CLASS = "de.waterdu.tridentfixture.TridentFixtureHud";

    /**
     * Prevents instantiation.
     */
    private TridentGameTest() {}

    /**
     * Checks that a reinitialize gives the fixture addon the same number of listeners and commands again, and that
     * its command works afterwards.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_reinit", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void reinitRestoresRegistrations(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "v1").thenExecute(() -> fixture.assertRunning(1));
        fixture.change(sequence, "reinit", () -> AddonReloader.reinit(TridentFixture.ID, false), result -> {
            helper.assertTrue(result.success(), "the reinit failed: " + result.messages());
            fixture.assertRunning(1);
        });

        fixture.unload(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that a reload from v1 to v2 changes the behavior of the fixture addon when the agent can redefine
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
            return AddonReloader.reload(TridentFixture.ID, false);
        }, result -> {
            if (TridentInstrumentation.capabilities().canRedefine()) {
                helper.assertTrue(result.success(), "the reload failed: " + result.messages());
                fixture.assertRunning(2);
                helper.assertValueEqual(Objects.requireNonNull(Trident.container(TridentFixture.ID)).metadata().version(), "2.0.0", "version in addon.json");
            } else {
                TridentLogger.info("Trident GameTest: no agent, expecting the reload to be refused");
                helper.assertFalse(result.success(), "the reload succeeded without the agent: " + result.messages());
                helper.assertTrue(String.join("\n", result.messages()).contains("nothing was changed"), "the refusal does not say that nothing changed: " + result.messages());
                fixture.assertRunning(1);
                helper.assertValueEqual(Objects.requireNonNull(Trident.container(TridentFixture.ID)).metadata().version(), "1.0.0", "version in addon.json");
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
            return AddonReloader.reload(TridentFixture.ID, false);
        }, result -> {
            if (TridentInstrumentation.capabilities().canChangeSchema()) {
                TridentLogger.info("Trident GameTest: enhanced class redefinition is on, expecting the schema change to apply");
                helper.assertTrue(result.success(), "the schema change failed: " + result.messages());
                fixture.assertRunning(3);
            } else {
                helper.assertFalse(result.success(), "the schema change was not refused: " + result.messages());
                helper.assertTrue(String.join("\n", result.messages()).contains("nothing was changed"), "the refusal does not say that nothing changed: " + result.messages());
                fixture.assertRunning(1);
                helper.assertValueEqual(Objects.requireNonNull(Trident.container(TridentFixture.ID)).metadata().version(), "1.0.0", "version in addon.json");
            }
        });

        fixture.unload(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that an unload removes the fixture addon from Trident and from the loader's mod list, and removes its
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
            helper.assertTrue(Mods.modLoader().isModLoaded(TridentFixture.ID), "the loader does not report the loaded fixture addon");
            helper.assertTrue(fixture.commandNode().isPresent(), "/" + TridentFixture.COMMAND + " is not registered");
        });

        fixture.unload(sequence).thenExecute(() -> {
            fixture.assertGone();
            fixture.deleteJar();
        }).thenSucceed();
    }

    /**
     * Checks that no torn down generation of the fixture addon stays reachable after a reinitialize and an unload.
     * With the redefine strategy the classes stay loaded, so the leak detector only checks the contexts and the
     * captured objects.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_leak", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void teardownDoesNotLeak(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var sequence = fixture.unloadLeftover(helper.startSequence()).thenExecute(AddonLeakDetector::clearForTesting);
        fixture.load(sequence, "v1");
        fixture.change(sequence, "reinit", () -> AddonReloader.reinit(TridentFixture.ID, false), result -> helper.assertTrue(result.success(), "the reinit failed: " + result.messages()));
        fixture.unload(sequence).thenExecute(() -> helper.assertTrue(AddonLeakDetector.watchedCount() > 0, "the teardowns were not watched"));
        fixture.awaitNoLeaks(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that the page registry finds the page of the fixture addon after a load, gives the same cached keys until
     * the addon changes, reads the keys again after a reinitialize, and drops the page after an unload.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_pages", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void pageRegistryFollowsAddonChanges(GameTestHelper helper) {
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

        fixture.change(sequence, "reinit", () -> AddonReloader.reinit(TridentFixture.ID, false), result -> {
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

    /**
     * Checks that a load reads the lang file of the fixture addon, that a reload to v2 gives the new default text when
     * the agent can redefine classes, and that an unload removes the texts. Without the agent, it checks that the
     * reload is refused.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_lang", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void langFollowsAddonChanges(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "v1").thenExecute(() -> TridentGameTest.assertGreeting(helper, "Hello."));
        fixture.change(sequence, "reload to v2", () -> {
            fixture.install("v2");
            return AddonReloader.reload(TridentFixture.ID, false);
        }, result -> {
            if (TridentInstrumentation.capabilities().canRedefine()) {
                helper.assertTrue(result.success(), "the reload failed: " + result.messages());
                TridentGameTest.assertGreeting(helper, "Hello again.");
            } else {
                helper.assertFalse(result.success(), "the reload succeeded without the agent: " + result.messages());
            }
        });

        fixture.unload(sequence).thenExecute(() -> {
            helper.assertTrue(LangRegistry.message(TridentFixture.ID, TridentFixture.GREETING) == null, "the text is still served after the unload");
            helper.assertValueEqual(LangRegistry.countOwnedBy(TridentFixture.ID), 0, "texts after the unload");
            fixture.deleteJar();
        }).thenSucceed();
    }

    /**
     * Checks that a hotswap to a lang file that adds a text is refused with a message that names the lang file, and
     * that the old text is still served.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_lang_added", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void langAddedTextIsRefused(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "v1").thenExecute(() -> TridentGameTest.assertGreeting(helper, "Hello."));
        fixture.change(sequence, "hotswap to the added text", () -> {
            fixture.install("lang");
            return AddonReloader.hotswap(TridentFixture.ID);
        }, result -> {
            helper.assertFalse(result.success(), "the hotswap of an added text was not refused: " + result.messages());
            helper.assertTrue(String.join("\n", result.messages()).contains(LangFile.PATH), "the refusal does not name the lang file: " + result.messages());
            TridentGameTest.assertGreeting(helper, "Hello.");
        });

        fixture.unload(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that a hotswap and a reload to a generation with a shared class that names the client API of Atlantis are
     * refused with a message that names the class, that the first generation still runs and does not serve the class,
     * and that a load of that generation after an unload is refused too.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_client_api", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void sharedClientApiUseIsRefused(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "v1").thenExecute(() -> fixture.assertRunning(1));
        fixture.change(sequence, "hotswap to the use of the client API", () -> {
            fixture.install("clientapi");
            return AddonReloader.hotswap(TridentFixture.ID);
        }, result -> {
            TridentGameTest.assertClientApiRefusal(helper, result);
            fixture.assertRunning(1);
        });
        fixture.change(sequence, "reload to the use of the client API", () -> AddonReloader.reload(TridentFixture.ID, false), result -> {
            TridentGameTest.assertClientApiRefusal(helper, result);
            fixture.assertRunning(1);
        });

        fixture.unload(sequence);
        fixture.change(sequence, "load of the use of the client API", () -> AddonReloader.load(fixture.jar()), result -> {
            TridentGameTest.assertClientApiRefusal(helper, result);
            helper.assertFalse(Trident.isLoaded(TridentFixture.ID), "the fixture addon is loaded after the refused load");
        });

        sequence.thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that a change was refused because of the class {@link #CLIENT_API_CLASS}, and that no class loader of an
     * addon serves that class.
     *
     * @param helper the helper of the running test
     * @param result the result of the change
     */
    private static void assertClientApiRefusal(GameTestHelper helper, AddonReloader.Result result) {
        helper.assertFalse(result.success(), "the use of the client API was not refused: " + result.messages());
        helper.assertTrue(result.messages().getLast().contains(CLIENT_API_CLASS + " names "), "the refusal does not name the class: " + result.messages());
        helper.assertTrue(Trident.classLoader().getResource(AddonSource.entryName(CLIENT_API_CLASS)) == null, "the refused class is served");
    }

    /**
     * Checks that a load of an addon that was unloaded before is refused with a message that names the lang file when
     * its lang file adds a text, and that the addon stays unloaded.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_lang_load", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void langAddedTextIsRefusedOnLoadAfterUnload(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "v1");
        fixture.unload(sequence);
        fixture.change(sequence, "load of the added text", () -> {
            fixture.install("lang");
            return AddonReloader.load(fixture.jar());
        }, result -> {
            helper.assertFalse(result.success(), "the load of an added text was not refused: " + result.messages());
            helper.assertTrue(String.join("\n", result.messages()).contains(LangFile.PATH), "the refusal does not name the lang file: " + result.messages());
            helper.assertFalse(Trident.isLoaded(TridentFixture.ID), "the fixture addon is loaded after the refused load");
            helper.assertValueEqual(LangRegistry.countOwnedBy(TridentFixture.ID), 0, "texts after the refused load");
        });

        sequence.thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks the text {@value TridentFixture#GREETING} that the registry serves for the fixture addon.
     *
     * @param helper the helper of the running test
     * @param expected the text that the registry must serve
     */
    private static void assertGreeting(GameTestHelper helper, String expected) {
        var message = LangRegistry.message(TridentFixture.ID, TridentFixture.GREETING);
        helper.assertTrue(message != null, "the text " + TridentFixture.GREETING + " is not loaded");
        helper.assertValueEqual(Objects.requireNonNull(message).text(), expected, "text " + TridentFixture.GREETING);
    }
}
