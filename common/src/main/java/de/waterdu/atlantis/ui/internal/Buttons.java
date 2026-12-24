package de.waterdu.atlantis.ui.internal;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.collection.ArrayUtils;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Holds the buttons of an open page. Buttons are put in groups, and each group has one or more pages. Only the
 * current page of each group is visible.
 * <p>
 * Threads can change and read it at the same time, because the suppliers of
 * {@link de.waterdu.atlantis.ui.api.button.ButtonCollector#collectLater} set their buttons while the page is open. The changes
 * hold the lock of this object, and the groups and pages can be read during a change.
 */
public class Buttons {

    private static final Button EMPTY_BUTTON = Button.emptyButton();

    private final PageOptions options;
    private final int initialSize;
    private final int initialGroupCount;
    private final PlayerReference player;

    private final Map<Integer, ButtonPageGroup> groups;

    private final ButtonPageGroup baseGroup;
    private final Button[] emptyButtons;

    /**
     * Creates the buttons with at least one group at the start. More groups are made when a button needs them.
     *
     * @param options the options of the page
     * @param size the number of container slots
     * @param groups the number of groups to make at the start, at least 1
     * @param player the player that sees the page
     */
    public Buttons(PageOptions options, int size, int groups, ServerPlayer player) {
        this.options = options;
        this.initialSize = size;
        this.initialGroupCount = Math.max(1, groups);
        this.player = PlayerReference.get(player);
        this.groups = new ConcurrentSkipListMap<>();

        for (var group = 0; group < this.initialGroupCount; group++) {
            this.groups.put(group, new ButtonPageGroup(group, this.initialSize, this.player, this.options));
        }

        this.baseGroup = this.group(0);
        this.emptyButtons = ArrayUtils.arrayOf(Button.class, this.initialSize + Inventory.INVENTORY_SIZE, Button::emptyButton);
    }

    /**
     * Creates an array of empty buttons, each with its own index.
     *
     * @param size the length of the array
     * @param pageId the page of the buttons
     * @return the new array
     */
    private static Button[] makeEmptyButtonArray(int size, int pageId) {
        var buttons = new Button[size];
        for (var i = 0; i < size; i++) {
            buttons[i] = Button.emptyButton(i, pageId);
        }
        return buttons;
    }

    /**
     * Gets the container buttons of page 0 of group 0.
     *
     * @return the backing array. Changes to it change the page.
     */
    public Button[] containerButtons() {
        return this.containerButtons(0, 0);
    }

    /**
     * @return the backing array. Changes to it change the page.
     */
    public Button[] containerButtons(int groupId, int pageId) {
        return this.groups.get(this.resolveGroup(groupId)).page(pageId).container;
    }

    /**
     * Copies the buttons into the container of page 0 of group 0. Their update tasks are not registered.
     *
     * @param buttons the buttons to copy
     */
    public void setContainerButtons(Button[] buttons) {
        this.setContainerButtons(buttons, 0, 0);
    }

    /**
     * Copies the buttons into the page. Their update tasks are not registered.
     */
    public synchronized void setContainerButtons(Button[] buttons, int groupId, int pageId) {
        var groupButtons = this.groups.get(this.resolveGroup(groupId)).page(pageId).container;
        System.arraycopy(buttons, 0, groupButtons, 0, groupButtons.length);
    }

    /**
     * Gets the player inventory buttons of page 0 of group 0.
     *
     * @return the backing array. Changes to it change the page.
     */
    public Button[] inventoryButtons() {
        return this.inventoryButtons(0, 0);
    }

    /**
     * @return the backing array. Changes to it change the page.
     */
    public Button[] inventoryButtons(int groupId, int pageId) {
        return this.groups.get(this.resolveGroup(groupId)).page(pageId).inventory;
    }

    /**
     * Copies the buttons into the player inventory of page 0 of group 0. Their update tasks are not registered.
     *
     * @param buttons the buttons to copy
     */
    public void setInventoryButtons(Button[] buttons) {
        this.setInventoryButtons(buttons, 0, 0);
    }

    /**
     * Copies the buttons into the page. Their update tasks are not registered.
     */
    public synchronized void setInventoryButtons(Button[] buttons, int groupId, int pageId) {
        var inventoryButtons = this.groups.get(this.resolveGroup(groupId)).page(pageId).inventory;
        System.arraycopy(buttons, 0, inventoryButtons, 0, inventoryButtons.length);
    }

    /**
     * Runs the consumer for each button on each page of each group.
     *
     * @param counter the counter for the first button
     * @param forEach the consumer to run
     * @return the counter that the last call returned
     */
    public int forEachButton(int counter, ButtonConsumer forEach) {
        for (var group : this.groups.values()) {
            counter = group.forEachButton(counter, forEach);
        }
        return counter;
    }

    /**
     * Runs the consumer for each button on the current page of each group.
     *
     * @param counter the counter for the first button
     * @param forEach the consumer to run
     * @return the counter that the last call returned
     */
    public int forEachVisibleButton(int counter, ButtonConsumer forEach) {
        for (var group : this.groups.values()) {
            counter = group.currentPage().forEachButton(counter, group.group, forEach);
        }
        return counter;
    }

    /**
     * Runs the update tasks of the buttons on the current page of each group, as they are placed now. A task that a
     * button gets later, also from a click handler or {@link de.waterdu.atlantis.ui.api.page.Page#onUpdate}, runs from the
     * next update on. The tasks of a button are read from a copy, so a task can end itself. A task that more than one
     * viewer shares runs at most once for each tick.
     *
     * @param tick the game time of the update
     */
    public void invokeUpdateTasks(long tick) {
        var visible = Collections.newSetFromMap(new IdentityHashMap<Button, Boolean>());
        this.forEachVisibleButton(0, (counter, button, group, page) -> {
            if (button != null && !button.updateTasks().isEmpty()) {
                visible.add(button);
            }
            return counter + 1;
        });

        for (var button : visible) {
            for (var task : List.copyOf(button.updateTasks())) {
                task.invokeOnce(button, tick);
            }
        }
    }

    /**
     * Returns the first non-empty button at the index on the current page of each group, in the order of the group IDs.
     * A button that is not low priority in any group comes before a low-priority button, so that a decoration in one
     * group does not hide a button in another group. If no group has a non-empty button, or the index is out of bounds,
     * returns an empty button.
     */
    public synchronized Button button(int index) {
        if (index < 0 || index >= this.size()) {
            AtlantisLogger.debug("Button access out of bounds. This might be a problem with your config, or an Atlantis plugin.");
            return Button.emptyButton();
        }

        var emptyButton = this.emptyButtons[index];
        Button lowPriority = null;
        for (var group : this.groups.values()) {
            var page = group.currentPage();
            var button = page.getButton(index);
            if (button == null || button.isEmpty()) {
                continue;
            }

            if (!button.isLowPriority()) {
                emptyButton.markDirty();
                return button;
            }

            if (lowPriority == null) {
                lowPriority = button;
            }
        }

        if (lowPriority != null) {
            emptyButton.markDirty();
            return lowPriority;
        }

        return emptyButton;
    }

    /**
     * Gets the button at the index on a page of a group. The group and page IDs wrap into the existing range.
     *
     * @param index the index of the button
     * @param groupId the ID of the group
     * @param pageId the ID of the page
     * @return the button, or an empty button if the index is out of bounds
     */
    public Button button(int index, int groupId, int pageId) {
        return this.button(index, this.group(groupId), pageId);
    }

    /**
     * Gets the button at the index on a page of the group.
     *
     * @param index the index of the button
     * @param group the group
     * @param pageId the ID of the page
     * @return the button, or an empty button if the index is out of bounds
     */
    private Button button(int index, ButtonPageGroup group, int pageId) {
        return group.page(pageId).getButton(index);
    }

    /**
     * Sets the button on page 0 of group 0.
     *
     * @param index the index of the button
     * @param button the button to set
     */
    public void setButton(int index, Button button) {
        this.setButton(index, 0, 0, button);
    }

    /**
     * Creates the group and page if they do not exist. A low-priority button does not replace a non-empty button.
     *
     * @param index indexes after the container slots are player inventory slots
     * @param pageId -1 sets the button on all pages, also on the pages that a later button makes
     */
    public synchronized void setButton(int index, int groupId, int pageId, Button button) {
        this.updateGroupCount(groupId);
        this.setButton(index, this.group(groupId), pageId, button);
    }

    /**
     * Sets the button on a page of the group, and creates the page if it does not exist. A low-priority button does
     * not replace a non-empty button.
     *
     * @param index the index of the button
     * @param group the group
     * @param pageId the ID of the page. -1 sets the button on all pages, also on the pages that a later button makes.
     * @param button the button to set
     */
    private void setButton(int index, ButtonPageGroup group, int pageId, Button button) {
        if (pageId == -1) {
            group.keepForAllPages(index, button);
            for (var i = 0; i < group.pages.size(); i++) {
                this.setButton(index, group, i, button);
            }
            return;
        }

        group.updatePageCount(pageId);
        var page = group.page(pageId);
        if (this.isWithinBounds(index)) {
            if (index < page.container.length) {
                if (!button.isLowPriority() || page.container[index].isEmpty()) {
                    this.setButtonInternal(button, index, page.container);
                }
            } else if (index < page.container.length + page.inventory.length &&
                    (!button.isLowPriority() || page.inventory[index - page.container.length].isEmpty())
            ) {
                this.setButtonInternal(button, index - page.container.length, page.inventory);
            }
        }
    }

    /**
     * Puts the button in the array and registers its update tasks. It removes the update tasks of the button that
     * it replaces.
     *
     * @param button the button to put
     * @param index the index in the array
     * @param array the container or player inventory array of a page
     */
    private void setButtonInternal(Button button, int index, Button[] array) {
        array[index] = button;
    }

    /**
     * Creates groups until the group with the ID exists.
     *
     * @param group the ID of the group that must exist
     */
    private void updateGroupCount(int group) {
        if (group >= this.groups.size()) {
            var target = group + 1;
            while (this.groups.size() < target) {
                this.groups.put(this.groups.size(), new ButtonPageGroup(
                        this.groups.size(),
                        this.initialSize,
                        this.player,
                        this.options
                ));
            }
        }
    }

    /**
     * Clears the index on the current page of each group.
     */
    public synchronized void clearButton(int index) {
        for (var group : this.groups.values()) {
            this.clearButton(index, group, group.currentPage);
        }
    }

    /**
     * Replaces the button at the index on a page of a group with an empty button.
     *
     * @param index the index of the button
     * @param groupId the ID of the group
     * @param pageId the ID of the page
     */
    public synchronized void clearButton(int index, int groupId, int pageId) {
        this.clearButton(index, this.group(groupId), pageId);
    }

    /**
     * Replaces the button at the index on a page of the group with an empty button.
     *
     * @param index the index of the button
     * @param group the group
     * @param pageId the ID of the page
     */
    private void clearButton(int index, ButtonPageGroup group, int pageId) {
        var page = group.page(pageId);
        if (this.isWithinBounds(index)) {
            if (index < page.container.length) {
                page.container[index] = Button.emptyButton(index, pageId, group.group);
            } else if (index < page.container.length + page.inventory.length) {
                page.inventory[index - page.container.length] = Button.emptyButton(index, pageId, group.group);
            }
        }
    }

    /**
     * Sets the current page of each group to its start page in the options. A start page outside the pages of the
     * group is clamped to them. A group that does not exist is skipped.
     *
     * @param options the options with the start pages
     */
    public void applyStartPages(PageOptions options) {
        for (var entry : options.startPages().entrySet()) {
            var group = this.groups.get(entry.getKey());
            if (group != null) {
                group.setCurrentPage(Math.clamp(entry.getValue(), 0, group.pageCount() - 1));
            }
        }
    }

    /**
     * Copies the current page of each group from {@code other}, clamped to the pages that this object has, and the
     * state of the update tasks of the buttons in the same place on each page. The tasks themselves are not copied:
     * the task at each position of a new button gets the counters, delay and values of the task at the same position
     * of the old button.
     *
     * @param other the buttons of the page that is replaced
     */
    public void persist(Buttons other) {
        for (var group : this.groups.values()) {
            var otherGroup = other.group(group.group);
            if (group.group != otherGroup.group) {
                continue;
            }

            group.setCurrentPage(Math.min(otherGroup.currentPage, group.pageCount() - 1));

            for (var pageId = 0; pageId < Math.min(group.pageCount(), otherGroup.pageCount()); pageId++) {
                var page = group.page(pageId);
                var otherPage = otherGroup.page(pageId);
                for (var index = 0; index < page.size(); index++) {
                    var button = page.getButton(index);
                    var otherButton = otherPage.getButton(index);
                    if (button != null && button != otherButton && button.isSamePlace(otherButton)) {
                        button.copyUpdateTaskStates(otherButton);
                    }
                }
            }
        }
    }

    /**
     * Checks if the index is a container or player inventory slot.
     *
     * @param index the index to check
     * @return {@code true} if the index is within the bounds
     */
    public boolean isWithinBounds(int index) {
        return index >= 0 && index < this.size();
    }

    /**
     * @return the number of container and player inventory slots
     */
    public int size() {
        return this.size(true);
    }

    /**
     * @param all true includes the player inventory slots
     */
    public int size(boolean all) {
        var page = this.baseGroup.pageZero;
        return page.container.length + (all ? page.inventory.length : 0);
    }

    /**
     * Gets the display items of the buttons on page 0 of group 0.
     *
     * @param all {@code true} includes the player inventory slots
     * @return the display items. Empty buttons give {@link ItemStack#EMPTY}.
     */
    public NonNullList<ItemStack> asItemStacks(boolean all) {
        return this.asItemStacks(0, 0, all);
    }

    /**
     * Gets the display items of the buttons on a page of a group.
     *
     * @param groupId the ID of the group
     * @param pageId the ID of the page
     * @param all {@code true} includes the player inventory slots
     * @return the display items. Empty buttons give {@link ItemStack#EMPTY}.
     */
    public NonNullList<ItemStack> asItemStacks(int groupId, int pageId, boolean all) {
        var stacks = NonNullList.withSize(this.size(all), ItemStack.EMPTY);
        var group = this.group(groupId);
        for (var i = 0; i < this.size(all); i++) {
            var button = this.button(i, group, pageId);
            if (!button.isEmpty()) {
                stacks.set(i, button.display(this.player));
            }
        }
        return stacks;
    }

    /**
     * Gets the display items of the visible buttons, as {@link #button(int)} finds them.
     *
     * @param all {@code true} includes the player inventory slots
     * @return the display items. Empty buttons give {@link ItemStack#EMPTY}.
     */
    public NonNullList<ItemStack> asVisibleItemStacks(boolean all) {
        var stacks = NonNullList.withSize(this.size(all), ItemStack.EMPTY);
        for (var i = 0; i < this.size(all); i++) {
            var button = this.button(i);
            if (!button.isEmpty()) {
                stacks.set(i, button.display(this.player));
            }
        }
        return stacks;
    }

    /**
     * Wraps the ID into the range of existing groups.
     */
    public int resolveGroup(int groupId) {
        return Math.floorMod(groupId, this.groups.size());
    }

    /**
     * Gets the group with the ID. The ID wraps into the range of existing groups.
     *
     * @param groupId the ID of the group
     * @return the group
     */
    public ButtonPageGroup group(int groupId) {
        return this.groups.get(this.resolveGroup(groupId));
    }

    /**
     * @return group 0
     */
    public ButtonPageGroup baseGroup() {
        return this.baseGroup;
    }

    /**
     * @return the number of groups
     */
    public int groupCount() {
        return this.groups.size();
    }

    /**
     * Holds the pages of one button group, and tracks which page is current.
     */
    public static class ButtonPageGroup {

        private final int group;
        private final List<ButtonPage> pages;

        private final ButtonPage pageZero;
        private final Map<Integer, Button> allPages;

        private volatile int currentPage;

        /**
         * Creates the group with page 0.
         *
         * @param group the ID of the group
         * @param size the number of container slots
         * @param player the player that sees the page
         * @param options the options of the page
         */
        private ButtonPageGroup(int group, int size, PlayerReference player, PageOptions options) {
            this.group = group;
            this.pages = new CopyOnWriteArrayList<>();
            this.allPages = new HashMap<>();
            this.currentPage = 0;
            this.pageZero = new ButtonPage(this, size, 0, player, options);
            this.pages.add(this.pageZero);
        }

        /**
         * Wraps the page into the range of existing pages.
         */
        public int resolvePage(int page) {
            return Math.floorMod(page, this.pages.size());
        }

        /**
         * @return the current page
         */
        public ButtonPage currentPage() {
            return this.page(this.currentPage);
        }

        /**
         * Gets the page with the ID. The ID wraps into the range of existing pages.
         *
         * @param page the ID of the page
         * @return the page
         */
        public ButtonPage page(int page) {
            return this.pages.get(this.resolvePage(page));
        }

        /**
         * Sets the current page. The ID is stored as it is, and wraps only when the page is read.
         *
         * @param page the ID of the page
         */
        public void setCurrentPage(int page) {
            this.currentPage = page;
        }

        /**
         * @return the ID of the current page, as it was set
         */
        public int currentPageId() {
            return this.currentPage;
        }

        /**
         * @return the number of pages in the group
         */
        public int pageCount() {
            return this.pages.size();
        }

        /**
         * Runs the consumer for each button on each page of the group.
         *
         * @param counter the counter for the first button
         * @param forEach the consumer to run
         * @return the counter that the last call returned
         */
        public int forEachButton(int counter, ButtonConsumer forEach) {
            for (var page : this.pages) {
                counter = page.forEachButton(counter, this.group, forEach);
            }
            return counter;
        }

        /**
         * Keeps a button that is on all pages, so that a page that is made later gets it, also if a button of page 0
         * took its place there. A low-priority button does not replace another button.
         *
         * @param index the index of the button
         * @param button the button
         */
        private void keepForAllPages(int index, Button button) {
            var kept = this.allPages.get(index);
            if (kept == null || kept.isEmpty() || !button.isLowPriority()) {
                this.allPages.put(index, button);
            }
        }

        /**
         * Creates pages until the page with the ID exists.
         *
         * @param page the ID of the page that must exist
         */
        private void updatePageCount(int page) {
            if (page >= this.pages.size()) {
                int target = page + 1;
                while (this.pages.size() < target) {
                    this.pages.add(new ButtonPage(
                            this,
                            this.pages.size(),
                            this.makeContainerButtonArray(this.pages.size()),
                            this.makeInventoryButtonArray(this.pages.size())
                    ));
                }
            }
        }

        /**
         * Creates the container buttons for a new page from page 0.
         *
         * @param pageId the ID of the new page
         * @return the new array
         */
        private Button[] makeContainerButtonArray(int pageId) {
            return this.makeButtonArray(this.pageZero.container, 0, pageId);
        }

        /**
         * Creates the player inventory buttons for a new page from page 0.
         *
         * @param pageId the ID of the new page
         * @return the new array
         */
        private Button[] makeInventoryButtonArray(int pageId) {
            return this.makeButtonArray(this.pageZero.inventory, this.pageZero.container.length, pageId);
        }

        /**
         * Creates the buttons for a new page: the buttons that were set for all pages, then the buttons of the base
         * whose own page is -1, and empty buttons for the rest.
         *
         * @param base the buttons of page 0
         * @param offset the index of the first button of the base
         * @param pageId the ID of the new page
         * @return the new array
         */
        private Button[] makeButtonArray(Button[] base, int offset, int pageId) {
            var buttons = new Button[base.length];
            for (var i = 0; i < base.length; i++) {
                var kept = this.allPages.get(offset + i);
                if (kept != null) {
                    buttons[i] = kept;
                } else if (base[i] != null && base[i].page() == -1) {
                    buttons[i] = base[i];
                } else {
                    buttons[i] = Button.emptyButton(i, pageId, this.group);
                }
            }
            return buttons;
        }
    }

    /**
     * Holds the container buttons and the player inventory buttons of one page.
     */
    public static class ButtonPage {

        private final ButtonPageGroup group;
        private final int page;
        private final Button[] container;
        private final Button[] inventory;

        /**
         * Creates a page with the buttons.
         *
         * @param group the group of the page
         * @param page the ID of the page
         * @param container the container buttons
         * @param inventory the player inventory buttons
         */
        private ButtonPage(ButtonPageGroup group, int page, Button[] container, Button[] inventory) {
            this.group = group;
            this.page = page;
            this.container = container;
            this.inventory = inventory;
        }

        /**
         * Creates a page with empty container buttons. In group 0, if the player is online and the options do not
         * hide the inventory, the inventory buttons show copies of the player items on all pages, at low priority, so
         * that a button of any group at the same index shows instead. A form factor without the player inventory gets
         * no inventory buttons.
         *
         * @param group the group of the page
         * @param size the number of container slots
         * @param page the ID of the page
         * @param player the player that sees the page
         * @param options the options of the page
         */
        private ButtonPage(ButtonPageGroup group, int size, int page, PlayerReference player, PageOptions options) {
            this.group = group;
            this.page = page;
            this.container = Buttons.makeEmptyButtonArray(size, page);
            this.inventory = new Button[options.formFactor().hasPlayerInventory() ? Inventory.INVENTORY_SIZE : 0];
            for (var index = 0; index < this.inventory.length; index++) {
                this.inventory[index] = Button.emptyButton(index, page);
            }

            if (this.inventory.length == 0 || group.group != 0 || options.isInventoryHidden() || player == null) {
                return;
            }

            var entity = player.entity();
            if (entity == null) {
                return;
            }

            var i = 0;
            for (var stack : entity.getInventory().items) {
                int trueIndex = i < 9 ? i + 27 : i - 9;
                if (!stack.isEmpty()) {
                    this.inventory[trueIndex] = Button.builder()
                            .item(stack.copy())
                            .index(trueIndex)
                            .page(-1)
                            .stackOverride()
                            .lowPriority()
                            .build();
                    group.keepForAllPages(size + trueIndex, this.inventory[trueIndex]);
                }

                i++;
            }
        }

        /**
         * Runs the consumer for each container button, then for each player inventory button.
         *
         * @param counter the counter for the first button
         * @param group the group ID to give to the consumer
         * @param forEach the consumer to run
         * @return the counter that the last call returned
         */
        public int forEachButton(int counter, int group, ButtonConsumer forEach) {
            for (var button : this.container) {
                counter = forEach.accept(counter, button, group, this.page);
            }

            for (var button : this.inventory) {
                counter = forEach.accept(counter, button, group, this.page);
            }

            return counter;
        }

        /**
         * Gets the button at the index. Indexes after the container slots are player inventory slots.
         *
         * @param index the index of the button
         * @return the button, or a new empty button if the index is out of bounds
         */
        public Button getButton(int index) {
            if (this.isWithinBounds(index)) {
                if (index < this.container.length) {
                    return this.container[index];
                } else if (index < this.container.length + this.inventory.length) {
                    return this.inventory[index - this.container.length];
                }
            }
            return Button.emptyButton(index, this.page, this.group.group);
        }

        /**
         * Checks if the index is a container or player inventory slot of this page.
         *
         * @param index the index to check
         * @return {@code true} if the index is within the bounds
         */
        public boolean isWithinBounds(int index) {
            return index >= 0 && index < this.size();
        }

        /**
         * @return the number of container and player inventory slots
         */
        public int size() {
            return this.size(true);
        }

        /**
         * @param all {@code true} includes the player inventory slots
         * @return the number of slots
         */
        public int size(boolean all) {
            return this.container.length + (all ? this.inventory.length : 0);
        }
    }

    /**
     * Receives each button of a loop, and passes a counter from one button to the next.
     */
    @FunctionalInterface
    public interface ButtonConsumer {

        /**
         * @return the counter for the next button
         */
        int accept(int counter, Button button, int group, int page);
    }
}
