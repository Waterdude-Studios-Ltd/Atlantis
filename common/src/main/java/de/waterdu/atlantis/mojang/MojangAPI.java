package de.waterdu.atlantis.mojang;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Sends {@link Query} requests to the Mojang API on a small pool of its own, with connect and request timeouts, so
 * that a slow Mojang server cannot block {@link Atlantis#THREAD_POOL}.
 */
public final class MojangAPI {

    /**
     * The most names that one request to {@link #PROFILES_BY_NAMES} accepts.
     */
    public static final int MAX_NAMES_PER_REQUEST = 10;

    static final String PROFILE_BY_NAME = "https://api.minecraftservices.com/minecraft/profile/lookup/name/";
    static final String PROFILE_BY_UUID = "https://api.minecraftservices.com/minecraft/profile/lookup/";
    static final String PROFILES_BY_NAMES = "https://api.minecraftservices.com/minecraft/profile/lookup/bulk/byname";
    static final String SESSION_PROFILE = "https://sessionserver.mojang.com/session/minecraft/profile/";

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final String USER_AGENT = "Atlantis/" + Atlantis.VERSION;
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(MojangAPI.CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private static final AtomicInteger THREADS = new AtomicInteger();
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2, task -> {
        var thread = new Thread(task, "Atlantis Mojang API " + MojangAPI.THREADS.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    });

    private MojangAPI() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Opens a request to the Mojang API with a connect timeout of 5 seconds and a read timeout of 10 seconds.
     *
     * @param uri the address of the request
     * @return the stream of the response
     * @throws IOException if the request fails, times out or does not succeed
     */
    public static InputStream open(URI uri) throws IOException {
        var connection = uri.toURL().openConnection();
        connection.setConnectTimeout((int) MojangAPI.CONNECT_TIMEOUT.toMillis());
        connection.setReadTimeout((int) MojangAPI.REQUEST_TIMEOUT.toMillis());
        connection.setRequestProperty("User-Agent", MojangAPI.USER_AGENT);

        return connection.getInputStream();
    }

    /**
     * Sends a GET request to the Mojang API. This method blocks, so do not call it on the main thread.
     *
     * @param uri the address of the request
     * @return the status and the body of the response
     * @throws IOException if the request fails or times out
     * @throws InterruptedException if the thread is interrupted while it waits for the response
     */
    public static Response get(URI uri) throws IOException, InterruptedException {
        return MojangAPI.send(MojangAPI.request(uri).GET().build());
    }

    /**
     * Sends a POST request with a JSON body to the Mojang API. This method blocks, so do not call it on the main
     * thread.
     *
     * @param uri the address of the request
     * @param body the JSON body of the request
     * @return the status and the body of the response
     * @throws IOException if the request fails or times out
     * @throws InterruptedException if the thread is interrupted while it waits for the response
     */
    public static Response post(URI uri, JsonElement body) throws IOException, InterruptedException {
        var request = MojangAPI.request(uri)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        return MojangAPI.send(request);
    }

    /**
     * Checks if a name can belong to a Minecraft account: 1 to 16 letters, digits or underscores. Queries do not
     * send a request for any other name.
     *
     * @param name the name to check
     * @return {@code true} if the name is valid
     */
    public static boolean isValidName(String name) {
        return MojangAPI.NAME.matcher(name).matches();
    }

    /**
     * Single point of access for requests to the Mojang API.
     * Uses {@link Query}, a type-bounded {@link Runnable}.
     * <p>
     * Available default queries:
     * {@link ProfileQuery}, returns a {@link MojangProfile}.
     * {@link SkinQuery}, returns a {@link Skin}.
     * {@link UsernameQuery}, returns a {@link String}.
     * {@link UUIDQuery}, returns a {@link UUID}.
     * {@link UUIDsQuery}, returns a map of names to {@link UUID}s.
     * <p>
     * Atlantis also caches the information from these requests automatically. See {@link AtlantisData}.
     *
     * @param query the {@link Query} to submit to Mojang
     * @return a future that completes with the result of the {@link Query}
     * @param <T> the type returned by the {@link Query} used
     */
    public static <T> CompletableFuture<T> query(Query<T> query) {
        MojangAPI.EXECUTOR.submit(query);
        return query.future();
    }

    /**
     * Reads the JSON body of a response. Logs the reason when there is no body to read: debug for a profile that
     * does not exist, a warning for anything else.
     *
     * @param response the response
     * @param query the name of the query, for the log
     * @return the body, or {@code null} if the response has no profile or did not succeed
     */
    static @Nullable JsonElement body(Response response, String query) {
        return switch (response.status()) {
            case 200 -> {
                var json = response.json();
                if (json == null) {
                    AtlantisLogger.warn("{} query failed: the Mojang API sent a body that is not JSON", query);
                }

                yield json;
            }
            case 204, 404 -> {
                AtlantisLogger.debug("{} query found no profile", query);
                yield null;
            }
            case 429 -> {
                AtlantisLogger.warn("{} query failed: the Mojang API rate limit is reached", query);
                yield null;
            }
            default -> {
                AtlantisLogger.warn("{} query failed: the Mojang API sent HTTP {}", query, response.status());
                yield null;
            }
        };
    }

    /**
     * Creates a request with the timeout and the User-Agent of Atlantis.
     *
     * @param uri the address of the request
     * @return the request builder
     */
    private static HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri)
                .timeout(MojangAPI.REQUEST_TIMEOUT)
                .header("User-Agent", MojangAPI.USER_AGENT)
                .header("Accept", "application/json");
    }

    /**
     * Sends a request and reads the body as UTF-8 text.
     *
     * @param request the request
     * @return the status and the body of the response
     * @throws IOException if the request fails or times out
     * @throws InterruptedException if the thread is interrupted while it waits for the response
     */
    private static Response send(HttpRequest request) throws IOException, InterruptedException {
        var response = MojangAPI.CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Response(response.statusCode(), response.body());
    }

    /**
     * Holds the status and the body of a response from the Mojang API.
     *
     * @param status the HTTP status code
     * @param body the body as text, empty if there is none
     */
    public record Response(int status, String body) {

        /**
         * Parses the body as a JSON object or array, the two forms that the Mojang API sends.
         *
         * @return the JSON, or {@code null} if the body is empty or is not a JSON object or array
         */
        public @Nullable JsonElement json() {
            if (this.body.isBlank()) {
                return null;
            }

            try {
                var json = JsonParser.parseString(this.body);
                return json.isJsonObject() || json.isJsonArray() ? json : null;
            } catch (JsonParseException e) {
                return null;
            }
        }
    }
}
