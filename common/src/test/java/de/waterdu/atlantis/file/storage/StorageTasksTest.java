package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Checks that storage futures complete when a task throws an error that the task does not catch.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class StorageTasksTest {

    /**
     * Checks that a runtime exception completes the future with the fallback.
     */
    @Test
    void anExceptionCompletesTheFutureWithTheFallback() {
        var result = new CompletableFuture<Boolean>();

        StorageTasks.guarded(result, false, "test", () -> {
            throw new IllegalStateException("broken");
        }).run();

        assertThat(result).isCompletedWithValue(false);
    }

    /**
     * Checks that an error, which is not an exception, also completes the future with the fallback.
     */
    @Test
    void anErrorCompletesTheFutureWithTheFallback() {
        var result = new CompletableFuture<String>();

        StorageTasks.guarded(result, "fallback", "test", () -> {
            throw new StackOverflowError();
        }).run();

        assertThat(result).isCompletedWithValue("fallback");
    }

    /**
     * Checks that tickets taken later are higher.
     */
    @Test
    void ticketsIncrease() {
        var first = StorageTasks.Sequencer.ticket();
        var second = StorageTasks.Sequencer.ticket();

        assertThat(second).isGreaterThan(first);
    }

    /**
     * Checks that a write of a key that has no record is never stale.
     */
    @Test
    void aKeyWithoutARecordIsNotStale() {
        var sequencer = new StorageTasks.Sequencer();

        assertThat(sequencer.isStale("key", StorageTasks.Sequencer.ticket())).isFalse();
    }

    /**
     * Checks that a write whose ticket is older than the recorded one is stale, and a newer one is not.
     */
    @Test
    void anOlderTicketIsStaleAfterANewerRecord() {
        var sequencer = new StorageTasks.Sequencer();
        var older = StorageTasks.Sequencer.ticket();
        var recorded = StorageTasks.Sequencer.ticket();
        var newer = StorageTasks.Sequencer.ticket();

        sequencer.record("key", recorded);

        assertThat(sequencer.isStale("key", older)).isTrue();
        assertThat(sequencer.isStale("key", recorded)).isFalse();
        assertThat(sequencer.isStale("key", newer)).isFalse();
        assertThat(sequencer.isStale("other", older)).isFalse();
    }

    /**
     * Checks that a record of an older ticket does not lower the recorded ticket.
     */
    @Test
    void anOlderRecordDoesNotLowerTheLatestTicket() {
        var sequencer = new StorageTasks.Sequencer();
        var older = StorageTasks.Sequencer.ticket();
        var newer = StorageTasks.Sequencer.ticket();

        sequencer.record("key", newer);
        sequencer.record("key", older);

        assertThat(sequencer.isStale("key", older)).isTrue();
    }

    /**
     * Checks that the lock of a key is free while a callback runs, and that the result of a second change that ends in that
     * time comes after the callback of the first one.
     */
    @Test
    void theResultsOfAKeyComeInTheOrderOfTheChanges() {
        var sequencer = new StorageTasks.Sequencer();
        var results = new CopyOnWriteArrayList<String>();
        var first = new CompletableFuture<String>();
        var second = new CompletableFuture<String>();
        second.thenAccept(results::add);
        first.thenAccept(result -> {
            await(CompletableFuture.runAsync(() -> sequencer.change("key", second, outcome -> outcome.complete("second"))));
            results.add(result);
        });

        sequencer.change("key", first, outcome -> outcome.complete("first"));

        assertThat(results).containsExactly("first", "second");
    }

    /**
     * Checks that a change that throws frees the lock of its key, and that a result that it already gave stays.
     */
    @Test
    void aChangeThatThrowsFreesTheKey() {
        var sequencer = new StorageTasks.Sequencer();
        var result = new CompletableFuture<Boolean>();

        assertThatThrownBy(() -> sequencer.change("key", result, outcome -> {
            outcome.complete(true);
            throw new IllegalStateException("broken after the result");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(result).isCompletedWithValue(true);
        assertThat(sequencer.lockOf("key").isLocked()).isFalse();
    }

    /**
     * Checks that the fallback does not replace a result that the task already set.
     */
    @Test
    void theFallbackDoesNotReplaceAResult() {
        var result = new CompletableFuture<Boolean>();

        StorageTasks.guarded(result, false, "test", () -> {
            result.complete(true);
            throw new IllegalStateException("broken after the result");
        }).run();

        assertThat(result).isCompletedWithValue(true);
    }

    /**
     * Checks that a database write that fails with an exception other than {@link java.sql.SQLException} completes
     * with {@code false}. The database is not initialized, so it has no connection pool.
     */
    @Test
    void aDatabaseWriteThatThrowsCompletesWithFalse() {
        var config = StorageTestConfigs.data(new Volatile());
        var database = new Database("jdbc:mysql://localhost:1/", "test", 1);

        assertThat(await(database.writeSpecific(config, StorageTestConfigs.newData(1)))).isFalse();
    }

    /**
     * Checks that a database read that fails with an exception other than {@link java.sql.SQLException} completes
     * with {@code false}.
     */
    @Test
    void aDatabaseReadThatThrowsCompletesWithFalse() {
        var config = StorageTestConfigs.data(new Volatile());
        var database = new Database("jdbc:mysql://localhost:1/", "test", 1);

        assertThat(await(database.readAll(config, null, null))).isFalse();
    }
}
