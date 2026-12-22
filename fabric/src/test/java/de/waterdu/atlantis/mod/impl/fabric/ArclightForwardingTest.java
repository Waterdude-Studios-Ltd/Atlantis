package de.waterdu.atlantis.mod.impl.fabric;

import net.fabricmc.fabric.api.event.EventFactory;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link ArclightForwarding}.
 */
class ArclightForwardingTest {

    /**
     * Checks that the listeners of an event of Fabric API can be read, so that the warning about permission mods works
     * with the Fabric API that Atlantis uses.
     */
    @Test
    void theListenersOfAnEventAreRead() {
        var event = EventFactory.createArrayBacked(Runnable.class, listeners -> () -> {});
        assertThat(ArclightForwarding.modListeners(event)).isEmpty();

        event.register(() -> {});
        event.register(() -> {});

        assertThat(ArclightForwarding.modListeners(event)).containsExactly(ArclightForwardingTest.class.getName());
    }

    /**
     * Checks that a test run is not a server on which Arclight forwards.
     */
    @Test
    void forwardingIsOffWithoutArclight() {
        assertThat(ArclightForwarding.ACTIVE).isFalse();
    }
}
