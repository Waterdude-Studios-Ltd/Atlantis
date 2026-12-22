package de.waterdu.atlantis.file.storage;

import de.waterdu.atlantis.file.AtlantisConfigFinder;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.StorageTestConfigs;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests that the login callback of player data runs on the server thread, after the data is in memory.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class PlayerJoinThreadTest {

    private final List<Runnable> serverTasks = new ArrayList<>();

    /**
     * Resets the login count.
     */
    @BeforeEach
    void reset() {
        CountingData.LOGINS.set(0);
    }

    /**
     * Checks that a join that a thread other than the server thread completes runs the login callback in a task of the
     * server, with the data in memory.
     *
     * @param loader the test mod loader
     */
    @Test
    void loginRunsAsAServerTaskOffTheServerThread(TestModLoader loader) {
        loader.server(this.server(false));
        var config = StorageTestConfigs.register(CountingData.class, "join_thread", new Volatile());
        var uuid = UUID.randomUUID();
        config.put(new CountingData(uuid));

        config.storage().onPlayerJoin(config, player(uuid, false));

        assertThat(CountingData.LOGINS).hasValue(0);
        assertThat(this.serverTasks).hasSize(1);

        this.serverTasks.getFirst().run();

        assertThat(CountingData.LOGINS).hasValue(1);
    }

    /**
     * Checks that a join on the server thread runs the login callback at once.
     *
     * @param loader the test mod loader
     */
    @Test
    void loginRunsAtOnceOnTheServerThread(TestModLoader loader) {
        loader.server(this.server(true));
        var config = StorageTestConfigs.register(CountingData.class, "join_inline", new Volatile());
        var uuid = UUID.randomUUID();
        config.put(new CountingData(uuid));

        config.storage().onPlayerJoin(config, player(uuid, false));

        assertThat(CountingData.LOGINS).hasValue(1);
        assertThat(this.serverTasks).isEmpty();
    }

    /**
     * Checks that the login callback does not run for a player who left before the data loaded.
     *
     * @param loader the test mod loader
     */
    @Test
    void noLoginForAPlayerWhoLeft(TestModLoader loader) {
        loader.server(this.server(false));
        var config = StorageTestConfigs.register(CountingData.class, "join_left", new Volatile());
        var uuid = UUID.randomUUID();
        config.put(new CountingData(uuid));

        config.storage().onPlayerJoin(config, player(uuid, true));
        this.serverTasks.forEach(Runnable::run);

        assertThat(CountingData.LOGINS).hasValue(0);
    }

    /**
     * Checks that a player without data gets new data when the read gives nothing, and none when the read fails, so
     * that no default data replaces the stored data.
     *
     * @param loader the test mod loader
     */
    @Test
    void aFailedReadMakesNoNewData(TestModLoader loader) {
        loader.server(this.server(true));
        var working = StorageTestConfigs.register(CountingData.class, "join_new", new Volatile());
        var unavailable = StorageTestConfigs.register(CountingData.class, "join_unavailable", new Unavailable("the test says so"));
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();

        working.storage().onPlayerJoin(working, player(first, false));

        assertThat(CountingData.LOGINS).as("new data for a read that gives nothing").hasValue(1);

        unavailable.storage().onPlayerJoin(unavailable, player(second, false));

        assertThat(CountingData.LOGINS).as("no new data for a failed read").hasValue(1);
        assertThat(unavailable.storage().write(unavailable)).isCompletedWithValue(false);
    }

    /**
     * Checks that a storage that has its own join runs it also for a player who is online when an addon is set up again,
     * if the login is replayed.
     *
     * @param loader the test mod loader
     */
    @Test
    void aStorageWithItsOwnJoinRunsItAtASetUp(TestModLoader loader) {
        var player = player(UUID.randomUUID(), false);
        var players = mock(PlayerList.class);
        when(players.getPlayers()).thenReturn(List.of(player));
        var server = this.server(true);
        when(server.getPlayerList()).thenReturn(players);
        loader.server(server);
        var joins = new AtomicInteger();
        StorageTestConfigs.registerFor("own_join", CountingData.class, "own", new Volatile() {

            /**
             * Counts the join.
             *
             * @param config the config of the player data
             * @param player the player that joins
             * @param <T> the configuration type
             */
            @Override
            public <T extends Configuration> void onPlayerJoin(Config<T> config, ServerPlayer player) {
                joins.incrementAndGet();
            }
        });

        AtlantisConfigFinder.joinOnlinePlayers("own_join", true);

        assertThat(joins).hasValue(1);
    }

    /**
     * Creates a server whose {@code execute} keeps the tasks for the test.
     *
     * @param sameThread what {@code isSameThread()} returns
     * @return the server
     */
    private MinecraftServer server(boolean sameThread) {
        var server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(sameThread);
        doAnswer(invocation -> this.serverTasks.add(invocation.getArgument(0))).when(server).execute(any());
        return server;
    }

    /**
     * Creates a player with the UUID.
     *
     * @param uuid the UUID
     * @param disconnected what {@code hasDisconnected()} returns
     * @return the player
     */
    private static ServerPlayer player(UUID uuid, boolean disconnected) {
        var player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(uuid);
        when(player.hasDisconnected()).thenReturn(disconnected);
        return player;
    }

    /**
     * Player data that counts its logins.
     */
    public static class CountingData extends SamplePlayerData {

        static final AtomicInteger LOGINS = new AtomicInteger();

        /**
         * Creates data for Gson.
         */
        public CountingData() {}

        /**
         * Creates data for the player.
         *
         * @param uuid the UUID of the player
         */
        public CountingData(UUID uuid) {
            super(uuid);
        }

        /**
         * Creates new data for a player who has none.
         *
         * @param player the player
         */
        public CountingData(ServerPlayer player) {
            this(player.getUUID());
        }

        @Override
        public void onLogin(ServerPlayer player) {
            LOGINS.incrementAndGet();
        }
    }
}
