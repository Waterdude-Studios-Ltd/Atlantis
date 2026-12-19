package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.command.VanillaArguments;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Holds the command registrants that the loaders run on each command dispatcher. A registrant that an addon registers
 * belongs to the addon. The teardown of the addon removes the registrant and the top-level command nodes that it added.
 */
public final class CommandRegistry {

    private static final List<Registrant> REGISTRANTS = new CopyOnWriteArrayList<>();
    private static final String[] NODE_MAPS = {"children", "literals", "arguments"};
    private static final Set<String> WARNED_ARGUMENTS = ConcurrentHashMap.newKeySet();
    private static @Nullable List<MethodHandle> nodeMapGetters;

    private CommandRegistry() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * The loaders run the registrant for each dispatcher that they build, so it can run more than once. If an addon
     * registers the registrant while a server runs, the registrant also runs on the live dispatcher at once.
     *
     * @param registrant the registrant that adds commands to a dispatcher
     */
    public static void register(Consumer<CommandDispatcher<CommandSourceStack>> registrant) {
        var owner = AddonOwnership.callerAddon();
        var entry = new Registrant(owner, registrant, ConcurrentHashMap.newKeySet(), new ArrayList<>());
        REGISTRANTS.add(entry);

        if (owner == null) {
            return;
        }

        AddonContext.of(owner).record(() -> CommandRegistry.remove(entry));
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
     * Removes the registrants of the addon and every command node they added, also below existing commands, from the
     * live dispatcher, then sends the new command tree to the online players.
     *
     * @param owner the ID of the addon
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
        CommandRegistry.removeFromLiveDispatcher(removed);

        return removed.size();
    }

    /**
     * @param owner the ID of the addon
     * @return the number of registrants of the addon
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
     * @param owner the ID of the addon
     * @return the names of the command nodes that the registrants of the addon added. A node below an existing
     *     command is named by its path, such as {@code atlantis myaddon}.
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
     * Removes the registrant and its command nodes from the live dispatcher.
     *
     * @param registrant the registrant
     */
    private static void remove(Registrant registrant) {
        if (REGISTRANTS.remove(registrant)) {
            CommandRegistry.removeFromLiveDispatcher(List.of(registrant));
        }
    }

    /**
     * Runs the registrant again on the live dispatcher: the nodes that it added before are removed, then it adds its
     * nodes again, and the players get the new tree. Use it when the commands of a registrant change, for example
     * after the config that names them loaded. Does nothing if no server runs or the registrant is not registered.
     *
     * @param registrant the registrant that {@link #register(Consumer)} got
     */
    public static void refresh(Consumer<CommandDispatcher<CommandSourceStack>> registrant) {
        var server = CommandRegistry.server();
        if (server == null) {
            return;
        }

        var dispatcher = server.getCommands().getDispatcher();
        for (var entry : REGISTRANTS) {
            if (entry.registrant() == registrant) {
                CommandRegistry.removeEdges(dispatcher, entry);
                CommandRegistry.run(entry, dispatcher);
            }
        }

        CommandRegistry.resendCommands();
    }

    /**
     * Removes the command nodes of the registrants from the dispatcher of the live server and sends the new tree to
     * the players.
     *
     * @param registrants the registrants
     */
    private static void removeFromLiveDispatcher(Collection<Registrant> registrants) {
        var server = CommandRegistry.server();
        if (server == null || registrants.isEmpty()) {
            return;
        }

        var dispatcher = server.getCommands().getDispatcher();
        for (var registrant : registrants) {
            CommandRegistry.removeEdges(dispatcher, registrant);
        }

        CommandRegistry.resendCommands();
    }

    /**
     * Removes the command nodes that the registrant added to the dispatcher. A node is removed only if its parent
     * still holds that same node, so a node that another mod put in its place stays.
     *
     * @param dispatcher the dispatcher
     * @param registrant the registrant
     */
    private static void removeEdges(CommandDispatcher<CommandSourceStack> dispatcher, Registrant registrant) {
        var root = dispatcher.getRoot();
        var edges = registrant.removeEdgesOf(root);
        if (edges == null) {
            return;
        }

        try {
            for (var edge : edges) {
                var parent = edge.parent() == null ? root : edge.parent();
                var name = edge.child().getName();
                if (parent.getChild(name) != edge.child()) {
                    continue;
                }

                for (var getter : CommandRegistry.nodeMapGetters()) {
                    @SuppressWarnings("unchecked")
                    var map = (Map<String, ?>) getter.invoke(parent);
                    if (map.get(name) == edge.child()) {
                        map.remove(name);
                    }
                }
            }
        } catch (Throwable e) {
            TridentLogger.error("Cannot remove commands " + registrant.nodes() + " from the command dispatcher", e);
        }
    }

    /**
     * Runs the registrant on the dispatcher and records each node that it added, with its parent, also below an
     * existing command.
     *
     * @param registrant the registrant
     * @param dispatcher the dispatcher
     */
    private static void run(Registrant registrant, CommandDispatcher<CommandSourceStack> dispatcher) {
        var before = Collections.newSetFromMap(new IdentityHashMap<CommandNode<CommandSourceStack>, Boolean>());
        CommandRegistry.collect(dispatcher.getRoot(), before);
        registrant.registrant().accept(dispatcher);
        var added = new ArrayList<NodeEdge>();
        CommandRegistry.findAdded(dispatcher.getRoot(), "", before, added);
        registrant.edgesOf(dispatcher.getRoot()).addAll(added);

        for (var edge : added) {
            registrant.nodes().add(edge.path());
        }

        CommandRegistry.warnAboutArgumentTypes(registrant, added);
    }

