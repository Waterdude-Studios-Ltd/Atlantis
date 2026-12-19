package de.waterdu.atlantis.mod.version;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionCheck;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionStatus;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.SharedConstants;
import org.apache.maven.artifact.versioning.ComparableVersion;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.zip.GZIPInputStream;

/**
 * Checks mods for updates against update files in the format of NeoForge's version checker. It gives the same
 * results as NeoForge for the same file, so it covers Fabric mods, addons and NeoForge mods with a URL from
 * {@link Settings#getUpdateUrls()}.
 * <p>
 * Mods are registered with {@link #track} when the loader lists them. The checks start with {@link #start()}, after
 * the settings load. Each URL is fetched once, even if several mods share it.
 */
public final class UpdateChecker {

    private static final int MAX_REDIRECTS = Integer.getInteger("http.maxRedirects", 20);
    private static final Duration TIMEOUT = Duration.ofSeconds(Integer.getInteger("http.timeoutSecs", 15));

    private static final Map<String, Target> TARGETS = new ConcurrentHashMap<>();
    private static final Map<String, CompletableFuture<VersionCheck>> RESULTS = new ConcurrentHashMap<>();
    private static final Map<String, CompletableFuture<UpdateJson>> FETCHES = new ConcurrentHashMap<>();

    private static volatile @Nullable Context context = null;

