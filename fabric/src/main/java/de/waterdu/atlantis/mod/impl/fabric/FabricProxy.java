package de.waterdu.atlantis.mod.impl.fabric;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEventBus;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.handshake.HelloTask;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.util.bootstrap.AnnotationScanner;
import de.waterdu.atlantis.util.server.CommandRegistry;
import io.github.classgraph.ClassGraph;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ForcedChunksSavedData;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Implements {@link ModLoaderDelegate} on Fabric. It connects the Fabric API events to the hooks of the delegate.
 */
public class FabricProxy extends FabricTridentHost implements ModLoaderDelegate {

    private static final String LOOM_GENERATED = "fabric-loom:generated";

    private volatile @Nullable MinecraftServer server;

    /**
     * Registers the {@code atlantis:main} channel and the command, server lifecycle, tick and player listeners, runs
     * the default setup, then runs {@code init} directly. The login and logout hooks run from
     * {@code MixinFabricPlayerList}.
     */
    @Override
    public void setup() {
        FabricProxy.registerChannel();

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> CommandRegistry.registerAll(dispatcher));

        ServerLifecycleEvents.SERVER_STARTING.register(it -> {
            this.server = it;
            this.onServerStarting();
        });

        ServerLifecycleEvents.SERVER_STARTED.register(__ -> {
            this.onServerStarted();
            ArclightForwarding.warnAboutPermissionMods();
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(__ -> this.onServerStopping());
        ServerLifecycleEvents.SERVER_STOPPED.register(__ -> {
            this.onServerStopped();
            this.server = null;
        });

        ServerTickEvents.START_SERVER_TICK.register(this::onServerTickPre);
        ServerTickEvents.END_SERVER_TICK.register(this::onServerTickPost);

        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> this.onPlayerRespawn(newPlayer));
        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register((player, origin, destination) -> this.onPlayerChangeDimension(player));

        ModLoaderDelegate.super.setup();

        this.init(null, Runnable::run);
    }

    /**
     * Registers the payload type of the {@code atlantis:main} channel in the four payload type registries, because both
     * sides encode and decode it in both directions, the {@link HelloTask} of each configuration, and the server
     * receivers for the configuration phase and the game. The task is added at
     * {@code ServerConfigurationConnectionEvents.CONFIGURE} as a normal task, after the register of a Fabric client
     * or the pong of a client without one, so it runs before the registry sync of vanilla. The receivers are what the
     * server tells a client that it can get. The configuration receiver runs on the network thread and the game
     * receiver on the server thread; {@link Frames} runs the handlers on the server thread. The client receivers are
     * registered by {@code AtlantisFabricClient}.
     */
    private static void registerChannel() {
        PayloadTypeRegistry.configurationC2S().register(AtlantisFrame.TYPE, AtlantisFrame.STREAM_CODEC);
        PayloadTypeRegistry.configurationS2C().register(AtlantisFrame.TYPE, AtlantisFrame.STREAM_CODEC);
        PayloadTypeRegistry.playC2S().register(AtlantisFrame.TYPE, AtlantisFrame.STREAM_CODEC);
        PayloadTypeRegistry.playS2C().register(AtlantisFrame.TYPE, AtlantisFrame.STREAM_CODEC);
        ServerConfigurationConnectionEvents.CONFIGURE.register((handler, server) -> handler.addTask(new HelloTask(handler)));
        ServerConfigurationNetworking.registerGlobalReceiver(AtlantisFrame.TYPE, (payload, context) -> Frames.receiveOnServer(context.networkHandler(), payload));
        ServerPlayNetworking.registerGlobalReceiver(AtlantisFrame.TYPE, (payload, context) -> Frames.receiveOnServer(context.player().connection, payload));
    }

    /**
     * Checks if the client of a connection said that it can get the {@code atlantis:main} channel in the phase of the
     * listener, with {@code canSend}.
     *
     * @param listener the server listener of the connection
     * @return {@code true} if the client can get the channel
     */
    @Override
    public boolean canReceiveFrames(ServerCommonPacketListenerImpl listener) {
        if (listener instanceof ServerConfigurationPacketListenerImpl configuration) {
            return ServerConfigurationNetworking.canSend(configuration, AtlantisFrame.TYPE);
        }
        return listener instanceof ServerGamePacketListenerImpl game && ServerPlayNetworking.canSend(game, AtlantisFrame.TYPE);
    }

    /**
     * @return {@link UEventBus.SinkEventBus#INSTANCE}, because Fabric has no mod event bus
     */
    @Override
    public UEventBus<?, ?> modEventBus() {
        return UEventBus.SinkEventBus.INSTANCE;
    }

    /**
     * @return {@link UEventBus.SinkEventBus#INSTANCE}, because Fabric has no event bus
     */
    @Override
    public UEventBus<?, ?> eventBus() {
        return UEventBus.SinkEventBus.INSTANCE;
    }

