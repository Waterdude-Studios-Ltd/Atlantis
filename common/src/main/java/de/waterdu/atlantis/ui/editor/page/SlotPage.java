package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Navigation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorFields;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.Tags;
import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Picks one slot of a menu, such as the index of a button. The page has the rows of that menu, and each slot is a
 * button. "Go Back" is on the navigation bar below the menu, as on every kit page, so every slot of the menu can be
 * picked. A click sets the slot and saves. With {@link #none(Integer)}, a "None" button at the start of the action row
 * sets a value for no slot, such as {@code -1} for a button that the menu hides.
 *
 * <pre>{@code
 * AtlantisUI.open(player, new SlotPage("Back Button Slot", layout.field("backSlot"), 6, this).none(-1));
 * }</pre>
 *
 * With {@link #bar()}, the page also shows the navigation bar of the menu, in the same place below the chest, and a
 * click there stores the column as {@link Navigation#barSlot(int)}. With {@link #choice}, the action row has more
 * values that are not slots, such as a value for the standard place of a button and one for a hidden button:
 *
 * <pre>{@code
 * fields.slot("Back", binding, rows).configure(page -> page.bar()
 *         .choice("Standard Place", "The place of the kit on the bar", Items.COMPASS, null)
 *         .choice("Hidden", "The menu has no button", Blocks.BARRIER, -1)
 * );
 * }</pre>
 *
 * With {@link #validator(Function)}, the page refuses a pick that the addon does not allow, such as a slot that another
 * button has, tells the player why, and keeps the old value.
 */
public final class SlotPage extends EditorPage {

    private static final int MAX_CHOICES = Navigation.COLUMNS - 1;
    private static final String NONE = "None";

    private final Binding<Integer> binding;
    private final int rows;
    private final List<Choice> choices = new ArrayList<>();
    private boolean bar;
    private @Nullable Function<@Nullable Integer, @Nullable Object> validator;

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
     * Adds a "None" button to the action row, which sets the value that stands for no slot. The button glows while the
     * value is set. A second call replaces the value of the first.
     *
     * @param value the value for no slot, such as {@code -1}, or {@code null} for a value that can be {@code null}
     * @return this page
     * @throws IllegalArgumentException if the value is {@code null} and the binding cannot be {@code null}
     */
    public SlotPage none(@Nullable Integer value) {
        this.checkValue(value);
        var none = new Choice(NONE, "No slot", Blocks.BARRIER, value, true);
        for (var i = 0; i < this.choices.size(); i++) {
            if (this.choices.get(i).none()) {
                this.choices.set(i, none);
                return this;
            }
        }

        return this.addChoice(none);
    }

    /**
     * Adds a button to the action row that sets a value that is not a slot, such as {@code null} for the standard place
     * of a button. The choices fill the action row from the left in the order of the calls, with "None" of
     * {@link #none(Integer)} in its place among them, and skip the middle column. The button glows while the value is
     * set, and the field of the page shows the name of the choice as its value.
     *
     * @param name the name of the choice, such as {@code "Standard Place"}
     * @param lore one line that says what the value does
     * @param item an {@code Item}, a {@code Block}, an {@code ItemStack}, a {@code ConfigurableItemStack} or an item ID
     * @param value the value, or {@code null} for a value that can be {@code null}
     * @return this page
     * @throws IllegalArgumentException if the value is {@code null} and the binding cannot be {@code null}, or the
     *     page has eight choices
     */
    public SlotPage choice(String name, String lore, Object item, @Nullable Integer value) {
        this.checkValue(value);
        return this.addChoice(new Choice(name, lore, item, value, false));
    }

    /**
     * Also shows the navigation bar of the menu, below the chest in the hotbar row, where a page with
     * {@link Navigation} has it. A click on a column stores {@link Navigation#barSlot(int)} of the column, a value
     * that is the same for each number of rows; the page that shows the button gets its index with
     * {@link Navigation#indexOf(int)}. "Go Back" of this page moves to the middle of the action row, because the bar is
     * the picture.
     *
     * @return this page
     */
    public SlotPage bar() {
        this.bar = true;
        return this;
    }

    /**
     * Sets the check of a pick: a slot, a bar slot or the value of a choice. A refused pick changes nothing, and the
     * player gets the message in chat. A pick of the current value is not checked.
     *
     * <pre>{@code
     * page.validator(slot -> layout.isTaken(slot, button) ? Tags.RED + "Another button is in that slot!" : null);
     * }</pre>
     *
     * @param validator gives an error message for a value that the page must refuse, or {@code null} for a valid value
     * @return this page
     */
    public SlotPage validator(@Nullable Function<@Nullable Integer, @Nullable Object> validator) {
        this.validator = validator;
        return this;
    }

    /**
     * Checks a value for no slot.
     *
     * @param value the value
     * @throws IllegalArgumentException if the value is {@code null} and the binding cannot be {@code null}
     */
    private void checkValue(@Nullable Integer value) {
        if (value == null && !this.binding.isNullable()) {
            throw new IllegalArgumentException(this.binding.name() + " cannot be null, so give a number for no slot");
        }
    }

    /**
     * Adds a choice.
     *
     * @param choice the choice
     * @return this page
     * @throws IllegalArgumentException if the page has eight choices
     */
    private SlotPage addChoice(Choice choice) {
        if (this.choices.size() >= MAX_CHOICES) {
            throw new IllegalArgumentException("A slot page has at most " + MAX_CHOICES + " choices");
        }

        this.choices.add(choice);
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
     * Gets the index of "Go Back": the middle of the navigation bar, or the middle of the action row with
     * {@link #bar()}.
     *
     * @return the index
     */
    @Override
    protected int backIndex() {
        return this.bar ? this.navigation().action(Navigation.BACK_COLUMN) : super.backIndex();
    }

    /**
     * Adds a button for each slot of the menu, for each column of its navigation bar with {@link #bar()}, and for each
     * choice.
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

        if (this.bar) {
            var navigation = this.navigation();
            for (var column = 0; column < Navigation.COLUMNS; column++) {
                var value = Navigation.barSlot(column);
                buttons.collect(SlotPage.barButton(column, current != null && current == value)
                        .index(navigation.bar(column))
                        .sync()
                        .onClick(click -> this.write(click.player(), value))
                );
            }
        }

        for (var i = 0; i < this.choices.size(); i++) {
            var choice = this.choices.get(i);
            var picked = Objects.equals(current, choice.value());
            var builder = Button.builder()
                    .name((picked ? Tags.GREEN : choice.none() ? Tags.RED : Tags.YELLOW) + choice.name())
                    .loreLine(Tags.GRAY + choice.lore())
                    .effect(picked)
                    .index(this.navigation().action(SlotPage.choiceColumn(i)))
                    .sync()
                    .onClick(click -> this.write(click.player(), choice.value()));
            buttons.collect(EditorFields.item(builder, choice.item()));
        }
    }

    /**
     * Describes the value of the page for the lore of its field: the name of a choice, a chest slot, or a column of the
     * navigation bar with {@link #bar()}.
     *
     * @return the value text with its color: white for a slot, gray for a choice or no slot
     */
    @ApiStatus.Internal
    public String describe() {
        var value = this.binding.get();
        for (var choice : this.choices) {
            if (Objects.equals(value, choice.value())) {
                return Tags.GRAY + choice.name();
            }
        }

        if (this.bar && value != null && Navigation.isBarSlot(value)) {
            return Tags.WHITE + "Bar Slot " + (value - Navigation.BAR_SLOTS);
        }

        var slot = SlotPage.describe(value, this.rows);
        return (slot.equals(NONE) ? Tags.GRAY : Tags.WHITE) + slot;
    }

    /**
     * Gets the column of the action row of a choice: from the left, without the middle column.
     *
     * @param position the position of the choice, from 0
     * @return the column
     */
    private static int choiceColumn(int position) {
        return position < Navigation.BACK_COLUMN ? position : position + 1;
    }

    /**
     * Sets the value, saves, and shows the page again. If the validator refuses the value, sends its message and keeps
     * the old value.
     *
     * @param player the player
     * @param value the new value
     */
    private void write(PlayerReference player, @Nullable Integer value) {
        var refusal = this.refusal(value);
        if (refusal != null) {
            player.send(refusal);
            return;
        }

        this.binding.set(value);
        this.refresh(player);
    }

    /**
     * Checks a pick with the validator.
     *
     * @param value the picked value
     * @return the message of the validator for a refused value, or {@code null} if the page takes the value
     */
    @Nullable Object refusal(@Nullable Integer value) {
        var validator = this.validator;
        if (validator == null || Objects.equals(value, this.binding.get())) {
            return null;
        }

        return validator.apply(value);
    }

    /**
     * Describes a slot for the lore of a field.
     *
     * @param value the slot, or {@code null}
     * @param rows the rows of the menu
     * @return {@code Slot <n>} for a slot of the menu, else {@code None}
     */
    static String describe(@Nullable Integer value, int rows) {
        return value == null || value < 0 || value >= rows * 9 ? NONE : "Slot " + value;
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
                .name((picked ? Tags.GREEN : Tags.GRAY) + "Slot " + slot)
                .item(picked ? Blocks.LIME_STAINED_GLASS_PANE : Blocks.GRAY_STAINED_GLASS_PANE)
                .effect(picked)
                .index(slot);
    }

    /**
     * Makes the button of a column of the navigation bar: a lime pane that glows when the column is picked, else a
     * light blue pane. The lore names the button of the kit whose standard place the column is.
     *
     * @param column the column, from 0 to 8
     * @param picked {@code true} if the column is picked
     * @return the button builder, without an index
     */
    private static Button.Builder barButton(int column, boolean picked) {
        var standard = switch (column) {
            case Navigation.PREVIOUS_PAGE_COLUMN -> "\n" + Tags.DARK_GRAY + "The place of Previous Page";
            case Navigation.BACK_COLUMN -> "\n" + Tags.DARK_GRAY + "The place of Go Back";
            case Navigation.NEXT_PAGE_COLUMN -> "\n" + Tags.DARK_GRAY + "The place of Next Page";
            default -> "";
        };
        return Button.builder()
                .name((picked ? Tags.GREEN : Tags.AQUA) + "Bar Slot " + column)
                .loreLines(Tags.GRAY + "Navigation bar" + standard)
                .item(picked ? Blocks.LIME_STAINED_GLASS_PANE : Blocks.LIGHT_BLUE_STAINED_GLASS_PANE)
                .effect(picked);
    }

    /**
     * Checks the rows of a menu.
     *
     * @param rows the rows
     * @return the rows
     * @throws IllegalArgumentException if the rows are not from 1 to 6
     */
    @ApiStatus.Internal
    public static int checkRows(int rows) {
        if (rows < 1 || rows > 6) {
            throw new IllegalArgumentException("A menu has 1 to 6 rows, not " + rows);
        }

        return rows;
    }

    /**
     * A value of the action row that is not a slot.
     *
     * @param name the name of the choice
     * @param lore one line that says what the value does
     * @param item the item of the button
     * @param value the value
     * @param none {@code true} for the choice of {@link #none(Integer)}, whose name is red while it is not set
     */
    private record Choice(String name, String lore, Object item, @Nullable Integer value, boolean none) {}
}
