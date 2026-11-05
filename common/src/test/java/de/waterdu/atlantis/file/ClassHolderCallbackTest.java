package de.waterdu.atlantis.file;

import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.storage.Volatile;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.server.level.ServerPlayer;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Tests how {@link ClassHolder} reports a login or logout callback that throws.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class ClassHolderCallbackTest {

    /**
     * Checks that a login callback that throws is logged as an error with its cause.
     */
    @Test
    void aThrowingLoginCallbackIsLoggedWithItsCause() {
        var config = StorageTestConfigs.register(ThrowingPlayerData.class, "throwing", new Volatile());

        try (var log = LogCapture.atlantis()) {
            config.classes().invokeLoginCallback(config, new ThrowingPlayerData(), mock(ServerPlayer.class));

            assertThat(log.events(Level.ERROR)).anySatisfy(event -> {
                assertThat(event.getMessage().getFormattedMessage()).contains("onLogin");
                assertThat(event.getThrown()).isInstanceOf(IllegalStateException.class).hasMessage("login failed");
            });
        }
    }

    /**
     * Checks that a logout callback that throws is logged as an error with its cause.
     */
    @Test
    void aThrowingLogoutCallbackIsLoggedWithItsCause() {
        var config = StorageTestConfigs.register(ThrowingPlayerData.class, "throwing", new Volatile());

        try (var log = LogCapture.atlantis()) {
            config.classes().invokeLogoutCallback(config, new ThrowingPlayerData(), mock(ServerPlayer.class));

            assertThat(log.events(Level.ERROR)).anySatisfy(event -> {
                assertThat(event.getMessage().getFormattedMessage()).contains("onLogout");
                assertThat(event.getThrown()).isInstanceOf(IllegalStateException.class).hasMessage("logout failed");
            });
        }
    }

    /**
     * Player data whose callbacks throw.
     */
    public static class ThrowingPlayerData extends SamplePlayerData {

        /**
         * Creates player data with a random UUID.
         */
        public ThrowingPlayerData() {}

        /**
         * Throws an exception.
         *
         * @param player the player that logs in
         */
        @Override
        public void onLogin(ServerPlayer player) {
            throw new IllegalStateException("login failed");
        }

        /**
         * Throws an exception.
         *
         * @param player the player that logs out
         */
        @Override
        public void onLogout(ServerPlayer player) {
            throw new IllegalStateException("logout failed");
        }
    }
}
