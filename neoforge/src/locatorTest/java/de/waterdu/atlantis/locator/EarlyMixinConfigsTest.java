package de.waterdu.atlantis.locator;

import com.google.gson.JsonParser;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentHost;
import net.neoforged.neoforgespi.language.IConfigurable;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IModFile;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests that {@link EarlyMixinConfigs} and {@link TineFolders} find the Tines as Trident does, and register their
 * mixin configs before the game loads.
 */
class EarlyMixinConfigsTest {

    private static final String CONFIG = """
            {
              "required": true,
              "package": "p",
              "mixins": ["X"]
            }
            """;

    @TempDir
    Path config;

    @TempDir
    Path mods;

    /**
     * Clears the system properties that the tests set.
     */
    @AfterEach
    void clearProperties() {
        System.clearProperty(TineJarLocator.MODS_PROPERTY);
        System.clearProperty(TineFolders.DEV_PROPERTY);
    }

    /**
     * Checks that the ID and the listed configs are read from a jar.
     */
    @Test
    void readsIdAndConfigsFromAJar() throws IOException {
        var jar = jar(this.tridentFolder(), "a.jar", Map.of(
                "tine.json", tine("a", "a.mixins.json"),
                "a.mixins.json", CONFIG
        ));

        var tine = EarlyMixinConfigs.read(List.of(jar));

        assertThat(tine).isNotNull();
        assertThat(tine.id()).isEqualTo("a");
        assertThat(tine.configs()).containsOnlyKeys("a.mixins.json");
        assertThat(new String(tine.configs().get("a.mixins.json"), StandardCharsets.UTF_8)).isEqualTo(CONFIG);
    }

    /**
     * Checks that the {@code tine.json} and the configs of a dev Tine are read from its resource folder.
     */
    @Test
    void readsADevResourceFolder() throws IOException {
        var classes = Files.createDirectories(this.config.resolve("dev/classes"));
        Files.write(Files.createDirectories(classes.resolve("p")).resolve("X.class"), new byte[] { 1 });
        var resources = Files.createDirectories(this.config.resolve("dev/resources"));
        Files.writeString(resources.resolve("tine.json"), tine("dev", "dev.mixins.json"));
        Files.writeString(resources.resolve("dev.mixins.json"), CONFIG);

        var tine = EarlyMixinConfigs.read(List.of(classes, resources));

        assertThat(tine).isNotNull();
        assertThat(tine.id()).isEqualTo("dev");
        assertThat(tine.configs()).containsOnlyKeys("dev.mixins.json");
    }

    /**
     * Checks that a Tine with a broken {@code tine.json} is skipped with one warning that names its jar.
     */
    @Test
    void brokenTineJsonIsSkippedWithAWarning() throws IOException {
        var jar = jar(this.tridentFolder(), "broken.jar", Map.of("tine.json", "{"));

        try (var log = LogCapture.open()) {
            assertThat(EarlyMixinConfigs.read(List.of(jar))).isNull();
            assertThat(log.messages(Level.WARN)).singleElement().asString().contains("broken.jar");
        }
    }

    /**
     * Checks that a listed config that the jar does not have is left out with a warning.
     */
    @Test
    void missingConfigIsLeftOut() throws IOException {
        var jar = jar(this.tridentFolder(), "b.jar", Map.of("tine.json", tine("b", "b.mixins.json")));

        try (var log = LogCapture.open()) {
            var tine = EarlyMixinConfigs.read(List.of(jar));

            assertThat(tine).isNotNull();
            assertThat(tine.configs()).isEmpty();
            assertThat(log.messages(Level.WARN)).singleElement().asString().contains("b.mixins.json", "b.jar");
        }
    }

