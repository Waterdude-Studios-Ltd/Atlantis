package de.waterdu.atlantis.util.text.adventure;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Shows Adventure boss bars with a {@link ServerBossEvent} for each bar. The event follows the changes of its bar
 * while at least one player sees it. Players are matched by UUID, because a respawn replaces the player object.
 */
final class AdventureBossBars {

    private static final Object LOCK = new Object();
    private static final Map<BossBar, Entry> BARS = new IdentityHashMap<>();

    private AdventureBossBars() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Shows a boss bar to a player.
     *
     * @param bar the boss bar
     * @param player the player
     */
    static void show(BossBar bar, ServerPlayer player) {
        synchronized (AdventureBossBars.LOCK) {
            AdventureBossBars.BARS.computeIfAbsent(bar, Entry::new).add(player);
        }
    }

    /**
     * Hides a boss bar from a player.
     *
     * @param bar the boss bar
     * @param player the UUID of the player
     */
    static void hide(BossBar bar, UUID player) {
        synchronized (AdventureBossBars.LOCK) {
            var entry = AdventureBossBars.BARS.get(bar);
            if (entry == null) {
                return;
            }

            entry.remove(player);
            AdventureBossBars.dropIfUnseen(entry);
        }
    }

    /**
     * Hides every boss bar from a player, for example when the player logs out.
     *
     * @param player the UUID of the player
     */
    static void forget(UUID player) {
        synchronized (AdventureBossBars.LOCK) {
            for (var entry : List.copyOf(AdventureBossBars.BARS.values())) {
                entry.remove(player);
                AdventureBossBars.dropIfUnseen(entry);
            }
        }
    }

    /**
     * Checks whether a player sees a boss bar.
     *
     * @param bar the boss bar
     * @param player the UUID of the player
     * @return {@code true} if the player sees the boss bar
     */
    static boolean isShown(BossBar bar, UUID player) {
        synchronized (AdventureBossBars.LOCK) {
            var entry = AdventureBossBars.BARS.get(bar);
            return entry != null && entry.contains(player);
        }
    }

    /**
     * Removes the entry of a boss bar that no player sees, and stops it from following its bar.
     *
     * @param entry the entry
     */
    private static void dropIfUnseen(Entry entry) {
        if (entry.event.getPlayers().isEmpty()) {
            AdventureBossBars.BARS.remove(entry.bar);
            entry.bar.removeListener(entry);
        }
    }

    /**
     * Converts an Adventure boss bar color to a Minecraft boss bar color.
     *
     * @param color the Adventure color
     * @return the Minecraft color with the same name
     */
    private static BossEvent.BossBarColor color(BossBar.Color color) {
        return BossEvent.BossBarColor.valueOf(color.name());
    }

    /**
     * Converts an Adventure boss bar overlay to a Minecraft boss bar overlay.
     *
     * @param overlay the Adventure overlay
     * @return the Minecraft overlay with the same name
     */
    private static BossEvent.BossBarOverlay overlay(BossBar.Overlay overlay) {
        return BossEvent.BossBarOverlay.valueOf(overlay.name());
    }

    /**
     * Holds the Minecraft boss event of one Adventure boss bar and copies the changes of the bar to it.
     */
    private static final class Entry implements BossBar.Listener {

        private final BossBar bar;
        private final ServerBossEvent event;

        /**
         * Creates the boss event for a boss bar and starts to follow the bar.
         *
         * @param bar the boss bar
         */
        private Entry(BossBar bar) {
            this.bar = bar;
            this.event = new ServerBossEvent(Adventure.toNative(bar.name()), AdventureBossBars.color(bar.color()), AdventureBossBars.overlay(bar.overlay()));
            this.event.setProgress(bar.progress());
            this.applyFlags(bar.flags());
            bar.addListener(this);
        }

        /**
         * Shows the boss event to a player. Removes an older object of the same player first.
         *
         * @param player the player
         */
        private void add(ServerPlayer player) {
            if (this.event.getPlayers().contains(player)) {
                return;
            }

            this.remove(player.getUUID());
            this.event.addPlayer(player);
        }

        /**
         * Hides the boss event from each player object with the UUID.
         *
         * @param player the UUID of the player
         */
        private void remove(UUID player) {
            var viewers = new ArrayList<>(this.event.getPlayers());
            for (var viewer : viewers) {
                if (viewer.getUUID().equals(player)) {
                    this.event.removePlayer(viewer);
                }
            }
        }

        /**
         * Checks whether a player with the UUID sees the boss event.
         *
         * @param player the UUID of the player
         * @return {@code true} if the player sees the boss event
         */
        private boolean contains(UUID player) {
            return this.event.getPlayers().stream().anyMatch(viewer -> viewer.getUUID().equals(player));
        }

        /**
         * Sets the flags of the boss event from the flags of the bar.
         *
         * @param flags the flags of the bar
         */
        private void applyFlags(Set<BossBar.Flag> flags) {
            this.event.setDarkenScreen(flags.contains(BossBar.Flag.DARKEN_SCREEN));
            this.event.setPlayBossMusic(flags.contains(BossBar.Flag.PLAY_BOSS_MUSIC));
            this.event.setCreateWorldFog(flags.contains(BossBar.Flag.CREATE_WORLD_FOG));
        }

        /**
         * Copies the new name to the boss event.
         *
         * @param bar the boss bar
         * @param oldName the old name
         * @param newName the new name
         */
        @Override
        public void bossBarNameChanged(BossBar bar, Component oldName, Component newName) {
            synchronized (AdventureBossBars.LOCK) {
                this.event.setName(Adventure.toNative(newName));
            }
        }

        /**
         * Copies the new progress to the boss event.
         *
         * @param bar the boss bar
         * @param oldProgress the old progress
         * @param newProgress the new progress
         */
        @Override
        public void bossBarProgressChanged(BossBar bar, float oldProgress, float newProgress) {
            synchronized (AdventureBossBars.LOCK) {
                this.event.setProgress(newProgress);
            }
        }

        /**
         * Copies the new color to the boss event.
         *
         * @param bar the boss bar
         * @param oldColor the old color
         * @param newColor the new color
         */
        @Override
        public void bossBarColorChanged(BossBar bar, BossBar.Color oldColor, BossBar.Color newColor) {
            synchronized (AdventureBossBars.LOCK) {
                this.event.setColor(AdventureBossBars.color(newColor));
            }
        }

        /**
         * Copies the new overlay to the boss event.
         *
         * @param bar the boss bar
         * @param oldOverlay the old overlay
         * @param newOverlay the new overlay
         */
        @Override
        public void bossBarOverlayChanged(BossBar bar, BossBar.Overlay oldOverlay, BossBar.Overlay newOverlay) {
            synchronized (AdventureBossBars.LOCK) {
                this.event.setOverlay(AdventureBossBars.overlay(newOverlay));
            }
        }

        /**
         * Copies the flags of the bar to the boss event.
         *
         * @param bar the boss bar
         * @param flagsAdded the added flags
         * @param flagsRemoved the removed flags
         */
        @Override
        public void bossBarFlagsChanged(BossBar bar, Set<BossBar.Flag> flagsAdded, Set<BossBar.Flag> flagsRemoved) {
            synchronized (AdventureBossBars.LOCK) {
                this.applyFlags(bar.flags());
            }
        }
    }
}
