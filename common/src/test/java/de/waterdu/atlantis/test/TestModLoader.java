package de.waterdu.atlantis.test;

import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEventBus;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.TridentHost;
import de.waterdu.atlantis.trident.addon.AddonContainer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ForcedChunksSavedData;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * A {@link ModLoaderDelegate} for JUnit tests. It has no server unless a test provides one. Tests control the loaded
 * mods and the classes that the annotation scan reports. Block hooks allow everything.
 */
public final class TestModLoader implements ModLoaderDelegate {

    private final Path configDir;
    private @Nullable MinecraftServer server;
    private final Set<String> loadedMods = new HashSet<>(Set.of("atlantis"));
    private final Map<Class<? extends Annotation>, List<String>> annotatedClasses = new HashMap<>();
    private boolean dedicatedServer = true;
    private Consumer<Path> prepareListener = jar -> {};
    private final List<Path> classPath = new ArrayList<>();
    private final Map<String, List<Path>> classSources = new LinkedHashMap<>();
    private final List<AddonContainer> classSourceUpdates = new ArrayList<>();
    private Consumer<AddonContainer> classSourceListener = container -> {};
    private @Nullable AddonClassLoader classLoader;

    /**
     * Creates a test loader. Only {@code atlantis} is loaded at first.
     *
     * @param configDir the directory that {@link #configDir()} reports
     */
    TestModLoader(Path configDir) {
        this.configDir = configDir;
    }

    /**
     * Marks a mod as loaded, so that {@link #isModLoaded(String)} reports it.
     *
     * @param modId the ID of the mod to load
     * @return this loader
     */
    public TestModLoader loadMod(String modId) {
        this.loadedMods.add(modId);
        return this;
    }

    /**
     * Reports the names of the given classes from the annotation scan for the annotation.
     *
     * @param annotation the annotation that the scan looks for
     * @param classes the classes to report
     * @return this loader
     */
    public TestModLoader annotated(Class<? extends Annotation> annotation, Class<?>... classes) {
        var names = this.annotatedClasses.computeIfAbsent(annotation, __ -> new ArrayList<>());
        for (var clazz : classes) {
            names.add(clazz.getName());
        }
        return this;
    }

    /**
     * Reports a class name from the annotation scan without loading it, for example one that does not exist.
     */
    public TestModLoader annotatedName(Class<? extends Annotation> annotation, String className) {
        this.annotatedClasses.computeIfAbsent(annotation, __ -> new ArrayList<>()).add(className);
        return this;
    }

    /**
     * Gets the mod event bus, which is a no-op sink.
     *
     * @return {@link UEventBus.SinkEventBus#INSTANCE}
     */
    @Override
    public UEventBus<?, ?> modEventBus() {
        return UEventBus.SinkEventBus.INSTANCE;
    }

    /**
     * Gets the game event bus, which is a no-op sink.
     *
     * @return {@link UEventBus.SinkEventBus#INSTANCE}
     */
    @Override
    public UEventBus<?, ?> eventBus() {
        return UEventBus.SinkEventBus.INSTANCE;
    }

    /**
     * Reports the given server, usually a mock, from {@link #server()}.
     */
    public TestModLoader server(@Nullable MinecraftServer server) {
        this.server = server;
        return this;
    }

    /**
     * Gets the server that a test set with {@link #server(MinecraftServer)}.
     *
     * @return the server, or {@code null} if no test set one
     */
    @Override
    public @Nullable MinecraftServer server() {
        return this.server;
    }

    /**
     * @return the config directory given to the constructor
     */
    @Override
    public Path configDir() {
        return this.configDir;
    }

    /**
     * @return the folder {@code mods} in the config directory, so that each test has its own
     */
    @Override
    public Path modsDirectory() {
        return this.configDir.resolve("mods");
    }

    /**
     * Sets the side that {@link #isDedicatedServer()} reports.
     *
     * @param dedicatedServer {@code true} for a dedicated server, {@code false} for a client
     * @return this loader
     */
    public TestModLoader dedicatedServer(boolean dedicatedServer) {
        this.dedicatedServer = dedicatedServer;
        return this;
    }

    /**
     * Sets the action that {@link #prepare(Path)} runs with each jar that Trident prepares.
     *
     * @param listener the action, which gets the staged jar
     * @return this loader
     */
    public TestModLoader onPrepare(Consumer<Path> listener) {
        this.prepareListener = listener;
        return this;
    }

