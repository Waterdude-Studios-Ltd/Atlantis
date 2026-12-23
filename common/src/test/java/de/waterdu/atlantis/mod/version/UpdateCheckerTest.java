package de.waterdu.atlantis.mod.version;

import com.sun.net.httpserver.HttpServer;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionCheck;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link UpdateChecker}.
 */
class UpdateCheckerTest {

    private static final String MC = "1.21.1";
    private static final String FILE = """
            {
              "homepage": "https://example.com/",
              "promos": {"1.21.1-latest": "9.2.0", "1.21.1-recommended": "9.1.0"},
              "1.21.1": {"9.2.0": "Second", "9.0.0": "Zeroth", "9.1.0": "First"}
            }
            """;

    private HttpServer server;
    private ExecutorService executor;
    private final AtomicInteger requests = new AtomicInteger();

    /**
     * Starts a local HTTP server with a valid file at {@code /mod.json}, a redirect to it at {@code /moved.json},
     * and a 404 for every other path.
     *
     * @throws IOException if the server cannot start
     */
    @BeforeEach
    void startServer() throws IOException {
        UpdateChecker.reset();
        this.executor = Executors.newCachedThreadPool();
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/", exchange -> {
            this.requests.incrementAndGet();
            var path = exchange.getRequestURI().getPath();
            if (path.equals("/mod.json")) {
                var body = FILE.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } else if (path.equals("/moved.json")) {
                exchange.getResponseHeaders().add("Location", "/mod.json");
                exchange.sendResponseHeaders(302, -1);
            } else {
                exchange.sendResponseHeaders(404, -1);
            }

            exchange.close();
        });

        this.server.start();
    }

    /**
     * Stops the server and the executor, and resets the checker.
     */
    @AfterEach
    void stopServer() {
        this.server.stop(0);
        this.executor.shutdownNow();
        UpdateChecker.reset();
    }

    /**
     * Checks each status branch of the NeoForge algorithm, and that a version with any qualifier is older than its
     * release.
     *
     * @param recommended the recommended version, or an empty string for none
     * @param latest the latest version, or an empty string for none
     * @param current the installed version
     * @param status the expected status
     * @param target the expected target, or an empty string for none
     */
    @ParameterizedTest
    @CsvSource({
            "1.0.0, 1.1.0, 1.0.0, UP_TO_DATE, ''",
            "1.0.0, '', 1.1.0, AHEAD, ''",
            "1.0.0, 1.1.0, 1.1.0, AHEAD, ''",
            "1.0.0, 1.2.0, 1.1.0, OUTDATED, 1.2.0",
            "1.1.0, 1.2.0, 1.0.0, OUTDATED, 1.1.0",
            "'', 1.1.0, 1.0.0, BETA_OUTDATED, 1.1.0",
            "'', 1.0.0, 1.0.0, BETA, 1.0.0",
            "'', 1.0.0, 1.1.0, BETA, 1.0.0",
            "'', '', 1.0.0, BETA, ''",
            "'', 1.0.0, 1.0.0-beta.1, BETA_OUTDATED, 1.0.0",
            "1.0, '', 1.0.0, UP_TO_DATE, ''",
            "10.0.0, 10.0.0, 10.0.0-dev, OUTDATED, 10.0.0",
            "'', 10.0.0-dev.2, 10.0.0-dev.1, BETA_OUTDATED, 10.0.0-dev.2",
            "10.0.0, 10.1.0-dev, 10.0.0, UP_TO_DATE, ''",
            "10.0.0, '', 10.0.0+1.21.1, UP_TO_DATE, ''",
    })
    void evaluatesLikeNeoForge(String recommended, String latest, String current, VersionStatus status, String target) {
        var promos = new HashMap<String, String>();
        if (!recommended.isEmpty()) {
            promos.put(MC + UpdateJson.RECOMMENDED_SUFFIX, recommended);
        }

        if (!latest.isEmpty()) {
            promos.put(MC + UpdateJson.LATEST_SUFFIX, latest);
        }

        var check = UpdateChecker.evaluate(new UpdateJson(null, promos, Map.of()), MC, current);

        assertThat(check.status()).isEqualTo(status);
        assertThat(check.target()).isEqualTo(target.isEmpty() ? null : target);
    }

    /**
     * Checks that the changes hold the versions after the installed version up to the target, oldest first, and
     * that the homepage is kept.
     */
    @Test
    void collectsChangesUpToTheTarget() {
        var json = UpdateJson.parse("""
                {
                  "homepage": "https://example.com/",
                  "promos": {"1.21.1-latest": "1.3.0", "1.21.1-recommended": "1.2.0"},
                  "1.21.1": {"1.3.0": "c", "1.0.0": "z", "1.2.0": "b", "1.1.0": "a"}
                }
                """);

        var check = UpdateChecker.evaluate(json, MC, "1.0.0");

        assertThat(check.status()).isEqualTo(VersionStatus.OUTDATED);
        assertThat(check.target()).isEqualTo("1.2.0");
        assertThat(check.homepage()).isEqualTo("https://example.com/");
        assertThat(check.changes()).containsExactly(Map.entry("1.1.0", "a"), Map.entry("1.2.0", "b"));
    }

    /**
     * Checks that a file without the Minecraft version gives {@link VersionStatus#BETA} with no changes.
     */
    @Test
    void missingMinecraftVersionIsBeta() {
        var json = UpdateJson.parse("""
                {"promos": {"1.20.1-latest": "2.0.0"}, "1.20.1": {"2.0.0": "x"}}
                """);

        var check = UpdateChecker.evaluate(json, MC, "1.0.0");

        assertThat(check.status()).isEqualTo(VersionStatus.BETA);
        assertThat(check.target()).isNull();
        assertThat(check.changes()).isEmpty();
    }

    /**
     * Checks that mods that share a URL cause one request, that redirects are followed, and that the results are
     * pending until the checks start.
     *
     * @throws Exception if the wait fails
     */
    @Test
    void fetchesEachUrlOnceAndFollowsRedirects() throws Exception {
        var first = UpdateChecker.track("first", "9.0.0", this.url("/mod.json"));
        var second = UpdateChecker.track("second", "9.2.0", this.url("/mod.json"));
        var moved = UpdateChecker.track("moved", "9.1.0", this.url("/moved.json"));

        assertThat(first.get()).isEqualTo(VersionCheck.PENDING);

        UpdateChecker.start(MC, true, Map.of(), this.executor).get(60, TimeUnit.SECONDS);

        assertThat(first.get().status()).isEqualTo(VersionStatus.OUTDATED);
        assertThat(first.get().target()).isEqualTo("9.1.0");
        assertThat(first.get().changes()).containsExactly(Map.entry("9.1.0", "First"));
        assertThat(second.get().status()).isEqualTo(VersionStatus.AHEAD);
        assertThat(moved.get().status()).isEqualTo(VersionStatus.UP_TO_DATE);
        assertThat(this.requests).hasValue(3);
    }

    /**
     * Checks that a missing file fails, that a mod with no URL gets {@link VersionCheck#NO_URL}, that a URL from the
     * overrides replaces the declared one, and that a mod registered after the start is checked at once.
     *
     * @throws Exception if the wait fails
     */
    @Test
    void handlesFailuresMissingUrlsAndOverrides() throws Exception {
        var missing = UpdateChecker.track("missing", "1.0.0", this.url("/missing.json"));
        var none = UpdateChecker.track("none", "1.0.0", null);
        var overridden = UpdateChecker.track("overridden", "9.1.0", null);

        UpdateChecker.start(MC, true, Map.of("overridden", this.url("/mod.json")), this.executor).get(60, TimeUnit.SECONDS);
        var late = UpdateChecker.track("late", "9.1.0", this.url("/mod.json"));
        UpdateChecker.all().get(60, TimeUnit.SECONDS);

        assertThat(missing.get()).isEqualTo(VersionCheck.FAILED);
        assertThat(none.get()).isEqualTo(VersionCheck.NO_URL);
        assertThat(overridden.get().status()).isEqualTo(VersionStatus.UP_TO_DATE);
        assertThat(late.get().status()).isEqualTo(VersionStatus.UP_TO_DATE);
    }

    /**
     * Checks that a mod registered again with a new version, as an addon after a reload, is checked again with that
     * version.
     *
     * @throws Exception if the wait fails
     */
    @Test
    void aNewVersionIsCheckedAgain() throws Exception {
        var old = UpdateChecker.track("reloaded", "9.0.0", this.url("/mod.json"));
        UpdateChecker.start(MC, true, Map.of(), this.executor).get(60, TimeUnit.SECONDS);
        assertThat(old.get().status()).isEqualTo(VersionStatus.OUTDATED);

        var updated = UpdateChecker.track("reloaded", "9.1.0", this.url("/mod.json"));
        UpdateChecker.all().get(60, TimeUnit.SECONDS);

        assertThat(updated.get().status()).isEqualTo(VersionStatus.UP_TO_DATE);
    }

    /**
     * Checks that turning the checks off gives {@link VersionCheck#UNSUPPORTED} and fetches nothing.
     *
     * @throws Exception if the wait fails
     */
    @Test
    void disabledChecksFetchNothing() throws Exception {
        var mod = UpdateChecker.track("mod", "1.0.0", this.url("/mod.json"));

        UpdateChecker.start(MC, false, Map.of(), this.executor).get(60, TimeUnit.SECONDS);

        assertThat(mod.get()).isEqualTo(VersionCheck.UNSUPPORTED);
        assertThat(this.requests).hasValue(0);
    }

    /**
     * @param path the path on the local server
     * @return the URL of the path
     */
    private String url(String path) {
        return "http://127.0.0.1:" + this.server.getAddress().getPort() + path;
    }
}
