package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorButtons;
import de.waterdu.atlantis.util.level.LocalPosition;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the parts of the editor kit pages that need no server: search, slot lists, snapping, enum names, rows and
 * pages.
 */
class EditorPagesTest {

    /**
     * Checks that each word of a search must be in the ID or in the name of an item, in any case.
     */
    @Test
    void anItemMatchesEachWordOfTheSearch() {
        assertThat(ItemPage.matches("minecraft:diamond_sword", "Diamond Sword", "")).isTrue();
        assertThat(ItemPage.matches("minecraft:diamond_sword", "Diamond Sword", "SWORD dia")).isTrue();
        assertThat(ItemPage.matches("minecraft:diamond_sword", "Diamond Sword", "minecraft:")).isTrue();
        assertThat(ItemPage.matches("minecraft:diamond_sword", "Diamond Sword", "iron sword")).isFalse();
    }

    /**
     * Checks that a slot is added or removed in order, and that a removal below the minimum is refused.
     */
    @Test
    void aSlotListTogglesInOrderAndKeepsItsMinimum() {
        var slots = new ArrayList<>(List.of(4, 1));

        assertThat(SlotListPage.toggle(slots, 2, 1)).containsExactly(1, 2, 4);
        assertThat(SlotListPage.toggle(slots, 4, 1)).containsExactly(1);
        assertThat(SlotListPage.toggle(List.of(3), 3, 1)).isNull();
        assertThat(SlotListPage.toggle(List.of(3), 3, 0)).isEmpty();
        assertThat(slots).as("the list is not changed").containsExactly(4, 1);
    }

    /**
     * Checks that a snapped position is at the center of its block, with the yaw at the nearest 90 degrees and no
     * pitch.
     */
    @Test
    void aSnappedPositionIsAtTheBlockCenter() {
        LocalPosition snapped = LocationPage.snap(10.2, 64.0, -3.7, 130.0F);

        assertThat(snapped.x).isEqualTo(10.5);
        assertThat(snapped.y).isEqualTo(64.0);
        assertThat(snapped.z).isEqualTo(-3.5);
        assertThat(snapped.yRot()).isEqualTo(90.0F);
        assertThat(snapped.xRot()).isEqualTo(0.0F);
        assertThat(LocationPage.snap(0, 0, 0, 179.0F).yRot()).isEqualTo(-180.0F);
        assertThat(LocationPage.snap(0, 0, 0, -300.0F).yRot()).isEqualTo(90.0F);
    }

    /**
     * Checks that enum names are readable, and that a {@code toString} of its own wins.
     */
    @Test
    void enumConstantsHaveReadableNames() {
        assertThat(ChoicePage.label(TimeUnit.MILLISECONDS)).isEqualTo("Milliseconds");
        assertThat(ChoicePage.label(Mode.BATTLE_AI)).isEqualTo("Battle Ai");
        assertThat(ChoicePage.label(Mode.NAMED)).isEqualTo("Named Mode");
    }

    /**
     * Checks the rows of a choice page and the pages of a list.
     */
    @Test
    void rowsAndPagesFitTheValues() {
        assertThat(ChoicePage.rowsFor(0)).isEqualTo(1);
        assertThat(ChoicePage.rowsFor(9)).isEqualTo(1);
        assertThat(ChoicePage.rowsFor(10)).isEqualTo(2);
        assertThat(ChoicePage.rowsFor(200)).isEqualTo(6);
        assertThat(EditorButtons.pages(0, 45)).isEqualTo(1);
        assertThat(EditorButtons.pages(45, 45)).isEqualTo(1);
        assertThat(EditorButtons.pages(46, 45)).isEqualTo(2);
    }

    /**
     * Checks that a page belongs to the addon that makes it, and a page made outside an addon to the addon of its
     * parent.
     */
    @Test
    void aPageBelongsToItsAddonOrToTheAddonOfItsParent() {
        Binding<Integer> value = Binding.of(Integer.class, () -> 1, v -> {}, () -> {});
        var parent = AddonOwnership.runAs("example", () -> new NumberPage<>("Parent", value, null));
        var child = new NumberPage<>("Child", value, parent);
        var orphan = new NumberPage<>("Orphan", value, null);

        assertThat(parent.ownerAddonId()).isEqualTo("example");
        assertThat(child.ownerAddonId()).isEqualTo("example");
        assertThat(orphan.ownerAddonId()).isNull();
    }

    /**
     * Checks that list edits find entries by identity, make new lists, and give {@code null} when nothing can change.
     */
    @Test
    void listEditsActOnTheSameEntry() {
        var first = new String("a");
        var equal = new String("a");
        var last = new String("b");
        var list = List.of(first, equal, last);

        assertThat(ListEdits.indexOf(list, equal)).isEqualTo(1);
        assertThat(ListEdits.indexOf(list, new String("a"))).isEqualTo(-1);
        assertThat(ListEdits.removed(list, equal)).containsExactly("a", "b").first().isSameAs(first);
        assertThat(ListEdits.removed(list, new String("b"))).isNull();
        assertThat(ListEdits.moved(list, last, -1)).containsExactly("a", "b", "a");
        assertThat(ListEdits.moved(list, last, 1)).isNull();
        assertThat(ListEdits.moved(list, first, -1)).isNull();
        assertThat(ListEdits.added(list, "c")).containsExactly("a", "a", "b", "c");
    }

    /**
     * An enum with a constant that has a name of its own.
     */
    private enum Mode {
        BATTLE_AI,
        NAMED {
            @Override
            public String toString() {
                return "Named Mode";
            }
        }
    }
}
