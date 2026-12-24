package de.waterdu.atlantis.ext.player;

import de.waterdu.atlantis.network.ClientInfo;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.kyori.adventure.audience.Audience;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Adds player reference, UI, container, Adventure and client info helpers to {@link net.minecraft.world.entity.player.Player}. The
 * interface is injected into the player class.
 */
public interface PlayerExt {

    /**
     * @return the reference for this player, or {@code null} when this is not a server player or the client player
     */
    default @Nullable PlayerReference reference() {
        return null;
    }

    /**
     * Gets the Adventure audience of this player, which sends messages, titles, sounds, boss bars and so on.
     *
     * @return the audience of the server player, bound to its UUID. {@link Audience#empty()} for other players.
     * @see de.waterdu.atlantis.util.text.adventure.Audiences
     */
    default Audience audience() {
        return Audience.empty();
    }

    /**
     * Gives what the client of this player told the server in its hello when the player joined: its Atlantis version,
     * its protocol version and its addons.
     *
     * @return the info of the client of the server player. {@link ClientInfo#NONE} for a client without Atlantis, a
     *     client that did not answer in time, and other players.
     */
    default ClientInfo client() {
        return ClientInfo.NONE;
    }

    /**
     * Opens the page for this player. Does nothing when this is not a server player or the client player.
     *
     * @param page the page to open
     */
    default void openPage(Page page) {

    }

    /**
     * @return the player's head from the player data, or a plain player head when the data is not loaded yet. null when
     *     this is not a server player or the client player.
     */
    default ItemStack headItem() {
        return null;
    }

    /**
     * @return the ID counter of the open container of the server player. {@code 0} for other players.
     */
    default int getContainerCounter() {
        return 0;
    }

    /**
     * Sets the ID counter of the open container of the server player. Does nothing for other players.
     *
     * @param counter the new container counter
     */
    default void setContainerCounter(int counter) {

    }

    /**
     * Initializes the menu for the server player, which adds the slot listener and sends the contents. Does nothing
     * for other players.
     *
     * @param menu the menu to initialize
     */
    default void initMenu(AbstractContainerMenu menu) {

    }
}