    /**
     * Runs the action of {@link #onPrepare(Consumer)} with the jar, and returns the jar unchanged.
     *
     * @param jar the staged jar of the addon
     * @return the jar
     */
    @Override
    public Path prepare(Path jar) {
        this.prepareListener.accept(jar);
        return jar;
    }

    /**
     * Sets the action that {@link #updateClassSource(AddonContainer)} runs after it recorded the addon. An action that
     * throws makes the update fail.
     *
     * @param listener the action, which gets the addon
     * @return this loader
     */
    public TestModLoader onUpdateClassSource(Consumer<AddonContainer> listener) {
        this.classSourceListener = listener;
        return this;
    }

    /**
     * Creates a new class loader for the jars and for every class source that the loader has, and records the jars.
     *
     * @param jars the jars that Trident adds to the class path
     * @return the new class loader, whose parent is the class loader of Atlantis
     */
    @Override
    public ClassLoader addToClassPath(List<Path> jars) {
        this.classPath.addAll(jars);
        jars.forEach(jar -> this.classSources.put(jar.toString(), List.of(jar)));
        var paths = this.classSources.values().stream().flatMap(List::stream).toList();
        var loader = new AddonClassLoader(Trident.jarsToURLs(paths), TridentHost.class.getClassLoader());
        this.classLoader = loader;
        return loader;
    }

    /**
     * Records the addon, and adds the paths of a dev addon, which Trident does not give to
     * {@link #addToClassPath(List)}, to the class loader that the last call of {@link #addToClassPath(List)} made. The
     * paths are read as they are, without the exclusions of the source. A path that the loader has already is not added
     * again. The shadow jar of an addon jar is in the class loader already.
     *
     * @param container the addon with its new generation
     */
    @Override
    public void updateClassSource(AddonContainer container) {
        this.classSourceUpdates.add(container);
        var paths = container.source().paths();
        paths.forEach(path -> this.classSources.remove(path.toString()));
        this.classSources.put(container.id(), paths);
        this.classSourceListener.accept(container);

        var loader = this.classLoader;
        if (loader == null || (paths.size() == 1 && Files.isRegularFile(paths.getFirst()))) {
            return;
        }

        for (var url : Trident.jarsToURLs(paths)) {
            loader.add(url);
        }
    }

    /**
     * Forgets the class source of the addon, so that the next class loader does not have it.
     *
     * @param addonId the ID of the addon
     */
    @Override
    public void removeClassSource(String addonId) {
        this.classSources.remove(addonId);
    }

    /**
     * @return the IDs of the addons that have a class source
     */
    public Set<String> classSources() {
        return Set.copyOf(this.classSources.keySet());
    }

    /**
     * @return each generation that Trident gave to {@link #updateClassSource(AddonContainer)}, in order
     */
    public List<AddonContainer> classSourceUpdates() {
        return List.copyOf(this.classSourceUpdates);
    }

    /**
     * @return the jars that Trident gave to {@link #addToClassPath(List)}, in order
     */
    public List<Path> classPath() {
        return List.copyOf(this.classPath);
    }

    /**
     * Checks if this is a dedicated server. The test loader reports a dedicated server unless a test called
     * {@link #dedicatedServer(boolean)} with {@code false}.
     *
     * @return {@code true} on a dedicated server
     */
    @Override
    public boolean isDedicatedServer() {
        return this.dedicatedServer;
    }

    /**
     * Checks if a mod is loaded. Only {@code atlantis} and the mods given to {@link #loadMod(String)} are loaded.
     *
     * @param modId the ID of the mod
     * @return {@code true} if the mod is loaded
     */
    @Override
    public boolean isModLoaded(String modId) {
        return this.loadedMods.contains(modId);
    }

    /**
     * Gets the loaded mods. The test loader reports none.
     *
     * @return an empty list
     */
    @Override
    public List<ModInfo> mods() {
        return List.of();
    }

    /**
     * Checks if a player is a fake player. The test loader reports no fake players.
     *
     * @param player the player to check
     * @return {@code false}
     */
    @Override
    public boolean isFakePlayer(ServerPlayer player) {
        return false;
    }

    /**
     * Gets the class names that tests registered with {@link #annotated} and {@link #annotatedName} for each
     * annotation.
     *
     * @param annotations the annotations to scan for
     * @return a map from each annotation to a copy of its class names, empty if none were registered
     */
    @Override
    public Map<Class<? extends Annotation>, List<String>> scanAnnotatedClasses(Collection<Class<? extends Annotation>> annotations) {
        var result = new HashMap<Class<? extends Annotation>, List<String>>();
        for (var annotation : annotations) {
            result.put(annotation, List.copyOf(this.annotatedClasses.getOrDefault(annotation, List.of())));
        }
        return result;
    }

