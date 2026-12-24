package de.waterdu.atlantis.ui.api.page;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.ui.api.button.Click;
import net.minecraft.world.inventory.MenuType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Tests {@link PageOptions}, its builder and its form factors.
 */
@MinecraftBootstrapped
class PageOptionsTest {

    /**
     * Checks that the default options and an empty builder use {@link PageOptions.FormFactor#CHEST}.
     */
    @Test
    void defaultsHaveAFormFactorBeforeCreateDefaults() {
        assertThat(PageOptions.defaults().formFactor()).isNotNull().isSameAs(PageOptions.FormFactor.CHEST);
        assertThat(PageOptions.builder().build().formFactor()).isSameAs(PageOptions.FormFactor.CHEST);
    }

    /**
     * Checks that the vanilla form factors have the correct menu types and slots.
     */
    @Test
    void vanillaFormFactorsExistBeforeCreateDefaults() {
        var options = PageOptions.defaults();
        assertThat(PageOptions.FormFactor.FURNACE.getType(options)).isSameAs(MenuType.FURNACE);
        assertThat(PageOptions.FormFactor.HOPPER.getType(options)).isSameAs(MenuType.HOPPER);
        assertThat(PageOptions.FormFactor.STONECUTTER.getType(options)).isSameAs(MenuType.STONECUTTER);
        assertThat(PageOptions.FormFactor.DISPENSER.slots()).isEqualTo(9);
        assertThat(PageOptions.FormFactor.DISPENSER.hasRows()).isFalse();
    }

    /**
     * Checks that the chest menu type matches the number of rows, and that a row count out of range is clamped to 1 or
     * 6 rows.
     *
     * @param rows the number of rows
     * @param size the expected menu size, such as {@code 9x3}
     */
    @ParameterizedTest
    @CsvSource({"1, 9x1", "2, 9x2", "3, 9x3", "4, 9x4", "5, 9x5", "6, 9x6", "0, 9x1", "7, 9x6"})
    void chestMenuTypeFollowsTheRows(int rows, String size) {
        var options = PageOptions.builder().rows(rows).build();
        var expected = switch (size) {
            case "9x1" -> MenuType.GENERIC_9x1;
            case "9x2" -> MenuType.GENERIC_9x2;
            case "9x4" -> MenuType.GENERIC_9x4;
            case "9x5" -> MenuType.GENERIC_9x5;
            case "9x6" -> MenuType.GENERIC_9x6;
            default -> MenuType.GENERIC_9x3;
        };
        assertThat(PageOptions.FormFactor.CHEST.getType(options)).isSameAs(expected);
    }

    /**
     * Checks that the builder sets the form factor, rows, title, refresh rate and hidden inventory.
     */
    @Test
    void builderSetsEveryOption() {
        var options = PageOptions.builder()
                .formFactor(PageOptions.FormFactor.HOPPER)
                .rows(5)
                .title("Title")
                .refreshRate(20)
                .hideInventory()
                .build();

        assertThat(options.formFactor()).isSameAs(PageOptions.FormFactor.HOPPER);
        assertThat(options.rows()).isEqualTo(5);
        assertThat(options.title().compile().getString()).isEqualTo("Title");
        assertThat(options.refreshRate()).isEqualTo(20);
        assertThat(options.isInventoryHidden()).isTrue();
    }

    /**
     * Checks that a draggable page does not hide the inventory, even if the builder asks it to.
     */
    @Test
    void aDraggablePageNeverHidesTheInventory() {
        var options = PageOptions.builder().hideInventory().draggable(true).build();

        assertThat(options.isDraggable()).isTrue();
        assertThat(options.isInventoryHidden()).isFalse();
    }

    /**
     * Checks that the hash code does not throw when the click handler has a negative hash code or the joined values
     * do not fit in a long.
     */
    @Test
    void hashCodeDoesNotThrowForAnyValues() {
        Consumer<Click> negative = new Consumer<>() {
            @Override
            public void accept(Click click) {}

            @Override
            public int hashCode() {
                return -42;
            }
        };
        var withNegativeHandler = PageOptions.builder().outsideScreenClick(negative).build();
        var withLargeRate = PageOptions.builder().refreshRate(Long.MAX_VALUE).title("A long title for the page").build();

        assertThatCode(withNegativeHandler::hashCode).doesNotThrowAnyException();
        assertThatCode(withLargeRate::hashCode).doesNotThrowAnyException();
    }

    /**
     * Checks that options with the same values are equal and have the same hash code.
     */
    @Test
    void optionsWithTheSameValuesAreEqual() {
        var first = PageOptions.builder().formFactor(PageOptions.FormFactor.HOPPER).title("Title").refreshRate(20).build();
        var second = PageOptions.builder().formFactor(PageOptions.FormFactor.HOPPER).title("Title").refreshRate(20).build();

        assertThat(first).isEqualTo(second).hasSameHashCodeAs(second);
    }

