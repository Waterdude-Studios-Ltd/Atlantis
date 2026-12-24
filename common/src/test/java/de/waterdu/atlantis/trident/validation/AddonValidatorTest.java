package de.waterdu.atlantis.trident.validation;

import com.google.testing.compile.Compilation;
import com.google.testing.compile.JavaFileObjects;
import de.waterdu.atlantis.network.internal.AddonMessageValidator;
import de.waterdu.atlantis.trident.Addon;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;

/**
 * Tests that {@link AddonValidator} checks the shape and the location of {@link Addon.Setup}, {@link Addon.Teardown},
 * {@link Addon.Persist} and {@link Addon.Restore} methods.
 */
class AddonValidatorTest {

    /**
     * Compiles the class {@code test.Sample} with {@link AddonValidator}. The source imports {@link Addon}.
     *
     * @param body the source of the class, after the package and import lines
     * @return the result of the compilation
     */
    private static Compilation compile(String body) {
        return javac()
                .withProcessors(new AddonValidator())
                .compile(JavaFileObjects.forSourceString("test.Sample", """
                        package test;

                        import de.waterdu.atlantis.trident.Addon;

                        """ + body));
    }

    /**
     * Compiles the class {@code test.Sample} with {@link AddonValidator} as a class of the {@code client} source set of
     * an addon. The source imports {@link Addon}.
     *
     * @param body the source of the class, after the package and import lines
     * @return the result of the compilation
     */
    private static Compilation compileClient(String body) {
        return javac()
                .withProcessors(new AddonValidator())
                .withOptions("-A" + AddonSourceSets.OPTION + "=" + AddonSourceSets.CLIENT)
                .compile(JavaFileObjects.forSourceString("test.Sample", """
                        package test;

                        import de.waterdu.atlantis.trident.Addon;

                        """ + body));
    }

    /**
     * Checks that a static, no-argument, void setup in an {@link Addon} class compiles without warnings.
     */
    @Test
    void acceptsStaticNoArgVoidSetups() {
        var compilation = compile("""
                @Addon
                public class Sample {
                    @Addon.Setup
                    private static void setup() {}
                }
                """);

        assertThat(compilation).succeededWithoutWarnings();
    }

