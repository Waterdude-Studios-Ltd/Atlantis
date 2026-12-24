package de.waterdu.atlantis.network.internal;

import com.google.testing.compile.Compilation;
import com.google.testing.compile.JavaFileObjects;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.trident.validation.AddonSourceSets;
import de.waterdu.atlantis.trident.validation.AddonValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import javax.annotation.processing.Processor;
import javax.tools.JavaFileObject;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link AddonMessageValidator} refuses at compile time the message records that {@link RecordCodec} cannot
 * encode, and the messages that have the same ID.
 */
@MinecraftBootstrapped
class AddonMessageValidatorTest {

    private static final String IMPORTS = """
        package test;

        import de.waterdu.atlantis.network.MessageId;
        import de.waterdu.atlantis.network.AddonMessage;
        import de.waterdu.atlantis.network.AddonRequest;
        import de.waterdu.atlantis.util.text.Text;
        import net.minecraft.core.BlockPos;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.item.ItemStack;

        import java.util.List;
        import java.util.Map;
        import java.util.Optional;
        import java.util.Set;
        import java.util.UUID;

        """;

    private static final String SAMPLE = """
        public record Sample(
            %s content
        ) implements AddonMessage {

            public enum Kind { FIRST, SECOND { } }

            public record Point(int x, int y) {}

            public record Loop(List<Loop> next, Optional<Loop> parent) {}

            public record Holder(Object value) {}

            public record Box<T>(T value) {}
        }
        """;

    /**
     * Compiles the class {@code test.Sample} with {@link AddonMessageValidator}. The source imports the message types
     * and the leaf types of Minecraft and Atlantis.
     *
     * @param body the source of the class, after the package and import lines
     * @return the result of the compilation
     */
    private static Compilation compile(String body) {
        return javac()
            .withProcessors(new AddonMessageValidator())
            .compile(JavaFileObjects.forSourceString("test.Sample", IMPORTS + body));
    }

    /**
     * Checks that the validator and {@link RecordCodec#requireSupported} both accept a message with a component of
     * each supported type. The two keep the same type list with this test and
     * {@link #refusesEveryUnsupportedType(String)}.
     *
     * @param type the type of the component
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "boolean", "byte", "short", "int", "long", "float", "double",
        "Boolean", "Byte", "Short", "Integer", "Long", "Float", "Double",
        "String", "UUID", "Text", "ItemStack", "ResourceLocation", "BlockPos",
        "Kind", "java.time.DayOfWeek", "net.minecraft.world.Difficulty", "Point", "Loop", "Sample",
        "@org.jspecify.annotations.Nullable String",
        "Optional<String>", "Optional<Optional<Point>>", "List<Point>", "List<List<Text>>",
        "Set<Boolean>", "Set<Byte>", "Set<Short>", "Set<Integer>", "Set<Long>", "Set<Float>", "Set<Double>",
        "Set<String>", "Set<UUID>", "Set<ResourceLocation>", "Set<Kind>",
        "Map<String, List<ItemStack>>", "Map<Kind, Optional<Text>>", "Map<Long, Map<UUID, BlockPos>>",
        "Map<ResourceLocation, Loop>",
    })
    void acceptsEverySupportedType(String type) {
        var source = SAMPLE.formatted(type);

        assertThat(compile(source)).succeededWithoutWarnings();
        assertThat(codecAccepts(source)).as("RecordCodec accepts %s", type).isTrue();
    }

    /**
     * Checks that the validator accepts each leaf type of {@link RecordCodec}, so that a new leaf type cannot miss the
     * validator.
     */
    @Test
    void acceptsEachLeafTypeOfTheCodec() {
        assertThat(RecordCodec.leafTypes()).isNotEmpty();
        for (var type : RecordCodec.leafTypes()) {
            assertThat(compile(SAMPLE.formatted(type.getCanonicalName()))).succeededWithoutWarnings();
        }
    }

