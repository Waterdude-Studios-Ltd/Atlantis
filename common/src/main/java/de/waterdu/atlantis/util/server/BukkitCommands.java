package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Updates the command map of Arclight, a CraftBukkit hybrid. CraftBukkit wraps each top-level node of its source
 * dispatcher, {@code MinecraftServer.vanillaCommandDispatcher}, in a {@code VanillaCommandWrapper} that it registers
 * under the node's name and under {@code minecraft:<name>}. {@code CraftServer.syncCommands()} then builds a new live
 * dispatcher from the map, with the wrapped node objects, and sends it to the players. The CraftBukkit classes are
 * reached through reflection, because they are not on the compile class path. Only {@link CommandRegistry} calls this,
 * and only on Arclight, so this class never loads where Bukkit is missing.
 * <p>
 * Bukkit's help map is not changed: CraftBukkit makes its help topics once, when it enables the plugins. A topic keeps
 * the wrapper of the first build, so {@code /help <name>} still lists a command after an unload, and a command that an
 * addon adds later has no topic, until a restart.
 */
final class BukkitCommands implements HybridCommands {

    private static final String SOURCE_FIELD = "vanillaCommandDispatcher";
    private static final String WRAPPER_CLASS = ".command.VanillaCommandWrapper";
    private static final String WRAPPER_NODE_FIELD = "vanillaCommand";
    private static final String FALLBACK_PREFIX = "minecraft";

    /**
     * Checks if the Bukkit server exists yet.
     *
     * @return {@code true} if {@link Bukkit#getServer()} is set
     */
    static boolean isServerPresent() {
        return Bukkit.getServer() != null;
    }

    /**
     * Reads {@code MinecraftServer.vanillaCommandDispatcher}, the dispatcher that the loader event filled.
     *
     * @param server the server
     * @return the source dispatcher, or {@code null} if the field is not set
     * @throws ReflectiveOperationException if the field does not exist
     */
    @Override
    public @Nullable CommandDispatcher<CommandSourceStack> source(MinecraftServer server) throws ReflectiveOperationException {
        var commands = BukkitCommands.sourceCommands(server);
        return commands == null ? null : commands.getDispatcher();
    }

    /**
     * Removes each {@code VanillaCommandWrapper} whose node is stale from the command map, registers a new wrapper for
     * each added node, and calls {@code CraftServer.syncCommands()}. Every CraftBukkit member is found before the map
     * changes.
     *
     * @param server the server
     * @param stale finds the nodes whose wrappers to remove
     * @param added the top-level nodes of the source dispatcher to wrap
     * @return the names of the added nodes that a plugin command has, which get only {@code minecraft:<name>}
     * @throws ReflectiveOperationException if a CraftBukkit method, field or class does not exist, or a CraftBukkit
     *     call throws an exception
     * @throws IllegalStateException if {@code vanillaCommandDispatcher} is not set
     */
    @Override
    public List<String> publish(MinecraftServer server, Predicate<CommandNode<CommandSourceStack>> stale, Collection<CommandNode<CommandSourceStack>> added) throws ReflectiveOperationException {
        var commands = BukkitCommands.sourceCommands(server);
        if (commands == null) {
            throw new IllegalStateException(SOURCE_FIELD + " is not set.");
        }

        var craftServer = Bukkit.getServer();
        var serverClass = craftServer.getClass();
        var map = (CommandMap) BukkitCommands.invoke(serverClass.getMethod("getCommandMap"), craftServer);
        @SuppressWarnings("unchecked")
        var known = (Map<String, Command>) BukkitCommands.invoke(map.getClass().getMethod("getKnownCommands"), map);
        var wrapperClass = Class.forName(serverClass.getPackageName() + WRAPPER_CLASS, true, serverClass.getClassLoader());
        var nodeField = wrapperClass.getField(WRAPPER_NODE_FIELD);
        var constructor = wrapperClass.getConstructor(Commands.class, CommandNode.class);
        var syncCommands = serverClass.getMethod("syncCommands");

        BukkitCommands.removeStale(map, known, wrapperClass, nodeField, stale);
        var refused = BukkitCommands.register(map, constructor, commands, added);
        BukkitCommands.invoke(syncCommands, craftServer);

        return refused;
    }

