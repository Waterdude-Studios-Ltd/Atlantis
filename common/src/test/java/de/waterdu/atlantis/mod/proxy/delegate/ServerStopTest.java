package de.waterdu.atlantis.mod.proxy.delegate;

import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.storage.Flatfile;
import de.waterdu.atlantis.file.storage.Storage;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.InteractionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static de.waterdu.atlantis.file.StorageTestConfigs.modDir;
import static de.waterdu.atlantis.file.StorageTestConfigs.read;
import static org.assertj.core.api.Assertions.assertThat;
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
        hook.join(TimeUnit.SECONDS.toMillis(5));
        assertThat(hook.isAlive()).isFalse();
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
