package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.ConfigFixtures.ThreadRecorder;
import de.waterdu.atlantis.file.ConfigFixtures.ThreadRecordingData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.MockServers;
import de.waterdu.atlantis.test.TestModLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Checks that storages serialize data on the thread that calls the write, so that they write a snapshot.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class StorageSnapshotTest {

    /**
     * Forgets the thread of the last serialization.
     */
    @BeforeEach
    void forgetTheLastWriter() {
        ThreadRecorder.lastWriter = null;
    }

    /**
     * Checks that a specific flatfile write serializes on the calling thread.
     *
     * @throws InterruptedException if the wait for the write is interrupted
     */
    @Test
    void aSpecificFlatfileWriteSerializesOnTheCallingThread() throws InterruptedException {
        var config = StorageTestConfigs.register(ThreadRecordingData.class, "recorded", new Flatfile());

        assertThat(await(config.storage().writeSpecific(config, new ThreadRecordingData()))).isTrue();

        assertThat(ThreadRecorder.lastWriter).isSameAs(Thread.currentThread());
    }

    /**
     * Checks that a full flatfile write serializes every instance on the calling thread.
     */
    @Test
    void aFullFlatfileWriteSerializesOnTheCallingThread() {
        var config = StorageTestConfigs.register(ThreadRecordingData.class, "recorded", new Flatfile());
        config.put(new ThreadRecordingData());

        assertThat(await(config.storage().write(config))).isTrue();

        assertThat(ThreadRecorder.lastWriter).isSameAs(Thread.currentThread());
    }

    /**
     * Checks that a save of data through the config proxy serializes on the calling thread, before the call returns.
     */
    @Test
    void aProxySaveOfDataSerializesOnTheCallingThread() {
        StorageTestConfigs.register(ThreadRecordingData.class, "recorded", new Flatfile());

        AtlantisConfigProxy.of(StorageTestConfigs.MOD).save(new ThreadRecordingData());

        assertThat(ThreadRecorder.lastWriter).isSameAs(Thread.currentThread());
    }

    /**
     * Checks that a save of a whole config through the config proxy serializes on the calling thread, before the call
     * returns.
     */
    @Test
    void aProxySaveOfAConfigSerializesOnTheCallingThread() {
        var config = StorageTestConfigs.register(ThreadRecordingData.class, "recorded", new Flatfile());
        config.put(new ThreadRecordingData());

        AtlantisConfigProxy.of(StorageTestConfigs.MOD).save(ThreadRecordingData.class);

        assertThat(ThreadRecorder.lastWriter).isSameAs(Thread.currentThread());
    }

    /**
     * Checks that queued player data is saved through the server thread while the server runs.
     *
     * @param loader the test mod loader
     */
    @Test
    void queuedPlayerDataIsSavedThroughTheServerThread(TestModLoader loader) {
        var server = MockServers.executingInline();
        when(server.isRunning()).thenReturn(true);
        loader.server(server);
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", new Volatile());
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        config.write(data);

        assertThat(await(config.asyncSave())).isTrue();

        verify(server).execute(any());
    }
}
