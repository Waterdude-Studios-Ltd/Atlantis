package de.waterdu.atlantis.client.event;

import de.waterdu.atlantis.client.AtlantisClient;
import de.waterdu.atlantis.client.ClientDelegate;
import de.waterdu.atlantis.client.ClientMods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.TridentTest;
import de.waterdu.atlantis.trident.addon.AddonSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Tests the loader-neutral client events: the hooks of {@link ClientDelegate} that the loaders call, and the
 * ownership and teardown of the listeners that addons add.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
public class ClientEventsTest {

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

    private static final String HUD = """
            package a.client;

            import de.waterdu.atlantis.client.event.ClientEventsTest;
            import de.waterdu.atlantis.client.event.UClientEvent;
            import de.waterdu.atlantis.client.ClientMods;
            import de.waterdu.atlantis.trident.Addon;
            import net.minecraft.world.InteractionResult;

            public class Hud {
                @Addon.Client
                static void client() {
                    ClientMods.client().event(UClientEvent.CLIENT_TICK_POST).listen(payload -> {
                        ClientEventsTest.CALLS.add("a:tick");
                        return InteractionResult.PASS;
                    });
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
     * Checks that a logout without a login before it emits nothing, as NeoForge fires at the start of quick play and
     * when the game stops. After a login, the logout emits {@link UClientEvent#LEAVE_SERVER} once with the connection
     * and player, and a second logout emits nothing.
     */
    @Test
    void leaveServerFiresOnlyAfterJoinServer() {
        var delegate = new ClientDelegate() {};
        AtlantisClient.start(delegate);
        var events = new ArrayList<String>();
        var left = new ArrayList<LeaveServerEventPayload>();
        ClientMods.client().event(UClientEvent.JOIN_SERVER).listen(payload -> {
            events.add("join");
            return InteractionResult.PASS;
        });
        ClientMods.client().event(UClientEvent.LEAVE_SERVER).listen(payload -> {
            events.add("leave");
            left.add(payload);
            return InteractionResult.PASS;
        });

        delegate.onLeaveServer(null, null);

        assertThat(events).isEmpty();

        var connection = mock(ClientPacketListener.class);
        var player = mock(LocalPlayer.class);
        delegate.onJoinServer(connection, player);
        delegate.onLeaveServer(connection, player);
        delegate.onLeaveServer(null, null);

        assertThat(events).containsExactly("join", "leave");
        assertThat(left).singleElement().satisfies(payload -> {
            assertThat(payload.connection()).isSameAs(connection);
            assertThat(payload.player()).isSameAs(player);
        });
    }

    /**
     * Checks the fallback for a login on a new connection while another is still joined: it first emits
     * {@link UClientEvent#LEAVE_SERVER} for the old connection and then {@link UClientEvent#JOIN_SERVER} for the new
     * one. A reconfiguration does not use this path, because it leaves at the configuration start.
     */
    @Test
    void aSecondJoinLeavesTheFirstConnection() {
        var delegate = new ClientDelegate() {};
        var events = new ArrayList<String>();
        var first = mock(ClientPacketListener.class);
        var second = mock(ClientPacketListener.class);
        ListenerEvent.of(UClientEvent.JOIN_SERVER).listen(payload -> {
            events.add("join " + (payload.connection() == first ? "first" : "second"));
            return InteractionResult.PASS;
        });
        ListenerEvent.of(UClientEvent.LEAVE_SERVER).listen(payload -> {
            events.add("leave " + (payload.connection() == first ? "first" : "second"));
            return InteractionResult.PASS;
        });

        delegate.onJoinServer(first, mock(LocalPlayer.class));
        delegate.onJoinServer(second, mock(LocalPlayer.class));
        delegate.onLeaveServer(first, null);
        delegate.onLeaveServer(second, null);

        assertThat(events).containsExactly("join first", "leave first", "join second", "leave second");
    }

    /**
     * Checks the order at a reconfiguration: the configuration start emits {@link UClientEvent#LEAVE_SERVER} with the
     * old connection and the old player, and the login of the new connection then emits only
     * {@link UClientEvent#JOIN_SERVER}, without a second leave. A second configuration start for the same connection
     * emits nothing.
     */
    @Test
    void aReconfigurationLeavesAtTheConfigurationStart() {
        var delegate = new ClientDelegate() {};
        var events = new ArrayList<String>();
        var left = new ArrayList<LeaveServerEventPayload>();
        var first = mock(ClientPacketListener.class);
        var second = mock(ClientPacketListener.class);
        var oldPlayer = mock(LocalPlayer.class);
        var newPlayer = mock(LocalPlayer.class);
        ListenerEvent.of(UClientEvent.JOIN_SERVER).listen(payload -> {
            events.add("join " + (payload.connection() == first ? "first" : "second"));
            return InteractionResult.PASS;
        });
        ListenerEvent.of(UClientEvent.LEAVE_SERVER).listen(payload -> {
            events.add("leave " + (payload.connection() == first ? "first" : "second"));
            left.add(payload);
            return InteractionResult.PASS;
        });

        delegate.onJoinServer(first, oldPlayer);
        delegate.onConfigurationStart(first, oldPlayer);
        delegate.onConfigurationStart(first, null);
        delegate.onJoinServer(second, newPlayer);

        assertThat(events).containsExactly("join first", "leave first", "join second");
        assertThat(left).singleElement().satisfies(payload -> {
            assertThat(payload.connection()).isSameAs(first);
            assertThat(payload.player()).isSameAs(oldPlayer);
        });
    }

    /**
     * Checks a reconfiguration when another mod replaced the method that calls the configuration start hook: the clear
     * of the client level emits {@link UClientEvent#LEAVE_SERVER} with the old connection and player, before the next
     * join, and one warning is logged for two reconfigurations. After a configuration start, the clear emits nothing
     * and logs nothing.
     */
    @Test
    void aClearedLevelLeavesWithoutTheConfigurationStart() {
        var delegate = new ClientDelegate() {};
        var left = new ArrayList<LeaveServerEventPayload>();
        var connection = mock(ClientPacketListener.class);
        var player = mock(LocalPlayer.class);
        ListenerEvent.of(UClientEvent.LEAVE_SERVER).listen(payload -> {
            left.add(payload);
            return InteractionResult.PASS;
        });

        try (var log = LogCapture.atlantis()) {
            delegate.onJoinServer(connection, player);
            delegate.onConfigurationStart(connection, player);
            delegate.onClearClientLevel(player);

            assertThat(left).hasSize(1);
            assertThat(log.events(Level.WARN)).isEmpty();

            for (var i = 0; i < 2; i++) {
                delegate.onJoinServer(connection, player);
                delegate.onClearClientLevel(player);
            }

            assertThat(left).hasSize(3).allSatisfy(payload -> {
                assertThat(payload.connection()).isSameAs(connection);
                assertThat(payload.player()).isSameAs(player);
            });
            assertThat(log.events(Level.WARN)).singleElement().satisfies(event -> assertThat(event.getMessage().getFormattedMessage()).contains("handleConfigurationStart"));
        }
    }

    /**
     * Checks that a listener of {@link UClientEvent#SCREEN_OPEN} can replace the screen that opens, that a later
     * listener sees the new screen, and that a listener that returns a result other than
     * {@link InteractionResult#PASS} cancels the opening and stops the listeners after it.
     */
    @Test
    void screenOpenCanReplaceAndCancel() {
        var delegate = new ClientDelegate() {};
        var current = ClientEventsTest.screen("current");
        var requested = ClientEventsTest.screen("requested");
        var replacement = ClientEventsTest.screen("replacement");
        var seen = new ArrayList<Screen>();
        ListenerEvent.of(UClientEvent.SCREEN_OPEN).listen(UEvent.Priority.HIGH, payload -> {
            if (payload.next() == requested) {
                payload.setNext(replacement);
            }
            return InteractionResult.PASS;
        });
        ListenerEvent.of(UClientEvent.SCREEN_OPEN).listen(payload -> {
            seen.add(payload.next());
            return payload.current() == null ? InteractionResult.PASS : InteractionResult.FAIL;
        });
        ListenerEvent.of(UClientEvent.SCREEN_OPEN).listen(UEvent.Priority.LOW, payload -> {
            seen.add(payload.current());
            return InteractionResult.PASS;
        });

        var opened = delegate.onScreenOpening(null, requested);

        assertThat(opened.cancelled()).isFalse();
        assertThat(opened.current()).isNull();
        assertThat(opened.next()).isSameAs(replacement);
        assertThat(seen).containsExactly(replacement, null);

        seen.clear();
        var cancelled = delegate.onScreenOpening(current, requested);

        assertThat(cancelled.cancelled()).isTrue();
        assertThat(seen).containsExactly(replacement);
    }

    /**
     * Checks that a client event listener that an addon adds from its {@code @Addon.Client} method belongs to the
     * addon, and that the teardown of the addon removes it, through the same {@link ListenerEvent} ownership as the
     * other events.
     *
     * @param loader the test loader
     */
    @Test
    void listenersOfATornDownAddonAreRemoved(TestModLoader loader) throws IOException {
        loader.dedicatedServer(false);
        var entries = new HashMap<>(TridentTest.compile(Map.of("a.Main", MAIN, "a.client.Hud", HUD)));
        entries.put(AddonSource.CLIENT_CLASSES, "a.client.Hud\n".getBytes(StandardCharsets.UTF_8));
        TridentTest.jar(loader, "a.jar", """
                {"id": "a", "version": "1.0.0", "client": "optional"}
                """, entries);
        TridentTest.bootstrap(loader);
        var delegate = new ClientDelegate() {};
        AtlantisClient.start(delegate);
        var minecraft = mock(Minecraft.class);

        delegate.onClientTickPost(minecraft);

        assertThat(CALLS).containsExactly("a:tick");
        assertThat(ListenerEvent.of(UClientEvent.CLIENT_TICK_POST).countOwnedBy("a")).isEqualTo(1);

        AddonContext.of("a").teardown();
        delegate.onClientTickPost(minecraft);

        assertThat(CALLS).containsExactly("a:tick");
        assertThat(ListenerEvent.countAllOwnedBy("a")).isZero();
    }

    /**
     * Creates a screen with a title, without a client.
     *
     * @param title the title of the screen
     * @return the screen
     */
    private static Screen screen(String title) {
        return new GenericMessageScreen(Component.literal(title));
    }
}
