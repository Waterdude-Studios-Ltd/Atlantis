package de.waterdu.atlantis.level.runtime;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Settings;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.level.level.DimensionTypeDeclarations;
import de.waterdu.atlantis.mixin.network.MixinServerCommonPacketListenerImpl;
import de.waterdu.atlantis.mixin.registry.MixinMappedRegistry;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.level.DimensionTypeReconfigureEventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Adds dimension types while the server runs, and brings the clients of players up to date when they need one. The
 * client receives the dimension type registry only during configuration, so a player who enters a level whose type
 * was added after the player joined is sent back into configuration first, which works like a relog, and is then
 * placed in the level. Players who never enter such a level are never reconfigured. Off unless
 * {@link Settings#isRuntimeDimensionTypesEnabled()}.
 */
public final class RuntimeDimensionTypes {

    private static final AtomicInteger GENERATION = new AtomicInteger();
    private static final Map<ResourceKey<DimensionType>, Integer> ADDED = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> PLAYERS = new ConcurrentHashMap<>();
    private static final Map<UUID, Sent> SENT = new ConcurrentHashMap<>();
    private static final Map<UUID, Pending> PENDING = new ConcurrentHashMap<>();
    private static final Map<UUID, Connection> SWITCHED = new ConcurrentHashMap<>();
    private static final Map<Connection, Integer> BARRIERS = new ConcurrentHashMap<>();
    private static final Map<Connection, Long> CLOSED = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_RECONFIGURATION = new ConcurrentHashMap<>();
    private static final Map<UUID, ResourceKey<Level>> PLACED = new ConcurrentHashMap<>();

    private RuntimeDimensionTypes() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * A player who is being reconfigured and the position where it goes afterwards.
     *
     * @param target the key of the level
     * @param position the position in the level
     * @param yRot the yaw
     * @param xRot the pitch
     * @param started the time when the reconfiguration started, in milliseconds since the epoch
     * @param connection the connection that is reconfigured, which owns the reconfiguration
     */
    record Pending(ResourceKey<Level> target, Vec3 position, float yRot, float xRot, long started, Connection connection) {}

    /**
     * The generation of the dimension types that a connection in configuration got.
     *
     * @param connection the connection that got them
     * @param generation the generation
     */
    private record Sent(Connection connection, int generation) {}

    /**
     * Adds a dimension type to the running server. If a type with the key exists and encodes the same, it is used. The type
     * is also stored in {@code dimension_types.json}, so that it is declared at the next start.
     *
     * @param key the key of the dimension type
     * @param type the dimension type
     * @return a future that completes on the server thread with the holder of the type, or fails with a
     *     {@link RuntimeLevelException}
     */
    public static CompletableFuture<Holder<DimensionType>> add(ResourceLocation key, DimensionType type) {
        var future = new CompletableFuture<Holder<DimensionType>>();
        var server = ServerUtils.server();
        if (server == null) {
            future.completeExceptionally(new RuntimeLevelException(RuntimeLevelException.Reason.SERVER_NOT_RUNNING, "No server runs"));
            return future;
        }

        RuntimeLevels.betweenTicks(server, () -> {
            try {
                future.complete(RuntimeDimensionTypes.addNow(server, key, type));
            } catch (RuntimeLevelException e) {
                future.completeExceptionally(e);
            }
        });

        return future;
    }

    /**
     * Adds a dimension type at once. Call this on the server thread between two ticks.
     *
     * @param server the server
     * @param key the key of the dimension type
     * @param type the dimension type
     * @return the holder of the type
     * @throws RuntimeLevelException if runtime dimension types are off, the server is a hybrid server, a different
     *     type has the key, or the registry refuses the type. The registry maps values by identity, so a type
     *     instance that is registered under another key is registered as a copy.
     */
    static Holder<DimensionType> addNow(MinecraftServer server, ResourceLocation key, DimensionType type) throws RuntimeLevelException {
        var resourceKey = ResourceKey.create(Registries.DIMENSION_TYPE, key);
        var registry = server.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE);
        var existing = registry.getHolder(resourceKey);
        if (existing.isPresent()) {
            if (DimensionTypeDeclarations.sameType(existing.get().value(), type)) {
                return existing.get();
            }

            throw new RuntimeLevelException(RuntimeLevelException.Reason.INVALID_SPEC, "A different dimension type with the key " + key + " exists");
        }

        if (!Settings.get().isRuntimeDimensionTypesEnabled()) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.DISABLED, "The dimension type " + key + " does not exist, and runtime dimension types are turned off in the settings");
        }

        if (HybridLevels.isHybrid()) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.HYBRID, "Runtime dimension types are not supported on hybrid servers");
        }

        if (!(registry instanceof MappedRegistry<DimensionType> mapped)) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.LOAD_FAILED, "The dimension type registry cannot be changed");
        }

        var accessor = (MixinMappedRegistry) mapped;
        Holder<DimensionType> holder;
        try {
            var value = registry.getResourceKey(type).isPresent() ? DimensionTypeDeclarations.copyOf(type) : type;
            accessor.atlantis$setFrozen(false);
            holder = mapped.register(resourceKey, value, new RegistrationInfo(Optional.empty(), Lifecycle.stable()));
        } catch (RuntimeException e) {
            throw new RuntimeLevelException(RuntimeLevelException.Reason.LOAD_FAILED, "Cannot add the dimension type " + key + ": " + e.getMessage(), e);
        } finally {
            try {
                mapped.freeze();
            } catch (RuntimeException e) {
                AtlantisLogger.error("Cannot freeze the dimension type registry again after adding " + key, e);
                accessor.atlantis$setFrozen(true);
            }
        }

        ADDED.put(resourceKey, GENERATION.incrementAndGet());
        DimensionTypeDeclarations.storeRuntime(key, type);
        AtlantisLogger.info("Added the dimension type {} at runtime. Players who enter a level with it are reconfigured first.", key);

        return holder;
    }

    /**
     * Checks if the client of a player has a dimension type.
     *
     * @param player the player
     * @param type the dimension type
     * @return {@code false} if the type was added at runtime after the player joined or was last reconfigured
     */
    public static boolean knows(ServerPlayer player, Holder<DimensionType> type) {
        if (ADDED.isEmpty()) {
            return true;
        }

        var key = type.unwrapKey().orElse(null);
        var generation = key == null ? null : ADDED.get(key);
        return generation == null || PLAYERS.getOrDefault(player.getUUID(), 0) >= generation;
    }

    /**
     * Replaces a transition of a player into a level whose dimension type the client does not have with a transition
     * that keeps the player where it is, and queues the reconfiguration of the player. Other transitions are returned
     * as they are.
     *
     * @param player the player
     * @param transition the transition
     * @return the original transition, or a transition to the current position of the player
     */
    public static DimensionTransition redirectUnknownType(ServerPlayer player, DimensionTransition transition) {
        var target = transition.newLevel();
        if (RuntimeDimensionTypes.knows(player, target.dimensionTypeRegistration())) {
            return transition;
        }

        var server = player.server;
        var connection = ((MixinServerCommonPacketListenerImpl) (Object) player.connection).atlantis$getConnection();
        var pending = new Pending(target.dimension(), transition.pos(), transition.yRot(), transition.xRot(), System.currentTimeMillis(), connection);
        RuntimeLevels.betweenTicks(server, () -> RuntimeDimensionTypes.reconfigure(player, pending));
        return new DimensionTransition(player.serverLevel(), player.position(), Vec3.ZERO, player.getYRot(), player.getXRot(), DimensionTransition.DO_NOTHING);
    }

    /**
     * Replaces a respawn into a level whose dimension type the client does not have with a respawn at the world spawn.
     *
     * @param player the player
     * @param transition the respawn transition
     * @return the original transition, or a transition to the world spawn
     */
    public static DimensionTransition redirectUnknownRespawn(ServerPlayer player, DimensionTransition transition) {
        if (RuntimeDimensionTypes.knows(player, transition.newLevel().dimensionTypeRegistration())) {
            return transition;
        }

        var target = LevelEvacuator.spawnTarget(player);
        return new DimensionTransition(target.level(), target.position(), Vec3.ZERO, target.yRot(), target.xRot(), transition.postDimensionTransition());
    }

    /**
     * Sends a player back into configuration, so that its client receives the new dimension types, and records where
     * it goes afterwards. Refuses players who are reconfigured already, who were reconfigured within the cooldown, or
     * whose reconfiguration a listener cancels.
     *
     * @param player the player
     * @param pending the target of the player
     */
    private static void reconfigure(ServerPlayer player, Pending pending) {
        var uuid = player.getUUID();
        var server = player.server;
        if (player.hasDisconnected() || server.getPlayerList().getPlayer(uuid) != player || PENDING.containsKey(uuid)) {
            return;
        }

        var cooldown = Settings.get().getRuntimeDimensionTypesCooldownSeconds() * 1000L;
        var last = LAST_RECONFIGURATION.get(uuid);
        if (last != null && System.currentTimeMillis() - last < cooldown) {
            player.sendSystemMessage(TextUtils.asComponent(Strings.Level.WaitToEnter.warning()));
            return;
        }

        var event = new DimensionTypeReconfigureEventPayload.Pre(player, pending.target());
        Mods.modLoader().event(UEvent.RUNTIME_LEVEL_RECONFIGURE_PRE).emit(event);

        if (event.cancelled()) {
            return;
        }

        LevelEvacuator.prepare(player);
        RuntimeDimensionTypes.markReconfiguring(uuid, pending);
        LAST_RECONFIGURATION.put(uuid, System.currentTimeMillis());
        AtlantisLogger.info("Reconfiguring {} to send the dimension type of {}", player.getScoreboardName(), pending.target().location());
        player.connection.switchToConfig();
    }

    /**
     * Takes the target of a player who finishes a reconfiguration, if the target level still accepts players.
     *
     * @param uuid the UUID of the player
     * @return the target, or {@code null} if the player is not being reconfigured
     */
    static @Nullable Pending takePending(UUID uuid) {
        var pending = PENDING.remove(uuid);
        if (pending == null || !RuntimeLevels.acceptsPlayers(pending.target())) {
            return null;
        }

        var server = ServerUtils.server();
        if (server == null || server.getLevel(pending.target()) == null) {
            return null;
        }

        PLACED.put(uuid, pending.target());
        return pending;
    }

    /**
     * Records the dimension types that a client gets. Atlantis calls this on the server thread when it sends the
     * registries to a player in configuration.
     *
     * @param uuid the UUID of the player
     * @param connection the connection of the player
     */
    public static void onRegistriesSent(UUID uuid, Connection connection) {
        SENT.put(uuid, new Sent(connection, GENERATION.get()));
    }

    /**
     * Records the dimension types that the client of a player has, from the time the registries were sent to it, marks
     * its connection as back in the world, and fires {@link UEvent#RUNTIME_LEVEL_RECONFIGURE_POST} for a player who was
     * placed after a reconfiguration. Atlantis calls this when a player logs in, which includes the end of a
     * reconfiguration.
     *
     * @param player the player
     */
    public static void onPlayerLogin(ServerPlayer player) {
        RuntimeDimensionTypes.login(player.getUUID());
        var connection = RuntimeDimensionTypes.connection(player);
        if (connection != null) {
            SWITCHED.remove(player.getUUID(), connection);
        }

        var target = PLACED.remove(player.getUUID());
        if (target != null) {
            Mods.modLoader().event(UEvent.RUNTIME_LEVEL_RECONFIGURE_POST).emit(new DimensionTypeReconfigureEventPayload.Post(player, target));
        }
    }

    /**
     * Forgets a player that left, unless it is being reconfigured on the connection that it logs out from. The
     * reconfiguration fires this logout when the player leaves the world for the configuration; the close of the
     * connection forgets the player later if it never comes back ({@link #onConnectionClosed}).
     *
     * @param player the player
     */
    public static void onPlayerLogout(ServerPlayer player) {
        RuntimeDimensionTypes.logout(player.getUUID(), RuntimeDimensionTypes.connection(player));
    }

    /**
     * Disconnects the connection of an account that a reconfiguration took out of the world, as vanilla disconnects a
     * player in the world when the account logs in again. The duplicate check of the login calls this. The
     * reconfiguration of the connection is forgotten at once, so that the new login cannot take its target. The new
     * login waits until the close of the connection was handled ({@link #hasSwitchedConnection}), so that the logout
     * and the save of the old player run before the new player loads. It waits for at most the time limit of
     * {@link #expire()}.
     *
     * @param uuid the UUID of the account that logs in
     * @return {@code true} if the account has such a connection, so that the login must wait
     */
    public static boolean disconnectSwitched(UUID uuid) {
        var connection = SWITCHED.get(uuid);
        if (connection == null) {
            return false;
        }

        var pending = PENDING.get(uuid);
        if (pending != null && pending.connection() == connection) {
            RuntimeDimensionTypes.forget(uuid, pending);
        }

        if (connection.isConnected()) {
            AtlantisLogger.info("Disconnecting the connection of {} in a reconfiguration, because the account logged in again", uuid);
            if (connection.getPacketListener() instanceof ServerCommonPacketListenerImpl listener) {
                listener.disconnect(PlayerList.DUPLICATE_LOGIN_DISCONNECT_MESSAGE);
            } else {
                connection.disconnect(PlayerList.DUPLICATE_LOGIN_DISCONNECT_MESSAGE);
            }
        }

        return true;
    }

    /**
     * Checks if an account has a connection that a reconfiguration took out of the world: from the switch to the
     * configuration until the connection is placed in the world again or its close was handled. Vanilla does not see
     * such a connection in the player list, so the login of the account counts it as a player in the world.
     *
     * @param uuid the UUID of the account
     * @return {@code true} if the account has such a connection
     */
    public static boolean hasSwitchedConnection(UUID uuid) {
        return SWITCHED.containsKey(uuid);
    }

    /**
     * Checks if a reconfiguration took a connection of an account out of the world, and the connection is not placed
     * again yet. Unlike {@link #isReconfiguring(UUID)}, this stays {@code true} after the reconfiguration timed out.
     *
     * @param uuid the UUID of the account
     * @param connection the connection
     * @return {@code true} if the connection is out of the world for a reconfiguration
     */
    @ApiStatus.Internal
    public static boolean isSwitched(UUID uuid, Connection connection) {
        return SWITCHED.get(uuid) == connection;
    }

    /**
     * Starts the configuration of a client that acknowledged its reconfiguration, as soon as the client can answer.
     * The client acknowledges on its main thread and sets up its outbound configuration protocol only after that. In
     * between, it reads packets already, and NeoForge and Fabric answer the first packets of a configuration on the
     * network thread, which fails and disconnects the client. So the server sends only a ping, which each client
     * answers on its main thread, thus after the protocol is set up, and {@link #onPong} starts the configuration. The
     * keep-alive of the listener disconnects a client that stopped answering.
     *
     * @param configuration the new configuration listener of the connection
     */
    @ApiStatus.Internal
    public static void startWhenClientIsReady(ServerConfigurationPacketListenerImpl configuration) {
        var id = Handshake.barrierId();
        BARRIERS.put(((MixinServerCommonPacketListenerImpl) (Object) configuration).atlantis$getConnection(), id);
        configuration.send(new ClientboundPingPacket(id));
    }

    /**
     * Starts the configuration of a connection if a pong answers the ping of {@link #startWhenClientIsReady}. The pong
     * mixin calls it on the network thread for each pong in the configuration phase.
     *
     * @param configuration the configuration listener of the connection
     * @param id the ID of the pong
     * @return {@code true} if the pong started the configuration. No other code may see such a pong: Fabric takes any
     *     pong after the start for the answer to its own ping, and would then see a client without channels.
     */
    @ApiStatus.Internal
    public static boolean onPong(ServerConfigurationPacketListenerImpl configuration, int id) {
        if (!BARRIERS.remove(((MixinServerCommonPacketListenerImpl) (Object) configuration).atlantis$getConnection(), id)) {
            return false;
        }

        configuration.startConfiguration();
        return true;
    }

    /**
     * Gets the network connection of a player.
     *
     * @param player the player
     * @return the connection, or {@code null} if the player has none, such as a player of a test
     */
    private static @Nullable Connection connection(ServerPlayer player) {
        var listener = player.connection;
        if (listener == null) {
            return null;
        }
        return ((MixinServerCommonPacketListenerImpl) (Object) listener).atlantis$getConnection();
    }

    /**
     * Forgets what a server connection that closed owns: the dimension types that it got in a configuration, the
     * reconfiguration of its player together with the player, the ping of {@link #startWhenClientIsReady}, and its place
     * in the duplicate check of the login. {@code LOG_OUT} does not fire again for a player who leaves during a
     * reconfiguration, before or after the client acknowledged it, so the close is the only point that sees it. A
     * connection of the same player that closes does not change what another connection owns. The connection mixin calls
     * this when a connection handled its disconnection, in each phase.
     *
     * @param connection the connection that closed
     */
    public static void onConnectionClosed(Connection connection) {
        SENT.values().removeIf(sent -> sent.connection() == connection);
        SWITCHED.values().removeIf(switched -> switched == connection);
        BARRIERS.remove(connection);
        PENDING.forEach((uuid, pending) -> {
            if (pending.connection() == connection) {
                RuntimeDimensionTypes.forget(uuid, pending);
            }
        });
    }

    /**
     * Records the dimension types that a player that logs in has, from the time the registries were sent to it.
     *
     * @param uuid the UUID of the player
     */
    static void login(UUID uuid) {
        var sent = SENT.remove(uuid);
        PLAYERS.put(uuid, sent != null ? sent.generation() : GENERATION.get());
    }

    /**
     * Forgets a player that left, as {@link #onPlayerLogout(ServerPlayer)} says.
     *
     * @param uuid the UUID of the player
     * @param connection the connection that the player logs out from, or {@code null} if the player has none, such
     *     as a player of a test
     */
    static void logout(UUID uuid, @Nullable Connection connection) {
        var pending = PENDING.get(uuid);
        if (pending == null || pending.connection() != connection) {
            PLAYERS.remove(uuid);
        }
    }

    /**
     * Records that a player is being reconfigured on a connection, and that the connection is out of the world until
     * it is placed again or closes. {@code reconfigure} calls it before it sends the player into configuration.
     *
     * @param uuid the UUID of the player
     * @param pending the target of the player and its connection
     */
    static void markReconfiguring(UUID uuid, Pending pending) {
        PENDING.put(uuid, pending);
        SWITCHED.put(uuid, pending.connection());
    }

    /**
     * Checks if the dimension types of a player who logged in are known.
     *
     * @param uuid the UUID of the player
     * @return {@code true} if the player has an entry
     */
    static boolean knowsPlayer(UUID uuid) {
        return PLAYERS.containsKey(uuid);
    }

    /**
     * Checks if a connection of a player got the registries in a configuration and the player did not log in since.
     *
     * @param uuid the UUID of the player
     * @return {@code true} if the generation that the connection got is kept
     */
    static boolean hasSentRegistries(UUID uuid) {
        return SENT.containsKey(uuid);
    }

    /**
     * Forgets a reconfiguration, if it is still the reconfiguration of the player, and the player with it.
     *
     * @param uuid the UUID of the player
     * @param pending the reconfiguration
     */
    private static void forget(UUID uuid, Pending pending) {
        if (PENDING.remove(uuid, pending)) {
            PLAYERS.remove(uuid);
            PLACED.remove(uuid);
        }
    }

    /**
     * Forgets reconfigurations that did not finish in time. A client that answers later is still configured, and the
     * player is placed where it was. A reconfiguration whose connection is closed also forgets its player, who left. A
     * connection out of the world that is closed for longer than the time limit, but never handled its disconnection,
     * is forgotten too, so that its account can log in again. Vanilla always handles the disconnection, so this needs a
     * connection of another mod. If that mod handles the disconnection later, the logout and the save of the old player
     * run while the new player is online, which {@link #disconnectSwitched(UUID)} prevents in every other case. Atlantis
     * calls this once per second.
     */
    static void expire() {
        if (PENDING.isEmpty() && SWITCHED.isEmpty()) {
            CLOSED.clear();
            return;
        }

        var limit = System.currentTimeMillis() - Settings.get().getRuntimeDimensionTypesConfigurationTimeoutSeconds() * 1000L;
        RuntimeDimensionTypes.expire(limit);
    }

    /**
     * Forgets the reconfigurations that started, and the connections that were found closed, before a time, as
     * {@link #expire()} says.
     *
     * @param limit the time in milliseconds since the epoch before which a reconfiguration or a closed connection is
     *     too old
     */
    static void expire(long limit) {
        PENDING.forEach((uuid, pending) -> {
            if (pending.started() >= limit) {
                return;
            }

            AtlantisLogger.warn("The reconfiguration of the player {} did not finish in time. The player is placed where it was when it comes back.", uuid);
            if (pending.connection().isConnected()) {
                PENDING.remove(uuid, pending);
            } else {
                RuntimeDimensionTypes.forget(uuid, pending);
            }
        });

        CLOSED.keySet().retainAll(SWITCHED.values());
        SWITCHED.forEach((uuid, connection) -> {
            if (connection.isConnected()) {
                return;
            }

            var closed = CLOSED.putIfAbsent(connection, System.currentTimeMillis());
            if (closed != null && closed < limit) {
                AtlantisLogger.warn("The closed connection of the player {} did not handle its disconnection. The player can log in again.", uuid);
                SWITCHED.remove(uuid, connection);
                CLOSED.remove(connection);
            }
        });
    }

    /**
     * Checks if a player is being reconfigured.
     *
     * @param uuid the UUID of the player
     * @return {@code true} if the player is being reconfigured
     */
    public static boolean isReconfiguring(UUID uuid) {
        return PENDING.containsKey(uuid);
    }

    /**
     * Checks if a player is placed in the world after a reconfiguration, between the end of its configuration and its
     * login event.
     *
     * @param uuid the UUID of the player
     * @return {@code true} if the player is placed after a reconfiguration
     */
    public static boolean isPlacedAfterReconfiguration(UUID uuid) {
        return PLACED.containsKey(uuid);
    }

    /**
     * Forgets every runtime dimension type and player. Atlantis calls this when the server stops; the types are
     * declared from {@code dimension_types.json} at the next start.
     */
    static void clear() {
        ADDED.clear();
        PLAYERS.clear();
        SENT.clear();
        PENDING.clear();
        SWITCHED.clear();
        BARRIERS.clear();
        CLOSED.clear();
        LAST_RECONFIGURATION.clear();
        PLACED.clear();
        GENERATION.set(0);
    }
}
