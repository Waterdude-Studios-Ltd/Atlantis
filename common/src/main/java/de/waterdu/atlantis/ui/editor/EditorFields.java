package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.text.Colors;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/**
 * Receives the settings of a {@link SettingsPage}, one line for each. Each method adds a button that shows the name
 * and the current value, and returns a {@link Field} for more options. A click on the button opens the kit page that
 * edits the value, with the name as its title and the settings page as its parent. A toggle changes at once.
 *
 * <p>Each method checks the type of the binding, so a binding of the wrong type fails when the page builds.
 */
public final class EditorFields {

    private final SettingsPage page;
    private final PlayerReference player;
    private final List<@Nullable Field<?>> fields = new ArrayList<>();

    /**
     * Creates the fields of one build of a settings page.
     *
     * @param page the settings page
     * @param player the player who views the page
     */
    EditorFields(SettingsPage page, PlayerReference player) {
        this.page = page;
        this.player = player;
    }

    /**
     * Adds a number. The button opens a {@link NumberPage}.
     *
     * @param name the name of the setting
     * @param binding the number
     * @return the field, for the steps and bounds of the number page
     * @throws IllegalArgumentException if the value is not a number
     */
    @SuppressWarnings("unchecked")
    public NumberField number(Object name, Binding<? extends Number> binding) {
        if (!Numbers.isNumber(binding.type())) {
            throw new IllegalArgumentException("A number field needs a number, but " + binding.name() + " is " + binding.type().getSimpleName());
        }

        var field = new NumberField(index -> Button.builder()
                .name("<yellow>" + TextUtils.asString(name))
                .loreLine("<gray>" + Numbers.format(binding.get()))
                .item(Blocks.YELLOW_STAINED_GLASS_PANE)
                .index(index),
                () -> new NumberPage<>(name, (Binding<Number>) binding, this.page)
        );
        return this.add(field);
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
        return this.add(new Field<>(index -> EditorButtons.toggle(name, binding, index, this.page), null));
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
        return this.add(new Field<>(index -> {
            var raw = TextPage.raw(binding.get());
            return Button.builder()
                    .name("<light_purple>" + TextUtils.asString(name))
                    .loreLines(raw.isEmpty() ? "<gray>Empty" : "<white>" + raw)
                    .item(Blocks.PURPLE_STAINED_GLASS_PANE)
                    .index(index);
        }, () -> new TextPage(name, binding, this.page)));
    }

