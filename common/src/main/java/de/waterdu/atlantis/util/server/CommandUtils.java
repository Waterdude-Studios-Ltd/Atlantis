package de.waterdu.atlantis.util.server;

import com.google.common.base.Functions;
import com.google.common.collect.Lists;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;

/**
 * Makes command requirements and finds tab completions.
 */
public final class CommandUtils {

    public static final Predicate<CommandSourceStack> ANY_PLAYER_PREDICATE = CommandSourceStack::isPlayer;
    public static final Predicate<CommandSourceStack> ANY_ENTITY_PREDICATE = stack -> stack.getEntity() != null;

    private CommandUtils() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Makes a command requirement that checks a permission node with
     * {@link Permissions#check(CommandSourceStack, String, PermissionDefault)}.
     *
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return the requirement
     */
    public static Predicate<CommandSourceStack> requires(String node, PermissionDefault fallback) {
        return source -> Permissions.check(source, node, fallback);
    }

    /**
     * Makes a command requirement that only players with the permission node meet. See
     * {@link #requires(String, PermissionDefault)}.
     *
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return the requirement
     */
    public static Predicate<CommandSourceStack> requiresPlayer(String node, PermissionDefault fallback) {
        return source -> source.isPlayer() && Permissions.check(source, node, fallback);
    }

    /**
     * @return {@code true} if {@code region} starts with {@code original}, ignoring case
     */
    public static boolean doesStringStartWith(String original, String region) {
        return region.regionMatches(true, 0, original, 0, original.length());
    }

    /**
     * Gets the possibilities that start with the last argument, ignoring case.
     *
     * @param args the typed arguments. Must not be empty.
     * @param possibilities the possible completions
     * @return the matching completions
     */
    public static List<String> getListOfStringsMatchingLastWord(String[] args, String... possibilities) {
        return CommandUtils.getListOfStringsMatchingLastWord(args, Lists.newArrayList(possibilities));
    }

    /**
     * @param inputArgs the typed arguments. Must not be empty.
     * @return the completions that start with the last argument, ignoring case. If there are none, the
     *     {@link ResourceLocation} completions whose path starts with it.
     */
    public static List<String> getListOfStringsMatchingLastWord(String[] inputArgs, Collection<?> possibleCompletions) {
        var s = inputArgs[inputArgs.length - 1];
        var list = new ArrayList<String>();

        if (!possibleCompletions.isEmpty()) {
            for (var s1 : possibleCompletions.stream().map(Functions.toStringFunction()).toList()) {
                if (CommandUtils.doesStringStartWith(s, s1)) {
                    list.add(s1);
                }
            }

            if (list.isEmpty()) {
                for (var object : possibleCompletions) {
                    if (object instanceof ResourceLocation rl && CommandUtils.doesStringStartWith(s, rl.getPath())) {
                        list.add(rl.toString());
                    }
                }
            }
        }

        return list;
    }
}
