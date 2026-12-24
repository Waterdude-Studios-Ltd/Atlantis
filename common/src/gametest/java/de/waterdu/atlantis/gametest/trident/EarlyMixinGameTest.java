package de.waterdu.atlantis.gametest.trident;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * Tests that addon mixins apply to classes that load before mods are constructed, such as
 * {@code net.minecraft.server.Bootstrap}. The GameTest runs of both loaders start with these fixture addons:
 * <ul>
 *     <li>{@value #EARLY_ID}, the dev addon of {@code atlantis.trident.dev}. Its mixin sets {@value #EARLY_MIXIN} at
 *     the head of {@code Bootstrap.bootStrap()}, and its mixin config plugin sets {@value #EARLY_PLUGIN}. Its second
 *     mixin config has a parent that the addon does not list, and adds a handler to {@value #LATE_TARGET}. Its message
 *     record {@code EarlyPing} serves the network GameTests.</li>
 *     <li>{@value #REFUSED_ID}, a jar in {@code config/atlantis/trident} whose Atlantis range Trident refuses. Its mixin
 *     would set {@value #REFUSED_MIXIN} in the same place.</li>
 *     <li>{@value #LEFT_OUT_ID}, a jar in the same folder. Mixin cannot create any of its mixin configs but the last
 *     one, which adds a handler to {@value #LATE_TARGET}.</li>
 * </ul>
 */
public final class EarlyMixinGameTest {

    /**
     * The ID of the early fixture addon.
     */
    public static final String EARLY_ID = "trident_early";

    /**
     * The ID of the refused fixture addon.
     */
    public static final String REFUSED_ID = "trident_refused";

    /**
     * The system property that the mixin of the early fixture addon sets.
     */
    public static final String EARLY_MIXIN = "atlantis.test.early_mixin";

    /**
     * The system property that the mixin config plugin of the early fixture addon sets.
     */
    public static final String EARLY_PLUGIN = "atlantis.test.early_plugin";

    /**
     * The system property that the mixin of the refused fixture addon would set.
     */
    public static final String REFUSED_MIXIN = "atlantis.test.refused_mixin";

    /**
     * The class that the second mixin config of the early fixture addon targets. The GameTest server does not load it
     * by itself.
     */
    public static final String LATE_TARGET = "net.minecraft.server.dedicated.ServerWatchdog";

    /**
     * The name of the handler that the second mixin config of the early fixture addon adds to {@value #LATE_TARGET}.
     */
    public static final String LATE_HANDLER = "tridentEarly$markLate";

    /**
     * The ID of the fixture addon with mixin configs that Mixin cannot create.
     */
    public static final String LEFT_OUT_ID = "trident_leftout";

    /**
     * The name of the handler that the only good mixin config of the fixture addon {@value #LEFT_OUT_ID} adds to
     * {@value #LATE_TARGET}.
     */
    public static final String GOOD_HANDLER = "tridentLeftOut$markGood";

    /**
     * The system property that a mixin sets which the mixin config plugin of the early fixture addon declines.
     */
    public static final String DECLINED_MIXIN = "atlantis.test.early_declined";

    /**
     * Prevents instantiation.
     */
    private EarlyMixinGameTest() {}

    /**
     * Checks that the early fixture addon is loaded, that its mixin applied to {@code Bootstrap.bootStrap()}, and that
     * Mixin gave its mixin config plugin the calls of its config.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_early")
    public static void anEarlyMixinApplies(GameTestHelper helper) {
        helper.assertTrue(Trident.isLoaded(EARLY_ID), "the early fixture addon is not loaded");
        helper.assertTrue(Boolean.getBoolean(EARLY_MIXIN), "the mixin of the early fixture addon did not apply to Bootstrap.bootStrap()");
        helper.assertTrue(Boolean.getBoolean(EARLY_PLUGIN), "the mixin config plugin of the early fixture addon was not loaded");
        helper.succeed();
    }

    /**
     * Checks that the mixin that the mixin config plugin of the early fixture addon declines did not apply. On NeoForge,
     * the gate of Atlantis asks the plugin.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_early")
    public static void aMixinThatThePluginDeclinesDoesNotApply(GameTestHelper helper) {
        helper.assertFalse(Boolean.getBoolean(DECLINED_MIXIN), "the declined mixin applied to Bootstrap.bootStrap()");
        helper.succeed();
    }

    /**
     * Checks that Trident refused the refused fixture addon and that its mixin did not apply.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_early")
    public static void aRefusedAddonHasNoMixins(GameTestHelper helper) {
        helper.assertFalse(Trident.isLoaded(REFUSED_ID), "the refused fixture addon is loaded");
        helper.assertFalse(Boolean.getBoolean(REFUSED_MIXIN), "the mixin of the refused fixture addon applied to Bootstrap.bootStrap()");
        helper.succeed();
    }

    /**
     * Checks that the mixin config of the early fixture addon whose parent the addon does not list applies to a class
     * that loads after the game loaded. On NeoForge, the addon locator leaves this config to Trident, which adds it
     * after Mixin selected the early configs.
     *
     * @param helper the helper of the running test
     * @throws ClassNotFoundException if the target class cannot be found
     */
    @AtlantisGameTest(batch = "trident_early")
    public static void aLateMixinConfigApplies(GameTestHelper helper) throws ClassNotFoundException {
        helper.assertTrue(EarlyMixinGameTest.hasHandler(LATE_HANDLER), "the late mixin config of the early fixture addon did not apply to " + LATE_TARGET);
        helper.succeed();
    }

    /**
     * Checks that mixin configs that Mixin cannot create do not stop the launch: their addon is set up, and its good
     * config, which comes after them, applies. The log names the cause of a config that Mixin declines with only a
     * warning, and of a config with such a parent. Then checks that a hotswap to a version where every config is good
     * adds the configs that the launch left out.
     *
     * @param helper the helper of the running test
     * @throws ClassNotFoundException if the target class cannot be found
     * @throws IOException if the log cannot be read
     */
    @AtlantisGameTest(batch = "trident_leftout", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void configsThatMixinCannotCreateAreLeftOut(GameTestHelper helper) throws ClassNotFoundException, IOException {
        helper.assertTrue(AddonReloader.state(LEFT_OUT_ID) == AddonReloader.State.LOADED, "the fixture addon is " + AddonReloader.state(LEFT_OUT_ID));
        helper.assertTrue(EarlyMixinGameTest.hasHandler(GOOD_HANDLER), "the good mixin config did not apply to " + LATE_TARGET);

        var log = Files.readString(Path.of("logs/latest.log"), StandardCharsets.ISO_8859_1);
        helper.assertTrue(log.contains("Skipping mixin config trident_leftout_optional.mixins.json of addon trident_leftout, Mixin cannot create it: it needs a later Mixin"), "the log does not name the cause of the optional config");
        helper.assertTrue(log.contains("Skipping mixin config trident_leftout_orphan.mixins.json of addon trident_leftout, Mixin cannot create it: its parent needs a later Mixin"), "the log does not name the cause of the orphan config");

        var fixture = TridentFixture.create(helper, LEFT_OUT_ID);
        var sequence = helper.startSequence();
        fixture.change(sequence, "hotswap to the fixed configs", () -> {
            fixture.install("leftoutfixed", Mods.modLoader().configDir().resolve("atlantis/trident/trident-fixture-leftout.jar"));
            return AddonReloader.hotswap(LEFT_OUT_ID);
        }, result -> {
            helper.assertTrue(result.success(), "the hotswap failed: " + result.messages());
            for (var config : List.of("missing", "syntax", "level", "version", "child", "loop", "loop_end", "optional", "orphan")) {
                var name = "Added mixin config trident_leftout_" + config + ".mixins.json";
                helper.assertTrue(result.messages().stream().anyMatch(message -> message.startsWith(name)), "the hotswap did not add the config " + config + ": " + result.messages());
            }
        });

        sequence.thenSucceed();
    }

    /**
     * Checks if a mixin added a handler to {@value #LATE_TARGET}.
     *
     * @param handler the name of the handler
     * @return {@code true} if the class has the handler
     * @throws ClassNotFoundException if the target class cannot be found
     */
    private static boolean hasHandler(String handler) throws ClassNotFoundException {
        var target = Class.forName(LATE_TARGET, false, MinecraftServer.class.getClassLoader());
        return Arrays.stream(target.getDeclaredMethods()).anyMatch(method -> method.getName().contains(handler));
    }
}
