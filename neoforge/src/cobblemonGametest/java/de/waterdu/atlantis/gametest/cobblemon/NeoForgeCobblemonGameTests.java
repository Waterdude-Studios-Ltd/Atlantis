package de.waterdu.atlantis.gametest.cobblemon;

import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.TestFunction;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;

import java.util.Collection;

/**
 * The GameTest mod of the Cobblemon integration on NeoForge. Only the {@code runCobblemonGameTestServer} task loads it,
 * together with the real Cobblemon.
 */
@Mod(NeoForgeCobblemonGameTests.NAMESPACE)
public final class NeoForgeCobblemonGameTests {

    static final String NAMESPACE = "atlantis_cobblemon_test";

    /**
     * Registers {@link Generator} when NeoForge fires {@link RegisterGameTestsEvent}.
     *
     * @param modEventBus the event bus of the mod
     */
    public NeoForgeCobblemonGameTests(IEventBus modEventBus) {
        modEventBus.addListener(RegisterGameTestsEvent.class, event -> event.register(Generator.class));
    }

    /**
     * Gives NeoForge the GameTests of the Cobblemon integration, which both loaders share.
     */
    @GameTestHolder(NeoForgeCobblemonGameTests.NAMESPACE)
    public static final class Generator {

        /**
         * @return the test functions that {@link AtlantisCobblemonGameTests} gives
         */
        @GameTestGenerator
        public Collection<TestFunction> cobblemonTests() {
            return new AtlantisCobblemonGameTests().cobblemonTests();
        }
    }
}
