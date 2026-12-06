package de.waterdu.atlantis.file.storage;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.Sets;
import com.google.gson.Gson;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.ClassHolder;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.datatypes.Data;
import de.waterdu.atlantis.file.datatypes.NamedData;
import de.waterdu.atlantis.util.java.UUIDUtils;
import de.waterdu.atlantis.util.java.interfaces.QuadConsumer;
import de.waterdu.atlantis.util.server.ServerUtils;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;

import java.io.File;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Volatile Redis {@link Storage} implementation for AtlantisConfig.
 * <p>
 * <a href="https://github.com/EnvyWare/API">Danil</a>
 * <a href="https://lettuce.io/">🥬</a>
 */
public class Redis implements Storage {

    private final UUID uuid = UUID.randomUUID();
    private final Set<UUID> connections = Sets.newConcurrentHashSet();

    private final AtomicBoolean ack = new AtomicBoolean(false);
    private final AtomicBoolean warnedAboutProtocol = new AtomicBoolean(false);

    private final RedisURI uri;
    private final RedisClient client;
    private final StatefulRedisPubSubConnection<String, String> sub; // in
    private final StatefulRedisPubSubConnection<String, String> pub; // out

    private final Map<UUID, Long> timestamps = new ConcurrentHashMap<>();
    private final StorageTasks.Sequencer sequencer = new StorageTasks.Sequencer();

    private Config<? extends Configuration> config;

    private String channel;

    /**
     * Connects to Redis immediately.
     *
     * @param url the format is {@code redis[s]://[[user:]password@]host:port[/database]}. See {@link #parseUri}.
     * @throws InvalidRedisUrlException if the URL is not in this format
     */
    public Redis(String url) throws InvalidRedisUrlException {
        this(Redis.parseUri(url));
    }

    /**
     * Connects to Redis immediately.
     *
     * @param ip the host name or the IP address of the server
     * @param port the port of the server
     * @param username empty for no username
     * @param password empty for no password
     */
    public Redis(String ip, int port, String username, char[] password) {
        this(Redis.uriBuilder(ip, port, username, password, Settings.get().isRedisSSL()).build());
    }

    /**
     * Connects to Redis immediately.
     *
     * @param uri the address, the credentials and the options of the connection
     */
    public Redis(RedisURI uri) {
        this.uri = uri;
        this.client = RedisClient.create(this.uri);
        this.sub = this.client.connectPubSub();
        this.pub = this.client.connectPubSub();
    }

    /**
     * Creates a builder for the address and the credentials of a Redis server.
     *
     * @param host the host name or the IP address of the server
     * @param port the port of the server
     * @param username empty for no username
     * @param password empty for no password
     * @param ssl {@code true} to connect with SSL
     * @return the builder
     */
    public static RedisURI.Builder uriBuilder(String host, int port, String username, char[] password, boolean ssl) {
        var builder = RedisURI.builder().withHost(host).withPort(port).withSsl(ssl);
        if (!username.isEmpty()) {
            builder.withAuthentication(username, password);
        } else if (password.length > 0) {
            builder.withPassword(password);
        }
        return builder;
    }

    /**
     * Subscribes to the channel {@code modId:path} and sends a {@code HI} message to the other servers on it.
     *
     * @param config the config that uses this storage
     * @param modId the ID of the mod that owns the config
     * @param key the key of the config
     * @param path the path of the config, used in the channel name
     * @param gson the Gson instance of the config
     * @param configuration the default configuration instance
     * @param classes the classes of the config
     * @param <T> the configuration type
     */
    @Override
    public <T extends Configuration> void init(Config<T> config, String modId, String key, String path, Gson gson,
                                               T configuration, ClassHolder<T> classes) {
        this.config = config;
        this.channel = modId + ":" + path;
        this.sub.sync().subscribe(this.channel);
        this.sub.addListener(new RedisPubSubAdapter<>() {
            @Override
            public void message(String channel, String message) {
                Redis.this.receive(message);
            }
        });

        this.publishAsync(Message.HI.prepare(this));
    }

    /**
     * Sends a {@code BYE} message, so that the other servers forget this server, then closes both connections and
     * shuts down the client.
     *
     * @param config the config that uses this storage
     * @param <T> the configuration type
     */
    @Override
    public <T extends Configuration> void destruct(Config<T> config) {
        if (this.channel != null && this.pub.isOpen()) {
            try {
                this.publish(Message.BYE.prepare(this));
            } catch (Exception e) {
                AtlantisLogger.warn("Failed to tell the other servers on channel {} that this server leaves: {}", this.channel, e.getMessage());
            }
        }

        this.sub.close();
        this.pub.close();
        this.client.shutdown();
    }

