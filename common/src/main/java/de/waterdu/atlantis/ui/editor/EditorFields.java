package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.page.ChoicePage;
import de.waterdu.atlantis.ui.editor.page.ColorPage;
import de.waterdu.atlantis.ui.editor.page.ItemPage;
import de.waterdu.atlantis.ui.editor.page.LocationPage;
import de.waterdu.atlantis.ui.editor.page.NumberPage;
import de.waterdu.atlantis.ui.editor.page.Numbers;
import de.waterdu.atlantis.ui.editor.page.SettingsPage;
import de.waterdu.atlantis.ui.editor.page.SlotListPage;
import de.waterdu.atlantis.ui.editor.page.SlotPage;
import de.waterdu.atlantis.ui.editor.page.TextPage;
import de.waterdu.atlantis.ui.editor.page.Unit;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.text.Colors;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Receives the settings of a {@link SettingsPage}, one line for each. Each method adds a button that shows the name
 * and the current value, and returns a {@link Field} for more options. A click on the button opens the kit page that
 * edits the value, with the name as its title and the settings page as its parent. A toggle changes at once.
 *
 * <p>Each button has the same form: the name in yellow, then the value, then the line of {@link Field#lore} that
 * says what the setting does, if it has one. A value that is set is white, a value that is not set is gray, and a
 * toggle is green or red. Each kind of setting has its own item, which {@link Field#icon} changes.
 *
 * <p>Each method checks the type of the binding, so a binding of the wrong type fails when the page builds.
 */
public final class EditorFields {

    private static final Object GAP = new Object();
    private static final Object ROW = new Object();
    private static final int SUMMARY_LINES = 4;
    private static final int SUMMARY_WIDTH = 32;

    private final SettingsPage page;
    private final PlayerReference player;
    private final List<Object> entries = new ArrayList<>();

    /**
     * Creates the fields of one build of a settings page.
     *
     * @param page the settings page
     * @param player the player who views the page
     */
    @ApiStatus.Internal
    public EditorFields(SettingsPage page, PlayerReference player) {
        this.page = page;
        this.player = player;
    }

    /**
     * Adds a number. The button opens a {@link NumberPage}.
     *
     * @param name the name of the setting
     * @param binding the number
     * @return the field, for the steps, bounds and unit of the number
     * @throws IllegalArgumentException if the value is not a number
     */
    @SuppressWarnings("unchecked")
    public NumberField number(Object name, Binding<? extends Number> binding) {
        if (!Numbers.isNumber(binding.type())) {
            throw new IllegalArgumentException("A number field needs a number, but " + binding.name() + " is " + binding.type().getSimpleName());
        }

        return this.add(new NumberField(name, binding, () -> new NumberPage<>(name, (Binding<Number>) binding, this.page)));
    }

    /**
     * Adds a {@code boolean}. A click sets the opposite value and saves.
     *
     * @param name the name of the setting
     * @param binding the value
     * @return the field
     * @throws IllegalArgumentException if the value is not a {@code boolean}
     */
    public Field<Page> toggle(Object name, Binding<Boolean> binding) {
        binding.require(Boolean.class, "toggle");
        return this.add(new Field<>(name, () -> EditorButtons.yesNo(binding), (index, value) -> EditorButtons.toggle(name, value, binding, index, this.page), null));
    }

    /**
     * Adds a {@link String} or a {@link de.waterdu.atlantis.util.text.Text}. The button opens a {@link TextPage}.
     *
     * @param name the name of the setting
     * @param binding the text
     * @return the field
     * @throws IllegalArgumentException if the value is not text
     */
    public Field<TextPage> text(Object name, Binding<?> binding) {
        TextPage.check(binding);
        return this.add(new Field<>(name, () -> {
            var raw = TextPage.raw(binding.get());
            return raw.isEmpty() ? Tags.GRAY + "Empty" : Tags.WHITE + raw;
        }, EditorFields.setting(name, Blocks.PURPLE_STAINED_GLASS_PANE), () -> new TextPage(name, binding, this.page)));
    }

    /**
     * Adds a color tag or a {@link DyeColor}. The button shows the color and opens a {@link ColorPage}.
     *
     * @param name the name of the setting
     * @param binding the color
     * @return the field
     * @throws IllegalArgumentException if the value is not a {@link String} or a {@link DyeColor}
     */
    public Field<ColorPage> color(Object name, Binding<?> binding) {
        ColorPage.check(binding);
        return this.add(new Field<>(name, () -> {
            var value = binding.get();
            if (value instanceof DyeColor dye) {
                return Tags.hex(dye.getTextColor()) + Colors.friendlyName(dye);
            }

            var tag = value == null ? Tags.WHITE : value.toString();
            return tag + Colors.friendlyName(tag);
        }, (index, value) -> {
            var color = binding.get();
            var item = color instanceof DyeColor dye ? Colors.pane(dye) : Colors.wool(color == null ? Tags.WHITE : color.toString());
            return EditorButtons.setting(name, value, item, index);
        }, () -> new ColorPage(name, binding, this.page)));
    }

    /**
     * Adds a {@link ConfigurableItemStack}. The button shows the item and opens an {@link ItemPage}.
     *
     * @param name the name of the setting
     * @param binding the item
     * @return the field
     * @throws IllegalArgumentException if the value is not a {@link ConfigurableItemStack}
     */
    public Field<ItemPage> item(Object name, Binding<ConfigurableItemStack> binding) {
        binding.require(ConfigurableItemStack.class, "item field");
        return this.add(new Field<>(name, () -> {
            var value = binding.get();
            return value == null || value.stack().isEmpty() ? Tags.GRAY + "None" : Tags.WHITE + TextUtils.escape(value.originalString());
        }, (index, value) -> {
            var item = binding.get();
            return EditorButtons.setting(name, value, item == null || item.stack().isEmpty() ? Blocks.BARRIER : item, index);
        }, () -> new ItemPage(name, binding, this.page)));
    }

    /**
     * Adds a slot of a menu. The button opens a {@link SlotPage}, and shows "None" for a value outside the menu. For a
     * value that stands for no slot, add {@code .configure(page -> page.none(-1))}. With
     * {@code .configure(page -> page.bar().choice(...))}, the page also offers the navigation bar of the menu and
     * values of the addon, and the button shows a bar slot or the name of a choice. With
     * {@code .configure(page -> page.validator(slot -> ...))}, the page refuses a pick with a message and keeps the old
     * value.
     *
     * @param name the name of the setting
     * @param binding the slot index
     * @param rows the rows of the menu that the slot is in
     * @return the field
     * @throws IllegalArgumentException if the value is not an {@code int}, or the rows are not from 1 to 6
     */
    public Field<SlotPage> slot(Object name, Binding<Integer> binding, int rows) {
        binding.require(Integer.class, "slot field");
        SlotPage.checkRows(rows);
        return this.add(new Field<>(name, () -> null, EditorFields.setting(name, Blocks.YELLOW_STAINED_GLASS_PANE), () -> new SlotPage(name, binding, rows, this.page)) {
            @Override
            @Nullable String kitValue() {
                var page = this.configuredPage();
                return page == null ? null : page.describe();
            }
        });
    }

    /**
     * Adds a list of slots of a menu. The button opens a {@link SlotListPage}.
     *
     * @param name the name of the setting
     * @param binding the list of slot indexes
     * @param rows the rows of the menu that the slots are in
     * @param minimum the lowest number of slots
     * @return the field
     * @throws IllegalArgumentException if the value is not a list, or the rows are not from 1 to 6
     */
    public Field<SlotListPage> slots(Object name, Binding<List<Integer>> binding, int rows, int minimum) {
        binding.require(List.class, "slot list field");
        SlotPage.checkRows(rows);
        return this.add(new Field<>(name, () -> {
            var value = binding.get();
            var count = value == null ? 0 : value.size();
            return (count == 0 ? Tags.GRAY : Tags.WHITE) + count + (count == 1 ? " slot" : " slots");
        }, EditorFields.setting(name, Blocks.YELLOW_STAINED_GLASS_PANE), () -> new SlotListPage(name, binding, rows, minimum, this.page)));
    }

    /**
     * Adds a {@link de.waterdu.atlantis.util.level.LevelPosition} or a
     * {@link de.waterdu.atlantis.util.level.LocalPosition}. The button opens a {@link LocationPage}.
     *
     * @param name the name of the setting
     * @param binding the location
     * @return the field. Make the location clearable with {@code .configure(LocationPage::clearable)}.
     * @throws IllegalArgumentException if the value is not a location
     */
    public Field<LocationPage> location(Object name, Binding<?> binding) {
        LocationPage.check(binding);
        return this.add(new Field<>(name, () -> String.join("\n", LocationPage.describe(binding.get())),
                EditorFields.setting(name, Blocks.CYAN_STAINED_GLASS_PANE), () -> new LocationPage(name, binding, this.page)));
    }

    /**
     * Adds one value of a list. The button opens a {@link ChoicePage}.
     *
     * @param name the name of the setting
     * @param binding the value
     * @param values the values to pick from
     * @param label gives the name of a value, as text
     * @param <T> the type of the values
     * @return the field
     */
    public <T> Field<ChoicePage<T>> choice(Object name, Binding<T> binding, List<? extends T> values, Function<? super T, ?> label) {
        var copy = new ArrayList<T>(values);
        return this.add(new Field<>(name, () -> Tags.WHITE + TextUtils.asString(label.apply(binding.get())),
                EditorFields.setting(name, Blocks.LIGHT_BLUE_STAINED_GLASS_PANE), () -> new ChoicePage<>(name, binding, copy, label, this.page)));
    }

    /**
     * Adds a constant of an enum. The button opens a {@link ChoicePage} of all constants, named with
     * {@link ChoicePage#label(Enum)}.
     *
     * @param name the name of the setting
     * @param binding the value, of an enum type
     * @return the field
     * @throws IllegalArgumentException if the value is not of an enum type
     */
    @SuppressWarnings("unchecked")
    public Field<ChoicePage<Enum<?>>> choice(Object name, Binding<? extends Enum<?>> binding) {
        return this.choice(name, (Binding<Enum<?>>) binding, ChoicePage.constants(binding), value -> value == null ? "None" : ChoicePage.label(value));
    }

    /**
     * Adds a button that opens another page, such as the editor of a list. For a part of the settings, use
     * {@link #group}. Give a short state of the page, such as the number of entries of a list, with
     * {@link Field#value(Object)}.
     *
     * @param name the name of the button
     * @param page makes the page when the button is clicked. Give it the settings page as its parent.
     * @return the field
     */
    public Field<Page> page(Object name, Supplier<? extends Page> page) {
        return this.add(new Field<Page>(name, null, EditorFields.setting(name, Blocks.MAGENTA_STAINED_GLASS_PANE), page));
    }

    /**
     * Adds a button of your own in the next slot. The page sets its index and its page. A click keeps the page of the
     * settings first, as the other fields do, so a page that the button opens with the settings as its parent returns
     * to the same page of the settings.
     *
     * @param button the button
     * @return the field
     */
    public Field<Page> button(Button.Builder button) {
        return this.add(new Field<>(null, null, (index, value) -> button.index(index), null));
    }

    /**
     * Adds a gray button for a setting that the installed Pokémon mod does not support, so that the settings after it
     * do not move.
     *
     * @param name the name of the setting
     * @return the field
     */
    public Field<Page> unsupported(Object name) {
        return this.add(new Field<>(name, null, (index, value) -> EditorButtons.unsupported(name, index), null));
    }

    /**
     * Adds a group: a set of settings that opens as a settings page of its own, with this page as its parent. Use
     * groups to keep a page at about a dozen settings: one group for each thing that an admin wants to do, such as
     * "Battle", "Entry" or "Badge".
     *
     * <pre>{@code
     * fields.group("Battle", (page, battle) -> {
     *     battle.number("Level Cap", options.field("levelCap")).min(1);
     *     battle.toggle("Maximize PP", options.field("maxPp"));
     *     battle.page("Rules", () -> new RulesEditor(data, page));
     * }).icon(Items.IRON_SWORD);
     * }</pre>
     *
     * <ul>
     *     <li>The button of the group shows the values of its first four settings, and how many more it has. Change
     *     it with {@link Field#value(Object)}.</li>
     *     <li>The group page has the rows that its settings need, the same "Go Back", gates and saves as any settings
     *     page, and the path to it as its title. Groups can be in groups.</li>
     *     <li>{@link Field#requires} on the group covers every setting in it.</li>
     *     <li>A group with only one setting that the player may see shows that setting in its place. A group whose
     *     settings the player may not see shows a "No Permission" barrier. A group without settings does not show and
     *     takes no slot.</li>
     * </ul>
     *
     * @param name the name of the group, which is also the title of its page
     * @param fields adds the settings of the group. It runs at each build of this page, to show the values, and at
     *     each build of the group page. It gets the page that is the parent of the pages that the settings open:
     *     give that page, not this one, to a page of your own.
     * @return the field of the group
     */
    public Field<SettingsPage> group(Object name, BiConsumer<? super SettingsPage, ? super EditorFields> fields) {
        var inner = new EditorFields(this.page, this.player);
        fields.accept(this.page, inner);
        return this.add(new Group(name, inner, () -> SettingsPage.of(name, this.page, EditorFields.rows(inner.layout().size()), fields)));
    }

    /**
     * Leaves the next slot empty.
     */
    public void gap() {
        this.entries.add(GAP);
    }

    /**
     * Starts a new row: the next setting goes to the first slot of the next row. At the start of a row, it does
     * nothing.
     */
    public void newRow() {
        this.entries.add(ROW);
    }

    /**
     * Puts settings in a row of their own, such as the settings of one side of a battle. The row starts at the start
     * of a row, and the setting after it starts a new row. More than nine settings take more than one row.
     *
     * <pre>{@code
     * fields.row(row -> {
     *     row.page("Start Commands", () -> ...);
     *     row.page("Victory Commands", () -> ...);
     * });
     * }</pre>
     *
     * @param fields adds the settings of the row to the fields that it gets, which are these fields
     */
    public void row(Consumer<? super EditorFields> fields) {
        this.newRow();
        fields.accept(this);
        this.newRow();
    }

    /**
     * Gets the player who views the page.
     *
     * @return the player
     */
    public PlayerReference player() {
        return this.player;
    }

    /**
     * Adds a field.
     *
     * @param field the field
     * @param <F> the type of the field
     * @return the field
     */
    private <F extends Field<?>> F add(F field) {
        this.entries.add(field);
        return field;
    }

    /**
     * Puts the buttons of the fields on the pages of group 0.
     *
     * @param buttons the collector that receives the buttons
     * @param perPage the number of slots for fields on one page, a multiple of 9
     * @return the number of pages
     */
    @ApiStatus.Internal
    public int collect(ButtonCollector buttons, int perPage) {
        var layout = this.layout();
        for (var placed : layout.fields()) {
            buttons.collect(placed.field().build(this.page, this.player, placed.slot() % perPage, List.of()).page(placed.slot() / perPage));
        }

        return EditorButtons.pages(layout.size(), perPage);
    }

    /**
     * Gives each field that shows its slot, counted over all pages: in order, with the gaps and the row starts.
     *
     * @return the layout
     */
    Layout layout() {
        List<Placed> placed = new ArrayList<>();
        var slot = 0;
        for (var entry : this.entries) {
            if (entry == GAP) {
                slot++;
            } else if (entry == ROW) {
                slot = (slot + 8) / 9 * 9;
            } else if (entry instanceof Field<?> field && field.state(this.player) != State.HIDDEN) {
                placed.add(new Placed(field, slot));
                slot++;
            }
        }

        return new Layout(placed, slot);
    }

    /**
     * Gets the fields that show and that the player may use.
     *
     * @return the fields, in order
     */
    private List<Field<?>> shown() {
        return this.layout().fields().stream()
                .map(Placed::field)
                .filter(field -> field.state(this.player) == State.SHOWN)
                .toList();
    }

    /**
     * Makes the summary of a group from these fields: the names and values of the first fields with a value, then
     * the number of the other fields.
     *
     * @return the lines of the summary, or {@code null} if no field shows
     */
    @Nullable String summary() {
        var shown = this.shown();
        if (shown.isEmpty()) {
            return null;
        }

        List<String> lines = new ArrayList<>();
        for (var field : shown) {
            var name = field.name();
            var value = field.shownValue();
            if (lines.size() < SUMMARY_LINES && name != null && value != null) {
                lines.add(Tags.GRAY + TextUtils.escape(TextUtils.plain(name)) + ": " + EditorFields.shortValue(value));
            }
        }

        if (lines.isEmpty()) {
            return Tags.WHITE + shown.size() + (shown.size() == 1 ? " setting" : " settings");
        }

        var more = shown.size() - lines.size();
        if (more > 0) {
            lines.add(Tags.DARK_GRAY + "+" + more + " more");
        }

        return String.join("\n", lines);
    }

    /**
     * Counts the fields of this page and of each group page under it, as the player sees them.
     *
     * @param title the plain title path of this page
     * @param counts receives the number of fields for each title path
     */
    @ApiStatus.Internal
    public void count(String title, Map<String, Integer> counts) {
        var layout = this.layout();
        counts.merge(title, layout.fields().size(), Math::max);
        for (var placed : layout.fields()) {
            this.countGroup(placed.field(), title, counts);
        }
    }

    /**
     * Counts the fields of the page of a group, if the field is a group that opens a page.
     *
     * @param field the field
     * @param title the plain title path of the page that shows the field
     * @param counts receives the number of fields for each title path
     */
    private void countGroup(Field<?> field, String title, Map<String, Integer> counts) {
        if (!(field instanceof Group group) || group.state(this.player) != State.SHOWN) {
            return;
        }

        var shown = group.inner.shown();
        if (shown.size() == 1) {
            this.countGroup(shown.getFirst(), title, counts);
        } else {
            group.inner.count(title + " > " + TextUtils.plain(Objects.requireNonNull(group.name())), counts);
        }
    }

    /**
     * Shortens a value text to its first line, and to plain text if it is long.
     *
     * @param value the value text with its color
     * @return the value text for one line of a summary
     */
    private static String shortValue(String value) {
        var line = value.split("\n", 2)[0];
        var plain = TextUtils.plain(line);
        if (plain.length() <= SUMMARY_WIDTH) {
            return line;
        }

        return Tags.WHITE + TextUtils.escape(plain.substring(0, SUMMARY_WIDTH - 1).stripTrailing()) + "…";
    }

    /**
     * Gets the rows of a settings page for the slots of its fields.
     *
     * @param slots the slots that the fields need
     * @return one row for each nine slots, from 1 to 6. The buttons of the page are below the chest.
     */
    @ApiStatus.Internal
    public static int rows(int slots) {
        return Math.clamp((slots + 8) / 9, 1, 6);
    }

    /**
     * Makes the display of a setting with a fixed item.
     *
     * @param name the name of the setting
     * @param item the item
     * @return the display
     */
    private static Display setting(Object name, Object item) {
        return (index, value) -> EditorButtons.setting(name, value, item, index);
    }

    /**
     * Sets the item of a button from an item of any kind.
     *
     * @param builder the button
     * @param item an {@link Item}, a {@link Block}, another {@link ItemLike}, an {@link ItemStack}, a
     *     {@link ConfigurableItemStack} or an item ID
     * @return the button
     * @throws IllegalArgumentException for any other object
     */
    @ApiStatus.Internal
    public static Button.Builder item(Button.Builder builder, Object item) {
        return switch (item) {
            case Item value -> builder.item(value);
            case Block value -> builder.item(value);
            case ItemLike value -> builder.item(value.asItem());
            case ItemStack value -> builder.item(value);
            case ConfigurableItemStack value -> builder.item(value);
            case String value -> builder.item(value);
            default -> throw new IllegalArgumentException(item.getClass().getName() + " is not an item");
        };
    }

    /**
     * One setting of a settings page: its button, and the page that a click opens.
     *
     * @param <P> the type of the page that a click opens
     */
    public static class Field<P extends Page> {

        private final @Nullable Object name;
        private final @Nullable Supplier<@Nullable String> value;
        private final Display display;
        private final @Nullable Supplier<? extends P> opener;
        private final List<Consumer<Button.Builder>> changes = new ArrayList<>();
        private final List<Consumer<? super P>> options = new ArrayList<>();
        private final List<Map.Entry<String, PermissionDefault>> gates = new ArrayList<>();
        private @Nullable Object shownValue;

        /**
         * Creates a field.
         *
         * @param name the name of the setting, or {@code null} for a button of the addon
         * @param value gives the value text, or {@code null} for a field without a value
         * @param display makes the button for an index and the value text
         * @param opener makes the page that a click opens, or {@code null} if the button has its own click action
         */
        Field(@Nullable Object name, @Nullable Supplier<@Nullable String> value, Display display, @Nullable Supplier<? extends P> opener) {
            this.name = name;
            this.value = value;
            this.display = display;
            this.opener = opener;
        }

        /**
         * Adds a line of lore after the value. Use it for one short line that says what the setting does, in
         * {@link Tags#DARK_GRAY}, such as {@code Tags.DARK_GRAY + "0 = none"}.
         *
         * @param line the line. A {@code \n} starts a new line.
         * @return this field
         */
        public Field<P> lore(Object line) {
            this.changes.add(builder -> builder.loreLines(line));
            return this;
        }

        /**
         * Sets the value text that the button shows in place of the value of the kit, such as the number of entries of
         * a list for {@link #page}. Give it its color: white for a value that is set, gray for one that is not.
         *
         * @param value the value text. A {@code \n} starts a new line.
         * @return this field
         */
        public Field<P> value(Object value) {
            this.shownValue = value;
            return this;
        }

        /**
         * Sets the item of the button in place of the item of its kind.
         *
         * @param item an {@code Item}, a {@code Block}, an {@code ItemStack}, a {@code ConfigurableItemStack} or an
         *     item ID
         * @return this field
         * @throws IllegalArgumentException when the page builds, for any other object
         */
        public Field<P> icon(Object item) {
            this.changes.add(builder -> EditorFields.item(builder, item));
            return this;
        }

        /**
         * Changes the button, for example its item.
         *
         * @param change changes the button builder
         * @return this field
         */
        public Field<P> button(Consumer<Button.Builder> change) {
            this.changes.add(change);
            return this;
        }

        /**
         * Sets options of the page that a click opens, such as {@code .configure(TextPage::clearable)}.
         *
         * @param options sets the options of the new page
         * @return this field
         */
        public Field<P> configure(Consumer<? super P> options) {
            this.options.add(options);
            return this;
        }

        /**
         * Adds a permission gate. A player without the node sees a "No Permission" barrier in the slot of the field,
         * checked at each build, and each click on the field checks the gate again. The page that the field opens
         * gets the same gate. Give the node as a constant, so that the permission manifest of the addon lists it.
         *
         * @param node the permission node
         * @param fallback the default of the node
         * @return this field
         */
        public Field<P> requires(String node, PermissionDefault fallback) {
            this.gates.add(Map.entry(node, fallback));
            return this;
        }

        /**
         * Checks the gates of the field.
         *
         * @param player the player
         * @return {@code true} if the player passes each gate
         */
        final boolean isAllowed(PlayerReference player) {
            for (var gate : this.gates) {
                if (!player.permission(gate.getKey(), gate.getValue())) {
                    return false;
                }
            }

            return true;
        }

        /**
         * Gets how the field shows to a player.
         *
         * @param player the player
         * @return {@link State#DENIED} if the player fails a gate, else {@link State#SHOWN}
         */
        State state(PlayerReference player) {
            return this.isAllowed(player) ? State.SHOWN : State.DENIED;
        }

        /**
         * Makes the button of the field. The page checks the gates of the field and the inherited gates again at each
         * click on the button ({@link EditorPage#acceptsClick}).
         *
         * @param page the settings page
         * @param player the player who views the page
         * @param index the index of the button
         * @param inherited the gates of the groups that the field shows in place of, which the page that it opens
         *     gets too
         * @return the button builder
         */
        Button.Builder build(SettingsPage page, PlayerReference player, int index, List<Map.Entry<String, PermissionDefault>> inherited) {
            if (!this.isAllowed(player)) {
                return EditorButtons.noPermission(index);
            }

            var builder = this.display.make(index, this.shownValue());
            this.changes.forEach(change -> change.accept(builder));
            List<Map.Entry<String, PermissionDefault>> gates = new ArrayList<>(inherited);
            gates.addAll(this.gates);
            page.gate(builder.build(), gates);
            var opener = this.opener;
            if (opener == null) {
                builder.build().onClickTasks().addFirst(new Button.OnClickTask(click -> page.keepPage(click.page())));
                return builder;
            }

            builder.sync().onClick(click -> {
                page.keepPage(click.page());
                var next = opener.get();
                this.options.forEach(option -> option.accept(next));
                if (next instanceof EditorPage editor) {
                    this.gates.forEach(gate -> editor.requires(gate.getKey(), gate.getValue()));
                    inherited.forEach(gate -> editor.requires(gate.getKey(), gate.getValue()));
                }

                AtlantisUI.open(click.player(), next);
            });
            return builder;
        }

        /**
         * Gets the value text that the button shows: the text of {@link #value(Object)}, or the value of the kit.
         *
         * @return the value text with its color, or {@code null} for a field without a value
         */
        final @Nullable String shownValue() {
            var shown = this.shownValue;
            return shown == null ? this.kitValue() : TextUtils.asString(shown);
        }

        /**
         * Gets the value text of the kit.
         *
         * @return the value text with its color, or {@code null} for a field without a value
         */
        @Nullable String kitValue() {
            var value = this.value;
            return value == null ? null : value.get();
        }

        /**
         * Makes the page that a click opens, with the options of {@link #configure(Consumer)}, without opening it.
         *
         * @return the page, or {@code null} for a field without a page
         */
        final @Nullable P configuredPage() {
            var opener = this.opener;
            if (opener == null) {
                return null;
            }

            var next = opener.get();
            this.options.forEach(option -> option.accept(next));
            return next;
        }

        /**
         * Gets the name of the setting.
         *
         * @return the name, or {@code null} for a button of the addon
         */
        final @Nullable Object name() {
            return this.name;
        }

        /**
         * Gets the gates of the field.
         *
         * @return the gates
         */
        final List<Map.Entry<String, PermissionDefault>> gates() {
            return this.gates;
        }
    }

    /**
     * A group of settings, which opens as a settings page of its own. See {@link #group}.
     */
    private static final class Group extends Field<SettingsPage> {

        private final EditorFields inner;

        /**
         * Creates a group.
         *
         * @param name the name of the group
         * @param inner the settings of the group, for the player who views the page that shows the group
         * @param opener makes the page of the group
         */
        private Group(Object name, EditorFields inner, Supplier<SettingsPage> opener) {
            super(name, null, EditorFields.setting(name, Blocks.CHEST), opener);
            this.inner = inner;
        }

        /**
         * Gets how the group shows to a player: hidden without settings, denied if the player fails a gate of the
         * group or may use none of its settings, else shown.
         *
         * @param player the player
         * @return the state
         */
        @Override
        State state(PlayerReference player) {
            var fields = this.inner.layout().fields();
            if (fields.isEmpty()) {
                return State.HIDDEN;
            }

            if (!this.isAllowed(player) || fields.stream().noneMatch(placed -> placed.field().state(player) == State.SHOWN)) {
                return State.DENIED;
            }

            return State.SHOWN;
        }

        /**
         * Gets the summary of the settings of the group.
         *
         * @return the summary
         */
        @Override
        @Nullable String kitValue() {
            return this.inner.summary();
        }

        /**
         * Makes the button of the group: a "No Permission" barrier, the one setting that the player may use, or the
         * button that opens the group.
         *
         * @param page the settings page
         * @param player the player who views the page
         * @param index the index of the button
         * @param inherited the gates of the groups that the group shows in place of
         * @return the button builder
         */
        @Override
        Button.Builder build(SettingsPage page, PlayerReference player, int index, List<Map.Entry<String, PermissionDefault>> inherited) {
            if (this.state(player) != State.SHOWN) {
                return EditorButtons.noPermission(index);
            }

            var shown = this.inner.shown();
            if (shown.size() == 1) {
                List<Map.Entry<String, PermissionDefault>> gates = new ArrayList<>(inherited);
                gates.addAll(this.gates());
                return shown.getFirst().build(page, player, index, gates);
            }

            return super.build(page, player, index, inherited);
        }
    }

    /**
     * How a field shows to a player.
     */
    enum State {

        /**
         * The field shows and the player may use it.
         */
        SHOWN,

        /**
         * The field shows as a "No Permission" barrier.
         */
        DENIED,

        /**
         * The field does not show and takes no slot.
         */
        HIDDEN
    }

    /**
     * A field and its slot, counted over all pages.
     *
     * @param field the field
     * @param slot the slot
     */
    record Placed(Field<?> field, int slot) {}

    /**
     * The fields that show and their slots.
     *
     * @param fields the fields, in order
     * @param size the number of slots that the fields need, with the gaps and the row starts
     */
    record Layout(List<Placed> fields, int size) {}

    /**
     * A number setting, with the options of its {@link NumberPage}.
     */
    public static final class NumberField extends Field<NumberPage<?>> {

        private final Binding<? extends Number> binding;
        private @Nullable Unit unit;

        /**
         * Creates a number field.
         *
         * @param name the name of the setting
         * @param binding the number
         * @param opener makes the number page
         */
        NumberField(Object name, Binding<? extends Number> binding, Supplier<? extends NumberPage<?>> opener) {
            super(name, null, EditorFields.setting(name, Blocks.YELLOW_STAINED_GLASS_PANE), opener);
            this.binding = binding;
        }

        /**
         * Sets the unit after the number, the same after every number, such as {@code %}. The button and the number
         * page show it.
         *
         * @param unit the unit
         * @return this field
         */
        public NumberField unit(String unit) {
            return this.unit(unit, unit);
        }

        /**
         * Sets the unit after the number, such as {@code 1 second} and {@code 30 seconds}. The button and the number
         * page show it, so the name of the setting does not need it.
         *
         * <pre>{@code
         * fields.number("Turn Time", battle.field("turnSeconds")).unit("second", "seconds").steps(5, 10, 30).range(0, 600);
         * }</pre>
         *
         * @param singular the unit after 1
         * @param plural the unit after any other number
         * @return this field
         */
        public NumberField unit(String singular, String plural) {
            this.unit = new Unit(singular, plural);
            this.configure(page -> page.unit(singular, plural));
            return this;
        }

        @Override
        @Nullable String kitValue() {
            var value = this.binding.get();
            return (value == null ? Tags.GRAY : Tags.WHITE) + Unit.format(this.unit, value);
        }

        /**
         * Sets the steps of the number page. See {@link NumberPage#steps(double...)}.
         *
         * @param steps one to three positive steps
         * @return this field
         */
        public NumberField steps(double... steps) {
            var copy = steps.clone();
            this.configure(page -> page.steps(copy));
            return this;
        }

        /**
         * Sets the lowest value.
         *
         * @param min the lowest value, or {@code null} for no minimum
         * @return this field
         */
        public NumberField min(@Nullable Number min) {
            this.configure(page -> page.min(min));
            return this;
        }

        /**
         * Sets the highest value.
         *
         * @param max the highest value, or {@code null} for no maximum
         * @return this field
         */
        public NumberField max(@Nullable Number max) {
            this.configure(page -> page.max(max));
            return this;
        }

        /**
         * Sets the lowest and the highest value.
         *
         * @param min the lowest value, or {@code null} for no minimum
         * @param max the highest value, or {@code null} for no maximum
         * @return this field
         */
        public NumberField range(@Nullable Number min, @Nullable Number max) {
            return this.min(min).max(max);
        }

        @Override
        public NumberField lore(Object line) {
            super.lore(line);
            return this;
        }

        @Override
        public NumberField button(Consumer<Button.Builder> change) {
            super.button(change);
            return this;
        }

        @Override
        public NumberField requires(String node, PermissionDefault fallback) {
            super.requires(node, fallback);
            return this;
        }

        @Override
        public NumberField value(Object value) {
            super.value(value);
            return this;
        }

        @Override
        public NumberField icon(Object item) {
            super.icon(item);
            return this;
        }
    }

    /**
     * Makes the button of a field.
     */
    @FunctionalInterface
    interface Display {

        /**
         * Makes the button.
         *
         * @param index the index of the button
         * @param value the value text that the button shows, or {@code null} for no value
         * @return the button builder
         */
        Button.Builder make(int index, @Nullable String value);
    }
}