    /**
     * Checks that the validator and {@link RecordCodec#requireSupported} both refuse a message with a component of
     * an unsupported type, each with one error on the line of the component.
     *
     * @param type the type of the component
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "char", "Character", "Object", "CharSequence", "Number", "int[]", "String[]", "java.time.Instant",
        "net.minecraft.network.chat.Component", "Text.Compiled", "net.minecraft.world.item.Item",
        "List", "List<?>", "List<? extends String>", "java.util.Collection<String>", "java.util.ArrayList<String>",
        "Optional<Object>", "List<Holder>", "Holder", "Box", "Box<String>", "Map<String, Object>",
        "Set<BlockPos>", "Set<Point>", "Set<Text>", "Set<ItemStack>", "Set<Loop>", "Set<List<String>>",
        "Map<BlockPos, String>", "Map<Point, String>", "Map<Optional<String>, String>",
        "java.util.OptionalInt", "java.util.function.Supplier<String>",
    })
    void refusesEveryUnsupportedType(String type) {
        var source = SAMPLE.formatted(type);
        var compilation = compile(source);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("component content of message test.Sample has the unsupported")
            .inFile(compilation.sourceFiles().getFirst())
            .onLineContaining(" content");
        assertThat(codecAccepts(source)).as("RecordCodec accepts %s", type).isFalse();
    }

    /**
     * Checks that each component of an unsupported type gets an error on its line that names the component, the
     * message, the type and the supported types.
     */
    @Test
    void refusesAnUnsupportedComponent() {
        var compilation = compile("""
            public record Sample(
                String name,
                Object payload,
                List<Thread> threads
            ) implements AddonMessage {}
            """);

        assertThat(compilation).hadErrorCount(2);
        assertThat(compilation)
            .hadErrorContaining("component payload of message test.Sample has the unsupported type java.lang.Object; "
                + "supported: boolean, the number types and their boxes, String, enums, UUID, Text, ItemStack, "
                + "ResourceLocation, BlockPos, records, and Optional, List, Set and Map of these")
            .inFile(compilation.sourceFiles().getFirst())
            .onLineContaining("Object payload");
        assertThat(compilation)
            .hadErrorContaining("component threads of message test.Sample has the unsupported type java.lang.Thread "
                + "in java.util.List<java.lang.Thread>; supported:")
            .inFile(compilation.sourceFiles().getFirst())
            .onLineContaining("List<Thread> threads");
    }

