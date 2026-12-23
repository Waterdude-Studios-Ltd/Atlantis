package de.waterdu.atlantis.gametest.cobblemon;

import de.waterdu.atlantis.gametest.AtlantisGameTests;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.TestFunction;

import java.util.Collection;
import java.util.List;

/**
 * The GameTests of the Cobblemon integration. On Fabric it is the {@code fabric-gametest} entrypoint, which only the
 * {@code runCobblemonGameTest} task loads, together with the real Cobblemon. On NeoForge,
 * {@code NeoForgeCobblemonGameTests} uses it in {@code runCobblemonGameTestServer}.
 */
public final class AtlantisCobblemonGameTests {

    /**
     * Gets the test functions of the test classes in this package.
     *
     * @return the test functions
     */
    @GameTestGenerator
    public Collection<TestFunction> cobblemonTests() {
        return AtlantisGameTests.functions(List.of(
                CobblemonBattleGameTest.class,
                CobblemonEventGameTest.class,
                CobblemonItemTotalGameTest.class,
                CobblemonRefusedItemGameTest.class,
                CobblemonStorageGameTest.class
        ));
    }
}
