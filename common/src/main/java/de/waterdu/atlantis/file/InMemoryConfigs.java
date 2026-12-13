package de.waterdu.atlantis.file;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.file.auto.LoadOrder;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.Volatile;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;

/**
 * Registers configs whose instances stay in memory, for {@code de.waterdu.atlantis.testing.TineTesting}. A config of
 * this class has {@link Volatile} storage: it reads and writes no file, and it has the instances that a test puts.
 * Each method uses the same steps as the registration at server start: {@link AtlantisConfig#register},
 * {@link Config#remapLang()} and {@link AtlantisConfig#postRegistration(String)}. Each method throws while a server
 * runs, so that no server config changes to memory only.
 */
@ApiStatus.Internal
@VisibleForTesting
public final class InMemoryConfigs {

    private InMemoryConfigs() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Registers a config in memory, and replaces the config of the class if it has one. The config has the
     * configuration that the caller gives, and no instances of data. The configs of the mod do not become ready until
     * {@link #load(String)}.
     *
     * @param mod the ID of the mod that owns the config
     * @param path the path from the annotation of the class. No file is read or written there.
     * @param clazz the configuration class
     * @param configuration the configuration, such as a new default instance
     * @param lang maps the fields of the configuration to the messages of the mod, as an i18n file does
     * @param <T> the configuration type
     * @return the registered config
     * @throws IllegalStateException if a server runs, or if the config fails to register
     */
    public static <T extends Configuration> Config<T> register(String mod, String path, Class<T> clazz, T configuration, boolean lang) {
        InMemoryConfigs.checkNoServer();
        AtlantisConfig.register(mod, path, clazz, configuration, new Volatile(), false, lang, false, LoadOrder.NORMAL);
        var config = AtlantisConfig.of(mod).configs.get(clazz.getCanonicalName());
        if (config == null || config.get() != configuration) {
            throw new IllegalStateException("The config " + clazz.getName() + " of " + mod + " failed to register. The log gives the cause.");
        }

        config.remapLang();

        @SuppressWarnings("unchecked")
        var result = (Config<T>) config;
        return result;
    }

    /**
     * Reads each config of the mod and makes the configs of the mod ready, as the server start does. In-memory configs
     * read nothing, so the configurations and instances stay. Then {@code CONFIG.get(...)} of the mod gives the
     * registered configuration, and {@code CONFIG.isLoading()} gives {@code false}.
     *
     * @param mod the ID of the mod
     * @throws IllegalStateException if a server runs
     */
    public static void load(String mod) {
        InMemoryConfigs.checkNoServer();
        AtlantisConfig.postRegistration(mod);
    }

    /**
     * Removes a config that {@link #register} registered, if it is still the config of its class. The configs of its
     * mod are not ready after that if the mod has no other config.
     *
     * @param config the config
     * @throws IllegalStateException if a server runs
     */
    public static void unregister(Config<?> config) {
        InMemoryConfigs.checkNoServer();
        var parent = AtlantisConfig.of(config.owner());
        if (parent.configs.remove(config.key(), config)) {
            AtlantisConfig.forget(config);
        }

        if (parent.configs.isEmpty()) {
            parent.ready.set(false);
        }
    }

    /**
     * Checks that no server runs.
     *
     * @throws IllegalStateException if a server runs
     */
    private static void checkNoServer() {
        if (Mods.isDelegatePresent(ModLoaderDelegate.class) && Mods.modLoader().server() != null) {
            throw new IllegalStateException("Configs in memory are only for unit tests without a server");
        }
    }
}
