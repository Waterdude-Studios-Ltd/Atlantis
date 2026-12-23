package de.waterdu.atlantis.gametest.neoforge;

import de.waterdu.atlantis.gametest.AtlantisGameTests;
import net.minecraft.gametest.framework.GameTestGenerator;
import net.minecraft.gametest.framework.TestFunction;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.event.RegisterGameTestsEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;

import java.util.Collection;

/**
 * The GameTest mod. Its tests only run when {@code neoforge.enabledGameTestNamespaces} includes its namespace.
 */
@Mod(AtlantisGameTests.NAMESPACE)
public final class AtlantisNeoForgeGameTests {

    /**
     * Registers {@link Generator} when NeoForge fires {@link RegisterGameTestsEvent}, and the items of
     * {@link NeoForgeItemGameTest}.
     *
     * @param modEventBus the event bus of the mod
     */
    public AtlantisNeoForgeGameTests(IEventBus modEventBus) {
        modEventBus.addListener(RegisterGameTestsEvent.class, event -> event.register(Generator.class));
        NeoForgeItemGameTest.register(modEventBus);
    }

    /**
     * Gives NeoForge the shared Atlantis GameTests.
     */
    @GameTestHolder(AtlantisGameTests.NAMESPACE)
    public static final class Generator {

        /**
         * @return the test functions of the shared and the NeoForge test classes from {@link AtlantisGameTests#collect}
         */
        @GameTestGenerator
        public Collection<TestFunction> atlantisTests() {
            return AtlantisGameTests.collect(
                    NeoForgeBlockGameTest.class,
                    NeoForgeFramesGameTest.class,
                    NeoForgeItemGameTest.class,
                    NeoForgePermissionsGameTest.class,
                    NeoForgeSplitPacketGameTest.class,
                    NeoForgeEventBusGameTest.class
            );
        }
    }
}
