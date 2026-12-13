package de.waterdu.atlantis.ui.internal;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.meta.PageEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.ButtonCollector;
import de.waterdu.atlantis.ui.api.Page;
import de.waterdu.atlantis.ui.api.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.placeholder.AtlantisPlaceholderProxy;
import de.waterdu.atlantis.util.text.Text;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Holds the page and the buttons of an open menu, and the button displays that the menu shows. Unless the page is
 * draggable, the slots show the buttons, and a change to a slot sends the menu again instead.
 */
public class AtlantisInventoryInternal extends SimpleContainer {

    protected Page page;
    protected Buttons buttons;

    protected final ButtonCollector collector = ButtonCollector.of(button ->
            this.buttons.setButton(button.index(), button.group(), button.page(), button)
    );

    protected PageOptions options;
    protected boolean draggable;
    protected boolean closed = false;

    protected PlayerReference reference;
    protected AtlantisContainerMenuInternal container;

    private volatile ItemStack @Nullable [] displays = null;
    private Button[] shownButtons = new Button[0];
    private long[] shownVersions = new long[0];
    private final AtomicBoolean updating = new AtomicBoolean(false);
    private final Set<Buttons> previousButtons = Collections.newSetFromMap(new WeakHashMap<>());

    /**
     * Creates the inventory with the buttons from {@link Page#addButtons} and the page decorations.
     *
     * @param page the page to show
     * @param player the player that sees the page
     * @param slots the number of container slots
     */
    public AtlantisInventoryInternal(Page page, ServerPlayer player, int slots) {
        this(page, player, slots, null);
    }

    /**
     * @param buttons the buttons to show instead of the buttons from {@link Page#addButtons}. Can be null.
     */
    public AtlantisInventoryInternal(Page page, ServerPlayer player, int slots, Set<Button> buttons) {
        super(slots);
        this.page = page;
        this.reference = PlayerReference.get(player);
        this.options = page.options(this.reference);
        this.buttons = new Buttons(this.options, slots, 1, player);
        if (buttons != null) {
            this.collector.collect(buttons);
        } else {
            page.addButtons(this.reference, this.collector);
        }

        this.draggable = this.options().isDraggable();
        var def = AtlantisData.decorations(page);
        if (def != null) {
            var event = Mods.modLoader().event(UEvent.DECORATE_PAGE).emit(new PageEventPayload.Decorate(this.reference, page, def, new LinkedHashSet<>(def.buttons())));
            if (!event.cancelled()) {
                this.collector.collect(event.decorations());
            }
        }

        this.collector.unlock();
    }

    /**
     * Uses the buttons as they are. Does not call {@link Page#addButtons} and does not add decorations.
     */
    public AtlantisInventoryInternal(Page page, ServerPlayer player, Buttons buttons, int slots) {
        super(slots);
        this.reference = PlayerReference.get(player);
        this.options = page.options(this.reference);
        this.draggable = this.options().isDraggable();
        this.buttons = buttons;
        this.page = page;
        this.collector.unlock();
    }

    /**
     * Creates the inventory. It uses the buttons as they are if they are given, or else collects new buttons from
     * the page.
     *
     * @param page the page to show
     * @param player the player that sees the page
     * @param buttons the buttons to use, or {@code null} to collect new buttons
     * @param slots the number of container slots
     * @return the new inventory
     */
    @ApiStatus.Internal
    public static AtlantisInventoryInternal create(Page page, ServerPlayer player, @Nullable Buttons buttons, int slots) {
        if (buttons != null) {
            return new AtlantisInventoryInternal(page, player, buttons, slots);
        } else {
            return new AtlantisInventoryInternal(page, player, slots);
        }
    }

    /**
     * Sets the menu that shows this inventory.
     *
     * @param container the menu
     */
    public void setContainer(AtlantisContainerMenuInternal container) {
        this.container = container;
    }

    /**
     * @return the options of the page
     */
    public PageOptions options() {
        return this.options;
    }

