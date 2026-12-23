package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.storage.RowStates.Memory;
import de.waterdu.atlantis.file.storage.RowStates.Outcome;
import de.waterdu.atlantis.file.storage.RowStates.Row;
import de.waterdu.atlantis.file.storage.RowStates.State;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the transitions of {@link RowStates}.
 */
class RowStatesTest {

    private static final UUID ROW = new UUID(0, 1);
    private static final UUID OTHER = new UUID(0, 2);

    private static final Object DATA = new Object();
    private static final Object NEW = new Object();

    private final RowStates rows = new RowStates();

    /**
     * Checks that a row that nothing read is unread but did not fail, that a query that fails is recorded only if no
     * instance is in memory, and that a read that finds the row or no row ends the failure.
     */
    @Test
    void aFailedQueryIsAFailure() {
        assertThat(this.rows.of(ROW)).isEqualTo(State.UNREAD);
        assertThat(this.rows.isFailed(ROW)).isFalse();
        assertThat(this.rows.unread(ROW, () -> true)).isFalse();
        assertThat(this.rows.isFailed(ROW)).isFalse();

        assertThat(this.rows.unread(ROW, () -> false)).isTrue();
        assertThat(this.rows.isFailed(ROW)).isTrue();
        assertThat(this.rows.isFailed(OTHER)).isFalse();

        assertThat(this.rows.found(ROW, DATA, () -> DATA)).isTrue();
        assertThat(this.rows.of(ROW)).isEqualTo(State.KNOWN);
        assertThat(this.rows.isFailed(ROW)).isFalse();

        this.rows.unread(ROW, () -> false);
        assertThat(this.rows.known(ROW)).isTrue();
        assertThat(this.rows.known(ROW)).isFalse();
    }

    /**
     * Checks that a row that is found while other data stays in memory is covered, also after a later query that fails, that
     * a known row is not, and that a row without data in memory is not.
     */
    @Test
    void otherDataInMemoryCoversARow() {
        this.rows.found(ROW, DATA, () -> NEW);
        assertThat(this.rows.of(ROW)).isEqualTo(State.COVERED);
        this.rows.unread(ROW, () -> true);
        assertThat(this.rows.of(ROW)).isEqualTo(State.COVERED);

        this.rows.broken(ROW, () -> true);
        this.rows.unread(ROW, () -> false);
        assertThat(this.rows.of(ROW)).isEqualTo(State.BROKEN);
        assertThat(this.rows.found(ROW, DATA, () -> NEW)).isFalse();
        assertThat(this.rows.of(ROW)).isEqualTo(State.COVERED);

        this.rows.found(OTHER, DATA, () -> null);
        assertThat(this.rows.isFailed(OTHER)).isFalse();
        this.rows.known(OTHER);
        this.rows.found(OTHER, DATA, () -> NEW);
        assertThat(this.rows.of(OTHER)).isEqualTo(State.KNOWN);
    }

    /**
     * Checks that a row that does not decode is broken, unless the instance in memory continues it.
     */
    @Test
    void aKnownRowInMemoryDoesNotBreak() {
        this.rows.known(ROW);
        assertThat(this.rows.broken(ROW, () -> true)).isFalse();
        assertThat(this.rows.of(ROW)).isEqualTo(State.KNOWN);

        assertThat(this.rows.broken(ROW, () -> false)).isTrue();
        assertThat(this.rows.of(ROW)).isEqualTo(State.BROKEN);
        assertThat(this.rows.broken(OTHER, () -> true)).isTrue();
        assertThat(this.rows.of(OTHER)).isEqualTo(State.BROKEN);
    }

    /**
     * Checks that a full read that starts or fails changes no state.
     */
    @Test
    void aFailedFullReadChangesNoState() {
        this.rows.known(ROW);

        this.rows.startFullRead();
        this.rows.failFullRead();

        assertThat(this.rows.of(ROW)).isEqualTo(State.KNOWN);
        assertThat(this.rows.isFailed(OTHER)).isFalse();
    }

    /**
     * Checks that a full read that ends gives the rows their new states, forgets the states of rows that are gone, and
     * keeps a failure of its own time. The memory changes under the lock, and the states also change if that fails.
     */
    @Test
    void aFullReadEndsTheFailures() {
        var broken = new UUID(0, 3);
        this.rows.broken(OTHER, () -> false);
        this.rows.startFullRead();
        this.rows.broken(broken, () -> false);
        var locked = new AtomicBoolean();

        assertThatThrownBy(() -> this.rows.endFullRead(Map.of(ROW, State.COVERED), () -> {
            locked.set(Thread.holdsLock(this.rows));
            throw new IllegalStateException();
        })).isInstanceOf(IllegalStateException.class);

        assertThat(locked).isTrue();
        assertThat(this.rows.of(ROW)).isEqualTo(State.COVERED);
        assertThat(this.rows.of(broken)).isEqualTo(State.BROKEN);
        assertThat(this.rows.isFailed(OTHER)).isFalse();
        assertThat(this.rows.of(OTHER)).isEqualTo(State.UNREAD);
    }

