package de.waterdu.atlantis.level.runtime;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.runtime.spec.RuntimeLevelSpec;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.MockServers;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests what {@link LevelEvacuator} does with a dead player in cases that a GameTest server cannot reach: a hardcore
 * world, and a server that stops.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class LevelEvacuatorTest {

    private static final UUID PLAYER = new UUID(0, 1);

    private final MinecraftServer server = MockServers.executingInline();
    private final PlayerList list = mock(PlayerList.class);
    private final ServerLevel overworld = LevelEvacuatorTest.level(this.server, Level.OVERWORLD);
    private final RuntimeLevelSpec spec = RuntimeLevelSpec.builder("test", "evacuated").generator(AtlantisLevelRegistry.VOID_CHUNK_GENERATOR).build();
    private final RuntimeLevel runtime = new RuntimeLevel(this.spec, "test", null);
    private final ServerLevel level = LevelEvacuatorTest.level(this.server, this.spec.key());
    private final ServerGamePacketListenerImpl connection = mock(ServerGamePacketListenerImpl.class);
    private final ServerPlayer dead = this.player();

    /**
     * Puts a dead player into the level.
     *
     * @throws ReflectiveOperationException if the stop cannot be reset
     */
    @BeforeEach
    void start() throws ReflectiveOperationException {
        LevelEvacuatorTest.stopping(false);
        when(this.server.getPlayerList()).thenReturn(this.list);
        when(this.server.overworld()).thenReturn(this.overworld);
        when(this.list.getPlayers()).thenReturn(List.of(this.dead));
        when(this.list.getPlayer(PLAYER)).thenReturn(this.dead);
        when(this.dead.isDeadOrDying()).thenReturn(true);
        when(this.dead.serverLevel()).thenReturn(this.level);
        when(this.dead.level()).thenReturn(this.level);
        this.connection.player = this.dead;
    }

    /**
     * Forgets the stop of the server.
     *
     * @throws ReflectiveOperationException if the stop cannot be reset
     */
    @AfterEach
    void stop() throws ReflectiveOperationException {
        LevelEvacuatorTest.stopping(false);
    }

    /**
     * Checks that a player who died in a hardcore world is a spectator before the disconnection, also if the respawn
     * fails after the player list got the new player, and that a player of another world is not.
     *
     * @param hardcore {@code true} for a hardcore world
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aFailedRespawnEndsAHardcoreLife(boolean hardcore) {
        var respawned = this.player();
        when(respawned.serverLevel()).thenReturn(this.overworld);
        when(respawned.level()).thenReturn(this.overworld);
        when(this.server.isHardcore()).thenReturn(hardcore);
        when(this.list.respawn(any(), anyBoolean(), any())).thenAnswer(invocation -> {
            when(this.list.getPlayer(PLAYER)).thenReturn(respawned);
            throw new IllegalStateException("The test refuses the respawn");
        });

        LevelEvacuator.evacuate(this.runtime, this.level);

        assertThat(this.connection.player).isSameAs(respawned);

        if (hardcore) {
            var order = inOrder(respawned, this.connection);
            order.verify(respawned).setGameMode(GameType.SPECTATOR);
            order.verify(this.connection).disconnect(any(Component.class));
        } else {
            verify(respawned, never()).setGameMode(any());
            verify(this.connection).disconnect(any(Component.class));
        }
    }

    /**
     * Checks that a dead player does not respawn when the server stops, also if the level is removed for another reason.
     *
     * @throws ReflectiveOperationException if the stop cannot be set
     */
    @Test
    void aDeadPlayerDoesNotRespawnAtTheStop() throws ReflectiveOperationException {
        LevelEvacuatorTest.stopping(true);

        assertThat(LevelEvacuator.evacuate(this.runtime, this.level)).isEqualTo(1);

        verify(this.list, never()).respawn(any(), anyBoolean(), any());
        verify(this.dead).setServerLevel(this.overworld);
    }

    /**
     * Creates a player entity of the test player, which shares the connection.
     *
     * @return the player
     */
    private ServerPlayer player() {
        var player = mock(ServerPlayer.class);
        try {
            var field = ServerPlayer.class.getField("server");
            field.setAccessible(true);
            field.set(player, this.server);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }

        player.connection = this.connection;
        when(player.getUUID()).thenReturn(PLAYER);
        when(player.getGameProfile()).thenReturn(new GameProfile(PLAYER, "test"));
        when(player.getScoreboardName()).thenReturn("test");
        when(player.getRespawnDimension()).thenReturn(Level.OVERWORLD);
        when(player.adjustSpawnLocation(any(), any())).thenReturn(BlockPos.ZERO);
        return player;
    }

    /**
     * Creates a level without players.
     *
     * @param server the server
     * @param key the key of the level
     * @return the level
     */
    private static ServerLevel level(MinecraftServer server, ResourceKey<Level> key) {
        var level = mock(ServerLevel.class);
        when(level.getServer()).thenReturn(server);
        when(level.dimension()).thenReturn(key);
        when(level.players()).thenReturn(List.of());
        when(level.getSharedSpawnPos()).thenReturn(BlockPos.ZERO);
        when(level.getGameRules()).thenReturn(new GameRules());
        return level;
    }

    /**
     * Sets if the server stops.
     *
     * @param stopping {@code true} if the server stops
     * @throws ReflectiveOperationException if the field cannot be set
     */
    private static void stopping(boolean stopping) throws ReflectiveOperationException {
        var field = RuntimeLevels.class.getDeclaredField("stopping");
        field.setAccessible(true);
        field.setBoolean(null, stopping);
    }
}