    /**
     * @return the UUID of this storage on its channel
     */
    @VisibleForTesting
    UUID uuid() {
        return this.uuid;
    }

    /**
     * @return a copy of the UUIDs of the other servers that this storage knows on its channel
     */
    @VisibleForTesting
    Set<UUID> connections() {
        return Set.copyOf(this.connections);
    }

    /**
     * Publishes every data instance in memory, or publishes the configuration under the zeroed UUID, with the current
     * time as the timestamp.
     *
     * @param config the config to publish
     * @param <T> the configuration type
     * @return a future of {@code true} if the publish was successful, or of {@code false} if the server is not alive
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> write(Config<T> config) {
        return this.write(config, true);
    }

    /**
     * Publishes every data instance in memory, or publishes the configuration under the zeroed UUID. The instances are
     * serialized on the calling thread, and the publishes run on {@link Atlantis#THREAD_POOL}.
     *
     * @param config the config to publish
     * @param updateTimestamps sets the timestamps to the current time. If not set, each instance keeps its stored
     *     timestamp, as in a sync dump.
     * @param <T> the configuration type
     * @return a future of {@code true} if the publish was successful, or of {@code false} if the server is not alive
     */
    private <T extends Configuration> CompletableFuture<Boolean> write(Config<T> config, boolean updateTimestamps) {
        var result = new CompletableFuture<Boolean>();
        if (!this.isServerAlive()) {
            result.complete(false);
            return result;
        }

        if (config.container().isData()) {
            var publishes = new ArrayList<CompletableFuture<Boolean>>();
            for (T out : config.uuidDataMap().values()) {
                if (out != null) {
                    publishes.add(this.writeSpecific(config, out, updateTimestamps));
                }
            }

            CompletableFuture.allOf(publishes.toArray(CompletableFuture[]::new)).whenComplete((done, err) -> {
                var success = publishes.stream().allMatch(publish -> Boolean.TRUE.equals(publish.getNow(false)));
                if (success) {
                    AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Successfully published {}", config.name());
                }

                result.complete(success);
            });
        } else {
            var ticket = StorageTasks.Sequencer.ticket();
            var stamp = updateTimestamps ? System.currentTimeMillis() : this.timestamps.getOrDefault(UUIDUtils.ZEROED_UUID, 0L);
            var json = StorageTasks.snapshot(() -> config.gson().toJson(config.container().get()), config.name());
            if (json == null) {
                result.complete(false);
                return result;
            }

            Atlantis.THREAD_POOL.submit(StorageTasks.guarded(result, false, "publish " + config.name(), () -> {
                if (this.publishInOrder(UUIDUtils.ZEROED_UUID, json, stamp, ticket)) {
                    AtlantisLogger.log(Settings.get().getLogLoadMessages(), "Successfully published {}", config.name());
                    config.remapLang();
                }

                result.complete(true);
            }));
        }

        return result;
    }

