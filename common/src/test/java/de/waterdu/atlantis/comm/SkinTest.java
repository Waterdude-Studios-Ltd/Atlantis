package de.waterdu.atlantis.comm;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link Skin} tells a value from Mojang from a value that an older version rebuilt.
 */
class SkinTest {

    /**
     * Checks that a value with a {@code profileId} is not rebuilt, and that a value without one is.
     */
    @Test
    void aValueWithoutAProfileIsRebuilt() {
        var original = new Skin(SkinTest.encode("{\"timestamp\":1,\"profileId\":\"abc\",\"profileName\":\"x\",\"textures\":{\"SKIN\":{\"url\":\"u\",\"metadata\":{\"model\":\"slim\"}}}}"), "signature");
        var rebuilt = new Skin(SkinTest.encode("{\"signatureRequired\":true,\"textures\":{\"SKIN\":{\"url\":\"u\"}}}"), "signature");

        assertThat(original.isRebuilt()).isFalse();
        assertThat(rebuilt.isRebuilt()).isTrue();
        assertThat(new Skin().isRebuilt()).isFalse();
    }

    /**
     * Encodes the text as Base64.
     *
     * @param json the text
     * @return the Base64 of the text
     */
    private static String encode(String json) {
        return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
