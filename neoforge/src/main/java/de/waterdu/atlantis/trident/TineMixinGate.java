package de.waterdu.atlantis.trident;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.mod.impl.neoforge.NeoForgeTridentHost;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * The mixin config plugin of each Tine mixin config that the Tine locator registers on NeoForge before the game
 * loads. The locator copies each config into its early folder, names this class as its {@code plugin}, and records
 * the plugin of the Tine under {@value #PLUGIN_KEY} and the ID of the Tine under {@value #TINE_KEY}.
 * <p>
 * The first {@link #onLoad(String)} of any of these configs runs Trident's discovery, once per process, while Mixin
 * selects its configs and before any Minecraft class loads. Discovery installs the class loader of Trident, so that
 * Mixin finds the mixin classes of the Tines. Each gate then gives every call to the plugin of its Tine. For a config
 * of a Tine that Trident did not load, it removes the mixins of the config before Mixin reads them, so nothing of the
 * Tine is read and the launch continues. If discovery fails, every gate refuses its mixins in the same way, and
 * Tines are off for this launch.
 */
public final class TineMixinGate implements IMixinConfigPlugin {

    /**
     * The key in a copied config that names the plugin of the Tine.
     */
    public static final String PLUGIN_KEY = "atlantisPlugin";

    /**
     * The key in a copied config that names the Tine.
     */
    public static final String TINE_KEY = "atlantisTine";

    private static final Object LOCK = new Object();
    private static final List<String> MIXIN_LISTS = List.of("mixinClasses", "mixinClassesClient", "mixinClassesServer");
    private static Discovery discovery = Discovery.WAITING;

    private @Nullable IMixinConfigPlugin delegate;
    private boolean refused;

    /**
     * Creates a gate. Mixin creates one for each config that names this class.
     */
    public TineMixinGate() {}

    /**
     * Runs Trident's discovery if no gate has run it yet, finds the config of this gate and the Tine that owns it,
     * and creates the plugin of the Tine. If Trident did not load the Tine, or discovery failed, it removes the mixins
     * of the config.
     *
     * @param mixinPackage the mixin package of the config
     */
    @Override
    public void onLoad(String mixinPackage) {
        var discovered = TineMixinGate.discover();
        var config = this.config();
        if (config == null) {
            TridentLogger.error("Refusing the mixins of a Tine mixin config in {}, its config cannot be found", mixinPackage);
            this.refused = true;
            return;
        }

        var copy = TineMixinGate.read(config.getName());
        var tineId = TineMixinGate.string(copy, TINE_KEY);
        if (!discovered || tineId == null || !Trident.isLoaded(tineId)) {
            TridentLogger.info("Refusing the mixins of mixin config {}, Trident did not load its Tine {}", config.getName(), tineId);
            this.refuse(config);
            return;
        }

        var plugin = TineMixinGate.string(copy, PLUGIN_KEY);
        if (plugin != null) {
            this.delegate = TineMixinGate.create(plugin, config.getName());
        }

        if (this.delegate != null) {
            this.delegate.onLoad(mixinPackage);
        }
    }

    /**
     * @return the reference map of the plugin of the Tine, or {@code null} if it has none
     */
    @Override
    public @Nullable String getRefMapperConfig() {
        return this.delegate == null ? null : this.delegate.getRefMapperConfig();
    }

    /**
     * Asks the plugin of the Tine if a mixin applies.
     *
     * @param targetClassName the name of the target class
     * @param mixinClassName the name of the mixin class
     * @return {@code false} if the Tine was refused, else the answer of the plugin of the Tine, or {@code true} if it
     *     has none
     */
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (this.refused) {
            return false;
        }
        return this.delegate == null || this.delegate.shouldApplyMixin(targetClassName, mixinClassName);
    }

    /**
     * Gives the targets to the plugin of the Tine.
     *
     * @param myTargets the targets of the config
     * @param otherTargets the targets of the other configs
     */
    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
        if (this.delegate != null) {
            this.delegate.acceptTargets(myTargets, otherTargets);
        }
    }

    /**
     * @return the extra mixins of the plugin of the Tine, or {@code null} if the Tine was refused or has no plugin
     */
    @Override
    public @Nullable List<String> getMixins() {
        return this.refused || this.delegate == null ? null : this.delegate.getMixins();
    }

    /**
     * Gives the call to the plugin of the Tine before a mixin applies.
     *
     * @param targetClassName the name of the target class
     * @param targetClass the target class
     * @param mixinClassName the name of the mixin class
     * @param mixinInfo the info of the mixin
     */
    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        if (this.delegate != null) {
            this.delegate.preApply(targetClassName, targetClass, mixinClassName, mixinInfo);
        }
    }

    /**
     * Gives the call to the plugin of the Tine after a mixin applied.
     *
     * @param targetClassName the name of the target class
     * @param targetClass the target class
     * @param mixinClassName the name of the mixin class
     * @param mixinInfo the info of the mixin
     */
    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        if (this.delegate != null) {
            this.delegate.postApply(targetClassName, targetClass, mixinClassName, mixinInfo);
        }
    }

    /**
     * Runs Trident's discovery with a new {@link NeoForgeTridentHost} the first time a gate asks. Later calls, and a
     * call while discovery runs on this thread, do not run it again. If discovery throws, it logs the error once and
     * turns Tines off for this launch.
     *
     * @return {@code true} if discovery completed
     */
    private static boolean discover() {
        synchronized (LOCK) {
            switch (discovery) {
                case DONE -> {
                    return true;
                }
                case FAILED -> {
                    return false;
                }
                case RUNNING -> {
                    TridentLogger.error("A Tine mixin config was selected while Trident discovered Tines");
                    return false;
                }
                case WAITING -> discovery = Discovery.RUNNING;
            }

            try {
                TineMixins.whileSelecting(() -> Bootstrapper.discoverTines(new NeoForgeTridentHost()));
                discovery = Discovery.DONE;
                return true;
            } catch (RuntimeException | LinkageError e) {
                discovery = Discovery.FAILED;
                TineMixinGate.failed(e);
                return false;
            }
        }
    }

    /**
     * Makes the failed discovery final for this launch: Trident gives no Tines, and does not discover again at mod
     * construction. If even that fails, it logs the first error.
     *
     * @param error the error of the discovery
     */
    private static void failed(Throwable error) {
        try {
            Bootstrapper.discoveryFailed(new NeoForgeTridentHost(), error);
        } catch (RuntimeException | LinkageError e) {
            e.addSuppressed(error);
            TridentLogger.error("Tines are off for this launch, because the early Tine discovery failed", e);
        }
    }

    /**
     * Finds the config of this gate: the registered config whose plugin is this gate. Mixin creates one gate for each
     * config, and sets it as the plugin of the config before it calls {@link #onLoad(String)}.
     * <p>
     * Checked against sponge-mixin 0.16.4 (Mixin 0.8.7): {@code MixinConfig.onSelect} sets the plugin handle before
     * it calls {@code onLoad}, and the configs come from {@link TineMixins#registeredConfigs()}, which reads a private
     * map of Mixin.
     *
     * @return the config, or {@code null} if no registered config has this gate as its plugin
     */
    private @Nullable IMixinConfig config() {
        for (var config : TineMixins.registeredConfigs().values()) {
            try {
                if (config.getPlugin() == this) {
                    return config;
                }
            } catch (RuntimeException e) {
                TridentLogger.debug("Skipping mixin config {} in the search for a gate: {}", config.getName(), e.toString());
            }
        }
        return null;
    }

    /**
     * Refuses the mixins of the config: it empties the lists of mixin classes that the config declares, so that Mixin
     * reads no class of the Tine, and gives {@code false} to each {@link #shouldApplyMixin(String, String)}.
     * <p>
     * Checked against sponge-mixin 0.16.4 (Mixin 0.8.7): it reads the private lists {@code mixinClasses},
     * {@code mixinClassesClient} and {@code mixinClassesServer} of {@code MixinConfig}, which Mixin reads when it
     * prepares the config, after every {@code onLoad}.
     *
     * @param config the config of this gate
     */
    private void refuse(IMixinConfig config) {
        this.refused = true;

        var type = config.getClass();
        for (var name : MIXIN_LISTS) {
            try {
                var mixins = (List<?>) TineMixins.lookup(type).findGetter(type, name, List.class).invoke(config);
                if (mixins != null) {
                    mixins.clear();
                }
            } catch (Throwable e) {
                if (e instanceof VirtualMachineError error) {
                    throw error;
                }

                TridentLogger.error("Failed to remove the mixins of the refused mixin config " + config.getName(), e);
            }
        }
    }

    /**
     * Reads the copied config through the service of Mixin, which found it in the early folder.
     *
     * @param name the name of the config
     * @return the JSON of the config, or {@code null} if it cannot be read
     */
    private static @Nullable JsonObject read(String name) {
        try (var input = MixinService.getService().getResourceAsStream(name)) {
            if (input == null) {
                TridentLogger.error("Failed to read the Tine mixin config {}, it cannot be found", name);
                return null;
            }

            var json = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            return json.isJsonObject() ? json.getAsJsonObject() : null;
        } catch (IOException | RuntimeException e) {
            TridentLogger.error("Failed to read the Tine mixin config " + name, e);
            return null;
        }
    }

    /**
     * Creates the plugin of a Tine with the class loader of Trident.
     *
     * @param className the name of the plugin class
     * @param config the name of the config, for the log
     * @return the plugin, or {@code null} if it cannot be created. Then the mixins of the config apply without a
     *     plugin, as Mixin does when it cannot create a plugin.
     */
    private static @Nullable IMixinConfigPlugin create(String className, String config) {
        try {
            return Class.forName(className, true, Trident.classLoader()).asSubclass(IMixinConfigPlugin.class).getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            TridentLogger.error("Failed to create the mixin config plugin " + className + " of mixin config " + config, e);
            return null;
        }
    }

    /**
     * @param json a JSON object, or {@code null}
     * @param key the key to read
     * @return the string under the key, or {@code null} if there is none
     */
    private static @Nullable String string(@Nullable JsonObject json, String key) {
        if (json == null) {
            return null;
        }

        JsonElement element = json.get(key);
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString() ? element.getAsString() : null;
    }

    /**
     * The state of the discovery that the first gate runs.
     */
    private enum Discovery {

        /**
         * No gate has run discovery yet.
         */
        WAITING,

        /**
         * A gate runs discovery now.
         */
        RUNNING,

        /**
         * Discovery completed.
         */
        DONE,

        /**
         * Discovery threw an exception.
         */
        FAILED
    }
}
