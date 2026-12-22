package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.storage.RowStates.State;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the transitions of {@link RowStates}.
 */
class RowStatesTest {

    private static final UUID ROW = new UUID(0, 1);
    private static final UUID OTHER = new UUID(0, 2);

    private final RowStates rows = new RowStates();

    /**
     * Checks that a query that fails makes a row unread only if no instance is in memory, and that a read that finds the
     * row or no row ends this.
     */
    @Test
    void aFailedQueryMakesARowUnread() {
        assertThat(this.rows.unread(ROW, () -> true)).isFalse();
        assertThat(this.rows.of(ROW)).isEqualTo(State.KNOWN);

        assertThat(this.rows.unread(ROW, () -> false)).isTrue();
        assertThat(this.rows.of(ROW)).isEqualTo(State.UNREAD);
        assertThat(this.rows.of(OTHER)).isEqualTo(State.KNOWN);

        assertThat(this.rows.found(ROW, () -> true)).isTrue();
        assertThat(this.rows.of(ROW)).isEqualTo(State.KNOWN);

        this.rows.unread(ROW, () -> false);
        assertThat(this.rows.known(ROW)).isTrue();
        assertThat(this.rows.known(ROW)).isFalse();
    }

    /**
     * Checks that an unread or broken row that is found while other data is in memory is covered, also after a later
     * query that fails, and that a known row is not.
     */
    @Test
    void otherDataInMemoryCoversARow() {
        this.rows.unread(ROW, () -> false);
        this.rows.found(ROW, () -> false);
        assertThat(this.rows.of(ROW)).isEqualTo(State.COVERED);
        this.rows.unread(ROW, () -> true);
        assertThat(this.rows.of(ROW)).isEqualTo(State.COVERED);

        this.rows.broken(ROW);
        this.rows.unread(ROW, () -> false);
        assertThat(this.rows.of(ROW)).isEqualTo(State.BROKEN);
        this.rows.found(ROW, () -> false);
        assertThat(this.rows.of(ROW)).isEqualTo(State.COVERED);

        this.rows.found(OTHER, () -> false);
        this.rows.covered(OTHER);
        assertThat(this.rows.of(OTHER)).isEqualTo(State.KNOWN);
    }

    /**
     * Checks that a full read that fails makes the table unread, except the rows that were read or written into memory
     * since its start.
     */
    @Test
    void aFailedFullReadKeepsTheRowsOfItsTime() {
        var before = new UUID(0, 3);
        var written = new UUID(0, 4);
        var late = new UUID(0, 5);
        this.rows.known(before);
        var read = this.rows.startFullRead(() -> {});
        this.rows.found(ROW, () -> true);
        this.rows.written(written, () -> true);
        this.rows.written(late, () -> false);

        this.rows.failFullRead(read);

        assertThat(this.rows.of(ROW)).isEqualTo(State.KNOWN);
        assertThat(this.rows.of(written)).isEqualTo(State.KNOWN);
        assertThat(this.rows.of(before)).isEqualTo(State.UNREAD);
        assertThat(this.rows.of(late)).isEqualTo(State.UNREAD);
        assertThat(this.rows.of(OTHER)).isEqualTo(State.UNREAD);
    }

    /**
     * Checks that a full read that ends makes the table known, keeps the broken and covered rows that it found, and
     * forgets those that are gone.
     */
    @Test
    void aFullReadEndsTheFailures() {
        var broken = new UUID(0, 3);
        this.rows.failFullRead(this.rows.startFullRead(() -> {}));
        this.rows.broken(OTHER);
        var read = this.rows.startFullRead(() -> {});
        this.rows.found(ROW, () -> false);
        this.rows.broken(broken);

        assertThat(this.rows.endFullRead(read, Set.of(ROW, broken))).containsExactly(OTHER);

        assertThat(this.rows.of(ROW)).isEqualTo(State.COVERED);
        assertThat(this.rows.of(broken)).isEqualTo(State.BROKEN);
        assertThat(this.rows.of(OTHER)).isEqualTo(State.KNOWN);
    }

    /**
     * Checks that a full read that another one overtook changes nothing, whether it fails or ends.
     */
    @Test
    void onlyTheNewestFullReadCounts() {
        var first = this.rows.startFullRead(() -> {});
        var second = this.rows.startFullRead(() -> {});
        this.rows.endFullRead(second, Set.of());

        this.rows.failFullRead(first);
        assertThat(this.rows.of(ROW)).isEqualTo(State.KNOWN);

        this.rows.failFullRead(this.rows.startFullRead(() -> {}));
        this.rows.endFullRead(first, Set.of());
        assertThat(this.rows.of(ROW)).isEqualTo(State.UNREAD);
    }

    /**
     * Checks that a broken row that decodes again while other data is in memory is covered, and that this does not count
     * as the end of its failure.
     */
    @Test
    void aBrokenRowBecomesCovered() {
        this.rows.broken(ROW);

        assertThat(this.rows.found(ROW, () -> false)).isFalse();

        assertThat(this.rows.of(ROW)).isEqualTo(State.COVERED);
        assertThat(this.rows.hasFailure(ROW)).isTrue();
    }

    /**
     * Checks that an insert that finds a row covers it only if the row is unread, by its own state or by that of the
     * table.
     */
    @Test
    void anInsertThatFindsARowCoversAnUnreadRow() {
        assertThat(this.rows.covered(ROW)).isFalse();
        assertThat(this.rows.of(ROW)).isEqualTo(State.KNOWN);

        this.rows.unread(ROW, () -> false);
        assertThat(this.rows.covered(ROW)).isTrue();
        assertThat(this.rows.of(ROW)).isEqualTo(State.COVERED);

        this.rows.broken(ROW);
        assertThat(this.rows.covered(ROW)).isFalse();
        assertThat(this.rows.of(ROW)).isEqualTo(State.BROKEN);

        this.rows.failFullRead(this.rows.startFullRead(() -> {}));
        assertThat(this.rows.hasFailure(OTHER)).isFalse();
        assertThat(this.rows.covered(OTHER)).isTrue();
        assertThat(this.rows.of(OTHER)).isEqualTo(State.COVERED);
    }

    /**
     * Checks that a full read clears the memory under the lock of the states, before it forgets the known rows, so that a
     * read of a row ends either before both or after both.
     */
    @Test
    void aFullReadClearsTheMemoryInOneStep() {
        var locked = new AtomicBoolean();
        this.rows.known(ROW);

        var read = this.rows.startFullRead(() -> {
            locked.set(Thread.holdsLock(this.rows));
            this.rows.known(OTHER);
        });
        this.rows.failFullRead(read);

        assertThat(locked).isTrue();
        assertThat(this.rows.of(ROW)).isEqualTo(State.UNREAD);
        assertThat(this.rows.of(OTHER)).isEqualTo(State.UNREAD);
    }
}
