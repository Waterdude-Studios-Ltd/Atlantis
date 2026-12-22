package de.waterdu.atlantis.mod.proxy.delegate;

import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.ConfigFixtures.SampleData;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.Flatfile;
import de.waterdu.atlantis.file.storage.Storage;
import de.waterdu.atlantis.file.storage.Volatile;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.InteractionResult;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static de.waterdu.atlantis.file.StorageTestConfigs.await;
import static de.waterdu.atlantis.file.StorageTestConfigs.modDir;
import static de.waterdu.atlantis.file.StorageTestConfigs.read;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests the stop of the server in {@link ModLoaderDelegate} and {@link ServerSession}: the logout of the players that
 * are online, the single run of the stopping hook, and the wait of the JVM shutdown hook.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class ServerStopTest {

    /**
     * Checks that a player who is online when the server stops is logged out once, and that the changes of its logout
     * callback are on disk when the stopping hook returns.
     *
     * @param loader the test mod loader
     */
    @Test
    void playersOnlineAtTheStopAreLoggedOutAndTheirChangesSaved(TestModLoader loader) {
        var config = StorageTestConfigs.register(LogoutChangingData.class, "logout_changes", new Flatfile());
        var uuid = UUID.randomUUID();
        config.put(new LogoutChangingData(uuid));
        var player = player(uuid);
        var logouts = countLogouts(loader);
        ServerSession.login(player);
        stopping(loader, player);

        loader.onServerStopping();
        loader.onPlayerLogout(player);

        assertThat(logouts.get()).isEqualTo(1);
        assertThat(read(modDir().resolve("logout_changes").resolve(uuid + ".json"))).contains("\"value\": 42");
    }

    /**
     * Checks that the stopping hook runs once, although the loader calls it from two hooks, and runs again after the
     * next start.
     *
     * @param loader the test mod loader
     */
    @Test
    void theStoppingHookRunsOncePerStop(TestModLoader loader) {
        var stops = new AtomicInteger();
        loader.event(UEvent.SERVER_STOPPING).listen(payload -> {
            stops.incrementAndGet();
            return InteractionResult.PASS;
        });

        stopping(loader);

        loader.onServerStopping();
        loader.onServerStopping();
        ServerSession.markStarting();
        loader.onServerStopping();

        assertThat(stops.get()).isEqualTo(2);
    }

    /**
     * Checks that a logout of a player who is not logged in does nothing.
     *
     * @param loader the test mod loader
     */
    @Test
    void aLogoutWithoutALoginDoesNothing(TestModLoader loader) {
        var logouts = countLogouts(loader);

        loader.onPlayerLogout(player(UUID.randomUUID()));

        assertThat(logouts.get()).isZero();
    }

    /**
     * Checks that the JVM shutdown hook waits until the server that runs has stopped.
     *
     * @throws InterruptedException if the wait for the hook is interrupted
     */
    @Test
    void theShutdownHookWaitsForTheServerToStop() throws InterruptedException {
        ServerSession.markStarting();
        var hook = new Thread(ServerSession::onJvmShutdown);
        hook.start();

        hook.join(TimeUnit.MILLISECONDS.toMillis(300));
        assertThat(hook.isAlive()).isTrue();

        ServerSession.markStopped();
        hook.join(TimeUnit.SECONDS.toMillis(60));
        assertThat(hook.isAlive()).isFalse();
    }

    /**
     * Checks that a change of a {@link UEvent#LOG_OUT} listener is in the write of the logout, not in a later save,
     * that the data is in memory while the listener runs although the config evicts at a logout, and that a listener
     * that fails does not stop the write.
     *
     * @param loader the test mod loader
     */
    @Test
    void aChangeInALogoutListenerIsWrittenAtTheLogout(TestModLoader loader) {
        var eviction = Settings.get().getPlayerDataEvictionAlgorithm();
        Settings.get().setPlayerDataEvictionAlgorithm(Settings.EvictionMode.ALWAYS);
        try {
            var config = StorageTestConfigs.register(SamplePlayerData.class, "logout_listener", new Flatfile());
            var uuid = UUID.randomUUID();
            config.put(new SamplePlayerData(uuid));
            var player = player(uuid);
            var loaded = new AtomicBoolean();
            loader.event(UEvent.LOG_OUT).listen(payload -> {
                await(config.awaitWrites());
                var data = config.get(payload.player());
                loaded.set(data != null);
                if (data != null) {
                    data.value = 7;
                    config.write(data);
                }

                throw new AssertionError("a listener that fails");
            });
            ServerSession.login(player);

            assertThatThrownBy(() -> loader.onPlayerLogout(player)).isInstanceOf(AssertionError.class);
            await(config.awaitWrites());

            assertThat(loaded).isTrue();
            assertThat(config.queuedSaves()).isEmpty();
            assertThat(read(modDir().resolve("logout_listener").resolve(uuid + ".json"))).contains("\"value\": 7");
        } finally {
            Settings.get().setPlayerDataEvictionAlgorithm(eviction);
        }
    }

    /**
     * Checks the order of a logout: the logout callback of the data, then the {@link UEvent#LOG_OUT} listeners, which
     * see its changes, then the write.
     *
     * @param loader the test mod loader
     */
    @Test
    void aLogoutRunsTheCallbackThenTheListenersThenTheWrite(TestModLoader loader) {
        var order = new CopyOnWriteArrayList<String>();
        var config = StorageTestConfigs.register(LogoutChangingData.class, "logout_order", new Volatile() {

            /**
             * Records the write with the value of the data.
             *
             * @param config the config of the data
             * @param data the data instance to write
             * @param <T> the configuration type
             * @return a future of {@code true}
             */
            @Override
            public <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) {
                order.add("write " + StorageTestConfigs.value(data));
                return CompletableFuture.completedFuture(true);
            }
        });
        var uuid = UUID.randomUUID();
        config.put(new LogoutChangingData(uuid));
        var player = player(uuid);
        loader.event(UEvent.LOG_OUT).listen(payload -> {
            var data = config.get(payload.player());
            order.add("listener " + data.value);
            data.value++;
            return InteractionResult.PASS;
        });
        ServerSession.login(player);

        loader.onPlayerLogout(player);

        assertThat(order).containsExactly("listener 42", "write 43");
    }

    /**
     * Checks that both waits of a stop share one time limit, and that a write that does not end is logged once.
     *
     * @param loader the test mod loader
     */
    @Test
    void bothWaitsOfAStopShareOneLimit(TestModLoader loader) {
        var timeout = Settings.get().getShutdownSaveTimeout();
        Settings.get().setShutdownSaveTimeout(4);
        var config = StorageTestConfigs.register(SamplePlayerData.class, "stuck", new Volatile() {

            /**
             * Starts a write that never ends.
             *
             * @param config the config of the data
             * @param data the data instance to write
             * @param <T> the configuration type
             * @return a future that never completes
             */
            @Override
            public <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) {
                return new CompletableFuture<>();
            }
        });
        config.write(new SamplePlayerData(UUID.randomUUID()));
        stopping(loader);
        var start = System.nanoTime();

        try (var log = LogCapture.atlantis()) {
            loader.onServerStopping();
            loader.onServerStopped();

            assertThat(log.events(Level.ERROR)).filteredOn(event -> event.getMessage().getFormattedMessage().startsWith("Stopped waiting")).hasSize(1);
        } finally {
            Settings.get().setShutdownSaveTimeout(timeout);
        }

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(3900), Duration.ofMillis(7900));
    }

    /**
     * Checks that a storage that throws at a stop does not stop the save of another config or the rest of the stop.
     *
     * @param loader the test mod loader
     */
    @Test
    void aStorageThatThrowsDoesNotEndTheStop(TestModLoader loader) {
        for (var mod : List.of("throwing_first", "throwing_second")) {
            StorageTestConfigs.registerFor(mod, SampleData.class, "data", new Volatile() {

                /**
                 * Fails, as a thread pool that refuses a task.
                 */
                @Override
                public void startDelayedWrites() {
                    throw new IllegalStateException("refused");
                }
            });
        }

        var config = StorageTestConfigs.register(SamplePlayerData.class, "still_saved", new Flatfile());
        var data = new SamplePlayerData(UUID.randomUUID());
        config.write(data);
        stopping(loader);

        loader.onServerStopping();
        loader.onServerStopped();

        assertThat(modDir().resolve("still_saved/" + data.uuid() + ".json")).exists();
        assertThat(Storage.SHUTTING_DOWN).isFalse();
    }

    /**
     * Counts the {@link UEvent#LOG_OUT} events.
     *
     * @param loader the test mod loader
     * @return the counter
     */
    private static AtomicInteger countLogouts(TestModLoader loader) {
        var logouts = new AtomicInteger();
        loader.event(UEvent.LOG_OUT).listen(payload -> {
            logouts.incrementAndGet();
            return InteractionResult.PASS;
        });
        return logouts;
    }

    /**
     * Creates a mock player with the UUID.
     *
     * @param uuid the UUID of the player
     * @return the player
     */
    private static ServerPlayer player(UUID uuid) {
        var player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(uuid);
        return player;
    }

    /**
     * Gives the loader a server that ran before, no longer runs, and has the players in its player list.
     *
     * @param loader the test mod loader
     * @param players the players that are online
     */
    private static void stopping(TestModLoader loader, ServerPlayer... players) {
        var server = mock(MinecraftServer.class);
        var playerList = mock(PlayerList.class);
        when(playerList.getPlayers()).thenReturn(List.of(players));
        when(server.isRunning()).thenReturn(false);
        when(server.getPlayerList()).thenReturn(playerList);
        loader.server(server);
        Storage.SERVER_STARTED.set(true);
    }

    /**
     * Player data whose logout callback changes its value.
     */
    public static class LogoutChangingData extends SamplePlayerData {

        /**
         * Creates the data with a random UUID.
         */
        public LogoutChangingData() {}

        /**
         * Creates the data for the player.
         *
         * @param uuid the UUID of the player
         */
        public LogoutChangingData(UUID uuid) {
            super(uuid);
        }

        /**
         * Sets the value to {@code 42}.
         *
         * @param player the player that logs out
         */
        @Override
        public void onLogout(ServerPlayer player) {
            this.value = 42;
        }
    }
}
