package de.waterdu.robot;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.network.Network;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.robot.network.Settle;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The test addon of the robot checks. On the server, it prepares a scenario, tells what the server knows of a player, and
 * plays the part of an addon that refuses things or counts events. On a client, it is the hands and the eyes of the runner,
 * see {@code RobotClient}. It knows no scenario.
 */
@Addon
public final class RobotAddon {

    /**
     * The ID of the addon.
     */
    public static final String ID = "atlantis_robot";
    private static final int SETTLE_TICKS = 2;
    private static final int TICK_MILLIS = 50;
    private static final long CLICK_SECONDS = 10;
    private static final List<Wait> WAITS = new ArrayList<>();

    private RobotAddon() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Registers the command, the reply to {@link Settle} and the listeners.
     */
    @Addon.Setup
    static void setup() {
        new RobotCommand().register();
        Network.onRequestAsync(Settle.class, (player, request) -> {
            var wait = new Wait(player, request.millis());
            WAITS.add(wait);
            return wait.reply;
        });
        Mods.modLoader().event(UEvent.SERVER_TICK_POST).listen(payload -> {
            WAITS.removeIf(Wait::isOver);
            return InteractionResult.PASS;
        });
        Witness.listen();
    }

    /**
     * A client that waits for a reply. It gets the reply at the end of a tick, when at least two whole ticks and the time that it
     * asked for are over. So the server handled what the client sent, and sent all that its ticks say about it. A page runs
     * its clicks and builds its updates on other threads, so the ticks start again while a click of the player still runs. A
     * click that does not end holds the reply only for a limited time, so that the scenario can tell what is wrong.
     */
    private static final class Wait {

        private final CompletableFuture<Boolean> reply = new CompletableFuture<>();
        private final ServerPlayer player;
        private final long after;
        private final long limit;
        private int ticks;

        /**
         * Starts to wait.
         *
         * @param player the player who asked
         * @param millis the shortest time. A slow server also needs the ticks that this time has.
         */
        private Wait(ServerPlayer player, long millis) {
            var now = System.nanoTime();
            this.player = player;
            this.after = now + TimeUnit.MILLISECONDS.toNanos(millis);
            this.limit = now + TimeUnit.SECONDS.toNanos(CLICK_SECONDS);
            this.ticks = Math.max(SETTLE_TICKS, (int) (millis / TICK_MILLIS));
        }

        /**
         * Counts a tick, and completes the reply if it was the last one.
         *
         * @return {@code true} if the reply is complete
         */
        private boolean isOver() {
            var now = System.nanoTime();
            if (AtlantisUI.LOCKED.contains(this.player.getUUID()) && now < this.limit) {
                this.ticks = Math.max(SETTLE_TICKS, this.ticks);
                return false;
            }

            this.ticks--;
            return this.ticks <= 0 && now >= this.after && this.reply.complete(true);
        }
    }
}
