package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.ChatPrompt;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.ui.api.page.Navigation;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorButtons;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.text.Tags;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Edits a list of entries: add, remove, reorder, and open the editor of an entry. Each entry is a button that the
 * addon makes, and the page adds the rules of its clicks to the lore. Each change writes a new list through the
 * binding and saves. A handler gets the entry, not the slot: the page finds the entry by identity, and if it is gone,
 * the page only shows the list again.
 *
 * <p>Clicks on an entry: a click opens its editor ({@link #opens}), a right click moves it earlier and a shift right
 * click later ({@link #reorderable}), and a shift click removes it ({@link #removable}). The second click of a double
 * click does nothing.
 *
 * <p>Every chest row holds entries. The page buttons and "Go Back" are on the navigation bar below the chest, and
 * "Add" is at column 0 of the action row ({@link Navigation}). {@link #controls} puts buttons of the addon in the other
 * columns of the action row. {@link #empty} shows a message in 22 while the list has no entries.
 *
 * <pre>{@code
 * static final ChatPrompt ALIAS = ChatPrompt.builder().message(Tags.GRAY + "Type the alias, or " + Tags.WHITE + "cancel" + Tags.GRAY + ":").build();
 *
 * fields.page("Command Aliases", () -> new ListPage<>("Command Aliases", command.<List<String>>field("aliases"),
 *         alias -> Button.builder().name(Tags.WHITE + TextUtils.escape(alias)).item(Items.PAPER), this)
 *         .adds(ALIAS, text -> text)
 *         .removable()
 *         .reorderable());
 * }</pre>
 *
 * @param <T> the type of the entries
 */
public final class ListPage<T> extends EditorPage {

    private static final int ADD_COLUMN = 0;
    private static final int EMPTY_INDEX = 22;

    private final Binding<List<T>> binding;
    private final Function<? super T, Button.Builder> display;
    private @Nullable BiFunction<? super T, ? super ListPage<T>, ? extends Page> editor;
    private @Nullable Consumer<PlayerReference> adder;
    private @Nullable Consumer<? super T> remover;
    private @Nullable Controls<T> controls;
    private @Nullable Supplier<?> empty;
    private boolean removable;
    private boolean reorderable;
    private volatile int page;

    /**
     * Creates a list page.
     *
     * @param title the title of the page
     * @param binding the list
     * @param display makes the button of an entry, with its name, lore and item. The page sets its index, its page
     *     and its click actions.
     * @param parent the page that "Go Back" opens, or {@code null} to close
     * @throws IllegalArgumentException if the value is not a list
     */
    public ListPage(Object title, Binding<List<T>> binding, Function<? super T, Button.Builder> display, @Nullable Page parent) {
        super(title, parent);
        this.binding = binding.require(List.class, "list page");
        this.display = display;
    }

    /**
     * Makes a click on an entry open its editor. "Go Back" on the editor returns to the same page of the list.
     *
     * @param editor makes the editor of an entry, with the list page as its parent
     * @return this page
     */
    public ListPage<T> opens(BiFunction<? super T, ? super ListPage<T>, ? extends Page> editor) {
        this.editor = editor;
        return this;
    }

    /**
     * Makes a shift click on an entry remove it.
     *
     * @return this page
     */
    public ListPage<T> removable() {
        this.removable = true;
        return this;
    }

    /**
     * Makes a shift click on an entry run an action of your own in place of the removal from the list, for an entry
     * whose removal does more, such as a leader who loses a role. The page shows the list again after the action.
     *
     * @param remover removes the entry and saves, on the server thread
     * @return this page
     */
    public ListPage<T> removable(Consumer<? super T> remover) {
        this.removable = true;
        this.remover = remover;
        return this;
    }

    /**
     * Adds buttons of your own in the action row below the chest: {@code page.navigation().action(column)}, columns 1
     * to 8, and column 0 if the page has no "Add" button. Put a destructive action at column 8. The page calls it at
     * each build. The entries fill the chest rows, so a button there covers an entry.
     *
     * <pre>{@code
     * list.controls((page, player, buttons) -> buttons.collect(EditorButtons.toggle("Locked", team.field("locked"), page.navigation().action(1), page)));
     * }</pre>
     *
     * @param controls adds the buttons
     * @return this page
     */
    public ListPage<T> controls(Controls<T> controls) {
        this.controls = controls;
        return this;
    }

    /**
     * Shows a message in the middle of the page (slot 22) when the list has no entries, for example what the list is
     * for, or why it cannot have entries. The page reads the message at each build.
     *
     * <pre>{@code
     * list.empty(() -> TeamUI.team(data, leader) == null ? Tags.RED + "This leader is gone" : Tags.GRAY + "No Pokémon yet");
     * }</pre>
     *
     * @param message gives the name of the message button, with its color, or {@code null} for no button
     * @return this page
     */
    public ListPage<T> empty(Supplier<?> message) {
        this.empty = message;
        return this;
    }

    /**
     * Makes a right click on an entry move it one place earlier, and a shift right click one place later.
     *
     * @return this page
     */
    public ListPage<T> reorderable() {
        this.reorderable = true;
        return this;
    }

    /**
     * Adds an "Add" button that adds the entry of the supplier at the end.
     *
     * @param entry makes the new entry, or gives {@code null} to add nothing
     * @return this page
     */
    public ListPage<T> adds(Supplier<? extends @Nullable T> entry) {
        return this.onAdd(player -> {
            var created = entry.get();
            if (created != null) {
                this.add(player, created);
            }
        });
    }

    /**
     * Adds an "Add" button that asks for the new entry in chat. The page closes while the prompt waits, and opens again
     * after the answer.
     *
     * @param prompt the prompt. Its validator refuses text that is not a valid entry.
     * @param parser makes the entry from the answer, or gives {@code null} to add nothing
     * @return this page
     */
    public ListPage<T> adds(ChatPrompt prompt, Function<String, ? extends @Nullable T> parser) {
        return this.onAdd(player -> this.ask(player, prompt, text -> {
            var created = parser.apply(text);
            if (created != null) {
                this.binding.set(ListEdits.added(this.current(), created));
            }
        }));
    }

    /**
     * Adds an "Add" button with an action of your own, for an entry that needs more than one value. Call
     * {@link #add(PlayerReference, Object)} when the entry is ready.
     *
     * @param action runs on the server thread when the player clicks "Add"
     * @return this page
     */
    public ListPage<T> onAdd(Consumer<PlayerReference> action) {
        this.adder = action;
        return this;
    }

    /**
     * Adds an entry at the end of the list, saves, and shows the page again. It checks the gates of the page first
     * ({@link #allowsChange}), so an add that ends after the player lost a permission changes nothing.
     *
     * @param player the player who views the page
     * @param entry the new entry
     */
    public void add(PlayerReference player, T entry) {
        if (!this.allowsChange(player)) {
            return;
        }

        this.binding.set(ListEdits.added(this.current(), entry));
        this.refresh(player);
    }

    /**
     * Gets the number of rows: 6.
     *
     * @return 6
     */
    @Override
    protected int rows() {
        return 6;
    }

    /**
     * Gets the page that the list shows when it opens: the page of the last entry whose editor opened.
     *
     * @return the start page
     */
    @Override
    protected int startPage() {
        return this.page;
    }

    /**
     * Adds the entries on pages, the page buttons, the "Add" button and the controls of the addon.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
        var navigation = this.navigation();
        var addonControls = this.controls;
        var controls = PageControls.of(buttons, collector -> {
            if (addonControls != null) {
                addonControls.add(this, player, collector);
            }
        });

        var entries = this.current();
        var pages = EditorButtons.paged(buttons, entries, EditorButtons.slots(navigation.contentSlots()), (entry, slot) -> this.entryButton(entry).index(slot));
        EditorButtons.pageButtons(buttons, pages, navigation);

        var empty = this.empty;
        var message = empty == null || !entries.isEmpty() ? null : empty.get();
        if (message != null) {
            buttons.collect(Button.builder()
                    .name(message)
                    .item(Blocks.BARRIER)
                    .index(EMPTY_INDEX)
            );
        }

        var adder = this.adder;
        if (adder != null) {
            buttons.collect(Button.builder()
                    .name(Tags.GREEN + "Add")
                    .item(Blocks.LIME_STAINED_GLASS_PANE)
                    .index(navigation.action(ADD_COLUMN))
                    .sync()
                    .onClick(click -> !click.rate().isDouble(), click -> adder.accept(click.player()))
            );
        }

        controls.release();
    }

    /**
     * Makes the button of an entry, with the rules of its clicks in the lore and its click actions.
     *
     * @param entry the entry
     * @return the button builder
     */
    private Button.Builder entryButton(T entry) {
        var builder = this.display.apply(entry).sync();
        var editor = this.editor;
        if (editor != null) {
            builder.loreLine(Tags.DARK_GRAY + "Click to edit");
            builder.onClick(click -> ListPage.single(click) && click.button().isLeft() && !click.style().isShift(), click -> {
                if (ListEdits.indexOf(this.current(), entry) < 0) {
                    this.refresh(click.player());
                    return;
                }

                this.page = click.page();
                AtlantisUI.open(click.player(), editor.apply(entry, this));
            });
        }

        if (this.reorderable) {
            builder.loreLine(Tags.DARK_GRAY + "Right click to move earlier");
            builder.loreLine(Tags.DARK_GRAY + "Shift right click to move later");
            builder.onClick(click -> ListPage.single(click) && click.button().isRight(), click -> this.write(click.player(), ListEdits.moved(this.current(), entry, click.style().isShift() ? 1 : -1)));
        }

        if (this.removable) {
            builder.loreLine(Tags.DARK_GRAY + "Shift click to remove");
            builder.onClick(click -> ListPage.single(click) && click.button().isLeft() && click.style().isShift(), click -> this.remove(click.player(), entry));
        }

        return builder;
    }

    /**
     * Removes an entry with the action of the page, or from the list, and shows the page again. An entry that is no
     * longer in the list is not removed.
     *
     * @param player the player
     * @param entry the entry
     */
    private void remove(PlayerReference player, T entry) {
        var remover = this.remover;
        if (remover == null) {
            this.write(player, ListEdits.removed(this.current(), entry));
            return;
        }

        if (ListEdits.indexOf(this.current(), entry) >= 0) {
            remover.accept(entry);
        }

        this.refresh(player);
    }

    /**
     * Writes a changed list, if there is one, and shows the page again.
     *
     * @param player the player
     * @param changed the new list, or {@code null} for no change
     */
    private void write(PlayerReference player, @Nullable List<T> changed) {
        if (changed != null) {
            this.binding.set(changed);
        }

        this.refresh(player);
    }

    /**
     * Gets the current list.
     *
     * @return the list, or an empty list for {@code null}
     */
    private List<T> current() {
        var value = this.binding.get();
        return value == null ? List.of() : value;
    }

    /**
     * Checks that a click is not the second click of a double click.
     *
     * @param click the click
     * @return {@code true} for a single click
     */
    private static boolean single(Click click) {
        return !click.rate().isDouble();
    }

    /**
     * Adds buttons of an addon to a list page.
     *
     * @param <T> the type of the entries
     */
    @FunctionalInterface
    public interface Controls<T> {

        /**
         * Adds the buttons, in the free columns of the action row.
         *
         * @param page the list page, for example the page that a toggle shows again
         * @param player the player who views the page
         * @param buttons the collector that receives the buttons
         */
        void add(ListPage<T> page, PlayerReference player, ButtonCollector buttons);
    }
}