    /**
     * Replaces the options of the page, for example with the options from a CONSTRUCT_PAGE listener. The draggable
     * flag follows the new options. The number of slots must not change.
     *
     * @param options the new options
     */
    public void setOptions(PageOptions options) {
        this.options = options;
        this.draggable = options.isDraggable();
    }

    /**
     * @return the number of chest rows of the page
     */
    public int rows() {
        return this.options().rows();
    }

    /**
     * Runs on the Atlantis thread pool. Calls {@link Page#onUpdate} and the button update tasks, then sends the
     * display changes. Only one update of the inventory runs at a time; a call while an update runs does nothing.
     *
     * @param player the player that sees the page
     * @param container the menu that shows the inventory
     */
    public void onUpdate(ServerPlayer player, AtlantisContainerMenuInternal container) {
        if (!this.updating.compareAndSet(false, true)) {
            return;
        }

        var tick = player.level().getGameTime();
        Atlantis.THREAD_POOL.submit(() -> {
            try {
                if (this.collector.isUnlocked()) {
                    this.setButtons(this.page.onUpdate(tick, this.reference, this.buttons));
                    this.buttons.invokeUpdateTasks(tick);
                }

                container.sendUpdate(this.reference, () -> this.updating.set(false));
            } catch (RuntimeException | Error e) {
                this.updating.set(false);
                throw e;
            }
        });
    }

    /**
     * Makes the display of each slot that shows a button. Runs on a pool thread. A slot keeps its previous display if
     * it shows the same button at the same {@link Button#version()}, so viewers that share a button each send its
     * changes.
     *
     * @param player the player that sees the page
     * @param all {@code true} to make the display of every button again
     * @return one entry for each page slot, and for a page that is not draggable also for each player inventory
     *     slot. An entry is {@code null} on a draggable page where no button is, and {@link ItemStack#EMPTY} on other
     *     pages.
     */
    ItemStack[] makeDisplays(PlayerReference player, boolean all) {
        var previous = this.displays;
        var count = this.draggable ? this.getContainerSize() : this.buttons.size(true);
        var result = new ItemStack[count];
        var shown = new Button[count];
        var versions = new long[count];
        for (var i = 0; i < count; i++) {
            var button = this.buttons.button(i);
            if (button == null || button.isEmpty()) {
                result[i] = this.draggable ? null : ItemStack.EMPTY;
                continue;
            }

            shown[i] = button;
            versions[i] = button.version();
            var same = !all && previous != null && i < previous.length && previous[i] != null && i < this.shownButtons.length && this.shownButtons[i] == button && this.shownVersions[i] == versions[i];
            result[i] = same ? previous[i] : button.display(player);
        }

        this.shownButtons = shown;
        this.shownVersions = versions;

        return result;
    }

    /**
     * Makes the first displays of the buttons, before the menu opens.
     */
    public void prepareDisplays() {
        this.displays = this.makeDisplays(this.reference, true);
    }

    /**
     * @return the displays that the menu shows, or {@code null} before the first displays are made
     */
    ItemStack @Nullable [] displays() {
        return this.displays;
    }

    /**
     * Sets the displays that the menu shows. Call it on the server thread.
     *
     * @param displays the displays
     */
    void setDisplays(ItemStack[] displays) {
        this.displays = displays;
    }

    /**
     * Gets the display of the button in the slot.
     *
     * @param index the index of the slot
     * @return the display, or {@code null} if the slot shows no button or the displays are not made yet
     */
    @Nullable ItemStack display(int index) {
        var current = this.displays;
        return current == null || index < 0 || index >= current.length ? null : current[index];
    }

    /**
     * Checks if a slot of a draggable page shows a button. Such a slot only shows the button, and players cannot
     * take or place items there.
     *
     * @param index the index of the menu slot
     * @return {@code true} if the page is draggable and the slot shows a button
     */
    public boolean showsButton(int index) {
        return this.draggable && this.display(index) != null;
    }

    /**
     * Runs {@link Page#afterClose} if it did not run yet for this inventory.
     *
     * @param player the player that saw the page
     */
    void afterCloseOnce(PlayerReference player) {
        if (!this.closed) {
            this.closed = true;
            this.page.afterClose(player);
        }
    }

