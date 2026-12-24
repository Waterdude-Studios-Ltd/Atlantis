package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.ui.editor.page.NumberPage;
import de.waterdu.atlantis.ui.editor.page.SettingsPage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link EditorHistory#reopen} opens a kept page only while the player passes its permission gates, else
 * the first page above it that the player may still see, and forgets the kept page in each case.
 */
class EditorHistoryTest {

    private static final String START = "atlantis.test.history.start";
    private static final String PART = "atlantis.test.history.part";

    private final EditorGatesTest.Values values = new EditorGatesTest.Values();

    /**
     * Starts each test with the mod loader of the test kit.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
    }

    /**
     * Removes the mod loader of the test kit.
     */
    @AfterEach
    void reset() {
        Mods.resetForTesting();
    }

    /**
     * Checks that a kept page opens while the player passes its gates and those of the pages above it.
     */
    @Test
    void aKeptPageOpensWhileThePlayerPassesItsGates() {
        var admin = AddonTesting.operator();
        var start = SettingsPage.of("Start", null, 1, (settings, fields) -> {}).requires(START, PermissionDefault.GAMEMASTER);
        var page = this.amount(start);
        EditorHistory.remember(admin, page);

        assertThat(EditorHistory.reopen(admin)).isSameAs(page);
        assertThat(EditorHistory.last(admin.uuid())).isNull();
    }

    /**
     * Checks that a kept page whose gate the player no longer passes opens the first page above it that the player
     * may still see.
     */
    @Test
    void aRefusedPageOpensTheFirstPageAboveIt() {
        var admin = AddonTesting.operator();
        var start = SettingsPage.of("Start", null, 1, (settings, fields) -> {}).requires(START, PermissionDefault.GAMEMASTER);
        var part = SettingsPage.of("Part", start, 1, (settings, fields) -> {}).requires(PART, PermissionDefault.GAMEMASTER);
        EditorHistory.remember(admin, this.amount(part));

        AddonTesting.deny(admin, PART);

        assertThat(EditorHistory.reopen(admin)).isSameAs(start);
        assertThat(EditorHistory.last(admin.uuid())).isNull();
    }

    /**
     * Checks that nothing opens, and the kept page is forgotten, when the player may see no page above it.
     */
    @Test
    void nothingOpensWhenNoPageAboveIsAllowed() {
        var admin = AddonTesting.operator();
        var start = SettingsPage.of("Start", null, 1, (settings, fields) -> {}).requires(START, PermissionDefault.GAMEMASTER);
        EditorHistory.remember(admin, this.amount(start));

        AddonTesting.deny(admin, START);

        assertThat(EditorHistory.reopen(admin)).isNull();
        assertThat(EditorHistory.last(admin.uuid())).isNull();
    }

    /**
     * Checks that nothing opens when no page is kept.
     */
    @Test
    void nothingOpensWithoutAKeptPage() {
        var admin = AddonTesting.operator();

        assertThat(EditorHistory.reopen(admin)).isNull();
    }

    /**
     * Makes a number page under a parent.
     *
     * @param parent the parent page
     * @return the page
     */
    private NumberPage<Integer> amount(EditorPage parent) {
        return new NumberPage<>("Amount", Binding.<Integer>field(this.values, "amount", () -> {}), parent);
    }
}
