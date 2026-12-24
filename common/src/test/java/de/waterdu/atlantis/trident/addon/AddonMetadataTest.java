package de.waterdu.atlantis.trident.addon;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the ID, the {@code updates_url}, the {@code client} and the {@code client_versions} of {@link AddonMetadata}.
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

    /**
     * Checks that an addon without {@code client} has no client part.
     */
    @Test
    void clientDefaultsToNone() {
        var metadata = AddonMetadata.parse("""
                {"id": "example", "version": "1.0.0"}
                """);

        assertThat(metadata.client()).isEqualTo(ClientPart.NONE);
    }

    /**
     * Checks that each value of {@code client} is read.
     */
    @Test
    void clientReadsEachValue() {
        var none = AddonMetadata.parse("""
                {"id": "example", "version": "1.0.0", "client": "none"}
                """);
        var optional = AddonMetadata.parse("""
                {"id": "example", "version": "1.0.0", "client": "optional"}
                """);
        var required = AddonMetadata.parse("""
                {"id": "example", "version": "1.0.0", "client": "required"}
                """);

        assertThat(none.client()).isEqualTo(ClientPart.NONE);
        assertThat(optional.client()).isEqualTo(ClientPart.OPTIONAL);
        assertThat(required.client()).isEqualTo(ClientPart.REQUIRED);
    }

    /**
     * Checks that a {@code client} value that is not {@code none}, {@code optional} or {@code required} is refused
     * with a message that names the value and the allowed values.
     */
    @Test
    void anUnknownClientValueIsRefused() {
        assertThatThrownBy(() -> AddonMetadata.parse("""
                {"id": "example", "version": "1.0.0", "client": "sometimes"}
                """))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sometimes")
                .hasMessageContaining("none, optional, required");
    }

    /**
     * Checks that an addon without {@code client_versions} accepts only its own version.
     */
    @Test
    void clientVersionsDefaultsToTheOwnVersion() {
        var metadata = AddonMetadata.parse("""
                {"id": "example", "version": "1.2.0"}
                """);

        assertThat(metadata.clientVersions().test("1.2.0")).isTrue();
        assertThat(metadata.clientVersions().test("1.2.1")).isFalse();
    }

    /**
     * Checks that {@code client_versions} is read as a range. {@code >=1.2 <2} is the {@code VersionRange} form of
     * {@code [1.2,2)}.
     */
    @Test
    void clientVersionsReadsARange() {
        var metadata = AddonMetadata.parse("""
                {"id": "example", "version": "1.5.0", "client_versions": ">=1.2 <2"}
                """);

        assertThat(metadata.clientVersions().test("1.1.9")).isFalse();
        assertThat(metadata.clientVersions().test("1.2.0")).isTrue();
        assertThat(metadata.clientVersions().test("1.9.3")).isTrue();
        assertThat(metadata.clientVersions().test("2.0.0")).isFalse();
    }

    /**
     * Checks that a {@code client_versions} value that is not a valid range is refused with a message that names
     * the field and the value.
     *
     * @param range the range that is not valid
     */
    @ParameterizedTest
    @ValueSource(strings = {">=banana", "[1.2,2)"})
    void aBadClientVersionsRangeIsRefused(String range) {
        assertThatThrownBy(() -> AddonMetadata.parse("{\"id\": \"example\", \"version\": \"1.0.0\", \"client_versions\": \"" + range + "\"}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("client_versions")
                .hasMessageContaining(range);
    }
}