    /**
     * Checks that a full read knows the changes that ran at its start and those that started since then, but not those that
     * ended before.
     */
    @Test
    void aFullReadKnowsTheChangesOfItsTime() {
        var ended = new UUID(0, 3);
        this.rows.beginChange(ended);
        this.rows.endChange(ended);
        this.rows.beginChange(ROW);
        this.rows.beginChange(ROW);
        this.rows.endChange(ROW);

        this.rows.startFullRead();
        this.rows.endChange(ROW);
        this.rows.beginChange(OTHER);
        this.rows.endChange(OTHER);

        assertThat(this.rows.changed()).containsExactlyInAnyOrder(ROW, OTHER);
    }

    /**
     * Checks what a full read does with the memory for a row that is known and that nothing changed.
     */
    @Test
    void theOutcomeForAKnownRow() {
        this.rows.known(ROW);
        this.rows.startFullRead();

        assertThat(this.rows.outcome(ROW, Row.READ, Memory.ABSENT)).isEqualTo(Outcome.LOAD);
        assertThat(this.rows.outcome(ROW, Row.READ, Memory.JOINING)).isEqualTo(Outcome.KEEP);
        assertThat(this.rows.outcome(ROW, Row.READ, Memory.FREE)).isEqualTo(Outcome.LOAD);
        assertThat(this.rows.outcome(ROW, Row.MISSING, Memory.FREE)).isEqualTo(Outcome.DROP);
        assertThat(this.rows.outcome(ROW, Row.BROKEN, Memory.FREE)).isEqualTo(Outcome.DROP);
        for (var row : Row.values()) {
            assertThat(this.rows.outcome(ROW, row, Memory.IN_USE)).isEqualTo(Outcome.KEEP);
            assertThat(this.rows.stateAfter(ROW, row, Memory.IN_USE, Outcome.KEEP)).isEqualTo(State.KNOWN);
        }

        assertThat(this.rows.stateAfter(ROW, Row.READ, Memory.ABSENT, Outcome.LOAD)).isEqualTo(State.KNOWN);
        assertThat(this.rows.stateAfter(ROW, Row.BROKEN, Memory.FREE, Outcome.DROP)).isEqualTo(State.BROKEN);
        assertThat(this.rows.stateAfter(ROW, Row.MISSING, Memory.FREE, Outcome.DROP)).isNull();
    }

    /**
     * Checks that a row that changed during the full read is never taken from it.
     */
    @Test
    void theOutcomeForAChangedRow() {
        this.rows.known(ROW);
        this.rows.startFullRead();
        this.rows.beginChange(ROW);

        for (var row : Row.values()) {
            assertThat(this.rows.outcome(ROW, row, Memory.ABSENT)).isEqualTo(Outcome.READ_AGAIN);
            assertThat(this.rows.outcome(ROW, row, Memory.FREE)).isEqualTo(Outcome.KEEP);
        }
    }

    /**
     * Checks that new data stays while a write of it runs, because the row that the full read found can be its own, and that
     * the write decides the state.
     */
    @Test
    void theOutcomeWhileNewDataIsWritten() {
        this.rows.startFullRead();
        this.rows.beginChange(ROW);

        assertThat(this.rows.outcome(ROW, Row.READ, Memory.IN_USE)).isEqualTo(Outcome.KEEP);
        assertThat(this.rows.stateAfter(ROW, Row.READ, Memory.IN_USE, Outcome.KEEP)).isNull();

        this.rows.refuse(ROW, NEW);
        assertThat(this.rows.outcome(ROW, Row.READ, Memory.IN_USE)).isEqualTo(Outcome.LOAD);
    }

    /**
     * Checks that a stored row that was read replaces the data that hid it, also if that data is in use, and that new data
     * without a stored row stays and is known.
     */
    @Test
    void theOutcomeForAHiddenRow() {
        this.rows.unread(ROW, () -> false);
        this.rows.startFullRead();

        for (var memory : List.of(Memory.ABSENT, Memory.JOINING, Memory.FREE, Memory.IN_USE)) {
            assertThat(this.rows.outcome(ROW, Row.READ, memory)).isEqualTo(Outcome.LOAD);
        }

        assertThat(this.rows.outcome(OTHER, Row.READ, Memory.IN_USE)).isEqualTo(Outcome.LOAD);
        assertThat(this.rows.stateAfter(OTHER, Row.BROKEN, Memory.IN_USE, Outcome.KEEP)).isEqualTo(State.BROKEN);
        assertThat(this.rows.outcome(OTHER, Row.READ, Memory.JOINING)).as("the read of the join still runs").isEqualTo(Outcome.KEEP);
        assertThat(this.rows.stateAfter(OTHER, Row.READ, Memory.JOINING, Outcome.KEEP)).isNull();
        assertThat(this.rows.outcome(ROW, Row.MISSING, Memory.IN_USE)).isEqualTo(Outcome.KEEP);
        assertThat(this.rows.stateAfter(ROW, Row.MISSING, Memory.IN_USE, Outcome.KEEP)).isEqualTo(State.KNOWN);
        assertThat(this.rows.stateAfter(ROW, Row.BROKEN, Memory.IN_USE, Outcome.KEEP)).isEqualTo(State.BROKEN);
        assertThat(this.rows.outcome(ROW, Row.READ, Memory.PINNED)).isEqualTo(Outcome.KEEP);
        assertThat(this.rows.stateAfter(ROW, Row.READ, Memory.PINNED, Outcome.KEEP)).isEqualTo(State.COVERED);
    }

