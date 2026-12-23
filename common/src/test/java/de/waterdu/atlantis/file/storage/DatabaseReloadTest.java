package de.waterdu.atlantis.file.storage;

import com.google.gson.Gson;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.ClassHolder;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.PlayerRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.Record;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.util.java.ReflectionUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.apache.logging.log4j.Level;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.invocation.InvocationOnMock;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests the rules of a full read of {@link Database} data while the data is in use: no new data replaces a stored row that
 * was not read, and no progress of an online player is lost. The table is in memory, and the test decides when the query
 * of all rows ends.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class DatabaseReloadTest {

    private TableDatabase storage;
    private Settings.EvictionMode previousEviction;

    /**
     * Makes an empty table, makes logouts evict player data, and registers the name cache.
     */
    @BeforeEach
    void setUp() {
        this.storage = new TableDatabase();
        this.previousEviction = Settings.get().getPlayerDataEvictionAlgorithm();
        Settings.get().setPlayerDataEvictionAlgorithm(Settings.EvictionMode.ALWAYS);
        StorageTestConfigs.nameCache();
    }

    /**
     * Restores the eviction setting.
     */
    @AfterEach
    void restoreEviction() {
        Settings.get().setPlayerDataEvictionAlgorithm(this.previousEviction);
    }

    /**
     * Checks that a reload whose query fails changes nothing: the object of an online player stays in memory and saves,
     * and the next login keeps its progress.
     */
    @Test
    void aFailedReloadChangesNothing() {
        var config = this.players();
        var held = this.join(config, this.stored("Steve", 5));

        this.storage.failing = true;
        assertThat(await(config.read())).isFalse();
        this.storage.failing = false;
        held.level = 6;
        config.write(held);

        assertThat(config.uuidDataMap().get(held.uuid())).isSameAs(held);
        assertThat(config.readFailures()).containsOnlyKeys(this.storage.table());
        assertThat(await(config.flushNow())).isTrue();
        assertThat(this.storage.level(held.uuid())).isEqualTo(6);

        held.level = 7;
        config.write(held);
        config.login(player(held.uuid()));
        assertThat(config.uuidDataMap().get(held.uuid())).isSameAs(held);
        assertThat(await(config.flushNow())).isTrue();
        assertThat(this.storage.level(held.uuid())).isEqualTo(7);
    }

    /**
     * Checks that a query that fails after some rows changes neither the memory nor what is known about the rows, also if
     * one of these rows does not decode.
     */
    @Test
    void aReloadThatFailsPartwayChangesNothing() {
        var config = this.records();
        var data = this.loaded(config, this.stored("Data", 5));
        this.storage.set(data.uuid(), "tags", "[broken");
        var added = this.stored("Added", 1);

        this.storage.failsAtTheEnd = true;
        assertThat(await(config.read())).isFalse();
        data.level = 6;

        assertThat(config.uuidDataMap()).containsOnlyKeys(data.uuid()).doesNotContainKey(added);
        assertThat(config.readFailures()).containsOnlyKeys(this.storage.table());
        assertThat(await(config.write(data))).isTrue();
        assertThat(this.storage.level(data.uuid())).isEqualTo(6);
    }

    /**
     * Checks that a reload that is successful takes the stored rows for data that is not in use, and removes data whose
     * row is gone or does not decode.
     */
    @Test
    void aReloadTakesTheStoredRows() {
        var config = this.records();
        var changed = this.loaded(config, this.stored("Changed", 5));
        var gone = this.loaded(config, this.stored("Gone", 5));
        var broken = this.loaded(config, this.stored("Broken", 5));
        var added = this.stored("Added", 1);
        this.storage.set(changed.uuid(), "level", "9");
        this.storage.table.remove(gone.uuid());
        this.storage.set(broken.uuid(), "tags", "[broken");

        assertThat(await(config.read())).isFalse();

        assertThat(config.uuidDataMap()).containsOnlyKeys(changed.uuid(), added);
        assertThat(config.all()).hasSize(2);
        assertThat(config.get("Gone")).isNull();
        assertThat(config.uuidDataMap().get(changed.uuid()).level).isEqualTo(9);
        assertThat(config.readFailures()).containsOnlyKeys(this.storage.table() + "/" + broken.uuid());
        assertThat(await(config.write(broken))).isFalse();
    }

    /**
     * Checks that a reload that is successful keeps the object of an online player, with changes that nothing saved, so
     * that an addon that still holds the object can save it. This also holds if the row is gone.
     */
    @Test
    void anOnlinePlayerKeepsTheObject() {
        var config = this.players();
        var held = this.join(config, this.stored("Steve", 5));
        var gone = this.join(config, this.stored("Alex", 5));
        this.storage.table.remove(gone.uuid());
        held.level = 6;
        gone.level = 7;

        assertThat(await(config.read())).isTrue();
        config.write(held);
        config.write(gone);

        assertThat(config.uuidDataMap().get(held.uuid())).isSameAs(held);
        assertThat(config.uuidDataMap().get(gone.uuid())).isSameAs(gone);
        assertThat(await(config.flushNow())).isTrue();
        assertThat(this.storage.level(held.uuid())).isEqualTo(6);
        assertThat(this.storage.level(gone.uuid())).isEqualTo(7);
    }

    /**
     * Checks that a row that does not decode is reported while the player of it is online, and that the next save of the
     * player replaces it and ends the failure.
     */
    @Test
    void anOnlinePlayerReplacesABrokenRow() {
        var config = this.players();
        var held = this.join(config, this.stored("Steve", 5));
        this.storage.set(held.uuid(), "tags", "[broken");

        assertThat(await(config.read())).isFalse();
        assertThat(config.readFailures()).containsOnlyKeys(this.storage.table() + "/" + held.uuid());
        held.level = 6;

        assertThat(await(config.logout(player(held.uuid())))).isTrue();
        assertThat(this.storage.level(held.uuid())).isEqualTo(6);
        assertThat(config.readFailures()).isEmpty();
        assertThat(await(config.get(held.uuid())).level).isEqualTo(6);
    }

    /**
     * Checks that data of a player who is not online stays while a save of it waits.
     */
    @Test
    void aWaitingSaveKeepsItsObject() {
        var config = this.players();
        var data = this.loaded(config, this.stored("Steve", 5));
        data.level = 6;
        config.write(data);

        assertThat(await(config.read())).isTrue();

        assertThat(config.uuidDataMap().get(data.uuid())).isSameAs(data);
        assertThat(await(config.flushNow())).isTrue();
        assertThat(this.storage.level(data.uuid())).isEqualTo(6);
    }

    /**
     * Checks that a save during the query wins over the older row that the query read: an instance in memory stays, and a
     * row without one is read again.
     */
    @Test
    void aSaveDuringTheQueryWins() {
        var config = this.records();
        this.stored("Data", 5);
        this.stored("Outside", 5);
        assertThat(await(config.read())).isTrue();
        var data = config.get("Data");
        var outside = config.get("Outside");
        config.evict(outside);

        var read = this.storage.hold(config);
        data.level = 6;
        outside.level = 7;
        assertThat(await(config.write(data))).isTrue();
        assertThat(await(config.write(outside))).isTrue();
        assertThat(this.storage.release(read)).isTrue();

        assertThat(config.uuidDataMap().get(data.uuid())).isSameAs(data);
        assertThat(config.uuidDataMap().get(outside.uuid()).level).isEqualTo(7);
    }

    /**
     * Checks that data that was deleted during the query does not come back.
     */
    @Test
    void aDeleteDuringTheQueryWins() {
        var config = this.records();
        var data = this.loaded(config, this.stored("Data", 5));
        var outside = this.stored("Outside", 5);

        var read = this.storage.hold(config);
        await(config.remove(data.uuid()));
        await(config.remove(outside));
        assertThat(this.storage.release(read)).isTrue();

        assertThat(config.uuidDataMap()).isEmpty();
        assertThat(this.storage.table).isEmpty();
    }

    /**
     * Checks that a player who leaves during the query leaves no old row in memory, and that the next login gets what the
     * logout saved.
     */
    @Test
    void aLogoutDuringTheQueryWins() {
        var config = this.players();
        var data = this.join(config, this.stored("Steve", 5));

        var read = this.storage.hold(config);
        data.level = 6;
        assertThat(await(config.logout(player(data.uuid())))).isTrue();
        assertThat(this.storage.release(read)).isTrue();

        assertThat(config.uuidDataMap()).doesNotContainKey(data.uuid());
        assertThat(this.join(config, data.uuid()).level).isEqualTo(6);
    }

    /**
     * Checks that a player who joins during the query keeps the object of the login, and that a player who gets new data
     * then keeps it too.
     */
    @Test
    void aLoginDuringTheQueryWins() {
        var config = this.players();
        var stored = this.stored("Steve", 5);

        var read = this.storage.hold(config);
        var joined = this.join(config, stored);
        var created = new PlayerRecord("Alex");
        config.login(player(created.uuid()));
        assertThat(await(config.get(created.uuid()))).isNull();
        config.putIfAbsent(created);
        config.write(created);
        joined.level = 6;
        assertThat(this.storage.release(read)).isTrue();

        assertThat(config.uuidDataMap().get(stored)).isSameAs(joined);
        assertThat(config.uuidDataMap().get(created.uuid())).isSameAs(created);
        assertThat(await(config.flushNow())).isTrue();
        assertThat(this.storage.table).containsKey(created.uuid());
    }

    /**
     * Checks that new data that code makes during the first full read, for a row that the read did not reach yet, does not
     * replace the row, whether the read is successful or fails, and that new data without a row saves and stays.
     */
    @Test
    void newDataDuringTheFirstQueryReplacesNoRow() {
        var config = this.records();
        var stored = this.stored("Stored", 5);
        var replacement = new Record("New");
        replacement.setUUID(stored);
        var created = new Record("Created");

        var read = this.storage.hold(config);
        config.put(replacement);
        config.put(created);
        assertThat(await(config.write(replacement))).isFalse();
        assertThat(await(config.write(created))).isTrue();
        assertThat(this.storage.release(read)).isTrue();

        assertThat(this.storage.level(stored)).isEqualTo(5);
        assertThat(config.uuidDataMap().get(stored).level).isEqualTo(5);
        assertThat(config.uuidDataMap().get(created.uuid())).isSameAs(created);
        assertThat(config.readFailures()).isEmpty();

        assertThat(await(config.write(replacement))).isFalse();
        config.put(replacement);
        assertThat(await(config.write(replacement))).isFalse();
        assertThat(this.storage.level(stored)).isEqualTo(5);
    }

    /**
     * Checks that a row that code inserts during the first full read, without its instance in memory, is not replaced by
     * other data after that read fails.
     */
    @Test
    void aRowInsertedDuringAFailedQueryIsNotReplaced() {
        var config = this.records();
        var inserted = new Record("Inserted");
        inserted.level = 5;
        var replacement = new Record("New");
        replacement.setUUID(inserted.uuid());

        var read = this.storage.hold(config);
        assertThat(await(config.write(inserted))).isTrue();
        this.storage.failsAtTheEnd = true;
        assertThat(this.storage.release(read)).isFalse();
        config.put(replacement);

        assertThat(await(config.write(replacement))).isFalse();
        assertThat(this.storage.level(inserted.uuid())).isEqualTo(5);
    }

    /**
     * Checks that new data that code puts and does not save during a later full read gives way to a row that another server
     * added.
     */
    @Test
    void newDataDuringALaterQueryReplacesNoRow() {
        var config = this.records();
        assertThat(await(config.read())).isTrue();
        var added = this.stored("Added", 5);
        var replacement = new Record("New");
        replacement.setUUID(added);

        var read = this.storage.hold(config);
        config.put(replacement);
        assertThat(this.storage.release(read)).isTrue();

        assertThat(config.uuidDataMap().get(added).level).isEqualTo(5);
    }

    /**
     * Checks that an instance that code puts right after it starts a reload stays in memory, also if another reload still
     * runs and the instance is not saved.
     */
    @Test
    void newDataAfterTheStartOfAReloadStays() {
        var config = this.records();
        var first = this.storage.hold(config);
        var second = config.read();
        var created = new Record("Created");
        config.put(created);

        assertThat(this.storage.release(first)).isTrue();
        assertThat(await(second)).isTrue();

        assertThat(config.uuidDataMap().get(created.uuid())).isSameAs(created);
    }

    /**
     * Checks that two reloads run one after the other: the second takes what changed in the table after the query of the
     * first, whether the first is successful or fails.
     */
    @Test
    void theSecondOfTwoReloadsIsTheLast() {
        var config = this.records();
        var data = this.loaded(config, this.stored("Data", 5));

        for (var fails : List.of(false, true)) {
            this.storage.set(data.uuid(), "level", "6");
            var first = this.storage.hold(config);
            var second = config.read();
            this.storage.set(data.uuid(), "level", "7");
            this.storage.failsAtTheEnd = fails;
            assertThat(this.storage.release(first)).isEqualTo(!fails);

            assertThat(await(second)).isTrue();
            assertThat(config.uuidDataMap().get(data.uuid()).level).isEqualTo(7);
            assertThat(config.readFailures()).isEmpty();
        }
    }

    /**
     * Checks that a second reload, which waited for the first, keeps the objects that were read or inserted while the first
     * one ran: those of an online player, of a player with a save that waits, and of a new player.
     */
    @Test
    void aWaitingReloadKeepsWhatWasReadDuringTheFirst() {
        var config = this.players();
        var online = this.stored("Steve", 5);
        var offline = this.stored("Alex", 5);
        var first = this.storage.hold(config);
        var second = config.read();

        var joined = this.join(config, online);
        var waiting = await(config.get(offline));
        var created = new PlayerRecord("Created");
        config.login(player(created.uuid()));
        assertThat(await(config.get(created.uuid()))).isNull();
        config.putIfAbsent(created);
        assertThat(await(config.write(created, true))).isTrue();
        joined.level = 6;
        waiting.level = 6;
        created.level = 6;
        config.write(waiting);
        assertThat(this.storage.release(first)).isTrue();
        assertThat(await(second)).isTrue();

        for (var data : List.of(joined, waiting, created)) {
            assertThat(config.uuidDataMap().get(data.uuid())).isSameAs(data);
            config.write(data);
        }

        assertThat(await(config.flushNow())).isTrue();
        assertThat(this.storage.table.values()).extracting(row -> row.get("level")).containsOnly("6");
    }

    /**
     * Checks that a reload adds the names of the loaded players to the name cache with one save, and not on the server
     * thread.
     *
     * @param loader the test loader
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    void aReloadSavesTheNamesOnceOnAnotherThread(TestModLoader loader) throws InterruptedException {
        var saves = new ConcurrentLinkedQueue<Thread>();
        StorageTestConfigs.nameCache(new Volatile() {

            /**
             * Records the thread of the save.
             */
            @Override
            public <T extends Configuration> CompletableFuture<Boolean> write(Config<T> config) {
                saves.add(Thread.currentThread());
                return super.write(config);
            }
        });
        var config = this.players();
        this.loaded(config, this.stored("Steve", 5));
        saves.clear();
        var added = List.of(this.stored("Alex", 1), this.stored("Herobrine", 1), this.stored("Notch", 1));
        var tasks = new LinkedBlockingQueue<Runnable>();
        loader.server(server(tasks));

        var read = config.read();
        tasks.poll(60, TimeUnit.SECONDS).run();
        assertThat(await(read)).isTrue();

        assertThat(saves).hasSize(1).doesNotContain(Thread.currentThread());
        assertThat(added).allSatisfy(uuid -> assertThat(UUIDNameCache.get(uuid)).isNotEmpty());
    }

    /**
     * Checks that an instance that is not in memory can be saved again after it inserted its row during a full read, also
     * after that read failed.
     */
    @Test
    void anInstanceOutsideTheMemorySavesAgain() {
        var config = this.records();
        var data = new Record("Outside");

        var read = this.storage.hold(config);
        assertThat(await(config.write(data))).isTrue();
        data.level = 6;
        assertThat(await(config.write(data))).isTrue();
        this.storage.failsAtTheEnd = true;
        assertThat(this.storage.release(read)).isFalse();
        data.level = 7;

        assertThat(await(config.write(data))).isTrue();
        assertThat(this.storage.level(data.uuid())).isEqualTo(7);
    }

    /**
     * Checks that new data stays in memory if a full read finds the row that a save of it just inserted, before the save
     * ends.
     *
     * @param loader the test loader
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    void newDataStaysWhileItsInsertEnds(TestModLoader loader) throws InterruptedException {
        var tasks = new LinkedBlockingQueue<Runnable>();
        loader.server(server(tasks));
        var config = this.records();
        var created = new Record("Created");
        config.put(created);

        var end = this.storage.holdInsert();
        var write = config.write(created);
        StorageTestConfigs.awaitUntil("the row is inserted", () -> this.storage.table.containsKey(created.uuid()));
        var read = config.read();
        tasks.poll(60, TimeUnit.SECONDS).run();
        end.countDown();

        assertThat(await(write)).isTrue();
        assertThat(await(read)).isTrue();
        assertThat(config.uuidDataMap().get(created.uuid())).isSameAs(created);
    }

    /**
     * Checks that player data that code saves without a put can be saved again after a full read that is successful.
     */
    @Test
    void playerDataOutsideTheMemorySavesAgain() {
        var config = this.players();
        var data = new PlayerRecord("Outside");

        var read = this.storage.hold(config);
        assertThat(await(config.write(data, true))).isTrue();
        assertThat(this.storage.release(read)).isTrue();
        data.level = 7;

        assertThat(await(config.write(data, true))).isTrue();
        assertThat(this.storage.level(data.uuid())).isEqualTo(7);
    }

    /**
     * Checks that new data in the place of an instance that the first of two reloads removed gives way to a row that another
     * server added since then.
     */
    @Test
    void newDataBetweenTwoReloadsReplacesNoRow() {
        var config = this.records();
        var gone = this.loaded(config, this.stored("Gone", 5));
        var row = this.storage.table.remove(gone.uuid());
        var first = this.storage.hold(config);
        var firstEnd = this.storage.end;
        this.storage.table.put(gone.uuid(), row);
        var second = this.storage.holdWaiting(config);
        firstEnd.countDown();
        assertThat(await(first)).isTrue();
        assertThat(config.uuidDataMap()).isEmpty();
        var replacement = new Record("New");
        replacement.setUUID(gone.uuid());
        config.put(replacement);

        assertThat(this.storage.release(second)).isTrue();

        assertThat(config.uuidDataMap().get(gone.uuid()).level).isEqualTo(5);
    }

    /**
     * Checks that new data that code puts for a player while the read of the join still runs, as in a {@code LOG_IN}
     * listener, gives way to the stored row, at the first join of the player and at a later one. No save of the new data
     * replaces the row, also after the read.
     *
     * @param loader the test loader
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    void newDataDuringAJoinGivesWayToTheRow(TestModLoader loader) throws InterruptedException {
        var tasks = new LinkedBlockingQueue<Runnable>();
        loader.server(server(tasks));
        var config = this.players();
        var uuid = this.stored("Steve", 5);
        var player = player(uuid);

        for (var level : List.of(5, 6)) {
            var end = this.storage.holdRow();
            this.storage.onPlayerJoin(config, player);
            var created = new PlayerRecord("New");
            created.setUUID(uuid);
            config.put(created);
            config.write(created);
            var early = config.write(created, true);
            end.countDown();
            assertThat(await(early)).isFalse();
            tasks.poll(60, TimeUnit.SECONDS).run();

            var joined = config.uuidDataMap().get(uuid);
            assertThat(joined).isNotSameAs(created);
            assertThat(joined.level).isEqualTo(level);
            assertThat(await(config.write(created, true))).isFalse();
            assertThat(await(config.flushNow())).isTrue();
            assertThat(this.storage.level(uuid)).isEqualTo(level);

            joined.level = 6;
            assertThat(await(config.logout(player))).isTrue();
            assertThat(this.storage.level(uuid)).isEqualTo(6);
        }
    }

    /**
     * Checks that new data does not replace the data that the read of a join gave until the join ends on the server thread,
     * and that code can replace it after that.
     *
     * @param loader the test loader
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    void newDataDoesNotReplaceWhatTheJoinRead(TestModLoader loader) throws InterruptedException {
        var tasks = new LinkedBlockingQueue<Runnable>();
        loader.server(server(tasks));
        var config = this.players();
        var uuid = this.stored("Steve", 5);
        this.storage.onPlayerJoin(config, player(uuid));
        var finish = tasks.poll(60, TimeUnit.SECONDS);
        var created = new PlayerRecord("New");
        created.setUUID(uuid);

        config.put(created);
        assertThat(config.uuidDataMap().get(uuid).level).isEqualTo(5);
        assertThat(await(config.write(created, true))).isFalse();
        finish.run();
        assertThat(this.storage.level(uuid)).isEqualTo(5);

        var reset = new PlayerRecord("Reset");
        reset.setUUID(uuid);
        config.put(reset);
        assertThat(await(config.write(reset, true))).isTrue();
        assertThat(this.storage.level(uuid)).isEqualTo(reset.level);
    }

    /**
     * Checks that an object whose {@code put} was refused during a join, and that a save refused then too, replaces the data
     * and is saved if code puts it again after the join.
     *
     * @param loader the test loader
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    void aRefusedPutDuringAJoinStopsNoLaterSave(TestModLoader loader) throws InterruptedException {
        var tasks = new LinkedBlockingQueue<Runnable>();
        loader.server(server(tasks));
        var config = this.players();
        var uuid = this.stored("Steve", 5);
        this.storage.onPlayerJoin(config, player(uuid));
        var finish = tasks.poll(60, TimeUnit.SECONDS);
        var copy = new PlayerRecord("Copy");
        copy.setUUID(uuid);
        copy.level = 6;

        try (var log = LogCapture.atlantis()) {
            config.put(copy);
            assertThat(log.events(Level.WARN)).singleElement()
                    .satisfies(event -> assertThat(event.getMessage().getFormattedMessage()).contains(uuid.toString(), "until code puts it again"));
        }

        assertThat(await(config.write(copy, true))).isFalse();
        finish.run();
        assertThat(this.storage.level(uuid)).isEqualTo(5);

        config.put(copy);
        assertThat(config.uuidDataMap().get(uuid)).isSameAs(copy);
        assertThat(await(config.write(copy, true))).isTrue();
        assertThat(await(config.logout(player(uuid)))).isTrue();
        assertThat(this.storage.level(uuid)).isEqualTo(6);
    }

    /**
     * Checks that callbacks on a save and on a delete can wait for another thread that reads the same row.
     */
    @Test
    void aCallbackCanWaitForAReadOfTheRow() {
        var config = this.players();
        var created = new PlayerRecord("New");
        config.put(created);

        var inserted = this.storage.holdInsert();
        var saved = config.write(created, true).thenApply(written -> readElsewhere(config, created.uuid()));
        inserted.countDown();
        assertThat(await(saved)).isSameAs(created);

        var row = this.storage.holdRow();
        config.readPlayerData(created.uuid());
        StorageTestConfigs.awaitUntil("a read holds the row", () -> this.storage.rowEnd == null);
        var deleted = config.remove(created.uuid()).thenApply(removed -> readElsewhere(config, created.uuid()));
        row.countDown();
        assertThat(await(deleted)).isNull();
    }

    /**
     * Reads the row of a player on another thread and waits for it.
     *
     * @param config the config of the data
     * @param uuid the UUID of the player
     * @return the instance in memory, or {@code null} if there is no row
     */
    private static PlayerRecord readElsewhere(Config<PlayerRecord> config, UUID uuid) {
        return await(CompletableFuture.supplyAsync(() -> await(config.readPlayerData(uuid))));
    }

    /**
     * Checks that new data that code puts during the join of a player without a row stays and is saved.
     *
     * @param loader the test loader
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    void newDataDuringTheJoinOfANewPlayerStays(TestModLoader loader) throws InterruptedException {
        var tasks = new LinkedBlockingQueue<Runnable>();
        loader.server(server(tasks));
        var config = this.players();
        var created = new PlayerRecord("New");

        var end = this.storage.holdRow();
        this.storage.onPlayerJoin(config, player(created.uuid()));
        config.put(created);
        var early = config.write(created, true);
        end.countDown();
        tasks.poll(60, TimeUnit.SECONDS).run();

        assertThat(await(early)).isTrue();
        assertThat(config.uuidDataMap().get(created.uuid())).isSameAs(created);
        created.level = 7;
        assertThat(await(config.logout(player(created.uuid())))).isTrue();
        assertThat(this.storage.level(created.uuid())).isEqualTo(7);
    }

    /**
     * Checks that new data that code makes for an offline player without a read does not replace the row, with and without a
     * put, and that a login reads the row: after a refused save, and also without one if no login evicts data.
     */
    @Test
    void newDataForAnOfflinePlayerReplacesNoRow() {
        var config = this.players();
        for (var saves : List.of(true, false)) {
            Settings.get().setPlayerDataEvictionAlgorithm(saves ? Settings.EvictionMode.ALWAYS : Settings.EvictionMode.NEVER);
            var uuid = this.stored("Steve" + saves, 5);
            var created = new PlayerRecord("New");
            created.setUUID(uuid);
            if (saves) {
                assertThat(await(config.write(created, true))).isFalse();
            }

            config.put(created);
            if (saves) {
                assertThat(await(config.write(created, true))).isFalse();
            }

            config.login(player(uuid));
            assertThat(await(config.getAtLogin(uuid)).level).isEqualTo(5);
            assertThat(config.uuidDataMap().get(uuid).level).isEqualTo(5);
            assertThat(await(config.write(created, true))).isFalse();
            assertThat(this.storage.level(uuid)).isEqualTo(5);
            assertThat(config.readFailures()).isEmpty();
        }
    }

    /**
     * Checks that new data does not replace a row that another server added after the last full read, that the log names the
     * data once, and that the next full read gives the row.
     */
    @Test
    void newDataReplacesNoRowOfAnotherServer() {
        var config = this.records();
        assertThat(await(config.read())).isTrue();
        var added = this.stored("Added", 5);
        var created = new Record("New");
        created.setUUID(added);
        config.put(created);

        try (var log = LogCapture.atlantis()) {
            assertThat(await(config.write(created))).isFalse();
            assertThat(await(config.write(created))).isFalse();

            assertThat(log.events(Level.WARN)).singleElement()
                    .satisfies(event -> assertThat(event.getMessage().getFormattedMessage()).contains(config.name(), added.toString(), "did not read"));
        }

        assertThat(this.storage.level(added)).isEqualTo(5);
        assertThat(await(config.read())).isTrue();
        assertThat(config.uuidDataMap().get(added).level).isEqualTo(5);
    }

    /**
     * Checks that data still saves where this server knows the row: a copy in the place of evicted data, an object that code
     * holds after a logout, an old object after a reload, and new data after a delete or after a read that found no row.
     */
    @Test
    void dataSavesWhereTheRowIsKnown() {
        var records = this.records();
        var data = this.loaded(records, this.stored("Data", 5));
        records.evict(data.uuid());
        var copy = new Record("Copy");
        copy.setUUID(data.uuid());
        copy.level = 6;
        records.put(copy);
        assertThat(await(records.write(copy))).isTrue();
        assertThat(this.storage.level(data.uuid())).isEqualTo(6);

        assertThat(await(records.read())).isTrue();
        assertThat(records.uuidDataMap().get(data.uuid())).isNotSameAs(copy);
        copy.level = 7;
        assertThat(await(records.write(copy))).isTrue();
        assertThat(this.storage.level(data.uuid())).isEqualTo(7);

        records.evict(data.uuid());
        var second = new Record("Second");
        second.setUUID(data.uuid());
        second.level = 8;
        records.put(second);
        assertThat(await(records.write(second))).isTrue();
        assertThat(this.storage.level(data.uuid())).isEqualTo(8);

        await(records.remove(data.uuid()));
        var replacement = new Record("Replacement");
        replacement.setUUID(data.uuid());
        records.put(replacement);
        assertThat(await(records.write(replacement))).isTrue();
        assertThat(this.storage.table).containsKey(data.uuid());
    }

    /**
     * Checks that an object that code holds after the logout of its player saves its changes, also after the data left the
     * memory, and that new data after a read that found no row saves.
     */
    @Test
    void aHeldObjectSavesAfterTheLogout() {
        var config = this.players();
        var held = this.join(config, this.stored("Steve", 5));
        assertThat(await(config.logout(player(held.uuid())))).isTrue();
        assertThat(config.uuidDataMap()).isEmpty();

        held.level = 6;
        config.write(held);
        assertThat(await(config.flushNow())).isTrue();
        assertThat(this.storage.level(held.uuid())).isEqualTo(6);

        var created = new PlayerRecord("Created");
        assertThat(config.now(created.uuid())).isNull();
        config.put(created);
        assertThat(await(config.write(created, true))).isTrue();
        assertThat(this.storage.table).containsKey(created.uuid());
    }

    /**
     * Checks that a read of one row that does not decode does not stop the saves of the online player that uses its data.
     */
    @Test
    void aFailedReadOfARowInUseStopsNoSave() {
        var config = this.players();
        var held = this.join(config, this.stored("Steve", 5));
        this.storage.set(held.uuid(), "tags", "[broken");

        assertThat(config.readPlayerData(held.uuid())).failsWithin(60, TimeUnit.SECONDS);
        held.level = 6;

        assertThat(config.readFailures()).hasSize(1);
        assertThat(await(config.write(held, true))).isTrue();
        assertThat(this.storage.level(held.uuid())).isEqualTo(6);
        assertThat(config.readFailures()).isEmpty();
    }

    /**
     * Checks that new data that code puts during a full read does not replace a row that another server added and that does
     * not decode here.
     */
    @Test
    void newDataReplacesNoBrokenRow() {
        var config = this.records();
        assertThat(await(config.read())).isTrue();
        var added = this.stored("Added", 5);
        this.storage.set(added, "tags", "[broken");
        var replacement = new Record("New");
        replacement.setUUID(added);

        var read = this.storage.hold(config);
        config.put(replacement);
        assertThat(this.storage.release(read)).isFalse();

        assertThat(await(config.write(replacement))).isFalse();
        assertThat(this.storage.level(added)).isEqualTo(5);
    }

    /**
     * Checks that a put listener that throws, or that stops an instance, leaves no wrong data: an error changes nothing, and
     * a stopped instance is not in memory.
     */
    @Test
    void aPutListenerCanFailOrStopAReload() {
        var config = this.records();
        var data = this.loaded(config, this.stored("Data", 5));
        this.storage.set(data.uuid(), "level", "6");
        config.addPutListener(put -> {
            if (put.level == 6) {
                throw new IllegalStateException("The listener failed");
            }

            return put.level == 7;
        });

        assertThat(await(config.read())).isFalse();
        assertThat(config.uuidDataMap().get(data.uuid())).isSameAs(data);

        this.storage.set(data.uuid(), "level", "7");
        assertThat(await(config.read())).isTrue();
        assertThat(config.uuidDataMap()).isEmpty();
    }

    /**
     * Checks that the memory changes on the server thread, so that code that gets data and saves it in one tick never meets
     * a reload between the two.
     *
     * @param loader the test loader
     * @throws InterruptedException if the test is interrupted
     */
    @Test
    void theMemoryChangesOnTheServerThread(TestModLoader loader) throws InterruptedException {
        var tasks = new LinkedBlockingQueue<Runnable>();
        var config = this.records();
        var data = this.loaded(config, this.stored("Data", 5));
        loader.server(server(tasks));
        this.storage.set(data.uuid(), "level", "6");

        var read = config.read();
        var merge = tasks.poll(60, TimeUnit.SECONDS);
        assertThat(merge).isNotNull();
        assertThat(config.uuidDataMap().get(data.uuid())).isSameAs(data);

        merge.run();
        assertThat(config.uuidDataMap().get(data.uuid()).level).isEqualTo(6);
        assertThat(await(read)).isTrue();
    }

    /**
     * Checks that a reload ends if the server thread does not take the task, because it can wait for the reload itself.
     *
     * @param loader the test loader
     */
    @Test
    void aReloadEndsWithoutTheServerThread(TestModLoader loader) {
        var config = this.records();
        var data = this.loaded(config, this.stored("Data", 5));
        loader.server(server(new LinkedBlockingQueue<>()));
        this.storage.mergeTimeout = 100;
        this.storage.set(data.uuid(), "level", "6");

        assertThat(await(config.read())).isTrue();

        assertThat(config.uuidDataMap().get(data.uuid()).level).isEqualTo(6);
    }

    /**
     * Registers player data on the table.
     *
     * @return the config
     */
    private Config<PlayerRecord> players() {
        return StorageTestConfigs.register(PlayerRecord.class, "players", this.storage);
    }

    /**
     * Registers data that is not player data on the table.
     *
     * @return the config
     */
    private Config<Record> records() {
        return StorageTestConfigs.register(Record.class, "records", this.storage);
    }

    /**
     * Adds a row to the table, as another server does.
     *
     * @param name the name
     * @param level the level
     * @return the UUID of the row
     */
    private UUID stored(String name, int level) {
        var uuid = UUID.randomUUID();
        var row = new HashMap<String, String>();
        row.put("uuid", uuid.toString());
        row.put("name", name);
        row.put("level", Integer.toString(level));
        row.put("tags", "[]");
        this.storage.table.put(uuid, row);
        return uuid;
    }

    /**
     * Reads a row into memory.
     *
     * @param config the config of the data
     * @param uuid the UUID of the row
     * @param <T> the data type
     * @return the instance in memory
     */
    private <T extends Record> T loaded(Config<T> config, UUID uuid) {
        return await(this.storage.readFromUUID(config, uuid));
    }

    /**
     * Logs a player in and gets the data.
     *
     * @param config the config of the data
     * @param uuid the UUID of the player
     * @return the instance in memory
     */
    private PlayerRecord join(Config<PlayerRecord> config, UUID uuid) {
        config.login(player(uuid));
        return await(config.get(uuid));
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
     * A database storage whose table is a map. The query of all rows reads them at its start, and can wait then.
     */
    private static final class TableDatabase extends Database {

        private final Map<UUID, Map<String, String>> table = new ConcurrentHashMap<>();
        private final List<String> columns = new ArrayList<>();
        private String name = "";
        private volatile boolean failing;
        private volatile boolean failsAtTheEnd;
        private volatile long mergeTimeout = 60_000;
        private volatile @Nullable CountDownLatch started;
        private volatile @Nullable CountDownLatch end;
        private volatile @Nullable CountDownLatch rowEnd;
        private volatile @Nullable CountDownLatch insertEnd;

        /**
         * Creates the storage with an empty table.
         */
        TableDatabase() {
            super("jdbc:mysql://localhost:1/none", "table", 1);
        }

        /**
         * @return the time that the test chose
         */
        @Override
        long mergeTimeout() {
            return this.mergeTimeout;
        }

        /**
         * @return the table name of the schema
         */
        String table() {
            return this.name;
        }

        /**
         * Gets the level in a row.
         *
         * @param uuid the UUID of the row
         * @return the level
         */
        int level(UUID uuid) {
            return Integer.parseInt(this.table.get(uuid).get("level"));
        }

        /**
         * Changes a column of a row, as another server does.
         *
         * @param uuid the UUID of the row
         * @param column the column
         * @param value the new value
         */
        void set(UUID uuid, String column, String value) {
            var row = new HashMap<>(this.table.get(uuid));
            row.put(column, value);
            this.table.put(uuid, row);
        }

        /**
         * Starts a full read and waits until its query has read the rows. The query ends with {@link #release}.
         *
         * @param config the config to read
         * @return the future of the read
         */
        CompletableFuture<Boolean> hold(Config<?> config) {
            var started = new CountDownLatch(1);
            this.end = new CountDownLatch(1);
            this.started = started;
            var read = config.read();
            TableDatabase.await(started);
            return read;
        }

        /**
         * Starts a full read whose query waits until {@link #release}, while another full read still runs.
         *
         * @param config the config to read
         * @return the future of the read
         */
        CompletableFuture<Boolean> holdWaiting(Config<?> config) {
            this.end = new CountDownLatch(1);
            this.started = new CountDownLatch(1);
            return config.read();
        }

        /**
         * Lets the next query of one row wait.
         *
         * @return the latch that lets the query go on
         */
        CountDownLatch holdRow() {
            var end = new CountDownLatch(1);
            this.rowEnd = end;
            return end;
        }

        /**
         * Lets the next insert wait after it added its row.
         *
         * @return the latch that lets the insert end
         */
        CountDownLatch holdInsert() {
            var end = new CountDownLatch(1);
            this.insertEnd = end;
            return end;
        }

        /**
         * Lets the query end and waits for the read.
         *
         * @param read the future of the read
         * @return the result of the read
         */
        boolean release(CompletableFuture<Boolean> read) {
            this.end.countDown();
            return StorageTestConfigs.await(read);
        }

        /**
         * Waits for a latch.
         *
         * @param latch the latch
         */
        private static void await(CountDownLatch latch) {
            try {
                if (!latch.await(60, TimeUnit.SECONDS)) {
                    throw new AssertionError("The query did not go on");
                }
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }

        /**
         * Sets the schema and the queries without a connection.
         */
        @Override
        public <T extends Configuration> void init(Config<T> config, String modId, String key, String path, Gson gson, T configuration, ClassHolder<T> classes) {
            var schema = Schema.of(modId, path.toLowerCase(), classes.getConfigurationClass());
            this.name = schema.table();
            schema.elements().forEach(element -> this.columns.add(element.name()));
            try {
                ReflectionUtils.field(Database.class, "schema").set(this, schema);
                ReflectionUtils.field(Database.class, "queries").set(this, Queries.of(modId, schema));
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        /**
         * @return a connection stub
         * @throws SQLException if the database is down
         */
        @Override
        public Connection connection() throws SQLException {
            if (this.failing) {
                throw new SQLException("No database");
            }

            return mock(Connection.class);
        }

        /**
         * Creates a statement that runs on the map.
         *
         * @param connection ignored
         * @param sql one of the queries of the storage
         * @param values the values of the parameters
         * @return the statement
         * @throws SQLException if a stub fails
         */
        @Override
        public PreparedStatement prepareStatement(Connection connection, String sql, List<@Nullable String> values) throws SQLException {
            var queries = this.queries();
            var statement = mock(PreparedStatement.class);
            when(statement.executeQuery()).thenAnswer(invocation -> sql.equals(queries.selectAll) ? this.selectAll() : this.select(UUID.fromString(values.getFirst())));
            when(statement.executeUpdate()).thenAnswer(invocation -> sql.equals(queries.updateElement) ? this.update(values) : this.insert(values));
            when(statement.execute()).thenAnswer(invocation -> this.table.remove(UUID.fromString(values.getFirst())) != null);
            return statement;
        }

        /**
         * Reads all rows, then waits if the test holds the query.
         *
         * @return the rows
         * @throws SQLException if a stub fails
         */
        private ResultSet selectAll() throws SQLException {
            var rows = List.copyOf(this.table.values());
            var started = this.started;
            var end = this.end;
            if (started != null) {
                this.started = null;
                started.countDown();
                TableDatabase.await(end);
            }

            var fails = this.failsAtTheEnd;
            this.failsAtTheEnd = false;
            return TableDatabase.result(rows, fails);
        }

        /**
         * Reads one row, after it waited if the test holds the query.
         *
         * @param uuid the UUID of the row
         * @return the row, if there is one
         * @throws SQLException if a stub fails
         */
        private ResultSet select(UUID uuid) throws SQLException {
            var end = this.rowEnd;
            if (end != null) {
                this.rowEnd = null;
                TableDatabase.await(end);
            }

            var row = this.table.get(uuid);
            return TableDatabase.result(row == null ? List.of() : List.of(row), false);
        }

        /**
         * Updates a row.
         *
         * @param values the values of each column but the UUID, then the UUID
         * @return the number of rows
         */
        private int update(List<@Nullable String> values) {
            var insert = new ArrayList<@Nullable String>(values.subList(0, values.size() - 1));
            insert.add(this.columns.indexOf("uuid"), values.getLast());
            return this.table.computeIfPresent(UUID.fromString(values.getLast()), (uuid, row) -> this.row(insert)) == null ? 0 : 1;
        }

        /**
         * Inserts a row, then waits if the test holds the insert.
         *
         * @param values the values of each column
         * @return the number of rows
         * @throws SQLException if there is a row with the UUID
         */
        private int insert(List<@Nullable String> values) throws SQLException {
            var row = this.row(values);
            if (this.table.putIfAbsent(UUID.fromString(row.get("uuid")), row) != null) {
                throw new SQLIntegrityConstraintViolationException("Duplicate entry", "23000", 1062);
            }

            var end = this.insertEnd;
            if (end != null) {
                this.insertEnd = null;
                TableDatabase.await(end);
            }

            return 1;
        }

        /**
         * Names the values of a row.
         *
         * @param values the values of each column
         * @return the values by column
         */
        private Map<String, String> row(List<@Nullable String> values) {
            var row = new HashMap<String, String>();
            for (var i = 0; i < values.size(); i++) {
                row.put(this.columns.get(i), values.get(i));
            }

            return row;
        }

        /**
         * Creates a result.
         *
         * @param rows the rows
         * @param fails fails after the last row
         * @return the result
         * @throws SQLException if a stub fails
         */
        private static ResultSet result(List<Map<String, String>> rows, boolean fails) throws SQLException {
            var result = mock(ResultSet.class);
            var next = new int[]{-1};
            when(result.next()).thenAnswer(invocation -> {
                next[0]++;
                if (fails && next[0] == rows.size()) {
                    throw new SQLException("Query execution was interrupted");
                }

                return next[0] < rows.size();
            });
            var read = new AtomicReference<@Nullable String>();
            Function<InvocationOnMock, @Nullable String> column = invocation -> {
                read.set(rows.get(next[0]).get(invocation.<String>getArgument(0)));
                return read.get();
            };
            when(result.getString(anyString())).thenAnswer(column::apply);
            when(result.getInt(anyString())).thenAnswer(invocation -> {
                var value = column.apply(invocation);
                return value == null ? 0 : Integer.parseInt(value);
            });
            when(result.getDouble(anyString())).thenAnswer(invocation -> {
                var value = column.apply(invocation);
                return value == null ? 0 : Double.parseDouble(value);
            });
            when(result.getBytes(anyString())).thenAnswer(invocation -> {
                var value = column.apply(invocation);
                return value == null ? null : value.getBytes(StandardCharsets.UTF_8);
            });
            when(result.wasNull()).thenAnswer(invocation -> read.get() == null);
            return result;
        }
    }
}
