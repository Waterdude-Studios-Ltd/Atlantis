package de.waterdu.atlantis.mod.impl.util;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link StoreChanges}.
 */
class StoreChangesTest {

    /**
     * Checks that an observer that reads every Pokémon of every storage, where each read reports a change, causes one
     * call for each storage.
     */
    @Test
    void anObserverThatReadsAllPokemonCausesOneCallForEachStorage() {
        var changes = new StoreChanges<Object>();
        var stores = List.of(new Object(), new Object(), new Object());
        var calls = new AtomicInteger();
        var observer = new Runnable() {
            @Override
            public void run() {
                assertThat(calls.incrementAndGet()).isLessThanOrEqualTo(3);
                for (var store : stores) {
                    for (var pokemon = 0; pokemon < 30; pokemon++) {
                        changes.tell(store, this);
                    }
                }
            }
        };

        changes.tell(stores.getFirst(), observer);
        assertThat(calls).hasValue(3);
        calls.set(0);
        changes.tell(stores.getLast(), observer);
        assertThat(calls).hasValue(3);
    }

    /**
     * Checks that an observer that throws does not stop the call of a storage that waits, or a later change.
     */
    @Test
    void aFailedObserverLosesNoOtherChange() {
        var changes = new StoreChanges<String>();
        var told = new ArrayList<String>();

        assertThatThrownBy(() -> changes.tell("party", () -> {
            changes.tell("pc", () -> told.add("pc"));
            throw new IllegalStateException("broken observer");
        })).isInstanceOf(IllegalStateException.class).hasMessage("broken observer");
        assertThat(told).containsExactly("pc");

        changes.tell("party", () -> told.add("party"));
        assertThat(told).containsExactly("pc", "party");
    }
}
