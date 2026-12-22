package de.waterdu.atlantis.gametest.cobblemon;

import de.waterdu.atlantis.gametest.AtlantisGameTests;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.TestFunction;

import java.util.Collection;
import java.util.List;

/**
 * The {@code fabric-gametest} entrypoint of the Cobblemon integration. Only the {@code runCobblemonGameTest} task loads
 * it, together with the real Cobblemon.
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
                CobblemonStorageGameTest.class
        ));
    }
}
