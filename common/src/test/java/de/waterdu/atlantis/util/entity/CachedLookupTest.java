package de.waterdu.atlantis.util.entity;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link CachedLookup}.
 */
class CachedLookupTest {

    /**
     * Checks that a result is kept until a reset, also "not found".
     */
    @Test
    void keepsTheResultUntilAReset() {
        var calls = new AtomicInteger();
        var lookup = new CachedLookup<String>(() -> {
            calls.incrementAndGet();
            return null;
        }, value -> true);

        assertThat(lookup.get()).isNull();
        assertThat(lookup.get()).isNull();
        assertThat(calls).hasValue(1);
        lookup.reset();
        assertThat(lookup.get()).isNull();
        assertThat(calls).hasValue(2);
    }

    /**
     * Checks that a lookup that found nobody does not replace a player who logged in while it ran.
     */
    @Test
    void aLoginDuringALookupIsKept() {
        var self = new AtomicReference<CachedLookup<String>>();
        self.set(new CachedLookup<>(() -> {
            self.get().set("player");
            return null;
        }, value -> true));

        assertThat(self.get().get()).isEqualTo("player");
        assertThat(self.get().get()).isEqualTo("player");
    }

    /**
     * Checks that a lookup during which a reset ran is not kept.
     */
    @Test
    void aResetDuringALookupIsKept() {
        var self = new AtomicReference<CachedLookup<String>>();
        var calls = new AtomicInteger();
        self.set(new CachedLookup<>(() -> {
            if (calls.incrementAndGet() > 1) {
                return "player";
            }

            self.get().reset();
            return null;
        }, value -> true));

        assertThat(self.get().get()).isNull();
        assertThat(self.get().get()).isEqualTo("player");
    }

    /**
     * Checks that a kept value that is not valid now is looked up again, and that a value that is not valid is never
     * given.
     */
    @Test
    void aValueThatIsNotValidIsLookedUpAgain() {
        var next = new AtomicReference<>("old");
        var lookup = new CachedLookup<String>(next::get, value -> !value.equals("removed"));

        lookup.set("removed");
        assertThat(lookup.get()).isEqualTo("old");
        lookup.set("removed");
        next.set("removed");
        assertThat(lookup.get()).isNull();
        next.set("new");
        assertThat(lookup.get()).isEqualTo("new");
    }
}
