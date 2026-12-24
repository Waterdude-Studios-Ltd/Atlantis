package de.waterdu.atlantis.file;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.file.auto.BasicConfiguration;
import de.waterdu.atlantis.file.auto.BasicData;
import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.file.auto.FileProperties;
import de.waterdu.atlantis.file.auto.LoadOrder;
import de.waterdu.atlantis.file.auto.NoConfiguration;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.Flatfile;
import de.waterdu.atlantis.file.storage.Storage;
import de.waterdu.atlantis.file.storage.Unavailable;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Finds the classes with {@link BasicConfiguration}, {@link BasicData} or {@link FileBackedObject} in the bootstrap
 * scan, and registers their configs with {@link AtlantisConfig}.
 */
@Bootstrapped
public final class AtlantisConfigFinder {

    private static final List<Class<? extends Annotation>> ANNOTATIONS = List.of(
            BasicConfiguration.class,
            BasicData.class,
            FileBackedObject.class
    );

    private static final Supplier<Storage> DEFAULT_STORAGE = Flatfile::new;
    private static final Map<String, List<ConfigurationInstance<? extends Configuration>>> INSTANCES = new HashMap<>();
    private static final Map<String, List<ConfigurationInstance<? extends Configuration>>> BACKUP_INSTANCES = new HashMap<>();
    private static final Map<String, Set<Class<?>>> ADDON_CLASSES = new ConcurrentHashMap<>();
    private static final AtomicBoolean FOUND = new AtomicBoolean(false);
    private static final long SAVE_TIMEOUT_SECONDS = 10L;
    private static final long ALONE_TIMEOUT_SECONDS = 10L;

