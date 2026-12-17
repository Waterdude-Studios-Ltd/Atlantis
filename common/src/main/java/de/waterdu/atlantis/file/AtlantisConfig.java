package de.waterdu.atlantis.file;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.Lists;
import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.file.auto.LoadOrder;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.datatypes.Data;
import de.waterdu.atlantis.file.datatypes.NamedData;
import de.waterdu.atlantis.file.datatypes.PlayerData;
import de.waterdu.atlantis.file.storage.Storage;
import de.waterdu.atlantis.file.typeadapters.InterfaceTypeAdapter;
import de.waterdu.atlantis.file.typeadapters.NumberListTypeAdapter;
import de.waterdu.atlantis.file.typeadapters.ResourceLocationTypeAdapter;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.meta.ConfigEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.meta.GatherTypeAdaptersEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.TineOwnership;
import de.waterdu.atlantis.ui.api.Layout;
import de.waterdu.atlantis.ui.api.LayoutGroup;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;
import de.waterdu.atlantis.util.codec.ResourceOrTagKey;
import de.waterdu.atlantis.util.config.Configurable;
import de.waterdu.atlantis.util.config.DatabaseSettings;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.config.Leaderboard;
import de.waterdu.atlantis.util.config.RedisSettings;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import de.waterdu.atlantis.util.java.DateTimePattern;
import de.waterdu.atlantis.util.java.DecimalPattern;
import de.waterdu.atlantis.util.java.Range;
import de.waterdu.atlantis.util.java.Timezone;
import de.waterdu.atlantis.util.java.math.Formula;
import de.waterdu.atlantis.util.level.ConfigurableLevel;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.level.LocalPosition;
import de.waterdu.atlantis.util.server.Command;
import de.waterdu.atlantis.util.text.Placeholder;
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.adventure.Adventure;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Holds the configs of one mod, its config directory and its {@link Gson}. The static methods find the instance of a
 * mod by its ID. Most code uses {@link Atlantis#CONFIG} instead.
 */
@Bootstrapped(Bootstrapped.Priority.HIGH)
public final class AtlantisConfig {

    private static final Map<String, AtlantisConfig> INSTANCES = new ConcurrentHashMap<>();
    private static final AtomicBoolean STORAGES_DESTRUCTED = new AtomicBoolean(false);
    private static final Map<Class<?>, String> CLASS_TO_MOD = new ConcurrentHashMap<>();
    private static final List<Config<? extends PlayerData>> PLAYER_CONFIGS = new CopyOnWriteArrayList<>();
    private static final Map<Type, Object> TYPE_ADAPTERS = new HashMap<>();
    private static final Map<Type, String> TYPE_ADAPTER_OWNERS = new HashMap<>();
    
    static {
        TYPE_ADAPTERS.put(Configuration.class, new InterfaceTypeAdapter<Configuration>());
        TYPE_ADAPTERS.put(Data.class, new InterfaceTypeAdapter<Data>());
        TYPE_ADAPTERS.put(NamedData.class, new InterfaceTypeAdapter<NamedData>());
        TYPE_ADAPTERS.put(PlayerData.class, new InterfaceTypeAdapter<PlayerData>());
        TYPE_ADAPTERS.put(ResourceLocation.class, new ResourceLocationTypeAdapter());
        TYPE_ADAPTERS.put(Text.class, new Text.TypeAdapter());
        TYPE_ADAPTERS.put(Text.Immutable.class, new Text.Immutable.TypeAdapter());
        TYPE_ADAPTERS.put(net.kyori.adventure.text.Component.class, new Adventure.ComponentTypeAdapter());
        TYPE_ADAPTERS.put(LevelPosition.class, new LevelPosition.TypeAdapter());
        TYPE_ADAPTERS.put(LocalPosition.class, new LocalPosition.TypeAdapter());
        TYPE_ADAPTERS.put(ConfigurableLevel.class, new ConfigurableLevel.TypeAdapter());
        TYPE_ADAPTERS.put(LayoutGroup.class, new LayoutGroup.TypeAdapter());
        TYPE_ADAPTERS.put(Layout.class, new Layout.TypeAdapter());
        TYPE_ADAPTERS.put(Layout.Data.class, new Layout.Data.TypeAdapter());
        TYPE_ADAPTERS.put(Formula.class, new Formula.TypeAdapter());
        TYPE_ADAPTERS.put(ConfigurableItemStack.class, new ConfigurableItemStack.TypeAdapter());
        TYPE_ADAPTERS.put(RedisSettings.class, new RedisSettings.TypeAdapter());
        TYPE_ADAPTERS.put(RedisSettings.URL.class, new RedisSettings.TypeAdapter());
        TYPE_ADAPTERS.put(RedisSettings.Explicit.class, new RedisSettings.TypeAdapter());
        TYPE_ADAPTERS.put(DatabaseSettings.class, new DatabaseSettings.TypeAdapter());
        TYPE_ADAPTERS.put(DatabaseSettings.URL.class, new DatabaseSettings.TypeAdapter());
        TYPE_ADAPTERS.put(DatabaseSettings.Explicit.class, new DatabaseSettings.TypeAdapter());
        TYPE_ADAPTERS.put(Message.class, new Message.TypeAdapter());
        TYPE_ADAPTERS.put(Timezone.class, new Timezone.TypeAdapter());
        TYPE_ADAPTERS.put(Leaderboard.class, new Leaderboard.TypeAdapter());
        TYPE_ADAPTERS.put(DateTimePattern.class, new DateTimePattern.TypeAdapter());
        TYPE_ADAPTERS.put(PlayerReference.class, new PlayerReference.TypeAdapter());
        TYPE_ADAPTERS.put(DecimalPattern.class, new DecimalPattern.TypeAdapter());
        TYPE_ADAPTERS.put(Command.class, new Command.TypeAdapter());
        TYPE_ADAPTERS.put(Key.class, new Key.TypeAdapter());
        TYPE_ADAPTERS.put(ResourceOrTagKey.class, new ResourceOrTagKey.TypeAdapter());

        for (var adapter : NumberListTypeAdapter.ADAPTERS) {
            TYPE_ADAPTERS.put(adapter.type(), adapter);
        }

        for (var adapter : Range.TypeAdapter.ADAPTERS) {
            TYPE_ADAPTERS.put(adapter.type(), adapter);
        }
    }

    private GsonBuilder gsonBuilder;
    private final List<Customizer> customizers = new CopyOnWriteArrayList<>();
    private Gson gson = null;

    private final Lock readyLock = new ReentrantLock(true);

    private final PendingTasks<Void> scheduledTasks = new PendingTasks<>();

    AtomicBoolean ready = new AtomicBoolean(false);

    private volatile CompletableFuture<Void> reads = CompletableFuture.completedFuture(null);

    volatile ConfigLoads loads = AtlantisConfig.newLoads();

    final Map<String, Config<? extends Configuration>> configs = new ConcurrentHashMap<>();
    private File dir;

    /**
     * Creates the {@link GsonBuilder} with the default settings, the Atlantis type adapters, the type adapters of the
     * mod proxies and the default {@link Configurable} contexts.
     */
    private AtlantisConfig() {
        this.gsonBuilder = AtlantisConfig.createBuilder();
    }

    /**
     * Creates a {@link GsonBuilder} with the default settings, the Atlantis type adapters, the type adapters of the
     * mod proxies and the default {@link Configurable} contexts.
     *
     * @return the new builder
     */
    private static GsonBuilder createBuilder() {
        var builder = new GsonBuilder().setPrettyPrinting()
                .disableHtmlEscaping()
                .enableComplexMapKeySerialization()
                .serializeNulls()
                .setLenient()
                .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES);

        for (var entry : TYPE_ADAPTERS.entrySet()) {
            builder.registerTypeAdapter(entry.getKey(), entry.getValue());
        }

        Mods.forEachProxy(proxy -> proxy.registerTypeAdapters(builder));
        Configurable.registerDefaultContexts(builder);

        return builder;
    }

    /**
     * Collects the type adapters that listeners add with {@link GatherTypeAdaptersEventPayload}, and rebuilds the
     * {@link Gson} of each instance.
     */
    @Entrypoint
    @SuppressWarnings("unused")
    private static void bootstrap() {
        GatherTypeAdaptersEventPayload.retrieve(TYPE_ADAPTERS, TYPE_ADAPTER_OWNERS);

        for (var entry : INSTANCES.entrySet()) {
            entry.getValue().rebuildGson();
        }
    }

    /**
     * Gathers the type adapters of a new generation of the Tine from its {@link UEvent#GATHER_TYPE_ADAPTERS}
     * listeners, then rebuilds the {@link GsonBuilder} and the {@link Gson} of each instance. Configs that are already
     * registered keep their old {@link Gson}.
     *
     * @param tineId the ID of the Tine
     */
    public static synchronized void gatherTineTypeAdapters(String tineId) {
        GatherTypeAdaptersEventPayload.retrieveFor(tineId, TYPE_ADAPTERS, TYPE_ADAPTER_OWNERS);
        AtlantisConfig.rebuildBuilders();
    }

    /**
     * Removes the type adapters and the builder changes of the Tine, then rebuilds the {@link GsonBuilder} and the
     * {@link Gson} of each instance, so that no {@link Gson} holds an adapter of the Tine. It removes the instance of
     * the mod with the ID of the Tine if it has no configs. Configs that are still registered keep their old
     * {@link Gson}.
     *
     * @param tineId the ID of the Tine
     * @return the number of removed type adapters and builder changes
     */
    public static synchronized int invalidateTine(String tineId) {
        var removed = 0;
        var iterator = TYPE_ADAPTERS.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (AtlantisConfig.isAdapterOwnedBy(tineId, entry.getKey(), entry.getValue())) {
                iterator.remove();
                TYPE_ADAPTER_OWNERS.remove(entry.getKey());
                removed++;
            }
        }

        for (var instance : INSTANCES.values()) {
            var before = instance.customizers.size();
            instance.customizers.removeIf(customizer -> tineId.equals(customizer.owner()) || tineId.equals(TineOwnership.ownerOfObject(customizer.consumer())));
            removed += before - instance.customizers.size();
        }

        var own = INSTANCES.get(tineId);
        if (own != null && own.configs.isEmpty()) {
            INSTANCES.remove(tineId);
        }

        if (removed > 0) {
            AtlantisConfig.rebuildBuilders();
        }

        return removed;
    }

    /**
     * Counts the type adapters and builder changes of the Tine.
     *
     * @param tineId the ID of the Tine
     * @return the number of type adapters and builder changes of the Tine
     */
    public static synchronized int countTypeAdaptersOwnedBy(String tineId) {
        var count = 0;
        for (var entry : TYPE_ADAPTERS.entrySet()) {
            if (AtlantisConfig.isAdapterOwnedBy(tineId, entry.getKey(), entry.getValue())) {
                count++;
            }
        }

        for (var instance : INSTANCES.values()) {
            for (var customizer : instance.customizers) {
                if (tineId.equals(customizer.owner())) {
                    count++;
                }
            }
        }

        return count;
    }

    /**
     * Checks if the type adapter belongs to the Tine.
     *
     * @param tineId the ID of the Tine
     * @param type the type of the adapter
     * @param adapter the adapter
     * @return {@code true} if the Tine added the adapter, or owns the adapter or its type
     */
    private static boolean isAdapterOwnedBy(String tineId, Type type, Object adapter) {
        if (tineId.equals(TYPE_ADAPTER_OWNERS.get(type)) || tineId.equals(TineOwnership.ownerOfObject(adapter))) {
            return true;
        }
        return type instanceof Class<?> clazz && tineId.equals(TineOwnership.ownerOf(clazz));
    }

    /**
     * Creates a new {@link GsonBuilder} for each instance, applies the builder changes of the instance again, and
     * rebuilds its {@link Gson}.
     */
    private static void rebuildBuilders() {
        for (var instance : INSTANCES.values()) {
            var builder = AtlantisConfig.createBuilder();
            for (var customizer : instance.customizers) {
                customizer.consumer().accept(builder);
            }

            instance.gsonBuilder = builder;
            instance.rebuildGson();
        }
    }

    /**
     * Removes the config from the class index and from the player data configs. It does not remove the config from
     * its instance.
     *
     * @param config the config
     */
    static void forget(Config<? extends Configuration> config) {
        CLASS_TO_MOD.remove(config.classes().getConfigurationClass(), config.owner());
        PLAYER_CONFIGS.remove(config);
    }

    /**
     * Adds the config to the class index and, if it holds player data, to the player data configs. It is the opposite
     * of {@link #forget(Config)}. It does not add the config to its instance.
     *
     * @param config the config
     */
    @SuppressWarnings("unchecked")
    static void remember(Config<? extends Configuration> config) {
        CLASS_TO_MOD.put(config.classes().getConfigurationClass(), config.owner());
        if (config.isPlayerData() && !PLAYER_CONFIGS.contains(config)) {
            PLAYER_CONFIGS.add((Config<? extends PlayerData>) config);
        }
    }

    /**
     * Changes the {@link GsonBuilder} and then rebuilds the {@link Gson}.
     *
     * @param scope changes the builder
     */
    private void gsonBuilder(Consumer<GsonBuilder> scope) {
        scope.accept(gsonBuilder);
        rebuildGson();
    }

    /**
     * Adds type adapters to the {@link Gson} of the mod.
     * Configs that are already registered keep their old {@link Gson}. Call this before the configs of the mod
     * register.
     */
    public static void registerTypeAdapters(String mod, Consumer<GsonBuilder> consumer) {
        AtlantisConfig.of(mod).registerTypeAdapters(consumer);
    }

    /**
     * Adds type adapters to the {@link Gson} of the mod.
     * Configs that are already registered keep their old {@link Gson}. Call this before the configs of the mod
     * register.
     */
    public void registerTypeAdapters(Consumer<GsonBuilder> consumer) {
        this.customizers.add(new Customizer(TineOwnership.callerTine(), consumer));
        this.gsonBuilder(consumer);
    }

    /**
     * Builds the {@link Gson} if it is not built yet.
     */
    public void ensureGsonBuilt() {
        if (this.gson == null) {
            this.rebuildGson();
        }
    }

    /**
     * Builds a new {@link Gson} from the current {@link GsonBuilder}.
     */
    public void rebuildGson() {
        this.gson = this.gsonBuilder.create();
    }

    /**
     * @return the {@link Gson} of the mod. It is built on the first call.
     */
    public Gson gson() {
        this.ensureGsonBuilt();
        return this.gson;
    }

    /**
     * Creates a new instance for the mod and replaces the old instance.
     *
     * @param mod the mod ID
     */
    @SuppressWarnings("all")
    @ApiStatus.Internal
    static void preRegistration(String mod) {
        INSTANCES.put(mod, preRegistration0(mod));
    }

    /**
     * Creates a new instance for the mod and creates its config directory. The instance is not stored.
     *
     * @param mod the mod ID
     * @return the new instance
     */
    @SuppressWarnings("all")
    @ApiStatus.Internal
    static AtlantisConfig preRegistration0(String mod) {
        var instance = new AtlantisConfig();
        instance.dir = AtlantisConfig.resolveDir(mod);
        return instance;
    }

    /**
     * Creates the config directory of the loader and the directory of the mod in it, if they do not exist.
     *
     * @param mod the mod ID
     * @return the config directory of the mod
     */
    private static File resolveDir(String mod) {
        var all = Mods.modLoader().configDir().toFile();
        if (all.mkdir()) {
            AtlantisLogger.info("Created config directory");
        }

        var dir = new File(all, mod);
        dir.mkdir();
        return dir;
    }

    /**
     * Removes the configs, the scheduled tasks, the loads and the directory of each instance, and marks each instance
     * as not ready. The instances stay registered.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        for (var instance : INSTANCES.values()) {
            instance.configs.clear();
            instance.scheduledTasks.clear();
            instance.ready.set(false);
            instance.dir = null;
            instance.loads = AtlantisConfig.newLoads();
        }

        CLASS_TO_MOD.clear();
        PLAYER_CONFIGS.clear();
        STORAGES_DESTRUCTED.set(false);
    }

    /**
     * Reads the configuration from storage and blocks until the read completes. If storage has no value, writes the
     * default configuration.
     *
     * @param mod the mod ID
     * @param clazz the configuration class
     * @param <T> the configuration type
     * @return the configuration, or {@code null} if the read fails
     */
    @SuppressWarnings("unchecked")
    @ApiStatus.Internal
    static <T extends Configuration> T getDuringRegistration(String mod, Class<? extends T> clazz) {
        var config = AtlantisConfig.of(mod).configs.get(clazz.getCanonicalName());
        try {
            var result = config.read(true).get();
            if (!result) {
                config.writeAfterRead();
            }

            config.remapLang();
            return (T) config.get();
        } catch (ExecutionException | InterruptedException e) {
            AtlantisLogger.error("Failed immediate read of {}: {}", config.name(), e.getMessage());
            return null;
        }
    }

    /**
     * Starts to read each config of the mod in load order, and writes each config after its read. Player data is
     * read only if it is force loaded. Then marks the mod as ready.
     *
     * @param modId the mod ID
     */
    @ApiStatus.Internal
    static void postRegistration(String modId) {
        var instance = AtlantisConfig.of(modId);
        var configs = Lists.newArrayList(instance.configs.values());
        configs.sort(Comparator.comparingInt(config -> config.order().ordinal()));

        var reads = new ArrayList<CompletableFuture<?>>();
        var read = new ArrayList<Config<?>>();
        for (final var config : configs) {
            if (!config.isPlayerData() || config.shouldForceLoad()) {
                read.add(config);
                reads.add(config.read(true).whenComplete((r, err) -> config.runTask(config::writeAfterRead)));
            }
        }

        instance.reads = CompletableFuture.allOf(reads.toArray(CompletableFuture[]::new));
        instance.loads.begin(reads, () -> read.stream().noneMatch(Config::hasReadFailures));

        if (instance.readyLock.tryLock()) {
            instance.ready.set(true);
            instance.readyLock.unlock();
        }
    }

    /**
     * Marks the mod as not ready and calls {@link AtlantisConfigFinder#restoreFromBackup()}, so that the configs can
     * register again.
     *
     * @param mod the mod ID
     */
    @ApiStatus.Internal
    public static void markUnready(String mod) {
        var instance = AtlantisConfig.of(mod);
        if (instance.readyLock.tryLock()) {
            instance.ready.set(false);
            AtlantisConfigFinder.restoreFromBackup();
            instance.readyLock.unlock();
        }
    }

    /**
     * @return {@code true} after all configs of the mod register. The reads that start then can still be in progress.
     */
    public boolean ready() {
        return this.ready.get();
    }

    /**
     * Gets the reads that the last registration of the configs of a mod started.
     *
     * @param mod the mod ID
     * @return a future that completes when the configs of the mod are read. It completes at once if the mod has no
     *     configs.
     */
    public static CompletableFuture<Void> reads(String mod) {
        var instance = AtlantisConfig.INSTANCES.get(mod);
        return instance == null ? CompletableFuture.completedFuture(null) : instance.reads;
    }

    /**
     * Gets the newest load of the configs of a mod. A load is the reads that start when the configs register, or a
     * {@link #reload(String, Collection)}. The future completes on the server thread when every read of the load has
     * finished. Before the configs register, it completes with the first load. It never completes for a mod without
     * configs.
     *
     * @param mod the mod ID
     * @return a future of {@code true} if every read of the load was successful, or of {@code false} if a read threw
     *     or a file failed to read (see {@link Config#readFailures()})
     */
    public static CompletableFuture<Boolean> loaded(String mod) {
        return AtlantisConfig.of(mod).loads.current();
    }

    /**
     * Checks if the configs of a mod are loading. While they load, data can be missing for a moment, for example
     * during a reload of data whose instances are read again.
     *
     * @param mod the mod ID
     * @return {@code true} before the first load of the configs of the mod starts, and while a load is in progress
     */
    public static boolean isLoading(String mod) {
        return AtlantisConfig.of(mod).loads.isLoading();
    }

    /**
     * Reads configs of a mod again from storage, as one load. Unsaved changes in memory can be lost. It does not write
     * the configs after the read.
     *
     * @param mod the mod ID
     * @param classes the configuration classes to read. If empty, reads every config of the mod, except player data
     *     that is not force loaded, and first reads the lang file of the mod with {@link LangRegistry#reload(String)}.
     *     The result of the lang file read does not change the future.
     * @return a future that completes on the server thread after the reads, as {@link #loaded(String)} does
     */
    public static CompletableFuture<Boolean> reload(String mod, Collection<? extends Class<? extends Configuration>> classes) {
        var instance = AtlantisConfig.of(mod);
        var selected = new ArrayList<Config<?>>();
        if (classes.isEmpty()) {
            LangRegistry.reload(mod);
            for (var config : instance.configs.values()) {
                if (!config.isPlayerData() || config.shouldForceLoad()) {
                    selected.add(config);
                }
            }
        } else {
            for (var clazz : classes) {
                var config = instance.configs.get(clazz.getCanonicalName());
                if (config == null) {
                    AtlantisLogger.warn("Did not reload {}, because it is not a registered config of {}", clazz.getName(), mod);
                    continue;
                }

                selected.add(config);
            }
        }

        selected.sort(Comparator.comparingInt(config -> config.order().ordinal()));
        var reads = new ArrayList<CompletableFuture<?>>();
        for (var config : selected) {
            reads.add(config.read(true));
        }

        return instance.loads.begin(reads, () -> selected.stream().noneMatch(Config::hasReadFailures));
    }

    /**
     * Gets the files of all configs of a mod that failed to read in the last full read of their config.
     *
     * @param mod the mod ID
     * @return the path of each file relative to the config directory of the mod, mapped to the error message
     * @see Config#readFailures()
     */
    public static Map<String, String> readFailures(String mod) {
        var failures = new TreeMap<String, String>();
        for (var config : AtlantisConfig.of(mod).configs.values()) {
            failures.putAll(config.readFailures());
        }
        return failures;
    }

    /**
     * Makes a tracker of loads in which no load has started, as a mod has before its configs register.
     *
     * @return the tracker, which completes each load on the server thread
     */
    static ConfigLoads newLoads() {
        return new ConfigLoads(AtlantisConfig::onServerThread);
    }

    /**
     * Runs the task on the server thread. Runs it at once if there is no server, if this is the server thread, or if
     * the server refuses the task.
     *
     * @param task the task to run
     */
    private static void onServerThread(Runnable task) {
        var server = Mods.modLoader().server();
        if (server == null) {
            task.run();
            return;
        }

        try {
            server.execute(task);
        } catch (RejectedExecutionException e) {
            task.run();
        }
    }

    /**
     * Gets the instance of the mod, and creates it if it does not exist.
     *
     * @param mod the mod ID
     * @return the instance of the mod
     */
    static AtlantisConfig of(String mod) {
        return AtlantisConfig.INSTANCES.computeIfAbsent(mod, key -> AtlantisConfig.preRegistration0(mod));
    }

    /**
     * @return the instances of all mods
     */
    public static Collection<AtlantisConfig> allInstances() {
        return AtlantisConfig.INSTANCES.values();
    }

    /**
     * Gets the config directory of the mod, and creates it if it is not known yet.
     *
     * @param mod the mod ID
     * @return the config directory of the mod
     */
    public static File dirOf(String mod) {
        var instance = AtlantisConfig.of(mod);
        if (instance.dir == null) {
            instance.dir = AtlantisConfig.resolveDir(mod);
        }
        return instance.dir;
    }
    
    /**
     * Creates a {@link Config} for the configuration class and adds it to the mod. Fires
     * {@link UEvent#REGISTER_CONFIG}, whose listeners can change the path. If the class was registered before, for
     * example before a reload, the new config replaces the old one, and the old storage releases its resources
     * unless the new config uses it too. Logs an error if the config fails to initialize.
     *
     * @param mod the mod ID
     * @param path the path of the file or directory, relative to the config directory of the mod
     * @param clazz the configuration class
     * @param instance the default configuration instance
     * @param storage the storage that reads and writes the configuration
     * @param forceLoad reads player data from storage when the configs of the mod load
     * @param lang maps the fields of the configuration to messages
     * @param aon writes the files in the AON format instead of JSON
     * @param order the load order relative to the other configs of the mod
     * @param <T> the configuration type
     */
    @SuppressWarnings("unchecked")
    @ApiStatus.Internal
    static <T extends Configuration> void register(
            String mod,
            String path,
            Class<? extends Configuration> clazz,
            Configuration instance,
            Storage storage,
            boolean forceLoad,
            boolean lang,
            boolean aon,
            LoadOrder order
    ) {
        try {
            var config = AtlantisConfig.of(mod);
            var specific = new Config<>(config, mod, clazz.getCanonicalName(), config.gson(), (T) instance, (Class<T>) clazz, storage, forceLoad, lang, aon, order);
            var event = Mods.modLoader().event(UEvent.REGISTER_CONFIG).emit(new ConfigEventPayload.Register(specific, path));
            specific.init(event.path());
            var previous = config.configs.put(clazz.getCanonicalName(), specific);
            AtlantisConfig.CLASS_TO_MOD.put(clazz, mod);

            if (previous != null) {
                AtlantisConfig.PLAYER_CONFIGS.remove(previous);

                if (previous.storage() != specific.storage()) {
                    previous.destruct();
                }
            }

            if (specific.isPlayerData()) {
                AtlantisConfig.PLAYER_CONFIGS.add((Config<? extends PlayerData>) specific);
            }
        } catch (Exception e) {
            AtlantisLogger.error("Failed to instantiate new {}:{} instance: {}", mod, clazz.getSimpleName(), e.getMessage());
        }
    }

    /**
     * Gets the configuration. If the mod is not ready, reads it from storage with
     * {@link #getDuringRegistration(String, Class)}.
     *
     * @param mod the mod ID
     * @param clazz the configuration class
     * @param <T> the configuration type
     * @return the configuration
     */
    @ApiStatus.Internal
    static <T extends Configuration> T get(String mod, Class<? extends T> clazz) {
        var instance = AtlantisConfig.of(mod);
        if (!instance.ready.get()) {
            return AtlantisConfig.getDuringRegistration(mod, clazz);
        }

        var config = instance.<T>config(clazz.getCanonicalName());
        return config.get();
    }

    /**
     * Gets the configuration if the mod is ready.
     *
     * @param mod the mod ID
     * @param clazz the configuration class
     * @param orElse the value to return if the mod is not ready, the class is not registered for the mod, or the
     *     configuration is {@code null}
     * @param <T> the configuration type
     * @return the configuration, or {@code orElse}
     */
    @SuppressWarnings("unchecked")
    @ApiStatus.Internal
    static <T extends Configuration> T getOrElse(String mod, Class<? extends T> clazz, T orElse) {
        var instance = AtlantisConfig.of(mod);
        if (instance == null || !instance.ready.get()) {
            return orElse;
        }

        var config = (Config<T>) instance.configs.get(clazz.getCanonicalName());
        var result = config == null ? null : config.get();
        return result == null ? orElse : result;
    }

    /**
     * @param mod the mod ID
     * @param clazz the data class
     * @param <T> the data type
     * @return a copy of all instances in memory
     */
    @ApiStatus.Internal
    static <T extends Configuration> Collection<T> getAll(String mod, Class<? extends T> clazz) {
        return AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName()).all();
    }

    /**
     * Runs the task now if the configs of the mod are ready. If not, the task runs when they are ready.
     *
     * @param mod the mod ID
     * @param task the task to run
     */
    @ApiStatus.Internal
    static void enqueue(final String mod, final Runnable task) {
        AtlantisConfig.of(mod).enqueue(task);
    }

    /**
     * Runs the task with {@link Config#runTask(Consumer)}.
     *
     * @param mod the mod ID
     * @param clazz the configuration class
     * @param task receives a copy of all instances
     * @param <T> the configuration type
     */
    @ApiStatus.Internal
    static <T extends Configuration> void enqueue(String mod, Class<? extends T> clazz, Consumer<Collection<T>> task) {
        AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName()).runTask(task);
    }

    /**
     * Puts the instance in memory with {@link Config#put(Configuration)}.
     *
     * @param mod the mod ID
     * @param clazz the data class
     * @param instance the instance to put
     * @param <T> the data type
     */
    @ApiStatus.Internal
    static <T extends Configuration> void put(String mod, Class<? extends T> clazz, T instance) {
        AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName()).put(instance);
    }

    /**
     * Formats a message of an i18n config.
     *
     * @param mod the mod ID
     * @param clazz the i18n class
     * @param key the Java field name in the i18n class
     * @param values the value of each placeholder, such as {@code %player%}
     * @param <T> the i18n type
     * @return the formatted message, or empty text if the config is not an i18n config
     */
    @ApiStatus.Internal
    static <T extends Configuration> Text format(String mod, Class<T> clazz, String key, Placeholder.Value... values) {
        var config = AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName());
        if (config.isLang()) {
            return config.format(key, values);
        }
        return Text.empty();
    }

    /**
     * Loads the player data from storage if it is not in memory.
     *
     * @param mod the mod ID
     * @param clazz the player data class
     * @param uuid the UUID of the player
     * @param <T> the player data type
     * @return a future of the instance, or of {@code null} if there is none
     */
    @ApiStatus.Internal
    static <T extends Configuration> CompletableFuture<T> getFor(String mod, Class<? extends T> clazz, UUID uuid) {
        return AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName()).get(AtlantisConfig.copyUUID(uuid));
    }

    /**
     * Loads the player data from storage if it is not in memory. If there is none, puts and saves the instance from
     * {@code orElse}. If another instance was put in the meantime, it gives that instance instead.
     *
     * @param mod the mod ID
     * @param clazz the player data class
     * @param uuid the UUID of the player
     * @param orElse supplies a new instance
     * @param <T> the player data type
     * @return a future of the existing or the new instance
     */
    @ApiStatus.Internal
    static <T extends Configuration> CompletableFuture<T> getForOrPut(String mod, Class<? extends T> clazz, UUID uuid, Supplier<T> orElse) {
        var config = AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName());
        return config.get(AtlantisConfig.copyUUID(uuid)).thenApply((instance) -> {
            if (instance == null) {
                var created = orElse.get();
                instance = config.putIfAbsent(created);
                if (instance == created) {
                    instance.save();
                }
            }
            return instance;
        });
    }

    /**
     * Removes the player data with {@link Config#remove(UUID)}.
     *
     * @param mod the mod ID
     * @param clazz the player data class
     * @param uuid the UUID of the player
     * @param <T> the player data type
     * @return the future that {@link Config#remove(UUID)} returns
     */
    @ApiStatus.Internal
    static <T extends Configuration> CompletableFuture<T> remove(String mod, Class<? extends T> clazz, UUID uuid) {
        return AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName()).remove(AtlantisConfig.copyUUID(uuid));
    }

    /**
     * Removes the named data with {@link Config#remove(String)}.
     *
     * @param mod the mod ID
     * @param clazz the named data class
     * @param name the name of the instance
     * @param <T> the named data type
     * @return the future that {@link Config#remove(String)} returns
     */
    @ApiStatus.Internal
    static <T extends Configuration> CompletableFuture<T> remove(String mod, Class<? extends T> clazz, String name) {
        return AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName()).remove(name);
    }

    /**
     * Gets the named data from memory.
     *
     * @param mod the mod ID
     * @param clazz the named data class
     * @param name the name of the instance
     * @param <T> the named data type
     * @return the instance, or {@code null} if it is not in memory
     */
    @ApiStatus.Internal
    static <T extends Configuration> T getFor(String mod, Class<? extends T> clazz, String name) {
        return AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName()).get(name);
    }

    /**
     * Gets the player data from memory.
     *
     * @param mod the mod ID
     * @param clazz the player data class
     * @param player the player
     * @param <T> the player data type
     * @return the instance, or {@code null} if it is not in memory
     */
    @ApiStatus.Internal
    static <T extends Configuration> T getFor(String mod, Class<? extends T> clazz, Player player) {
        return AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName()).get(player);
    }

    /**
     * Starts to read the config from storage.
     *
     * @param mod the mod ID
     * @param clazz the configuration class
     * @param <T> the configuration type
     */
    @ApiStatus.Internal
    static <T extends Configuration> void load(String mod, Class<? extends T> clazz) {
        AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName()).read();
    }

    /**
     * Writes the whole config. The data is serialized on the calling thread, and the storage writes it on
     * {@link Atlantis#THREAD_POOL}.
     *
     * @param mod the mod ID
     * @param clazz the configuration class
     * @param <T> the configuration type
     */
    @ApiStatus.Internal
    static <T extends Configuration> void save(final String mod, final Class<? extends T> clazz) {
        AtlantisConfig.of(mod).<T>config(clazz.getCanonicalName()).write();
    }

    /**
     * Writes the instance without {@code immediate}. Player data waits for the next async save.
     *
     * @param mod the mod ID
     * @param data the instance to write
     * @param <T> the configuration type
     */
    @ApiStatus.Internal
    static <T extends Configuration> void save(final String mod, final T data) {
        AtlantisConfig.save(mod, data, false);
    }

    /**
     * Writes the instance with {@link Config#write(Configuration, boolean)}. It is serialized on the calling thread,
     * and the storage writes it on {@link Atlantis#THREAD_POOL}.
     *
     * @param mod the mod ID
     * @param data the instance to write
     * @param immediate writes player data now. If not set, player data waits for the next async save.
     * @param <T> the configuration type
     */
    @ApiStatus.Internal
    static <T extends Configuration> void save(final String mod, final T data, final boolean immediate) {
        AtlantisConfig.of(mod).<T>config(data.getClass().getName()).write(data, immediate);
    }

    /**
     * Starts to read each config of the mod that matches the type.
     *
     * @param mod the mod ID
     * @param type selects the configs to read
     */
    @ApiStatus.Internal
    static void loadAll(String mod, DataType type) {
        for (var config : AtlantisConfig.of(mod).configs.values()) {
            if (type.isValid(config)) {
                config.read();
            }
        }
    }

    /**
     * Writes each config of the mod that matches the type. The data is serialized on the calling thread, and the
     * storages write it on {@link Atlantis#THREAD_POOL}.
     *
     * @param mod the mod ID
     * @param type selects the configs to write
     */
    @ApiStatus.Internal
    static void saveAll(final String mod, final DataType type) {
        for (var config : AtlantisConfig.of(mod).configs.values()) {
            if (type.isValid(config)) {
                config.write();
            }
        }
    }

    /**
     * @param key the canonical name of the configuration class
     * @return the config. Throws {@link NullPointerException} if no config has this key.
     */
    @SuppressWarnings("unchecked")
    public <T extends Configuration> Config<T> config(String key) {
        return Objects.requireNonNull((Config<T>) this.configs.get(key), "Invalid configuration type " + key);
    }

    /**
     * Lets the storage of each config of the mod release its resources.
     */
    public void destruct() {
        for (var config : this.configs.values()) {
            config.destruct();
        }
    }

    /**
     * Lets the storage of every config of every mod release its resources, such as connection pools. A storage that
     * several configs share is destructed once. This runs only once, when the game ends, because the configs and
     * their storages stay registered for every server that starts in the same game.
     */
    @ApiStatus.Internal
    public static void destructAll() {
        if (!STORAGES_DESTRUCTED.compareAndSet(false, true)) {
            return;
        }

        var destructed = Collections.newSetFromMap(new IdentityHashMap<Storage, Boolean>());
        for (var instance : INSTANCES.values()) {
            for (var config : instance.configs.values()) {
                if (destructed.add(config.storage())) {
                    try {
                        config.destruct();
                    } catch (Exception e) {
                        AtlantisLogger.error("Failed to release the storage of {}: {}", config.name(), e.getMessage());
                    }
                }
            }
        }
    }

    /**
     * @param uuid the UUID to copy
     * @return a new UUID with the same value
     */
    static UUID copyUUID(UUID uuid) {
        return new UUID(uuid.getMostSignificantBits(), uuid.getLeastSignificantBits());
    }

    /**
     * @return the mod ID, or {@code null} if the class is not registered
     */
    public static String findOwnerMod(Class<? extends Configuration> clazz) {
        return AtlantisConfig.CLASS_TO_MOD.get(clazz);
    }

    /**
     * @return a read-only view of the player data configs that receive logins and logouts
     */
    @VisibleForTesting
    static List<Config<? extends PlayerData>> playerConfigs() {
        return Collections.unmodifiableList(PLAYER_CONFIGS);
    }

    /**
     * Tells the storage of each player data config that the player joined.
     *
     * @param player the player that joined
     */
    public static void onPlayerJoin(ServerPlayer player) {
        for (var config : AtlantisConfig.PLAYER_CONFIGS) {
            config.storage().onPlayerJoin(config, player);
        }
    }

    /**
     * Tells the storage of each player data config that the player left.
     *
     * @param player the player that left
     */
    public static void onPlayerLeave(ServerPlayer player) {
        for (var config : AtlantisConfig.PLAYER_CONFIGS) {
            config.storage().onPlayerLeave(config, player);
        }
    }

    /**
     * Writes the queued player data of every config of every mod now with {@link Config#flushNow()}, then waits for
     * the writes of player data that already run, such as the writes at logout.
     *
     * @return a future that completes after every write ends, with {@code true} if every write was successful
     */
    public static CompletableFuture<Boolean> flushAll() {
        var configs = new ArrayList<Config<?>>();
        for (var instance : AtlantisConfig.INSTANCES.values()) {
            configs.addAll(instance.configs.values());
        }

        var saves = new ArrayList<CompletableFuture<Boolean>>();
        for (var config : configs) {
            saves.add(config.flushNow());
        }

        for (var config : configs) {
            saves.add(config.awaitWrites());
        }

        return CompletableFuture.allOf(saves.toArray(CompletableFuture[]::new))
                .thenApply(done -> saves.stream().allMatch(CompletableFuture::join));
    }

    /**
     * Writes the queued player data of all mods with {@link #asyncSaveInner()}.
     */
    static void asyncSave() {
        for (var instance : AtlantisConfig.INSTANCES.values()) {
            instance.asyncSaveInner();
        }
    }

    /**
     * Writes the queued player data of each config of the mod with {@link Config#asyncSave()}.
     *
     * @return a future that completes after every write ends, with {@code true} if every write was successful
     */
    public CompletableFuture<Boolean> asyncSaveInner() {
        var saves = this.configs.values().stream().map(Config::asyncSave).toList();
        return CompletableFuture.allOf(saves.toArray(CompletableFuture[]::new))
                .thenApply(done -> saves.stream().allMatch(CompletableFuture::join));
    }

    /**
     * Runs the task now if the configs of the mod are ready. If not, schedules it. The scheduled tasks run on
     * {@link Atlantis#THREAD_POOL} when the configs are ready, in the order that they were added. A scheduled task
     * that throws is logged and does not stop the others.
     *
     * @param task the task to run
     */
    void enqueue(final Runnable task) {
        this.scheduledTasks.submit(this.ready::get, () -> null, unused -> task.run(), "a mod");
    }

    /**
     * Holds a change to the {@link GsonBuilder} of an instance, so that it can be applied again to a new builder.
     *
     * @param owner the ID of the Tine that made the change, or {@code null} if no Tine made it
     * @param consumer the change
     */
    private record Customizer(@Nullable String owner, Consumer<GsonBuilder> consumer) {}
}
