package de.waterdu.atlantis.mod.proxy.delegate;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisConfigFinder;
import de.waterdu.atlantis.file.AtlantisData;
import de.waterdu.atlantis.file.storage.Storage;
import de.waterdu.atlantis.lang.LangFile;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.level.chunk.AtlantisChunkLoader;
import de.waterdu.atlantis.level.chunk.AtlantisChunkStorage;
import de.waterdu.atlantis.level.level.AtlantisLevelStems;
import de.waterdu.atlantis.level.runtime.RuntimeDimensionTypes;
import de.waterdu.atlantis.level.runtime.RuntimeLevels;
import de.waterdu.atlantis.level.schematic.Schematics;
import de.waterdu.atlantis.mod.impl.common.battle.ActiveBattles;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.impl.common.event.entity.PlayerEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerLifecycleEventPayload;
import de.waterdu.atlantis.mod.impl.common.event.server.ServerTickEventPayload;
import de.waterdu.atlantis.mod.proxy.ModProxy;
import de.waterdu.atlantis.mod.version.UpdateChecker;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEventBus;
import de.waterdu.atlantis.mod.wrapper.modloader.mod.ModInfo;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.network.internal.MessageRegistry;
import de.waterdu.atlantis.network.internal.SyncedValues;
import de.waterdu.atlantis.network.internal.decode.DecodeWarmUp;
import de.waterdu.atlantis.network.internal.decode.ItemPackets;
import de.waterdu.atlantis.network.internal.frame.Frames;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.network.internal.handshake.HelloTask;
import de.waterdu.atlantis.occasion.OccasionManager;
import de.waterdu.atlantis.occasion.OccasionRecovery;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.PermissionRegistry;
import de.waterdu.atlantis.playerdata.UUIDNameCache;
import de.waterdu.atlantis.self.AtlantisCommand;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.TridentHost;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import de.waterdu.atlantis.util.config.Key;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.time.TimeUtils;
import de.waterdu.atlantis.util.network.NetworkUtils;
import de.waterdu.atlantis.util.server.CommandRegistry;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.adventure.Audiences;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.level.ForcedChunksSavedData;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Gives common code access to everything that is specific to the mod loader. Get it with {@code Mods.modLoader()}.
 * The loader modules only call the hooks. The behavior is in the default methods.
 */
public interface ModLoaderDelegate extends ModProxy, TridentHost {

    /**
     * Runs {@link Bootstrapper#bootstrap} with this delegate.
     */
    @Override
    default void setup() {
        Bootstrapper.bootstrap(this);
    }

    /**
     * @param event the loader's setup event. On Fabric, this is {@code null}.
     * @param enqueue runs a task on the main thread after parallel mod setup. On Fabric, it runs the task at once.
     */
    default void init(Object event, Consumer<Runnable> enqueue) {
        this.readModResources(PermissionRegistry.MANIFEST).forEach((mod, manifest) -> PermissionRegistry.load(mod, manifest, ModLoaderDelegate.class.getClassLoader()));
        PermissionRegistry.noteRemovedGroups(this.configDir());
        this.readModResources(LangFile.PATH).forEach(LangRegistry::load);

        AtlantisCommand.setup();

        AtlantisUI.register();
        AtlantisData.register();
        Audiences.register();
        Handshake.register();
        MessageRegistry.register();

        Schematics.loadAll();

        OccasionManager.register();

        Runtime.getRuntime().addShutdownHook(new Thread(ServerSession::onJvmShutdown, "Atlantis Storage Shutdown"));

        enqueue.accept(() -> PageOptions.FormFactor.createDefaults(ServerUtils.registryAccess()));

        AtlantisLogger.info("Welcome to Atlantis " + Atlantis.VERSION);
    }

    /**
     * Loads the configs, reads the chunks, occasion recoveries and occasion checkpoints of the world, saves its level
     * stems with {@link AtlantisLevelStems#save(MinecraftServer)}, sets up the runtime levels of the world with
     * {@link RuntimeLevels}, hashes the messages of the addons with {@link AddonSchemas}, starts the update checks of
     * {@link UpdateChecker}, then fires {@link UEvent#SERVER_STARTING}. From now on, the JVM shutdown hook waits for
     * {@link #onServerStopped()} before it releases the storages.
     */
    default void onServerStarting() {
        ServerSession.markStarting();
        AddonReloader.onServerStarting();
        AtlantisConfigFinder.init(true);
        PermissionRegistry.runProviders();
        var server = this.server();
        if (server != null) {
            AtlantisChunkStorage.load(server);
            OccasionRecovery.load(server);
            OccasionManager.onServerStarting(server);
            AtlantisLevelStems.save(server);
            RuntimeLevels.onServerStarting(server);
        }

        AddonSchemas.refresh();
        UpdateChecker.start();
        this.event(UEvent.SERVER_STARTING).emit(new ServerLifecycleEventPayload.Starting(this.server()));
    }

