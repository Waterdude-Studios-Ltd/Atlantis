package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.ui.editor.page.SettingsPage;
import de.waterdu.atlantis.util.text.Tags;
import de.waterdu.atlantis.util.text.TextUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the titles of editor pages as paths.
 */
class TitlePathTest {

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
     * Checks that a page under editor pages shows the titles of its parents before its own title, and that a page
     * without an editor parent keeps its title.
     */
    @Test
    void aPageShowsThePathToIt() {
        var gyms = SettingsPage.of("Gyms", null, 2, (page, fields) -> {});
        var fire = SettingsPage.of(Tags.RED + "Fire", gyms, 2, (page, fields) -> {});
        var battle = SettingsPage.of("Battle", fire, 2, (page, fields) -> {});

        assertThat(TitlePathTest.title(gyms)).isEqualTo("Gyms");
        assertThat(TitlePathTest.title(battle)).isEqualTo("<dark_gray>Gyms > Fire > </dark_gray>Battle");
        assertThat(TitlePathTest.title(fire)).isEqualTo("<dark_gray>Gyms > </dark_gray><red>Fire");
        assertThat(TextUtils.plain(battle.options(AddonTesting.operator()).title())).isEqualTo("Gyms > Fire > Battle");
    }

    /**
     * Checks that a path that is too wide loses parents from its start, and that a title that is too wide alone
     * shows without parents.
     */
    @Test
    void aWidePathLosesItsFirstParents() {
        var parents = List.of("AquaGyms Editor", "Gyms", "Fire Gym of Kanto", "Gym Data");

        assertThat(TitlePath.shorten(List.of("Gyms", "Fire"), "Battle")).isEqualTo("Gyms > Fire");
        assertThat(TitlePath.shorten(parents, "Battle")).isEqualTo("… > Gym Data");
        assertThat(TitlePath.shorten(List.of("AquaGyms Editor", "Gyms", "Fire", "Gym Data"), "Battle")).isEqualTo("… > Fire > Gym Data");
        assertThat(TitlePath.shorten(parents, "A Very Long Title of a Page With Many Words")).isEmpty();
        assertThat(TitlePath.width("Gyms > Fire > Battle")).isLessThanOrEqualTo(TitlePath.MAX_WIDTH);
        assertThat(TitlePath.width("il")).isEqualTo(5);
    }

    /**
     * Gets the title that the menu of a page shows.
     *
     * @param page the page
     * @return the title, as a string with tags
     */
    private static String title(EditorPage page) {
        return TextUtils.asString(page.menuTitle());
    }
}
