package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.server.MinecraftServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;

import static de.waterdu.atlantis.file.StorageTestConfigs.modDir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests that data is saved while the server stops.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class StorageShutdownTest {

    /**
     * Checks that queued player data is on disk when the stop hook returns, although the server no longer runs.
     *
     * @param loader the test mod loader
     */
    @Test
    void queuedDataIsSavedBeforeTheStopHookReturns(TestModLoader loader) {
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", new Flatfile());
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        config.write(data);
        stopping(loader);

        loader.onServerStopping();

        assertThat(modDir().resolve("players").resolve(data.uuid() + ".json")).exists();
    }

    /**
     * Checks that the stopped hook resets the server state, so that storages work for the next server start.
     *
     * @param loader the test mod loader
     */
    @Test
    void theStoppedHookResetsTheServerState(TestModLoader loader) {
        stopping(loader);
        loader.onServerStopping();

        loader.onServerStopped();

        assertThat(Storage.SHUTTING_DOWN.get()).isFalse();
        assertThat(Storage.SERVER_STARTED.get()).isFalse();
    }

    /**
     * Gives the loader a server that ran before and no longer runs.
     *
     * @param loader the test mod loader
     */
    private static void stopping(TestModLoader loader) {
        var server = mock(MinecraftServer.class);
        when(server.isRunning()).thenReturn(false);
        loader.server(server);
        Storage.SERVER_STARTED.set(true);
    }
}
