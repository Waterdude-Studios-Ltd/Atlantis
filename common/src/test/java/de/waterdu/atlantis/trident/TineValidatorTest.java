package de.waterdu.atlantis.trident;

import com.google.testing.compile.Compilation;
import com.google.testing.compile.JavaFileObjects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;

/**
 * Tests that {@link TineValidator} checks the shape and the location of {@link Tine.Barb}, {@link Tine.Unbarb},
 * {@link Tine.Persist} and {@link Tine.Restore} methods.
 */
class TineValidatorTest {

    /**
     * Compiles the class {@code test.Sample} with {@link TineValidator}. The source imports {@link Tine}.
     *
     * @param body the source of the class, after the package and import lines
     * @return the result of the compilation
     */
    private static Compilation compile(String body) {
        return javac()
                .withProcessors(new TineValidator())
                .compile(JavaFileObjects.forSourceString("test.Sample", """
                        package test;

                        import de.waterdu.atlantis.trident.Tine;

                        """ + body));
    }

    /**
     * Checks that a static, no-argument, void barb in a {@link Tine} class compiles without warnings.
     */
    @Test
    void acceptsStaticNoArgVoidBarbs() {
        var compilation = compile("""
                @Tine
                public class Sample {
                    @Tine.Barb
                    private static void barb() {}
                }
                """);

        assertThat(compilation).succeededWithoutWarnings();
    }

