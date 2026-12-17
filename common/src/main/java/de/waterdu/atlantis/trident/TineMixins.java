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
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Adds the mixin configs of Tines to Mixin and makes Mixin select them, also after it has applied other mixins.
 */
final class TineMixins {

    private static final String MOD_ID_DECORATION = "fabric-modId";

    private TineMixins() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Adds the mixin configs of the Tines, decorates each config with the ID of its Tine, and makes Mixin select
     * them. If two Tines declare the same config, only the first one gets it. A config whose name a mod already
     * registered is skipped with an error that names the mod, and the other configs still apply.
     *
     * @param tines the Tines in load order
     */
    static void register(Collection<TineContainer> tines) {
        var owners = new LinkedHashMap<String, String>();
        for (var tine : tines) {
            for (var config : tine.metadata().mixins()) {
                var owner = owners.putIfAbsent(config, tine.id());
                if (owner != null) {
                    TridentLogger.error("Skipping mixin config {} of Tine {}, Tine {} already declares it", config, tine.id(), owner);
                }
            }
        }

        if (owners.isEmpty()) {
            return;
        }

        var existing = TineMixins.existingConfigs();
        owners.entrySet().removeIf(entry -> {
            if (!existing.containsKey(entry.getKey())) {
                return false;
            }

            TridentLogger.error("Skipping mixin config {} of Tine {}, the mod {} already registers a mixin config with that name", entry.getKey(), entry.getValue(), existing.get(entry.getKey()));
            return true;
        });

        if (owners.isEmpty()) {
            return;
        }

        TineMixinReloader.registered(owners.keySet());
        owners.keySet().forEach(Mixins::addConfiguration);
        TineMixins.decorate(owners);

        TridentLogger.info("Applying {} Tine mixin config(s): {}", owners.size(), String.join(", ", owners.keySet()));
        TineMixins.select();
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
                var config = TineMixins.configOf(handle);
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
     *
     * @param handle the handle from {@link Mixins#getConfigs()}
     * @return the config
     * @throws Throwable if the config of the handle cannot be read
     */
    private static IMixinConfig configOf(Object handle) throws Throwable {
        var type = handle.getClass();
        return (IMixinConfig) TineMixins.lookup(type).findVirtual(type, "getConfig", MethodType.methodType(IMixinConfig.class)).invoke(handle);
    }

    /**
     * Decorates each Mixin config of a Tine with the {@code fabric-modId} of its Tine. It logs an error for each
     * config that it does not find or cannot decorate, and goes on with the others.
     *
     * @param owners the IDs of the owning Tines, by config name
     */
    static void decorate(Map<String, String> owners) {
        var found = new HashSet<String>();
        for (Object handle : Mixins.getConfigs()) {
            String name = null;
            try {
                var config = TineMixins.configOf(handle);
                name = config.getName();
                var owner = owners.get(name);
                if (owner != null && found.add(name)) {
                    config.decorate(MOD_ID_DECORATION, owner);
                }
            } catch (Throwable e) {
                if (name != null) {
                    found.add(name);
                }

                TridentLogger.error("Failed to decorate the mixin config " + (name == null ? "of a Mixin handle" : name + " of Tine " + owners.get(name)), e);
            }
        }

        owners.forEach((config, owner) -> {
            if (!found.contains(config)) {
                TridentLogger.error("Mixin config {} of Tine {} could not be read", config, owner);
            }
        });
    }

    /**
     * Calls the private {@code select} method of the processor of the active Mixin transformer, so that it selects
     * the new configs. It does nothing if there is no active transformer.
     */
    private static void select() {
        Object processor;
        MethodHandle select;
        try {
            processor = TineMixins.processor();
            if (processor == null) {
                return;
            }

            select = TineMixins.selectHandle(processor);
        } catch (Throwable e) {
            TridentLogger.error("Failed to find Mixin's processor, Tine mixins only apply if no other mixin has been applied yet", e);
            return;
        }

        TineMixins.select(processor, select);
    }

    /**
     * Calls the private {@code select} method of the processor, so that it selects the new configs. It holds the
     * monitor of the processor and the re-entrance lock of Mixin while it selects.
     *
     * @param processor the processor of the active Mixin transformer
     * @throws IllegalStateException if the select method cannot be found or fails
     */
    static void select(Object processor) {
        MethodHandle select;
        try {
            select = TineMixins.selectHandle(processor);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to find the select method of Mixin's processor", e);
        }

        TineMixins.select(processor, select);
    }

    /**
     * Finds the private {@code select} method of the processor.
     *
     * @param processor the processor of the active Mixin transformer
     * @return the handle of the select method
     * @throws ReflectiveOperationException if the method cannot be found or accessed
     */
    private static MethodHandle selectHandle(Object processor) throws ReflectiveOperationException {
        var type = processor.getClass();
        return TineMixins.lookup(type).findVirtual(type, "select", MethodType.methodType(void.class, MixinEnvironment.class));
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
        return TineMixins.lookup(type).findGetter(type, "processor", type.getDeclaredField("processor").getType()).invoke(transformer);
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
