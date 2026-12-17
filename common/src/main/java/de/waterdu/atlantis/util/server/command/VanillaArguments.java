package de.waterdu.atlantis.util.server.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.commands.synchronization.ArgumentTypeInfos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.TestClassNameArgument;
import net.minecraft.gametest.framework.TestFunctionArgument;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Checks that a command tree reaches every client. The server sends the tree to each player with the type of each
 * argument. A vanilla client, and a client of another loader, can read only the argument types of Minecraft and
 * Brigadier:
 * <ul>
 *     <li>a Fabric server sends every type, and such a client disconnects when it cannot read one;</li>
 *     <li>a NeoForge server removes the nodes of other types from the tree for such a client, so the command is
 *     missing there, and a NeoForge client without the mod of the type cannot join;</li>
 *     <li>a type that no registry knows stops the server from sending the tree at all, so no player can join.</li>
 * </ul>
 * Suggestions are always safe: the client asks the server for the suggestions of a provider that it does not know.
 */
public final class VanillaArguments {

    private static final Set<String> VANILLA_NAMESPACES = Set.of("minecraft", "brigadier");

    private VanillaArguments() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks if every client can read an argument type. That is the case if Minecraft or Brigadier registers it. The
     * types of GameTests do not count, because Minecraft registers them only in a development environment.
     *
     * @param type the argument type
     * @return {@code true} if every client can read the type
     */
    public static boolean isVanilla(ArgumentType<?> type) {
        if (type instanceof TestFunctionArgument || type instanceof TestClassNameArgument) {
            return false;
        }

        try {
            var key = BuiltInRegistries.COMMAND_ARGUMENT_TYPE.getKey(ArgumentTypeInfos.byClass(type));
            return key != null && VANILLA_NAMESPACES.contains(key.getNamespace());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Finds the argument nodes in a command tree whose type some clients cannot read. See {@link #isVanilla}.
     *
     * @param node the node to start at, which can be the root of a dispatcher
     * @return the path and type of each such node, for example {@code "gym open <gym>: GymArgument"}. The list is
     *     empty if every client can read the tree.
     */
    public static List<String> nonVanilla(CommandNode<?> node) {
        var found = new ArrayList<String>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<CommandNode<?>, Boolean>());
        VanillaArguments.collect(node, node.getName(), found, seen);
        return found;
    }

    /**
     * Adds the argument nodes below a node whose type some clients cannot read. Each node is checked once, also if a
     * redirect leads to it again.
     *
     * @param node the node
     * @param path the path of the node
     * @param found gets the path and type of each such node
     * @param seen the nodes that are already checked
     */
    private static void collect(CommandNode<?> node, String path, List<String> found, Set<CommandNode<?>> seen) {
        if (!seen.add(node)) {
            return;
        }

        if (node instanceof ArgumentCommandNode<?, ?> argument && !VanillaArguments.isVanilla(argument.getType())) {
            found.add(path + ": " + argument.getType().getClass().getName());
        }

        for (var child : node.getChildren()) {
            var name = child instanceof ArgumentCommandNode<?, ?> ? "<" + child.getName() + ">" : child.getName();
            VanillaArguments.collect(child, path.isEmpty() ? name : path + " " + name, found, seen);
        }
    }
}
