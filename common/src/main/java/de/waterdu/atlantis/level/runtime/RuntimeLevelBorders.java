package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundInitializeBorderPacket;
import net.minecraft.network.protocol.game.ClientboundSetBorderCenterPacket;
import net.minecraft.network.protocol.game.ClientboundSetBorderLerpSizePacket;
import net.minecraft.network.protocol.game.ClientboundSetBorderSizePacket;
import net.minecraft.network.protocol.game.ClientboundSetBorderWarningDelayPacket;
import net.minecraft.network.protocol.game.ClientboundSetBorderWarningDistancePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.border.BorderChangeListener;
import net.minecraft.world.level.border.WorldBorder;
import org.jetbrains.annotations.ApiStatus;

import java.util.function.Function;

/**
 * Sends the border of a runtime level that has its own border to the players in it. The game knows only the border of
 * the overworld: it sends that border to a player who enters any level, and its changes to every player. Thus, the
 * border of the level is sent again after each of these packets.
 */
public final class RuntimeLevelBorders {

    private RuntimeLevelBorders() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Sends the border of a level to a player, if it is a runtime level with its own border. Atlantis calls this after
     * the game sent the border of the overworld to a player who enters a level.
     *
     * @param player the player
     * @param level the level that the player enters
     */
    @ApiStatus.Internal
    public static void onLevelInfoSent(ServerPlayer player, ServerLevel level) {
        var runtime = RuntimeLevels.get(level.dimension());
        if (runtime != null && runtime.serverLevel() == level && runtime.spec().worldBorderSize() != null) {
            player.connection.send(new ClientboundInitializeBorderPacket(level.getWorldBorder()));
        }
    }

    /**
     * Sets the own border of a new runtime level, and starts sending its changes to the players in the level. The size
     * is limited to {@link WorldBorder#MAX_SIZE}, as the game limits it.
     *
     * @param level the level
     * @param size the diameter of the border in blocks
     * @return the listener for the border of the overworld, which sends the border of the level again after each change
     *     of the overworld border. Remove it when the level closes.
     */
    static BorderChangeListener setUp(ServerLevel level, double size) {
        var border = level.getWorldBorder();
        border.setCenter(0.0, 0.0);
        border.setSize(Math.min(size, WorldBorder.MAX_SIZE));
        border.addListener(new Sender(level, border, false));

        var overworldListener = new Sender(level, border, true);
        level.getServer().overworld().getWorldBorder().addListener(overworldListener);
        return overworldListener;
    }

    /**
     * Sends the border of a level to the players in the level when a border changes.
     *
     * @param level the level
     * @param border the border of the level
     * @param whole {@code true} to send the whole border for each change, because another border changed
     */
    private record Sender(ServerLevel level, WorldBorder border, boolean whole) implements BorderChangeListener {

        /**
         * Sends a packet to each player in the level.
         *
         * @param change makes the packet for a change of the border of the level
         */
        private void send(Function<WorldBorder, Packet<?>> change) {
            var players = LevelEvacuator.playersIn(this.level);
            if (players.isEmpty()) {
                return;
            }

            var packet = this.whole ? new ClientboundInitializeBorderPacket(this.border) : change.apply(this.border);
            players.forEach(player -> player.connection.send(packet));
        }

        /**
         * Sends the new size.
         *
         * @param changed the border that changed
         * @param size the new size
         */
        @Override
        public void onBorderSizeSet(WorldBorder changed, double size) {
            this.send(ClientboundSetBorderSizePacket::new);
        }

        /**
         * Sends the start of a change of the size over time.
         *
         * @param changed the border that changed
         * @param oldSize the size at the start
         * @param newSize the size at the end
         * @param time the duration in milliseconds
         */
        @Override
        public void onBorderSizeLerping(WorldBorder changed, double oldSize, double newSize, long time) {
            this.send(ClientboundSetBorderLerpSizePacket::new);
        }

        /**
         * Sends the new center.
         *
         * @param changed the border that changed
         * @param x the X coordinate of the center
         * @param z the Z coordinate of the center
         */
        @Override
        public void onBorderCenterSet(WorldBorder changed, double x, double z) {
            this.send(ClientboundSetBorderCenterPacket::new);
        }

        /**
         * Sends the new warning time.
         *
         * @param changed the border that changed
         * @param warningTime the warning time
         */
        @Override
        public void onBorderSetWarningTime(WorldBorder changed, int warningTime) {
            this.send(ClientboundSetBorderWarningDelayPacket::new);
        }

        /**
         * Sends the new warning distance.
         *
         * @param changed the border that changed
         * @param warningBlocks the warning distance
         */
        @Override
        public void onBorderSetWarningBlocks(WorldBorder changed, int warningBlocks) {
            this.send(ClientboundSetBorderWarningDistancePacket::new);
        }

        /**
         * Does nothing, because clients do not know the damage of a border.
         *
         * @param changed the border that changed
         * @param damagePerBlock the damage
         */
        @Override
        public void onBorderSetDamagePerBlock(WorldBorder changed, double damagePerBlock) {
            // noop
        }

        /**
         * Does nothing, because clients do not know the safe zone of a border.
         *
         * @param changed the border that changed
         * @param damageSafeZone the safe zone
         */
        @Override
        public void onBorderSetDamageSafeZOne(WorldBorder changed, double damageSafeZone) {
            // noop
        }
    }
}
