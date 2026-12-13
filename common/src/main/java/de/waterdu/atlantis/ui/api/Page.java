package de.waterdu.atlantis.ui.api;

import de.waterdu.atlantis.ui.internal.AtlantisInventoryInternal;
import de.waterdu.atlantis.ui.internal.Buttons;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Interface for creating {@link AtlantisUI} pages.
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
     * a button, such as the canvas of the decoration editor.
     *
     * @param player the user that sees this page
     * @param index the index of the clicked slot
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
     * Called before the page closes.
     *
     * @param player the user that sees this page
     * @return whether to continue to close the page
     */
    default boolean onClose(PlayerReference player) {
        return true;
    }

    /**
     * Called after the page closes.
     *
     * @param player the user that sees this page
     */
    default void afterClose(PlayerReference player) {}

    /**
     * Called when a draggable page changes.
     *
     * @param player the user that sees this page
     * @param inventory the inventory of this page
     * @param closed whether the page closure caused this change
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
