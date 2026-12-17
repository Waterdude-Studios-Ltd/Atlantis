package de.waterdu.atlantis.file;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.file.auto.LoadOrder;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.Volatile;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Registers configs whose instances stay in memory, for {@code de.waterdu.atlantis.testing.TineTesting}. A config of
 * this class has {@link Volatile} storage: it reads and writes no file, and it has the instances that a test puts.
 * Each method uses the same steps as the registration at server start: {@link AtlantisConfig#register},
 * {@link Config#remapLang()} and {@link AtlantisConfig#postRegistration(String)}. {@link #snapshot(String)} and
 * {@link #restore(State)} give a mod back the configs and the loads that it had before a test, and
 * {@link #beginLoad(String, CompletableFuture)} starts a load that the test ends. Each method throws while a server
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
     * Saves the state of the configs of a mod, so that {@link #restore(State)} can give it back later: the configs, the
     * ready state and the tracker of the loads. Then gives the mod a new tracker in which no load has started, so that
     * the loads of the test do not change the saved tracker.
     *
     * @param mod the ID of the mod
     * @return the state of the mod before the call
     * @throws IllegalStateException if a server runs
     */
    public static State snapshot(String mod) {
        InMemoryConfigs.checkNoServer();
        var instance = AtlantisConfig.of(mod);
        var state = new State(mod, Map.copyOf(instance.configs), instance.ready(), instance.loads);
        instance.loads = AtlantisConfig.newLoads();
        return state;
    }

    /**
     * Gives a mod back the configs, the ready state and the tracker of the loads of the state: it removes each config
     * that the state does not have, puts back each config of the state that another config replaced, and sets the
     * ready state and the tracker. A config that comes back keeps the instances that it holds. So
     * {@code CONFIG.isLoading()} and {@code CONFIG.loaded()} of the mod give what they gave before
     * {@link #snapshot(String)}.
     *
     * @param state the state from {@link #snapshot(String)}
     * @throws IllegalStateException if a server runs
     */
    public static void restore(State state) {
        InMemoryConfigs.checkNoServer();
        var instance = AtlantisConfig.of(state.mod);
        for (var config : List.copyOf(instance.configs.values())) {
            if (state.configs.get(config.key()) != config && instance.configs.remove(config.key(), config)) {
                AtlantisConfig.forget(config);
            }
        }

        for (var config : state.configs.values()) {
            instance.configs.put(config.key(), config);
            AtlantisConfig.remember(config);
        }

        instance.ready.set(state.ready);
        instance.loads = state.loads;
    }

    /**
     * Starts a load of the configs of a mod that waits for a future of the caller, as a reload waits for its reads.
     * Until the future completes, {@code CONFIG.isLoading()} of the mod gives {@code true}, and
     * {@code CONFIG.loaded()} gives the future of this load. The load reads no config.
     *
     * @param mod the ID of the mod
     * @param read completes the load: with {@code true} for a load without failures, with {@code false} or an
     *     exception for a load that failed
     * @throws IllegalStateException if a server runs
     */
    public static void beginLoad(String mod, CompletableFuture<Boolean> read) {
        InMemoryConfigs.checkNoServer();
        AtlantisConfig.of(mod).loads.begin(List.of(read), read::join);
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

    /**
     * The configs of a mod at one time, with the ready state and the tracker of the loads. Only
     * {@link #restore(State)} reads it.
     */
    public static final class State {

        private final String mod;
        private final Map<String, Config<? extends Configuration>> configs;
        private final boolean ready;
        private final ConfigLoads loads;

        /**
         * Creates the state.
         *
         * @param mod the ID of the mod
         * @param configs the configs of the mod, by key
         * @param ready {@code true} if the configs of the mod were ready
         * @param loads the tracker of the loads of the mod
         */
        private State(String mod, Map<String, Config<? extends Configuration>> configs, boolean ready, ConfigLoads loads) {
            this.mod = mod;
            this.configs = configs;
            this.ready = ready;
            this.loads = loads;
        }

        /**
         * @return the ID of the mod
         */
        public String mod() {
            return this.mod;
        }
    }
}
