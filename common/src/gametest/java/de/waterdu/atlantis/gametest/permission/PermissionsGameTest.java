package de.waterdu.atlantis.gametest.permission;

import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.PermissionRegistry;
import de.waterdu.atlantis.permission.Permissions;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;

/**
 * Checks permission nodes through the loader. No permission mod runs in the GameTest server, so each node has the value
 * of its default. Nodes in the {@code atlantis_test} namespace are not registered on NeoForge, so they also check the
 * path for nodes that the {@code PermissionAPI} does not know.
 */
public final class PermissionsGameTest {

    private static final String NODE = "atlantis_test.node";

    /**
     * Prevents instantiation.
     */
    private PermissionsGameTest() {}

    /**
     * Checks that a player who is not an operator has only the nodes that everyone has by default.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest
    public static void playersHaveTheDefaultsForEveryone(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);

        helper.assertFalse(Permissions.isOperator(player), "isOperator");
        helper.assertTrue(Permissions.check(player, NODE, PermissionDefault.ALL), "ALL");
        helper.assertFalse(Permissions.check(player, NODE, PermissionDefault.MODERATOR), "MODERATOR");
        helper.assertFalse(Permissions.check(player, NODE, PermissionDefault.NONE), "NONE");
        helper.assertTrue(player.hasPermission(NODE, PermissionDefault.ALL), "PermissionsExt ALL");
        helper.assertFalse(player.hasPermission(NODE, PermissionDefault.GAMEMASTER), "PermissionsExt GAMEMASTER");
        helper.succeed();
    }

    /**
     * Checks that an operator of level 4 has the nodes of every operator level, but not a node that nobody has by
     * default.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest
    public static void operatorsHaveTheOperatorDefaults(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        op(helper, player, true);
        try {
            helper.assertTrue(Permissions.isOperator(player), "isOperator");
            helper.assertTrue(Permissions.check(player, NODE, PermissionDefault.GAMEMASTER), "GAMEMASTER");
            helper.assertTrue(Permissions.check(player, NODE, PermissionDefault.OWNER), "OWNER");
            helper.assertFalse(Permissions.check(player, NODE, PermissionDefault.NONE), "NONE");
        } finally {
            op(helper, player, false);
        }

        helper.succeed();
    }

    /**
     * Checks that the loader read the permission manifest of Atlantis, so that its nodes are known with their defaults,
     * and that a check without a default uses the known default.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest
    public static void atlantisNodesAreKnown(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);

        helper.assertValueEqual(Permissions.fallback("atlantis.command"), PermissionDefault.ALL, "default of atlantis.command");
        helper.assertValueEqual(Permissions.fallback("atlantis.command.reload"), PermissionDefault.GAMEMASTER, "default of atlantis.command.reload");
        helper.assertValueEqual(Permissions.fallback("atlantis.trident.manage"), PermissionDefault.OWNER, "default of atlantis.trident.manage");
        var node = PermissionRegistry.find("atlantis.level.manage");
        helper.assertTrue(node != null && node.owners().contains("atlantis"), "owner of atlantis.level.manage");
        helper.assertTrue(Permissions.hasPermission(player, "atlantis.command"), "atlantis.command for a player");
        helper.assertFalse(Permissions.hasPermission(player, "atlantis.command.reload"), "atlantis.command.reload for a player");
        helper.succeed();
    }

    /**
     * Checks that a declared node is known with its default, and that a check without a default uses it.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest
    public static void declaredNodesAreKnown(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        var node = "atlantis_test.declared";
        try {
            helper.assertTrue(Permissions.declare(node, PermissionDefault.ALL), "declare");
            helper.assertFalse(Permissions.declare("Not A Node", PermissionDefault.ALL), "declare an invalid node");
            helper.assertValueEqual(Permissions.fallback(node), PermissionDefault.ALL, "declared default");
            helper.assertTrue(player.hasPermission(node), "declared node for a player");
        } finally {
            PermissionRegistry.remove(PermissionRegistry.DECLARED);
        }

        helper.succeed();
    }

    /**
     * Checks the permissions of a player command source, of the console and of a function. The console has every
     * permission, also one that nobody has by default. A function runs as the server with a lower permission level, so
     * the default decides.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest
    public static void commandSourcePermissions(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var player = GameTestPlayers.mock(helper);
        var playerSource = player.createCommandSourceStack();
        var console = server.createCommandSourceStack();

        helper.assertTrue(playerSource.hasPermission(NODE, PermissionDefault.ALL), "player source ALL");
        helper.assertFalse(playerSource.hasPermission(NODE, PermissionDefault.GAMEMASTER), "player source GAMEMASTER");
        helper.assertTrue(console.hasPermission(NODE, PermissionDefault.NONE), "console NONE");
        helper.assertTrue(Permissions.check(server, NODE, PermissionDefault.NONE), "server NONE");

        var function = console.withPermission(2);
        helper.assertTrue(function.hasPermission(NODE, PermissionDefault.GAMEMASTER), "function GAMEMASTER");
        helper.assertFalse(function.hasPermission(NODE, PermissionDefault.OWNER), "function OWNER");
        helper.assertFalse(function.hasPermission(NODE, PermissionDefault.NONE), "function NONE");
        helper.succeed();
    }

    /**
     * Checks that a source has only its own permission level when {@link CommandSourceStack#hasPermission(int)} gives it
     * every level, as Arclight does for command blocks and functions while a {@code requires} runs.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest
    public static void aSourceHasOnlyItsOwnLevel(GameTestHelper helper) {
        var level = helper.getLevel();
        for (var source : List.of(CommandSource.NULL, level.getServer())) {
            var hooked = new CommandSourceStack(source, Vec3.ZERO, Vec2.ZERO, level, 2, "hooked", Component.literal("hooked"), level.getServer(), null) {

                /**
                 * @param permissionLevel the permission level
                 * @return {@code true} for each level, as Arclight's hook gives for the sender of a command block
                 */
                @Override
                public boolean hasPermission(int permissionLevel) {
                    return true;
                }
            };

            for (var fallback : PermissionDefault.values()) {
                helper.assertValueEqual(Permissions.check(hooked, NODE, fallback), fallback.test(2), fallback + " for a source of level 2");
            }
        }

        helper.succeed();
    }

    /**
     * Checks that an offline check of a player who never joined uses the default for a player without operator level.
     *
     * @param helper the GameTest helper
     */
    @AtlantisGameTest
    public static void offlineChecksUseTheDefault(GameTestHelper helper) {
        var uuid = UUID.randomUUID();
        var everyone = Permissions.checkOffline(uuid, NODE, PermissionDefault.ALL);
        var operators = Permissions.checkOffline(uuid, NODE, PermissionDefault.GAMEMASTER);

        helper.succeedWhen(() -> {
            helper.assertTrue(everyone.isDone() && operators.isDone(), "the offline checks did not complete");
            helper.assertValueEqual(everyone.join(), Boolean.TRUE, "ALL");
            helper.assertValueEqual(operators.join(), Boolean.FALSE, "GAMEMASTER");
        });
    }

    /**
     * Adds the player to or removes the player from the operator list of the server.
     *
     * @param helper the GameTest helper
     * @param player the player to change
     * @param op {@code true} to make the player an operator, {@code false} to remove the operator status
     */
    private static void op(GameTestHelper helper, ServerPlayer player, boolean op) {
        var list = helper.getLevel().getServer().getPlayerList();
        if (op) {
            GameTestPlayers.op(player);
        } else {
            list.deop(player.getGameProfile());
        }
    }
}
