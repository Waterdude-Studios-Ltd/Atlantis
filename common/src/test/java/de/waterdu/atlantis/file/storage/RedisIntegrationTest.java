package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.RedisLateJoiner;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.RedisRecord;
import de.waterdu.atlantis.file.storage.DatabaseFixtures.RedisReplica;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.MockServers;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.util.config.RedisSettings;
import io.lettuce.core.RedisClient;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static de.waterdu.atlantis.file.StorageTestConfigs.awaitUntil;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Redis storage against a real Redis server. Two configs on the same channel represent two servers. Needs Docker.
 * Without Docker, the test is skipped.
 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class RedisIntegrationTest {

    private static final AtomicInteger CHANNELS = new AtomicInteger();

    @Container
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    private final List<Config<?>> configs = new ArrayList<>();
    private boolean previousSsl;

    /**
     * Turns off SSL, because the test container serves plain connections only.
     */
    @BeforeEach
    void disableSsl() {
        this.previousSsl = Settings.get().isRedisSSL();
        Settings.get().setRedisSSL(false);
    }

    /**
     * Destructs the storage of every config that the test registered, which disconnects it from Redis. Then it
     * restores the SSL setting.
     */
    @AfterEach
    void disconnect() {
        this.configs.forEach(config -> config.storage().destruct(config));
        Settings.get().setRedisSSL(this.previousSsl);
    }

    /**
     * Checks that a record written by one server reaches the other server with its values.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void writesReachOtherServers() throws Exception {
        var channel = channel();
        var first = this.register(RedisRecord.class, channel);
        var second = this.register(RedisReplica.class, channel);
        var record = new RedisRecord();
        record.value = 7;
        first.put(record);

        assertThat(await(first.storage().writeSpecific(first, record))).isTrue();

        awaitUntil("the second server receives the record", () -> second.uuidDataMap().containsKey(record.uuid()));
        assertThat(((RedisRecord) second.uuidDataMap().get(record.uuid())).value).isEqualTo(7);
    }

    /**
     * Checks that a record deleted by one server is also removed from the other server.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void deletesReachOtherServers() throws Exception {
        var channel = channel();
        var first = this.register(RedisRecord.class, channel);
        var second = this.register(RedisReplica.class, channel);
        var record = new RedisRecord();
        first.put(record);
        await(first.storage().writeSpecific(first, record));
        awaitUntil("the second server receives the record", () -> second.uuidDataMap().containsKey(record.uuid()));

        assertThat(await(first.storage().delete(first, record))).isSameAs(record);

        awaitUntil("the second server deletes the record", () -> second.uuidDataMap().isEmpty());
    }

    /**
     * Checks that a delete of a record that this server does not hold in memory completes with {@code null}, and still
     * removes the record from the other servers.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void deletingARecordThatIsNotInMemoryStillReachesOtherServers() throws Exception {
        var channel = channel();
        var first = this.register(RedisRecord.class, channel);
        var second = this.register(RedisReplica.class, channel);
        var record = new RedisRecord();
        first.put(record);
        await(first.storage().writeSpecific(first, record));
        awaitUntil("the second server receives the record", () -> second.uuidDataMap().containsKey(record.uuid()));
        first.evict(record.uuid());

        assertThat(await(first.remove(record.uuid()))).isNull();

        awaitUntil("the second server deletes the record", () -> second.uuidDataMap().isEmpty());
    }

    /**
     * Checks that a delete removes the instance completely on the other server, and that an older {@code JSON}
     * message, for example from the sync dump of a slower server, does not put it back.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void anOlderWriteDoesNotUndoADelete() throws Exception {
        var channel = channel();
        var first = this.register(RedisRecord.class, channel);
        var second = this.register(RedisReplica.class, channel);
        var record = new RedisRecord();
        first.put(record);
        await(first.storage().writeSpecific(first, record));
        awaitUntil("the second server receives the record", () -> second.uuidDataMap().containsKey(record.uuid()));
        var json = second.gson().toJson(second.uuidDataMap().get(record.uuid()));

        await(first.storage().delete(first, record));
        awaitUntil("the second server deletes the record", () -> second.uuidDataMap().isEmpty());
        ((Redis) first.storage()).publish("2 JSON " + UUID.randomUUID() + " 1 " + json);
        Thread.sleep(500);

        assertThat(second.uuidDataMap()).isEmpty();
        assertThat(second.all()).isEmpty();
    }

    /**
     * Checks that a message is processed on the server thread while a server runs, and that a message that fails to
     * process does not stop the next ones.
     *
     * @param loader the test mod loader
     * @throws Exception if a storage operation fails
     */
    @Test
    void messagesAreProcessedOnTheServerThread(TestModLoader loader) throws Exception {
        var server = MockServers.executingInline();
        when(server.isRunning()).thenReturn(true);
        loader.server(server);
        var channel = channel();
        var first = this.register(RedisRecord.class, channel);
        var second = this.register(RedisReplica.class, channel);
        var record = new RedisRecord();
        ((Redis) first.storage()).publish("2 JSON " + UUID.randomUUID() + " not-a-number {}");

        first.put(record);
        await(first.storage().writeSpecific(first, record));

        awaitUntil("the second server receives the record", () -> second.uuidDataMap().containsKey(record.uuid()));
        verify(server, atLeastOnce()).execute(any());
    }

    /**
     * Checks that a server that joins gets one dump of the records, from one server, even when several servers know
     * the records.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void aJoiningServerGetsOneDump() throws Exception {
        var channel = channel();
        var first = this.register(RedisRecord.class, channel);
        var second = this.register(RedisReplica.class, channel);
        var record = new RedisRecord();
        first.put(record);
        await(first.storage().writeSpecific(first, record));
        awaitUntil("the second server receives the record", () -> second.uuidDataMap().containsKey(record.uuid()));
        Thread.sleep(Settings.get().getRedisAckMilliseconds() + 1000);
        var dumps = new AtomicInteger();
        var client = RedisClient.create("redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379) + "/");
        try (var counter = client.connectPubSub()) {
            counter.addListener(new RedisPubSubAdapter<>() {
                @Override
                public void message(String received, String message) {
                    if (message.startsWith("2 JSON ") && message.contains(record.uuid().toString())) {
                        dumps.incrementAndGet();
                    }
                }
            });

            counter.sync().subscribe(StorageTestConfigs.MOD + ":" + channel);

            var joining = this.register(RedisLateJoiner.class, channel);
            awaitUntil("the joining server receives the record", () -> joining.uuidDataMap().containsKey(record.uuid()));
            Thread.sleep(1500);
        } finally {
            client.shutdown();
        }

        assertThat(dumps.get()).isEqualTo(1);
    }

    /**
     * Checks that a server that disconnects tells the other servers, so that they forget it.
     */
    @Test
    void aDisconnectingServerIsForgotten() {
        var channel = channel();
        var first = this.register(RedisRecord.class, channel);
        var second = this.register(RedisReplica.class, channel);
        var firstStorage = (Redis) first.storage();
        var secondStorage = (Redis) second.storage();
        awaitUntil("the first server knows the second server", () -> firstStorage.connections().contains(secondStorage.uuid()));

        secondStorage.destruct(second);
        this.configs.remove(second);

        awaitUntil("the first server forgets the second server", () -> !firstStorage.connections().contains(secondStorage.uuid()));
    }

    /**
     * Checks that deleting an instance that is not in memory on this server still deletes it on the other server.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void deletingAnInstanceThatIsNotInMemoryReachesOtherServers() throws Exception {
        var channel = channel();
        var first = this.register(RedisRecord.class, channel);
        var second = this.register(RedisReplica.class, channel);
        var record = new RedisReplica();
        second.putUnsafe(record, true);
        var notInMemory = new RedisRecord();
        notInMemory.setUUID(record.uuid());

        await(first.storage().delete(first, notInMemory));

        awaitUntil("the second server deletes the record", () -> second.uuidDataMap().isEmpty());
    }

    /**
     * Checks that a server that joins the channel later receives the records of the first server.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void joiningServerIsSynced() throws Exception {
        var channel = channel();
        var first = this.register(RedisRecord.class, channel);
        var record = new RedisRecord();
        record.value = 3;
        first.put(record);

        var second = this.register(RedisReplica.class, channel);

        awaitUntil("the joining server is synced", () -> second.uuidDataMap().containsKey(record.uuid()));
    }

    /**
     * Checks that storage from URL settings and from explicit settings registers configs and can publish.
     *
     * @throws Exception if a storage operation fails
     */
    @Test
    void settingsConnect() throws Exception {
        var url = new RedisSettings.URL("redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379) + "/").storage("mod");
        var explicit = new RedisSettings.Explicit(REDIS.getHost(), REDIS.getMappedPort(6379), "", "").storage("mod");
        var urlConfig = this.register(RedisRecord.class, channel(), url);
        var explicitConfig = this.register(RedisReplica.class, channel(), explicit);

        url.publish("ping");
        explicit.publishAsync("ping");

        assertThat(urlConfig).isNotNull();
        assertThat(explicitConfig).isNotNull();
    }

    /**
     * @return a new channel name that no other test uses
     */
    private static String channel() {
        return "channel_" + CHANNELS.incrementAndGet();
    }

    /**
     * Registers a config with new Redis storage that connects to the Redis container.
     *
     * @param clazz the data class
     * @param channel the path of the config, used in the name of its Redis channel
     * @param <T> the type of the data
     * @return the registered config
     */
    private <T extends RedisRecord> Config<T> register(Class<T> clazz, String channel) {
        return this.register(clazz, channel, new Redis("redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379) + "/"));
    }

    /**
     * Registers a config with the given Redis storage, and tracks it so that it disconnects after the test. Fails the
     * test if the config does not register.
     *
     * @param clazz the data class
     * @param channel the path of the config, used in the name of its Redis channel
     * @param redis the Redis storage to use
     * @param <T> the type of the data
     * @return the registered config
     */
    private <T extends RedisRecord> Config<T> register(Class<T> clazz, String channel, Redis redis) {
        var config = StorageTestConfigs.register(clazz, channel, redis);
        assertThat(config).as("config registered").isNotNull();
        this.configs.add(config);

        return config;
    }
}
