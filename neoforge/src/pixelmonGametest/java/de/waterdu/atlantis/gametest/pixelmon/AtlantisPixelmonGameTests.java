package de.waterdu.atlantis.gametest.pixelmon;

import de.waterdu.atlantis.gametest.AtlantisGameTests;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.TestFunction;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;

import java.util.Collection;
import java.util.List;

/**
 * The GameTest mod of the Pixelmon integration. Only the {@code runPixelmonGameTestServer} task loads it, together with
 * the real Pixelmon.
 */
@Mod(AtlantisPixelmonGameTests.NAMESPACE)
public final class AtlantisPixelmonGameTests {

    static final String NAMESPACE = "atlantis_pixelmon_test";

    /**
     * Registers {@link Generator} when NeoForge fires {@link RegisterGameTestsEvent}.
     *
     * @param modEventBus the event bus of the mod
     */
    public AtlantisPixelmonGameTests(IEventBus modEventBus) {
        modEventBus.addListener(RegisterGameTestsEvent.class, event -> event.register(Generator.class));
    }

    /**
     * Gives NeoForge the GameTests of the Pixelmon integration.
     */
    @GameTestHolder(AtlantisPixelmonGameTests.NAMESPACE)
    public static final class Generator {

        /**
         * @return the test functions of the test classes in this package
         */
        @GameTestGenerator
        public Collection<TestFunction> pixelmonTests() {
            return AtlantisGameTests.functions(List.of(
                    PixelmonBattleGameTest.class,
                    PixelmonEventGameTest.class,
                    PixelmonHeldItemGameTest.class,
                    PixelmonItemTotalGameTest.class,
                    PixelmonStorageGameTest.class
            ));
        }
    }
}
