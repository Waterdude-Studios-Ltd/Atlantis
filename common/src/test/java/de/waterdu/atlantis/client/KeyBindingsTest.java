package de.waterdu.atlantis.client;

import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonSource;
import de.waterdu.atlantis.trident.TridentTest;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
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

            import de.waterdu.atlantis.client.KeyBindings;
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

            import de.waterdu.atlantis.client.KeyBindingsTest;
            import de.waterdu.atlantis.client.KeyBindings;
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

            import de.waterdu.atlantis.client.KeyBindingsTest;
            import de.waterdu.atlantis.client.KeyBindings;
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

    private static final String PRESSED_BINDING = """
            package a.client;

            import de.waterdu.atlantis.client.KeyBindingsTest;
            import de.waterdu.atlantis.client.KeyBindings;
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
