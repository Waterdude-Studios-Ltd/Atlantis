package de.waterdu.atlantis.trident.mixin;

import com.google.common.base.Throwables;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.service.MixinService;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Adds the mixin configs of addons to Mixin and makes Mixin select them, also after it has applied other mixins.
 * <p>
 * On NeoForge, the addon locator registers most configs before the game loads, and {@code AddonMixinGate} runs the
 * discovery while Mixin selects them. This class only adds the configs that the locator did not register.
 */
@ApiStatus.Internal
public final class AddonMixins {

    private static final String MOD_ID_DECORATION = "fabric-modId";
    private static final String CONFIG_CLASS = "org.spongepowered.asm.mixin.transformer.Config";
    private static final List<MixinEnvironment.Phase> PHASES = List.of(MixinEnvironment.Phase.PREINIT, MixinEnvironment.Phase.INIT, MixinEnvironment.Phase.DEFAULT);
    private static final Map<String, String> DEFERRED = new LinkedHashMap<>();
    private static final Set<String> LEFT_OUT = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean UNREADABLE_LOGGED = new AtomicBoolean();
    private static final ThreadLocal<Boolean> SELECTING = ThreadLocal.withInitial(() -> false);

    private AddonMixins() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Adds the mixin configs of the addons, decorates each config with the ID of its addon, and makes Mixin select
     * them. If two addons declare the same config, only the first one gets it. A config that Mixin already has with
     * the ID of the same addon counts as registered, because the addon locator registered it before the game loaded. A
     * config whose name a mod already registered is skipped with an error that names the mod, and a config that Mixin
     * cannot create is skipped with an error that gives the cause. The other configs still apply.
     * <p>
     * Mixin cannot add configs while it selects configs, which is when {@code AddonMixinGate} runs the discovery on
     * NeoForge (see {@link #whileSelecting(Supplier)}). Then this method keeps the configs, and
     * {@link #registerDeferred()} adds them later.
     *
     * @param addons the addons in load order
     */
    public static void register(Collection<AddonContainer> addons) {
        var owners = new LinkedHashMap<String, String>();
        for (var addon : addons) {
            for (var config : addon.metadata().mixins()) {
                var owner = owners.putIfAbsent(config, addon.id());
                if (owner != null) {
                    TridentLogger.error("Skipping mixin config {} of addon {}, addon {} already declares it", config, addon.id(), owner);
                }
            }
        }

        if (owners.isEmpty()) {
            return;
        }

        var early = AddonMixins.removeEarly(owners, AddonMixins.registeredConfigs());
        if (!early.isEmpty()) {
            AddonMixinReloader.registered(early);
            TridentLogger.info("{} addon mixin config(s) were registered before the game loaded: {}", early.size(), String.join(", ", early));
        }

        if (owners.isEmpty()) {
            return;
        }

        var existing = AddonMixins.existingConfigs();
        owners.entrySet().removeIf(entry -> {
            if (!existing.containsKey(entry.getKey())) {
                return false;
            }

            TridentLogger.error("Skipping mixin config {} of addon {}, the mod {} already registers a mixin config with that name", entry.getKey(), entry.getValue(), existing.get(entry.getKey()));
            return true;
        });

        if (owners.isEmpty()) {
            return;
        }

        if (AddonMixins.isSelecting()) {
            AddonMixins.defer(owners);
            return;
        }

        AddonMixins.add(owners);
    }

    /**
     * Adds the configs that {@link #register(Collection)} kept because Mixin was selecting configs. It does nothing if
     * there are none, or if this thread is still in {@link #whileSelecting(Supplier)}. Other threads never stop it.
     */
    public static void registerDeferred() {
        AddonMixins.registerDeferred(AddonMixins::add);
    }

    /**
     * Gives the configs that {@link #register(Collection)} kept to an action, unless this thread is still in
     * {@link #whileSelecting(Supplier)}.
     *
     * @param add adds the configs, by config name with the IDs of their addons
     */
    static synchronized void registerDeferred(Consumer<Map<String, String>> add) {
        if (DEFERRED.isEmpty() || AddonMixins.isSelecting()) {
            return;
        }

        var owners = new LinkedHashMap<>(DEFERRED);
        DEFERRED.clear();
        add.accept(owners);
    }

    /**
     * Logs an error that names each config that {@link #register(Collection)} kept and that was never added. The
     * bootstrap calls this after its discovery, when every kept config must have been added.
     */
    public static synchronized void reportDeferred() {
        if (DEFERRED.isEmpty()) {
            return;
        }
        TridentLogger.error("{} addon mixin config(s) were never given to Mixin, so they do not apply: {}", DEFERRED.size(), String.join(", ", DEFERRED.keySet()));
    }

    /**
     * Runs an action and marks this thread as one where Mixin selects configs while it runs, so that
     * {@link #register(Collection)} keeps the configs that it would add. {@code AddonMixinGate} runs the discovery
     * this way. The mark belongs to the calling thread only, so class loads on other threads do not change what
     * {@link #register(Collection)} and {@link #registerDeferred()} do.
     *
     * @param action the action
     * @param <T> the type of the result
     * @return the result of the action
     */
    public static <T> T whileSelecting(Supplier<T> action) {
        var outer = SELECTING.get();
        SELECTING.set(true);
        try {
            return action.get();
        } finally {
            SELECTING.set(outer);
        }
    }

    /**
     * Checks if this thread runs in {@link #whileSelecting(Supplier)}. Then a new config must not be added or
     * selected, because Mixin iterates its configs.
     *
     * @return {@code true} if this thread runs in {@link #whileSelecting(Supplier)}
     */
    static boolean isSelecting() {
        return SELECTING.get();
    }

    /**
     * Drops the configs that {@link #register(Collection)} kept, so that {@link #registerDeferred()} adds nothing.
     */
    public static synchronized void clearDeferred() {
        DEFERRED.clear();
    }

    /**
     * Keeps configs until {@link #registerDeferred()} adds them.
     *
     * @param owners the IDs of the owning addons, by config name
     */
    static synchronized void defer(Map<String, String> owners) {
        DEFERRED.putAll(owners);
        TridentLogger.info("Adding {} addon mixin config(s) later, Mixin is selecting its configs: {}", owners.size(), String.join(", ", owners.keySet()));
    }

    /**
     * Adds configs to Mixin, decorates them and makes Mixin select them. It holds the monitor of the processor of the
     * active Mixin transformer while it does this, so that no other thread selects configs, or iterates the configs
     * of Mixin, at the same time. Without an active transformer, it only adds and decorates the configs.
     * <p>
     * Checked against sponge-mixin 0.16.4 (NeoForge) and 0.16.3 (Fabric), both Mixin 0.8.7: {@code MixinProcessor}
     * selects configs only while it holds its own monitor ({@code applyMixins} and {@code couldTransformClass} are
     * synchronized), and the selection iterates {@link Mixins#getConfigs()}, which {@link Mixins#addConfiguration}
     * changes.
     *
     * @param owners the IDs of the owning addons, by config name
     */
    private static void add(Map<String, String> owners) {
        AddonMixinReloader.registered(owners.keySet());

        Object processor;
        MethodHandle select;
        try {
            processor = AddonMixins.processor();
            select = processor == null ? null : AddonMixins.selectHandle(processor);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError error) {
                throw error;
            }

            TridentLogger.error("Failed to find Mixin's processor, addon mixins only apply if no other mixin has been applied yet", e);
            AddonMixins.addAndDecorate(owners);
            return;
        }

        if (processor == null || select == null) {
            AddonMixins.addAndDecorate(owners);
            return;
        }

        synchronized (processor) {
            AddonMixins.addAndDecorate(owners);
            AddonMixins.select(processor, select);
        }
    }

    /**
     * Adds configs to Mixin and decorates them. It leaves out each config that Mixin cannot create.
     *
     * @param owners the IDs of the owning addons, by config name
     */
    private static void addAndDecorate(Map<String, String> owners) {
        var added = AddonMixins.addEach(owners, AddonMixins::create);
        if (added.isEmpty()) {
            return;
        }

        AddonMixins.decorate(added);
        TridentLogger.info("Applying {} addon mixin config(s): {}", added.size(), String.join(", ", added.keySet()));
    }

    /**
     * Adds configs one after another. A config that fails is left out with one error that names its addon and the
     * cause, and {@link #isLeftOut(String)} is then {@code true} for it. The configs after it are still added.
     *
     * @param owners the IDs of the owning addons, by config name
     * @param add adds one config, normally {@link #create(String)}
     * @return the IDs of the owning addons of the added configs, by config name
     */
    static Map<String, String> addEach(Map<String, String> owners, Consumer<String> add) {
        var added = new LinkedHashMap<String, String>();
        for (var entry : owners.entrySet()) {
            var config = entry.getKey();
            try {
                add.accept(config);
                added.put(config, entry.getValue());
            } catch (Throwable e) {
                AddonMixins.rethrowVirtualMachineError(e);
                LEFT_OUT.add(config);
                TridentLogger.error("Skipping mixin config {} of addon {}, Mixin cannot create it: {}", config, entry.getValue(), AddonMixins.reason(e));
            }
        }
        return added;
    }

    /**
     * Gives one config to Mixin, which creates and registers it. If Mixin cannot create it, this method also removes
     * what Mixin keeps of it, so that a later config that names it as its parent, or a second registration of its
     * name, does not get a config that is only partly set up. The caller holds the monitor of the processor of Mixin,
     * if there is one.
     * <p>
     * Checked against sponge-mixin 0.16.4 (NeoForge) and 0.16.3 (Fabric), both Mixin 0.8.7: {@code Config.create}
     * throws a {@code MixinInitialisationError} for a config that cannot be read or that fails a check, and
     * {@link Mixins#addConfiguration(String)} does not catch it. A config whose parent fails stays in the private map
     * {@code allConfigs}, although it has no environment. For a config that is not required and that needs a later
     * Mixin or a missing feature, Mixin only logs a warning. It then registers a child of such a config without an
     * environment, so that the child never applies. A compatibility level that a failed config raised, and the
     * injection points and dynamic selectors that it registered, stay in Mixin.
     *
     * @param config the resource name of the config
     * @throws IllegalStateException if Mixin did not register the config, or registered it without an environment
     */
    static void create(String config) {
        var all = AddonMixins.allConfigs();
        var before = Set.copyOf(all.keySet());
        var orphan = false;
        try {
            Mixins.addConfiguration(config);
        } finally {
            orphan = !before.contains(config) && Mixins.getConfigs().removeIf(handle -> handle.getName().equals(config) && handle.getEnvironment() == null);
            AddonMixins.removeFailed(all, before, config);
        }

        if (orphan) {
            throw new IllegalStateException("its parent needs a later Mixin or a feature that is not active, see the warning of Mixin in the log");
        }

        if (AddonMixins.pendingNames().contains(config)) {
            return;
        }

        throw new IllegalStateException(before.contains(config) ? "Mixin already has a config with that name" : "it needs a later Mixin or a feature that is not active, see the warning of Mixin in the log");
    }

    /**
     * Removes a config and its parents from the map of Mixin, except those that Mixin registered or that were in the
     * map before.
     *
     * @param all the map of Mixin with the handles of the configs by name
     * @param before the names that were in the map before the config was created
     * @param config the resource name of the config
     */
    private static void removeFailed(Map<String, Object> all, Set<String> before, String config) {
        var pending = AddonMixins.pendingNames();
        var name = config;
        while (name != null && !before.contains(name)) {
            var handle = pending.contains(name) ? all.get(name) : all.remove(name);
            name = handle == null ? null : AddonMixins.parentName(handle);
        }
    }

    /**
     * Reads the name of the parent that a config declares.
     * <p>
     * Checked against sponge-mixin 0.16.4 (NeoForge) and 0.16.3 (Fabric), both Mixin 0.8.7: it calls the package-private
     * {@code getParentName} of {@code MixinConfig}.
     *
     * @param handle the handle of the config
     * @return the name, or {@code null} if the config declares no parent or cannot be read
     */
    private static @Nullable String parentName(Object handle) {
        try {
            var config = AddonMixins.configOf(handle);
            var type = config.getClass();
            return (String) AddonMixins.lookup(type).findVirtual(type, "getParentName", MethodType.methodType(String.class)).invoke(config);
        } catch (Throwable e) {
            AddonMixins.rethrowVirtualMachineError(e);
            TridentLogger.debug("Failed to read the parent of a mixin config: {}", e.toString());
            return null;
        }
    }

    /**
     * @return the names of the configs that are registered with Mixin and that it has not selected yet
     */
    private static Set<String> pendingNames() {
        var names = new HashSet<String>();
        Mixins.getConfigs().forEach(handle -> names.add(handle.getName()));
        return names;
    }

    /**
     * Checks if Mixin could not create the config of an addon when the game started, so that it is not registered.
     *
     * @param config the resource name of the config
     * @return {@code true} if the config was left out
     */
    public static boolean isLeftOut(String config) {
        return LEFT_OUT.contains(config);
    }

    /**
     * Throws the {@link VirtualMachineError} that an error is or has as a cause, if there is one. Mixin wraps every
     * error of a parent config in a {@code MixinInitialisationError}, also this one.
     *
     * @param error the error to check
     */
    static void rethrowVirtualMachineError(Throwable error) {
        for (var cause : Throwables.getCausalChain(error)) {
            if (cause instanceof VirtualMachineError virtualMachineError) {
                throw virtualMachineError;
            }
        }
    }

    /**
     * Finds the text that tells why a config failed: the message of the first cause.
     *
     * @param error the error
     * @return the message of the first cause, or its class name if it has no message
     */
    private static String reason(Throwable error) {
        var root = Throwables.getRootCause(error);
        return root.getMessage() == null ? root.toString() : root.getMessage();
    }

    /**
     * Removes the configs that Mixin already has with the ID of the same addon as a decoration. The addon locator
     * registers these before the game loads.
     *
     * @param owners the IDs of the owning addons, by config name. This method removes from it.
     * @param registered the configs that Mixin has, by name
     * @return the names of the removed configs
     */
    static List<String> removeEarly(Map<String, String> owners, Map<String, IMixinConfig> registered) {
        var early = new ArrayList<String>();
        owners.entrySet().removeIf(entry -> {
            var config = registered.get(entry.getKey());
            if (config == null || !config.hasDecoration(MOD_ID_DECORATION) || !entry.getValue().equals(String.valueOf((Object) config.getDecoration(MOD_ID_DECORATION)))) {
                return false;
            }

            early.add(entry.getKey());
            return true;
        });
        return early;
    }

    /**
     * Lists every config that Mixin registered, also the configs that it has selected already. A config whose
     * creation failed, such as one with a parent that cannot be read, is not registered.
     *
     * @return the registered configs by name, or an empty map if the configs of Mixin cannot be read
     */
    public static Map<String, IMixinConfig> registeredConfigs() {
        var all = AddonMixins.allConfigs();
        var configs = new LinkedHashMap<String, IMixinConfig>();
        for (var phase : PHASES) {
            for (var name : List.copyOf(MixinEnvironment.getEnvironment(phase).getMixinConfigs())) {
                var handle = all.get(name);
                if (handle == null || configs.containsKey(name)) {
                    continue;
                }

                try {
                    configs.put(name, AddonMixins.configOf(handle));
                } catch (Throwable e) {
                    if (e instanceof VirtualMachineError error) {
                        throw error;
                    }

                    TridentLogger.debug("Failed to read the mixin config {}: {}", name, e.toString());
                }
            }
        }
        return configs;
    }

    /**
     * Gets the map in which Mixin keeps each config that it created, also one whose creation failed at its parent.
     * <p>
     * Checked against sponge-mixin 0.16.4 (NeoForge) and 0.16.3 (Fabric), both Mixin 0.8.7: it reads the private map
     * {@code allConfigs} of {@code Config}. A failure is logged once.
     *
     * @return the map of Mixin with the handles of the configs by name, or a new empty map if it cannot be read
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> allConfigs() {
        try {
            var type = Class.forName(CONFIG_CLASS, false, Mixins.class.getClassLoader());
            return (Map<String, Object>) AddonMixins.lookup(type).findStaticGetter(type, "allConfigs", Map.class).invoke();
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError error) {
                throw error;
            }

            if (!UNREADABLE_LOGGED.getAndSet(true)) {
                TridentLogger.error("Failed to read the mixin configs of Mixin", e);
            }

            return new HashMap<>();
        }
    }

    /**
     * Lists the mixin configs that are already registered, with the mod that registered each one.
     *
     * @return the owning mod of each config name, or {@code another mod} if the config names none
     */
    private static Map<String, String> existingConfigs() {
        var existing = new HashMap<String, String>();
        for (var handle : AddonMixins.handles()) {
            try {
                var config = AddonMixins.configOf(handle);
                var owner = config.hasDecoration(MOD_ID_DECORATION) ? String.valueOf((Object) config.getDecoration(MOD_ID_DECORATION)) : "another mod";
                existing.put(config.getName(), owner);
            } catch (Throwable e) {
                AddonMixins.rethrowVirtualMachineError(e);
                TridentLogger.debug("Failed to read a registered mixin config: {}", e.toString());
            }
        }
        return existing;
    }

    /**
     * Copies the handles of the configs that Mixin has not selected yet. It holds the monitor of the processor of
     * Mixin, if there is one, because another thread that loads a class can select configs at the same time, which
     * changes the set.
     *
     * @return the handles
     */
    private static List<Object> handles() {
        Object processor = null;
        try {
            processor = AddonMixins.processor();
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError error) {
                throw error;
            }

            TridentLogger.debug("Failed to find Mixin's processor: {}", e.toString());
        }

        synchronized (processor == null ? AddonMixins.class : processor) {
            return List.copyOf(Mixins.getConfigs());
        }
    }

    /**
     * Gets the config of a Mixin config handle.
     * <p>
     * Checked against sponge-mixin 0.16.4 (NeoForge) and 0.16.3 (Fabric), both Mixin 0.8.7: it calls {@code getConfig} of
     * {@code Config}, which is in a package that Mixin does not export.
     *
     * @param handle the handle from {@link Mixins#getConfigs()}
     * @return the config
     * @throws Throwable if the config of the handle cannot be read
     */
    private static IMixinConfig configOf(Object handle) throws Throwable {
        var type = handle.getClass();
        return (IMixinConfig) AddonMixins.lookup(type).findVirtual(type, "getConfig", MethodType.methodType(IMixinConfig.class)).invoke(handle);
    }

    /**
     * Decorates each Mixin config of an addon with the {@code fabric-modId} of its addon. It never decorates a config
     * twice: a config that already has a {@code fabric-modId} is skipped with an error. It logs an error for each
     * config that it does not find or cannot decorate, and goes on with the others.
     *
     * @param owners the IDs of the owning addons, by config name
     */
    static void decorate(Map<String, String> owners) {
        var found = new HashSet<String>();
        for (Object handle : Mixins.getConfigs()) {
            String name = null;
            try {
                var config = AddonMixins.configOf(handle);
                name = config.getName();
                var owner = owners.get(name);
                if (owner == null || !found.add(name)) {
                    continue;
                }

                if (config.hasDecoration(MOD_ID_DECORATION)) {
                    TridentLogger.error("Skipping mixin config {} of addon {}, the mod {} already registers a mixin config with that name", name, owner, String.valueOf((Object) config.getDecoration(MOD_ID_DECORATION)));
                    continue;
                }

                config.decorate(MOD_ID_DECORATION, owner);
            } catch (Throwable e) {
                AddonMixins.rethrowVirtualMachineError(e);
                if (name != null) {
                    found.add(name);
                }

                TridentLogger.error("Failed to decorate the mixin config " + (name == null ? "of a Mixin handle" : name + " of addon " + owners.get(name)), e);
            }
        }

        owners.forEach((config, owner) -> {
            if (!found.contains(config)) {
                TridentLogger.error("Mixin config {} of addon {} could not be read", config, owner);
            }
        });
    }

    /**
     * Calls the private {@code select} method of the processor, so that it selects the new configs. It holds the
     * monitor of the processor and the re-entrance lock of Mixin while it selects.
     * <p>
     * Checked against sponge-mixin 0.16.4 (NeoForge) and 0.16.3 (Fabric), both Mixin 0.8.7: it calls the private
     * {@code MixinProcessor.select(MixinEnvironment)}.
     *
     * @param processor the processor of the active Mixin transformer
     * @throws IllegalStateException if the select method cannot be found or fails
     */
    static void select(Object processor) {
        MethodHandle select;
        try {
            select = AddonMixins.selectHandle(processor);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to find the select method of Mixin's processor", e);
        }

        AddonMixins.select(processor, select);
    }

    /**
     * Finds the private {@code select} method of the processor.
     * <p>
     * Checked against sponge-mixin 0.16.4 (NeoForge) and 0.16.3 (Fabric), both Mixin 0.8.7: it looks up the private
     * {@code MixinProcessor.select(MixinEnvironment)}.
     *
     * @param processor the processor of the active Mixin transformer
     * @return the handle of the select method
     * @throws ReflectiveOperationException if the method cannot be found or accessed
     */
    private static MethodHandle selectHandle(Object processor) throws ReflectiveOperationException {
        var type = processor.getClass();
        return AddonMixins.lookup(type).findVirtual(type, "select", MethodType.methodType(void.class, MixinEnvironment.class));
    }

    /**
     * Calls the select method on the processor with the current environment, while it holds the monitor of the
     * processor and the re-entrance lock of Mixin.
     *
     * @param processor the processor of the active Mixin transformer
     * @param select the handle of the select method
     */
    private static void select(Object processor, MethodHandle select) {
        var environment = MixinEnvironment.getCurrentEnvironment();
        var lock = MixinService.getService().getReEntranceLock();
        synchronized (processor) {
            lock.push();
            try {
                select.invoke(processor, environment);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new IllegalStateException(e);
            } finally {
                lock.pop();
            }
        }
    }

    /**
     * Reads the processor of the active Mixin transformer.
     * <p>
     * Checked against sponge-mixin 0.16.4 (NeoForge) and 0.16.3 (Fabric), both Mixin 0.8.7: it reads the private field
     * {@code processor} of {@code MixinTransformer}.
     *
     * @return the processor, or {@code null} if there is no active transformer
     * @throws Throwable if the processor field cannot be read
     */
    static @Nullable Object processor() throws Throwable {
        var transformer = MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
        if (transformer == null) {
            return null;
        }

        var type = transformer.getClass();
        return AddonMixins.lookup(type).findGetter(type, "processor", type.getDeclaredField("processor").getType()).invoke(transformer);
    }

    /**
     * Creates a lookup with private access to the type.
     *
     * @param type the type to access
     * @return the private lookup
     * @throws IllegalAccessException if the module of the type does not allow private access
     */
    public static MethodHandles.Lookup lookup(Class<?> type) throws IllegalAccessException {
        return MethodHandles.privateLookupIn(type, MethodHandles.lookup());
    }
}
