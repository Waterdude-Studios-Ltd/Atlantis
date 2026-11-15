package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.trident.TineContext;
import de.waterdu.atlantis.trident.TineOwnership;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Holds the command registrants that the loaders run on each command dispatcher. A registrant that a Tine registers
 * belongs to the Tine. The teardown of the Tine removes the registrant and the top-level command nodes that it added.
 */
public final class CommandRegistry {

    private static final List<Registrant> REGISTRANTS = new CopyOnWriteArrayList<>();
    private static final String[] NODE_MAPS = {"children", "literals", "arguments"};
    private static @Nullable List<MethodHandle> nodeMapGetters;

    private CommandRegistry() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * The loaders run the registrant for each dispatcher that they build, so it can run more than once. If a Tine
     * registers the registrant while a server runs, the registrant also runs on the live dispatcher at once.
     *
     * @param registrant the registrant that adds commands to a dispatcher
     */
    public static void register(Consumer<CommandDispatcher<CommandSourceStack>> registrant) {
        var owner = TineOwnership.callerTine().orElse(null);
        var entry = new Registrant(owner, registrant, ConcurrentHashMap.newKeySet());
        REGISTRANTS.add(entry);
        if (owner == null) {
            return;
        }

        TineContext.of(owner).record(() -> CommandRegistry.remove(entry));
        var server = CommandRegistry.server();
        if (server != null) {
            CommandRegistry.run(entry, server.getCommands().getDispatcher());
        }
    }

    /**
     * Runs every registrant on the dispatcher, in the order they were registered.
     *
     * @param dispatcher the dispatcher to register the commands with
     */
    public static void registerAll(CommandDispatcher<CommandSourceStack> dispatcher) {
        for (var registrant : REGISTRANTS) {
            CommandRegistry.run(registrant, dispatcher);
        }
    }

    /**
     * Removes the registrants of the Tine and their top-level command nodes from the live dispatcher, then sends the
     * new command tree to the online players.
     *
     * @param owner the ID of the Tine
     * @return the number of removed registrants
     */
    public static int unregisterAll(String owner) {
        var removed = new ArrayList<Registrant>();
        for (var registrant : REGISTRANTS) {
            if (owner.equals(registrant.owner())) {
                removed.add(registrant);
            }
        }
        if (removed.isEmpty()) {
            return 0;
        }

        REGISTRANTS.removeAll(removed);
        var names = new HashSet<String>();
        removed.forEach(registrant -> names.addAll(registrant.nodes()));
        CommandRegistry.removeFromLiveDispatcher(names);
        return removed.size();
    }

    /**
     * @param owner the ID of the Tine
     * @return the number of registrants of the Tine
     */
    public static int countOwnedBy(String owner) {
        var count = 0;
        for (var registrant : REGISTRANTS) {
            if (owner.equals(registrant.owner())) {
                count++;
            }
        }
        return count;
    }

    /**
     * @param owner the ID of the Tine
     * @return the names of the top-level command nodes that the registrants of the Tine added
     */
    public static Set<String> nodesOwnedBy(String owner) {
        var names = new HashSet<String>();
        for (var registrant : REGISTRANTS) {
            if (owner.equals(registrant.owner())) {
                names.addAll(registrant.nodes());
            }
        }
        return names;
    }

    /**
     * Removes the top-level command nodes from the dispatcher. Brigadier has no method for this, so it edits the maps
     * of the root node.
     *
     * @param dispatcher the dispatcher
     * @param names the names of the top-level nodes to remove
     * @return the number of removed nodes
     */
    public static int removeNodes(CommandDispatcher<CommandSourceStack> dispatcher, Collection<String> names) {
        if (names.isEmpty()) {
            return 0;
        }

        var root = dispatcher.getRoot();
        var count = 0;
        for (var name : names) {
            if (root.getChild(name) != null) {
                count++;
            }
        }
        try {
            for (var getter : CommandRegistry.nodeMapGetters()) {
                @SuppressWarnings("unchecked")
                var map = (Map<String, ?>) getter.invoke(root);
                map.keySet().removeAll(names);
            }
        } catch (Throwable e) {
            TridentLogger.error("Cannot remove commands " + names + " from the command dispatcher", e);
            return 0;
        }
        return count;
    }