    /**
     * Checks that a setup method that is not static, has arguments or returns a value causes one error on its line.
     *
     * @param method the source of the setup method
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "void setup() {}",
            "static void setup(String argument) {}",
            "static int setup() { return 0; }",
    })
    void rejectsOtherSetupShapes(String method) {
        var compilation = compile("""
                @Addon
                public class Sample {
                    @Addon.Setup
                    %s
                }
                """.formatted(method));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("setup must be a static ()V method").inFile(compilation.sourceFiles().getFirst()).onLineContaining("setup(");
    }

    /**
     * Checks that a setup method in a class without {@link Addon} causes one error.
     */
    @Test
    void rejectsSetupsOutsideAddonClasses() {
        var compilation = compile("""
                public class Sample {
                    @Addon.Setup
                    static void setup() {}
                }
                """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("setup must be declared in an @Addon class");
    }

    /**
     * Checks that an {@link Addon} class with two setup methods causes one error.
     */
    @Test
    void rejectsMultipleSetups() {
        var compilation = compile("""
                @Addon
                public class Sample {
                    @Addon.Setup
                    static void first() {}

                    @Addon.Setup
                    static void second() {}
                }
                """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("addon class has more than one @Addon.Setup method");
    }

    /**
     * Checks that an {@link Addon} class without a setup method compiles with a warning.
     */
    @Test
    void warnsAboutAddonClassesWithoutSetups() {
        var compilation = compile("""
                @Addon
                public class Sample {}
                """);

        assertThat(compilation).succeeded();
        assertThat(compilation).hadWarningContaining("addon class has no @Addon.Setup method");
    }

    /**
     * Checks that an {@link Addon} class with a valid teardown, persist and restore compiles without warnings.
     *
     * @param type the state type that persist returns and restore takes
     */
    @ParameterizedTest
    @ValueSource(strings = {"com.google.gson.JsonElement", "net.minecraft.nbt.CompoundTag"})
    void acceptsValidTeardownAndStateMethods(String type) {
        var compilation = compile("""
                @Addon
                public class Sample {
                    @Addon.Setup
                    static void setup() {}

                    @Addon.Teardown
                    static void teardown() {}

                    @Addon.Persist
                    static %1$s persist() { return null; }

                    @Addon.Restore
                    static void restore(%1$s state) {}
                }
                """.formatted(type));

        assertThat(compilation).succeededWithoutWarnings();
    }

    /**
     * Checks that a teardown method that is not static, has arguments or returns a value causes one error on its line.
     *
     * @param method the source of the teardown method
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "void teardown() {}",
            "static void teardown(String argument) {}",
            "static int teardown() { return 0; }",
    })
    void rejectsOtherTeardownShapes(String method) {
        var compilation = compile("""
                @Addon
                public class Sample {
                    @Addon.Setup
                    static void setup() {}

                    @Addon.Teardown
                    %s
                }
                """.formatted(method));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("teardown must be a static ()V method").inFile(compilation.sourceFiles().getFirst()).onLineContaining("teardown(");
    }

    /**
     * Checks that a teardown method in a class without {@link Addon} causes one error.
     */
    @Test
    void rejectsTeardownsOutsideAddonClasses() {
        var compilation = compile("""
                public class Sample {
                    @Addon.Teardown
                    static void teardown() {}
                }
                """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("teardown must be declared in an @Addon class");
    }

    /**
     * Checks that an {@link Addon} class with two methods with the same annotation causes one error.
     *
     * @param annotation the simple name of the annotation in {@link Addon}
     */
    @ParameterizedTest
    @ValueSource(strings = {"Teardown", "Persist", "Restore"})
    void rejectsMultipleTeardownAndStateMethods(String annotation) {
        var methods = switch (annotation) {
            case "Teardown" -> "static void first() {}\n@Addon.Teardown\nstatic void second() {}";
            case "Persist" -> "static com.google.gson.JsonElement first() { return null; }\n@Addon.Persist\nstatic com.google.gson.JsonElement second() { return null; }";
            default -> "static void first(com.google.gson.JsonElement state) {}\n@Addon.Restore\nstatic void second(com.google.gson.JsonElement state) {}";
        };
        var compilation = compile("""
                @Addon
                public class Sample {
                    @Addon.Setup
                    static void setup() {}

                    @Addon.%s
                    %s
                }
                """.formatted(annotation, methods));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("addon class has more than one @Addon." + annotation + " method");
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
                @Addon
                public class Sample {
                    @Addon.Setup
                    static void setup() {}

                    @Addon.Persist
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
                @Addon
                public class Sample {
                    @Addon.Setup
                    static void setup() {}

                    @Addon.Restore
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
                @Addon
                public class Sample {
                    @Addon.Setup
                    static void setup() {}

                    @Addon.Persist
                    static com.google.gson.JsonElement persist() { return null; }

                    @Addon.Restore
                    static void restore(net.minecraft.nbt.CompoundTag state) {}
                }
                """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("restore must take the type that persist returns (com.google.gson.JsonElement)");
    }

    /**
     * Checks that persist and restore methods in a class without {@link Addon} cause one error each.
     */
    @Test
    void rejectsStateMethodsOutsideAddonClasses() {
        var compilation = compile("""
                public class Sample {
                    @Addon.Persist
                    static com.google.gson.JsonElement persist() { return null; }

                    @Addon.Restore
                    static void restore(com.google.gson.JsonElement state) {}
                }
                """);

        assertThat(compilation).hadErrorCount(2);
        assertThat(compilation).hadErrorContaining("persist must be declared in an @Addon class");
        assertThat(compilation).hadErrorContaining("restore must be declared in an @Addon class");
    }

    /**
     * Checks that an {@link Addon} class and each of its annotated methods in the {@code client} source set cause one
     * error each, which names the element and says that it must be in {@code main}.
     */
    @Test
    void refusesAddonElementsInTheClientSourceSet() {
        var compilation = compileClient("""
                @Addon
                public class Sample {
                    @Addon.Setup
                    static void setup() {}

                    @Addon.Teardown
                    static void teardown() {}

                    @Addon.Persist
                    static com.google.gson.JsonElement persist() { return null; }

                    @Addon.Restore
                    static void restore(com.google.gson.JsonElement state) {}
                }
                """);

        assertThat(compilation).hadErrorCount(5);
        assertThat(compilation).hadErrorContaining("@Addon class test.Sample is in the client source set. It must be in main.");
        assertThat(compilation).hadErrorContaining("@Addon.Setup method test.Sample.setup is in the client source set. It must be in main.");
        assertThat(compilation).hadErrorContaining("@Addon.Teardown method test.Sample.teardown is in the client source set. It must be in main.");
        assertThat(compilation).hadErrorContaining("@Addon.Persist method test.Sample.persist is in the client source set. It must be in main.");
        assertThat(compilation).hadErrorContaining("@Addon.Restore method test.Sample.restore is in the client source set. It must be in main.")
                .inFile(compilation.sourceFiles().getFirst()).onLineContaining("restore(");
    }

    /**
     * Checks that a class without Atlantis annotations compiles without warnings in the {@code client} source set. The
     * compilation also runs {@link AddonMessageValidator}, as an addon build does, because javac warns about an option
     * that no processor that ran declares, and {@link AddonValidator} does not run without its annotations.
     */
    @Test
    void acceptsOtherClassesInTheClientSourceSet() {
        var compilation = javac()
                .withProcessors(new AddonMessageValidator(), new AddonValidator())
                .withOptions("-A" + AddonSourceSets.OPTION + "=" + AddonSourceSets.CLIENT)
                .compile(JavaFileObjects.forSourceString("test.Sample", """
                        package test;

                        public class Sample {
                            static void setup() {}
                        }
                        """));

        assertThat(compilation).succeededWithoutWarnings();
    }

    /**
     * Checks that the {@code main} source set, named with the option, keeps the checks of the methods.
     */
    @Test
    void checksMethodsInTheMainSourceSet() {
        var compilation = javac()
                .withProcessors(new AddonValidator())
                .withOptions("-A" + AddonSourceSets.OPTION + "=main")
                .compile(JavaFileObjects.forSourceString("test.Sample", """
                        package test;

                        import de.waterdu.atlantis.trident.Addon;

                        @Addon
                        public class Sample {
                            @Addon.Setup
                            void setup() {}
                        }
                        """));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("setup must be a static ()V method");
    }

    /**
     * Checks that an {@link Addon.Client} method in {@code main} causes an error that names it and says that it must be
     * in the {@code client} source set.
     */
    @Test
    void addonClientInMainIsRefused() {
        var compilation = compile("""
                public class Sample {
                    @Addon.Client
                    static void client() {}
                }
                """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("@Addon.Client method test.Sample.client is in the main source set. It must be in client.")
                .inFile(compilation.sourceFiles().getFirst()).onLineContaining("client()");
    }

    /**
     * Checks that a static, no-argument, void {@link Addon.Client} method in a class of the {@code client} source set
     * compiles without warnings, also outside an {@link Addon} class.
     */
    @Test
    void acceptsClientMethodsInTheClientSourceSet() {
        var compilation = compileClient("""
                public class Sample {
                    @Addon.Client
                    private static void client() {}
                }
                """);

        assertThat(compilation).succeededWithoutWarnings();
    }

    /**
     * Checks that an {@link Addon.Client} method that is not static, takes parameters or returns a value is an error.
     *
     * @param method the source of the method after the annotation
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "void client() {}",
            "static void client(String argument) {}",
            "static int client() { return 0; }"
    })
    void rejectsOtherClientShapes(String method) {
        var compilation = compileClient("""
                public class Sample {
                    @Addon.Client
                    %s
                }
                """.formatted(method));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("client must be a static ()V method");
    }

    /**
     * Checks that two {@link Addon.Client} methods in one compilation cause an error on each, because an addon has at
     * most one.
     */
    @Test
    void rejectsMultipleClientMethods() {
        var compilation = compileClient("""
                public class Sample {
                    @Addon.Client
                    static void first() {}

                    @Addon.Client
                    static void second() {}
                }
                """);

        assertThat(compilation).hadErrorCount(2);
        assertThat(compilation).hadErrorContaining("an addon has at most one @Addon.Client method, but this compilation has 2: test.Sample.first, test.Sample.second");
    }
}