    /**
     * Removes each wrapper whose node is stale from the known commands, under all its labels, and unregisters it.
     * Other commands stay.
     *
     * @param map the command map
     * @param known the known commands of the map, by label
     * @param wrapperClass the class {@code VanillaCommandWrapper}
     * @param nodeField the field of the wrapped node
     * @param stale finds the nodes whose wrappers to remove
     * @throws IllegalAccessException if the node field cannot be read
     */
    static void removeStale(CommandMap map, Map<String, Command> known, Class<?> wrapperClass, Field nodeField, Predicate<CommandNode<CommandSourceStack>> stale) throws IllegalAccessException {
        var removed = Collections.newSetFromMap(new IdentityHashMap<Command, Boolean>());
        for (var iterator = known.values().iterator(); iterator.hasNext(); ) {
            var command = iterator.next();
            if (wrapperClass.isInstance(command) && BukkitCommands.isStale(nodeField.get(command), stale)) {
                iterator.remove();
                removed.add(command);
            }
        }

        for (var command : removed) {
            command.unregister(map);
        }
    }

    /**
     * Registers a new wrapper for each node, under its name and under {@code minecraft:<name>}, as CraftBukkit does
     * for its own wrappers. {@code SimpleCommandMap.register} gives a wrapper only the prefixed label if a command
     * already has the name.
     *
     * @param map the command map
     * @param constructor the constructor of {@code VanillaCommandWrapper}
     * @param commands the commands of the source dispatcher
     * @param added the nodes to wrap
     * @return the names that the map refused, because another command has them
     * @throws ReflectiveOperationException if a wrapper cannot be made
     */
    static List<String> register(CommandMap map, Constructor<?> constructor, Commands commands, Collection<CommandNode<CommandSourceStack>> added) throws ReflectiveOperationException {
        var names = new HashSet<String>();
        var refused = new ArrayList<String>();
        for (var node : added) {
            if (!names.add(node.getName())) {
                continue;
            }

            if (!map.register(FALLBACK_PREFIX, (Command) BukkitCommands.construct(constructor, commands, node))) {
                refused.add(node.getName());
            }
        }
        return refused;
    }

    /**
     * Reads the {@code Commands} of the source dispatcher.
     *
     * @param server the server
     * @return the commands, or {@code null} if the field is not set
     * @throws ReflectiveOperationException if the field does not exist
     */
    private static @Nullable Commands sourceCommands(MinecraftServer server) throws ReflectiveOperationException {
        return server.getClass().getField(SOURCE_FIELD).get(server) instanceof Commands commands ? commands : null;
    }

    /**
     * Checks a wrapped node.
     *
     * @param node the node of a wrapper
     * @param stale finds the nodes whose wrappers to remove
     * @return {@code true} if the node is stale
     */
    @SuppressWarnings("unchecked")
    private static boolean isStale(@Nullable Object node, Predicate<CommandNode<CommandSourceStack>> stale) {
        return node instanceof CommandNode<?> commandNode && stale.test((CommandNode<CommandSourceStack>) commandNode);
    }

    /**
     * Calls a method without arguments.
     *
     * @param method the method
     * @param target the object to call it on
     * @return the result
     * @throws ReflectiveOperationException if the method cannot be called or throws an exception
     * @throws VirtualMachineError if the method throws one
     */
    private static @Nullable Object invoke(Method method, Object target) throws ReflectiveOperationException {
        try {
            return method.invoke(target);
        } catch (InvocationTargetException e) {
            throw BukkitCommands.unwrap(e);
        }
    }

    /**
     * Calls a constructor.
     *
     * @param constructor the constructor
     * @param args the arguments
     * @return the new object
     * @throws ReflectiveOperationException if the constructor cannot be called or throws an exception
     * @throws VirtualMachineError if the constructor throws one
     */
    private static Object construct(Constructor<?> constructor, Object... args) throws ReflectiveOperationException {
        try {
            return constructor.newInstance(args);
        } catch (InvocationTargetException e) {
            throw BukkitCommands.unwrap(e);
        }
    }

    /**
     * Throws the cause of an exception from a reflective call if it is a {@link VirtualMachineError}, which no caller
     * may catch.
     *
     * @param exception the exception
     * @return the exception, for the caller to throw
     * @throws VirtualMachineError if the cause is one
     */
    private static InvocationTargetException unwrap(InvocationTargetException exception) {
        if (exception.getCause() instanceof VirtualMachineError error) {
            throw error;
        }
        return exception;
    }
}
