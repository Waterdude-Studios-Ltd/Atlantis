package de.waterdu.atlantis.util.java.math;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link DecimalPattern} and its type adapter.
 */
class DecimalPatternTest {

    private final Gson gson = new GsonBuilder().registerTypeAdapter(DecimalPattern.class, new DecimalPattern.TypeAdapter()).create();
    private Locale previous;

    /**
     * Saves the default locale and sets it to {@link Locale#ROOT}.
     */
    @BeforeEach
    void useRootLocale() {
        this.previous = Locale.getDefault();
        Locale.setDefault(Locale.ROOT);
    }

    /**
     * Sets the default locale back to the saved one.
     */
    @AfterEach
    void restoreLocale() {
        Locale.setDefault(this.previous);
    }

    /**
     * Checks that the pattern formats longs and doubles, and that it keeps one formatter.
     */
    @Test
    void formatsLongsAndDoubles() {
        var pattern = DecimalPattern.of("#,##0.00");

        assertThat(pattern.format(1234567L)).isEqualTo("1,234,567.00");
        assertThat(pattern.format(3.14159)).isEqualTo("3.14");
        assertThat(pattern.pattern()).isEqualTo("#,##0.00");
        assertThat(pattern.formatter()).isSameAs(pattern.formatter());
    }

    /**
     * Checks that {@link DecimalPattern.TypeAdapter} reads a pattern from a string and writes it back.
     */
    @Test
    void typeAdapterRoundTrips() {
        var pattern = this.gson.fromJson("\"0.#\"", DecimalPattern.class);

        assertThat(pattern.format(2.25)).isEqualTo("2.2");
        assertThat(this.gson.toJson(pattern)).isEqualTo("\"0.#\"");
    }

    /**
     * Checks that threads that format at the same time get correct results, because each thread has its own format.
     *
     * @throws InterruptedException if the wait for the threads is interrupted
     */
    @Test
    void threadsFormatIndependently() throws InterruptedException {
        var pattern = DecimalPattern.of("#,##0.00");
        var failures = new AtomicInteger();
        var threads = new ArrayList<Thread>();
        for (var t = 0; t < 8; t++) {
            var value = t * 1111.5;
            var expected = new DecimalFormat("#,##0.00").format(value);
            threads.add(Thread.ofPlatform().start(() -> {
                for (var i = 0; i < 2000; i++) {
                    if (!pattern.format(value).equals(expected)) {
                        failures.incrementAndGet();
                    }
                }
            }));
        }

        for (var thread : threads) {
            thread.join();
        }

        assertThat(failures).hasValue(0);
    }
}
