package de.waterdu.atlantis.mod.version;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link VersionOrder} with the cases of the test of the build plugin's {@code VersionOrder}.
 */
class VersionOrderTest {

    /**
     * Checks the order of numbers, qualifiers and letters after the number. Each version is lower than the next one.
     */
    @Test
    void ordersVersions() {
        var versions = List.of("1.0-alpha10", "1.0beta1", "1.0-beta9", "1.0-beta10", "1.0-rc1", "1.0-SNAPSHOT", "1.0", "5.5.13-1", "5.5.13", "5.5.13b", "5.5.14", "9.9.0", "9.10.0-dev", "9.10.0-dev.2", "9.10.0");

        for (var i = 0; i < versions.size(); i++) {
            for (var j = 0; j < versions.size(); j++) {
                assertThat(Integer.signum(VersionOrder.compare(versions.get(i), versions.get(j)))).as("%s and %s", versions.get(i), versions.get(j)).isEqualTo(Integer.compare(i, j));
            }
        }
    }

    /**
     * Checks that zeros at the end, build metadata and a missing dash make no difference.
     */
    @Test
    void equalVersions() {
        assertThat(VersionOrder.compare("9.2", "9.2.0")).isZero();
        assertThat(VersionOrder.compare("9.2.0+1.21.1", "9.2.0+build-5")).isZero();
        assertThat(VersionOrder.compare("1.0beta1", "1.0-beta1")).isZero();
    }
}