    /**
     * Checks that new data only inserts, that a refusal covers only a row that nothing read, and that only the first refusal
     * of an object counts as new. The object still only inserts after the row is known, until it stores the row.
     */
    @Test
    void newDataOnlyInserts() {
        assertThat(this.rows.canWrite(ROW, NEW)).isFalse();
        assertThat(this.rows.refuse(ROW, NEW)).isTrue();
        assertThat(this.rows.of(ROW)).isEqualTo(State.COVERED);
        assertThat(this.rows.refuse(ROW, NEW)).isFalse();

        this.rows.known(ROW);
        assertThat(this.rows.canWrite(ROW, NEW)).isFalse();
        assertThat(this.rows.canReplace(ROW, NEW, () -> true)).isFalse();
        assertThat(this.rows.canWrite(ROW, DATA)).isTrue();
        this.rows.refuse(ROW, NEW);
        assertThat(this.rows.of(ROW)).isEqualTo(State.KNOWN);

        this.rows.enter(ROW, NEW);
        assertThat(this.rows.of(ROW)).isEqualTo(State.UNREAD);
        this.rows.stored(ROW, NEW, () -> true);
        assertThat(this.rows.canWrite(ROW, NEW)).isTrue();

        this.rows.broken(OTHER, () -> false);
        assertThat(this.rows.canWrite(OTHER, DATA)).isFalse();
        this.rows.refuse(OTHER, DATA);
        assertThat(this.rows.of(OTHER)).isEqualTo(State.BROKEN);
    }

    /**
     * Checks which instance can replace a row that was not known when its write started: the one that inserted the row, and
     * the one in memory after the row became known.
     */
    @Test
    void aLateWriteReplacesOnlyItsOwnRow() {
        assertThat(this.rows.canReplace(ROW, DATA, () -> true)).isFalse();

        this.rows.stored(ROW, DATA, () -> false);
        assertThat(this.rows.of(ROW)).isEqualTo(State.UNREAD);
        assertThat(this.rows.canReplace(ROW, DATA, () -> false)).isTrue();
        assertThat(this.rows.canReplace(ROW, NEW, () -> false)).isFalse();

        this.rows.known(ROW);
        assertThat(this.rows.canReplace(ROW, NEW, () -> true)).isTrue();
        assertThat(this.rows.canReplace(ROW, NEW, () -> false)).isFalse();
    }

    /**
     * Checks that an instance that left the memory while its row was known can still write the row after the row is
     * forgotten, and makes it known when it comes back, and that other data cannot. An instance that left while its row was
     * not known only inserts.
     */
    @Test
    void anInstanceKeepsItsRightAfterItLeaves() {
        this.rows.known(ROW);
        this.rows.leave(ROW, DATA);
        this.rows.forget(ROW);
        assertThat(this.rows.canWrite(ROW, DATA)).isTrue();
        assertThat(this.rows.canWrite(ROW, NEW)).isFalse();
        this.rows.enter(ROW, DATA);
        assertThat(this.rows.of(ROW)).isEqualTo(State.KNOWN);

        this.rows.leave(OTHER, NEW);
        this.rows.known(OTHER);
        assertThat(this.rows.canWrite(OTHER, NEW)).isFalse();

        this.rows.broken(OTHER, () -> false);
        this.rows.forget(OTHER);
        assertThat(this.rows.of(OTHER)).isEqualTo(State.BROKEN);
    }

    /**
     * Checks that new data cannot take the place of data that was read, but that data that continues the row can, and that
     * new data can take the place of other new data. The refusal ends when code puts the data again after that.
     */
    @Test
    void newDataDoesNotTakeThePlaceOfReadData() {
        assertThat(this.rows.admits(ROW, NEW)).isTrue();

        this.rows.known(ROW);
        assertThat(this.rows.admits(ROW, NEW)).isFalse();
        assertThat(this.rows.canWrite(ROW, NEW)).isFalse();
        assertThat(this.rows.refuse(ROW, NEW)).isFalse();
        this.rows.enter(ROW, NEW);
        assertThat(this.rows.canWrite(ROW, NEW)).isTrue();
        this.rows.leave(ROW, DATA);
        assertThat(this.rows.admits(ROW, DATA)).isTrue();
    }
}
