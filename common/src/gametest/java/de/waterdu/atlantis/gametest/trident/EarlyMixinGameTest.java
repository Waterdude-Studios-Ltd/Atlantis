package de.waterdu.atlantis.gametest.trident;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.trident.Trident;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;

import java.util.Arrays;

/**
 * Tests that addon mixins apply to classes that load before mods are constructed, such as
 * {@code net.minecraft.server.Bootstrap}. The GameTest runs of both loaders start with two fixture addons:
 * <ul>
 *     <li>{@value #EARLY_ID}, the dev addon of {@code atlantis.trident.dev}. Its mixin sets {@value #EARLY_MIXIN} at
 *     the head of {@code Bootstrap.bootStrap()}, and its mixin config plugin sets {@value #EARLY_PLUGIN}. Its second
 *     mixin config has a parent that the addon does not list, and adds a handler to {@value #LATE_TARGET}. Its message
 *     record {@code EarlyPing} serves the network GameTests.</li>
 *     <li>{@value #REFUSED_ID}, a jar in {@code config/atlantis/trident} whose Atlantis range Trident refuses. Its mixin
 *     would set {@value #REFUSED_MIXIN} in the same place.</li>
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
        var target = Class.forName(LATE_TARGET, false, MinecraftServer.class.getClassLoader());
        var handled = Arrays.stream(target.getDeclaredMethods()).anyMatch(method -> method.getName().contains(LATE_HANDLER));
        helper.assertTrue(handled, "the late mixin config of the early fixture addon did not apply to " + LATE_TARGET);
        helper.succeed();
    }
}
