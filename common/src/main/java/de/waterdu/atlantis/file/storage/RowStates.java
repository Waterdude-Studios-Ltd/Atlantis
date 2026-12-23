package de.waterdu.atlantis.file.storage;

import com.google.common.collect.MapMaker;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Holds what this server knows about each row of a {@link Database} table, so that new data that code makes without a read
 * of the row never replaces the row. {@link Flatfile} uses it too, and each data file is a row then. Each row has one
 * {@link State}. A row without a state of its own is {@link State#UNREAD}, so a write of it only inserts.
 * <p>
 * The transitions:
 * <ul>
 *     <li>A read finds the row and its instance is in memory, a read finds no row, a write stores the instance in memory,
 *     or a delete removes the row: {@code KNOWN}.</li>
 *     <li>The query of a read of the row fails while no instance is in memory: {@code UNREAD}.</li>
 *     <li>The row does not decode, and no instance that continues it is in memory: {@code BROKEN}.</li>
 *     <li>A row that is not {@code KNOWN} is found, by a read or by an insert, while another instance stays in memory:
 *     {@code COVERED}.</li>
 *     <li>The data of a player leaves the memory after a logout, or a player joins without data in memory: a {@code KNOWN}
 *     row loses its state, because another server can change it now.</li>
 *     <li>A full read starts, or its query fails: no row changes its state.</li>
 *     <li>A full read is successful: {@link FullRead} gives each row its state with {@link #stateAfter}.</li>
 * </ul>
 * Two kinds of instances have a rule of their own, for as long as code holds them. An instance that left the memory while
 * its row was known, or that stored its row, continues the row and can always replace it. An instance that left the memory
 * while its row was not known, or whose insert found a row, only inserts, also after the row is known.
 * <p>
 * This object also knows which rows this server changed since the start of the full read that runs, because the full read
 * can have an older version of them. One full read runs at a time.
 * <p>
 * The checks of the memory run under the lock of this object, so that a read that fails and a read that is successful
 * cannot give a row the wrong state together. Code that holds this lock must not wait for the lock of the
 * {@link de.waterdu.atlantis.file.Config}. Take that one first.
 */
final class RowStates {

    private final Map<UUID, State> rows = new HashMap<>();
    private final Map<UUID, Integer> changing = new HashMap<>();
    private final Set<Object> continuing = Collections.newSetFromMap(new MapMaker().weakKeys().makeMap());
    private final Map<Object, Boolean> inserting = new MapMaker().weakKeys().makeMap();
    private final Set<Object> notPut = Collections.newSetFromMap(new MapMaker().weakKeys().makeMap());
    private @Nullable Running running;

    /**
     * Creates the states of a table that nothing read.
     */
    RowStates() {}

    /**
     * Gets the state of a row.
     *
     * @param uuid the UUID of the row
     * @return the state
     */
    synchronized State of(UUID uuid) {
        return this.rows.getOrDefault(uuid, State.UNREAD);
    }

    /**
     * Checks if a read of the row failed, or if the row is covered. A row that nothing read did not fail.
     *
     * @param uuid the UUID of the row
     * @return {@code true} if the row has a state of its own that is not {@link State#KNOWN}
     */
    synchronized boolean isFailed(UUID uuid) {
        return this.rows.getOrDefault(uuid, State.KNOWN) != State.KNOWN;
    }

    /**
     * Records that a read found the row and decoded it.
     *
     * @param uuid the UUID of the row
     * @param data the instance of the row
     * @param memory gives the instance in memory
     * @return {@code true} if this ended a failure of the row
     */
    synchronized boolean found(UUID uuid, Object data, Supplier<?> memory) {
        var current = memory.get();
        if (current == data) {
            return this.known(uuid);
        }

        if (current != null && this.of(uuid) != State.KNOWN) {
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
     * Records that a write stored an instance. If the instance is not in memory, the state of the row does not change, so
     * that other new data does not replace the row, but the same instance can update it.
     *
     * @param uuid the UUID of the row
     * @param data the instance
     * @param inMemory checks if the instance is the instance in memory
     */
    synchronized void stored(UUID uuid, Object data, BooleanSupplier inMemory) {
        this.inserting.remove(data);
        this.notPut.remove(data);
        if (inMemory.getAsBoolean()) {
            this.rows.put(uuid, State.KNOWN);
        } else {
            this.continuing.add(data);
        }
    }

    /**
     * Records that the query of a read of the row failed. An instance in memory was read before, or is new data, which only
     * inserts, so the state does not change then. A broken row stays broken.
     *
     * @param uuid the UUID of the row
     * @param inMemory checks if an instance with the UUID is in memory
     * @return {@code true} if the row is recorded as unread now
     */
    synchronized boolean unread(UUID uuid, BooleanSupplier inMemory) {
        if (this.of(uuid) == State.BROKEN || inMemory.getAsBoolean()) {
            return false;
        }

        this.fail(uuid, State.UNREAD);
        return true;
    }

    /**
     * Records that the row did not decode, unless the instance in memory continues the data of the row. The next save of
     * that instance replaces the row.
     *
     * @param uuid the UUID of the row
     * @param inMemory checks if an instance with the UUID is in memory
     * @return {@code true} if the row is broken now
     */
    synchronized boolean broken(UUID uuid, BooleanSupplier inMemory) {
        if (this.of(uuid) == State.KNOWN && inMemory.getAsBoolean()) {
            return false;
        }

        this.fail(uuid, State.BROKEN);
        return true;
    }

    /**
     * Records a failed read of a row, also for the full read that runs.
     *
     * @param uuid the UUID of the row
     * @param state the new state of the row
     */
    private void fail(UUID uuid, State state) {
        this.rows.put(uuid, state);
        if (this.running != null) {
            this.running.failed.add(uuid);
        }
    }

    /**
     * Records that new data was not saved, because there is a stored row. The data only inserts from now on. Data that
     * {@link #admits} refused keeps only that refusal, which the log named already.
     *
     * @param uuid the UUID of the row
     * @param data the new data
     * @return {@code true} if this is the first refusal of the data, so that the log names it once
     */
    synchronized boolean refuse(UUID uuid, Object data) {
        if (this.of(uuid) == State.UNREAD) {
            this.rows.put(uuid, State.COVERED);
        }

        return !this.notPut.contains(data) && !Boolean.TRUE.equals(this.inserting.put(data, true));
    }

    /**
     * Checks if a write of the instance can replace the row. If not, the write only inserts.
     *
     * @param uuid the UUID of the row
     * @param data the instance
     * @return {@code true} if the instance continues the row, or if the row is known and the instance is not new data that
     *     lost against it
     */
    synchronized boolean canWrite(UUID uuid, Object data) {
        var state = this.of(uuid);
        return state != State.BROKEN && (this.continuing.contains(data) || (state == State.KNOWN && !this.inserting.containsKey(data) && !this.notPut.contains(data)));
    }

    /**
     * Checks if a write that started while it could only insert can replace the row now: the instance stored the row, or the
     * row became known since then and the instance is the one in memory.
     *
     * @param uuid the UUID of the row
     * @param data the instance
     * @param inMemory checks if the instance is the instance in memory
     * @return {@code true} if the write can replace the row
     */
    synchronized boolean canReplace(UUID uuid, Object data, BooleanSupplier inMemory) {
        return this.canWrite(uuid, data) && (this.continuing.contains(data) || inMemory.getAsBoolean());
    }

    /**
     * Records that an instance comes into memory. An instance that continues the row makes it known, and new data that lost
     * against the row does not inherit that it is known. A refusal of {@link #admits} ends.
     *
     * @param uuid the UUID of the row
     * @param data the instance
     */
    synchronized void enter(UUID uuid, Object data) {
        this.notPut.remove(data);
        var state = this.of(uuid);
        if (this.continuing.contains(data)) {
            if (state == State.UNREAD) {
                this.rows.put(uuid, State.KNOWN);
            }
        } else if (state == State.KNOWN && this.inserting.containsKey(data)) {
            this.rows.put(uuid, State.UNREAD);
        }
    }

    /**
     * Records that an instance leaves the memory, so that a later write of code that still holds it follows the state that
     * the row has now.
     *
     * @param uuid the UUID of the row
     * @param data the instance
     */
    synchronized void leave(UUID uuid, Object data) {
        if (this.of(uuid) == State.KNOWN) {
            this.continuing.add(data);
        } else if (!this.continuing.contains(data)) {
            this.inserting.putIfAbsent(data, false);
        }
    }

    /**
     * Forgets that a row is known, because its data is not in memory and the next read of it decides. A failure stays.
     *
     * @param uuid the UUID of the row
     */
    synchronized void forget(UUID uuid) {
        this.rows.remove(uuid, State.KNOWN);
    }

    /**
     * Checks if data that code puts while the player joins can take the place of the instance in memory. New data cannot
     * replace what the read of the join gave. It only inserts until code puts it again after the join.
     *
     * @param uuid the UUID of the row
     * @param data the data that code puts
     * @return {@code false} if the instance in memory must stay
     */
    synchronized boolean admits(UUID uuid, Object data) {
        if (this.of(uuid) != State.KNOWN || this.continuing.contains(data)) {
            return true;
        }

        this.notPut.add(data);
        return false;
    }

    /**
     * Records that a write or a delete of the row starts. The full read that runs, or that starts before the change ends,
     * can miss it.
     *
     * @param uuid the UUID of the row
     */
    synchronized void beginChange(UUID uuid) {
        this.changing.merge(uuid, 1, Integer::sum);
        if (this.running != null) {
            this.running.changed.add(uuid);
        }
    }

    /**
     * Records that a write or a delete of the row ended, whether it was successful or not.
     *
     * @param uuid the UUID of the row
     */
    synchronized void endChange(UUID uuid) {
        this.changing.computeIfPresent(uuid, (key, count) -> count <= 1 ? null : count - 1);
    }

    /**
     * Starts a full read. Call it before the query.
     */
    synchronized void startFullRead() {
        this.running = new Running(new HashSet<>(this.changing.keySet()), new HashSet<>());
    }

    /**
     * Ends a full read whose query failed. No state changes.
     */
    synchronized void failFullRead() {
        this.running = null;
    }

    /**
     * Gets the rows that this server started to change since the start of the full read, or was changing then.
     *
     * @return a copy of the UUIDs of the rows
     */
    synchronized Set<UUID> changed() {
        return this.running == null ? Set.of() : Set.copyOf(this.running.changed);
    }

    /**
     * Decides what a full read that was successful does with the instance of a row.
     * <ul>
     *     <li>Data that hides a stored row can never be saved, so the stored row replaces it. New data for a row that this
     *     server did not read hides it too, except while a write of it runs: the row can be the one that it inserts, so
     *     the data stays until the row is read again.</li>
     *     <li>An instance that is in use, and an instance whose row changed since the start of the read, stays.</li>
     *     <li>Any other instance is replaced, or removed if the read gave none.</li>
     *     <li>Without an instance in memory, the stored one is loaded. If its row changed, it is read again. If the player
     *     joins now, the read of the join gives it, unless that read failed.</li>
     * </ul>
     *
     * @param uuid the UUID of the row
     * @param row what the full read found
     * @param memory what is in memory
     * @return what to do
     */
    synchronized Outcome outcome(UUID uuid, Row row, Memory memory) {
        var changed = this.running != null && this.running.changed.contains(uuid);

        return switch (memory) {
            case PINNED -> Outcome.KEEP;
            case ABSENT, JOINING -> {
                if (changed) {
                    yield Outcome.READ_AGAIN;
                }

                yield row == Row.READ && (memory == Memory.ABSENT || this.isFailed(uuid)) ? Outcome.LOAD : Outcome.KEEP;
            }
            case FREE, IN_USE -> {
                if (row == Row.READ && this.of(uuid) != State.KNOWN) {
                    yield this.isUndecided(uuid) ? Outcome.KEEP : Outcome.LOAD;
                }

                if (changed || memory != Memory.FREE) {
                    yield Outcome.KEEP;
                }

                yield row == Row.READ ? Outcome.LOAD : Outcome.DROP;
            }
        };
    }

    /**
     * Checks if a write runs that decides if the instance in memory hides a stored row: it inserts the row, or finds that
     * there is one.
     *
     * @param uuid the UUID of the row
     * @return {@code true} if the row is unread and a write or a delete of it runs
     */
    synchronized boolean isUndecided(UUID uuid) {
        return this.of(uuid) == State.UNREAD && this.changing.containsKey(uuid);
    }

    /**
     * Gets the state of a row after a full read that was successful.
     * <p>
     * An instance that stays in memory and whose row was known stays known, also if the row is broken now: it continues the
     * data that this server read before, so its next save writes the row, as without the full read.
     *
     * @param uuid the UUID of the row
     * @param row what the full read found
     * @param memory what was in memory
     * @param outcome what the full read does with the instance
     * @return the state, or {@code null} if the row has no state of its own
     */
    synchronized @Nullable State stateAfter(UUID uuid, Row row, Memory memory, Outcome outcome) {
        var state = this.rows.get(uuid);
        var stays = outcome == Outcome.KEEP && memory != Memory.ABSENT && memory != Memory.JOINING;
        if (outcome == Outcome.LOAD) {
            return State.KNOWN;
        }

        if (outcome == Outcome.READ_AGAIN || (stays && state == State.KNOWN)) {
            return state;
        }

        return switch (row) {
            case READ -> stays && !this.isUndecided(uuid) ? State.COVERED : state;
            case BROKEN -> State.BROKEN;
            case MISSING -> {
                if (this.running != null && this.running.failed.contains(uuid)) {
                    yield state;
                }

                yield stays ? State.KNOWN : null;
            }
        };
    }

    /**
     * Ends a full read that was successful: changes the memory and the states in one step, so that no other read of a row
     * can end between the two. The states also change if the change of the memory fails.
     *
     * @param next the state of each row that the read found, that is in memory or that changed since the start, or
     *     {@code null} for a row without a state of its own
     * @param changeMemory changes the memory. It must not wait for another thread.
     */
    synchronized void endFullRead(Map<UUID, @Nullable State> next, Runnable changeMemory) {
        try {
            changeMemory.run();
        } finally {
            var failed = this.running == null ? Set.<UUID>of() : this.running.failed;
            this.rows.keySet().removeIf(uuid -> !next.containsKey(uuid) && !failed.contains(uuid));
            next.forEach((uuid, state) -> this.rows.compute(uuid, (key, old) -> state));
            this.running = null;
        }
    }

    /**
     * What happened to the rows since the start of the full read that runs.
     *
     * @param changed the rows that this server started to change since then, or was changing at the start
     * @param failed the rows whose read failed since then
     */
    private record Running(Set<UUID> changed, Set<UUID> failed) {}

    /**
     * What a full read found for a row.
     */
    enum Row {

        /**
         * The row was read and decoded.
         */
        READ,

        /**
         * The row does not decode.
         */
        BROKEN,

        /**
         * There was no row.
         */
        MISSING
    }

    /**
     * What is in memory for a row when a full read ends.
     */
    enum Memory {

        /**
         * No instance is in memory.
         */
        ABSENT,

        /**
         * No instance is in memory, and the player is online.
         */
        JOINING,

        /**
         * An instance that the read can replace.
         */
        FREE,

        /**
         * An instance of an online player, with a save that waits or runs, or that was put since the start of the read.
         */
        IN_USE,

        /**
         * An instance that this read never replaces.
         */
        PINNED
    }

    /**
     * What a full read does with the instance of a row.
     */
    enum Outcome {

        /**
         * The memory stays as it is.
         */
        KEEP,

        /**
         * The instance that the read made comes into memory, in place of the old one.
         */
        LOAD,

        /**
         * The instance leaves the memory.
         */
        DROP,

        /**
         * The memory stays as it is, and the row must be read again if the data is not player data.
         */
        READ_AGAIN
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
         * Nothing read the row, or the query of the last read failed, so it is not known if there is a row. A write only
         * inserts.
         */
        UNREAD,

        /**
         * There is a row that was not read, and code made new data in its place. A write is refused. The next login of the
         * player drops the new data.
         */
        COVERED,

        /**
         * The row does not decode. A write is refused until the row reads again or is deleted.
         */
        BROKEN
    }
}
