package de.waterdu.atlantis.mod.plugin;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.plugin.reflection.PluginField;
import de.waterdu.atlantis.mod.plugin.reflection.PluginMethod;
import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.java.JavaPluginLoader;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.InvocationTargetException;
import java.net.URLClassLoader;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Gives reflective access to the classes, fields and methods of Bukkit plugins on a hybrid server. Create instances
 * with {@link PluginBridgeFactory}.
 */
public class PluginBridge {

    private static final List<String> SERVER_IMPLEMENTATIONS = List.of("org.bukkit.craftbukkit.CraftServer", "org.bukkit.craftbukkit.v1_21_R1.CraftServer");

    private final String name;
    private final JavaPlugin plugin;
    private final List<?> loaders;
    private final Map<String, ClassLookup> classes = new ConcurrentHashMap<>();
    private final Map<Class<?>, Map<String, PluginField<?>>> fields = new ConcurrentHashMap<>();
    private final Map<Class<?>, Map<String, PluginMethod<?>>> methods = new ConcurrentHashMap<>();

    /**
     * Creates a bridge for the plugin and reads the class loaders of all plugins from its plugin loader.
     *
     * @param name the name of the plugin
     * @throws IllegalPluginAccessException if the plugin is not loaded and enabled
     */
    protected PluginBridge(String name) throws NoSuchMethodException, NoSuchFieldException, InvocationTargetException, IllegalAccessException {
        var found = PluginBridge.findPlugin(name);
        if (found == null || !found.isEnabled()) {
            throw new IllegalPluginAccessException("No such enabled plugin: " + name);
        }

        this.name = name;
        this.plugin = (JavaPlugin) found;
        var method = JavaPlugin.class.getDeclaredMethod("getPluginLoader");
        method.setAccessible(true);
        var pluginLoader = (JavaPluginLoader) method.invoke((Object) this.plugin, new Object[0]);
        var field = pluginLoader.getClass().getDeclaredField("loaders");
        field.setAccessible(true);
        this.loaders = (List<?>) field.get(pluginLoader);
    }

    /**
     * Checks if the Bukkit server exists. On a hybrid server, it does not exist yet while mods are constructed.
     *
     * @return {@code true} if {@link Bukkit#getServer()} is set
     */
    public static boolean isServerReady() {
        return Bukkit.getServer() != null;
    }

    /**
     * Checks if a Bukkit server implementation (CraftBukkit) is present, which is the case on a hybrid server. The
     * Bukkit API alone, as in tests, does not count.
     *
     * @return {@code true} if a CraftBukkit server class is present
     */
    public static boolean isServerImplementationPresent() {
        for (var name : SERVER_IMPLEMENTATIONS) {
            try {
                Class.forName(name, false, PluginBridge.class.getClassLoader());
                return true;
            } catch (ClassNotFoundException | LinkageError e) {
                // noop
            }
        }
        return false;
    }

    /**
     * Checks if the plugin is loaded and enabled. Call this only after the Bukkit server exists.
     *
     * @param name the name of the plugin, in any case
     * @return {@code true} if the plugin is loaded and enabled
     */
    public static boolean canMake(String name) {
        var plugin = PluginBridge.findPlugin(name);
        return plugin != null && plugin.isEnabled();
    }

    /**
     * Finds a loaded plugin by name. Call this only after the Bukkit server exists.
     *
     * @param name the name of the plugin, in any case
     * @return the plugin, or {@code null} if no plugin has the name
     */
    public static @Nullable Plugin findPlugin(String name) {
        return PluginBridge.findPlugin(Bukkit.getPluginManager(), name);
    }

    /**
     * Finds a loaded plugin by name. It tries the exact name first, then any plugin whose name differs only in case,
     * because {@link PluginManager#getPlugin(String)} is case-sensitive.
     *
     * @param manager the plugin manager
     * @param name the name of the plugin, in any case
     * @return the plugin, or {@code null} if no plugin has the name
     */
    @VisibleForTesting
    static @Nullable Plugin findPlugin(PluginManager manager, String name) {
        var exact = manager.getPlugin(name);
        if (exact != null) {
            return exact;
        }

        for (var plugin : manager.getPlugins()) {
            if (plugin.getName().equalsIgnoreCase(name)) {
                return plugin;
            }
        }

        return null;
    }

    /**
     * Checks if the plugin of this bridge is still the loaded and enabled plugin with its name. After a plugin is
     * reloaded, the plugin with the name is a new instance, and the bridge is out of date.
     *
     * @return {@code true} if the bridge can be used
     */
    public boolean isCurrent() {
        var current = PluginBridge.findPlugin(this.name);
        return current == this.plugin && current.isEnabled();
    }

    /**
     * Searches the class loaders of all plugins and caches the result, also when no loader has the class. A loader
     * that does not have the class is skipped without a message. An error is logged only if no loader has it.
     */
    public @Nullable Class<?> findClass(String classpath) {
        return this.classes.computeIfAbsent(classpath, s -> {
            for (var o : this.loaders) {
                try {
                    var c = ((URLClassLoader) o).loadClass(classpath);
                    if (c != null) {
                        return new ClassLookup(c);
                    }
                } catch (ClassNotFoundException ignored) {
                } catch (Exception | LinkageError e) {
                    AtlantisLogger.debug("Failed to load class {} from a plugin class loader: {}", classpath, e.getMessage());
                }
            }

            AtlantisLogger.error("Failed to find class {} in any plugin, searched for plugin {}", classpath, this.plugin);
            return new ClassLookup(null);
        }).type();
    }

    /**
     * Finds a field that the class declares itself. Inherited fields are not found.
     */
    @SuppressWarnings("unchecked")
    public <T> @Nullable PluginField<T> findField(Class<?> clazz, String field) {
        return (PluginField<T>) (this.fields.computeIfAbsent(clazz, k -> new ConcurrentHashMap<>()).computeIfAbsent(field, s -> {
            try {
                return PluginField.wrap(clazz.getName() + "#" + s, clazz.getDeclaredField(s));
            } catch (Exception e) {
                AtlantisLogger.error("Failed to find field {} in plugin {}: {}", field, this.plugin, e.getMessage());
                return null;
            }
        }));
    }

    /**
     * Uses the method name and the parameter types as the cache identifier, so overloads do not collide.
     */
    public <T> @Nullable PluginMethod<T> findMethod(Class<?> clazz, String method, Class<?>... parameters) {
        var identifier = method + Arrays.stream(parameters).map(Class::getName).collect(Collectors.joining(",", "(", ")"));
        return this.findMethod(clazz, identifier, method, parameters);
    }

    /**
     * Finds a method that the class declares itself. Inherited methods are not found.
     *
     * @param identifier the cache key for the method. Give each overload its own identifier.
     */
    @SuppressWarnings("unchecked")
    public <T> @Nullable PluginMethod<T> findMethod(Class<?> clazz, String identifier, String method, Class<?>... parameters) {
        return (PluginMethod<T>) (this.methods.computeIfAbsent(clazz, k -> new ConcurrentHashMap<>()).computeIfAbsent(identifier, s -> {
            try {
                return PluginMethod.wrap(clazz.getName() + "#" + identifier, clazz.getDeclaredMethod(method, parameters));
            } catch (Exception e) {
                AtlantisLogger.error("Failed to find method {} in plugin {}: {}", identifier, this.plugin, e.getMessage());
                return null;
            }
        }));
    }

    /**
     * The result of a class search, kept also when no loader has the class.
     *
     * @param type the class, or {@code null} if no loader has it
     */
    private record ClassLookup(@Nullable Class<?> type) {}
}