    /**
     * Publishes the data instance on the channel.
     *
     * @param config the config of the data
     * @param data the data instance to publish
     * @param <T> the configuration type
     * @return a future of {@code true} if the publish was successful
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) {
        return this.writeSpecific(config, data, true);
    }

    /**
     * Serializes the data instance on the calling thread, then publishes it on the channel on
     * {@link Atlantis#THREAD_POOL}. The timestamp is taken with the snapshot, and publishes of the same instance are
     * sent in the order of their snapshots.
     *
     * @param config the config of the data
     * @param data the data instance to publish
     * @param updateTimestamps sets the timestamp of the instance to the current time. If not set, the instance keeps
     *     its stored timestamp.
     * @param <T> the configuration type
     * @return a future of {@code true} if the publish was successful or skipped as old, or of {@code false} if the
     *     server is not alive or the publish failed
     */
    private <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data, boolean updateTimestamps) {
        var result = new CompletableFuture<Boolean>();
        if (!this.isServerAlive()) {
            result.complete(false);
            return result;
        }

        var uuid = data.uuid();
        var ticket = StorageTasks.Sequencer.ticket();
        var stamp = updateTimestamps ? System.currentTimeMillis() : this.timestamps.getOrDefault(uuid, 0L);
        var json = StorageTasks.snapshot(() -> config.gson().toJson(data), "an instance of " + config.name());
        if (json == null) {
            result.complete(false);
            return result;
        }

        Atlantis.THREAD_POOL.submit(() -> {
            try {
                this.publishInOrder(uuid, json, stamp, ticket);
                result.complete(true);
            } catch (Exception e) {
                AtlantisLogger.error("Failed to publish instance of {} for file {}: {}", config.name(), data.identifier(), e.getMessage());
                result.complete(false);
            }
        });

        return result;
    }

    /**
     * Publishes the serialized instance, unless a newer snapshot of it was already published. Raises the stored
     * timestamp of the instance to the timestamp of the snapshot.
     *
     * @param uuid the UUID of the instance
     * @param json the serialized instance
     * @param stamp the timestamp of the snapshot
     * @param ticket the ticket from {@link StorageTasks.Sequencer#ticket()}, taken before the snapshot
     * @return {@code true} if the instance was published, or {@code false} if it was skipped as old
     */
    private boolean publishInOrder(UUID uuid, String json, long stamp, long ticket) {
        var key = uuid.toString();
        var lock = this.sequencer.lockOf(key);
        lock.lock();
        try {
            if (this.sequencer.isStale(key, ticket)) {
                AtlantisLogger.debug("Skipped an old snapshot of {}, a newer one is already published", uuid);
                return false;
            }

            this.timestamps.merge(uuid, stamp, Math::max);
            this.publishJson(json, stamp);
            this.sequencer.record(key, ticket);
            return true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reads nothing, because the instances arrive as messages from other servers.
     *
     * @param config the config to read
     * @param skipNulls ignored
     * @param <T> the configuration type
     * @return a completed future of {@code false}
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> read(Config<T> config, boolean skipNulls) {
        return CompletableFuture.completedFuture(false);
    }

    /**
     * Reads nothing, because the instances arrive as messages from other servers.
     *
     * @param config the config to read
     * @param dir ignored
     * @param names ignored
     * @param <T> the configuration type
     * @return a completed future of {@code false}
     */
    @Override
    public <T extends Configuration> CompletableFuture<Boolean> readAll(Config<T> config, File dir, Set<String> names) {
        return CompletableFuture.completedFuture(false);
    }

    /**
     * Returns {@code false}, because a write after a read would publish this server's defaults with a new timestamp,
     * and the other servers would take them over their own data.
     *
     * @return {@code false}
     */
    @Override
    public boolean writeAfterRead() {
        return false;
    }

    /**
     * Returns {@code false}, because this storage cannot read back an instance that was evicted from memory.
     *
     * @return {@code false}
     */
    @Override
    public boolean canReadBack() {
        return false;
    }

    /**
     * Reads nothing, because the instances arrive as messages from other servers.
     *
     * @param config the config of the data
     * @param uuid the UUID of the instance
     * @param <T> the configuration type
     * @return a completed future of {@code null}
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> readFromUUID(Config<T> config, UUID uuid) {
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Reads nothing, because the instances arrive as messages from other servers.
     *
     * @param config the config of the data
     * @param name the name of the instance
     * @param <T> the configuration type
     * @return a completed future of {@code null}
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> readFromName(Config<T> config, String name) {
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Removes the data instance from memory and sends a {@code DEL} message to the other servers.
     *
     * @param config the config of the data
     * @param data the data instance to delete
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if nothing was removed
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> delete(Config<T> config, T data) {
        return this.delete(config, data, true);
    }

    /**
     * Removes the data instance from memory on {@link Atlantis#THREAD_POOL}. The time of the delete becomes the
     * timestamp of the instance, so that older {@code JSON} messages cannot put it back.
     *
     * @param config the config of the data
     * @param data the data instance to delete
     * @param sendMessage sends a {@code DEL} message to the other servers
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if the server is not alive or the removal failed
     */
    private <T extends Configuration> CompletableFuture<T> delete(Config<T> config, T data, boolean sendMessage) {
        var result = new CompletableFuture<T>();
        if (!this.isServerAlive()) {
            result.complete(null);
            return result;
        }

        if (data == null) {
            result.complete(null);
            return result;
        }

        Atlantis.THREAD_POOL.submit(StorageTasks.guarded(result, null, "delete an instance of " + config.name(), () -> {
            var now = System.currentTimeMillis();
            this.timestamps.merge(data.uuid(), now, Math::max);
            var removed = config.evict(data.uuid());
            if (sendMessage) {
                this.publish(Message.DEL.prepare(this, data.uuid()) + " " + now);
            }

            result.complete(removed);
        }));

        return result;
    }

    /**
     * Deletes the data instance with the given UUID and sends a {@code DEL} message to the other servers.
     *
     * @param config the config of the data
     * @param uuid the UUID of the instance
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if nothing was removed
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> deleteFromUUID(Config<T> config, UUID uuid) {
        return this.deleteFromUUID(config, uuid, true);
    }

    /**
     * Deletes the data instance with the given UUID with {@link #delete(Config, Configuration, boolean)}. If the
     * instance is not in memory, it still records the time of the delete and sends the {@code DEL} message, so that
     * the other servers remove their copies, and the future completes with {@code null}.
     *
     * @param config the config of the data
     * @param uuid the UUID of the instance
     * @param sendMessage sends a {@code DEL} message to the other servers
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if the server is not alive or nothing was removed
     */
    private <T extends Configuration> CompletableFuture<T> deleteFromUUID(Config<T> config, UUID uuid, boolean sendMessage) {
        var result = new CompletableFuture<T>();
        if (!this.isServerAlive()) {
            result.complete(null);
            return result;
        }

        var data = config.uuidDataMap().get(uuid);
        if (data != null) {
            return this.delete(config, data, sendMessage);
        }

        Atlantis.THREAD_POOL.submit(StorageTasks.guarded(result, null, "delete an instance of " + config.name(), () -> {
            var now = System.currentTimeMillis();
            this.timestamps.merge(uuid, now, Math::max);

            if (sendMessage) {
                this.publish(Message.DEL.prepare(this, uuid) + " " + now);
            }

            result.complete(null);
        }));

        return result;
    }

    /**
     * Deletes the named data instance with the given name with {@link #delete(Config, Configuration)}.
     *
     * @param config the config of the data
     * @param name the name of the instance
     * @param <T> the configuration type
     * @return a future of the removed instance, or of {@code null} if nothing was removed
     */
    @Override
    public <T extends Configuration> CompletableFuture<T> deleteFromName(Config<T> config, String name) {
        var data = config.get(name);
        if (data == null) {
            return CompletableFuture.completedFuture(null);
        }
        return this.delete(config, data);
    }

    /**
     * Publishes a {@code JSON} message with the UUID of this storage and the timestamp of the snapshot.
     *
     * @param json the serialized instance
     * @param stamp the timestamp of the snapshot
     */
    private void publishJson(String json, long stamp) {
        this.publish(Message.JSON.prepare(this) + " " + stamp + " " + json);
    }

    /**
     * Sends the message on the channel of this storage and blocks until Redis replies.
     * Use it only after the storage initializes.
     */
    public void publish(String message) {
        this.pub.sync().publish(this.channel, message);
    }

    /**
     * Sends the message on the channel of this storage and does not wait for Redis to reply. Use it only after the
     * storage initializes.
     *
     * @param message the message to send
     */
    public void publishAsync(String message) {
        this.pub.async().publish(this.channel, message);
    }

    /**
     * Processes a message from the channel and logs its type. While a server runs, the message is processed on the
     * server thread, in the order that the messages arrive, so that the changes to the config cannot conflict with
     * the game. A message that fails to process is logged.
     *
     * @param message the received message
     */
    private void receive(String message) {
        Runnable task = () -> {
            try {
                Message.process(this, message).ifPresent(msg -> AtlantisLogger.debug("Received Redis message of type {} on channel {}", msg.toString(), this.channel));
            } catch (Exception e) {
                AtlantisLogger.error("Failed to process a Redis message on channel {}: {}", this.channel, e.toString());
            }
        };
        var server = ServerUtils.server();
        if (server != null && server.isRunning()) {
            server.execute(task);
        } else {
            task.run();
        }
    }

    /**
     * Puts the received instance in memory if its timestamp is not older than the stored one. Data goes in the
     * config, and a configuration replaces the current one.
     *
     * @param timestamp the time of the change, in milliseconds
     * @param json the serialized instance
     * @param <T> the configuration type
     */
    @SuppressWarnings("unchecked")
    private <T extends Configuration> void put(long timestamp, String json) {
        var config = (Config<T>) this.config;
        var instance = config.gson().fromJson(json, config.classes().getConfigurationClass());
        if (instance != null && this.timestamps.getOrDefault(instance.uuid(), -1L) <= timestamp) {
            this.timestamps.put(instance.uuid(), timestamp);

            if (instance instanceof Data) {
                config.put(instance);
            } else {
                config.container().set(config, instance);
            }
        }
    }

    /**
     * Removes the instance from memory, without a message to the other servers.
     *
     * @param data the instance to remove
     * @param <T> the configuration type
     */
    @SuppressWarnings("unchecked")
    private <T extends Configuration> void evict(Configuration data) {
        ((Config<T>) this.config).evict((T) data);
    }

    /**
     * Thrown when a Redis URL is not in the format {@code redis[s]://[[user:]password@]host:port[/database]}.
     */
    public static class InvalidRedisUrlException extends RuntimeException {

        private final String uri;

        /**
         * Creates the exception for the given URL.
         *
         * @param uri the invalid URL
         */
        public InvalidRedisUrlException(String uri) {
            super(uri);
            this.uri = uri;
        }

        /**
         * @return the invalid URL
         */
        public String getURI() {
            return this.uri;
        }

        /**
         * Gets a message that shows the expected format, instead of the URL.
         *
         * @return the message
         */
        @Override
        public String getMessage() {
            return "URI must be in the format \"redis[s]://[[user:]password@]host:port[/database]\".";
        }
    }

    /**
     * Parses a Redis URL.
     * <ul>
     *     <li>The scheme {@code rediss} connects with SSL. With {@code redis}, the SSL setting of Atlantis decides.</li>
     *     <li>The credentials end at the last {@code @}, so a password can contain {@code @}. The first {@code :}
     *     separates the username from the password.</li>
     *     <li>An IPv6 host is in brackets, for example {@code [::1]}.</li>
     *     <li>An optional database index follows the port, for example {@code /2}.</li>
     * </ul>
     *
     * @param url the URL
     * @return the address, the credentials and the options of the connection
     * @throws InvalidRedisUrlException if the URL is not in the expected format
     */
    public static RedisURI parseUri(String url) throws InvalidRedisUrlException {
        boolean ssl;
        String rest;
        if (url.startsWith("rediss://")) {
            ssl = true;
            rest = url.substring("rediss://".length());
        } else if (url.startsWith("redis://")) {
            ssl = Settings.get().isRedisSSL();
            rest = url.substring("redis://".length());
        } else {
            throw new InvalidRedisUrlException(url);
        }

        var at = rest.lastIndexOf('@');
        var slash = rest.indexOf('/', at + 1);
        var path = "";
        if (slash >= 0) {
            path = rest.substring(slash + 1);
            rest = rest.substring(0, slash);
        }

        var credentials = at >= 0 ? rest.substring(0, at) : "";
        var address = rest.substring(at + 1);

        String host;
        String portText;
        if (address.startsWith("[")) {
            var end = address.indexOf(']');
            if (end < 0 || !address.startsWith(":", end + 1)) {
                throw new InvalidRedisUrlException(url);
            }

            host = address.substring(1, end);
            portText = address.substring(end + 2);
        } else {
            var colon = address.indexOf(':');
            if (colon <= 0 || address.indexOf(':', colon + 1) >= 0) {
                throw new InvalidRedisUrlException(url);
            }

            host = address.substring(0, colon);
            portText = address.substring(colon + 1);
        }

        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            throw new InvalidRedisUrlException(url);
        }

        if (host.isEmpty() || port < 1 || port > 65535) {
            throw new InvalidRedisUrlException(url);
        }

        var username = "";
        var password = credentials;
        var separator = credentials.indexOf(':');
        if (separator >= 0) {
            username = credentials.substring(0, separator);
            password = credentials.substring(separator + 1);
        }

        var builder = Redis.uriBuilder(host, port, username, password.toCharArray(), ssl);
        if (!path.isEmpty()) {
            try {
                var database = Integer.parseInt(path);
                if (database < 0) {
                    throw new InvalidRedisUrlException(url);
                }

                builder.withDatabase(database);
            } catch (NumberFormatException e) {
                throw new InvalidRedisUrlException(url);
            }
        }

        return builder.build();
    }

    /**
     * Lists the message types that the servers send on a channel. Each message starts with the protocol version, the
     * type and the UUID of the sender. Some types also hold a target UUID. A {@code JSON} message holds a timestamp
     * and the serialized instance instead.
     */
    private enum Message {

        SYNC((redis, uuid, ack, msg) -> {
            if (ack.equals(redis.uuid)) {
                redis.write(redis.config, false);
            }
        }),
        DEL((redis, uuid, ack, msg) -> {
            if (!uuid.equals(redis.uuid)) {
                var args = msg.split(" ");
                var timestamp = args.length > 3 ? Long.parseLong(args[3]) : System.currentTimeMillis();
                redis.timestamps.merge(ack, timestamp, Math::max);
                var data = redis.config.uuidDataMap().get(ack);
                if (data != null) {
                    redis.evict(data);
                }
            }
        }),
        ACK((redis, uuid, ack, msg) -> {
            if (ack.equals(redis.uuid)) {
                redis.connections.add(uuid);

                if (redis.ack.compareAndSet(false, true)) {
                    Atlantis.THREAD_POOL.schedule(() -> {
                        try {
                            redis.connections.stream().min(UUID::compareTo).ifPresent(source -> redis.publishAsync(Message.SYNC.prepare(redis, source)));
                        } finally {
                            redis.ack.set(false);
                        }
                    }, Settings.get().getRedisAckMilliseconds(), TimeUnit.MILLISECONDS);
                }
            }
        }),
        HI((redis, uuid, ack, msg) -> {
            if (!uuid.equals(redis.uuid)) {
                redis.connections.add(uuid);
                redis.publishAsync(Message.ACK.prepare(redis, uuid));
            }
        }),
        BYE((redis, uuid, ack, msg) -> {
            if (!uuid.equals(redis.uuid)) {
                redis.connections.remove(uuid);
            }
        }),
        JSON((redis, uuid, ack, msg) -> {})
        ;

        private static final String PROTOCOL = "2";
        private static final Map<String, Message> MESSAGES = new ConcurrentHashMap<>();

        static {
            for (var message : Message.values()) {
                Message.MESSAGES.put(message.name().toLowerCase(Locale.ROOT), message);
            }
        }

        private final QuadConsumer<Redis, UUID, UUID, String> consumer;

        /**
         * Creates the message type.
         *
         * @param consumer handles the message with the storage, the sender UUID, the target UUID and the raw message
         */
        Message(QuadConsumer<Redis, UUID, UUID, String> consumer) {
            this.consumer = consumer;
        }

        /**
         * Parses the message and handles it. A {@code JSON} message from another server puts its instance in memory.
         * A message from a different protocol version is ignored, and the first one is logged.
         *
         * @param redis the storage that received the message
         * @param string the raw message
         * @return the type of the message, or an empty optional if the message is not valid
         */
        private static Optional<Message> process(Redis redis, String string) {
            if (!string.startsWith(PROTOCOL + " ")) {
                if (!string.isEmpty() && redis.warnedAboutProtocol.compareAndSet(false, true)) {
                    AtlantisLogger.warn("Ignoring Redis messages from a different Atlantis version on channel {}", redis.channel);
                }
                return Optional.empty();
            }

            string = string.substring(PROTOCOL.length() + 1);
            if (string.startsWith(Message.JSON.name() + " ")) {
                var parts = string.split(" ", 4);
                if (parts.length < 4) {
                    return Optional.empty();
                }

                if (!UUID.fromString(parts[1]).equals(redis.uuid)) {
                    redis.put(Long.parseLong(parts[2]), parts[3]);
                }

                return Optional.of(Message.JSON);
            }

            var args = string.split(" ");
            if (args.length < 2) {
                return Optional.empty();
            }

            var message = Message.MESSAGES.getOrDefault(args[0].toLowerCase(Locale.ROOT), null);
            if (message == null) {
                return Optional.empty();
            }

            try {
                message.consumer.accept(redis, UUID.fromString(args[1]), args.length > 2 ? UUID.fromString(args[2]) : UUIDUtils.ZEROED_UUID, string);
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }

            return Optional.of(message);
        }

        /**
         * Creates a message of this type from the storage.
         *
         * @param redis the storage that sends the message
         * @return the protocol version, the type and the UUID of the storage, separated by spaces
         */
        private String prepare(Redis redis) {
            return PROTOCOL + " " + this.name() + " " + redis.uuid;
        }

        /**
         * Creates a message of this type from the storage to a target.
         *
         * @param redis the storage that sends the message
         * @param ack the target UUID
         * @return the protocol version, the type, the UUID of the storage and the target UUID, separated by spaces
         */
        private String prepare(Redis redis, UUID ack) {
            return this.prepare(redis) + " " + ack.toString();
        }

        /**
         * @return the name of the message type
         */
        @Override
        public String toString() {
            return this.name();
        }
    }
}
