package de.waterdu.atlantis.ui.api.page;

/**
 * Gives the standard places of the navigation of a page, so that every page puts "Go Back", the page buttons and its
 * actions in the same slots, without counting slots.
 * <p>
 * The chest rows hold the content of a page. On a page that hides the player inventory, the inventory section below
 * the chest holds how you move and what you do:
 * <pre>
 * chest rows        content: settings, entries, values
 * inventory row 1   action row       [a0][a1][a2][a3][a4][a5][a6][a7][a8]
 * inventory row 2   empty
 * inventory row 3   empty
 * hotbar row        navigation bar   [◀ ][n1][n2][n3][↩ ][n5][n6][n7][▶ ]
 * </pre>
 * <ul>
 *     <li>The <b>navigation bar</b> is the hotbar row: {@link #previousPage()} at column 0, {@link #back()} at
 *     column 4, {@link #nextPage()} at column 8. Columns 1 to 3 and 5 to 7 ({@link #bar(int)}) hold more navigation,
 *     such as "Categories", nearest to "Go Back" first. A page without a parent puts its close button at
 *     {@link #back()}.</li>
 *     <li>The <b>action row</b> is the first inventory row ({@link #action(int)}): the actions of the page, such as
 *     "Add" first at column 0, then the other actions from the left, and a destructive action, such as "Delete", last
 *     at column 8.</li>
 *     <li>A page that shows the player inventory has no room there. Its navigation bar is its last chest row, with the
 *     same columns, and its action columns 0 to 2 and 6 to 8 are the free columns 1 to 3 and 5 to 7 of that bar.</li>
 * </ul>
 * The places are the same for each number of rows. Get them from the options of the page:
 * <pre>{@code
 * var navigation = this.options(player).navigation();
 * buttons.collect(Button.builder().name(Tags.BLUE + "Go Back").item(Items.ARROW).index(navigation.back()).navigation());
 * }</pre>
 */
public final class Navigation {

    /**
     * The number of columns of the navigation bar and of the action row.
     */
    public static final int COLUMNS = 9;
    /**
     * The column of the previous page button on the navigation bar.
     */
    public static final int PREVIOUS_PAGE_COLUMN = 0;
    /**
     * The column of "Go Back" on the navigation bar.
     */
    public static final int BACK_COLUMN = 4;
    /**
     * The column of the next page button on the navigation bar.
     */
    public static final int NEXT_PAGE_COLUMN = 8;
    /**
     * The stored slot of column 0 of the navigation bar, from {@link #barSlot(int)}. Columns 0 to 8 are stored as
     * {@code 100} to {@code 108}, which no chest slot uses.
     */
    public static final int BAR_SLOTS = 100;

    private static final int NONE = -1;
    private static final int HOTBAR_ROW = 27;
    private static final int[] SHARED_ACTION_COLUMNS = {1, 2, 3, NONE, NONE, NONE, 5, 6, 7};

    private final int chestSlots;
    private final int barStart;
    private final int actionStart;
    private final boolean inInventory;

    /**
     * Creates the places of a page.
     *
     * @param chestSlots the number of container slots
     * @param barStart the index of column 0 of the navigation bar, or {@code -1} for none
     * @param actionStart the index of column 0 of the action row, or {@code -1} if the actions share the bar
     * @param inInventory {@code true} if the bar is in the inventory section
     */
    private Navigation(int chestSlots, int barStart, int actionStart, boolean inInventory) {
        this.chestSlots = chestSlots;
        this.barStart = barStart;
        this.actionStart = actionStart;
        this.inInventory = inInventory;
    }

