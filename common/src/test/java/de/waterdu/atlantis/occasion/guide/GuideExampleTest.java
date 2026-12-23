package de.waterdu.atlantis.occasion.guide;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Compares the example of an occasion type in {@code docs/ADDON_STYLE_GUIDE.md} with {@link MyAddon}, which the build compiles.
 * {@link MyAddon} has no Javadoc on purpose, because the guide shows the same text.
 */
class GuideExampleTest {

    private static final String GUIDE = "docs/ADDON_STYLE_GUIDE.md";
    private static final String SOURCE = "common/src/test/java/de/waterdu/atlantis/occasion/guide/MyAddon.java";
    private static final String HEADING = "#### Occasions that go on after a restart";

    /**
     * Checks that the code block of the guide is the code of {@link MyAddon} without its package and imports.
     *
     * @throws IOException if a file cannot be read
     */
    @Test
    void theGuideHasTheCompiledExample() throws IOException {
        var root = GuideExampleTest.root();
        var section = Files.readString(root.resolve(GUIDE)).split(HEADING, 2)[1];
        var block = section.split("```java\n", 2)[1].split("```", 2)[0];
        var source = Files.readString(root.resolve(SOURCE));

        assertThat(block).isEqualTo(source.substring(source.indexOf("@Addon\n")));
    }

    /**
     * Finds the root folder of the repository, because the tests run in the folder of a module.
     *
     * @return the folder
     */
    private static Path root() {
        var folder = Path.of("").toAbsolutePath();
        while (!Files.exists(folder.resolve(GUIDE))) {
            folder = folder.getParent();
        }
        return folder;
    }
}
