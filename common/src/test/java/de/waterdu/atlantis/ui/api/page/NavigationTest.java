package de.waterdu.atlantis.ui.api.page;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.ui.api.button.Button;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link Navigation}: the places in the inventory section for pages of 1 to 6 rows, the places in the last chest
 * row for a page that shows the inventory, and the navigation mark of buttons.
 */
@MinecraftBootstrapped
class NavigationTest {

    /**
     * Checks that a bar slot keeps its column for each number of rows, and that a chest slot is its own index.
     *
     * @param rows the chest rows
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6})
    void aBarSlotKeepsItsColumnForEachRowCount(int rows) {
        var navigation = Navigation.of(rows);

        for (var column = 0; column < Navigation.COLUMNS; column++) {
            assertThat(Navigation.barSlot(column)).isEqualTo(100 + column);
            assertThat(Navigation.isBarSlot(Navigation.barSlot(column))).isTrue();
            assertThat(navigation.indexOf(Navigation.barSlot(column))).isEqualTo(navigation.bar(column));
        }

        assertThat(navigation.indexOf(0)).isZero();
        assertThat(navigation.indexOf(rows * 9 - 1)).isEqualTo(rows * 9 - 1);
        assertThat(navigation.indexOf(rows * 9)).isEqualTo(-1);
        assertThat(navigation.indexOf(-1)).isEqualTo(-1);
        assertThat(navigation.indexOf(109)).isEqualTo(-1);
        assertThat(Navigation.isBarSlot(99)).isFalse();
        assertThat(Navigation.isBarSlot(109)).isFalse();
        assertThat(Navigation.withInventory(rows).indexOf(Navigation.barSlot(4))).isEqualTo(Navigation.withInventory(rows).back());
        assertThatThrownBy(() -> Navigation.barSlot(9)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that a page that hides the inventory has the action row in the first inventory row and the navigation bar
     * in the hotbar row, below its chest rows, and all chest slots for content.
     *
     * @param rows the chest rows
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6})
    void aPageThatHidesTheInventoryHasItsNavigationThere(int rows) {
        var size = rows * 9;
        var navigation = PageOptions.builder().rows(rows).inventoryNavigation().build().navigation();

        assertThat(navigation).isEqualTo(Navigation.of(rows));
        assertThat(navigation.inInventory()).isTrue();
        assertThat(navigation.chestSlots()).isEqualTo(size);
        assertThat(navigation.contentSlots()).isEqualTo(size);
        assertThat(navigation.previousPage()).isEqualTo(size + 27);
        assertThat(navigation.back()).isEqualTo(size + 31);
        assertThat(navigation.nextPage()).isEqualTo(size + 35);
        assertThat(navigation.bar(1)).isEqualTo(size + 28);
        assertThat(navigation.action(0)).isEqualTo(size);
        assertThat(navigation.action(8)).isEqualTo(size + 8);
        for (var column = 0; column < Navigation.COLUMNS; column++) {
            assertThat(navigation.isOnBar(navigation.bar(column))).isTrue();
            assertThat(navigation.isInChest(navigation.bar(column))).isFalse();
            assertThat(navigation.isInChest(navigation.action(column))).isFalse();
            assertThat(navigation.isOnBar(navigation.action(column))).isFalse();
        }
    }

    /**
     * Checks that a page that shows the inventory has its navigation bar in the last chest row, its actions in the free
     * columns of that bar, and the rows above for content.
     *
     * @param rows the chest rows
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6})
    void aPageThatShowsTheInventoryHasItsNavigationInTheLastRow(int rows) {
        var size = rows * 9;
        var navigation = PageOptions.builder().rows(rows).showInventory().build().navigation();

        assertThat(navigation).isEqualTo(Navigation.withInventory(rows));
        assertThat(navigation.inInventory()).isFalse();
        assertThat(navigation.contentSlots()).isEqualTo(size - 9);
        assertThat(navigation.previousPage()).isEqualTo(size - 9);
        assertThat(navigation.back()).isEqualTo(size - 5);
        assertThat(navigation.nextPage()).isEqualTo(size - 1);
        assertThat(navigation.action(0)).isEqualTo(size - 8);
        assertThat(navigation.action(2)).isEqualTo(size - 6);
        assertThat(navigation.action(3)).isEqualTo(-1);
        assertThat(navigation.action(5)).isEqualTo(-1);
        assertThat(navigation.action(6)).isEqualTo(size - 4);
        assertThat(navigation.action(8)).isEqualTo(size - 2);
        assertThat(navigation.isInChest(navigation.back())).isTrue();
    }

    /**
     * Checks that a draggable page, whose inventory is always real, keeps its navigation in the chest.
     */
    @Test
    void aDraggablePageKeepsItsNavigationInTheChest() {
        var navigation = PageOptions.builder().rows(3).inventoryNavigation().draggable(true).build().navigation();

        assertThat(navigation).isEqualTo(Navigation.withInventory(3));
    }

    /**
     * Checks that a form factor without rows has its navigation after its own slots, and none if it shows the
     * inventory, and that the lectern has none.
     */
    @Test
    void otherFormFactorsHaveNavigationOnlyInTheInventory() {
        var hopper = PageOptions.builder().formFactor(PageOptions.FormFactor.HOPPER).inventoryNavigation().build().navigation();
        var shown = PageOptions.builder().formFactor(PageOptions.FormFactor.HOPPER).build().navigation();
        var lectern = PageOptions.builder().formFactor(PageOptions.FormFactor.LECTERN).inventoryNavigation().build().navigation();

        assertThat(hopper.back()).isEqualTo(5 + 31);
        assertThat(hopper.action(0)).isEqualTo(5);
        assertThat(shown.back()).isEqualTo(-1);
        assertThat(shown.action(0)).isEqualTo(-1);
        assertThat(shown.contentSlots()).isEqualTo(5);
        assertThat(lectern.back()).isEqualTo(-1);
    }

    /**
     * Checks that rows and columns outside their ranges are refused.
     */
    @Test
    void wrongRowsAndColumnsAreRefused() {
        assertThatThrownBy(() -> Navigation.of(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Navigation.withInventory(7)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Navigation.of(3).bar(9)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Navigation.of(3).action(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that the page buttons and the close button of the builder are navigation buttons, as is a button that
     * the builder marks, and that other buttons are not.
     */
    @Test
    void pageButtonsAreNavigation() {
        assertThat(Button.builder().item(Items.ARROW).prevPage().build().isNavigation()).isTrue();
        assertThat(Button.builder().item(Items.ARROW).nextPage().build().isNavigation()).isTrue();
        assertThat(Button.builder().item(Items.BARRIER).closePage().build().isNavigation()).isTrue();
        assertThat(Button.builder().item(Items.COMPASS).navigation().build().isNavigation()).isTrue();
        assertThat(Button.builder().item(Items.PAPER).build().isNavigation()).isFalse();
    }
}
