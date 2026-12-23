package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.RowStates.Memory;
import de.waterdu.atlantis.file.storage.RowStates.Outcome;
import de.waterdu.atlantis.file.storage.RowStates.Row;
import de.waterdu.atlantis.file.storage.RowStates.State;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * One read of all rows of a {@link Database} table or all files of a {@link Flatfile} folder, which has a file for each row.
 * It collects the rows first, and changes the memory and the {@link RowStates} only in {@link #merge}, after all rows were
 * read. So a read that fails changes nothing.
 *
 * @param <T> the configuration type
 */
final class FullRead<T extends Configuration> {

    private final Config<T> config;
    private final boolean replaces;
    private final Map<UUID, T> before;
    private final Map<UUID, T> rows = new LinkedHashMap<>();
    private final List<BrokenRow> broken = new ArrayList<>();

    /**
     * Creates the read and remembers the instances in memory. The read can replace only these.
     *
     * @param config the config of the data
     * @param replaces {@code false} to keep each instance in memory and only load the rows without one
     */
    FullRead(Config<T> config, boolean replaces) {
        this.config = config;
        this.replaces = replaces;
        this.before = config.whileLocked(() -> new HashMap<>(config.uuidDataMap()));
    }

    /**
     * Adds a row that decoded.
     *
     * @param data the instance of the row
     */
    void add(T data) {
        this.rows.put(data.uuid(), data);
    }

    /**
     * Adds a row that did not decode.
     *
     * @param row the row
     */
    void add(BrokenRow row) {
        this.broken.add(row);
    }

    /**
     * @return {@code true} if there are instances that this read can replace or remove
     */
    boolean canReplace() {
        return this.replaces && !this.before.isEmpty();
    }

    /**
     * Tells this read, which still waits, about the instances of an earlier read, so that it does not take them for new
     * data.
     *
     * @param loaded the instances that the earlier read loaded
     * @param kept the instances that the earlier read kept and whose rows are known
     */
    private void include(Map<UUID, T> loaded, Map<UUID, T> kept) {
        this.before.putAll(loaded);
        kept.forEach(this.before::putIfAbsent);
    }

    /**
     * Puts the rows in memory and gives each row its state, with the rules of {@link RowStates#outcome}. The put listeners
     * run first, without the lock of the states, because a listener can wait for a write.
     *
     * @param states the states of the rows
     * @param waiting gives the reads of the same config that start after this one
     * @param onError receives an instance whose put listener threw, and the error. It gives the broken row to use in its
     *     place, or throws, and then nothing changes.
     * @return what the read did
     */
    Result<T> merge(RowStates states, Supplier<List<FullRead<T>>> waiting, BiFunction<T, Throwable, BrokenRow> onError) {
        return this.config.whileLocked(() -> {
            var asked = new HashSet<UUID>();
            var refused = new HashSet<UUID>();
            for (var data : List.copyOf(this.rows.values())) {
                var uuid = data.uuid();
                if (states.outcome(uuid, Row.READ, this.memory(uuid)) != Outcome.LOAD) {
                    continue;
                }

                asked.add(uuid);
                try {
                    if (this.config.onPut(data)) {
                        refused.add(uuid);
                    }
                } catch (Throwable e) {
                    this.broken.add(onError.apply(data, e));
                    this.rows.remove(uuid);
                }
            }

            var loaded = new LinkedHashMap<UUID, T>();
            var kept = new HashMap<UUID, T>();
            var result = new Result<T>(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), loaded.values());
            synchronized (states) {
                this.end(states, asked, refused, loaded, kept, result);
            }

            waiting.get().forEach(read -> read.include(loaded, kept));
            return result;
        });
    }

    /**
     * Decides about each row and changes the memory and the states. The caller holds the lock of the config, then the lock
     * of the states.
     *
     * @param states the states of the rows
     * @param asked the rows whose instance the put listeners saw
     * @param refused the rows whose instance a put listener stopped
     * @param loaded receives the instances that come into memory, in the order of the read
     * @param kept receives the instances that stay in memory and whose rows are known
     * @param result receives what the read did
     */
    private void end(RowStates states, Set<UUID> asked, Set<UUID> refused, Map<UUID, T> loaded, Map<UUID, T> kept, Result<T> result) {
        var found = this.found();
        var changed = states.changed();
        var uuids = new HashSet<>(found.keySet());
        uuids.addAll(this.config.uuidDataMap().keySet());
        uuids.addAll(changed);

        var next = new HashMap<UUID, @Nullable State>();
        var dropped = new ArrayList<UUID>();
        var added = new HashSet<UUID>();
        for (var uuid : uuids) {
            var row = found.getOrDefault(uuid, Row.MISSING);
            var memory = this.memory(uuid);
            var outcome = states.outcome(uuid, row, memory);
            if (outcome == Outcome.LOAD && !asked.contains(uuid)) {
                outcome = this.config.uuidDataMap().containsKey(uuid) ? Outcome.KEEP : Outcome.READ_AGAIN;
            }

            var state = states.stateAfter(uuid, row, memory, outcome);
            next.put(uuid, state);
            switch (outcome) {
                case LOAD -> {
                    if (refused.contains(uuid)) {
                        dropped.add(uuid);
                        next.put(uuid, null);
                    } else {
                        added.add(uuid);
                        if (this.config.uuidDataMap().containsKey(uuid) && states.of(uuid) != State.KNOWN) {
                            result.replaced().add(uuid);
                        }
                    }
                }
                case DROP -> dropped.add(uuid);
                case READ_AGAIN -> result.readAgain().add(uuid);
                case KEEP -> {
                    var data = this.config.uuidDataMap().get(uuid);
                    if (data != null && states.of(uuid) == State.KNOWN) {
                        kept.put(uuid, data);
                    }

                    if (state == State.COVERED) {
                        result.covered().add(uuid);
                    } else if (data != null && row == Row.READ && states.isUndecided(uuid)) {
                        result.readAgain().add(uuid);
                    }
                }
            }
        }

        this.rows.forEach((uuid, data) -> {
            if (added.contains(uuid)) {
                loaded.put(uuid, data);
            }
        });

        for (var row : this.broken) {
            if (row.uuid() == null || !changed.contains(row.uuid())) {
                result.broken().add(row);
            }
        }

        states.endFullRead(next, () -> this.config.exchange(dropped, loaded.values()));
    }

    /**
     * Gets what the read found for each row with a valid UUID.
     *
     * @return the rows by UUID, without those that are not in the table
     */
    private Map<UUID, Row> found() {
        var found = new HashMap<UUID, Row>();
        for (var row : this.broken) {
            if (row.uuid() != null) {
                found.put(row.uuid(), Row.BROKEN);
            }
        }

        this.rows.keySet().forEach(uuid -> found.put(uuid, Row.READ));
        return found;
    }

    /**
     * Gets what is in memory for a row now.
     *
     * @param uuid the UUID of the row
     * @return what is in memory
     */
    private Memory memory(UUID uuid) {
        var data = this.config.uuidDataMap().get(uuid);
        if (data == null) {
            return this.config.isOnline(uuid) ? Memory.JOINING : Memory.ABSENT;
        }

        if (!this.replaces) {
            return Memory.PINNED;
        }

        return this.before.get(uuid) != data || this.config.isInUse(uuid) ? Memory.IN_USE : Memory.FREE;
    }

    /**
     * A row that did not decode.
     *
     * @param path where the row is stored, as {@link Config#readFailures()} names it
     * @param uuid the UUID of the row, or {@code null} if it is not valid
     * @param message the error
     */
    record BrokenRow(String path, @Nullable UUID uuid, String message) {}

    /**
     * What a read did, besides the change of the memory.
     *
     * @param readAgain the rows that this server changed during the read and that have no instance in memory, or new data
     *     whose write still runs
     * @param covered the rows that are refused, because other data is in memory
     * @param replaced the rows that took the place of new data that code made without a read
     * @param broken the rows that did not decode and that this server did not change during the read
     * @param loaded the instances that came into memory
     * @param <T> the configuration type
     */
    record Result<T>(List<UUID> readAgain, List<UUID> covered, List<UUID> replaced, List<BrokenRow> broken, Collection<T> loaded) {}
}
