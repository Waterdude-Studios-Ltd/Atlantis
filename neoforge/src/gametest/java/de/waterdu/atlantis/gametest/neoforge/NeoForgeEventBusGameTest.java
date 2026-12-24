package de.waterdu.atlantis.gametest.neoforge;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEventBus;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.registries.RegisterEvent;

/**
 * Tests which listeners of an addon stay when its setup fails.
 */
public final class NeoForgeEventBusGameTest {

    private static final String ADDON = "atlantis_test_bus";

    /**
     * Prevents instantiation.
     */
    private NeoForgeEventBusGameTest() {}

    /**
     * Checks that a listener of the mod bus, which registers blocks and items, counts as content that a world can hold,
     * so the addon needs a restart for a reload or unload, and that a listener of the game bus does not.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest
    @SuppressWarnings("unchecked")
    public static void aModBusListenerIsContent(GameTestHelper helper) {
        var gameBus = (UEventBus<?, Object>) Mods.modLoader().eventBus();
        var modBus = (UEventBus<?, Object>) Mods.modLoader().modEventBus();
        try {
            AddonOwnership.runAs(ADDON, () -> gameBus.listen((Class) ServerTickEvent.Post.class, event -> {}));
            helper.assertFalse(AddonContext.of(ADDON).hasContent(), "a listener of the game bus counts as content");
            helper.assertTrue(AddonRegistries.restartRequiredReason(ADDON) == null, "a listener of the game bus needs a restart");

            AddonOwnership.runAs(ADDON, () -> modBus.listen((Class) RegisterEvent.class, event -> {}));
            helper.assertTrue(AddonContext.of(ADDON).hasContent(), "a listener of the mod bus does not count as content");
            helper.assertTrue(AddonRegistries.restartRequiredReason(ADDON) != null, "a listener of the mod bus needs no restart");
        } finally {
            var context = AddonContext.detach(ADDON);
            if (context != null) {
                context.teardown();
            }
        }

        helper.succeed();
    }
}
