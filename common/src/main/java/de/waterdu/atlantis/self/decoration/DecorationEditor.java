package de.waterdu.atlantis.self.decoration;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.ui.api.button.Decorations;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.ui.internal.Buttons;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.text.Text;
import net.minecraft.world.item.ItemStack;

/**
 * Edits the decorations of a page. A left click paints the brush item into a slot, a middle click or the drop key
 * clears the slot, and a right click opens the {@link DecorationPalette}.
 */
public final class DecorationEditor implements Page {

    private static final int TITLES = 4;

    final Class<? extends Page> clazz;
    final String name;
    final ItemStack brush;
    volatile int title;
    final Decorations decorations;
    volatile int ticker;

    /**
     * Creates an editor with an empty brush. If the page has no decorations yet, it creates, puts and saves new
     * ones.
     *
     * @param clazz the page class to decorate
     */
    public DecorationEditor(Class<? extends Page> clazz) {
        this.clazz = clazz;
        this.name = clazz.getSimpleName();
        this.brush = ItemStack.EMPTY;
        this.title = 0;
        var decorations = AtlantisData.decorations(clazz);
        if (decorations == null) {
            decorations = new Decorations(clazz.getName());
            Atlantis.CONFIG.put(Decorations.class, decorations);
            decorations.save();
        }

        this.decorations = decorations;
        this.ticker = 0;
    }

    /**
     * Creates an editor with the given state.
     *
     * @param clazz the page class to decorate
     * @param name the name to show in the title
     * @param brush the item to paint, or {@link ItemStack#EMPTY} to clear slots
     * @param title the index of the title to show. Values above {@code 3} become {@code 0}.
     * @param decorations the decorations to edit
     * @param ticker the number of updates since the title changed
     */
    public DecorationEditor(Class<? extends Page> clazz, String name, ItemStack brush, int title, Decorations decorations, int ticker) {
        this.clazz = clazz;
        this.name = name;
        this.brush = brush;
        this.title = title > 3 ? 0 : title;
        this.decorations = decorations;
        this.ticker = ticker;
    }

    /**
     * Adds the current decorations as buttons.
     *
     * @param player the player that views the page
     * @param buttons the collector for the buttons
     */
    @Override
    public void addButtons(PlayerReference player, ButtonCollector buttons) {
        buttons.collect(this.decorations.buttons());
    }

    /**
     * Gets the options of the editor. It uses the rows and form factor that the decorated page last opened with,
     * and hides the inventory.
     *
     * @param player the player that views the page
     * @return the page options
     */
    @Override
    public PageOptions options(PlayerReference player) {
        var formFactor = Atlantis.listeners().formFactor(this.clazz);
        return PageOptions.builder()
                .inventoryHidden(true)
                .rows(formFactor.getA())
                .formFactor(formFactor.getB())
                .title(this.getTitle())
                .build();
    }

    /**
     * Opens the palette on a right click in a slot. On other clicks in a slot, it paints the brush into the slot, or clears
     * the slot if the brush is empty, the click is a middle click, or the player pressed the drop key. Then it shows
     * the editor again, if it is still open.
     *
     * @param player the player that clicked
     * @param index the index of the clicked slot. A click outside the screen has a negative index, and does
     *     nothing.
     * @param click the click
     */
    @Override
    public void onButtonClick(PlayerReference player, int index, Click click) {
        if (index < 0) {
            return;
        }

        if (click.button() == Click.Button.RIGHT) {
            new DecorationPalette(this).open(player);
        } else {
            if (this.brush.isEmpty() || click.button() == Click.Button.MIDDLE || click.style().isThrow()) {
                this.decorations.decorations().remove(index);
            } else {
                this.decorations.decorations().put(index, ConfigurableItemStack.of(this.brush.getItem()));
            }

            this.decorations.setChanged();
            AtlantisUI.refresh(player, this);
        }
    }

    /**
     * Counts the updates. After more than 45 updates, it sends the next title, if the editor is still open.
     *
     * @param tick the current tick
     * @param player the player that views the page
     * @param buttons the current buttons
     * @return the buttons, unchanged
     */
    @Override
    public Buttons onUpdate(long tick, PlayerReference player, Buttons buttons) {
        this.ticker++;
        if (this.ticker > 45) {
            this.ticker = 0;
            this.title = (this.title + 1) % TITLES;
            AtlantisUI.withPage(player, buttons, menu -> AtlantisUI.setTitle(menu, this.getTitle()));
        }

        return buttons;
    }

    /**
     * Checks the permission again, because the player can lose it while the editor is open.
     *
     * @param player the player that clicked
     * @param button the clicked button
     * @return {@code true} if the player may still edit decorations
     */
    @Override
    public boolean acceptsClick(PlayerReference player, Button button) {
        return DecorationEditor.mayEdit(player);
    }

    /**
     * Checks if the player may edit decorations, with the permission of {@code /atlantis decorate}. If not, it tells the
     * player and closes the page. The palette uses it too.
     *
     * @param player the player that clicked
     * @return {@code true} if the player has the permission
     */
    static boolean mayEdit(PlayerReference player) {
        if (player.permission("atlantis.command.decorate", PermissionDefault.GAMEMASTER)) {
            return true;
        }

        player.send(Strings.Editor.NoPermissionToChange.warning());
        AtlantisUI.close(player);
        return false;
    }

    /**
     * Saves the decorations, marks them as changed and maps the decorations again.
     *
     * @param player the player that closed the page
     */
    @Override
    public void afterClose(PlayerReference player) {
        this.decorations.save();
        this.decorations.setChanged();
        AtlantisData.mapDecorations();
    }

    /**
     * Gets the title for the current title index: the page name, the brush, or one of two usage hints.
     *
     * @return the title
     */
    private Text getTitle() {
        if (this.title == 0) {
            return Text.of("Editing: " + this.name);
        } else if (this.title == 1) {
            return Text.of("Brush: " + (this.brush.isEmpty() ? "Clear" : this.brush.getItem().getName(this.brush).getString()));
        } else if (this.title == 2) {
            return Text.of("Right click to change brush");
        } else {
            return Text.of("Q or middle click to clear");
        }
    }
}
