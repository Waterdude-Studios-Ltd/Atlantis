package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.level.runtime.file.LevelFiles;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the replies of {@link RuntimeLevelCommand}.
 */
class RuntimeLevelCommandTest {

    /**
     * Checks the replies of the commands that delete files: they name what stays, and say where to look.
     */
    @Test
    void theRepliesTellWhatStays() {
        var location = ResourceLocation.fromNamespaceAndPath("test", "a");
        var trash = Path.of("world/./atlantis/trash");

        assertThat(RuntimeLevelCommand.trashedReply(location, List.of())).doesNotContain("stay in its folder");
        assertThat(RuntimeLevelCommand.trashedReply(location, List.of("b", "notes.txt"))).contains("stay in its folder", "b, notes.txt");
        assertThat(RuntimeLevelCommand.purgedReply(new LevelFiles.Purged(1, List.of()), trash)).contains("1 folder").doesNotContain("Kept");
        assertThat(RuntimeLevelCommand.purgedReply(new LevelFiles.Purged(2, List.of(trash, trash)), trash)).contains("2 folders", "Kept", "2 entries", Path.of("world/atlantis/trash").toString());
    }
}
