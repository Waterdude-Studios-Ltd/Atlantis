package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.Tags;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Picks several slots of a menu, such as the slots that a list fills. The page has the rows of that menu, and a click
 * on a slot adds it to the list or removes it. The list is kept in order of the slots, and cannot have fewer slots than
 * the minimum. The count is at the start of the action row and "Go Back" on the navigation bar, both below the menu.
 * Each change saves at once.
 *
 * <pre>{@code
 * AtlantisUI.open(player, new SlotListPage("Gym Slots", layout.field("slots"), 6, 1, this));
 * }</pre>
 */
public final class SlotListPage extends EditorPage {

    private final Binding<List<Integer>> binding;
    private final int rows;
    private final int minimum;

    /**
     * Creates a slot list page.
     *
     * @param title the title of the page
     * @param binding the list of slot indexes
     * @param rows the number of rows of the menu that the slots are in, from 1 to 6
     * @param minimum the lowest number of slots in the list
     * @param parent the page that "Go Back" opens, or {@code null} to close
     * @throws IllegalArgumentException if the value is not a list, or the rows are not from 1 to 6
     */
    public SlotListPage(Object title, Binding<List<Integer>> binding, int rows, int minimum, @Nullable Page parent) {
        super(title, parent);
        this.binding = binding.require(List.class, "slot list page");
        this.rows = SlotPage.checkRows(rows);
        this.minimum = Math.max(0, minimum);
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
     * Adds a button for each slot of the menu, and the count.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
        var current = this.current();
        for (var slot = 0; slot < this.rows * 9; slot++) {
            var index = slot;
            buttons.collect(SlotPage.slotButton(index, current.contains(index))
                    .sync()
                    .onClick(click -> {
                        var changed = SlotListPage.toggle(this.current(), index, this.minimum);
                        if (changed == null) {
                            click.player().send(Tags.RED + "Keep at least " + this.minimum + (this.minimum == 1 ? " slot!" : " slots!"));
                            return;
                        }

                        this.binding.set(changed);
                        this.refresh(click.player());
                    })
            );
        }

        buttons.collect(Button.builder()
                .name(Tags.YELLOW + current.size() + (current.size() == 1 ? " Slot" : " Slots"))
                .doIf(this.minimum > 0, builder -> builder.loreLine(Tags.GRAY + "At least " + this.minimum))
                .item(Items.PAPER)
                .index(this.navigation().action(0))
        );
    }

    /**
     * Gets the current list.
     *
     * @return the list, or an empty list for {@code null}
     */
    private List<Integer> current() {
        var value = this.binding.get();
        return value == null ? List.of() : value;
    }

    /**
     * Adds a slot to a list, or removes it.
     *
     * @param slots the list
     * @param slot the slot
     * @param minimum the lowest number of slots
     * @return a new sorted list, or {@code null} if the removal would leave fewer slots than the minimum
     */
    static @Nullable List<Integer> toggle(List<Integer> slots, int slot, int minimum) {
        var changed = new ArrayList<>(slots);
        if (changed.contains(slot)) {
            if (changed.size() <= minimum) {
                return null;
            }

            changed.remove(Integer.valueOf(slot));
        } else {
            changed.add(slot);
        }

        changed.sort(null);
        return changed;
    }
}