    /**
     * Checks if the menu of this inventory shows these buttons now, or showed them before an update replaced them.
     *
     * @param buttons the buttons
     * @return {@code true} if the buttons are or were the buttons of this inventory
     */
    public boolean shows(Buttons buttons) {
        if (buttons == this.buttons) {
            return true;
        }

        synchronized (this.previousButtons) {
            return this.previousButtons.contains(buttons);
        }
    }

    /**
     * Gets the number of container slots. A form factor with rows has 9 slots per row.
     *
     * @return the number of container slots
     */
    @Override
    public int getContainerSize() {
        PageOptions.FormFactor ff = this.options().formFactor();
        return ff.hasRows() ? this.options().rows() * 9 : ff.slots();
    }

    /**
     * Checks if the inventory has no items.
     *
     * @return the vanilla result if the page is draggable, otherwise {@code false}
     */
    @Override
    public boolean isEmpty() {
        if (this.draggable) {
            return super.isEmpty();
        }
        return false;
    }

    /**
     * Gets the item in the slot. Unless the page is draggable, it gets the display of the button there, as the last
     * update made it.
     *
     * @param index the index of the slot
     * @return the item, or {@link ItemStack#EMPTY} if there is no button
     */
    @Override
    public @NonNull ItemStack getItem(int index) {
        if (this.draggable) {
            return super.getItem(index);
        }

        var display = this.display(index);
        return display == null ? ItemStack.EMPTY : display;
    }

    /**
     * Removes items from the slot if the page is draggable. Otherwise, it sends the menu to the client again.
     *
     * @param index the index of the slot
     * @param count the number of items to remove
     * @return the removed items, or {@link ItemStack#EMPTY} if the page is not draggable
     */
    @Override
    public @NonNull ItemStack removeItem(int index, int count) {
        if (this.draggable) {
            return super.removeItem(index, count);
        }

        this.resetDisplay();
        return ItemStack.EMPTY;
    }

    /**
     * Removes the stack from the slot if the page is draggable. Otherwise, it sends the menu to the client again.
     *
     * @param index the index of the slot
     * @return the removed stack, or {@link ItemStack#EMPTY} if the page is not draggable
     */
    @Override
    public @NonNull ItemStack removeItemNoUpdate(int index) {
        if (this.draggable) {
            return super.removeItemNoUpdate(index);
        }

        this.resetDisplay();
        return ItemStack.EMPTY;
    }

    /**
     * Sets the item in the slot if the page is draggable. Otherwise, it sends the menu to the client again.
     *
     * @param index the index of the slot
     * @param stack the item to set
     */
    @Override
    public void setItem(int index, @NonNull ItemStack stack) {
        if (this.draggable) {
            super.setItem(index, stack);
            return;
        }
        this.resetDisplay();
    }

    /**
     * Marks the whole display of the menu to be sent again, so that the client drops a change it predicted.
     */
    private void resetDisplay() {
        if (this.container != null) {
            this.container.resetDisplay();
        }
    }

    /**
     * Gets the maximum stack size of a slot.
     *
     * @return the vanilla value if the page is draggable, otherwise {@link Integer#MAX_VALUE}
     */
    @Override
    public int getMaxStackSize() {
        if (this.draggable) {
            return super.getMaxStackSize();
        }
        return Integer.MAX_VALUE;
    }

    /**
     * Marks the inventory as changed and calls {@link Page#onChanged}, if the page is draggable. Button displays are
     * never written into the slots, so a change is always a change of a real item.
     */
    @Override
    public void setChanged() {
        if (this.draggable) {
            super.setChanged();
            this.page.onChanged(this.reference, this, false);
        }
    }

    /**
     * Checks if the player can still use the inventory.
     *
     * @param player the player
     * @return the vanilla result if the page is draggable, otherwise {@code false}
     */
    @Override
    public boolean stillValid(@NonNull Player player) {
        if (this.draggable) {
            return super.stillValid(player);
        }
        return false;
    }

