package de.waterdu.atlantis.gametest.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestConnections;
import de.waterdu.atlantis.gametest.GameTestPlayers;
import de.waterdu.atlantis.mod.impl.common.battle.BattleEnds;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.ui.api.page.PageRegistry;
import de.waterdu.atlantis.util.server.CommandRegistration;
import de.waterdu.atlantis.util.server.CommandRegistry;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Tests the {@code /atlantis} command and its subcommands.
 */
public final class AtlantisCommandGameTest {

    private static final List<String> SUBCOMMANDS = List.of("mods", "reload", "permissions", "logpages", "schematics", "decorate", "testpage", "levelinfo", "goto", "trident", "level");
    private static final List<String> PLAYER_SUBCOMMANDS = List.of("prompt");
    private static final List<String> OWNER_SUBCOMMANDS = List.of("trident", "level");
    private static final int GAMEMASTER_LEVEL = 2;
    private static final String SOURCE_COMMAND = "atlantis_test_command_source";
    private static final List<String> SEEN_SOURCES = new ArrayList<>();

    /**
     * Prevents instantiation.
     */
    private AtlantisCommandGameTest() {}

    /**
     * Checks that {@code /atlantis}, all of its subcommands and the {@code schematics} subcommands are registered.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void commandTreeIsRegistered(GameTestHelper helper) {
        var root = helper.getLevel().getServer().getCommands().getDispatcher().getRoot().getChild("atlantis");

        helper.assertTrue(root != null, "/atlantis is not registered");

        for (var name : SUBCOMMANDS) {
            helper.assertTrue(root.getChild(name) != null, "/atlantis " + name + " is not registered");
        }

        var schematics = root.getChild("schematics");
        for (var name : List.of("undo", "reload", "place")) {
            helper.assertTrue(schematics.getChild(name) != null, "/atlantis schematics " + name + " is not registered");
        }

        helper.succeed();
    }

    /**
     * Checks that a player who is not an operator can run {@code /atlantis}, but none of its subcommands except
     * {@code prompt}, which answers a question that Atlantis asked the player in the chat. An operator of level 4 can run
     * each of them, and one of level 2 all but those that need level 4. The subcommands come from the command tree, so the
     * test covers a new one too.
     *
     * @param helper the helper of the running test
     * @throws CommandSyntaxException if the player cannot run {@code /atlantis}
     */
    @AtlantisGameTest
    public static void usersCanRunOnlyTheRoot(GameTestHelper helper) throws CommandSyntaxException {
        var player = GameTestPlayers.mock(helper);
        var source = player.createCommandSourceStack();

        execute(helper, "atlantis", source);

        var children = helper.getLevel().getServer().getCommands().getDispatcher().getRoot().getChild("atlantis").getChildren();
        for (var child : children) {
            helper.assertValueEqual(child.canUse(source), PLAYER_SUBCOMMANDS.contains(child.getName()), "/atlantis " + child.getName() + " for a player who is no operator");
        }

        try {
            for (var level : List.of(GAMEMASTER_LEVEL, GameTestPlayers.OPERATOR_LEVEL)) {
                GameTestPlayers.op(player, level);
                var operator = player.createCommandSourceStack();
                for (var child : children) {
                    var expected = level == GameTestPlayers.OPERATOR_LEVEL || !OWNER_SUBCOMMANDS.contains(child.getName());
                    helper.assertValueEqual(child.canUse(operator), expected, "/atlantis " + child.getName() + " for an operator of level " + level);
                }
            }
        } finally {
            GameTestPlayers.deop(player);
        }

        helper.succeed();
    }

    /**
     * Checks that an operator can run the admin subcommands, and that the mod list holds Atlantis. If a page is
     * registered, it also runs {@code /atlantis decorate} for the first registered page.
     *
     * @param helper the helper of the running test
     * @throws CommandSyntaxException if a subcommand fails to run
     */
    @AtlantisGameTest
    public static void adminSubcommandsRun(GameTestHelper helper) throws CommandSyntaxException {
        var player = operator(helper);
        try {
            var source = player.createCommandSourceStack();
            GameTestConnections.sent(player);
            execute(helper, "atlantis mods", source);
            helper.assertTrue(GameTestConnections.sent(player).stream()
                    .anyMatch(packet -> packet instanceof ClientboundSystemChatPacket chat && chat.content().getString().matches("\\[Atlantis] Mods.*: .*Atlantis.*")), "the mod list does not hold Atlantis");
            execute(helper, "atlantis reload", source);
            execute(helper, "atlantis schematics reload", source);
            execute(helper, "atlantis schematics undo", source);
            execute(helper, "atlantis levelinfo", source);
            execute(helper, "atlantis logpages", source);
            execute(helper, "atlantis logpages", source);
            var page = PageRegistry.keys().stream().findFirst();
            if (page.isPresent()) {
                execute(helper, "atlantis decorate " + page.get(), source);
                player.closeContainer();
            }
        } finally {
            deop(helper, player);
        }

        helper.succeed();
    }

    /**
     * Checks that {@code /atlantis testpage} opens a container for the operator.
     *
     * @param helper the helper of the running test
     * @throws CommandSyntaxException if the command fails to run
     */
    @AtlantisGameTest(timeoutTicks = 100000)
    public static void testPageOpens(GameTestHelper helper) throws CommandSyntaxException {
        var player = operator(helper);
        try {
            execute(helper, "atlantis testpage", player.createCommandSourceStack());
        } finally {
            deop(helper, player);
        }

        helper.succeedWhen(() -> helper.assertTrue(player.containerMenu != player.inventoryMenu, "the test page did not open"));
    }

