package de.waterdu.atlantis.gametest;

import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.ServerOpListEntry;
import net.minecraft.world.level.GameType;

import java.util.UUID;
import java.util.function.Function;

/**
 * Mock players whose connection accepts writes from any thread.
 */
public final class GameTestPlayers {

    /**
     * The highest operator level.
     */
    public static final int OPERATOR_LEVEL = 4;

    private static final BlockPos INSIDE = new BlockPos(2, 2, 2);

    /**
     * Prevents instantiation.
     */
    private GameTestPlayers() {}

    /**
     * Same as {@link GameTestHelper#makeMockServerPlayerInLevel()}, but with a different channel. Atlantis sends
     * packets from its thread pool, for example for UI pages. A real channel queues these writes on its event loop. An
     * {@link EmbeddedChannel} counts every thread as its event loop. Thus, concurrent writes corrupt its outbound
     * buffer, and the server disconnects the mock player.
     */
    public static ServerPlayer mock(GameTestHelper helper) {
        return mock(helper, new GameProfile(UUID.randomUUID(), "test-mock-player"));
    }

    /**
     * Logs in a player with the given profile. This lets a player who logged out log in again.
     */
    public static ServerPlayer mock(GameTestHelper helper, GameProfile profile) {
        return mock(helper, profile, cookie -> new ServerPlayer(helper.getLevel().getServer(), helper.getLevel(), cookie.gameProfile(), cookie.clientInformation()) {
            @Override
            public boolean isSpectator() {
                return false;
            }

            @Override
            public boolean isCreative() {
                return true;
            }
        });
    }

    /**
     * Logs in a player of a test's own class, for example one whose teleports fail.
     *
     * @param helper the helper of the running test
     * @param profile the profile of the player
     * @param factory creates the player from the cookie of its connection
     * @return the player
     */
    public static ServerPlayer mock(GameTestHelper helper, GameProfile profile, Function<CommonListenerCookie, ServerPlayer> factory) {
        var cookie = CommonListenerCookie.createInitial(profile, false);
        var player = factory.apply(cookie);
        helper.getLevel().getServer().getPlayerList().placeNewPlayer(GameTestPlayers.connection(), player, cookie);

        return player;
    }

    /**
     * Logs in a player with a random profile who is in survival mode, inside the test structure.
     *
     * @param helper the helper of the running test
     * @param connection the connection of the player, for example {@link #connection()}
     * @return the player
     */
    public static ServerPlayer survival(GameTestHelper helper, Connection connection) {
        var uuid = UUID.randomUUID();
        var cookie = CommonListenerCookie.createInitial(new GameProfile(uuid, "p" + uuid.toString().substring(0, 8)), false);
        var server = helper.getLevel().getServer();
        var player = new ServerPlayer(server, helper.getLevel(), cookie.gameProfile(), cookie.clientInformation());
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        player.setGameMode(GameType.SURVIVAL);
        var position = helper.absoluteVec(INSIDE.getCenter());
        player.teleportTo(position.x, position.y, position.z);
        return player;
    }

    /**
     * Makes a server connection over an embedded channel that accepts writes from any thread. Read what the server
     * sent with {@link GameTestConnections#sent(Connection)}.
     *
     * @return the connection, which is active and has no packet listener yet
     */
    public static Connection connection() {
        var connection = new Connection(PacketFlow.SERVERBOUND);
        new SynchronizedEmbeddedChannel(connection);
        return connection;
    }

    /**
     * Makes the player an operator of level 4, as on a dedicated server with the default {@code op-permission-level}.
     * {@code PlayerList.op} cannot be used, because the GameTest server gives operators level 0.
     *
     * @param player the player to make an operator
     */
    public static void op(ServerPlayer player) {
        GameTestPlayers.op(player, OPERATOR_LEVEL);
    }

    /**
     * Makes the player an operator of a level.
     *
     * @param player the player to make an operator
     * @param level the operator level, from 1 to 4
     */
    public static void op(ServerPlayer player, int level) {
        var list = player.server.getPlayerList();
        var profile = player.getGameProfile();
        list.getOps().add(new ServerOpListEntry(profile, level, list.getOps().canBypassPlayerLimit(profile)));
        list.sendPlayerPermissionLevel(player);
    }

    /**
     * Takes the operator level from the player, as {@code /deop} does.
     *
     * @param player the player who is no longer an operator
     */
    public static void deop(ServerPlayer player) {
        var list = player.server.getPlayerList();
        list.getOps().remove(player.getGameProfile());
        list.sendPlayerPermissionLevel(player);
    }

    /**
     * Disconnects the player as the server does for a closed channel. Thus, both loaders fire their logout hooks.
     */
    public static void logOut(ServerPlayer player) {
        var connection = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
        connection.disconnect(Component.literal("GameTest"));
        connection.handleDisconnection();
    }

    /**
     * Embedded channel that synchronizes its writes, flushes and outbound reads, so that more than one thread can use
     * it.
     */
    private static final class SynchronizedEmbeddedChannel extends EmbeddedChannel {

        /**
         * Creates a channel and adds the given handlers to its pipeline.
         *
         * @param handlers the handlers to add, for example the {@link Connection}
         */
        SynchronizedEmbeddedChannel(ChannelHandler... handlers) {
            super(handlers);
        }

        /**
         * Writes the message while it holds the lock of this channel.
         *
         * @param msg the message to write
         * @return the future of the write
         */
        @Override
        public synchronized ChannelFuture write(Object msg) {
            return super.write(msg);
        }

        /**
         * Writes the message while it holds the lock of this channel.
         *
         * @param msg the message to write
         * @param promise the promise to complete when the write is done
         * @return the future of the write
         */
        @Override
        public synchronized ChannelFuture write(Object msg, ChannelPromise promise) {
            return super.write(msg, promise);
        }

        /**
         * Writes and flushes the message while it holds the lock of this channel.
         *
         * @param msg the message to write
         * @return the future of the write
         */
        @Override
        public synchronized ChannelFuture writeAndFlush(Object msg) {
            return super.writeAndFlush(msg);
        }

        /**
         * Writes and flushes the message while it holds the lock of this channel.
         *
         * @param msg the message to write
         * @param promise the promise to complete when the write is done
         * @return the future of the write
         */
        @Override
        public synchronized ChannelFuture writeAndFlush(Object msg, ChannelPromise promise) {
            return super.writeAndFlush(msg, promise);
        }

        /**
         * Flushes the channel while it holds the lock of this channel.
         *
         * @return this channel
         */
        @Override
        public synchronized Channel flush() {
            return super.flush();
        }

        /**
         * Reads the next outbound message while it holds the lock of this channel.
         *
         * @param <T> the type of the message
         * @return the next outbound message, or {@code null} if there is none
         */
        @Override
        public synchronized <T> T readOutbound() {
            return super.readOutbound();
        }
    }
}