    /**
     * Creates the persistent runtime levels again with {@link RuntimeLevels}, starts {@link DecodeWarmUp}, checks the
     * codecs of {@link ItemPackets}, sets up the chunk loader, starts packet logging, queues the version check of
     * {@link AtlantisCommand}, fires {@link UEvent#SERVER_STARTED} with {@link #fireServerStarted()}, builds the occasions
     * of the last run with {@link OccasionManager}, then starts the runtime addon changes of {@link AddonReloader}.
     */
    default void onServerStarted() {
        var server = this.server();
        if (server != null) {
            RuntimeLevels.recreatePersistent(server);
            DecodeWarmUp.start(server.registryAccess());
            ItemPackets.checkCodecs(server.registryAccess());
        }

        AtlantisChunkLoader.setup(Runnable::run);
        Atlantis.listeners().startLoggingPackets();
        AtlantisCommand.scheduleVersionCheck();
        this.fireServerStarted();
        OccasionManager.onServerStarted();
        AddonReloader.onServerStarted();
    }

    /**
     * Fires {@link UEvent#SERVER_STARTED} in one {@link CommandRegistry#batch}, so that the players get the commands
     * that its listeners build again once.
     */
    default void fireServerStarted() {
        CommandRegistry.batch(() -> this.event(UEvent.SERVER_STARTED).emit(new ServerLifecycleEventPayload.Started(this.server())));
    }

    /**
     * Marks the start of the tick for {@link RuntimeLevels}, lets {@link CommandRegistry#tick} clean a command
     * dispatcher that a reload made live, then fires {@link UEvent#SERVER_TICK_PRE} at the start of a server tick.
     *
     * @param server the server that ticks
     */
    default void onServerTickPre(MinecraftServer server) {
        RuntimeLevels.onServerTickPre(server);
        CommandRegistry.tick(server);
        this.event(UEvent.SERVER_TICK_PRE).emit(new ServerTickEventPayload.Pre(server));
    }

    /**
     * Advances the tick counters of {@link TimeUtils}, fires {@link UEvent#SERVER_TICK_POST} at the end of a server
     * tick, then advances the runtime levels that {@link RuntimeLevels} removes, drops the message parts that waited
     * too long with {@link Frames#tick}, ends the handshakes that waited too long with {@link Handshake#tick}, forgets
     * the requests that handlers did not answer in time with {@link MessageRegistry#tick}, and sends the synced values
     * that changed in the tick with {@link SyncedValues#tick}.
     *
     * @param server the server that ticks
     */
    default void onServerTickPost(MinecraftServer server) {
        TimeUtils.tick();
        this.event(UEvent.SERVER_TICK_POST).emit(new ServerTickEventPayload.Post(server));
        RuntimeLevels.onServerTickPost(server);
        Frames.tick(server);
        Handshake.tick(server);
        MessageRegistry.tick(server);
        SyncedValues.tick(server);
    }

