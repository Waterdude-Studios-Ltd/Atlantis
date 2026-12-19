package de.waterdu.atlantis.permission;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Holds the known permission nodes of each owner, a mod or an addon. Nodes come from the permission manifest of a jar
 * ({@link #MANIFEST}), from the {@link DynamicPermissions} providers that the manifest names, and from
 * {@link Permissions#declare}. The loaders register the known nodes where the platform needs it. A node that is not
 * known still works, with the default of the check.
 */
public final class PermissionRegistry {

    /**
     * The path of the permission manifest in a jar. The {@code de.waterdu.atlantis.permissions} Gradle plugin writes it.
     */
    public static final String MANIFEST = "META-INF/atlantis/permissions.json";

    /**
     * The owner of nodes that {@link Permissions#declare} adds outside of an addon.
     */
    public static final String DECLARED = "declared";

    private static final int FORMAT = 1;
    private static final long CONFIG_WAIT_SECONDS = 10;
    private static final Pattern NODE = Pattern.compile("[a-z0-9_-]+(\\.[a-z0-9_-]+)+");

    private static final Map<String, Map<String, Declaration>> DECLARATIONS = new LinkedHashMap<>();
    private static final Map<String, List<Provider>> PROVIDERS = new LinkedHashMap<>();
    private static final List<Consumer<Node>> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile Map<String, Node> nodes = Map.of();

    private PermissionRegistry() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks the syntax of a node: lowercase segments of letters, digits, {@code _} and {@code -}, at least two of
     * them, joined by dots.
     *
     * @param node the node to check
     * @return {@code true} if the node is valid
     */
    public static boolean isValid(String node) {
        return NODE.matcher(node).matches();
    }

    /**
     * Reads a permission manifest and replaces the manifest nodes and the providers of the owner with its content. The
     * nodes that the owner added with {@link Permissions#declare} stay, and so do the nodes of the providers that the
     * new manifest still names. A manifest that cannot be read is logged and changes nothing.
     *
     * @param owner the mod or addon that the manifest belongs to
     * @param manifest the bytes of the manifest
     * @param classLoader loads the classes of the providers
     */
    public static void load(String owner, byte[] manifest, ClassLoader classLoader) {
        Manifest parsed;
        try {
            parsed = PermissionRegistry.parse(owner, new String(manifest, StandardCharsets.UTF_8), classLoader);
        } catch (RuntimeException e) {
            AtlantisLogger.error("Cannot read the permission manifest of {}: {}", owner, e.toString());
            return;
        }

        synchronized (PermissionRegistry.class) {
            var declarations = new LinkedHashMap<String, Declaration>();
            for (var declaration : parsed.declarations()) {
                declarations.put(declaration.node(), declaration);
            }

            var providers = parsed.providers().stream().map(Provider::name).toList();
            for (var previous : DECLARATIONS.getOrDefault(owner, Map.of()).values()) {
                if (previous.source() == Source.DECLARED || (previous.source() == Source.PROVIDER && providers.contains(previous.provider()))) {
                    declarations.putIfAbsent(previous.node(), previous);
                }
            }

            DECLARATIONS.put(owner, declarations);
            PROVIDERS.put(owner, new ArrayList<>(parsed.providers()));
            PermissionRegistry.rebuild();
        }
    }

    /**
     * Parses a permission manifest. Invalid nodes are logged and skipped.
     *
     * @param owner the mod or addon that the manifest belongs to
     * @param json the text of the manifest
     * @param classLoader loads the classes of the providers
     * @return the nodes and providers of the manifest
     * @throws RuntimeException if the text is not JSON, or the manifest has an unknown format or a wrong structure
     */
    static Manifest parse(String owner, String json, ClassLoader classLoader) {
        var root = JsonParser.parseString(json).getAsJsonObject();
        var format = root.has("format") ? root.get("format").getAsInt() : 0;
        if (format != FORMAT) {
            throw new IllegalStateException("format " + format + " is not supported, Atlantis reads format " + FORMAT);
        }

        var declarations = new ArrayList<Declaration>();
        if (root.has("nodes")) {
            for (var element : root.getAsJsonArray("nodes")) {
                var object = element.getAsJsonObject();
                var node = object.get("node").getAsString();
                if (!PermissionRegistry.isValid(node)) {
                    AtlantisLogger.warn("Skipped the permission node '{}' of {}, it is not valid.", node, owner);
                    continue;
                }

                declarations.add(new Declaration(node, PermissionRegistry.fallback(object), owner, Source.SITE));
            }
        }

        var providers = new ArrayList<Provider>();
        if (root.has("providers")) {
            for (var element : root.getAsJsonArray("providers")) {
                var object = element.getAsJsonObject();
                var fallback = PermissionRegistry.fallback(object);
                providers.add(new Provider(owner, object.get("class").getAsString(), object.get("method").getAsString(), fallback == null ? PermissionDefault.GAMEMASTER : fallback, classLoader));
            }
        }

        return new Manifest(declarations, providers);
    }

    /**
     * Reads the {@code default} of a manifest entry.
     *
     * @param object the manifest entry
     * @return the default, or {@code null} if the entry has none
     * @throws IllegalArgumentException if the default is not a {@link PermissionDefault}
     */
    private static @Nullable PermissionDefault fallback(JsonObject object) {
        var element = object.get("default");
        return element == null || element.isJsonNull() ? null : PermissionDefault.valueOf(element.getAsString());
    }

    /**
     * Adds a node to the owner. A node that is not valid is logged and skipped.
     *
     * @param owner the owner of the node
     * @param node the node
     * @param fallback the default of the node
     * @return {@code true} if the node was added
     */
    static boolean declare(String owner, String node, PermissionDefault fallback) {
        if (!PermissionRegistry.isValid(node)) {
            AtlantisLogger.warn("Skipped the permission node '{}' of {}, it is not valid.", node, owner);
            return false;
        }

        synchronized (PermissionRegistry.class) {
            DECLARATIONS.computeIfAbsent(owner, key -> new LinkedHashMap<>()).put(node, new Declaration(node, fallback, owner, Source.DECLARED));
            PermissionRegistry.rebuild();
        }

        return true;
    }

    /**
     * Logs once that the permission groups of older Atlantis versions are not used anymore, if their folder exists.
     *
     * @param configDir the config folder of the loader
     */
    public static void noteRemovedGroups(Path configDir) {
        var groups = configDir.resolve("atlantis").resolve("permissions");
        if (Files.isDirectory(groups)) {
            AtlantisLogger.info("Atlantis does not use the permission groups in {} anymore. Each permission is now a node of its own: grant nodes with a permission mod such as LuckPerms, and see /atlantis permissions for the known nodes.", groups);
        }
    }

    /**
     * Removes all nodes and providers of the owner, for example when an addon is torn down.
     *
     * @param owner the owner to remove
     * @return the number of removed nodes and providers
     */
    public static int remove(String owner) {
        synchronized (PermissionRegistry.class) {
            var declarations = DECLARATIONS.remove(owner);
            var providers = PROVIDERS.remove(owner);
            var removed = (declarations == null ? 0 : declarations.size()) + (providers == null ? 0 : providers.size());
            if (declarations != null || providers != null) {
                PermissionRegistry.rebuild();
            }

            return removed;
        }
    }

    /**
     * @param owner the owner to count
     * @return the number of nodes and providers of the owner
     */
    public static synchronized int countOwnedBy(String owner) {
        var declarations = DECLARATIONS.get(owner);
        var providers = PROVIDERS.get(owner);
        return (declarations == null ? 0 : declarations.size()) + (providers == null ? 0 : providers.size());
    }

    /**
     * Calls the {@link DynamicPermissions} providers of every owner, with {@link #runProviders(Predicate, Consumer)}.
     * Before it calls the providers of an owner, it waits up to {@value #CONFIG_WAIT_SECONDS} seconds for the configs
     * of the owner to be read.
     */
    public static void runProviders() {
        PermissionRegistry.runProviders(owner -> true, PermissionRegistry::awaitConfigs);
    }

    /**
     * Calls the {@link DynamicPermissions} providers of one owner, like {@link #runProviders()}.
     *
     * @param owner the mod or addon whose providers to call
     */
    public static void runProviders(String owner) {
        PermissionRegistry.runProviders(owner::equals, PermissionRegistry::awaitConfigs);
    }

    /**
     * Waits up to {@value #CONFIG_WAIT_SECONDS} seconds for the configs of the owner to be read.
     *
     * @param owner the mod or addon whose configs to wait for
     */
    private static void awaitConfigs(String owner) {
        try {
            AtlantisConfig.reads(owner).get(CONFIG_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            AtlantisLogger.warn("The configs of {} are not read after {} seconds. Its permission providers run without them.", owner, CONFIG_WAIT_SECONDS);
        } catch (ExecutionException e) {
            AtlantisLogger.warn("A config of {} could not be read. Its permission providers run without it: {}", owner, e.getCause().toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Calls the {@link DynamicPermissions} providers of every owner and replaces the nodes that they gave before.
     * Before it calls the providers of an owner, it waits for the configs of the owner to be read, with
     * {@code configsRead}. A provider that fails is logged and keeps its earlier nodes.
     *
     * @param owners selects the owners whose providers to call
     * @param configsRead waits until the configs of an owner are read
     */
    public static void runProviders(Predicate<String> owners, Consumer<String> configsRead) {
        List<Provider> providers;
        synchronized (PermissionRegistry.class) {
            providers = PROVIDERS.values().stream().flatMap(Collection::stream).filter(provider -> owners.test(provider.owner())).toList();
        }

        var waited = new ArrayList<String>();
        for (var provider : providers) {
            if (!waited.contains(provider.owner())) {
                configsRead.accept(provider.owner());
                waited.add(provider.owner());
            }

            Map<String, PermissionDefault> provided;
            try {
                provided = provider.call();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                var cause = e instanceof InvocationTargetException target && target.getCause() != null ? target.getCause() : e;
                AtlantisLogger.error("The permission provider {} of {} failed: {}", provider.name(), provider.owner(), cause.toString());
                continue;
            }

            synchronized (PermissionRegistry.class) {
                var declarations = DECLARATIONS.computeIfAbsent(provider.owner(), key -> new LinkedHashMap<>());
                declarations.values().removeIf(declaration -> declaration.source() == Source.PROVIDER && provider.name().equals(declaration.provider()));
                for (var entry : provided.entrySet()) {
                    if (!PermissionRegistry.isValid(entry.getKey())) {
                        AtlantisLogger.warn("Skipped the permission node '{}' of the provider {}, it is not valid.", entry.getKey(), provider.name());
                        continue;
                    }

                    declarations.putIfAbsent(entry.getKey(), new Declaration(entry.getKey(), entry.getValue(), provider.owner(), Source.PROVIDER, provider.name()));
                }

                PermissionRegistry.rebuild();
            }
        }
    }

    /**
     * @return the known nodes, sorted by name
     */
    public static Collection<Node> nodes() {
        return PermissionRegistry.nodes.values();
    }

    /**
     * @param node the node to find
     * @return the known node with that name, or {@code null} if no node has that name
     */
    public static @Nullable Node find(String node) {
        return PermissionRegistry.nodes.get(node);
    }

    /**
     * Adds a listener that gets each node that is new or whose default changed. The listener gets the known nodes at
     * once.
     *
     * @param listener the listener
     */
    public static void listen(Consumer<Node> listener) {
        LISTENERS.add(listener);
        PermissionRegistry.nodes.values().forEach(listener);
    }

    /**
     * Removes all nodes, providers and listeners.
     */
    public static synchronized void clearForTesting() {
        DECLARATIONS.clear();
        PROVIDERS.clear();
        LISTENERS.clear();
        PermissionRegistry.nodes = Map.of();
    }

    /**
     * Merges the declarations of all owners into the known nodes and tells the listeners about the changed nodes. When
     * owners give the same node different defaults, the stricter default is kept and a warning is logged. A node that
     * no owner gives a default gets {@link PermissionDefault#GAMEMASTER}.
     */
    private static void rebuild() {
        var merged = new TreeMap<String, Node>();
        for (var declarations : DECLARATIONS.values()) {
            for (var declaration : declarations.values()) {
                merged.merge(declaration.node(), Node.of(declaration), Node::merge);
            }
        }

        var previous = PermissionRegistry.nodes;
        PermissionRegistry.nodes = Collections.unmodifiableMap(merged);
        for (var node : merged.values()) {
            var before = previous.get(node.node());
            if (before == null || before.fallback() != node.fallback()) {
                if (node.conflicting()) {
                    AtlantisLogger.warn("The owners {} give the permission node {} different defaults. It uses the stricter default {}.", node.owners(), node.node(), node.fallback());
                }

                LISTENERS.forEach(listener -> listener.accept(node));
            }
        }
    }

    /**
     * Shows where a declaration comes from.
     */
    public enum Source {

        SITE,
        PROVIDER,
        DECLARED,
    }

    /**
     * A node that one owner declares.
     *
     * @param node the node
     * @param fallback the default, or {@code null} if the declaring check has none
     * @param owner the mod or addon that declares the node
     * @param source where the declaration comes from
     * @param provider the provider of a {@link Source#PROVIDER} declaration, otherwise {@code null}
     */
    public record Declaration(String node, @Nullable PermissionDefault fallback, String owner, Source source, @Nullable String provider) {

        /**
         * Creates a declaration that no provider made.
         *
         * @param node the node
         * @param fallback the default, or {@code null} if the declaring check has none
         * @param owner the mod or addon that declares the node
         * @param source where the declaration comes from
         */
        public Declaration(String node, @Nullable PermissionDefault fallback, String owner, Source source) {
            this(node, fallback, owner, source, null);
        }
    }

    /**
     * A known node, merged from the declarations of all owners.
     *
     * @param node the node
     * @param fallback the stricter default of the owners, or {@link PermissionDefault#GAMEMASTER} if no owner gives
     *     one
     * @param declared {@code true} if at least one owner gives a default
     * @param conflicting {@code true} if owners give different defaults
     * @param owners the mods and addons that declare the node, sorted
     */
    public record Node(String node, PermissionDefault fallback, boolean declared, boolean conflicting, List<String> owners) {

        /**
         * Creates the node of a single declaration.
         *
         * @param declaration the declaration
         * @return the node
         */
        static Node of(Declaration declaration) {
            var declared = declaration.fallback() != null;
            return new Node(declaration.node(), declared ? declaration.fallback() : PermissionDefault.GAMEMASTER, declared, false, List.of(declaration.owner()));
        }

        /**
         * Merges two declarations of the same node.
         *
         * @param first the first node
         * @param second the second node
         * @return the merged node
         */
        static Node merge(Node first, Node second) {
            var owners = new ArrayList<>(first.owners());
            for (var owner : second.owners()) {
                if (!owners.contains(owner)) {
                    owners.add(owner);
                }
            }

            owners.sort(Comparator.naturalOrder());
            if (!first.declared() || !second.declared()) {
                var declared = first.declared() ? first : second;
                return new Node(first.node(), declared.fallback(), declared.declared(), first.conflicting() || second.conflicting(), List.copyOf(owners));
            }

            var conflicting = first.conflicting() || second.conflicting() || first.fallback() != second.fallback();
            return new Node(first.node(), first.fallback().stricter(second.fallback()), true, conflicting, List.copyOf(owners));
        }
    }

    /**
     * The content of a permission manifest.
     *
     * @param declarations the nodes of the manifest
     * @param providers the providers of the manifest
     */
    record Manifest(List<Declaration> declarations, List<Provider> providers) {
    }

    /**
     * A {@link DynamicPermissions} method of an owner.
     *
     * @param owner the mod or addon of the method
     * @param className the binary name of the class of the method
     * @param method the name of the method
     * @param fallback the default of each node of a returned collection
     * @param classLoader loads the class
     */
    record Provider(String owner, String className, String method, PermissionDefault fallback, ClassLoader classLoader) {

        /**
         * @return {@code class#method}
         */
        String name() {
            return this.className + "#" + this.method;
        }

        /**
         * Calls the method.
         *
         * @return the nodes and their defaults
         * @throws ReflectiveOperationException if the method cannot be found or called
         * @throws IllegalStateException if the method is not static or returns something else than a collection or a
         *     map
         */
        Map<String, PermissionDefault> call() throws ReflectiveOperationException {
            var clazz = Class.forName(this.className, true, this.classLoader);
            var method = clazz.getDeclaredMethod(this.method);
            if (!Modifier.isStatic(method.getModifiers())) {
                throw new IllegalStateException("the method is not static");
            }

            method.setAccessible(true);
            var result = method.invoke(null);
            var nodes = new LinkedHashMap<String, PermissionDefault>();
            switch (result) {
                case null -> {
                }
                case Collection<?> collection -> {
                    for (var node : collection) {
                        nodes.put(String.valueOf(node), this.fallback);
                    }
                }
                case Map<?, ?> map -> {
                    for (var entry : map.entrySet()) {
                        nodes.put(String.valueOf(entry.getKey()), entry.getValue() instanceof PermissionDefault fallback ? fallback : this.fallback);
                    }
                }
                default -> throw new IllegalStateException("the method returns " + result.getClass().getName() + ", not a Collection or a Map");
            }

            return nodes;
        }
    }
}
