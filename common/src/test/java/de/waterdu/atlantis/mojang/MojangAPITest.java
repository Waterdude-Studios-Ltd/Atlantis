package de.waterdu.atlantis.mojang;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how {@link MojangAPI} checks names and reads responses.
 */
class MojangAPITest {

    /**
     * Checks that only names of 1 to 16 letters, digits or underscores are valid.
     */
    @Test
    void onlyAccountNamesAreValid() {
        assertThat(MojangAPI.isValidName("Notch")).isTrue();
        assertThat(MojangAPI.isValidName("jeb_")).isTrue();
        assertThat(MojangAPI.isValidName("a")).isTrue();
        assertThat(MojangAPI.isValidName("abcdefghijklmnop")).isTrue();

        assertThat(MojangAPI.isValidName("")).isFalse();
        assertThat(MojangAPI.isValidName("abcdefghijklmnopq")).isFalse();
        assertThat(MojangAPI.isValidName("bad name")).isFalse();
        assertThat(MojangAPI.isValidName("../profile")).isFalse();
        assertThat(MojangAPI.isValidName("name?x=1")).isFalse();
    }

    /**
     * Checks that only a successful response with a JSON body gives a body.
     */
    @Test
    void onlyASuccessfulJsonResponseHasABody() {
        assertThat(MojangAPI.body(new MojangAPI.Response(200, "{\"id\":\"x\"}"), "Test")).isNotNull();

        assertThat(MojangAPI.body(new MojangAPI.Response(200, ""), "Test")).isNull();
        assertThat(MojangAPI.body(new MojangAPI.Response(200, "<html>"), "Test")).isNull();
        assertThat(MojangAPI.body(new MojangAPI.Response(204, ""), "Test")).isNull();
        assertThat(MojangAPI.body(new MojangAPI.Response(404, "{\"errorMessage\":\"Not Found\"}"), "Test")).isNull();
        assertThat(MojangAPI.body(new MojangAPI.Response(429, ""), "Test")).isNull();
        assertThat(MojangAPI.body(new MojangAPI.Response(500, "{}"), "Test")).isNull();
    }
}
