package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.ConfigFixtures.SampleData;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static de.waterdu.atlantis.file.StorageTestConfigs.modDir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests the rules of a full read of {@link Flatfile} data while the data is in use: the data of an online player in memory
 * always wins, and other data comes from its file. In the tests with a server, the read has read all files when the server
 * gets its task.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class FlatfileReloadTest {

    /**
     * Registers the name cache.
     */
    @BeforeEach
    void registerNames() {
        StorageTestConfigs.nameCache();
    }

    /**
     * Checks that a reload keeps the data of an online player with a save that waits, that the next save writes it, and
     * that an addon that holds the object can still save it.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void anOnlinePlayerKeepsTheData() throws IOException {
        var config = players();
        var held = join(config, stored("players", 5));
        held.value = 6;
        config.write(held);

        assertThat(await(config.read())).isTrue();

        assertThat(config.uuidDataMap().get(held.uuid())).isSameAs(held);
        assertThat(await(config.flushNow())).isTrue();
        assertThat(value("players", held.uuid())).isEqualTo(6);

        held.value = 7;
        assertThat(await(config.read())).isTrue();
        config.write(held);
        assertThat(await(config.flushNow())).isTrue();
        assertThat(value("players", held.uuid())).isEqualTo(7);
    }

    /**
     * Checks that the data of an online player stays in memory and is saved if a read of its file fails, for a reload and
     * for a read of the one file, and that the failure is recorded until that save.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void aFileThatFailsToReadIsSavedFromMemory() throws IOException {
        var config = players();
        var held = join(config, stored("players", 5));
        Files.writeString(file("players", held.uuid()), "{broken");
        held.value = 6;

        assertThat(await(config.read())).isFalse();
        assertThat(config.uuidDataMap().get(held.uuid())).isSameAs(held);
        assertThat(config.readFailures()).hasSize(1);
        assertThat(await(config.logout(player(held.uuid())))).isTrue();
        assertThat(value("players", held.uuid())).isEqualTo(6);
        assertThat(config.readFailures()).isEmpty();

        Files.writeString(file("players", held.uuid()), "{broken");
        assertThat(config.readPlayerData(held.uuid())).isCompletedExceptionally();
        assertThat(await(config.write(held, true))).isTrue();
        assertThat(value("players", held.uuid())).isEqualTo(6);
        assertThat(config.readFailures()).isEmpty();
    }

    /**
     * Checks that a reload that fails as a whole after it found a file that does not read records no failure of the file, so
     * that saves go on. The server stops while the read waits for the first of two such files.
     *
     * @param loader the test loader
     * @throws IOException if a file cannot be written
     */
    @Test
    void aReloadThatFailsAsAWholeRecordsNoFile(TestModLoader loader) throws IOException {
        var config = players();
        var held = List.of(join(config, stored("players", 5)), join(config, stored("players", 5)));
        var locks = new ArrayList<ReentrantLock>();
        for (var data : held) {
            Files.writeString(file("players", data.uuid()), "{broken");
            locks.add(Flatfile.lockOf(file("players", data.uuid()).toFile()));
        }

        var running = new AtomicBoolean(true);
        var server = mock(MinecraftServer.class);
        when(server.isStopped()).thenAnswer(invocation -> !running.get());
        loader.server(server);

        locks.forEach(ReentrantLock::lock);
        var read = config.read();
        StorageTestConfigs.awaitUntil("the read waits for a file", () -> locks.stream().anyMatch(ReentrantLock::hasQueuedThreads));
        running.set(false);
        locks.forEach(ReentrantLock::unlock);
        assertThat(await(read)).isFalse();
        running.set(true);

        assertThat(config.readFailures()).containsOnlyKeys("players");
        for (var data : held) {
            assertThat(await(config.write(data, true))).isTrue();
            assertThat(value("players", data.uuid())).isEqualTo(5);
        }
    }

    /**
     * Checks that new data that code makes for a player without a read does not replace the file, also if the server read
     * the file before the last logout, and that the next login uses the file.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void newDataForAnOfflinePlayerReplacesNoFile() throws IOException {
        var previous = Settings.get().getPlayerDataEvictionAlgorithm();
        Settings.get().setPlayerDataEvictionAlgorithm(Settings.EvictionMode.ALWAYS);
        try {
            var config = players();
            var unread = stored("players", 5);
            var left = join(config, stored("players", 5));
            assertThat(await(config.logout(player(left.uuid())))).isTrue();

            for (var uuid : List.of(unread, left.uuid())) {
                assertThat(config.uuidDataMap()).doesNotContainKey(uuid);
                var created = new SamplePlayerData(uuid);
                created.value = 1;
                config.put(created);
                assertThat(await(config.write(created, true))).isFalse();
                assertThat(value("players", uuid)).isEqualTo(5);

                assertThat(join(config, uuid).value).isEqualTo(5);
                assertThat(await(config.write(created, true))).isFalse();
                assertThat(value("players", uuid)).isEqualTo(5);
            }

            left.value = 7;
            assertThat(await(config.write(left, true))).isTrue();
            assertThat(value("players", left.uuid())).isEqualTo(7);
        } finally {
            Settings.get().setPlayerDataEvictionAlgorithm(previous);
        }
    }

    /**
     * Checks that a read of a player waits for the first save of new data that runs, so that the new data stays in memory,
     * and that a read under the lock of the config does not wait, because a delete can need that lock.
     *
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    void aReadWaitsForTheFirstSave() throws InterruptedException {
        var config = players();
        var created = new SamplePlayerData(UUID.randomUUID());
        config.put(created);
        var lock = Flatfile.lockOf(file("players", created.uuid()).toFile());
        var read = new CompletableFuture<SamplePlayerData>();
        var reader = new Thread(() -> read.complete(await(config.readPlayerData(created.uuid()))));

        lock.lock();
        var write = config.write(created, true);
        StorageTestConfigs.awaitUntil("the save waits for the file", lock::hasQueuedThreads);
        var locked = CompletableFuture.supplyAsync(() -> config.whileLocked(() -> config.readPlayerData(created.uuid())));
        assertThat(await(await(locked))).isNull();
        reader.start();
        StorageTestConfigs.awaitUntil("the read waits or ends", () -> reader.getState() == Thread.State.WAITING || !reader.isAlive());
        lock.unlock();

        assertThat(await(write)).isTrue();
        assertThat(await(read)).isSameAs(created);
    }

    /**
     * Checks that callbacks on a save and on a delete can wait for another thread that reads the same player.
     */
    @Test
    void aCallbackCanWaitForAReadOfThePlayer() {
        var config = players();
        var created = new SamplePlayerData(UUID.randomUUID());
        config.put(created);
        var lock = Flatfile.lockOf(file("players", created.uuid()).toFile());

        lock.lock();
        var saved = config.write(created, true).thenApply(written -> readElsewhere(config, created.uuid()));
        lock.unlock();
        assertThat(await(saved)).isSameAs(created);

        lock.lock();
        var deleted = config.remove(created.uuid()).thenApply(removed -> readElsewhere(config, created.uuid()));
        lock.unlock();
        assertThat(await(deleted)).isNull();
    }

    /**
     * Checks that new data that a listener of {@link UEvent#DELETE_CONFIG} puts stays in memory and is saved.
     *
     * @throws IOException if a file cannot be read or written
     */
    @Test
    void newDataOfADeleteListenerStays() throws IOException {
        var config = players();
        var held = join(config, stored("players", 5));
        var created = new SamplePlayerData(held.uuid());
        created.value = 6;
        Mods.modLoader().event(UEvent.DELETE_CONFIG).listen(payload -> {
            config.put(created);
            return InteractionResult.PASS;
        });

        assertThat(await(config.remove(held.uuid()))).isSameAs(held);

        assertThat(config.uuidDataMap().get(held.uuid())).isSameAs(created);
        assertThat(await(config.write(created, true))).isTrue();
        assertThat(value("players", held.uuid())).isEqualTo(6);
    }

    /**
     * Checks that new AON data does not hide the old JSON file of its UUID that nothing read, also from another folder.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void newAonDataHidesNoOldJsonFile() throws IOException {
        var config = StorageTestConfigs.registerAon(SamplePlayerData.class, "players", new Flatfile());
        var uuid = stored("players", 5);
        var nested = UUID.randomUUID();
        Files.createDirectories(modDir().resolve("players/folder"));
        write("players/folder", nested, 5);

        for (var id : List.of(uuid, nested)) {
            var created = new SamplePlayerData(id);
            config.put(created);
            assertThat(await(config.write(created, true))).isFalse();
            assertThat(modDir().resolve("players").resolve(id + ".aon")).doesNotExist();
            config.evict(id);
            assertThat(config.now(id).value).isEqualTo(5);
        }
    }

    /**
     * Checks that new data saves where nothing is stored, and after a delete of the stored data.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void newDataSavesWhereNothingIsStored() throws IOException {
        var config = players();
        var created = new SamplePlayerData(UUID.randomUUID());
        for (var value : List.of(1, 2)) {
            created.value = value;
            assertThat(await(config.write(created, true))).isTrue();
            assertThat(value("players", created.uuid())).isEqualTo(value);
        }

        var stored = stored("players", 5);
        await(config.remove(stored));
        var replacement = new SamplePlayerData(stored);
        config.put(replacement);
        assertThat(await(config.write(replacement, true))).isTrue();
        assertThat(value("players", stored)).isZero();
    }

    /**
     * Checks that new data that code made for a player whose file does not read gives way to the file after a person fixed
     * it, also while the player is online, and also if a reload came in between.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void newDataGivesWayToAFixedFile() throws IOException {
        var config = players();
        var uuid = UUID.randomUUID();
        Files.writeString(file("players", uuid), "{broken");
        config.login(player(uuid));
        assertThat(config.now(uuid)).isNull();
        var created = new SamplePlayerData(uuid);
        config.put(created);
        assertThat(await(config.read())).isFalse();
        assertThat(await(config.write(created, true))).isFalse();

        write("players", uuid, 5);
        assertThat(await(config.read())).isTrue();

        assertThat(config.uuidDataMap().get(uuid).value).isEqualTo(5);
    }

    /**
     * Checks that the data of players who are offline, and data that is not player data, comes from the files: changed,
     * removed and broken ones.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void otherDataComesFromTheFiles() throws IOException {
        var config = players();
        var changed = stored("players", 5);
        var removed = stored("players", 5);
        var broken = stored("players", 5);
        assertThat(await(config.read())).isTrue();
        assertThat(config.all()).hasSize(3);

        write("players", changed, 6);
        Files.delete(file("players", removed));
        Files.writeString(file("players", broken), "{broken");

        assertThat(await(config.read())).isFalse();
        assertThat(config.uuidDataMap()).containsOnlyKeys(changed);
        assertThat(config.uuidDataMap().get(changed).value).isEqualTo(6);
    }

    /**
     * Checks that a login, a read of an offline player with a save that waits, and new data during a reload stay, also if
     * a second reload waits.
     *
     * @param loader the test loader
     * @throws Exception if a file cannot be written, or if the test is interrupted
     */
    @Test
    void whatIsReadDuringAReloadStays(TestModLoader loader) throws Exception {
        var config = players();
        config.now(stored("players", 1));
        var tasks = new LinkedBlockingQueue<Runnable>();
        loader.server(server(tasks));

        var first = config.read();
        var merge = tasks.poll(60, TimeUnit.SECONDS);
        assertThat(merge).isNotNull();
        var second = config.read();
        var joined = join(config, stored("players", 5));
        var offline = config.now(stored("players", 5));
        var created = new SamplePlayerData(UUID.randomUUID());
        config.put(created);
        joined.value = 6;
        offline.value = 6;
        config.write(offline);
        merge.run();
        tasks.poll(60, TimeUnit.SECONDS).run();
        assertThat(await(first)).isTrue();
        assertThat(await(second)).isTrue();

        assertThat(config.uuidDataMap().get(joined.uuid())).isSameAs(joined);
        assertThat(config.uuidDataMap().get(offline.uuid())).isSameAs(offline);
        assertThat(config.uuidDataMap().get(created.uuid())).isSameAs(created);
    }

    /**
     * Checks that a save and a delete during a reload win over the older files that it read.
     *
     * @param loader the test loader
     * @throws Exception if a file cannot be written, or if the test is interrupted
     */
    @Test
    void aSaveAndADeleteDuringAReloadWin(TestModLoader loader) throws Exception {
        var config = StorageTestConfigs.register(SampleData.class, "samples", new SlowMerge());
        var saved = stored("samples", 5);
        var deleted = stored("samples", 5);
        assertThat(await(config.read())).isTrue();
        var tasks = new LinkedBlockingQueue<Runnable>();
        loader.server(server(tasks));

        var read = config.read();
        var merge = tasks.poll(60, TimeUnit.SECONDS);
        assertThat(merge).isNotNull();
        var data = config.uuidDataMap().get(saved);
        data.value = 6;
        assertThat(await(config.write(data))).isTrue();
        await(config.remove(deleted));
        merge.run();
        assertThat(await(read)).isTrue();

        assertThat(config.uuidDataMap()).containsOnlyKeys(saved);
        assertThat(config.uuidDataMap().get(saved)).isSameAs(data);
        assertThat(value("samples", saved)).isEqualTo(6);
        assertThat(file("samples", deleted)).doesNotExist();
    }

    /**
     * Checks that new data that code saves during the first full read does not replace a file that nothing read, and that
     * data without a file is saved each time.
     *
     * @param loader the test loader
     * @throws Exception if a file cannot be written, or if the test is interrupted
     */
    @Test
    void newDataReplacesNoFileThatNothingRead(TestModLoader loader) throws Exception {
        var config = StorageTestConfigs.register(SampleData.class, "samples", new SlowMerge());
        config.put(new SampleData(UUID.randomUUID(), 1));
        var uuid = stored("samples", 5);
        var tasks = new LinkedBlockingQueue<Runnable>();
        loader.server(server(tasks));

        var read = config.read();
        var merge = tasks.poll(60, TimeUnit.SECONDS);
        assertThat(merge).isNotNull();
        var replacement = new SampleData(uuid, 9);
        config.put(replacement);
        assertThat(await(config.write(replacement))).isFalse();
        assertThat(config.storage().coversStoredData(uuid)).isTrue();

        var created = new SampleData(UUID.randomUUID(), 1);
        config.put(created);
        var lock = Flatfile.lockOf(file("samples", created.uuid()).toFile());
        lock.lock();
        var first = config.write(created);
        created.value = 2;
        var second = config.write(created);
        lock.unlock();
        assertThat(await(first)).isTrue();
        assertThat(await(second)).isTrue();

        merge.run();
        assertThat(await(read)).isTrue();

        assertThat(value("samples", uuid)).isEqualTo(5);
        assertThat(config.uuidDataMap().get(uuid).value).isEqualTo(5);
        assertThat(config.uuidDataMap().get(created.uuid())).isSameAs(created);
        assertThat(value("samples", created.uuid())).isEqualTo(2);
    }

    /**
     * Checks that a put listener that throws for one file leaves out only that file, until a later read of it is
     * successful.
     *
     * @throws IOException if a file cannot be written
     */
    @Test
    void aListenerThatThrowsLeavesOutOneFile() throws IOException {
        var config = StorageTestConfigs.register(SampleData.class, "samples", new SlowMerge());
        var good = stored("samples", 5);
        var bad = stored("samples", 6);
        config.addPutListener(put -> {
            if (put.value == 6) {
                throw new IllegalStateException("The listener failed");
            }

            return false;
        });

        assertThat(await(config.read())).isFalse();
        assertThat(config.uuidDataMap()).containsOnlyKeys(good);
        assertThat(config.readFailures()).hasSize(1);
        assertThat(value("samples", bad)).isEqualTo(6);

        write("samples", bad, 7);
        assertThat(await(config.read())).isTrue();
        assertThat(config.uuidDataMap()).containsOnlyKeys(good, bad);
        assertThat(config.readFailures()).isEmpty();
    }

    /**
     * Checks that a reload that the end of the server cuts off changes nothing in memory.
     *
     * @param loader the test loader
     * @throws IOException if a file cannot be written
     */
    @Test
    void aReloadAfterTheStopChangesNothing(TestModLoader loader) throws IOException {
        var config = players();
        var first = config.now(stored("players", 5));
        var second = config.now(stored("players", 5));
        write("players", first.uuid(), 6);
        write("players", second.uuid(), 6);
        var locks = List.of(Flatfile.lockOf(file("players", first.uuid()).toFile()), Flatfile.lockOf(file("players", second.uuid()).toFile()));
        var running = new AtomicBoolean(true);
        var server = mock(MinecraftServer.class);
        when(server.isStopped()).thenAnswer(invocation -> !running.get());
        loader.server(server);

        locks.forEach(ReentrantLock::lock);
        var read = config.read();
        running.set(false);
        locks.forEach(ReentrantLock::unlock);

        assertThat(await(read)).isFalse();
        assertThat(config.uuidDataMap().get(first.uuid())).isSameAs(first);
        assertThat(config.uuidDataMap().get(second.uuid())).isSameAs(second);
    }

    /**
     * Registers player data in files.
     *
     * @return the config
     */
    private static Config<SamplePlayerData> players() {
        return StorageTestConfigs.register(SamplePlayerData.class, "players", new SlowMerge());
    }

    /**
     * Writes a new data file.
     *
     * @param folder the folder of the config
     * @param value the value
     * @return the UUID of the data
     * @throws IOException if the file cannot be written
     */
    private static UUID stored(String folder, int value) throws IOException {
        var uuid = UUID.randomUUID();
        write(folder, uuid, value);
        return uuid;
    }

    /**
     * Writes a data file, as a person does.
     *
     * @param folder the folder of the config
     * @param uuid the UUID of the data
     * @param value the value
     * @throws IOException if the file cannot be written
     */
    private static void write(String folder, UUID uuid, int value) throws IOException {
        Files.writeString(file(folder, uuid), "{\"uuid\": \"" + uuid + "\", \"value\": " + value + "}");
    }

    /**
     * Reads the data of a player from its file on another thread and waits for it.
     *
     * @param config the config of the data
     * @param uuid the UUID of the player
     * @return the instance in memory, or {@code null} if there is no file
     */
    private static SamplePlayerData readElsewhere(Config<SamplePlayerData> config, UUID uuid) {
        return await(CompletableFuture.supplyAsync(() -> await(config.readPlayerData(uuid))));
    }

    /**
     * Gets the value in a data file.
     *
     * @param folder the folder of the config
     * @param uuid the UUID of the data
     * @return the value
     * @throws IOException if the file cannot be read
     */
    private static int value(String folder, UUID uuid) throws IOException {
        var content = Files.readString(file(folder, uuid));
        return Integer.parseInt(content.replaceAll("(?s).*\"value\":\\s*(\\d+).*", "$1"));
    }

    /**
     * Gets the file of data.
     *
     * @param folder the folder of the config
     * @param uuid the UUID of the data
     * @return the file
     */
    private static Path file(String folder, UUID uuid) {
        return modDir().resolve(folder).resolve(uuid + ".json");
    }

    /**
     * Logs a player in and gets the data.
     *
     * @param config the config of the data
     * @param uuid the UUID of the player
     * @return the instance in memory
     */
    private static SamplePlayerData join(Config<SamplePlayerData> config, UUID uuid) {
        config.login(player(uuid));
        return config.now(uuid);
    }

    /**
     * Creates a player.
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
     * Creates a server that runs and that collects its tasks.
     *
     * @param tasks receives the tasks
     * @return the server
     */
    private static MinecraftServer server(LinkedBlockingQueue<Runnable> tasks) {
        var server = mock(MinecraftServer.class);
        when(server.isRunning()).thenReturn(true);
        doAnswer(invocation -> tasks.add(invocation.getArgument(0))).when(server).execute(any());
        return server;
    }

    /**
     * A file storage whose merge waits long for the server thread, so that a slow machine does not change who merges.
     */
    private static final class SlowMerge extends Flatfile {

        /**
         * @return one minute
         */
        @Override
        long mergeTimeout() {
            return 60_000;
        }
    }
}