    /**
     * Logs a warning for each added argument node whose type some clients cannot read (see
     * {@link VanillaArguments}). It warns once for each owner and node. A failed check is ignored, so that it never
     * stops the registration.
     *
     * @param registrant the registrant that added the nodes
     * @param added the added nodes, with their parents
     */
    private static void warnAboutArgumentTypes(Registrant registrant, List<NodeEdge> added) {
        try {
            for (var edge : added) {
                var parent = edge.path().substring(0, edge.path().length() - edge.child().getName().length()).trim();
                for (var node : VanillaArguments.nonVanilla(edge.child())) {
                    var path = parent.isEmpty() ? node : parent + " " + node;
                    if (!WARNED_ARGUMENTS.add(registrant.owner() + " " + path)) {
                        continue;
                    }

                    if (registrant.owner() == null) {
                        AtlantisLogger.warn("The command node /{} has an argument type that only clients with its mod can read. Vanilla clients and clients of another loader cannot join a Fabric server, and do not get the command from a NeoForge server.", path);
                    } else {
                        TridentLogger.warn("Addon {} adds the command node /{}, whose argument type only clients with its mod can read. Vanilla clients and clients of another loader cannot join a Fabric server, and do not get the command from a NeoForge server. Use a CommandArgument factory or an argument type of Minecraft.", registrant.owner(), path);
                    }
                }
            }
        } catch (RuntimeException e) {
            AtlantisLogger.debug("Cannot check the argument types of commands: {}", e.getMessage());
        }
    }

    /**
     * Adds the node and all nodes below it to the set.
     *
     * @param node the node
     * @param nodes the set
     */
    private static void collect(CommandNode<CommandSourceStack> node, Set<CommandNode<CommandSourceStack>> nodes) {
        if (nodes.add(node)) {
            for (var child : node.getChildren()) {
                CommandRegistry.collect(child, nodes);
            }
        }
    }

    /**
     * Finds the nodes below the node that were not there before. Only the top new node of a branch is recorded,
     * because removing it removes the nodes below it.
     *
     * @param node the node to search below
     * @param path the path of the node, empty for the root
     * @param before the nodes that were there before
     * @param added receives the new nodes with their parents
     */
    private static void findAdded(CommandNode<CommandSourceStack> node, String path, Set<CommandNode<CommandSourceStack>> before, List<NodeEdge> added) {
        for (var child : node.getChildren()) {
            var childPath = path.isEmpty() ? child.getName() : path + " " + child.getName();
            if (!before.contains(child)) {
                added.add(new NodeEdge(path.isEmpty() ? null : node, child, childPath));
            } else {
                CommandRegistry.findAdded(child, childPath, before, added);
            }
        }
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
     * @param owner the ID of the addon that registered it, or {@code null} if no addon registered it
     * @param registrant the registrant
     * @param nodes the paths of the nodes that the registrant added to a dispatcher
     * @param edges the nodes that the registrant added, with their parents, for each dispatcher. Use
     *     {@link #edgesOf(CommandNode)} and {@link #removeEdgesOf(CommandNode)}.
     */
    private record Registrant(
            @Nullable String owner,
            Consumer<CommandDispatcher<CommandSourceStack>> registrant,
            Set<String> nodes,
            List<DispatcherEdges> edges
    ) {

        /**
         * Gets the edges of a dispatcher, and adds an empty list for it if it has none. A dispatcher is found by the
         * identity of its root node, because Brigadier gives a node a hash code and an equality from its children,
         * which change when a command is added. Removes the entries of the dispatchers that are gone.
         *
         * @param root the root node of the dispatcher
         * @return the list of the edges of the dispatcher, which the caller can add to
         */
        List<NodeEdge> edgesOf(CommandNode<CommandSourceStack> root) {
            synchronized (this.edges) {
                this.edges.removeIf(entry -> entry.root().get() == null);
                for (var entry : this.edges) {
                    if (entry.root().get() == root) {
                        return entry.edges();
                    }
                }

                var entry = new DispatcherEdges(new WeakReference<>(root), new CopyOnWriteArrayList<>());
                this.edges.add(entry);
                return entry.edges();
            }
        }

        /**
         * Removes the edges of a dispatcher, found by the identity of its root node.
         *
         * @param root the root node of the dispatcher
         * @return the edges, or {@code null} if the registrant added no nodes to the dispatcher
         */
        @Nullable List<NodeEdge> removeEdgesOf(CommandNode<CommandSourceStack> root) {
            synchronized (this.edges) {
                for (var iterator = this.edges.iterator(); iterator.hasNext(); ) {
                    var entry = iterator.next();
                    if (entry.root().get() == root) {
                        iterator.remove();
                        return entry.edges();
                    }
                }
                return null;
            }
        }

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

    /**
     * Holds the nodes that a registrant added to one dispatcher. The root node is a weak reference, so that a
     * dispatcher that the server no longer uses can go.
     *
     * @param root the root node of the dispatcher
     * @param edges the added nodes, with their parents
     */
    private record DispatcherEdges(WeakReference<CommandNode<CommandSourceStack>> root, List<NodeEdge> edges) {}

    /**
     * Holds a command node that a registrant added and the node it was added to.
     *
     * @param parent the node that holds the added node, or {@code null} for the root node of the dispatcher, so that
     *     the edge does not keep the root node in memory
     * @param child the added node
     * @param path the names of the nodes from the root to the added node, separated by spaces
     */
    private record NodeEdge(@Nullable CommandNode<CommandSourceStack> parent, CommandNode<CommandSourceStack> child, String path) {}
}
