package de.waterdu.atlantis.util.server;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the files that {@link WorldFiles#write(Path, String)} leaves in its folder.
 */
class WorldFilesWriteTest {

    /**
     * Checks that a write replaces the file and leaves no other file.
     *
     * @param folder a temporary folder
     * @throws IOException if the folder cannot be read
     */
    @Test
    void aWriteReplacesTheFile(@TempDir Path folder) throws IOException {
        var file = Files.writeString(folder.resolve("data.json"), "a long old text");

        WorldFiles.write(file, "new");

        assertThat(file).hasContent("new");
        assertThat(folder).isDirectoryContaining(file::equals).isDirectoryNotContaining(path -> !path.equals(file));
    }

    /**
     * Checks that a write that fails leaves no temporary file. A folder that is not empty cannot be replaced.
     *
     * @param folder a temporary folder
     * @throws IOException if a file cannot be written or read
     */
    @Test
    void aFailedWriteLeavesNoTemporaryFile(@TempDir Path folder) throws IOException {
        var target = Files.createDirectory(folder.resolve("data.json"));
        Files.writeString(target.resolve("child"), "child");

        WorldFiles.write(target, "new");

        assertThat(folder).isDirectoryNotContaining(path -> !path.equals(target));
    }
}
