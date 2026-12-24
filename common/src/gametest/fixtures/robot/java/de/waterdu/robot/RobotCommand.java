package de.waterdu.robot;

import com.google.gson.JsonObject;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import de.waterdu.atlantis.util.server.command.AddonCommand;
import de.waterdu.atlantis.util.server.command.CommandArgument;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * The command {@code /robot}. The runner sends its sub-commands over RCON and reads one JSON object for each. The scenarios
 * let the player type {@code /robot page}.
 */
final class RobotCommand extends AddonCommand {

    private static final CommandArgument<ServerPlayer> PLAYER = CommandArgument.player("player", input -> "No player " + input + "!");
    private static final CommandArgument<Integer> COUNT = CommandArgument.integer("count", 1, 64);
    private static final CommandArgument<Boolean> FLAG = CommandArgument.bool("flag");
    private static final CommandArgument<String> SPECIES = CommandArgument.word("species");
    private static final CommandArgument<String> NAME = CommandArgument.text("name");

    /**
     * @return the name of the command
     */
    @Override
    public String name() {
        return "robot";
    }

    /**
     * Adds the sub-commands.
     *
     * @param root the root node
     */
    @Override
    protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
        root.then(literal("page").executes(this.runAsPlayer((context, player) -> new TestPage().open(player))));
        root.then(literal("reset").then(PLAYER.node().executes(RobotCommand.answer(context -> {
            Stage.reset(PLAYER.get(context));
            return new JsonObject();
        }))));
        root.then(literal("state").then(PLAYER.node().executes(RobotCommand.answer(context -> Stage.state(PLAYER.get(context))))));
        root.then(literal("refuse_held_items").then(FLAG.node().executes(RobotCommand.answer(context -> {
            Witness.refusesHeldItems = FLAG.get(context);
            return new JsonObject();
        }))));
        root.then(literal("item").then(NAME.node().executes(RobotCommand.answer(context -> {
            var item = new JsonObject();
            item.addProperty("name", Names.of(Names.find(NAME.get(context)).getDefaultInstance()));
            return item;
        }))));
        root.then(literal("give").then(PLAYER.node().then(COUNT.node().then(NAME.node().executes(RobotCommand.answer(context -> {
            Stage.give(PLAYER.get(context), COUNT.get(context), NAME.get(context));
            return new JsonObject();
        }))))));
        root.then(literal("ahead").then(PLAYER.node().executes(RobotCommand.answer(context -> Stage.describe(Stage.groundAhead(PLAYER.get(context)))))));
        root.then(literal("place").then(PLAYER.node().then(NAME.node().executes(RobotCommand.answer(context -> Stage.place(PLAYER.get(context), NAME.get(context)))))));
        root.then(literal("pokemon").then(PLAYER.node().then(SPECIES.node().then(FLAG.node().then(NAME.node().executes(RobotCommand.answer(context -> {
            Stage.givePokemon(PLAYER.get(context), SPECIES.get(context), NAME.get(context), FLAG.get(context));
            return new JsonObject();
        })))))));
    }

    /**
     * Wraps an action that answers with a JSON object. An action that fails answers with {@code error}.
     *
     * @param action the action
     * @return the command
     */
    private static Command<CommandSourceStack> answer(Action action) {
        return context -> {
            JsonObject answer;
            try {
                answer = action.run(context);
            } catch (Exception e) {
                answer = new JsonObject();
                answer.addProperty("error", e.getMessage() == null ? e.toString() : e.getMessage());
            }

            context.getSource().sendSystemMessage(Component.literal(answer.toString()));
            return Command.SINGLE_SUCCESS;
        };
    }

    /**
     * An action of a sub-command.
     */
    @FunctionalInterface
    private interface Action {

        /**
         * Does the action.
         *
         * @param context the context of the command
         * @return the answer
         * @throws Exception if the action fails
         */
        JsonObject run(CommandContext<CommandSourceStack> context) throws Exception;
    }
}
