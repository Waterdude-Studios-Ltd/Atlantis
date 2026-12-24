package de.waterdu.atlantis.mod.impl.neoforge;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.neoforge.modloader.event.NeoForgeEventBus;
import de.waterdu.atlantis.mod.impl.neoforge.modloader.permission.NeoForgePermissions;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.mod.version.UpdateChecker;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEventBus;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionCheck;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.VersionStatus;
import de.waterdu.atlantis.network.internal.frame.AtlantisFrame;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.handshake.HelloTask;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.util.server.CommandRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.locale.Language;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.level.ForcedChunksSavedData;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.VersionChecker;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.loading.FMLConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.InsertingContents;
import net.neoforged.neoforge.common.world.chunk.ForcedChunkManager;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.HandlerThread;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
import net.neoforged.neoforgespi.language.IModInfo;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Implements {@link ModLoaderDelegate} for NeoForge. It connects the NeoForge events to the delegate hooks.
 */
public class NeoForgeProxy extends NeoForgeTridentHost implements ModLoaderDelegate {

    private final NeoForgeEventBus modEventBus;
    private final NeoForgeEventBus neoForgeEventBus;

    /**
     * Creates the proxy with wrappers for the mod event bus and {@link NeoForge#EVENT_BUS}.
     *
     * @param modEventBus the event bus of the mod
     * @param modContainer the container of the mod, which is not used
     */
    public NeoForgeProxy(IEventBus modEventBus, ModContainer modContainer) {
        this.modEventBus = new NeoForgeEventBus(modEventBus);
        this.neoForgeEventBus = new NeoForgeEventBus(NeoForge.EVENT_BUS);
    }

    /**
     * Calls {@link #init} at {@link FMLCommonSetupEvent}, registers the {@code atlantis:main} channel at
     * {@link RegisterPayloadHandlersEvent}, adds the {@link HelloTask} of each configuration at
     * {@link RegisterConfigurationTasksEvent}, then runs the bootstrap.
     */
    @Override
    public void setup() {
        var bus = this.modEventBus.dereference();

        bus.addListener(FMLCommonSetupEvent.class, it -> this.init(it, it::enqueueWork));
        bus.addListener(RegisterPayloadHandlersEvent.class, NeoForgeProxy::registerPayloads);
        bus.addListener(RegisterConfigurationTasksEvent.class, NeoForgeProxy::registerHelloTask);

        ModLoaderDelegate.super.setup();
    }