    /**
     * Checks that a rewrite sets the gate as the plugin, keeps the plugin of the Tine and the ID of the Tine under the
     * keys of Atlantis, and keeps every other key in its order.
     */
    @Test
    void rewriteSetsTheGateAndKeepsThePlugin() {
        var config = """
                {"package": "p", "plugin": "p.Plugin", "mixins": ["X"], "priority": 1500}
                """;

        var rewritten = new String(EarlyMixinConfigs.rewrite(config.getBytes(StandardCharsets.UTF_8), "a"), StandardCharsets.UTF_8);
        var json = JsonParser.parseString(rewritten).getAsJsonObject();

        assertThat(json.keySet()).containsExactly("package", "plugin", "mixins", "priority", EarlyMixinConfigs.PLUGIN_KEY, EarlyMixinConfigs.TINE_KEY);
        assertThat(json.get("plugin").getAsString()).isEqualTo(EarlyMixinConfigs.GATE);
        assertThat(json.get(EarlyMixinConfigs.PLUGIN_KEY).getAsString()).isEqualTo("p.Plugin");
        assertThat(json.get(EarlyMixinConfigs.TINE_KEY).getAsString()).isEqualTo("a");
        assertThat(json.get("package").getAsString()).isEqualTo("p");
        assertThat(json.get("mixins").getAsJsonArray()).containsExactly(JsonParser.parseString("\"X\""));
        assertThat(json.get("priority").toString()).isEqualTo("1500");
        assertThat(rewritten).doesNotContain("\r").endsWith("\n");
        assertThat(EarlyMixinConfigs.GATE).isEqualTo("de.waterdu.atlantis.trident.TineMixinGate");
        assertThat(EarlyMixinConfigs.PLUGIN_KEY).isEqualTo("atlantisPlugin");
        assertThat(EarlyMixinConfigs.TINE_KEY).isEqualTo("atlantisTine");
    }

    /**
     * Checks that a rewrite of a config without a plugin adds the gate and no {@code atlantisPlugin}.
     */
    @Test
    void rewriteWithoutPluginHasNoAtlantisPlugin() {
        var rewritten = EarlyMixinConfigs.rewrite(CONFIG.getBytes(StandardCharsets.UTF_8), "a");
        var json = JsonParser.parseString(new String(rewritten, StandardCharsets.UTF_8)).getAsJsonObject();

        assertThat(json.keySet()).containsExactly("required", "package", "mixins", "plugin", EarlyMixinConfigs.TINE_KEY);
        assertThat(json.get("plugin").getAsString()).isEqualTo(EarlyMixinConfigs.GATE);
    }

    /**
     * Checks that without a Tine, or without a Tine that has mixins, nothing is registered and no folder is added or
     * made.
     */
    @Test
    void noTineMeansNoFolder() throws IOException {
        var calls = new Calls();

        assertThat(calls.register(this.config, this.mods)).isEmpty();

        jar(this.tridentFolder(), "plain.jar", Map.of("tine.json", "{\"id\": \"plain\", \"version\": \"1.0.0\"}"));
        assertThat(calls.register(this.config, this.mods)).isEmpty();

        assertThat(calls.folders).isEmpty();
        assertThat(calls.configs).isEmpty();
        assertThat(this.config.resolve(EarlyMixinConfigs.EARLY)).doesNotExist();
    }