    /**
     * Sends the command tree of the live server to each online player. It runs on the server thread. It does nothing
     * if no server runs.
     */
    public static void resendCommands() {
        var server = CommandRegistry.server();
        if (server == null) {
            return;
        }

        Runnable send = () -> {
            for (var player : server.getPlayerList().getPlayers()) {
                server.getCommands().sendCommands(player);
            }
        };
        if (server.isSameThread()) {
            send.run();
        } else {
            server.execute(send);
        }
    }

    /**
     * Removes the registrant and its top-level command nodes from the live dispatcher.
     *
     * @param registrant the registrant
     */
    private static void remove(Registrant registrant) {
        if (REGISTRANTS.remove(registrant)) {
            CommandRegistry.removeFromLiveDispatcher(registrant.nodes());
        }
    }

    /**
     * Removes the top-level command nodes from the dispatcher of the live server and sends the new tree to the
     * players.
     *
     * @param names the names of the nodes
     */
    private static void removeFromLiveDispatcher(Collection<String> names) {
        var server = CommandRegistry.server();
        if (server == null || names.isEmpty()) {
            return;
        }

        CommandRegistry.removeNodes(server.getCommands().getDispatcher(), names);
        CommandRegistry.resendCommands();
    }

    /**
     * Runs the registrant on the dispatcher and records the top-level nodes that it added.
     *
     * @param registrant the registrant
     * @param dispatcher the dispatcher
     */
    private static void run(Registrant registrant, CommandDispatcher<CommandSourceStack> dispatcher) {
        var before = CommandRegistry.childNames(dispatcher);
        registrant.registrant().accept(dispatcher);
        var after = CommandRegistry.childNames(dispatcher);
        after.removeAll(before);
        registrant.nodes().addAll(after);
    }

    /**
     * @param dispatcher the dispatcher
     * @return the names of the top-level nodes of the dispatcher
     */
    private static Set<String> childNames(CommandDispatcher<CommandSourceStack> dispatcher) {
        var names = new HashSet<String>();
        for (var child : dispatcher.getRoot().getChildren()) {
            names.add(child.getName());
        }
        return names;
    }

    /**
     * @return the live server, or {@code null} if no server runs or no mod loader is present
     */
    private static @Nullable MinecraftServer server() {
        if (!Mods.isDelegatePresent(ModLoaderDelegate.class)) {
            return null;
        }
        return Mods.modLoader().server();
    }

    /**
     * @return the getters of the private node maps of {@link CommandNode}
     * @throws ReflectiveOperationException if a map field does not exist or is not accessible
     */
    private static synchronized List<MethodHandle> nodeMapGetters() throws ReflectiveOperationException {
        if (nodeMapGetters == null) {
            var lookup = MethodHandles.privateLookupIn(CommandNode.class, MethodHandles.lookup());
            var getters = new ArrayList<MethodHandle>();
            for (var name : NODE_MAPS) {
                getters.add(lookup.findGetter(CommandNode.class, name, Map.class));
            }
            nodeMapGetters = List.copyOf(getters);
        }
        return nodeMapGetters;
    }

    /**
     * Holds one registrant.
     *
     * @param owner the ID of the Tine that registered it, or {@code null} if no Tine registered it
     * @param registrant the registrant
     * @param nodes the names of the top-level nodes that the registrant added to a dispatcher
     */
    private record Registrant(@Nullable String owner, Consumer<CommandDispatcher<CommandSourceStack>> registrant, Set<String> nodes) {

        /**
         * @param other the other object
         * @return {@code true} only if the other object is this registrant
         */
        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        /**
         * @return the identity hash code of this registrant
         */
        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }
}