    /**
     * @return the server that is set when it starts, or {@code null} before it starts and after it stops
     */
    @Override
    public @Nullable MinecraftServer server() {
        return this.server;
    }

    /**
     * Checks if the player is a Fabric API {@link FakePlayer}.
     *
     * @param player the player to check
     * @return {@code true} if the player is a fake player
     */
    @Override
    public boolean isFakePlayer(ServerPlayer player) {
        return player instanceof FakePlayer;
    }

    /**
     * Scans the paths of each mod that is not built in, because a plain classpath scan does not see mods that Knot
     * loads. Mods on the default file system are scanned with ClassGraph. Mods nested in another jar have roots in a
     * zip file system, which ClassGraph cannot read, so {@link AnnotationScanner} reads them. Libraries that Loom
     * wraps as nested mods are skipped, except the nested jar that holds the classes of Atlantis in the universal jar.
     * The root of the universal jar holds no classes and is skipped. Minecraft, Mojang and Fabric packages are not
     * scanned.
     *
     * @param annotations the annotations to find
     * @return the binary names of the annotated classes, keyed by annotation. Each annotation has an entry, which can
     *     be empty.
     */
    @Override
    public Map<Class<? extends Annotation>, List<String>> scanAnnotatedClasses(Collection<Class<? extends Annotation>> annotations) {
        var paths = new LinkedHashSet<Path>();
        var nestedRoots = new LinkedHashSet<Path>();
        for (var mod : FabricLoader.getInstance().getAllMods()) {
            var library = mod.getMetadata().containsCustomValue(LOOM_GENERATED) && !FabricTridentHost.isInUniversalJar(mod);
            if (FabricTridentHost.isBuiltin(mod) || FabricTridentHost.isUniversalJar(mod) || library) {
                continue;
            }

            for (var root : mod.getRootPaths()) {
                if (root.getFileSystem() == FileSystems.getDefault()) {
                    paths.add(root);
                } else {
                    nestedRoots.add(root);
                }
            }

            if (mod.getOrigin().getKind() == ModOrigin.Kind.PATH) {
                paths.addAll(mod.getOrigin().getPaths());
            }
        }

        var classes = new HashMap<Class<? extends Annotation>, List<String>>();
        try (var scan = new ClassGraph()
                .overrideClasspath(paths)
                .enableClassInfo()
                .enableAnnotationInfo()
                .ignoreClassVisibility()
                .rejectPackages("net.minecraft", "com.mojang", "net.fabricmc")
                .scan()) {
            for (var annotation : annotations) {
                classes.put(annotation, new ArrayList<>(scan.getClassesWithAnnotation(annotation.getName()).getNames()));
            }
        }

        if (!nestedRoots.isEmpty()) {
            AnnotationScanner.scan(nestedRoots, annotations).forEach((annotation, names) -> {
                var found = classes.computeIfAbsent(annotation, __ -> new ArrayList<>());
                for (var name : names) {
                    if (!found.contains(name)) {
                        found.add(name);
                    }
                }
            });
        }

        return classes;
    }

    /**
     * Fires {@link de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent#BLOCK_PLACE}. Fabric has no block place
     * event of its own.
     *
     * @param player the player that places the block
     * @param pos the position of the block
     * @return {@code true} if the player can place the block, {@code false} if a listener canceled it
     */
    @Override
    public boolean canPlaceBlock(ServerPlayer player, BlockPos pos) {
        return !Mods.events().emitBlockPlace(player, pos).cancelled();
    }

    /**
     * Fires {@link PlayerBlockBreakEvents#BEFORE} in the level of the player.
     *
     * @param player the player that breaks the block
     * @param pos the position of the block
     * @param state the state of the block
     * @return {@code true} if the player can break the block, {@code false} if a listener canceled it
     */
    @Override
    public boolean onBlockBreak(ServerPlayer player, BlockPos pos, BlockState state) {
        var level = player.serverLevel();
        return PlayerBlockBreakEvents.BEFORE.invoker().beforeBlockBreak(level, player, pos, state, level.getBlockEntity(pos));
    }

    /**
     * Fires {@link de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent#AFTER_BLOCK_BREAK}, then
     * {@link PlayerBlockBreakEvents#AFTER} in the level of the player.
     *
     * @param player the player that broke the block
     * @param pos the position of the block
     * @param state the state of the block before it was broken
     * @param blockEntity the block entity of the block before it was broken
     */
    @Override
    public void afterBlockBreak(ServerPlayer player, BlockPos pos, BlockState state, @Nullable BlockEntity blockEntity) {
        Mods.events().emitAfterBlockBreak(player, pos, state, blockEntity);
        PlayerBlockBreakEvents.AFTER.invoker().afterBlockBreak(player.serverLevel(), player, pos, state, blockEntity);
    }

