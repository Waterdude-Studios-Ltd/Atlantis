package de.waterdu.atlantis.gametest.event;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.entity.PersistentDataHolder;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests the {@link UEvent#LOG_IN} and {@link UEvent#LOG_OUT} events.
 */
public final class PlayerConnectionGameTest {

    private static final Set<Player> LOGGED_IN = ConcurrentHashMap.newKeySet();
    private static final Set<Player> LOGGED_OUT = ConcurrentHashMap.newKeySet();
    private static final Set<Player> PLACED_AT_LOGIN = ConcurrentHashMap.newKeySet();
    private static final Set<Player> IN_LEVEL_AT_LOGOUT = ConcurrentHashMap.newKeySet();
    private static boolean listening = false;

    /**
     * Prevents instantiation.
     */
    private PlayerConnectionGameTest() {}

    /**
     * Checks that the log in event fires when a player joins, and that the log out event does not.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void loginFiresWhenAPlayerJoins(GameTestHelper helper) {
        listen();

        var player = GameTestPlayers.mock(helper);

        helper.assertTrue(LOGGED_IN.contains(player), "LOG_IN did not fire");
        helper.assertFalse(LOGGED_OUT.contains(player), "LOG_OUT fired on join");
        helper.succeed();
    }

    /**
     * Checks that the log out event fires when a player disconnects and that the server removes the player from its
     * player list.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void logoutFiresWhenAPlayerDisconnects(GameTestHelper helper) {
        listen();
        var player = GameTestPlayers.mock(helper);

        var connection = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
        connection.disconnect(Component.literal("GameTest"));
        connection.handleDisconnection();

        helper.assertTrue(LOGGED_OUT.contains(player), "LOG_OUT did not fire");
        helper.assertTrue(helper.getLevel().getServer().getPlayerList().getPlayer(player.getUUID()) == null, "player is still listed");
        helper.succeed();
    }

    /**
     * Checks that the log in event fires on the server thread when the player is in the player list and in its level.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void loginFiresWhenThePlayerIsPlaced(GameTestHelper helper) {
        listen();

        var player = GameTestPlayers.mock(helper);

        helper.assertTrue(PLACED_AT_LOGIN.contains(player), "LOG_IN fired before the player was placed, or not on the server thread");
        helper.succeed();
    }

    /**
     * Checks that the log out event fires on the server thread while the player is still in its level, and fires once.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void logoutFiresOnceWhileThePlayerIsInItsLevel(GameTestHelper helper) {
        listen();
        var player = GameTestPlayers.mock(helper);
        var logouts = new AtomicInteger();
        Mods.modLoader().event(UEvent.LOG_OUT).listen(payload -> {
            if (payload.player() == player) {
                logouts.incrementAndGet();
            }
            return InteractionResult.PASS;
        });

        var connection = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
        connection.disconnect(Component.literal("GameTest"));
        connection.handleDisconnection();
        connection.handleDisconnection();

        helper.assertTrue(IN_LEVEL_AT_LOGOUT.contains(player), "LOG_OUT fired after the player left its level, or not on the server thread");
        helper.assertTrue(logouts.get() == 1, "LOG_OUT fired " + logouts.get() + " times");
        helper.succeed();
    }

    /**
     * Listens for the log in and log out events and records their players. Calls after the first do nothing.
     */
    private static synchronized void listen() {
        if (listening) {
            return;
        }

        listening = true;
        Mods.modLoader().event(UEvent.LOG_IN).listen(payload -> {
            var player = payload.player();
            var server = player.getServer();
            if (server != null && server.isSameThread() && server.getPlayerList().getPlayer(player.getUUID()) == player
                    && player.level().getPlayerByUUID(player.getUUID()) == player) {
                PLACED_AT_LOGIN.add(player);
            }

            LOGGED_IN.add(player);
            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.LOG_OUT).listen(payload -> {
            var player = payload.player();
            var server = player.getServer();
            if (server != null && server.isSameThread() && player.level().getPlayerByUUID(player.getUUID()) == player) {
                IN_LEVEL_AT_LOGOUT.add(player);
            }

            LOGGED_OUT.add(player);
            return InteractionResult.PASS;
        });
    }

    /**
     * Checks that a joining player fires ENTITY_JOIN_LEVEL, on both loaders.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void playersFireEntityJoinLevel(GameTestHelper helper) {
        var joined = ConcurrentHashMap.<Player>newKeySet();
        Mods.modLoader().event(UEvent.ENTITY_JOIN_LEVEL).listen(payload -> {
            if (payload.entity() instanceof Player player) {
                joined.add(player);
            }
            return InteractionResult.PASS;
        });

        var player = GameTestPlayers.mock(helper);

        helper.assertTrue(joined.contains(player), "ENTITY_JOIN_LEVEL did not fire for the player");
        helper.succeed();
    }

    /**
     * Checks that the Atlantis persistent data of a player is copied to the new player object of a respawn.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void persistentDataSurvivesARespawn(GameTestHelper helper) {
        var old = GameTestPlayers.mock(helper);
        var respawned = GameTestPlayers.mock(helper);
        ((PersistentDataHolder) old).atlantis$persistentData().putInt("atlantis_test", 7);

        respawned.restoreFrom(old, false);

        helper.assertValueEqual(((PersistentDataHolder) respawned).atlantis$persistentData().getInt("atlantis_test"), 7, "persistent value after the respawn");
        helper.succeed();
    }
}