    private UpdateChecker() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Registers a mod for an update check. If the checks have started, the check of the mod starts at once. A mod
     * that is registered again with another version or URL, for example an addon after a reload, replaces its
     * registration, and its earlier result is dropped. This method touches no Minecraft classes.
     *
     * @param modId the ID of the mod
     * @param version the installed version of the mod
     * @param url the URL of the update file that the mod declares, or {@code null} if it declares none
     * @return gets the result of the check, or {@link VersionCheck#PENDING} until the check is done
     */
    public static Supplier<VersionCheck> track(String modId, String version, @Nullable String url) {
        var target = new Target(modId, version, url == null || url.isBlank() ? null : url);
        var previous = UpdateChecker.TARGETS.put(modId, target);
        if (!target.equals(previous)) {
            if (previous != null) {
                UpdateChecker.RESULTS.remove(modId);
            }

            var current = UpdateChecker.context;
            if (current != null) {
                UpdateChecker.check(current, target);
            }
        }
        return () -> UpdateChecker.result(modId);
    }

    /**
     * Forgets a mod and the result of its check, for example an addon that unloads.
     *
     * @param modId the ID of the mod
     */
    public static void forget(String modId) {
        UpdateChecker.TARGETS.remove(modId);
        UpdateChecker.RESULTS.remove(modId);
    }

    /**
     * Lists the mods of the loader so that they register, then starts the checks with the running Minecraft version,
     * the settings and {@link Atlantis#THREAD_POOL}. Calls after the first do nothing.
     *
     * @return completes when all the checks that started are done
     */
    public static CompletableFuture<Void> start() {
        Mods.modLoader().mods();
        var settings = Settings.get();
        return UpdateChecker.start(
                SharedConstants.getCurrentVersion().getName(),
                settings.isVersionCheck(),
                settings.getUpdateUrls(),
                Atlantis.THREAD_POOL.getPool()
        );
    }

    /**
     * Starts the checks of all the registered mods. Calls after the first do nothing.
     *
     * @param minecraft the Minecraft version to read from the update files
     * @param enabled {@code false} to give every mod {@link VersionCheck#UNSUPPORTED} and fetch nothing
     * @param overrides the URLs of update files by mod ID, which replace the URLs that the mods declare
     * @param executor runs the fetches
     * @return completes when all the checks that started are done
     */
    public static synchronized CompletableFuture<Void> start(String minecraft, boolean enabled, Map<String, String> overrides, Executor executor) {
        if (UpdateChecker.context == null) {
            var client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
            var current = new Context(minecraft, enabled, Map.copyOf(overrides), executor, client);
            UpdateChecker.context = current;
            UpdateChecker.TARGETS.values().forEach(target -> UpdateChecker.check(current, target));
        }
        return UpdateChecker.all();
    }

    /**
     * @return completes when all the checks that started are done
     */
    public static CompletableFuture<Void> all() {
        return CompletableFuture.allOf(UpdateChecker.RESULTS.values().toArray(CompletableFuture[]::new));
    }

    /**
     * @param modId the ID of the mod
     * @return the result of the check of the mod, or {@link VersionCheck#PENDING} if it is not done
     */
    public static VersionCheck result(String modId) {
        var future = UpdateChecker.RESULTS.get(modId);
        return future == null ? VersionCheck.PENDING : future.getNow(VersionCheck.PENDING);
    }

    /**
     * Compares the installed version with the promoted versions of an update file. This is the algorithm of
     * NeoForge's version checker, with versions compared as Maven {@link ComparableVersion}s.
     *
     * @param json the update file
     * @param minecraft the Minecraft version to read from the file
     * @param current the installed version
     * @return the status, the target version, the homepage and the changelog of each version after the installed
     *     version up to the target
     */
    public static VersionCheck evaluate(UpdateJson json, String minecraft, String current) {
        var rec = json.recommended(minecraft);
        var lat = json.latest(minecraft);
        var installed = new ComparableVersion(current);

        VersionStatus status;
        ComparableVersion target = null;

        if (rec != null) {
            var recommended = new ComparableVersion(rec);
            var diff = recommended.compareTo(installed);
            if (diff == 0) {
                status = VersionStatus.UP_TO_DATE;
            } else if (diff < 0) {
                status = VersionStatus.AHEAD;

                if (lat != null) {
                    var latest = new ComparableVersion(lat);
                    if (installed.compareTo(latest) < 0) {
                        status = VersionStatus.OUTDATED;
                        target = latest;
                    }
                }
            } else {
                status = VersionStatus.OUTDATED;
                target = recommended;
            }
        } else if (lat != null) {
            var latest = new ComparableVersion(lat);
            status = installed.compareTo(latest) < 0 ? VersionStatus.BETA_OUTDATED : VersionStatus.BETA;
            target = latest;
        } else {
            status = VersionStatus.BETA;
        }

        var changelog = json.changelog(minecraft);
        var ordered = new ArrayList<ComparableVersion>();
        for (var key : changelog.keySet()) {
            var version = new ComparableVersion(key);
            if (version.compareTo(installed) > 0 && (target == null || version.compareTo(target) <= 0)) {
                ordered.add(version);
            }
        }

        ordered.sort(null);

        var changes = new LinkedHashMap<String, String>();
        for (var version : ordered) {
            changes.put(version.toString(), changelog.get(version.toString()));
        }

        return new VersionCheck(status, target == null ? null : target.toString(), json.homepage(), changes);
    }

    /**
     * Forgets all registrations, results and fetches, and allows {@link #start} to run again.
     */
    static synchronized void reset() {
        UpdateChecker.context = null;
        UpdateChecker.TARGETS.clear();
        UpdateChecker.RESULTS.clear();
        UpdateChecker.FETCHES.clear();
    }

    /**
     * Starts the check of a mod, unless it has started.
     *
     * @param context the settings of the checks
     * @param target the mod to check
     */
    private static void check(Context context, Target target) {
        UpdateChecker.RESULTS.computeIfAbsent(target.modId(), modId -> {
            if (!context.enabled()) {
                return CompletableFuture.completedFuture(VersionCheck.UNSUPPORTED);
            }

            var url = context.overrides().getOrDefault(modId, target.url());
            if (url == null || url.isBlank()) {
                return CompletableFuture.completedFuture(VersionCheck.NO_URL);
            }

            return UpdateChecker.fetch(context, url)
                    .thenApply(json -> UpdateChecker.evaluate(json, context.minecraft(), target.version()))
                    .exceptionally(err -> {
                        var cause = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
                        AtlantisLogger.warn("Failed to check {} for updates at {}: {}", modId, url, String.valueOf(cause));
                        return VersionCheck.FAILED;
                    });
        });
    }

    /**
     * Gets the update file at the URL. The file is fetched only once.
     *
     * @param context the settings of the checks
     * @param url the URL of the update file
     * @return completes with the parsed update file
     */
    private static CompletableFuture<UpdateJson> fetch(Context context, String url) {
        return UpdateChecker.FETCHES.computeIfAbsent(url, key -> CompletableFuture.supplyAsync(() -> {
            try {
                return UpdateJson.parse(UpdateChecker.download(context.client(), URI.create(key)));
            } catch (IOException e) {
                throw new CompletionException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CompletionException(e);
            }
        }, context.executor()));
    }

    /**
     * Downloads the body at the URI as text. It follows redirects in the same way as NeoForge's version checker
     * and decodes gzip.
     *
     * @param client the HTTP client
     * @param uri the URI to download
     * @return the body of the response
     * @throws IOException if the request fails, the status is not a success, or there are too many redirects
     * @throws InterruptedException if the thread is interrupted while it waits for the response
     */
    static String download(HttpClient client, URI uri) throws IOException, InterruptedException {
        var current = uri;
        for (var redirects = 0; redirects < MAX_REDIRECTS; redirects++) {
            var request = HttpRequest.newBuilder(current)
                    .timeout(TIMEOUT)
                    .header("Accept-Encoding", "gzip")
                    .header("User-Agent", UpdateChecker.userAgent())
                    .GET()
                    .build();

            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            var code = response.statusCode();
            if (code >= 300 && code <= 399) {
                response.body().close();
                var location = response.headers().firstValue("Location")
                        .orElseThrow(() -> new IOException("Got status " + code + " with no Location header from " + uri));
                current = current.resolve(location);
                continue;
            }

            if (code < 200 || code > 299) {
                response.body().close();
                throw new IOException("Got status " + code + " from " + uri);
            }

            var gzip = response.headers().firstValue("Content-Encoding").orElse("").equalsIgnoreCase("gzip");
            try (var body = gzip ? new GZIPInputStream(response.body()) : response.body()) {
                return new String(body.readAllBytes(), StandardCharsets.UTF_8);
            }
        }

        throw new IOException("Too many redirects while fetching " + uri);
    }

    /**
     * @return the User-Agent of the requests
     */
    private static String userAgent() {
        return "Java-http-client/" + System.getProperty("java.version") + " Atlantis/" + Atlantis.VERSION + " (+https://waterdu.de/)";
    }

    /**
     * Holds a registered mod.
     *
     * @param modId the ID of the mod
     * @param version the installed version of the mod
     * @param url the URL of the update file that the mod declares, or {@code null} if it declares none
     */
    private record Target(String modId, String version, @Nullable String url) {}

    /**
     * Holds the settings of the checks after they start.
     *
     * @param minecraft the Minecraft version to read from the update files
     * @param enabled {@code false} if checks are turned off
     * @param overrides the URLs of update files by mod ID
     * @param executor runs the fetches
     * @param client the HTTP client
     */
    private record Context(String minecraft, boolean enabled, Map<String, String> overrides, Executor executor, HttpClient client) {}
}