    /**
     * Runs once when the server stops, before the levels and the players are saved. It stops the runtime addon changes
     * of {@link AddonReloader}, fires {@link UEvent#SERVER_STOPPING}, saves the checkpoints of the occasions, ends each
     * Pokémon battle that still runs with {@link BattleEndReason#SERVER_STOP} (so that the end event reaches the addons
     * while the data of the players is in memory), and runs {@link #onPlayerLogout(ServerPlayer)} for each player that
     * is still online, so that the logout callbacks and writes run before the storages close. The occasions stay until
     * {@link #onServerStopped()}, so that the saves of the players hold their recovery positions. Then it writes the
     * queued data of every config, removes the runtime levels that are not persistent with {@link RuntimeLevels}, and
     * writes the data that changed meanwhile, so that a slow move of level files never holds back the player data. It
     * waits for every write that waits or runs, the logout writes and the writes of whole configs included, up to
     * {@link Settings#getShutdownSaveTimeout()} seconds. From the {@link UEvent#SERVER_STOPPING} listeners on, the
     * storages accept writes, although the server no longer runs. Further calls before the next start do nothing, so a
     * loader can call it from more than one hook.
     */
    default void onServerStopping() {
        if (!ServerSession.beginStopping()) {
            return;
        }

        AddonReloader.onServerStopping();
        var stoppingServer = this.server();
        Storage.SHUTTING_DOWN.set(true);
        this.event(UEvent.SERVER_STOPPING).emit(new ServerLifecycleEventPayload.Stopping(stoppingServer));
        if (stoppingServer != null) {
            OccasionManager.onServerStopping(stoppingServer);
        }

        ActiveBattles.end(battle -> true, BattleEndReason.SERVER_STOP);
        var playerList = stoppingServer != null ? stoppingServer.getPlayerList() : null;
        if (playerList != null) {
            for (var player : List.copyOf(playerList.getPlayers())) {
                try {
                    this.onPlayerLogout(player);
                } catch (RuntimeException e) {
                    AtlantisLogger.error("Failed to log out {} while the server stopped: {}", player.getGameProfile().getName(), e.toString());
                }
            }
        }

        ServerSession.saveData();

        if (stoppingServer != null) {
            RuntimeLevels.onServerStopping(stoppingServer);
        }

        ServerSession.saveData();
    }

    /**
     * Fires {@link UEvent#SERVER_STOPPED}, ends the runtime level operations and the runtime addon changes that did not
     * finish, forgets the handshakes and client infos, the requests that server handlers did not answer yet, the
     * synced values of the players, the occasions, the schematic history, the chunk tickets and the files of the
     * world, sets the global synced values back to their defaults, writes the data that was saved since
     * {@link #onServerStopping()} and waits for it with the rest of the same time limit, then resets the server state
     * of the storages for the next server start. On a dedicated server, the game ends after the stop, so the storages
     * also release their resources. On a client, they release them when the game closes.
     */
    default void onServerStopped() {
        this.event(UEvent.SERVER_STOPPED).emit(new ServerLifecycleEventPayload.Stopped(this.server()));
        ActiveBattles.clear();
        AddonContext.stopExecutors();
        RuntimeLevels.onServerStopped();
        AddonReloader.onServerStopped();
        Handshake.onServerStopped();
        MessageRegistry.onServerStopped();
        SyncedValues.onServerStopped();
        OccasionManager.onServerStopped();
        Schematics.onServerStopped();
        AtlantisChunkLoader.onServerStopped();
        AtlantisChunkStorage.unload();
        OccasionRecovery.unload();
        ServerSession.saveData();
        Storage.SHUTTING_DOWN.set(false);
        Storage.SERVER_STARTED.set(false);

        if (this.isDedicatedServer()) {
            AtlantisConfig.destructAll();
        }

        ServerSession.markStopped();
    }

    /**
     * Caches the name and address of the player, ends the pages of an older login of the same account with
     * {@link AtlantisUI#onPlayerLogin}, resets its {@link PlayerReference} and tells the player data storages
     * that it joined. Sends the update notice if Atlantis is outdated, records the client info of its handshake with
     * {@link Handshake}, marks with {@link SyncedValues} that its client gets the full state of the synced values, then
     * fires {@link UEvent#LOG_IN}. On both loaders, it runs on the server thread at the end of
     * {@code PlayerList.placeNewPlayer}, when the player is in the player list and in its level. A reconfiguration
     * logs the player out and in again.
     *
     * @param player the player that logged in
     */
    default void onPlayerLogin(ServerPlayer player) {
        ServerSession.login(player);
        UUIDNameCache.add(player);
        AtlantisUI.onPlayerLogin(player);

        var reference = PlayerReference.find(player);
        if (reference != null) {
            reference.reset(player);
        }

        AtlantisConfig.onPlayerJoin(player);
        NetworkUtils.addAddress(player);
        AtlantisCommand.login(player);
        RuntimeDimensionTypes.onPlayerLogin(player);
        Handshake.onPlayerLogin(player);
        SyncedValues.onPlayerLogin(player);
        this.event(UEvent.LOG_IN).emit(new PlayerEventPayload.LogIn(player));
    }

    /**
     * Points the {@link PlayerReference} of the player to the new player entity.
     *
     * @param player the player entity after the respawn
     */
    default void onPlayerRespawn(ServerPlayer player) {
        var reference = PlayerReference.find(player);
        if (reference != null) {
            reference.reset(player);
        }
    }

