package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerTickEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Listens for login, logout and server tick events, and passes them to {@link OccasionManager}.
 */
public final class OccasionListeners {

    /**
     * Creates the listeners. {@link OccasionManager} holds the only instance.
     */
    OccasionListeners() {
        // noop
    }

    /**
     * Subscribes the listeners to {@code LOG_IN}, {@code LOG_OUT} and {@code SERVER_TICK_POST}.
     */
    public void register() {
        Mods.modLoader().event(UEvent.LOG_IN).listen(this::onLogin);
        Mods.modLoader().event(UEvent.LOG_OUT).listen(this::onLogout);
        Mods.modLoader().event(UEvent.SERVER_TICK_POST).listen(this::onTick);
    }

    /**
     * Brings the player out of an arena that they are no longer part of with
     * {@link OccasionManager#recoverAtLogin(PlayerReference, OccasionMark)}, then passes the event to all occasions. A
     * member of an occasion then sees the boss bars of its current moment again.
     *
     * @param event the login event
     * @return {@link InteractionResult#PASS}
     */
    public InteractionResult onLogin(PlayerEventPayload.LogIn event) {
        var reference = PlayerReference.get(event.player());
        OccasionManager.recoverAtLogin(reference, OccasionListeners.takeMark(event.player()));
        OccasionManager.handleEvent(event);

        var current = OccasionManager.getFor(reference);
        if (current != null && current.isMember(reference)) {
            var moment = current.currentMoment();
            if (moment != null) {
                moment.rejoin(reference);
            }
        }

        return InteractionResult.PASS;
    }

    /**
     * Takes the mark that the player loaded with its data, so that later saves do not write it again.
     *
     * @param player the player
     * @return the mark, or {@code null} if there is none
     */
    private static @Nullable OccasionMark takeMark(Player player) {
        if (!(player instanceof OccasionMarkHolder holder)) {
            return null;
        }

        var mark = holder.atlantis$loadedOccasionMark();
        holder.atlantis$loadedOccasionMark(null);
        return mark;
    }

    /**
     * Passes the logout event to all occasions, and hides the boss bars of the current moment from the player, so
     * that no update is sent to the closed connection.
     *
     * @param event the logout event
     * @return {@link InteractionResult#PASS}
     */
    public InteractionResult onLogout(PlayerEventPayload.LogOut event) {
        OccasionManager.handleEvent(event);
        var reference = PlayerReference.get(event.player());
        var occasion = OccasionManager.getFor(reference);
        var moment = occasion == null ? null : occasion.currentMoment();
        if (moment != null) {
            moment.hideFrom(event.player().getUUID());
        }

        return InteractionResult.PASS;
    }

    /**
     * Ticks all occasions after each server tick, then saves the checkpoints that are due, also if an occasion threw.
     * Does nothing in the tick in which the server is told to stop: when the host of a single-player world leaves, the timeout
     * of a moment must not remove them from an occasion that goes on at the next start.
     *
     * @param event the server tick event
     * @return {@link InteractionResult#PASS}
     */
    public InteractionResult onTick(ServerTickEventPayload.Post event) {
        if (!event.server().isRunning()) {
            return InteractionResult.PASS;
        }

        try {
            OccasionManager.tick();
        } finally {
            OccasionCheckpoints.tick();
        }

        return InteractionResult.PASS;
    }
}
