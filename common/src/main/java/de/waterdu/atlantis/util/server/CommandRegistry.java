package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.level.runtime.HybridLevels;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Holds the command registrants that the loaders run on each command dispatcher. A registrant that an addon registers
 * belongs to the addon. The teardown of the addon removes the registrant and the top-level command nodes that it added.
 * <p>
 * A registrant records the nodes that it added to each dispatcher, and the top-level node objects of all its builds. A
 * refresh or a teardown removes these nodes, by identity, from every dispatcher that holds them: the dispatchers that
 * the registrant ran on and the live dispatcher. A refresh keeps the nodes of every dispatcher that is neither live nor
 * the target, such as the one that a {@code /reload} builds. A hybrid server such as Arclight copies the top-level nodes of its source
 * dispatcher into a new live dispatcher, so a node can be in a dispatcher that the registrant never ran on. On
 * Arclight, the registrants run on the source dispatcher, and {@link HybridCommands} puts the change into the command
 * map and builds the live dispatcher again.
 */
public final class CommandRegistry {

    private static final List<Registrant> REGISTRANTS = new CopyOnWriteArrayList<>();
    private static final String[] NODE_MAPS = {"children", "literals", "arguments"};
    private static final Set<String> WARNED_ARGUMENTS = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<@Nullable Registrant> RUNNING = new ThreadLocal<>();
    private static @Nullable List<MethodHandle> nodeMapGetters;
    private static final AtomicBoolean HYBRID_WARNED = new AtomicBoolean();
    private static volatile @Nullable HybridCommands hybrid;
    private static volatile boolean mapFailed;

