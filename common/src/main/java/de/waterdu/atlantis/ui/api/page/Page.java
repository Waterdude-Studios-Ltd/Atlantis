package de.waterdu.atlantis.ui.api.page;

import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.ui.internal.AtlantisInventoryInternal;
import de.waterdu.atlantis.ui.internal.Buttons;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Interface for creating {@link AtlantisUI} pages.
 * <p>
 * Atlantis ends each open page once, on the server thread: when the player closes it, when Atlantis or an addon closes
 * it, at a logout, a server stop, a respawn, a dimension change, the end credits, the death of a player with a draggable
 * page, and before the teardown of its addon. The close hooks run in the order {@link #onClose},
 * {@code UEvent.DESTRUCT_PAGE}, {@link #onChanged} with {@code closed} set (only on a draggable page) and
 * {@link #afterClose}. In each of them, the player entity and its inventory are valid, and at a logout and a server stop,
 * the player and the player data are saved after them. An exception of a hook is logged, and the next hook runs. A page
 * that another page replaces, also at an update or a refresh, gets only the last {@link #onChanged}.
 *
 * @author Sam Plummer sam@waterdu.de
 * @version 1.0
 * @since 02/03/2019
 */
public interface Page {

    /**
     * Gets the key that identifies the page in the {@link PageRegistry}. Set it with {@link PageKey} on the class.
     *
     * @return the key from the {@link PageKey} of the class, or {@code null} if the class has none
     */
    default @Nullable Key<Page> key() {
        return PageRegistry.keyOf(this.getClass());
    }

    /**
     * Returns the {@link PageOptions} object for all pages.
     *
     * @param player the user that sees this page
     * @return the options to apply to this page
     * @see PageOptions
     */
    default PageOptions options(PlayerReference player) {
        return PageOptions.defaults();
    }

    /**
     * Adds the buttons that the page shows.
     * Buttons are instances of {@link Button}.
     *
     * @param player the user that sees this page
     * @param collector the button collector that receives the buttons
     * @see Button
     */
    default void addButtons(PlayerReference player, final ButtonCollector collector) {}

    /**
     * Called for a click in any slot of the page, also a slot without a button, on the server thread. For a click on a
     * button, put a handler on the button with {@link Button.Builder#onClick}. Use this method only for slots without
     * a button, such as the canvas of the decoration editor. It is also called for a click outside the screen, with the
     * index {@code -999}, so check the index before you use it to read a list.
     *
     * @param player the user that sees this page
     * @param index the index of the clicked slot, or {@code -999} for a click outside the screen
     * @param click the {@link Click} representing the user's action
     */
    default void onButtonClick(PlayerReference player, int index, Click click) {}

    /**
     * Checks if a click may reach the page and its button. Atlantis asks it on the server thread for each click on a
     * button, at the moment of the click and before {@link #onButtonClick} and the click handlers of the button run.
     * The editor pages ({@code EditorPage}) check their permission gates here, so a player who lost a permission
     * after the page opened cannot change anything. A page that refuses the click tells the player and can close or
     * change the page.
     *
     * @param player the user who clicked
     * @param button the clicked button
     * @return {@code true} to let the click through. The default is {@code true}.
     */
    default boolean acceptsClick(PlayerReference player, Button button) {
        return true;
    }

    /**
     * Called each tick.
     *
     * @param tick the tick this call represents
     * @param player the user that sees this page
     * @param buttons the buttons object for this page
     * @return the buttons that this page now shows
     * @see Buttons
     */
    default Buttons onUpdate(long tick, PlayerReference player, Buttons buttons) {
        return buttons;
    }

    /**
     * Called before the page closes. If the page refuses, it opens again on the next tick with its items, or when the
     * player closes the page that this method opened, such as a question. The result has no effect if the page must
     * close: for {@link AtlantisUI#close}, a logout, a server stop, a teardown, the end credits, and the death of a
     * player with a draggable page. After a death and at the end credits, a page that this method opens at once does
     * not open.
     *
     * @param player the user that sees this page
     * @return whether to continue to close the page
     */
    default boolean onClose(PlayerReference player) {
        return true;
    }

    /**
     * Called once after the page closes for good. For a page that refused to close, it is called when the page is
     * dropped or closes later. It is not called when another page replaces the page.
     *
     * @param player the user that sees this page
     */
    default void afterClose(PlayerReference player) {}

    /**
     * Called when a draggable page changes, and once for the last time when its inventory ends, with {@code closed} set.
     * Atlantis does not give the items in the page back. Do it in the last call: take each item out of the inventory and
     * put it in the inventory of {@link PlayerReference#entity()}, which is valid then.
     *
     * @param player the user that sees this page
     * @param inventory the inventory of this page
     * @param closed {@code true} for the last call, when the page closes or another page replaces it
     */
    default void onChanged(PlayerReference player, AtlantisInventoryInternal inventory, boolean closed) {}

    /**
     * Opens the page for a player.
     *
     * @param player the user to show this page to
     */
    default void open(PlayerReference player) {
        AtlantisUI.open(player, this);
    }

    /**
     * Opens the page for a player.
     *
     * @param player the user to show this page to
     */
    default void open(Player player) {
        AtlantisUI.open(player, this);
    }
}
