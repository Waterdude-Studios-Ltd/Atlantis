package de.waterdu.atlantis.mod.impl.util;

import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Queue;
import java.util.Set;

/**
 * Tells storages that one of their Pokémon changed. An observer of a storage can read Pokémon, and a read can report a
 * change again. Thus, each storage is told at most once until the first call is done, and a storage that an observer
 * reports waits until the observers before it are done. Use it only on one thread.
 *
 * @param <S> the type of the storage, compared by identity
 */
@ApiStatus.Internal
public final class StoreChanges<S> {

    private final Set<S> told = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Queue<Runnable> waiting = new ArrayDeque<>();
    private boolean running;

    /**
     * Tells a storage about a change.
     *
     * @param store the storage
     * @param change tells the storage, which runs its observers
     */
    public void tell(S store, Runnable change) {
        if (!this.told.add(store)) {
            return;
        }

        this.waiting.add(change);
        if (this.running) {
            return;
        }

        this.running = true;
        try {
            this.runWaiting();
        } finally {
            this.told.clear();
            this.running = false;
        }
    }

    /**
     * Runs the changes that wait, also the ones that they add. If some throw, the first exception is thrown at the end.
     */
    private void runWaiting() {
        RuntimeException failure = null;
        while (!this.waiting.isEmpty()) {
            try {
                this.waiting.remove().run();
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }

        if (failure != null) {
            throw failure;
        }
    }
}