    /**
     * Points the {@link PlayerReference} of the player to the player entity after the dimension change.
     *
     * @param player the player entity after the dimension change
     */
    default void onPlayerChangeDimension(ServerPlayer player) {
        var reference = PlayerReference.find(player);
        if (reference != null) {
            reference.reset(player);
        }
    }

    /**
     * Ends the pages of the player with {@link AtlantisUI#onPlayerLogout}, while the player entity and the player data
     * are still valid, runs the logout callbacks of the player data, clears the {@link PlayerReference} of the player,
     * fires {@link UEvent#LOG_OUT}, tells the player data storages that the player left, then forgets its client info
     * with {@link Handshake} and its synced values with {@link SyncedValues}, unless it is reconfigured. The data of the
     * player is in memory while the listeners run, and their changes are in the write of the logout, which also runs if
     * a page or a listener throws. On both loaders, it runs on the server thread at the start of
     * {@code PlayerList.remove}, when the player is still in its level. For the players that are online when the server
     * stops, {@link #onServerStopping()} runs it. It does nothing for a player that is not logged in, so each login has
     * one logout. It also does nothing for an old connection of a player whose account logged in again on
     * another connection, so that the second login stays online.
     *
     * @param player the player that logged out
     */
    default void onPlayerLogout(ServerPlayer player) {
        if (!ServerSession.logout(player)) {
            return;
        }

        try {
            AtlantisUI.onPlayerLogout(player);
            AtlantisConfig.onPlayerLeaving(player);

            var reference = PlayerReference.find(player);
            if (reference != null) {
                reference.reset();
            }

            RuntimeDimensionTypes.onPlayerLogout(player);
            this.event(UEvent.LOG_OUT).emit(new PlayerEventPayload.LogOut(player));
        } finally {
            AtlantisConfig.onPlayerLeave(player);
        }

        Handshake.onPlayerLogout(player);
        SyncedValues.onPlayerLogout(player);
    }

    /**
     * Gets the event for the key, to listen to it or to emit it.
     *
     * @param type the key of the event, from the constants in {@link UEvent}
     * @param <Payload> the type of the payload of the event
     * @return the event
     */
    default <Payload extends EventPayload> UEvent<Payload> event(Key<UEvent<Payload>> type) {
        return ListenerEvent.of(type);
    }

    /**
     * On Fabric, this is a sink that ignores all listeners.
     */
    UEventBus<?, ?> modEventBus();

    /**
     * On Fabric, this is a sink that ignores all listeners.
     */
    UEventBus<?, ?> eventBus();

    /**
     * @return the running server, or {@code null} if no server is running
     */
    @Nullable MinecraftServer server();

    /**
     * @return the config directory of the loader
     */
    @Override
    Path configDir();

    /**
     * Checks if the game runs as a dedicated server.
     *
     * @return {@code true} on a dedicated server, {@code false} on a client
     */
    @Override
    boolean isDedicatedServer();

    /**
     * Checks if a mod or an addon with the ID is loaded.
     *
     * @param modId the ID of the mod
     * @return {@code true} if the mod is loaded
     */
    @Override
    boolean isModLoaded(String modId);

    /**
     * @return the information of every loaded mod, including addons
     */
    @Override
    List<ModInfo> mods();

    /**
     * Checks if the player is a fake player of the loader.
     *
     * @param player the player to check
     * @return {@code true} if the player is a fake player
     */
    boolean isFakePlayer(ServerPlayer player);

    /**
     * Finds annotated classes without loading them.
     *
     * @return the binary names of the annotated classes, keyed by annotation. Annotations with no match have no entry.
     */
    Map<Class<? extends Annotation>, List<String>> scanAnnotatedClasses(Collection<Class<? extends Annotation>> annotations);

    /**
     * Fires {@link UEvent#BLOCK_PLACE} and the loader's block place event, if the loader has one.
     *
     * @param player the player that places the block
     * @param pos the position of the block
     * @return {@code true} if the player can place the block, {@code false} if a listener canceled it
     */
    boolean canPlaceBlock(ServerPlayer player, BlockPos pos);