    /**
     * Checks that a component that holds a record with an unsupported component gets an error that names the
     * component of the inner record.
     */
    @Test
    void refusesARecordWithAnUnsupportedComponent() {
        var compilation = compile("""
            public record Sample(List<Inner> inners) implements AddonMessage {

                public record Inner(Object value) {}
            }
            """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("component inners of message test.Sample has the unsupported type "
            + "java.lang.Object in component value of record test.Sample.Inner; supported:");
    }

    /**
     * Checks that a set element or map key of a type that can have many values with the same hash gets an error that
     * names the key types.
     */
    @Test
    void refusesASetElementThatIsNotAKeyType() {
        var compilation = compile("""
            public record Sample(Set<BlockPos> positions) implements AddonMessage {}
            """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("component positions of message test.Sample has the unsupported "
            + "set element or map key type net.minecraft.core.BlockPos in java.util.Set<net.minecraft.core.BlockPos>; "
            + "set elements and map keys can only be boolean, a number type or its box, String, UUID, an enum or "
            + "ResourceLocation");
    }

    /**
     * Checks that a class or an enum that implements {@code AddonMessage} gets an error.
     *
     * @param kind the kind of the type
     */
    @ParameterizedTest
    @ValueSource(strings = {"final class", "abstract class", "enum"})
    void refusesAClassThatIsNotARecord(String kind) {
        var compilation = compile("""
            public %s Sample implements AddonMessage {}
            """.formatted(kind));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("message test.Sample must be a record");
    }

    /**
     * Checks that an interface that extends {@code AddonMessage} is not a message, and that a record that implements
     * it is.
     */
    @Test
    void acceptsInterfacesThatExtendMessages() {
        var compilation = compile("""
            public interface Sample extends AddonMessage {

                record Valid(int value) implements Sample {}

                record Invalid(Object value) implements Sample {}
            }
            """);

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("component value of message test.Sample.Invalid has the unsupported");
    }

    /**
     * Checks that a request with a supported reply type compiles, also when it gives the reply type through another
     * interface.
     *
     * @param implemented the interfaces that the request implements
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "AddonRequest<Integer>", "AddonRequest<List<String>>", "AddonRequest<Reply>", "Query", "Typed<Map<String, Long>>",
    })
    void acceptsASupportedReplyType(String implemented) {
        var compilation = compile("""
            public record Sample(int value) implements %s {}

            record Reply(Optional<Text> text) {}

            interface Query extends AddonRequest<Long> {}

            interface Typed<R> extends AddonRequest<R> {}
            """.formatted(implemented));

        assertThat(compilation).succeededWithoutWarnings();
    }

    /**
     * Checks that a request with an unsupported reply type, or without one, gets an error.
     *
     * @param implemented the interfaces that the request implements
     * @param error the start of the error
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "AddonRequest<Object>|the reply of request test.Sample has the unsupported type java.lang.Object; supported:",
        "AddonRequest<Set<Reply>>|the reply of request test.Sample has the unsupported set element or map key type",
        "Typed<Thread>|the reply of request test.Sample has the unsupported type java.lang.Thread; supported:",
        "AddonRequest|request test.Sample must give the type of its reply, such as AddonRequest<Integer>",
        "Typed|request test.Sample must give the type of its reply, such as AddonRequest<Integer>",
    })
    void refusesAnUnsupportedReplyType(String implemented, String error) {
        var compilation = compile("""
            @SuppressWarnings("rawtypes")
            public record Sample(int value) implements %s {}

            record Reply(Optional<Text> text) {}

            interface Typed<R> extends AddonRequest<R> {}
            """.formatted(implemented));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining(error);
    }

    /**
     * Checks that two messages of one compilation with the same ID get one error, also when one ID comes from
     * {@code MessageId} and the two are in different files.
     */
    @Test
    void refusesTwoMessagesWithOneId() {
        var compilation = javac()
            .withProcessors(new AddonMessageValidator())
            .compile(
                JavaFileObjects.forSourceString("test.Sample", IMPORTS + """
                    public record Sample() implements AddonMessage {

                        public record PointsChanged(int points) implements AddonMessage {}

                        @MessageId("other_name")
                        public record Renamed() implements AddonMessage {}
                    }
                    """),
                JavaFileObjects.forSourceString("test.Other", IMPORTS + """
                    @MessageId("points_changed")
                    public record Other(long points) implements AddonMessage {}
                    """)
            );

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("has the ID points_changed of message test.");
        assertThat(compilation).hadErrorContaining("give one of them a name of its own with @MessageId");
    }

    /**
     * Checks that a message whose name is not a valid resource location path gets an error.
     *
     * @param annotation the {@code MessageId} annotation of the message
     */
    @ParameterizedTest
    @ValueSource(strings = {"@MessageId(\"Points\")", "@MessageId(\"points changed\")"})
    void refusesANameThatIsNotAValidPath(String annotation) {
        var compilation = compile("""
            %s
            public record Sample() implements AddonMessage {}
            """.formatted(annotation));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("of message test.Sample is not a valid resource location path; "
            + "give the message a name with @MessageId");
    }

    /**
     * Checks that a message or a request in the {@code client} source set causes one error, which names it and says that
     * messages must be in {@code main}, and that its components are not checked.
     *
     * @param implemented the message interface that the record implements
     */
    @ParameterizedTest
    @ValueSource(strings = {"AddonMessage", "AddonRequest<Integer>"})
    void refusesMessagesInTheClientSourceSet(String implemented) {
        var compilation = javac()
            .withProcessors(new AddonMessageValidator())
            .withOptions("-A" + AddonSourceSets.OPTION + "=" + AddonSourceSets.CLIENT)
            .compile(JavaFileObjects.forSourceString("test.Sample", IMPORTS + """
                public record Sample(Object invalid) implements %s {}
                """.formatted(implemented)));

        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("message test.Sample is in the client source set. Messages must be in main.")
            .inFile(compilation.sourceFiles().getFirst()).onLineContaining("record Sample");
    }

    /**
     * Checks that a class in the {@code client} source set that uses a message without being one compiles without
     * warnings.
     */
    @Test
    void acceptsUsesOfMessagesInTheClientSourceSet() {
        var compilation = javac()
            .withProcessors(new AddonMessageValidator())
            .withOptions("-A" + AddonSourceSets.OPTION + "=" + AddonSourceSets.CLIENT)
            .compile(JavaFileObjects.forSourceString("test.Sample", IMPORTS + """
                public final class Sample {
                    static boolean isMessage(Object value) {
                        return value instanceof AddonMessage;
                    }
                }
                """));

        assertThat(compilation).succeededWithoutWarnings();
    }

    /**
     * Checks that records and classes that are not messages are not checked.
     */
    @Test
    void ignoresRecordsThatAreNotMessages() {
        var compilation = compile("""
            public record Sample(Object value, Set<Thread> threads) {

                public record Nested(char value) {}

                public static final class Plain {
                    Object value;
                }
            }
            """);

        assertThat(compilation).succeededWithoutWarnings();
    }

    /**
     * Checks that the validator still runs when another Atlantis processor claims every annotation of the source.
     * Javac stops calling processors once all annotations are claimed, so the validator must come first in the
     * service file.
     */
    @Test
    void runsWhenAnotherProcessorClaimsTheAnnotations() {
        var processors = new ArrayList<Processor>();
        for (var processor : ServiceLoader.load(Processor.class, AddonMessageValidatorTest.class.getClassLoader())) {
            if (processor.getClass().getName().startsWith("de.waterdu.atlantis.")) {
                processors.add(processor);
            }
        }

        var compilation = javac()
            .withProcessors(processors)
            .compile(JavaFileObjects.forSourceString("test.Sample", IMPORTS + """
                @de.waterdu.atlantis.trident.Addon
                public class Sample {

                    public record Invalid(Object value) implements AddonMessage {}
                }
                """));

        assertThat(processors).extracting(processor -> processor.getClass().getName()).contains(AddonValidator.class.getName());
        assertThat(compilation).hadErrorContaining("component value of message test.Sample.Invalid has the unsupported");
        assertThat(compilation).hadWarningContaining("addon class has no @Addon.Setup method");
    }

    /**
     * Checks that each processor of the service file runs without Minecraft classes, on a source with an annotation of
     * each of them. The compiler throws if a processor cannot load a class.
     *
     * @param name the class name of the processor
     * @throws ReflectiveOperationException if the processor cannot be created
     */
    @ParameterizedTest
    @MethodSource("processors")
    void eachProcessorRunsWithoutMinecraftClasses(String name) throws ReflectiveOperationException {
        var loader = new WithoutMinecraft(AddonMessageValidatorTest.class.getClassLoader());
        var processor = (Processor) loader.loadClass(name).getConstructor().newInstance();

        var compilation = javac()
            .withProcessors(processor)
            .compile(JavaFileObjects.forSourceString("test.Sample", IMPORTS + """
                @de.waterdu.atlantis.trident.Addon
                @de.waterdu.atlantis.util.bootstrap.Bootstrapped
                @de.waterdu.atlantis.file.auto.BasicConfiguration(mod = "sample")
                @de.waterdu.atlantis.file.database.DatabaseSerializable
                @de.waterdu.atlantis.ui.api.page.PageKey("sample:page")
                public class Sample {

                    @de.waterdu.atlantis.trident.Addon.Setup
                    @de.waterdu.atlantis.util.bootstrap.Entrypoint
                    public static void setup() {}

                    public record Message(int number) implements AddonMessage {}
                }
                """));

        assertThat(processor.getClass().getClassLoader()).isSameAs(loader);
        assertThat(compilation.sourceFiles()).hasSize(1);
    }

    /**
     * @return the class names of the processors in the service file of Atlantis
     * @throws IOException if the service file cannot be read
     */
    static List<String> processors() throws IOException {
        var names = new ArrayList<String>();
        for (var url : Collections.list(AddonMessageValidatorTest.class.getClassLoader().getResources("META-INF/services/" + Processor.class.getName()))) {
            try (var input = url.openStream()) {
                new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> line.startsWith("de.waterdu.atlantis.")).forEach(names::add);
            }
        }

        assertThat(names).contains(AddonMessageValidator.class.getName(), AddonValidator.class.getName());
        return names;
    }

    /**
     * Checks that the validator runs without Minecraft classes, as it does on the processor path of an addon build,
     * which has Atlantis' common jar but not Minecraft.
     *
     * @throws ReflectiveOperationException if the validator cannot be created
     */
    @Test
    void runsWithoutMinecraftClasses() throws ReflectiveOperationException {
        var loader = new WithoutMinecraft(AddonMessageValidatorTest.class.getClassLoader());
        var processor = (Processor) loader.loadClass(AddonMessageValidator.class.getName()).getConstructor().newInstance();

        var compilation = javac()
            .withProcessors(processor)
            .compile(JavaFileObjects.forSourceString("test.Sample", IMPORTS + """
                @MessageId("sample")
                public record Sample(ItemStack stack, Set<ResourceLocation> ids, Object invalid) implements AddonRequest<Text> {}
                """));

        assertThat(processor.getClass().getClassLoader()).isSameAs(loader);
        assertThat(compilation).hadErrorCount(1);
        assertThat(compilation).hadErrorContaining("component invalid of message test.Sample has the unsupported");
    }

    /**
     * Compiles the source without processors, loads the message class, and checks it with
     * {@link RecordCodec#requireSupported}.
     *
     * @param body the source of {@code test.Sample}, after the package and import lines
     * @return whether the codec accepts the message class
     */
    private static boolean codecAccepts(String body) {
        var compilation = javac()
            .withOptions("-proc:none")
            .compile(JavaFileObjects.forSourceString("test.Sample", IMPORTS + body));
        assertThat(compilation).succeeded();

        var classes = new HashMap<String, byte[]>();
        for (var file : compilation.generatedFiles()) {
            if (file.getKind() == JavaFileObject.Kind.CLASS) {
                classes.put(binaryName(file), bytes(file));
            }
        }

        try {
            RecordCodec.requireSupported(new CompiledClasses(classes).loadClass("test.Sample"));
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * @param file a class file of a compilation
     * @return the binary name of the class, such as {@code test.Sample$Point}
     */
    private static String binaryName(JavaFileObject file) {
        var name = file.getName();
        var start = name.indexOf("CLASS_OUTPUT/") + "CLASS_OUTPUT/".length();
        return name.substring(start, name.length() - ".class".length()).replace('/', '.');
    }

    /**
     * @param file a class file of a compilation
     * @return the bytes of the file
     */
    private static byte[] bytes(JavaFileObject file) {
        try (var input = file.openInputStream()) {
            return input.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Defines the classes of a compilation. Other classes come from the class loader of the test.
     */
    private static final class CompiledClasses extends ClassLoader {

        private final Map<String, byte[]> classes;

        /**
         * Creates the class loader.
         *
         * @param classes the bytes of each class, by binary name
         */
        CompiledClasses(Map<String, byte[]> classes) {
            super(AddonMessageValidatorTest.class.getClassLoader());
            this.classes = classes;
        }

        /**
         * Defines a class of the compilation.
         *
         * @param name the binary name of the class
         * @return the class
         * @throws ClassNotFoundException if the compilation has no such class
         */
        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            var bytes = this.classes.get(name);
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            return this.defineClass(name, bytes, 0, bytes.length);
        }
    }

    /**
     * Loads Atlantis' classes again from the class path of the test, and refuses every class of Minecraft and Mojang,
     * like the processor path of an addon build.
     */
    private static final class WithoutMinecraft extends ClassLoader {

        /**
         * Creates the class loader.
         *
         * @param parent the class loader to read the class files from and to load other classes with
         */
        WithoutMinecraft(ClassLoader parent) {
            super(parent);
        }

        /**
         * Loads a class. A class of Atlantis is defined from its class file, a class of Minecraft or Mojang is
         * refused, and other classes come from the parent.
         *
         * @param name the binary name of the class
         * @param resolve whether to resolve the class
         * @return the class
         * @throws ClassNotFoundException if the class is of Minecraft or Mojang, or is not found
         */
        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("net.minecraft.") || name.startsWith("com.mojang.")) {
                throw new ClassNotFoundException(name + " is not on the processor path");
            }

            if (!name.startsWith("de.waterdu.atlantis.")) {
                return super.loadClass(name, resolve);
            }

            synchronized (this.getClassLoadingLock(name)) {
                var loaded = this.findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }

                var input = this.getParent().getResourceAsStream(name.replace('.', '/') + ".class");
                if (input == null) {
                    throw new ClassNotFoundException(name);
                }

                try (input) {
                    var bytes = input.readAllBytes();
                    return this.defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        }
    }
}
