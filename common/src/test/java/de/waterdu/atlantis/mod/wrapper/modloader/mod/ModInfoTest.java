package de.waterdu.atlantis.mod.wrapper.modloader.mod;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link ModInfo} and {@link VersionCheck}.
 */
class ModInfoTest {

    /**
     * Checks that the version check supplier runs only when {@code versionCheck().get()} is called, and that the
     * check has the status and target that the supplier gives.
     */
    @Test
    void versionCheckIsLazy() {
        var calls = new AtomicInteger();
        var info = new ModInfo("atlantis", "Atlantis", "9.0.1", List.of("Waterdude"), null, () -> {
            calls.incrementAndGet();
            return new VersionCheck(VersionStatus.OUTDATED, "9.1.0");
        });

        assertThat(calls).hasValue(0);
        var check = info.versionCheck().get();

        assertThat(calls).hasValue(1);
        assertThat(check.status()).isEqualTo(VersionStatus.OUTDATED);
        assertThat(check.target()).isEqualTo("9.1.0");
        assertThat(info.issueTracker()).isNull();
    }

    /**
     * Checks that {@link VersionCheck#UNSUPPORTED} has the unsupported status and no target version.
     */
    @Test
    void unsupportedHasNoTarget() {
        assertThat(VersionCheck.UNSUPPORTED.status()).isEqualTo(VersionStatus.UNSUPPORTED);
        assertThat(VersionCheck.UNSUPPORTED.target()).isNull();
    }

    /**
     * Checks that {@link VersionCheck#NO_URL} has the no URL status, no target version and no changes.
     */
    @Test
    void noUrlHasNoTarget() {
        assertThat(VersionCheck.NO_URL.status()).isEqualTo(VersionStatus.NO_URL);
        assertThat(VersionCheck.NO_URL.target()).isNull();
        assertThat(VersionCheck.NO_URL.homepage()).isNull();
        assertThat(VersionCheck.NO_URL.changes()).isEmpty();
    }

    /**
     * Checks that the changes are an unmodifiable copy that keeps the order of the given map.
     */
    @Test
    void changesAreAnOrderedCopy() {
        var changes = new LinkedHashMap<String, String>();
        changes.put("1.2.0", "b");
        changes.put("1.1.0", "a");
        var check = new VersionCheck(VersionStatus.OUTDATED, "1.2.0", "https://example.com/", changes);
        changes.clear();

        assertThat(check.changes()).containsExactly(Map.entry("1.2.0", "b"), Map.entry("1.1.0", "a"));
        assertThatThrownBy(() -> check.changes().put("1.3.0", "c")).isInstanceOf(UnsupportedOperationException.class);
    }
}
