package de.waterdu.atlantis;

import de.waterdu.atlantis.network.internal.AddonMessageValidator;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the files that declare Atlantis' annotation processors to javac and to Gradle.
 */
class AnnotationProcessorsTest {

    private static final String SERVICES = "META-INF/services/javax.annotation.processing.Processor";
    private static final String INCREMENTAL = "META-INF/gradle/incremental.annotation.processors";

    /**
     * Checks that Gradle knows each processor of the service file as an incremental processor, so that an addon build
     * compiles incrementally. Each one is aggregating, so that Gradle checks all of its types again, except
     * {@link AddonMessageValidator}: it gets every annotation, and Gradle recompiles all sources for an aggregating
     * processor that gets an annotation with source retention, such as {@link Override}.
     *
     * @throws IOException if a file cannot be read
     */
    @Test
    void everyProcessorIsIncremental() throws IOException {
        var processors = atlantisLines(SERVICES);
        var declared = new ArrayList<String>();
        for (var processor : processors) {
            var type = processor.equals(AddonMessageValidator.class.getName()) ? "isolating" : "aggregating";
            declared.add(processor + "," + type);
        }

        assertThat(processors).isNotEmpty();
        assertThat(atlantisLines(INCREMENTAL)).containsExactlyInAnyOrderElementsOf(declared);
    }

    /**
     * Reads the lines of the copy of a resource that lists Atlantis' processors.
     *
     * @param name the name of the resource
     * @return the lines that are not blank, without spaces at the ends
     * @throws IOException if the resource cannot be read
     */
    private static List<String> atlantisLines(String name) throws IOException {
        for (var url : Collections.list(AnnotationProcessorsTest.class.getClassLoader().getResources(name))) {
            var lines = lines(url);
            if (lines.stream().anyMatch(line -> line.startsWith("de.waterdu.atlantis."))) {
                return lines;
            }
        }

        return List.of();
    }

    /**
     * @param url the location of a resource
     * @return the lines of the resource that are not blank, without spaces at the ends
     * @throws IOException if the resource cannot be read
     */
    private static List<String> lines(URL url) throws IOException {
        try (InputStream input = url.openStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        }
    }
}
