package de.waterdu.atlantis.client;

import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentTest;
import de.waterdu.atlantis.trident.addon.AddonSource;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests that {@link AtlantisClient#start(ClientDelegate)} installs the client delegate for {@link ClientMods#client()}
 * and runs the {@code @Addon.Client} method of each addon with a client part, in load order, as that addon.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
public class ClientDelegateTest {

    public static final List<String> CALLS = Collections.synchronizedList(new ArrayList<>());

    private static final String MAIN = """
            package %1$s;

            import de.waterdu.atlantis.trident.Addon;

            @Addon
            public class Main {
                @Addon.Setup
                static void setup() {}
            }
            """;

    private static final String HUD = """
            package %1$s.client;

            import de.waterdu.atlantis.client.ClientDelegateTest;
            import de.waterdu.atlantis.client.ClientMods;
            import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
            import de.waterdu.atlantis.trident.Addon;
            import de.waterdu.atlantis.trident.AddonOwnership;
            import net.minecraft.world.InteractionResult;

            public class Hud {
                @Addon.Client
                static void client() {
                    ClientDelegateTest.CALLS.add("%1$s:" + AddonOwnership.callerAddon());
                    ClientMods.client().event(UEvent.SERVER_TICK_POST).listen(payload -> InteractionResult.PASS);
                }
            }
            """;

    private static final String SECOND_HUD = """
            package %1$s.client;

            import de.waterdu.atlantis.trident.Addon;

            public class Overlay {
                @Addon.Client
                static void client() {}
            }
            """;

    private static final String THROWING_HUD = """
            package %1$s.client;

            import de.waterdu.atlantis.client.ClientDelegateTest;
            import de.waterdu.atlantis.trident.Addon;

            public class Hud {
                @Addon.Client
                static void client() {
                    ClientDelegateTest.CALLS.add("%1$s:threw");
                    throw new IllegalStateException("broken");
                }
            }
            """;

    private static final String UNLOADABLE_HUD = """
            package %1$s.client;

            import de.waterdu.atlantis.client.ClientDelegateTest;
            import de.waterdu.atlantis.trident.Addon;

            public class Hud extends Base {
                @Addon.Client
                static void client() {
                    ClientDelegateTest.CALLS.add("%1$s:ran");
                }
            }
            """;

    private static final String BASE = """
            package %1$s.client;

            public class Base {}
            """;

    private static final String INSTANCE_HUD = """
            package %1$s.client;

            import de.waterdu.atlantis.trident.Addon;

            public class Hud {
                @Addon.Client
                void client() {}
            }
            """;

    private static final String COMPANION_HUD = """
            package a.client;

            import de.waterdu.atlantis.trident.Addon;

            public class Hud {
                @Addon.Client
                public static void client() {}

                public static final class Entry {
                    @Addon.Client
                    public void client() {}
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
     * Checks that {@link ClientMods#client()} throws before the client starts, with a message that says when it is
     * available, and gives the installed delegate after the start. A second start throws.
     */
    @Test
    void clientModsThrowsBeforeTheClientStarts() {
        assertThatThrownBy(ClientMods::client)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("ClientMods.client() is only available on a client after Atlantis' client setup.");

        var delegate = new ClientDelegate() {};
        AtlantisClient.start(delegate);

        assertThat(ClientMods.client()).isSameAs(delegate);
        assertThat(ClientMods.client().event(UEvent.SERVER_TICK_POST)).isSameAs(ListenerEvent.of(UEvent.SERVER_TICK_POST));
        assertThatThrownBy(() -> AtlantisClient.start(delegate)).isInstanceOf(IllegalStateException.class);
    }

    /**
     * Checks that the client start runs the {@code @Addon.Client} method of each addon in Trident's load order, here
     * {@code z} before {@code a} because {@code a} depends on {@code z}, as that addon, so that the listener that each
     * method adds belongs to its addon. Each addon then needs a restart to change.
     *
     * @param loader the test loader
     */
    @Test
    void clientEntryPointsRunInLoadOrderAsTheAddon(TestModLoader loader) throws IOException {
        loader.dedicatedServer(false);
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional", "depends": {"z": "*"}}
                """, ClientDelegateTest.clientAddon("a"));
        TridentTest.jar(loader, "z.jar", """
                {"id": "z", "version": "1.0.0", "client": "optional"}
                """, ClientDelegateTest.clientAddon("z"));
        TridentTest.bootstrap(loader);

        assertThat(Objects.requireNonNull(Trident.container("a")).clientEntryClass()).isEqualTo("a.client.Hud");
        assertThat(CALLS).isEmpty();

        AtlantisClient.start(new ClientDelegate() {});

        assertThat(CALLS).containsExactly("z:z", "a:a");
        assertThat(ListenerEvent.countAllOwnedBy("z")).isEqualTo(1);
        assertThat(ListenerEvent.countAllOwnedBy("a")).isEqualTo(1);
        assertThat(AddonRegistries.restartRequiredReason("a")).isEqualTo(AddonRegistries.CLIENT_PART);
        assertThat(AddonRegistries.restartRequiredReason("z")).isEqualTo(AddonRegistries.CLIENT_PART);
    }

    /**
     * Checks that the client start does not run the {@code @Addon.Client} method of an addon whose {@code client} is
     * {@code none}, logs one warning that names the addon, and leaves the addon reloadable.
     *
     * @param loader the test loader
     */
    @Test
    void aClientNoneAddonDoesNotRunItsClientMethod(TestModLoader loader) throws IOException {
        loader.dedicatedServer(false);
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0"}
                """, ClientDelegateTest.clientAddon("a"));
        TridentTest.bootstrap(loader);

        try (var log = LogCapture.atlantis()) {
            AtlantisClient.start(new ClientDelegate() {});

            var warnings = log.events(Level.WARN).stream().map(event -> event.getMessage().getFormattedMessage()).filter(message -> message.contains("@Addon.Client")).toList();
            assertThat(warnings).singleElement().satisfies(warning -> assertThat(warning).contains("a", "a.client.Hud", "none"));
        }

        assertThat(CALLS).isEmpty();
        assertThat(ListenerEvent.countAllOwnedBy("a")).isZero();
        assertThat(AddonRegistries.restartRequiredReason("a")).isNull();
    }

    /**
     * Checks that a dedicated server does not look for the {@code @Addon.Client} method, because it has no client
     * class.
     *
     * @param loader the test loader
     */
    @Test
    void aDedicatedServerHasNoClientEntryPoint(TestModLoader loader) throws IOException {
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, ClientDelegateTest.clientAddon("a"));
        TridentTest.bootstrap(loader);

        assertThat(Objects.requireNonNull(Trident.container("a")).clientEntryClass()).isNull();
    }

    /**
     * Checks that a client skips an addon with more than one {@code @Addon.Client} method, with an error that names
     * the methods.
     *
     * @param loader the test loader
     */
    @Test
    void anAddonWithTwoClientMethodsIsSkippedOnAClient(TestModLoader loader) throws IOException {
        loader.dedicatedServer(false);
        var entries = new HashMap<>(TridentTest.compile(Map.of(
                "a.Main", MAIN.formatted("a"),
                "a.client.Hud", HUD.formatted("a"),
                "a.client.Overlay", SECOND_HUD.formatted("a")
        )));
        entries.put(AddonSource.CLIENT_CLASSES, "a.client.Hud\na.client.Overlay\n".getBytes(StandardCharsets.UTF_8));
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, entries);

        try (var log = LogCapture.atlantis()) {
            TridentTest.bootstrap(loader);

            var errors = log.events(Level.ERROR).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
            assertThat(errors).anySatisfy(error -> assertThat(error).contains("more than one @Addon.Client method", "a.client.Hud.client", "a.client.Overlay.client"));
        }

        assertThat(Trident.isLoaded("a")).isFalse();
    }

    /**
     * Checks that an {@code @Addon.Client} method that throws does not stop the client part of the next addon, and
     * that its addon still needs a restart, because its method ran.
     *
     * @param loader the test loader
     */
    @Test
    void aThrowingClientPartDoesNotStopTheNextAddon(TestModLoader loader) throws IOException {
        loader.dedicatedServer(false);
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional", "depends": {"z": "*"}}
                """, ClientDelegateTest.clientAddon("a"));
        TridentTest.jar(loader, "z.jar", """
                {"id": "z", "version": "1.0.0", "client": "optional"}
                """, ClientDelegateTest.clientAddon("z", Map.of("z.client.Hud", THROWING_HUD.formatted("z"))));
        TridentTest.bootstrap(loader);

        AtlantisClient.start(new ClientDelegate() {});

        assertThat(CALLS).containsExactly("z:threw", "a:a");
        assertThat(AddonRegistries.restartRequiredReason("z")).isEqualTo(AddonRegistries.CLIENT_PART);
        assertThat(AddonRegistries.restartRequiredReason("a")).isEqualTo(AddonRegistries.CLIENT_PART);
    }

    /**
     * Checks that an addon whose client class cannot load is logged as an error, is not in the log of the started
     * client parts, and stays reloadable, because nothing of it ran.
     *
     * @param loader the test loader
     */
    @Test
    void aClientClassThatCannotLoadIsNotStarted(TestModLoader loader) throws IOException {
        loader.dedicatedServer(false);
        var entries = new HashMap<>(TridentTest.compile(Map.of(
                "a.Main", MAIN.formatted("a"),
                "a.client.Base", BASE.formatted("a"),
                "a.client.Hud", UNLOADABLE_HUD.formatted("a")
        )));
        entries.remove("a/client/Base.class");
        entries.put(AddonSource.CLIENT_CLASSES, "a.client.Hud\n".getBytes(StandardCharsets.UTF_8));
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, entries);
        TridentTest.bootstrap(loader);

        try (var log = LogCapture.atlantis()) {
            AtlantisClient.start(new ClientDelegate() {});

            var errors = log.events(Level.ERROR).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
            var infos = log.events(Level.INFO).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
            assertThat(errors).anySatisfy(error -> assertThat(error).contains("a.client.Hud", "a"));
            assertThat(infos).noneSatisfy(info -> assertThat(info).contains("Started the client part"));
        }

        assertThat(CALLS).isEmpty();
        assertThat(AddonRegistries.restartRequiredReason("a")).isNull();
    }

    /**
     * Checks that a client logs a warning for an {@code @Addon.Client} method that is not static, such as one that a
     * jar built without Atlantis' checks has, and does not take it as the client entry point.
     *
     * @param loader the test loader
     */
    @Test
    void aClientMethodThatIsNotStaticIsLogged(TestModLoader loader) throws IOException {
        loader.dedicatedServer(false);
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, ClientDelegateTest.clientAddon("a", Map.of("a.client.Hud", INSTANCE_HUD.formatted("a"))));

        try (var log = LogCapture.atlantis()) {
            TridentTest.bootstrap(loader);

            var warnings = log.events(Level.WARN).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
            assertThat(warnings).anySatisfy(warning -> assertThat(warning).contains("a.client.Hud.client", "not static"));
        }

        assertThat(Objects.requireNonNull(Trident.container("a")).clientEntryClass()).isNull();
    }

    /**
     * Checks that a client takes the static method of a class as the client entry point, without a warning, when a
     * nested class has the same annotated method as an instance method, as a Kotlin companion object with a name of its
     * own has with {@code @JvmStatic}.
     *
     * @param loader the test loader
     */
    @Test
    void aNamedCompanionObjectIsNoMistake(TestModLoader loader) throws IOException {
        loader.dedicatedServer(false);
        var entries = new HashMap<>(ClientDelegateTest.clientAddon("a", Map.of("a.client.Hud", COMPANION_HUD)));
        entries.put(AddonSource.CLIENT_CLASSES, "a.client.Hud\na.client.Hud$Entry\n".getBytes(StandardCharsets.UTF_8));
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, entries);

        try (var log = LogCapture.atlantis()) {
            TridentTest.bootstrap(loader);

            var warnings = log.events(Level.WARN).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
            assertThat(warnings).noneSatisfy(warning -> assertThat(warning).contains("not static"));
        }

        assertThat(Objects.requireNonNull(Trident.container("a")).clientEntryClass()).isEqualTo("a.client.Hud");
    }

    /**
     * Compiles an addon with a main class and the client class {@code <id>.client.Hud}, and lists the client class.
     *
     * @param id the ID of the addon, also its package
     * @return a map from each entry name to its bytes
     */
    private static Map<String, byte[]> clientAddon(String id) throws IOException {
        return ClientDelegateTest.clientAddon(id, Map.of(id + ".client.Hud", HUD.formatted(id)));
    }

    /**
     * Compiles an addon with a main class and the client classes, and lists the client classes.
     *
     * @param id the ID of the addon, also its package
     * @param clientSources the source of each client class, by binary name
     * @return a map from each entry name to its bytes
     */
    private static Map<String, byte[]> clientAddon(String id, Map<String, String> clientSources) throws IOException {
        var sources = new HashMap<>(clientSources);
        sources.put(id + ".Main", MAIN.formatted(id));
        var entries = new HashMap<>(TridentTest.compile(sources));
        entries.put(AddonSource.CLIENT_CLASSES, (String.join("\n", clientSources.keySet()) + "\n").getBytes(StandardCharsets.UTF_8));
        return entries;
    }
}
