package de.waterdu.atlantis.trident;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.waterdu.atlantis.mod.impl.neoforge.NeoForgeTridentHost;
import de.waterdu.atlantis.trident.mixin.AddonMixins;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The mixin config plugin of each addon mixin config that the addon locator registers on NeoForge before the game
 * loads. The locator copies each config into its early folder, names this class as its {@code plugin}, and records
 * the plugin of the addon under {@value #PLUGIN_KEY} and the ID of the addon under {@value #ADDON_KEY}.
 * <p>
 * The locator also moves the mixin lists of each copy to {@value #MIXINS_KEY}, {@value #CLIENT_KEY} and
 * {@value #SERVER_KEY}, and leaves the lists of Mixin empty. Thus, if this class cannot load, Mixin reads nothing of
 * the addon.
 * <p>
 * The first {@link #onLoad(String)} of any of these configs runs Trident's discovery, once per process, while Mixin
 * selects its configs and before any Minecraft class loads. Discovery installs the class loader of Trident, so that
 * Mixin finds the mixin classes of the addons. For a config of an addon that Trident loaded, the gate gives the mixin
 * lists back to Mixin before Mixin reads them, and gives every call to the plugin of the addon. For any other config,
 * it gives nothing back, so nothing of the addon is read and the launch continues. If discovery fails, every gate
 * refuses its mixins in the same way, and addons are off for this launch.
 */
public final class AddonMixinGate implements IMixinConfigPlugin {

    /**
     * The key in a copied config that names the plugin of the addon.
     */
    public static final String PLUGIN_KEY = "atlantisPlugin";

    /**
     * The key in a copied config that names the addon.
     */
    public static final String ADDON_KEY = "atlantisAddon";

    /**
     * The key in a copied config that holds the {@code mixins} list of the config of the addon.
     */
    public static final String MIXINS_KEY = "atlantisMixins";

    /**
     * The key in a copied config that holds the {@code client} list of the config of the addon.
     */
    public static final String CLIENT_KEY = "atlantisClient";

    /**
     * The key in a copied config that holds the {@code server} list of the config of the addon.
     */
    public static final String SERVER_KEY = "atlantisServer";

    private static final Object LOCK = new Object();
    private static final List<MixinList> MIXIN_LISTS = List.of(
            new MixinList(MIXINS_KEY, "mixinClasses"),
            new MixinList(CLIENT_KEY, "mixinClassesClient"),
            new MixinList(SERVER_KEY, "mixinClassesServer")
    );
    private static Discovery discovery = Discovery.WAITING;

    private @Nullable IMixinConfigPlugin delegate;
    private boolean refused;

    /**
     * Creates a gate. Mixin creates one for each config that names this class.
     */
    public AddonMixinGate() {}

    /**
     * Runs Trident's discovery if no gate has run it yet, finds the config of this gate and the addon that owns it,
     * gives the mixin lists of the config back to Mixin, and creates the plugin of the addon. If Trident did not load
     * the addon, discovery failed, or the config cannot be read, it gives nothing back.
     *
     * @param mixinPackage the mixin package of the config
     */
    @Override
    public void onLoad(String mixinPackage) {
        var discovered = AddonMixinGate.discover();
        var config = this.config();
        if (config == null) {
            TridentLogger.error("Refusing the mixins of an addon mixin config in {}, its config cannot be found", mixinPackage);
            this.refused = true;
            return;
        }

        var copy = AddonMixinGate.read(config.getName());
        var refusal = AddonMixinGate.refusal(discovered, copy);
        if (refusal != null || copy == null) {
            TridentLogger.info("Refusing the mixins of mixin config {}, {}", config.getName(), refusal);
            this.refused = true;
            return;
        }

        if (!AddonMixinGate.giveBack(config, copy)) {
            this.refused = true;
            return;
        }

        var plugin = AddonMixinGate.string(copy, PLUGIN_KEY);
        if (plugin != null) {
            this.delegate = AddonMixinGate.create(plugin, config.getName());
        }

        if (this.delegate != null) {
            this.delegate.onLoad(mixinPackage);
        }
    }

    /**
     * @return the reference map of the plugin of the addon, or {@code null} if it has none
     */
    @Override
    public @Nullable String getRefMapperConfig() {
        return this.delegate == null ? null : this.delegate.getRefMapperConfig();
    }

    /**
     * Asks the plugin of the addon if a mixin applies.
     *
     * @param targetClassName the name of the target class
     * @param mixinClassName the name of the mixin class
     * @return {@code false} if the addon was refused, else the answer of the plugin of the addon, or {@code true} if it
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
     * Gives the targets to the plugin of the addon.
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
     * @return the extra mixins of the plugin of the addon, or {@code null} if the addon was refused or has no plugin
     */
    @Override
    public @Nullable List<String> getMixins() {
        return this.refused || this.delegate == null ? null : this.delegate.getMixins();
    }

    /**
     * Gives the call to the plugin of the addon before a mixin applies.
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
     * Gives the call to the plugin of the addon after a mixin applied.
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
     * turns addons off for this launch.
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
                    TridentLogger.error("An addon mixin config was selected while Trident discovered addons");
                    return false;
                }
                case WAITING -> discovery = Discovery.RUNNING;
            }

            try {
                AddonMixins.whileSelecting(() -> Bootstrapper.discoverAddons(new NeoForgeTridentHost()));
                discovery = Discovery.DONE;
                return true;
            } catch (Throwable e) {
                if (e instanceof VirtualMachineError error) {
                    throw error;
                }

                discovery = Discovery.FAILED;
                AddonMixinGate.failed(e);
                return false;
            }
        }
    }

    /**
     * Makes the failed discovery final for this launch: Trident gives no addons, and does not discover again at mod
     * construction. If even that fails, it logs the first error.
     *
     * @param error the error of the discovery
     */
    private static void failed(Throwable error) {
        try {
            Bootstrapper.discoveryFailed(new NeoForgeTridentHost(), error);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError virtualMachineError) {
                throw virtualMachineError;
            }

            e.addSuppressed(error);
            TridentLogger.error("Addons are off for this launch, because the early addon discovery failed", e);
        }
    }

    /**
     * Finds the config of this gate: the registered config whose plugin is this gate. Mixin creates one gate for each
     * config, and sets it as the plugin of the config before it calls {@link #onLoad(String)}.
     * <p>
     * Checked against sponge-mixin 0.16.4 (Mixin 0.8.7): {@code MixinConfig.onSelect} sets the plugin handle before
     * it calls {@code onLoad}, and the configs come from {@link AddonMixins#registeredConfigs()}, which reads a private
     * map of Mixin.
     *
     * @return the config, or {@code null} if no registered config has this gate as its plugin
     */
    private @Nullable IMixinConfig config() {
        for (var config : AddonMixins.registeredConfigs().values()) {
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
     * Finds why the mixins of a copied config must not be given back to Mixin.
     *
     * @param discovered {@code true} if Trident's discovery completed
     * @param copy the copied config, or {@code null} if it cannot be read
     * @return the reason for the log, or {@code null} if the addon of the config is loaded
     */
    private static @Nullable String refusal(boolean discovered, @Nullable JsonObject copy) {
        if (!discovered) {
            return "the addon discovery did not complete";
        }

        if (copy == null) {
            return "its copy cannot be read";
        }

        var addonId = AddonMixinGate.string(copy, ADDON_KEY);
        if (addonId == null) {
            return "it names no addon";
        }

        return Trident.isLoaded(addonId) ? null : "Trident did not load its addon " + addonId;
    }

    /**
     * Gives the mixin lists that the locator moved to the keys of Atlantis back to the lists of the config. It changes
     * nothing if it cannot reach a list.
     * <p>
     * Checked against sponge-mixin 0.16.4 (Mixin 0.8.7): it adds to the private lists {@code mixinClasses},
     * {@code mixinClassesClient} and {@code mixinClassesServer} of {@code MixinConfig}. Mixin creates an empty list
     * for each empty list in the copy, and reads the lists when it prepares the config, after every {@code onLoad}.
     *
     * @param config the config of this gate
     * @param copy the copied config
     * @return {@code true} if the lists were given back
     */
    private static boolean giveBack(IMixinConfig config, JsonObject copy) {
        var type = config.getClass();
        var additions = new ArrayList<Addition>();
        try {
            for (var list : MIXIN_LISTS) {
                var names = AddonMixinGate.names(copy.get(list.key()));
                if (names.isEmpty()) {
                    continue;
                }

                @SuppressWarnings("unchecked")
                var target = (List<String>) AddonMixins.lookup(type).findGetter(type, list.field(), List.class).invoke(config);
                if (target == null) {
                    throw new IllegalStateException("the config has no list " + list.field());
                }

                additions.add(new Addition(target, names));
            }
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError error) {
                throw error;
            }

            TridentLogger.error("Refusing the mixins of mixin config " + config.getName() + ", they cannot be given to Mixin", e);
            return false;
        }

        additions.forEach(addition -> addition.target().addAll(addition.names()));
        return true;
    }

    /**
     * Reads a mixin list of a copied config.
     *
     * @param element the list, or {@code null}
     * @return the names in the list. A JSON {@code null} entry, or an entry that is not a JSON primitive, is left out.
     */
    private static List<String> names(@Nullable JsonElement element) {
        if (element == null || !element.isJsonArray()) {
            return List.of();
        }

        var names = new ArrayList<String>();
        for (var entry : element.getAsJsonArray()) {
            if (entry.isJsonPrimitive()) {
                names.add(entry.getAsString());
            }
        }
        return names;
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
                TridentLogger.error("Failed to read the addon mixin config {}, it cannot be found", name);
                return null;
            }

            var json = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            if (!json.isJsonObject()) {
                TridentLogger.error("Failed to read the addon mixin config {}, it is not a JSON object", name);
                return null;
            }

            return json.getAsJsonObject();
        } catch (IOException | RuntimeException e) {
            TridentLogger.error("Failed to read the addon mixin config " + name, e);
            return null;
        }
    }

    /**
     * Creates the plugin of an addon with the class loader of Trident.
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
     * A mixin list of a copied config.
     *
     * @param key the key of Atlantis in the copy that holds the list
     * @param field the field of {@code MixinConfig} that holds the list
     */
    private record MixinList(String key, String field) {}

    /**
     * The names to add to a list of a config.
     *
     * @param target the list of the config
     * @param names the names to add
     */
    private record Addition(List<String> target, List<String> names) {}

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
