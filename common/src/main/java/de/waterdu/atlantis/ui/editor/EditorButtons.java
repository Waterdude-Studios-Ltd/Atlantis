package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.BiFunction;
import java.util.stream.IntStream;

/**
 * Makes the buttons that editor pages share: "Go Back", toggles, page buttons, and buttons for options that are not
 * supported. Also puts a list on the pages of group 0.
 */
public final class EditorButtons {

    private EditorButtons() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Makes the "Go Back" button. Any click opens the parent page, so a survival client can always use it.
     *
     * @param parent the page to open, or {@code null} to close the page
     * @param index the index of the button
     * @return the button
     */
    public static Button back(@Nullable Page parent, int index) {
        return Button.builder()
                .name("<blue>Go Back")
                .item(Blocks.BLUE_STAINED_GLASS_PANE)
                .index(index)
                .sync()
                .onClick(click -> AtlantisUI.open(click.player(), parent))
                .build();
    }

    /**
     * Makes a toggle for a {@code boolean} value. A click sets the opposite value, saves, and shows the page again.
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
        var value = Boolean.TRUE.equals(binding.get());
        return Button.builder()
                .name("<gold>" + TextUtils.asString(name))
                .loreLine(value ? "<green>Yes" : "<red>No")
                .item(value ? Blocks.LIME_STAINED_GLASS_PANE : Blocks.RED_STAINED_GLASS_PANE)
                .index(index)
                .sync()
                .onClick(click -> {
                    binding.set(!Boolean.TRUE.equals(binding.get()));
                    AtlantisUI.update(click.player(), page);
                });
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
                .name("<dark_gray>" + TextUtils.asString(name))
                .loreLine("<gray>Not supported by this Pokémon mod")
                .item(Blocks.GRAY_STAINED_GLASS_PANE)
                .index(index);
    }

    /**
     * Makes a button that opens the previous page of group 0.
     *
     * @param index the index of the button
     * @return the button builder
     */
    public static Button.Builder previousPage(int index) {
        return Button.builder()
                .name("<blue>Previous Page")
                .item(Items.ARROW)
                .index(index)
                .prevPage();
    }

    /**
     * Makes a button that opens the next page of group 0.
     *
     * @param index the index of the button
     * @return the button builder
     */
    public static Button.Builder nextPage(int index) {
        return Button.builder()
                .name("<blue>Next Page")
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
    static int pages(int entries, int perPage) {
        return perPage <= 0 ? 1 : Math.max(1, (entries + perPage - 1) / perPage);
    }
}
