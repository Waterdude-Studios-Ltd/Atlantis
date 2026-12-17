package de.waterdu.atlantis.mixin.player;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.brigadier.ParseResults;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.battle.BattleEnds;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Emits COMMAND before the server performs a command, and remembers the source of the command while it runs.
 */
@Mixin(Commands.class)
public abstract class MixinCommands {

    /**
     * Emits COMMAND. If a listener cancels it, the command is not performed.
     *
     * @param parse the parse results of the command
     * @param command the command string
     * @param ci the callback info
     */
    @Inject(method = "performCommand", at = @At("HEAD"), cancellable = true)
    private void atlantis$emitCommand(ParseResults<CommandSourceStack> parse, String command, CallbackInfo ci) {
        if (Mods.events().emitCommand(parse, command)) {
            ci.cancel();
        }
    }

    /**
     * Remembers the player or the entity that runs the command while the server performs it, so that a battle that
     * the command of a Pokémon mod ends names it as the cause (see {@link BattleEnds#commandSource()}).
     *
     * @param parse the parse results of the command
     * @param command the command string
     * @param original performs the command
     */
    @WrapMethod(method = "performCommand")
    private void atlantis$rememberCommandSource(ParseResults<CommandSourceStack> parse, String command, Operation<Void> original) {
        var entity = parse.getContext().getSource().getEntity();
        var previous = BattleEnds.commandStarted(entity == null ? null : entity.getUUID());
        try {
            original.call(parse, command);
        } finally {
            BattleEnds.commandEnded(previous);
        }
    }
}