    /**
     * Gets the places of a page from its options. The navigation is in the inventory section if the form factor has
     * the player inventory and the options hide it. Otherwise a form factor with rows has its navigation bar in the
     * last chest row, and other form factors have no places.
     *
     * @param options the options of the page
     * @return the places
     */
    public static Navigation of(PageOptions options) {
        var formFactor = options.formFactor();
        var slots = formFactor.hasRows() ? options.rows() * COLUMNS : formFactor.slots();
        if (formFactor.hasPlayerInventory() && options.isInventoryHidden()) {
            return new Navigation(slots, slots + HOTBAR_ROW, slots, true);
        }

        if (formFactor.hasRows()) {
            return new Navigation(slots, slots - COLUMNS, NONE, false);
        }

        return new Navigation(slots, NONE, NONE, false);
    }

    /**
     * Gets the places of a chest page that hides the player inventory, for a page whose rows come from a config.
     *
     * @param rows the number of chest rows, from 1 to 6
     * @return the places, in the inventory section
     * @throws IllegalArgumentException if the rows are not from 1 to 6
     */
    public static Navigation of(int rows) {
        var slots = Navigation.checkRows(rows) * COLUMNS;
        return new Navigation(slots, slots + HOTBAR_ROW, slots, true);
    }

    /**
     * Gets the places of a chest page that shows the player inventory, for example a page where the player clicks an
     * item of their own. The navigation bar is the last chest row.
     *
     * @param rows the number of chest rows, from 1 to 6
     * @return the places, in the last chest row
     * @throws IllegalArgumentException if the rows are not from 1 to 6
     */
    public static Navigation withInventory(int rows) {
        var slots = Navigation.checkRows(rows) * COLUMNS;
        return new Navigation(slots, slots - COLUMNS, NONE, false);
    }

    /**
     * Checks the number of rows of a chest page.
     *
     * @param rows the number of rows
     * @return the rows
     * @throws IllegalArgumentException if the rows are not from 1 to 6
     */
    private static int checkRows(int rows) {
        if (rows < 1 || rows > 6) {
            throw new IllegalArgumentException("A chest page has 1 to 6 rows, not " + rows);
        }

        return rows;
    }

    /**
     * Checks if the navigation bar and the action row are in the inventory section.
     *
     * @return {@code true} for a page that hides the player inventory
     */
    public boolean inInventory() {
        return this.inInventory;
    }

    /**
     * Gets the number of container slots: the chest rows times 9, or the slots of another form factor.
     *
     * @return the number of container slots. Each index from it on is in the inventory section.
     */
    public int chestSlots() {
        return this.chestSlots;
    }

    /**
     * Gets the number of slots for the content of the page, from slot 0.
     *
     * @return all container slots if the navigation is in the inventory section, else the slots above the last chest
     *     row
     */
    public int contentSlots() {
        return this.inInventory || this.barStart == NONE ? this.chestSlots : this.barStart;
    }

    /**
     * Gets the index of a column of the navigation bar.
     *
     * @param column the column, from 0 to 8
     * @return the index, or {@code -1} if the page has no navigation bar
     * @throws IllegalArgumentException if the column is not from 0 to 8
     */
    public int bar(int column) {
        Navigation.checkColumn(column);
        return this.barStart == NONE ? NONE : this.barStart + column;
    }

    /**
     * Gets the index of the previous page button: column 0 of the navigation bar.
     *
     * @return the index, or {@code -1} if the page has no navigation bar
     */
    public int previousPage() {
        return this.bar(PREVIOUS_PAGE_COLUMN);
    }

    /**
     * Gets the index of "Go Back": column 4 of the navigation bar. A page without a parent puts its close button
     * here.
     *
     * @return the index, or {@code -1} if the page has no navigation bar
     */
    public int back() {
        return this.bar(BACK_COLUMN);
    }

    /**
     * Gets the index of the next page button: column 8 of the navigation bar.
     *
     * @return the index, or {@code -1} if the page has no navigation bar
     */
    public int nextPage() {
        return this.bar(NEXT_PAGE_COLUMN);
    }