    /**
     * Places the block as the player. It fires {@link UEvent#BLOCK_PLACE} first, and does not place the block if a
     * listener cancels it. On NeoForge, the block place event fires after the block is set, so that its listeners see
     * the new block, and the old block is restored if a listener cancels it.
     *
     * @param player the player that places the block
     * @param pos the position of the block
     * @param state the block state to place
     * @param flags the update flags of {@code Level.setBlock}
     * @return {@code true} if the block was placed
     */
    default boolean placeBlock(ServerPlayer player, BlockPos pos, BlockState state, int flags) {
        if (!this.canPlaceBlock(player, pos)) {
            return false;
        }

        player.serverLevel().setBlock(pos, state, flags);
        return true;
    }

    /**
     * Fires the loader's block break event before the block is removed.
     *
     * @return {@code true} if the player can break the block, {@code false} if a listener canceled it
     */
    boolean onBlockBreak(ServerPlayer player, BlockPos pos, BlockState state);

    /**
     * Fires {@link UEvent#AFTER_BLOCK_BREAK} and the loader's event after a block is broken, if the loader has one.
     *
     * @param state the state of the block before it was broken
     * @param blockEntity the block entity of the block before it was broken
     */
    void afterBlockBreak(ServerPlayer player, BlockPos pos, BlockState state, @Nullable BlockEntity blockEntity);

    /**
     * Checks if the block drops items when the player breaks it. On NeoForge, the block and the listeners of the
     * harvest check event can change the result in both directions.
     *
     * @param player the player that breaks the block
     * @param pos the position of the block
     * @param state the state of the block
     * @return {@code true} if the block drops items when the player breaks it
     */
    boolean canHarvest(ServerPlayer player, BlockPos pos, BlockState state);

    /**
     * Fires {@link UEvent#ENTITY_DESTROY_BLOCK} and the loader's entity destroy block event, if the loader has one.
     *
     * @return {@code true} if the player can destroy the block
     */
    boolean onEntityDestroyBlock(ServerPlayer player, BlockPos pos, BlockState state);

    /**
     * Fires {@link UEvent#PLAYER_DESTROY_ITEM} and the loader's event for an item that broke during use, if the loader
     * has one.
     *
     * @param stack a copy of the stack from before it broke
     */
    void onPlayerDestroyItem(ServerPlayer player, ItemStack stack, InteractionHand hand);

    /**
     * Checks a permission node of an online player through the permission system of the loader. NeoForge asks its
     * {@code PermissionAPI}, or its active permission handler for a node that was not registered when the server
     * started. Fabric asks fabric-permissions-api.
     *
     * @param player the player to check
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return {@code true} if the player has the node
     */
    boolean checkPermission(ServerPlayer player, String node, PermissionDefault fallback);

    /**
     * Checks a permission node of an offline player through the permission system of the loader.
     *
     * @param server the running server
     * @param uuid the UUID of the player
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node. Its operator level is compared with the
     *     operator level of the player's profile.
     * @return a future that completes with {@code true} if the player has the node
     */
    CompletableFuture<Boolean> checkOfflinePermission(MinecraftServer server, UUID uuid, String node, PermissionDefault fallback);

    /**
     * Checks a permission node at once for a player who has no player object on this server, for example a player who
     * is offline. {@link de.waterdu.atlantis.permission.Permissions#check(PlayerReference, String, PermissionDefault)}
     * calls it. The loaders give {@code false}. The loader of {@code AddonTesting} gives the permissions of its test
     * players.
     *
     * @param uuid the UUID of the player
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return {@code true} if the player has the node. The default is {@code false}.
     */
    @ApiStatus.Internal
    default boolean checkPermissionWithoutPlayer(UUID uuid, String node, PermissionDefault fallback) {
        return false;
    }

    /**
     * Reads a resource from the jar of each loaded mod. Addons are not included.
     *
     * @param path the path of the resource in the jar
     * @return the bytes of the resource by the ID of each mod that has it. A jar with more than one mod uses the ID of
     *     its first mod.
     */
    Map<String, byte[]> readModResources(String path);

    /**
     * Fires the loader's level load event for a level that was added to the server after startup. NeoForge posts
     * {@code LevelEvent.Load}. Fabric invokes {@code ServerWorldEvents.LOAD}.
     *
     * @param level the level that was added to the level map of the server
     */
    void fireLevelLoad(ServerLevel level);

    /**
     * Fires the loader's level unload event for a level that is removed from the server before shutdown. NeoForge
     * posts {@code LevelEvent.Unload}. Fabric invokes {@code ServerWorldEvents.UNLOAD}.
     *
     * @param level the level that is removed from the level map of the server
     */
    void fireLevelUnload(ServerLevel level);