    /**
     * Checks if a player can place a block. The test loader refuses every placement.
     *
     * @param player the player who places the block
     * @param pos the position of the block
     * @return {@code false}
     */
    @Override
    public boolean canPlaceBlock(ServerPlayer player, BlockPos pos) {
        return false;
    }

    /**
     * Checks if a player can break a block. The test loader allows every break.
     *
     * @param player the player who breaks the block
     * @param pos the position of the block
     * @param state the state of the block
     * @return {@code true}
     */
    @Override
    public boolean onBlockBreak(ServerPlayer player, BlockPos pos, BlockState state) {
        return true;
    }

    /**
     * Does nothing after a player breaks a block.
     *
     * @param player the player who broke the block
     * @param pos the position of the block
     * @param state the state of the block
     * @param blockEntity the block entity of the block, or {@code null} if it had none
     */
    @Override
    public void afterBlockBreak(ServerPlayer player, BlockPos pos, BlockState state, @Nullable BlockEntity blockEntity) {}

    /**
     * Checks if a player can harvest a block. The test loader allows every harvest.
     *
     * @param player the player who harvests the block
     * @param pos the position of the block
     * @param state the state of the block
     * @return {@code true}
     */
    @Override
    public boolean canHarvest(ServerPlayer player, BlockPos pos, BlockState state) {
        return true;
    }

    /**
     * Checks if an entity can destroy a block. The test loader allows every destruction.
     *
     * @param player the player who destroys the block
     * @param pos the position of the block
     * @param state the state of the block
     * @return {@code true}
     */
    @Override
    public boolean onEntityDestroyBlock(ServerPlayer player, BlockPos pos, BlockState state) {
        return true;
    }

    /**
     * Does nothing when a player destroys an item.
     *
     * @param player the player who destroyed the item
     * @param stack the destroyed item stack
     * @param hand the hand that held the item
     */
    @Override
    public void onPlayerDestroyItem(ServerPlayer player, ItemStack stack, InteractionHand hand) {}

    /**
     * Checks the default of the node, because the test loader has no permission system.
     *
     * @param player the player to check
     * @param node the permission node
     * @param fallback the value of the node
     * @return the value of the default for the player
     */
    @Override
    public boolean checkPermission(ServerPlayer player, String node, PermissionDefault fallback) {
        return fallback.test(player);
    }

    /**
     * Checks the default of the node for a player without operator level.
     *
     * @param server the running server
     * @param uuid the UUID of the player
     * @param node the permission node
     * @param fallback the value of the node
     * @return a completed future with {@code true} only for {@link PermissionDefault#ALL}
     */
    @Override
    public CompletableFuture<Boolean> checkOfflinePermission(MinecraftServer server, UUID uuid, String node, PermissionDefault fallback) {
        return CompletableFuture.completedFuture(fallback == PermissionDefault.ALL);
    }

    /**
     * Finds no resources, because the test loader has no mods.
     *
     * @param path the path of the resource
     * @return an empty map
     */
    @Override
    public Map<String, byte[]> readModResources(String path) {
        return Map.of();
    }

    /**
     * Does nothing.
     *
     * @param level the level that was added
     */
    @Override
    public void fireLevelLoad(ServerLevel level) {
        // noop
    }

    /**
     * Does nothing.
     *
     * @param level the level that is removed
     */
    @Override
    public void fireLevelUnload(ServerLevel level) {
        // noop
    }

    /**
     * Does nothing.
     *
     * @param server the server whose level map changed
     */
    @Override
    public void onLevelsChanged(MinecraftServer server) {
        // noop
    }

    /**
     * Does nothing.
     *
     * @param level the level that was added
     * @param data the forced chunk data of the level
     */
    @Override
    public void reinstateLoaderForcedChunks(ServerLevel level, ForcedChunksSavedData data) {
        // noop
    }

    /**
     * The class loader of the addons of a test. It can add paths after its creation.
     */
    private static final class AddonClassLoader extends URLClassLoader {

        /**
         * Creates the class loader.
         *
         * @param urls the URLs of the jars
         * @param parent the parent class loader
         */
        private AddonClassLoader(URL[] urls, ClassLoader parent) {
            super("trident", urls, parent);
        }

        /**
         * Adds a jar or directory. A URL that the loader has already is ignored.
         *
         * @param url the URL of the jar or directory
         */
        private void add(URL url) {
            this.addURL(url);
        }
    }
}
