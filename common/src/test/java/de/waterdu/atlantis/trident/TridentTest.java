package de.waterdu.atlantis.trident;

import com.google.testing.compile.JavaFileObjects;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.trident.addon.AddonMetadata;
import de.waterdu.atlantis.trident.addon.AddonSource;
import de.waterdu.atlantis.trident.addon.ClientPart;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import io.github.classgraph.ClassGraph;
import org.apache.logging.log4j.Level;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.tools.JavaFileObject;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests that {@link Trident} discovers, validates, orders and loads addon jars.
 */
@ExtendWith(AtlantisTestEnvironment.class)
public class TridentTest {

    public static final List<String> CALLS = Collections.synchronizedList(new ArrayList<>());

    private static final String CLIENT_API_USE = """
            package %s;

            public class Hud {
                static java.util.List<de.waterdu.atlantis.client.ClientDelegate> delegates;
            }
            """;

    private static final List<String> CLIENT_CLASSES = List.of("a.client.Screen", "a.client.Screen$Part", "a.client.Screen$Ping");
    private static final List<String> CLIENT_ENTRIES = CLIENT_CLASSES.stream().map(AddonSource::entryName).toList();

    private static final String MAIN = """
            package %1$s;

            @de.waterdu.atlantis.trident.Addon
            public class Main {
                @de.waterdu.atlantis.trident.Addon.Setup
                static void setup() {
                    de.waterdu.atlantis.trident.TridentTest.CALLS.add("%1$s");
                }
            }
            """;

    /**
     * Clears {@link #CALLS} before each test.
     */
    @BeforeEach
    void clearCalls() {
        CALLS.clear();
    }

    /**
     * Checks that the setup method of an addon runs before the other entrypoints of the addon.
     *
     * @param loader the test loader
     */
    @Test
    void runsSetupsBeforeOtherEntrypoints(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, compile(Map.of(
                "a.Main", MAIN.formatted("a"),
                "a.Setup", """
                        package a;

                        @de.waterdu.atlantis.util.bootstrap.Bootstrapped
                        public class Setup {
                            @de.waterdu.atlantis.util.bootstrap.Entrypoint
                            static void setup() {
                                de.waterdu.atlantis.trident.TridentTest.CALLS.add("a.setup");
                            }
                        }
                        """
        )));

        bootstrap(loader);

