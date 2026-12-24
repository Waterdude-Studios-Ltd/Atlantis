package de.waterdu.atlantis.mojang;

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
     * Checks that the URLs and the model come from the texture value.
     */
    @Test
    void theTexturesComeFromTheValue() {
        var slim = new Skin(SkinTest.encode("{\"profileId\":\"abc\",\"textures\":{\"SKIN\":{\"url\":\"skin\",\"metadata\":{\"model\":\"slim\"}},\"CAPE\":{\"url\":\"cape\"}}}"), "");
        var classic = new Skin(SkinTest.encode("{\"profileId\":\"abc\",\"textures\":{\"SKIN\":{\"url\":\"skin\"}}}"), "");
        var broken = new Skin("not base64!", "");

        assertThat(slim.skinUrl()).isEqualTo("skin");
        assertThat(slim.capeUrl()).isEqualTo("cape");
        assertThat(slim.isSlim()).isTrue();
        assertThat(classic.skinUrl()).isEqualTo("skin");
        assertThat(classic.capeUrl()).isNull();
        assertThat(classic.isSlim()).isFalse();
        assertThat(broken.skinUrl()).isNull();
        assertThat(broken.isSlim()).isFalse();
        assertThat(new Skin().skinUrl()).isNull();
    }

    /**
     * Checks that the property holds the value, and the signature only if there is one.
     */
    @Test
    void thePropertyHoldsTheSignatureIfThereIsOne() {
        var signed = new Skin("value", "signature").toProperty();
        var unsigned = new Skin("value", "").toProperty();

        assertThat(signed.name()).isEqualTo("textures");
        assertThat(signed.value()).isEqualTo("value");
        assertThat(signed.signature()).isEqualTo("signature");
        assertThat(unsigned.signature()).isNull();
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
