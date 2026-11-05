package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import io.lettuce.core.RedisURI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Parsing of Redis connection URLs. Valid URLs connect immediately. Thus, only invalid URLs go through the constructor.
 */
@ExtendWith(AtlantisTestEnvironment.class)
class RedisUrlTest {

    private boolean previousSsl;

    /**
     * Turns off the SSL setting, so that only the scheme decides about SSL.
     */
    @BeforeEach
    void disableSsl() {
        this.previousSsl = Settings.get().isRedisSSL();
        Settings.get().setRedisSSL(false);
    }

    /**
     * Restores the SSL setting.
     */
    @AfterEach
    void restoreSsl() {
        Settings.get().setRedisSSL(this.previousSsl);
    }

    /**
     * Checks that a URL with a username and a password parses into the host, port, username and password.
     */
    @Test
    void usernameAndPassword() {
        var uri = Redis.parseUri("redis://user:secret@10.0.0.2:6380/");

        assertAddress(uri, "10.0.0.2", 6380);
        assertThat(uri.getUsername()).isEqualTo("user");
        assertThat(password(uri)).isEqualTo("secret");
        assertThat(uri.isSsl()).isFalse();
    }

    /**
     * Checks that a URL with only a password parses without a username.
     */
    @Test
    void passwordOnly() {
        var uri = Redis.parseUri("redis://secret@localhost:6379/");

        assertAddress(uri, "localhost", 6379);
        assertThat(uri.getUsername()).isNull();
        assertThat(password(uri)).isEqualTo("secret");
    }

    /**
     * Checks that a URL without credentials parses without a username and a password.
     */
    @Test
    void noCredentials() {
        var uri = Redis.parseUri("redis://localhost:6379");

        assertAddress(uri, "localhost", 6379);
        assertThat(uri.getPassword()).isNull();
    }

    /**
     * Checks that only the first colon separates the username from the password, and that the credentials end at
     * the last {@code @}, so that a password can contain both.
     */
    @Test
    void passwordMayContainColonsAndAtSigns() {
        assertThat(password(Redis.parseUri("redis://user:pa:ss@host:1/"))).isEqualTo("pa:ss");
        assertThat(password(Redis.parseUri("redis://a@b@host:6379"))).isEqualTo("a@b");
    }

    /**
     * Checks that the {@code rediss} scheme connects with SSL.
     */
    @Test
    void theRedissSchemeUsesSsl() {
        assertThat(Redis.parseUri("rediss://host:6380").isSsl()).isTrue();
    }

    /**
     * Checks that a database index after the port selects the database.
     */
    @Test
    void aDatabaseIndexSelectsTheDatabase() {
        assertThat(Redis.parseUri("redis://host:6379/2").getDatabase()).isEqualTo(2);
    }

    /**
     * Checks that an IPv6 host in brackets parses.
     */
    @Test
    void ipv6HostsAreInBrackets() {
        assertAddress(Redis.parseUri("redis://secret@[::1]:6379/"), "::1", 6379);
    }

    /**
     * Checks that the constructor throws {@link Redis.InvalidRedisUrlException} with the URL for an invalid URL.
     *
     * @param url the invalid URL
     */
    @ParameterizedTest
    @ValueSource(strings = {"redis://localhost", "redis://host:port", "redis://host:1:2", "redis://:6379", "http://host:6379", "redis://host:6379/x", "redis://[::1]6379", "redis://host:70000"})
    void invalidUrlsAreRejected(String url) {
        assertThatThrownBy(() -> new Redis(url))
                .isInstanceOf(Redis.InvalidRedisUrlException.class)
                .hasMessageContaining("redis")
                .satisfies(e -> assertThat(((Redis.InvalidRedisUrlException) e).getURI()).isEqualTo(url));
    }

    /**
     * Checks the host and the port of the URI.
     *
     * @param uri the URI to check
     * @param host the expected host
     * @param port the expected port
     */
    private static void assertAddress(RedisURI uri, String host, int port) {
        assertThat(uri.getHost()).isEqualTo(host);
        assertThat(uri.getPort()).isEqualTo(port);
    }

    /**
     * Gets the password of the URI as a string.
     *
     * @param uri the URI
     * @return the password
     */
    private static String password(RedisURI uri) {
        return new String(uri.getPassword());
    }
}
