package de.waterdu.atlantis.mod.version;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link UpdateJson}.
 */
class UpdateJsonTest {

    /**
     * Checks that the homepage, the promos and the changelogs are read, and that values that are not strings are
     * ignored.
     */
    @Test
    void parsesNeoForgeFormat() {
        var json = UpdateJson.parse("""
                {
                  "homepage": "https://example.com/",
                  "promos": {"1.21.1-latest": "2.0.0", "1.21.1-recommended": "1.0.0", "bad": 3},
                  "1.21.1": {"2.0.0": "Two", "1.0.0": "One"},
                  "extra": 5
                }
                """);

        assertThat(json.homepage()).isEqualTo("https://example.com/");
        assertThat(json.latest("1.21.1")).isEqualTo("2.0.0");
        assertThat(json.recommended("1.21.1")).isEqualTo("1.0.0");
        assertThat(json.promos()).doesNotContainKey("bad");
        assertThat(json.changelog("1.21.1")).containsKeys("2.0.0", "1.0.0");
        assertThat(json.changelog("1.20.1")).isEmpty();
        assertThat(json.changelogs()).containsOnlyKeys("1.21.1");
    }

    /**
     * Checks that a file without {@code promos}, or one that is not an object, is rejected.
     */
    @Test
    void rejectsFilesWithoutPromos() {
        assertThatThrownBy(() -> UpdateJson.parse("{\"homepage\": \"x\"}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> UpdateJson.parse("[]")).isInstanceOf(IllegalArgumentException.class);
    }
}
