package de.waterdu.atlantis.trident;

import de.waterdu.atlantis.util.java.ExceptionUtils;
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
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Adds the mixin configs of addons to Mixin and makes Mixin select them, also after it has applied other mixins.
 * <p>
 * On NeoForge, the addon locator registers most configs before the game loads, and {@code AddonMixinGate} runs the
 * discovery while Mixin selects them. This class only adds the configs that the locator did not register.
 */
final class AddonMixins {

    private static final String MOD_ID_DECORATION = "fabric-modId";
    private static final String CONFIG_CLASS = "org.spongepowered.asm.mixin.transformer.Config";
    private static final List<MixinEnvironment.Phase> PHASES = List.of(MixinEnvironment.Phase.PREINIT, MixinEnvironment.Phase.INIT, MixinEnvironment.Phase.DEFAULT);
    private static final Map<String, String> DEFERRED = new LinkedHashMap<>();
    private static final ThreadLocal<Boolean> SELECTING = ThreadLocal.withInitial(() -> false);

    private AddonMixins() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Adds the mixin configs of the addons, decorates each config with the ID of its addon, and makes Mixin select
     * them. If two addons declare the same config, only the first one gets it. A config that Mixin already has with
     * the ID of the same addon counts as registered, because the addon locator registered it before the game loaded. A
     * config whose name a mod already registered is skipped with an error that names the mod, and the other configs
     * still apply.
     * <p>
     * Mixin cannot add configs while it selects configs, which is when {@code AddonMixinGate} runs the discovery on
     * NeoForge (see {@link #whileSelecting(Supplier)}). Then this method keeps the configs, and
     * {@link #registerDeferred()} adds them later.
     *
     * @param addons the addons in load order
     */
    static void register(Collection<AddonContainer> addons) {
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

        var early = AddonMixins.removeEarly(owners);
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
    static void registerDeferred() {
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
    static synchronized void reportDeferred() {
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
    static <T> T whileSelecting(Supplier<T> action) {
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
    static synchronized void clearDeferred() {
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
     * Adds configs to Mixin and decorates them.
     *
     * @param owners the IDs of the owning addons, by config name
     */
    private static void addAndDecorate(Map<String, String> owners) {
        owners.keySet().forEach(Mixins::addConfiguration);
        AddonMixins.decorate(owners);
        TridentLogger.info("Applying {} addon mixin config(s): {}", owners.size(), String.join(", ", owners.keySet()));
    }

    /**
     * Removes the configs that Mixin already has with the ID of the same addon as a decoration. The addon locator
     * registers these before the game loads.
     *
     * @param owners the IDs of the owning addons, by config name. This method removes from it.
     * @return the names of the removed configs
     */
    private static List<String> removeEarly(Map<String, String> owners) {
        var registered = AddonMixins.registeredConfigs();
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
     * <p>
     * Checked against sponge-mixin 0.16.4 (NeoForge) and 0.16.3 (Fabric), both Mixin 0.8.7: it reads the private map
     * {@code allConfigs} of {@code Config}, which holds each config that Mixin created, by name.
     *
     * @return the registered configs by name, or an empty map if the configs of Mixin cannot be read
     */
    static Map<String, IMixinConfig> registeredConfigs() {
        Map<?, ?> all;
        try {
            var type = Class.forName(CONFIG_CLASS, false, Mixins.class.getClassLoader());
            all = (Map<?, ?>) AddonMixins.lookup(type).findStaticGetter(type, "allConfigs", Map.class).invoke();
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError error) {
                throw error;
            }

            TridentLogger.error("Failed to read the mixin configs of Mixin", e);
            return Map.of();
        }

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
     * Lists the mixin configs that are already registered, with the mod that registered each one.
     *
     * @return the owning mod of each config name, or {@code another mod} if the config names none
     */
    private static Map<String, String> existingConfigs() {
        var existing = new HashMap<String, String>();
        for (Object handle : Mixins.getConfigs()) {
            try {
                var config = AddonMixins.configOf(handle);
                var owner = config.hasDecoration(MOD_ID_DECORATION) ? String.valueOf((Object) config.getDecoration(MOD_ID_DECORATION)) : "another mod";
                existing.put(config.getName(), owner);
            } catch (Throwable e) {
                TridentLogger.debug("Failed to read a registered mixin config: {}", e.toString());
            }
        }
        return existing;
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
    static MethodHandles.Lookup lookup(Class<?> type) throws IllegalAccessException {
        return MethodHandles.privateLookupIn(type, MethodHandles.lookup());
    }
}