    private AtlantisConfigFinder() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Finds the annotated configuration classes and creates their default instances. Runs only once. Keeps a backup
     * of the found classes for {@link #restoreFromBackup()}.
     */
    @Entrypoint
    public static void find() {
        if (!AtlantisConfigFinder.FOUND.getAndSet(true)) {
            for (var annotation : ANNOTATIONS) {
                Bootstrapper.forEachAnnotatedClass(annotation, annotated -> {
                    if (Configuration.class.isAssignableFrom(annotated.clazz())) {
                        AtlantisConfigFinder.tryRegister(annotated.annotation(), annotated.clazz().asSubclass(Configuration.class));
                    }
                });
            }

            BACKUP_INSTANCES.clear();
            AtlantisConfigFinder.copyInto(INSTANCES, BACKUP_INSTANCES);
        }
    }

    /**
     * Removes the found classes and the backup, so that {@link #find()} can run again.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        INSTANCES.clear();
        BACKUP_INSTANCES.clear();
        ADDON_CLASSES.clear();
        FOUND.set(false);
    }

    /**
     * Restores the list of found configuration classes that {@link #init(boolean)} removes, so that they can register
     * again.
     * This does not change files.
     */
    public static void restoreFromBackup() {
        INSTANCES.clear();
        AtlantisConfigFinder.copyInto(BACKUP_INSTANCES, INSTANCES);
    }

    /**
     * Copies each list of found classes into the target, so that a later change to one map does not change the
     * other.
     *
     * @param source the map to copy from
     * @param target the map to copy into
     */
    private static void copyInto(
            Map<String, List<ConfigurationInstance<? extends Configuration>>> source,
            Map<String, List<ConfigurationInstance<? extends Configuration>>> target
    ) {
        source.forEach((mod, instances) -> target.put(mod, new ArrayList<>(instances)));
    }

    /**
     * Adds the configuration class to the found classes if the annotation is one of the config annotations. Does
     * nothing for other annotations.
     *
     * @param annotation the annotation on the class
     * @param clazz the configuration class
     */
    static void tryRegister(Annotation annotation, Class<? extends Configuration> clazz) {
        if (annotation instanceof BasicConfiguration configuration) {
            AtlantisConfigFinder.register(configuration, clazz);
        } else if (annotation instanceof BasicData data) {
            AtlantisConfigFinder.register(data, clazz);
        } else if (annotation instanceof FileBackedObject fbo) {
            AtlantisConfigFinder.register(fbo, clazz);
        }
    }

    /**
     * Adds a configuration class with {@link BasicConfiguration} to the found classes.
     *
     * @param configuration the annotation on the class
     * @param clazz the configuration class
     */
    private static void register(BasicConfiguration configuration, Class<? extends Configuration> clazz) {
        AtlantisConfigFinder.register(new FileProperties(configuration, clazz), clazz);
    }

    /**
     * Adds a data class with {@link BasicData} to the found classes.
     *
     * @param data the annotation on the class
     * @param clazz the data class
     */
    private static void register(BasicData data, Class<? extends Configuration> clazz) {
        AtlantisConfigFinder.register(new FileProperties(data, clazz), clazz);
    }

    /**
     * Adds a class with {@link FileBackedObject} to the found classes.
     *
     * @param fbo the annotation on the class
     * @param clazz the configuration class
     */
    private static void register(FileBackedObject fbo, Class<? extends Configuration> clazz) {
        AtlantisConfigFinder.register(new FileProperties(fbo), clazz);
    }

    /**
     * Creates the default instance of the class and adds it to the found classes of its mod. The storage comes from
     * the provider method in the properties if one is set, or else from the storage class. If the storage fails to
     * create, {@link Flatfile} is used. Logs an error if the class has no public zero-argument constructor. Does
     * nothing if the class is already found for its mod.
     *
     * @param properties the file properties from the annotation
     * @param clazz the configuration class
     */
    private static void register(final FileProperties properties, final Class<? extends Configuration> clazz) {
        Supplier<Storage> storageSupplier;
        if (!properties.providerClass().equals(NoConfiguration.class) && !properties.providerMethod().isEmpty()) {
            storageSupplier = () -> AtlantisConfigFinder.providedStorage(properties);
        } else {
            storageSupplier = () -> {
                var storageClass = properties.storage();
                try {
                    return storageClass.getConstructor().newInstance();
                } catch (ExceptionInInitializerError | InstantiationException | IllegalAccessException | NoSuchMethodException | InvocationTargetException e) {
                    AtlantisLogger.error("Failed to instantiate new storage {}, using default", storageClass.getSimpleName());
                    return AtlantisConfigFinder.DEFAULT_STORAGE.get();
                }
            };
        }

        var found = AtlantisConfigFinder.INSTANCES.computeIfAbsent(properties.mod(), ___ -> new ArrayList<>());
        if (found.stream().anyMatch(instance -> instance.clazz() == clazz)) {
            return;
        }

        try {
            found.add(
                    new ConfigurationInstance<>(properties.order(), properties.path(), clazz, storageSupplier, properties.force(), properties.aon())
            );
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException | NoSuchMethodException e) {
            AtlantisLogger.error("Failed to instantiate new {}:{} with zero-args constructor", properties.mod(), properties.path());
        }
    }

    /**
     * Gets the storage that the provider config of the properties chooses. It reads the provider config first, if the
     * mod is not ready. See {@link #provide(String, Class, String, Configuration, Map)} for the rules.
     *
     * @param properties the file properties, with a provider class and method
     * @return the storage
     */
    private static Storage providedStorage(FileProperties properties) {
        var providerClass = properties.providerClass();
        Configuration provider;
        try {
            provider = AtlantisConfig.get(properties.mod(), providerClass);
        } catch (RuntimeException e) {
            AtlantisLogger.error("Could not read " + providerClass.getSimpleName() + ", which chooses a storage", e);
            provider = null;
        }

        var config = AtlantisConfig.of(properties.mod()).configs.get(providerClass.getCanonicalName());
        var failures = config == null ? Map.<String, String>of() : config.readFailures();
        return AtlantisConfigFinder.provide(properties.mod(), providerClass, properties.providerMethod(), provider, failures);
    }

    /**
     * Gets the storage that a provider config chooses. A storage that depends on the data of a file never falls back to
     * another storage without the admin, because the data would then go to a place that the server does not read the
     * next time. The rules:
     * <ul>
     *     <li>No file yet, as on a new server: the config has its defaults, so the default choice of the provider
     *     applies.</li>
     *     <li>The file of the provider fails to read, or the provider config cannot be read: {@link Unavailable}.</li>
     *     <li>The provider method throws, for example because the database that it chooses cannot be reached, or
     *     gives {@code null}: {@link Unavailable}.</li>
     *     <li>The provider has no such method, or the method does not give a {@link Storage}: {@link Flatfile}, with
     *     an error. This is a fault of the code, which is the same at each start.</li>
     * </ul>
     *
     * @param mod the ID of the mod
     * @param providerClass the class of the provider config
     * @param methodName the name of the provider method
     * @param provider the provider config, or {@code null} if it could not be read
     * @param readFailures the files of the provider config that failed to read
     * @return the storage
     */
    @VisibleForTesting
    static Storage provide(String mod, Class<?> providerClass, String methodName, @Nullable Configuration provider, Map<String, String> readFailures) {
        var source = providerClass.getSimpleName() + "#" + methodName;
        if (provider == null) {
            return new Unavailable(source + " could not be read");
        }

        if (!readFailures.isEmpty()) {
            return new Unavailable("the file of " + source + " fails to read (" + String.join(", ", readFailures.keySet()) + ")");
        }

        var method = AtlantisConfigFinder.providerMethod(provider.getClass(), methodName);
        if (method == null) {
            AtlantisLogger.error("{} has no method {}() or {}(String). Using the default storage.", provider.getClass().getSimpleName(), methodName, methodName);
            return AtlantisConfigFinder.DEFAULT_STORAGE.get();
        }

        Object storage;
        try {
            method.setAccessible(true);
            storage = method.getParameterCount() == 0 ? method.invoke(provider) : method.invoke(provider, mod);
        } catch (InvocationTargetException e) {
            AtlantisLogger.error("The storage from " + source + " could not be made", e.getCause());
            var cause = e.getCause() == null ? e : e.getCause();
            return new Unavailable(source + " failed: " + cause);
        } catch (IllegalAccessException | RuntimeException e) {
            AtlantisLogger.error("Could not call " + source + ". Using the default storage.", e);
            return AtlantisConfigFinder.DEFAULT_STORAGE.get();
        }

        if (storage == null) {
            return new Unavailable(source + " gave no storage");
        }

        if (!(storage instanceof Storage chosen)) {
            AtlantisLogger.error("{} gives a {}, not a storage. Using the default storage.", source, storage.getClass().getSimpleName());
            return AtlantisConfigFinder.DEFAULT_STORAGE.get();
        }

        return chosen;
    }

    /**
     * Finds the provider method without parameters, or else with the mod ID as its one parameter.
     *
     * @param type the class of the provider
     * @param name the name of the method
     * @return the method, or {@code null} if there is none
     */
    private static @Nullable Method providerMethod(Class<?> type, String name) {
        try {
            return type.getDeclaredMethod(name);
        } catch (NoSuchMethodException e) {
            try {
                return type.getDeclaredMethod(name, String.class);
            } catch (NoSuchMethodException other) {
                return null;
            }
        }
    }

    /**
     * Reads the file of a configuration class and waits for it, without a registration of the class and without config events.
     * Use it for a value that is necessary before the configs register. It uses the path of the annotation, also if a listener of
     * {@link UEvent#REGISTER_CONFIG} changes the path of the registered config.
     *
     * @param clazz the configuration class, with a {@link FileBackedObject} annotation. It is no data class.
     * @param <T> the configuration type
     * @return the configuration, with its defaults if the file is empty or missing, or {@code null} if the file cannot be read
     */
    @ApiStatus.Internal
    public static <T extends Configuration> @Nullable T readAlone(Class<T> clazz) {
        try {
            var config = AtlantisConfigFinder.alone(clazz.getConstructor().newInstance());
            config.storage().read(config, true).get(ALONE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return config.hasReadFailures() ? null : config.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            AtlantisLogger.error("Failed to read {} before the configs register: {}", clazz.getSimpleName(), e.toString());
            return null;
        }
    }

    /**
     * Writes the file of a configuration and waits for it, without a registration of its class and without config events.
     *
     * @param configuration the configuration, whose class has a {@link FileBackedObject} annotation. It is no data.
     * @param <T> the configuration type
     */
    @ApiStatus.Internal
    public static <T extends Configuration> void writeAlone(T configuration) {
        try {
            var config = AtlantisConfigFinder.alone(configuration);
            config.storage().write(config).get(ALONE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            AtlantisLogger.error("Failed to write {} before the configs register: {}", configuration.getClass().getSimpleName(), e.toString());
        }
    }

    /**
     * Creates a config with a {@link Flatfile} storage that is not registered.
     *
     * @param configuration the configuration
     * @param <T> the configuration type
     * @return the config
     * @throws Exception if the storage cannot be set up
     */
    @SuppressWarnings("unchecked")
    private static <T extends Configuration> Config<T> alone(T configuration) throws Exception {
        var clazz = (Class<T>) configuration.getClass();
        var properties = new FileProperties(clazz.getAnnotation(FileBackedObject.class));
        var parent = AtlantisConfig.of(properties.mod());
        var config = new Config<>(parent, properties.mod(), clazz.getCanonicalName(), parent.gson(), configuration, clazz, new Flatfile(), properties.force(), properties.aon(), properties.order());
        config.init(properties.path());

        return config;
    }

    /**
     * Registers the found configs of Atlantis first, and then of the other mods if {@code all} is set. Removes the
     * registered classes from the found classes.
     *
     * @param all also registers the configs of the other mods
     */
    @ApiStatus.Internal
    public static void init(boolean all) {
        var atlantis = AtlantisConfigFinder.INSTANCES.remove(Atlantis.ID);
        if (atlantis != null) {
            AtlantisConfigFinder.init0(Atlantis.ID, atlantis);
        }

        if (all) {
            for (var entry : AtlantisConfigFinder.INSTANCES.entrySet()) {
                AtlantisConfigFinder.init0(entry.getKey(), entry.getValue());
            }

            AtlantisConfigFinder.gc();
        }
    }

    /**
     * Registers the configs of the mod in load order, and then calls {@link AtlantisConfig#postRegistration(String)}.
     *
     * @param modId the mod ID
     * @param instances the found configs of the mod
     */
    private static void init0(String modId, List<ConfigurationInstance<? extends Configuration>> instances) {
        instances.sort(Comparator.comparingInt(instance -> instance.order.ordinal()));

        for (var instance : instances) {
            AtlantisConfig.register(modId, instance.path, instance.clazz, instance.instance, instance.storage.get(), instance.force, instance.aon, instance.order);
        }

        AtlantisConfig.postRegistration(modId);
    }

    /**
     * Adds the config classes of a new generation of the addon to the found classes and to the backup. Classes without
     * a config annotation or that do not implement {@link Configuration} are skipped. Before the server starts,
     * {@link #init(boolean)} registers them with the other configs. After that, call {@link #loadAddon(String)}.
     *
     * @param addonId the ID of the addon
     * @param classes the classes of the new generation to check
     * @return the number of config classes that were added
     */
    public static synchronized int registerAddon(String addonId, Collection<? extends Class<?>> classes) {
        var registered = ADDON_CLASSES.computeIfAbsent(addonId, __ -> ConcurrentHashMap.newKeySet());
        var count = 0;
        for (var clazz : classes) {
            if (!Configuration.class.isAssignableFrom(clazz)) {
                continue;
            }

            for (var type : ANNOTATIONS) {
                var annotation = clazz.getAnnotation(type);
                if (annotation == null) {
                    continue;
                }

                var mod = AtlantisConfigFinder.modOf(annotation);
                var found = INSTANCES.get(mod);
                var sizeBefore = found == null ? 0 : found.size();
                AtlantisConfigFinder.tryRegister(annotation, clazz.asSubclass(Configuration.class));
                var list = INSTANCES.get(mod);
                if (list != null && list.size() > sizeBefore) {
                    var backup = BACKUP_INSTANCES.computeIfAbsent(mod, __ -> new ArrayList<>());
                    if (backup != list) {
                        backup.add(list.getLast());
                    }

                    registered.add(clazz);
                    count++;
                }

                break;
            }
        }
        return count;
    }

    /**
     * Registers and reads the found configs of the addon while the server runs, in load order. If the configs belong
     * to the mod with the ID of the addon, the mod becomes ready after that. Configs that the addon adds to another mod
     * register and read alone, without the other configs of that mod.
     *
     * @param addonId the ID of the addon
     * @return the number of configs that were registered
     */
    public static synchronized int loadAddon(String addonId) {
        var count = 0;
        for (var mod : new ArrayList<>(INSTANCES.keySet())) {
            var found = new ArrayList<>(INSTANCES.get(mod));
            var owned = new ArrayList<ConfigurationInstance<? extends Configuration>>();
            found.removeIf(instance -> {
                if (AtlantisConfigFinder.isOwnedBy(addonId, mod, instance.clazz)) {
                    owned.add(instance);
                    return true;
                }
                return false;
            });
            if (found.isEmpty()) {
                INSTANCES.remove(mod);
            } else {
                INSTANCES.put(mod, found);
            }

            if (owned.isEmpty()) {
                continue;
            }

            count += owned.size();
            if (mod.equals(addonId)) {
                AtlantisConfigFinder.init0(mod, owned);
                continue;
            }

            owned.sort(Comparator.comparingInt(instance -> instance.order.ordinal()));
            var parent = AtlantisConfig.of(mod);
            for (var instance : owned) {
                AtlantisConfig.register(mod, instance.path, instance.clazz, instance.instance, instance.storage.get(), instance.force, instance.aon, instance.order);
                var config = parent.configs.get(instance.clazz.getCanonicalName());
                if (config != null && (!config.isPlayerData() || config.shouldForceLoad())) {
                    config.read(true).whenComplete((result, error) -> config.runTask(config::writeAfterRead));
                }
            }
        }
        return count;
    }

    /**
     * Runs the storage join of each player data config of the addon for each online player, as a login does: it reads the
     * data or makes new data. Trident calls it after a set-up of an addon while the server runs, because the login of
     * these players came before it.
     *
     * @param addonId the ID of the addon
     * @param login also runs the login callback of the data
     */
    public static void joinOnlinePlayers(String addonId, boolean login) {
        var players = AtlantisConfigFinder.onlinePlayers();
        for (var config : AtlantisConfig.playerConfigs()) {
            if (AtlantisConfigFinder.isOwnedBy(addonId, config.owner(), config.classes().getConfigurationClass())) {
                for (var player : players) {
                    if (login) {
                        config.storage().onPlayerJoin(config, player);
                    } else {
                        config.storage().onPlayerPresent(config, player);
                    }
                }
            }
        }
    }

    /**
     * @return a copy of the online players, empty if no server runs
     */
    private static List<ServerPlayer> onlinePlayers() {
        var server = Mods.modLoader().server();
        var players = server == null ? null : server.getPlayerList();
        return players == null ? List.of() : List.copyOf(players.getPlayers());
    }

    /**
     * Logs the player data of the removed configs that could not be saved, then releases the storages of the removed
     * configs that no registered config uses.
     *
     * @param addonId the ID of the addon
     * @param removed the configs that were removed
     */
    private static void releaseStorages(String addonId, List<Config<? extends Configuration>> removed) {
        for (var config : removed) {
            var unsaved = config.queuedSaves();
            if (!unsaved.isEmpty()) {
                TridentLogger.error("Cannot save {} instances of {} of addon {}: {}", unsaved.size(), config.name(), addonId, unsaved);
            }
        }

        var inUse = Collections.newSetFromMap(new IdentityHashMap<Storage, Boolean>());
        for (var parent : AtlantisConfig.allInstances()) {
            for (var config : parent.configs.values()) {
                inUse.add(config.storage());
            }
        }

        var destructed = Collections.newSetFromMap(new IdentityHashMap<Storage, Boolean>());
        for (var config : removed) {
            if (!inUse.contains(config.storage()) && destructed.add(config.storage())) {
                try {
                    config.destruct();
                } catch (RuntimeException e) {
                    TridentLogger.error("Cannot release the storage of " + config.name() + " of addon " + addonId, e);
                }
            }
        }
    }

    /**
     * Saves and removes the configs of the addon. A config belongs to the addon if the {@code mod} of its annotation is
     * the ID of the addon, or if the addon owns its class. It writes the data, the player data that waits for a save and
     * the player data of the online players, and waits for these writes and for those that already run, at most ten
     * seconds. The writes start at once from the calling thread, without a hand-off to the server thread and without a
     * delay between them. It does not write plain configurations, so that changes to their files stay for the next load. It
     * also leaves out other data in a storage that several servers can share ({@link Storage#writeAfterRead()}), because the
     * write would replace what the other servers saved. That data is stored already when code saved it.
     * Then it releases the storages that no other config uses, after the writes end, and removes the
     * configs from the found classes and from the backup. The mod with the ID of the addon becomes not ready.
     *
     * @param addonId the ID of the addon
     * @return the number of registered configs that were removed
     */
    public static synchronized int unregisterAddon(String addonId) {
        var removed = new ArrayList<Config<? extends Configuration>>();
        for (var parent : AtlantisConfig.allInstances()) {
            parent.configs.values().removeIf(config -> {
                if (AtlantisConfigFinder.isOwnedBy(addonId, config.owner(), config.classes().getConfigurationClass())) {
                    removed.add(config);
                    AtlantisConfig.forget(config);
                    return true;
                }
                return false;
            });
        }

        var online = AtlantisConfigFinder.onlinePlayers().stream().map(ServerPlayer::getUUID).toList();
        var saves = new ArrayList<CompletableFuture<Boolean>>();
        for (var config : removed) {
            try {
                if (config.isPlayerData()) {
                    config.queueLoaded(online);
                } else if (config.isData() && config.storage().writeAfterRead()) {
                    config.write();
                }

                saves.add(config.retire());
            } catch (RuntimeException e) {
                TridentLogger.error("Cannot save " + config.name() + " of addon " + addonId, e);
            }
        }

        var allSaves = CompletableFuture.allOf(saves.toArray(CompletableFuture[]::new));
        var finished = false;
        try {
            allSaves.get(SAVE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            finished = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            finished = true;
            TridentLogger.error("Cannot save all configs of addon " + addonId, e);
        } catch (TimeoutException e) {
            TridentLogger.error("The saves of the configs of addon " + addonId + " take longer than " + SAVE_TIMEOUT_SECONDS + " seconds. Their storages are released when the saves end.", e);
        }

        if (finished) {
            AtlantisConfigFinder.releaseStorages(addonId, removed);
        } else {
            allSaves.whenComplete((done, error) -> AtlantisConfigFinder.releaseStorages(addonId, removed));
        }

        AtlantisConfigFinder.removeFound(addonId, INSTANCES);
        AtlantisConfigFinder.removeFound(addonId, BACKUP_INSTANCES);
        ADDON_CLASSES.remove(addonId);
        AtlantisConfig.allInstances().stream()
                .filter(parent -> parent.configs.isEmpty())
                .forEach(parent -> parent.ready.set(false));

        return removed.size();
    }

    /**
     * Counts the registered configs and the found configs that belong to the addon.
     *
     * @param addonId the ID of the addon
     * @return the number of configs of the addon
     */
    public static synchronized int countOwnedBy(String addonId) {
        var count = 0;
        for (var parent : AtlantisConfig.allInstances()) {
            for (var config : parent.configs.values()) {
                if (AtlantisConfigFinder.isOwnedBy(addonId, config.owner(), config.classes().getConfigurationClass())) {
                    count++;
                }
            }
        }

        for (var entry : INSTANCES.entrySet()) {
            for (var instance : entry.getValue()) {
                if (AtlantisConfigFinder.isOwnedBy(addonId, entry.getKey(), instance.clazz)) {
                    count++;
                }
            }
        }

        return count;
    }

    /**
     * Removes the found configs of the addon from the map.
     *
     * @param addonId the ID of the addon
     * @param found the found configs by mod
     */
    private static void removeFound(String addonId, Map<String, List<ConfigurationInstance<? extends Configuration>>> found) {
        found.entrySet().removeIf(entry -> {
            entry.getValue().removeIf(instance -> AtlantisConfigFinder.isOwnedBy(addonId, entry.getKey(), instance.clazz));
            return entry.getValue().isEmpty();
        });
    }

    /**
     * Checks if a config belongs to the addon.
     *
     * @param addonId the ID of the addon
     * @param mod the mod of the config
     * @param clazz the configuration class
     * @return {@code true} if the mod is the addon, or if the addon owns or registered the class
     */
    private static boolean isOwnedBy(String addonId, String mod, Class<?> clazz) {
        if (mod.equals(addonId)) {
            return true;
        }

        var registered = ADDON_CLASSES.get(addonId);
        if (registered != null && registered.contains(clazz)) {
            return true;
        }

        return addonId.equals(AddonOwnership.ownerOf(clazz));
    }

    /**
     * @param annotation a config annotation
     * @return the value of {@code mod()} of the annotation
     */
    private static String modOf(Annotation annotation) {
        return switch (annotation) {
            case BasicConfiguration configuration -> configuration.mod();
            case BasicData data -> data.mod();
            case FileBackedObject fbo -> fbo.mod();
            default -> Atlantis.ID;
        };
    }

    /**
     * Removes all found classes. The backup stays.
     */
    private static void gc() {
        AtlantisConfigFinder.INSTANCES.clear();
    }

    /**
     * Holds a found config until it registers.
     *
     * @param order the load order relative to the other configs of the mod
     * @param path the path of the file or directory, relative to the config directory of the mod
     * @param clazz the configuration class
     * @param instance the default configuration instance
     * @param storage supplies the storage of the config
     * @param force reads player data from storage when the configs of the mod load
     * @param aon writes the files in the AON format instead of JSON
     * @param <T> the configuration type
     */
    private record ConfigurationInstance<T extends Configuration>(
            LoadOrder order,
            String path,
            Class<T> clazz,
            T instance,
            Supplier<Storage> storage,
            boolean force,
            boolean aon
    ) {

        /**
         * Creates the default instance with the public zero-argument constructor of the class.
         *
         * @param order the load order relative to the other configs of the mod
         * @param path the path of the file or directory, relative to the config directory of the mod
         * @param clazz the configuration class
         * @param storage supplies the storage of the config
         * @param force reads player data from storage when the configs of the mod load
         * @param aon writes the files in the AON format instead of JSON
         * @throws InstantiationException if the class is abstract
         * @throws IllegalAccessException if the constructor is not accessible
         * @throws NoSuchMethodException if the class has no public zero-argument constructor
         * @throws InvocationTargetException if the constructor throws
         */
        public ConfigurationInstance(
                LoadOrder order,
                String path,
                Class<T> clazz,
                Supplier<Storage> storage,
                boolean force,
                boolean aon
        ) throws InstantiationException, IllegalAccessException, NoSuchMethodException, InvocationTargetException {
            this(order, path, clazz, clazz.getConstructor().newInstance(), storage, force, aon);
        }
    }
}