    /**
     * Checks that {@code /atlantis goto minecraft:the_nether} teleports the operator to the Nether.
     *
     * @param helper the helper of the running test
     * @throws CommandSyntaxException if the command fails to run
     */
    @AtlantisGameTest
    public static void gotoTeleportsToTheDimension(GameTestHelper helper) throws CommandSyntaxException {
        var player = operator(helper);
        try {
            execute(helper, "atlantis goto minecraft:the_nether", player.createCommandSourceStack());

            helper.assertTrue(player.level().dimension() == Level.NETHER, "player was not teleported");
        } finally {
            deop(helper, player);
        }

        helper.succeed();
    }

    /**
     * Checks that a command that the server performs knows its source while it runs, as a battle that the end battle
     * command of a Pokémon mod ends needs it: the UUID of a player, nothing for the console, and the source from before
     * after the command.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void aRunningCommandKnowsItsSource(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        if (dispatcher.getRoot().getChild(SOURCE_COMMAND) == null) {
            dispatcher.register(Commands.literal(SOURCE_COMMAND).executes(context -> {
                SEEN_SOURCES.add(String.valueOf(BattleEnds.commandSource()));
                return 1;
            }));
        }

        var before = BattleEnds.commandSource();
        var player = GameTestPlayers.mock(helper);
        SEEN_SOURCES.clear();
        server.getCommands().performPrefixedCommand(player.createCommandSourceStack().withPermission(4), SOURCE_COMMAND);
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), SOURCE_COMMAND);

        helper.assertValueEqual(List.copyOf(SEEN_SOURCES), List.of(player.getUUID().toString(), "null"), "sources while the command ran");
        helper.assertTrue(Objects.equals(BattleEnds.commandSource(), before), "the source after the command is " + BattleEnds.commandSource() + ", not " + before);
        helper.succeed();
    }

    /**
     * Checks that a command of an addon is built again on the live dispatcher after another command was added: its name
     * is free for the new build (so no "does not use the name" warning is logged), the old node is gone and the new one
     * answers. Then checks that the teardown of the addon removes the node, also after one more command was added.
     *
     * @param helper the helper of the running test
     * @throws CommandSyntaxException if the command cannot run
     */
    @AtlantisGameTest
    public static void anAddonCommandIsBuiltAgainAfterOtherCommands(GameTestHelper helper) throws CommandSyntaxException {
        var server = helper.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var addon = "atlantis_test_rebuild_addon";
        var name = "atlantis_test_rebuilt_command";
        var others = List.of("atlantis_test_other_command", "atlantis_test_another_command");
        var generation = new AtomicInteger(1);
        var taken = new ArrayList<String>();
        Consumer<CommandDispatcher<CommandSourceStack>> registrant = target -> {
            var free = CommandRegistration.free(target, List.of(name), addon);
            if (!free.contains(name)) {
                taken.add(name);
            }

            var value = generation.get();
            free.forEach(command -> target.register(Commands.literal(command).executes(context -> value)));
        };

        try {
            AddonOwnership.runAs(addon, () -> CommandRegistry.register(registrant));
            var first = dispatcher.getRoot().getChild(name);
            dispatcher.register(Commands.literal(others.getFirst()).executes(context -> 0));
            generation.set(2);
            CommandRegistry.refresh(registrant);

            helper.assertTrue(taken.isEmpty(), "the build found the name /" + name + " taken by its own old node");
            helper.assertTrue(first != null && dispatcher.getRoot().getChild(name) != first, "the old node of /" + name + " is still there");
            helper.assertValueEqual(dispatcher.execute(name, server.createCommandSourceStack()), 2, "result of /" + name);

            dispatcher.register(Commands.literal(others.getLast()).executes(context -> 0));
            AddonContext.of(addon).teardown();

            helper.assertTrue(dispatcher.getRoot().getChild(name) == null, "/" + name + " is still there after the teardown");
        } finally {
            AddonContext.of(addon).teardown();
            CommandRegistry.removeNodes(dispatcher, others);
        }

        helper.succeed();
    }

    /**
     * Runs a command through the dispatcher of the server.
     *
     * @param helper the helper of the running test
     * @param command the command, without the leading {@code /}
     * @param source the source that runs the command
     * @return the result of the command
     * @throws CommandSyntaxException if the command cannot be parsed or the source cannot run it
     */
    private static int execute(GameTestHelper helper, String command, CommandSourceStack source) throws CommandSyntaxException {
        return helper.getLevel().getServer().getCommands().getDispatcher().execute(command, source);
    }

    /**
     * Creates a mock player and makes it an operator.
     *
     * @param helper the helper of the running test
     * @return the operator
     */
    private static ServerPlayer operator(GameTestHelper helper) {
        var player = GameTestPlayers.mock(helper);
        GameTestPlayers.op(player);
        return player;
    }

    /**
     * Removes the operator status from the player.
     *
     * @param helper the helper of the running test
     * @param player the player to remove the status from
     */
    private static void deop(GameTestHelper helper, ServerPlayer player) {
        helper.getLevel().getServer().getPlayerList().deop(player.getGameProfile());
    }
}