    /**
     * Gets the index of a column of the action row. Put "Add" or another action that makes something at column 0,
     * the other actions after it, and a destructive action at column 8. On a page that shows the player inventory,
     * columns 0 to 2 and 6 to 8 are the free columns 1 to 3 and 5 to 7 of the navigation bar, and columns 3 to 5 have
     * no slot.
     *
     * @param column the column, from 0 to 8
     * @return the index, or {@code -1} if the column has no slot on this page
     * @throws IllegalArgumentException if the column is not from 0 to 8
     */
    public int action(int column) {
        Navigation.checkColumn(column);
        if (this.actionStart != NONE) {
            return this.actionStart + column;
        }

        var shared = SHARED_ACTION_COLUMNS[column];
        return shared == NONE ? NONE : this.bar(shared);
    }

    /**
     * Gets the slot to store for a column of the navigation bar, such as the place of a button in a config. The value
     * is the same for each number of rows, so the button keeps its column when the rows change. Turn it into an index
     * with {@link #indexOf(int)}.
     *
     * @param column the column, from 0 to 8
     * @return {@link #BAR_SLOTS} plus the column
     * @throws IllegalArgumentException if the column is not from 0 to 8
     */
    public static int barSlot(int column) {
        Navigation.checkColumn(column);
        return BAR_SLOTS + column;
    }

    /**
     * Checks if a stored slot is a column of the navigation bar, from {@link #barSlot(int)}.
     *
     * @param slot the stored slot
     * @return {@code true} for {@code 100} to {@code 108}
     */
    public static boolean isBarSlot(int slot) {
        return slot >= BAR_SLOTS && slot < BAR_SLOTS + COLUMNS;
    }

    /**
     * Gets the index on this page of a stored slot: a chest slot is its own index, and a slot of
     * {@link #barSlot(int)} is that column of the navigation bar.
     *
     * <pre>{@code
     * var index = Navigation.of(rows).indexOf(storedSlot);
     * }</pre>
     *
     * @param slot the stored slot
     * @return the index, or {@code -1} for a slot outside the chest, such as {@code -1} for a hidden button, and for a
     *     bar slot on a page without a navigation bar
     */
    public int indexOf(int slot) {
        if (this.isInChest(slot)) {
            return slot;
        }

        return Navigation.isBarSlot(slot) ? this.bar(slot - BAR_SLOTS) : NONE;
    }

    /**
     * Checks if an index is a slot of the navigation bar.
     *
     * @param index the index of a button
     * @return {@code true} if the index is one of the nine slots of the navigation bar
     */
    public boolean isOnBar(int index) {
        return this.barStart != NONE && index >= this.barStart && index < this.barStart + COLUMNS;
    }

    /**
     * Checks if an index is a slot of the chest rows or of the other container slots.
     *
     * @param index the index of a button
     * @return {@code true} if the index is below {@link #chestSlots()}
     */
    public boolean isInChest(int index) {
        return index >= 0 && index < this.chestSlots;
    }

    /**
     * Checks a column.
     *
     * @param column the column
     * @throws IllegalArgumentException if the column is not from 0 to 8
     */
    private static void checkColumn(int column) {
        if (column < 0 || column >= COLUMNS) {
            throw new IllegalArgumentException("A column is from 0 to 8, not " + column);
        }
    }

    /**
     * Compares the places with another object.
     *
     * @param obj the object
     * @return {@code true} if the object is a {@link Navigation} with the same places
     */
    @Override
    public boolean equals(Object obj) {
        return obj instanceof Navigation other
                && this.chestSlots == other.chestSlots
                && this.barStart == other.barStart
                && this.actionStart == other.actionStart
                && this.inInventory == other.inInventory;
    }

    /**
     * Gets a hash code of the places.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return ((this.chestSlots * 31 + this.barStart) * 31 + this.actionStart) * 31 + Boolean.hashCode(this.inInventory);
    }

    /**
     * Describes the places, for test messages.
     *
     * @return the description
     */
    @Override
    public String toString() {
        return "Navigation[chestSlots=" + this.chestSlots + ", bar=" + this.barStart + ", actions=" + this.actionStart + ", inInventory=" + this.inInventory + "]";
    }
}
