package de.waterdu.atlantis.locator;

import com.google.gson.JsonParser;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.trident.AddonMixinGate;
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
import org.spongepowered.asm.mixin.MixinEnvironment.CompatibilityLevel;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests that {@link EarlyMixinConfigs} and {@link AddonFolders} find the addons as Trident does, and register their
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

    private static final RunningMixin MIXIN = new RunningMixin("0.8.7", Set.of("UNSAFE_INJECTION"), CompatibilityLevel.JAVA_17, EnumSet.range(CompatibilityLevel.JAVA_6, CompatibilityLevel.JAVA_21));

    @TempDir
    Path config;

    @TempDir
    Path mods;

    /**
     * Clears the system properties that the tests set, and closes the early folders that they opened.
     */
    @AfterEach
    void reset() throws IOException {
        EarlyMixinConfigs.resetForTesting();
        System.clearProperty(AddonJarLocator.MODS_PROPERTY);
        System.clearProperty(AddonFolders.DEV_PROPERTY);
    }

    /**
     * Checks that the ID and the listed configs are read from a jar.
     */
    @Test
    void readsIdAndConfigsFromAJar() throws IOException {
        var jar = jar(this.tridentFolder(), "a.jar", Map.of(
                "addon.json", addon("a", "a.mixins.json"),
                "a.mixins.json", CONFIG
        ));

        var addon = EarlyMixinConfigs.read(List.of(jar));

        assertThat(addon).isNotNull();
        assertThat(addon.id()).isEqualTo("a");
        assertThat(addon.configs()).containsOnlyKeys("a.mixins.json");
        assertThat(new String(addon.configs().get("a.mixins.json"), StandardCharsets.UTF_8)).isEqualTo(CONFIG);
    }

    /**
     * Checks that the {@code addon.json} and the configs of a dev addon are read from its resource folder.
     */
    @Test
    void readsADevResourceFolder() throws IOException {
        var classes = Files.createDirectories(this.config.resolve("dev/classes"));
        Files.write(Files.createDirectories(classes.resolve("p")).resolve("X.class"), new byte[] { 1 });
        var resources = Files.createDirectories(this.config.resolve("dev/resources"));
        Files.writeString(resources.resolve("addon.json"), addon("dev", "dev.mixins.json"));
        Files.writeString(resources.resolve("dev.mixins.json"), CONFIG);

        var addon = EarlyMixinConfigs.read(List.of(classes, resources));

        assertThat(addon).isNotNull();
        assertThat(addon.id()).isEqualTo("dev");
        assertThat(addon.configs()).containsOnlyKeys("dev.mixins.json");
    }

    /**
     * Checks that the {@code addon.json} and the configs of a dev addon are also read from a jar among its paths.
     */
    @Test
    void readsADevAddonWithAJarAmongItsPaths() throws IOException {
        var classes = Files.createDirectories(this.config.resolve("dev/classes"));
        var jar = jar(this.config.resolve("dev"), "resources.jar", Map.of("addon.json", addon("dev", "dev.mixins.json"), "dev.mixins.json", CONFIG));

        var addon = EarlyMixinConfigs.read(List.of(classes, jar));

        assertThat(addon).isNotNull();
        assertThat(addon.id()).isEqualTo("dev");
        assertThat(addon.configs()).containsOnlyKeys("dev.mixins.json");
    }

    /**
     * Checks that a config whose name leaves the folder of the addon, or is no valid path, is left out with a warning
     * that gives this reason.
     */
    @Test
    void anUnsafeConfigNameIsLeftOut() throws IOException {
        var jar = jar(this.tridentFolder(), "c.jar", Map.of("addon.json", addon("c", "../c.mixins.json", "c\\u0000.mixins.json")));

        try (var log = LogCapture.open()) {
            var addon = EarlyMixinConfigs.read(List.of(jar));

            assertThat(addon).isNotNull();
            assertThat(addon.configs()).isEmpty();
            assertThat(log.messages(Level.WARN)).hasSize(2).allSatisfy(message -> assertThat(message).endsWith("because its name is not a safe path"));
        }
    }

    /**
     * Checks that nothing is registered if FML does not add the early folder.
     */
    @Test
    void nothingIsRegisteredIfFmlDoesNotAddTheFolder() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of("addon.json", addon("a", "a.mixins.json"), "a.mixins.json", CONFIG));
        var configs = new LinkedHashMap<String, String>();

        try (var log = LogCapture.open()) {
            assertThat(EarlyMixinConfigs.register(this.config, this.mods, Map.of(), MIXIN, folder -> false, configs::put)).isEmpty();
            assertThat(log.messages(Level.WARN)).singleElement().asString().startsWith("FML did not add ");
        }

        assertThat(configs).isEmpty();
    }

    /**
     * Checks that nothing is registered if the early folder cannot be written, here because a file is in its place.
     */
    @Test
    void nothingIsRegisteredIfTheFolderCannotBeWritten() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of("addon.json", addon("a", "a.mixins.json"), "a.mixins.json", CONFIG));
        var early = this.config.resolve(EarlyMixinConfigs.EARLY);
        Files.createDirectories(early.getParent());
        Files.createFile(early);
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).isEmpty();
            assertThat(log.messages(Level.WARN)).singleElement().asString().startsWith("Failed to write the early addon mixin configs to ");
        }

        assertThat(calls.folders).isEmpty();
        assertThat(calls.configs).isEmpty();
    }

    /**
     * Checks that a session whose folder cannot be emptied releases its lock, so that it can open again.
     */
    @Test
    void aSessionThatFailsReleasesItsLock() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        var locked = Files.createDirectories(this.config.resolve(EarlyMixinConfigs.EARLY).resolve("first/locked"));
        Files.createFile(locked.resolve("a.mixins.json"));
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-xr-xr-x"));
        assumeFalse(Files.isWritable(locked));

        try {
            assertThatThrownBy(() -> EarlyMixinConfigs.open(this.config, "first")).isInstanceOf(AccessDeniedException.class);
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwxr-xr-x"));
        }

        try (var session = EarlyMixinConfigs.open(this.config, "first")) {
            assertThat(session.folder()).isEmptyDirectory();
        }
    }

    /**
     * Checks that an addon with a broken {@code addon.json} is skipped with one warning that names its jar.
     */
    @Test
    void brokenAddonJsonIsSkippedWithAWarning() throws IOException {
        var jar = jar(this.tridentFolder(), "broken.jar", Map.of("addon.json", "{"));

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
        var jar = jar(this.tridentFolder(), "b.jar", Map.of("addon.json", addon("b", "b.mixins.json")));

        try (var log = LogCapture.open()) {
            var addon = EarlyMixinConfigs.read(List.of(jar));

            assertThat(addon).isNotNull();
            assertThat(addon.configs()).isEmpty();
            assertThat(log.messages(Level.WARN)).singleElement().asString().contains("b.mixins.json", "b.jar");
        }
    }

    /**
     * Checks that a rewrite sets the gate as the plugin, keeps the plugin of the addon and the ID of the addon under
     * the keys of Atlantis, and keeps every other key in its order.
     */
    @Test
    void rewriteSetsTheGateAndKeepsThePlugin() {
        var config = """
                {"package": "p", "plugin": "p.Plugin", "mixins": ["X"], "priority": 1500}
                """;

        var rewritten = new String(EarlyMixinConfigs.rewrite(config.getBytes(StandardCharsets.UTF_8), "a"), StandardCharsets.UTF_8);
        var json = JsonParser.parseString(rewritten).getAsJsonObject();

        assertThat(json.keySet()).containsExactly("package", "plugin", "mixins", "priority", EarlyMixinConfigs.PLUGIN_KEY, EarlyMixinConfigs.MIXINS_KEY, EarlyMixinConfigs.ADDON_KEY);
        assertThat(json.get("plugin").getAsString()).isEqualTo(EarlyMixinConfigs.GATE);
        assertThat(json.get(EarlyMixinConfigs.PLUGIN_KEY).getAsString()).isEqualTo("p.Plugin");
        assertThat(json.get(EarlyMixinConfigs.ADDON_KEY).getAsString()).isEqualTo("a");
        assertThat(json.get("package").getAsString()).isEqualTo("p");
        assertThat(json.get(EarlyMixinConfigs.MIXINS_KEY).getAsJsonArray()).containsExactly(JsonParser.parseString("\"X\""));
        assertThat(json.get("priority").toString()).isEqualTo("1500");
        assertThat(rewritten).doesNotContain("\r").endsWith("\n");
        assertThat(EarlyMixinConfigs.GATE).isEqualTo("de.waterdu.atlantis.trident.AddonMixinGate");
        assertThat(EarlyMixinConfigs.PLUGIN_KEY).isEqualTo("atlantisPlugin");
        assertThat(EarlyMixinConfigs.ADDON_KEY).isEqualTo("atlantisAddon");
    }

    /**
     * Checks that a rewrite of a config without a plugin adds the gate and no {@code atlantisPlugin}.
     */
    @Test
    void rewriteWithoutPluginHasNoAtlantisPlugin() {
        var rewritten = EarlyMixinConfigs.rewrite(CONFIG.getBytes(StandardCharsets.UTF_8), "a");
        var json = JsonParser.parseString(new String(rewritten, StandardCharsets.UTF_8)).getAsJsonObject();

        assertThat(json.keySet()).containsExactly("required", "package", "mixins", "plugin", EarlyMixinConfigs.MIXINS_KEY, EarlyMixinConfigs.ADDON_KEY);
        assertThat(json.get("plugin").getAsString()).isEqualTo(EarlyMixinConfigs.GATE);
    }

    /**
     * Checks that a rewrite moves the mixin lists to the keys of Atlantis and leaves empty lists in their place, so
     * that Mixin reads no mixin of the addon unless the gate gives the lists back, and that the gate reads the same
     * keys.
     */
    @Test
    void rewriteMovesTheMixinLists() {
        var config = """
                {"package": "p", "mixins": ["X"], "client": ["C"], "server": ["S"], "refmap": "p.refmap.json"}
                """;

        var rewritten = EarlyMixinConfigs.rewrite(config.getBytes(StandardCharsets.UTF_8), "a");
        var json = JsonParser.parseString(new String(rewritten, StandardCharsets.UTF_8)).getAsJsonObject();

        assertThat(json.keySet()).containsExactly("package", "mixins", "client", "server", "refmap", "plugin", EarlyMixinConfigs.MIXINS_KEY, EarlyMixinConfigs.CLIENT_KEY, EarlyMixinConfigs.SERVER_KEY, EarlyMixinConfigs.ADDON_KEY);
        assertThat(json.get("mixins").getAsJsonArray()).isEmpty();
        assertThat(json.get("client").getAsJsonArray()).isEmpty();
        assertThat(json.get("server").getAsJsonArray()).isEmpty();
        assertThat(json.get(EarlyMixinConfigs.MIXINS_KEY).getAsJsonArray()).containsExactly(JsonParser.parseString("\"X\""));
        assertThat(json.get(EarlyMixinConfigs.CLIENT_KEY).getAsJsonArray()).containsExactly(JsonParser.parseString("\"C\""));
        assertThat(json.get(EarlyMixinConfigs.SERVER_KEY).getAsJsonArray()).containsExactly(JsonParser.parseString("\"S\""));
        assertThat(json.get("refmap").getAsString()).isEqualTo("p.refmap.json");
        assertThat(EarlyMixinConfigs.MIXINS_KEY).isEqualTo(AddonMixinGate.MIXINS_KEY);
        assertThat(EarlyMixinConfigs.CLIENT_KEY).isEqualTo(AddonMixinGate.CLIENT_KEY);
        assertThat(EarlyMixinConfigs.SERVER_KEY).isEqualTo(AddonMixinGate.SERVER_KEY);
        assertThat(EarlyMixinConfigs.PLUGIN_KEY).isEqualTo(AddonMixinGate.PLUGIN_KEY);
        assertThat(EarlyMixinConfigs.ADDON_KEY).isEqualTo(AddonMixinGate.ADDON_KEY);
    }

    /**
     * Checks that without an addon, or without an addon that has mixins, nothing is registered and no folder is added
     * or made.
     */
    @Test
    void noAddonMeansNoFolder() throws IOException {
        var calls = new Calls();

        assertThat(calls.register(this.config, this.mods)).isEmpty();

        jar(this.tridentFolder(), "plain.jar", Map.of("addon.json", "{\"id\": \"plain\", \"version\": \"1.0.0\"}"));
        assertThat(calls.register(this.config, this.mods)).isEmpty();

        assertThat(calls.folders).isEmpty();
        assertThat(calls.configs).isEmpty();
        assertThat(this.config.resolve(EarlyMixinConfigs.EARLY)).doesNotExist();
    }

    /**
     * Checks that the copies of the configs are written to the early folder of this process, with a manifest that makes
     * the folder a game library, and that each config is registered with the ID of its addon.
     */
    @Test
    void registersTheCopiesInAGameLibrary() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "addon.json", addon("a", "a.mixins.json", "nested/a2.mixins.json"),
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
            assertThat(copy.get(EarlyMixinConfigs.ADDON_KEY).getAsString()).isEqualTo("a");
        });
        assertThat(calls.configs).containsExactly(Map.entry("a.mixins.json", "a"), Map.entry("nested/a2.mixins.json", "a"));
    }

    /**
     * Checks that an addon with a broken {@code addon.json} does not stop the configs of the other addons.
     */
    @Test
    void aBrokenAddonDoesNotStopTheOthers() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of("addon.json", "{"));
        jar(this.tridentFolder(), "b.jar", Map.of("addon.json", addon("b", "b.mixins.json"), "b.mixins.json", CONFIG));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("b.mixins.json");
            assertThat(log.messages(Level.WARN)).singleElement().asString().contains("a.jar");
        }
    }

    /**
     * Checks that the addons of the mods folder get no early configs if the system property
     * {@value AddonJarLocator#MODS_PROPERTY} is {@code false}, and that the addons of the Trident folder still do.
     */
    @Test
    void modsFolderIsSkippedWhenTheSwitchIsOff() throws IOException {
        jar(this.mods, "m.jar", Map.of("addon.json", addon("m", "m.mixins.json"), "m.mixins.json", CONFIG));
        jar(this.tridentFolder(), "t.jar", Map.of("addon.json", addon("t", "t.mixins.json"), "t.mixins.json", CONFIG));
        System.setProperty(AddonJarLocator.MODS_PROPERTY, "false");

        assertThat(new Calls().register(this.config, this.mods)).containsExactly("t.mixins.json");

        System.clearProperty(AddonJarLocator.MODS_PROPERTY);
        assertThat(new Calls().register(this.config, this.mods)).containsExactly("t.mixins.json", "m.mixins.json");
    }

    /**
     * Checks that a config name that an earlier addon declares is skipped with the error text of Trident, and that the
     * other configs of the later addon still register.
     */
    @Test
    void aTakenNameIsSkipped() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of("addon.json", addon("a", "c.mixins.json"), "c.mixins.json", CONFIG));
        jar(this.tridentFolder(), "b.jar", Map.of(
                "addon.json", addon("b", "c.mixins.json", "b.mixins.json"),
                "c.mixins.json", CONFIG,
                "b.mixins.json", CONFIG
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("c.mixins.json", "b.mixins.json");
            assertThat(log.messages(Level.ERROR)).containsExactly("Skipping mixin config c.mixins.json of addon b, addon a already declares it");
        }

        assertThat(calls.configs).containsExactly(Map.entry("c.mixins.json", "a"), Map.entry("b.mixins.json", "b"));
    }

    /**
     * Checks that a config whose parent the addon does not copy is not registered or copied, so that Trident adds it
     * later with its parent, and that a config whose parent the addon copies still registers.
     */
    @Test
    void aConfigWithAnUnlistedParentIsLeftToTrident() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "addon.json", addon("a", "a.mixins.json", "b.mixins.json", "c.mixins.json"),
                "a.mixins.json", "{\"parent\": \"base.mixins.json\", \"package\": \"p\"}",
                "b.mixins.json", "{\"parent\": \"c.mixins.json\", \"package\": \"q\"}",
                "c.mixins.json", CONFIG
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("b.mixins.json", "c.mixins.json");
            assertThat(log.messages(Level.INFO)).contains("Leaving mixin config a.mixins.json of addon a to Trident, its parent base.mixins.json is not a mixin config of the addon");
        }

        assertThat(calls.configs).containsExactly(Map.entry("b.mixins.json", "a"), Map.entry("c.mixins.json", "a"));
        assertThat(calls.folders).singleElement().satisfies(folder -> assertThat(folder.resolve("a.mixins.json")).doesNotExist());
    }

    /**
     * Checks that a config whose parents form a loop, also a config that is its own parent, is not registered, and
     * that a child of such a config follows it.
     */
    @Test
    void aConfigInALoopOfParentsIsLeftToTrident() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "addon.json", addon("a", "self.mixins.json", "b.mixins.json", "c.mixins.json", "d.mixins.json", "e.mixins.json"),
                "self.mixins.json", "{\"parent\": \"self.mixins.json\", \"package\": \"p\"}",
                "b.mixins.json", "{\"parent\": \"c.mixins.json\", \"package\": \"p\"}",
                "c.mixins.json", "{\"parent\": \"b.mixins.json\", \"package\": \"p\"}",
                "d.mixins.json", "{\"parent\": \"c.mixins.json\", \"package\": \"p\"}",
                "e.mixins.json", CONFIG
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("e.mixins.json");
            assertThat(log.messages(Level.INFO)).contains(
                    "Leaving mixin config self.mixins.json of addon a to Trident, its parents form a loop",
                    "Leaving mixin config b.mixins.json of addon a to Trident, its parents form a loop",
                    "Leaving mixin config c.mixins.json of addon a to Trident, its parents form a loop",
                    "Leaving mixin config d.mixins.json of addon a to Trident, its parents form a loop"
            );
        }
    }

    /**
     * Checks that a config that the running Mixin cannot create is not registered: one that needs a later Mixin, one
     * that needs a feature that is not active, and one with an unknown compatibility level. A child of such a config
     * follows it, and a config that the running Mixin accepts still registers.
     */
    @Test
    void aConfigThatMixinCannotCreateIsLeftToTrident() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "addon.json", addon("a", "version.mixins.json", "features.mixins.json", "level.mixins.json", "child.mixins.json", "fine.mixins.json"),
                "version.mixins.json", "{\"required\": true, \"minVersion\": \"0.9.0\", \"package\": \"p\", \"mixins\": [\"X\"]}",
                "features.mixins.json", "{\"required\": true, \"requiredFeatures\": [\"missing_feature\"], \"package\": \"p\"}",
                "level.mixins.json", "{\"compatibilityLevel\": \"JAVA_99\", \"package\": \"p\"}",
                "child.mixins.json", "{\"parent\": \"version.mixins.json\", \"package\": \"q\"}",
                "fine.mixins.json", "{\"required\": true, \"minVersion\": \"0.8\", \"requiredFeatures\": [\"unsafe_injection\"], \"compatibilityLevel\": \"JAVA_17\", \"package\": \"p\"}"
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("fine.mixins.json");
            assertThat(log.messages(Level.INFO)).contains(
                    "Leaving mixin config version.mixins.json of addon a to Trident, it needs Mixin 0.9.0, and Mixin 0.8.7 runs",
                    "Leaving mixin config features.mixins.json of addon a to Trident, it needs the Mixin features MISSING_FEATURE, which are not active",
                    "Leaving mixin config level.mixins.json of addon a to Trident, its compatibility level JAVA_99 is not a level of Mixin",
                    "Leaving mixin config child.mixins.json of addon a to Trident, its parent version.mixins.json is left to Trident"
            );
        }
    }

    /**
     * Checks that a config with a value that Mixin cannot read into its field is not registered, and that a config
     * whose values Mixin reads leniently still registers.
     */
    @Test
    void aConfigWithAValueOfTheWrongTypeIsLeftToTrident() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "addon.json", addon("a", "list.mixins.json", "number.mixins.json", "flag.mixins.json", "object.mixins.json", "nested.mixins.json", "feature.mixins.json", "fine.mixins.json"),
                "list.mixins.json", "{\"package\": \"p\", \"mixins\": \"X\"}",
                "number.mixins.json", "{\"package\": \"p\", \"priority\": \"high\"}",
                "flag.mixins.json", "{\"package\": \"p\", \"required\": 1}",
                "object.mixins.json", "{\"package\": \"p\", \"injectors\": []}",
                "nested.mixins.json", "{\"package\": \"p\", \"overwrites\": {\"conformVisibility\": 2}}",
                "feature.mixins.json", "{\"package\": \"p\", \"requiredFeatures\": [null]}",
                "fine.mixins.json", "{\"package\": \"p\", \"priority\": \"1500\", \"required\": \"true\", \"mixins\": [null, \"X\"]}"
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("fine.mixins.json");
            assertThat(log.messages(Level.WARN)).containsExactlyInAnyOrder(
                    "Leaving mixin config list.mixins.json of addon a to Trident, it is not valid: mixins is not a list of strings",
                    "Leaving mixin config number.mixins.json of addon a to Trident, it is not valid: priority is not a whole number",
                    "Leaving mixin config flag.mixins.json of addon a to Trident, it is not valid: required is not true or false",
                    "Leaving mixin config object.mixins.json of addon a to Trident, it is not valid: injectors is not an object",
                    "Leaving mixin config nested.mixins.json of addon a to Trident, it is not valid: overwrites.conformVisibility is not true or false",
                    "Leaving mixin config feature.mixins.json of addon a to Trident, it is not valid: requiredFeatures is not a list of names"
            );
        }
    }

    /**
     * Checks that a config that names injection points or dynamic selectors is not registered, because Mixin would
     * look for their classes before Trident serves them, that a child of such a config follows it, and that a config
     * with empty lists still registers.
     */
    @Test
    void aConfigWithInjectionPointsIsLeftToTrident() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "addon.json", addon("a", "points.mixins.json", "selectors.mixins.json", "child.mixins.json", "empty.mixins.json"),
                "points.mixins.json", "{\"package\": \"p\", \"injectors\": {\"injectionPoints\": [\"p.Point\"]}}",
                "selectors.mixins.json", "{\"package\": \"p\", \"injectors\": {\"dynamicSelectors\": [\"p.Selector\"]}}",
                "child.mixins.json", "{\"parent\": \"points.mixins.json\", \"package\": \"q\"}",
                "empty.mixins.json", "{\"package\": \"p\", \"injectors\": {\"injectionPoints\": [], \"defaultRequire\": 1}}"
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("empty.mixins.json");
            assertThat(log.messages(Level.INFO)).contains(
                    "Leaving mixin config points.mixins.json of addon a to Trident, it names injection points or dynamic selectors, which Mixin loads before Trident can serve them",
                    "Leaving mixin config selectors.mixins.json of addon a to Trident, it names injection points or dynamic selectors, which Mixin loads before Trident can serve them",
                    "Leaving mixin config child.mixins.json of addon a to Trident, its parent points.mixins.json is left to Trident"
            );
        }
    }

    /**
     * Checks that a config with a compatibility level that the Java or the ASM of the process does not support is not
     * registered, that a child of such a config follows it, and that a supported level still registers.
     */
    @Test
    void aConfigWithALevelThatTheProcessDoesNotSupportIsLeftToTrident() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "addon.json", addon("a", "later.mixins.json", "child.mixins.json", "fine.mixins.json"),
                "later.mixins.json", "{\"compatibilityLevel\": \"JAVA_22\", \"package\": \"p\"}",
                "child.mixins.json", "{\"parent\": \"later.mixins.json\", \"package\": \"q\"}",
                "fine.mixins.json", "{\"compatibilityLevel\": \"java_21\", \"package\": \"p\"}"
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("fine.mixins.json");
            assertThat(log.messages(Level.INFO)).contains(
                    "Leaving mixin config later.mixins.json of addon a to Trident, its compatibility level JAVA_22 needs a later Java or ASM",
                    "Leaving mixin config child.mixins.json of addon a to Trident, its parent later.mixins.json is left to Trident"
            );
        }
    }

    /**
     * Checks that the supported compatibility levels follow the Java version and the ASM version as Mixin 0.8.7
     * checks them, and that a level that the table does not know is not supported.
     */
    @Test
    void supportedLevelsFollowJavaAndAsm() {
        assertThat(RunningMixin.isSupported("JAVA_6", 1.6, asm(5, 0, 0))).isTrue();
        assertThat(RunningMixin.isSupported("JAVA_8", 1.8, asm(5, 0, 0))).isTrue();
        assertThat(RunningMixin.isSupported("JAVA_9", 9, asm(5, 2, 0))).isFalse();
        assertThat(RunningMixin.isSupported("JAVA_21", 21, asm(9, 5, 0))).isTrue();
        assertThat(RunningMixin.isSupported("JAVA_21", 21, asm(9, 4, 0))).isFalse();
        assertThat(RunningMixin.isSupported("JAVA_22", 21, asm(9, 8, 0))).isFalse();
        assertThat(RunningMixin.isSupported("JAVA_24", 25, asm(9, 7, 0))).isFalse();
        assertThat(RunningMixin.isSupported("JAVA_24", 25, asm(9, 7, 1))).isTrue();
        assertThat(RunningMixin.isSupported("JAVA_25", 25, asm(10, 0, 0))).isTrue();
        assertThat(RunningMixin.isSupported("JAVA_26", 26, asm(10, 0, 0))).isFalse();
    }

    /**
     * Checks that a config with the key {@code logger}, which Gson reads into a field of Mixin, is not registered,
     * also with a {@code null} value.
     */
    @Test
    void aConfigWithALoggerIsLeftToTrident() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "addon.json", addon("a", "object.mixins.json", "null.mixins.json", "fine.mixins.json"),
                "object.mixins.json", "{\"package\": \"p\", \"logger\": {}}",
                "null.mixins.json", "{\"package\": \"p\", \"logger\": null}",
                "fine.mixins.json", CONFIG
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactly("fine.mixins.json");
            assertThat(log.messages(Level.WARN)).containsExactlyInAnyOrder(
                    "Leaving mixin config object.mixins.json of addon a to Trident, it is not valid: Mixin cannot read the key logger",
                    "Leaving mixin config null.mixins.json of addon a to Trident, it is not valid: Mixin cannot read the key logger"
            );
        }
    }

    /**
     * Checks that a config whose check fails, such as a {@code minVersion} with a part that Mixin cannot parse, is left
     * to Trident alone, and that the other configs and addons still register.
     */
    @Test
    void aConfigWhoseCheckFailsIsLeftToTrident() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "addon.json", addon("a", "version.mixins.json", "a.mixins.json"),
                "version.mixins.json", "{\"minVersion\": \"0.40000\", \"package\": \"p\"}",
                "a.mixins.json", CONFIG
        ));
        jar(this.tridentFolder(), "b.jar", Map.of(
                "addon.json", addon("b", "b.mixins.json"),
                "b.mixins.json", CONFIG
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods)).containsExactlyInAnyOrder("a.mixins.json", "b.mixins.json");
            assertThat(log.messages(Level.WARN)).contains(
                    "Leaving mixin config version.mixins.json of addon a to Trident, it is not valid: Version parts cannot exceed 32767, found 40000"
            );
        }
    }

    /**
     * Checks that a config name that a mod declares is skipped with the error text of Trident and is not copied, and
     * that the other configs of the addon still register.
     */
    @Test
    void aNameThatAModDeclaresIsSkipped() throws IOException {
        jar(this.tridentFolder(), "a.jar", Map.of(
                "addon.json", addon("a", "c.mixins.json", "a.mixins.json"),
                "c.mixins.json", CONFIG,
                "a.mixins.json", CONFIG
        ));
        var calls = new Calls();

        try (var log = LogCapture.open()) {
            assertThat(calls.register(this.config, this.mods, Map.of("c.mixins.json", "othermod"))).containsExactly("a.mixins.json");
            assertThat(log.messages(Level.ERROR)).containsExactly("Skipping mixin config c.mixins.json of addon a, the mod othermod already registers a mixin config with that name");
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
     * Checks that {@link AddonFolders} picks the same addon files as Trident, in the same order: the Trident folder
     * before the mods folder, {@code *.addon} before {@code *.jar} in one folder, mods in the mods folder left out, a
     * file whose ID a file of a lower rank has left out, and files with the same ID and rank all kept. It compares
     * with the real {@link Trident#jars()} after a discovery with a host on the same folders. The dev addon counts as
     * one source after the files.
     */
    @Test
    void foldersMatchTrident() throws IOException {
        var trident = this.tridentFolder();
        jar(trident, "a.jar", Map.of("addon.json", "{\"id\": \"a\", \"version\": \"1.0.0\"}"));
        jar(trident, "a.addon", Map.of("addon.json", "{\"id\": \"a\", \"version\": \"2.0.0\"}"));
        jar(trident, "c.jar", Map.of("addon.json", "{\"id\": \"c\", \"version\": \"1.0.0\"}"));
        jar(trident, "dup1.jar", Map.of("addon.json", "{\"id\": \"dup\", \"version\": \"1.0.0\"}"));
        jar(trident, "dup2.jar", Map.of("addon.json", "{\"id\": \"dup\", \"version\": \"1.0.0\"}"));
        jar(trident, "none.jar", Map.of("a.txt", "a"));
        Files.writeString(trident.resolve("notes.txt"), "a");
        jar(this.mods, "b.jar", Map.of("addon.json", "{\"id\": \"b\", \"version\": \"1.0.0\"}"));
        jar(this.mods, "b.addon", Map.of("addon.json", "{\"id\": \"b\", \"version\": \"2.0.0\"}"));
        jar(this.mods, "c.addon", Map.of("addon.json", "{\"id\": \"c\", \"version\": \"2.0.0\"}"));
        jar(this.mods, "dup.jar", Map.of("addon.json", "{\"id\": \"dup\", \"version\": \"1.0.0\"}"));
        jar(this.mods, "mod.jar", Map.of("addon.json", "{\"id\": \"mod\", \"version\": \"1.0.0\"}", "META-INF/neoforge.mods.toml", ""));
        jar(this.mods, "plain.jar", Map.of("a.txt", "a"));
        var dev = Files.createDirectories(this.config.resolve("dev"));
        System.setProperty(AddonFolders.DEV_PROPERTY, dev + File.pathSeparator + this.config.resolve("missing") + File.pathSeparator);

        List<Path> expected;
        try {
            Trident.discover(new FolderHost(this.config, this.mods), List.of());
            expected = Trident.jars();
        } finally {
            Trident.resetForTesting();
        }

        assertThat(expected).containsExactly(
                trident.resolve("a.addon"),
                trident.resolve("c.jar"),
                trident.resolve("dup1.jar"),
                trident.resolve("dup2.jar"),
                trident.resolve("none.jar"),
                this.mods.resolve("b.addon")
        );
        assertThat(AddonFolders.files(this.config, this.mods)).isEqualTo(expected);
        assertThat(AddonFolders.sources(this.config, this.mods)).isEqualTo(List.of(
                List.of(trident.resolve("a.addon")),
                List.of(trident.resolve("c.jar")),
                List.of(trident.resolve("dup1.jar")),
                List.of(trident.resolve("dup2.jar")),
                List.of(trident.resolve("none.jar")),
                List.of(this.mods.resolve("b.addon")),
                List.of(dev)
        ));
    }

    /**
     * Checks that {@link AddonJarLocator#isAddon} and {@link Trident#isModsFolderAddon} agree on a jar with each marker of a
     * mod, on an addon, on a jar without an {@code addon.json} and on a file that is no jar, and that both copies have the
     * same list of markers and the same names of the manifest attribute and of the system property.
     *
     * @throws ReflectiveOperationException if a constant cannot be read
     */
    @Test
    void theLocatorAndTridentAgreeOnAddonJars() throws IOException, ReflectiveOperationException {
        for (var constant : List.of("MOD_METADATA", "MOD_TYPE", "MODS_PROPERTY")) {
            assertThat(constant(AddonJarLocator.class, constant)).as(constant).isEqualTo(constant(Trident.class, constant));
        }

        var addon = "{\"id\": \"a\", \"version\": \"1.0.0\"}";
        var expected = new LinkedHashMap<Path, Boolean>();
        expected.put(jar(this.mods, "addon.jar", Map.of("addon.json", addon)), true);
        expected.put(jar(this.mods, "plain.jar", Map.of("a.txt", "a")), false);
        for (var marker : List.of("META-INF/neoforge.mods.toml", "META-INF/mods.toml", "fabric.mod.json")) {
            expected.put(jar(this.mods, marker.replace('/', '_') + ".jar", Map.of("addon.json", addon, marker, "")), false);
        }

        var typed = this.mods.resolve("typed.jar");
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("FMLModType", "LIBRARY");
        try (var output = new JarOutputStream(Files.newOutputStream(typed), manifest)) {
            output.putNextEntry(new JarEntry("addon.json"));
            output.write(addon.getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }

        expected.put(typed, false);
        expected.put(Files.writeString(this.mods.resolve("broken.jar"), "no jar"), false);

        expected.forEach((jar, isAddon) -> {
            assertThat(AddonJarLocator.isAddon(jar)).as("locator, " + jar.getFileName()).isEqualTo(isAddon);
            assertThat(Trident.isModsFolderAddon(jar)).as("Trident, " + jar.getFileName()).isEqualTo(isAddon);
        });
    }

    /**
     * Reads a constant, which can be private.
     *
     * @param type the class
     * @param name the name of the constant
     * @return the value
     * @throws ReflectiveOperationException if there is no such constant
     */
    private static Object constant(Class<?> type, String name) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }

    /**
     * @return the Trident folder in the temporary config folder
     */
    private Path tridentFolder() {
        return this.config.resolve(AddonFolders.DIRECTORY);
    }

    /**
     * Writes the text of an {@code addon.json}.
     *
     * @param id the ID of the addon
     * @param mixins the names of the mixin configs of the addon
     * @return the JSON text
     */
    private static String addon(String id, String... mixins) {
        var names = new ArrayList<String>();
        for (var mixin : mixins) {
            names.add("\"" + mixin + "\"");
        }

        return "{\"id\": \"" + id + "\", \"version\": \"1.0.0\", \"mixins\": [" + String.join(", ", names) + "]}";
    }

    /**
     * Makes an ASM check for a version of ASM.
     *
     * @param major the major version of ASM
     * @param minor the minor version of ASM
     * @param patch the patch version of ASM
     * @return a check that is {@code true} for each version that is not above the given version
     */
    private static RunningMixin.AsmCheck asm(int major, int minor, int patch) {
        return (needMajor, needMinor, needPatch) -> Arrays.compare(new int[]{major, minor, patch}, new int[]{needMajor, needMinor, needPatch}) >= 0;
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
         * Registers the configs of the addons in the folders, and records what it gives to FML.
         *
         * @param config the config folder
         * @param mods the mods folder
         * @return the names of the registered configs
         */
        private Set<String> register(Path config, Path mods) {
            return this.register(config, mods, Map.of());
        }

        /**
         * Registers the configs of the addons in the folders next to the configs of mods, and records what it gives to
         * FML.
         *
         * @param config the config folder
         * @param mods the mods folder
         * @param modConfigs the mod that declares each mixin config of a mod file, by config name
         * @return the names of the registered configs
         */
        private Set<String> register(Path config, Path mods, Map<String, String> modConfigs) {
            return EarlyMixinConfigs.register(config, mods, modConfigs, MIXIN, folder -> this.folders.add(folder), this.configs::put);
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

        /**
         * @return {@code true}, because the locator tests run as a dedicated server
         */
        @Override
        public boolean isDedicatedServer() {
            return true;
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