    private CommandRegistry() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * The loaders run the registrant for each dispatcher that they build, so it can run more than once. If an addon
     * registers the registrant while a server runs, the registrant also runs at once: on the live dispatcher, or on
     * Arclight on the source dispatcher of its command map, which then builds the live dispatcher again.
     *
     * @param registrant the registrant that adds commands to a dispatcher
     */
    public static void register(Consumer<CommandDispatcher<CommandSourceStack>> registrant) {
        var owner = AddonOwnership.callerAddon();
        var entry = new Registrant(owner, registrant, ConcurrentHashMap.newKeySet(), new ArrayList<>(), new ArrayList<>());
        REGISTRANTS.add(entry);

        if (owner == null) {
            return;
        }

        AddonContext.of(owner).record(() -> CommandRegistry.remove(entry));
        var server = CommandRegistry.server();
        if (server != null) {
            CommandRegistry.update(server, List.of(entry), true, false);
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
     * live dispatcher and from each other dispatcher that holds them, then sends the new command tree to the online
     * players.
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
        CommandRegistry.removeFromDispatchers(removed);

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
     * Removes the registrant and its command nodes from every dispatcher that holds them.
     *
     * @param registrant the registrant
     */
    private static void remove(Registrant registrant) {
        if (REGISTRANTS.remove(registrant)) {
            CommandRegistry.removeFromDispatchers(List.of(registrant));
        }
    }

    /**
     * Runs the registrant again: the nodes that it added before are removed from the live dispatcher, then it adds its
     * nodes again, and the players get the new tree. On Arclight, the nodes are also removed from the source dispatcher
     * of its command map, the registrant runs there, and the live dispatcher is built again from the map. Use it when
     * the commands of a registrant change, for example after the config that names them loaded. Does nothing if no
     * server runs or the registrant is not registered.
     *
     * @param registrant the registrant that {@link #register(Consumer)} got
     */
    public static void refresh(Consumer<CommandDispatcher<CommandSourceStack>> registrant) {
        var server = CommandRegistry.server();
        if (server == null) {
            return;
        }

        var entries = new ArrayList<Registrant>();
        for (var entry : REGISTRANTS) {
            if (entry.registrant() == registrant) {
                entries.add(entry);
            }
        }

        CommandRegistry.update(server, entries, true, true);
    }

    /**
     * Sets the connection to the command map of a hybrid server, for tests.
     *
     * @param value the connection, or {@code null} to find it again from the server
     */
    static void hybridForTesting(@Nullable HybridCommands value) {
        hybrid = value;
        mapFailed = false;
        HYBRID_WARNED.set(false);
    }

    /**
     * Checks if a node is a top-level node that the registrant that runs now added in one of its builds. While a
     * registrant runs, {@link CommandRegistration#free} does not count such a node as another command.
     *
     * @param node the node
     * @return {@code true} if the running registrant added the node
     */
    static boolean isOwnNode(CommandNode<CommandSourceStack> node) {
        var registrant = RUNNING.get();
        return registrant != null && registrant.owns(node);
    }

    /**
     * Removes the command nodes of the registrants from every dispatcher that holds them and sends the new tree to the
     * players.
     *
     * @param registrants the registrants
     */
    private static void removeFromDispatchers(Collection<Registrant> registrants) {
        var server = CommandRegistry.server();
        if (server == null || registrants.isEmpty()) {
            return;
        }

        CommandRegistry.update(server, registrants, false, true);
    }

    /**
     * Removes the nodes of the registrants, runs the registrants again if asked, and gives the players the change.
     * <ul>
     *     <li>A teardown ({@code rerun} is {@code false}) removes the nodes from every dispatcher that holds them.</li>
     *     <li>A rerun removes them only from the live dispatcher and the target dispatcher, and keeps them in other
     *     dispatchers, such as the one that a {@code /reload} builds on a worker thread.</li>
     * </ul>
     * On Arclight, after it has built its own live dispatcher, the target is its source dispatcher, and
     * {@link #publish} updates the command map and builds the live dispatcher again. Elsewhere, the target is the live
     * dispatcher.
     *
     * @param server the server
     * @param registrants the registrants
     * @param rerun {@code true} to run the registrants again after the removal
     * @param resend {@code true} to send the command tree to the players when no hybrid publish sends it
     */
    private static void update(MinecraftServer server, Collection<Registrant> registrants, boolean rerun, boolean resend) {
        var connection = CommandRegistry.hybrid();
        var live = server.getCommands().getDispatcher();
        var source = CommandRegistry.source(connection, server, live);
        var target = source == null ? live : source;
        var roots = List.<CommandNode<CommandSourceStack>>of(live.getRoot(), target.getRoot());
        var changed = false;
        for (var registrant : registrants) {
            changed |= CommandRegistry.detach(registrant, roots, !rerun);
        }

        var added = new ArrayList<CommandNode<CommandSourceStack>>();
        if (rerun) {
            for (var registrant : registrants) {
                for (var edge : CommandRegistry.run(registrant, target)) {
                    changed = true;
                    if (edge.parent() == null) {
                        added.add(edge.child());
                    }
                }
            }
        }

        if (source != null && changed) {
            CommandRegistry.publish(connection, server, registrants, added);
            return;
        }

        if (resend) {
            CommandRegistry.resendCommands();
        }
    }

    /**
     * Gives the command change to the players of Arclight, on the server thread: the command map gets the added nodes
     * in place of the old nodes of the registrants, and the live dispatcher is built again. A name that the map refuses
     * is logged. If the map fails, it logs one warning and stops the use of the map. Then, and after an earlier
     * failure, the new nodes go into the live dispatcher too, and the players get it.
     *
     * @param connection the connection to the command map
     * @param server the server
     * @param registrants the registrants whose nodes changed
     * @param added the top-level nodes that the registrants added to the source dispatcher
     */
    private static void publish(HybridCommands connection, MinecraftServer server, Collection<Registrant> registrants, List<CommandNode<CommandSourceStack>> added) {
        var current = Collections.newSetFromMap(new IdentityHashMap<CommandNode<CommandSourceStack>, Boolean>());
        current.addAll(added);
        Predicate<CommandNode<CommandSourceStack>> stale = node -> !current.contains(node) && CommandRegistry.ownedByAny(registrants, node);
        Runnable task = () -> {
            if (!mapFailed) {
                try {
                    for (var name : connection.publish(server, stale, added)) {
                        CommandRegistry.warnRefused(registrants, added, name);
                    }

                    return;
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    mapFailed = true;
                    CommandRegistry.warnHybridFailure(e);
                }
            }

            CommandRegistry.mirror(server, added);
            CommandRegistry.resendCommands();
        };

        if (server.isSameThread()) {
            task.run();
        } else {
            server.execute(task);
        }
    }

    /**
     * Adds the nodes to the live dispatcher, each only if no command has its name there.
     *
     * @param server the server
     * @param added the top-level nodes
     */
    private static void mirror(MinecraftServer server, List<CommandNode<CommandSourceStack>> added) {
        var root = server.getCommands().getDispatcher().getRoot();
        for (var node : added) {
            if (root.getChild(node.getName()) == null) {
                root.addChild(node);
            }
        }
    }

    /**
     * Logs that a plugin command has a name of a command, so that players can use the command under that name only
     * through {@code /minecraft:<name>}.
     *
     * @param registrants the registrants whose nodes changed
     * @param added the top-level nodes that the registrants added
     * @param name the name that the command map refused
     */
    private static void warnRefused(Collection<Registrant> registrants, List<CommandNode<CommandSourceStack>> added, String name) {
        String owner = null;
        for (var node : added) {
            if (!node.getName().equals(name)) {
                continue;
            }

            for (var registrant : registrants) {
                if (registrant.owns(node)) {
                    owner = registrant.owner();
                }
            }
        }

        var command = (owner == null ? "The command /" : owner + "'s command /") + name;
        AtlantisLogger.warn("{} does not use the name /{}, because a plugin command already has that name. Players can use it only through /minecraft:{}. Choose another name.", command, name, name);
    }

    /**
     * Checks if one of the registrants added a top-level node in one of its builds.
     *
     * @param registrants the registrants
     * @param node the node
     * @return {@code true} if a registrant added the node
     */
    private static boolean ownedByAny(Collection<Registrant> registrants, CommandNode<CommandSourceStack> node) {
        for (var registrant : registrants) {
            if (registrant.owns(node)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Gets the source dispatcher of Arclight, if it is not the live dispatcher. It stays in use after the command map
     * fails, so that the console, whose commands Arclight parses on the source dispatcher, keeps the changes.
     *
     * @param connection the connection to the command map
     * @param server the server
     * @param live the live dispatcher
     * @return the source dispatcher, or {@code null} if the server is not Arclight, Arclight has not built its own live
     *     dispatcher yet, or the source dispatcher cannot be read
     */
    private static @Nullable CommandDispatcher<CommandSourceStack> source(HybridCommands connection, MinecraftServer server, CommandDispatcher<CommandSourceStack> live) {
        if (connection == HybridCommands.NONE) {
            return null;
        }

        try {
            var source = connection.source(server);
            return source == null || source.getRoot() == live.getRoot() ? null : source;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            hybrid = HybridCommands.NONE;
            CommandRegistry.warnHybridFailure(e);
            return null;
        }
    }

    /**
     * Gets the connection to the command map of the server. It is {@link HybridCommands#NONE} if the server is not
     * Arclight, the only hybrid that Atlantis supports (see {@link HybridLevels#isSupportedHybrid()}): other hybrids
     * get only the changes to the dispatchers, not to the command map. On Arclight, it is found only after the Bukkit
     * server exists.
     *
     * @return the connection
     */
    private static HybridCommands hybrid() {
        var value = hybrid;
        if (value != null) {
            return value;
        }

        if (!Mods.modLoader().isHybrid() || !HybridLevels.isSupportedHybrid()) {
            hybrid = HybridCommands.NONE;
            return HybridCommands.NONE;
        }

        if (!BukkitCommands.isServerPresent()) {
            return HybridCommands.NONE;
        }

        value = new BukkitCommands();
        hybrid = value;
        return value;
    }

    /**
     * Logs one warning, the first time that the command map or the source dispatcher of Arclight fails.
     *
     * @param error the error
     */
    private static void warnHybridFailure(Throwable error) {
        if (!HYBRID_WARNED.compareAndSet(false, true)) {
            return;
        }
        AtlantisLogger.warn("Atlantis cannot update the command map of this hybrid server, so command changes do not go into the map. After the server builds its commands again from the map, for example at /reload, players can get the old versions of changed addon commands until a restart.", error);
    }

    /**
     * Removes the command nodes that the registrant added. Each top-level node of one of its builds is removed from
     * the given root nodes, such as the live dispatcher, which can hold a copy of the node. Each node that the
     * registrant recorded is removed from its parent in the dispatcher that it was added to: for a teardown in every
     * dispatcher, else only in the given ones, and the records of the other dispatchers stay. A node is removed only if
     * its parent still holds that same node object, so a node that another mod put in its place stays.
     *
     * @param registrant the registrant
     * @param roots the root nodes of the live and the target dispatcher
     * @param everyDispatcher {@code true} for a teardown, to remove the nodes from every dispatcher
     * @return {@code true} if a node was removed
     */
    private static boolean detach(Registrant registrant, List<CommandNode<CommandSourceStack>> roots, boolean everyDispatcher) {
        var changed = false;
        try {
            for (var entry : registrant.takeEdges(root -> everyDispatcher || CommandRegistry.containsSame(roots, root))) {
                var root = entry.root().get();
                for (var edge : entry.edges()) {
                    var parent = edge.parent() == null ? root : edge.parent();
                    if (parent != null) {
                        changed |= CommandRegistry.removeChild(parent, edge.child());
                    }
                }
            }

            for (var root : roots) {
                for (var child : List.copyOf(root.getChildren())) {
                    if (registrant.owns(child)) {
                        changed |= CommandRegistry.removeChild(root, child);
                    }
                }
            }
        } catch (Throwable e) {
            TridentLogger.error("Cannot remove commands " + registrant.nodes() + " from the command dispatcher", e);
        }

        return changed;
    }

    /**
     * Checks if a list holds an object, by identity.
     *
     * @param roots the list
     * @param root the object
     * @return {@code true} if the list holds the same object
     */
    private static boolean containsSame(List<CommandNode<CommandSourceStack>> roots, CommandNode<CommandSourceStack> root) {
        for (var candidate : roots) {
            if (candidate == root) {
                return true;
            }
        }
        return false;
    }

    /**
     * Removes a node from its parent, if the parent holds that same node object under the name of the node.
     *
     * @param parent the parent node
     * @param child the node to remove
     * @return {@code true} if the node was removed
     * @throws Throwable if the node maps cannot be read
     */
    private static boolean removeChild(CommandNode<CommandSourceStack> parent, CommandNode<CommandSourceStack> child) throws Throwable {
        var name = child.getName();
        if (parent.getChild(name) != child) {
            return false;
        }

        for (var getter : CommandRegistry.nodeMapGetters()) {
            @SuppressWarnings("unchecked")
            var map = (Map<String, ?>) getter.invoke(parent);
            if (map.get(name) == child) {
                map.remove(name);
            }
        }
        return true;
    }

    /**
     * Runs the registrant on the dispatcher and records each node that it added, with its parent, also below an
     * existing command. While it runs, {@link #isOwnNode} knows the registrant.
     *
     * @param registrant the registrant
     * @param dispatcher the dispatcher
     * @return the added nodes, with their parents
     */
    private static List<NodeEdge> run(Registrant registrant, CommandDispatcher<CommandSourceStack> dispatcher) {
        var before = Collections.newSetFromMap(new IdentityHashMap<CommandNode<CommandSourceStack>, Boolean>());
        CommandRegistry.collect(dispatcher.getRoot(), before);
        var previous = RUNNING.get();
        RUNNING.set(registrant);
        try {
            registrant.registrant().accept(dispatcher);
        } finally {
            if (previous == null) {
                RUNNING.remove();
            } else {
                RUNNING.set(previous);
            }
        }

        var added = new ArrayList<NodeEdge>();
        CommandRegistry.findAdded(dispatcher.getRoot(), "", before, added);
        registrant.edgesOf(dispatcher.getRoot()).addAll(added);

        for (var edge : added) {
            registrant.nodes().add(edge.path());
            if (edge.parent() == null) {
                registrant.remember(edge.child());
            }
        }

        CommandRegistry.warnAboutArgumentTypes(registrant, added);
        return added;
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
     *     {@link #edgesOf(CommandNode)} and {@link #takeEdges(Predicate)}.
     * @param history the top-level nodes of all builds of the registrant, held weakly. Use {@link #remember} and
     *     {@link #owns}.
     */
    private record Registrant(
            @Nullable String owner,
            Consumer<CommandDispatcher<CommandSourceStack>> registrant,
            Set<String> nodes,
            List<DispatcherEdges> edges,
            List<WeakReference<CommandNode<CommandSourceStack>>> history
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
         * Removes the edges of the dispatchers that are gone and of the dispatchers that the filter accepts.
         *
         * @param filter accepts the root nodes of the dispatchers whose edges to take
         * @return the taken edges of each dispatcher
         */
        List<DispatcherEdges> takeEdges(Predicate<CommandNode<CommandSourceStack>> filter) {
            synchronized (this.edges) {
                var taken = new ArrayList<DispatcherEdges>();
                for (var iterator = this.edges.iterator(); iterator.hasNext(); ) {
                    var entry = iterator.next();
                    var root = entry.root().get();
                    if (root == null || filter.test(root)) {
                        iterator.remove();
                        taken.add(entry);
                    }
                }
                return taken;
            }
        }

        /**
         * Records a top-level node of a build. Removes the entries of the nodes that are gone.
         *
         * @param node the node
         */
        void remember(CommandNode<CommandSourceStack> node) {
            synchronized (this.history) {
                this.history.removeIf(reference -> reference.get() == null);
                this.history.add(new WeakReference<>(node));
            }
        }

        /**
         * Checks if the node is a top-level node of one of the builds, by identity.
         *
         * @param node the node
         * @return {@code true} if the registrant added the node
         */
        boolean owns(CommandNode<CommandSourceStack> node) {
            synchronized (this.history) {
                for (var reference : this.history) {
                    if (reference.get() == node) {
                        return true;
                    }
                }
                return false;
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
