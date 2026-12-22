package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static de.waterdu.atlantis.file.StorageTestConfigs.awaitUntil;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests how player data is saved and evicted when players log out and join, with {@link Config#logout} and
 * {@link Config#login}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class StorageLogoutTest {

    private Settings.EvictionMode previousEviction;
    private long previousDelay;

    /**
     * Makes every config evict player data at logout, and shortens the delay of queued saves.
     */
    @BeforeEach
    void evictAlways() {
        this.previousEviction = Settings.get().getPlayerDataEvictionAlgorithm();
        this.previousDelay = Settings.get().getDataSaveDelay();
        Settings.get().setPlayerDataEvictionAlgorithm(Settings.EvictionMode.ALWAYS);
        Settings.get().setDataSaveDelay(20);
    }

    /**
     * Restores the eviction setting and the save delay.
     */
    @AfterEach
    void restoreEviction() {
        Settings.get().setPlayerDataEvictionAlgorithm(this.previousEviction);
        Settings.get().setDataSaveDelay(this.previousDelay);
    }

    /**
     * Checks that data whose logout write fails stays in memory and waits for the next save.
     */
    @Test
    void dataStaysInMemoryWhenTheLogoutWriteFails() {
        var storage = new WriteResults(false);
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", storage);
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        config.write(data);

        storage.onPlayerLeave(config, player(data.uuid()));

        awaitUntil("the logout write runs", () -> storage.writes.get() == 1);
        awaitUntil("the data is queued again", () -> config.markSaved(data.uuid()));
        assertThat(config.uuidDataMap()).containsKey(data.uuid());
    }

    /**
     * Checks that data whose logout write succeeds is evicted.
     */
    @Test
    void dataIsEvictedWhenTheLogoutWriteSucceeds() {
        var storage = new WriteResults(true);
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", storage);
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        config.write(data);

        storage.onPlayerLeave(config, player(data.uuid()));

        awaitUntil("the data is evicted", () -> !config.uuidDataMap().containsKey(data.uuid()));
    }

    /**
     * Checks that a logout writes the data even when nothing queued it, because the logout callback can change it.
     */
    @Test
    void aLogoutAlwaysWritesTheData() {
        var storage = new WriteResults(true);
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", storage);
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);

        assertThat(await(config.logout(player(data.uuid())))).isTrue();

        assertThat(storage.writes).hasValue(1);
    }

    /**
     * Checks that a join keeps data in memory that waits for a save, so that the next save does not write an older
     * copy from storage.
     */
    @Test
    void aJoinKeepsDataThatWaitsForASave() {
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", new WriteResults(true));
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        config.write(data);

        config.login(player(data.uuid()));

        assertThat(config.uuidDataMap().get(data.uuid())).isSameAs(data);
    }

    /**
     * Checks that a join after a failed logout write keeps the data in memory.
     */
    @Test
    void aJoinAfterAFailedLogoutWriteKeepsTheData() {
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", new WriteResults(false));
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        await(config.logout(player(data.uuid())));

        config.login(player(data.uuid()));

        assertThat(config.uuidDataMap().get(data.uuid())).isSameAs(data);
    }

    /**
     * Checks that a join evicts clean data, so that it is read from storage again.
     */
    @Test
    void aJoinEvictsCleanData() {
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", new WriteResults(true));
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);

        config.login(player(data.uuid()));

        assertThat(config.uuidDataMap()).doesNotContainKey(data.uuid());
    }

    /**
     * Checks that a logout while a queued save waits keeps the data in memory until that save has ended, and that
     * both saves write it.
     */
    @Test
    void aLogoutDuringAQueuedSaveKeepsTheDataUntilTheSaveEnds() {
        var storage = new ControlledWrites();
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", storage);
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        config.write(data);
        var save = config.asyncSave();

        config.logout(player(data.uuid()));
        storage.completeNext(true);

        assertThat(config.uuidDataMap().get(data.uuid())).isSameAs(data);
        storage.completeNext(true);
        assertThat(await(save)).isTrue();
        awaitUntil("the data is evicted", () -> !config.uuidDataMap().containsKey(data.uuid()));
    }

    /**
     * Checks that a join while the logout write runs keeps the data of the new session in memory.
     */
    @Test
    void aJoinDuringTheLogoutWriteKeepsTheData() {
        var storage = new ControlledWrites();
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", storage);
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);

        var logout = config.logout(player(data.uuid()));
        config.login(player(data.uuid()));
        storage.completeNext(true);

        assertThat(await(logout)).isTrue();
        assertThat(config.uuidDataMap().get(data.uuid())).isSameAs(data);
    }

    /**
     * Checks that a change that is queued while the logout write runs is saved before the data is evicted.
     */
    @Test
    void aChangeQueuedDuringTheLogoutWriteIsSavedBeforeEviction() {
        var storage = new ControlledWrites();
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", storage);
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);

        var logout = config.logout(player(data.uuid()));
        config.write(data);
        storage.completeNext(true);
        assertThat(await(logout)).isTrue();

        assertThat(config.uuidDataMap().get(data.uuid())).isSameAs(data);
        var save = config.asyncSave();
        storage.completeNext(true);
        assertThat(await(save)).isTrue();
        awaitUntil("the data is evicted", () -> !config.uuidDataMap().containsKey(data.uuid()));
        assertThat(storage.writes).hasValue(2);
    }

    /**
     * Checks that the eviction setting does not evict from a storage that cannot read the data back.
     */
    @Test
    void dataIsNotEvictedFromAStorageThatCannotReadItBack() {
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", new Volatile());
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);

        await(config.logout(player(data.uuid())));
        config.login(player(data.uuid()));

        assertThat(config.uuidDataMap().get(data.uuid())).isSameAs(data);
    }

    /**
     * Checks that the autosave takes an instance from the queue only under the lock of the config, which a login holds
     * while it checks for unsaved data. A put listener runs under that lock. While it runs, the autosave of another
     * thread must wait, and the unsaved instance must stay in the queue.
     *
     * @throws Exception if the wait for the autosave is interrupted
     */
    @Test
    void theAutosaveTakesTheQueueUnderTheLock() throws Exception {
        var config = StorageTestConfigs.register(SamplePlayerData.class, "players", new WriteResults(true));
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        config.write(data);
        var autosave = new Thread(config::asyncSave);
        var queued = new AtomicReference<Set<UUID>>();
        config.addPutListener(put -> {
            autosave.start();
            awaitUntil("the autosave waits or ends", () -> autosave.getState() == Thread.State.WAITING || !autosave.isAlive());
            queued.set(config.queuedSaves());
            return false;
        });

        config.put(new SamplePlayerData(UUID.randomUUID()));
        autosave.join();

        assertThat(queued.get()).containsExactly(data.uuid());
        assertThat(config.queuedSaves()).isEmpty();
    }

    /**
     * Creates a mocked player with the given UUID.
     *
     * @param uuid the UUID of the player
     * @return the player
     */
    private static ServerPlayer player(UUID uuid) {
        var player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(uuid);
        return player;
    }

    /**
     * Keeps data in memory, can read it back, and completes every specific write with a fixed result.
     */
    static class WriteResults extends Volatile {

        private final boolean result;
        private final AtomicInteger writes = new AtomicInteger();

        /**
         * Creates a storage whose specific writes complete with the given result.
         *
         * @param result the result of every specific write
         */
        WriteResults(boolean result) {
            this.result = result;
        }

        /**
         * @return the number of specific writes
         */
        int writes() {
            return this.writes.get();
        }

        /**
         * Counts the write and completes it with the fixed result.
         *
         * @param config the config of the data
         * @param data the data instance to write
         * @param <T> the configuration type
         * @return a future of the fixed result
         */
        @Override
        public <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) {
            this.writes.incrementAndGet();
            return CompletableFuture.completedFuture(this.result);
        }

        /**
         * Returns {@code true}, so that the eviction setting applies to this storage.
         *
         * @return {@code true}
         */
        @Override
        public boolean canReadBack() {
            return true;
        }
    }

    /**
     * Keeps data in memory, can read it back, and gives specific writes that the test completes.
     */
    static class ControlledWrites extends Volatile {

        private final BlockingQueue<CompletableFuture<Boolean>> pending = new LinkedBlockingQueue<>();
        private final AtomicInteger writes = new AtomicInteger();

        /**
         * Counts the write and returns a future that {@link #completeNext} completes.
         *
         * @param config the config of the data
         * @param data the data instance to write
         * @param <T> the configuration type
         * @return a future that the test completes
         */
        @Override
        public <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) {
            this.writes.incrementAndGet();
            var write = new CompletableFuture<Boolean>();
            this.pending.add(write);

            return write;
        }

        /**
         * Returns {@code true}, so that the eviction setting applies to this storage.
         *
         * @return {@code true}
         */
        @Override
        public boolean canReadBack() {
            return true;
        }

        /**
         * Waits for the next specific write, then completes it.
         *
         * @param result the result of the write
         */
        void completeNext(boolean result) {
            try {
                var write = this.pending.poll(60, TimeUnit.SECONDS);
                assertThat(write).as("a write was started").isNotNull();
                write.complete(result);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
