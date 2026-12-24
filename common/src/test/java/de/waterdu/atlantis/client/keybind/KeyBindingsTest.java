package de.waterdu.atlantis.client.keybind;

import de.waterdu.atlantis.client.AtlantisClient;
import de.waterdu.atlantis.client.ClientDelegate;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.TridentTest;
import de.waterdu.atlantis.trident.addon.AddonSource;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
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
import static org.mockito.Mockito.mock;

/**
 * Tests the key bindings of addons: {@link KeyBindings#register(String, int)} records a binding for the calling addon
 * only in the {@code @Addon.Client} method, refuses a late or a duplicate registration with a clear message, and the
 * {@link KeyBinding#onPress} listeners belong to the addon and go away at its teardown.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
public class KeyBindingsTest {

    public static final List<String> CALLS = Collections.synchronizedList(new ArrayList<>());

    private static final String MAIN = """
            package a;

            import de.waterdu.atlantis.trident.Addon;

            @Addon
            public class Main {
                @Addon.Setup
                static void setup() {}
            }
            """;

    private static final String TWO_BINDINGS = """
            package a.client;

            import de.waterdu.atlantis.client.keybind.KeyBindings;
            import de.waterdu.atlantis.trident.Addon;

            public class Keys {
                @Addon.Client
                static void client() {
                    KeyBindings.register("open_menu", 75);
                    KeyBindings.register("zoom", 90, "key.categories.misc");
                }
            }
            """;

    private static final String LATE_BINDING = """
            package a.client;

            import de.waterdu.atlantis.client.keybind.KeyBindingsTest;
            import de.waterdu.atlantis.client.keybind.KeyBindings;
            import de.waterdu.atlantis.client.event.UClientEvent;
            import de.waterdu.atlantis.client.ClientMods;
            import de.waterdu.atlantis.trident.Addon;
            import net.minecraft.world.InteractionResult;

            public class Keys {
                @Addon.Client
                static void client() {
                    ClientMods.client().event(UClientEvent.CLIENT_TICK_POST).listen(payload -> {
                        try {
                            KeyBindings.register("late", 76);
                            KeyBindingsTest.CALLS.add("registered");
                        } catch (IllegalStateException e) {
                            KeyBindingsTest.CALLS.add(e.getMessage());
                        }

                        return InteractionResult.PASS;
                    });
                }
            }
            """;

    private static final String DUPLICATE_BINDING = """
            package a.client;

            import de.waterdu.atlantis.client.keybind.KeyBindingsTest;
            import de.waterdu.atlantis.client.keybind.KeyBindings;
            import de.waterdu.atlantis.trident.Addon;

            public class Keys {
                @Addon.Client
                static void client() {
                    KeyBindings.register("open_menu", 75);
                    try {
                        KeyBindings.register("open_menu", 76);
                        KeyBindingsTest.CALLS.add("registered");
                    } catch (IllegalStateException e) {
                        KeyBindingsTest.CALLS.add(e.getMessage());
                    }
                }
            }
            """;

    private static final String INVALID_BINDINGS = """
            package a.client;

            import de.waterdu.atlantis.client.keybind.KeyBindingsTest;
            import de.waterdu.atlantis.client.keybind.KeyBindings;
            import de.waterdu.atlantis.trident.Addon;

            public class Keys {
                @Addon.Client
                static void client() {
                    tryRegister("Open Menu", "key.categories.misc");
                    tryRegister("1st", "key.categories.misc");
                    tryRegister("", "key.categories.misc");
                    tryRegister("zoom", " ");
                }

                private static void tryRegister(String name, String category) {
                    try {
                        KeyBindings.register(name, 75, category);
                        KeyBindingsTest.CALLS.add("registered");
                    } catch (IllegalStateException e) {
                        KeyBindingsTest.CALLS.add(e.getMessage());
                    }
                }
            }
            """;

    private static final String FOREIGN_BINDINGS = """
            package a.client;

            import de.waterdu.atlantis.client.keybind.KeyBindingsTest;
            import de.waterdu.atlantis.client.keybind.KeyBindings;
            import de.waterdu.atlantis.trident.Addon;
            import de.waterdu.atlantis.trident.AddonOwnership;

            public class Keys {
                @Addon.Client
                static void client() throws InterruptedException {
                    KeyBindings.register("own", 75);
                    AddonOwnership.runAs("b", () -> tryRegister("other"));
                    var thread = new Thread(() -> AddonOwnership.runAs("a", () -> tryRegister("thread")));
                    thread.start();
                    thread.join();
                }

                private static void tryRegister(String name) {
                    try {
                        KeyBindings.register(name, 76);
                        KeyBindingsTest.CALLS.add("registered");
                    } catch (IllegalStateException e) {
                        KeyBindingsTest.CALLS.add(e.getMessage());
                    }
                }
            }
            """;

    private static final String PRESSED_BINDING = """
            package a.client;

            import de.waterdu.atlantis.client.keybind.KeyBindingsTest;
            import de.waterdu.atlantis.client.keybind.KeyBindings;
            import de.waterdu.atlantis.trident.Addon;

            public class Keys {
                @Addon.Client
                static void client() {
                    KeyBindings.register("open_menu", 313).onPress(payload -> KeyBindingsTest.CALLS.add("a:" + payload.binding().mappingName()));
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
     * Checks that the bindings that an addon registers in its {@code @Addon.Client} method belong to the addon, have
     * the mapping name {@code key.<addon id>.<name>}, the category {@code key.categories.<addon id>} or the chosen
     * one, and the event {@code <addon id>:key/<name>}, and that the client delegate gets each of them.
     *
     * @param loader the test loader
     */
    @Test
    void aBindingRegisteredInTheWindowIsRecordedForTheAddon(TestModLoader loader) throws IOException {
        var delegate = KeyBindingsTest.loadAndStart(loader, TWO_BINDINGS, false);

        var bindings = KeyBindings.of("a");
        assertThat(bindings).extracting(KeyBinding::mappingName).containsExactly("key.a.open_menu", "key.a.zoom");
        assertThat(bindings).extracting(KeyBinding::category).containsExactly("key.categories.a", "key.categories.misc");
        assertThat(bindings).extracting(KeyBinding::defaultKey).containsExactly(75, 90);
        assertThat(bindings).extracting(KeyBinding::addonId).containsOnly("a");
        assertThat(bindings.getFirst().name()).isEqualTo("open_menu");
        assertThat(bindings.getFirst().event()).isEqualTo(Key.of("a", "key/open_menu"));
        assertThat(delegate.registered).containsExactlyElementsOf(bindings);
        assertThat(KeyBindings.of("b")).isEmpty();
    }

    /**
     * Checks that a registration after the client start, here from a tick listener of the addon, fails at once with
     * a message that names the addon, the mapping name and where to register, and that nothing is recorded.
     *
     * @param loader the test loader
     */
    @Test
    void aLateRegistrationFails(TestModLoader loader) throws IOException {
        var delegate = KeyBindingsTest.loadAndStart(loader, LATE_BINDING, false);

        delegate.onClientTickPost(mock(Minecraft.class));

        assertThat(CALLS).singleElement().isEqualTo("Addon a cannot register the key binding key.a.late now. Register key bindings only in the @Addon.Client method of the addon.");
        assertThat(KeyBindings.of("a")).isEmpty();
        assertThat(delegate.registered).isEmpty();
    }

    /**
     * Checks that a second binding with the same name of the same addon fails with a message that names the addon and
     * the mapping name, and that only the first binding is recorded.
     *
     * @param loader the test loader
     */
    @Test
    void aDuplicateNameFails(TestModLoader loader) throws IOException {
        var delegate = KeyBindingsTest.loadAndStart(loader, DUPLICATE_BINDING, false);

        assertThat(CALLS).singleElement().isEqualTo("Addon a already registered the key binding key.a.open_menu.");
        assertThat(KeyBindings.of("a")).extracting(KeyBinding::defaultKey).containsExactly(75);
        assertThat(delegate.registered).hasSize(1);
    }

    /**
     * Checks that a name with other characters than lowercase letters, digits and underscores, or that starts with
     * another character than a letter, and a blank category fail with a message that names the addon and the binding.
     *
     * @param loader the test loader
     */
    @Test
    void anInvalidNameAndABlankCategoryFail(TestModLoader loader) throws IOException {
        KeyBindingsTest.loadAndStart(loader, INVALID_BINDINGS, false);

        assertThat(CALLS).containsExactly(
                "Addon a cannot register the key binding \"Open Menu\": use only lowercase letters, digits and underscores, and start with a letter.",
                "Addon a cannot register the key binding \"1st\": use only lowercase letters, digits and underscores, and start with a letter.",
                "Addon a cannot register the key binding \"\": use only lowercase letters, digits and underscores, and start with a letter.",
                "Addon a cannot register the key binding key.a.zoom with a blank category."
        );
        assertThat(KeyBindings.of("a")).isEmpty();
    }

    /**
     * Checks that a registration without a calling addon fails with a message that names the binding.
     */
    @Test
    void aRegistrationWithoutAnAddonFails() {
        assertThatThrownBy(() -> KeyBindings.register("open_menu", 75))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Only an addon can register a key binding, in its @Addon.Client method. The key binding open_menu has no addon.");
    }

    /**
     * Checks that a registration before the client started, here as an addon but outside an {@code @Addon.Client}
     * method, fails with the message of a late registration.
     */
    @Test
    void aRegistrationBeforeTheClientStartsFails() {
        assertThatThrownBy(() -> AddonOwnership.runAs("a", () -> KeyBindings.register("early", 75)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Addon a cannot register the key binding key.a.early now. Register key bindings only in the @Addon.Client method of the addon.");
        assertThat(KeyBindings.of("a")).isEmpty();
    }

    /**
     * Checks that while the {@code @Addon.Client} method of an addon runs, another addon and another thread of the same
     * addon cannot register a binding.
     *
     * @param loader the test loader
     */
    @Test
    void onlyTheRunningEntryPointRegisters(TestModLoader loader) throws IOException {
        KeyBindingsTest.loadAndStart(loader, FOREIGN_BINDINGS, false);

        assertThat(CALLS).containsExactly(
                "Addon b cannot register the key binding key.b.other now. Register key bindings only in the @Addon.Client method of the addon.",
                "Addon a cannot register the key binding key.a.thread now. Register key bindings only in the @Addon.Client method of the addon."
        );
        assertThat(KeyBindings.of("a")).extracting(KeyBinding::name).containsExactly("own");
        assertThat(KeyBindings.of("b")).isEmpty();
    }

    /**
     * Checks that a mapping that fails to register, or that exists already, is logged with its addon, and that the
     * mappings after it still register.
     */
    @Test
    void aFailedMappingDoesNotStopTheOthers() {
        var broken = new KeyBinding("a", "broken", 301, "key.categories.a");
        var twice = new KeyBinding("b", "twice", 302, "key.categories.b");
        var good = new KeyBinding("c", "good", 303, "key.categories.c");
        twice.createMapping();
        var registered = new ArrayList<String>();

        try (var log = LogCapture.atlantis()) {
            KeyBindings.createMappings(List.of(broken, twice, good), mapping -> {
                if (mapping.getName().equals("key.a.broken")) {
                    throw new IllegalArgumentException("refused");
                }

                registered.add(mapping.getName());
            });

            var errors = log.events(Level.ERROR).stream().map(event -> event.getMessage().getFormattedMessage()).toList();
            assertThat(errors).hasSize(2);
            assertThat(errors.getFirst()).contains("key.a.broken", "addon a");
            assertThat(errors.getLast()).contains("key.b.twice", "addon b");
        }

        assertThat(registered).containsExactly("key.c.good");
        assertThat(good.mapping()).isNotNull();
    }

    /**
     * Checks that a press of the mapping fires the {@link KeyBinding#onPress} listener once per click at the end of
     * the client tick, that the listener belongs to the addon, and that the teardown of the addon removes it, while
     * the mapping stays.
     *
     * @param loader the test loader
     */
    @Test
    void onPressListenersAreOwnedAndTornDown(TestModLoader loader) throws IOException {
        var delegate = KeyBindingsTest.loadAndStart(loader, PRESSED_BINDING, true);
        var binding = KeyBindings.of("a").getFirst();
        var mapping = Objects.requireNonNull(binding.mapping());
        var minecraft = mock(Minecraft.class);

        KeyMapping.click(mapping.getDefaultKey());
        KeyMapping.click(mapping.getDefaultKey());
        delegate.onClientTickPost(minecraft);
        delegate.onClientTickPost(minecraft);

        assertThat(CALLS).containsExactly("a:key.a.open_menu", "a:key.a.open_menu");
        assertThat(ListenerEvent.of(binding.event()).countOwnedBy("a")).isEqualTo(1);

        AddonContext.of("a").teardown();
        KeyMapping.click(mapping.getDefaultKey());
        delegate.onClientTickPost(minecraft);

        assertThat(CALLS).hasSize(2);
        assertThat(ListenerEvent.countAllOwnedBy("a")).isZero();
        assertThat(KeyBindings.of("a")).containsExactly(binding);
    }

    /**
     * Checks that a client delegate that cannot register key bindings refuses each one with a message that names the
     * addon and the binding.
     */
    @Test
    void theDefaultDelegateRefusesWithTheAddon() {
        var binding = new KeyBinding("a", "open_menu", 75, "key.categories.a");

        assertThatThrownBy(() -> new ClientDelegate() {}.registerKeyMapping(binding))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Addon a cannot register the key binding key.a.open_menu: this client cannot register key bindings.");
    }

    /**
     * Loads the addon {@code a} with a main class and the client class {@code a.client.Keys} on a client, and starts
     * the client with a {@link RecordingDelegate}.
     *
     * @param loader the test loader
     * @param keys the source of the client class
     * @param createMappings whether the delegate creates the mapping of each binding
     * @return the delegate
     */
    private static RecordingDelegate loadAndStart(TestModLoader loader, String keys, boolean createMappings) throws IOException {
        loader.dedicatedServer(false);
        var entries = new HashMap<>(TridentTest.compile(Map.of("a.Main", MAIN, "a.client.Keys", keys)));
        entries.put(AddonSource.CLIENT_CLASSES, "a.client.Keys\n".getBytes(StandardCharsets.UTF_8));
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, entries);
        TridentTest.bootstrap(loader);
        var delegate = new RecordingDelegate(createMappings);
        AtlantisClient.start(delegate);
        return delegate;
    }

    /**
     * A client delegate that records the bindings that it gets, and creates their mappings if asked.
     */
    private static final class RecordingDelegate implements ClientDelegate {

        private final List<KeyBinding> registered = new ArrayList<>();
        private final boolean createMappings;

        /**
         * Creates the delegate.
         *
         * @param createMappings whether to create the mapping of each binding
         */
        private RecordingDelegate(boolean createMappings) {
            this.createMappings = createMappings;
        }

        /**
         * Records the binding, and creates its mapping if asked.
         *
         * @param binding the key binding
         */
        @Override
        public void registerKeyMapping(KeyBinding binding) {
            this.registered.add(binding);
            if (this.createMappings) {
                binding.createMapping();
            }
        }
    }
}
