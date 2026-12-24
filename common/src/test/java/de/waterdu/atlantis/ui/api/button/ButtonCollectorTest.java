package de.waterdu.atlantis.ui.api.button;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link ButtonCollector} with tasks from many threads.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class ButtonCollectorTest {

    /**
     * Checks that buttons that many threads add with {@link ButtonCollector#collectLater} are all gathered.
     *
     * @throws InterruptedException if the wait for the threads is interrupted
     */
    @Test
    void concurrentCollectLaterCallsAreAllGathered() throws InterruptedException {
        var collector = ButtonCollector.of(button -> {});
        var threads = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        var expected = new ArrayList<Button>();
        for (var i = 0; i < 400; i++) {
            expected.add(Button.builder().index(i).build());
        }

        for (var button : expected) {
            threads.submit(() -> {
                start.await();
                collector.collectLater(() -> button);
                return null;
            });
        }

        start.countDown();
        threads.shutdown();
        assertThat(threads.awaitTermination(60, TimeUnit.SECONDS)).isTrue();
        collector.unlock();

        assertThat(collector.gather()).containsExactlyInAnyOrderElementsOf(expected);
    }

    /**
     * Checks that a supplier that throws does not stop the later suppliers of the collector, and that
     * {@link ButtonCollector#gather()} returns.
     */
    @Test
    void aThrowingSupplierDoesNotStopTheOthers() {
        var collector = ButtonCollector.of(button -> {});
        collector.collectLater(() -> {
            throw new IllegalStateException("expected by the test");
        });

        var later = Button.builder().index(1).build();
        collector.collectLater(() -> later);
        collector.collectLater(() -> later);

        collector.unlock();

        assertThat(collector.gather()).containsExactly(later);
    }
}
