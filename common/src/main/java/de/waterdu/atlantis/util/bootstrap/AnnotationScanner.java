package de.waterdu.atlantis.util.bootstrap;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Finds the classes that carry an annotation directly, by reading class files under any {@link Path} with ASM. The
 * path can be on any file system, such as the root of a jar that is nested in another jar. Classes are not loaded.
 */
public final class AnnotationScanner {

    private static final List<String> REJECTED_PACKAGES = List.of("net/minecraft/", "com/mojang/", "net/fabricmc/");
    private static final int READ_FLAGS = ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES;

    private AnnotationScanner() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Reads each class file under the roots and finds the classes that carry one of the annotations. Classes in the
     * Minecraft, Mojang and Fabric packages are skipped. A class file that cannot be read is logged and skipped.
     *
     * @param roots the directories to scan, which are the roots of the class paths
     * @param annotations the annotations to find
     * @return the binary names of the annotated classes, keyed by annotation. Each annotation has an entry, which can
     *     be empty.
     */
    public static Map<Class<? extends Annotation>, List<String>> scan(Collection<Path> roots, Collection<Class<? extends Annotation>> annotations) {
        var byDescriptor = new HashMap<String, Class<? extends Annotation>>();
        var result = new HashMap<Class<? extends Annotation>, List<String>>();
        for (var annotation : annotations) {
            byDescriptor.put(Type.getDescriptor(annotation), annotation);
            result.put(annotation, new ArrayList<>());
        }

        for (var root : roots) {
            try (Stream<Path> files = Files.walk(root)) {
                files.filter(file -> file.getFileName() != null && file.getFileName().toString().endsWith(".class") && Files.isRegularFile(file))
                        .forEach(file -> AnnotationScanner.read(root, file, byDescriptor, result));
            } catch (IOException | RuntimeException e) {
                AtlantisLogger.error("Failed to scan {} for annotated classes: {}", root, e.toString());
            }
        }

        return result;
    }

    /**
     * Reads one class file and adds its name to the result of each annotation it carries.
     *
     * @param root the root of the class path
     * @param file the class file
     * @param byDescriptor the annotations to find, keyed by descriptor
     * @param result the annotated classes, keyed by annotation
     */
    private static void read(Path root, Path file, Map<String, Class<? extends Annotation>> byDescriptor, Map<Class<? extends Annotation>, List<String>> result) {
        var relative = root.relativize(file).toString().replace(root.getFileSystem().getSeparator(), "/");
        if (relative.startsWith("/")) {
            relative = relative.substring(1);
        }

        if (relative.endsWith("module-info.class") || relative.endsWith("package-info.class") || relative.startsWith("META-INF/")) {
            return;
        }

        for (var rejected : REJECTED_PACKAGES) {
            if (relative.startsWith(rejected)) {
                return;
            }
        }

        try {
            var reader = new ClassReader(Files.readAllBytes(file));
            var name = reader.getClassName().replace('/', '.');
            reader.accept(new ClassVisitor(Opcodes.ASM9) {

                /**
                 * Adds the class to the result if the annotation is one of the annotations to find.
                 *
                 * @param descriptor the descriptor of the annotation
                 * @param visible {@code true} if the annotation is visible at runtime
                 * @return {@code null}, because the values of the annotation are not needed
                 */
                @Override
                public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                    var annotation = byDescriptor.get(descriptor);
                    if (annotation != null) {
                        result.get(annotation).add(name);
                    }
                    return null;
                }
            }, READ_FLAGS);
        } catch (IOException | RuntimeException e) {
            AtlantisLogger.debug("Failed to read class file {}: {}", file, e.toString());
        }
    }
}
