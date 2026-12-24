package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Navigation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.stream.IntStream;

/**
 * Makes the buttons that editor pages share: "Go Back", toggles, page buttons, and buttons for options that are not
 * supported. Also puts a list on the pages of group 0.
 */
public final class EditorButtons {

    static final String SETTING_NAME = Tags.YELLOW;

    private EditorButtons() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Makes the "Go Back" button, named with the text {@code button.go_back} of the lang file of Atlantis. Any click
     * opens the parent page, so a survival client can always use it. It is a navigation button: put it at
     * {@link Navigation#back()}.
     *
     * @param parent the page to open, or {@code null} to close the page
     * @param index the index of the button
     * @return the button
     */
    public static Button back(@Nullable Page parent, int index) {
        return Button.builder()
                .name(Strings.Button.GoBack.format())
                .item(Blocks.BLUE_STAINED_GLASS_PANE)
                .index(index)
                .navigation()
                .sync()
                .onClick(click -> AtlantisUI.open(click.player(), parent))
                .build();
    }

    /**
     * Makes a toggle for a {@code boolean} value, in the look of a setting: the name, then "Yes" or "No". A click sets
     * the opposite value, saves, and shows the page again.
     *
     * @param name the name of the value
     * @param binding the value
     * @param index the index of the button
     * @param page the page to show again after a click
     * @return the button builder
     * @throws IllegalArgumentException if the value is not a {@code boolean}
     */
    public static Button.Builder toggle(Object name, Binding<Boolean> binding, int index, Page page) {
        binding.require(Boolean.class, "toggle");
        return EditorButtons.toggle(name, EditorButtons.yesNo(binding), binding, index, page);
    }

    /**
     * Makes a toggle that shows a value text.
     *
     * @param name the name of the value
     * @param value the value text, or {@code null} for no value line
     * @param binding the value
     * @param index the index of the button
     * @param page the page to show again after a click
     * @return the button builder
     */
    static Button.Builder toggle(Object name, @Nullable String value, Binding<Boolean> binding, int index, Page page) {
        var on = Boolean.TRUE.equals(binding.get());
        return EditorButtons.setting(name, value, on ? Blocks.LIME_STAINED_GLASS_PANE : Blocks.RED_STAINED_GLASS_PANE, index)
                .sync()
                .onClick(click -> {
                    binding.set(!Boolean.TRUE.equals(binding.get()));
                    AtlantisUI.update(click.player(), page);
                });
    }

    /**
     * Gets the value text of a toggle.
     *
     * @param binding the value
     * @return {@code Yes} in green or {@code No} in red
     */
    static String yesNo(Binding<Boolean> binding) {
        return Boolean.TRUE.equals(binding.get()) ? Tags.GREEN + "Yes" : Tags.RED + "No";
    }

    /**
     * Makes the button of a setting: the name in yellow, then the value.
     *
     * @param name the name of the setting
     * @param value the value text with its color, which can hold more than one line, or {@code null} for no value
     * @param item the item: an {@code Item}, a {@code Block}, an {@code ItemStack}, a {@code ConfigurableItemStack}
     *     or an item ID
     * @param index the index of the button
     * @return the button builder
     */
    static Button.Builder setting(Object name, @Nullable String value, Object item, int index) {
        var builder = Button.builder()
                .name(SETTING_NAME + TextUtils.asString(name))
                .index(index);
        if (value != null) {
            builder.loreLines(value);
        }

        return EditorFields.item(builder, item);
    }

    /**
     * Makes a gray button for an option that the installed Pokémon mod does not support. It has no click action.
     * Show it in the slot of the option, so that the other buttons do not move.
     *
     * @param name the name of the option
     * @param index the index of the button
     * @return the button builder
     */
    public static Button.Builder unsupported(Object name, int index) {
        return Button.builder()
                .name(Tags.DARK_GRAY + TextUtils.asString(name))
                .loreLine(Tags.GRAY + "Not supported by this Pokémon mod")
                .item(Blocks.GRAY_STAINED_GLASS_PANE)
                .index(index);
    }

    /**
     * Makes a barrier for a setting or a page that the player has no permission for. It has no click action.
     *
     * @param index the index of the button
     * @return the button builder
     */
    public static Button.Builder noPermission(int index) {
        return Button.builder()
                .name(Tags.RED + "No Permission")
                .item(Blocks.BARRIER)
                .index(index);
    }

    /**
     * Makes a button that opens the previous page of group 0, named with the text {@code button.previous_page} of
     * the lang file of Atlantis. Put it at {@link Navigation#previousPage()}.
     *
     * @param index the index of the button
     * @return the button builder
     */
    public static Button.Builder previousPage(int index) {
        return Button.builder()
                .name(Strings.Button.PreviousPage.format())
                .item(Items.ARROW)
                .index(index)
                .prevPage();
    }

    /**
     * Makes a button that opens the next page of group 0, named with the text {@code button.next_page} of the lang
     * file of Atlantis. Put it at {@link Navigation#nextPage()}.
     *
     * @param index the index of the button
     * @return the button builder
     */
    public static Button.Builder nextPage(int index) {
        return Button.builder()
                .name(Strings.Button.NextPage.format())
                .item(Items.ARROW)
                .index(index)
                .nextPage();
    }

    /**
     * Puts a list on the pages of group 0. Entry {@code i} goes to slot {@code slots.get(i % slots.size())} of page
     * {@code i / slots.size()}.
     *
     * @param buttons the collector that receives the buttons
     * @param entries the entries
     * @param slots the slots of one page, in order
     * @param button makes the button of an entry for a slot, or gives {@code null} to leave the slot empty
     * @param <T> the type of the entries
     * @return the number of pages, at least 1
     */
    public static <T> int paged(ButtonCollector buttons, List<? extends T> entries, List<Integer> slots, BiFunction<? super T, Integer, Button.@Nullable Builder> button) {
        var size = slots.size();
        if (size == 0) {
            return 1;
        }

        for (var i = 0; i < entries.size(); i++) {
            var builder = button.apply(entries.get(i), slots.get(i % size));
            if (builder != null) {
                buttons.collect(builder.page(i / size));
            }
        }

        return EditorButtons.pages(entries.size(), size);
    }

    /**
     * Adds the page buttons of group 0: a previous page button on each page but the first, and a next page button on
     * each page but the last.
     *
     * @param buttons the collector that receives the buttons
     * @param pages the number of pages
     * @param previousIndex the index of the previous page button
     * @param nextIndex the index of the next page button
     */
    public static void pageButtons(ButtonCollector buttons, int pages, int previousIndex, int nextIndex) {
        for (var page = 0; page < pages; page++) {
            if (page > 0) {
                buttons.collect(EditorButtons.previousPage(previousIndex).page(page));
            }

            if (page < pages - 1) {
                buttons.collect(EditorButtons.nextPage(nextIndex).page(page));
            }
        }
    }

    /**
     * Adds the page buttons of group 0 at their places on the navigation bar: a previous page button on each page but
     * the first, and a next page button on each page but the last.
     *
     * <pre>{@code
     * var navigation = Navigation.of(rows);
     * var pages = EditorButtons.paged(buttons, gyms, EditorButtons.slots(navigation.contentSlots()), (gym, slot) -> ...);
     * EditorButtons.pageButtons(buttons, pages, navigation);
     * }</pre>
     *
     * @param buttons the collector that receives the buttons
     * @param pages the number of pages
     * @param navigation the places of the page
     */
    public static void pageButtons(ButtonCollector buttons, int pages, Navigation navigation) {
        EditorButtons.pageButtons(buttons, pages, navigation.previousPage(), navigation.nextPage());
    }

    /**
     * Adds page buttons of the addon at their places on the navigation bar: a previous page button on each page but the
     * first, and a next page button on each page but the last. Use it when the buttons have the names and items of the
     * addon, from its lang file. The buttons of {@link #pageButtons(ButtonCollector, int, Navigation)} have the names
     * of the lang file of Atlantis.
     *
     * <pre>{@code
     * EditorButtons.pageButtons(buttons, pages, navigation,
     *         () -> Button.builder().name(Strings.Page.Previous.format()).item(Items.ARROW),
     *         () -> Button.builder().name(Strings.Page.Next.format()).item(Items.ARROW)
     * );
     * }</pre>
     *
     * @param buttons the collector that receives the buttons
     * @param pages the number of pages
     * @param navigation the places of the page
     * @param previous makes a new previous page button with its name and item. Atlantis sets its index, its page and
     *     the click that opens the previous page.
     * @param next makes a new next page button with its name and item. Atlantis sets its index, its page and the
     *     click that opens the next page.
     */
    public static void pageButtons(ButtonCollector buttons, int pages, Navigation navigation, Supplier<Button.Builder> previous, Supplier<Button.Builder> next) {
        for (var page = 0; page < pages; page++) {
            if (page > 0) {
                buttons.collect(previous.get().index(navigation.previousPage()).prevPage().page(page));
            }

            if (page < pages - 1) {
                buttons.collect(next.get().index(navigation.nextPage()).nextPage().page(page));
            }
        }
    }

    /**
     * Gets the first slots of a page.
     *
     * @param count the number of slots
     * @return the slots from 0 to {@code count - 1}
     */
    public static List<Integer> slots(int count) {
        return IntStream.range(0, count).boxed().toList();
    }

    /**
     * Gets the number of pages that a list needs.
     *
     * @param entries the number of entries
     * @param perPage the number of entries on one page
     * @return the number of pages, at least 1
     */
    @ApiStatus.Internal
    public static int pages(int entries, int perPage) {
        return perPage <= 0 ? 1 : Math.max(1, (entries + perPage - 1) / perPage);
    }
}
