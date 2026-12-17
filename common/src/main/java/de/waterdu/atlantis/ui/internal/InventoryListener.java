package de.waterdu.atlantis.ui.internal;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerTickEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.world.InteractionResult;

/**
 * Opens and closes queued pages and updates open pages on each server tick.
 */
public class InventoryListener {

    private static long tick = 0;

    private InventoryListener() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Listens for {@link UEvent#SERVER_TICK_PRE}.
     */
    public static void register() {
        Mods.modLoader().event(UEvent.SERVER_TICK_PRE).listen(InventoryListener::onServerTick);
    }

    /**
     * Opens the pages that wait for players who have no other menu open (see {@link AtlantisUI#openWaitingPages()}).
     * Then it updates each open page whose refresh rate is due.
     *
     * @param event the server tick event
     * @return always {@link InteractionResult#PASS}
     */
    private static InteractionResult onServerTick(ServerTickEventPayload.Pre event) {
        InventoryListener.tick++;
        AtlantisUI.openWaitingPages();

        for (var player : event.server().getPlayerList().getPlayers()) {
            if (player.containerMenu instanceof AtlantisContainerMenuInternal container) {
                var refreshRate = container.atlantisInventory().options().refreshRate();
                if (refreshRate < 2 || InventoryListener.tick % refreshRate == 0) {
                    container.atlantisInventory().onUpdate(player, container);
                }
            }
        }

        return InteractionResult.PASS;
    }
}