    /**
     * Checks that a barb that is not static, has arguments or returns a value causes one error on its line.
     *
     * @param method the source of the barb method
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "void barb() {}",
            "static void barb(String argument) {}",
            "static int barb() { return 0; }",
    })
    void rejectsOtherBarbShapes(String method) {
        var compilation = compile("""
                @Tine
                public class Sample {
                    @Tine.Barb
                    %s
                }
                """.formatted(method));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("barb must be a static ()V method").inFile(compilation.sourceFiles().getFirst()).onLineContaining("barb(");
    }

    /**
     * Checks that a barb in a class without {@link Tine} causes one error.
     */
    @Test
    void rejectsBarbsOutsideTineClasses() {
        var compilation = compile("""
                public class Sample {
                    @Tine.Barb
                    static void barb() {}
                }
                """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("barb must be declared in a @Tine class");
    }

    /**
     * Checks that a {@link Tine} class with two barbs causes one error.
     */
    @Test
    void rejectsMultipleBarbs() {
        var compilation = compile("""
                @Tine
                public class Sample {
                    @Tine.Barb
                    static void first() {}

                    @Tine.Barb
                    static void second() {}
                }
                """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("tine class has more than one @Tine.Barb method");
    }

    /**
     * Checks that a {@link Tine} class without a barb compiles with a warning.
     */
    @Test
    void warnsAboutTineClassesWithoutBarbs() {
        var compilation = compile("""
                @Tine
                public class Sample {}
                """);

        assertThat(compilation).succeeded();
        assertThat(compilation).hadWarningContaining("tine class has no @Tine.Barb method");
    }

    /**
     * Checks that a {@link Tine} class with a valid unbarb, persist and restore compiles without warnings.
     *
     * @param type the state type that persist returns and restore takes
     */
    @ParameterizedTest
    @ValueSource(strings = {"com.google.gson.JsonElement", "net.minecraft.nbt.CompoundTag"})
    void acceptsValidTeardownAndStateMethods(String type) {
        var compilation = compile("""
                @Tine
                public class Sample {
                    @Tine.Barb
                    static void barb() {}

                    @Tine.Unbarb
                    static void unbarb() {}

                    @Tine.Persist
                    static %1$s persist() { return null; }

                    @Tine.Restore
                    static void restore(%1$s state) {}
                }
                """.formatted(type));

        assertThat(compilation).succeededWithoutWarnings();
    }

    /**
     * Checks that an unbarb that is not static, has arguments or returns a value causes one error on its line.
     *
     * @param method the source of the unbarb method
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "void unbarb() {}",
            "static void unbarb(String argument) {}",
            "static int unbarb() { return 0; }",
    })
    void rejectsOtherUnbarbShapes(String method) {
        var compilation = compile("""
                @Tine
                public class Sample {
                    @Tine.Barb
                    static void barb() {}

                    @Tine.Unbarb
                    %s
                }
                """.formatted(method));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("unbarb must be a static ()V method").inFile(compilation.sourceFiles().getFirst()).onLineContaining("unbarb(");
    }

    /**
     * Checks that an unbarb in a class without {@link Tine} causes one error.
     */
    @Test
    void rejectsUnbarbsOutsideTineClasses() {
        var compilation = compile("""
                public class Sample {
                    @Tine.Unbarb
                    static void unbarb() {}
                }
                """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("unbarb must be declared in a @Tine class");
    }

    /**
     * Checks that a {@link Tine} class with two methods with the same annotation causes one error.
     *
     * @param annotation the simple name of the annotation in {@link Tine}
     */
    @ParameterizedTest
    @ValueSource(strings = {"Unbarb", "Persist", "Restore"})
    void rejectsMultipleTeardownAndStateMethods(String annotation) {
        var methods = switch (annotation) {
            case "Unbarb" -> "static void first() {}\n@Tine.Unbarb\nstatic void second() {}";
            case "Persist" -> "static com.google.gson.JsonElement first() { return null; }\n@Tine.Persist\nstatic com.google.gson.JsonElement second() { return null; }";
            default -> "static void first(com.google.gson.JsonElement state) {}\n@Tine.Restore\nstatic void second(com.google.gson.JsonElement state) {}";
        };
        var compilation = compile("""
                @Tine
                public class Sample {
                    @Tine.Barb
                    static void barb() {}

                    @Tine.%s
                    %s
                }
                """.formatted(annotation, methods));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("tine class has more than one @Tine." + annotation + " method");
    }

    /**
     * Checks that a persist that is not static, has parameters or returns another type causes one error on its line.
     *
     * @param method the source of the persist method
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "com.google.gson.JsonElement persist() { return null; }",
            "static com.google.gson.JsonElement persist(String argument) { return null; }",
            "static String persist() { return null; }",
            "static void persist() {}",
    })
    void rejectsOtherPersistShapes(String method) {
        var compilation = compile("""
                @Tine
                public class Sample {
                    @Tine.Barb
                    static void barb() {}

                    @Tine.Persist
                    %s
                }
                """.formatted(method));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("persist must be a static method with no parameters").inFile(compilation.sourceFiles().getFirst()).onLineContaining("persist(");
    }

    /**
     * Checks that a restore that is not static, or does not have exactly one state parameter, causes one error on
     * its line.
     *
     * @param method the source of the restore method
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "void restore(com.google.gson.JsonElement state) {}",
            "static void restore() {}",
            "static void restore(String state) {}",
            "static void restore(com.google.gson.JsonElement state, String other) {}",
    })
    void rejectsOtherRestoreShapes(String method) {
        var compilation = compile("""
                @Tine
                public class Sample {
                    @Tine.Barb
                    static void barb() {}

                    @Tine.Restore
                    %s
                }
                """.formatted(method));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("restore must be a static method with one").inFile(compilation.sourceFiles().getFirst()).onLineContaining("restore(");
    }

    /**
     * Checks that a restore that takes another state type than persist returns causes one error.
     */
    @Test
    void rejectsMismatchedStateTypes() {
        var compilation = compile("""
                @Tine
                public class Sample {
                    @Tine.Barb
                    static void barb() {}

                    @Tine.Persist
                    static com.google.gson.JsonElement persist() { return null; }

                    @Tine.Restore
                    static void restore(net.minecraft.nbt.CompoundTag state) {}
                }
                """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("restore must take the type that persist returns (com.google.gson.JsonElement)");
    }

    /**
     * Checks that persist and restore methods in a class without {@link Tine} cause one error each.
     */
    @Test
    void rejectsStateMethodsOutsideTineClasses() {
        var compilation = compile("""
                public class Sample {
                    @Tine.Persist
                    static com.google.gson.JsonElement persist() { return null; }

                    @Tine.Restore
                    static void restore(com.google.gson.JsonElement state) {}
                }
                """);

        assertThat(compilation).hadErrorCount(2);
        assertThat(compilation).hadErrorContaining("persist must be declared in a @Tine class");
        assertThat(compilation).hadErrorContaining("restore must be declared in a @Tine class");
    }
}