    /**
     * Checks that options are not equal when one value is different.
     */
    @Test
    void optionsWithADifferentValueAreNotEqual() {
        var base = PageOptions.builder().title("Title").build();

        assertThat(base).isNotEqualTo(PageOptions.builder().title("Other").build());
        assertThat(base).isNotEqualTo(PageOptions.builder().title("Title").rows(4).build());
        assertThat(base).isNotEqualTo(PageOptions.builder().title("Title").draggable(true).build());
        assertThat(base).isNotEqualTo(PageOptions.builder().title("Title").refreshRate(5).build());
        assertThat(base).isNotEqualTo(PageOptions.builder().title("Title").hideInventory().build());
        assertThat(base).isNotEqualTo(PageOptions.builder().title("Title").outsideScreenClick(click -> {}).build());
    }

    /**
     * Checks that the page title gets the title of each page of group 0, and that without one each page has the
     * title.
     */
    @Test
    void thePageTitleGetsTheTitleOfEachPage() {
        var titled = PageOptions.builder().title("Title").pageTitle(page -> "Page " + (page + 1)).build();
        var plain = PageOptions.builder().title("Title").build();

        assertThat(titled.hasPageTitle()).isTrue();
        assertThat(titled.title(2).compile().getString()).isEqualTo("Page 3");
        assertThat(titled.title().compile().getString()).isEqualTo("Title");
        assertThat(plain.hasPageTitle()).isFalse();
        assertThat(plain.title(2).compile().getString()).isEqualTo("Title");
        assertThat(PageOptions.builder().pageTitle(page -> "Page").pageTitle(null).build().hasPageTitle()).isFalse();
    }

    /**
     * Checks that a group without a start page starts on page 0, and that {@code toBuilder} copies the start pages
     * and the page title without sharing the start pages.
     */
    @Test
    void toBuilderCopiesTheStartPagesAndThePageTitle() {
        var options = PageOptions.builder().pageTitle(page -> "Page").startPage(2).startPage(1, 3).build();
        var copy = options.toBuilder().startPage(1, 5).build();

        assertThat(options.startPage(0)).isEqualTo(2);
        assertThat(options.startPage(1)).isEqualTo(3);
        assertThat(options.startPage(4)).isZero();
        assertThat(copy.startPage(0)).isEqualTo(2);
        assertThat(copy.startPage(1)).isEqualTo(5);
        assertThat(copy.hasPageTitle()).isTrue();
        assertThat(options.startPages()).containsOnly(Map.entry(0, 2), Map.entry(1, 3));
    }

    /**
     * Checks that options with a different start page are not equal.
     */
    @Test
    void optionsWithADifferentStartPageAreNotEqual() {
        var base = PageOptions.builder().startPage(1).build();

        assertThat(base).isEqualTo(PageOptions.builder().startPage(1).build());
        assertThat(base).isNotEqualTo(PageOptions.builder().startPage(2).build());
        assertThat(base).isNotEqualTo(PageOptions.builder().startPage(1, 1).build());
    }

    /**
     * Checks that two form factors with the same number of slots do not make the options equal.
     */
    @Test
    void formFactorsWithTheSameSlotsAreNotEqual() {
        assertThat(PageOptions.FormFactor.FURNACE.slots()).isEqualTo(PageOptions.FormFactor.SMOKER.slots());

        var furnace = PageOptions.builder().formFactor(PageOptions.FormFactor.FURNACE).build();
        var smoker = PageOptions.builder().formFactor(PageOptions.FormFactor.SMOKER).build();

        assertThat(furnace).isNotEqualTo(smoker);
    }

    /**
     * Checks that the hash code follows a change that the builder makes after {@code build}.
     */
    @Test
    void hashCodeFollowsLaterChanges() {
        var builder = PageOptions.builder();
        var options = builder.build();
        var before = options.hashCode();

        builder.rows(6);

        assertThat(options.hashCode()).isNotEqualTo(before).isEqualTo(PageOptions.builder().rows(6).build().hashCode());
    }

    /**
     * Checks that a number of rows outside 1 to 6 is clamped, and that the smithing table and the lectern have the
     * slots of their vanilla menus.
     */
    @Test
    void rowsAreClampedAndSlotCountsMatchVanilla() {
        assertThat(PageOptions.builder().rows(0).build().rows()).isEqualTo(1);
        assertThat(PageOptions.builder().rows(-2).build().rows()).isEqualTo(1);
        assertThat(PageOptions.builder().rows(9).build().rows()).isEqualTo(6);
        assertThat(PageOptions.FormFactor.SMITHING_TABLE.slots()).isEqualTo(4);
        assertThat(PageOptions.FormFactor.LECTERN.slots()).isEqualTo(1);
        assertThat(PageOptions.FormFactor.LECTERN.hasPlayerInventory()).isFalse();
    }
}