    /**
     * Adds a color tag or a {@link DyeColor}. The button opens a {@link ColorPage}.
     *
     * @param name the name of the setting
     * @param binding the color
     * @return the field
     * @throws IllegalArgumentException if the value is not a {@link String} or a {@link DyeColor}
     */
    public Field<ColorPage> color(Object name, Binding<?> binding) {
        ColorPage.check(binding);
        return this.add(new Field<>(index -> {
            var value = binding.get();
            var builder = Button.builder().index(index);
            if (value instanceof DyeColor dye) {
                return builder.name("<white>" + TextUtils.asString(name)).loreLine("<gray>" + Colors.friendlyName(dye)).item(Colors.pane(dye));
            }

            var tag = value == null ? "<white>" : value.toString();
            return builder.name(tag + TextUtils.asString(name)).loreLine("<gray>" + Colors.friendlyName(tag)).item(Colors.wool(tag));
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
        return this.add(new Field<>(index -> {
            var value = binding.get();
            var empty = value == null || value.stack().isEmpty();
            return EditorFields.item(Button.builder()
                    .name("<aqua>" + TextUtils.asString(name))
                    .loreLines("<gray>" + (empty ? "None" : TextUtils.escape(value.originalString())))
                    .index(index), empty ? Blocks.BARRIER : value);
        }, () -> new ItemPage(name, binding, this.page)));
    }

    /**
     * Adds a slot of a menu. The button opens a {@link SlotPage}, and shows "None" for a value outside the menu. For a
     * value that stands for no slot, add {@code .configure(page -> page.none(-1))}.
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
        return this.add(new Field<>(index -> Button.builder()
                .name("<yellow>" + TextUtils.asString(name))
                .loreLine("<gray>" + SlotPage.describe(binding.get(), rows))
                .item(Blocks.YELLOW_STAINED_GLASS_PANE)
                .index(index),
                () -> new SlotPage(name, binding, rows, this.page)
        ));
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
        return this.add(new Field<>(index -> {
            var value = binding.get();
            var count = value == null ? 0 : value.size();
            return Button.builder()
                    .name("<yellow>" + TextUtils.asString(name))
                    .loreLine("<gray>" + count + (count == 1 ? " slot" : " slots"))
                    .item(Blocks.YELLOW_STAINED_GLASS_PANE)
                    .index(index);
        }, () -> new SlotListPage(name, binding, rows, minimum, this.page)));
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
        return this.add(new Field<>(index -> Button.builder()
                .name("<dark_aqua>" + TextUtils.asString(name))
                .lore(LocationPage.describe(binding.get()))
                .item(Blocks.CYAN_STAINED_GLASS_PANE)
                .index(index),
                () -> new LocationPage(name, binding, this.page)
        ));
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
        return this.add(new Field<>(index -> Button.builder()
                .name("<aqua>" + TextUtils.asString(name))
                .loreLines("<gray>" + TextUtils.asString(label.apply(binding.get())))
                .item(Blocks.LIGHT_BLUE_STAINED_GLASS_PANE)
                .index(index),
                () -> new ChoicePage<>(name, binding, copy, label, this.page)
        ));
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
     * Adds a button that opens another page, such as the editor of a list or of a part of the settings.
     *
     * @param name the name of the button
     * @param page makes the page when the button is clicked. Give it the settings page as its parent.
     * @return the field
     */
    public Field<Page> page(Object name, Supplier<? extends Page> page) {
        return this.add(new Field<Page>(index -> Button.builder()
                .name("<light_purple>" + TextUtils.asString(name))
                .item(Blocks.MAGENTA_STAINED_GLASS_PANE)
                .index(index),
                page
        ));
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
        return this.add(new Field<>(button::index, null));
    }

    /**
     * Adds a gray button for a setting that the installed Pokémon mod does not support, so that the settings after it
     * do not move.
     *
     * @param name the name of the setting
     * @return the field
     */
    public Field<Page> unsupported(Object name) {
        return this.add(new Field<>(index -> EditorButtons.unsupported(name, index), null));
    }

    /**
     * Leaves the next slot empty.
     */
    public void gap() {
        this.fields.add(null);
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
        this.fields.add(field);
        return field;
    }

    /**
     * Puts the buttons of the fields on the pages of group 0.
     *
     * @param buttons the collector that receives the buttons
     * @param perPage the number of fields on one page
     * @return the number of pages
     */
    int collect(ButtonCollector buttons, int perPage) {
        for (var i = 0; i < this.fields.size(); i++) {
            var field = this.fields.get(i);
            if (field != null) {
                buttons.collect(field.build(this.page, this.player, i % perPage).page(i / perPage));
            }
        }

        return EditorButtons.pages(this.fields.size(), perPage);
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
    static Button.Builder item(Button.Builder builder, Object item) {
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

        private final IntFunction<Button.Builder> display;
        private final @Nullable Supplier<? extends P> opener;
        private final List<Consumer<Button.Builder>> changes = new ArrayList<>();
        private final List<Consumer<? super P>> options = new ArrayList<>();
        private final List<Map.Entry<String, PermissionDefault>> gates = new ArrayList<>();

        /**
         * Creates a field.
         *
         * @param display makes the button for an index
         * @param opener makes the page that a click opens, or {@code null} if the button has its own click action
         */
        Field(IntFunction<Button.Builder> display, @Nullable Supplier<? extends P> opener) {
            this.display = display;
            this.opener = opener;
        }

        /**
         * Adds a line of lore after the value, such as a hint or a unit.
         *
         * @param line the line. A {@code \n} starts a new line.
         * @return this field
         */
        public Field<P> lore(Object line) {
            this.changes.add(builder -> builder.loreLines(line));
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
         * checked at each build. The page that the field opens gets the same gate. Give the node as a constant, so
         * that the permission manifest of the Tine lists it.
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
         * Makes the button of the field.
         *
         * @param page the settings page
         * @param player the player who views the page
         * @param index the index of the button
         * @return the button builder
         */
        Button.Builder build(SettingsPage page, PlayerReference player, int index) {
            for (var gate : this.gates) {
                if (!player.permission(gate.getKey(), gate.getValue())) {
                    return EditorButtons.noPermission(index);
                }
            }

            var builder = this.display.apply(index);
            this.changes.forEach(change -> change.accept(builder));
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
                }

                AtlantisUI.open(click.player(), next);
            });
            return builder;
        }

    }

    /**
     * A number setting, with the options of its {@link NumberPage}.
     */
    public static final class NumberField extends Field<NumberPage<?>> {

        /**
         * Creates a number field.
         *
         * @param display makes the button for an index
         * @param opener makes the number page
         */
        NumberField(IntFunction<Button.Builder> display, Supplier<? extends NumberPage<?>> opener) {
            super(display, opener);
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
    }
}
