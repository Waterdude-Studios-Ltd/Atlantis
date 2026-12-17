package de.waterdu.atlantis.ui.internal;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.meta.PageEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.Button;
import de.waterdu.atlantis.ui.api.Click;
import de.waterdu.atlantis.util.concurrency.Concurrency;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.core.NonNullList;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.NonNull;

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
    private static final Button OUTSIDE_SCREEN_BUTTON = Button.emptyButton(OUTSIDE_SCREEN_INDEX);

    protected List<ItemStack> inventoryItemStacks = NonNullList.create();
    protected List<Slot> inventorySlots = new ArrayList<>();

    protected final AtlantisInventoryInternal inventory;
    protected Click previousClick = null;
    protected volatile boolean forceAll = false;
    private volatile boolean titleChanged = false;
    private CloseReason closeReason = CloseReason.PLAYER;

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
     * start or end outside the screen do not.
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

        if (slot != OUTSIDE_SCREEN_INDEX || clickTypeIn == ClickType.PICKUP) {
            var button = this.resolveButton(slot);
            var group = this.inventory.group(button.group());
            var click = Click.make(
                    this.inventory.player(),
                    this.inventory.buttons(),
                    slot,
                    group.currentPageId(),
                    button.group(),
                    Click.Button.get(dragType, clickTypeIn),
                    Click.Style.get(clickTypeIn),
                    this.previousClick
            );
            this.previousClick = click;
            this.pressButton(slot, button, click);
        }

        if (this.inventory.isDraggable()) {
            if (clickTypeIn != ClickType.CLONE || !this.inventory.showsButton(slot)) {
                super.clicked(slot, dragType, clickTypeIn, player);
            }
            return;
        }

        this.resetClientState(serverPlayer);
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
     * presses left, it uses a press and locks the player until the next display update. Then, on
     * {@link Atlantis#THREAD_POOL}, it emits {@link UEvent#PRESS_PAGE}, and if no listener cancels it, the page and
     * the button receive the click in one task on the server thread, if {@link Page#acceptsClick} lets it through
     * there. Two clicks in the same tick cannot both pass, and a locked player uses no press.
     *
     * @param slot the index of the clicked slot
     * @param button the clicked button
     * @param click the click
     */
    private void pressButton(final int slot, final Button button, final Click click) {
        var player = this.inventory.player();
        if (AtlantisUI.LOCKED.contains(player.uuid())) {
            return;
        }

        if (button.presses() != Integer.MIN_VALUE && button.presses() <= 0) {
            return;
        }

        if (button.presses() > 0) {
            button.changePresses(-1);
        }

        AtlantisUI.LOCKED.add(player.uuid());
        var page = this.inventory.page();
        Atlantis.THREAD_POOL.submit(() -> {
            if (Mods.modLoader().event(UEvent.PRESS_PAGE).emit(new PageEventPayload.Press(player, page, button, click)).cancelled()) {
                return;
            }

            Concurrency.sync(() -> {
                if (!page.acceptsClick(player, button)) {
                    return;
                }

                page.onButtonClick(player, slot, click);
                button.performOnClick(button.isAsync(), page, click);
            });
        });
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
     * Runs the close hooks for the {@link CloseReason} that was set. Vanilla calls this from its close path, and then
     * puts the player back in their inventory menu.
     * <ul>
     *     <li>{@link CloseReason#REPLACED}: no hooks run.</li>
     *     <li>{@link CloseReason#FORCED}, also for a player that disconnected: {@link de.waterdu.atlantis.ui.api.Page#onClose}
     *     and {@link UEvent#DESTRUCT_PAGE} run but cannot refuse, then {@code afterClose} runs once.</li>
     *     <li>{@link CloseReason#PLAYER}: if the page refuses with {@code onClose}, or a listener cancels
     *     {@link UEvent#DESTRUCT_PAGE}, the same inventory opens again on the next tick. Otherwise {@code afterClose}
     *     runs once.</li>
     * </ul>
     * A draggable page gets {@code onChanged} with {@code closed} set, unless it opens again. The client gets the
     * real contents of the player inventory again, because the page showed buttons there, and
     * {@link CreativeSlotGuard} refuses creative slot packets until the client has them.
     *
     * @param playerIn the player that closes the menu
     */
    @Override
    public void removed(@NonNull Player playerIn) {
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

        var reason = player.hasDisconnected() ? CloseReason.FORCED : this.closeReason;
        var reference = PlayerReference.get(player);
        var page = this.inventory.page();
        switch (reason) {
            case REPLACED -> this.inventory.stopOpen(player);
            case FORCED -> {
                page.onClose(reference);
                Mods.modLoader().event(UEvent.DESTRUCT_PAGE).emit(new PageEventPayload.Destruct(reference, page));
                this.inventory.stopOpen(player);
                this.inventory.afterCloseOnce(reference);
            }
            case PLAYER -> {
                if (!page.onClose(reference) || Mods.modLoader().event(UEvent.DESTRUCT_PAGE).emit(new PageEventPayload.Destruct(reference, page)).cancelled()) {
                    AtlantisUI.reopen(player, this.inventory);
                } else {
                    this.inventory.stopOpen(player);
                    this.inventory.afterCloseOnce(reference);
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
     * but only if this menu is still the open menu of the player. The send also removes the player from
     * {@link AtlantisUI#LOCKED}. On a draggable page, the vanilla sync sends the slots that show buttons. After
     * {@link #updateTitle()}, it sends the title, then the whole menu.
     *
     * @param player the player that sees the page
     * @param onDone runs on the server thread when the update ends, also if nothing is sent
     */
    void sendUpdate(PlayerReference player, Runnable onDone) {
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

                AtlantisUI.LOCKED.remove(player.uuid());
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
