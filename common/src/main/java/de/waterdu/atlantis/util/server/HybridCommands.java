package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;

/**
 * Connects {@link CommandRegistry} to the command map of a hybrid server. Atlantis uses it only on Arclight. Arclight
 * keeps the dispatcher that the loader event filled as its source, and builds the live dispatcher again from its
 * command map with the same top-level node objects. A command change must go into the source dispatcher and the
 * command map, or the next rebuild of the live dispatcher brings back the old nodes.
 */
interface HybridCommands {

    /**
     * The connection for a server that is not a hybrid, or whose command map Atlantis cannot use.
     */
    HybridCommands NONE = new HybridCommands() {

        /**
         * @param server the server
         * @return always {@code null}
         */
        @Override
        public @Nullable CommandDispatcher<CommandSourceStack> source(MinecraftServer server) {
            return null;
        }

        /**
         * Does nothing.
         *
         * @param server the server
         * @param stale finds the nodes to remove from the command map
         * @param added the top-level nodes to add to the command map
         * @return always an empty list
         */
        @Override
        public List<String> publish(MinecraftServer server, Predicate<CommandNode<CommandSourceStack>> stale, Collection<CommandNode<CommandSourceStack>> added) {
            return List.of();
        }
    };

    /**
     * Gets the dispatcher that the hybrid builds the live dispatcher from.
     *
     * @param server the server
     * @return the source dispatcher, or {@code null} if the server has none
     * @throws ReflectiveOperationException if the dispatcher cannot be read
     */
    @Nullable CommandDispatcher<CommandSourceStack> source(MinecraftServer server) throws ReflectiveOperationException;

    /**
     * Updates the command map and builds the live dispatcher again from it, which also sends the new command tree to
     * the players. It runs on the server thread.
     *
     * @param server the server
     * @param stale finds the nodes to remove from the command map: each map entry whose node it accepts is removed
     * @param added the top-level nodes of the source dispatcher to add to the command map
     * @return the names of the added nodes that the command map refused, because another command, such as a plugin
     *     command, has them. Players can use such a node only through {@code /minecraft:<name>}.
     * @throws ReflectiveOperationException if the command map cannot be read or changed
     */
    List<String> publish(MinecraftServer server, Predicate<CommandNode<CommandSourceStack>> stale, Collection<CommandNode<CommandSourceStack>> added) throws ReflectiveOperationException;
}
