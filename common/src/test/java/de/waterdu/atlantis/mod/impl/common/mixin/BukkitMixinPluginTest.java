package de.waterdu.atlantis.mod.impl.common.mixin;

import de.waterdu.atlantis.test.LogCapture;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link BukkitMixinPlugin}.
 */
class BukkitMixinPluginTest {

    private static final String TARGET = "org.bukkit.craftbukkit.v1_21_R1.CraftServer";

    /**
     * Checks that a mixin applies if its target exists, and also if the target cannot be read, so that Mixin reports it.
     */
    @Test
    void aTargetThatExistsGetsItsMixin() {
        assertThat(BukkitMixinPlugin.accept(TARGET, name -> new ClassNode())).isTrue();
        assertThat(BukkitMixinPlugin.accept(TARGET, name -> {
            throw new IOException(name);
        })).isTrue();
    }

    /**
     * Checks that a server without Bukkit gets no mixin and no error.
     */
    @Test
    void anAbsentTargetGetsNoMixin() {
        try (var log = LogCapture.atlantis()) {
            assertThat(BukkitMixinPlugin.accept(TARGET, name -> {
                throw new ClassNotFoundException(name);
            })).isFalse();
            assertThat(log.events(Level.ERROR)).isEmpty();
        }
    }

    /**
     * Checks that a server with Bukkit but without the target gets no mixin, and one error that names the target.
     */
    @Test
    void anAbsentTargetWithBukkitLogsAnError() {
        try (var log = LogCapture.atlantis()) {
            assertThat(BukkitMixinPlugin.accept(TARGET, name -> {
                if (name.equals(TARGET)) {
                    throw new ClassNotFoundException(name);
                }

                return new ClassNode();
            })).isFalse();
            assertThat(log.events(Level.ERROR)).singleElement().satisfies(event -> assertThat(event.getMessage().getFormattedMessage()).contains("guard for runtime levels is off", TARGET));
        }
    }
}
