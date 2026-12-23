package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link RuntimeDimensionTypes} forgets the players who leave during a reconfiguration, and only for the
 * connection that the reconfiguration belongs to.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class RuntimeDimensionTypesTest {

    /**
     * Forgets every player and reconfiguration that a test made.
     */
    @AfterEach
    void clear() {
        RuntimeDimensionTypes.clear();
    }

    /**
     * Checks that a reconfigured player keeps its entry through the logout of the reconfiguration, and loses it with
     * the reconfiguration when its connection closes, which is the only event that a player who leaves during a
     * reconfiguration fires, before or after the client acknowledged it.
     */
    @Test
    void theCloseOfTheConnectionForgetsAReconfiguredPlayer() {
        var player = UUID.randomUUID();
        var connection = new Connection(PacketFlow.SERVERBOUND);
        RuntimeDimensionTypes.login(player);
        RuntimeDimensionTypes.markReconfiguring(player, pending(connection, System.currentTimeMillis()));

        RuntimeDimensionTypes.logout(player, connection);

        assertThat(RuntimeDimensionTypes.knowsPlayer(player)).isTrue();

        RuntimeDimensionTypes.onConnectionClosed(connection);

        assertThat(RuntimeDimensionTypes.knowsPlayer(player)).isFalse();
        assertThat(RuntimeDimensionTypes.isReconfiguring(player)).isFalse();
    }

    /**
     * Checks that the close of another connection of the same player keeps the reconfiguration and the player.
     */
    @Test
    void anotherConnectionDoesNotForgetThePlayer() {
        var player = UUID.randomUUID();
        var connection = new Connection(PacketFlow.SERVERBOUND);
        RuntimeDimensionTypes.login(player);
        RuntimeDimensionTypes.markReconfiguring(player, pending(connection, System.currentTimeMillis()));
        RuntimeDimensionTypes.logout(player, connection);

        RuntimeDimensionTypes.onConnectionClosed(new Connection(PacketFlow.SERVERBOUND));

        assertThat(RuntimeDimensionTypes.knowsPlayer(player)).isTrue();
        assertThat(RuntimeDimensionTypes.isReconfiguring(player)).isTrue();
    }

    /**
     * Checks that a reconfiguration that did not finish in time is forgotten, and its player too if its connection is
     * closed, while the player of an open connection stays.
     */
    @Test
    void anExpiredReconfigurationForgetsAPlayerWhoLeft() {
        var left = UUID.randomUUID();
        var staying = UUID.randomUUID();
        var closed = new Connection(PacketFlow.SERVERBOUND);
        var open = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(open);
        for (var player : List.of(left, staying)) {
            RuntimeDimensionTypes.login(player);
        }

        RuntimeDimensionTypes.markReconfiguring(left, pending(closed, 0));
        RuntimeDimensionTypes.markReconfiguring(staying, pending(open, 0));
        RuntimeDimensionTypes.expire(System.currentTimeMillis());

        assertThat(RuntimeDimensionTypes.isReconfiguring(left)).isFalse();
        assertThat(RuntimeDimensionTypes.isReconfiguring(staying)).isFalse();
        assertThat(RuntimeDimensionTypes.isSwitched(staying, open)).isTrue();
        assertThat(RuntimeDimensionTypes.isSwitched(staying, closed)).isFalse();
        assertThat(RuntimeDimensionTypes.knowsPlayer(left)).isFalse();
        assertThat(RuntimeDimensionTypes.knowsPlayer(staying)).isTrue();
        channel.close();
    }

    /**
     * Checks that a connection that is closed for longer than the time limit, but never handled its disconnection, no
     * longer blocks a login of its account, and that an open connection still does.
     */
    @Test
    void aClosedConnectionBlocksTheLoginOnlyForTheTimeLimit() {
        var left = UUID.randomUUID();
        var staying = UUID.randomUUID();
        var open = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(open);
        RuntimeDimensionTypes.markReconfiguring(left, pending(new Connection(PacketFlow.SERVERBOUND), System.currentTimeMillis()));
        RuntimeDimensionTypes.markReconfiguring(staying, pending(open, System.currentTimeMillis()));

        RuntimeDimensionTypes.expire(System.currentTimeMillis() - 1_000);
        assertThat(RuntimeDimensionTypes.hasSwitchedConnection(left)).isTrue();

        RuntimeDimensionTypes.expire(System.currentTimeMillis() + 1_000);
        assertThat(RuntimeDimensionTypes.hasSwitchedConnection(left)).isFalse();
        assertThat(RuntimeDimensionTypes.hasSwitchedConnection(staying)).isTrue();
        channel.close();
    }

    /**
     * Checks that the close of a connection in configuration forgets the registries that it got, and that the close of
     * another connection of the player does not.
     */
    @Test
    void theCloseOfTheConnectionForgetsItsRegistries() {
        var player = UUID.randomUUID();
        var connection = new Connection(PacketFlow.SERVERBOUND);
        RuntimeDimensionTypes.onRegistriesSent(player, connection);

        RuntimeDimensionTypes.onConnectionClosed(new Connection(PacketFlow.SERVERBOUND));
        assertThat(RuntimeDimensionTypes.hasSentRegistries(player)).isTrue();

        RuntimeDimensionTypes.onConnectionClosed(connection);
        assertThat(RuntimeDimensionTypes.hasSentRegistries(player)).isFalse();
    }

    /**
     * Makes the target of a reconfiguration.
     *
     * @param connection the connection that is reconfigured
     * @param started the time when the reconfiguration started, in milliseconds since the epoch
     * @return the target
     */
    private static RuntimeDimensionTypes.Pending pending(Connection connection, long started) {
        return new RuntimeDimensionTypes.Pending(Level.OVERWORLD, Vec3.ZERO, 0.0F, 0.0F, started, connection);
    }
}