    /**
     * Adds the listeners for commands, player events, server lifecycle, server ticks and permissions to
     * {@link NeoForge#EVENT_BUS}, then runs the common init. {@link #onServerStarting} runs at
     * {@link ServerAboutToStartEvent}, when the server exists and before the permission nodes are gathered. On a
     * client, it runs each time a world starts.
     *
     * @param event the {@link FMLCommonSetupEvent}
     * @param enqueue runs a task on the main thread after parallel mod setup
     */
    @Override
    public void init(Object event, Consumer<Runnable> enqueue) {
        NeoForge.EVENT_BUS.addListener(RegisterCommandsEvent.class, it -> CommandRegistry.registerAll(it.getDispatcher()));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedInEvent.class, this.playerEventHandler(this::onPlayerLogin));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerRespawnEvent.class, this.playerEventHandler(this::onPlayerRespawn));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerChangedDimensionEvent.class, this.playerEventHandler(this::onPlayerChangeDimension));
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, this.playerEventHandler(this::onPlayerLogout));
        NeoForge.EVENT_BUS.addListener(ServerAboutToStartEvent.class, __ -> this.onServerStarting());
        NeoForge.EVENT_BUS.addListener(ServerStartedEvent.class, __ -> this.onServerStarted());
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, __ -> this.onServerStopping());
        NeoForge.EVENT_BUS.addListener(ServerStoppedEvent.class, __ -> this.onServerStopped());
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Pre.class, it -> this.onServerTickPre(it.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, it -> this.onServerTickPost(it.getServer()));
        NeoForge.EVENT_BUS.addListener(PermissionGatherEvent.Nodes.class, NeoForgePermissions::gather);

        Atlantis.listeners();

        ModLoaderDelegate.super.init(event, enqueue);
    }

    /**
     * Registers the {@code atlantis:main} channel: optional, so that a client without it can join, for the
     * configuration phase and the game, in both directions, with the fixed version {@link AtlantisFrame#PAYLOAD_VERSION}.
     * Its handler runs on the network thread, and {@link Frames} moves the work to the main thread of the side.
     *
     * @param event the event of the mod bus
     */
    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar(AtlantisFrame.PAYLOAD_VERSION)
                .optional()
                .executesOn(HandlerThread.NETWORK)
                .commonBidirectional(AtlantisFrame.TYPE, AtlantisFrame.STREAM_CODEC, NeoForgeProxy::receiveFrame);
    }

    /**
     * Adds the {@link HelloTask} to a configuration. NeoForge runs the tasks of this event after its own registry sync
     * and the vanilla one, and after the pong that made the payload setup of the connection, so the check of the
     * channel in the task is valid.
     *
     * @param event the event of the mod bus
     */
    private static void registerHelloTask(RegisterConfigurationTasksEvent event) {
        event.register(new HelloTask((ServerConfigurationPacketListenerImpl) event.getListener()));
    }

    /**
     * Passes a frame to {@link Frames}: a frame that the server got to the server side, and a frame that the client got
     * to the client side.
     *
     * @param frame the frame
     * @param context the context of the payload
     */
    private static void receiveFrame(AtlantisFrame frame, IPayloadContext context) {
        if (context.flow() == PacketFlow.SERVERBOUND) {
            Frames.receiveOnServer((ServerCommonPacketListenerImpl) context.listener(), frame);
        } else {
            Frames.receiveOnClient(context.listener(), frame.data());
        }
    }

    /**
     * Checks if the client of a connection has the {@code atlantis:main} channel in the phase of the listener. A
     * connection without a Netty channel, such as the connection of a NeoForge {@code FakePlayer}, has no client:
     * {@code hasChannel} would read the attributes of the missing channel and throw.
     *
     * @param listener the server listener of the connection
     * @return {@code true} if the connection is connected and NeoForge can send the channel to the client
     */
    @Override
    public boolean canReceiveFrames(ServerCommonPacketListenerImpl listener) {
        return listener.getConnection().isConnected() && listener.hasChannel(AtlantisFrame.TYPE);
    }

    /**
     * Gives a view of a buffer that has other registries and the connection type of the buffer.
     *
     * @param buffer the buffer
     * @param registries the registries of the view
     * @return the view
     */
    @Override
    public RegistryFriendlyByteBuf withRegistries(RegistryFriendlyByteBuf buffer, RegistryAccess registries) {
        return new RegistryFriendlyByteBuf(buffer, registries, buffer.getConnectionType());
    }

    /**
     * Gets the default attribute modifiers from the NeoForge method that takes the stack.
     *
     * @param stack the stack
     * @return the default modifiers of the item for the stack
     */
    @Override
    public ItemAttributeModifiers defaultAttributeModifiers(ItemStack stack) {
        return stack.getItem().getDefaultAttributeModifiers(stack);
    }

    /**
     * Gives the translation of a key as a text, which NeoForge keeps for a lang file entry that is an array.
     * <p>
     * Checked against NeoForge 21.1.265: {@code Language.getComponent} is a NeoForge patch, which vanilla does not
     * have.
     *
     * @param key the translation key
     * @return the text of {@code Language.getComponent}, or {@code null} if the translation is a string or there is
     *     none
     */
    @Override
    public @Nullable Component componentTranslation(String key) {
        return Language.getInstance().getComponent(key);
    }

    /**
     * Gives the index of the argument that {@link InsertingContents} insert.
     * <p>
     * Checked against NeoForge 21.1.265: {@link InsertingContents} is NeoForge-internal
     * ({@code @ApiStatus.Internal}), and {@code index()} is the index of the argument that it inserts.
     *
     * @param contents the contents of a part of a translation text
     * @return the index of the argument, or {@code -1} if the contents are not {@link InsertingContents}
     */
    @Override
    public int insertedArgument(ComponentContents contents) {
        return contents instanceof InsertingContents inserting ? inserting.index() : -1;
    }

    /**
     * Creates a listener that passes the player of the event to the scope. Events of non-server players are ignored.
     *
     * @param scope the action for the server player
     * @param <T> the type of the player event
     * @return the listener
     */
    private <T extends PlayerEvent> Consumer<T> playerEventHandler(Consumer<ServerPlayer> scope) {
        return event -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                scope.accept(player);
            }
        };
    }

    /**
     * @return the wrapper for the event bus of the mod
     */
    @Override
    public UEventBus<?, ?> modEventBus() {
        return this.modEventBus;
    }

    /**
     * @return the wrapper for {@link NeoForge#EVENT_BUS}
     */
    @Override
    public UEventBus<?, ?> eventBus() {
        return this.neoForgeEventBus;
    }

    /**
     * @return the running server from {@link ServerLifecycleHooks}, or {@code null} if no server is running
     */
    @Override
    public @Nullable MinecraftServer server() {
        return ServerLifecycleHooks.getCurrentServer();
    }

    /**
     * Checks if NeoForge has loaded the mod, or if Trident has loaded an addon with the ID.
     *
     * @param modId the ID of the mod or addon
     * @return {@code true} if the mod or addon is loaded
     */
    @Override
    public boolean isModLoaded(String modId) {
        return ModList.get().isLoaded(modId) || Trident.isLoaded(modId);
    }

    /**
     * Gets the info of the NeoForge mods and the loaded addons. The authors and the issue tracker come from the mod
     * config.
     *
     * @return the info of the mods. Mods that declare an {@code updateJSONURL} use the result of NeoForge's version
     *     checker. The other mods are registered with {@link UpdateChecker}, so they can use a URL from the settings.
     */
    @Override
    public List<ModInfo> mods() {
        var mods = new ArrayList<ModInfo>();
        for (var mod : ModList.get().getMods()) {
            mods.add(NeoForgeTridentHost.modInfo(mod, NeoForgeProxy.versionCheck(mod)));
        }

        mods.addAll(Trident.mods());
        return mods;
    }

    /**
     * Gets the version check of the mod. A mod with an {@code updateJSONURL} uses NeoForge's version checker, and
     * a mod without one is registered with {@link UpdateChecker}.
     *
     * @param mod the mod
     * @return gets the version check
     */
    private static Supplier<VersionCheck> versionCheck(IModInfo mod) {
        if (mod.getUpdateURL().isEmpty()) {
            return UpdateChecker.track(mod.getModId(), mod.getVersion().toString(), null);
        }
        return () -> NeoForgeProxy.neoForgeVersionCheck(mod);
    }

    /**
     * Gets the result of NeoForge's version checker for the mod.
     *
     * @param mod the mod, which declares an {@code updateJSONURL}
     * @return the version check, with {@link VersionStatus#UNSUPPORTED} if the version check is off in
     *     {@code fml.toml}, and {@link VersionStatus#FAILED} if the checker has no result
     */
    private static VersionCheck neoForgeVersionCheck(IModInfo mod) {
        if (!FMLConfig.getBoolConfigValue(FMLConfig.ConfigValue.VERSION_CHECK)) {
            return VersionCheck.UNSUPPORTED;
        }

        var result = VersionChecker.getResult(mod);
        if (result == null) {
            return VersionCheck.FAILED;
        }

        var changes = new LinkedHashMap<String, String>();
        if (result.changes() != null) {
            result.changes().forEach((version, text) -> changes.put(version.toString(), text));
        }

        return new VersionCheck(
                VersionStatus.valueOf(result.status().name()),
                result.target() == null ? null : result.target().toString(),
                result.url(),
                changes
        );
    }

    /**
     * Checks if the player is a NeoForge {@link FakePlayer}.
     *
     * @param player the player to check
     * @return {@code true} if the player is a fake player
     */
    @Override
    public boolean isFakePlayer(ServerPlayer player) {
        return player instanceof FakePlayer;
    }

    /**
     * Finds the annotated classes in the scan data of {@link ModList}.
     *
     * @param annotations the annotations to look for
     * @return the binary names of the annotated classes, keyed by annotation. Annotations with no match have no entry.
     */
    @Override
    public Map<Class<? extends Annotation>, List<String>> scanAnnotatedClasses(Collection<Class<? extends Annotation>> annotations) {
        var types = new HashMap<Type, Class<? extends Annotation>>();
        for (var annotation : annotations) {
            types.put(Type.getType(annotation), annotation);
        }

        var classes = new HashMap<Class<? extends Annotation>, List<String>>();
        for (var scan : ModList.get().getAllScanData()) {
            for (var data : scan.getAnnotations()) {
                var annotation = types.get(data.annotationType());
                if (annotation != null) {
                    classes.computeIfAbsent(annotation, __ -> new ArrayList<>()).add(data.clazz().getClassName());
                }
            }
        }

        return classes;
    }

    /**
     * Fires {@link de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent#BLOCK_PLACE}, sets the block, then posts
     * {@link BlockEvent.EntityPlaceEvent} on {@link NeoForge#EVENT_BUS}, as a player placement does, so that the
     * listeners see the new block. If a listener cancels the event, the old block is restored.
     *
     * @param player the player that places the block
     * @param pos the position of the block
     * @param state the block state to place
     * @param flags the update flags of {@code Level.setBlock}
     * @return {@code true} if the block was placed
     */
    @Override
    public boolean placeBlock(ServerPlayer player, BlockPos pos, BlockState state, int flags) {
        if (Mods.events().emitBlockPlace(player, pos).cancelled()) {
            return false;
        }

        var level = player.serverLevel();
        var snapshot = BlockSnapshot.create(level.dimension(), level, pos, flags);
        level.setBlock(pos, state, flags);

        if (EventHooks.onBlockPlace(player, snapshot, Direction.UP)) {
            snapshot.restore(flags);
            return false;
        }

        return true;
    }

    /**
     * Fires {@link de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent#BLOCK_PLACE}, then the NeoForge block place
     * event for the block at the position, placed against the upward face.
     *
     * @param player the player that places the block
     * @param pos the position of the block
     * @return {@code true} if the player can place the block, {@code false} if a listener canceled it
     */
    @Override
    public boolean canPlaceBlock(ServerPlayer player, BlockPos pos) {
        if (Mods.events().emitBlockPlace(player, pos).cancelled()) {
            return false;
        }

        var level = player.serverLevel();
        return !EventHooks.onBlockPlace(player, BlockSnapshot.create(level.dimension(), level, pos), Direction.UP);
    }

    /**
     * Posts a {@link BlockEvent.BreakEvent} on {@link NeoForge#EVENT_BUS}.
     *
     * @param player the player that breaks the block
     * @param pos the position of the block
     * @param state the state of the block
     * @return {@code true} if the player can break the block, {@code false} if a listener canceled it
     */
    @Override
    public boolean onBlockBreak(ServerPlayer player, BlockPos pos, BlockState state) {
        return !NeoForge.EVENT_BUS.post(new BlockEvent.BreakEvent(player.serverLevel(), pos, state, player)).isCanceled();
    }

    /**
     * Fires {@link de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent#AFTER_BLOCK_BREAK}. NeoForge has no event of
     * its own after a block is broken.
     *
     * @param player the player that broke the block
     * @param pos the position of the block
     * @param state the state of the block before it was broken
     * @param blockEntity the block entity of the block before it was broken
     */
    @Override
    public void afterBlockBreak(ServerPlayer player, BlockPos pos, BlockState state, @Nullable BlockEntity blockEntity) {
        Mods.events().emitAfterBlockBreak(player, pos, state, blockEntity);
    }

    /**
     * Asks the block whether the player can harvest it. The block asks the NeoForge harvest check, whose listeners can
     * change the result in both directions.
     *
     * @param player the player that breaks the block
     * @param pos the position of the block
     * @param state the state of the block
     * @return {@code true} if the block drops items when the player breaks it
     */
    @Override
    public boolean canHarvest(ServerPlayer player, BlockPos pos, BlockState state) {
        return state.canHarvestBlock(player.serverLevel(), pos, player);
    }

    /**
     * Fires {@link de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent#ENTITY_DESTROY_BLOCK}, then the NeoForge
     * entity destroy block event.
     *
     * @param player the player that destroys the block
     * @param pos the position of the block
     * @param state the state of the block
     * @return {@code true} if the player can destroy the block
     */
    @Override
    public boolean onEntityDestroyBlock(ServerPlayer player, BlockPos pos, BlockState state) {
        return !Mods.events().emitEntityDestroyBlock(player, pos, state).cancelled() && EventHooks.onEntityDestroyBlock(player, pos, state);
    }

    /**
     * Fires {@link de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent#PLAYER_DESTROY_ITEM}, then the NeoForge
     * event for an item that broke during use.
     *
     * @param player the player that used the item
     * @param stack a copy of the stack from before it broke
     * @param hand the hand that held the item
     */
    @Override
    public void onPlayerDestroyItem(ServerPlayer player, ItemStack stack, InteractionHand hand) {
        Mods.events().emitPlayerDestroyItem(player, stack, hand);
        EventHooks.onPlayerDestroyItem(player, stack, hand);
    }

    /**
     * Checks the node with {@link NeoForgePermissions#check}.
     *
     * @param player the player to check
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return {@code true} if the player has the node
     */
    @Override
    public boolean checkPermission(ServerPlayer player, String node, PermissionDefault fallback) {
        return NeoForgePermissions.check(player, node, fallback);
    }

    /**
     * Checks if Arclight's permission handler is active, with {@link NeoForgePermissions#forwardsToBukkit}.
     *
     * @return {@code true} if Bukkit answers the checks
     */
    @Override
    public boolean forwardsPermissionsToBukkit() {
        return NeoForgePermissions.forwardsToBukkit();
    }

    /**
     * Checks the node with {@link NeoForgePermissions#checkOffline}. LuckPerms only knows players that it has loaded.
     *
     * @param server the running server
     * @param uuid the UUID of the player
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return a completed future with {@code true} if the player has the node
     */
    @Override
    public CompletableFuture<Boolean> checkOfflinePermission(MinecraftServer server, UUID uuid, String node, PermissionDefault fallback) {
        return NeoForgePermissions.checkOffline(server, uuid, node, fallback);
    }

    /**
     * Reads the resource from each mod file with {@code IModFile.findResource}.
     *
     * @param path the path of the resource in the jar
     * @return the bytes of the resource by the ID of the first mod of each file that has it
     */
    @Override
    public Map<String, byte[]> readModResources(String path) {
        var resources = new LinkedHashMap<String, byte[]>();
        for (var file : ModList.get().getModFiles()) {
            if (file.getMods().isEmpty()) {
                continue;
            }

            var resource = file.getFile().findResource(path.split("/"));
            if (!Files.isRegularFile(resource)) {
                continue;
            }

            var mod = file.getMods().getFirst().getModId();
            try {
                resources.put(mod, Files.readAllBytes(resource));
            } catch (IOException e) {
                AtlantisLogger.error("Cannot read {} of {}: {}", path, mod, e.toString());
            }
        }

        return resources;
    }

    /**
     * Posts {@link LevelEvent.Load} for a level that was added after startup.
     *
     * @param level the level that was added
     */
    @Override
    public void fireLevelLoad(ServerLevel level) {
        NeoForge.EVENT_BUS.post(new LevelEvent.Load(level));
    }

    /**
     * Posts {@link LevelEvent.Unload} for a level that is removed before shutdown.
     *
     * @param level the level that is removed
     */
    @Override
    public void fireLevelUnload(ServerLevel level) {
        NeoForge.EVENT_BUS.post(new LevelEvent.Unload(level));
    }

    /**
     * Calls {@link MinecraftServer#markWorldsDirty()}, so that the tick loop rebuilds its cached level array.
     *
     * @param server the server whose level map changed
     */
    @Override
    @SuppressWarnings("deprecation")
    public void onLevelsChanged(MinecraftServer server) {
        server.markWorldsDirty();
    }

    /**
     * Calls {@link ForcedChunkManager#reinstatePersistentChunks}, as NeoForge does for its levels at startup.
     *
     * @param level the level that was added
     * @param data the forced chunk data of the level
     */
    @Override
    public void reinstateLoaderForcedChunks(ServerLevel level, ForcedChunksSavedData data) {
        ForcedChunkManager.reinstatePersistentChunks(level, data);
    }
}
