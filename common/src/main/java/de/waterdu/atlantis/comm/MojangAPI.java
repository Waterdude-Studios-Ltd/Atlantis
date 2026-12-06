package de.waterdu.atlantis.comm;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.util.java.ExceptionUtils;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Sends {@link Query} requests to the Mojang API on a small pool of its own, with connect and read timeouts, so that a
 * slow Mojang server cannot block {@link Atlantis#THREAD_POOL}.
 */
public final class MojangAPI {

    private static final int CONNECT_TIMEOUT_MILLIS = 5000;
    private static final int READ_TIMEOUT_MILLIS = 10000;
    private static final AtomicInteger THREADS = new AtomicInteger();
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(2, task -> {
        var thread = new Thread(task, "Atlantis Mojang API " + THREADS.incrementAndGet());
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
     * @throws IOException if the request fails or times out
     */
    public static InputStream open(URI uri) throws IOException {
        var connection = uri.toURL().openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
        connection.setReadTimeout(READ_TIMEOUT_MILLIS);
        return connection.getInputStream();
    }

    /**
     * Single point of access for requests to the Mojang API.
     * Uses {@link Query}, a type-bounded {@link Runnable}.
     * <p>
     * Available default queries:
     * {@link SkinQuery}, returns a {@link Skin}.
     * {@link UsernameQuery}, returns a {@link String}.
     * {@link UUIDQuery}, returns a {@link UUID}.
     * <p>
     * Atlantis also caches the information from these requests automatically. See {@link AtlantisData}.
     *
     * @param query the {@link Query} to submit to Mojang
     * @return a future that completes with the result of the {@link Query}. If nothing comes back, the result is null.
     * @param <T> the type returned by the {@link Query} used
     */
    public static <T> CompletableFuture<T> query(Query<T> query) {
        EXECUTOR.submit(query);
        return query.future();
    }
}