    /**
     * Checks that the copies of the configs are written to the early folder of this process, with a manifest that makes
     * the folder a game library, and that each config is registered with the ID of its Tine.
     */
    @Test
    void registersTheCopiesInAGameLibrary() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "tine.json", tine("a", "a.mixins.json", "nested/a2.mixins.json"),
                "a.mixins.json", CONFIG,
                "nested/a2.mixins.json", CONFIG
        ));
        var calls = new Calls();

        assertThat(calls.register(this.config, this.mods)).containsExactly("a.mixins.json", "nested/a2.mixins.json");

        assertThat(calls.folders).singleElement().satisfies(folder -> {
            assertThat(folder.getParent()).isEqualTo(this.config.resolve(EarlyMixinConfigs.EARLY));
            assertThat(folder.resolve("nested/a2.mixins.json")).exists();
            try (var input = Files.newInputStream(folder.resolve("META-INF/MANIFEST.MF"))) {
                var attributes = new Manifest(input).getMainAttributes();
                assertThat(attributes.getValue("FMLModType")).isEqualTo("GAMELIBRARY");
                assertThat(attributes.getValue("Automatic-Module-Name")).isEqualTo(EarlyMixinConfigs.MODULE_NAME);
            }

            var copy = JsonParser.parseString(Files.readString(folder.resolve("a.mixins.json"))).getAsJsonObject();
            assertThat(copy.get(EarlyMixinConfigs.TINE_KEY).getAsString()).isEqualTo("a");
        });
        assertThat(calls.configs).containsExactly(Map.entry("a.mixins.json", "a"), Map.entry("nested/a2.mixins.json", "a"));
    }

    /**
     * Checks that a Tine with a broken {@code tine.json} does not stop the configs of the other Tines.
     */
    @Test
    void aBrokenTineDoesNotStopTheOthers() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of("tine.json", "{"));
        jar(this.tridentFolder(), "b.jar", Map.of("tine.json", tine("b", "b.mixins.json"), "b.mixins.json", CONFIG));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("b.mixins.json");
            assertThat(log.messages(Level.WARN)).singleElement().asString().contains("a.jar");
        }
    }

    /**
     * Checks that the Tines of the mods folder get no early configs if the system property
     * {@value TineJarLocator#MODS_PROPERTY} is {@code false}, and that the Tines of the Trident folder still do.
     */
    @Test
    void modsFolderIsSkippedWhenTheSwitchIsOff() throws IOException {
        jar(this.mods, "m.jar", Map.of("tine.json", tine("m", "m.mixins.json"), "m.mixins.json", CONFIG));
        jar(this.tridentFolder(), "t.jar", Map.of("tine.json", tine("t", "t.mixins.json"), "t.mixins.json", CONFIG));
        System.setProperty(TineJarLocator.MODS_PROPERTY, "false");

        assertThat(new Calls().register(this.config, this.mods)).containsExactly("t.mixins.json");

        System.clearProperty(TineJarLocator.MODS_PROPERTY);
        assertThat(new Calls().register(this.config, this.mods)).containsExactly("t.mixins.json", "m.mixins.json");
    }

    /**
     * Checks that a config name that an earlier Tine declares is skipped with the error text of Trident, and that the
     * other configs of the later Tine still register.
     */
    @Test
    void aTakenNameIsSkipped() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of("tine.json", tine("a", "c.mixins.json"), "c.mixins.json", CONFIG));
        jar(this.tridentFolder(), "b.jar", Map.of(
                "tine.json", tine("b", "c.mixins.json", "b.mixins.json"),
                "c.mixins.json", CONFIG,
                "b.mixins.json", CONFIG
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("c.mixins.json", "b.mixins.json");
            assertThat(log.messages(Level.ERROR)).containsExactly("Skipping mixin config c.mixins.json of Tine b, Tine a already declares it");
        }

        assertThat(calls.configs).containsExactly(Map.entry("c.mixins.json", "a"), Map.entry("b.mixins.json", "b"));
    }

    /**
     * Checks that a config whose parent the Tine does not copy is not registered or copied, so that Trident adds it
     * later with its parent, and that a config whose parent the Tine copies still registers.
     */
    @Test
    void aConfigWithAnUnlistedParentIsLeftToTrident() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "tine.json", tine("a", "a.mixins.json", "b.mixins.json", "c.mixins.json"),
                "a.mixins.json", "{\"parent\": \"base.mixins.json\", \"package\": \"p\"}",
                "b.mixins.json", "{\"parent\": \"c.mixins.json\", \"package\": \"q\"}",
                "c.mixins.json", CONFIG
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("b.mixins.json", "c.mixins.json");
            assertThat(log.messages(Level.INFO)).contains("Leaving mixin config a.mixins.json of Tine a to Trident, its parent base.mixins.json is not a mixin config of the Tine");
        }

        assertThat(calls.configs).containsExactly(Map.entry("b.mixins.json", "a"), Map.entry("c.mixins.json", "a"));
        assertThat(calls.folders).singleElement().satisfies(folder -> assertThat(folder.resolve("a.mixins.json")).doesNotExist());
    }

    /**
     * Checks that a config name that a mod declares is skipped with the error text of Trident and is not copied, and
     * that the other configs of the Tine still register.
     */
    @Test
    void aNameThatAModDeclaresIsSkipped() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "tine.json", tine("a", "c.mixins.json", "a.mixins.json"),
                "c.mixins.json", CONFIG,
                "a.mixins.json", CONFIG
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods, Map.of("c.mixins.json", "othermod"))).containsExactly("a.mixins.json");
            assertThat(log.messages(Level.ERROR)).containsExactly("Skipping mixin config c.mixins.json of Tine a, the mod othermod already registers a mixin config with that name");
        }

        assertThat(calls.configs).containsExactly(Map.entry("a.mixins.json", "a"));
        assertThat(calls.folders).singleElement().satisfies(folder -> {
            assertThat(folder.resolve("a.mixins.json")).exists();
            assertThat(folder.resolve("c.mixins.json")).doesNotExist();
        });
    }

    /**
     * Checks that the mixin configs of the mod files are read from the {@code [[mixins]]} entries of their mod file
     * info, with the first mod of the file as the owner, and that a file without mod file info is left out.
     */
    @Test
    void modConfigNamesAreReadFromTheModFiles() {
        var first = modFile("m", "x.mixins.json", "y.mixins.json");
        var library = mock(IModFile.class);
        var second = modFile("n", "x.mixins.json");

        assertThat(EarlyMixinConfigs.modConfigs(List.of(first, library, second)))
                .containsExactly(Map.entry("x.mixins.json", "m"), Map.entry("y.mixins.json", "m"));
    }

    /**
     * Checks that each process has an early folder of its own: a folder whose lock is held survives the cleanup of
     * another process, and a folder whose lock no process holds is deleted.
     */
    @Test
    void eachProcessHasItsOwnFolder() throws IOException {
        var early = this.config.resolve(EarlyMixinConfigs.EARLY);
        var stale = Files.createDirectories(early.resolve("stale"));
        Files.writeString(stale.resolve("a.mixins.json"), CONFIG);
        Files.createFile(early.resolve("stale.lock"));

        try (var first = EarlyMixinConfigs.open(this.config, "first")) {
            Files.writeString(first.folder().resolve("a.mixins.json"), CONFIG);
            assertThat(stale).doesNotExist();
            assertThat(early.resolve("stale.lock")).doesNotExist();

            try (var second = EarlyMixinConfigs.open(this.config, "second")) {
                assertThat(second.folder()).isNotEqualTo(first.folder()).exists();
                assertThat(first.folder().resolve("a.mixins.json")).exists();
            }

            try (var third = EarlyMixinConfigs.open(this.config, "third")) {
                assertThat(early.resolve("second")).doesNotExist();
                assertThat(first.folder().resolve("a.mixins.json")).exists();
                assertThat(third.folder()).exists();
            }
        }

        var session = EarlyMixinConfigs.session(this.config);
        assertThat(session).isEqualTo(EarlyMixinConfigs.session(this.config)).exists();
        assertThat(early.resolve("first")).doesNotExist();
    }

    /**
     * Checks that {@link TineFolders} picks the same Tine files as Trident, in the same order: the Trident folder
     * before the mods folder, {@code *.tine} before {@code *.jar} in one folder, mods in the mods folder left out, a
     * file whose ID a file of a lower rank has left out, and files with the same ID and rank all kept. It compares
     * with the real {@link Trident#jars()} after a discovery with a host on the same folders. The dev Tine counts as
     * one source after the files.
     */
    @Test
    void foldersMatchTrident() throws IOException {
        var trident = this.tridentFolder();
        jar(trident, "a.jar", Map.of("tine.json", "{\"id\": \"a\", \"version\": \"1.0.0\"}"));
        jar(trident, "a.tine", Map.of("tine.json", "{\"id\": \"a\", \"version\": \"2.0.0\"}"));
        jar(trident, "c.jar", Map.of("tine.json", "{\"id\": \"c\", \"version\": \"1.0.0\"}"));
        jar(trident, "dup1.jar", Map.of("tine.json", "{\"id\": \"dup\", \"version\": \"1.0.0\"}"));
        jar(trident, "dup2.jar", Map.of("tine.json", "{\"id\": \"dup\", \"version\": \"1.0.0\"}"));
        jar(trident, "none.jar", Map.of("a.txt", "a"));
        Files.writeString(trident.resolve("notes.txt"), "a");
        jar(this.mods, "b.jar", Map.of("tine.json", "{\"id\": \"b\", \"version\": \"1.0.0\"}"));
        jar(this.mods, "b.tine", Map.of("tine.json", "{\"id\": \"b\", \"version\": \"2.0.0\"}"));
        jar(this.mods, "c.tine", Map.of("tine.json", "{\"id\": \"c\", \"version\": \"2.0.0\"}"));
        jar(this.mods, "dup.jar", Map.of("tine.json", "{\"id\": \"dup\", \"version\": \"1.0.0\"}"));
        jar(this.mods, "mod.jar", Map.of("tine.json", "{\"id\": \"mod\", \"version\": \"1.0.0\"}", "META-INF/neoforge.mods.toml", ""));
        jar(this.mods, "plain.jar", Map.of("a.txt", "a"));
        var dev = Files.createDirectories(this.config.resolve("dev"));
        System.setProperty(TineFolders.DEV_PROPERTY, dev + File.pathSeparator + this.config.resolve("missing") + File.pathSeparator);

        List<Path> expected;
        try {
            Trident.discover(new FolderHost(this.config, this.mods), List.of());
            expected = Trident.jars();
        } finally {
            Trident.resetForTesting();
        }

        assertThat(expected).containsExactly(
                trident.resolve("a.tine"),
                trident.resolve("c.jar"),
                trident.resolve("dup1.jar"),
                trident.resolve("dup2.jar"),
                trident.resolve("none.jar"),
                this.mods.resolve("b.tine")
        );
        assertThat(TineFolders.files(this.config, this.mods)).isEqualTo(expected);
        assertThat(TineFolders.sources(this.config, this.mods)).isEqualTo(List.of(
                List.of(trident.resolve("a.tine")),
                List.of(trident.resolve("c.jar")),
                List.of(trident.resolve("dup1.jar")),
                List.of(trident.resolve("dup2.jar")),
                List.of(trident.resolve("none.jar")),
                List.of(this.mods.resolve("b.tine")),
                List.of(dev)
        ));
    }

    /**
     * @return the Trident folder in the temporary config folder
     */
    private Path tridentFolder() {
        return this.config.resolve(TineFolders.DIRECTORY);
    }

    /**
     * Writes the text of a {@code tine.json}.
     *
     * @param id the ID of the Tine
     * @param mixins the names of the mixin configs of the Tine
     * @return the JSON text
     */
    private static String tine(String id, String... mixins) {
        var names = new ArrayList<String>();
        for (var mixin : mixins) {
            names.add("\"" + mixin + "\"");
        }

        return "{\"id\": \"" + id + "\", \"version\": \"1.0.0\", \"mixins\": [" + String.join(", ", names) + "]}";
    }

    /**
     * Mocks a mod file with one mod and the {@code [[mixins]]} entries of its {@code neoforge.mods.toml}.
     *
     * @param modId the ID of the mod
     * @param configs the names of the mixin configs
     * @return the mod file
     */
    private static IModFile modFile(String modId, String... configs) {
        var entries = new ArrayList<IConfigurable>();
        for (var config : configs) {
            var entry = mock(IConfigurable.class);
            when(entry.<String>getConfigElement("config")).thenReturn(Optional.of(config));
            entries.add(entry);
        }

        var mod = mock(IModInfo.class);
        when(mod.getModId()).thenReturn(modId);
        var toml = mock(IConfigurable.class);
        doReturn(entries).when(toml).getConfigList("mixins");
        var info = mock(IModFileInfo.class);
        when(info.getMods()).thenReturn(List.of(mod));
        when(info.getConfig()).thenReturn(toml);
        var file = mock(IModFile.class);
        when(file.getModFileInfo()).thenReturn(info);
        return file;
    }

    /**
     * Writes a jar with text entries.
     *
     * @param directory the directory to write the jar to. It is created if it does not exist.
     * @param name the file name of the jar
     * @param entries the text of each entry by path
     * @return the path of the jar
     */
    private static Path jar(Path directory, String name, Map<String, String> entries) throws IOException {
        Files.createDirectories(directory);
        var jar = directory.resolve(name);
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");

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
     * Records the folders and configs that {@link EarlyMixinConfigs#register} gives to FML.
     */
    private static final class Calls {

        private final List<Path> folders = new ArrayList<>();
        private final Map<String, String> configs = new LinkedHashMap<>();

        /**
         * Registers the configs of the Tines in the folders, and records what it gives to FML.
         *
         * @param config the config folder
         * @param mods the mods folder
         * @return the names of the registered configs
         */
        private Set<String> register(Path config, Path mods) {
            return this.register(config, mods, Map.of());
        }

        /**
         * Registers the configs of the Tines in the folders next to the configs of mods, and records what it gives to
         * FML.
         *
         * @param config the config folder
         * @param mods the mods folder
         * @param modConfigs the mod that declares each mixin config of a mod file, by config name
         * @return the names of the registered configs
         */
        private Set<String> register(Path config, Path mods, Map<String, String> modConfigs) {
            return EarlyMixinConfigs.register(config, mods, modConfigs, folder -> this.folders.add(folder), this.configs::put);
        }
    }

    /**
     * A Trident host on a config folder and a mods folder, with no mods loaded.
     *
     * @param configDir the config folder
     * @param modsDirectory the mods folder
     */
    private record FolderHost(Path configDir, Path modsDirectory) implements TridentHost {

        /**
         * @param modId the ID of the mod
         * @return {@code false}, because no mod is loaded
         */
        @Override
        public boolean isModLoaded(String modId) {
            return false;
        }

        /**
         * @return an empty list, because no mod is loaded
         */
        @Override
        public List<ModInfo> mods() {
            return List.of();
        }
    }

    /**
     * Records the log events of the loggers of the locator package while it is open.
     */
    private static final class LogCapture implements AutoCloseable {

        private final List<LogEvent> events = new CopyOnWriteArrayList<>();
        private final Logger logger;
        private final Level level;
        private final AbstractAppender appender;

        /**
         * Starts to record the events of the logger of {@link EarlyMixinConfigs}.
         */
        private LogCapture() {
            this.logger = (Logger) LogManager.getLogger(EarlyMixinConfigs.class);
            this.level = this.logger.getLevel();
            this.appender = new AbstractAppender("LogCapture-" + UUID.randomUUID(), null, null, true, Property.EMPTY_ARRAY) {
                @Override
                public void append(LogEvent event) {
                    LogCapture.this.events.add(event.toImmutable());
                }
            };

            this.appender.start();
            this.logger.addAppender(this.appender);
            this.logger.setLevel(Level.ALL);
        }

        /**
         * Starts to record.
         *
         * @return the capture
         */
        private static LogCapture open() {
            return new LogCapture();
        }

        /**
         * Gets the messages of the recorded events at the level.
         *
         * @param level the level
         * @return the formatted messages, in the order that they were logged
         */
        private List<String> messages(Level level) {
            return this.events.stream().filter(event -> event.getLevel() == level).map(event -> event.getMessage().getFormattedMessage()).toList();
        }

        /**
         * Stops recording.
         */
        @Override
        public void close() {
            this.logger.removeAppender(this.appender);
            this.appender.stop();
            this.logger.setLevel(this.level);
        }
    }
}
