package de.waterdu.atlantis.mod.impl.fabric;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how {@link TineRemapper} picks the path that tiny-remapper reads for a mod.
 */
class TineRemapperTest {

    /**
     * Checks that the root of a jar's zip file system becomes the jar file, and that other paths stay as they are.
     *
     * @param directory a temporary directory
     * @throws Exception if the jar cannot be made
     */
    @Test
    void theRootOfAJarBecomesTheJarFile(@TempDir Path directory) throws Exception {
        var jar = directory.resolve("mod with spaces.jar");
        try (var zip = FileSystems.newFileSystem(jar, Map.of("create", "true"))) {
            Files.createDirectories(zip.getPath("META-INF/jars"));
            Files.write(zip.getPath("META-INF/jars/library.jar"), new byte[0]);
        }

        try (var zip = FileSystems.newFileSystem(jar)) {
            var root = zip.getRootDirectories().iterator().next();
            assertThat(TineRemapper.sourceOf(root)).isEqualTo(jar);
            assertThat(TineRemapper.sourceOf(zip.getPath("META-INF"))).isEqualTo(zip.getPath("META-INF"));
        }

        assertThat(TineRemapper.sourceOf(directory)).isEqualTo(directory);
    }
}
