package de.waterdu.atlantis.util.entity;

import org.jspecify.annotations.Nullable;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Keeps the result of a lookup until it is reset, for many threads. A result of a lookup that started before a reset
 * never replaces what the reset left, so an old "not found" cannot stay.
 *
 * @param <T> the type of the value to find
 */
final class CachedLookup<T> {

    private final Supplier<@Nullable T> finder;
    private final Predicate<T> valid;
    private final AtomicReference<Result<T>> result = new AtomicReference<>(new Result<>(null, false));

    /**
     * Creates a lookup without a result.
     *
     * @param finder finds the value, or gives {@code null} if there is none. More than one thread can call it at once.
     * @param valid checks if a kept value can still be used
     */
    CachedLookup(Supplier<@Nullable T> finder, Predicate<T> valid) {
        this.finder = finder;
        this.valid = valid;
    }

    /**
     * Gets the kept result, also if it is "not found". Without a result, or with a value that is not valid now, it
     * runs the finder.
     *
     * @return the value, or {@code null} if there is none
     */
    @Nullable T get() {
        var kept = this.result.get();
        if (kept.done() && (kept.value() == null || this.valid.test(kept.value()))) {
            return kept.value();
        }

        var found = new Result<>(this.finder.get(), true);
        var latest = this.result.compareAndSet(kept, found) ? found : this.result.get();
        var value = latest.done() ? latest.value() : found.value();
        return value == null || !this.valid.test(value) ? null : value;
    }

    /**
     * Drops the result, so that the next {@link #get()} runs the finder.
     */
    void reset() {
        this.result.set(new Result<>(null, false));
    }

    /**
     * Replaces the result with a known value.
     *
     * @param value the value
     */
    void set(T value) {
        this.result.set(new Result<>(value, true));
    }

    /**
     * Holds the state of the lookup. Each change makes a new instance, which is how a lookup sees a reset.
     *
     * @param value the value that was found, or {@code null}
     * @param done {@code true} if the value comes from a lookup or from {@link #set(Object)}
     * @param <T> the type of the value
     */
    private record Result<T>(@Nullable T value, boolean done) {}
}