        assertThat(CALLS).containsExactly("a", "a.setup");
        assertThat(Trident.isLoaded("a")).isTrue();
    }

    /**
     * Checks that a dependency loads before its dependent, whatever their order, and that the dependent can use
     * classes of the dependency.
     *
     * @param loader the test loader
     */
    @Test
    void loadsDependenciesFirstAndSharesClasses(TestModLoader loader) throws IOException {
        var classes = compile(Map.of(
                "a.Main", MAIN.formatted("a"),
                "a.Api", """
                        package a;

                        public class Api {
                            public static String greet() {
                                return "hello from a";
                            }
                        }
                        """,
                "b.Main", """
                        package b;

                        @de.waterdu.atlantis.trident.Addon
                        public class Main {
                            @de.waterdu.atlantis.trident.Addon.Setup
                            static void setup() {
                                de.waterdu.atlantis.trident.TridentTest.CALLS.add(a.Api.greet());
                            }
                        }
                        """
        ));
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.2.0", "order": 10}
                """, only(classes, "a/"));
        jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0", "order": -10, "depends": {"a": "^1.0.0"}}
                """, only(classes, "b/"));

        bootstrap(loader);

        assertThat(CALLS).containsExactly("a", "hello from a");
        assertThat(Trident.addons()).extracting(AddonContainer::id).containsExactly("a", "b");
    }

    /**
     * Checks that addons without dependencies load in order of their {@code order} value.
     *
     * @param loader the test loader
     */
    @Test
    void ordersIndependentAddonsByOrderThenId(TestModLoader loader) throws IOException {
        var classes = compile(Map.of("a.Main", MAIN.formatted("a"), "b.Main", MAIN.formatted("b"), "c.Main", MAIN.formatted("c")));
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "order": 5}
                """, only(classes, "a/"));
        jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0"}
                """, only(classes, "b/"));
        jar(loader, "c.jar", """
                {"id": "c", "version": "1.0.0", "order": -5}
                """, only(classes, "c/"));

        bootstrap(loader);

        assertThat(CALLS).containsExactly("c", "b", "a");
    }

    /**
     * Checks that an addon whose {@code atlantis} range does not match the Atlantis version does not load.
     *
     * @param loader the test loader
     */
    @Test
    void skipsAddonsForOtherAtlantisVersions(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "atlantis": "<1.0.0"}
                """, compile(Map.of("a.Main", MAIN.formatted("a"))));

        bootstrap(loader);

        assertThat(CALLS).isEmpty();
        assertThat(Trident.isLoaded("a")).isFalse();
    }

    /**
     * Checks that a failed early discovery is final: the bootstrap at mod construction does not discover again, so no
     * addon loads and no setup method runs.
     *
     * @param loader the test loader
     */
    @Test
    void aFailedEarlyDiscoveryTurnsAddonsOff(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, compile(Map.of("a.Main", MAIN.formatted("a"))));

        Bootstrapper.discoveryFailed(loader, new IllegalStateException("early discovery failed"));
        bootstrap(loader);

        assertThat(CALLS).isEmpty();
        assertThat(Trident.isLoaded("a")).isFalse();
        assertThat(Trident.addons()).isEmpty();
        assertThat(Trident.host()).isSameAs(loader);
    }

    /**
     * Checks that addons with a missing or out-of-range dependency do not load, and neither do the addons that depend
     * on them.
     *
     * @param loader the test loader
     */
    @Test
    void skipsUnmetDependenciesAndTheirDependents(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, Map.of());
        jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0", "depends": {"a": ">=2.0.0"}}
                """, Map.of());
        jar(loader, "c.jar", """
                {"id": "c", "version": "1.0.0", "depends": {"b": "*"}}
                """, Map.of());
        jar(loader, "d.jar", """
                {"id": "d", "version": "1.0.0", "depends": {"missing": "*"}}
                """, Map.of());

        bootstrap(loader);

        assertThat(Trident.addons()).extracting(AddonContainer::id).containsExactly("a");
    }

    /**
     * Checks that addons that depend on each other do not load, and that other addons still load.
     *
     * @param loader the test loader
     */
    @Test
    void skipsDependencyCycles(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "depends": {"b": "*"}}
                """, Map.of());
        jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0", "depends": {"a": "*"}}
                """, Map.of());
        jar(loader, "c.jar", """
                {"id": "c", "version": "1.0.0"}
                """, Map.of());

        bootstrap(loader);

        assertThat(Trident.addons()).extracting(AddonContainer::id).containsExactly("c");
    }

    /**
     * Checks that a dependency on a loaded loader mod is met by {@code *}. A version range is not met, because the
     * test loader reports no version for the mod.
     *
     * @param loader the test loader
     */
    @Test
    void resolvesModloaderModDependencies(TestModLoader loader) throws IOException {
        loader.loadMod("cobblemon");
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "depends": {"cobblemon": "*"}}
                """, Map.of());
        jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0", "depends": {"cobblemon": ">=1.0.0"}}
                """, Map.of());

        bootstrap(loader);

        assertThat(Trident.addons()).extracting(AddonContainer::id).containsExactly("a");
    }

    /**
     * Checks that addons with the same ID, or with the ID of a loaded mod, do not load.
     *
     * @param loader the test loader
     */
    @Test
    void skipsDuplicateAndClashingIds(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "dup", "version": "1.0.0"}
                """, Map.of());
        jar(loader, "b.jar", """
                {"id": "dup", "version": "2.0.0"}
                """, Map.of());
        jar(loader, "c.jar", """
                {"id": "atlantis", "version": "1.0.0"}
                """, Map.of());

        bootstrap(loader);

        assertThat(Trident.addons()).isEmpty();
    }

    /**
     * Checks that an addon jar in the mods folder loads, next to a mod jar, and that it loads from that jar.
     *
     * @param loader the test loader
     */
    @Test
    void loadsAddonsFromTheModsFolder(TestModLoader loader) throws IOException {
        var jar = jar(loader.modsDirectory(), "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, compile(Map.of("a.Main", MAIN.formatted("a"))));
        file(loader.modsDirectory(), "some-mod.jar", Map.of("fabric.mod.json", "{}"), null);

        bootstrap(loader);

        assertThat(Trident.isLoaded("a")).isTrue();
        assertThat(Trident.container("a")).isNotNull().satisfies(addon -> assertThat(addon.paths()).containsExactly(jar));
        assertThat(CALLS).containsExactly("a");
        assertThat(Trident.folders()).containsExactly(
                loader.configDir().resolve(Trident.DIRECTORY).toAbsolutePath().normalize(),
                loader.modsDirectory().toAbsolutePath().normalize()
        );
    }

    /**
     * Checks that jars in the mods folder that a loader loads as mods are never addons, even with an
     * {@code addon.json}, and that a jar that cannot be read is skipped without an error.
     *
     * @param loader the test loader
     */
    @Test
    void skipsModsAndBrokenJarsInTheModsFolder(TestModLoader loader) throws IOException {
        var metadata = """
                {"id": "%s", "version": "1.0.0"}
                """;
        var fabric = file(loader.modsDirectory(), "fabric.jar", Map.of("addon.json", metadata.formatted("fabric"), "fabric.mod.json", "{}"), null);
        var neoForge = file(loader.modsDirectory(), "neoforge.jar", Map.of("addon.json", metadata.formatted("neoforge"), "META-INF/neoforge.mods.toml", ""), null);
        var forge = file(loader.modsDirectory(), "forge.jar", Map.of("addon.json", metadata.formatted("forge"), "META-INF/mods.toml", ""), null);
        var library = file(loader.modsDirectory(), "library.jar", Map.of("addon.json", metadata.formatted("library")), "LIBRARY");
        var plain = file(loader.modsDirectory(), "plain.jar", Map.of("a.txt", "a"), null);
        var broken = loader.modsDirectory().resolve("broken.jar");
        Files.writeString(broken, "not a zip");
        var addon = file(loader.modsDirectory(), "addon.jar", Map.of("addon.json", metadata.formatted("addon")), null);

        bootstrap(loader);

        assertThat(List.of(fabric, neoForge, forge, library, plain, broken)).noneMatch(Trident::isModsFolderAddon);
        assertThat(Trident.isModsFolderAddon(addon)).isTrue();
        assertThat(Trident.addons()).extracting(AddonContainer::id).containsExactly("addon");
    }

    /**
     * Checks that the Trident folder wins over the mods folder for the same ID, also for {@link Trident#findJar} and
     * {@link Trident#jars()}.
     *
     * @param loader the test loader
     */
    @Test
    void theTridentFolderWinsOverTheModsFolder(TestModLoader loader) throws IOException {
        var trident = jar(loader, "a-1.jar", """
                {"id": "a", "version": "1.0.0"}
                """, Map.of());
        var mods = jar(loader.modsDirectory(), "a-2.jar", """
                {"id": "a", "version": "2.0.0"}
                """, Map.of());

        bootstrap(loader);

        assertThat(Trident.container("a")).isNotNull().satisfies(addon -> {
            assertThat(addon.metadata().version()).isEqualTo("1.0.0");
            assertThat(addon.paths()).containsExactly(trident);
        });
        assertThat(Trident.findJar("a")).isEqualTo(trident);
        assertThat(Trident.jars()).contains(trident).doesNotContain(mods);
    }

    /**
     * Checks that two jars with the same ID in the mods folder are both skipped, as in the Trident folder.
     *
     * @param loader the test loader
     */
    @Test
    void skipsDuplicateIdsInTheModsFolder(TestModLoader loader) throws IOException {
        jar(loader.modsDirectory(), "a.jar", """
                {"id": "dup", "version": "1.0.0"}
                """, Map.of());
        jar(loader.modsDirectory(), "b.jar", """
                {"id": "dup", "version": "2.0.0"}
                """, Map.of());

        bootstrap(loader);

        assertThat(Trident.addons()).isEmpty();
        assertThat(Trident.findJar("dup")).isNull();
    }

    /**
     * Checks that the system property {@value Trident#MODS_PROPERTY} set to {@code false} turns the mods folder off.
     *
     * @param loader the test loader
     */
    @Test
    void theModsFolderCanBeTurnedOff(TestModLoader loader) throws IOException {
        jar(loader.modsDirectory(), "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, Map.of());
        System.setProperty(Trident.MODS_PROPERTY, "false");

        try {
            bootstrap(loader);

            assertThat(Trident.addons()).isEmpty();
            assertThat(Trident.folders()).containsExactly(loader.configDir().resolve(Trident.DIRECTORY).toAbsolutePath().normalize());
        } finally {
            System.clearProperty(Trident.MODS_PROPERTY);
        }
    }

    /**
     * Checks that only names that end with {@code .addon} or {@code .jar} are names of addon files.
     */
    @Test
    void addonFileNamesEndWithAddonOrJar() {
        assertThat(List.of("a.addon", "a.jar", "a-1.0.0+1.21.1.addon")).allMatch(Trident::isAddonFileName);
        assertThat(List.of("a.zip", "a.addon.disabled", "a.jar.txt", "addon", "a.ADDON", "a.JAR")).noneMatch(Trident::isAddonFileName);
    }

    /**
     * Checks that {@code *.addon} files load from both folders. In the mods folder, a {@code *.addon} file needs no
     * check against loader metadata, because the loaders ignore it, but it still needs an {@code addon.json}.
     *
     * @param loader the test loader
     */
    @Test
    void loadsAddonFilesFromBothFolders(TestModLoader loader) throws IOException {
        var trident = jar(loader, "a-1.0.0.addon", """
                {"id": "a", "version": "1.0.0"}
                """, compile(Map.of("a.Main", MAIN.formatted("a"))));
        var mods = file(loader.modsDirectory(), "b-1.0.0.addon", Map.of("addon.json", "{\"id\": \"b\", \"version\": \"1.0.0\"}", "fabric.mod.json", "{}"), "MOD");
        var noMetadata = file(loader.modsDirectory(), "c.addon", Map.of("a.txt", "a"), null);
        file(loader.modsDirectory(), "d.zip", Map.of("addon.json", "{\"id\": \"d\", \"version\": \"1.0.0\"}"), null);

        bootstrap(loader);

        assertThat(Trident.addons()).extracting(AddonContainer::id).containsExactlyInAnyOrder("a", "b");
        assertThat(Trident.container("a")).isNotNull().satisfies(addon -> assertThat(addon.paths()).containsExactly(trident));
        assertThat(Trident.container("b")).isNotNull().satisfies(addon -> assertThat(addon.paths()).containsExactly(mods));
        assertThat(CALLS).containsExactly("a");
        assertThat(Trident.isModsFolderAddon(mods)).isTrue();
        assertThat(Trident.isModsFolderAddon(noMetadata)).isFalse();
        assertThat(Trident.isAddonFile(noMetadata, true)).isTrue();
        assertThat(Trident.jars()).containsExactly(trident, mods, noMetadata);
    }

    /**
     * Checks the ranks of addon files with the same ID: the Trident folder wins over the mods folder, and in one folder
     * a {@code *.addon} file wins over a {@code *.jar} file. Discovery, {@link Trident#findJar} and
     * {@link Trident#jars()} follow the same ranks.
     *
     * @param loader the test loader
     */
    @Test
    void anAddonFileWinsOverAJarInOneFolder(TestModLoader loader) throws IOException {
        var metadata = """
                {"id": "%s", "version": "%s"}
                """;
        var tridentJar = jar(loader, "a.jar", metadata.formatted("a", "1.0.0"), Map.of());
        var tridentAddon = jar(loader, "a.addon", metadata.formatted("a", "2.0.0"), Map.of());
        var modsJar = jar(loader.modsDirectory(), "b.jar", metadata.formatted("b", "1.0.0"), Map.of());
        var modsAddon = jar(loader.modsDirectory(), "b.addon", metadata.formatted("b", "2.0.0"), Map.of());
        var tridentFolderJar = jar(loader, "c.jar", metadata.formatted("c", "1.0.0"), Map.of());
        jar(loader.modsDirectory(), "c.addon", metadata.formatted("c", "2.0.0"), Map.of());

        bootstrap(loader);

        assertThat(Trident.container("a")).isNotNull().satisfies(addon -> assertThat(addon.paths()).containsExactly(tridentAddon));
        assertThat(Trident.container("b")).isNotNull().satisfies(addon -> assertThat(addon.paths()).containsExactly(modsAddon));
        assertThat(Trident.container("c")).isNotNull().satisfies(addon -> assertThat(addon.paths()).containsExactly(tridentFolderJar));
        assertThat(Trident.findJar("a")).isEqualTo(tridentAddon);
        assertThat(Trident.findJar("b")).isEqualTo(modsAddon);
        assertThat(Trident.findJar("c")).isEqualTo(tridentFolderJar);
        assertThat(Trident.jars()).containsExactly(tridentAddon, tridentFolderJar, modsAddon);

        var folders = Trident.folders();
        assertThat(List.of(tridentAddon, tridentJar, modsAddon, modsJar)).extracting(file -> Trident.rank(folders, file)).containsExactly(0, 1, 2, 3);
    }

    /**
     * Checks that two {@code *.addon} files with the same ID in one folder are both skipped, and that a {@code *.jar}
     * file with that ID in the same folder does not load in their place.
     *
     * @param loader the test loader
     */
    @Test
    void skipsDuplicateIdsInAddonFiles(TestModLoader loader) throws IOException {
        var metadata = """
                {"id": "dup", "version": "1.0.0"}
                """;
        jar(loader.modsDirectory(), "a.addon", metadata, Map.of());
        jar(loader.modsDirectory(), "b.addon", metadata, Map.of());
        jar(loader.modsDirectory(), "c.jar", metadata, Map.of());

        bootstrap(loader);

        assertThat(Trident.addons()).isEmpty();
        assertThat(Trident.findJar("dup")).isNull();
    }

    /**
     * Checks that a {@code *.addon} file works where Java and ClassGraph take a jar: as a class path entry of a
     * {@link URLClassLoader}, as the root of a {@code jar:} URL, as a zip file system, and as a ClassGraph class path
     * entry. Trident itself gives only {@code *.jar} copies to class loaders, but addon code and other mods can see the
     * path of an addon file.
     *
     * @param directory a temporary directory
     */
    @Test
    void anAddonFileOpensAsAJar(@TempDir Path directory) throws Exception {
        var addon = jar(directory, "hello world.addon", """
                {"id": "hello", "version": "1.0.0"}
                """, compile(Map.of("x.Hello", "package x; public class Hello { public static String hello() { return \"hello\"; } }")));

        try (var classLoader = new URLClassLoader(new URL[]{addon.toUri().toURL()}, null)) {
            assertThat(classLoader.loadClass("x.Hello").getMethod("hello").invoke(null)).isEqualTo("hello");
            var resource = classLoader.getResource(AddonMetadata.FILE_NAME);
            assertThat(resource).isNotNull();
            assertThat(resource.toString()).startsWith("jar:file:").endsWith(".addon!/" + AddonMetadata.FILE_NAME);
        }

        try (var input = URI.create("jar:" + addon.toUri() + "!/" + AddonMetadata.FILE_NAME).toURL().openStream()) {
            assertThat(new String(input.readAllBytes(), StandardCharsets.UTF_8)).contains("\"hello\"");
        }

        try (var zip = FileSystems.newFileSystem(addon)) {
            assertThat(zip.getPath("x/Hello.class")).isRegularFile();
        }

        try (var scan = new ClassGraph().overrideClasspath(List.of(addon)).enableClassInfo().scan()) {
            assertThat(scan.getResourcesWithPath(AddonMetadata.FILE_NAME)).hasSize(1);
            assertThat(scan.getClassInfo("x.Hello")).isNotNull();
        }

        assertThat(Trident.idOfJar(addon)).isEqualTo("hello");
    }

    /**
     * Checks that a jar in the Trident folder that cannot be read is skipped, and that the other addons still load.
     *
     * @param loader the test loader
     */
    @Test
    void skipsBrokenJarsInTheTridentFolder(TestModLoader loader) throws IOException {
        Files.writeString(jar(loader, "a.jar", null, Map.of()), "not a zip");
        jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0"}
                """, Map.of());

        bootstrap(loader);

        assertThat(Trident.addons()).extracting(AddonContainer::id).containsExactly("b");
    }

    /**
     * Checks that jars without metadata, with an invalid ID or without a version do not load.
     *
     * @param loader the test loader
     */
    @Test
    void skipsInvalidJars(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", null, Map.of());
        jar(loader, "b.jar", """
                {"id": "Not Valid", "version": "1.0.0"}
                """, Map.of());
        jar(loader, "c.jar", """
                {"id": "c"}
                """, Map.of());

        bootstrap(loader);

        assertThat(Trident.addons()).isEmpty();
    }

    /**
     * Checks that {@link Trident#mods()} reports a loaded addon with the values from its metadata.
     *
     * @param loader the test loader
     */
    @Test
    void exposesAddonsAsMods(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "name": "Alpha", "authors": ["Waterdude"], "issues": "https://example.org"}
                """, Map.of());

        bootstrap(loader);

        assertThat(Trident.mods()).singleElement().satisfies(mod -> {
            assertThat(mod.id()).isEqualTo("a");
            assertThat(mod.displayName()).isEqualTo("Alpha");
            assertThat(mod.version()).isEqualTo("1.0.0");
            assertThat(mod.authors()).containsExactly("Waterdude");
            assertThat(mod.issueTracker()).isEqualTo("https://example.org");
        });
    }

    /**
     * Checks that {@link Trident#DEV_PROPERTY} loads an addon from separate classes and resources directories.
     *
     * @param loader the test loader
     */
    @Test
    void loadsDevAddonFromSplitDirectories(TestModLoader loader) throws IOException {
        var root = loader.configDir().resolve("dev-addon");
        var classes = Files.createDirectories(root.resolve("classes"));
        var resources = Files.createDirectories(root.resolve("resources"));
        for (var entry : compile(Map.of("dev.Main", MAIN.formatted("dev"))).entrySet()) {
            var file = classes.resolve(entry.getKey());
            Files.createDirectories(file.getParent());
            Files.write(file, entry.getValue());
        }

        Files.writeString(resources.resolve(AddonMetadata.FILE_NAME), """
                {"id": "dev", "version": "1.0.0"}
                """);

        System.setProperty(Trident.DEV_PROPERTY, classes + File.pathSeparator + resources);
        try {
            bootstrap(loader);
        } finally {
            System.clearProperty(Trident.DEV_PROPERTY);
        }

        assertThat(CALLS).containsExactly("dev");
        assertThat(Trident.addons()).singleElement().satisfies(addon -> assertThat(addon.paths()).containsExactly(classes, resources));
    }

    /**
     * Checks that Trident loads a jar from a shadow copy in the live directory, registers the classes of the addon
     * with {@link AddonOwnership}, and does not need the original jar after discovery.
     *
     * @param loader the test loader
     */
    @Test
    void loadsFromShadowCopyAndRegistersOwnership(TestModLoader loader) throws IOException {
        var jar = jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, compile(Map.of("a.Main", MAIN.formatted("a"))));

        bootstrap(loader);
        Files.delete(jar);

        var addon = Objects.requireNonNull(Trident.container("a"));
        assertThat(addon.paths()).containsExactly(jar);
        assertThat(addon.generation()).isEqualTo(1);
        assertThat(addon.source().paths()).singleElement().satisfies(path -> assertThat(path.getParent()).isEqualTo(Trident.liveDirectory(loader.configDir(), "a")));
        assertThat(addon.source().classNames()).containsExactly("a.Main");
        assertThat(addon.classNames()).containsExactly("a.Main");
        assertThat(addon.source().read(AddonMetadata.FILE_NAME)).isNotNull();
        assertThat(AddonOwnership.classesOf("a")).containsExactly("a.Main");
        assertThat(Trident.host()).isSameAs(loader);
    }

    /**
     * Checks that {@link Trident#dependentsOf(String)} finds direct and indirect dependents in load order.
     *
     * @param loader the test loader
     */
    @Test
    void findsDependentsInLoadOrder(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, Map.of());
        jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0", "depends": {"a": "*"}}
                """, Map.of());
        jar(loader, "c.jar", """
                {"id": "c", "version": "1.0.0", "order": -10, "depends": {"b": "*"}}
                """, Map.of());
        jar(loader, "d.jar", """
                {"id": "d", "version": "1.0.0"}
                """, Map.of());

        bootstrap(loader);

        assertThat(Trident.dependentsOf("a")).containsExactly("b", "c");
        assertThat(Trident.dependentsOf("b")).containsExactly("c");
        assertThat(Trident.dependentsOf("d")).isEmpty();
    }

    /**
     * Checks that {@link Trident#validateReplacement(AddonMetadata)} accepts a compatible version and reports
     * unmet ranges of dependents, unmet dependencies, dependency cycles and addons that are not loaded.
     *
     * @param loader the test loader
     */
    @Test
    void validatesReplacements(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, Map.of());
        jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0", "depends": {"a": "^1.0.0"}}
                """, Map.of());

        bootstrap(loader);

        assertThat(Trident.validateReplacement(AddonMetadata.parse("""
                {"id": "a", "version": "1.5.0"}
                """))).isEmpty();
        assertThat(Trident.validateReplacement(AddonMetadata.parse("""
                {"id": "a", "version": "2.0.0"}
                """))).singleElement().asString().contains("Addon b depends on a ^1.0.0");
        assertThat(Trident.validateReplacement(AddonMetadata.parse("""
                {"id": "a", "version": "1.1.0", "depends": {"missing": "*"}}
                """))).singleElement().asString().contains("missing");
        assertThat(Trident.validateReplacement(AddonMetadata.parse("""
                {"id": "a", "version": "1.1.0", "depends": {"b": "*"}}
                """))).singleElement().asString().contains("which depends on it");
        assertThat(Trident.validateReplacement(AddonMetadata.parse("""
                {"id": "a", "version": "1.1.0", "atlantis": "<1.0.0"}
                """))).singleElement().asString().contains("requires Atlantis");
        assertThat(Trident.validateReplacement(AddonMetadata.parse("""
                {"id": "other", "version": "1.0.0"}
                """))).singleElement().asString().contains("not loaded");
        assertThat(Trident.validateAddition(AddonMetadata.parse("""
                {"id": "c", "version": "1.0.0", "depends": {"b": "*"}}
                """))).isEmpty();
        assertThat(Trident.validateAddition(AddonMetadata.parse("""
                {"id": "a", "version": "1.0.0"}
                """))).singleElement().asString().contains("already loaded");
    }

    /**
     * Checks that {@link Trident#scanAddon(List)} reads a new jar of a loaded addon as its next generation, which keeps
     * the current generation as its previous one, and that a jar without metadata gives nothing.
     *
     * @param loader the test loader
     */
    @Test
    void scansNewGenerations(TestModLoader loader) throws IOException {
        var classes = compile(Map.of("a.Main", MAIN.formatted("a"), "a.Extra", "package a; public class Extra {}"));
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, only(classes, "a/Main"));

        bootstrap(loader);

        var update = loader.configDir().resolve("update");
        var next = jar(update, "a-1.1.0.jar", """
                {"id": "a", "version": "1.1.0"}
                """, classes);
        var scanned = Objects.requireNonNull(Trident.scanAddon(List.of(next)));
        Files.delete(next);

        assertThat(scanned.metadata().version()).isEqualTo("1.1.0");
        assertThat(scanned.generation()).isEqualTo(2);
        assertThat(scanned.classNames()).containsExactlyInAnyOrder("a.Main", "a.Extra");
        assertThat(scanned.source().classNames()).containsExactly("a.Extra", "a.Main");
        assertThat(scanned.source().previous()).isNotNull().satisfies(previous -> {
            assertThat(previous.generation()).isEqualTo(1);
            assertThat(previous.classNames()).containsExactly("a.Main");
        });
        assertThat(Objects.requireNonNull(Trident.container("a")).generation()).isEqualTo(1);

        var invalid = jar(update, "invalid.jar", null, Map.of());
        assertThat(Trident.scanAddon(List.of(invalid))).isNull();
    }

    /**
     * Checks that the scan finds the message records of an addon: records that implement {@code AddonMessage} or
     * {@code AddonRequest} directly or through an interface of the addon, but no interface and no class that is not a
     * record.
     *
     * @param loader the test loader
     */
    @Test
    void findsMessageRecords(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, compile(Map.of(
                "a.Main", MAIN.formatted("a"),
                "a.Points", "package a; public record Points(int points) implements de.waterdu.atlantis.network.AddonMessage {}",
                "a.Ask", "package a; public record Ask(String name) implements de.waterdu.atlantis.network.AddonRequest<Integer> {}",
                "a.Event", "package a; public interface Event extends de.waterdu.atlantis.network.AddonMessage {}",
                "a.Joined", "package a; public record Joined(String name) implements Event {}",
                "a.Holder", "package a; public class Holder { public record Nested(long value) implements de.waterdu.atlantis.network.AddonMessage {} }",
                "a.Plain", "package a; public record Plain(int value) {}",
                "a.NotARecord", "package a; public class NotARecord implements de.waterdu.atlantis.network.AddonMessage {}"
        )));

        bootstrap(loader);

        assertThat(Objects.requireNonNull(Trident.container("a")).messageTypes())
                .containsExactlyInAnyOrder("a.Points", "a.Ask", "a.Joined", "a.Holder$Nested");
    }

    /**
     * Checks that {@link Trident#add}, {@link Trident#replace} and {@link Trident#remove} change the loaded addons,
     * keep dependencies before their dependents, and update {@link AddonOwnership}.
     *
     * @param loader the test loader
     */
    @Test
    void addsReplacesAndRemovesAddons(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, Map.of());
        jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0"}
                """, Map.of());

        bootstrap(loader);

        var c = new AddonContainer(AddonMetadata.parse("""
                {"id": "c", "version": "1.0.0", "depends": {"b": "*"}}
                """), List.of(), null, AddonSource.empty(1), Set.of("c.Main"), Map.of());
        Trident.add(c);
        assertThat(Trident.addons()).extracting(AddonContainer::id).containsExactly("a", "b", "c");
        assertThat(AddonOwnership.ownerOf("c.Main")).isEqualTo("c");
        assertThat(Trident.isLoaded("c")).isTrue();

        var a = new AddonContainer(AddonMetadata.parse("""
                {"id": "a", "version": "1.1.0", "depends": {"c": "*"}}
                """), List.of(), null, AddonSource.empty(2), Set.of("a.Main"), Map.of());
        Trident.replace(a);
        assertThat(Trident.addons()).extracting(AddonContainer::id).containsExactly("b", "c", "a");
        assertThat(Objects.requireNonNull(Trident.container("a")).generation()).isEqualTo(2);
        assertThat(AddonOwnership.ownerOf("a.Main")).isEqualTo("a");

        assertThat(Trident.remove("c")).isNotNull();
        assertThat(Trident.remove("c")).isNull();
        assertThat(Trident.isLoaded("c")).isFalse();
        assertThat(AddonOwnership.ownerOf("c.Main")).isNull();
    }

    /**
     * Checks that a dedicated server rewrites the staged jar without the classes of
     * {@value AddonSource#CLIENT_CLASSES} before {@link TridentHost#prepare} sees it, so that the shadow jar, the
     * source, the scan, the class loader and {@link AddonOwnership} have none of them, and that the container still
     * records their names.
     *
     * @param loader the test loader
     */
    @Test
    void aDedicatedServerStripsListedClassesFromAJar(TestModLoader loader) throws IOException {
        var prepared = new ArrayList<String>();
        loader.onPrepare(jar -> prepared.addAll(entryNames(jar)));
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, clientAddon(true));

        bootstrap(loader);

        var addon = Objects.requireNonNull(Trident.container("a"));
        assertThat(prepared).contains("a/Main.class", AddonSource.CLIENT_CLASSES).doesNotContainAnyElementsOf(CLIENT_ENTRIES);
        assertThat(entryNames(addon.source().paths().getFirst())).contains("a/Main.class").doesNotContainAnyElementsOf(CLIENT_ENTRIES);
        assertThat(addon.source().classNames()).containsExactly("a.Main");
        assertThat(addon.source().read(CLIENT_ENTRIES.getFirst())).isNull();
        assertThat(addon.classNames()).containsExactly("a.Main");
        assertThat(addon.messageTypes()).isEmpty();
        assertThat(addon.classes().values()).allSatisfy(names -> assertThat(names).doesNotContainAnyElementsOf(CLIENT_CLASSES));
        assertThat(addon.clientClassNames()).containsExactlyInAnyOrderElementsOf(CLIENT_CLASSES);
        assertThat(AddonOwnership.ownerOf(CLIENT_CLASSES.getFirst())).isNull();
        assertThatThrownBy(() -> Class.forName(CLIENT_CLASSES.getFirst(), false, Trident.classLoader())).isInstanceOf(ClassNotFoundException.class);
        assertThat(CALLS).containsExactly("a");
    }

    /**
     * Checks that a dedicated server leaves the classes of {@value AddonSource#CLIENT_CLASSES} out of the scan and
     * the source of a dev addon, also of its snapshot and of a directory that the source writes, while the files stay
     * on disk.
     *
     * @param loader the test loader
     */
    @Test
    void aDedicatedServerExcludesListedClassesFromADevFolder(TestModLoader loader) throws IOException {
        var paths = devAddon(loader, clientAddon(true));
        System.setProperty(Trident.DEV_PROPERTY, paths.get(0) + File.pathSeparator + paths.get(1));
        try {
            bootstrap(loader);
        } finally {
            System.clearProperty(Trident.DEV_PROPERTY);
        }

        var addon = Objects.requireNonNull(Trident.container("a"));
        assertThat(Files.isRegularFile(paths.getFirst().resolve(CLIENT_ENTRIES.getFirst()))).isTrue();
        assertThat(addon.classNames()).containsExactly("a.Main");
        assertThat(addon.messageTypes()).isEmpty();
        assertThat(addon.classes().values()).allSatisfy(names -> assertThat(names).doesNotContainAnyElementsOf(CLIENT_CLASSES));
        assertThat(addon.clientClassNames()).containsExactlyInAnyOrderElementsOf(CLIENT_CLASSES);
        assertThat(AddonOwnership.ownerOf(CLIENT_CLASSES.getFirst())).isNull();

        for (var source : List.of(addon.source(), addon.source().snapshot())) {
            assertThat(source.classNames()).containsExactly("a.Main");
            assertThat(source.entries()).doesNotContainAnyElementsOf(CLIENT_ENTRIES);
            assertThat(source.classBytes(CLIENT_CLASSES.getFirst())).isNull();
            assertThat(source.url(CLIENT_ENTRIES.getFirst())).isNull();
            assertThat(source.urls(CLIENT_ENTRIES.getFirst())).isEmpty();
            assertThat(source.origin(CLIENT_ENTRIES.getFirst())).isNull();
        }

        var copy = loader.configDir().resolve("copy");
        addon.source().snapshot().syncTo(copy);
        assertThat(copy.resolve("a/Main.class")).isRegularFile();
        assertThat(copy.resolve(CLIENT_ENTRIES.getFirst())).doesNotExist();

        var next = Objects.requireNonNull(Trident.scanAddon(paths));
        assertThat(next.classNames()).containsExactly("a.Main");
        assertThat(next.source().previous()).isNotNull().satisfies(previous -> assertThat(previous.classNames()).containsExactly("a.Main"));
    }

    /**
     * Checks that a client keeps the classes of {@value AddonSource#CLIENT_CLASSES}, owns them, and records their
     * names.
     *
     * @param loader the test loader
     */
    @Test
    void aClientKeepsListedClasses(TestModLoader loader) throws IOException {
        loader.dedicatedServer(false);
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, clientAddon(true));

        bootstrap(loader);

        var addon = Objects.requireNonNull(Trident.container("a"));
        var all = new ArrayList<>(CLIENT_CLASSES);
        all.add("a.Main");
        assertThat(entryNames(addon.source().paths().getFirst())).containsAll(CLIENT_ENTRIES);
        assertThat(addon.source().classNames()).containsExactlyInAnyOrderElementsOf(all);
        assertThat(addon.classNames()).containsExactlyInAnyOrderElementsOf(all);
        assertThat(addon.clientClassNames()).containsExactlyInAnyOrderElementsOf(CLIENT_CLASSES);
        assertThat(AddonOwnership.ownerOf(CLIENT_CLASSES.getFirst())).isEqualTo("a");
    }

    /**
     * Checks that an addon without {@value AddonSource#CLIENT_CLASSES} has no client classes, also on a dedicated
     * server: every class stays.
     *
     * @param loader the test loader
     */
    @Test
    void noListMeansNoClientClasses(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, clientAddon(false));

        bootstrap(loader);

        var addon = Objects.requireNonNull(Trident.container("a"));
        var all = new ArrayList<>(CLIENT_CLASSES);
        all.add("a.Main");
        assertThat(addon.source().classNames()).containsExactlyInAnyOrderElementsOf(all);
        assertThat(addon.classNames()).containsExactlyInAnyOrderElementsOf(all);
        assertThat(addon.clientClassNames()).isEmpty();
    }

    /**
     * Checks that a dedicated server strips the classes of {@value AddonSource#CLIENT_CLASSES} from an addon whose
     * {@code client} is {@code none}, because a jar of another build can have the list.
     *
     * @param loader the test loader
     */
    @Test
    void aListInAClientNoneAddonIsStillStrippedOnAServer(TestModLoader loader) throws IOException {
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, clientAddon(true));

        bootstrap(loader);

        var addon = Objects.requireNonNull(Trident.container("a"));
        assertThat(addon.metadata().client()).isEqualTo(ClientPart.NONE);
        assertThat(entryNames(addon.source().paths().getFirst())).doesNotContainAnyElementsOf(CLIENT_ENTRIES);
        assertThat(addon.classNames()).containsExactly("a.Main");
        assertThat(addon.clientClassNames()).containsExactlyInAnyOrderElementsOf(CLIENT_CLASSES);
    }

    /**
     * Checks that Trident gives the host only the shadow jars of the addons to add to the class path, never the paths
     * of a dev addon, also when one of them is a jar: the dev addon reaches the host only through
     * {@link TridentHost#updateClassSource}, whose source leaves out the client classes on a dedicated server.
     *
     * @param loader the test loader
     */
    @Test
    void aDevAddonReachesTheHostOnlyThroughItsClassSource(TestModLoader loader) throws IOException {
        var entries = clientAddon(true);
        var classes = new HashMap<String, byte[]>();
        entries.forEach((name, bytes) -> {
            if (name.endsWith(".class")) {
                classes.put(name, bytes);
            }
        });

        var root = loader.configDir().resolve("dev-jar");
        var devJar = jar(root, "classes.jar", null, classes);
        var resources = Files.createDirectories(root.resolve("resources"));
        var list = resources.resolve(AddonSource.CLIENT_CLASSES);
        Files.createDirectories(list.getParent());
        Files.write(list, entries.get(AddonSource.CLIENT_CLASSES));
        Files.writeString(resources.resolve(AddonMetadata.FILE_NAME), """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """);
        jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0"}
                """, compile(Map.of("b.Main", MAIN.formatted("b"))));

        System.setProperty(Trident.DEV_PROPERTY, devJar + File.pathSeparator + resources);
        try {
            bootstrap(loader);
        } finally {
            System.clearProperty(Trident.DEV_PROPERTY);
        }

        var dev = Objects.requireNonNull(Trident.container("a"));
        var other = Objects.requireNonNull(Trident.container("b"));
        assertThat(dev.source().paths()).containsExactly(devJar, resources);
        assertThat(dev.source().classNames()).containsExactly("a.Main");
        assertThat(loader.classPath()).containsExactlyElementsOf(other.source().paths()).doesNotContain(devJar, resources);
        assertThat(CALLS).containsExactlyInAnyOrder("a", "b");
    }

    /**
     * Checks that Trident skips an addon whose {@value AddonSource#CLIENT_CLASSES} has a line that is not a binary
     * class name, such as a glob, with an error that names the list and the line.
     *
     * @param loader the test loader
     */
    @Test
    void aClientClassListWithAGlobSkipsTheAddon(TestModLoader loader) throws IOException {
        var entries = clientAddon(false);
        entries.put(AddonSource.CLIENT_CLASSES, "a.client.*\n".getBytes(StandardCharsets.UTF_8));
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, entries);

        try (var log = LogCapture.atlantis()) {
            bootstrap(loader);

            var errors = log.events(Level.ERROR).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
            assertThat(errors).contains("♆ Skipping a.jar, its " + AddonSource.CLIENT_CLASSES + " is not valid: Line 1 is not a binary class name: \"a.client.*\"");
        }

        assertThat(Trident.isLoaded("a")).isFalse();
    }

    /**
     * Checks that discovery skips a jar with a shared class that names the client API of Atlantis, on both sides, with
     * one error that names the addon, the class and the type, and that an addon which lists the class as a client
     * class loads.
     *
     * @param dedicatedServer the side
     * @param loader the test loader
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSharedClassThatNamesTheClientApiSkipsTheAddon(boolean dedicatedServer, TestModLoader loader) throws IOException {
        loader.dedicatedServer(dedicatedServer);
        var classes = compile(Map.of("a.Main", MAIN.formatted("a"), "a.Hud", CLIENT_API_USE.formatted("a"), "b.Main", MAIN.formatted("b"), "b.Hud", CLIENT_API_USE.formatted("b")));
        var listed = new HashMap<>(only(classes, "b/"));
        listed.put(AddonSource.CLIENT_CLASSES, "b.Hud\n".getBytes(StandardCharsets.UTF_8));
        jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, only(classes, "a/"));
        jar(loader, "b.jar", """
                {"id": "b", "version": "1.0.0", "client": "optional"}
                """, listed);

        try (var log = LogCapture.atlantis()) {
            bootstrap(loader);

            var errors = log.events(Level.ERROR).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
            assertThat(errors).containsExactly("♆ Skipping addon a (a.jar), a.Hud names de.waterdu.atlantis.client.ClientDelegate, which a dedicated server never loads; move the code to src/client");
        }

        assertThat(Trident.isLoaded("a")).isFalse();
        assertThat(Trident.isLoaded("b")).isTrue();
    }

    /**
     * Checks that discovery skips a dev addon with a class that names the client API of Atlantis and that its
     * {@value AddonSource#CLIENT_CLASSES} does not list. On a client the class can be in {@code src/client} already,
     * with a list that is older than the class, so the error there also tells how to update the list.
     *
     * @param dedicatedServer the side
     * @param loader the test loader
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aDevAddonWithAnOldClientClassListIsSkipped(boolean dedicatedServer, TestModLoader loader) throws IOException {
        loader.dedicatedServer(dedicatedServer);
        var entries = clientAddon(true);
        entries.putAll(compile(Map.of("a.Hud", CLIENT_API_USE.formatted("a"))));
        var paths = devAddon(loader, entries);
        System.setProperty(Trident.DEV_PROPERTY, paths.get(0) + File.pathSeparator + paths.get(1));
        try (var log = LogCapture.atlantis()) {
            bootstrap(loader);

            var errors = log.events(Level.ERROR).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
            var hint = dedicatedServer ? "" : ". If it is there already, run ./gradlew generateClientClasses to update META-INF/atlantis/client-classes.txt";
            assertThat(errors).containsExactly("♆ Skipping addon a (classes), a.Hud names de.waterdu.atlantis.client.ClientDelegate, which a dedicated server never loads; move the code to src/client" + hint);
        } finally {
            System.clearProperty(Trident.DEV_PROPERTY);
        }

        assertThat(Trident.isLoaded("a")).isFalse();
    }

    /**
     * Compiles the classes of addon {@code a}: its main class, and a client class with a nested class and a nested
     * message record.
     *
     * @param list {@code true} to add a {@value AddonSource#CLIENT_CLASSES} that lists the client classes
     * @return a map from each entry name to its bytes
     */
    private static Map<String, byte[]> clientAddon(boolean list) throws IOException {
        var entries = new HashMap<>(compile(Map.of(
                "a.Main", MAIN.formatted("a"),
                "a.client.Screen", """
                        package a.client;

                        @de.waterdu.atlantis.util.bootstrap.Bootstrapped
                        public class Screen {
                            public static class Part {}

                            public record Ping(int value) implements de.waterdu.atlantis.network.AddonMessage {}
                        }
                        """
        )));
        assertThat(entries.keySet()).containsAll(CLIENT_ENTRIES);

        if (list) {
            entries.put(AddonSource.CLIENT_CLASSES, String.join("\n", CLIENT_CLASSES).concat("\n").getBytes(StandardCharsets.UTF_8));
        }

        return entries;
    }

    /**
     * Writes a dev addon {@code a} into a classes and a resources directory: the classes go into the first, the
     * {@code addon.json} and the other entries into the second.
     *
     * @param loader the test loader
     * @param entries a map from each entry name to its bytes
     * @return the classes and the resources directory
     */
    private static List<Path> devAddon(TestModLoader loader, Map<String, byte[]> entries) throws IOException {
        var root = loader.configDir().resolve("dev-addon");
        var classes = Files.createDirectories(root.resolve("classes"));
        var resources = Files.createDirectories(root.resolve("resources"));
        for (var entry : entries.entrySet()) {
            var file = (entry.getKey().endsWith(".class") ? classes : resources).resolve(entry.getKey());
            Files.createDirectories(file.getParent());
            Files.write(file, entry.getValue());
        }

        Files.writeString(resources.resolve(AddonMetadata.FILE_NAME), """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """);
        return List.of(classes, resources);
    }

    /**
     * Lists the entries of a jar.
     *
     * @param jar the jar
     * @return the entry names
     */
    private static List<String> entryNames(Path jar) {
        try (var zip = new ZipFile(jar.toFile())) {
            return zip.stream().map(ZipEntry::getName).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Reports {@link Trident} from the annotation scan, then bootstraps the loader.
     *
     * @param loader the test loader
     */
    public static void bootstrap(TestModLoader loader) {
        loader.annotated(Bootstrapped.class, Trident.class);
        Bootstrapper.bootstrap(loader);
    }

    /**
     * Compiles the sources and asserts that the compilation succeeds.
     *
     * @param sources a map from each class name to its source
     * @return a map from each class file path, such as {@code a/Main.class}, to its bytes
     */
    public static Map<String, byte[]> compile(Map<String, String> sources) throws IOException {
        var compilation = javac().compile(sources.entrySet().stream()
                .map(source -> JavaFileObjects.forSourceString(source.getKey(), source.getValue()))
                .toList());
        assertThat(compilation).succeeded();
        var classes = new HashMap<String, byte[]>();
        for (var file : compilation.generatedFiles()) {
            if (file.getKind() == JavaFileObject.Kind.CLASS) {
                var path = file.toUri().getPath();
                try (var input = file.openInputStream()) {
                    classes.put(path.substring(path.indexOf("CLASS_OUTPUT/") + "CLASS_OUTPUT/".length()), input.readAllBytes());
                }
            }
        }

        return classes;
    }

    /**
     * Gets the class files whose path starts with the prefix.
     *
     * @param classes a map from each class file path to its bytes
     * @param prefix the path prefix, such as {@code a/}
     * @return a new map with only the matching class files
     */
    private static Map<String, byte[]> only(Map<String, byte[]> classes, String prefix) {
        var filtered = new HashMap<String, byte[]>();
        classes.forEach((path, bytes) -> {
            if (path.startsWith(prefix)) {
                filtered.put(path, bytes);
            }
        });
        return filtered;
    }

    /**
     * Writes a jar into the Trident directory of the loader.
     *
     * @param loader the test loader
     * @param name the file name of the jar
     * @param metadata the content of the {@code addon.json} file, or {@code null} to leave it out
     * @param classes a map from each class file path to its bytes
     * @return the path of the jar
     */
    public static Path jar(TestModLoader loader, String name, @Nullable String metadata, Map<String, byte[]> classes) throws IOException {
        return jar(loader.configDir().resolve(Trident.DIRECTORY), name, metadata, classes);
    }

    /**
     * Writes a jar into a directory.
     *
     * @param directory the directory to write the jar to. It is created if it does not exist.
     * @param name the file name of the jar
     * @param metadata the content of the {@code addon.json} file, or {@code null} to leave it out
     * @param classes a map from each class file path to its bytes
     * @return the path of the jar
     */
    public static Path jar(Path directory, String name, @Nullable String metadata, Map<String, byte[]> classes) throws IOException {
        Files.createDirectories(directory);
        var jar = directory.resolve(name);
        try (var output = new JarOutputStream(Files.newOutputStream(jar))) {
            if (metadata != null) {
                output.putNextEntry(new JarEntry(AddonMetadata.FILE_NAME));
                output.write(metadata.getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }

            for (var entry : classes.entrySet()) {
                output.putNextEntry(new JarEntry(entry.getKey()));
                output.write(entry.getValue());
                output.closeEntry();
            }
        }

        return jar;
    }

    /**
     * Writes a jar with text entries and an optional {@code FMLModType} in its manifest.
     *
     * @param directory the directory to write the jar to. It is created if it does not exist.
     * @param name the file name of the jar
     * @param entries the text of each entry by path
     * @param modType the value of {@code FMLModType} in the manifest, or {@code null} to leave it out
     * @return the path of the jar
     */
    static Path file(Path directory, String name, Map<String, String> entries, @Nullable String modType) throws IOException {
        Files.createDirectories(directory);
        var jar = directory.resolve(name);
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");

        if (modType != null) {
            manifest.getMainAttributes().putValue("FMLModType", modType);
        }

        try (var output = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            for (var entry : entries.entrySet()) {
                output.putNextEntry(new JarEntry(entry.getKey()));
                output.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }

        return jar;
    }

    /**
     * Checks that a loader mod version with a Minecraft prefix is tested without the prefix, and that a version
     * without a prefix is not changed.
     */
    @Test
    void aMinecraftPrefixIsStrippedFromLoaderModVersions() {
        var range = de.waterdu.atlantis.util.java.version.VersionRange.parse(">=3.0.0");

        assertThat(Trident.testWithoutPrefix(range, "1.21.1-3.2.0")).isTrue();
        assertThat(Trident.testWithoutPrefix(range, "1.21.1-2.9.0")).isFalse();
        assertThat(Trident.testWithoutPrefix(range, "2.0.0-beta.1")).isFalse();
    }
}