    /**
     * Runs the vanilla open logic, but only if the page is draggable.
     *
     * @param player the player that opens the inventory
     */
    @Override
    public void startOpen(@NonNull Player player) {
        if (this.draggable) {
            super.startOpen(player);
        }
    }

    /**
     * Calls {@link Page#onChanged} for the last time and runs the vanilla close logic, but only if the page is
     * draggable.
     *
     * @param player the player that closes the inventory
     */
    @Override
    public void stopOpen(@NonNull Player player) {
        if (this.draggable) {
            this.page.onChanged(this.reference, this, true);
            super.stopOpen(player);
        }
    }

    /**
     * Checks if the item can go in the slot.
     *
     * @param index the index of the slot
     * @param stack the item
     * @return {@code true} only if the page is draggable
     */
    @Override
    public boolean canPlaceItem(int index, @NonNull ItemStack stack) {
        return this.draggable;
    }

    /**
     * Removes all items, but only if the page is draggable.
     */
    @Override
    public void clearContent() {
        if (this.draggable) {
            super.clearContent();
        }
    }

    /**
     * Wraps the ID into the range of existing button groups.
     *
     * @param groupId the ID of the group
     * @return the wrapped ID
     */
    public int resolveGroup(int groupId) {
        return this.buttons.resolveGroup(groupId);
    }

    /**
     * Gets the button group with the ID. The ID wraps into the range of existing groups.
     *
     * @param groupId the ID of the group
     * @return the group
     */
    public Buttons.ButtonPageGroup group(int groupId) {
        return this.buttons.group(groupId);
    }

    /**
     * @return the title, without placeholders replaced. See {@link #displayName()}.
     */
    public Component name() {
        return this.title().compile();
    }

    /**
     * @return the title. Placeholders are replaced if placeholders in pages are enabled.
     */
    public MutableComponent displayName() {
        var title = this.title();
        if (Settings.get().isUsePlaceholdersInPages()) {
            title = AtlantisPlaceholderProxy.replace(this.reference.entityDirect(), title);
        }
        return title.compile();
    }

    /**
     * @return the title of the current page of group 0, without placeholders replaced
     */
    private Text title() {
        var group = this.buttons.baseGroup();
        return this.options.title(group.resolvePage(group.currentPageId()));
    }

    /**
     * @return the page that the inventory shows
     */
    public Page page() {
        return this.page;
    }

    /**
     * Sets the page that the inventory shows.
     *
     * @param page the page
     */
    public void setPage(Page page) {
        this.page = page;
    }

    /**
     * @return the player that sees the page
     */
    public PlayerReference player() {
        return this.reference;
    }

    /**
     * Sets the player that sees the page.
     *
     * @param reference the player
     */
    public void setPlayer(PlayerReference reference) {
        this.reference = reference;
    }

    /**
     * @return the buttons of the page
     */
    public Buttons buttons() {
        return this.buttons;
    }

    /**
     * Sets the buttons of the page.
     *
     * @param buttons the buttons
     */
    public void setButtons(Buttons buttons) {
        var old = this.buttons;
        if (old != null && old != buttons) {
            synchronized (this.previousButtons) {
                this.previousButtons.add(old);
            }
        }

        this.buttons = buttons;
    }

    /**
     * @return {@code true} if players can move items in and out of the page
     */
    public boolean isDraggable() {
        return this.draggable;
    }

    /**
     * Sets if players can move items in and out of the page.
     *
     * @param draggable {@code true} to let players move items
     */
    public void setDraggable(boolean draggable) {
        this.draggable = draggable;
    }

    /**
     * @return {@code true} if {@link Page#afterClose} already ran
     */
    public boolean isClosed() {
        return this.closed;
    }

    /**
     * Sets if the page is closed.
     *
     * @param closed {@code true} if {@link Page#afterClose} already ran
     */
    public void setClosed(boolean closed) {
        this.closed = closed;
    }

    /**
     * Does nothing. It exists for Arclight.
     */
    public void setMaxStackSize(int size) {
        // Arclight hack
    }
}