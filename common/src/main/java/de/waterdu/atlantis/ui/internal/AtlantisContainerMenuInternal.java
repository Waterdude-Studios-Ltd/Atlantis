package de.waterdu.atlantis.ui.internal;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.meta.PageEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.Click;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.util.concurrency.Concurrency;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.core.NonNullList;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Shows an Atlantis page as a container menu. Clicks go to the page buttons. Unless the page is draggable, players
 * cannot move items, and the player inventory slots also show page buttons. On a draggable page, the slots that hold
 * a button only show it; players cannot take or place items there.
 * <p>
 * The menu is read and changed only on the server thread. It leaves through the vanilla close path, and
 * {@link #removed} acts on the {@link CloseReason} that was set before.
 */
public class AtlantisContainerMenuInternal extends AbstractContainerMenu implements AtlantisContainerMenu {

    /**
     * The slot ID that vanilla sends for a click outside the screen.
     */
    public static final int OUTSIDE_SCREEN_INDEX = -999;
    /**
     * The time in which the vanilla client makes two presses a double click, in milliseconds.
     */
    public static final long CLIENT_DOUBLE_CLICK = 250;
    private static final Button OUTSIDE_SCREEN_BUTTON = Button.emptyButton(OUTSIDE_SCREEN_INDEX);

    protected List<ItemStack> inventoryItemStacks = NonNullList.create();
    protected List<Slot> inventorySlots = new ArrayList<>();

    protected final AtlantisInventoryInternal inventory;
    protected @Nullable Click previousClick = null;
    protected volatile boolean forceAll = false;
    private volatile boolean titleChanged = false;
    private CloseReason closeReason = CloseReason.PLAYER;
    private boolean removed = false;
    private final LeftPresses leftPresses = new LeftPresses();
    private boolean mayPutBack = false;

    /**
     * Creates the menu and adds its slots. A draggable page uses the real player inventory slots. Other pages use
     * page slots in their place. A form factor without the player inventory, such as a lectern, gets only its
     * container slots.
     *
     * @param inventory the page inventory
     * @param player the player that opens the menu
     * @param containerId the container ID of the menu, which must differ from the ID of the previous menu
     */
    public AtlantisContainerMenuInternal(AtlantisInventoryInternal inventory, Player player, int containerId) {
        super(inventory.options().formFactor().getType(inventory.options()), containerId);

        var playerInventory = player.getInventory();

        this.inventory = inventory;
        inventory.setContainer(this);
        inventory.startOpen(player);
        var draggable = inventory.isDraggable();

        var slot = 0;
        if (inventory.options().formFactor().hasRows()) {
            var numRows = inventory.getContainerSize() / 9;
            var dy = (numRows - 4) * 18;

            for (var y = 0; y < numRows; ++y) {
                for (var x = 0; x < 9; ++x) {
                    this.addSlot(new AtlantisSlotInternal(inventory, draggable ? x + y * 9 : slot++, 8 + x * 18, 18 + y * 18));
                }
            }

            for (var y = 0; y < 3; ++y) {
                for (var x = 0; x < 9; ++x) {
                    if (draggable) {
                        this.addSlot(new Slot(playerInventory, x + y * 9 + 9, 8 + x * 18, 103 + y * 18 + dy));
                    } else {
                        this.addSlot(new AtlantisSlotInternal(inventory, slot++, 8 + x * 18, 103 + y * 18 + dy));
                    }
                }
            }

            for (var x = 0; x < 9; ++x) {
                if (draggable) {
                    this.addSlot(new Slot(playerInventory, x, 8 + x * 18, 161 + dy));
                } else {
                    this.addSlot(new AtlantisSlotInternal(inventory, slot++, 8 + x * 18, 161 + dy));
                }
            }
        } else {
            for (var j = 0; j < this.inventory.getContainerSize(); ++j) {
                this.addSlot(new AtlantisSlotInternal(this.inventory, draggable ? j : slot++, 0, 0));
            }

            if (!inventory.options().formFactor().hasPlayerInventory()) {
                return;
            }

            for (var y = 0; y < 3; ++y) {
                for (var x = 0; x < 9; ++x) {
                    if (draggable) {
                        this.addSlot(new Slot(playerInventory, x + y * 9 + 9, 8 + x * 18, y * 18 + 51));
                    } else {
                        this.addSlot(new AtlantisSlotInternal(inventory, slot++, 8 + x * 18, y * 18 + 51));
                    }
                }
            }

            for (var x = 0; x < 9; ++x) {
                if (draggable) {
                    this.addSlot(new Slot(playerInventory, x, 8 + x * 18, 109));
                } else {
                    this.addSlot(new AtlantisSlotInternal(inventory, slot++, 8 + x * 18, 109));
                }
            }
        }
    }

    /**
     * Adds the slot to the menu and to {@link #inventorySlots}. For a page that is not draggable, it also sets the
     * slot index.
     *
     * @param slotIn the slot to add
     * @return the added slot
     */
    @Override
    protected @NonNull Slot addSlot(@NonNull Slot slotIn) {
        if (this.inventory.isDraggable()) {
            var slot = super.addSlot(slotIn);
            this.inventorySlots.add(slot);
            this.inventoryItemStacks.add(ItemStack.EMPTY);
            return slot;
        }

        slotIn.index = this.inventorySlots.size();
        this.inventorySlots.add(slotIn);
        this.inventoryItemStacks.add(ItemStack.EMPTY);
        super.addSlot(slotIn);

        return slotIn;
    }

    /**
     * @return the inventory that holds the page and its buttons
     */
    @Override
    public AtlantisInventoryInternal atlantisInventory() {
        return this.inventory;
    }

    /**
     * @return the last click of the player on this menu, or {@code null} if there was none
     */
    public @Nullable Click lastClick() {
        return this.previousClick;
    }

    /**
     * Takes the last click of the menu that showed the same page before, so that a quick second click is the second click of
     * a double click here too. The other state of the clicks needs no copy: the client opens a new screen, which starts
     * without a last press, and the game drops a click with the container ID of the old menu. The click gets the buttons of
     * this menu, so that nothing of the old inventory stays.
     *
     * @param click the last click of the old menu, or {@code null} for a page that did not show before
     */
    public void keepLastClick(@Nullable Click click) {
        this.previousClick = click == null ? null : new Click(click.player(), this.inventory.buttons(), click.index(), click.page(), click.group(), click.button(), click.style(), click.rate(), click.time());
    }

    /**
     * Sets why the menu closes next. Set it on the server thread, just before the menu closes.
     *
     * @param closeReason the reason
     */
    public void setCloseReason(CloseReason closeReason) {
        this.closeReason = closeReason;
    }

    /**
     * @return why the menu closes next. {@link CloseReason#PLAYER} unless Atlantis set another reason.
     */
    public CloseReason closeReason() {
        return this.closeReason;
    }

    /**
     * Checks if the player can still use the menu.
     *
     * @param playerIn the player
     * @return always {@code true}
     */
    @Override
    public boolean stillValid(@NonNull Player playerIn) {
        return true;
    }

    /**
     * Moves the stack between the page and the player inventory if the page is draggable. A slot that shows a button
     * moves nothing. On other pages, it resets the display and moves nothing.
     *
     * @param player the player that moves the stack
     * @param index the index of the clicked slot
     * @return a copy of the moved stack, or {@link ItemStack#EMPTY} if nothing moves
     */
    @Override
    public @NonNull ItemStack quickMoveStack(@NonNull Player player, int index) {
        if (this.inventory.isDraggable()) {
            if (this.inventory.showsButton(index)) {
                return ItemStack.EMPTY;
            }

            var stackCopy = ItemStack.EMPTY;
            var slot = this.slots.get(index);
            if (slot.hasItem()) {
                var stack = slot.getItem();
                stackCopy = stack.copy();

                if (index < this.inventory.getContainerSize()) {
                    if (!this.moveItemStackTo(stack, this.inventory.getContainerSize(), this.slots.size(), true)) {
                        return ItemStack.EMPTY;
                    }
                } else if (!this.moveItemStackTo(stack, 0, this.inventory.getContainerSize(), false)) {
                    return ItemStack.EMPTY;
                }

                if (stack.isEmpty()) {
                    slot.set(ItemStack.EMPTY);
                } else {
                    slot.setChanged();
                }
            }

            return stackCopy;
        }

        this.resetDisplay();
        return ItemStack.EMPTY;
    }

    /**
     * Makes a {@link Click} and sends it to the button in the slot. Runs on the server thread. A draggable page also
     * runs the vanilla click logic, except a creative middle click on a slot that shows a button. Other pages reset
     * the client state instead. Only a normal click outside the screen runs the outside-screen button; drags that
     * start or end outside the screen do not. The client sends a click outside the screen as {@link ClickType#THROW} if
     * the cursor is empty, else as {@link ClickType#PICKUP}. A {@link ClickType#PICKUP_ALL}, which the client sends
     * when the player releases the mouse button of a double click, is a normal left {@link Click.Rate#DOUBLE} click if the
     * second press did not arrive or was dropped by the lock (see {@link LeftPresses}). Else it reaches no button. A click
     * that the lock drops does not count as the first click of a double click.
     *
     * @param slot the index of the clicked slot, or {@link #OUTSIDE_SCREEN_INDEX}
     * @param dragType the mouse button, hotbar key or drag state that vanilla sends
     * @param clickTypeIn the type of click
     * @param player the player that clicks
     */
    @Override
    public void clicked(int slot, int dragType, @NonNull ClickType clickTypeIn, @NonNull Player player) {
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return;
        }

        var outside = slot == OUTSIDE_SCREEN_INDEX;
        var release = clickTypeIn == ClickType.PICKUP_ALL;
        var leftPress = slot >= 0 && dragType == 0 && (clickTypeIn == ClickType.PICKUP || clickTypeIn == ClickType.QUICK_MOVE);
        this.mayPutBack = leftPress && clickTypeIn == ClickType.PICKUP && this.getSlot(slot).hasItem();
        var used = false;
        if (release ? this.leftPresses.release(slot, AtlantisContainerMenuInternal.doubleClickLimit()) : !outside || clickTypeIn == ClickType.PICKUP || clickTypeIn == ClickType.THROW) {
            var type = outside || release ? ClickType.PICKUP : clickTypeIn;
            var button = this.resolveButton(slot);
            var group = this.inventory.group(button.group());
            var click = Click.make(
                    this.inventory.player(),
                    this.inventory.buttons(),
                    slot,
                    group.currentPageId(),
                    button.group(),
                    Click.Button.get(dragType, type),
                    Click.Style.get(type),
                    this.previousClick
            );
            if (release) {
                click = new Click(click, Click.Rate.DOUBLE, click.time());
            }

            used = this.pressButton(slot, button, click);
            if (used) {
                this.previousClick = click;
            }
        }

        if (leftPress) {
            this.leftPresses.press(slot, PageClock.millis(this.inventory.player().uuid()), used);
        } else if (clickTypeIn != ClickType.SWAP && (outside || clickTypeIn != ClickType.THROW)) {
            this.leftPresses.clear();
        }

        if (this.inventory.isDraggable()) {
            if (clickTypeIn != ClickType.CLONE || !this.inventory.showsButton(slot)) {
                super.clicked(slot, dragType, clickTypeIn, player);
            }

            if (clickTypeIn == ClickType.SWAP && dragType == Inventory.SLOT_OFFHAND) {
                this.sendOffhand(serverPlayer);
            }
            return;
        }

        this.resetClientState(serverPlayer);
    }

    /**
     * Gets the longest time between the two presses of a double click of the client, as the server sees them. It is longer
     * than the time of the client, because the network and a slow tick can stretch it.
     *
     * @return the time in milliseconds
     */
    private static long doubleClickLimit() {
        return Math.max(Settings.get().getDoubleClickDelay(), CLIENT_DOUBLE_CLICK) + CLIENT_DOUBLE_CLICK;
    }

    /**
     * Sets what the client has on its cursor after the click that it predicted. Vanilla calls it after {@link #clicked}. An
     * empty cursor after a press on a slot with an item tells that the press put the item back.
     *
     * @param stack the item on the cursor of the client
     */
    @Override
    public void setRemoteCarried(@NonNull ItemStack stack) {
        super.setRemoteCarried(stack);

        if (this.mayPutBack && stack.isEmpty()) {
            this.leftPresses.putBack();
        }

        this.mayPutBack = false;
    }

    /**
     * Sends the real offhand item. The client predicts a swap with the offhand key, but the offhand is no slot of this
     * menu, so the vanilla sync does not correct it after a refused swap.
     *
     * @param serverPlayer the player who pressed the offhand key
     */
    private void sendOffhand(ServerPlayer serverPlayer) {
        var menu = serverPlayer.inventoryMenu;
        serverPlayer.connection.send(new ClientboundContainerSetSlotPacket(menu.containerId, menu.incrementStateId(), InventoryMenu.SHIELD_SLOT, serverPlayer.getOffhandItem().copy()));
    }

    /**
     * Gets the button in the slot.
     *
     * @param slot the index of the slot, or {@link #OUTSIDE_SCREEN_INDEX}
     * @return the button, or an empty button for a click outside the screen
     */
    private Button resolveButton(int slot) {
        return slot == OUTSIDE_SCREEN_INDEX ? OUTSIDE_SCREEN_BUTTON : this.inventory.buttons().button(slot);
    }

    /**
     * Clears the carried item on the client and sends the menu contents again, because the client predicted the
     * click.
     *
     * @param serverPlayer the player to reset
     */
    private void resetClientState(ServerPlayer serverPlayer) {
        serverPlayer.connection.send(new ClientboundContainerSetSlotPacket(-1, this.incrementStateId(), 0, ItemStack.EMPTY));
        this.sendAllDataToRemote();
    }

    /**
     * Uses the click on the server thread: if the player is not in {@link AtlantisUI#LOCKED} and the button has
     * presses left for this page session, it locks the player and uses a press. Then, on
     * {@link Atlantis#THREAD_POOL}, it emits {@link UEvent#PRESS_PAGE}, and if no listener cancels it, the click goes
     * back to the server thread and to {@link #runClick}. The lock stays until the handlers ended and a display update
     * that started after that was sent, so a second click cannot pass the same lock, and a locked player uses no
     * press.
     *
     * @param slot the index of the clicked slot
     * @param button the clicked button
     * @param click the click
     * @return {@code true} if the click passed the lock and used a press
     */
    private boolean pressButton(final int slot, final Button button, final Click click) {
        var player = this.inventory.player();
        var now = PageClock.nanos(player.uuid());
        if (ClickLocks.isLocked(player.uuid(), now) || !this.inventory.usePress(button)) {
            return false;
        }

        var page = this.inventory.page();
        var lock = ClickLocks.lock(player.uuid(), page, this.inventory.owner(), now);
        Atlantis.THREAD_POOL.submit(() -> {
            var passed = false;
            try {
                passed = !Mods.modLoader().event(UEvent.PRESS_PAGE).emit(new PageEventPayload.Press(player, page, button, click)).cancelled();
            } finally {
                if (passed) {
                    Concurrency.sync(() -> AtlantisContainerMenuInternal.runClick(page, slot, button, click, lock));
                } else {
                    AtlantisContainerMenuInternal.endLock(page, click, lock);
                }
            }
        });
        return true;
    }

    /**
     * Ends the lock of a click in a task of the server thread.
     *
     * @param page the page of the click
     * @param click the click
     * @param lock the lock of the click
     */
    private static void endLock(Page page, Click click, ClickLocks.ClickLock lock) {
        Concurrency.sync(() -> ClickLocks.end(lock, AtlantisUI.openPage(click.player()) == page));
    }

    /**
     * Gives a click to the page and then to its button, on the server thread. The click does nothing if its page is no
     * longer the open page of the player, or if {@link Page#acceptsClick} refuses it. The page is compared, not the
     * menu, because a refresh shows the same page in a new menu. The handlers of the button run in a task of their own, on
     * {@link Atlantis#THREAD_POOL} for an async button, else on the server thread, after the page is checked again. The
     * lock ends when the handlers end, also if one throws.
     *
     * @param page the page of the click
     * @param slot the index of the clicked slot
     * @param button the clicked button
     * @param click the click
     * @param lock the lock of the click
     */
    private static void runClick(Page page, int slot, Button button, Click click, ClickLocks.ClickLock lock) {
        var player = click.player();
        var passed = false;
        try {
            if (AtlantisUI.openPage(player) == page && page.acceptsClick(player, button)) {
                page.onButtonClick(player, slot, click);
                passed = true;
            }
        } finally {
            if (!passed) {
                AtlantisContainerMenuInternal.endLock(page, click, lock);
            }
        }

        if (!passed) {
            return;
        }

        Runnable handlers = () -> {
            try {
                AtlantisContainerMenuInternal.runButton(page, button, click);
            } finally {
                AtlantisContainerMenuInternal.endLock(page, click, lock);
            }
        };
        if (button.isAsync()) {
            Concurrency.async(handlers);
        } else {
            Concurrency.sync(handlers);
        }
    }

    /**
     * Runs the handlers of the button on the current thread, if the page of the click is still open.
     *
     * @param page the page of the click
     * @param button the clicked button
     * @param click the click
     */
    private static void runButton(Page page, Button button, Click click) {
        if (AtlantisUI.openPage(click.player()) == page) {
            button.runClickTasks(page, click);
        }
    }

    /**
     * Moves the stack into the slot range with the vanilla logic, but only if the page is draggable. Slots that show
     * a button are skipped.
     *
     * @param stack the stack to move
     * @param start the first slot index of the range
     * @param end the slot index after the end of the range
     * @param backwards {@code true} to fill the range from the end
     * @return {@code true} if a part of the stack moved. Always {@code false} if the page is not draggable.
     */
    @Override
    protected boolean moveItemStackTo(@NonNull ItemStack stack, int start, int end, boolean backwards) {
        if (!this.inventory.isDraggable()) {
            return false;
        }

        var moved = false;
        var runStart = backwards ? end : start;
        if (backwards) {
            for (var index = end - 1; index >= start - 1; index--) {
                if (index < start || this.inventory.showsButton(index)) {
                    if (runStart > index + 1) {
                        moved |= super.moveItemStackTo(stack, index + 1, runStart, true);
                    }

                    runStart = index;
                }
            }
        } else {
            for (var index = start; index <= end; index++) {
                if (index == end || this.inventory.showsButton(index)) {
                    if (index > runStart) {
                        moved |= super.moveItemStackTo(stack, runStart, index, false);
                    }

                    runStart = index + 1;
                }
            }
        }

        return moved;
    }

    /**
     * Checks if a double click can collect items from the slot.
     *
     * @param stack the stack that the player collects
     * @param slotIn the slot to collect from
     * @return the vanilla result if the page is draggable and the slot shows no button, otherwise {@code false}
     */
    @Override
    public boolean canTakeItemForPickAll(@NonNull ItemStack stack, @NonNull Slot slotIn) {
        if (this.inventory.isDraggable() && !this.inventory.showsButton(slotIn.index)) {
            return super.canTakeItemForPickAll(stack, slotIn);
        }
        return false;
    }

    /**
     * Ends the page for the {@link CloseReason} that was set. Vanilla calls this from its close path, and then puts the
     * player back in their inventory menu. Only the first call for a menu has an effect, so a close hook that closes
     * the menu does not run the hooks again. An exception of a hook is logged and stops nothing.
     * <ul>
     *     <li>{@link CloseReason#REPLACED}: a draggable page gets {@code onChanged} with {@code closed} set. No other
     *     hook runs.</li>
     *     <li>{@link CloseReason#FORCED}, also for a player that disconnected:
     *     {@link AtlantisInventoryInternal#askToClose} runs {@code onClose} and {@link UEvent#DESTRUCT_PAGE}, which
     *     cannot refuse, then {@link AtlantisInventoryInternal#end} runs the last hooks.</li>
     *     <li>{@link CloseReason#PLAYER}: if the page refuses with {@code onClose}, or a listener cancels
     *     {@link UEvent#DESTRUCT_PAGE}, the same inventory opens again on the next tick. Otherwise
     *     {@link AtlantisInventoryInternal#end} runs the last hooks.</li>
     * </ul>
     * The client gets the real contents of the player inventory again, because the page showed buttons there, and
     * {@link CreativeSlotGuard} refuses creative slot packets until the client has them.
     *
     * @param playerIn the player that closes the menu
     */
    @Override
    public void removed(@NonNull Player playerIn) {
        if (this.removed) {
            return;
        }

        this.removed = true;
        ClickLocks.releaseEnded(playerIn.getUUID());
        super.removed(playerIn);

        if (!(playerIn instanceof ServerPlayer player)) {
            this.inventory.stopOpen(playerIn);
            return;
        }

        if (!this.inventory.isDraggable()) {
            player.inventoryMenu.sendAllDataToRemote();
            if (!player.hasDisconnected() && this.inventory.options().formFactor().hasPlayerInventory()) {
                CreativeSlotGuard.start(player);
            }
        }

        switch (player.hasDisconnected() ? CloseReason.FORCED : this.closeReason) {
            case REPLACED -> this.inventory.stopOpen(player);
            case FORCED -> {
                this.inventory.askToClose(true);
                this.inventory.end();
            }
            case PLAYER -> {
                if (this.inventory.askToClose(false)) {
                    this.inventory.end();
                } else {
                    AtlantisUI.reopen(player, this.inventory);
                }
            }
        }
    }

    /**
     * Sets the item in the slot, but only if the page is draggable.
     *
     * @param slotId the index of the slot
     * @param stateId the state ID of the menu
     * @param stack the item to set
     */
    @Override
    public void setItem(int slotId, int stateId, @NonNull ItemStack stack) {
        if (this.inventory.isDraggable()) {
            super.setItem(slotId, stateId, stack);
        }
    }

    /**
     * Checks if a drag can put items in the slot.
     *
     * @param slot the slot
     * @return the vanilla result if the page is draggable and the slot shows no button, otherwise {@code false}
     */
    @Override
    public boolean canDragTo(@NonNull Slot slot) {
        if (this.inventory.isDraggable() && !this.inventory.showsButton(slot.index)) {
            return super.canDragTo(slot);
        }
        return false;
    }

    /**
     * Marks the whole display for an update.
     */
    public void resetDisplay() {
        this.updateDisplay(true);
    }

    /**
     * Marks the display of the page player for an update.
     *
     * @param forceAll {@code true} sends the whole menu again, instead of only the changed buttons
     */
    public void updateDisplay(boolean forceAll) {
        this.updateDisplay(this.inventory.player(), forceAll);
    }

    /**
     * Marks the whole display to be sent again by the next update. The next update always sends the buttons that
     * changed.
     *
     * @param player not used
     * @param forceAll {@code true} sends the whole menu again, instead of only the changed buttons
     */
    @Override
    public void updateDisplay(PlayerReference player, boolean forceAll) {
        if (forceAll) {
            this.forceAll = true;
        }
    }

    /**
     * Marks the title to be sent again by the next update, together with the whole display. The client opens the
     * screen again with the same container ID, so the page does not close.
     */
    public void updateTitle() {
        this.titleChanged = true;
        this.forceAll = true;
    }

    /**
     * Makes the button displays on the calling thread, which is a pool thread, then sends them on the server thread,
     * but only if this menu is still the open menu of the player. Then it runs {@code release}. On a draggable page, the
     * vanilla sync sends the slots that show buttons. After {@link #updateTitle()}, it sends the title, then the whole
     * menu.
     *
     * @param player the player that sees the page
     * @param release releases the player from {@link AtlantisUI#LOCKED}, from {@link ClickLocks#startUpdate}
     * @param onDone runs on the server thread when the update ends, also if nothing is sent
     */
    void sendUpdate(PlayerReference player, Runnable release, Runnable onDone) {
        var entity = player.entity();
        if (entity == null) {
            onDone.run();
            return;
        }

        var title = this.titleChanged;
        this.titleChanged = false;
        var force = this.forceAll;
        this.forceAll = false;
        var previous = this.inventory.displays();
        var next = this.inventory.makeDisplays(player, force);
        Concurrency.sync(() -> {
            try {
                if (entity.containerMenu != this) {
                    return;
                }

                this.inventory.setDisplays(next);

                if (title) {
                    var options = this.inventory.options();
                    entity.connection.send(new ClientboundOpenScreenPacket(this.containerId, options.formFactor().getType(options), this.inventory.displayName()));
                    this.sendAllDataToRemote();
                } else if (this.inventory.isDraggable()) {
                    this.broadcastChanges();
                } else if (force) {
                    this.sendAllDataToRemote();
                } else {
                    for (var i = 0; i < next.length; i++) {
                        if (previous == null || i >= previous.length || next[i] != previous[i]) {
                            entity.connection.send(new ClientboundContainerSetSlotPacket(this.containerId, this.incrementStateId(), i, next[i]));
                        }
                    }
                }

                release.run();
            } finally {
                onDone.run();
            }
        });
    }

    /**
     * Gets the slot from {@link #inventorySlots}. An index past the end gets the last slot.
     *
     * @param slotId the index of the slot
     * @return the slot
     */
    @Override
    public @NonNull Slot getSlot(int slotId) {
        return this.inventorySlots.get(Math.min(this.inventorySlots.size() - 1, slotId));
    }

    /**
     * Sends the changed slots to the client, but only if the page is draggable.
     */
    @Override
    public void broadcastChanges() {
        if (this.inventory.isDraggable()) {
            super.broadcastChanges();
        }
    }

    /**
     * Gets the item that the player carries with the cursor.
     *
     * @return the carried item if the page is draggable, otherwise {@link ItemStack#EMPTY}
     */
    @Override
    public @NonNull ItemStack getCarried() {
        if (this.inventory.isDraggable()) {
            return super.getCarried();
        }
        return ItemStack.EMPTY;
    }

    /**
     * @return the item stacks of the menu slots
     */
    public List<ItemStack> getInventoryItemStacks() {
        return this.inventoryItemStacks;
    }

    /**
     * Sets the item stacks of the menu slots.
     *
     * @param inventoryItemStacks the item stacks
     */
    public void setInventoryItemStacks(List<ItemStack> inventoryItemStacks) {
        this.inventoryItemStacks = inventoryItemStacks;
    }

    /**
     * @return the slots of the menu
     */
    public List<Slot> getInventorySlots() {
        return this.inventorySlots;
    }

    /**
     * Sets the slots of the menu.
     *
     * @param inventorySlots the slots
     */
    public void setInventorySlots(List<Slot> inventorySlots) {
        this.inventorySlots = inventorySlots;
    }
}
