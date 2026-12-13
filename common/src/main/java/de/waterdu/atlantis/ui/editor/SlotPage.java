package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * Picks one slot of a menu, such as the index of a button. The page has the rows of that menu, and each slot is a
 * button. "Go Back" is in the player inventory area below the menu, so that every slot of the menu can be picked. A
 * click sets the slot and saves. With {@link #none(Integer)}, a "None" button next to "Go Back" sets a value for no
 * slot, such as {@code -1} for a button that the menu hides.
 *
 * <pre>{@code
 * AtlantisUI.open(player, new SlotPage("Back Button Slot", layout.field("backSlot"), 6, this).none(-1));
 * }</pre>
 */
public final class SlotPage extends EditorPage {

    private final Binding<Integer> binding;
    private final int rows;
    private boolean noneAllowed;
    private @Nullable Integer none;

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
     * Adds a "None" button next to "Go Back", which sets the value that stands for no slot. The button glows while the
     * value is set.
     *
     * @param value the value for no slot, such as {@code -1}, or {@code null} for a value that can be {@code null}
     * @return this page
     * @throws IllegalArgumentException if the value is {@code null} and the binding cannot be {@code null}
     */
    public SlotPage none(@Nullable Integer value) {
        if (value == null && !this.binding.isNullable()) {
            throw new IllegalArgumentException(this.binding.name() + " cannot be null, so give a number for no slot");
        }

        this.noneAllowed = true;
        this.none = value;
        return this;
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
     * Adds a button for each slot of the menu, and the "None" button if the page has one.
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
                    .onClick(click -> this.write(click.player(), index))
            );
        }

        if (this.noneAllowed) {
            var none = this.none;
            var picked = Objects.equals(current, none);
            buttons.collect(Button.builder()
                    .name((picked ? "<green>" : "<red>") + "None")
                    .loreLine("<gray>No slot")
                    .item(Blocks.BARRIER)
                    .effect(picked)
                    .index(this.rows * 9 + 2)
                    .sync()
                    .onClick(click -> this.write(click.player(), none))
            );
        }
    }

    /**
     * Sets the value, saves, and shows the page again.
     *
     * @param player the player
     * @param value the new value
     */
    private void write(PlayerReference player, @Nullable Integer value) {
        this.binding.set(value);
        this.refresh(player);
    }

    /**
     * Describes a slot for the lore of a field.
     *
     * @param value the slot, or {@code null}
     * @param rows the rows of the menu
     * @return {@code Slot <n>} for a slot of the menu, else {@code None}
     */
    static String describe(@Nullable Integer value, int rows) {
        return value == null || value < 0 || value >= rows * 9 ? "None" : "Slot " + value;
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