    /**
     * Updates the loader's caches of the level list after the level map of the server changed. NeoForge calls
     * {@code MinecraftServer.markWorldsDirty}, so that the tick loop sees the change. Fabric does nothing.
     *
     * @param server the server whose level map changed
     */
    void onLevelsChanged(MinecraftServer server);

    /**
     * Restores the loader's own persistent forced chunks of a level that was added after startup, as the server does
     * for its levels at startup. NeoForge calls {@code ForcedChunkManager.reinstatePersistentChunks}. Fabric does
     * nothing.
     *
     * @param level the level that was added
     * @param data the forced chunk data of the level
     */
    void reinstateLoaderForcedChunks(ServerLevel level, ForcedChunksSavedData data);

    /**
     * Checks if the client of a connection can get the frames of the {@code atlantis:main} channel. {@link Frames}
     * asks before each send, because NeoForge throws for a payload that the client cannot get. NeoForge asks
     * {@code hasChannel}, Fabric asks {@code canSend} of the phase of the listener.
     * <p>
     * On NeoForge the answer can be {@code true} before the connection has a payload setup: a Fabric client registers
     * the channel before it answers the first ping of the configuration, and NeoForge makes the setup only at that
     * pong. A client that replies to a frame before the setup exists is disconnected with "No Payload Setup". Thus the
     * server sends its first frame, the hello request, only from {@link HelloTask}, which runs after that pong, and
     * never earlier.
     *
     * @param listener the server listener of the connection, in the configuration phase or in the game
     * @return {@code true} if the client has the channel. The default is {@code false}, for loaders without the
     *     channel, such as the test loaders.
     */
    default boolean canReceiveFrames(ServerCommonPacketListenerImpl listener) {
        return false;
    }

    /**
     * Gives a view of a buffer that has other registries. A read of the view moves the reader index of the buffer too. On
     * NeoForge the view keeps the connection type of the buffer, which some codecs ask for.
     *
     * @param buffer the buffer
     * @param registries the registries of the view
     * @return the view
     */
    @ApiStatus.Internal
    default RegistryFriendlyByteBuf withRegistries(RegistryFriendlyByteBuf buffer, RegistryAccess registries) {
        return new RegistryFriendlyByteBuf(buffer, registries);
    }

    /**
     * Gets the attribute modifiers that an item gives to a stack without modifiers of its own, such as the armor of a
     * chestplate. On NeoForge, an item can make them depend on the stack.
     *
     * @param stack the stack
     * @return the default modifiers of the item
     */
    default ItemAttributeModifiers defaultAttributeModifiers(ItemStack stack) {
        return stack.getItem().getDefaultAttributeModifiers();
    }

    /**
     * Gives the translation of a key in the current language as a text, for a loader that keeps translations as texts.
     * NeoForge keeps a translation as a text when its lang file gives it as an array, and a translatable text then
     * shows that text and not the string form. The text rule of serverbound texts reads it to count how often a
     * translation uses its arguments.
     *
     * @param key the translation key
     * @return the text, or {@code null} if the translation is a string or there is none. The default is
     *     {@code null}.
     */
    @ApiStatus.Internal
    default @Nullable Component componentTranslation(String key) {
        return null;
    }

    /**
     * Gives the index of the argument that the contents of a translation text insert. NeoForge gives the index of its
     * {@code neoforge:inserting} contents, which show an argument of the translatable text that is visited.
     *
     * @param contents the contents of a part of a translation text
     * @return the index of the argument, or {@code -1} if the contents insert no argument. The default is {@code -1}.
     */
    @ApiStatus.Internal
    default int insertedArgument(ComponentContents contents) {
        return -1;
    }

    /**
     * Checks if {@link #checkPermission} asks Bukkit in place of the permission system of the loader. Arclight does this
     * with {@code compatibility.forward-permission = true}, its default. The answer of Bukkit then does not use the
     * default of the check.
     *
     * @return {@code true} if a hybrid server passes the permission checks of the loader to Bukkit. The default is
     *     {@code false}.
     */
    @ApiStatus.Internal
    default boolean forwardsPermissionsToBukkit() {
        return false;
    }

    /**
     * Checks if the server is a hybrid server that also runs Bukkit plugins, such as Arclight or Mohist.
     *
     * @return {@code true} if the Bukkit API is present
     */
    default boolean isHybrid() {
        try {
            Class.forName("org.bukkit.Bukkit", false, ModLoaderDelegate.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
