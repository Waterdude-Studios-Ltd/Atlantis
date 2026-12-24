package de.waterdu.atlantis.trident.mixin;

import de.waterdu.atlantis.trident.TridentHost;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.reload.AddonDiff;
import de.waterdu.atlantis.trident.reload.TridentInstrumentation;
import de.waterdu.atlantis.trident.reload.TridentRedefinitionListener;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.IClassTracker;
import org.spongepowered.asm.service.IMixinService;
import org.spongepowered.asm.service.MixinService;
import org.spongepowered.asm.service.ServiceNotAvailableError;

import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Changes the mixins of addons at runtime and builds the new bytes of their loaded targets. All access to the internals
 * of Mixin for this is in this class.
 * <p>
 * Each operation changes the state of Mixin and builds the bytes of every loaded target before it returns. If a step
 * fails, it restores the state of Mixin and throws, so a broken mixin changes nothing. The returned {@link Change} then
 * redefines the targets with {@link Change#apply()}, or restores the state of Mixin with {@link Change#discard()}.
 * <p>
 * Tested with Mixin 0.8.7 (Fabric's {@code sponge-mixin} 0.16.3 on Fabric Loader 0.17.2, and 0.16.4 on NeoForge
 * 21.1 with FML 4.0.45 and ModLauncher 11.0.5).
 */
public final class AddonMixinReloader {

    /**
     * The reason that each error of this class gives when Mixin cannot apply a change at runtime.
     */
    public static final String RESTART_REQUIRED = "mixin structure changes need a restart";

    private static final String GENERATION_SEPARATOR = "@";
    private static final String TRANSFORMER_PACKAGE = "org.spongepowered.asm.mixin.transformer.";
    private static final String MIXIN_AGENT = "org.spongepowered.tools.agent.MixinAgent";

    private static final ThreadLocal<Boolean> PREPARING = ThreadLocal.withInitial(() -> false);
    private static final Set<String> REGISTERED = ConcurrentHashMap.newKeySet();

    private static volatile @Nullable Access access;

    private AddonMixinReloader() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gives Mixin the new bytes of mixin classes whose changes are limited to method bodies, and builds the new bytes
     * of their loaded targets. Mixin refuses changes to inner classes, interfaces, targets and priority. Added or
     * removed members pass this step, but a stock JVM refuses them in {@link Change#apply()}.
     *
     * @param mixins the new bytes of each changed mixin class, by binary class name
     * @param retransformTarget builds the bytes of a loaded target with the current mixins, normally
     *     {@link TridentHost#retransformTarget(String)}
     * @return the change, with the new bytes of each loaded target
     * @throws IllegalStateException if Mixin refuses a change or a target cannot be built, after the state of Mixin is
     *     restored
     */
    public static Change reloadBodies(Map<String, byte[]> mixins, Function<String, byte[]> retransformTarget) {
        if (mixins.isEmpty()) {
            return new Change("", Map.of(), () -> {});
        }

        var access = AddonMixinReloader.access();
        var transformer = AddonMixinReloader.transformer();
        var saved = new LinkedHashMap<IMixinInfo, Object>();
        Runnable undo = () -> {
            synchronized (access.processor()) {
                saved.forEach(access::setState);
            }
        };

        var configs = new LinkedHashSet<String>();
        var targets = new LinkedHashSet<String>();
        try {
            synchronized (access.processor()) {
                for (var entry : mixins.entrySet()) {
                    var name = AddonMixinReloader.binaryName(entry.getKey());
                    var info = access.findMixin(name);
                    if (info == null) {
                        throw new IllegalStateException("Mixin " + name + " is not part of a selected mixin config");
                    }

                    saved.put(info, access.state(info));
                    var node = new ClassNode();
                    new ClassReader(entry.getValue()).accept(node, ClassReader.EXPAND_FRAMES);
                    transformer.reload(name, node).forEach(target -> targets.add(AddonMixinReloader.binaryName(target)));
                    configs.add(info.getConfig().getName());
                }
            }

            return new Change(String.join(", ", configs), AddonMixinReloader.build(targets, retransformTarget), undo);
        } catch (Throwable e) {
            undo.run();
            throw AddonMixinReloader.failure("Failed to reload mixins " + String.join(", ", mixins.keySet()), e);
        }
    }

    /**
     * Adds a new mixin config of an addon, decorates it with the ID of the addon and makes Mixin select it. If targets
     * of the config are loaded already, it builds their new bytes when the JVM allows schema changes on redefinition.
     * Otherwise it warns that only the targets that are not loaded yet get the mixins.
     * <p>
     * Mixin registers each config name only once, so a config that failed to load needs a new name, for example from
     * {@link #generationName(String, int)}.
     *
     * @param addonId the ID of the addon that owns the config
     * @param config the resource name of the config
     * @param retransformTarget builds the bytes of a loaded target with the current mixins
     * @return the change, with the new bytes of each loaded target
     * @throws IllegalStateException if the config cannot be added or a target cannot be built, after the config is
     *     removed again
     */
    public static Change addConfig(String addonId, String config, Function<String, byte[]> retransformTarget) {
        var access = AddonMixinReloader.access();
        AddonMixinReloader.requireUnknown(access, config);
        AddonMixinReloader.requireResource(config);

        try {
            var info = AddonMixinReloader.add(access, addonId, config);
            var targets = new LinkedHashSet<>(info.getTargets());
            if (!TridentInstrumentation.capabilities().enhancedRedefinition()) {
                var loaded = AddonMixinReloader.loadedClasses(targets).keySet();
                if (!loaded.isEmpty()) {
                    TridentLogger.warn("Mixin config {} only applies to targets that load from now on, the JVM cannot add its mixins to loaded targets: {}", config, String.join(", ", loaded));
                }

                return new Change(config, Map.of(), () -> AddonMixinReloader.removeQuietly(access, config));
            }

            return new Change(config, AddonMixinReloader.build(targets, retransformTarget), () -> AddonMixinReloader.removeQuietly(access, config));
        } catch (Throwable e) {
            AddonMixinReloader.removeQuietly(access, config);
            throw AddonMixinReloader.failure("Failed to add mixin config " + config, e);
        }
    }

    /**
     * Replaces a mixin config of an addon with a new generation of it. It removes the old config from Mixin, adds the
     * new config, decorates it with the ID of the addon and makes Mixin select it. Then it builds the bytes of every
     * loaded target of the old and the new config. This needs a JVM that allows schema changes on redefinition.
     * <p>
     * Mixin reads the new config through {@link MixinService} as a resource with the name
     * {@code newConfigResourceName}, for example {@code example.mixins.json@3} (see
     * {@link #generationName(String, int)}). The class source of the addon must serve the config of the new generation
     * under that name. Each name can be used only once.
     *
     * @param addonId the ID of the addon that owns the configs
     * @param oldConfig the current name of the config in Mixin
     * @param newConfigResourceName the resource name of the new config
     * @param retransformTarget builds the bytes of a loaded target with the current mixins
     * @return the change, with the new bytes of each loaded target
     * @throws IllegalStateException if the JVM does not allow schema changes, a config cannot be replaced or a target
     *     cannot be built, after the old config is restored
     */
    public static Change replaceConfig(String addonId, String oldConfig, String newConfigResourceName, Function<String, byte[]> retransformTarget) {
        AddonMixinReloader.requireEnhancedRedefinition();
        var access = AddonMixinReloader.access();
        AddonMixinReloader.requireUnknown(access, newConfigResourceName);
        AddonMixinReloader.requireResource(newConfigResourceName);

        Removal removal;
        synchronized (access.processor()) {
            removal = access.remove(oldConfig);
        }

        try {
            var info = AddonMixinReloader.add(access, addonId, newConfigResourceName);
            var targets = new LinkedHashSet<>(removal.targets());
            targets.addAll(info.getTargets());
            var bytes = AddonMixinReloader.build(targets, retransformTarget);
            return new Change(newConfigResourceName, bytes, () -> {
                synchronized (access.processor()) {
                    access.remove(newConfigResourceName);
                    removal.restore();
                }
            });
        } catch (Throwable e) {
            synchronized (access.processor()) {
                AddonMixinReloader.removeQuietly(access, newConfigResourceName);
                removal.restore();
            }

            throw AddonMixinReloader.failure("Failed to replace mixin config " + oldConfig + " with " + newConfigResourceName, e);
        }
    }

    /**
     * Removes a mixin config from Mixin and builds the bytes of its loaded targets without its mixins, for example
     * when an addon unloads. If targets are loaded, this needs a JVM that allows schema changes on redefinition.
     *
     * @param config the current name of the config in Mixin
     * @param retransformTarget builds the bytes of a loaded target with the current mixins
     * @return the change, with the new bytes of each loaded target
     * @throws IllegalStateException if the config cannot be removed or a target cannot be built, after the config is
     *     restored
     */
    public static Change removeConfig(String config, Function<String, byte[]> retransformTarget) {
        var access = AddonMixinReloader.access();
        Removal removal;
        synchronized (access.processor()) {
            removal = access.remove(config);
        }

        try {
            if (!AddonMixinReloader.loadedClasses(removal.targets()).isEmpty()) {
                AddonMixinReloader.requireEnhancedRedefinition();
            }

            return new Change(config, AddonMixinReloader.build(removal.targets(), retransformTarget), () -> {
                synchronized (access.processor()) {
                    removal.restore();
                }
            });
        } catch (Throwable e) {
            synchronized (access.processor()) {
                removal.restore();
            }

            throw AddonMixinReloader.failure("Failed to remove mixin config " + config, e);
        }
    }

    /**
     * Gets the binary names of the targets of a selected mixin config.
     *
     * @param config the name of the config in Mixin
     * @return the names of the targets, or an empty set if Mixin has not selected the config
     */
    public static Set<String> targetsOf(String config) {
        var info = AddonMixinReloader.access().findConfig(config);
        return info == null ? Set.of() : new LinkedHashSet<>(info.getTargets());
    }

    /**
     * Gets the binary names of the mixin classes of a selected mixin config.
     *
     * @param config the name of the config in Mixin
     * @return the names of the mixin classes, or an empty set if Mixin has not selected the config
     */
    public static Set<String> mixinsOf(String config) {
        var access = AddonMixinReloader.access();
        var result = new LinkedHashSet<String>();
        var info = access.findConfig(config);
        if (info != null) {
            access.mixins(info).forEach(mixin -> result.add(mixin.getClassName()));
        }

        return result;
    }

    /**
     * Finds the selected mixin config that applies a mixin class. This also finds a mixin that the plugin of a config
     * added.
     *
     * @param mixinClassName the binary name of the mixin class
     * @return the name of the config, or {@code null} if Mixin applies the class for no selected config
     */
    public static @Nullable String configOf(String mixinClassName) {
        var access = AddonMixinReloader.access();
        synchronized (access.processor()) {
            var mixin = access.findMixin(AddonMixinReloader.binaryName(mixinClassName));
            return mixin == null ? null : mixin.getConfig().getName();
        }
    }

    /**
     * Checks if a mixin class of a selected config correctly applies to nothing: the config declares it for the other
     * side, or {@link #hasNoTarget} is true for it. A change of such a class needs no change of a target.
     *
     * @param mixinClassName the binary name of the mixin class
     * @return {@code true} if a selected config declares the class and it applies to nothing. {@code false} if no
     *     selected config declares it, or if Mixin should have applied it
     */
    @ApiStatus.Internal
    public static boolean appliesToNothing(String mixinClassName) {
        var access = AddonMixinReloader.access();
        var name = AddonMixinReloader.binaryName(mixinClassName);
        List<Object> configs;
        synchronized (access.processor()) {
            configs = List.copyOf(access.configs());
        }

        for (var config : configs) {
            if (access.allDeclaredMixins(config).contains(name)) {
                return !access.declaredMixins(config).contains(name) || AddonMixinReloader.hasNoTarget(access, (IMixinConfig) config, name);
            }
        }

        return false;
    }

    /**
     * Checks if a mixin class that Mixin did not prepare has nothing to apply to: the plugin of its config declines
     * each of its targets, or the target does not exist. It asks the plugin again, as Mixin does not keep the answers.
     * A mixin class that cannot be read or that names no target is broken, so the result is {@code false}.
     *
     * @param access the access to the internals of Mixin
     * @param config the selected config of the mixin class
     * @param mixin the binary name of the mixin class
     * @return {@code true} if the mixin class correctly applies to nothing
     */
    private static boolean hasNoTarget(Access access, IMixinConfig config, String mixin) {
        return AddonMixinReloader.withContextClassLoader(() -> {
            try {
                var classes = access.service(config).getBytecodeProvider();
                var targets = AddonDiff.mixinTargets(classes.getClassNode(mixin, true));
                var plugin = config.getPlugin();
                for (var declared : targets) {
                    var target = access.remapClassName(config, mixin, declared);
                    if ((plugin == null || plugin.shouldApplyMixin(target, mixin)) && AddonMixinReloader.exists(classes, target)) {
                        return false;
                    }
                }

                return !targets.isEmpty();
            } catch (ClassNotFoundException | IOException | RuntimeException | LinkageError e) {
                TridentLogger.debug("Failed to read the targets of mixin {}: {}", mixin, e.toString());
                return false;
            }
        });
    }

    /**
     * Checks if a class exists, in the same way as Mixin looks for a target. It does not load the class.
     *
     * @param classes the bytecode provider of Mixin
     * @param className the binary name of the class
     * @return {@code true} if the provider can read the class
     * @throws IOException if the class exists but cannot be read
     */
    private static boolean exists(IClassBytecodeProvider classes, String className) throws IOException {
        try {
            return classes.getClassNode(className, true) != null;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * Finds the classes that are loaded through the class loader that Mixin transforms. It does not load classes.
     *
     * @param classNames the binary names of the classes
     * @return the loaded classes, by binary name, in the order of the names
     */
    public static Map<String, Class<?>> loadedClasses(Collection<String> classNames) {
        var service = MixinService.getService();
        var tracker = service.getClassTracker();
        var provider = service.getClassProvider();
        var result = new LinkedHashMap<String, Class<?>>();
        AddonMixinReloader.withContextClassLoader(() -> {
            for (var className : classNames) {
                var name = AddonMixinReloader.binaryName(className);
                if (tracker == null || !tracker.isClassLoaded(name)) {
                    continue;
                }

                try {
                    result.put(name, provider.findClass(name, false));
                } catch (ClassNotFoundException | LinkageError e) {
                    TridentLogger.debug("Mixin tracks {} as loaded, but it cannot be found", name);
                }
            }

            return null;
        });
        return result;
    }

    /**
     * Checks if Mixin applied mixins to the class when it loaded, for example an addon class that another addon targets
     * on Fabric. Without a Mixin service, as in a unit test, no class has mixins.
     *
     * @param className the binary name of the class
     * @return {@code true} if mixins were applied to the class
     */
    public static boolean hasAppliedMixins(String className) {
        try {
            var info = ClassInfo.fromCache(className.replace('.', '/'));
            return info != null && !info.getAppliedMixins().isEmpty();
        } catch (RuntimeException | LinkageError | ServiceNotAvailableError e) {
            return false;
        }
    }

    /**
     * Records the names of mixin configs that Trident gives to Mixin with {@link Mixins#addConfiguration(String)}.
     * Mixin keeps each name in a private set and ignores a second registration of it, also after the config is
     * removed, so {@link #isNameUsed(String)} must know every name that Trident gave.
     *
     * @param names the names of the configs
     */
    static void registered(Collection<String> names) {
        REGISTERED.addAll(names);
    }

    /**
     * Checks if Mixin has seen a config with the name. Mixin keeps every name that it registered, also of configs that
     * failed later or that Trident removed, and refuses to register a name again.
     *
     * @param name the name of the config
     * @return {@code true} if the name cannot be used for a new config
     */
    public static boolean isNameUsed(String name) {
        if (REGISTERED.contains(name)) {
            return true;
        }

        for (var config : Mixins.getConfigs()) {
            if (config.getName().equals(name)) {
                return true;
            }
        }
        return AddonMixinReloader.access().findConfig(name) != null;
    }

    /**
     * Creates the name of a generation of a mixin config, for example {@code example.mixins.json@3}.
     *
     * @param config the resource name of the config in the addon
     * @param generation the generation of the addon
     * @return the name of the config for the generation
     */
    public static String generationName(String config, int generation) {
        return AddonMixinReloader.baseName(config) + GENERATION_SEPARATOR + generation;
    }

    /**
     * Removes the generation suffix from the name of a mixin config.
     *
     * @param config the name of the config, with or without a generation suffix
     * @return the resource name of the config in the addon
     */
    public static String baseName(String config) {
        var index = config.lastIndexOf(GENERATION_SEPARATOR);
        return index < 0 ? config : config.substring(0, index);
    }

    /**
     * Adds a config to Mixin, decorates it and makes Mixin select it. It holds the monitor of the processor of Mixin
     * until the config is selected, so that no class that loads on another thread iterates the configs while they
     * change, or selects the config with the normal class tracker.
     * <p>
     * Mixin refuses to prepare a mixin whose target is loaded already ("loaded too early"). While Mixin selects the
     * config, the config uses a service whose class tracker reports no class as loaded, so that Trident can build
     * and redefine the loaded targets.
     * <p>
     * Mixin also skips a mixin class that another config declared, and only logs some broken mixins. So this method
     * fails if Mixin did not prepare a mixin class that the config declares for this side, unless the mixin has nothing
     * to apply to (see {@link #hasNoTarget}), which is normal for a conditional mixin.
     *
     * @param access the access to the internals of Mixin
     * @param addonId the ID of the addon that owns the config
     * @param config the resource name of the config
     * @return the selected config
     * @throws Throwable if the config cannot be decorated or Mixin does not select it
     */
    private static IMixinConfig add(Access access, String addonId, String config) throws Throwable {
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        thread.setContextClassLoader(AddonMixinReloader.class.getClassLoader());
        try {
            AddonMixinReloader.registered(List.of(config));
            Object loaded;
            Set<String> taken;
            synchronized (access.processor()) {
                AddonMixins.create(config);
                AddonMixins.decorate(Map.of(config, addonId));
                loaded = AddonMixinReloader.loadedConfig(config);
                if (loaded == null) {
                    throw new IllegalStateException("Mixin could not read mixin config " + config + ", see the Mixin errors in the log");
                }

                taken = access.declaredMixins(loaded);
                taken.retainAll(access.globalMixins());

                var service = access.service(loaded);
                access.setService(loaded, AddonMixinReloader.untracked(service));
                PREPARING.set(true);
                try {
                    AddonMixins.select(access.processor());
                } finally {
                    PREPARING.set(false);
                    access.setService(loaded, service);
                }
            }

            var selected = access.findConfig(config);
            if (selected == null) {
                throw new IllegalStateException("Mixin did not select mixin config " + config + ", see the Mixin errors in the log");
            }

            var missing = access.declaredMixins(loaded);
            access.mixins(selected).forEach(mixin -> missing.remove(mixin.getClassName()));
            var declaredTwice = missing.stream().filter(taken::contains).toList();
            if (!declaredTwice.isEmpty()) {
                throw new IllegalStateException("Mixin did not prepare the mixin classes " + String.join(", ", declaredTwice) + " of mixin config " + config + ", another mixin config declares them");
            }

            missing.removeIf(mixin -> AddonMixinReloader.hasNoTarget(access, selected, mixin));
            if (!missing.isEmpty()) {
                throw new IllegalStateException("Mixin did not prepare the mixin classes " + String.join(", ", missing) + " of mixin config " + config + ", see the Mixin errors in the log");
            }

            return selected;
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /**
     * Finds the config object that Mixin created for a config name with {@link Mixins#addConfiguration(String)}.
     *
     * @param config the name of the config
     * @return the config object, or {@code null} if Mixin has no config with the name
     * @throws Throwable if the config of a handle cannot be read
     */
    private static @Nullable Object loadedConfig(String config) throws Throwable {
        for (Object handle : Mixins.getConfigs()) {
            var type = handle.getClass();
            var info = (IMixinConfig) AddonMixins.lookup(type).findVirtual(type, "getConfig", MethodType.methodType(IMixinConfig.class)).invoke(handle);
            if (info.getName().equals(config)) {
                return info;
            }
        }

        return null;
    }

    /**
     * Wraps a Mixin service so that its class tracker reports no class as loaded while Trident prepares a config on
     * this thread. At all other times, the wrapper acts as the service. The mixins that Mixin prepares keep the
     * wrapper.
     *
     * @param service the service of the config
     * @return the wrapper
     */
    private static IMixinService untracked(IMixinService service) {
        var tracker = service.getClassTracker();
        var loader = IMixinService.class.getClassLoader();
        var untrackedTracker = tracker == null ? null : (IClassTracker) Proxy.newProxyInstance(loader, new Class<?>[] {IClassTracker.class}, (proxy, method, args) -> {
            if (PREPARING.get() && method.getName().equals("isClassLoaded") && method.getParameterCount() == 1) {
                return false;
            }
            return AddonMixinReloader.delegate(tracker, method, args);
        });
        return (IMixinService) Proxy.newProxyInstance(loader, new Class<?>[] {IMixinService.class}, (proxy, method, args) -> {
            if (method.getName().equals("getClassTracker") && method.getParameterCount() == 0) {
                return untrackedTracker;
            }
            return AddonMixinReloader.delegate(service, method, args);
        });
    }

    /**
     * Calls a method on the object that a proxy wraps.
     *
     * @param target the wrapped object
     * @param method the method
     * @param args the arguments, or {@code null} if there are none
     * @return the result of the method
     * @throws Throwable what the method throws
     */
    private static @Nullable Object delegate(Object target, Method method, Object @Nullable [] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * Removes a config from Mixin if it is there, also if Mixin has not selected it, and logs instead of throwing.
     *
     * @param access the access to the internals of Mixin
     * @param config the name of the config
     */
    private static void removeQuietly(Access access, String config) {
        synchronized (access.processor()) {
            Mixins.getConfigs().removeIf(handle -> handle.getName().equals(config));
            if (access.findConfig(config) == null) {
                return;
            }

            try {
                access.remove(config);
            } catch (RuntimeException e) {
                TridentLogger.error("Failed to remove mixin config " + config + " from Mixin", e);
            }
        }
    }

    /**
     * Builds the bytes of the loaded targets.
     *
     * @param targets the binary names of the targets
     * @param retransformTarget builds the bytes of a loaded target with the current mixins
     * @return the new bytes, by loaded target class
     */
    private static Map<Class<?>, byte[]> build(Collection<String> targets, Function<String, byte[]> retransformTarget) {
        var result = new LinkedHashMap<Class<?>, byte[]>();
        AddonMixinReloader.loadedClasses(targets).forEach((name, type) -> {
            var bytes = retransformTarget.apply(name);
            if (bytes == null || bytes.length == 0) {
                throw new IllegalStateException("No bytes for mixin target " + name);
            }

            result.put(type, bytes);
        });
        return result;
    }

    /**
     * Gets the active Mixin transformer.
     *
     * @return the transformer
     * @throws IllegalStateException if there is no active transformer
     */
    private static IMixinTransformer transformer() {
        if (MixinEnvironment.getCurrentEnvironment().getActiveTransformer() instanceof IMixinTransformer transformer) {
            return transformer;
        }
        throw new IllegalStateException("There is no active Mixin transformer, " + RESTART_REQUIRED);
    }

    /**
     * Checks if the hot-swap agent of Mixin is active. When it is, its class file transformer applies the mixins again
     * to the bytes of every redefined class.
     *
     * @return {@code true} if {@code mixin.hotSwap} is set and the Mixin jar is loaded as a Java agent
     */
    private static boolean isMixinAgentActive() {
        if (!MixinEnvironment.getCurrentEnvironment().getOption(MixinEnvironment.Option.HOT_SWAP)) {
            return false;
        }

        try {
            var type = Class.forName(MIXIN_AGENT, false, ClassInfo.class.getClassLoader());
            return AddonMixins.lookup(type).findStaticGetter(type, "instrumentation", Instrumentation.class).invoke() != null;
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError error) {
                throw error;
            }

            return true;
        }
    }

    /**
     * Gets the access to the internals of Mixin, and creates it on the first call.
     *
     * @return the access
     * @throws IllegalStateException if the internals of this Mixin version are different
     */
    private static Access access() {
        var current = access;
        if (current == null) {
            synchronized (AddonMixinReloader.class) {
                current = access;
                if (current == null) {
                    current = Access.create();
                    access = current;
                }
            }
        }

        return current;
    }

    /**
     * Makes sure that the JVM allows schema changes on redefinition.
     *
     * @throws IllegalStateException if it does not
     */
    private static void requireEnhancedRedefinition() {
        if (!TridentInstrumentation.capabilities().enhancedRedefinition()) {
            throw new IllegalStateException(RESTART_REQUIRED + ": the JVM does not allow schema changes on redefinition (use the JetBrains Runtime with -XX:+AllowEnhancedClassRedefinition and the Atlantis agent)");
        }
    }

    /**
     * Makes sure that Mixin does not know a config with the name yet.
     *
     * @param access the access to the internals of Mixin
     * @param config the name of the config
     * @throws IllegalStateException if Mixin knows the config
     */
    private static void requireUnknown(Access access, String config) {
        if (access.findConfig(config) != null) {
            throw new IllegalStateException("Mixin already has a mixin config named " + config + ", use the name of a new generation");
        }
    }

    /**
     * Makes sure that Mixin can read the config as a resource.
     *
     * @param config the resource name of the config
     * @throws IllegalStateException if the resource does not exist
     */
    private static void requireResource(String config) {
        var found = AddonMixinReloader.withContextClassLoader(() -> {
            try (var stream = MixinService.getService().getResourceAsStream(config)) {
                return stream != null;
            } catch (IOException e) {
                return false;
            }
        });
        if (!found) {
            throw new IllegalStateException("Mixin cannot read the mixin config resource " + config + ", the class source of the addon must serve it");
        }
    }

    /**
     * Runs a task with the class loader of Atlantis as the context class loader, because some Mixin services find
     * classes and resources through it.
     *
     * @param task the task
     * @param <T> the type of the result
     * @return the result of the task
     */
    private static <T> T withContextClassLoader(Supplier<T> task) {
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        thread.setContextClassLoader(AddonMixinReloader.class.getClassLoader());
        try {
            return task.get();
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    /**
     * Converts an internal or binary class name to a binary class name.
     *
     * @param className the class name
     * @return the binary class name
     */
    private static String binaryName(String className) {
        return className.replace('/', '.');
    }

    /**
     * Creates the exception for a failed mixin change.
     *
     * @param message what failed
     * @param cause the cause
     * @return the exception to throw
     */
    private static IllegalStateException failure(String message, Throwable cause) {
        AddonMixins.rethrowVirtualMachineError(cause);
        return new IllegalStateException(message + ", " + RESTART_REQUIRED + ": " + cause, cause);
    }

    /**
     * Redefines classes with {@link TridentInstrumentation#redefine(Map)}, so that the
     * {@link TridentRedefinitionListener} knows that the change comes from Trident.
     *
     * @param definitions the new bytes, by loaded class
     * @param message what failed, for the exception
     * @throws IllegalStateException if the agent is not loaded or the JVM refuses the redefinition
     */
    private static void redefine(Map<Class<?>, byte[]> definitions, String message) {
        var result = TridentInstrumentation.redefine(definitions);
        if (!result.success()) {
            throw new IllegalStateException(message + ", " + RESTART_REQUIRED + ": " + result.message(), result.error());
        }
    }

    /**
     * Holds the new bytes of the loaded targets of a mixin change, after the state of Mixin has changed.
     */
    public static final class Change {

        private final String config;
        private final Map<Class<?>, byte[]> targets;
        private final Runnable undo;

        /**
         * Creates a change.
         *
         * @param config the names of the changed configs, for the log
         * @param targets the new bytes, by loaded target class
         * @param undo restores the state of Mixin before the change
         */
        private Change(String config, Map<Class<?>, byte[]> targets, Runnable undo) {
            this.config = config;
            this.targets = Collections.unmodifiableMap(targets);
            this.undo = undo;
        }

        /**
         * @return the names of the changed configs
         */
        public String config() {
            return this.config;
        }

        /**
         * @return the new bytes, by loaded target class
         */
        public Map<Class<?>, byte[]> targets() {
            return this.targets;
        }

        /**
         * Redefines all loaded targets with their new bytes in one call, with the instrumentation of the Atlantis
         * agent. If the redefinition fails, it restores the state of Mixin.
         *
         * @throws IllegalStateException if the agent is not loaded or the JVM refuses the redefinition
         */
        public void apply() {
            if (this.targets.isEmpty()) {
                return;
            }

            if (AddonMixinReloader.isMixinAgentActive()) {
                this.undo.run();
                throw new IllegalStateException("Mixin's hot-swap agent is active (-Dmixin.hotSwap with Mixin as -javaagent), it would apply the mixins a second time on each redefinition. Remove it to let Trident redefine mixin targets");
            }

            try {
                AddonMixinReloader.redefine(this.targets, "The JVM refused to redefine the targets of mixin config " + this.config);
            } catch (RuntimeException | Error e) {
                this.undo.run();
                throw e;
            }

            var names = new ArrayList<String>(this.targets.size());
            this.targets.keySet().forEach(type -> names.add(type.getName()));
            TridentLogger.info("Retransformed {} target(s) for mixin config {}: {}", names.size(), this.config, String.join(", ", names));
        }

        /**
         * Restores the state of Mixin before the change, if the targets are not redefined. After {@link #apply()},
         * the targets keep the changed mixins until they are built and redefined again.
         */
        public void discard() {
            this.undo.run();
        }

        /**
         * Undoes an applied change: restores the state of Mixin before the change, then builds the targets again and
         * redefines them, so that they lose the changed mixins.
         *
         * @param retransformTarget builds the bytes of a loaded target with the current mixins
         * @throws IllegalStateException if a target cannot be built or the JVM refuses the redefinition
         */
        public void revert(Function<String, byte[]> retransformTarget) {
            this.undo.run();

            if (this.targets.isEmpty()) {
                return;
            }

            var names = new ArrayList<String>(this.targets.size());
            this.targets.keySet().forEach(type -> names.add(type.getName()));
            var bytes = AddonMixinReloader.build(names, retransformTarget);
            AddonMixinReloader.redefine(bytes, "The JVM refused to restore the targets of mixin config " + this.config);
        }
    }

    /**
     * Holds a config that was removed from Mixin, to put it back.
     *
     * @param access the access to the internals of Mixin
     * @param config the removed config
     * @param pending {@code true} if the config was in the pending list of the processor
     * @param targetMixins the mixins removed from the class info of each target
     * @param mixinInfos the class infos of the mixin classes removed from the cache of Mixin, by internal name
     * @param mixinClasses the names of the mixin classes removed from the global mixin list of Mixin, also of those
     *     that Mixin did not apply
     */
    private record Removal(Access access, Object config, boolean pending, Map<ClassInfo, List<IMixinInfo>> targetMixins, Map<String, ClassInfo> mixinInfos, Set<String> mixinClasses) {

        /**
         * @return the binary names of the targets of the removed config
         */
        Set<String> targets() {
            return new LinkedHashSet<>(((IMixinConfig) this.config).getTargets());
        }

        /**
         * Puts the config back into Mixin. The caller holds the monitor of the processor.
         */
        void restore() {
            var list = this.pending ? this.access.pendingConfigs() : this.access.configs();
            if (!list.contains(this.config)) {
                list.add(this.config);
                list.sort(null);
            }

            this.targetMixins.forEach((target, mixins) -> this.access.targetMixins(target).addAll(mixins));
            this.access.classInfoCache().putAll(this.mixinInfos);
            this.access.globalMixins().addAll(this.mixinClasses);
        }
    }

    /**
     * Gives access to the private members of Mixin that this class needs.
     *
     * @param processor the processor of the active Mixin transformer
     * @param configsGetter reads the list of selected configs of the processor
     * @param pendingConfigsGetter reads the list of pending configs of the processor
     * @param configMixinsGetter reads the list of mixins of a config
     * @param mixinState reads and writes the state of a mixin, which holds its class node
     * @param classInfoMixinsGetter reads the set of mixins that target a class
     * @param classInfoCache the cache of class infos of Mixin, by internal name
     * @param globalMixins the names of all mixin classes that a config has declared. Mixin skips a mixin class that
     *     is in this set when it prepares a config
     * @param configService reads and writes the service of a config, which the config gives to its new mixins
     * @param configPackageGetter reads the mixin package of a config
     * @param declaredMixinsGetters read the lists of mixin class names that a config declares: for all sides, for
     *     the client and for the server
     * @param classNameRemapper maps the name of a target with the reference map of a config, as Mixin does
     */
    private record Access(Object processor, MethodHandle configsGetter, MethodHandle pendingConfigsGetter, MethodHandle configMixinsGetter, VarHandle mixinState, MethodHandle classInfoMixinsGetter, Map<String, ClassInfo> classInfoCache, Set<String> globalMixins, VarHandle configService, MethodHandle configPackageGetter, List<MethodHandle> declaredMixinsGetters, MethodHandle classNameRemapper) {

        /**
         * Creates the access with private lookups into the transformer package of Mixin.
         *
         * @return the access
         * @throws IllegalStateException if a member is missing or not accessible
         */
        @SuppressWarnings("unchecked")
        static Access create() {
            try {
                var processor = AddonMixins.processor();
                if (processor == null) {
                    throw new IllegalStateException("there is no active Mixin transformer");
                }

                var processorType = processor.getClass();
                var loader = ClassInfo.class.getClassLoader();
                var configType = Class.forName(TRANSFORMER_PACKAGE + "MixinConfig", false, loader);
                var mixinType = Class.forName(TRANSFORMER_PACKAGE + "MixinInfo", false, loader);
                var processorLookup = AddonMixins.lookup(processorType);
                var configLookup = AddonMixins.lookup(configType);
                var mixinLookup = AddonMixins.lookup(mixinType);
                var classInfoLookup = AddonMixins.lookup(ClassInfo.class);
                return new Access(
                    processor,
                    processorLookup.findGetter(processorType, "configs", List.class),
                    processorLookup.findGetter(processorType, "pendingConfigs", List.class),
                    configLookup.findGetter(configType, "mixins", List.class),
                    mixinLookup.findVarHandle(mixinType, "state", mixinType.getDeclaredField("state").getType()),
                    classInfoLookup.findGetter(ClassInfo.class, "mixins", Set.class),
                    (Map<String, ClassInfo>) classInfoLookup.findStaticGetter(ClassInfo.class, "cache", Map.class).invoke(),
                    (Set<String>) configLookup.findStaticGetter(configType, "globalMixinList", Set.class).invoke(),
                    configLookup.findVarHandle(configType, "service", IMixinService.class),
                    configLookup.findGetter(configType, "mixinPackage", String.class),
                    List.of(
                        configLookup.findGetter(configType, "mixinClasses", List.class),
                        configLookup.findGetter(configType, "mixinClassesClient", List.class),
                        configLookup.findGetter(configType, "mixinClassesServer", List.class)
                    ),
                    configLookup.findVirtual(configType, "remapClassName", MethodType.methodType(String.class, String.class, String.class))
                );
            } catch (Throwable e) {
                if (e instanceof VirtualMachineError error) {
                    throw error;
                }

                throw new IllegalStateException(RESTART_REQUIRED + ": the internals of Mixin " + MixinEnvironment.getCurrentEnvironment().getVersion() + " are different from the tested Mixin 0.8.7 (" + e + ")", e);
            }
        }

        /**
         * Gets the service of a config.
         *
         * @param config the config
         * @return the service
         */
        IMixinService service(Object config) {
            return (IMixinService) this.configService.get(config);
        }

        /**
         * Sets the service of a config.
         *
         * @param config the config
         * @param service the service
         */
        void setService(Object config, IMixinService service) {
            this.configService.set(config, service);
        }

        /**
         * Gets the binary names of the mixin classes that a config declares for all sides and for the side of the
         * current environment.
         *
         * @param config the config
         * @return the names of the mixin classes
         */
        Set<String> declaredMixins(Object config) {
            var getters = new ArrayList<MethodHandle>();
            getters.add(this.declaredMixinsGetters.get(0));

            var side = MixinEnvironment.getCurrentEnvironment().getSide();
            if (side == MixinEnvironment.Side.CLIENT) {
                getters.add(this.declaredMixinsGetters.get(1));
            } else if (side == MixinEnvironment.Side.SERVER) {
                getters.add(this.declaredMixinsGetters.get(2));
            }

            return this.declaredMixins(config, getters);
        }

        /**
         * Gets the binary names of the mixin classes that a config declares, also those for the other side.
         *
         * @param config the config
         * @return the names of the mixin classes
         */
        Set<String> allDeclaredMixins(Object config) {
            return this.declaredMixins(config, this.declaredMixinsGetters);
        }

        /**
         * Gets the binary names of the mixin classes in lists of a config.
         *
         * @param config the config
         * @param getters read the lists
         * @return the names of the mixin classes
         */
        private Set<String> declaredMixins(Object config, List<MethodHandle> getters) {
            var result = new LinkedHashSet<String>();
            var mixinPackage = this.mixinPackage(config);
            if (mixinPackage.isEmpty()) {
                return result;
            }

            for (var getter : getters) {
                var mixins = this.list(getter, config);
                if (mixins == null) {
                    continue;
                }

                for (var mixin : mixins) {
                    if (mixin != null) {
                        result.add(mixinPackage + mixin);
                    }
                }
            }

            return result;
        }

        /**
         * Gets the mixin package of a config. Mixin adds the period at the end only when it selects the config.
         *
         * @param config the config
         * @return the package with a period at the end, or an empty text if the config has none
         */
        private String mixinPackage(Object config) {
            try {
                var name = (String) this.configPackageGetter.invoke(config);
                if (name == null || name.isEmpty()) {
                    return "";
                }
                return name.endsWith(".") ? name : name + ".";
            } catch (Throwable e) {
                throw AddonMixinReloader.failure("Failed to read the mixin package of " + config, e);
            }
        }

        /**
         * Maps the name of a target with the reference map of a config, if it has one.
         *
         * @param config the config
         * @param mixin the binary name of the mixin class
         * @param target the binary name of the target in the mixin class
         * @return the binary name of the target at runtime
         */
        String remapClassName(Object config, String mixin, String target) {
            try {
                var mapped = (String) this.classNameRemapper.invoke(config, mixin.replace('.', '/'), target);
                return mapped == null ? target : AddonMixinReloader.binaryName(mapped);
            } catch (Throwable e) {
                throw AddonMixinReloader.failure("Failed to map the target " + target + " of mixin " + mixin, e);
            }
        }

        /**
         * @return the list of selected configs of the processor
         */
        List<Object> configs() {
            return this.list(this.configsGetter, this.processor);
        }

        /**
         * @return the list of pending configs of the processor
         */
        List<Object> pendingConfigs() {
            return this.list(this.pendingConfigsGetter, this.processor);
        }

        /**
         * Gets the mixins of a config.
         *
         * @param config the config
         * @return the mixins
         */
        List<IMixinInfo> mixins(Object config) {
            var result = new ArrayList<IMixinInfo>();
            for (var mixin : this.list(this.configMixinsGetter, config)) {
                result.add((IMixinInfo) mixin);
            }

            return result;
        }

        /**
         * Gets the mutable set of mixins that target a class.
         *
         * @param target the class info of the target
         * @return the set of mixins
         */
        @SuppressWarnings("unchecked")
        Set<Object> targetMixins(ClassInfo target) {
            try {
                return (Set<Object>) this.classInfoMixinsGetter.invoke(target);
            } catch (Throwable e) {
                throw AddonMixinReloader.failure("Failed to read the mixins of " + target, e);
            }
        }

        /**
         * Gets the state of a mixin.
         *
         * @param mixin the mixin
         * @return the state
         */
        Object state(IMixinInfo mixin) {
            return this.mixinState.get(mixin);
        }

        /**
         * Sets the state of a mixin.
         *
         * @param mixin the mixin
         * @param state the state
         */
        void setState(IMixinInfo mixin, Object state) {
            this.mixinState.set(mixin, state);
        }

        /**
         * Finds a selected or pending config by name.
         *
         * @param name the name of the config
         * @return the config, or {@code null} if there is none
         */
        @Nullable IMixinConfig findConfig(String name) {
            return (IMixinConfig) this.findConfigObject(name);
        }

        /**
         * Finds a selected mixin by the name of its class.
         *
         * @param className the binary name of the mixin class
         * @return the mixin, or {@code null} if no selected config declares it
         */
        @Nullable IMixinInfo findMixin(String className) {
            for (var config : this.configs()) {
                for (var mixin : this.mixins(config)) {
                    if (mixin.getClassName().equals(className)) {
                        return mixin;
                    }
                }
            }

            return null;
        }

        /**
         * Removes a config from the processor, its mixins from the class info of each target, the class infos of its
         * mixin classes from the cache, and the names of its mixin classes from the global mixin list, so that a new
         * config can declare them again. This includes the mixin classes that Mixin knows but did not apply, such as
         * one that the plugin of the config declined: Mixin would skip them in the new config without asking its
         * plugin. The caller holds the monitor of the processor.
         *
         * @param name the name of the config
         * @return the removal, to restore the config
         * @throws IllegalStateException if the processor has no config with the name
         */
        Removal remove(String name) {
            var config = this.findConfigObject(name);
            if (config == null) {
                throw new IllegalStateException("Mixin has not selected a mixin config named " + name);
            }

            var pending = this.pendingConfigs().contains(config);
            this.configs().remove(config);
            this.pendingConfigs().remove(config);

            var targetMixins = new HashMap<ClassInfo, List<IMixinInfo>>();
            var mixinInfos = new HashMap<String, ClassInfo>();
            var mixinClasses = new LinkedHashSet<String>();
            for (var mixin : this.mixins(config)) {
                for (var target : mixin.getTargetClasses()) {
                    var info = ClassInfo.fromCache(target);
                    if (info != null && this.targetMixins(info).remove(mixin)) {
                        targetMixins.computeIfAbsent(info, key -> new ArrayList<>()).add(mixin);
                    }
                }
            }

            for (var mixin : this.ownedMixins(config)) {
                if (this.globalMixins.remove(mixin)) {
                    mixinClasses.add(mixin);
                }

                var ref = mixin.replace('.', '/');
                var info = this.classInfoCache.remove(ref);
                if (info != null) {
                    mixinInfos.put(ref, info);
                }
            }

            return new Removal(this, config, pending, targetMixins, mixinInfos, mixinClasses);
        }

        /**
         * Finds the mixin classes that belong to a config that was removed from the processor: its mixins, and each
         * name of the global mixin list in its package that no other config declares or applies. The global list is the
         * only place that knows a mixin that Mixin did not apply, also one that the plugin of the config added.
         *
         * @param config the removed config
         * @return the binary names of the mixin classes
         */
        private Set<String> ownedMixins(Object config) {
            var owned = new LinkedHashSet<String>();
            var mixinPackage = this.mixinPackage(config);
            if (!mixinPackage.isEmpty()) {
                this.globalMixins.stream().filter(name -> name.startsWith(mixinPackage)).forEach(owned::add);
            }

            for (var list : List.of(this.configs(), this.pendingConfigs())) {
                for (var other : list) {
                    owned.removeAll(this.allDeclaredMixins(other));
                    this.mixins(other).forEach(mixin -> owned.remove(mixin.getClassName()));
                }
            }

            this.mixins(config).forEach(mixin -> owned.add(mixin.getClassName()));
            return owned;
        }

        /**
         * Finds a selected or pending config object by name.
         *
         * @param name the name of the config
         * @return the config, or {@code null} if there is none
         */
        private @Nullable Object findConfigObject(String name) {
            for (var list : List.of(this.configs(), this.pendingConfigs())) {
                for (var config : list) {
                    if (((IMixinConfig) config).getName().equals(name)) {
                        return config;
                    }
                }
            }

            return null;
        }

        /**
         * Reads a list field through a getter.
         *
         * @param getter the getter of the field
         * @param owner the object that holds the field
         * @return the mutable list
         */
        @SuppressWarnings("unchecked")
        private List<Object> list(MethodHandle getter, Object owner) {
            try {
                return (List<Object>) getter.invoke(owner);
            } catch (Throwable e) {
                throw AddonMixinReloader.failure("Failed to read a list of Mixin", e);
            }
        }
    }
}
