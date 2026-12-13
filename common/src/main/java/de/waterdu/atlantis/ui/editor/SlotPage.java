package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

/**
 * Picks one slot of a menu, such as the index of a button. The page has the rows of that menu, and each slot is a
 * button. "Go Back" is in the player inventory area below the menu, so that every slot of the menu can be picked. A
 * click sets the slot and saves.
 *
 * <pre>{@code
 * AtlantisUI.open(player, new SlotPage("Back Button Slot", layout.field("backSlot"), 6, this));
 * }</pre>
 */
public final class SlotPage extends EditorPage {

    private final Binding<Integer> binding;
    private final int rows;

    /**
     * Creates a slot page.
     *
     * @param title the title of the page
     * @param binding the slot index
     * @param rows the number of rows of the menu that the slot is in, from 1 to 6
     * @param parent the page that "Go Back" opens, or {@code null} to close
     * @throws IllegalArgumentException if the value is not an {@code int}, or the rows are not from 1 to 6
     */
    public SlotPage(Object title, Binding<Integer> binding, int rows, @Nullable Page parent) {
        super(title, parent);
        this.binding = binding.require(Integer.class, "slot page");
        this.rows = SlotPage.checkRows(rows);
    }

    /**
     * Gets the number of rows: the rows of the menu.
     *
     * @return the rows of the menu
     */
    @Override
    protected int rows() {
        return this.rows;
    }

    /**
     * Gets the index of "Go Back": the middle of the first row of the player inventory area.
     *
     * @return the index below the menu
     */
    @Override
    protected int backIndex() {
        return this.rows * 9 + 4;
    }

    /**
     * Adds a button for each slot of the menu.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
        var current = this.binding.get();
        for (var slot = 0; slot < this.rows * 9; slot++) {
            var index = slot;
            buttons.collect(SlotPage.slotButton(index, current != null && current == index)
                    .sync()
                    .onClick(click -> {
                        this.binding.set(index);
                        this.refresh(click.player());
                    })
            );
        }
    }

    /**
     * Makes the button of a slot: a lime pane that glows when the slot is picked, else a gray pane.
     *
     * @param slot the slot index, which is also the index of the button
     * @param picked {@code true} if the slot is picked
     * @return the button builder
     */
    static Button.Builder slotButton(int slot, boolean picked) {
        return Button.builder()
                .name((picked ? "<green>" : "<gray>") + "Slot " + slot)
                .item(picked ? Blocks.LIME_STAINED_GLASS_PANE : Blocks.GRAY_STAINED_GLASS_PANE)
                .effect(picked)
                .index(slot);
    }

    /**
     * Checks the rows of a menu.
     *
     * @param rows the rows
     * @return the rows
     * @throws IllegalArgumentException if the rows are not from 1 to 6
     */
    static int checkRows(int rows) {
        if (rows < 1 || rows > 6) {
            throw new IllegalArgumentException("A menu has 1 to 6 rows, not " + rows);
        }

        return rows;
    }
}
