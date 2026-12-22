package de.waterdu.atlantis.file.storage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Holds what this server knows about each row of a {@link Database} table, so that data that code makes in place of a row
 * that could not be read never replaces the row. Each row has one {@link State}. A row without a state of its own has the
 * state of the table: {@link State#KNOWN}, or {@link State#UNREAD} after a full read failed.
 * <p>
 * The transitions:
 * <ul>
 *     <li>A read finds the row and its instance is in memory, a read finds no row, a write stores the instance in memory,
 *     or a delete removes the row: {@code KNOWN}.</li>
 *     <li>The query of a read of the row fails while no instance is in memory: {@code UNREAD}.</li>
 *     <li>The row does not decode: {@code BROKEN}.</li>
 *     <li>A row that is not {@code KNOWN} is found, by a read or by an insert, while another instance is in memory:
 *     {@code COVERED}.</li>
 *     <li>A full read starts: the rows that are {@code KNOWN} lose their own state, because the memory is empty.</li>
 *     <li>A full read ends: the table is {@code KNOWN}, and only rows that it found {@code COVERED} or {@code BROKEN} keep
 *     a state. A full read fails: the table is {@code UNREAD}, and each row keeps the state that it got since the start of
 *     the read. If another full read started in the meantime, only that one changes the table.</li>
 * </ul>
 * The checks of the memory run under the lock of this object, so that a read that fails and a read that is successful
 * cannot give a row the wrong state together.
 */
final class RowStates {

    private final Map<UUID, State> rows = new HashMap<>();
    private State table = State.KNOWN;
    private long fullRead;

    /**
     * Creates the states of a table whose rows are known.
     */
    RowStates() {}

    /**
     * Gets the state of a row.
     *
     * @param uuid the UUID of the row
     * @return the state
     */
    synchronized State of(UUID uuid) {
        return this.rows.getOrDefault(uuid, this.table);
    }

    /**
     * Records that a read found the row and decoded it.
     *
     * @param uuid the UUID of the row
     * @param inMemory checks if the instance of the row is the instance in memory
     * @return {@code true} if this ended a failure of the row
     */
    synchronized boolean found(UUID uuid, BooleanSupplier inMemory) {
        if (inMemory.getAsBoolean()) {
            return this.known(uuid);
        }

        if (this.of(uuid) != State.KNOWN) {
            this.rows.put(uuid, State.COVERED);
        }

        return false;
    }

    /**
     * Records that the content of the row is known, for example because there is no row.
     *
     * @param uuid the UUID of the row
     * @return {@code true} if this ended a failure of the row
     */
    synchronized boolean known(UUID uuid) {
        var previous = this.rows.put(uuid, State.KNOWN);
        return previous != null && previous != State.KNOWN;
    }

    /**
     * Records that a write stored an instance. If the instance is no longer in memory, for example because a full read
     * started, the state does not change.
     *
     * @param uuid the UUID of the row
     * @param inMemory checks if the instance is the instance in memory
     */
    synchronized void written(UUID uuid, BooleanSupplier inMemory) {
        if (inMemory.getAsBoolean()) {
            this.rows.put(uuid, State.KNOWN);
        }
    }

    /**
     * Records that the query of a read of the row failed. An instance in memory was read before, or has a state already, so
     * the state does not change then. A broken row stays broken.
     *
     * @param uuid the UUID of the row
     * @param inMemory checks if an instance with the UUID is in memory
     * @return {@code true} if the row is unread now
     */
    synchronized boolean unread(UUID uuid, BooleanSupplier inMemory) {
        if (this.of(uuid) == State.BROKEN || inMemory.getAsBoolean()) {
            return false;
        }

        this.rows.put(uuid, State.UNREAD);
        return true;
    }

    /**
     * Records that the row did not decode.
     *
     * @param uuid the UUID of the row
     */
    synchronized void broken(UUID uuid) {
        this.rows.put(uuid, State.BROKEN);
    }

    /**
     * Records that an insert found that an unread row exists.
     *
     * @param uuid the UUID of the row
     * @return {@code true} if the row is covered now
     */
    synchronized boolean covered(UUID uuid) {
        if (this.of(uuid) == State.UNREAD) {
            this.rows.put(uuid, State.COVERED);
        }

        return this.of(uuid) == State.COVERED;
    }

    /**
     * Checks if the row has a failure of its own, also after a full read started.
     *
     * @param uuid the UUID of the row
     * @return {@code true} if the row has a state of its own that is not {@link State#KNOWN}
     */
    synchronized boolean hasFailure(UUID uuid) {
        return this.rows.getOrDefault(uuid, State.KNOWN) != State.KNOWN;
    }

    /**
     * Starts a full read and clears the memory in the same step, so that no read of a row can end between the two and
     * count as a read from before the start.
     *
     * @param clearMemory removes all instances from memory. It must not take a lock.
     * @return the number of the read, for {@link #endFullRead} and {@link #failFullRead}
     */
    synchronized long startFullRead(Runnable clearMemory) {
        clearMemory.run();
        this.rows.values().removeIf(state -> state == State.KNOWN);
        this.fullRead++;
        return this.fullRead;
    }

    /**
     * Ends a full read that was successful.
     *
     * @param read the number of the read
     * @param present the UUIDs of the rows that the read found
     * @return the UUIDs of the rows whose failure ended, because they are gone
     */
    synchronized List<UUID> endFullRead(long read, Set<UUID> present) {
        if (read != this.fullRead) {
            return List.of();
        }

        var gone = new ArrayList<UUID>();
        this.rows.forEach((uuid, state) -> {
            if (state != State.KNOWN && !present.contains(uuid)) {
                gone.add(uuid);
            }
        });
        this.rows.entrySet().removeIf(row -> row.getValue() == State.KNOWN || !present.contains(row.getKey()));
        this.table = State.KNOWN;

        return gone;
    }

    /**
     * Ends a full read whose query failed.
     *
     * @param read the number of the read
     */
    synchronized void failFullRead(long read) {
        if (read == this.fullRead) {
            this.table = State.UNREAD;
        }
    }

    /**
     * What this server knows about a row, and what a write of it does.
     */
    enum State {

        /**
         * The content of the row is known. A write updates or inserts the row.
         */
        KNOWN,

        /**
         * The query of the last read failed, so it is not known if there is a row. A write only inserts.
         */
        UNREAD,

        /**
         * There is a row that could not be read, and code made new data in its place. A write is refused. The next login
         * of the player drops the new data.
         */
        COVERED,

        /**
         * The row does not decode. A write is refused until a person fixes or deletes the row.
         */
        BROKEN
    }
}
