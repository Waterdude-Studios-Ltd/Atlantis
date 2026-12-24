package de.waterdu.atlantis.ui.api.page;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.util.entity.PlayerReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that the {@link AtlantisPage.Builder} methods reach the page.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class AtlantisPageTest {

    /**
     * Checks that stored buttons and the buttons of button functions are added to the page.
     */
    @Test
    void storedButtonsAreAdded() {
        var fixed = Button.builder().index(1).build();
        var made = Button.builder().index(2).build();
        var page = AtlantisPage.builder().addButton(fixed).addButton(player -> made).build();
        var collector = ButtonCollector.of(button -> {});

        page.addButtons(PlayerReference.get(UUID.randomUUID()), collector);

        assertThat(collector.gatherNow()).containsExactlyInAnyOrder(fixed, made);
    }

    /**
     * Checks that the rows and the display name replace those of the page options, and that the other options stay.
     */
    @Test
    void rowsAndDisplayNameReplaceThoseOfTheOptions() {
        var page = AtlantisPage.builder()
                .setPageOptions(PageOptions.builder().rows(2).draggable(true).build())
                .setRows(5)
                .setDisplayName("Shop")
                .build();

        var options = page.options(PlayerReference.get(UUID.randomUUID()));

        assertThat(options.rows()).isEqualTo(5);
        assertThat(options.title().toString()).contains("Shop");
        assertThat(options.isDraggable()).isTrue();
    }

    /**
     * Checks that a page without rows or a display name uses its options as they are.
     */
    @Test
    void withoutRowsOrNameTheOptionsAreUsedAsTheyAre() {
        var options = PageOptions.builder().rows(4).build();

        assertThat(AtlantisPage.builder().setPageOptions(options).build().options(PlayerReference.get(UUID.randomUUID()))).isSameAs(options);
    }
}
