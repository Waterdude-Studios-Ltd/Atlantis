package de.waterdu.atlantis.gametest.trident;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.trident.WorldGuard;
import net.minecraft.gametest.framework.GameTestHelper;

/**
 * Tests that a server with a skipped fixture addon opens its world while {@code trident_require_all_addons} is off,
 * which is the default, and that it would refuse with the setting on. {@code runRefusedWorldServer} checks a server
 * that refuses.
 */
public final class WorldGuardGameTest {

    /**
     * Prevents instantiation.
     */
    private WorldGuardGameTest() {}

    /**
     * Checks that the running server, whose world is open, knows the skipped fixture addon, and that only the setting
     * stops the next world.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void onlyTheSettingRefusesAWorld(GameTestHelper helper) {
        var refused = WorldGuard.problems().stream().filter(problem -> EarlyMixinGameTest.REFUSED_ID.equals(problem.id())).findFirst();

        helper.assertTrue(refused.isPresent(), "the skipped fixture addon does not count");
        helper.assertTrue(refused.get().reason().plain().startsWith("it requires Atlantis <1.0.0"), "the reason is " + refused.get().reason());
        helper.assertTrue(WorldGuard.beforeWorld() == null, "the world is refused with the setting off");

        System.setProperty(WorldGuard.PROPERTY, "true");
        try {
            helper.assertTrue(WorldGuard.beforeWorld() != null && WorldGuard.afterRegistries() != null, "the world is not refused with the setting on");
        } finally {
            System.clearProperty(WorldGuard.PROPERTY);
        }

        helper.succeed();
    }
}
