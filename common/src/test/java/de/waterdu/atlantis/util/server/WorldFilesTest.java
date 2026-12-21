package de.waterdu.atlantis.util.server;

import de.waterdu.atlantis.level.chunk.AtlantisChunkLoader;
import de.waterdu.atlantis.level.chunk.AtlantisChunkStorage;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests that {@link WorldFiles} never replaces a file of the world that it could not read.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class WorldFilesTest {

    @TempDir
    private Path world;

    /**
     * Forgets the chunks of the test world.
     */
    @AfterEach
    void unload() {
        AtlantisChunkStorage.unload();
    }

    /**
     * Checks that a {@code chunks.json} that does not read, or that is empty after a power loss, is kept under another
     * name when the server starts, although the start saves the chunks.
     *
     * @param content the content of the file
     * @param loader the test mod loader
     * @throws IOException if a file cannot be written or read
     */
    @ParameterizedTest
    @ValueSource(strings = {"{\"permanent_chunks\": [", ""})
    void anUnreadableFileIsKept(String content, TestModLoader loader) throws IOException {
        var server = this.server(loader);
        var file = this.file();
        Files.writeString(file, content);

        AtlantisChunkStorage.load(server);
        AtlantisChunkLoader.setup(Runnable::run);

        assertThat(file).content().contains("permanent_chunks");
        var broken = this.files().stream().filter(path -> path.getFileName().toString().startsWith("chunks.json.broken-")).toList();
        assertThat(broken).hasSize(1);
        assertThat(broken.getFirst()).hasContent(content);
    }

    /**
     * Checks that a file that reads is not renamed.
     *
     * @param loader the test mod loader
     * @throws IOException if a file cannot be written or read
     */
    @Test
    void aReadableFileStays(TestModLoader loader) throws IOException {
        var server = this.server(loader);
        Files.writeString(this.file(), "{\"permanent_chunks\": [], \"transient_chunks\": []}");

        AtlantisChunkStorage.load(server);

        assertThat(this.files()).containsExactly(this.file());
    }

    /**
     * Checks that a file that cannot be read and cannot be renamed is not replaced, until it reads again.
     *
     * @param loader the test mod loader
     * @throws IOException if a file cannot be written or read
     */
    @Test
    void aFileThatCannotBeRenamedIsNotReplaced(TestModLoader loader) throws IOException {
        var server = this.server(loader);
        var file = this.file();
        var folder = WorldFiles.folder(this.world);
        Files.writeString(file, "{broken");
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            AtlantisChunkStorage.load(server);
        } finally {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-xr-x"));
        }

        WorldFiles.write(file, "{}");
        assertThat(file).hasContent("{broken");

        Files.writeString(file, "{\"permanent_chunks\": []}");
        AtlantisChunkStorage.load(server);
        WorldFiles.write(file, "{}");
        assertThat(file).hasContent("{}");
    }

    /**
     * Checks that a write that fails leaves no temporary file.
     *
     * @throws IOException if the folder cannot be read
     */
    @Test
    void aFailedWriteLeavesNoTemporaryFile() throws IOException {
        var target = Files.createDirectories(WorldFiles.folder(this.world).resolve("chunks.json"));
        Files.writeString(target.resolve("child"), "a folder that is not empty cannot be replaced");

        WorldFiles.write(target, "{}");

        assertThat(this.files()).containsExactly(target);
    }

    /**
     * Gives the loader a server with the test world.
     *
     * @param loader the test mod loader
     * @return the server
     * @throws IOException if the folder cannot be created
     */
    private MinecraftServer server(TestModLoader loader) throws IOException {
        Files.createDirectories(WorldFiles.folder(this.world));
        var server = mock(MinecraftServer.class);
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(this.world);
        loader.server(server);
        return server;
    }

    /**
     * @return the chunk file of the test world
     */
    private Path file() {
        return WorldFiles.folder(this.world).resolve("chunks.json");
    }

    /**
     * Lists the Atlantis folder of the test world.
     *
     * @return the files in the folder
     * @throws IOException if the folder cannot be read
     */
    private List<Path> files() throws IOException {
        try (var files = Files.list(WorldFiles.folder(this.world))) {
            return files.toList();
        }
    }
}
