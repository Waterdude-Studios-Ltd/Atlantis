package de.waterdu.atlantis.util.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link AnnotationScanner}, which finds annotated classes in directories and in the roots of jars.
 */
class AnnotationScannerTest {

    /**
     * Checks that annotated classes are found in the root of a jar opened as a zip file system, as for a mod that is
     * nested in another jar, and that a class without the annotation is not.
     *
     * @param dir a temporary directory
     * @throws IOException if the jar cannot be written or opened
     */
    @Test
    void findsAnnotatedClassesInAJarRoot(@TempDir Path dir) throws IOException {
        var jar = dir.resolve("nested.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            AnnotationScannerTest.add(out, Tagged.class);
            AnnotationScannerTest.add(out, Untagged.class);
        }

        try (var fs = FileSystems.newFileSystem(jar)) {
            var found = AnnotationScanner.scan(List.of(fs.getPath("/")), List.of(Marker.class));

            assertThat(found).isEqualTo(Map.of(Marker.class, List.of(Tagged.class.getName())));
        }
    }

    /**
     * Checks that an annotation without matches still has an entry.
     *
     * @param dir an empty temporary directory
     */
    @Test
    void anAnnotationWithoutMatchesHasAnEmptyEntry(@TempDir Path dir) {
        assertThat(AnnotationScanner.scan(List.of(dir), List.of(Marker.class))).isEqualTo(Map.of(Marker.class, List.of()));
    }

    /**
     * Adds the class file of the class to the jar, at the path of its binary name.
     *
     * @param out the jar to write to
     * @param clazz the class to add
     * @throws IOException if the class file cannot be read or written
     */
    private static void add(JarOutputStream out, Class<?> clazz) throws IOException {
        var name = clazz.getName().replace('.', '/') + ".class";
        try (var in = AnnotationScannerTest.class.getClassLoader().getResourceAsStream(name)) {
            assertThat(in).isNotNull();
            out.putNextEntry(new JarEntry(name));
            in.transferTo(out);
            out.closeEntry();
        }
    }

    /**
     * Marks the classes that the scan must find.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @interface Marker {}

    /**
     * Carries the annotation.
     */
    @Marker
    static final class Tagged {}

    /**
     * Carries no annotation.
     */
    static final class Untagged {}
}