    /**
     * Checks if the player has the correct tool for drops of the block. No event is fired.
     *
     * @param player the player that breaks the block
     * @param pos the position of the block, which is not used
     * @param state the state of the block
     * @return {@code true} if the block drops items when the player breaks it
     */
    @Override
    public boolean canHarvest(ServerPlayer player, BlockPos pos, BlockState state) {
        return player.hasCorrectToolForDrops(state);
    }

    /**
     * Fires {@link de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent#ENTITY_DESTROY_BLOCK}. Fabric has no entity
     * destroy block event of its own.
     *
     * @param player the player that destroys the block
     * @param pos the position of the block
     * @param state the state of the block
     * @return {@code true} if the player can destroy the block
     */
    @Override
    public boolean onEntityDestroyBlock(ServerPlayer player, BlockPos pos, BlockState state) {
        return !Mods.events().emitEntityDestroyBlock(player, pos, state).cancelled();
    }

    /**
     * Fires {@link de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent#PLAYER_DESTROY_ITEM}. Fabric has no event of
     * its own for an item that broke during use.
     *
     * @param player the player that used the item
     * @param stack a copy of the stack from before it broke
     * @param hand the hand that held the item
     */
    @Override
    public void onPlayerDestroyItem(ServerPlayer player, ItemStack stack, InteractionHand hand) {
        Mods.events().emitPlayerDestroyItem(player, stack, hand);
    }

    /**
     * Checks the node with fabric-permissions-api, which asks the permission mod.
     *
     * @param player the player to check
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return {@code true} if the player has the node
     */
    @Override
    public boolean checkPermission(ServerPlayer player, String node, PermissionDefault fallback) {
        return me.lucko.fabric.api.permissions.v0.Permissions.check(player, node, fallback.test(player));
    }

    /**
     * Checks if Arclight answers the permission checks, with {@link ArclightForwarding}.
     *
     * @return {@code true} if Bukkit answers the checks
     */
    @Override
    public boolean forwardsPermissionsToBukkit() {
        return ArclightForwarding.ACTIVE;
    }

    /**
     * Checks the node of an offline player with fabric-permissions-api. The default is checked against the operator
     * level of the profile of the player.
     *
     * @param server the running server
     * @param uuid the UUID of the player
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return a future that completes with {@code true} if the player has the node
     */
    @Override
    public CompletableFuture<Boolean> checkOfflinePermission(MinecraftServer server, UUID uuid, String node, PermissionDefault fallback) {
        var cache = server.getProfileCache();
        var profile = cache == null ? null : cache.get(uuid).orElse(null);
        var value = fallback == PermissionDefault.ALL || (profile != null && fallback.test(server.getProfilePermissions(profile)));
        return me.lucko.fabric.api.permissions.v0.Permissions.check(uuid, node, value);
    }

    /**
     * Reads the resource from each mod with {@code ModContainer.findPath}. Mods that are nested in another mod are
     * included.
     *
     * @param path the path of the resource in the jar
     * @return the bytes of the resource by the ID of each mod that has it
     */
    @Override
    public Map<String, byte[]> readModResources(String path) {
        var resources = new LinkedHashMap<String, byte[]>();
        for (var mod : FabricLoader.getInstance().getAllMods()) {
            var resource = mod.findPath(path).filter(Files::isRegularFile);
            if (resource.isEmpty()) {
                continue;
            }

            var id = mod.getMetadata().getId();
            try {
                resources.put(id, Files.readAllBytes(resource.get()));
            } catch (IOException e) {
                AtlantisLogger.error("Cannot read {} of {}: {}", path, id, e.toString());
            }
        }

        return resources;
    }

    /**
     * Invokes {@link ServerWorldEvents#LOAD} for a level that was added after startup.
     *
     * @param level the level that was added
     */
    @Override
    public void fireLevelLoad(ServerLevel level) {
        ServerWorldEvents.LOAD.invoker().onWorldLoad(level.getServer(), level);
    }

    /**
     * Invokes {@link ServerWorldEvents#UNLOAD} for a level that is removed before shutdown.
     *
     * @param level the level that is removed
     */
    @Override
    public void fireLevelUnload(ServerLevel level) {
        ServerWorldEvents.UNLOAD.invoker().onWorldUnload(level.getServer(), level);
    }

    /**
     * Does nothing, because Fabric does not cache the level list.
     *
     * @param server the server whose level map changed
     */
    @Override
    public void onLevelsChanged(MinecraftServer server) {
        // noop
    }

    /**
     * Does nothing, because Fabric has no persistent forced chunks of its own.
     *
     * @param level the level that was added
     * @param data the forced chunk data of the level
     */
    @Override
    public void reinstateLoaderForcedChunks(ServerLevel level, ForcedChunksSavedData data) {
        // noop
    }
}
