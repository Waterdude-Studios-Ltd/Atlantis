package de.waterdu.atlantis.trident;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the ID and the {@code updates_url} of {@link AddonMetadata}.
 */
class AddonMetadataTest {

    /**
     * Checks that {@code updates_url} is read when it is set, and is {@code null} when it is not.
     */
    @Test
    void parsesUpdatesUrl() {
        var with = AddonMetadata.parse("""
                {"id": "example", "version": "1.0.0", "updates_url": "https://waterdu.de/atlantis/updates/example.json"}
                """);
        var without = AddonMetadata.parse("""
                {"id": "example", "version": "1.0.0"}
                """);

        assertThat(with.updatesUrl()).isEqualTo("https://waterdu.de/atlantis/updates/example.json");
        assertThat(without.updatesUrl()).isNull();
    }

    /**
     * Checks that an {@code updates_url} that is not an http or https URL is rejected.
     *
     * @param url the URL that is not valid
     */
    @ParameterizedTest
    @ValueSource(strings = {"not a url", "ftp://example.com/x.json", "/relative.json", "https://"})
    void rejectsInvalidUpdatesUrl(String url) {
        assertThatThrownBy(() -> AddonMetadata.parse("{\"id\": \"example\", \"version\": \"1.0.0\", \"updates_url\": \"" + url + "\"}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("updates_url");
    }

    /**
     * Checks that an ID that could be a relative path, such as {@code .} or {@code ..}, is rejected.
     *
     * @param id the ID that is not valid
     */
    @ParameterizedTest
    @ValueSource(strings = {".", "..", ".hidden", "-dash"})
    void rejectsIdsThatStartWithADotOrDash(String id) {
        assertThatThrownBy(() -> AddonMetadata.parse("{\"id\": \"" + id + "\", \"version\": \"1.0.0\"}"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
