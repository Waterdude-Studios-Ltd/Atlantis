package de.waterdu.atlantis.trident;

import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.util.text.Tags;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the messages of runtime addon changes, and how {@code /atlantis trident} shows them.
 */
class TridentMessageTest {

    /**
     * Checks that the plain text has the values in place, that a nested message keeps its data marked, and that a
     * count uses the singular and the plural.
     */
    @Test
    void valuesAreData() {
        var problem = TridentMessage.of("it depends on {} which is not installed", "b");
        var message = TridentMessage.of("Cannot load addon {}: {}!", "a", problem);

        assertThat(message.plain()).isEqualTo("Cannot load addon a: it depends on b which is not installed!");
        assertThat(message.parts()).filteredOn(TridentMessage.Part::data).extracting(TridentMessage.Part::text).containsExactly("a", "b");
        assertThat(TridentMessage.count(1, "class", "classes").plain()).isEqualTo("1 class");
        assertThat(TridentMessage.count(2, "class", "classes").plain()).isEqualTo("2 classes");
        assertThat(TridentMessage.join(", ", List.of("a", "b")).plain()).isEqualTo("a, b");
        assertThat(message.withoutEndMark().plain()).isEqualTo("Cannot load addon a: it depends on b which is not installed");
    }

    /**
     * Checks that a template must have one placeholder for each value, and that a value with braces is no template.
     */
    @Test
    void placeholdersMatchTheValues() {
        assertThat(TridentMessage.of("Failed: {}!", "{}").plain()).isEqualTo("Failed: {}!");
        assertThat(TridentMessage.text("{}").plain()).isEqualTo("{}");
        assertThatThrownBy(() -> TridentMessage.of("Addon {}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TridentMessage.of("Addon", "a")).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that a failed change shows a red headline and gray steps with each ID in white, and that a tag in a value
     * is escaped.
     */
    @Test
    void theCommandShowsDataInWhite() {
        var failed = new AddonReloader.Result(false, List.of(TridentMessage.of("Set up addon {}.", "a"), TridentMessage.of("Cannot reload addon {}: {}!", "a", "<red>")));

        assertThat(TridentCommand.lines("reload", failed)).containsExactly(
                Tags.RED + "Cannot reload addon " + Tags.WHITE + "a" + Tags.RED + ": " + Tags.WHITE + "\\<red>" + Tags.RED + "!",
                Tags.GRAY + " - " + Tags.GRAY + "Set up addon " + Tags.WHITE + "a" + Tags.GRAY + "."
        );
        assertThat(TridentCommand.lines("reload", AddonReloader.Result.success("Loaded."))).containsExactly(Tags.GREEN + "Loaded.");
        assertThat(TridentCommand.lines("reload", new AddonReloader.Result(false, List.of()))).containsExactly(Tags.RED + "Failed to reload!");
    }
}
