package de.waterdu.atlantis.occasion;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerTickEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.world.InteractionResult;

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
     * Teleports the player to their stored recovery position, if they have one. If the player is still in an
     * occasion at the stored moment, teleports them to the start of that moment instead. When there is no recovery,
     * passes the event to all occasions. A member of an occasion then sees the boss bars of its current moment again.
     *
     * @param event the login event
     * @return {@link InteractionResult#PASS}
     */
    public InteractionResult onLogin(PlayerEventPayload.LogIn event) {
        var reference = PlayerReference.get(event.player());
        var recovery = OccasionRecovery.pop(reference);
        var occasion = OccasionManager.getFor(reference);
        var recover = recovery != null;

        if (recover && occasion != null && occasion.currentMoment.get() == recovery.getA()) {
            recover = false;
            occasion.teleportToStart(reference);
        }

        if (recover) {
            OccasionRecovery.restore(reference, recovery.getA(), recovery.getB());
        } else {
            OccasionManager.handleEvent(event);
        }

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
     * Ticks all occasions after each server tick.
     *
     * @param event the server tick event
     * @return {@link InteractionResult#PASS}
     */
    public InteractionResult onTick(ServerTickEventPayload.Post event) {
        OccasionManager.tick();
        return InteractionResult.PASS;
    }
}
