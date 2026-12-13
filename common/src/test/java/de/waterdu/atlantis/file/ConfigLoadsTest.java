package de.waterdu.atlantis.file;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link ConfigLoads}.
 */
class ConfigLoadsTest {

    /**
     * Checks that the future from before the first load completes with the first load, and that the configs load
     * until then.
     */
    @Test
    void theFutureBeforeTheFirstLoadCompletesWithIt() {
        var loads = new ConfigLoads(Runnable::run);
        var early = loads.current();
        var read = new CompletableFuture<Boolean>();

        assertThat(loads.isLoading()).isTrue();
        var first = loads.begin(List.of(read), () -> true);
        assertThat(early).isNotDone();
        assertThat(loads.isLoading()).isTrue();

        read.complete(true);

        assertThat(early).isCompletedWithValue(true);
        assertThat(first).isCompletedWithValue(true);
        assertThat(loads.isLoading()).isFalse();
    }

    /**
     * Checks that a load is not successful when the check after the reads fails, or when a read throws.
     */
    @Test
    void aFailedReadMakesTheLoadUnsuccessful() {
        var loads = new ConfigLoads(Runnable::run);

        assertThat(loads.begin(List.of(CompletableFuture.completedFuture(true)), () -> false)).isCompletedWithValue(false);
        assertThat(loads.begin(List.of(CompletableFuture.failedFuture(new IllegalStateException("test"))), () -> true)).isCompletedWithValue(false);
        assertThat(loads.begin(List.of(CompletableFuture.completedFuture(false)), () -> true)).isCompletedWithValue(true);
    }

    /**
     * Checks that each load completes on its own, and that the configs load while any load is in progress.
     */
    @Test
    void eachLoadCompletesOnItsOwn() {
        var loads = new ConfigLoads(Runnable::run);
        var slow = new CompletableFuture<Boolean>();
        var first = loads.begin(List.of(slow), () -> false);
        var second = loads.begin(List.of(CompletableFuture.completedFuture(true)), () -> true);

        assertThat(second).isCompletedWithValue(true);
        assertThat(loads.current()).isSameAs(second);
        assertThat(loads.isLoading()).isTrue();

        slow.complete(true);

        assertThat(first).isCompletedWithValue(false);
        assertThat(loads.isLoading()).isFalse();
    }

    /**
     * Checks that the completion runs through the completer.
     */
    @Test
    void theCompletionRunsThroughTheCompleter() {
        var queued = new java.util.ArrayList<Runnable>();
        var loads = new ConfigLoads(queued::add);
        var load = loads.begin(List.of(), () -> true);

        assertThat(load).isNotDone();
        queued.forEach(Runnable::run);

        assertThat(load).isCompletedWithValue(true);
    }
}
