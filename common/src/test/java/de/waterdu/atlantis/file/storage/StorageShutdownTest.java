package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.ConfigFixtures.SampleData;
import de.waterdu.atlantis.file.ConfigFixtures.SampleNamedData;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static de.waterdu.atlantis.file.StorageTestConfigs.awaitUntil;
import static de.waterdu.atlantis.file.StorageTestConfigs.modDir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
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
     * Checks that a save of a whole data type is on disk when the stop hook returns, although its writes start one
     * after the other: a save shortly before the stop, and a save in a {@link UEvent#SERVER_STOPPING} listener.
     *
     * @param loader the test mod loader
     */
    @Test
    void aBulkSaveIsWrittenBeforeTheStopHookReturns(TestModLoader loader) {
        var before = StorageTestConfigs.register(SampleData.class, "bulk_before", new Flatfile());
        var during = StorageTestConfigs.registerFor("bulk_during", SampleNamedData.class, "bulk", new Flatfile());
        for (var i = 0; i < 200; i++) {
            before.put(StorageTestConfigs.newData(7));
            during.put(new SampleNamedData(UUID.randomUUID(), "name" + i));
        }

        loader.event(UEvent.SERVER_STOPPING).listen(payload -> {
            during.write();
            return InteractionResult.PASS;
        });
        before.write();
        stopping(loader);

        loader.onServerStopping();

        assertThat(before.all()).hasSize(200).allSatisfy(data -> assertThat(modDir().resolve("bulk_before/" + data.uuid() + ".json")).exists());
        assertThat(during.all()).hasSize(200).allSatisfy(data -> assertThat(loader.configDir().resolve("bulk_during/bulk/" + data.uuid() + ".json")).exists());
    }

    /**
     * Checks that data that is not player data is saved and deleted also after the server was told to stop and before the
     * stop hook. In that time the server ends its tick and runs its queued tasks, and nothing saves such data again later.
     *
     * @param loader the test mod loader
     */
    @Test
    void dataIsSavedAndDeletedBetweenTheHaltAndTheStopHook(TestModLoader loader) {
        var config = StorageTestConfigs.register(SampleData.class, "shops", new Flatfile());
        var kept = StorageTestConfigs.newData(7);
        var deleted = StorageTestConfigs.newData(8);
        config.put(deleted);
        config.write(deleted).join();
        stopping(loader);

        config.put(kept);
        config.write(kept);
        config.remove(deleted.uuid());
        loader.onServerStopping();

        assertThat(modDir().resolve("shops/" + kept.uuid() + ".json")).exists();
        assertThat(modDir().resolve("shops/" + deleted.uuid() + ".json")).doesNotExist();
    }

    /**
     * Checks that a queued save that waits for a task of the server thread is written by the stop hook itself, which
     * runs on the server thread, and that the late task does not write it again.
     *
     * @param loader the test mod loader
     */
    @Test
    void aSaveThatWaitsForTheServerThreadDoesNotBlockTheStop(TestModLoader loader) {
        var tasks = new CopyOnWriteArrayList<Runnable>();
        var server = mock(MinecraftServer.class);
        when(server.isRunning()).thenReturn(true);
        doAnswer(invocation -> tasks.add(invocation.getArgument(0))).when(server).execute(any());
        loader.server(server);
        var storage = new StorageLogoutTest.WriteResults(true);
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", storage);
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        config.write(data);
        config.asyncSave();
        awaitUntil("the save waits for the server thread", () -> !tasks.isEmpty());
        var timeout = Settings.get().getShutdownSaveTimeout();
        Settings.get().setShutdownSaveTimeout(60);
        var start = System.nanoTime();

        try {
            loader.onServerStopping();
        } finally {
            Settings.get().setShutdownSaveTimeout(timeout);
        }

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(50));
        assertThat(storage.writes()).isEqualTo(1);
        tasks.forEach(Runnable::run);
        assertThat(storage.writes()).isEqualTo(1);
    }

    /**
     * Checks that a save in a {@link UEvent#SERVER_STOPPED} listener ends before the stopped hook returns, because the
     * storages release their resources and the game ends then.
     *
     * @param loader the test mod loader
     */
    @Test
    void aSaveInAStoppedListenerEndsBeforeTheHookReturns(TestModLoader loader) {
        var written = new AtomicBoolean();
        var storage = new Volatile() {

            /**
             * Completes the write after a delay.
             *
             * @param config the config of the data
             * @param data the data instance to write
             * @param <T> the configuration type
             * @return a future of {@code true}
             */
            @Override
            public <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) {
                var write = new CompletableFuture<Boolean>();
                Atlantis.THREAD_POOL.schedule(() -> {
                    written.set(true);
                    write.complete(true);
                }, 300);
                return write;
            }
        };
        var config = StorageTestConfigs.register(SampleData.class, "late", storage);
        loader.event(UEvent.SERVER_STOPPED).listen(payload -> {
            config.write(StorageTestConfigs.newData(1));
            return InteractionResult.PASS;
        });
        stopping(loader);
        loader.onServerStopping();

        loader.onServerStopped();

        assertThat(written).isTrue();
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
